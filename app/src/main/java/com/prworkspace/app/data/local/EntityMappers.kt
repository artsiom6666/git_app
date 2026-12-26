package com.prworkspace.app.data.local

import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.CheckState
import com.prworkspace.app.core.model.CheckSummary
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.MyReviewState
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewEventState
import com.prworkspace.app.core.model.ReviewSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.data.remote.AppJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

private val stringListSerializer = ListSerializer(String.serializer())
private val stringSetSerializer = SetSerializer(String.serializer())

fun WorkspaceEntity.toDomain(): Workspace = Workspace(
    id = id,
    provider = ProviderType.valueOf(provider),
    displayName = displayName,
    providerOwnerOrWorkspace = providerOwnerOrWorkspace,
    accountId = accountId,
    accountDisplayName = accountDisplayName,
    avatarUrl = avatarUrl,
    authKind = AuthKind.valueOf(authKind),
    bitbucketEmail = bitbucketEmail,
    enabled = enabled,
    createdAt = createdAt,
    lastSuccessfulSyncAt = lastSuccessfulSyncAt,
    lastError = lastError,
    health = runCatching { WorkspaceHealth.valueOf(health) }.getOrDefault(WorkspaceHealth.UNKNOWN),
)

fun Workspace.toEntity(): WorkspaceEntity = WorkspaceEntity(
    id = id,
    provider = provider.name,
    displayName = displayName,
    providerOwnerOrWorkspace = providerOwnerOrWorkspace,
    accountId = accountId,
    accountDisplayName = accountDisplayName,
    avatarUrl = avatarUrl,
    authKind = authKind.name,
    bitbucketEmail = bitbucketEmail,
    enabled = enabled,
    createdAt = createdAt,
    lastSuccessfulSyncAt = lastSuccessfulSyncAt,
    lastError = lastError,
    health = health.name,
)

fun RepositoryEntity.toDomain(): Repository = Repository(
    id = repoId,
    fullName = fullName,
    name = name,
    owner = owner,
    isPrivate = isPrivate,
    defaultBranch = defaultBranch,
    htmlUrl = htmlUrl,
    canMerge = canMerge,
    canSquash = canSquash,
    isArchived = isArchived,
)

fun Repository.toEntity(workspaceId: String, now: Long): RepositoryEntity = RepositoryEntity(
    workspaceId = workspaceId,
    repoId = id,
    fullName = fullName,
    name = name,
    owner = owner,
    isPrivate = isPrivate,
    defaultBranch = defaultBranch,
    htmlUrl = htmlUrl,
    canMerge = canMerge,
    canSquash = canSquash,
    isArchived = isArchived,
    syncedAt = now,
)

fun PullRequestEntity.toDomain(): PullRequestSummary = PullRequestSummary(
    id = prId,
    repositoryId = repoId,
    repositoryFullName = repositoryFullName,
    number = number,
    title = title,
    description = description,
    authorId = authorId,
    authorLogin = authorLogin,
    authorAvatarUrl = authorAvatarUrl,
    sourceBranch = sourceBranch,
    targetBranch = targetBranch,
    sourceSha = sourceSha,
    targetSha = targetSha,
    state = runCatching { PrState.valueOf(state) }.getOrDefault(PrState.OPEN),
    isDraft = isDraft,
    createdAt = createdAt,
    updatedAt = updatedAt,
    htmlUrl = htmlUrl,
    reviewerIds = runCatching { AppJson.decodeFromString(stringListSerializer, reviewerIdsJson) }.getOrDefault(emptyList()),
    assigneeIds = runCatching { AppJson.decodeFromString(stringListSerializer, assigneeIdsJson) }.getOrDefault(emptyList()),
    requestedChangeReviewerIds = runCatching {
        AppJson.decodeFromString(stringListSerializer, requestedChangeIdsJson).toSet()
    }.getOrDefault(emptySet()),
    mergeability = runCatching { MergeabilityState.valueOf(mergeability) }.getOrDefault(MergeabilityState.UNKNOWN),
    mergeableRaw = mergeableRaw,
    mergeableStateRaw = mergeableStateRaw,
    behindCount = behindCount,
    reviewSummary = reviewSummaryJson?.let {
        runCatching { AppJson.decodeFromString(ReviewSummary.serializer(), it) }.getOrNull()
    },
    checkSummary = checkSummaryJson?.let {
        runCatching { AppJson.decodeFromString(CheckSummary.serializer(), it) }.getOrNull()
    },
    additions = additions,
    deletions = deletions,
    changedFilesCount = changedFilesCount,
    reviewStatesLoaded = reviewStatesLoaded,
)

