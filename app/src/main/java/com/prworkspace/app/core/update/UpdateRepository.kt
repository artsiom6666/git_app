package com.prworkspace.app.core.update

import android.content.Context
import android.os.Build
import android.content.pm.PackageManager
import com.prworkspace.app.BuildConfig
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.data.local.PreferenceStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface UpdateCheckResult {
    data object SkippedNotDue : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Available(val update: AvailableUpdate, val fromCache: Boolean = false) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface ApkDownloadState {
    data object Idle : ApkDownloadState
    data class Downloading(val progressPercent: Int?, val downloadedBytes: Long, val totalBytes: Long?) : ApkDownloadState
    data object Verifying : ApkDownloadState
    data class ReadyToInstall(val file: File, val verifiedSha256: String) : ApkDownloadState
    data class Failed(val message: String) : ApkDownloadState
}

/**
 * In-app self-update via public GitHub Releases only.
 * Uses a dedicated OkHttp client with NO authentication interceptors or headers.
 */
@Singleton
class UpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferenceStore: PreferenceStore,
    private val clock: Clock,
    unauthenticatedClient: OkHttpClient,
) {
    // Dedicated unauthenticated client without auth headers; separate download client without auto cross-protocol redirects.
    private val checkClient: OkHttpClient = unauthenticatedClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val downloadClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.MINUTES)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val cacheDir: File get() = File(context.filesDir, "public_release_cache").apply { mkdirs() }
    private val apkDir: File get() = File(context.cacheDir, "updates").apply { mkdirs() }

    @Volatile
    var laterDismissedVersionInSession: Long? = null

    fun installedVersionCode(): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    fun installedVersionName(): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return info.versionName ?: "0.1.0"
    }

    suspend fun checkForUpdate(manual: Boolean): UpdateCheckResult {
        val prefs = preferenceStore.current()
        val now = clock.nowMillis()
        val sixHoursMs = 6L * 60 * 60 * 1000L
        if (!manual && now - prefs.lastUpdateCheckAt < sixHoursMs) {
            // Within 6h window: check cached releases silently without hitting network.
            val cached = readCachedReleases()
            if (cached != null) {
                val best = resolveBestUpdate(cached, networkMetadata = false)
                if (best != null && best.versionCode != laterDismissedVersionInSession) {
                    return UpdateCheckResult.Available(best, fromCache = true)
                }
            }
            return UpdateCheckResult.SkippedNotDue
        }

        return try {
            val releases = fetchReleasesForUpdate()
            // Throttle automatic launch checks only after a check actually succeeded (never lock out retries on 403/offline).
            preferenceStore.setLastUpdateCheckAt(now)
            val best = resolveBestUpdate(releases, networkMetadata = true)
            if (best != null) {
                if (!manual && best.versionCode == laterDismissedVersionInSession) {
                    UpdateCheckResult.SkippedNotDue
                } else {
                    UpdateCheckResult.Available(best)
                }
            } else {
                UpdateCheckResult.UpToDate
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val message = when {
                e is RateLimitedHttpException -> {
                    val mins = e.resetEpochSec?.let { ((it * 1000L - clock.nowMillis()) / 60_000L).coerceAtLeast(0L) }
                    if (mins != null) {
                        "GitHub's unauthenticated API rate limit is exhausted on this network (HTTP 403). It resets in ~$mins min — retry then or switch to mobile data."
                    } else {
                        "GitHub's unauthenticated API rate limit is exhausted on this network (HTTP 403). Retry after reset or switch to mobile data."
                    }
                }
                else -> "Update check failed: ${Redactor.redact(e.message ?: "Could not check for updates")}".take(240)
            }
            // Note: 6h lastUpdateCheckAt timestamp is NOT advanced on failure so launch checks retry next launch.
            UpdateCheckResult.Error(message)
        }
    }

    fun isNewerThanInstalled(update: AvailableUpdate): Boolean =
        update.versionCode > installedVersionCode()

    private suspend fun resolveBestUpdate(releases: List<GitHubReleaseInfo>, networkMetadata: Boolean): AvailableUpdate? {
        val installed = installedVersionCode()
        val candidates = UpdateValidator.rankCandidateReleases(releases)
        // Evaluate candidates highest tagVersionCode first so highest valid versionCode wins (not GitHub's "latest").
        for (candidate in candidates.take(6)) {
            if (candidate.tagVersionCode <= installed) continue
            val metadata = fetchAndValidateMetadata(candidate, networkMetadata) ?: continue
            val confirmed = UpdateValidator.confirmCandidate(
                candidate = candidate,
                metadata = metadata,
                installedVersionCode = installed,
                deviceSdkInt = Build.VERSION.SDK_INT,
                expectedPackageName = context.packageName,
            )
            if (confirmed != null) return confirmed
        }
        return null
    }

    private suspend fun fetchAndValidateMetadata(candidate: CandidateRelease, allowNetwork: Boolean): ReleaseMetadata? {
        if (!allowNetwork) return null
        val url = candidate.metadataAsset.browserDownloadUrl
        if (!UpdateValidator.isSafeHttpsUrl(url)) return null
        return withContext(Dispatchers.IO) {
            try {
                val bytes = fetchSmallResource(url, maxBytes = UpdateValidator.MAX_METADATA_BYTES) ?: return@withContext null
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(ReleaseMetadata.serializer(), String(bytes, Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun fetchSmallResource(url: String, maxBytes: Int): ByteArray? {
        return withContext(Dispatchers.IO) {
            val body = executeSafeHttpsGet(url, maxBytes = maxBytes.toLong()) { stream ->
                stream.readBytesBounded(maxBytes)
            } ?: return@withContext null
            body
        }
    }

    private suspend fun fetchReleasesForUpdate(): List<GitHubReleaseInfo> {
        val owner = BuildConfig.UPDATE_REPOSITORY_OWNER
        val repo = BuildConfig.UPDATE_REPOSITORY_NAME
        try {
            val (list, rawJson) = fetchReleasesFromRest()
            writeCachedReleases(rawJson)
            return list
        } catch (e: RateLimitedHttpException) {
            // Fallback: public github.com releases Atom feed + deterministic release download URLs
            // (not api.github.com REST, so unaffected by shared-IP API rate limits).
            val feedUrl = "https://github.com/$owner/$repo/releases.atom"
            val xml = withContext(Dispatchers.IO) {
                executeSafeHttpsGet(feedUrl, maxBytes = 512L * 1024L, acceptHeader = "application/atom+xml, application/xml;q=0.9, */*;q=0.5") { stream ->
                    String(stream.readBytesBounded(512 * 1024), Charsets.UTF_8)
                }
            } ?: throw e
            val tags = ReleaseListParser.parseTagsFromAtom(xml, owner, repo)
            val fallback = ReleaseListParser.buildFallbackReleases(tags, owner, repo)
            if (fallback.isEmpty()) throw e
            return fallback
        }
    }

    private suspend fun fetchReleasesFromRest(): Pair<List<GitHubReleaseInfo>, String> {
        val owner = BuildConfig.UPDATE_REPOSITORY_OWNER
        val repo = BuildConfig.UPDATE_REPOSITORY_NAME
        val url = "https://api.github.com/repos/$owner/$repo/releases?per_page=30"
        return withContext(Dispatchers.IO) {
            val rawText = executeSafeHttpsGet(url, maxBytes = 2L * 1024 * 1024) { stream ->
                String(stream.readBytesBounded(2 * 1024 * 1024), Charsets.UTF_8)
            } ?: throw IllegalStateException("Empty response from GitHub releases endpoint.")

            val array = UpdateRepositoryJson.json.parseToJsonElement(rawText) as? JsonArray
                ?: throw IllegalStateException("Unexpected GitHub releases payload.")
            val releases = array.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull ?: "https://github.com/$owner/$repo/releases"
                val assets = ((obj["assets"] as? JsonArray)?.toList() ?: emptyList()).mapNotNull { a ->
                    val ao = a as? JsonObject ?: return@mapNotNull null
                    val aname = ao["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val href = ao["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    ReleaseAssetInfo(
                        id = ao["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                        name = aname,
                        size = ao["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                        browserDownloadUrl = href,
                    )
                }
                GitHubReleaseInfo(
                    id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    tagName = tag,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull,
                    draft = obj["draft"]?.jsonPrimitive?.booleanOrNull ?: false,
                    prerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull ?: false,
                    htmlUrl = htmlUrl,
                    body = obj["body"]?.jsonPrimitive?.contentOrNull,
                    assets = assets,
                )
            }
            Pair(releases, rawText)
        }
    }

    /** Performs HTTPS GET following only HTTPS redirects to safe hosts, never sending Authorization. */
    private suspend fun <T> executeSafeHttpsGet(
        initialUrl: String,
        maxBytes: Long,
        acceptHeader: String = "application/octet-stream, application/json;q=0.9, */*;q=0.1",
        readBlock: (java.io.InputStream) -> T,
    ): T? = withContext(Dispatchers.IO) {
        var currentUrl = initialUrl
        var hops = 0
        while (hops < 6) {
            if (!UpdateValidator.isSafeHttpsUrl(currentUrl)) {
                throw SecurityException("Unsafe non-HTTPS or private URL refused for update download.")
            }
            val request = Request.Builder()
                .url(currentUrl)
                .header("Accept", acceptHeader)
                .header("User-Agent", "PRWorkspace-Android-Updater")
                .get()
                .build()
            // Check redirect manually using checkClient (no auth, redirects disabled).
            val response = checkClient.newCall(request).execute()
            try {
                if (response.code in 300..399) {
                    val location = response.header("Location")
                    if (location.isNullOrBlank()) throw IllegalStateException("Redirect without Location header.")
                    val next = java.net.URI(currentUrl).resolve(location).toString()
                    currentUrl = next
                    hops++
                    continue
                }
                if (!response.isSuccessful) {
                    val code = response.code
                    val remaining = response.header("X-RateLimit-Remaining")
                    val resetEpoch = response.header("X-RateLimit-Reset")?.toLongOrNull()
                    val retryAfter = response.header("Retry-After")?.toLongOrNull()
                    if (code == 429 || (code == 403 && (remaining == "0" || retryAfter != null))) {
                        throw RateLimitedHttpException(code, resetEpoch, "GitHub returned HTTP $code")
                    }
                    throw IllegalStateException("GitHub returned HTTP $code")
                }
                val body = response.body ?: return@withContext null
                val contentLength = response.header("Content-Length")?.toLongOrNull()
                if (contentLength != null && contentLength > maxBytes) {
                    throw IllegalStateException("Download exceeds allowed size limit ($maxBytes bytes).")
                }
                body.byteStream().use { stream ->
                    return@withContext readBlock(stream)
                }
            } finally {
                response.close()
            }
        }
        throw IllegalStateException("Too many redirects while downloading update.")
    }

    suspend fun downloadAndVerifyApk(
        update: AvailableUpdate,
        onProgress: (ApkDownloadState) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val target = File(apkDir, "app-release.apk")
        val partial = File(apkDir, "app-release.apk.part")
        partial.delete()
        target.delete()

        if (update.versionCode <= installedVersionCode()) {
            throw SecurityException("Refusing to install a non-newer APK (downgrade/same-version protection).")
        }
        if (!UpdateValidator.isSafeHttpsUrl(update.apkAsset.browserDownloadUrl)) {
            throw SecurityException("Unsafe APK download URL.")
        }

        var downloaded = 0L
        val md = MessageDigest.getInstance("SHA-256")
        val maxAllowed = minOf(UpdateValidator.MAX_APK_BYTES, if (update.apkAsset.size > 0) update.apkAsset.size else UpdateValidator.MAX_APK_BYTES)

        // Stream download with strict byte budget and SHA-256 digest on the fly; follow only HTTPS redirects.
        var currentUrl = update.apkAsset.browserDownloadUrl
        var hops = 0
        var completed = false
        while (hops < 6 && !completed) {
            if (!UpdateValidator.isSafeHttpsUrl(currentUrl)) {
                partial.delete()
                throw SecurityException("Unsafe redirect URL refused during APK download.")
            }
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "PRWorkspace-Android-Updater")
                .get()
                .build()
            val response = checkClient.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.MINUTES)
                .build().newCall(request).execute()

            try {
                if (response.code in 300..399) {
                    val location = response.header("Location")
                    if (location.isNullOrBlank()) throw IllegalStateException("Redirect without Location.")
                    currentUrl = java.net.URI(currentUrl).resolve(location).toString()
                    hops++
                    continue
                }
                if (!response.isSuccessful) {
                    throw IllegalStateException("APK download failed with HTTP ${response.code}")
                }
                val body = response.body ?: throw IllegalStateException("Empty APK response body.")
                val totalBytes = body.contentLength().takeIf { it > 0 }
                onProgress(ApkDownloadState.Downloading(0, 0L, totalBytes))

                FileOutputStream(partial).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            downloaded += n
                            if (downloaded > maxAllowed || downloaded > UpdateValidator.MAX_APK_BYTES) {
                                throw IllegalStateException("APK exceeds maximum allowed size.")
                            }
                            md.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            val pct = if (totalBytes != null && totalBytes > 0) ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100) else null
                            onProgress(ApkDownloadState.Downloading(pct, downloaded, totalBytes))
                        }
                    }
                    out.fd.sync()
                }
                completed = true
            } catch (e: Exception) {
                partial.delete()
                throw e
            } finally {
                response.close()
            }
        }

        onProgress(ApkDownloadState.Verifying)

        if (update.apkAsset.size > 0L && downloaded != update.apkAsset.size) {
            partial.delete()
            throw IllegalStateException("Downloaded byte count ($downloaded) does not match expected size (${update.apkAsset.size}).")
        }
        val sha256Hex = md.digest().joinToString("") { "%02x".format(it) }
        if (!UpdateValidator.verifyChecksum(update.metadata.apkSha256, sha256Hex)) {
            partial.delete()
            throw SecurityException("APK SHA-256 checksum mismatch — file was deleted.")
        }

        if (!partial.renameTo(target)) {
            partial.copyTo(target, overwrite = true)
            partial.delete()
        }

        // Verify package name and versionCode from the APK manifest itself before handing to installer.
        verifyApkManifest(target, update.versionCode)
        target
    }

    private fun verifyApkManifest(apk: File, expectedVersionCode: Long) {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        } ?: throw IllegalStateException("Downloaded file is not a valid Android APK.")
        if (info.packageName != context.packageName) {
            apk.delete()
            throw SecurityException("APK package (${info.packageName}) does not match installed app package (${context.packageName}).")
        }
        val apkVc = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (apkVc != expectedVersionCode) {
            apk.delete()
            throw SecurityException("APK versionCode ($apkVc) does not match release metadata ($expectedVersionCode).")
        }
    }

    private fun writeCachedReleases(rawJson: String) {
        try {
            File(cacheDir, "releases.json").writeText(rawJson, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    private fun readCachedReleases(): List<GitHubReleaseInfo>? {
        return try {
            val f = File(cacheDir, "releases.json")
            if (!f.isFile) return null
            val array = UpdateRepositoryJson.json.parseToJsonElement(f.readText(Charsets.UTF_8)) as? JsonArray ?: return null
            array.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val assets = ((obj["assets"] as? JsonArray)?.toList() ?: emptyList()).mapNotNull { a ->
                    val ao = a as? JsonObject ?: return@mapNotNull null
                    ReleaseAssetInfo(
                        id = ao["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                        name = ao["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                        size = ao["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                        browserDownloadUrl = ao["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                    )
                }
                GitHubReleaseInfo(
                    id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    tagName = tag,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull,
                    draft = obj["draft"]?.jsonPrimitive?.booleanOrNull ?: false,
                    prerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull ?: false,
                    htmlUrl = htmlUrl,
                    body = obj["body"]?.jsonPrimitive?.contentOrNull,
                    assets = assets,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private class RateLimitedHttpException(val code: Int, val resetEpochSec: Long?, message: String) : IllegalStateException(message)

    companion object {
        fun java.io.InputStream.readBytesBounded(maxBytes: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = read(buffer)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw IllegalStateException("Resource exceeded size limit.")
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }

    }
}

private val UpdateRepositoryJson = object {
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }
}

