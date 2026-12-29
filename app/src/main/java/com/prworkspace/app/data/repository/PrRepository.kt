package com.prworkspace.app.data.repository

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStatus
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestDetails
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.data.local.AsyncOperationEntity
import com.prworkspace.app.data.local.AsyncOperationDao
import com.prworkspace.app.data.local.CommentDao
import com.prworkspace.app.data.local.CommentEntity
import com.prworkspace.app.data.local.DraftDao
import com.prworkspace.app.data.local.DraftEntity
import com.prworkspace.app.data.local.PullRequestDao
import com.prworkspace.app.data.local.QueueSyncStateEntity
import com.prworkspace.app.data.local.RepositoryDao
import com.prworkspace.app.data.local.ReviewDao
import com.prworkspace.app.data.local.ReviewEventEntity
import com.prworkspace.app.data.local.SyncStateDao
import com.prworkspace.app.data.local.toDomain
import com.prworkspace.app.data.local.toEntity
import com.prworkspace.app.data.remote.AppJson
import com.prworkspace.app.data.remote.ProviderSessionManager
import com.prworkspace.app.domain.pr.FileListPage
import com.prworkspace.app.domain.pr.GitHostingProvider
import com.prworkspace.app.domain.pr.PrSummaryMerger
import com.prworkspace.app.domain.pr.ReviewStateCalculator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

data class WorkspaceSyncReport(
    val workspaceId: String,
    val health: WorkspaceHealth,
    val queueErrors: Map<String, String>,
    val syncedPrCount: Int,
) {
    val isPartialFailure: Boolean get() = queueErrors.isNotEmpty() && health != WorkspaceHealth.TOKEN_EXPIRED &&
        health != WorkspaceHealth.NO_PERMISSION && health != WorkspaceHealth.OFFLINE
}

data class PrDetailSnapshot(
    val details: PullRequestDetails?,
    val isStale: Boolean,
    val errorMessage: String?,
    val lastDetailSyncedAt: Long?,
)

