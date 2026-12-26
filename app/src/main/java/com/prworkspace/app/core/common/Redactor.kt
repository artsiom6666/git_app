package com.prworkspace.app.core.common

import java.util.concurrent.ConcurrentHashMap

/**
 * Central secret/PII redaction for logs, diagnostics, and surfaced error messages.
 * Tokens registered in memory are always scrubbed even if they do not match known token prefixes.
 */
object Redactor {
    private const val REPLACEMENT = "[REDACTED]"
    private val knownSecrets: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()

    private val authorizationHeaderRegex = Regex(
        "(?i)(authorization\\s*[\"']?\\s*[:=]\\s*[\"']?)([^\\s\"',;]+(?:\\s+[A-Za-z0-9._~+/=-]+)?)"
    )
    private val bearerBasicRegex = Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{6,}")
    private val githubTokenRegex = Regex("\\b(?:gh[pousr]_[A-Za-z0-9]{12,}|github_pat_[A-Za-z0-9_]{12,})\\b")
    private val atlassianTokenRegex = Regex("\\bATATT[A-Za-z0-9_=-]{10,}\\b")
    private val sensitiveQueryRegex = Regex(
        "(?i)\\b(access_token|token|api_key|apikey|password|client_secret|secret|signature|x-amz-signature|x-amz-credential|x-amz-security-token|auth)=([^&\\s#\"']+)"
    )
    private val userInfoUrlRegex = Regex("(https?://[^:/@\\s]+):([^@/\\s]+)@")

    fun registerSecret(secret: String?) {
        if (!secret.isNullOrBlank() && secret.length >= 6) {
            knownSecrets.add(secret)
            // Also register base64 form used in Basic auth header values.
            val b64 = java.util.Base64.getEncoder().encodeToString(secret.toByteArray(Charsets.UTF_8))
            if (b64.length >= 6) knownSecrets.add(b64)
        }
    }

    fun clearRegisteredSecretsForTests() {
        knownSecrets.clear()
    }

    fun redact(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        var out: String = input
        for (secret in knownSecrets) {
            if (out.contains(secret)) out = out.replace(secret, REPLACEMENT)
        }
        out = authorizationHeaderRegex.replace(out) { m -> m.groupValues[1] + REPLACEMENT }
        out = bearerBasicRegex.replace(out) { m -> m.groupValues[1] + " " + REPLACEMENT }
        out = githubTokenRegex.replace(out, REPLACEMENT)
        out = atlassianTokenRegex.replace(out, REPLACEMENT)
        out = sensitiveQueryRegex.replace(out) { m -> m.groupValues[1] + "=" + REPLACEMENT }
        out = userInfoUrlRegex.replace(out) { m -> m.groupValues[1] + ":$REPLACEMENT@" }
        return out
    }

    /** Keeps path and safe pagination params; strips sensitive query parameters entirely. */
    fun safeUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        return try {
            val uri = java.net.URI(rawUrl)
            val safeParams = uri.query?.split('&')?.mapNotNull { part ->
                val key = part.substringBefore('=')
                if (key.matches(Regex("(?i)^(page|per_page|pagelen|state|fields|sort|path)$"))) part else null
            }?.take(5)
            val base = "${uri.scheme}://${uri.host}" + (if (uri.port > 0 && uri.port != 443) ":${uri.port}" else "") + uri.path
            if (safeParams.isNullOrEmpty()) base else "$base?${safeParams.joinToString("&")}"
        } catch (_: Exception) {
            redact(rawUrl.substringBefore('?').substringBefore('#'))
        }
    }
}
