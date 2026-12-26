package com.prworkspace.app.data.repository

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.core.security.TokenVault
import com.prworkspace.app.data.local.DraftDao
import com.prworkspace.app.data.local.AsyncOperationDao
import com.prworkspace.app.data.local.RepositoryDao
import com.prworkspace.app.data.local.WorkspaceDao
import com.prworkspace.app.data.local.toDomain
import com.prworkspace.app.data.local.toEntity
import com.prworkspace.app.data.remote.DiffDiskCache
import com.prworkspace.app.data.remote.ProviderSessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WorkspaceRepository @Inject constructor(
    private val workspaceDao: WorkspaceDao,
    private val repositoryDao: RepositoryDao,
    private val draftDao: DraftDao,
    private val asyncOperationDao: AsyncOperationDao,
    private val databaseCleanup: com.prworkspace.app.data.local.WorkspaceCleanupDao,
    private val tokenVault: TokenVault,
    private val sessionManager: ProviderSessionManager,
    private val clock: Clock,
    private val diffDiskCache: DiffDiskCache,
) {
    fun observeWorkspaces(): Flow<List<Workspace>> =
        workspaceDao.observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun getAll(): List<Workspace> = workspaceDao.getAll().map { it.toDomain() }

    suspend fun getById(id: String): Workspace? = workspaceDao.getById(id)?.toDomain()

    suspend fun insert(workspace: Workspace, plaintextToken: CharArray) {
        workspaceDao.upsert(workspace.toEntity())
        try {
            tokenVault.saveToken(workspace.id, plaintextToken)
        } catch (e: Exception) {
            workspaceDao.deleteById(workspace.id)
            throw e
        }
        sessionManager.invalidate(workspace.id)
    }

    suspend fun updateMetadata(workspace: Workspace) {
        workspaceDao.upsert(workspace.toEntity())
        sessionManager.invalidate(workspace.id)
    }

    suspend fun replaceToken(
        workspace: Workspace,
        newAccountId: String,
        newAccountDisplayName: String,
        newAvatarUrl: String?,
        newEmail: String?,
        plaintextToken: CharArray,
    ) {
        tokenVault.saveToken(workspace.id, plaintextToken)
        val updated = workspace.copy(
            accountId = newAccountId,
            accountDisplayName = newAccountDisplayName,
            avatarUrl = newAvatarUrl,
            bitbucketEmail = newEmail ?: workspace.bitbucketEmail,
            lastError = null,
            health = WorkspaceHealth.HEALTHY,
            lastSuccessfulSyncAt = null,
        )
        workspaceDao.upsert(updated.toEntity())
        // Identity may have changed — clear cached queues/details so queues recompute under the new identity.
        clearWorkspaceCaches(workspace.id)
        sessionManager.invalidate(workspace.id)
    }

    suspend fun clearWorkspaceCaches(workspaceId: String) {
        repositoryDao.deleteForWorkspace(workspaceId)
        databaseCleanup.deletePullRequests(workspaceId)
        databaseCleanup.deleteComments(workspaceId)
        databaseCleanup.deleteReviews(workspaceId)
    }

    suspend fun updateHealth(
        workspaceId: String,
        health: WorkspaceHealth,
        lastError: String?,
        lastSuccessfulSyncAt: Long? = null,
    ) {
        val current = workspaceDao.getById(workspaceId) ?: return
        workspaceDao.upsert(
            current.copy(
                health = health.name,
                lastError = lastError,
                lastSuccessfulSyncAt = lastSuccessfulSyncAt ?: current.lastSuccessfulSyncAt,
            )
        )
    }

    suspend fun setEnabled(workspaceId: String, enabled: Boolean) {
        val current = workspaceDao.getById(workspaceId) ?: return
        workspaceDao.upsert(current.copy(enabled = enabled, health = if (enabled) WorkspaceHealth.STALE.name else current.health))
        sessionManager.invalidate(workspaceId)
    }

    suspend fun rename(workspaceId: String, newDisplayName: String) {
        val current = workspaceDao.getById(workspaceId) ?: return
        val clean = newDisplayName.trim().ifBlank { return }
        workspaceDao.upsert(current.copy(displayName = clean))
        sessionManager.invalidate(workspaceId)
    }

    suspend fun removeWorkspace(workspaceId: String) {
        // Explicit deletes for non-FK tables, then workspace row (FK CASCADE removes credential & PR/repo/comment/review/sync rows).
        draftDao.deleteForWorkspace(workspaceId)
        asyncOperationDao.deleteForWorkspace(workspaceId)
        workspaceDao.deleteById(workspaceId)
        sessionManager.invalidate(workspaceId)
        diffDiskCache.clearAll()
    }

    fun newLocalUuid(): String = UUID.randomUUID().toString()
}
