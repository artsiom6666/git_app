package com.prworkspace.app.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EncryptedToken(val iv: ByteArray, val ciphertext: ByteArray) {
    fun toStorageString(): String =
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ciphertext, Base64.NO_WRAP)

    override fun equals(other: Any?): Boolean =
        other is EncryptedToken && iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)

    override fun hashCode(): Int = 31 * iv.contentHashCode() + ciphertext.contentHashCode()

    companion object {
        fun fromStorageString(value: String): EncryptedToken {
            val parts = value.split(':', limit = 2)
            require(parts.size == 2) { "Invalid encrypted token payload" }
            return EncryptedToken(Base64.decode(parts[0], Base64.NO_WRAP), Base64.decode(parts[1], Base64.NO_WRAP))
        }
    }
}

interface TokenCipher {
    fun encrypt(plaintext: CharArray): EncryptedToken
    fun decrypt(payload: EncryptedToken): CharArray
}

/** AES-256/GCM encryption backed by a non-exportable Android Keystore key. */
class KeystoreTokenCipher : TokenCipher {
    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    }

    private fun secretKey(): SecretKey {
        synchronized(this) {
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }

    override fun encrypt(plaintext: CharArray): EncryptedToken {
        val bytes = plaintext.joinToString("").toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val iv = cipher.iv ?: error("Keystore cipher did not provide an IV")
            val cipherText = cipher.doFinal(bytes)
            return EncryptedToken(iv, cipherText)
        } finally {
            bytes.fill(0)
        }
    }

    override fun decrypt(payload: EncryptedToken): CharArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, payload.iv))
        val plainBytes = cipher.doFinal(payload.ciphertext)
        try {
            return String(plainBytes, Charsets.UTF_8).toCharArray()
        } finally {
            plainBytes.fill(0)
        }
    }

    companion object {
        private const val KEY_ALIAS = "pr_workspace_token_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
