package com.prworkspace.app

import com.prworkspace.app.core.model.DiffLineKind
import com.prworkspace.app.core.model.DiffUnavailableReason
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.DiffEngine
import com.prworkspace.app.domain.pr.SessionDiffBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class DiffEngineTest {
    private fun samplePatch() = """
diff --git a/src/App.kt b/src/App.kt
index 1111111..2222222 100644
--- a/src/App.kt
+++ b/src/App.kt
@@ -1,3 +1,4 @@
 line one
-old line
+new line one
+new line two
 context tail
@@ -20,2 +21,2 @@
 keep twenty
-del twenty one
+add twenty one
""".trimIndent() + "\n"

    @Test
    fun `context add delete line numbers and provider positions and inline targets`() {
        val state = DiffEngine.parseFilePatch(samplePatch().byteInputStream(), targetPath = "src/App.kt")
        assertTrue(state is FileDiffState.Loaded)
        val loaded = state as FileDiffState.Loaded
        assertFalse(loaded.isLocallyTruncated)
        assertFalse(loaded.isProviderTruncated)

        val hunkHeaders = loaded.lines.filter { it.kind == DiffLineKind.HUNK_HEADER }
        assertEquals(2, hunkHeaders.size)
        assertEquals(1, hunkHeaders[0].position) // GitHub diff position starts at 1 for first @@ header
        assertEquals(7, hunkHeaders[1].position)

        assertFalse(hunkHeaders[0].commentable)
        assertNull(hunkHeaders[0].inlineTarget)

        val adds = loaded.lines.filter { it.kind == DiffLineKind.ADDITION }
        assertEquals(listOf(2, 3, 22), adds.map { it.newLineNumber })
        // Pure add oldLineNumber is null (we track newLine only on additions)
        assertNull(adds[0].oldLineNumber)
        assertTrue(adds.all { it.commentable })
        assertTrue(adds.all { it.inlineTarget?.side == InlineSide.NEW && it.inlineTarget.path == "src/App.kt" })

        val dels = loaded.lines.filter { it.kind == DiffLineKind.DELETION }
        assertEquals(listOf(2, 21), dels.map { it.oldLineNumber })
        assertTrue(dels.all { it.inlineTarget?.side == InlineSide.OLD })
    }

    @Test
    fun `binary file returns explicit BINARY state`() {
        val binaryDiff = """
diff --git a/logo.png b/logo.png
index 000000..111111 100644
Binary files a/logo.png and b/logo.png differ
""".trimIndent()
        val state = DiffEngine.parseFilePatch(binaryDiff.byteInputStream(), targetPath = "logo.png")
        assertTrue(state is FileDiffState.Unavailable)
        assertEquals(DiffUnavailableReason.BINARY, (state as FileDiffState.Unavailable).reason)
    }

    @Test
    fun `very long minified line bounded to maxLineChars and not commentable`() {
        val longLine = "+const x=" + "a".repeat(500_000) + ";"
        val patch = """
diff --git a/bundle.min.js b/bundle.min.js
--- a/bundle.min.js
+++ b/bundle.min.js
@@ -1,1 +1,2 @@
 old
$longLine
""".trimIndent()

        val config = DiffBudgetConfig(maxLineChars = 20_000)
        val start = System.currentTimeMillis()
        val state = DiffEngine.parseFilePatch(ByteArrayInputStream(patch.toByteArray()), targetPath = "bundle.min.js", config = config)
        val elapsed = System.currentTimeMillis() - start
        assertTrue("Parser took too long: $elapsed ms", elapsed < 5_000L)

        // Minified + truncated line: either Loaded with truncatedLine flagged or GENERATED_TOO_LARGE — verify bounded line length
        if (state is FileDiffState.Loaded) {
            val longLines = state.lines.filter { it.truncatedLine }
            assertTrue(longLines.isNotEmpty())
            assertTrue(longLines.all { it.text.length <= config.maxLineChars })
            assertTrue(longLines.all { !it.commentable && it.inlineTarget == null })
        }
    }

    @Test
    fun `line count cap stops at maxParsedLines and disables comments on truncated hunk`() {
        val sb = StringBuilder("diff --git a/big.txt b/big.txt\n--- a/big.txt\n+++ b/big.txt\n@@ -1,1 +1,30000 @@\n")
        sb.append(" keep\n")
        for (i in 0 until 25_000) sb.append("+line $i\n")
        val config = DiffBudgetConfig(maxParsedLinesPerFile = 10_000, maxInlinePatchBytes = 2L * 1024 * 1024)
        val state = DiffEngine.parseFilePatch(sb.toString().byteInputStream(), targetPath = "big.txt", config = config) as FileDiffState.Loaded
        assertTrue(state.isLocallyTruncated)
        assertNotNull(state.truncationReason)
        assertTrue(state.lines.size <= 10_000)
        // Lines in last incomplete/truncated hunk disabled for inline comments
        val codeLines = state.lines.filter { it.kind != DiffLineKind.METADATA && it.kind != DiffLineKind.HUNK_HEADER }
        assertTrue(codeLines.isNotEmpty())
        assertTrue(codeLines.all { !it.commentable })
    }

    @Test
    fun `provider incomplete hunk flagged isProviderTruncated and disables comments`() {
        val patch = """
diff --git a/a.txt b/a.txt
--- a/a.txt
+++ b/a.txt
@@ -1,2 +1,5 @@
 keep
+one
""".trimIndent() + "\n"
        val state = DiffEngine.parseFilePatch(patch.byteInputStream(), targetPath = "a.txt") as FileDiffState.Loaded
        assertTrue(state.isProviderTruncated)
        val code = state.lines.filter { it.kind == DiffLineKind.ADDITION || it.kind == DiffLineKind.CONTEXT }
        assertTrue(code.isNotEmpty())
        assertTrue(code.all { !it.commentable })
    }

    @Test
    fun `target file extracted from multi-file stream and stops before next file`() {
        val multi = buildString {
            append("diff --git a/first.txt b/first.txt\n--- a/first.txt\n+++ b/first.txt\n@@ -1 +1 @@\n-old\n+new\n")
            append("diff --git a/target.txt b/target.txt\n--- a/target.txt\n+++ b/target.txt\n@@ -5,2 +5,2 @@\n")
            append(" ctx\n-removed here\n+added here\n")
            append("diff --git a/third.txt b/third.txt\n--- a/third.txt\n+++ b/third.txt\n@@ -1 +1 @@\n-x\n+y\n")
            append("diff --git a/fourth.txt b/fourth.txt\n")
        }
        val state = DiffEngine.parseFilePatch(multi.byteInputStream(), targetPath = "target.txt") as FileDiffState.Loaded
        assertFalse(state.isProviderTruncated)
        assertFalse(state.isLocallyTruncated)
        val texts = state.lines.map { it.text }
        assertTrue(texts.any { it == "added here" })
        assertFalse(texts.any { it == "new" })
        assertFalse(texts.any { it == "y" })
        // Exact line numbers for target file only
        val add = state.lines.first { it.kind == DiffLineKind.ADDITION }
        assertEquals(6, add.newLineNumber)
    }

    @Test
    fun `session budget limits spending and extendBudget raises limit`() {
        val config = DiffBudgetConfig(maxSessionDownloadBytes = 512, maxInlinePatchBytes = 1 * 1024 * 1024)
        val budget = SessionDiffBudget(config)
        assertEquals(512L, budget.remainingBytes())
        val hugePatch = buildString {
            append("diff --git a/big.txt b/big.txt\n--- a/big.txt\n+++ b/big.txt\n@@ -1,1 +1,100000 @@\n")
            for (i in 0 until 50_000) append("+abcdefghijklmnop$i\n")
        }
        val state = DiffEngine.parseFilePatch(hugePatch.byteInputStream(), targetPath = "big.txt", config = config, sessionBudget = budget)
        assertTrue(state is FileDiffState.Loaded || state is FileDiffState.Unavailable)
        assertTrue(budget.remainingBytes() < 512L || budget.spentBytes() > 0L)
        budget.extendBudget(100_000)
        assertTrue(budget.limitBytes() >= 100_512L)
    }

    @Test
    fun `patchBodyOnly parses inline files patch starting at hunk header without diff --git`() {
        val patchBody = "@@ -10,2 +10,3 @@\n keep\n-old\n+new one\n+new two\n"
        val state = DiffEngine.parseFilePatch(patchBody.byteInputStream(), targetPath = "src/export.ts", patchBodyOnly = true) as FileDiffState.Loaded
        assertFalse(state.isProviderTruncated)
        assertFalse(state.isLocallyTruncated)
        val adds = state.lines.filter { it.kind == DiffLineKind.ADDITION }
        assertEquals(listOf(11, 12), adds.map { it.newLineNumber })
        assertTrue(adds.all { it.commentable && it.inlineTarget?.path == "src/export.ts" })
    }
}
