package com.prworkspace.app.core.model

import kotlinx.serialization.Serializable

enum class ProviderType { GITHUB, BITBUCKET }

enum class AuthKind { GITHUB_PAT, BITBUCKET_PERSONAL_API_TOKEN, BITBUCKET_ACCESS_TOKEN }

enum class WorkspaceHealth {
    UNKNOWN, HEALTHY, SYNCING, STALE, TOKEN_EXPIRED, NO_PERMISSION, OFFLINE, ERROR
}

data class Workspace(
    val id: String,
    val provider: ProviderType,
    val displayName: String,
    val providerOwnerOrWorkspace: String,
    val accountId: String,
    val accountDisplayName: String,
    val avatarUrl: String? = null,
    val authKind: AuthKind,
    val bitbucketEmail: String? = null,
    val enabled: Boolean = true,
    val createdAt: Long,
    val lastSuccessfulSyncAt: Long? = null,
    val lastError: String? = null,
    val health: WorkspaceHealth = WorkspaceHealth.UNKNOWN,
)

data class AccountInfo(
    val id: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

enum class PrState { OPEN, CLOSED, MERGED, DECLINED, SUPERSEDED }

enum class MergeabilityState { CHECKING, READY, CONFLICTED, BLOCKED, UNKNOWN }

enum class CheckState { SUCCESS, FAILURE, PENDING, UNKNOWN }

@kotlinx.serialization.Serializable
data class CheckSummary(
    val state: CheckState,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val pendingCount: Int = 0,
    val totalCount: Int = 0,
)

enum class MyReviewState { NONE, APPROVED, CHANGES_REQUESTED, COMMENTED, PENDING }

@kotlinx.serialization.Serializable
data class ReviewSummary(
    val approvals: Int = 0,
    val changesRequested: Int = 0,
    val pendingReviewers: Int = 0,
    val myReviewState: MyReviewState = MyReviewState.NONE,
)

data class PullRequestSummary(
    val id: String,
    val repositoryId: String,
    val repositoryFullName: String,
    val number: Long,
    val title: String,
    val description: String? = null,
    val authorId: String,
    val authorLogin: String,
    val authorAvatarUrl: String? = null,
    val sourceBranch: String,
    val targetBranch: String,
    val sourceSha: String? = null,
    val targetSha: String? = null,
    val state: PrState = PrState.OPEN,
    val isDraft: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val htmlUrl: String,
    val reviewerIds: List<String> = emptyList(),
    val assigneeIds: List<String> = emptyList(),
    val requestedChangeReviewerIds: Set<String> = emptySet(),
    val mergeability: MergeabilityState = MergeabilityState.UNKNOWN,
    val mergeableRaw: Boolean? = null,
    val mergeableStateRaw: String? = null,
    val behindCount: Int? = null,
    val reviewSummary: ReviewSummary? = null,
    val checkSummary: CheckSummary? = null,
    val additions: Int? = null,
    val deletions: Int? = null,
    val changedFilesCount: Int? = null,
    val providerMergeStrategies: List<String> = emptyList(),
    val reviewStatesLoaded: Boolean = true,
) {
    val isOpen: Boolean get() = state == PrState.OPEN

    val queueKey: String get() = "$repositoryId:$id"
}

enum class PrSection(val displayTitle: String) {
    NEEDS_ATTENTION("Needs attention"),
    ASSIGNED_TO_ME("Assigned to me"),
    MY_OPEN_PRS("My open PRs"),
}

data class PullRequestItem(
    val workspace: Workspace,
    val pr: PullRequestSummary,
    val section: PrSection,
) {
    val key: String get() = "${workspace.id}:${pr.repositoryId}:${pr.id}"
}

enum class MergeStrategy(val displayName: String) {
    MERGE_COMMIT("Merge commit"),
    SQUASH("Squash and merge"),
}

enum class ReviewDecision { APPROVE, REQUEST_CHANGES, COMMENT }

data class ProviderCapabilities(
    val canMerge: Boolean,
    val canSquash: Boolean,
    val canUpdateBranchInApp: Boolean,
    val canRequestChanges: Boolean,
    val supportsInlineComments: Boolean,
    val supportsFullChecks: Boolean = false,
    val mergeBlockedReason: String? = null,
    val canApprove: Boolean = canRequestChanges,
)

data class Repository(
    val id: String,
    val fullName: String,
    val name: String,
    val owner: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val htmlUrl: String,
    val canMerge: Boolean = true,
    val canSquash: Boolean = true,
    val isArchived: Boolean = false,
)

enum class FileChangeStatus { ADDED, MODIFIED, REMOVED, RENAMED }

data class ChangedFile(
    val path: String,
    val previousPath: String? = null,
    val status: FileChangeStatus,
    val additions: Int = 0,
    val deletions: Int = 0,
    val sha: String? = null,
    val isBinary: Boolean = false,
    val isGenerated: Boolean = false,
    val hasPatch: Boolean? = null,
    val webUrl: String? = null,
)

@Serializable
enum class DiffLineKind { CONTEXT, ADDITION, DELETION, HUNK_HEADER, METADATA }

@Serializable
enum class InlineSide { OLD, NEW }

@Serializable
data class InlineTarget(
    val path: String,
    val line: Int,
    val side: InlineSide,
    val position: Int? = null,
)

@Serializable
data class DiffLine(
    val index: Int,
    val kind: DiffLineKind,
    val text: String,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null,
    val position: Int? = null,
    val commentable: Boolean = false,
    val truncatedLine: Boolean = false,
    val inlineTarget: InlineTarget? = null,
    val hunkIndex: Int = -1,
)

sealed interface FileDiffState {
    data object NotLoaded : FileDiffState
    data object Loading : FileDiffState

    data class Loaded(
        val lines: List<DiffLine>,
        val totalParsedLines: Int,
        val isLocallyTruncated: Boolean,
        val isProviderTruncated: Boolean,
        val truncationReason: String? = null,
        val byteCount: Long,
        val sessionBudgetRemainingBytes: Long,
    ) : FileDiffState

    data class Unavailable(val reason: DiffUnavailableReason, val message: String) : FileDiffState

    data class Error(val message: String, val retryable: Boolean = true) : FileDiffState
}

enum class DiffUnavailableReason {
    BINARY, GENERATED_TOO_LARGE, MISSING_PROVIDER_PATCH, OVERSIZED, PROVIDER_TRUNCATED, BUDGET_EXHAUSTED, NOT_FOUND,
}

data class ReviewEvent(
    val id: String,
    val reviewerId: String,
    val reviewerLogin: String,
    val state: ReviewEventState,
    val submittedAt: Long,
    val body: String? = null,
)

enum class ReviewEventState { APPROVED, CHANGES_REQUESTED, COMMENTED, DISMISSED, PENDING }

data class Comment(
    val id: String,
    val authorId: String,
    val authorName: String,
    val authorAvatarUrl: String? = null,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val path: String? = null,
    val line: Int? = null,
    val originalLine: Int? = null,
    val position: Int? = null,
    val side: InlineSide? = null,
    val diffHunk: String? = null,
    val replyToId: String? = null,
    val isResolved: Boolean = false,
)

data class CommitInfo(
    val sha: String,
    val message: String,
    val authorName: String,
    val authorAvatarUrl: String? = null,
    val authoredAt: Long,
    val htmlUrl: String? = null,
)

data class BranchInfo(val name: String, val sha: String, val isDefault: Boolean = false)

data class ReviewerCandidate(
    val id: String,
    val login: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

data class CompareResult(
    val aheadBy: Int?,
    val behindBy: Int?,
    val status: String,
    val mergeBaseSha: String? = null,
    val commits: List<CommitInfo>,
    val files: List<ChangedFile>,
    val filesTruncated: Boolean,
    val note: String? = null,
)

data class MergeabilityResult(
    val state: MergeabilityState,
    val gitConflictFree: Boolean? = null,
    val blockers: List<String> = emptyList(),
    val conflictedPaths: List<String> = emptyList(),
)

data class PullRequestDetails(
    val pr: PullRequestSummary,
    val capabilities: ProviderCapabilities,
    val comments: List<Comment>,
    val inlineComments: List<Comment>,
    val reviews: List<ReviewEvent>,
    val commits: List<CommitInfo>,
    val commitsTruncated: Boolean = false,
)

data class CreatePrInput(
    val repositoryId: String,
    val repositoryFullName: String,
    val ownerOrWorkspace: String,
    val repoSlug: String,
    val sourceBranch: String,
    val targetBranch: String,
    val title: String,
    val description: String,
    val reviewerIds: List<String> = emptyList(),
    val reviewerLogins: List<String> = emptyList(),
    val closeSourceBranch: Boolean = false,
)

data class CreatedDraft(val pr: PullRequestSummary, val nodeId: String? = null)

enum class MergeStatus { MERGED, ASYNC_PENDING }

data class MergeResultInfo(
    val status: MergeStatus,
    val message: String = "",
    val taskUrl: String? = null,
)

data class PrKey(val repositoryFullName: String, val number: Long) {
    val repositoryId: String get() = repositoryFullName
}

val PullRequestSummary.prKey: PrKey get() = PrKey(repositoryFullName, number)
