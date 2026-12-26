package com.prworkspace.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        WorkspaceEntity::class,
        WorkspaceCredentialEntity::class,
        RepositoryEntity::class,
        PullRequestEntity::class,
        CommentEntity::class,
        ReviewEventEntity::class,
        QueueSyncStateEntity::class,
        DraftEntity::class,
        AsyncOperationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PrWorkspaceDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun credentialDao(): CredentialDao
    abstract fun repositoryDao(): RepositoryDao
    abstract fun pullRequestDao(): PullRequestDao
    abstract fun commentDao(): CommentDao
    abstract fun reviewDao(): ReviewDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun draftDao(): DraftDao
    abstract fun asyncOperationDao(): AsyncOperationDao
    abstract fun workspaceCleanupDao(): WorkspaceCleanupDao
}
