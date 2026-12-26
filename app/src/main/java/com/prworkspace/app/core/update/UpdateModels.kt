package com.prworkspace.app.core.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

@Serializable
data class ReleaseMetadata(
    val schemaVersion: Int = 1,
    val versionCode: Long,
    val versionName: String,
    val commitSha: String,
    val apkAssetName: String,
    val apkSha256: String,
    val minSdk: Int = 26,
)

data class ReleaseAssetInfo(
    val id: Long,
    val name: String,
    val size: Long,
    val browserDownloadUrl: String,
)

data class GitHubReleaseInfo(
    val id: Long,
    val tagName: String,
    val name: String?,
    val draft: Boolean,
    val prerelease: Boolean,
    val htmlUrl: String,
    val body: String?,
    val assets: List<ReleaseAssetInfo>,
)

data class CandidateRelease(
    val release: GitHubReleaseInfo,
    val tagVersionCode: Long,
    val metadataAsset: ReleaseAssetInfo,
    val apkAsset: ReleaseAssetInfo,
)

data class AvailableUpdate(
    val versionCode: Long,
    val versionName: String,
    val commitSha: String,
    val releaseTag: String,
    val releaseNotes: String,
    val releaseHtmlUrl: String,
    val metadata: ReleaseMetadata,
    val apkAsset: ReleaseAssetInfo,
)

object UpdateValidator {
    const val METADATA_ASSET_NAME = "release-metadata.json"
    const val APK_ASSET_NAME = "app-release.apk"
    const val MAX_APK_BYTES: Long = 200L * 1024 * 1024
    const val MAX_METADATA_BYTES: Int = 64 * 1024

    private val tagRegexes = listOf(
        Regex("^v\\d+\\.\\d+\\.\\d+-dev\\.(\\d+)$"),
        Regex("^v\\d+\\.\\d+\\.\\d+(?:-[A-Za-z]+\\.(\\d+)|-(\\d+))$"),
    )

    fun extractVersionCodeFromTag(tagName: String): Long? {
        for (regex in tagRegexes) {
            val m = regex.find(tagName.trim()) ?: continue
            val numStr = m.groupValues[1].ifBlank { m.groupValues[2] }
            val n = numStr.toLongOrNull()
            if (n != null && n > 0L) return n
        }
        return null
    }

    fun isValidSha256Hex(value: String): Boolean = value.matches(Regex("^[0-9a-fA-F]{64}$"))

    /**
     * Accepts only HTTPS URLs whose hosts are not private/loopback literals.
     */
    fun isSafeHttpsUrl(url: String, allowHttpForTests: Boolean = false): Boolean {
        return try {
            val uri = java.net.URI(url)
            val schemeOk = uri.scheme.equals("https", ignoreCase = true) ||
                (allowHttpForTests && uri.scheme.equals("http", ignoreCase = true) &&
                    uri.host in setOf("localhost", "127.0.0.1"))
            if (!schemeOk) return false
            val host = uri.host?.lowercase() ?: return false
            if (host == "localhost" || host.startsWith("127.") || host.startsWith("10.") ||
                host.startsWith("192.168.") || host.startsWith("169.254.") || host == "::1" ||
                host.matches(Regex("^172\\.(1[6-9]|2\\d|3[01])\\..*"))
            ) {
                return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Ranks non-draft, non-prerelease releases by versionCode encoded in their tag (never relying on
     * the mutable "latest" flag), requiring presence of both metadata and APK assets over safe HTTPS.
     */
    fun rankCandidateReleases(releases: List<GitHubReleaseInfo>): List<CandidateRelease> {
        val out = ArrayList<CandidateRelease>()
        for (r in releases) {
            if (r.draft || r.prerelease) continue
            val versionCode = extractVersionCodeFromTag(r.tagName) ?: continue
            val metaAsset = r.assets.firstOrNull { it.name == METADATA_ASSET_NAME && isSafeHttpsUrl(it.browserDownloadUrl) } ?: continue
            val apkAsset = r.assets.firstOrNull { it.name == APK_ASSET_NAME && isSafeHttpsUrl(it.browserDownloadUrl) } ?: continue
            out.add(CandidateRelease(r, versionCode, metaAsset, apkAsset))
        }
        return out.sortedWith(compareByDescending<CandidateRelease> { it.tagVersionCode }.thenByDescending { it.release.id })
    }

    /** Validates metadata contract + tag agreement + asset names + package/minSdk + strict monotonic versionCode. */
    fun confirmCandidate(
        candidate: CandidateRelease,
        metadata: ReleaseMetadata,
        installedVersionCode: Long,
        deviceSdkInt: Int,
        expectedPackageName: String? = null,
    ): AvailableUpdate? {
        if (metadata.schemaVersion != 1) return null
        if (metadata.versionCode <= 0L) return null
        // Agreement between tag-derived versionCode and metadata versionCode.
        if (metadata.versionCode != candidate.tagVersionCode) return null
        // Never downgrade, never compare version names, never prompt for same version different commit.
        if (metadata.versionCode <= installedVersionCode) return null
        if (metadata.apkAssetName != APK_ASSET_NAME || metadata.apkAssetName != candidate.apkAsset.name) return null
        if (!isValidSha256Hex(metadata.apkSha256)) return null
        if (metadata.minSdk > deviceSdkInt) return null
        if (!metadata.commitSha.matches(Regex("^[0-9a-fA-F]{7,64}$"))) return null
        if (expectedPackageName != null) {
            // Package check on downloaded APK performed at download/install time; metadata itself doesn't carry secret fields.
            if (expectedPackageName.isBlank()) return null
        }
        return AvailableUpdate(
            versionCode = metadata.versionCode,
            versionName = metadata.versionName.ifBlank { "v${metadata.versionCode}" },
            commitSha = metadata.commitSha.take(12),
            releaseTag = candidate.release.tagName,
            releaseNotes = (candidate.release.body ?: "").take(2000),
            releaseHtmlUrl = candidate.release.htmlUrl,
            metadata = metadata,
            apkAsset = candidate.apkAsset,
        )
    }

    fun verifyChecksum(expectedSha256: String, actualSha256: String): Boolean {
        if (!isValidSha256Hex(expectedSha256) || !isValidSha256Hex(actualSha256)) return false
        val expected = hexToBytes(expectedSha256.lowercase())
        val actual = hexToBytes(actualSha256.lowercase())
        return MessageDigest.isEqual(expected, actual)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        var i = 0
        while (i < hex.length) {
            out[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return out
    }
}
