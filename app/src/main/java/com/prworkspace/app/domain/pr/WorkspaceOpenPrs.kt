package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace

object WorkspaceOpenPrs {
    const val ALL_OPEN_SECTION_ID: String = "ALL_OPEN"
    const val ALL_OPEN_SECTION_TITLE: String = "All open PRs"

    /**
     * All open PRs cached for this workspace (including PRs neither authored by nor assigned to the user),
     * deduplicated and sorted most recently updated first. Preserves natural section tag per PR for card styling.
     */
    fun forWorkspace(
        prs: List<PullRequestSummary>,
        workspace: Workspace,
        repositoryFilter: String? = null,
    ): List<PullRequestItem> {
        return prs.asSequence()
            .filter { it.state == PrState.OPEN }
            .filter { repositoryFilter == null || it.repositoryFullName == repositoryFilter }
            .distinctBy { "${it.repositoryId}:${it.id}" }
            .sortedWith(compareByDescending<PullRequestSummary> { it.updatedAt }.thenByDescending { it.number })
            .map { pr ->
                val naturalSection = PrQueueClassifier.sectionFor(pr, workspace.accountId) ?: PrSection.MY_OPEN_PRS
                PullRequestItem(workspace, pr, naturalSection)
            }
            .toList()
    }

    /** Multi-token AND search across title, repo name/full name, PR number (#123 or 123), author, and branches. */
    fun matchesQuery(pr: PullRequestSummary, query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        val tokens = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val shortRepo = pr.repositoryFullName.substringAfterLast('/').lowercase()
        val fullRepo = pr.repositoryFullName.lowercase()
        val title = pr.title.lowercase()
        val author = pr.authorLogin.lowercase()
        val src = pr.sourceBranch.lowercase()
        val dst = pr.targetBranch.lowercase()
        val numStr = pr.number.toString()
        return tokens.all { token ->
            val numQuery = token.removePrefix("#")
            title.contains(token) ||
                fullRepo.contains(token) ||
                shortRepo.contains(token) ||
                author.contains(token) ||
                src.contains(token) ||
                dst.contains(token) ||
                (numQuery.isNotEmpty() && numQuery.all { it.isDigit() } && numStr.startsWith(numQuery))
        }
    }
}
