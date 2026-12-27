package com.prworkspace.app

import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.domain.pr.PrSummaryMerger
import com.prworkspace.app.domain.pr.WorkspaceOpenPrs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceOpenPrsTest {
    private val ws = Workspace(
        id = "ws1", provider = ProviderType.GITHUB, displayName = "GH", providerOwnerOrWorkspace = "",
        accountId = "me-id", accountDisplayName = "Me", authKind = AuthKind.GITHUB_PAT, createdAt = 1L,
    )

    private fun pr(
        number: Long,
        title: String,
        authorId: String = "other",
        reviewerIds: List<String> = emptyList(),
        state: PrState = PrState.OPEN,
        repo: String = "acme/web",
        updatedAt: Long = number * 1000,
        requestedChanges: Set<String> = emptySet(),
    ) = PullRequestSummary(
        id = number.toString(), repositoryId = repo, repositoryFullName = repo, number = number,
        title = title, authorId = authorId, authorLogin = if (authorId == "me-id") "me" else "bob",
        sourceBranch = "feat-$number", targetBranch = "main", state = state,
        createdAt = number * 100, updatedAt = updatedAt, htmlUrl = "https://example.com/pr/$number",
        reviewerIds = reviewerIds, requestedChangeReviewerIds = requestedChanges,
    )

    @Test
    fun `all open prs includes unassigned non-authored open prs and excludes closed merged`() {
        val list = listOf(
            pr(1, "My CR", authorId = "me-id", requestedChanges = setOf("rev"), updatedAt = 500),
            pr(2, "Assigned to me", reviewerIds = listOf("me-id"), updatedAt = 400),
            pr(3, "Unrelated open PR", authorId = "other", updatedAt = 900),
            pr(4, "Merged PR", authorId = "other", state = PrState.MERGED, updatedAt = 800),
            pr(5, "Closed PR", authorId = "other", state = PrState.CLOSED, updatedAt = 700),
            pr(6, "Other repo PR", authorId = "other", repo = "acme/api", updatedAt = 600),
        )
        val priority = PrQueueClassifier.buildForWorkspace(ws, list)
        assertEquals(setOf(1L), priority[PrSection.NEEDS_ATTENTION]!!.map { it.pr.number }.toSet())
        assertEquals(listOf(2L), priority[PrSection.ASSIGNED_TO_ME]!!.map { it.pr.number })
        // Priority sections never show PR 3 (neither authored by nor assigned to me).
        assertFalse(priority.values.flatten().any { it.pr.number == 3L })

        val allOpen = WorkspaceOpenPrs.forWorkspace(list, ws)
        assertEquals(listOf(3L, 6L, 1L, 2L), allOpen.map { it.pr.number })
        assertTrue(allOpen.all { it.pr.state == PrState.OPEN })

        val filtered = WorkspaceOpenPrs.forWorkspace(list, ws, repositoryFilter = "acme/api")
        assertEquals(listOf(6L), filtered.map { it.pr.number })
    }

    @Test
    fun `search matches title repo number author branches and multi token queries`() {
        val p = pr(42, "Fix Auth Token Refresh", authorId = "other", repo = "acme/billing-service", updatedAt = 1)
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, ""))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "auth token"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "BILLING"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "#42"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "42"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "bob"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "feat-42"))
        assertTrue(WorkspaceOpenPrs.matchesQuery(p, "auth #42"))
        assertFalse(WorkspaceOpenPrs.matchesQuery(p, "auth #43"))
        assertFalse(WorkspaceOpenPrs.matchesQuery(p, "nonexistent"))
    }

    @Test
    fun `all open merge with reviewStatesLoaded=false preserves cached enriched review state`() {
        val cachedRich = pr(9, "Authored", authorId = "me-id", requestedChanges = setOf("rev-1"))
            .copy(reviewStatesLoaded = true)
        val lightAllOpen = pr(9, "Authored", authorId = "me-id", requestedChanges = emptySet())
            .copy(reviewStatesLoaded = false)
        val merged = PrSummaryMerger.mergeWithCache(lightAllOpen, cachedRich)
        assertEquals(setOf("rev-1"), merged.requestedChangeReviewerIds)
        assertTrue(merged.reviewStatesLoaded)
    }
}
