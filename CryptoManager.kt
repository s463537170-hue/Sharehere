package com.airlink.share.security

import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class CryptoManager {

    private val keyPair: KeyPair = generateEcKeyPair()
    private val secureRandom = SecureRandom()

    val publicKeyBase64: String
        get() = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)

    val publicKeyFingerprint: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyPair.public.encoded)
        digest.take(4).joinToString(":") { "%02X".format(it) }
    }

    private fun generateEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    fun deriveSessionKey(peerPublicKeyBase64: String): SecretKey {
        val peerBytes = Base64.decode(peerPublicKeyBase64, Base64.NO_WRAP)
        val keyFactory = KeyFactory.getInstance("EC")
        val peerPublicKey: PublicKey = keyFactory.generatePublic(X509EncodedKeySpec(peerBytes))

        val keyAgreement = KeyAgreement.getInstance("ECDH")
        keyAgreement.init(keyPair.private)
        keyAgreement.doPhase(peerPublicKey, true)
        val sharedSecret = keyAgreement.generateSecret()

        val mac = Mac.getInstance("HmacSHA256")
        val salt = "AIRLINK_V1_SESSION_KEY".toByteArray(Charsets.UTF_8)
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(sharedSecret)
        return SecretKeySpec(prk.copyOf(32), "AES")
    }

    fun fingerprintOf(peerPublicKeyBase64: String): String {
        return try {
            val bytes = Base64.decode(peerPublicKeyBase64, Base64.NO_WRAP)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            digest.take(4).joinToString(":") { "%02X".format(it) }
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }

    fun encrypt(key: SecretKey, plainBytes: ByteArray): ByteArray {
        val iv = ByteArray(12)
        secureRandom.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherText = cipher.doFinal(plainBytes)
        return iv + cipherText
    }

    fun decrypt(key: SecretKey, ivPlusCipherText: ByteArray): ByteArray {
        require(ivPlusCipherText.size > 12) { "Encrypted payload too short" }
        val iv = ivPlusCipherText.copyOfRange(0, 12)
        val cipherText = ivPlusCipherText.copyOfRange(12, ivPlusCipherText.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherText)
    }
}
