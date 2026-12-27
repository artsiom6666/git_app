package com.prworkspace.app.data.remote

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
    isLenient = false
}

val PatchJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}

val jsonMediaType = "application/json; charset=utf-8".toMediaType()

/**
 * Attaches Authorization only to HTTPS requests on explicitly allowlisted provider hosts
 * (or loopback hosts in MockWebServer tests). Never leaks tokens across hosts or schemes.
 */
class SafeAuthInterceptor(
    private val allowedHosts: Set<String>,
    private val tokenProvider: suspend () -> String?,
    private val authPrefix: String = "Bearer",
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val allowHttpForTests: Boolean = false,
    private val allowBasicBase64Token: Boolean = false,
) : Interceptor {
    // Sessions own one interceptor instance and are evicted on token/email/scope changes via
    // ProviderSessionManager.invalidate, so caching the resolved header here is safe and avoids
    // Room + Android Keystore decryption on every single HTTP request during fan-out syncs.
    @Volatile
    private var cachedAuthorizationHeader: String? = null
    private val headerMutex = kotlinx.coroutines.sync.Mutex()

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val host = original.url.host.lowercase()
        val schemeOk = original.url.isHttps || (allowHttpForTests && host in setOf("localhost", "127.0.0.1"))
        val hostAllowed = host in allowedHosts.map { it.lowercase() }

        var builder = original.newBuilder()
        if (schemeOk && hostAllowed) {
            for ((k, v) in extraHeaders) builder = builder.header(k, v)
            val headerValue = cachedAuthorizationHeader ?: resolveAndCacheHeader()
            if (!headerValue.isNullOrBlank()) {
                builder = builder.header("Authorization", headerValue)
            }
        }
        return chain.proceed(builder.build())
    }

    private fun resolveAndCacheHeader(): String? = kotlinx.coroutines.runBlocking {
        // Coroutine Mutex (not a thread monitor) stays sound even when tokenProvider suspends and the
        // surrounding thread hosts a coroutine event loop.
        headerMutex.withLock {
            cachedAuthorizationHeader ?: run {
                val token = tokenProvider()
                if (!token.isNullOrBlank()) {
                    Redactor.registerSecret(token)
                    val headerValue = if (allowBasicBase64Token) token else "$authPrefix $token"
                    cachedAuthorizationHeader = headerValue
                    headerValue
                } else {
                    null
                }
            }
        }
    }
}

fun isSafeProviderUrl(urlString: String, allowedHosts: Set<String>, allowHttpForTests: Boolean = false): Boolean {
    return try {
        val uri = URI(urlString)
        val schemeOk = uri.scheme.equals("https", true) ||
            (allowHttpForTests && uri.scheme.equals("http", true) && uri.host in setOf("localhost", "127.0.0.1"))
        schemeOk && uri.host != null && uri.host.lowercase() in allowedHosts.map { it.lowercase() }
    } catch (_: Exception) {
        false
    }
}

suspend fun <T> executeProviderCall(
    clock: Clock = object : Clock { override fun nowMillis() = System.currentTimeMillis() },
    idempotent: Boolean = true,
    maxAttempts: Int = 3,
    providerHint: String = "",
    block: suspend () -> retrofit2.Response<T>,
): T {
    var attempt = 0
    while (true) {
        attempt++
        try {
            val response = block()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) return body
                throw ProviderException.ServerException("Provider returned an empty response body.", response.code())
            }
            val errorText = try {
                response.errorBody()?.string()?.take(8192)
            } catch (_: Exception) {
                null
            }
            val headersMap: Map<String, List<String>> = response.headers().toMultimap()
            throw ProviderException.fromHttp(response.code(), errorText, headersMap, providerHint)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: ProviderException) {
            val canRetry = idempotent && attempt < maxAttempts &&
                (e is ProviderException.RateLimitException || e is ProviderException.ServerException)
            if (!canRetry) throw e
            val delayMs = retryDelayMs(e, attempt)
            delay(delayMs)
        } catch (e: IOException) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (!idempotent || attempt >= maxAttempts) {
                throw ProviderException.OfflineException(
                    "Network connection failed. Check your internet connection and try again.",
                    e,
                )
            }
            delay(backoffMs(attempt))
        }
    }
}

