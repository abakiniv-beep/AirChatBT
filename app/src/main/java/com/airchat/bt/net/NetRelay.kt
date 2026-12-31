package com.airchat.bt.net

import android.content.Context
import android.util.Base64
import com.airchat.bt.crypto.CryptoManager
import com.airchat.bt.data.UserProfile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class RelayEnvelope(
    val senderPeerId: String,
    val senderNick: String,
    val senderColor: Int,
    val senderEmoji: String,
    val senderPubKey: String,
    val type: String,
    val body: JSONObject
)

class NetRelay(context: Context, private val crypto: CryptoManager) {
    private val prefs = context.applicationContext.getSharedPreferences("airchat_relay", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seenIds = ConcurrentHashMap<String, Long>()

    private var listenJob: Job? = null
    @Volatile private var activeConn: HttpURLConnection? = null
    @Volatile private var currentBaseUrl: String = "https://ntfy.sh"

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    var onEnvelope: ((RelayEnvelope) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun start(baseUrl: String) {
        val clean = normalizeBaseUrl(baseUrl)
        if (clean == null) { onError?.invoke("Неверный адрес relay-сервера"); return }
        if (listenJob?.isActive == true && currentBaseUrl == clean) return
        stop()
        currentBaseUrl = clean
        listenJob = scope.launch {
            var backoffMs = 1500L
            while (isActive) {
                try {
                    streamLoop(clean)
                    backoffMs = 1500L
                } catch (_: CancellationException) {
                    break
                } catch (_: Exception) {
                    _isConnected.value = false
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2L).coerceAtMost(25_000L)
                }
            }
            _isConnected.value = false
        }
    }

    fun stop() {
        listenJob?.cancel()
        listenJob = null
        _isConnected.value = false
        val conn = activeConn
        activeConn = null
        if (conn != null) {
            scope.launch { runCatching { conn.disconnect() } }
        }
    }

    private suspend fun streamLoop(baseUrl: String) {
        val topic = crypto.myInboxTopic()
        val lastSec = prefs.getLong("since_$topic", 0L)
        val sinceParam = if (lastSec > 0L) lastSec.toString() else "12h"
        val url = URL("$baseUrl/$topic/json?since=$sinceParam")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 0
            setRequestProperty("Accept", "application/x-ndjson")
        }
        activeConn = conn
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            _isConnected.value = true
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
                while (currentCoroutineContext().isActive) {
                    val line = br.readLine() ?: break
                    if (line.isBlank()) continue
                    handleStreamLine(topic, line)
                }
            }
        } finally {
            _isConnected.value = false
            activeConn = null
            runCatching { conn.disconnect() }
        }
    }

    private fun handleStreamLine(topic: String, line: String) {
        runCatching {
            val outer = JSONObject(line)
            if (outer.optString("event") != "message") return
            val id = outer.optString("id", "")
            val t = outer.optLong("time", 0L)
            if (t > 0L) {
                val prev = prefs.getLong("since_$topic", 0L)
                if (t > prev) prefs.edit().putLong("since_$topic", t).apply()
            }
            val now = System.currentTimeMillis()
            seenIds.entries.removeAll { now - it.value > 86_400_000L }
            if (id.isNotEmpty() && seenIds.putIfAbsent(id, now) != null) return

            val msgText = outer.optString("message", "")
            if (msgText.isBlank()) return
            val sealed = JSONObject(msgText)
            val ephem = sealed.optString("e", "")
            val data = sealed.optString("d", "")
            if (ephem.isEmpty() || data.isEmpty()) return

            val plain = crypto.unseal(ephem, data) ?: return
            val inner = JSONObject(String(plain, Charsets.UTF_8))
            val env = RelayEnvelope(
                senderPeerId = inner.getString("sp"),
                senderNick = inner.optString("sn", "AirChat"),
                senderColor = inner.optInt("sc", 0),
                senderEmoji = inner.optString("se", "⚡"),
                senderPubKey = inner.getString("sk"),
                type = inner.getString("t"),
                body = inner.optJSONObject("b") ?: JSONObject()
            )
            onEnvelope?.invoke(env)
        }
    }

    suspend fun sendSealed(
        recipientPubKeyB64: String,
        myProfile: UserProfile,
        type: String,
        body: JSONObject
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val inner = JSONObject()
                .put("sp", myProfile.peerId)
                .put("sn", myProfile.nickname)
                .put("sc", myProfile.colorIndex)
                .put("se", myProfile.emoji)
                .put("sk", crypto.publicKeyB64)
                .put("t", type)
                .put("b", body)
            val (ephem, ct) = crypto.sealFor(recipientPubKeyB64, inner.toString().toByteArray(Charsets.UTF_8))
            val payload = JSONObject().put("e", ephem).put("d", ct).toString().toByteArray(Charsets.UTF_8)
            val topic = crypto.inboxTopicFor(recipientPubKeyB64)
            val url = URL("$currentBaseUrl/$topic")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 15_000
                doOutput = true
                setFixedLengthStreamingMode(payload.size)
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                setRequestProperty("Cache", "yes")
            }
            try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                if (code == 429) {
                    onError?.invoke("Лимит relay (подожди немного)")
                    return@runCatching false
                }
                code in 200..299
            } finally {
                runCatching { conn.disconnect() }
            }
        }.getOrDefault(false)
    }

    // Uploads AES-256-GCM encrypted bytes to an opaque throwaway topic; returns (downloadUrl, keyB64)
    suspend fun uploadEncryptedBlob(rawBytes: ByteArray): Pair<String, String>? = withContext(Dispatchers.IO) {
        runCatching {
            val key = crypto.randomAesKey()
            val enc = crypto.encrypt(key, rawBytes)
            if (enc.size > 2 * 1024 * 1024) {
                onError?.invoke("Через интернет файл до 2 МБ")
                return@runCatching null
            }
            val blobTopic = "ac4b_" + UUID.randomUUID().toString().replace("-", "")
            val url = URL("$currentBaseUrl/$blobTopic")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setFixedLengthStreamingMode(enc.size)
                setRequestProperty("Filename", "blob.bin")
            }
            try {
                conn.outputStream.use { it.write(enc) }
                if (conn.responseCode !in 200..299) return@runCatching null
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val dlUrl = JSONObject(resp).optJSONObject("attachment")?.optString("url", "") ?: ""
                if (dlUrl.isEmpty()) return@runCatching null
                dlUrl to Base64.encodeToString(key, Base64.NO_WRAP)
            } finally {
                runCatching { conn.disconnect() }
            }
        }.getOrNull()
    }

    suspend fun downloadEncryptedBlob(dlUrl: String, keyB64: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val key = Base64.decode(keyB64, Base64.NO_WRAP)
            val conn = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val enc = conn.inputStream.use { it.readBytes() }
                crypto.decrypt(key, enc)
            } finally {
                runCatching { conn.disconnect() }
            }
        }.getOrNull()
    }

    private fun normalizeBaseUrl(raw: String): String? {
        val clean = raw.trim().trimEnd('/')
        return if (clean.startsWith("https://") || clean.startsWith("http://")) clean else null
    }
}
