package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.PullRequestSummary

object PrSummaryMerger {
    /**
     * Merges a fresh summary (typically from a list endpoint) with a cached one so detail-only
     * fields and already-resolved review/conflict states are never wiped by lighter list payloads.
     */
    fun mergeWithCache(fresh: PullRequestSummary, cached: PullRequestSummary?): PullRequestSummary {
        if (cached == null) return fresh
        // If head SHA changed, previously computed mergeability and diff metadata may be stale.
        val headChanged = fresh.sourceSha != null && cached.sourceSha != null && fresh.sourceSha != cached.sourceSha

        return fresh.copy(
            description = fresh.description ?: cached.description,
            mergeability = when {
                headChanged -> fresh.mergeability
                fresh.mergeability != MergeabilityState.UNKNOWN -> fresh.mergeability
                else -> cached.mergeability
            },
            mergeableRaw = fresh.mergeableRaw ?: if (headChanged) null else cached.mergeableRaw,
            mergeableStateRaw = fresh.mergeableStateRaw ?: if (headChanged) null else cached.mergeableStateRaw,
            checkSummary = fresh.checkSummary ?: if (headChanged) null else cached.checkSummary,
            reviewSummary = if (fresh.reviewStatesLoaded && !headChanged) fresh.reviewSummary else cached.reviewSummary ?: fresh.reviewSummary,
            requestedChangeReviewerIds = if (fresh.reviewStatesLoaded && !headChanged) {
                fresh.requestedChangeReviewerIds
            } else {
                cached.requestedChangeReviewerIds
            },
            reviewStatesLoaded = fresh.reviewStatesLoaded || (cached.reviewStatesLoaded && !headChanged),
            additions = fresh.additions ?: cached.additions,
            deletions = fresh.deletions ?: cached.deletions,
            changedFilesCount = fresh.changedFilesCount ?: cached.changedFilesCount,
            providerMergeStrategies = if (fresh.providerMergeStrategies.isNotEmpty()) fresh.providerMergeStrategies else cached.providerMergeStrategies,
        )
    }
}
