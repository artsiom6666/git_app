package com.prworkspace.app.data.remote

import com.prworkspace.app.core.model.DiffLine
import com.prworkspace.app.core.model.FileDiffState
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.MessageDigest

/**
 * Private on-disk cache of parsed file diffs. Keys include base SHA + head SHA so
 * any base or head change automatically invalidates cached diffs. Never stores headers or tokens.
 */
class DiffDiskCache(
    private val directory: File,
    private val maxTotalBytes: Long = 50L * 1024 * 1024,
    private val maxAgeMs: Long = 24L * 60 * 60 * 1000,
) {
    fun cacheKey(workspaceId: String, pr: com.prworkspace.app.core.model.PullRequestSummary, path: String): String {
        val raw = listOf(
            workspaceId, pr.repositoryFullName, pr.number.toString(), pr.id,
            pr.targetSha.orEmpty(), pr.sourceSha.orEmpty(), path,
        ).joinToString("|")
        return sha256Hex(raw)
    }

    @Synchronized
    fun read(key: String): FileDiffState.Loaded? {
        val file = File(directory, "$key.json")
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > maxAgeMs) {
            file.delete()
            return null
        }
        return try {
            val lines = AppJson.decodeFromString(ListSerializer(DiffLine.serializer()), file.readText(Charsets.UTF_8))
            file.setLastModified(System.currentTimeMillis())
            FileDiffState.Loaded(
                lines = lines,
                totalParsedLines = lines.size,
                isLocallyTruncated = false,
                isProviderTruncated = false,
                truncationReason = null,
                byteCount = file.length(),
                sessionBudgetRemainingBytes = -1L,
            )
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    @Synchronized
    fun write(key: String, value: FileDiffState.Loaded) {
        if (value.isLocallyTruncated || value.isProviderTruncated || value.lines.isEmpty()) return
        try {
            directory.mkdirs()
            val file = File(directory, "$key.json")
            val tmp = File(directory, "$key.tmp")
            tmp.writeText(AppJson.encodeToString(ListSerializer(DiffLine.serializer()), value.lines), Charsets.UTF_8)
            tmp.renameTo(file)
            evictIfNeeded()
        } catch (_: Exception) {
            // Cache writes are best-effort and must never break viewing.
        }
    }

    @Synchronized
    fun clearAll() {
        try {
            directory.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    private fun evictIfNeeded() {
        val files = directory.listFiles { f -> f.extension == "json" } ?: return
        val now = System.currentTimeMillis()
        files.filter { now - it.lastModified() > maxAgeMs }.forEach { it.delete() }
        val remaining = (directory.listFiles { f -> f.extension == "json" } ?: emptyArray()).toMutableList()
        var total = remaining.sumOf { it.length() }
        if (total <= maxTotalBytes) return
        remaining.sortBy { it.lastModified() }
        for (f in remaining) {
            if (total <= maxTotalBytes * 8 / 10) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    companion object {
        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
