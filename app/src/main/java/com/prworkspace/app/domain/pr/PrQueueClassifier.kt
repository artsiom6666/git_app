package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace

object PrQueueClassifier {
    /**
     * Priority:
     * 1. NEEDS_ATTENTION: open PR authored by accountId with >=1 current unresolved requested changes.
     * 2. ASSIGNED_TO_ME: open PR where accountId is requested reviewer or assignee.
     * 3. MY_OPEN_PRS: remaining open PR authored by accountId.
     */
    fun sectionFor(pr: PullRequestSummary, accountId: String): PrSection? {
        if (pr.state != PrState.OPEN) return null
        val authored = pr.authorId == accountId
        if (authored && pr.requestedChangeReviewerIds.isNotEmpty()) {
            return PrSection.NEEDS_ATTENTION
        }
        if (pr.reviewerIds.contains(accountId) || pr.assigneeIds.contains(accountId)) {
            return PrSection.ASSIGNED_TO_ME
        }
        if (authored) {
            return PrSection.MY_OPEN_PRS
        }
        return null
    }

    /**
     * Deduplicates by (workspaceId, repositoryId, prId) using section priority and sorts each
     * section by most recently provider-updated first. Returns map entries in exact section order.
     */
    fun group(items: List<PullRequestItem>): Map<PrSection, List<PullRequestItem>> {
        val deduped = LinkedHashMap<String, PullRequestItem>()
        val sortedByPriority = items.sortedWith(
            compareBy<PullRequestItem> { it.section.ordinal }
                .thenByDescending { it.pr.updatedAt }
                .thenByDescending { it.pr.number }
        )
        for (item in sortedByPriority) {
            val key = "${item.workspace.id}:${item.pr.repositoryId}:${item.pr.id}"
            val existing = deduped[key]
            if (existing == null || item.section.ordinal < existing.section.ordinal) {
                deduped[key] = item
            }
        }
        val result = LinkedHashMap<PrSection, List<PullRequestItem>>()
        for (section in PrSection.entries) {
            result[section] = deduped.values
                .filter { it.section == section }
                .sortedWith(compareByDescending<PullRequestItem> { it.pr.updatedAt }.thenByDescending { it.pr.number })
        }
        return result
    }

    fun buildForWorkspaces(
        workspaces: List<Workspace>,
        prsByWorkspace: Map<String, List<PullRequestSummary>>,
        repositoryFilter: String? = null,
    ): Map<PrSection, List<PullRequestItem>> {
        val items = mutableListOf<PullRequestItem>()
        for (workspace in workspaces) {
            if (!workspace.enabled) continue
            val list = prsByWorkspace[workspace.id].orEmpty()
            for (pr in list) {
                if (repositoryFilter != null && pr.repositoryFullName != repositoryFilter) continue
                val section = sectionFor(pr, workspace.accountId) ?: continue
                items.add(PullRequestItem(workspace, pr, section))
            }
        }
        return group(items)
    }

    fun buildForWorkspace(
        workspace: Workspace,
        prs: List<PullRequestSummary>,
        repositoryFilter: String? = null,
    ): Map<PrSection, List<PullRequestItem>> {
        if (!workspace.enabled) return group(emptyList())
        val items = prs.mapNotNull { pr ->
            if (repositoryFilter != null && pr.repositoryFullName != repositoryFilter) return@mapNotNull null
            val section = sectionFor(pr, workspace.accountId) ?: return@mapNotNull null
            PullRequestItem(workspace, pr, section)
        }
        return group(items)
    }
}