@Singleton
class PrRepository @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val sessionManager: ProviderSessionManager,
    private val pullRequestDao: PullRequestDao,
    private val repositoryDao: RepositoryDao,
    private val commentDao: CommentDao,
    private val reviewDao: ReviewDao,
    private val syncStateDao: SyncStateDao,
    private val draftDao: DraftDao,
    private val asyncOperationDao: AsyncOperationDao,
    private val clock: Clock,
) {
    fun observeAllPrsByWorkspace(): Flow<Map<String, List<PullRequestSummary>>> =
        pullRequestDao.observeAll().map { rows ->
            rows.groupBy({ it.workspaceId }, { it.toDomain() })
        }

    fun observePrsForWorkspace(workspaceId: String): Flow<List<PullRequestSummary>> =
        pullRequestDao.observeForWorkspace(workspaceId).map { rows -> rows.map { it.toDomain() } }

    suspend fun getCachedPr(workspaceId: String, prKey: PrKey): PullRequestSummary? =
        pullRequestDao.getOne(workspaceId, prKey.repositoryFullName, prKey.number.toString())?.toDomain()

    suspend fun getCachedPrs(workspaceId: String): List<PullRequestSummary> =
        pullRequestDao.getForWorkspace(workspaceId).map { it.toDomain() }

    private class QueueSliceResult(
        val syncedKeys: Set<Pair<String, String>> = emptySet(),
        val errorKey: String? = null,
        val errorMessage: String? = null,
        val failure: Throwable? = null,
        val exhausted: Boolean = false,
    )

    /**
     * Syncs a single workspace's queues concurrently (Assigned and Authored always; All open only when
     * maxAllOpenPages > 0, since All open items are loaded on demand when the user opens that section).
     * Never throws provider/network errors to the caller; per-queue failures are recorded and cached data
     * is preserved and surfaced as stale.
     */
    suspend fun syncWorkspace(
        workspaceId: String,
        maxPagesPerQueue: Int = 4,
        maxAllOpenPages: Int = 0,
        maxAssignedPages: Int = maxPagesPerQueue,
    ): WorkspaceSyncReport {
        val ws = workspaceRepository.getById(workspaceId) ?: return WorkspaceSyncReport(
            workspaceId, WorkspaceHealth.ERROR, mapOf("workspace" to "Workspace not found"), 0,
        )
        if (!ws.enabled) return WorkspaceSyncReport(workspaceId, ws.health, emptyMap(), 0)

        // Bitbucket queues exclude draft PRs (a workspace can have >1000 open drafts). Purge any draft rows
        // cached by earlier versions immediately so Room stops emitting and parsing them during sync.
        if (ws.provider == ProviderType.BITBUCKET) {
            try {
                pullRequestDao.deleteDraftsForWorkspace(workspaceId)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                // Non-fatal cache cleanup; fresh non-draft pages still merge below.
            }
        }

        val startedAt = clock.nowMillis()
        workspaceRepository.updateHealth(workspaceId, WorkspaceHealth.SYNCING, ws.lastError)

        try {
            val provider = sessionManager.providerFor(workspaceId)
            val initialCached = pullRequestDao.getForWorkspace(workspaceId)
                .associateBy { it.repoId to it.prId }

            val slices = coroutineScope {
                // Assigned queue (review-requested + assignee)
                val assignedAsync = async {
                    val sliceKeys = LinkedHashSet<Pair<String, String>>()
                    try {
                        var cursor: String? = null
                        var pageIndex = 0
                        var exhausted = false
                        while (pageIndex < maxAssignedPages) {
                            val pageResult = provider.listAssignedPullRequests(cursor, pageSize = 50)
                            val merged = pageResult.items.map { fresh ->
                                val key = fresh.repositoryId to fresh.id
                                sliceKeys.add(key)
                                PrSummaryMerger.mergeWithCache(fresh, initialCached[key]?.toDomain())
                                    .toEntity(workspaceId, initialCached[key]?.detailSyncedAt)
                            }
                            if (merged.isNotEmpty()) pullRequestDao.upsertAll(merged)
                            pageIndex++
                            cursor = pageResult.nextCursor
                            if (!pageResult.hasNext) {
                                exhausted = true
                                break
                            }
                        }
                        syncStateDao.upsert(
                            QueueSyncStateEntity(workspaceId, "ASSIGNED", cursor, exhausted, clock.nowMillis(), null)
                        )
                        QueueSliceResult(syncedKeys = sliceKeys, exhausted = exhausted)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Throwable) {
                        val msg = Redactor.redact(e.message ?: "Failed to sync assigned PRs")
                        syncStateDao.upsert(QueueSyncStateEntity(workspaceId, "ASSIGNED", null, false, clock.nowMillis(), msg))
                        QueueSliceResult(errorKey = "assigned", errorMessage = msg, failure = e, syncedKeys = sliceKeys)
                    }
                }

                // Authored queue — base summaries saved first, review details enriched with bounded concurrency.
                val authoredAsync = async {
                    val sliceKeys = LinkedHashSet<Pair<String, String>>()
                    try {
                        var cursor: String? = null
                        var pageIndex = 0
                        var exhausted = false
                        val needsEnrichment = LinkedHashMap<String, PullRequestSummary>()
                        while (pageIndex < maxPagesPerQueue) {
                            val pageResult = provider.listAuthoredPullRequests(cursor, pageSize = 50)
                            val mergedPrs = pageResult.items.map { fresh ->
                                val key = fresh.repositoryId to fresh.id
                                sliceKeys.add(key)
                                val merged = PrSummaryMerger.mergeWithCache(fresh, initialCached[key]?.toDomain())
                                if (!merged.reviewStatesLoaded) needsEnrichment["${key.first}:${key.second}"] = merged
                                merged
                            }
                            if (mergedPrs.isNotEmpty()) {
                                pullRequestDao.upsertAll(
                                    mergedPrs.map { it.toEntity(workspaceId, initialCached[it.repositoryId to it.id]?.detailSyncedAt) }
                                )
                            }
                            pageIndex++
                            cursor = pageResult.nextCursor
                            if (!pageResult.hasNext) {
                                exhausted = true
                                break
                            }
                        }
                        syncStateDao.upsert(
                            QueueSyncStateEntity(workspaceId, "AUTHORED", cursor, exhausted, clock.nowMillis(), null)
                        )

                        // Enrich authored PRs lacking review states without blocking initial list cache write.
                        val toEnrich = needsEnrichment.values.toList()
                        if (toEnrich.isNotEmpty()) {
                            try {
                                val enriched = provider.enrichReviewStates(toEnrich)
                                val existingAfter = pullRequestDao.getForWorkspace(workspaceId).associateBy { it.repoId to it.prId }
                                val rows = enriched.map { pr ->
                                    pr.copy(reviewStatesLoaded = true).toEntity(
                                        workspaceId,
                                        existingAfter[pr.repositoryId to pr.id]?.detailSyncedAt,
                                    )
                                }
                                if (rows.isNotEmpty()) pullRequestDao.upsertAll(rows)
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Exception) {
                                // Non-fatal: queue still displays cached/base review state.
                            }
                        }
                        QueueSliceResult(syncedKeys = sliceKeys, exhausted = exhausted)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Throwable) {
                        val msg = Redactor.redact(e.message ?: "Failed to sync authored PRs")
                        syncStateDao.upsert(QueueSyncStateEntity(workspaceId, "AUTHORED", null, false, clock.nowMillis(), msg))
                        QueueSliceResult(errorKey = "authored", errorMessage = msg, failure = e, syncedKeys = sliceKeys)
                    }
                }

                // All open PRs items are deferred until the user opens the All open section.
                val allOpenAsync = async {
                    if (maxAllOpenPages <= 0) {
                        QueueSliceResult(exhausted = false)
                    } else {
                        fetchAndCacheAllOpenSlice(provider, workspaceId, maxPages = maxAllOpenPages, fromPersistedCursor = false)
                    }
                }

                Triple(assignedAsync.await(), authoredAsync.await(), allOpenAsync.await())
            }

            val (assignedSlice, authoredSlice, allOpenSlice) = slices
            val queueErrors = LinkedHashMap<String, String>()
            val queueFailures = mutableListOf<Throwable>()
            val syncedCompositeIds = LinkedHashSet<Pair<String, String>>()
            for (slice in listOf(assignedSlice, authoredSlice, allOpenSlice)) {
                syncedCompositeIds.addAll(slice.syncedKeys)
                if (slice.errorKey != null && slice.errorMessage != null) {
                    queueErrors[slice.errorKey] = slice.errorMessage
                    slice.failure?.let { queueFailures.add(it) }
                }
            }
            val allOpenFullySynced = maxAllOpenPages > 0 && allOpenSlice.exhausted

            // Prune stale open rows ONLY when every queue completed and ALL_OPEN reached the end of all repos.
            // Otherwise a partial page window or later Home/background refresh would delete ALL_OPEN PRs loaded from other pages.
            if (queueErrors.isEmpty() && allOpenFullySynced) {
                val existing = pullRequestDao.getForWorkspace(workspaceId)
                for (row in existing) {
                    if (row.state == PrState.OPEN.name && (row.repoId to row.prId) !in syncedCompositeIds) {
                        pullRequestDao.deleteOne(workspaceId, row.repoId, row.prId)
                    }
                }
            }

            // Repository metadata cache (non-fatal; served from provider repo-page cache when fresh).
            try {
                val repos = provider.listRepositories(1, 50)
                repositoryDao.upsertAll(repos.items.map { it.toEntity(workspaceId, clock.nowMillis()) })
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
            }

            val health = when {
                queueErrors.isEmpty() -> WorkspaceHealth.HEALTHY
                queueFailures.any { it is ProviderException.UnauthorizedException } -> WorkspaceHealth.TOKEN_EXPIRED
                queueFailures.any { it is ProviderException.ForbiddenException } -> WorkspaceHealth.NO_PERMISSION
                queueErrors.size >= 2 && queueFailures.any { it is ProviderException.OfflineException } -> WorkspaceHealth.OFFLINE
                queueErrors.size >= 2 -> WorkspaceHealth.ERROR
                else -> WorkspaceHealth.STALE
            }
            val errorSummary = if (queueErrors.isEmpty()) null else queueErrors.entries.joinToString("; ") { "${it.key}: ${it.value}" }.take(400)
            workspaceRepository.updateHealth(
                workspaceId,
                health,
                errorSummary,
                lastSuccessfulSyncAt = if (queueErrors.isEmpty()) clock.nowMillis() else null,
            )
            android.util.Log.i(
                "PrWorkspaceSync",
                "Synced $workspaceId (${ws.provider}) in ${clock.nowMillis() - startedAt}ms: health=$health prs=${syncedCompositeIds.size} errors=${queueErrors.keys}",
            )
            return WorkspaceSyncReport(workspaceId, health, queueErrors, syncedCompositeIds.size)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            val msg = Redactor.redact(e.message ?: "Workspace sync failed")
            val health = when (e) {
                is ProviderException.UnauthorizedException -> WorkspaceHealth.TOKEN_EXPIRED
                is ProviderException.ForbiddenException -> WorkspaceHealth.NO_PERMISSION
                is ProviderException.OfflineException -> WorkspaceHealth.OFFLINE
                else -> WorkspaceHealth.ERROR
            }
            workspaceRepository.updateHealth(workspaceId, health, msg)
            return WorkspaceSyncReport(workspaceId, health, mapOf("sync" to msg), 0)
        }
    }

    suspend fun syncAllEnabledWorkspaces(concurrency: Int = 3): List<WorkspaceSyncReport> = coroutineScope {
        val workspaces = workspaceRepository.getAll().filter { it.enabled }
        val sem = Semaphore(concurrency.coerceIn(1, 6))
        workspaces.map { ws ->
            async {
                sem.withPermit {
                    // Home initial pass bounds Assigned repo scanning to one cursor step; remaining pages
                    // stay available via Load more and the Workspace screen.
                    syncWorkspace(ws.id, maxAssignedPages = 1)
                }
            }
        }.awaitAll()
    }

    private val allOpenCountCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun cachedAllOpenCount(workspaceId: String): Int? = allOpenCountCache[workspaceId]

    /** Fetches only the total All-open count (no PR list fan-out) and caches it in memory. */
    suspend fun refreshAllOpenCount(workspaceId: String): Int? {
        val fresh = try {
            sessionManager.providerFor(workspaceId).countAllOpenPullRequests()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
        if (fresh != null) allOpenCountCache[workspaceId] = fresh
        return fresh ?: allOpenCountCache[workspaceId]
    }

    /** Explicitly loads All open PR items (first pages from cursor start) when the section is opened/refreshed. */
    suspend fun refreshAllOpenQueue(workspaceId: String, maxPages: Int = 3): Result<Int> {
        return try {
            val provider = sessionManager.providerFor(workspaceId)
            val slice = fetchAndCacheAllOpenSlice(provider, workspaceId, maxPages = maxPages, fromPersistedCursor = false)
            if (slice.failure != null) {
                Result.failure(IllegalStateException(slice.errorMessage ?: "Failed to load All open PRs", slice.failure))
            } else {
                Result.success(slice.syncedKeys.size)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            Result.failure(IllegalStateException(Redactor.redact(e.message ?: "Failed to load All open PRs"), e))
        }
    }

    private suspend fun fetchAndCacheAllOpenSlice(
        provider: GitHostingProvider,
        workspaceId: String,
        maxPages: Int,
        fromPersistedCursor: Boolean,
    ): QueueSliceResult {
        val sliceKeys = LinkedHashSet<Pair<String, String>>()
        var cursor: String? = if (fromPersistedCursor) syncStateDao.get(workspaceId, "ALL_OPEN")?.nextCursor else null
        try {
            var pageIndex = 0
            var exhausted = false
            while (pageIndex < maxPages) {
                val pageResult = provider.listAllOpenPullRequests(cursor, pageSize = 50)
                val currentCached = pullRequestDao.getForWorkspace(workspaceId).associateBy { it.repoId to it.prId }
                val merged = pageResult.items.filter { it.state == PrState.OPEN && !it.isDraft }.map { fresh ->
                    val key = fresh.repositoryId to fresh.id
                    sliceKeys.add(key)
                    PrSummaryMerger.mergeWithCache(
                        fresh.copy(reviewStatesLoaded = false),
                        currentCached[key]?.toDomain(),
                    ).toEntity(workspaceId, currentCached[key]?.detailSyncedAt)
                }
                if (merged.isNotEmpty()) pullRequestDao.upsertAll(merged)
                pageIndex++
                cursor = pageResult.nextCursor
                if (!pageResult.hasNext) {
                    exhausted = true
                    break
                }
            }
            syncStateDao.upsert(
                QueueSyncStateEntity(workspaceId, "ALL_OPEN", cursor, exhausted, clock.nowMillis(), null)
            )
            return QueueSliceResult(syncedKeys = sliceKeys, exhausted = exhausted)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            val msg = Redactor.redact(e.message ?: "Failed to sync all open PRs")
            syncStateDao.upsert(QueueSyncStateEntity(workspaceId, "ALL_OPEN", cursor, false, clock.nowMillis(), msg))
            return QueueSliceResult(errorKey = "allOpen", errorMessage = msg, failure = e, syncedKeys = sliceKeys)
        }
    }

    /** Incremental load-more for a single queue using persisted queue cursor. */
    suspend fun loadMoreQueue(workspaceId: String, queueType: String): Result<Int> {
        return try {
            val ws = workspaceRepository.getById(workspaceId) ?: return Result.failure(IllegalStateException("Workspace missing"))
            val provider = sessionManager.providerFor(workspaceId)
            val state = syncStateDao.get(workspaceId, queueType)
            if (state?.exhausted == true) return Result.success(0)
            val cursor = state?.nextCursor
            val result = when (queueType) {
                "ASSIGNED" -> provider.listAssignedPullRequests(cursor, 50)
                "ALL_OPEN" -> provider.listAllOpenPullRequests(cursor, 50).let { page ->
                    page.copy(items = page.items.map { it.copy(reviewStatesLoaded = false) }.filter { !it.isDraft })
                }
                else -> provider.listAuthoredPullRequests(cursor, 50)
            }
            val cached = pullRequestDao.getForWorkspace(workspaceId).associateBy { it.repoId to it.prId }
            val sourceItems = if (ws.provider == ProviderType.BITBUCKET) result.items.filter { !it.isDraft } else result.items
            val entities = sourceItems.map { fresh ->
                val key = fresh.repositoryId to fresh.id
                val merged = PrSummaryMerger.mergeWithCache(fresh, cached[key]?.toDomain())
                merged.toEntity(workspaceId, cached[key]?.detailSyncedAt)
            }
            if (entities.isNotEmpty()) pullRequestDao.upsertAll(entities)
            syncStateDao.upsert(
                QueueSyncStateEntity(workspaceId, queueType, result.nextCursor, !result.hasNext, clock.nowMillis(), null)
            )
            Result.success(entities.size)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            Result.failure(IllegalStateException(Redactor.redact(e.message ?: "Load more failed"), e))
        }
    }

    suspend fun hasMoreQueue(workspaceId: String, queueType: String): Boolean {
        val s = syncStateDao.get(workspaceId, queueType) ?: return false
        return !s.exhausted
    }

    /** Full PR detail refresh; falls back to cached details with isStale=true on errors. */
    suspend fun getPrDetails(workspaceId: String, prKey: PrKey, forceRefresh: Boolean = true): PrDetailSnapshot {
        val cachedRow = pullRequestDao.getOne(workspaceId, prKey.repositoryFullName, prKey.number.toString())
        val cachedPr = cachedRow?.toDomain()
        val cachedComments = commentDao.getForPr(workspaceId, prKey.repositoryFullName, prKey.number.toString())
        val cachedReviews = reviewDao.getForPr(workspaceId, prKey.repositoryFullName, prKey.number.toString()).map { it.toDomain() }

        suspend fun cachedSnapshot(error: String?): PrDetailSnapshot {
            val base = cachedPr ?: return PrDetailSnapshot(null, isStale = true, error, cachedRow?.detailSyncedAt)
            val general = cachedComments.filter { !it.isInline }.map { it.toDomain() }
            val inline = cachedComments.filter { it.isInline }.map { it.toDomain() }
            val details = PullRequestDetails(
                pr = base,
                capabilities = defaultCapabilitiesFor(base, workspaceId),
                comments = general,
                inlineComments = inline,
                reviews = cachedReviews,
                commits = emptyList(),
            )
            return PrDetailSnapshot(details, isStale = true, errorMessage = error, lastDetailSyncedAt = cachedRow?.detailSyncedAt)
        }

        if (!forceRefresh && cachedPr != null && cachedRow?.detailSyncedAt != null) {
            return cachedSnapshot(null).copy(isStale = false, errorMessage = null)
        }

        return try {
            val ws = workspaceRepository.getById(workspaceId) ?: return cachedSnapshot("Workspace not found")
            val provider = sessionManager.providerFor(workspaceId)
            val freshPr = provider.getPullRequest(prKey)
            val capabilities = runCatchingNonCancellationDetail { provider.getCapabilities(freshPr) }
                ?: defaultCapabilitiesFor(freshPr)
            val fetchedComments = runCatchingNonCancellationDetail { provider.getAllComments(prKey) }
            val commentError = if (fetchedComments == null) "Could not load latest comments — showing cached comments." else null
            val generalComments = fetchedComments?.first ?: cachedComments.filter { !it.isInline }.map { it.toDomain() }
            val inlineComments = fetchedComments?.second ?: cachedComments.filter { it.isInline }.map { it.toDomain() }
            val reviews = runCatchingNonCancellationDetail { provider.getReviews(prKey) } ?: emptyList()
            val commitsPage = runCatchingNonCancellationDetail { provider.getCommits(prKey, 1, 50) }
            val commits = commitsPage?.items.orEmpty()

            // Persist PR summary + reviews + comments for offline use.
            val existingCached = pullRequestDao.getOne(workspaceId, prKey.repositoryFullName, prKey.number.toString())
            val mergedPr = PrSummaryMerger.mergeWithCache(freshPr, existingCached?.toDomain()).copy(
                reviewStatesLoaded = reviews.isNotEmpty() || freshPr.reviewStatesLoaded || ws.provider == ProviderType.BITBUCKET,
            )
            pullRequestDao.upsert(mergedPr.toEntity(workspaceId, clock.nowMillis()))
            pullRequestDao.touchDetailSyncedAt(workspaceId, prKey.repositoryFullName, prKey.number.toString(), clock.nowMillis())

            if (fetchedComments != null) {
                val commentEntities = generalComments.map { it.toEntity(workspaceId, mergedPr, isInline = false) } +
                    inlineComments.map { it.toEntity(workspaceId, mergedPr, isInline = true) }
                commentDao.replaceForPr(workspaceId, prKey.repositoryFullName, prKey.number.toString(), commentEntities)
            }

            val effectiveReviews = if (reviews.isNotEmpty()) reviews else {
                // If provider returns empty review list (e.g. Bitbucket participants model), retain prior cached review history.
                cachedReviews
            }
            reviewDao.replaceForPr(
                workspaceId, prKey.repositoryFullName, prKey.number.toString(),
                effectiveReviews.map { it.toEntity(workspaceId, mergedPr) }
            )

            val details = PullRequestDetails(
                pr = mergedPr,
                capabilities = capabilities,
                comments = generalComments,
                inlineComments = inlineComments,
                reviews = effectiveReviews,
                commits = commits,
                commitsTruncated = commitsPage?.hasNext ?: false,
            )
            PrDetailSnapshot(details, isStale = false, errorMessage = commentError, lastDetailSyncedAt = clock.nowMillis())
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            val msg = Redactor.redact(e.message ?: "Could not load pull request details")
            cachedSnapshot(msg).let { snap ->
                if (snap.details != null) snap.copy(
                    details = snap.details.copy(
                        pr = freshCachedPr(workspaceId, prKey) ?: snap.details.pr,
                    )
                ) else PrDetailSnapshot(null, isStale = true, msg, null)
            }
        }
    }

    private suspend fun freshCachedPr(workspaceId: String, prKey: PrKey): PullRequestSummary? =
        pullRequestDao.getOne(workspaceId, prKey.repositoryFullName, prKey.number.toString())?.toDomain()

    private suspend fun defaultCapabilitiesFor(pr: PullRequestSummary, workspaceId: String? = null): com.prworkspace.app.core.model.ProviderCapabilities {
        val isGithub = if (workspaceId != null) {
            workspaceRepository.getById(workspaceId)?.provider == ProviderType.GITHUB
        } else {
            !pr.htmlUrl.contains("bitbucket.org")
        }
        return com.prworkspace.app.core.model.ProviderCapabilities(
            canMerge = true,
            canSquash = true,
            canUpdateBranchInApp = isGithub,
            canRequestChanges = pr.isOpen && !pr.isDraft,
            supportsInlineComments = true,
            canApprove = pr.isOpen && !pr.isDraft,
            mergeBlockedReason = if (pr.isDraft) "Publish the draft pull request before merging" else null,
        )
    }

    private suspend fun <T> runCatchingNonCancellationDetail(block: suspend () -> T): T? = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    /** Refreshes a single PR summary into cache after a mutation without clearing unrelated cache. */
    suspend fun refreshPrSummary(workspaceId: String, prKey: PrKey): PullRequestSummary? {
        return try {
            val ws = workspaceRepository.getById(workspaceId) ?: return getCachedPr(workspaceId, prKey)
            val provider = sessionManager.providerFor(workspaceId)
            val fresh = provider.getPullRequest(prKey)
            val existing = pullRequestDao.getOne(workspaceId, prKey.repositoryFullName, prKey.number.toString())
            val merged = PrSummaryMerger.mergeWithCache(fresh, existing?.toDomain())
            pullRequestDao.upsert(merged.toEntity(workspaceId, existing?.detailSyncedAt ?: clock.nowMillis()))
            merged
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            getCachedPr(workspaceId, prKey)
        }
    }

    suspend fun refreshChangedFilesPage(workspaceId: String, prKey: PrKey, page: Int, previousLoadedCount: Int): FileListPage {
        val provider = sessionManager.providerFor(workspaceId)
        return provider.getChangedFilesPage(prKey, page, perPage = 100, previousLoadedCount = previousLoadedCount)
    }

    // ---- Drafts (never store tokens) ----

    suspend fun saveDraft(draft: DraftEntity) {
        draftDao.upsert(draft)
    }

    suspend fun getCachedRepositories(workspaceId: String): List<com.prworkspace.app.core.model.Repository> =
        repositoryDao.getForWorkspace(workspaceId).map { it.toDomain() }

    suspend fun getDraft(key: String): DraftEntity? = draftDao.get(key)

    suspend fun deleteDraft(key: String) = draftDao.delete(key)

    // ---- Async merge operation persistence ----

    suspend fun recordAsyncOperation(op: AsyncOperationEntity) = asyncOperationDao.upsert(op)

    suspend fun updateAsyncStatus(id: String, status: String) = asyncOperationDao.updateStatus(id, status)

    suspend fun getRunningAsyncOperations(): List<AsyncOperationEntity> = asyncOperationDao.getRunning()

    suspend fun getCommitsPage(workspaceId: String, prKey: PrKey, page: Int): com.prworkspace.app.domain.pr.PageResult<com.prworkspace.app.core.model.CommitInfo> {
        val provider = sessionManager.providerFor(workspaceId)
        return provider.getCommits(prKey, page, 50)
    }
}
