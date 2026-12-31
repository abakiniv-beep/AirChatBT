package com.airchat.bt.crypto

import android.content.Context
import android.util.Base64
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
            } catch (_: Exception) {
            }
        }
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), rng)
        val generated = kpg.generateKeyPair()
        prefs.edit()
            .putString("ec_priv", Base64.encodeToString(generated.private.encoded, Base64.NO_WRAP))
            .putString("ec_pub", Base64.encodeToString(generated.public.encoded, Base64.NO_WRAP))
            .apply()
        return generated
    }

    fun deriveSharedKey(remotePubKeyB64: String): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val remotePub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(remotePubKeyB64, Base64.NO_WRAP)))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(keyPair.private)
        ka.doPhase(remotePub, true)
        val secret = ka.generateSecret()
        return MessageDigest.getInstance("SHA-256").digest(secret)
    }

    fun safetyCode(remotePubKeyB64: String): String {
        return try {
            val local = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
            val pair = listOf(local, remotePubKeyB64).sorted().joinToString(":")
            val hash = MessageDigest.getInstance("SHA-256").digest(pair.toByteArray(Charsets.UTF_8))
            val hex = hash.take(8).joinToString("") { "%02X".format(it) }
            hex.chunked(4).joinToString("-")
        } catch (_: Exception) {
            "0000-0000-0000-0000"
        }
    }

    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return iv + ct
    }

    fun decrypt(key: ByteArray, payload: ByteArray): ByteArray? {
        if (payload.size < 28) return null
        return try {
            val iv = payload.copyOfRange(0, 12)
            val ct = payload.copyOfRange(12, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } catch (_: Exception) {
            null
        }
    }
}
