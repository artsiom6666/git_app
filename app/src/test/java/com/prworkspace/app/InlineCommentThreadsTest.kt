package com.prworkspace.app

import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.DiffLine
import com.prworkspace.app.core.model.DiffLineKind
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.domain.pr.InlineCommentThreads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InlineCommentThreadsTest {
    private fun comment(
        id: String,
        body: String,
        createdAt: Long,
        line: Int? = 12,
        originalLine: Int? = 12,
        side: InlineSide? = InlineSide.NEW,
        replyTo: String? = null,
        path: String? = "src/App.kt",
        position: Int? = null,
    ) = Comment(
        id = id, authorId = "u$id", authorName = "user$id", body = body, createdAt = createdAt,
        path = path, line = line, originalLine = originalLine, side = side, replyToId = replyTo,
        position = position, diffHunk = "@@ -10,2 +10,3 @@\n context\n+added line\n",
    )

    @Test
    fun `groups root replies and nested replies while keeping orphan replies visible`() {
        val root = comment("1", "Please guard this", 100)
        val reply = comment("2", "Done in next push", 200, line = null, path = null, replyTo = "1")
        val nested = comment("3", "Thanks, resolving", 300, replyTo = "2")
        val orphanReply = comment("4", "Reply whose parent is missing", 150, replyTo = "999")

        val threads = InlineCommentThreads.group(listOf(nested, orphanReply, reply, root))
        assertEquals(2, threads.size)
        val main = threads.first { it.root.id == "1" }
        assertEquals(listOf("2", "3"), main.replies.map { it.id })
        assertEquals("src/App.kt", main.anchorPath)
        assertEquals(12, main.anchorLine)
        assertNotNull(main.diffHunk)
        val orphan = threads.first { it.root.id == "4" }
        assertEquals(0, orphan.replies.size)
        assertEquals("999", orphan.root.replyToId)
    }

    @Test
    fun `matches NEW anchor on added line and OLD anchor on context or deleted line`() {
        val lines = listOf(
            DiffLine(index = 0, kind = DiffLineKind.HUNK_HEADER, text = "@@ -10,3 +10,4 @@"),
            DiffLine(
                index = 1, kind = DiffLineKind.CONTEXT, text = "ctx", oldLineNumber = 10, newLineNumber = 10,
                position = 1, inlineTarget = InlineTarget("src/App.kt", 10, InlineSide.NEW, 1),
            ),
            DiffLine(
                index = 2, kind = DiffLineKind.DELETION, text = "gone", oldLineNumber = 11, newLineNumber = null,
                position = 2, inlineTarget = InlineTarget("src/App.kt", 11, InlineSide.OLD, 2),
            ),
            DiffLine(
                index = 3, kind = DiffLineKind.ADDITION, text = "new", oldLineNumber = null, newLineNumber = 11,
                position = 3, inlineTarget = InlineTarget("src/App.kt", 11, InlineSide.NEW, 3),
            ),
        )
        val newThread = InlineCommentThreads.group(listOf(comment("a", "new", 1, line = 11, side = InlineSide.NEW))).first()
        val oldContextThread = InlineCommentThreads.group(listOf(comment("b", "old ctx", 1, line = 10, side = InlineSide.OLD))).first()
        val outdated = InlineCommentThreads.group(
            listOf(comment("c", "outdated", 1, line = null, originalLine = 11, side = InlineSide.NEW))
        ).first()
        val positionFallback = InlineCommentThreads.group(
            listOf(comment("d", "pos", 1, line = 999, side = InlineSide.NEW, position = 2))
        ).first()

        assertEquals(3, InlineCommentThreads.findAnchorLineIndex(lines, newThread))
        // Context line inlineTarget is NEW side, so OLD-side anchor must still find line 10 via oldLineNumber.
        assertEquals(1, InlineCommentThreads.findAnchorLineIndex(lines, oldContextThread))
        assertEquals(3, InlineCommentThreads.findAnchorLineIndex(lines, outdated))
        assertEquals(2, InlineCommentThreads.findAnchorLineIndex(lines, positionFallback))
        assertNull(InlineCommentThreads.findAnchorLineIndex(emptyList(), newThread))
    }

    @Test
    fun `anchor label distinguishes old side and outdated lines`() {
        val oldThread = InlineCommentThreads.group(listOf(comment("o", "old", 1, line = 7, side = InlineSide.OLD))).first()
        assertEquals("Line 7 (old side)", InlineCommentThreads.anchorLabel(oldThread))
        val outdated = InlineCommentThreads.group(
            listOf(comment("u", "gone", 1, line = null, originalLine = 42, side = InlineSide.NEW))
        ).first()
        assertEquals("Original line 42 (outdated)", InlineCommentThreads.anchorLabel(outdated))
    }
}