/** For streaming raw responses where we handle the Response and close it manually. */
suspend fun openStreamCall(
    idempotent: Boolean = true,
    maxAttempts: Int = 2,
    providerHint: String = "",
    block: suspend () -> Response,
): Response {
    var attempt = 0
    while (true) {
        attempt++
        try {
            val resp = block()
            if (resp.isSuccessful) return resp
            val code = resp.code
            val err = try {
                resp.peekBody(4096).string()
            } catch (_: Exception) {
                null
            }
            val headersMap = resp.headers.toMultimap()
            resp.close()
            val ex = ProviderException.fromHttp(code, err, headersMap, providerHint)
            val canRetry = idempotent && attempt < maxAttempts &&
                (ex is ProviderException.RateLimitException || ex is ProviderException.ServerException)
            if (!canRetry) throw ex
            delay(retryDelayMs(ex, attempt))
        } catch (e: IOException) {
            if (!idempotent || attempt >= maxAttempts) {
                throw ProviderException.OfflineException("Network connection failed while streaming diff.", e)
            }
            delay(backoffMs(attempt))
        }
    }
}

private fun retryDelayMs(e: ProviderException, attempt: Int): Long {
    val retryAfterMs = e.retryAfterSeconds?.let { (it * 1000L).coerceIn(500L, 60_000L) }
    return retryAfterMs ?: backoffMs(attempt)
}

private fun backoffMs(attempt: Int): Long {
    val base = 500L * (1L shl min(attempt - 1, 4))
    return base + Random.nextLong(0, 250)
}

fun <T> retrofit2.Response<T>.requireSuccess(providerHint: String = ""): T {
    if (isSuccessful) {
        val body = body()
        if (body != null) return body
        throw ProviderException.ServerException("Empty response body from provider.", code())
    }
    val errText = try {
        errorBody()?.string()?.take(8192)
    } catch (_: Exception) {
        null
    }
    throw ProviderException.fromHttp(code(), errText, headers().toMultimap(), providerHint)
}

/** For non-idempotent POST/PUT/PATCH mutations: never blindly retry. */
suspend fun <T> callNonRetrying(providerHint: String = "", block: suspend () -> retrofit2.Response<T>): T {
    try {
        return block().requireSuccess(providerHint)
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (e: ProviderException) {
        throw e
    } catch (e: IOException) {
        throw ProviderException.OfflineException(
            "Network connection was interrupted before confirmation from the provider.",
            e,
        )
    }
}

/** Streams a raw response body through a bounded parser and always closes the body afterwards. */
suspend fun <T> streamProviderBody(
    providerHint: String = "",
    openCall: suspend () -> retrofit2.Response<okhttp3.ResponseBody>,
    parse: (java.io.InputStream) -> T,
): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val response = openCall()
    if (!response.isSuccessful) {
        val err = try {
            response.errorBody()?.string()?.take(8192)
        } catch (_: Exception) {
            null
        } finally {
            response.errorBody()?.close()
        }
        throw ProviderException.fromHttp(response.code(), err, response.headers().toMultimap(), providerHint)
    }
    val body = response.body() ?: throw ProviderException.ServerException("Empty diff stream.", response.code())
    body.byteStream().use { stream -> parse(stream) }
}

fun createBaseOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    // Default maxRequestsPerHost is 5, which silently throttles repository fan-out below coroutine limits.
    .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 })
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .callTimeout(120, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .build()

fun retrofitConverterFactory(json: kotlinx.serialization.json.Json = AppJson) =
    json.asConverterFactory(jsonMediaType)

// Minimal Json helpers for GraphQL / dynamic JSON bodies.
fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
fun JsonElement?.strOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it != JsonNull }?.contentOrNullSafe()
private fun JsonPrimitive.contentOrNullSafe(): String? = if (this is JsonNull || content == "null") null else content
fun JsonElement?.str(): String = this.strOrNull().orEmpty()
fun JsonElement?.long(default: Long = 0L): Long = (this as? JsonPrimitive)?.longOrNull ?: default
fun JsonElement?.int(default: Int = 0): Int = (this as? JsonPrimitive)?.intOrNullSafe() ?: default
private fun JsonPrimitive.intOrNullSafe(): Int? = content.toIntOrNull()
fun JsonElement?.bool(default: Boolean = false): Boolean = (this as? JsonPrimitive)?.booleanOrNull ?: default
fun JsonObject.strAt(key: String): String? = this[key].strOrNull()
fun JsonObject.objAt(key: String): JsonObject? = this[key].asObj()
fun JsonObject.arrAt(key: String): JsonArray? = this[key].asArr()

fun parseIso8601ToEpochMillis(value: String?): Long {
    if (value.isNullOrBlank()) return 0L
    return try {
        java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (_: Exception) {
        try {
            java.time.Instant.parse(value).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }
}
