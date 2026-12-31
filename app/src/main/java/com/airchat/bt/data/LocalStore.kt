package com.airchat.bt.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

data class PreparedMedia(
    val fileId: String,
    val file: File,
    val fileName: String,
    val mimeType: String,
    val size: Long,
    val isImage: Boolean,
    val isVoice: Boolean = false,
    val durationMs: Long = 0L,
    val waveform: String = ""
)

class LocalStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("airchat_profile", Context.MODE_PRIVATE)
    private val dbHelper = ChatDbHelper(appContext)
    val mediaDir: File = File(appContext.filesDir, "media").apply { mkdirs() }

    private val _profile = MutableStateFlow(loadProfile())
    val profile: StateFlow<UserProfile> = _profile.asStateFlow()

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    private val _meshMessages = MutableStateFlow<List<MeshMessage>>(emptyList())
    val meshMessages: StateFlow<List<MeshMessage>> = _meshMessages.asStateFlow()

    init {
        refreshAll()
    }

    private fun loadProfile(): UserProfile {
        var peerId = prefs.getString("peer_id", null)
        if (peerId.isNullOrBlank()) {
            peerId = UUID.randomUUID().toString()
            prefs.edit().putString("peer_id", peerId).apply()
        }
        return UserProfile(
            peerId = peerId,
            nickname = prefs.getString("nickname", "Пользователь") ?: "Пользователь",
            colorIndex = prefs.getInt("color_index", 0).coerceIn(0, AvatarPalette.lastIndex),
            emoji = prefs.getString("emoji", "⚡") ?: "⚡",
            configured = prefs.getBoolean("configured", false)
        )
    }

    fun saveProfile(nickname: String, colorIndex: Int, emoji: String): UserProfile {
        val cleanNick = nickname.trim().take(24).ifEmpty { "Пользователь" }
        val cleanColor = colorIndex.coerceIn(0, AvatarPalette.lastIndex)
        prefs.edit()
            .putString("nickname", cleanNick)
            .putInt("color_index", cleanColor)
            .putString("emoji", emoji)
            .putBoolean("configured", true)
            .apply()
        return loadProfile().also { _profile.value = it }
    }

    private fun loadSettings(): AppSettings {
        val themeName = prefs.getString("theme_accent", ThemeAccent.TEAL.name)
        val wallName = prefs.getString("chat_wallpaper", ChatWallpaper.DOTS.name)
        return AppSettings(
            theme = runCatching { ThemeAccent.valueOf(themeName ?: "") }.getOrDefault(ThemeAccent.TEAL),
            wallpaper = runCatching { ChatWallpaper.valueOf(wallName ?: "") }.getOrDefault(ChatWallpaper.DOTS),
            pinHash = prefs.getString("pin_hash", null),
            defaultTtlSec = prefs.getInt("default_ttl", 0),
            relayEnabled = prefs.getBoolean("relay_enabled", true),
            relayUrl = prefs.getString("relay_url", "https://ntfy.sh") ?: "https://ntfy.sh"
        )
    }

    fun updateTheme(accent: ThemeAccent) {
        prefs.edit().putString("theme_accent", accent.name).apply()
        _settings.value = loadSettings()
    }

    fun updateWallpaper(wallpaper: ChatWallpaper) {
        prefs.edit().putString("chat_wallpaper", wallpaper.name).apply()
        _settings.value = loadSettings()
    }

    fun updateDefaultTtl(ttlSec: Int) {
        prefs.edit().putInt("default_ttl", ttlSec).apply()
        _settings.value = loadSettings()
    }

    fun updateRelayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("relay_enabled", enabled).apply()
        _settings.value = loadSettings()
    }

    fun updateRelayUrl(url: String) {
        val clean = url.trim().trimEnd('/').ifEmpty { "https://ntfy.sh" }
        prefs.edit().putString("relay_url", clean).apply()
        _settings.value = loadSettings()
    }

    fun setPin(pin: String?) {
        if (pin.isNullOrBlank()) {
            prefs.edit().remove("pin_hash").apply()
        } else {
            prefs.edit().putString("pin_hash", hashPin(pin)).apply()
        }
        _settings.value = loadSettings()
    }

    fun verifyPin(pin: String): Boolean {
        val saved = _settings.value.pinHash ?: return true
        return saved == hashPin(pin)
    }

    private fun hashPin(pin: String): String {
        val salt = "airchat_bt_salt_v3:$pin".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(salt).joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun upsertPeer(peer: Peer) {
        val cv = ContentValues().apply {
            put("peer_id", peer.peerId)
            put("nickname", peer.nickname)
            put("color_index", peer.colorIndex)
            put("emoji", peer.emoji)
            put("pub_key", peer.pubKeyB64)
            put("safety_code", peer.safetyCode)
            put("last_seen", peer.lastSeen)
        }
        dbHelper.writableDatabase.insertWithOnConflict("peers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        refreshPeersLocked()
    }

    @Synchronized
    fun insertMessage(msg: ChatMessage, markUnread: Boolean = false) {
        val cv = ContentValues().apply {
            put("id", msg.id)
            put("peer_id", msg.peerId)
            put("is_outgoing", if (msg.isOutgoing) 1 else 0)
            put("type", msg.type.name)
            put("text", msg.text)
            put("file_path", msg.filePath)
            put("file_name", msg.fileName)
            put("mime_type", msg.mimeType)
            put("file_size", msg.fileSize)
            put("timestamp", msg.timestamp)
            put("status", msg.status.name)
            put("is_read", if (markUnread && !msg.isOutgoing) 0 else 1)
            put("reply_to_id", msg.replyToId)
            put("reactions_json", encodeReactions(msg.reactions))
            put("is_edited", if (msg.isEdited) 1 else 0)
            put("is_deleted", if (msg.isDeleted) 1 else 0)
            put("duration_ms", msg.durationMs)
            put("waveform", msg.waveform)
            put("expires_at", msg.expiresAt)
            put("is_pinned", if (msg.isPinned) 1 else 0)
        }
        dbHelper.writableDatabase.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        refreshPeerMessagesLocked(msg.peerId)
        refreshPeersLocked()
    }

    @Synchronized
    fun updateMessageStatus(msgId: String, status: MessageStatus) {
        val peerId = findPeerIdForMessageLocked(msgId) ?: return
        val cv = ContentValues().apply { put("status", status.name) }
        dbHelper.writableDatabase.update("messages", cv, "id = ?", arrayOf(msgId))
        refreshPeerMessagesLocked(peerId)
    }

    @Synchronized
    fun markOutgoingReadUpTo(peerId: String, msgId: String) {
        val db = dbHelper.writableDatabase
        val ts = db.rawQuery("SELECT timestamp FROM messages WHERE id = ? LIMIT 1", arrayOf(msgId))
            .use { c -> if (c.moveToFirst()) c.getLong(0) else Long.MAX_VALUE }
        val cv = ContentValues().apply { put("status", MessageStatus.READ.name) }
        db.update(
            "messages",
            cv,
            "peer_id = ? AND is_outgoing = 1 AND timestamp <= ? AND status != ?",
            arrayOf(peerId, ts.toString(), MessageStatus.FAILED.name)
        )
        refreshPeerMessagesLocked(peerId)
    }

    @Synchronized
    fun setReaction(msgId: String, actorId: String, emoji: String) {
        val peerId = findPeerIdForMessageLocked(msgId) ?: return
        val msg = _messages.value[peerId]?.firstOrNull { it.id == msgId } ?: return
        val next = msg.reactions.toMutableMap()
        if (emoji.isEmpty() || next[actorId] == emoji) next.remove(actorId) else next[actorId] = emoji
        val cv = ContentValues().apply { put("reactions_json", encodeReactions(next)) }
        dbHelper.writableDatabase.update("messages", cv, "id = ?", arrayOf(msgId))
        refreshPeerMessagesLocked(peerId)
    }

    @Synchronized
    fun editMessage(msgId: String, newText: String) {
        val peerId = findPeerIdForMessageLocked(msgId) ?: return
        val cv = ContentValues().apply {
            put("text", newText)
            put("is_edited", 1)
        }
        dbHelper.writableDatabase.update("messages", cv, "id = ?", arrayOf(msgId))
        refreshPeerMessagesLocked(peerId)
        refreshPeersLocked()
    }

    @Synchronized
    fun deleteMessage(msgId: String) {
        val peerId = findPeerIdForMessageLocked(msgId) ?: return
        val msg = _messages.value[peerId]?.firstOrNull { it.id == msgId }
        msg?.filePath?.let { runCatching { File(it).delete() } }
        val cv = ContentValues().apply {
            put("text", "")
            put("file_path", null as String?)
            put("is_deleted", 1)
            put("is_pinned", 0)
            put("reactions_json", "{}")
        }
        dbHelper.writableDatabase.update("messages", cv, "id = ?", arrayOf(msgId))
        refreshPeerMessagesLocked(peerId)
        refreshPeersLocked()
    }

    @Synchronized
    fun setPinned(peerId: String, msgId: String?) {
        val db = dbHelper.writableDatabase
        val clear = ContentValues().apply { put("is_pinned", 0) }
        db.update("messages", clear, "peer_id = ?", arrayOf(peerId))
        if (!msgId.isNullOrEmpty()) {
            val pin = ContentValues().apply { put("is_pinned", 1) }
            db.update("messages", pin, "id = ? AND peer_id = ?", arrayOf(msgId, peerId))
        }
        refreshPeerMessagesLocked(peerId)
    }

    @Synchronized
    fun markConversationRead(peerId: String): List<String> {
        val db = dbHelper.writableDatabase
        val unreadIds = mutableListOf<String>()
        db.rawQuery(
            "SELECT id FROM messages WHERE peer_id = ? AND is_outgoing = 0 AND is_read = 0",
            arrayOf(peerId)
        ).use { c ->
            while (c.moveToNext()) unreadIds.add(c.getString(0))
        }
        if (unreadIds.isNotEmpty()) {
            val cv = ContentValues().apply { put("is_read", 1) }
            db.update("messages", cv, "peer_id = ? AND is_read = 0", arrayOf(peerId))
            refreshPeersLocked()
        }
        return unreadIds
    }

    @Synchronized
    fun purgeExpiredMessages() {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        val affectedPeers = mutableSetOf<String>()
        db.rawQuery(
            "SELECT id, peer_id, file_path FROM messages WHERE expires_at > 0 AND expires_at <= ?",
            arrayOf(now.toString())
        ).use { c ->
            while (c.moveToNext()) {
                affectedPeers.add(c.getString(1))
                c.getString(2)?.let { runCatching { File(it).delete() } }
            }
        }
        if (affectedPeers.isNotEmpty()) {
            db.delete("messages", "expires_at > 0 AND expires_at <= ?", arrayOf(now.toString()))
            affectedPeers.forEach { refreshPeerMessagesLocked(it) }
            refreshPeersLocked()
        }
    }

    @Synchronized
    fun insertMeshMessage(msg: MeshMessage) {
        val cv = ContentValues().apply {
            put("id", msg.id)
            put("origin_id", msg.originId)
            put("nickname", msg.nickname)
            put("color_index", msg.colorIndex)
            put("emoji", msg.emoji)
            put("text", msg.text)
            put("ts", msg.timestamp)
            put("hops", msg.hops)
            put("is_mine", if (msg.isMine) 1 else 0)
        }
        dbHelper.writableDatabase.insertWithOnConflict("mesh_messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        refreshMeshLocked()
    }

    @Synchronized
    fun clearMesh() {
        dbHelper.writableDatabase.delete("mesh_messages", null, null)
        refreshMeshLocked()
    }

    @Synchronized
    fun clearChat(peerId: String) {
        val db = dbHelper.writableDatabase
        db.rawQuery("SELECT file_path FROM messages WHERE peer_id = ?", arrayOf(peerId)).use { c ->
            while (c.moveToNext()) c.getString(0)?.let { runCatching { File(it).delete() } }
        }
        db.delete("messages", "peer_id = ?", arrayOf(peerId))
        refreshPeerMessagesLocked(peerId)
        refreshPeersLocked()
    }

    @Synchronized
    fun wipeAllData() {
        val db = dbHelper.writableDatabase
        db.delete("messages", null, null)
        db.delete("peers", null, null)
        db.delete("mesh_messages", null, null)
        mediaDir.listFiles()?.forEach { runCatching { it.delete() } }
        _messages.value = emptyMap()
        _peers.value = emptyList()
        _meshMessages.value = emptyList()
    }

    @Synchronized
    fun getPeer(peerId: String): Peer? = _peers.value.firstOrNull { it.peerId == peerId }

    @Synchronized
    private fun refreshAll() {
        val db = dbHelper.readableDatabase
        val allMsgs = HashMap<String, MutableList<ChatMessage>>()
        db.rawQuery("SELECT * FROM messages ORDER BY timestamp ASC", null).use { c ->
            while (c.moveToNext()) {
                val m = readMessage(c)
                allMsgs.getOrPut(m.peerId) { mutableListOf() }.add(m)
            }
        }
        _messages.value = allMsgs
        refreshPeersLocked()
        refreshMeshLocked()
    }

    private fun refreshPeerMessagesLocked(peerId: String) {
        val list = mutableListOf<ChatMessage>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE peer_id = ? ORDER BY timestamp ASC",
            arrayOf(peerId)
        ).use { c ->
            while (c.moveToNext()) list.add(readMessage(c))
        }
        val next = _messages.value.toMutableMap()
        next[peerId] = list
        _messages.value = next
    }

    private fun refreshMeshLocked() {
        val list = mutableListOf<MeshMessage>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT * FROM mesh_messages ORDER BY ts ASC LIMIT 200",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    MeshMessage(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        originId = c.getString(c.getColumnIndexOrThrow("origin_id")),
                        nickname = c.getString(c.getColumnIndexOrThrow("nickname")),
                        colorIndex = c.getInt(c.getColumnIndexOrThrow("color_index")),
                        emoji = c.getString(c.getColumnIndexOrThrow("emoji")),
                        text = c.getString(c.getColumnIndexOrThrow("text")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("ts")),
                        hops = c.getInt(c.getColumnIndexOrThrow("hops")),
                        isMine = c.getInt(c.getColumnIndexOrThrow("is_mine")) == 1
                    )
                )
            }
        }
        _meshMessages.value = list
    }

    private fun refreshPeersLocked() {
        val db = dbHelper.readableDatabase
        val msgMap = _messages.value
        val peersList = mutableListOf<Peer>()
        db.rawQuery("SELECT * FROM peers", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(c.getColumnIndexOrThrow("peer_id"))
                val unread = db.rawQuery(
                    "SELECT COUNT(*) FROM messages WHERE peer_id = ? AND is_outgoing = 0 AND is_read = 0 AND is_deleted = 0",
                    arrayOf(id)
                ).use { uc -> if (uc.moveToFirst()) uc.getInt(0) else 0 }
                val last = msgMap[id]?.lastOrNull()
                val preview = when {
                    last == null -> ""
                    last.isDeleted -> "Сообщение удалено"
                    last.type == MessageType.IMAGE -> if (last.isOutgoing) "Вы: 📷 Фото" else "📷 Фото"
                    last.type == MessageType.VOICE -> if (last.isOutgoing) "Вы: 🎤 Голосовое" else "🎤 Голосовое"
                    last.type == MessageType.WAVE -> if (last.isOutgoing) "Вы помахали 👋" else "Помахал(а) вам 👋"
                    last.type == MessageType.FILE -> {
                        val fn = last.fileName ?: "Файл"
                        if (last.isOutgoing) "Вы: 📎 $fn" else "📎 $fn"
                    }
                    else -> if (last.isOutgoing) "Вы: ${last.text}" else last.text
                }
                peersList.add(
                    Peer(
                        peerId = id,
                        nickname = c.getString(c.getColumnIndexOrThrow("nickname")),
                        colorIndex = c.getInt(c.getColumnIndexOrThrow("color_index")),
                        emoji = c.getString(c.getColumnIndexOrThrow("emoji")),
                        pubKeyB64 = c.getString(c.getColumnIndexOrThrow("pub_key")),
                        safetyCode = c.getString(c.getColumnIndexOrThrow("safety_code")),
                        lastSeen = c.getLong(c.getColumnIndexOrThrow("last_seen")),
                        unreadCount = unread,
                        lastMessage = preview,
                        lastMessageTime = last?.timestamp ?: 0L
                    )
                )
            }
        }
        _peers.value = peersList.sortedByDescending { maxOf(it.lastMessageTime, it.lastSeen) }
    }

    private fun findPeerIdForMessageLocked(msgId: String): String? =
        dbHelper.readableDatabase.rawQuery(
            "SELECT peer_id FROM messages WHERE id = ? LIMIT 1",
            arrayOf(msgId)
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    private fun encodeReactions(map: Map<String, String>): String {
        val j = JSONObject()
        map.forEach { (k, v) -> j.put(k, v) }
        return j.toString()
    }

    private fun decodeReactions(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val j = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = j.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = j.getString(k)
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun readMessage(c: Cursor): ChatMessage = ChatMessage(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        peerId = c.getString(c.getColumnIndexOrThrow("peer_id")),
        isOutgoing = c.getInt(c.getColumnIndexOrThrow("is_outgoing")) == 1,
        type = runCatching { MessageType.valueOf(c.getString(c.getColumnIndexOrThrow("type"))) }.getOrDefault(MessageType.TEXT),
        text = c.getString(c.getColumnIndexOrThrow("text")) ?: "",
        filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
        fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
        mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
        fileSize = c.getLong(c.getColumnIndexOrThrow("file_size")),
        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
        status = runCatching { MessageStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))) }.getOrDefault(MessageStatus.SENT),
        replyToId = c.getString(c.getColumnIndexOrThrow("reply_to_id")),
        reactions = decodeReactions(c.getString(c.getColumnIndexOrThrow("reactions_json"))),
        isEdited = c.getInt(c.getColumnIndexOrThrow("is_edited")) == 1,
        isDeleted = c.getInt(c.getColumnIndexOrThrow("is_deleted")) == 1,
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        waveform = c.getString(c.getColumnIndexOrThrow("waveform")) ?: "",
        expiresAt = c.getLong(c.getColumnIndexOrThrow("expires_at")),
        isPinned = c.getInt(c.getColumnIndexOrThrow("is_pinned")) == 1
    )

    fun sanitizeFileName(raw: String): String =
        File(raw).name.replace(Regex("[^a-zA-Zа-яА-ЯёЁ0-9._-]"), "_").take(64).ifEmpty { "file.bin" }

    fun createIncomingFile(fileId: String, fileName: String): File =
        File(mediaDir, "${sanitizeFileName(fileId)}_${sanitizeFileName(fileName)}")

    fun createVoiceFile(): File =
        File(mediaDir, "voice_${UUID.randomUUID().toString().replace("-", "").take(12)}.m4a")

    fun wrapVoiceMedia(file: File, durationMs: Long, waveform: String): PreparedMedia {
        val fileId = UUID.randomUUID().toString().replace("-", "").take(16)
        val outFile = File(mediaDir, "${fileId}_voice.m4a")
        if (!file.renameTo(outFile)) {
            file.copyTo(outFile, overwrite = true)
            file.delete()
        }
        return PreparedMedia(fileId, outFile, "voice.m4a", "audio/mp4", outFile.length(), isImage = false, isVoice = true, durationMs = durationMs, waveform = waveform)
    }

    fun prepareOutgoingMedia(uri: Uri, forceImage: Boolean): Result<PreparedMedia> = runCatching {
        val resolver = appContext.contentResolver
        val mime = resolver.getType(uri) ?: if (forceImage) "image/jpeg" else "application/octet-stream"
        val isImage = forceImage || mime.startsWith("image/")
        val rawName = queryDisplayName(uri) ?: if (isImage) "photo_${System.currentTimeMillis()}.jpg" else "file_${System.currentTimeMillis()}"
        val fileId = UUID.randomUUID().toString().replace("-", "").take(16)

        if (isImage) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxDim = 1024
            var sample = 1
            while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: error("Не удалось прочитать изображение")
            val scale = minOf(1f, maxDim.toFloat() / maxOf(decoded.width, decoded.height).coerceAtLeast(1))
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
            } else decoded
            val safeName = sanitizeFileName(rawName).substringBeforeLast('.') + ".jpg"
            val outFile = File(mediaDir, "${fileId}_$safeName")
            FileOutputStream(outFile).use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, 72, fos) }
            if (bmp !== decoded) bmp.recycle()
            decoded.recycle()
            if (outFile.length() > BleConstants.MAX_FILE_BYTES) error("Фото слишком большое даже после сжатия")
            PreparedMedia(fileId, outFile, safeName, "image/jpeg", outFile.length(), true)
        } else {
            val safeName = sanitizeFileName(rawName)
            val outFile = File(mediaDir, "${fileId}_$safeName")
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > BleConstants.MAX_FILE_BYTES) {
                            outFile.delete()
                            error("Файл больше 5 МБ (ограничение BLE)")
                        }
                        output.write(buf, 0, n)
                    }
                }
            } ?: error("Не удалось открыть файл")
            PreparedMedia(fileId, outFile, safeName, mime, outFile.length(), false)
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private class ChatDbHelper(context: Context) : SQLiteOpenHelper(context, "airchat.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS peers(peer_id TEXT PRIMARY KEY, nickname TEXT NOT NULL, color_index INTEGER NOT NULL, emoji TEXT NOT NULL, pub_key TEXT NOT NULL, safety_code TEXT NOT NULL, last_seen INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS messages(id TEXT PRIMARY KEY, peer_id TEXT NOT NULL, is_outgoing INTEGER NOT NULL, type TEXT NOT NULL, text TEXT, file_path TEXT, file_name TEXT, mime_type TEXT, file_size INTEGER NOT NULL, timestamp INTEGER NOT NULL, status TEXT NOT NULL, is_read INTEGER NOT NULL, reply_to_id TEXT, reactions_json TEXT DEFAULT '{}', is_edited INTEGER DEFAULT 0, is_deleted INTEGER DEFAULT 0, duration_ms INTEGER DEFAULT 0, waveform TEXT DEFAULT '', expires_at INTEGER DEFAULT 0, is_pinned INTEGER DEFAULT 0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_peer_time ON messages(peer_id, timestamp)")
            db.execSQL("CREATE TABLE IF NOT EXISTS mesh_messages(id TEXT PRIMARY KEY, origin_id TEXT NOT NULL, nickname TEXT NOT NULL, color_index INTEGER NOT NULL, emoji TEXT NOT NULL, text TEXT NOT NULL, ts INTEGER NOT NULL, hops INTEGER NOT NULL, is_mine INTEGER NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            val alters = listOf(
                "ALTER TABLE messages ADD COLUMN reply_to_id TEXT",
                "ALTER TABLE messages ADD COLUMN reactions_json TEXT DEFAULT '{}'",
                "ALTER TABLE messages ADD COLUMN is_edited INTEGER DEFAULT 0",
                "ALTER TABLE messages ADD COLUMN is_deleted INTEGER DEFAULT 0",
                "ALTER TABLE messages ADD COLUMN duration_ms INTEGER DEFAULT 0",
                "ALTER TABLE messages ADD COLUMN waveform TEXT DEFAULT ''",
                "ALTER TABLE messages ADD COLUMN expires_at INTEGER DEFAULT 0",
                "ALTER TABLE messages ADD COLUMN is_pinned INTEGER DEFAULT 0"
            )
            alters.forEach { sql -> try { db.execSQL(sql) } catch (_: Exception) {} }
            onCreate(db)
        }
    }

    companion object {
        @Volatile private var INSTANCE: LocalStore? = null
        fun getInstance(context: Context): LocalStore =
            INSTANCE ?: synchronized(this) { INSTANCE ?: LocalStore(context).also { INSTANCE = it } }
    }
}
