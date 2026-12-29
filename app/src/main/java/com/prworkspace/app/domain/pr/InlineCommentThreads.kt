package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.DiffLine
import com.prworkspace.app.core.model.DiffLineKind
import com.prworkspace.app.core.model.InlineSide

data class InlineCommentThread(
    val root: Comment,
    val replies: List<Comment>,
) {
    val anchorPath: String?
        get() = root.path ?: replies.firstNotNullOfOrNull { it.path }

    val anchorLine: Int?
        get() = root.line ?: root.originalLine ?: replies.firstNotNullOfOrNull { it.line ?: it.originalLine }

    val side: InlineSide
        get() = root.side ?: replies.firstNotNullOfOrNull { it.side } ?: InlineSide.NEW

    val diffHunk: String?
        get() = root.diffHunk?.takeIf { it.isNotBlank() }
            ?: replies.firstNotNullOfOrNull { it.diffHunk?.takeIf { h -> h.isNotBlank() } }
}

object InlineCommentThreads {
    /**
     * Groups review comments into threads by root comment, following replyToId chains (including nested
     * replies and multi-level Bitbucket/GitHub parents). Replies whose parent is missing from the payload
     * are treated as standalone roots so no comment is ever dropped.
     */
    fun group(comments: List<Comment>): List<InlineCommentThread> {
        if (comments.isEmpty()) return emptyList()
        val byId = comments.associateBy { it.id }

        fun rootOf(c: Comment): Comment {
            var cur = c
            val seen = HashSet<String>()
            while (cur.replyToId != null && seen.add(cur.id)) {
                val parent = byId[cur.replyToId] ?: break
                cur = parent
            }
            return cur
        }

        val buckets = LinkedHashMap<String, MutableList<Comment>>()
        for (c in comments.sortedBy { it.createdAt }) {
            buckets.getOrPut(rootOf(c).id) { mutableListOf() }.add(c)
        }
        return buckets.values.map { group ->
            val sorted = group.sortedBy { it.createdAt }
            val root = sorted.first()
            InlineCommentThread(root = root, replies = sorted.drop(1))
        }.sortedBy { it.root.createdAt }
    }

    fun anchorLabel(thread: InlineCommentThread): String {
        val line = thread.root.line
        return when {
            line != null && thread.side == InlineSide.OLD -> "Line $line (old side)"
            line != null -> "Line $line"
            thread.root.originalLine != null -> "Original line ${thread.root.originalLine} (outdated)"
            else -> "Line unavailable (outdated)"
        }
    }

    /** Finds the best matching diff line index (in [lines]) for an inline thread anchor. */
    fun findAnchorLineIndex(lines: List<DiffLine>, thread: InlineCommentThread): Int? {
        val anchorLine = thread.anchorLine
        val side = thread.side
        if (anchorLine != null && anchorLine > 0) {
            val exact = lines.indexOfFirst { l ->
                val t = l.inlineTarget
                t != null && t.side == side && t.line == anchorLine
            }
            if (exact >= 0) return exact

            val byFileLine = lines.indexOfFirst { l ->
                val isCode = l.kind == DiffLineKind.ADDITION || l.kind == DiffLineKind.DELETION || l.kind == DiffLineKind.CONTEXT
                isCode && if (side == InlineSide.OLD) l.oldLineNumber == anchorLine else l.newLineNumber == anchorLine
            }
            if (byFileLine >= 0) return byFileLine
        }
        val pos = thread.root.position
        if (pos != null && pos > 0) {
            val byPos = lines.indexOfFirst { it.position == pos }
            if (byPos >= 0) return byPos
        }
        return null
    }
}
