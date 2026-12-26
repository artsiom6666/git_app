package com.prworkspace.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "workspaces", primaryKeys = ["id"])
data class WorkspaceEntity(
    val id: String,
    val provider: String,
    val displayName: String,
    val providerOwnerOrWorkspace: String,
    val accountId: String,
    val accountDisplayName: String,
    val avatarUrl: String?,
    val authKind: String,
    val bitbucketEmail: String?,
    val enabled: Boolean,
    val createdAt: Long,
    val lastSuccessfulSyncAt: Long?,
    val lastError: String?,
    val health: String,
)

@Entity(
    tableName = "workspace_credentials",
    primaryKeys = ["workspaceId"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
)
data class WorkspaceCredentialEntity(
    val workspaceId: String,
    val iv: ByteArray,
    val ciphertext: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is WorkspaceCredentialEntity &&
        workspaceId == other.workspaceId && iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)

    override fun hashCode(): Int = workspaceId.hashCode()
}

@Entity(
    tableName = "repositories",
    primaryKeys = ["workspaceId", "repoId"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("workspaceId")],
)
data class RepositoryEntity(
    val workspaceId: String,
    val repoId: String,
    val fullName: String,
    val name: String,
    val owner: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val htmlUrl: String,
    val canMerge: Boolean,
    val canSquash: Boolean,
    val isArchived: Boolean,
    val syncedAt: Long,
)

@Entity(
    tableName = "pull_requests",
    primaryKeys = ["workspaceId", "repoId", "prId"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("workspaceId"), Index("workspaceId", "state")],
)
data class PullRequestEntity(
    val workspaceId: String,
    val repoId: String,
    val prId: String,
    val repositoryFullName: String,
    val number: Long,
    val title: String,
    val description: String?,
    val authorId: String,
    val authorLogin: String,
    val authorAvatarUrl: String?,
    val sourceBranch: String,
    val targetBranch: String,
    val sourceSha: String?,
    val targetSha: String?,
    val state: String,
    val isDraft: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val htmlUrl: String,
    val reviewerIdsJson: String,
    val assigneeIdsJson: String,
    val requestedChangeIdsJson: String,
    val mergeability: String,
    val mergeableRaw: Boolean?,
    val mergeableStateRaw: String?,
    val behindCount: Int?,
    val reviewSummaryJson: String?,
    val checkSummaryJson: String?,
    val additions: Int?,
    val deletions: Int?,
    val changedFilesCount: Int?,
    val detailSyncedAt: Long? = null,
    val reviewStatesLoaded: Boolean = true,
)

@Entity(
    tableName = "comments",
    primaryKeys = ["workspaceId", "repoId", "prId", "commentKey"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("workspaceId")],
)
data class CommentEntity(
    val workspaceId: String,
    val repoId: String,
    val prId: String,
    val commentKey: String,
    val isInline: Boolean,
    val authorId: String,
    val authorName: String,
    val authorAvatarUrl: String?,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long,
    val path: String?,
    val line: Int?,
    val originalLine: Int?,
    val position: Int?,
    val side: String?,
    val diffHunk: String?,
    val replyToId: String?,
    val isResolved: Boolean,
)

@Entity(
    tableName = "review_events",
    primaryKeys = ["workspaceId", "repoId", "prId", "reviewEventId"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
)
data class ReviewEventEntity(
    val workspaceId: String,
    val repoId: String,
    val prId: String,
    val reviewEventId: String,
    val reviewerId: String,
    val reviewerLogin: String,
    val state: String,
    val submittedAt: Long,
)

@Entity(
    tableName = "queue_sync_states",
    primaryKeys = ["workspaceId", "queueType"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
)
data class QueueSyncStateEntity(
    val workspaceId: String,
    val queueType: String,
    val nextCursor: String?,
    val exhausted: Boolean,
    val lastSyncedAt: Long?,
    val lastError: String?,
)

@Entity(tableName = "drafts", primaryKeys = ["draftKey"])
data class DraftEntity(
    val draftKey: String,
    val workspaceId: String,
    val kind: String,
    val title: String,
    val body: String,
    val repoFullName: String?,
    val sourceBranch: String?,
    val targetBranch: String?,
    val reviewerIdsJson: String,
    val extraJson: String,
    val updatedAt: Long,
)

@Entity(tableName = "async_operations", primaryKeys = ["id"])
data class AsyncOperationEntity(
    val id: String,
    val workspaceId: String,
    val repoId: String,
    val prId: String,
    val kind: String,
    val taskUrl: String,
    val expectedHeadSha: String?,
    val strategy: String,
    val createdAt: Long,
    val status: String,
)