fun PullRequestSummary.toEntity(workspaceId: String, previousDetailSyncedAt: Long? = null): PullRequestEntity = PullRequestEntity(
    workspaceId = workspaceId,
    repoId = repositoryId,
    prId = id,
    repositoryFullName = repositoryFullName,
    number = number,
    title = title,
    description = description,
    authorId = authorId,
    authorLogin = authorLogin,
    authorAvatarUrl = authorAvatarUrl,
    sourceBranch = sourceBranch,
    targetBranch = targetBranch,
    sourceSha = sourceSha,
    targetSha = targetSha,
    state = state.name,
    isDraft = isDraft,
    createdAt = createdAt,
    updatedAt = updatedAt,
    htmlUrl = htmlUrl,
    reviewerIdsJson = AppJson.encodeToString(stringListSerializer, reviewerIds.distinct()),
    assigneeIdsJson = AppJson.encodeToString(stringListSerializer, assigneeIds.distinct()),
    requestedChangeIdsJson = AppJson.encodeToString(stringListSerializer, requestedChangeReviewerIds.toList()),
    mergeability = mergeability.name,
    mergeableRaw = mergeableRaw,
    mergeableStateRaw = mergeableStateRaw,
    behindCount = behindCount,
    reviewSummaryJson = reviewSummary?.let { AppJson.encodeToString(ReviewSummary.serializer(), it) },
    checkSummaryJson = checkSummary?.let { AppJson.encodeToString(CheckSummary.serializer(), it) },
    additions = additions,
    deletions = deletions,
    changedFilesCount = changedFilesCount,
    detailSyncedAt = previousDetailSyncedAt,
    reviewStatesLoaded = reviewStatesLoaded,
)

fun CommentEntity.toDomain(): Comment = Comment(
    id = commentKey.removePrefix("inline:").removePrefix("general:"),
    authorId = authorId,
    authorName = authorName,
    authorAvatarUrl = authorAvatarUrl,
    body = body,
    createdAt = createdAt,
    updatedAt = updatedAt,
    path = path,
    line = line,
    originalLine = originalLine,
    position = position,
    side = side?.let { runCatching { InlineSide.valueOf(it) }.getOrNull() },
    diffHunk = diffHunk,
    replyToId = replyToId,
    isResolved = isResolved,
)

fun Comment.toEntity(workspaceId: String, pr: PullRequestSummary, isInline: Boolean): CommentEntity = CommentEntity(
    workspaceId = workspaceId,
    repoId = pr.repositoryId,
    prId = pr.id,
    commentKey = (if (isInline) "inline:" else "general:") + id,
    isInline = isInline,
    authorId = authorId,
    authorName = authorName,
    authorAvatarUrl = authorAvatarUrl,
    body = body,
    createdAt = createdAt,
    updatedAt = updatedAt,
    path = path,
    line = line,
    originalLine = originalLine,
    position = position,
    side = side?.name,
    diffHunk = diffHunk,
    replyToId = replyToId,
    isResolved = isResolved,
)

fun ReviewEventEntity.toDomain(): ReviewEvent = ReviewEvent(
    id = reviewEventId,
    reviewerId = reviewerId,
    reviewerLogin = reviewerLogin,
    state = runCatching { ReviewEventState.valueOf(state) }.getOrDefault(ReviewEventState.COMMENTED),
    submittedAt = submittedAt,
)

fun ReviewEvent.toEntity(workspaceId: String, pr: PullRequestSummary): ReviewEventEntity = ReviewEventEntity(
    workspaceId = workspaceId,
    repoId = pr.repositoryId,
    prId = pr.id,
    reviewEventId = id,
    reviewerId = reviewerId,
    reviewerLogin = reviewerLogin,
    state = state.name,
    submittedAt = submittedAt,
)
