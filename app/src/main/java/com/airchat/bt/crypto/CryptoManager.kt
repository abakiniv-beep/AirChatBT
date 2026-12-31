package com.airchat.bt.crypto

import android.content.Context
import android.util.Base64
import com.airchat.bt.data.UserProfile
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class InviteContact(
    val peerId: String,
    val nickname: String,
    val colorIndex: Int,
    val emoji: String,
    val pubKeyB64: String
)

class CryptoManager(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("airchat_crypto", Context.MODE_PRIVATE)
    private val rng = SecureRandom()
    val keyPair: KeyPair = loadOrGenerateKeyPair()

    val publicKeyB64: String
        get() = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)

    private fun loadOrGenerateKeyPair(): KeyPair {
        val privB64 = prefs.getString("ec_priv", null)
        val pubB64 = prefs.getString("ec_pub", null)
        if (privB64 != null && pubB64 != null) {
            try {
                val kf = KeyFactory.getInstance("EC")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)))
                val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)))
                return KeyPair(pub, priv)
            } catch (_: Exception) {}
        }
        val generated = generateEphemeralKeyPair()
        prefs.edit()
            .putString("ec_priv", Base64.encodeToString(generated.private.encoded, Base64.NO_WRAP))
            .putString("ec_pub", Base64.encodeToString(generated.public.encoded, Base64.NO_WRAP))
            .apply()
        return generated
    }

    private fun generateEphemeralKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), rng)
        return kpg.generateKeyPair()
    }

    fun randomAesKey(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }

    fun deriveSharedKey(remotePubKeyB64: String): ByteArray = deriveWithPrivate(keyPair.private, remotePubKeyB64)

    private fun deriveWithPrivate(priv: java.security.PrivateKey, remotePubKeyB64: String): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val remotePub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(remotePubKeyB64, Base64.NO_WRAP)))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(remotePub, true)
        return MessageDigest.getInstance("SHA-256").digest(ka.generateSecret())
    }

    // Sealed Sender: ephemeral ECDH + AES-256-GCM so relay sees zero sender metadata
    fun sealFor(recipientPubKeyB64: String, plain: ByteArray): Pair<String, String> {
        val ephem = generateEphemeralKeyPair()
        val key = deriveWithPrivate(ephem.private, recipientPubKeyB64)
        val ct = encrypt(key, plain)
        val ephemB64 = Base64.encodeToString(ephem.public.encoded, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        return ephemB64 to ctB64
    }

    fun unseal(ephemPubB64: String, ctB64: String): ByteArray? = runCatching {
        val key = deriveSharedKey(ephemPubB64)
        val ct = Base64.decode(ctB64, Base64.NO_WRAP)
        decrypt(key, ct)
    }.getOrNull()

    fun inboxTopicFor(pubKeyB64: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest("ac4_inbox:$pubKeyB64".toByteArray(Charsets.UTF_8))
        return "ac4_" + hash.joinToString("") { "%02x".format(it) }.take(26)
    }

    fun myInboxTopic(): String = inboxTopicFor(publicKeyB64)

    fun safetyCode(remotePubKeyB64: String): String = runCatching {
        val pair = listOf(publicKeyB64, remotePubKeyB64).sorted().joinToString(":")
        val hash = MessageDigest.getInstance("SHA-256").digest(pair.toByteArray(Charsets.UTF_8))
        hash.take(8).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
    }.getOrDefault("0000-0000-0000-0000")

    fun buildInviteCode(profile: UserProfile): String {
        val j = JSONObject()
            .put("id", profile.peerId)
            .put("n", profile.nickname)
            .put("c", profile.colorIndex)
            .put("e", profile.emoji)
            .put("k", publicKeyB64)
        val encoded = Base64.encodeToString(j.toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "airchat://$encoded"
    }

    fun parseInviteCode(raw: String): InviteContact? = runCatching {
        val clean = raw.trim().removePrefix("airchat://").trim()
        if (clean.isEmpty()) return null
        val jsonStr = String(Base64.decode(clean, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
        val j = JSONObject(jsonStr)
        val pub = j.getString("k")
        if (pub.length < 40) return null
        InviteContact(
            peerId = j.getString("id"),
            nickname = j.optString("n", "AirChat User").trim().ifEmpty { "AirChat User" },
            colorIndex = j.optInt("c", 0),
            emoji = j.optString("e", "⚡"),
            pubKeyB64 = pub
        )
    }.getOrNull()

    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    fun decrypt(key: ByteArray, payload: ByteArray): ByteArray? {
        if (payload.size < 28) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
            cipher.doFinal(payload.copyOfRange(12, payload.size))
        }.getOrNull()
    }
}
