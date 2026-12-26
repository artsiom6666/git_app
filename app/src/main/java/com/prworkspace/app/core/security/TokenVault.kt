package com.prworkspace.app.core.security

import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.data.local.CredentialDao
import com.prworkspace.app.data.local.WorkspaceCredentialEntity
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenVault @Inject constructor(
    private val credentialDao: CredentialDao,
    private val cipher: TokenCipher,
) {
    suspend fun saveToken(workspaceId: String, token: CharArray) {
        require(workspaceId.isNotBlank()) { "Workspace ID required" }
        require(token.isNotEmpty()) { "Token cannot be empty" }
        Redactor.registerSecret(String(token))
        val encrypted = cipher.encrypt(token)
        credentialDao.upsert(
            WorkspaceCredentialEntity(
                workspaceId = workspaceId,
                iv = encrypted.iv,
                ciphertext = encrypted.ciphertext,
            )
        )
    }

    suspend fun hasToken(workspaceId: String): Boolean = credentialDao.exists(workspaceId)

    suspend fun <T> withToken(workspaceId: String, block: suspend (String) -> T): T {
        val entity = credentialDao.get(workspaceId)
            ?: throw IllegalStateException("Stored credential missing for this workspace — use Replace token.")
        val chars = cipher.decrypt(EncryptedToken(entity.iv, entity.ciphertext))
        try {
            val token = String(chars)
            Redactor.registerSecret(token)
            return block(token)
        } finally {
            chars.fill('\u0000')
        }
    }

    suspend fun getTokenOnce(workspaceId: String): String? {
        val entity = credentialDao.get(workspaceId) ?: return null
        val chars = cipher.decrypt(EncryptedToken(entity.iv, entity.ciphertext))
        return try {
            val s = String(chars)
            Redactor.registerSecret(s)
            s
        } finally {
            chars.fill('\u0000')
        }
    }

    suspend fun deleteToken(workspaceId: String) {
        credentialDao.delete(workspaceId)
    }

    companion object {
        fun charArrayToBytes(chars: CharArray): ByteArray {
            val byteBuffer = StandardCharsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(chars))
            val out = ByteArray(byteBuffer.remaining())
            byteBuffer.get(out)
            if (byteBuffer.hasArray()) byteBuffer.array().fill(0)
            return out
        }
    }
}
