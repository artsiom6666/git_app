package com.prworkspace.app.domain.pr

import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.model.AccountInfo
import com.prworkspace.app.core.model.BranchInfo
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CommitInfo
import com.prworkspace.app.core.model.CompareResult
import com.prworkspace.app.core.model.CreatedDraft
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityResult
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.SessionDiffBudget

data class PageResult<T>(
    val items: List<T>,
    val hasNext: Boolean,
    val nextCursor: String? = null,
    val totalCount: Int? = null,
)

data class FileListPage(
    val files: List<ChangedFile>,
    val page: Int,
    val hasNext: Boolean,
    val totalLoadedFiles: Int,
    val isListTruncatedByProvider: Boolean = false,
    val providerLimitNote: String? = null,
)

data class UpdateBranchResult(
    val started: Boolean,
    val message: String,
    val externalUrl: String? = null,
)

interface GitHostingProvider {
    val providerType: ProviderType
    val workspaceId: String

    suspend fun validateWorkspace(): AccountInfo

    suspend fun listRepositories(page: Int, perPage: Int = 50): PageResult<Repository>
    suspend fun listAssignedPullRequests(cursor: String? = null, pageSize: Int = 50): PageResult<PullRequestSummary>
    suspend fun listAuthoredPullRequests(cursor: String? = null, pageSize: Int = 50): PageResult<PullRequestSummary>

    /** Open PRs across repositories visible in this workspace (not limited to authored or review-assigned). */
    suspend fun listAllOpenPullRequests(cursor: String? = null, pageSize: Int = 50): PageResult<PullRequestSummary> =
        listAuthoredPullRequests(cursor, pageSize)

    /**
     * Lightweight total count of open PRs for the All open section without fetching PR pages.
     * Returns null when the provider/token cannot compute a count cheaply.
     */
    suspend fun countAllOpenPullRequests(): Int? = null

    /** Bounded-concurrency enrichment of current requested-changes state for non-GraphQL sources. */
    suspend fun enrichReviewStates(prs: List<PullRequestSummary>): List<PullRequestSummary>

    suspend fun getPullRequest(prKey: PrKey): PullRequestSummary
    suspend fun getCapabilities(pr: PullRequestSummary): ProviderCapabilities

    suspend fun getComments(prKey: PrKey): List<Comment>
    suspend fun getInlineComments(prKey: PrKey): List<Comment>

    /** Fetches general and inline comments together (lets providers sharing one endpoint fetch once). */
    suspend fun getAllComments(prKey: PrKey): Pair<List<Comment>, List<Comment>> =
        Pair(getComments(prKey), getInlineComments(prKey))
    suspend fun getReviews(prKey: PrKey): List<ReviewEvent>
    suspend fun getCommits(prKey: PrKey, page: Int = 1, perPage: Int = 100): PageResult<CommitInfo>
    suspend fun addGeneralComment(prKey: PrKey, body: String): Comment
    suspend fun addInlineComment(prKey: PrKey, target: InlineTarget, body: String, headSha: String): Comment

    suspend fun getChangedFilesPage(
        prKey: PrKey,
        page: Int,
        perPage: Int = 100,
        previousLoadedCount: Int = 0,
    ): FileListPage

    suspend fun loadFileDiff(
        pr: PullRequestSummary,
        file: ChangedFile,
        sessionBudget: SessionDiffBudget,
        config: DiffBudgetConfig,
    ): FileDiffState

    suspend fun listBranches(repositoryFullName: String, page: Int = 1, perPage: Int = 100): PageResult<BranchInfo>
    suspend fun listReviewerCandidates(repositoryFullName: String, query: String = ""): List<ReviewerCandidate>
    suspend fun compareBranches(repositoryFullName: String, targetBranch: String, sourceBranch: String): CompareResult

    suspend fun createDraftPullRequest(input: CreatePrInput): CreatedDraft
    suspend fun assignReviewers(pr: PullRequestSummary, reviewers: List<ReviewerCandidate>): Unit
    suspend fun publishPullRequest(pr: PullRequestSummary): PullRequestSummary
    suspend fun cancelPullRequest(pr: PullRequestSummary): PullRequestSummary
    suspend fun checkMergeability(pr: PullRequestSummary): MergeabilityResult

    suspend fun approve(prKey: PrKey, body: String?): Unit
    suspend fun requestChanges(prKey: PrKey, body: String?): Unit
    suspend fun merge(
        pr: PullRequestSummary,
        method: MergeStrategy,
        message: String?,
        closeSourceBranch: Boolean,
    ): MergeResultInfo

    suspend fun updateBranch(pr: PullRequestSummary): UpdateBranchResult
    suspend fun pollMergeTask(pr: PullRequestSummary, taskUrl: String): OperationState<MergeResultInfo>
}
