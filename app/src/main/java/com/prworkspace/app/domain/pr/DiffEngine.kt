package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.DiffLine
import com.prworkspace.app.core.model.DiffLineKind
import com.prworkspace.app.core.model.DiffUnavailableReason
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

data class DiffBudgetConfig(
    val maxInlinePatchBytes: Long = 2L * 1024 * 1024,
    val maxParsedLinesPerFile: Int = 10_000,
    val initialRenderedLines: Int = 1_000,
    val renderChunkSize: Int = 1_000,
    val maxLineChars: Int = 20_000,
    val maxSessionDownloadBytes: Long = 20L * 1024 * 1024,
)

/** Thread-safe per-PR-viewing-session download budget. */
class SessionDiffBudget(val config: DiffBudgetConfig = DiffBudgetConfig()) {
    private val lock = Any()
    private var spentBytes: Long = 0L
    private var extraBudget: Long = 0L

    fun limitBytes(): Long = synchronized(lock) { config.maxSessionDownloadBytes + extraBudget }

    fun remainingBytes(): Long = synchronized(lock) {
        (config.maxSessionDownloadBytes + extraBudget - spentBytes).coerceAtLeast(0L)
    }

    fun spentBytes(): Long = synchronized(lock) { spentBytes }

    fun recordSpent(bytes: Long) {
        if (bytes <= 0L) return
        synchronized(lock) { spentBytes += bytes }
    }

    fun extendBudget(extraBytes: Long) {
        if (extraBytes <= 0L) return
        synchronized(lock) { extraBudget += extraBytes }
    }
}

private class CountingInputStream(private val source: InputStream) : InputStream() {
    var bytesRead: Long = 0L
        private set

    override fun read(): Int {
        val b = source.read()
        if (b >= 0) bytesRead++
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = source.read(b, off, len)
        if (n > 0) bytesRead += n
        return n
    }

    override fun close() = source.close()
}

private class BoundedLine(val text: String, val wasTruncated: Boolean, val rawChars: Int)

private class BoundedLineReader(private val reader: java.io.Reader, private val maxChars: Int) {
    private val charBuf = CharArray(maxChars.coerceAtLeast(1))

    fun readLine(): BoundedLine? {
        var length = 0
        var rawChars = 0
        var sawAny = false
        while (true) {
            val c = reader.read()
            if (c == -1) {
                if (!sawAny) return null
                break
            }
            sawAny = true
            if (c == '\n'.code) break
            rawChars++
            if (length < charBuf.size) {
                charBuf[length++] = c.toChar()
            }
        }
        var end = length
        if (end > 0 && charBuf[end - 1] == '\r') end--
        return BoundedLine(String(charBuf, 0, end), rawChars > maxChars, rawChars)
    }
}

object DiffEngine {
    private val hunkHeaderRegex = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

    private val generatedPathPatterns = listOf(
        Regex("(^|/)(package-lock\\.json|yarn\\.lock|pnpm-lock\\.yaml|Cargo\\.lock|poetry\\.lock)$"),
        Regex("\\.(min\\.js|min\\.css|map|pb\\.go)$"),
        Regex("(^|/)(generated|gen)/"),
    )

    fun isGeneratedPath(path: String): Boolean = generatedPathPatterns.any { it.containsMatchIn(path) }

    private data class MutableDiffLine(
        val kind: DiffLineKind,
        val text: String,
        val oldLine: Int? = null,
        val newLine: Int? = null,
        val position: Int? = null,
        val truncated: Boolean = false,
        val hunkIndex: Int = -1,
    )

