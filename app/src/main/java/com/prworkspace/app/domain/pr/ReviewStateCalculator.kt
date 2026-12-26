package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.MyReviewState
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewEventState
import com.prworkspace.app.core.model.ReviewSummary

object ReviewStateCalculator {
    /**
     * Computes reviewers who currently have an unresolved CHANGES_REQUESTED.
     *
     * Rules:
     * - DISMISSED reviews are void (GitHub mutates the review's state to DISMISSED rather than
     *   adding a new review row) so they are excluded from the timeline.
     * - COMMENTED and PENDING reviews do not supersede an outstanding CHANGES_REQUESTED.
     * - APPROVED supersedes an earlier CHANGES_REQUESTED by the same reviewer, and a later
     *   CHANGES_REQUESTED re-activates it.
     * - Ordering is by submittedAt, tie-broken by numeric review id when available.
     */
    fun currentRequestedChangeReviewerIds(events: List<ReviewEvent>): Set<String> {
        return latestDecisiveStatePerReviewer(events)
            .filterValues { it == ReviewEventState.CHANGES_REQUESTED }
            .keys
    }

    fun latestDecisiveStatePerReviewer(events: List<ReviewEvent>): Map<String, ReviewEventState> {
        val result = LinkedHashMap<String, ReviewEventState>()
        events.asSequence()
            .filter { it.reviewerId.isNotBlank() }
            .filter { it.state == ReviewEventState.APPROVED || it.state == ReviewEventState.CHANGES_REQUESTED }
            .sortedWith(compareBy({ it.submittedAt }, { it.id.toLongOrNull() ?: 0L }))
            .forEach { result[it.reviewerId] = it.state }
        return result
    }

    fun summaryForAccount(
        events: List<ReviewEvent>,
        accountId: String,
        requestedReviewerIds: List<String>,
    ): ReviewSummary {
        val latest = latestDecisiveStatePerReviewer(events)
        val approvals = latest.values.count { it == ReviewEventState.APPROVED }
        val changes = currentRequestedChangeReviewerIds(events).size
        val pending = (requestedReviewerIds.toSet() - latest.keys).size

        val myLatestReview = events
            .filter { it.reviewerId == accountId && it.state != ReviewEventState.DISMISSED }
            .maxWithOrNull(compareBy({ it.submittedAt }, { it.id.toLongOrNull() ?: 0L }))

        val myState = when (myLatestReview?.state) {
            ReviewEventState.APPROVED -> MyReviewState.APPROVED
            ReviewEventState.CHANGES_REQUESTED -> MyReviewState.CHANGES_REQUESTED
            ReviewEventState.COMMENTED -> MyReviewState.COMMENTED
            ReviewEventState.PENDING -> MyReviewState.PENDING
            else -> MyReviewState.NONE
        }

        return ReviewSummary(
            approvals = approvals,
            changesRequested = changes,
            pendingReviewers = pending,
            myReviewState = myState,
        )
    }
}
