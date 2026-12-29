package com.prworkspace.app.data.bitbucket

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.common.toOperationState
import com.prworkspace.app.core.model.AccountInfo
import com.prworkspace.app.core.model.BranchInfo
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CommitInfo
import com.prworkspace.app.core.model.CompareResult
import com.prworkspace.app.core.model.CreatedDraft
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.DiffUnavailableReason
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStatus
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityResult
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.MyReviewState
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewSummary
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.data.remote.AppJson
import com.prworkspace.app.data.remote.DiffDiskCache
import com.prworkspace.app.data.remote.arrAt
import com.prworkspace.app.data.remote.asObj
import com.prworkspace.app.data.remote.isSafeProviderUrl
import com.prworkspace.app.data.remote.objAt
import com.prworkspace.app.data.remote.callNonRetrying
import com.prworkspace.app.data.remote.executeProviderCall
import com.prworkspace.app.data.remote.parseIso8601ToEpochMillis
import com.prworkspace.app.data.remote.streamProviderBody
import com.prworkspace.app.data.remote.strAt
import com.prworkspace.app.data.remote.strOrNull
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.DiffEngine
import com.prworkspace.app.domain.pr.FileListPage
import com.prworkspace.app.domain.pr.GitHostingProvider
import com.prworkspace.app.domain.pr.PageResult
import com.prworkspace.app.domain.pr.SessionDiffBudget
import com.prworkspace.app.domain.pr.UpdateBranchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

