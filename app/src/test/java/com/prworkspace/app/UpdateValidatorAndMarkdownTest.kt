package com.prworkspace.app

import com.prworkspace.app.core.update.ReleaseAssetInfo
import com.prworkspace.app.core.update.ReleaseMetadata
import com.prworkspace.app.core.update.GitHubReleaseInfo
import com.prworkspace.app.core.update.UpdateValidator
import com.prworkspace.app.feature.prdetail.SafeMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateValidatorAndMarkdownTest {
    private fun release(
        tag: String,
        draft: Boolean = false,
        pre: Boolean = false,
        assets: List<ReleaseAssetInfo> = listOf(
            ReleaseAssetInfo(1, "app-release.apk", 10_000_000, "https://github.com/o/r/releases/download/$tag/app-release.apk"),
            ReleaseAssetInfo(2, "release-metadata.json", 200, "https://github.com/o/r/releases/download/$tag/release-metadata.json"),
        ),
    ) = GitHubReleaseInfo(
        id = tag.hashCode().toLong(), tagName = tag, name = tag, draft = draft, prerelease = pre,
        htmlUrl = "https://github.com/o/r/releases/tag/$tag", body = "notes", assets = assets,
    )

    private fun meta(versionCode: Long) = ReleaseMetadata(
        schemaVersion = 1, versionCode = versionCode, versionName = "0.1.0-dev.$versionCode",
        commitSha = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4",
        apkAssetName = "app-release.apk",
        apkSha256 = "e".repeat(64), minSdk = 26,
    )

    @Test
    fun `tag versionCode parsing handles release format and rejects unknown tags`() {
        assertEquals(42L, UpdateValidator.extractVersionCodeFromTag("v0.1.0-dev.42"))
        assertEquals(105L, UpdateValidator.extractVersionCodeFromTag("v1.2.3-105"))
        assertNull(UpdateValidator.extractVersionCodeFromTag("latest"))
        assertNull(UpdateValidator.extractVersionCodeFromTag("v0.1.0"))
        assertNull(UpdateValidator.extractVersionCodeFromTag("v0.1.0-dev.0"))
    }

    @Test
    fun `ranks highest versionCode independent of release order draft or prerelease`() {
        val releases = listOf(
            release("v0.1.0-dev.42"),
            release("v0.1.0-dev.50", draft = true),
            release("v0.1.0-dev.60", pre = true),
            release("v0.1.0-dev.41"), // older build finishing after newer one -> lower versionCode
            release("v0.1.0-dev.100", assets = listOf(ReleaseAssetInfo(9, "other.zip", 1, "https://github.com/x"))), // missing assets
        )
        val ranked = UpdateValidator.rankCandidateReleases(releases)
        assertEquals(2, ranked.size)
        assertEquals(42L, ranked[0].tagVersionCode)
        assertEquals(41L, ranked[1].tagVersionCode)
    }

    @Test
    fun `confirmCandidate enforces tag agreement monotonic versionCode and metadata schema`() {
        val c42 = UpdateValidator.rankCandidateReleases(listOf(release("v0.1.0-dev.42"))).first()

        // Valid higher version
        assertNotNull(UpdateValidator.confirmCandidate(c42, meta(42), installedVersionCode = 41, deviceSdkInt = 35))
        // Same versionCode different commit -> NEVER prompts
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42), installedVersionCode = 42, deviceSdkInt = 35))
        // Downgrade -> NEVER prompts
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42), installedVersionCode = 100, deviceSdkInt = 35))
        // Tag/metadata disagreement -> reject
        assertNull(UpdateValidator.confirmCandidate(c42, meta(43), installedVersionCode = 10, deviceSdkInt = 35))
        // Schema mismatch -> reject
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42).copy(schemaVersion = 2), 10, 35))
        // Bad sha -> reject
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42).copy(apkSha256 = "notsha"), 10, 35))
        // Bad asset name -> reject
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42).copy(apkAssetName = "evil.apk"), 10, 35))
        // minSdk too high for device -> reject
        assertNull(UpdateValidator.confirmCandidate(c42, meta(42).copy(minSdk = 34), 10, 28))
    }

    @Test
    fun `HTTPS URL validation blocks cleartext and private network hosts`() {
        assertTrue(UpdateValidator.isSafeHttpsUrl("https://github.com/artsiom6666/git_app/releases/download/v0.1.0-dev.1/app-release.apk"))
        assertTrue(UpdateValidator.isSafeHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertFalse(UpdateValidator.isSafeHttpsUrl("http://github.com/x.apk"))
        assertFalse(UpdateValidator.isSafeHttpsUrl("https://127.0.0.1/x.apk"))
        assertFalse(UpdateValidator.isSafeHttpsUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(UpdateValidator.isSafeHttpsUrl("https://192.168.1.50/x.apk"))
        assertFalse(UpdateValidator.isSafeHttpsUrl("javascript:alert(1)"))
    }

    @Test
    fun `SHA-256 verification accepts exact digest and rejects corruption`() {
        val content = "hello apk payload".toByteArray()
        val sha = UpdateValidator.sha256Hex(content)
        assertEquals(64, sha.length)
        assertTrue(UpdateValidator.verifyChecksum(sha, sha))
        assertTrue(UpdateValidator.verifyChecksum(sha.uppercase(), sha))
        assertFalse(UpdateValidator.verifyChecksum(sha, UpdateValidator.sha256Hex(content + byteArrayOf(1))))
        assertFalse(UpdateValidator.verifyChecksum("bad", sha))

        val tmp = File.createTempFile("sha_test", ".apk")
        try {
            tmp.writeBytes(content)
            assertEquals(sha, UpdateValidator.sha256OfFile(tmp))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `safe markdown ignores HTML blocks inline scripts and unsafe link schemes`() {
        val md = """
# Title

Hello **world** [safe](https://example.com/docs) [bad](javascript:alert(1)) <script>alert('xss')</script>

<script>alert(2)</script>

- item one
- item two
""".trimIndent()
        assertTrue(SafeMarkdown.isSafeExternalLink("https://example.com/a"))
        assertTrue(SafeMarkdown.isSafeExternalLink("http://example.com/b"))
        assertFalse(SafeMarkdown.isSafeExternalLink("javascript:alert(1)"))
        assertFalse(SafeMarkdown.isSafeExternalLink("data:text/html,<script>alert(1)</script>"))
        assertFalse(SafeMarkdown.isSafeExternalLink("intent://evil"))

        val blocks = SafeMarkdown.parseBlocks(md)
        val allText = blocks.joinToString("\n") { b ->
            when (b) {
                is com.prworkspace.app.feature.prdetail.MarkdownBlock.ParagraphBlock -> b.spans.joinToString("") { s -> s.text + (s.linkUrl ?: "") }
                is com.prworkspace.app.feature.prdetail.MarkdownBlock.HeadingBlock -> b.spans.joinToString("") { s -> s.text }
                is com.prworkspace.app.feature.prdetail.MarkdownBlock.ListItemBlock -> b.spans.joinToString("") { s -> s.text }
                else -> ""
            }
        }
        assertFalse("Inline HTML script tag must not survive as clickable or executable markup", allText.contains("<script>"))
        assertFalse("javascript: link must be stripped", allText.contains("javascript:alert"))
        assertTrue("Safe https link preserved", allText.contains("https://example.com/docs"))
    }

    @Test
    fun `PackageInstaller status messages cover cancellation signature mismatch storage invalid and blocked`() {
        val pi = android.content.pm.PackageInstaller::class.java
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(0, null).contains("successfully"))
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(3, "user cancelled").contains("cancelled", ignoreCase = true))
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(7, "signature mismatch").contains("signature", ignoreCase = true))
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(6, "storage").contains("storage", ignoreCase = true))
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(4, "bad apk").contains("invalid", ignoreCase = true))
        assertTrue(com.prworkspace.app.core.update.InstallStatusFormatter.describeStatus(2, "blocked").contains("blocked", ignoreCase = true))
    }
}
