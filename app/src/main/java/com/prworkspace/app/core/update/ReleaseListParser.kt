package com.prworkspace.app.core.update

import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-JVM parser for GitHub's public releases Atom feed (`https://github.com/<owner>/<repo>/releases.atom`).
 * Used as a fallback for unauthenticated release discovery when api.github.com's shared-IP rate limit is exhausted.
 * Security: XXE disabled; entries must link to the exact expected owner/repo on github.com over HTTPS;
 * tags restricted to canonical release format so tag strings can never inject URL paths or query strings.
 */
object ReleaseListParser {
    private val canonicalTagRegex = Regex("^v\\d+\\.\\d+\\.\\d+-dev\\.\\d+$")

    fun parseTagsFromAtom(xml: String, expectedOwner: String, expectedRepo: String): List<String> {
        if (xml.isBlank() || xml.length > 1_000_000) return emptyList()
        val prefix = "/$expectedOwner/$expectedRepo/releases/tag/"
        // Android's built-in XML parser throws ParserConfigurationException on several Xerces SAX flags.
        // Block DOCTYPE up front and route external entities to an empty EntityResolver (JAXP-safe everywhere).
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> org.xml.sax.InputSource(StringReader("")) }
            val doc = builder.parse(org.xml.sax.InputSource(StringReader(xml)))
            val entries = doc.getElementsByTagNameNS("*", "entry")
            val out = LinkedHashSet<String>()
            for (i in 0 until entries.length) {
                val entry = entries.item(i)
                val children = entry.childNodes
                for (j in 0 until children.length) {
                    val node = children.item(j)
                    val localName = node.localName ?: node.nodeName
                    if (localName != "link") continue
                    val attrs = node.attributes ?: continue
                    val href = attrs.getNamedItem("href")?.nodeValue ?: continue
                    val uri = try {
                        URI(href)
                    } catch (_: Exception) {
                        continue
                    }
                    if (!uri.scheme.equals("https", ignoreCase = true)) continue
                    if (!uri.host.equals("github.com", ignoreCase = true)) continue
                    val path = uri.path ?: continue
                    if (!path.startsWith(prefix)) continue
                    val rawTag = path.removePrefix(prefix)
                    if (rawTag.isBlank() || rawTag.contains('/')) continue
                    val decoded = try {
                        URLDecoder.decode(rawTag, Charsets.UTF_8.name())
                    } catch (_: Exception) {
                        continue
                    }
                    if (canonicalTagRegex.matches(decoded)) {
                        out.add(decoded)
                    }
                }
            }
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun buildFallbackReleases(tags: List<String>, owner: String, repo: String): List<GitHubReleaseInfo> {
        return tags.filter { canonicalTagRegex.matches(it) }.mapIndexed { idx, tag ->
            val base = "https://github.com/$owner/$repo/releases/download/$tag"
            GitHubReleaseInfo(
                id = (10_000L - idx).coerceAtLeast(1L),
                tagName = tag,
                name = tag,
                draft = false,
                prerelease = false,
                htmlUrl = "https://github.com/$owner/$repo/releases/tag/$tag",
                body = "Release feed discovery (GitHub API rate-limit fallback)",
                assets = listOf(
                    // Size unknown without REST asset list — SHA-256 from metadata + HTTP Content-Length cap still enforce integrity.
                    ReleaseAssetInfo(1L, UpdateValidator.APK_ASSET_NAME, 0L, "$base/${UpdateValidator.APK_ASSET_NAME}"),
                    ReleaseAssetInfo(2L, UpdateValidator.METADATA_ASSET_NAME, 0L, "$base/${UpdateValidator.METADATA_ASSET_NAME}"),
                ),
            )
        }
    }
}