class BitbucketProvider(
    private val workspace: Workspace,
    private val api: BitbucketApi,
    private val clock: Clock,
    allowedHosts: Set<String> = setOf("api.bitbucket.org"),
    allowHttpForTests: Boolean = false,
    private val diffCache: DiffDiskCache? = null,
) : GitHostingProvider {
    override val providerType: ProviderType = ProviderType.BITBUCKET
    override val workspaceId: String = workspace.id

    private val allowedHostSet: Set<String> = allowedHosts
    private val allowHttp: Boolean = allowHttpForTests
    private val accountId: String get() = workspace.accountId

    private val wsScope: String get() = workspace.providerOwnerOrWorkspace.trim().ifBlank { workspace.id }

    override suspend fun validateWorkspace(): AccountInfo {
        val user = executeProviderCall(providerHint = "bitbucket") { api.currentUser() }
        val uuid = user.uuid ?: user.accountId
            ?: throw ProviderException.ValidationException("Bitbucket /user response did not include an account UUID.")
        val slug = wsScope
        executeProviderCall(providerHint = "bitbucket") { api.getWorkspace(slug) }
        return AccountInfo(
            id = uuid,
            username = user.nickname?.ifBlank { null } ?: user.displayName.orEmpty(),
            displayName = user.displayName?.ifBlank { null } ?: user.nickname ?: uuid,
            avatarUrl = user.links["avatar"]?.href,
        )
    }

    private fun accountIdOf(user: BbUser?): String = user?.uuid ?: user?.accountId.orEmpty()

    private fun repoParts(fullName: String): Pair<String, String> {
        val idx = fullName.indexOf('/')
        require(idx > 0 && idx < fullName.lastIndex) { "Invalid repository full name: $fullName" }
        return fullName.substring(0, idx) to fullName.substring(idx + 1)
    }

    private fun prCoords(prKey: PrKey): Triple<String, String, Long> {
        val (ws, slug) = repoParts(prKey.repositoryFullName)
        return Triple(ws, slug, prKey.number)
    }

    private data class CachedRepoPage(val fetchedAtMillis: Long, val response: BbPaginated<BbRepo>)

    private val repoPageCache = java.util.concurrent.ConcurrentHashMap<Int, CachedRepoPage>()
    private val repoCacheMutex = kotlinx.coroutines.sync.Mutex()

    /** Memoizes whether `q=reviewers.uuid` BBQL filtering is accepted; flips to false on first HTTP 400. */
    @Volatile
    private var reviewerQFilterSupported: Boolean = true

    /** Memoizes whether `draft = false` BBQL filtering is accepted; client-side !draft guard always applies. */
    @Volatile
    private var draftQFilterSupported: Boolean = true

    /** Single limiter shared across repo fan-outs so parallel queue syncs never oversubscribe Bitbucket. */
    private val fanOutSemaphore = Semaphore(8)

    private suspend fun getCachedRepoPage(page: Int): BbPaginated<BbRepo> {
        val safePage = page.coerceAtLeast(1)
        repoPageCache[safePage]?.let { cached ->
            if (clock.nowMillis() - cached.fetchedAtMillis < REPO_CACHE_TTL_MS) return cached.response
        }
        return repoCacheMutex.withLock {
            repoPageCache[safePage]?.let { cached ->
                if (clock.nowMillis() - cached.fetchedAtMillis < REPO_CACHE_TTL_MS) return@withLock cached.response
            }
            val fresh = executeProviderCall(providerHint = "bitbucket") {
                api.listRepos(wsScope, pagelen = REPO_PAGE_SIZE, page = safePage, sort = "-updated_on")
            }
            repoPageCache[safePage] = CachedRepoPage(clock.nowMillis(), fresh)
            fresh
        }
    }

    override suspend fun listRepositories(page: Int, perPage: Int): PageResult<Repository> {
        val res = if (perPage == REPO_PAGE_SIZE) {
            getCachedRepoPage(page)
        } else {
            executeProviderCall(providerHint = "bitbucket") {
                api.listRepos(wsScope, pagelen = perPage.coerceIn(1, 100), page = page.coerceAtLeast(1), sort = "-updated_on")
            }
        }
        val mapped = res.values.map { r ->
            val fullName = r.fullName ?: "${wsScope}/${r.slug ?: r.name.orEmpty()}"
            Repository(
                id = fullName,
                fullName = fullName,
                name = r.name ?: r.slug ?: fullName.substringAfter('/'),
                owner = fullName.substringBefore('/'),
                isPrivate = r.isPrivate,
                defaultBranch = r.mainbranch?.name ?: "main",
                htmlUrl = r.links["html"]?.href ?: "https://bitbucket.org/$fullName",
                canMerge = true,
                canSquash = true,
            )
        }
        return PageResult(mapped, hasNext = !res.next.isNullOrBlank(), nextCursor = res.next, totalCount = res.size)
    }

    override suspend fun listAuthoredPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        val res: BbPaginated<BbPr> = if (!cursor.isNullOrBlank() && cursor.startsWith("http")) {
            if (!isSafeProviderUrl(cursor, allowedHostSet, allowHttp)) {
                throw ProviderException.ValidationException("Unsafe pagination URL refused.")
            }
            executeProviderCall(providerHint = "bitbucket") { api.nextPrPage(cursor) }
        } else {
            fetchAuthoredFirstPage(pageSize)
        }
        // Client-side guard even when server-side draft q filter had to fall back.
        val prs = res.values.filter { !it.draft }.map { mapBbPr(it) }
        return PageResult(prs, hasNext = !res.next.isNullOrBlank(), nextCursor = res.next, totalCount = res.size)
    }

    private suspend fun fetchAuthoredFirstPage(pageSize: Int): BbPaginated<BbPr> {
        val qParam = if (draftQFilterSupported) BBQL_NON_DRAFT_Q else null
        if (qParam != null) {
            try {
                return executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
                    api.listAuthoredByUser(
                        workspace = wsScope,
                        selectedUser = accountId,
                        state = "OPEN",
                        pagelen = pageSize.coerceIn(1, 50),
                        sort = "-updated_on",
                        q = qParam,
                        fields = BB_PR_AUTHORED_FIELDS,
                    )
                }
            } catch (e: ProviderException.ValidationException) {
                if (e.httpCode != 400) throw e
                draftQFilterSupported = false
            }
        }
        return executeProviderCall(providerHint = "bitbucket") {
            api.listAuthoredByUser(
                workspace = wsScope,
                selectedUser = accountId,
                state = "OPEN",
                pagelen = pageSize.coerceIn(1, 50),
                sort = "-updated_on",
                q = null,
                fields = BB_PR_AUTHORED_FIELDS,
            )
        }
    }

    /**
     * Bitbucket assigned PRs come from paginated repository PR queries with reviewer filters.
     * Repositories are listed once per 60s window (sorted by most recently updated) and scanned in bounded
     * batches through the shared provider fan-out limiter. One cursor step advances at most
     * [ASSIGNED_MAX_BATCHES_PER_CALL] batches and stops early once [pageSize] matches are found, so callers
     * are not forced to walk the entire workspace to find the first page of assigned PRs.
     */
    override suspend fun listAssignedPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        val parts = (cursor ?: "1:0").split(':')
        var repoPage = parts.getOrNull(0)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        var indexInPage = (parts.getOrNull(1)?.toIntOrNull() ?: 0).coerceAtLeast(0)

        val collected = LinkedHashMap<String, PullRequestSummary>()
        var batchesScanned = 0
        var moreReposExist = true

        while (batchesScanned < ASSIGNED_MAX_BATCHES_PER_CALL && (collected.size < pageSize || batchesScanned == 0)) {
            val repoRes = getCachedRepoPage(repoPage)
            val repos = repoRes.values
            if (indexInPage >= repos.size) {
                if (!repoRes.next.isNullOrBlank()) {
                    repoPage += 1
                    indexInPage = 0
                    batchesScanned++
                    continue
                } else {
                    moreReposExist = false
                    break
                }
            }

            val endExclusive = minOf(repos.size, indexInPage + ASSIGNED_BATCH_REPOS)
            val batchRepos = repos.subList(indexInPage, endExclusive)
            val batchPrs = coroutineScope {
                batchRepos.map { repoDto ->
                    async {
                        fanOutSemaphore.withPermit {
                            val fullName = repoDto.fullName ?: "${wsScope}/${repoDto.slug ?: repoDto.name}"
                            val (ws, slug) = repoParts(fullName)
                            try {
                                fetchRepoAssignedPrs(ws, slug)
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Exception) {
                                emptyList<PullRequestSummary>()
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
            for (pr in batchPrs) {
                val idInSet = pr.reviewerIds.contains(accountId) || pr.assigneeIds.contains(accountId)
                if (idInSet && pr.state == PrState.OPEN) {
                    collected["${pr.repositoryId}:${pr.id}"] = pr
                }
            }

            batchesScanned++
            if (endExclusive < repos.size) {
                indexInPage = endExclusive
                moreReposExist = true
            } else if (!repoRes.next.isNullOrBlank()) {
                repoPage += 1
                indexInPage = 0
                moreReposExist = true
            } else {
                moreReposExist = false
            }

            if (collected.size >= pageSize) break
            if (!moreReposExist) break
        }

        val items = collected.values.sortedByDescending { it.updatedAt }
        return PageResult(
            items = items,
            hasNext = moreReposExist,
            nextCursor = if (moreReposExist) "$repoPage:$indexInPage" else null,
        )
    }

    private suspend fun fetchRepoAssignedPrs(ws: String, slug: String): List<PullRequestSummary> {
        val reviewerQ = "reviewers.uuid=\"$accountId\""
        // Step 1: reviewer + non-draft BBQL filter (avoids downloading draft PR pages entirely).
        if (reviewerQFilterSupported && draftQFilterSupported) {
            try {
                val res = executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
                    api.listRepoPulls(
                        ws, slug,
                        states = listOf("OPEN"),
                        pagelen = 50,
                        page = 1,
                        q = "$reviewerQ AND $BBQL_NON_DRAFT_Q",
                        sort = "-updated_on",
                        fields = BB_PR_LIST_FIELDS,
                    )
                }
                return res.values.mapNonDraftBbPrs()
            } catch (e: ProviderException.ValidationException) {
                if (e.httpCode != 400) throw e
                draftQFilterSupported = false
            }
        }
        // Step 2: reviewer BBQL filter only.
        if (reviewerQFilterSupported) {
            try {
                val res = executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
                    api.listRepoPulls(
                        ws, slug,
                        states = listOf("OPEN"),
                        pagelen = 50,
                        page = 1,
                        q = reviewerQ,
                        sort = "-updated_on",
                        fields = BB_PR_LIST_FIELDS,
                    )
                }
                return res.values.mapNonDraftBbPrs()
            } catch (e: ProviderException.ValidationException) {
                if (e.httpCode != 400) throw e
                // Reviewer BBQL filter rejected (400): remember for this session so remaining repos and later
                // refreshes go straight to the client-side filter instead of failing once per repo every sync.
                reviewerQFilterSupported = false
            }
        }
        // Step 3: unfiltered open PRs, filtered locally (both reviewer and non-draft).
        val res = executeProviderCall(providerHint = "bitbucket") {
            api.listRepoPulls(
                ws, slug,
                states = listOf("OPEN"),
                pagelen = 50,
                page = 1,
                q = null,
                sort = "-updated_on",
                fields = BB_PR_LIST_FIELDS,
            )
        }
        return res.values.mapNonDraftBbPrs()
    }

    private fun List<BbPr>.mapNonDraftBbPrs(): List<PullRequestSummary> =
        filter { !it.draft }.map { mapBbPr(it).copy(reviewStatesLoaded = false) }

    private suspend fun fetchRepoOpenPrPage(ws: String, slug: String, prPage: Int): BbPaginated<BbPr> {
        if (draftQFilterSupported) {
            try {
                return executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
                    api.listRepoPulls(
                        ws, slug,
                        states = listOf("OPEN"),
                        pagelen = 50,
                        page = prPage,
                        q = BBQL_NON_DRAFT_Q,
                        sort = "-updated_on",
                        fields = BB_PR_LIST_FIELDS,
                    )
                }
            } catch (e: ProviderException.ValidationException) {
                if (e.httpCode != 400) throw e
                draftQFilterSupported = false
            }
        }
        return executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
            api.listRepoPulls(
                ws, slug,
                states = listOf("OPEN"),
                pagelen = 50,
                page = prPage,
                q = null,
                sort = "-updated_on",
                fields = BB_PR_LIST_FIELDS,
            )
        }
    }

    /**
     * Open PRs across workspace repositories (not filtered by reviewer or author).
     * Bitbucket PR endpoints cap `pagelen` at 50 — passing 100 returns HTTP 400 "Invalid pagelen".
     * Follows every page of `/pullrequests?state=OPEN` per repo so repos with >50 open PRs are fully loaded.
     * One cursor step = one repository page (50 repos), encoded as the next page number string.
     */
    override suspend fun listAllOpenPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        if (cursor == "DONE") return PageResult(emptyList(), hasNext = false, nextCursor = null)
        val page = (cursor?.trim()?.toIntOrNull() ?: 1).coerceAtLeast(1)
        val repoRes = getCachedRepoPage(page)
        val repos = repoRes.values
        if (repos.isEmpty()) {
            val hasNextEmpty = !repoRes.next.isNullOrBlank()
            return PageResult(emptyList(), hasNext = hasNextEmpty, nextCursor = if (hasNextEmpty) (page + 1).toString() else null)
        }

        val collected = java.util.concurrent.ConcurrentHashMap<String, PullRequestSummary>()
        val failedRepos = java.util.concurrent.atomic.AtomicInteger(0)
        val firstError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)

        coroutineScope {
            repos.map { repoDto ->
                async {
                    fanOutSemaphore.withPermit {
                        val fullName = repoDto.fullName ?: "${wsScope}/${repoDto.slug ?: repoDto.name}"
                        val (ws, slug) = repoParts(fullName)
                        try {
                            var prPage = 1
                            while (prPage <= 20) {
                                val res = fetchRepoOpenPrPage(ws, slug, prPage)
                                for (dto in res.values) {
                                    if (dto.draft) continue
                                    val pr = mapBbPr(dto).copy(reviewStatesLoaded = false)
                                    if (pr.state == PrState.OPEN) collected["${pr.repositoryId}:${pr.id}"] = pr
                                }
                                if (res.next.isNullOrBlank() || res.values.isEmpty()) break
                                prPage++
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: Throwable) {
                            failedRepos.incrementAndGet()
                            firstError.compareAndSet(null, e)
                        }
                    }
                }
            }.awaitAll()
        }

        if (failedRepos.get() == repos.size) {
            throw (firstError.get() ?: ProviderException.OfflineException("Failed to load open PRs from workspace repositories"))
        }

        val hasNext = !repoRes.next.isNullOrBlank()
        val items = collected.values.sortedWith(compareByDescending<PullRequestSummary> { it.updatedAt }.thenByDescending { it.number })
        return PageResult(
            items = items,
            hasNext = hasNext,
            nextCursor = if (hasNext) (page + 1).toString() else null,
        )
    }

    override suspend fun countAllOpenPullRequests(): Int? {
        suspend fun callCount(q: String?): BbPaginated<BbPr> = executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
            api.listWorkspacePullRequests(
                workspace = wsScope,
                state = "OPEN",
                pagelen = 1,
                page = 1,
                q = q,
                fields = "size",
            )
        }
        val res = if (draftQFilterSupported) {
            try {
                callCount(BBQL_NON_DRAFT_Q)
            } catch (e: ProviderException.ValidationException) {
                if (e.httpCode != 400) throw e
                draftQFilterSupported = false
                callCount(null)
            }
        } else {
            callCount(null)
        }
        return res.size
    }

    override suspend fun enrichReviewStates(prs: List<PullRequestSummary>): List<PullRequestSummary> = prs

    override suspend fun getPullRequest(prKey: PrKey): PullRequestSummary {
        val (ws, slug, id) = prCoords(prKey)
        val dto = executeProviderCall(providerHint = "bitbucket") { api.getPull(ws, slug, id) }
        val mergeState = runCatchingNonCancellation {
            evaluateMergeabilityChecks(ws, slug, id).state
        } ?: MergeabilityState.UNKNOWN
        return mapBbPr(dto).copy(mergeability = mergeState)
    }

    private fun mapBbPr(dto: BbPr): PullRequestSummary {
        val repoFull = dto.destination?.repository?.fullName
            ?: "${dto.destination?.repository?.slug?.let { wsScope + "/" + it } ?: "$wsScope/unknown"}"
        val state = when (dto.state.uppercase()) {
            "MERGED" -> PrState.MERGED
            "DECLINED" -> PrState.DECLINED
            "SUPERSEDED" -> PrState.SUPERSEDED
            else -> PrState.OPEN
        }
        val reviewerIds = dto.reviewers.map { accountIdOf(it) }.filter { it.isNotBlank() }
        val assigneeIds = dto.assignees.orEmpty().map { accountIdOf(it) }.filter { it.isNotBlank() }
        val requestedChanges = dto.participants
            .filter { it.state.equals("changes_requested", true) }
            .map { accountIdOf(it.user) }
            .filter { it.isNotBlank() }
            .toSet()
        val approvals = dto.participants.count { it.state.equals("approved", true) || (it.approved && !it.state.equals("changes_requested", true)) }
        val myParticipant = dto.participants.firstOrNull { accountIdOf(it.user) == accountId }
        val myReviewState = when {
            myParticipant?.state.equals("approved", true) || myParticipant?.approved == true && myParticipant?.state != "changes_requested" -> MyReviewState.APPROVED
            myParticipant?.state.equals("changes_requested", true) -> MyReviewState.CHANGES_REQUESTED
            else -> MyReviewState.NONE
        }
        val pendingReviewers = (reviewerIds.toSet() - dto.participants.map { accountIdOf(it.user) }.toSet()).size

        return PullRequestSummary(
            id = dto.id.toString(),
            repositoryId = repoFull,
            repositoryFullName = repoFull,
            number = dto.id,
            title = dto.title,
            description = dto.description?.takeIf { it.isNotBlank() } ?: dto.summary?.raw,
            authorId = accountIdOf(dto.author),
            authorLogin = dto.author?.displayName ?: dto.author?.nickname.orEmpty(),
            authorAvatarUrl = dto.author?.links?.get("avatar")?.href,
            sourceBranch = dto.source?.branch?.name.orEmpty(),
            targetBranch = dto.destination?.branch?.name.orEmpty(),
            sourceSha = dto.source?.commit?.hash,
            targetSha = dto.destination?.commit?.hash,
            state = state,
            isDraft = dto.draft,
            createdAt = parseIso8601ToEpochMillis(dto.createdOn),
            updatedAt = parseIso8601ToEpochMillis(dto.updatedOn),
            htmlUrl = dto.links["html"]?.href ?: "https://bitbucket.org/$repoFull/pull-requests/${dto.id}",
            reviewerIds = reviewerIds,
            assigneeIds = assigneeIds,
            requestedChangeReviewerIds = requestedChanges,
            mergeability = MergeabilityState.UNKNOWN,
            reviewSummary = ReviewSummary(
                approvals = approvals,
                changesRequested = requestedChanges.size,
                pendingReviewers = pendingReviewers,
                myReviewState = myReviewState,
            ),
            providerMergeStrategies = dto.destination?.branch?.mergeStrategies.orEmpty(),
        )
    }

    override suspend fun getCapabilities(pr: PullRequestSummary): ProviderCapabilities {
        val strategies = pr.providerMergeStrategies
        val allowMergeStrategy = strategies.isEmpty() || strategies.contains("merge_commit")
        val allowSquashStrategy = strategies.isEmpty() || strategies.contains("squash")
        val reviewAllowed = pr.isOpen && pr.authorId != accountId
        val mergeBlocked = when {
            !pr.isOpen -> "Pull request is not open"
            pr.isDraft -> "Publish the draft pull request before merging (Bitbucket cannot merge drafts)"
            pr.mergeability == MergeabilityState.CONFLICTED -> "Resolve Git merge conflicts before merging"
            else -> null
        }
        return ProviderCapabilities(
            canMerge = allowMergeStrategy,
            canSquash = allowSquashStrategy,
            canUpdateBranchInApp = false,
            canRequestChanges = reviewAllowed,
            supportsInlineComments = true,
            supportsFullChecks = false,
            mergeBlockedReason = mergeBlocked,
            canApprove = reviewAllowed,
        )
    }

    private suspend fun fetchAllBbComments(prKey: PrKey): List<BbComment> {
        val (ws, slug, id) = prCoords(prKey)
        val out = mutableListOf<BbComment>()
        var nextUrl: String? = null
        var page = 1
        while (page <= 20) {
            val pageUrl = nextUrl
            val res = if (pageUrl != null) {
                if (!isSafeProviderUrl(pageUrl, allowedHostSet, allowHttp)) break
                executeProviderCall(providerHint = "bitbucket") { api.nextPrCommentsPage(pageUrl) }
            } else {
                executeProviderCall(providerHint = "bitbucket") {
                    api.listComments(ws, slug, id, pagelen = 50, page = page)
                }
            }
            out.addAll(res.values.filter { !it.deleted })
            if (res.next.isNullOrBlank()) break
            nextUrl = res.next
            page++
        }
        return out
    }

    override suspend fun getComments(prKey: PrKey): List<Comment> =
        fetchAllBbComments(prKey).filter { it.inline == null }.map { it.toDomain(false) }

    override suspend fun getInlineComments(prKey: PrKey): List<Comment> =
        fetchAllBbComments(prKey).filter { it.inline != null }.map { it.toDomain(true) }

    override suspend fun getAllComments(prKey: PrKey): Pair<List<Comment>, List<Comment>> {
        // Bitbucket serves general and inline comments from one endpoint (and thread replies often omit
        // the `inline` object even though their parent is inline). Fetch once and classify by root parent.
        val raw = fetchAllBbComments(prKey)
        val byId = raw.associateBy { it.id }

        fun rootOf(c: BbComment): BbComment {
            var cur = c
            val seen = HashSet<Long>()
            while (cur.parent?.id != null && seen.add(cur.id)) {
                val parentId = cur.parent?.id ?: break
                val p = byId[parentId] ?: break
                cur = p
            }
            return cur
        }

        val general = mutableListOf<Comment>()
        val inline = mutableListOf<Comment>()
        val rootDomainCache = HashMap<Long, Comment>()
        for (c in raw) {
            val rootRaw = rootOf(c)
            val isInlineThread = rootRaw.inline != null || c.inline != null
            val domain = c.toDomain(isInlineThread)
            if (isInlineThread) {
                if (c.inline == null) {
                    val rootDom = rootDomainCache.getOrPut(rootRaw.id) { rootRaw.toDomain(true) }
                    inline.add(
                        domain.copy(
                            path = domain.path ?: rootDom.path,
                            line = domain.line ?: rootDom.line,
                            originalLine = domain.originalLine ?: rootDom.originalLine,
                            side = domain.side ?: rootDom.side,
                        )
                    )
                } else {
                    inline.add(domain)
                }
            } else {
                general.add(domain)
            }
        }
        return Pair(general.sortedBy { it.createdAt }, inline.sortedBy { it.createdAt })
    }

    override suspend fun getReviews(prKey: PrKey): List<ReviewEvent> {
        // Bitbucket current review state is already represented on PR participants; derive events for audit.
        val pr = getPullRequest(prKey)
        return emptyList()
    }

    override suspend fun getCommits(prKey: PrKey, page: Int, perPage: Int): PageResult<CommitInfo> {
        val (ws, slug, id) = prCoords(prKey)
        val size = perPage.coerceIn(1, 100)
        val res = executeProviderCall(providerHint = "bitbucket") {
            api.listPullCommits(ws, slug, id, pagelen = size, page = page.coerceAtLeast(1))
        }
        return PageResult(
            items = res.values.map { it.toDomainCommit() },
            hasNext = !res.next.isNullOrBlank(),
            nextCursor = res.next ?: (page + 1).toString(),
        )
    }

    override suspend fun addGeneralComment(prKey: PrKey, body: String): Comment {
        require(body.isNotBlank()) { "Comment cannot be empty" }
        val (ws, slug, id) = prCoords(prKey)
        val payload = buildJsonObject {
            put("content", buildJsonObject { put("raw", body.trim()) })
        }
        val created = callNonRetrying(providerHint = "bitbucket") {
            api.createComment(ws, slug, id, payload)
        }
        return created.toDomain(false)
    }

    override suspend fun addInlineComment(prKey: PrKey, target: InlineTarget, body: String, headSha: String): Comment {
        require(body.isNotBlank()) { "Comment cannot be empty" }
        require(target.path.isNotBlank() && target.line > 0) { "Inline comment anchor line is invalid" }
        val (ws, slug, id) = prCoords(prKey)
        val inline = buildJsonObject {
            put("path", target.path)
            if (target.side == InlineSide.NEW) {
                put("to", target.line)
            } else {
                put("from", target.line)
            }
        }
        val payload = buildJsonObject {
            put("content", buildJsonObject { put("raw", body.trim()) })
            put("inline", inline)
        }
        val created = callNonRetrying(providerHint = "bitbucket") {
            api.createComment(ws, slug, id, payload)
        }
        return created.toDomain(true).copy(
            side = target.side,
            line = if (target.side == InlineSide.NEW) (created.inline?.to ?: target.line) else (created.inline?.from ?: target.line),
            path = created.inline?.path ?: target.path,
        )
    }

    private fun BbComment.toDomain(isInline: Boolean): Comment {
        val inObj = inline
        return Comment(
            id = id.toString(),
            authorId = accountIdOf(user),
            authorName = user?.displayName ?: user?.nickname.orEmpty(),
            authorAvatarUrl = user?.links?.get("avatar")?.href,
            body = content?.raw.orEmpty(),
            createdAt = parseIso8601ToEpochMillis(createdOn),
            updatedAt = parseIso8601ToEpochMillis(updatedOn),
            path = inObj?.path,
            line = inObj?.to ?: inObj?.from,
            originalLine = inObj?.from,
            position = null,
            side = when {
                inObj == null -> null
                inObj.to != null -> InlineSide.NEW
                else -> InlineSide.OLD
            },
            replyToId = parent?.id?.toString(),
            isResolved = resolution != null,
        )
    }

    override suspend fun getChangedFilesPage(
        prKey: PrKey,
        page: Int,
        perPage: Int,
        previousLoadedCount: Int,
    ): FileListPage {
        val (ws, slug, id) = prCoords(prKey)
        val size = perPage.coerceIn(1, 100)
        val safePage = page.coerceAtLeast(1)
        val res = executeProviderCall(providerHint = "bitbucket") {
            api.listPullDiffstat(ws, slug, id, pagelen = size, page = safePage)
        }
        val files = res.values.map { ds ->
            val path = ds.new?.path ?: ds.old?.path.orEmpty()
            val binary = ds.new?.attributes.orEmpty().contains("binary") ||
                ds.old?.attributes.orEmpty().contains("binary")
            ChangedFile(
                path = path,
                previousPath = ds.old?.path?.takeIf { it != path && ds.status == "renamed" },
                status = when (ds.status.lowercase()) {
                    "added" -> FileChangeStatus.ADDED
                    "removed" -> FileChangeStatus.REMOVED
                    "renamed" -> FileChangeStatus.RENAMED
                    else -> FileChangeStatus.MODIFIED
                },
                additions = ds.linesAdded,
                deletions = ds.linesRemoved,
                sha = null,
                isBinary = binary,
                isGenerated = DiffEngine.isGeneratedPath(path),
                hasPatch = !binary,
            )
        }
        val hasNext = !res.next.isNullOrBlank()
        return FileListPage(
            files = files,
            page = safePage,
            hasNext = hasNext,
            totalLoadedFiles = previousLoadedCount + files.size,
            isListTruncatedByProvider = false,
        )
    }

    override suspend fun loadFileDiff(
        pr: PullRequestSummary,
        file: ChangedFile,
        sessionBudget: SessionDiffBudget,
        config: DiffBudgetConfig,
    ): FileDiffState {
        if (file.isBinary) {
            return FileDiffState.Unavailable(
                DiffUnavailableReason.BINARY,
                "Binary file — text diff preview is unavailable. Open in Bitbucket to inspect.",
            )
        }
        val cacheKey = diffCache?.cacheKey(workspace.id, pr, file.path)
        diffCache?.read(cacheKey ?: "")?.let { return it }
        if (sessionBudget.remainingBytes() <= 0L) {
            return FileDiffState.Unavailable(
                DiffUnavailableReason.BUDGET_EXHAUSTED,
                "Session download budget reached. Extend the budget to load more diffs.",
            )
        }

        val ws = pr.repositoryFullName.substringBefore('/')
        val slug = pr.repositoryFullName.substringAfter('/')
        val parentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]

        // Primary: the PR's own diff endpoint (redirects to Bitbucket's canonical PR revspec), so the diff
        // matches exactly what /pullrequests/{id}/diffstat listed in the Files tab and supports per-path filtering.
        var primaryErrorNote: String? = null
        val primaryResult: FileDiffState? = try {
            val state = streamProviderBody(providerHint = "bitbucket", openCall = {
                api.getPullPathDiff(ws, slug, pr.number.toLong(), file.path, binary = true)
            }) { stream ->
                DiffEngine.parseFilePatch(
                    input = stream,
                    targetPath = file.path,
                    config = config,
                    sessionBudget = sessionBudget,
                    fileKnownGenerated = file.isGenerated,
                    patchBodyOnly = false,
                    shouldStop = { parentJob?.isActive == false },
                    previousPath = file.previousPath,
                )
            }
            if (state is FileDiffState.Loaded && cacheKey != null) diffCache?.write(cacheKey, state)
            if (state !is FileDiffState.Loaded) {
                primaryErrorNote = (state as? FileDiffState.Unavailable)?.message ?: "PR diff stream unusable"
            }
            state
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            primaryErrorNote = Redactor.redact(e.message ?: e.javaClass.simpleName ?: "PR diff request failed")
            null
        }

        if (primaryResult is FileDiffState.Loaded ||
            (primaryResult is FileDiffState.Unavailable && primaryResult.reason == DiffUnavailableReason.BINARY)
        ) {
            return primaryResult
        }

        // Fallback: commit revspec on Bitbucket's /diff/{spec}.
        // IMPORTANT Bitbucket revspec order: FIRST = source (changes to preview), SECOND = target to compare against
        // (opposite of git diff), and topic=true for three-dot (merge-base) semantics.
        val targetRef = pr.targetSha?.takeIf { it.isNotBlank() } ?: pr.targetBranch
        val sourceRef = pr.sourceSha?.takeIf { it.isNotBlank() } ?: pr.sourceBranch
        val spec = "$sourceRef..$targetRef"
        return try {
            val state = streamProviderBody(providerHint = "bitbucket", openCall = {
                api.getPathDiff(ws, slug, spec, file.path, topic = true, binary = true)
            }) { stream ->
                DiffEngine.parseFilePatch(
                    input = stream,
                    targetPath = file.path,
                    config = config,
                    sessionBudget = sessionBudget,
                    fileKnownGenerated = file.isGenerated,
                    patchBodyOnly = false,
                    shouldStop = { parentJob?.isActive == false },
                    previousPath = file.previousPath,
                )
            }
            if (state is FileDiffState.Loaded && cacheKey != null) diffCache?.write(cacheKey, state)
            if (state is FileDiffState.Unavailable && state.reason == DiffUnavailableReason.NOT_FOUND) {
                state.copy(
                    message = state.message +
                        " Checked PR diff and merge-base diff ($spec)." +
                        (primaryErrorNote?.let { " PR diff result: $it" } ?: ""),
                )
            } else {
                state
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val detail = Redactor.redact(e.message ?: e.javaClass.simpleName ?: "Failed to load file diff")
            val combined = if (primaryErrorNote != null) "$detail (PR diff also failed: $primaryErrorNote)" else detail
            FileDiffState.Error(combined, retryable = true)
        }
    }

    override suspend fun listBranches(repositoryFullName: String, page: Int, perPage: Int): PageResult<BranchInfo> {
        val (ws, slug) = repoParts(repositoryFullName)
        val res = executeProviderCall(providerHint = "bitbucket") {
            api.listBranches(ws, slug, pagelen = perPage.coerceIn(1, 100), page = page.coerceAtLeast(1))
        }
        return PageResult(
            items = res.values.mapNotNull { b -> b.name?.let { BranchInfo(it, b.target?.hash.orEmpty()) } },
            hasNext = !res.next.isNullOrBlank(),
            nextCursor = res.next ?: (page + 1).toString(),
        )
    }

    override suspend fun listReviewerCandidates(repositoryFullName: String, query: String): List<ReviewerCandidate> {
        val ws = repositoryFullName.substringBefore('/')
        val values = mutableListOf<JsonObject>()
        var nextUrl: String? = null
        var page = 1
        while (page <= 10) {
            val membersUrl = nextUrl
            val res = if (membersUrl != null && isSafeProviderUrl(membersUrl, allowedHostSet, allowHttp)) {
                executeProviderCall(providerHint = "bitbucket") { api.getMembersByUrl(membersUrl) }
            } else {
                executeProviderCall(providerHint = "bitbucket") {
                    api.listWorkspaceMembers(ws, pagelen = 50, page = page)
                }
            }
            res.arrAt("values").orEmpty().forEach { v ->
                v.asObj()?.let { values.add(it) }
            }
            val next = res.strAt("next")
            if (next.isNullOrBlank()) break
            nextUrl = next
            page++
        }
        val candidates = values.mapNotNull { obj ->
            val u = obj.objAt("user") ?: obj
            val uuid = u.strAt("uuid") ?: return@mapNotNull null
            val name = u.strAt("display_name") ?: u.strAt("nickname") ?: uuid
            val avatar = u.objAt("links")?.objAt("avatar")?.strAt("href")
            ReviewerCandidate(id = uuid, login = name, displayName = name, avatarUrl = avatar)
        }.distinctBy { it.id }

        return if (query.isBlank()) candidates else {
            val q = query.trim().lowercase()
            candidates.filter { it.login.lowercase().contains(q) }
        }
    }

    override suspend fun compareBranches(repositoryFullName: String, targetBranch: String, sourceBranch: String): CompareResult {
        val (ws, slug) = repoParts(repositoryFullName)
        val targetBranchDto = executeProviderCall(providerHint = "bitbucket") {
            api.getBranch(ws, slug, targetBranch)
        }
        val sourceBranchDto = executeProviderCall(providerHint = "bitbucket") {
            api.getBranch(ws, slug, sourceBranch)
        }
        val targetSha = targetBranchDto.target?.hash.orEmpty()
        val sourceSha = sourceBranchDto.target?.hash.orEmpty()
        // Bitbucket revspec order is <source>..<target> (first commit holds the changes to preview), with topic=true.
        val spec = "$sourceSha..$targetSha"

        val files = mutableListOf<ChangedFile>()
        var diffstatNext: String? = null
        var diffstatPage = 1
        var diffstatTruncated = false
        while (diffstatPage <= 20) {
            val ds = executeProviderCall(providerHint = "bitbucket") {
                api.compareDiffstat(ws, slug, spec, topic = true, pagelen = 100, page = diffstatPage)
            }
            for (d in ds.values) {
                val p = d.new?.path ?: d.old?.path.orEmpty()
                val binary = d.new?.attributes.orEmpty().contains("binary") || d.old?.attributes.orEmpty().contains("binary")
                files.add(
                    ChangedFile(
                        path = p,
                        previousPath = d.old?.path?.takeIf { it != p && d.status == "renamed" },
                        status = when (d.status.lowercase()) {
                            "added" -> FileChangeStatus.ADDED
                            "removed" -> FileChangeStatus.REMOVED
                            "renamed" -> FileChangeStatus.RENAMED
                            else -> FileChangeStatus.MODIFIED
                        },
                        additions = d.linesAdded,
                        deletions = d.linesRemoved,
                        isBinary = binary,
                        isGenerated = DiffEngine.isGeneratedPath(p),
                        hasPatch = !binary,
                    )
                )
            }
            diffstatNext = ds.next
            if (diffstatNext.isNullOrBlank()) break
            diffstatPage++
        }
        if (!diffstatNext.isNullOrBlank()) diffstatTruncated = true

        // Ahead commits on source relative to target; behind count via size query.
        val commitsRes = runCatchingNonCancellation {
            executeProviderCall(providerHint = "bitbucket", maxAttempts = 1) {
                api.listCommitsRange(ws, slug, include = sourceSha, exclude = targetSha, pagelen = 50, page = 1)
            }
        }
        val behindRes = runCatchingNonCancellation {
            executeProviderCall(providerHint = "bitbucket", maxAttempts = 1) {
                api.listCommitsRange(ws, slug, include = targetSha, exclude = sourceSha, pagelen = 1, page = 1)
            }
        }

        val aheadCount = commitsRes?.size ?: commitsRes?.values?.size
        val behindCount = behindRes?.size ?: behindRes?.values?.size
        val status = when {
            targetSha == sourceSha -> "identical"
            (aheadCount ?: 0) > 0 && (behindCount ?: 0) > 0 -> "diverged"
            (aheadCount ?: 0) > 0 -> "ahead"
            (behindCount ?: 0) > 0 -> "behind"
            else -> "unknown"
        }
        val note = if (commitsRes == null) {
            "Ahead/behind commit counts could not be retrieved; showing diff summary only."
        } else if (aheadCount != null && (commitsRes.size ?: 0) > 50) {
            "Showing first 50 ahead commits (total ahead: $aheadCount)."
        } else null

        return CompareResult(
            aheadBy = aheadCount,
            behindBy = behindCount,
            status = status,
            commits = commitsRes?.values.orEmpty().map { it.toDomainCommit() },
            files = files,
            filesTruncated = diffstatTruncated,
            note = note,
        )
    }

    override suspend fun createDraftPullRequest(input: CreatePrInput): CreatedDraft {
        val ws = input.ownerOrWorkspace.ifBlank { input.repositoryFullName.substringBefore('/') }
        val slug = input.repoSlug.ifBlank { input.repositoryFullName.substringAfter('/') }
        val reviewers = if (input.reviewerIds.isEmpty()) null else input.reviewerIds.map { BbReviewerBody(it) }
        val created = callNonRetrying(providerHint = "bitbucket") {
            api.createPull(
                ws, slug,
                BbCreatePrBody(
                    title = input.title.trim(),
                    description = input.description.takeIf { it.isNotBlank() },
                    source = BbPrSourceBody(BbBranchInBody(input.sourceBranch)),
                    destination = BbPrSourceBody(BbBranchInBody(input.targetBranch)),
                    reviewers = reviewers,
                    draft = true,
                    closeSourceBranch = input.closeSourceBranch,
                ),
            )
        }
        return CreatedDraft(pr = mapBbPr(created), nodeId = null)
    }

    override suspend fun assignReviewers(pr: PullRequestSummary, reviewers: List<ReviewerCandidate>): Unit {
        val ws = pr.repositoryFullName.substringBefore('/')
        val slug = pr.repositoryFullName.substringAfter('/')
        val id = pr.number
        val body = buildJsonObject {
            put("title", pr.title)
            put("reviewers", buildJsonArray { reviewers.forEach { add(buildJsonObject { put("uuid", it.id) }) } })
        }
        callNonRetrying(providerHint = "bitbucket") {
            api.updatePull(ws, slug, id, body)
        }
    }

    override suspend fun publishPullRequest(pr: PullRequestSummary): PullRequestSummary {
        val (ws, slug, id) = Triple(pr.repositoryFullName.substringBefore('/'), pr.repositoryFullName.substringAfter('/'), pr.number)
        val updated = callNonRetrying(providerHint = "bitbucket") {
            api.updatePull(ws, slug, id, buildJsonObject {
                put("title", pr.title)
                put("draft", false)
            })
        }
        return mapBbPr(updated)
    }

    override suspend fun cancelPullRequest(pr: PullRequestSummary): PullRequestSummary {
        val (ws, slug, id) = Triple(pr.repositoryFullName.substringBefore('/'), pr.repositoryFullName.substringAfter('/'), pr.number)
        val updated = callNonRetrying(providerHint = "bitbucket") {
            api.declinePull(ws, slug, id)
        }
        return mapBbPr(updated)
    }

    override suspend fun checkMergeability(pr: PullRequestSummary): MergeabilityResult {
        val (ws, slug, id) = Triple(pr.repositoryFullName.substringBefore('/'), pr.repositoryFullName.substringAfter('/'), pr.number)
        return evaluateMergeabilityChecks(ws, slug, id)
    }

    private suspend fun evaluateMergeabilityChecks(ws: String, slug: String, id: Long): MergeabilityResult {
        val res = executeProviderCall(providerHint = "bitbucket", maxAttempts = 2) {
            api.getMergeabilityChecks(ws, slug, id)
        }
        val checks = res.values
        val gitCheck = checks.firstOrNull { it.type == "git_mergeability_check" }
        val gitStatus = gitCheck?.status?.uppercase()
        val gitReason = gitCheck?.reason?.lowercase()

        val gitConflictFree: Boolean? = when {
            gitCheck == null -> null
            gitStatus == "PENDING" -> null
            gitStatus == "UNKNOWN" || gitStatus == "SKIPPED" -> null
            gitReason == "clean" || gitStatus == "PASSED" -> true
            gitReason in listOf("conflicts", "merge_impossible") || gitStatus == "FAILED" -> false
            else -> null
        }

        val state = when (gitConflictFree) {
            null -> if (gitStatus == "PENDING") MergeabilityState.CHECKING else MergeabilityState.UNKNOWN
            false -> MergeabilityState.CONFLICTED
            true -> {
                val blockers = blockingChecks(checks)
                if (blockers.isNotEmpty()) MergeabilityState.BLOCKED else MergeabilityState.READY
            }
        }

        val conflictPaths = if (gitConflictFree == false) {
            runCatchingNonCancellation {
                val c = executeProviderCall(providerHint = "bitbucket", maxAttempts = 1) { api.getConflicts(ws, slug, id) }
                c.arrAt("values").orEmpty().mapNotNull { v ->
                    val o = v.asObj()
                    o?.objAt("new")?.strAt("path") ?: o?.objAt("old")?.strAt("path") ?: o?.strAt("path")
                }.take(50)
            }.orEmpty()
        } else emptyList()

        val blockers = mutableListOf<String>()
        if (state == MergeabilityState.CONFLICTED) {
            blockers.add(
                if (gitReason == "merge_impossible") {
                    "Git merge is impossible for these branches"
                } else {
                    "Git merge conflicts with the target branch"
                }
            )
        }
        if (gitConflictFree == null) {
            blockers.add(
                if (gitStatus == "PENDING") {
                    "Bitbucket Git mergeability check is still pending — not assumed conflict-free"
                } else {
                    "Bitbucket could not evaluate Git mergeability (status=${gitStatus ?: "missing"}) — not assumed conflict-free"
                }
            )
        }
        blockers.addAll(blockingChecks(checks))

        return MergeabilityResult(
            state = state,
            gitConflictFree = gitConflictFree,
            blockers = blockers.distinct(),
            conflictedPaths = conflictPaths,
        )
    }

    private fun blockingChecks(checks: List<BbMergeabilityCheck>): List<String> {
        return checks.filter { c ->
            c.type != "git_mergeability_check" &&
                (c.blocking || (c.required && c.status.uppercase() in setOf("FAILED", "PENDING", "UNKNOWN")))
        }.map { c ->
            val label = when (c.type) {
                "pullrequest_state_check" -> "Pull request state check"
                "current_user_permission_check" -> "Your repository permissions"
                "standard_merge_check" -> "Branch restrictions / merge settings"
                "custom_pre_merge_check", "custom_on_merge_check" -> "Workspace pre-merge hook"
                "merge_queue_check" -> "Merge queue requirement"
                else -> c.type.ifBlank { "Mergeability check" }
            }
            "$label: ${c.status.lowercase()}"
        }
    }

    override suspend fun approve(prKey: PrKey, body: String?): Unit {
        val (ws, slug, id) = prCoords(prKey)
        if (!body.isNullOrBlank()) {
            addGeneralComment(prKey, body.trim())
        }
        callNonRetrying(providerHint = "bitbucket") { api.approve(ws, slug, id) }
    }

    override suspend fun requestChanges(prKey: PrKey, body: String?): Unit {
        val (ws, slug, id) = prCoords(prKey)
        if (!body.isNullOrBlank()) {
            addGeneralComment(prKey, body.trim())
        }
        callNonRetrying(providerHint = "bitbucket") { api.requestChanges(ws, slug, id) }
    }

    override suspend fun merge(
        pr: PullRequestSummary,
        method: MergeStrategy,
        message: String?,
        closeSourceBranch: Boolean,
    ): MergeResultInfo {
        val (ws, slug, id) = Triple(pr.repositoryFullName.substringBefore('/'), pr.repositoryFullName.substringAfter('/'), pr.number)
        val body = buildJsonObject {
            put("merge_strategy", if (method == MergeStrategy.MERGE_COMMIT) "merge_commit" else "squash")
            if (!message.isNullOrBlank()) put("message", message.trim())
            put("close_source_branch", closeSourceBranch)
        }

        val resp = try {
            api.mergePull(ws, slug, id, body)
        } catch (c: CancellationException) {
            throw c
        } catch (e: IOException) {
            throw ProviderException.OfflineException("Connection lost while requesting merge.", e)
        }

        val code = resp.code()
        return when {
            code == 200 -> {
                val text = resp.body()?.string().orEmpty()
                val parsed = runCatching { AppJson.decodeFromString(BbPr.serializer(), text) }.getOrNull()
                if (parsed != null && parsed.state.equals("MERGED", true)) {
                    MergeResultInfo(MergeStatus.MERGED, "Merged on Bitbucket.")
                } else {
                    throw ProviderException.ConflictException(
                        ProviderException.extractJsonMessage(text) ?: "Bitbucket did not confirm MERGED state — refreshing pull request."
                    )
                }
            }
            code == 202 -> {
                val location = resp.headers()["Location"]
                resp.body()?.close()
                if (location != null && isSafeProviderUrl(location, allowedHostSet, allowHttp)) {
                    MergeResultInfo(MergeStatus.ASYNC_PENDING, "Merge queued on Bitbucket — polling task status.", taskUrl = location)
                } else {
                    MergeResultInfo(MergeStatus.ASYNC_PENDING, "Bitbucket accepted the merge asynchronously (202) without a safe task URL; verifying pull request state.", taskUrl = null)
                }
            }
            else -> {
                val errText = try {
                    resp.errorBody()?.string()?.take(4096) ?: resp.body()?.string()?.take(4096)
                } catch (_: Exception) {
                    null
                } finally {
                    resp.errorBody()?.close()
                    resp.body()?.close()
                }
                throw ProviderException.fromHttp(code, errText, resp.headers().toMultimap(), "bitbucket")
            }
        }
    }

    override suspend fun pollMergeTask(pr: PullRequestSummary, taskUrl: String): OperationState<MergeResultInfo> {
        if (!isSafeProviderUrl(taskUrl, allowedHostSet, allowHttp)) {
            return OperationState.PermissionError("Refused to poll task status on an untrusted URL host.")
        }
        return try {
            val resp = api.getTaskStatus(taskUrl)
            val code = resp.code()
            val bodyText = if (code in 200..299) resp.body()?.string() else resp.errorBody()?.string()
            resp.body()?.close()
            resp.errorBody()?.close()
            val state = evaluateMergeTaskResponse(code, bodyText)
            if (state is OperationState.Success) {
                // Double-check provider PR state so a merge is never shown successful before confirmation.
                val freshPr = runCatchingNonCancellation {
                    executeProviderCall(providerHint = "bitbucket", maxAttempts = 1) { api.getPull(pr.repositoryFullName.substringBefore('/'), pr.repositoryFullName.substringAfter('/'), pr.number) }
                }
                if (freshPr != null && freshPr.state.equals("MERGED", true)) state else OperationState.Running
            } else {
                state
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: IOException) {
            OperationState.Running // transient poll failure — caller enforces overall deadline
        } catch (e: ProviderException) {
            e.toOperationState(isMutation = false)
        }
    }

    override suspend fun updateBranch(pr: PullRequestSummary): UpdateBranchResult {
        val url = pr.htmlUrl.ifBlank { "https://bitbucket.org/${pr.repositoryFullName}/pull-requests/${pr.number}" }
        return UpdateBranchResult(
            started = false,
            message = "Bitbucket does not expose a public branch-sync API. Open the pull request in Bitbucket and use \"Sync now\" in the web UI.",
            externalUrl = url,
        )
    }

    private suspend fun <T> runCatchingNonCancellation(block: suspend () -> T): T? = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    private fun BbCommit.toDomainCommit(): CommitInfo {
        val name = author?.displayName?.takeIf { it.isNotBlank() } ?: author?.raw?.substringBefore('<')?.trim() ?: "Unknown"
        return CommitInfo(
            sha = hash,
            message = message.lineSequence().firstOrNull().orEmpty(),
            authorName = name,
            authorAvatarUrl = author?.links?.get("avatar")?.href,
            authoredAt = parseIso8601ToEpochMillis(date),
            htmlUrl = links["html"]?.href,
        )
    }

    companion object {
        internal const val BBQL_NON_DRAFT_Q = "draft = false"
        internal const val REPO_PAGE_SIZE = 50
        internal const val REPO_CACHE_TTL_MS = 60_000L
        internal const val ASSIGNED_BATCH_REPOS = 16
        internal const val ASSIGNED_MAX_BATCHES_PER_CALL = 4

        fun extractTaskId(taskUrl: String): String? =
            taskUrl.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() && it != "/" }

        /**
         * Pure mapping of Bitbucket GET .../merge/task-status/{task_id} responses.
         * OperationState.Running means pending (caller keeps polling within a bounded deadline).
         */
        fun evaluateMergeTaskResponse(code: Int, bodyText: String?): OperationState<MergeResultInfo> {
            return when (code) {
                202 -> OperationState.Running
                200 -> {
                    val obj = runCatching {
                        if (bodyText.isNullOrBlank()) null else AppJson.parseToJsonElement(bodyText) as? JsonObject
                    }.getOrNull()
                    val prState = obj?.strAt("state")?.uppercase()
                    val status = obj?.strAt("status")?.uppercase()
                    when {
                        prState == "MERGED" -> OperationState.Success(MergeResultInfo(MergeStatus.MERGED, "Merged on Bitbucket."))
                        status in setOf("SUCCESSFUL", "SUCCESS", "DONE") -> OperationState.Success(MergeResultInfo(MergeStatus.MERGED, "Merge task reported successful."))
                        prState in setOf("PENDING", "RUNNING", "IN_PROGRESS", "QUEUED") -> OperationState.Running
                        status in setOf("PENDING", "RUNNING", "IN_PROGRESS", "QUEUED", "STARTED") -> OperationState.Running
                        status in setOf("FAILED", "ERROR", "CANCELLED") -> {
                            val msg = obj?.objAt("error")?.strAt("message") ?: obj?.strAt("message") ?: "Bitbucket merge task failed."
                            OperationState.RetryableError("Bitbucket merge task failed: ${Redactor.redact(msg).take(240)}")
                        }
                        obj?.containsKey("task_id") == true || obj?.containsKey("task") == true -> OperationState.Running
                        obj != null && prState == "OPEN" -> OperationState.UnknownRefreshRequired("Pull request is still open while checking merge task — refreshing state.")
                        bodyText.isNullOrBlank() -> OperationState.Running
                        else -> OperationState.Running
                    }
                }
                409 -> OperationState.StaleHead("Unable to merge because one of the refs involved changed while attempting to merge. Refresh and try again.")
                403 -> OperationState.PermissionError("You do not have permission to poll this merge task (only repo users with permission / the task initiator can poll).")
                400 -> {
                    val detail = ProviderException.extractJsonMessage(bodyText) ?: "Bitbucket merge task could not complete."
                    OperationState.RetryableError("Bitbucket merge did not complete: $detail")
                }
                in 500..599 -> OperationState.Running // transient server hiccup while polling
                else -> OperationState.UnknownRefreshRequired("Unexpected merge task status HTTP $code — refresh pull request state.")
            }
        }
    }
}
