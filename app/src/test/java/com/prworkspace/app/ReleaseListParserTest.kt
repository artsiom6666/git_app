package com.prworkspace.app

import com.prworkspace.app.core.update.ReleaseListParser
import com.prworkspace.app.core.update.UpdateValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseListParserTest {
    private val feedXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:media="http://search.yahoo.com/mrss/" xml:lang="en-US">
          <id>tag:github.com,2008:https://github.com/artsiom6666/git_app/releases</id>
          <link type="text/html" rel="alternate" href="https://github.com/artsiom6666/git_app/releases"/>
          <title>Release notes from git_app</title>
          <entry>
            <id>tag:github.com,2008:Repository/1512318849/v0.1.0-dev.4</id>
            <link rel="alternate" type="text/html" href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.4"/>
            <title>PR Workspace v0.1.0-dev.4</title>
          </entry>
          <entry>
            <link rel="alternate" type="text/html" href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.3"/>
            <title>PR Workspace v0.1.0-dev.3</title>
          </entry>
          <!-- Duplicate tag entry -->
          <entry>
            <link rel="alternate" type="text/html" href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.4"/>
          </entry>
          <!-- Evil host entry -->
          <entry>
            <link rel="alternate" href="https://evil.example.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.99"/>
          </entry>
          <!-- Wrong owner entry -->
          <entry>
            <link rel="alternate" href="https://github.com/otherowner/git_app/releases/tag/v0.1.0-dev.98"/>
          </entry>
          <!-- Non-canonical / prerelease tags -->
          <entry>
            <link rel="alternate" href="https://github.com/artsiom6666/git_app/releases/tag/v9.9.9-rc.5"/>
          </entry>
          <entry>
            <link rel="alternate" href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0"/>
          </entry>
        </feed>
    """.trimIndent()

    @Test
    fun `atom parser extracts only canonical same-repo github release tags in order deduped`() {
        val tags = ReleaseListParser.parseTagsFromAtom(feedXml, "artsiom6666", "git_app")
        assertEquals(listOf("v0.1.0-dev.4", "v0.1.0-dev.3"), tags)
    }

    @Test
    fun `fallback releases pass rankCandidateReleases with highest versionCode first and valid HTTPS asset URLs`() {
        val tags = listOf("v0.1.0-dev.4", "v0.1.0-dev.3", "v0.1.0-dev.2")
        val releases = ReleaseListParser.buildFallbackReleases(tags, "artsiom6666", "git_app")
        assertTrue(releases.all { !it.draft && !it.prerelease })

        val ranked = UpdateValidator.rankCandidateReleases(releases)
        assertEquals(3, ranked.size)
        assertEquals(4L, ranked[0].tagVersionCode)
        assertEquals(3L, ranked[1].tagVersionCode)
        assertEquals(2L, ranked[2].tagVersionCode)

        for (c in ranked) {
            assertEquals("app-release.apk", c.apkAsset.name)
            assertEquals("release-metadata.json", c.metadataAsset.name)
            assertTrue(UpdateValidator.isSafeHttpsUrl(c.apkAsset.browserDownloadUrl))
            assertTrue(c.apkAsset.browserDownloadUrl.startsWith("https://github.com/artsiom6666/git_app/releases/download/"))
            assertEquals(
                "https://github.com/artsiom6666/git_app/releases/download/${c.release.tagName}/app-release.apk",
                c.apkAsset.browserDownloadUrl,
            )
        }
    }

    @Test
    fun `atom parser blocks XXE doctype entities without throwing`() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><title>&xxe;</title><link href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.99"/></entry>
            </feed>
        """.trimIndent()
        val tags = ReleaseListParser.parseTagsFromAtom(xxe, "artsiom6666", "git_app")
        assertTrue(tags.isEmpty())
    }

    @Test
    fun `atom parser rejects plain http and percent-encoded traversal tags`() {
        val xml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><link href="http://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.7"/></entry>
              <entry><link href="https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.8%2F.."/></entry>
            </feed>
        """.trimIndent()
        assertTrue(ReleaseListParser.parseTagsFromAtom(xml, "artsiom6666", "git_app").isEmpty())
    }
}