    /**
     * Parses one file's patch from a stream with strict memory, line-length, and byte budgets.
     * Never loads a full raw diff into a String and never reads an unbounded single line.
     * When targetPath is provided, stops immediately after that file's diff section completes.
     */
    fun parseFilePatch(
        input: InputStream,
        targetPath: String? = null,
        config: DiffBudgetConfig = DiffBudgetConfig(),
        sessionBudget: SessionDiffBudget? = null,
        fileKnownGenerated: Boolean = false,
        patchBodyOnly: Boolean = false,
        shouldStop: () -> Boolean = { false },
    ): FileDiffState {
        val counting = CountingInputStream(input)
        val sessionLimit = sessionBudget?.limitBytes() ?: config.maxSessionDownloadBytes
        val maxStreamBytes = minOf(sessionLimit, config.maxInlinePatchBytes * 8)
            .coerceAtLeast(64L * 1024L)

        val reader = BoundedLineReader(
            java.io.BufferedReader(InputStreamReader(counting, StandardCharsets.UTF_8), 32 * 1024),
            config.maxLineChars,
        )

        var startedSection = patchBodyOnly
        var inTargetSection = patchBodyOnly
        var targetFileSeen = patchBodyOnly
        var binary = false
        var locallyTruncated = false
        var truncationReason: String? = null
        var providerIncomplete = false
        var currentHunkIndex = -1
        var oldRemaining = 0
        var newRemaining = 0
        var oldLineNo = 0
        var newLineNo = 0
        var diffPosition = 0
        var inHunk = false
        var sectionBytes = 0L
        var budgetStopped = false
        var lineCapReached = false

        val rawLines = ArrayList<MutableDiffLine>()
        val pathLabel = targetPath.orEmpty()

        fun stopIfBudget(): Boolean {
            val streamCapHit = counting.bytesRead >= maxStreamBytes
            val sessionCapHit = sessionBudget != null && counting.bytesRead >= sessionBudget.remainingBytes()
            val fileCapHit = sectionBytes > config.maxInlinePatchBytes
            if (streamCapHit || sessionCapHit || fileCapHit) {
                locallyTruncated = true
                budgetStopped = true
                truncationReason = when {
                    sessionCapHit -> "Session download budget (${sessionLimit / (1024 * 1024)} MiB) reached"
                    fileCapHit -> "Inline patch exceeds ${config.maxInlinePatchBytes / (1024 * 1024)} MiB per-file budget"
                    else -> "Streamed data exceeded local safety byte budget"
                }
                return true
            }
            if (rawLines.size >= config.maxParsedLinesPerFile) {
                locallyTruncated = true
                lineCapReached = true
                truncationReason = "Patch exceeds ${config.maxParsedLinesPerFile} parsed lines per file"
                return true
            }
            return false
        }

        while (true) {
            if (shouldStop()) break
            if (inTargetSection && stopIfBudget()) break

            val raw = reader.readLine()
            if (raw == null) {
                if (inTargetSection && inHunk && (oldRemaining > 0 || newRemaining > 0)) {
                    providerIncomplete = true
                }
                break
            }

            if (!inTargetSection) {
                if (raw.text.startsWith("diff --git ")) {
                    startedSection = true
                    val candidate = extractPathFromDiffGit(raw.text)
                    val isMatch = targetPath == null || candidate == targetPath ||
                        stripPrefix(candidate) == targetPath
                    if (isMatch) {
                        inTargetSection = true
                        targetFileSeen = true
                        sectionBytes = raw.rawChars.toLong() + 1
                        if (stopIfBudget()) break
                        continue
                    }
                } else if (startedSection && targetPath != null && raw.text.startsWith("+++ ")) {
                    val p = raw.text.removePrefix("+++ ").trim()
                    if (p != "/dev/null" && stripPrefix(p) == targetPath) {
                        inTargetSection = true
                        targetFileSeen = true
                    }
                }
                if (!inTargetSection) {
                    if (stopIfBudget()) break
                    continue
                }
            } else if (raw.text.startsWith("diff --git ")) {
                // Beginning of the next file in a multi-file diff: our file is complete.
                if (inHunk && (oldRemaining > 0 || newRemaining > 0)) {
                    providerIncomplete = true
                }
                break
            }

            sectionBytes += raw.rawChars + 1

            when {
                raw.text.startsWith("Binary files ") && raw.text.endsWith(" differ") -> {
                    inHunk = false
                    binary = true
                }
                raw.text.startsWith("GIT binary patch") -> {
                    inHunk = false
                    binary = true
                }
                raw.text.startsWith("@@ -") && hunkHeaderRegex.containsMatchIn(raw.text) -> {
                    if (inHunk && (oldRemaining > 0 || newRemaining > 0)) {
                        providerIncomplete = true
                    }
                    val match = hunkHeaderRegex.find(raw.text)!!
                    oldLineNo = match.groupValues[1].toIntOrNull() ?: 1
                    newLineNo = match.groupValues[3].toIntOrNull() ?: 1
                    oldRemaining = if (match.groupValues[2].isEmpty()) 1 else match.groupValues[2].toIntOrNull() ?: 0
                    newRemaining = if (match.groupValues[4].isEmpty()) 1 else match.groupValues[4].toIntOrNull() ?: 0
                    inHunk = true
                    currentHunkIndex++
                    diffPosition++
                    rawLines.add(MutableDiffLine(DiffLineKind.HUNK_HEADER, raw.text, position = diffPosition, hunkIndex = currentHunkIndex))
                }
                !inHunk -> {
                    // Pre-hunk file headers (diff --git, index, --- , +++ , mode lines) omitted from per-file line list
                }
                raw.text.startsWith("-") -> {
                    oldRemaining--
                    diffPosition++
                    rawLines.add(
                        MutableDiffLine(DiffLineKind.DELETION, raw.text.drop(1), oldLine = oldLineNo, position = diffPosition, truncated = raw.wasTruncated, hunkIndex = currentHunkIndex)
                    )
                    oldLineNo++
                }
                raw.text.startsWith("+") -> {
                    newRemaining--
                    diffPosition++
                    rawLines.add(
                        MutableDiffLine(DiffLineKind.ADDITION, raw.text.drop(1), newLine = newLineNo, position = diffPosition, truncated = raw.wasTruncated, hunkIndex = currentHunkIndex)
                    )
                    newLineNo++
                }
                raw.text.startsWith(" ") -> {
                    oldRemaining--
                    newRemaining--
                    diffPosition++
                    rawLines.add(
                        MutableDiffLine(DiffLineKind.CONTEXT, raw.text.drop(1), oldLine = oldLineNo, newLine = newLineNo, position = diffPosition, truncated = raw.wasTruncated, hunkIndex = currentHunkIndex)
                    )
                    oldLineNo++
                    newLineNo++
                }
                raw.text.startsWith("\\") -> {
                    diffPosition++
                    rawLines.add(MutableDiffLine(DiffLineKind.METADATA, raw.text, position = diffPosition, hunkIndex = currentHunkIndex))
                }
                else -> {
                    rawLines.add(MutableDiffLine(DiffLineKind.METADATA, raw.text, hunkIndex = currentHunkIndex))
                }
            }
        }

        sessionBudget?.recordSpent(counting.bytesRead)

        val lines = ArrayList<DiffLine>(rawLines.size)
        for (m in rawLines) {
            val target = when (m.kind) {
                DiffLineKind.ADDITION -> m.newLine?.let { InlineTarget(pathLabel, it, InlineSide.NEW, m.position) }
                DiffLineKind.DELETION -> m.oldLine?.let { InlineTarget(pathLabel, it, InlineSide.OLD, m.position) }
                DiffLineKind.CONTEXT -> m.newLine?.let { InlineTarget(pathLabel, it, InlineSide.NEW, m.position) }
                else -> null
            }
            lines.add(
                DiffLine(
                    index = lines.size,
                    kind = m.kind,
                    text = m.text,
                    oldLineNumber = m.oldLine,
                    newLineNumber = m.newLine,
                    position = m.position,
                    commentable = target != null && !m.truncated,
                    truncatedLine = m.truncated,
                    inlineTarget = if (m.truncated) null else target,
                    hunkIndex = m.hunkIndex,
                )
            )
        }

        val shouldDisableIncompleteComments = providerIncomplete || (locallyTruncated && (budgetStopped || lineCapReached))
        if (shouldDisableIncompleteComments && currentHunkIndex >= 0) {
            for (i in lines.indices.reversed()) {
                val l = lines[i]
                if (l.hunkIndex != currentHunkIndex) break
                if (l.kind == DiffLineKind.ADDITION || l.kind == DiffLineKind.DELETION || l.kind == DiffLineKind.CONTEXT) {
                    lines[i] = l.copy(commentable = false, inlineTarget = null)
                }
            }
        }

        if (binary) {
            return FileDiffState.Unavailable(
                DiffUnavailableReason.BINARY,
                "Binary file — text diff preview is unavailable. Open in the provider to inspect.",
            )
        }

        val effectiveGenerated = fileKnownGenerated || isGeneratedPath(pathLabel)
        if (locallyTruncated && effectiveGenerated && (budgetStopped || lineCapReached)) {
            return FileDiffState.Unavailable(
                DiffUnavailableReason.GENERATED_TOO_LARGE,
                "Generated or minified file exceeds the inline safety budget (${truncationReason ?: "size limit"}). Open in the provider to view.",
            )
        }

        val sessionExhausted = sessionBudget != null && sessionBudget.remainingBytes() <= 0L
        if (!targetFileSeen) {
            if (sessionExhausted) {
                return FileDiffState.Unavailable(
                    DiffUnavailableReason.BUDGET_EXHAUSTED,
                    "Session download budget reached. Extend the budget to continue loading diffs.",
                )
            }
            return FileDiffState.Unavailable(
                if (budgetStopped) DiffUnavailableReason.OVERSIZED else DiffUnavailableReason.NOT_FOUND,
                if (budgetStopped) {
                    truncationReason ?: "Diff stream exceeded local scan budget before reaching this file"
                } else {
                    "No patch content was found for this file in the diff stream."
                },
            )
        }

        val reasonParts = mutableListOf<String>()
        if (truncationReason != null) reasonParts.add(truncationReason!!)
        if (providerIncomplete) reasonParts.add("Provider diff ended mid-hunk — diff is not complete")
        if (lines.any { it.truncatedLine }) reasonParts.add("Long lines exceeding ${config.maxLineChars} characters were truncated")

        return FileDiffState.Loaded(
            lines = lines,
            totalParsedLines = rawLines.size,
            isLocallyTruncated = locallyTruncated,
            isProviderTruncated = providerIncomplete,
            truncationReason = if (reasonParts.isEmpty()) null else reasonParts.joinToString(" • "),
            byteCount = counting.bytesRead,
            sessionBudgetRemainingBytes = sessionBudget?.remainingBytes() ?: config.maxSessionDownloadBytes,
        )
    }

    private fun extractPathFromDiffGit(header: String): String {
        val rest = header.removePrefix("diff --git ").trim()
        val bIndex = rest.lastIndexOf(" b/")
        if (bIndex >= 0) return rest.substring(bIndex + 3)
        return rest.split(" ").lastOrNull()?.removePrefix("b/") ?: rest
    }

    private fun stripPrefix(p: String): String = p.removePrefix("a/").removePrefix("b/")
}
