package com.prworkspace.app.core.common

import java.io.IOException
import java.util.concurrent.CancellationException

sealed interface OperationState<out T> {
    data object Idle : OperationState<Nothing>
    data object Confirming : OperationState<Nothing>
    data object Running : OperationState<Nothing>
    data class Success<T>(val value: T) : OperationState<T>
    data class RetryableError(val message: String) : OperationState<Nothing>
    data class PermissionError(val message: String) : OperationState<Nothing>
    data class StaleHead(val message: String) : OperationState<Nothing>
    data class Conflicted(val message: String) : OperationState<Nothing>
    data class UnknownRefreshRequired(val message: String) : OperationState<Nothing>

    val isRunning: Boolean get() = this is Running
}

sealed class ProviderException(
    message: String,
    cause: Throwable? = null,
    open val httpCode: Int? = null,
    open val retryAfterSeconds: Long? = null,
) : Exception(Redactor.redact(message), cause) {
    class UnauthorizedException(message: String, httpCode: Int? = 401) :
        ProviderException(message, null, httpCode)

    class ForbiddenException(message: String, httpCode: Int? = 403, val ssoRequired: Boolean = false) :
        ProviderException(message, null, httpCode)

    class NotFoundException(message: String, httpCode: Int? = 404) :
        ProviderException(message, null, httpCode)

    class RateLimitException(message: String, retryAfter: Long?, httpCode: Int? = 429) :
        ProviderException(message, null, httpCode, retryAfter)

    class ValidationException(message: String, httpCode: Int? = 422) :
        ProviderException(message, null, httpCode)

    class ConflictException(message: String, httpCode: Int? = 409) :
        ProviderException(message, null, httpCode)

    class NotMergeableException(message: String, httpCode: Int? = 405) :
        ProviderException(message, null, httpCode)

    class ServerException(message: String, httpCode: Int? = 500) :
        ProviderException(message, null, httpCode)

    class OfflineException(message: String, cause: Throwable? = null) :
        ProviderException(message, cause)

    class AsyncPendingException(val taskUrl: String, message: String) :
        ProviderException(message)

    companion object {
        fun fromHttp(
            code: Int,
            bodyText: String?,
            headers: Map<String, List<String>> = emptyMap(),
            providerHint: String = "",
        ): ProviderException {
            val cleanBody = sanitizeBody(bodyText)
            val lowerBody = cleanBody.lowercase()
            val retryAfter = headers.entries.firstOrNull { it.key.equals("Retry-After", true) }
                ?.value?.firstOrNull()?.trim()?.toLongOrNull()
            val remaining = headers.entries.firstOrNull { it.key.equals("X-RateLimit-Remaining", true) }
                ?.value?.firstOrNull()?.trim()

            return when (code) {
                401 -> UnauthorizedException(
                    if (providerHint.contains("bitbucket", true)) {
                        "Authentication failed (401). Check the Atlassian email and API token (or access token). Tokens may have expired or been revoked."
                    } else {
                        "GitHub rejected the token (401). It may be expired or revoked — replace the token in workspace settings."
                    } + suffix(cleanBody)
                )
                403 -> {
                    val isSso = lowerBody.contains("saml") || lowerBody.contains("sso") ||
                        lowerBody.contains("single sign-on")
                    when {
                        retryAfter != null || remaining == "0" || lowerBody.contains("rate limit") ->
                            RateLimitException(
                                "Rate limit reached (403). The app will back off and retry." + suffix(cleanBody),
                                retryAfter ?: resetDeltaSeconds(headers),
                                403,
                            )
                        isSso -> ForbiddenException(
                            "Organization SSO authorization required (403). Authorize this token for the organization in GitHub settings, or obtain SSO approval. ${Redactor.redact(cleanBody.take(220))}",
                            403,
                            ssoRequired = true,
                        )
                        else -> ForbiddenException(
                            "Insufficient permissions or scope (403).${
                                if (providerHint.contains("bitbucket", true)) {
                                    " Verify personal API token scopes: read:user:bitbucket, read:workspace:bitbucket, read:repository:bitbucket, read:pullrequest:bitbucket, write:pullrequest:bitbucket."
                                } else {
                                    " Fine-grained tokens need Pull requests (write), Contents (write), Issues (write) and Metadata (read)."
                                }
                            }${suffix(cleanBody)}"
                        )
                    }
                }
                404 -> NotFoundException(
                    "Not found or not visible to this token (404). For fine-grained GitHub PATs check selected repositories and organization approval; otherwise check that the repository exists." +
                        suffix(cleanBody)
                )
                405 -> NotMergeableException(
                    "Merge is currently not allowed by repository rules or branch protection (405).${suffix(cleanBody)}"
                )
                409 -> ConflictException("Conflict or changed head SHA (409).${suffix(cleanBody)}")
                422 -> ValidationException("Request could not be applied (422).${suffix(cleanBody)}")
                429 -> RateLimitException(
                    "Too many requests (429). Backing off before retry." + suffix(cleanBody),
                    retryAfter,
                    429,
                )
                in 500..599 -> ServerException(
                    "Provider service error ($code). This is usually temporary." + suffix(cleanBody.take(200)),
                    code,
                )
                else -> ValidationException("Unexpected provider response ($code).${suffix(cleanBody.take(200))}", code)
            }
        }

        private fun resetDeltaSeconds(headers: Map<String, List<String>>): Long? {
            val reset = headers.entries.firstOrNull { it.key.equals("X-RateLimit-Reset", true) }
                ?.value?.firstOrNull()?.toLongOrNull() ?: return null
            val nowSec = System.currentTimeMillis() / 1000
            return (reset - nowSec).coerceIn(1, 120)
        }

        private fun suffix(body: String): String =
            if (body.isBlank()) "" else " ${body.take(280)}"

        private fun sanitizeBody(body: String?): String {
            if (body.isNullOrBlank()) return ""
            val stripped = if (body.trimStart().startsWith("<")) {
                Regex("<[^>]+>").replace(body, " ").replace(Regex("\\s+"), " ").trim()
            } else body
            return Redactor.redact(stripped).take(400)
        }

        fun extractJsonMessage(body: String?): String? {
            if (body.isNullOrBlank()) return null
            return try {
                val obj = kotlinx.serialization.json.Json.parseToJsonElement(body)
                if (obj is kotlinx.serialization.json.JsonObject) {
                    val msg = (obj["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    val errObj = obj["error"] as? kotlinx.serialization.json.JsonObject
                    val detail = (errObj?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    (detail ?: msg)?.let { Redactor.redact(it.take(240)) }
                } else null
            } catch (_: Exception) {
                null
            }
        }
    }
}

fun Throwable.toOperationState(isMutation: Boolean = false): OperationState<Nothing> {
    if (this is CancellationException) throw this
    val msg = Redactor.redact(message ?: "Operation failed")
    val lower = msg.lowercase()
    return when (this) {
        is ProviderException.UnauthorizedException -> OperationState.PermissionError(msg)
        is ProviderException.ForbiddenException -> OperationState.PermissionError(msg)
        is ProviderException.NotFoundException -> OperationState.PermissionError(msg)
        is ProviderException.RateLimitException -> OperationState.RetryableError(msg)
        is ProviderException.ConflictException -> when {
            lower.contains("head") || lower.contains("sha") || lower.contains("refs involved changed") ||
                lower.contains("branch was modified") -> OperationState.StaleHead(msg)
            else -> OperationState.Conflicted(msg)
        }
        is ProviderException.NotMergeableException -> when {
            lower.contains("head branch was modified") || lower.contains("expected_head_sha") ||
                lower.contains("base branch was modified") -> OperationState.StaleHead(msg)
            lower.contains("conflict") || lower.contains("not mergeable") || lower.contains("mergeable") ||
                lower.contains("behind") -> OperationState.Conflicted(msg)
            else -> OperationState.RetryableError(msg)
        }
        is ProviderException.ValidationException -> when {
            lower.contains("expected_head_sha") || lower.contains("head branch was modified") ||
                (lower.contains("sha") && (lower.contains("match") || lower.contains("changed"))) -> OperationState.StaleHead(msg)
            lower.contains("merge conflict") || lower.contains("conflict") -> OperationState.Conflicted(msg)
            else -> OperationState.RetryableError(msg)
        }
        is ProviderException.ServerException, is ProviderException.OfflineException -> {
            if (isMutation && this is ProviderException.OfflineException) {
                OperationState.UnknownRefreshRequired(
                    "Connection was lost while sending the request. Refresh to check whether the change was applied before retrying."
                )
            } else OperationState.RetryableError(msg)
        }
        is ProviderException.AsyncPendingException -> OperationState.UnknownRefreshRequired(msg)
        else -> {
            if (isMutation && this is IOException) {
                OperationState.UnknownRefreshRequired(
                    "Network error during update. Refresh to check the current pull request state before trying again."
                )
            } else {
                OperationState.RetryableError(msg)
            }
        }
    }
}
