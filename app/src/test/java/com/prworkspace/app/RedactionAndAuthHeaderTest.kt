package com.prworkspace.app

import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.common.toOperationState
import com.prworkspace.app.data.remote.ProviderHosts
import com.prworkspace.app.data.remote.SafeAuthInterceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactionAndAuthHeaderTest {
    @After
    fun cleanup() {
        Redactor.clearRegisteredSecretsForTests()
    }

    @Test
    fun `redacts bearer basic github bitbucket tokens and query params`() {
        val input = """
            Authorization: Bearer ghp_1234567890abcdefghijklmno
            other: basic dGVzdDpzZWNyZXQ=
            pat: github_pat_11ABCDEFGHIJ_0123456789abcdefghijklmnopqrstuvwxyz
            bb: ATATT3xFfGF0abcdEFGH1234567890_abcd
            url: https://api.github.com/repos?access_token=supersecret123&per_page=10
            userinfo: https://user:password123@example.com/repo
        """.trimIndent()
        val redacted = Redactor.redact(input)
        assertFalse(redacted.contains("ghp_1234567890"))
        assertFalse(redacted.contains("dGVzdDpzZWNyZXQ"))
        assertFalse(redacted.contains("github_pat_11ABCD"))
        assertFalse(redacted.contains("ATATT3xFfGF0"))
        assertFalse(redacted.contains("supersecret123"))
        assertFalse(redacted.contains("password123"))
        assertTrue(redacted.contains("per_page=10"))
    }

    @Test
    fun `registered secrets redacted inside provider error bodies and safeUrl strips query`() {
        val secret = "customOpaqueToken987654321"
        Redactor.registerSecret(secret)
        val ex = ProviderException.fromHttp(401, """{"message":"Bad credentials for $secret"}""", emptyMap(), "github")
        assertNotNull(ex)
        assertFalse(ex.message!!.contains(secret))

        val safe = Redactor.safeUrl("https://api.bitbucket.org/2.0/repositories/ws?pagelen=50&access_token=$secret&page=2")
        assertFalse(safe.contains(secret))
        assertFalse(safe.contains("access_token"))
        assertTrue(safe.contains("pagelen=50"))
        assertTrue(safe.contains("page=2"))
    }

    @Test
    fun `SafeAuthInterceptor attaches Bearer only to allowlisted https hosts`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            server.enqueue(MockResponse().setBody("ok"))

            val token = "ghp_supersecrettoken123456"
            // allowHttpForTests=true simulates test loopback; allowedHosts = 127.0.0.1 -> token attached
            val clientAllowed = OkHttpClient.Builder()
                .addInterceptor(
                    SafeAuthInterceptor(
                        allowedHosts = setOf("127.0.0.1", "localhost"),
                        tokenProvider = { token },
                        authPrefix = "Bearer",
                        allowHttpForTests = true,
                    )
                )
                .build()
            clientAllowed.newCall(Request.Builder().url(server.url("/test")).build()).execute().close()
            val req1 = server.takeRequest()
            assertEquals("Bearer $token", req1.getHeader("Authorization"))

            // Client whose allowlist only has api.github.com -> MockWebServer host 127.0.0.1 NOT allowlisted -> no token!
            val clientDisallowed = OkHttpClient.Builder()
                .addInterceptor(
                    SafeAuthInterceptor(
                        allowedHosts = setOf("api.github.com"),
                        tokenProvider = { token },
                        authPrefix = "Bearer",
                        allowHttpForTests = true,
                    )
                )
                .build()
            clientDisallowed.newCall(Request.Builder().url(server.url("/other-host")).build()).execute().close()
            val req2 = server.takeRequest()
            assertNull(req2.getHeader("Authorization"))
        }
    }

    @Test
    fun `SafeAuthInterceptor refuses cleartext token sending in production mode`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val token = "ghp_cleartextShouldNotSend"
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    SafeAuthInterceptor(
                        allowedHosts = setOf("127.0.0.1", "localhost"),
                        tokenProvider = { token },
                        allowHttpForTests = false, // production-like: refuses HTTP!
                    )
                )
                .build()
            client.newCall(Request.Builder().url(server.url("/http")).build()).execute().close()
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `Bitbucket Basic header construction and header injection mode`() {
        val value = ProviderHosts.basicHeaderValue("dev@example.com", "apiToken123")
        assertTrue(value.startsWith("Basic "))
        val decoded = String(java.util.Base64.getDecoder().decode(value.removePrefix("Basic ")))
        assertEquals("dev@example.com:apiToken123", decoded)

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    SafeAuthInterceptor(
                        allowedHosts = setOf("127.0.0.1", "localhost"),
                        tokenProvider = { value },
                        authPrefix = "",
                        allowBasicBase64Token = true,
                        allowHttpForTests = true,
                    )
                )
                .build()
            client.newCall(Request.Builder().url(server.url("/2.0/user")).build()).execute().close()
            assertEquals(value, server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `operation state machine maps HTTP errors to expected states`() {
        assertTrue(ProviderException.fromHttp(401, "{}").toOperationState() is OperationState.PermissionError)
        assertTrue(ProviderException.fromHttp(403, "{\"message\":\"SAML SSO required\"}").toOperationState() is OperationState.PermissionError)
        assertTrue(ProviderException.fromHttp(429, "slow down", mapOf("Retry-After" to listOf("5"))).toOperationState() is OperationState.RetryableError)
        assertTrue(ProviderException.ConflictException("Head branch was modified. Review and try again.").toOperationState(isMutation = true) is OperationState.StaleHead)
        assertTrue(ProviderException.NotMergeableException("Pull request is not mergeable: merge conflicts").toOperationState(isMutation = true) is OperationState.Conflicted)
        assertTrue(ProviderException.ValidationException("Expected head SHA does not match").toOperationState(isMutation = true) is OperationState.StaleHead)
        assertTrue(ProviderException.ServerException("bad gateway", 502).toOperationState() is OperationState.RetryableError)
        assertTrue(ProviderException.OfflineException("lost").toOperationState(isMutation = true) is OperationState.UnknownRefreshRequired)
    }

    @Test
    fun `workspace and credential entities never expose plaintext token columns`() {
        val wsFields = com.prworkspace.app.data.local.WorkspaceEntity::class.java.declaredFields.map { it.name.lowercase() }
        val credFields = com.prworkspace.app.data.local.WorkspaceCredentialEntity::class.java.declaredFields.map { it.name.lowercase() }
        assertFalse(wsFields.any { it == "token" || it == "tokenplaintext" || it == "password" || it == "apikey" || it == "secret" })
        assertTrue(credFields.containsAll(listOf("workspaceid", "iv", "ciphertext")))
        assertFalse(credFields.contains("token"))
        assertFalse(credFields.contains("plaintext"))
    }
}
