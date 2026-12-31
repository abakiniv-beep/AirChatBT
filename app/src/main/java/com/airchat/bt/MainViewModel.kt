package com.airchat.bt

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.airchat.bt.ble.BleManager
import com.airchat.bt.ble.PermissionHelper
import com.airchat.bt.data.*
import com.airchat.bt.media.VoicePlayer
import com.airchat.bt.media.VoiceRecorder
import com.airchat.bt.service.MessengerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val store = LocalStore.getInstance(app)
    private val ble = BleManager.getInstance(app)
    val voiceRecorder = VoiceRecorder(app)
    val voicePlayer = VoicePlayer()

    val profile: StateFlow<UserProfile> = store.profile
    val settings: StateFlow<AppSettings> = store.settings
    val peers: StateFlow<List<Peer>> = store.peers
    val messages: StateFlow<Map<String, List<ChatMessage>>> = store.messages
    val meshMessages: StateFlow<List<MeshMessage>> = store.meshMessages

    val nearbyDevices: StateFlow<List<NearbyDevice>> = ble.nearbyDevices
    val connectedPeerIds: StateFlow<Set<String>> = ble.connectedPeerIds
    val connectingAddresses: StateFlow<Set<String>> = ble.connectingAddresses
    val typingModes: StateFlow<Map<String, TypingMode>> = ble.typingModes
    val transferProgress: StateFlow<Map<String, Float>> = ble.transferProgress
    val bluetoothEnabled: StateFlow<Boolean> = ble.bluetoothEnabled
    val isScanning: StateFlow<Boolean> = ble.isScanning
    val relayOnline: StateFlow<Boolean> = ble.relayOnline

    private val _selectedPeerId = MutableStateFlow<String?>(null)
    val selectedPeerId: StateFlow<String?> = _selectedPeerId.asStateFlow()

    private val _permissionsGranted = MutableStateFlow(PermissionHelper.hasAllCore(app))
    val permissionsGranted: StateFlow<Boolean> = _permissionsGranted.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var pendingOpenAddress: String? = null

    init {
        ble.startRelayIfEnabled()
        viewModelScope.launch {
            ble.lastError.filterNotNull().collect { err -> _toastMessage.value = err; ble.clearError() }
        }
        viewModelScope.launch {
            ble.nearbyDevices.collect { list ->
                val targetAddr = pendingOpenAddress ?: return@collect
                val match = list.firstOrNull { it.address == targetAddr }
                if (match != null && match.isConnected && match.peerId != null) {
                    pendingOpenAddress = null
                    openChat(match.peerId)
                }
            }
        }
    }

    fun consumeToast() { _toastMessage.value = null }
    fun postToast(msg: String) { _toastMessage.value = msg }

    fun onPermissionsUpdated() {
        val granted = PermissionHelper.hasAllCore(app)
        _permissionsGranted.value = granted
        ble.refreshBluetoothState()
        if (granted) { MessengerService.start(app); ble.startAll() }
    }

    fun refreshScan() {
        ble.refreshBluetoothState()
        if (!PermissionHelper.hasAllCore(app)) return
        MessengerService.start(app)
        ble.forceRefreshScan()
    }

    fun saveProfile(nickname: String, colorIndex: Int, emoji: String) {
        store.saveProfile(nickname, colorIndex, emoji)
        ble.refreshAdvertisingForProfile()
    }

    fun updateTheme(accent: ThemeAccent) = store.updateTheme(accent)
    fun updateWallpaper(wp: ChatWallpaper) = store.updateWallpaper(wp)
    fun updateDefaultTtl(sec: Int) = store.updateDefaultTtl(sec)
    fun setRelayEnabled(enabled: Boolean) { store.updateRelayEnabled(enabled); ble.startRelayIfEnabled() }
    fun setRelayUrl(url: String) { store.updateRelayUrl(url); ble.startRelayIfEnabled(); _toastMessage.value = "Сервер обновлён" }
    fun myInviteCode(): String = ble.myInviteCode()
    fun addContactByInvite(raw: String): Boolean {
        val res = ble.addContactByInvite(raw)
        res.onSuccess { peer -> _toastMessage.value = "Добавлен: ${peer.nickname}"; openChat(peer.peerId) }
            .onFailure { e -> _toastMessage.value = e.message ?: "Неверный код" }
        return res.isSuccess
    }
    fun setPin(pin: String?) {
        store.setPin(pin)
        _toastMessage.value = if (pin.isNullOrBlank()) "PIN-код отключён" else "PIN-код установлен"
    }
    fun verifyPin(pin: String): Boolean = store.verifyPin(pin)
    fun wipeAll() {
        voicePlayer.stop()
        voiceRecorder.cancel()
        store.wipeAllData()
        _selectedPeerId.value = null
        MessengerService.activePeerId = null
        _toastMessage.value = "Все чаты и файлы удалены"
    }

    fun onDeviceClicked(device: NearbyDevice) {
        if (!device.isAirChatPeer) {
            _toastMessage.value = "На «${device.displayName}» не запущен AirChat BT"
            return
        }
        if (device.isConnected && device.peerId != null) { openChat(device.peerId); return }
        pendingOpenAddress = device.address
        ble.connectToAddress(device.address)
        _toastMessage.value = "Подключаемся к ${device.displayName}…"
    }

    fun openChat(peerId: String) {
        _selectedPeerId.value = peerId
        MessengerService.activePeerId = peerId
        val readIds = store.markConversationRead(peerId)
        readIds.lastOrNull()?.let { ble.sendReadAck(peerId, it) }
        ble.connectToPeerId(peerId)
    }

    fun closeChat() {
        voicePlayer.stop()
        voiceRecorder.cancel()
        _selectedPeerId.value?.let { ble.sendTypingMode(it, TypingMode.OFF) }
        _selectedPeerId.value = null
        MessengerService.activePeerId = null
    }

    fun setActiveTab(tab: Int) { MessengerService.activeTab = tab }

    fun sendText(peerId: String, text: String, replyToId: String?, ttlSec: Int) =
        ble.sendTextMessage(peerId, text, replyToId = replyToId, ttlSec = ttlSec)

    fun sendWave(peerId: String) = ble.sendWave(peerId)
    fun sendReaction(peerId: String, msgId: String, emoji: String) = ble.sendReaction(peerId, msgId, emoji)
    fun sendEdit(peerId: String, msgId: String, newText: String) = ble.sendEdit(peerId, msgId, newText)
    fun sendDelete(peerId: String, msgId: String) = ble.sendDelete(peerId, msgId)
    fun sendPin(peerId: String, msgId: String?) = ble.sendPin(peerId, msgId)
    fun sendTypingMode(peerId: String, mode: TypingMode) = ble.sendTypingMode(peerId, mode)
    fun sendMesh(text: String) = ble.sendMeshBroadcast(text)
    fun clearMesh() = store.clearMesh()

    fun startVoice(peerId: String) {
        if (!PermissionHelper.hasAudio(app)) { _toastMessage.value = "Нужно разрешение на микрофон"; return }
        val ok = voiceRecorder.start(store.createVoiceFile())
        if (ok) ble.sendTypingMode(peerId, TypingMode.VOICE)
        else _toastMessage.value = "Не удалось запустить запись"
    }

    fun finishVoice(peerId: String, replyToId: String?, ttlSec: Int) {
        ble.sendTypingMode(peerId, TypingMode.OFF)
        val rec = voiceRecorder.finish() ?: run { _toastMessage.value = "Слишком короткое голосовое"; return }
        val media = store.wrapVoiceMedia(rec.file, rec.durationMs, rec.waveform)
        ble.sendMediaMessage(peerId, media, replyToId = replyToId, ttlSec = ttlSec)
    }

    fun cancelVoice(peerId: String) {
        ble.sendTypingMode(peerId, TypingMode.OFF)
        voiceRecorder.cancel()
    }

    fun retryMessage(msg: ChatMessage) {
        if (msg.type == MessageType.TEXT) ble.sendTextMessage(msg.peerId, msg.text, replyToId = msg.replyToId, existingMsgId = msg.id)
        else _toastMessage.value = "Отправь файл/голосовое заново"
    }

    fun reconnectPeer(peerId: String) {
        val started = ble.connectToPeerId(peerId)
        _toastMessage.value = if (started) "Переподключение…" else "Собеседник вне зоны Bluetooth"
    }

    fun sendMedia(peerId: String, uri: Uri, forceImage: Boolean, replyToId: String?, ttlSec: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            store.prepareOutgoingMedia(uri, forceImage)
                .onSuccess { media -> ble.sendMediaMessage(peerId, media, replyToId = replyToId, ttlSec = ttlSec) }
                .onFailure { e -> _toastMessage.value = e.message ?: "Не удалось подготовить файл" }
        }
    }

    fun clearChat(peerId: String) {
        store.clearChat(peerId)
        _toastMessage.value = "История очищена"
    }

    override fun onCleared() {
        voicePlayer.stop()
        voiceRecorder.cancel()
        super.onCleared()
    }
}
