package com.prworkspace.app

import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewEventState
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.domain.pr.ReviewStateCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueAndReviewStateTest {
    private fun ws(id: String, accountId: String, provider: ProviderType = ProviderType.GITHUB) = Workspace(
        id = id, provider = provider, displayName = "ws-$id", providerOwnerOrWorkspace = "scope",
        accountId = accountId, accountDisplayName = "User $accountId",
        authKind = if (provider == ProviderType.GITHUB) AuthKind.GITHUB_PAT else AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
        createdAt = 1L,
    )

    private fun pr(
        id: Long,
        authorId: String,
        reviewerIds: List<String> = emptyList(),
        assigneeIds: List<String> = emptyList(),
        requestedChanges: Set<String> = emptySet(),
        updatedAt: Long = 100L,
        open: Boolean = true,
        repoFull: String = "org/repo",
    ) = PullRequestSummary(
        id = id.toString(), repositoryId = repoFull, repositoryFullName = repoFull, number = id,
        title = "PR $id", authorId = authorId, authorLogin = "author$id",
        sourceBranch = "feat", targetBranch = "main", createdAt = updatedAt - 1000, updatedAt = updatedAt,
        htmlUrl = "https://example.com/$id", reviewerIds = reviewerIds, assigneeIds = assigneeIds,
        requestedChangeReviewerIds = requestedChanges,
        state = if (open) com.prworkspace.app.core.model.PrState.OPEN else com.prworkspace.app.core.model.PrState.CLOSED,
    )

    @Test
    fun `priority order is attention then assigned then authored`() {
        val account = "42"
        assertEquals(PrSection.NEEDS_ATTENTION, PrQueueClassifier.sectionFor(pr(1, account, reviewerIds = listOf("99"), requestedChanges = setOf("99")), account))
        assertEquals(PrSection.ASSIGNED_TO_ME, PrQueueClassifier.sectionFor(pr(2, "other", reviewerIds = listOf(account)), account))
        assertEquals(PrSection.ASSIGNED_TO_ME, PrQueueClassifier.sectionFor(pr(3, "other", assigneeIds = listOf(account)), account))
        assertEquals(PrSection.MY_OPEN_PRS, PrQueueClassifier.sectionFor(pr(4, account), account))
        assertNull(PrQueueClassifier.sectionFor(pr(5, "other"), account))
        assertNull(PrQueueClassifier.sectionFor(pr(6, account, requestedChanges = setOf("99"), open = false), account))
    }

    @Test
    fun `group deduplicates across sections by workspace repo pr and sorts by updatedAt desc`() {
        val workspace = ws("w1", "me")
        val input = listOf(
            PullRequestItem(workspace, pr(10, "me", updatedAt = 100L), PrSection.MY_OPEN_PRS),
            PullRequestItem(workspace, pr(10, "me", reviewerIds = listOf("me"), updatedAt = 100L), PrSection.ASSIGNED_TO_ME),
            PullRequestItem(workspace, pr(20, "other", reviewerIds = listOf("me"), updatedAt = 500L), PrSection.ASSIGNED_TO_ME),
            PullRequestItem(workspace, pr(30, "me", requestedChanges = setOf("r"), updatedAt = 200L), PrSection.NEEDS_ATTENTION),
            PullRequestItem(workspace, pr(31, "me", requestedChanges = setOf("r"), updatedAt = 800L), PrSection.NEEDS_ATTENTION),
        )
        val grouped = PrQueueClassifier.group(input)
        assertEquals(listOf(PrSection.NEEDS_ATTENTION, PrSection.ASSIGNED_TO_ME, PrSection.MY_OPEN_PRS), grouped.keys.toList())
        assertEquals(listOf(31L, 30L), grouped[PrSection.NEEDS_ATTENTION]!!.map { it.pr.number })
        // PR 10 deduped into ASSIGNED_TO_ME (higher priority than MY_OPEN_PRS) and not duplicated in MY_OPEN_PRS
        assertEquals(listOf(20L, 10L), grouped[PrSection.ASSIGNED_TO_ME]!!.map { it.pr.number })
        assertTrue(grouped[PrSection.MY_OPEN_PRS]!!.isEmpty())
    }

    @Test
    fun `section headers present even when empty and two workspaces stay isolated`() {
        val w1 = ws("w1", "111")
        val w2 = ws("w2", "222")
        val prsMap = mapOf(
            "w1" to listOf(pr(1, "111", requestedChanges = setOf("r"))),
            "w2" to listOf(pr(1, "222")), // same PR number in another workspace belongs to workspace 2
        )
        val grouped = PrQueueClassifier.buildForWorkspaces(listOf(w1, w2), prsMap)
        assertEquals(3, grouped.size)
        assertEquals(1, grouped[PrSection.NEEDS_ATTENTION]!!.size)
        assertEquals("w1", grouped[PrSection.NEEDS_ATTENTION]!!.first().workspace.id)
        assertEquals(1, grouped[PrSection.MY_OPEN_PRS]!!.size)
        assertEquals("w2", grouped[PrSection.MY_OPEN_PRS]!!.first().workspace.id)
        assertTrue(grouped[PrSection.ASSIGNED_TO_ME]!!.isEmpty())
    }

    @Test
    fun `disabled workspace excluded from aggregate`() {
        val w1 = ws("w1", "111").copy(enabled = false)
        val grouped = PrQueueClassifier.buildForWorkspaces(listOf(w1), mapOf("w1" to listOf(pr(1, "111"))))
        assertEquals(0, grouped.values.sumOf { it.size })
    }

    @Test
    fun `superseded requested changes resolved by later approval dismissal or newer CR`() {
        val t0 = 1_000L
        val events = listOf(
            ReviewEvent("1", "r1", "alice", ReviewEventState.CHANGES_REQUESTED, t0 + 100),
            ReviewEvent("2", "r2", "bob", ReviewEventState.CHANGES_REQUESTED, t0 + 150),
            // bob commented afterwards: does NOT clear his requested changes
            ReviewEvent("3", "r2", "bob", ReviewEventState.COMMENTED, t0 + 200),
            // alice approved afterwards: DOES clear hers
            ReviewEvent("4", "r1", "alice", ReviewEventState.APPROVED, t0 + 300),
        )
        assertEquals(setOf("r2"), ReviewStateCalculator.currentRequestedChangeReviewerIds(events))

        // A subsequent new CR after approval re-activates
        val withNewCr = events + ReviewEvent("5", "r1", "alice", ReviewEventState.CHANGES_REQUESTED, t0 + 400)
        assertEquals(setOf("r1", "r2"), ReviewStateCalculator.currentRequestedChangeReviewerIds(withNewCr))

        // Dismissed reviews are void and excluded
        val dismissed = listOf(
            ReviewEvent("10", "r3", "carol", ReviewEventState.DISMISSED, t0 + 100),
            ReviewEvent("11", "r3", "carol", ReviewEventState.COMMENTED, t0 + 120),
        )
        assertTrue(ReviewStateCalculator.currentRequestedChangeReviewerIds(dismissed).isEmpty())
        assertFalse(ReviewStateCalculator.summaryForAccount(events, "r1", listOf("r1", "r2")).changesRequested == 0)
        val summaryForAlice = ReviewStateCalculator.summaryForAccount(events, "r1", listOf("r1", "r2"))
        assertEquals(com.prworkspace.app.core.model.MyReviewState.APPROVED, summaryForAlice.myReviewState)
    }
}
