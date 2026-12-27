package com.prworkspace.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceCleanupDao {
    @Query("DELETE FROM pull_requests WHERE workspaceId = :workspaceId")
    suspend fun deletePullRequests(workspaceId: String)

    @Query("DELETE FROM comments WHERE workspaceId = :workspaceId")
    suspend fun deleteComments(workspaceId: String)

    @Query("DELETE FROM review_events WHERE workspaceId = :workspaceId")
    suspend fun deleteReviews(workspaceId: String)
}

@Dao
interface WorkspaceDao {
    @Query("SELECT * FROM workspaces ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<WorkspaceEntity>>

    @Query("SELECT * FROM workspaces ORDER BY createdAt ASC")
    suspend fun getAll(): List<WorkspaceEntity>

    @Query("SELECT * FROM workspaces WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): WorkspaceEntity?

    @Query("SELECT * FROM workspaces WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<WorkspaceEntity?>

    @Upsert
    suspend fun upsert(entity: WorkspaceEntity)

    @Query("DELETE FROM workspaces WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface CredentialDao {
    @Upsert
    suspend fun upsert(entity: WorkspaceCredentialEntity)

    @Query("SELECT * FROM workspace_credentials WHERE workspaceId = :workspaceId LIMIT 1")
    suspend fun get(workspaceId: String): WorkspaceCredentialEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM workspace_credentials WHERE workspaceId = :workspaceId)")
    suspend fun exists(workspaceId: String): Boolean

    @Query("DELETE FROM workspace_credentials WHERE workspaceId = :workspaceId")
    suspend fun delete(workspaceId: String)
}

@Dao
interface RepositoryDao {
    @Query("SELECT * FROM repositories WHERE workspaceId = :workspaceId ORDER BY fullName ASC")
    suspend fun getForWorkspace(workspaceId: String): List<RepositoryEntity>

    @Upsert
    suspend fun upsertAll(items: List<RepositoryEntity>)

    @Query("DELETE FROM repositories WHERE workspaceId = :workspaceId")
    suspend fun deleteForWorkspace(workspaceId: String)
}

@Dao
interface PullRequestDao {
    @Query("SELECT * FROM pull_requests WHERE workspaceId = :workspaceId")
    fun observeForWorkspace(workspaceId: String): Flow<List<PullRequestEntity>>

    @Query("SELECT * FROM pull_requests")
    fun observeAll(): Flow<List<PullRequestEntity>>

    @Query("SELECT * FROM pull_requests WHERE workspaceId = :workspaceId")
    suspend fun getForWorkspace(workspaceId: String): List<PullRequestEntity>

    @Query("SELECT * FROM pull_requests WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId LIMIT 1")
    suspend fun getOne(workspaceId: String, repoId: String, prId: String): PullRequestEntity?

    @Upsert
    suspend fun upsertAll(items: List<PullRequestEntity>)

    @Upsert
    suspend fun upsert(item: PullRequestEntity)

    @Query("DELETE FROM pull_requests WHERE workspaceId = :workspaceId")
    suspend fun deleteForWorkspace(workspaceId: String)

    @Query("DELETE FROM pull_requests WHERE workspaceId = :workspaceId AND isDraft = 1")
    suspend fun deleteDraftsForWorkspace(workspaceId: String)


    @Query("DELETE FROM pull_requests WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun deleteOne(workspaceId: String, repoId: String, prId: String)

    @Query("UPDATE pull_requests SET detailSyncedAt = :syncedAt WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun touchDetailSyncedAt(workspaceId: String, repoId: String, prId: String, syncedAt: Long)
}

@Dao
interface CommentDao {
    @Query("SELECT * FROM comments WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun getForPr(workspaceId: String, repoId: String, prId: String): List<CommentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CommentEntity>)

    @Query("DELETE FROM comments WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun deleteForPr(workspaceId: String, repoId: String, prId: String)

    @Transaction
    suspend fun replaceForPr(workspaceId: String, repoId: String, prId: String, items: List<CommentEntity>) {
        deleteForPr(workspaceId, repoId, prId)
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
interface ReviewDao {
    @Query("SELECT * FROM review_events WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun getForPr(workspaceId: String, repoId: String, prId: String): List<ReviewEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ReviewEventEntity>)

    @Query("DELETE FROM review_events WHERE workspaceId = :workspaceId AND repoId = :repoId AND prId = :prId")
    suspend fun deleteForPr(workspaceId: String, repoId: String, prId: String)

    @Transaction
    suspend fun replaceForPr(workspaceId: String, repoId: String, prId: String, items: List<ReviewEventEntity>) {
        deleteForPr(workspaceId, repoId, prId)
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM queue_sync_states WHERE workspaceId = :workspaceId")
    suspend fun getForWorkspace(workspaceId: String): List<QueueSyncStateEntity>

    @Query("SELECT * FROM queue_sync_states WHERE workspaceId = :workspaceId AND queueType = :queueType LIMIT 1")
    suspend fun get(workspaceId: String, queueType: String): QueueSyncStateEntity?

    @Upsert
    suspend fun upsert(entity: QueueSyncStateEntity)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE draftKey = :key LIMIT 1")
    suspend fun get(key: String): DraftEntity?

    @Upsert
    suspend fun upsert(entity: DraftEntity)

    @Query("DELETE FROM drafts WHERE draftKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM drafts WHERE workspaceId = :workspaceId")
    suspend fun deleteForWorkspace(workspaceId: String)
}

@Dao
interface AsyncOperationDao {
    @Query("SELECT * FROM async_operations WHERE status = 'RUNNING'")
    suspend fun getRunning(): List<AsyncOperationEntity>

    @Query("SELECT * FROM async_operations WHERE workspaceId = :workspaceId AND status = 'RUNNING'")
    suspend fun getRunningForWorkspace(workspaceId: String): List<AsyncOperationEntity>

    @Upsert
    suspend fun upsert(entity: AsyncOperationEntity)

    @Query("UPDATE async_operations SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("DELETE FROM async_operations WHERE workspaceId = :workspaceId")
    suspend fun deleteForWorkspace(workspaceId: String)
}
