package com.airchat.bt.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.airchat.bt.crypto.CryptoManager
import com.airchat.bt.net.NetRelay
import com.airchat.bt.net.RelayEnvelope
import com.airchat.bt.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
class BleManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val store = LocalStore.getInstance(appContext)
    private val crypto = CryptoManager(appContext)
    val relay = NetRelay(appContext, crypto)
    val relayOnline: StateFlow<Boolean> = relay.isConnected

    init {
        relay.onEnvelope = { handleRelayEnvelope(it) }
        relay.onError = { _lastError.value = it }
    }
    private val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var gattServer: BluetoothGattServer? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var scanner: BluetoothLeScanner? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var pruneJob: Job? = null
    private var ttlJob: Job? = null

    private val scanMap = ConcurrentHashMap<String, NearbyDevice>()
    private val linksByAddr = ConcurrentHashMap<String, BleLink>()
    private val peerToAddr = ConcurrentHashMap<String, String>()
    private val incomingFiles = ConcurrentHashMap<String, IncomingFileState>()
    private val retryCounts = ConcurrentHashMap<String, Int>()
    private val typingJobs = ConcurrentHashMap<String, Job>()
    private val seenMeshIds = ConcurrentHashMap<String, Long>()

    private val _nearbyDevices = MutableStateFlow<List<NearbyDevice>>(emptyList())
    val nearbyDevices: StateFlow<List<NearbyDevice>> = _nearbyDevices.asStateFlow()

    private val _connectedPeerIds = MutableStateFlow<Set<String>>(emptySet())
    val connectedPeerIds: StateFlow<Set<String>> = _connectedPeerIds.asStateFlow()

    private val _connectingAddresses = MutableStateFlow<Set<String>>(emptySet())
    val connectingAddresses: StateFlow<Set<String>> = _connectingAddresses.asStateFlow()

    private val _typingModes = MutableStateFlow<Map<String, TypingMode>>(emptyMap())
    val typingModes: StateFlow<Map<String, TypingMode>> = _typingModes.asStateFlow()

    private val _transferProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val transferProgress: StateFlow<Map<String, Float>> = _transferProgress.asStateFlow()

    private val _bluetoothEnabled = MutableStateFlow(adapter?.isEnabled == true)
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    var onIncomingMessage: ((ChatMessage, String) -> Unit)? = null
    var onWaveReceived: ((String, String) -> Unit)? = null
    var onMeshReceived: ((MeshMessage) -> Unit)? = null

    private class IncomingFileState(
        val msgId: String,
        val peerId: String,
        val file: File,
        val fileName: String,
        val mimeType: String,
        val expectedSize: Long,
        val isImage: Boolean,
        val isVoice: Boolean,
        val durationMs: Long,
        val waveform: String,
        val replyToId: String?,
        val expiresAt: Long,
        val timestamp: Long,
        var receivedBytes: Long = 0L
    )

    private class BleLink(
        val address: String,
        val device: BluetoothDevice,
        val isServer: Boolean,
        var gatt: BluetoothGatt? = null
    ) {
        val reassembler = FrameReassembler()
        val writeMutex = Mutex()
        val seqCounter = AtomicInteger(1)
        val servicesTriggered = AtomicBoolean(false)

        @Volatile var mtu: Int = 23
        @Volatile var ready: Boolean = false
        @Volatile var peerId: String? = null
        @Volatile var sharedKey: ByteArray? = null
        @Volatile var rxChar: BluetoothGattCharacteristic? = null

        @Volatile var pendingWrite: CompletableDeferred<Int>? = null
        @Volatile var pendingDesc: CompletableDeferred<Int>? = null
        @Volatile var pendingNotify: CompletableDeferred<Int>? = null

        fun nextSeq(): Int = seqCounter.getAndIncrement() and 0xFFFF
    }

    fun clearError() { _lastError.value = null }

    fun startRelayIfEnabled() {
        val s = store.settings.value
        if (s.relayEnabled) relay.start(s.relayUrl) else relay.stop()
    }

    fun myInviteCode(): String = crypto.buildInviteCode(store.profile.value)

    fun addContactByInvite(raw: String): Result<Peer> = runCatching {
        val inv = crypto.parseInviteCode(raw) ?: error("Неверный код контакта")
        if (inv.peerId == store.profile.value.peerId) error("Это твой собственный код")
        val peer = Peer(inv.peerId, inv.nickname, inv.colorIndex, inv.emoji, inv.pubKeyB64, crypto.safetyCode(inv.pubKeyB64), System.currentTimeMillis())
        store.upsertPeer(peer)
        scope.launch {
            if (store.settings.value.relayEnabled) {
                relay.sendSealed(inv.pubKeyB64, store.profile.value, "HELLO", JSONObject())
            }
        }
        peer
    }

    private fun canUseRelayFor(peerId: String): Boolean {
        if (!store.settings.value.relayEnabled) return false
        val p = store.getPeer(peerId) ?: return false
        return p.pubKeyB64.length >= 40
    }

    private fun handleRelayEnvelope(env: RelayEnvelope) {
        scope.launch {
            if (env.senderPeerId == store.profile.value.peerId) return@launch
            store.upsertPeer(
                Peer(env.senderPeerId, env.senderNick, env.senderColor, env.senderEmoji, env.senderPubKey, crypto.safetyCode(env.senderPubKey), System.currentTimeMillis())
            )
            val b = env.body
            when (env.type) {
                "HELLO" -> Unit
                "TEXT" -> {
                    val msgId = b.getString("msgId")
                    val ttlSec = b.optInt("ttlSec", 0)
                    val exp = if (ttlSec > 0) System.currentTimeMillis() + ttlSec * 1000L else 0L
                    val msg = ChatMessage(msgId, env.senderPeerId, false, MessageType.TEXT, b.getString("text"), timestamp = b.optLong("ts", System.currentTimeMillis()), status = MessageStatus.DELIVERED, replyToId = b.optString("replyToId", "").ifEmpty { null }, expiresAt = exp)
                    store.insertMessage(msg, markUnread = true)
                    onIncomingMessage?.invoke(msg, env.senderNick)
                    relay.sendSealed(env.senderPubKey, store.profile.value, "ACK", JSONObject().put("msgId", msgId).put("status", "DELIVERED"))
                }
                "WAVE" -> {
                    val msgId = b.optString("msgId", UUID.randomUUID().toString())
                    val msg = ChatMessage(msgId, env.senderPeerId, false, MessageType.WAVE, "👋", timestamp = b.optLong("ts", System.currentTimeMillis()), status = MessageStatus.DELIVERED)
                    store.insertMessage(msg, markUnread = true)
                    onWaveReceived?.invoke(env.senderPeerId, env.senderNick)
                    relay.sendSealed(env.senderPubKey, store.profile.value, "ACK", JSONObject().put("msgId", msgId).put("status", "DELIVERED"))
                }
                "ACK" -> {
                    val msgId = b.getString("msgId")
                    if (b.optString("status") == "READ") store.markOutgoingReadUpTo(env.senderPeerId, msgId)
                    else store.updateMessageStatus(msgId, MessageStatus.DELIVERED)
                }
                "REACT" -> store.setReaction(b.getString("msgId"), env.senderPeerId, b.optString("emoji", ""))
                "EDIT" -> store.editMessage(b.getString("msgId"), b.getString("newText"))
                "DEL" -> store.deleteMessage(b.getString("msgId"))
                "PIN" -> store.setPinned(env.senderPeerId, b.optString("msgId", "").ifEmpty { null })
                "MEDIA" -> {
                    val msgId = b.getString("msgId")
                    val url = b.optString("url", "")
                    val keyB64 = b.optString("key", "")
                    if (url.isEmpty() || keyB64.isEmpty()) return@launch
                    updateProgress(msgId, 0.3f)
                    val bytes = relay.downloadEncryptedBlob(url, keyB64)
                    updateProgress(msgId, null)
                    if (bytes == null) return@launch
                    val fileName = store.sanitizeFileName(b.optString("fileName", "file.bin"))
                    val outFile = store.createIncomingFile(b.optString("fileId", msgId.take(12)), fileName)
                    outFile.writeBytes(bytes)
                    val isVoice = b.optBoolean("isVoice", false)
                    val isImage = b.optBoolean("isImage", false)
                    val type = when { isVoice -> MessageType.VOICE; isImage -> MessageType.IMAGE; else -> MessageType.FILE }
                    val ttlSec = b.optInt("ttlSec", 0)
                    val exp = if (ttlSec > 0) System.currentTimeMillis() + ttlSec * 1000L else 0L
                    val msg = ChatMessage(msgId, env.senderPeerId, false, type, "", outFile.absolutePath, fileName, b.optString("mime", "application/octet-stream"), outFile.length(), b.optLong("ts", System.currentTimeMillis()), MessageStatus.DELIVERED, b.optString("replyToId", "").ifEmpty { null }, durationMs = b.optLong("durationMs", 0L), waveform = b.optString("waveform", ""), expiresAt = exp)
                    store.insertMessage(msg, markUnread = true)
                    onIncomingMessage?.invoke(msg, env.senderNick)
                    relay.sendSealed(env.senderPubKey, store.profile.value, "ACK", JSONObject().put("msgId", msgId).put("status", "DELIVERED"))
                }
            }
        }
    }

    private suspend fun sendRelayMedia(peerId: String, media: PreparedMedia, msgId: String, ts: Long, replyToId: String?, ttlSec: Int): Boolean {
        val peer = store.getPeer(peerId) ?: return false
        updateProgress(msgId, 0.25f)
        val blob = relay.uploadEncryptedBlob(media.file.readBytes()) ?: run { updateProgress(msgId, null); return false }
        updateProgress(msgId, 0.8f)
        val body = JSONObject()
            .put("msgId", msgId)
            .put("fileId", media.fileId)
            .put("fileName", media.fileName)
            .put("mime", media.mimeType)
            .put("isImage", media.isImage)
            .put("isVoice", media.isVoice)
            .put("durationMs", media.durationMs)
            .put("waveform", media.waveform)
            .put("replyToId", replyToId ?: "")
            .put("ttlSec", ttlSec)
            .put("ts", ts)
            .put("url", blob.first)
            .put("key", blob.second)
        val ok = relay.sendSealed(peer.pubKeyB64, store.profile.value, "MEDIA", body)
        updateProgress(msgId, null)
        return ok
    }

    fun refreshBluetoothState() {
        _bluetoothEnabled.value = adapter?.isEnabled == true
    }

    fun startAll() {
        refreshBluetoothState()
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _lastError.value = "Bluetooth выключен"
            return
        }
        if (!PermissionHelper.hasAllCore(appContext)) return
        startServer()
        startScan()
        seedBondedDevices()
        startLoops()
    }

    fun stopAll() {
        pruneJob?.cancel(); pruneJob = null
        ttlJob?.cancel(); ttlJob = null
        stopScan()
        stopAdvertising()
        linksByAddr.values.toList().forEach { closeLink(it) }
        linksByAddr.clear()
        peerToAddr.clear()
        _connectedPeerIds.value = emptySet()
        _connectingAddresses.value = emptySet()
        runCatching { gattServer?.close() }
        gattServer = null
        txChar = null
    }

    fun refreshAdvertisingForProfile() {
        if (adapter?.isEnabled == true && PermissionHelper.hasAdvertise(appContext)) {
            stopAdvertising()
            startAdvertising()
        }
        val p = store.profile.value
        val json = JSONObject()
            .put("nickname", p.nickname)
            .put("color", p.colorIndex)
            .put("emoji", p.emoji)
            .toString().toByteArray(Charsets.UTF_8)
        linksByAddr.values.filter { it.ready && it.sharedKey != null }.forEach { link ->
            scope.launch { sendFrame(link, FrameType.ENC_PROFILE, crypto.encrypt(link.sharedKey!!, json)) }
        }
    }

    fun forceRefreshScan() {
        seedBondedDevices()
        if (!_isScanning.value && adapter?.isEnabled == true && PermissionHelper.hasScan(appContext)) startScan()
        emitNearby()
    }

    private fun startLoops() {
        pruneJob?.cancel()
        pruneJob = scope.launch {
            while (isActive) {
                delay(5000L)
                val now = System.currentTimeMillis()
                var changed = false
                scanMap.entries.removeAll { (_, d) ->
                    val expired = !d.isConnected && !d.isBonded && now - d.lastSeen > 30_000L
                    if (expired) changed = true
                    expired
                }
                seenMeshIds.entries.removeAll { (_, ts) -> now - ts > 600_000L }
                if (changed) emitNearby()
            }
        }
        ttlJob?.cancel()
        ttlJob = scope.launch {
            while (isActive) {
                delay(2000L)
                store.purgeExpiredMessages()
            }
        }
    }

    private fun seedBondedDevices() {
        if (!PermissionHelper.hasConnect(appContext)) return
        val bt = adapter ?: return
        try {
            bt.bondedDevices?.forEach { dev ->
                val resolved = DeviceNameResolver.resolve(dev, null, true)
                val existing = scanMap[dev.address]
                scanMap[dev.address] = NearbyDevice(
                    address = dev.address,
                    displayName = existing?.takeIf { it.isAirChatPeer }?.displayName ?: resolved.displayName,
                    peerId = existing?.peerId,
                    colorIndex = existing?.colorIndex ?: resolved.colorIndex,
                    emoji = existing?.emoji ?: "🎧",
                    rssi = existing?.rssi ?: -60,
                    isAirChatPeer = existing?.isAirChatPeer ?: false,
                    isBonded = true,
                    isConnected = linksByAddr[dev.address]?.ready == true,
                    deviceHint = existing?.takeIf { it.isAirChatPeer }?.deviceHint ?: "Сопряжено • ${resolved.hint}",
                    lastSeen = System.currentTimeMillis()
                )
            }
            emitNearby()
        } catch (_: SecurityException) {}
    }

    private fun startServer() {
        if (gattServer != null || !PermissionHelper.hasConnect(appContext)) return
        try {
            val server = btManager?.openGattServer(appContext, serverCallback) ?: return
            val service = BluetoothGattService(BleConstants.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val rx = BluetoothGattCharacteristic(
                BleConstants.RX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            val tx = BluetoothGattCharacteristic(
                BleConstants.TX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                0
            )
            val cccd = BluetoothGattDescriptor(
                BleConstants.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
            tx.addDescriptor(cccd)
            service.addCharacteristic(rx)
            service.addCharacteristic(tx)
            txChar = tx
            gattServer = server
            server.addService(service)
        } catch (e: Exception) {
            _lastError.value = "GATT Server: ${e.message}"
        }
    }

    private fun startAdvertising() {
        if (!PermissionHelper.hasAdvertise(appContext)) return
        val adv = adapter?.bluetoothLeAdvertiser ?: return
        advertiser = adv
        val p = store.profile.value
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()
        val primary = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .build()
        val scanResp = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceData(
                ParcelUuid(BleConstants.SERVICE_DATA_UUID),
                DeviceNameResolver.encodeAdvPayload(p.colorIndex, p.nickname)
            )
            .build()
        runCatching { adv.startAdvertising(settings, primary, scanResp, advertiseCallback) }
    }

    private fun stopAdvertising() {
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
    }

    private fun startScan() {
        if (_isScanning.value || !PermissionHelper.hasScan(appContext)) return
        val sc = adapter?.bluetoothLeScanner ?: return
        scanner = sc
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
        runCatching {
            sc.startScan(null, settings, scanCallback)
            _isScanning.value = true
        }.onFailure {
            _isScanning.value = false
            _lastError.value = "Сканирование: ${it.message}"
        }
    }

    private fun stopScan() {
        runCatching { scanner?.stopScan(scanCallback) }
        _isScanning.value = false
    }

    fun connectToAddress(address: String) {
        if (!PermissionHelper.hasConnect(appContext)) return
        val existing = linksByAddr[address]
        if (existing != null && existing.ready) return
        val dev = runCatching { adapter?.getRemoteDevice(address) }.getOrNull() ?: return
        _connectingAddresses.value = _connectingAddresses.value + address
        try {
            val link = BleLink(address = address, device = dev, isServer = false)
            linksByAddr[address] = link
            link.gatt = dev.connectGatt(appContext, false, clientCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            linksByAddr.remove(address)
            _connectingAddresses.value = _connectingAddresses.value - address
            _lastError.value = "Ошибка подключения: ${e.message}"
        }
    }

    fun connectToPeerId(peerId: String): Boolean {
        val addr = peerToAddr[peerId]
        if (addr != null && linksByAddr[addr]?.ready == true) return true
        val nearby = scanMap.values.firstOrNull { it.peerId == peerId }
        if (nearby != null) {
            connectToAddress(nearby.address)
            return true
        }
        return false
    }

    fun sendTypingMode(peerId: String, mode: TypingMode) {
        val link = getReadyLink(peerId) ?: return
        val key = link.sharedKey ?: return
        scope.launch {
            val payload = JSONObject().put("mode", mode.name).toString().toByteArray(Charsets.UTF_8)
            sendFrame(link, FrameType.ENC_TYPING, crypto.encrypt(key, payload))
        }
    }

    fun sendReadAck(peerId: String, msgId: String) {
        val link = getReadyLink(peerId)
        val key = link?.sharedKey
        scope.launch {
            if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId).put("status", "READ").toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_ACK, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                store.getPeer(peerId)?.let { relay.sendSealed(it.pubKeyB64, store.profile.value, "ACK", JSONObject().put("msgId", msgId).put("status", "READ")) }
            }
        }
    }

    fun sendWave(peerId: String) {
        val msgId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        store.insertMessage(ChatMessage(msgId, peerId, true, MessageType.WAVE, "👋", timestamp = ts, status = MessageStatus.SENDING))
        scope.launch {
            val link = awaitLink(peerId)
            val key = link?.sharedKey
            val ok = if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId).put("ts", ts).toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_WAVE, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                val p = store.getPeer(peerId)!!
                relay.sendSealed(p.pubKeyB64, store.profile.value, "WAVE", JSONObject().put("msgId", msgId).put("ts", ts))
            } else false
            store.updateMessageStatus(msgId, if (ok) MessageStatus.SENT else MessageStatus.FAILED)
        }
    }

    fun sendReaction(peerId: String, msgId: String, emoji: String) {
        val myId = store.profile.value.peerId
        store.setReaction(msgId, myId, emoji)
        val link = getReadyLink(peerId)
        val key = link?.sharedKey
        val current = store.messages.value[peerId]?.firstOrNull { it.id == msgId }?.reactions?.get(myId) ?: ""
        scope.launch {
            if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId).put("emoji", current).toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_REACTION, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                store.getPeer(peerId)?.let { relay.sendSealed(it.pubKeyB64, store.profile.value, "REACT", JSONObject().put("msgId", msgId).put("emoji", current)) }
            }
        }
    }

    fun sendEdit(peerId: String, msgId: String, newText: String) {
        val clean = newText.trim()
        if (clean.isEmpty()) return
        store.editMessage(msgId, clean)
        val link = getReadyLink(peerId)
        val key = link?.sharedKey
        scope.launch {
            if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId).put("newText", clean).toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_EDIT, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                store.getPeer(peerId)?.let { relay.sendSealed(it.pubKeyB64, store.profile.value, "EDIT", JSONObject().put("msgId", msgId).put("newText", clean)) }
            }
        }
    }

    fun sendDelete(peerId: String, msgId: String) {
        store.deleteMessage(msgId)
        val link = getReadyLink(peerId)
        val key = link?.sharedKey
        scope.launch {
            if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId).toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_DELETE, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                store.getPeer(peerId)?.let { relay.sendSealed(it.pubKeyB64, store.profile.value, "DEL", JSONObject().put("msgId", msgId)) }
            }
        }
    }

    fun sendPin(peerId: String, msgId: String?) {
        store.setPinned(peerId, msgId)
        val link = getReadyLink(peerId)
        val key = link?.sharedKey
        scope.launch {
            if (link != null && key != null) {
                val payload = JSONObject().put("msgId", msgId ?: "").toString().toByteArray(Charsets.UTF_8)
                sendFrame(link, FrameType.ENC_PIN, crypto.encrypt(key, payload))
            } else if (canUseRelayFor(peerId)) {
                store.getPeer(peerId)?.let { relay.sendSealed(it.pubKeyB64, store.profile.value, "PIN", JSONObject().put("msgId", msgId ?: "")) }
            }
        }
    }

    fun sendMeshBroadcast(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val p = store.profile.value
        val msgId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        seenMeshIds[msgId] = ts
        store.insertMeshMessage(MeshMessage(msgId, p.peerId, p.nickname, p.colorIndex, p.emoji, clean, ts, hops = 0, isMine = true))

        val payload = JSONObject()
            .put("id", msgId)
            .put("originId", p.peerId)
            .put("nick", p.nickname)
            .put("color", p.colorIndex)
            .put("emoji", p.emoji)
            .put("text", clean)
            .put("ts", ts)
            .put("ttl", BleConstants.MESH_MAX_HOPS)
            .toString().toByteArray(Charsets.UTF_8)

        linksByAddr.values.filter { it.ready }.forEach { link ->
            scope.launch { sendFrame(link, FrameType.MESH_BROADCAST, payload) }
        }
    }

    fun sendTextMessage(
        peerId: String,
        text: String,
        replyToId: String? = null,
        ttlSec: Int = 0,
        existingMsgId: String? = null
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val msgId = existingMsgId ?: UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val expiresAt = if (ttlSec > 0) ts + ttlSec * 1000L else 0L
        if (existingMsgId == null) {
            store.insertMessage(
                ChatMessage(
                    id = msgId,
                    peerId = peerId,
                    isOutgoing = true,
                    type = MessageType.TEXT,
                    text = clean,
                    timestamp = ts,
                    status = MessageStatus.SENDING,
                    replyToId = replyToId,
                    expiresAt = expiresAt
                )
            )
        } else {
            store.updateMessageStatus(msgId, MessageStatus.SENDING)
        }
        scope.launch {
            val link = awaitLink(peerId)
            val key = link?.sharedKey
            val jsonObj = JSONObject().put("msgId", msgId).put("text", clean).put("ts", ts).put("replyToId", replyToId ?: "").put("ttlSec", ttlSec)
            val ok = if (link != null && key != null) {
                sendFrame(link, FrameType.ENC_TEXT, crypto.encrypt(key, jsonObj.toString().toByteArray(Charsets.UTF_8)))
            } else if (canUseRelayFor(peerId)) {
                val p = store.getPeer(peerId)!!
                relay.sendSealed(p.pubKeyB64, store.profile.value, "TEXT", jsonObj)
            } else false
            store.updateMessageStatus(msgId, if (ok) MessageStatus.SENT else MessageStatus.FAILED)
        }
    }

    fun sendMediaMessage(peerId: String, media: PreparedMedia, replyToId: String? = null, ttlSec: Int = 0) {
        val msgId = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val expiresAt = if (ttlSec > 0) ts + ttlSec * 1000L else 0L
        val type = when {
            media.isVoice -> MessageType.VOICE
            media.isImage -> MessageType.IMAGE
            else -> MessageType.FILE
        }
        store.insertMessage(
            ChatMessage(
                id = msgId,
                peerId = peerId,
                isOutgoing = true,
                type = type,
                text = "",
                filePath = media.file.absolutePath,
                fileName = media.fileName,
                mimeType = media.mimeType,
                fileSize = media.size,
                timestamp = ts,
                status = MessageStatus.SENDING,
                replyToId = replyToId,
                durationMs = media.durationMs,
                waveform = media.waveform,
                expiresAt = expiresAt
            )
        )
        scope.launch {
            val link = awaitLink(peerId)
            val key = link?.sharedKey
            if (link == null || key == null) {
                if (canUseRelayFor(peerId)) {
                    val ok = sendRelayMedia(peerId, media, msgId, ts, replyToId, ttlSec)
                    store.updateMessageStatus(msgId, if (ok) MessageStatus.SENT else MessageStatus.FAILED)
                } else store.updateMessageStatus(msgId, MessageStatus.FAILED)
                return@launch
            }
            updateProgress(msgId, 0.01f)
            val meta = JSONObject()
                .put("msgId", msgId)
                .put("fileId", media.fileId)
                .put("fileName", media.fileName)
                .put("mime", media.mimeType)
                .put("size", media.size)
                .put("isImage", media.isImage)
                .put("isVoice", media.isVoice)
                .put("durationMs", media.durationMs)
                .put("waveform", media.waveform)
                .put("replyToId", replyToId ?: "")
                .put("ttlSec", ttlSec)
                .put("ts", ts)
                .toString().toByteArray(Charsets.UTF_8)
            if (!sendFrame(link, FrameType.ENC_FILE_META, crypto.encrypt(key, meta))) {
                updateProgress(msgId, null)
                store.updateMessageStatus(msgId, MessageStatus.FAILED)
                return@launch
            }

            val idBytes = media.fileId.toByteArray(Charsets.UTF_8)
            val buf = ByteArray(BleConstants.FILE_CHUNK_SIZE)
            var sent = 0L
            var failed = false
            FileInputStream(media.file).use { fis ->
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    val bb = ByteBuffer.allocate(1 + idBytes.size + 4 + n)
                    bb.put(idBytes.size.toByte())
                    bb.put(idBytes)
                    bb.putInt(sent.toInt())
                    bb.put(buf, 0, n)
                    if (!sendFrame(link, FrameType.ENC_FILE_CHUNK, crypto.encrypt(key, bb.array()))) {
                        failed = true
                        break
                    }
                    sent += n
                    updateProgress(msgId, (sent.toFloat() / media.size.coerceAtLeast(1L)).coerceIn(0f, 0.99f))
                }
            }

            if (failed) {
                updateProgress(msgId, null)
                store.updateMessageStatus(msgId, MessageStatus.FAILED)
                return@launch
            }

            val done = JSONObject().put("fileId", media.fileId).put("msgId", msgId).toString().toByteArray(Charsets.UTF_8)
            val ok = sendFrame(link, FrameType.ENC_FILE_DONE, crypto.encrypt(key, done))
            updateProgress(msgId, null)
            store.updateMessageStatus(msgId, if (ok) MessageStatus.SENT else MessageStatus.FAILED)
        }
    }

    private suspend fun awaitLink(peerId: String): BleLink? {
        getReadyLink(peerId)?.let { return it }
        if (!connectToPeerId(peerId)) return null
        repeat(24) {
            delay(250L)
            getReadyLink(peerId)?.let { return it }
        }
        return null
    }

    private fun getReadyLink(peerId: String): BleLink? {
        val addr = peerToAddr[peerId] ?: return null
        val link = linksByAddr[addr] ?: return null
        return if (link.ready && link.sharedKey != null) link else null
    }

    private fun sendHello(link: BleLink) {
        scope.launch {
            val p = store.profile.value
            val json = JSONObject()
                .put("peerId", p.peerId)
                .put("nickname", p.nickname)
                .put("color", p.colorIndex)
                .put("emoji", p.emoji)
                .put("pubKey", crypto.publicKeyB64)
                .put("ver", BleConstants.PROTO_VERSION)
                .toString().toByteArray(Charsets.UTF_8)
            sendFrame(link, FrameType.HELLO, json)
        }
    }

    private suspend fun sendFrame(link: BleLink, type: Byte, payload: ByteArray): Boolean {
        val maxPacket = (link.mtu - 3).coerceIn(20, 509)
        val chunks = BleProtocol.splitIntoChunks(link.nextSeq(), type, payload, maxPacket)
        return link.writeMutex.withLock {
            for (chunk in chunks) {
                val ok = if (link.isServer) notifyChunk(link, chunk) else writeChunk(link, chunk)
                if (!ok) return@withLock false
            }
            true
        }
    }

    private suspend fun writeChunk(link: BleLink, bytes: ByteArray): Boolean {
        val gatt = link.gatt ?: return false
        val rx = link.rxChar ?: return false
        val deferred = CompletableDeferred<Int>()
        link.pendingWrite = deferred
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(rx, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            rx.value = bytes
            rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(rx)
        }
        if (!started) { link.pendingWrite = null; return false }
        val status = withTimeoutOrNull(4000L) { deferred.await() }
        link.pendingWrite = null
        return status == BluetoothGatt.GATT_SUCCESS
    }

    private suspend fun notifyChunk(link: BleLink, bytes: ByteArray): Boolean {
        val server = gattServer ?: return false
        val tx = txChar ?: return false
        val deferred = CompletableDeferred<Int>()
        link.pendingNotify = deferred
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            server.notifyCharacteristicChanged(link.device, tx, false, bytes) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            tx.value = bytes
            @Suppress("DEPRECATION")
            server.notifyCharacteristicChanged(link.device, tx, false)
        }
        if (!started) { link.pendingNotify = null; return false }
        val status = withTimeoutOrNull(4000L) { deferred.await() }
        link.pendingNotify = null
        return status == BluetoothGatt.GATT_SUCCESS
    }

    private fun handleIncomingPacket(link: BleLink, value: ByteArray) {
        val frame = link.reassembler.onChunk(value) ?: return
        scope.launch {
            runCatching {
                when (frame.type) {
                    FrameType.HELLO -> handleHello(link, frame.payload)
                    FrameType.ENC_TEXT -> handleEncText(link, frame.payload)
                    FrameType.ENC_ACK -> handleEncAck(link, frame.payload)
                    FrameType.ENC_PROFILE -> handleEncProfile(link, frame.payload)
                    FrameType.ENC_TYPING -> handleEncTyping(link, frame.payload)
                    FrameType.ENC_FILE_META -> handleEncFileMeta(link, frame.payload)
                    FrameType.ENC_FILE_CHUNK -> handleEncFileChunk(link, frame.payload)
                    FrameType.ENC_FILE_DONE -> handleEncFileDone(link, frame.payload)
                    FrameType.ENC_REACTION -> handleEncReaction(link, frame.payload)
                    FrameType.ENC_EDIT -> handleEncEdit(link, frame.payload)
                    FrameType.ENC_DELETE -> handleEncDelete(link, frame.payload)
                    FrameType.ENC_PIN -> handleEncPin(link, frame.payload)
                    FrameType.ENC_WAVE -> handleEncWave(link, frame.payload)
                    FrameType.MESH_BROADCAST -> handleMeshBroadcast(link, frame.payload)
                    FrameType.PING -> Unit
                }
            }
        }
    }

    private fun handleHello(link: BleLink, payload: ByteArray) {
        val j = JSONObject(String(payload, Charsets.UTF_8))
        val remotePeerId = j.getString("peerId")
        val myPeerId = store.profile.value.peerId
        if (remotePeerId == myPeerId) { closeLink(link); return }

        val prevAddr = peerToAddr[remotePeerId]
        if (prevAddr != null && prevAddr != link.address) {
            val prevLink = linksByAddr[prevAddr]
            if (prevLink != null && prevLink.ready) {
                if (myPeerId > remotePeerId && !link.isServer) { closeLink(link); return }
                else closeLink(prevLink)
            }
        }

        val pubKey = j.getString("pubKey")
        val nick = j.optString("nickname", "AirChat User").trim().ifEmpty { "AirChat User" }
        val color = j.optInt("color", 0)
        val emoji = j.optString("emoji", "⚡")
        link.peerId = remotePeerId
        link.sharedKey = crypto.deriveSharedKey(pubKey)
        peerToAddr[remotePeerId] = link.address
        store.upsertPeer(Peer(remotePeerId, nick, color, emoji, pubKey, crypto.safetyCode(pubKey), System.currentTimeMillis()))

        val cur = scanMap[link.address]
        scanMap[link.address] = NearbyDevice(
            address = link.address,
            displayName = nick,
            peerId = remotePeerId,
            colorIndex = color,
            emoji = emoji,
            rssi = cur?.rssi ?: -50,
            isAirChatPeer = true,
            isBonded = cur?.isBonded ?: false,
            isConnected = true,
            deviceHint = "Подключён • E2E 🔒",
            lastSeen = System.currentTimeMillis()
        )
        emitConnected()
        emitNearby()
    }

    private fun handleEncText(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val msgId = j.getString("msgId")
        val text = j.getString("text")
        val ts = j.optLong("ts", System.currentTimeMillis())
        val replyToId = j.optString("replyToId", "").ifEmpty { null }
        val ttlSec = j.optInt("ttlSec", 0)
        val expiresAt = if (ttlSec > 0) System.currentTimeMillis() + ttlSec * 1000L else 0L

        val msg = ChatMessage(msgId, pid, false, MessageType.TEXT, text, timestamp = ts, status = MessageStatus.DELIVERED, replyToId = replyToId, expiresAt = expiresAt)
        store.insertMessage(msg, markUnread = true)
        onIncomingMessage?.invoke(msg, store.getPeer(pid)?.nickname ?: "AirChat")
        sendAck(link, key, msgId, "DELIVERED")
    }

    private fun handleEncWave(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val msgId = j.optString("msgId", UUID.randomUUID().toString())
        val ts = j.optLong("ts", System.currentTimeMillis())
        val msg = ChatMessage(msgId, pid, false, MessageType.WAVE, "👋", timestamp = ts, status = MessageStatus.DELIVERED)
        store.insertMessage(msg, markUnread = true)
        val name = store.getPeer(pid)?.nickname ?: "AirChat"
        onWaveReceived?.invoke(pid, name)
        sendAck(link, key, msgId, "DELIVERED")
    }

    private fun handleEncAck(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val msgId = j.getString("msgId")
        val status = runCatching { MessageStatus.valueOf(j.getString("status")) }.getOrDefault(MessageStatus.DELIVERED)
        if (status == MessageStatus.READ) store.markOutgoingReadUpTo(pid, msgId)
        else store.updateMessageStatus(msgId, MessageStatus.DELIVERED)
    }

    private fun handleEncReaction(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        store.setReaction(j.getString("msgId"), pid, j.optString("emoji", ""))
    }

    private fun handleEncEdit(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        store.editMessage(j.getString("msgId"), j.getString("newText"))
    }

    private fun handleEncDelete(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        store.deleteMessage(j.getString("msgId"))
    }

    private fun handleEncPin(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val id = j.optString("msgId", "").ifEmpty { null }
        store.setPinned(pid, id)
    }

    private fun handleMeshBroadcast(fromLink: BleLink, payload: ByteArray) {
        val j = JSONObject(String(payload, Charsets.UTF_8))
        val id = j.getString("id")
        val now = System.currentTimeMillis()
        if (seenMeshIds.putIfAbsent(id, now) != null) return

        val originId = j.getString("originId")
        val ttl = j.optInt("ttl", 1)
        val hops = (BleConstants.MESH_MAX_HOPS - ttl).coerceAtLeast(0)
        val msg = MeshMessage(
            id = id,
            originId = originId,
            nickname = j.optString("nick", "AirChat"),
            colorIndex = j.optInt("color", 0),
            emoji = j.optString("emoji", "⚡"),
            text = j.getString("text"),
            timestamp = j.optLong("ts", now),
            hops = hops,
            isMine = originId == store.profile.value.peerId
        )
        store.insertMeshMessage(msg)
        if (!msg.isMine) onMeshReceived?.invoke(msg)

        if (ttl > 1) {
            j.put("ttl", ttl - 1)
            val relayBytes = j.toString().toByteArray(Charsets.UTF_8)
            linksByAddr.values.filter { it.ready && it.address != fromLink.address }.forEach { other ->
                scope.launch { sendFrame(other, FrameType.MESH_BROADCAST, relayBytes) }
            }
        }
    }

    private fun handleEncProfile(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val existing = store.getPeer(pid) ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val nick = j.optString("nickname", existing.nickname).trim().ifEmpty { existing.nickname }
        val color = j.optInt("color", existing.colorIndex)
        val emoji = j.optString("emoji", existing.emoji)
        store.upsertPeer(existing.copy(nickname = nick, colorIndex = color, emoji = emoji, lastSeen = System.currentTimeMillis()))
        scanMap[link.address]?.let {
            scanMap[link.address] = it.copy(displayName = nick, colorIndex = color, emoji = emoji, lastSeen = System.currentTimeMillis())
            emitNearby()
        }
    }

    private fun handleEncTyping(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val mode = runCatching {
            TypingMode.valueOf(JSONObject(String(plain, Charsets.UTF_8)).optString("mode", "OFF"))
        }.getOrDefault(TypingMode.OFF)
        typingJobs.remove(pid)?.cancel()
        if (mode != TypingMode.OFF) {
            _typingModes.value = _typingModes.value + (pid to mode)
            typingJobs[pid] = scope.launch {
                delay(4500L)
                _typingModes.value = _typingModes.value - pid
            }
        } else {
            _typingModes.value = _typingModes.value - pid
        }
    }

    private fun handleEncFileMeta(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val size = j.getLong("size")
        if (size <= 0 || size > BleConstants.MAX_FILE_BYTES) return
        val fileId = j.getString("fileId")
        val msgId = j.getString("msgId")
        val fileName = store.sanitizeFileName(j.getString("fileName"))
        val mime = j.optString("mime", "application/octet-stream")
        val isImage = j.optBoolean("isImage", false)
        val isVoice = j.optBoolean("isVoice", false)
        val durationMs = j.optLong("durationMs", 0L)
        val waveform = j.optString("waveform", "")
        val replyToId = j.optString("replyToId", "").ifEmpty { null }
        val ttlSec = j.optInt("ttlSec", 0)
        val expiresAt = if (ttlSec > 0) System.currentTimeMillis() + ttlSec * 1000L else 0L
        val ts = j.optLong("ts", System.currentTimeMillis())
        val outFile = store.createIncomingFile(fileId, fileName)
        if (outFile.exists()) outFile.delete()
        incomingFiles[fileId] = IncomingFileState(msgId, pid, outFile, fileName, mime, size, isImage, isVoice, durationMs, waveform, replyToId, expiresAt, ts)
        updateProgress(msgId, 0.01f)
        val type = when { isVoice -> MessageType.VOICE; isImage -> MessageType.IMAGE; else -> MessageType.FILE }
        store.insertMessage(
            ChatMessage(msgId, pid, false, type, "", outFile.absolutePath, fileName, mime, size, ts, MessageStatus.SENDING, replyToId, durationMs = durationMs, waveform = waveform, expiresAt = expiresAt),
            markUnread = false
        )
    }

    private fun handleEncFileChunk(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val bb = ByteBuffer.wrap(plain)
        if (bb.remaining() < 6) return
        val idLen = bb.get().toInt() and 0xFF
        if (bb.remaining() < idLen + 4) return
        val idBytes = ByteArray(idLen)
        bb.get(idBytes)
        val fileId = String(idBytes, Charsets.UTF_8)
        val offset = bb.int.toLong()
        val state = incomingFiles[fileId] ?: return
        val data = ByteArray(bb.remaining())
        bb.get(data)
        if (offset < 0L || offset + data.size > state.expectedSize + 1024L) return

        RandomAccessFile(state.file, "rw").use { raf ->
            raf.seek(offset)
            raf.write(data)
        }
        state.receivedBytes = maxOf(state.receivedBytes, offset + data.size)
        updateProgress(state.msgId, (state.receivedBytes.toFloat() / state.expectedSize).coerceIn(0f, 0.99f))
    }

    private fun handleEncFileDone(link: BleLink, payload: ByteArray) {
        val key = link.sharedKey ?: return
        val pid = link.peerId ?: return
        val plain = crypto.decrypt(key, payload) ?: return
        val j = JSONObject(String(plain, Charsets.UTF_8))
        val fileId = j.getString("fileId")
        val state = incomingFiles.remove(fileId) ?: return
        updateProgress(state.msgId, null)
        val type = when { state.isVoice -> MessageType.VOICE; state.isImage -> MessageType.IMAGE; else -> MessageType.FILE }
        val msg = ChatMessage(state.msgId, pid, false, type, "", state.file.absolutePath, state.fileName, state.mimeType, state.file.length(), state.timestamp, MessageStatus.DELIVERED, state.replyToId, durationMs = state.durationMs, waveform = state.waveform, expiresAt = state.expiresAt)
        store.insertMessage(msg, markUnread = true)
        onIncomingMessage?.invoke(msg, store.getPeer(pid)?.nickname ?: "AirChat")
        sendAck(link, key, state.msgId, "DELIVERED")
    }

    private fun sendAck(link: BleLink, key: ByteArray, msgId: String, status: String) {
        val ack = JSONObject().put("msgId", msgId).put("status", status).toString().toByteArray(Charsets.UTF_8)
        scope.launch { sendFrame(link, FrameType.ENC_ACK, crypto.encrypt(key, ack)) }
    }

    private fun updateProgress(msgId: String, value: Float?) {
        val next = _transferProgress.value.toMutableMap()
        if (value == null) next.remove(msgId) else next[msgId] = value
        _transferProgress.value = next
    }

    private fun closeLink(link: BleLink) {
        linksByAddr.remove(link.address, link)
        link.peerId?.let { pid ->
            if (peerToAddr[pid] == link.address) peerToAddr.remove(pid)
            _typingModes.value = _typingModes.value - pid
        }
        link.pendingWrite?.cancel()
        link.pendingDesc?.cancel()
        link.pendingNotify?.cancel()
        link.reassembler.clear()
        runCatching { link.gatt?.close() }
        _connectingAddresses.value = _connectingAddresses.value - link.address
        scanMap[link.address]?.let {
            scanMap[link.address] = it.copy(isConnected = false, deviceHint = if (it.isAirChatPeer) "AirChat BT • в сети" else it.deviceHint)
        }
        emitConnected()
        emitNearby()
    }

    private fun emitConnected() {
        _connectedPeerIds.value = linksByAddr.values.filter { it.ready && it.peerId != null }.mapNotNull { it.peerId }.toSet()
    }

    private fun emitNearby() {
        _nearbyDevices.value = scanMap.values.sortedWith(
            compareByDescending<NearbyDevice> { it.isConnected }
                .thenByDescending { it.isAirChatPeer }
                .thenByDescending { it.rssi }
        )
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            _lastError.value = "BLE-раздача не запустилась (код $errorCode)"
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result ?: return
            val dev = result.device ?: return
            val resolved = DeviceNameResolver.resolve(dev, result.scanRecord, PermissionHelper.hasConnect(appContext))
            val existing = scanMap[dev.address]
            val keepAirChat = resolved.isAirChat || (existing?.isAirChatPeer == true)
            val connected = linksByAddr[dev.address]?.ready == true
            val newItem = NearbyDevice(
                address = dev.address,
                displayName = if (resolved.isAirChat) resolved.displayName else existing?.takeIf { it.isAirChatPeer }?.displayName ?: resolved.displayName,
                peerId = existing?.peerId,
                colorIndex = if (resolved.isAirChat) resolved.colorIndex else existing?.takeIf { it.isAirChatPeer }?.colorIndex ?: resolved.colorIndex,
                emoji = existing?.emoji ?: if (keepAirChat) "⚡" else "📡",
                rssi = result.rssi,
                isAirChatPeer = keepAirChat,
                isBonded = existing?.isBonded ?: (try { dev.bondState == BluetoothDevice.BOND_BONDED } catch (_: SecurityException) { false }),
                isConnected = connected,
                deviceHint = when { connected -> "Подключён • E2E 🔒"; keepAirChat -> "AirChat BT • в сети"; else -> resolved.hint },
                lastSeen = System.currentTimeMillis()
            )
            scanMap[dev.address] = newItem
            emitNearby()
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            _lastError.value = "Ошибка сканирования BLE (код $errorCode)"
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            if (status == BluetoothGatt.GATT_SUCCESS) startAdvertising()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                linksByAddr.putIfAbsent(device.address, BleLink(device.address, device, isServer = true))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                linksByAddr[device.address]?.let { if (it.isServer) closeLink(it) }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            linksByAddr[device.address]?.mtu = mtu
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        }

        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
            if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val link = linksByAddr[device.address] ?: return
            if (descriptor.uuid == BleConstants.CCCD_UUID && value != null && value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                link.ready = true
                sendHello(link)
            }
        }

        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
            if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (characteristic.uuid == BleConstants.RX_CHAR_UUID && value != null) {
                val link = linksByAddr.getOrPut(device.address) { BleLink(device.address, device, isServer = true) }
                handleIncomingPacket(link, value)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            linksByAddr[device.address]?.pendingNotify?.complete(status)
        }
    }

    private val clientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val addr = gatt.device.address
            val link = linksByAddr[addr] ?: return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                retryCounts.remove(addr)
                _connectingAddresses.value = _connectingAddresses.value - addr
                gatt.requestMtu(512)
                scope.launch {
                    delay(1500L)
                    if (link.servicesTriggered.compareAndSet(false, true)) runCatching { gatt.discoverServices() }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                closeLink(link)
                if (status == 133 && (retryCounts[addr] ?: 0) < 1) {
                    retryCounts[addr] = (retryCounts[addr] ?: 0) + 1
                    scope.launch { delay(600L); connectToAddress(addr) }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            val link = linksByAddr[gatt.device.address] ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) link.mtu = mtu
            if (link.servicesTriggered.compareAndSet(false, true)) runCatching { gatt.discoverServices() }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val link = linksByAddr[gatt.device.address] ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) { closeLink(link); return }
            val service = gatt.getService(BleConstants.SERVICE_UUID) ?: run {
                _lastError.value = "На этом устройстве не запущен AirChat BT"
                closeLink(link); return
            }
            val rx = service.getCharacteristic(BleConstants.RX_CHAR_UUID)
            val tx = service.getCharacteristic(BleConstants.TX_CHAR_UUID)
            if (rx == null || tx == null) { closeLink(link); return }
            link.rxChar = rx
            gatt.setCharacteristicNotification(tx, true)
            val cccd = tx.getDescriptor(BleConstants.CCCD_UUID) ?: run {
                link.ready = true; sendHello(link); return
            }
            scope.launch {
                val deferred = CompletableDeferred<Int>()
                link.pendingDesc = deferred
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION") cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION") gatt.writeDescriptor(cccd)
                }
                if (started) withTimeoutOrNull(4000L) { deferred.await() }
                link.pendingDesc = null
                link.ready = true
                sendHello(link)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            linksByAddr[gatt.device.address]?.pendingDesc?.complete(status)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            linksByAddr[gatt.device.address]?.pendingWrite?.complete(status)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == BleConstants.TX_CHAR_UUID) {
                linksByAddr[gatt.device.address]?.let { handleIncomingPacket(it, value) }
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == BleConstants.TX_CHAR_UUID) {
                characteristic.value?.let { data -> linksByAddr[gatt.device.address]?.let { handleIncomingPacket(it, data) } }
            }
        }
    }

    companion object {
        @Volatile private var INSTANCE: BleManager? = null
        fun getInstance(context: Context): BleManager =
            INSTANCE ?: synchronized(this) { INSTANCE ?: BleManager(context).also { INSTANCE = it } }
    }
}
