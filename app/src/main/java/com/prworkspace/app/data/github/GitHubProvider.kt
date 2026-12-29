package com.prworkspace.app.data.github

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.Redactor
import com.prworkspace.app.core.model.AccountInfo
import com.prworkspace.app.core.model.BranchInfo
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.CheckState
import com.prworkspace.app.core.model.CheckSummary
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CommitInfo
import com.prworkspace.app.core.model.CompareResult
import com.prworkspace.app.core.model.CreatedDraft
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStatus
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityResult
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewEventState
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.data.remote.AppJson
import com.prworkspace.app.data.remote.DiffDiskCache
import com.prworkspace.app.data.remote.arrAt
import com.prworkspace.app.data.remote.asArr
import com.prworkspace.app.data.remote.asObj
import com.prworkspace.app.data.remote.bool
import com.prworkspace.app.data.remote.callNonRetrying
import com.prworkspace.app.data.remote.executeProviderCall
import com.prworkspace.app.data.remote.int
import com.prworkspace.app.data.remote.long
import com.prworkspace.app.data.remote.objAt
import com.prworkspace.app.data.remote.parseIso8601ToEpochMillis
import com.prworkspace.app.data.remote.str
import com.prworkspace.app.data.remote.strAt
import com.prworkspace.app.data.remote.strOrNull
import com.prworkspace.app.data.remote.streamProviderBody
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.DiffEngine
import com.prworkspace.app.domain.pr.FileListPage
import com.prworkspace.app.domain.pr.GitHostingProvider
import com.prworkspace.app.domain.pr.PageResult
import com.prworkspace.app.domain.pr.ReviewStateCalculator
import com.prworkspace.app.domain.pr.SessionDiffBudget
import com.prworkspace.app.domain.pr.UpdateBranchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.net.URLEncoder

private fun urlEncodeRef(s: String): String = URLEncoder.encode(s, Charsets.UTF_8.name()).replace("+", "%20")

class GitHubProvider(
    private val workspace: Workspace,
    private val api: GitHubApi,
    private val okHttpClient: OkHttpClient,
    private val clock: Clock,
    private val baseUrl: String = "https://api.github.com/",
    allowedHosts: Set<String> = setOf("api.github.com"),
    allowHttpForTests: Boolean = false,
    private val diffCache: DiffDiskCache? = null,
    private val useGraphQl: Boolean = true,
) : GitHostingProvider {
    override val providerType: ProviderType = ProviderType.GITHUB
    override val workspaceId: String = workspace.id
    private val accountId: String get() = workspace.accountId

    private val repoCacheLock = Any()
    private val repoCache = mutableMapOf<String, Pair<Long, GhRepo>>()

    override suspend fun validateWorkspace(): AccountInfo {
        val user = executeProviderCall(providerHint = "github") { api.currentUser() }
        // Minimal repository permission probe per handoff.
        executeProviderCall(providerHint = "github") { api.listUserRepos(perPage = 1, page = 1) }
        return AccountInfo(
            id = user.id.toString(),
            username = user.login,
            displayName = user.name?.takeIf { it.isNotBlank() } ?: user.login,
            avatarUrl = user.avatarUrl,
        )
    }

    private fun splitRepo(fullName: String): Pair<String, String> {
        val idx = fullName.indexOf('/')
        require(idx > 0 && idx < fullName.lastIndex) { "Invalid repository full name" }
        return fullName.substring(0, idx) to fullName.substring(idx + 1)
    }

    private suspend fun getRepoCached(fullName: String): GhRepo {
        val now = clock.nowMillis()
        synchronized(repoCacheLock) {
            repoCache[fullName]?.let { (ts, repo) ->
                if (now - ts < 60_000L) return repo
            }
        }
        val (owner, repo) = splitRepo(fullName)
        val fresh = executeProviderCall(providerHint = "github") { api.getRepo(owner, repo) }
        synchronized(repoCacheLock) { repoCache[fullName] = now to fresh }
        return fresh
    }

    override suspend fun listRepositories(page: Int, perPage: Int): PageResult<Repository> {
        val items = executeProviderCall(providerHint = "github") {
            api.listUserRepos(perPage = perPage.coerceIn(1, 100), page = page.coerceAtLeast(1))
        }.map { dto ->
            Repository(
                id = dto.fullName,
                fullName = dto.fullName,
                name = dto.name,
                owner = dto.owner?.login ?: dto.fullName.substringBefore('/'),
                isPrivate = dto.isPrivate,
                defaultBranch = dto.defaultBranch,
                htmlUrl = dto.htmlUrl,
                canMerge = !dto.archived && dto.allowMergeCommit != false && dto.permissions?.push != false,
                canSquash = !dto.archived && dto.allowSquashMerge != false && dto.permissions?.push != false,
                isArchived = dto.archived,
            )
        }
        return PageResult(
            items = items,
            hasNext = items.size >= perPage.coerceIn(1, 100),
            nextCursor = (page + 1).toString(),
        )
    }

    override suspend fun listAssignedPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        if (useGraphQl) {
            try {
                val parts = cursor?.split('~')
                val rrCursor = parts?.getOrNull(0) ?: ""
                val asCursor = parts?.getOrNull(1) ?: ""
                val rrPage = if (rrCursor != "DONE") {
                    searchGraphQlPrs("is:pr is:open review-requested:@me", rrCursor.ifBlank { null }, (pageSize / 2).coerceIn(15, 50))
                } else null
                val asPage = if (asCursor != "DONE") {
                    searchGraphQlPrs("is:pr is:open assignee:@me", asCursor.ifBlank { null }, (pageSize / 2).coerceIn(15, 50))
                } else null

                val merged = LinkedHashMap<String, PullRequestSummary>()
                for (pr in (rrPage?.items.orEmpty() + asPage?.items.orEmpty())) {
                    merged["${pr.repositoryId}:${pr.id}"] = pr
                }
                val nextRr = when {
                    rrPage == null -> rrCursor.ifBlank { "DONE" }.let { if (it == "DONE") "DONE" else it }
                    rrPage.hasNext && rrPage.nextCursor != null -> rrPage.nextCursor
                    else -> "DONE"
                }
                val nextAs = when {
                    asPage == null -> asCursor.ifBlank { "DONE" }.let { if (it == "DONE") "DONE" else it }
                    asPage.hasNext && asPage.nextCursor != null -> asPage.nextCursor
                    else -> "DONE"
                }
                return PageResult(
                    items = merged.values.toList(),
                    hasNext = nextRr != "DONE" || nextAs != "DONE",
                    nextCursor = "$nextRr~$nextAs",
                )
            } catch (c: CancellationException) {
                throw c
            } catch (e: ProviderException) {
                if (!shouldFallbackFromGraphQl(e)) throw e
            }
        }
        return listAssignedViaRest(cursor, pageSize)
    }

    override suspend fun listAuthoredPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        if (useGraphQl) {
            try {
                val after = cursor?.takeIf { it.isNotBlank() && it != "DONE" }
                if (cursor == "DONE") return PageResult(emptyList(), hasNext = false, nextCursor = "DONE")
                return searchGraphQlPrs("is:pr is:open author:@me", after, pageSize.coerceIn(1, 50))
            } catch (c: CancellationException) {
                throw c
            } catch (e: ProviderException) {
                if (!shouldFallbackFromGraphQl(e)) throw e
            }
        }
        return listAuthoredViaRest(cursor, pageSize)
    }

    private data class AllOpenCursor(
        val b: Int,
        val after: String?,
        val sp: Int,
        val rp: Int,
    )

    private fun parseAllOpenCursor(raw: String?): AllOpenCursor {
        val fallback = AllOpenCursor(0, null, 1, 1)
        if (raw.isNullOrBlank() || raw == "DONE") return fallback
        return runCatching {
            val obj = AppJson.parseToJsonElement(raw).asObj() ?: return fallback
            if ("b" !in obj && "rp" !in obj) return fallback
            AllOpenCursor(
                b = obj["b"]?.int(0) ?: 0,
                after = obj["after"]?.strOrNull()?.takeIf { it.isNotBlank() },
                sp = obj["sp"]?.int(1) ?: 1,
                rp = obj["rp"]?.int(1) ?: 1,
            )
        }.getOrDefault(fallback)
    }

    private fun encodeAllOpenCursor(c: AllOpenCursor): String = buildJsonObject {
        put("b", c.b)
        if (c.after != null) put("after", c.after)
        put("sp", c.sp)
        put("rp", c.rp)
    }.toString()

    private data class TimedRepos(val at: Long, val repos: List<GhRepo>)

    private val allOpenRepoPagesCache = java.util.concurrent.ConcurrentHashMap<Int, TimedRepos>()

    private suspend fun getCachedUserReposPage(page: Int): List<GhRepo> {
        val now = System.currentTimeMillis()
        allOpenRepoPagesCache[page]?.let { cached ->
            if (now - cached.at < 60_000L) return cached.repos
        }
        val repos = executeProviderCall(providerHint = "github") {
            api.listUserRepos(perPage = 100, page = page)
        }
        allOpenRepoPagesCache[page] = TimedRepos(now, repos)
        return repos
    }

    @Volatile
    private var allOpenSearchQueriesCache: List<String>? = null

    /**
     * Candidate owners for Search-based open PR discovery. Uses `user:` OR qualifiers which GitHub Search
     * applies across repositories owned by those users/orgs **that the token can actually see** (repos not
     * visible to a fine-grained PAT are silently skipped by Search rather than returning 403/404 on /pulls).
     */
    private suspend fun buildAllOpenSearchQueries(): List<String> {
        allOpenSearchQueriesCache?.let { return it }
        val owners = LinkedHashSet<String>()
        fun addOwner(raw: String?) {
            val o = raw?.trim().orEmpty()
            if (o.matches(Regex("^[A-Za-z0-9-]{1,39}$")) && !o.startsWith("-")) {
                if (owners.none { it.equals(o, ignoreCase = true) }) owners.add(o)
            }
        }

        try {
            addOwner(executeProviderCall(providerHint = "github") { api.currentUser() }.login)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
        }

        try {
            executeProviderCall(providerHint = "github") { api.listUserOrgs(perPage = 100, page = 1) }.forEach { addOwner(it.login) }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // /user/orgs needs Members org permission on some fine-grained PATs — optional source.
        }

        for (p in 1..3) {
            try {
                val repos = getCachedUserReposPage(p)
                repos.forEach { r -> addOwner(r.owner?.login?.takeIf { it.isNotBlank() } ?: r.fullName.substringBefore('/')) }
                if (repos.size < 100) break
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                break
            }
        }

        addOwner(workspace.providerOwnerOrWorkspace)

        val prefix = "is:pr is:open"
        val batches = mutableListOf<String>()
        var current = StringBuilder(prefix)
        for (o in owners) {
            val token = " user:$o"
            if (current.length + token.length > 1200 && current.length > prefix.length) {
                batches.add(current.toString())
                current = StringBuilder(prefix)
            }
            current.append(token)
        }
        if (current.length > prefix.length) batches.add(current.toString())
        allOpenSearchQueriesCache = batches
        return batches
    }

    private suspend fun searchAllOpenViaRest(q: String, page: Int): PageResult<PullRequestSummary> {
        val res = executeProviderCall(providerHint = "github") {
            api.searchIssues(q, perPage = 50, page = page)
        }
        val items = res.items.mapNotNull { item ->
            val full = item.repositoryUrl?.substringAfter("/repos/")?.takeIf { it.contains('/') }
                ?: item.htmlUrl.removePrefix("https://github.com/").substringBefore("/pull/").takeIf { it.contains('/') }
                ?: return@mapNotNull null
            val st = if (item.state.equals("open", true)) PrState.OPEN else PrState.CLOSED
            PullRequestSummary(
                id = item.number.toString(),
                repositoryId = full,
                repositoryFullName = full,
                number = item.number,
                title = item.title,
                authorId = item.user?.id?.toString() ?: "",
                authorLogin = item.user?.login.orEmpty(),
                authorAvatarUrl = item.user?.avatarUrl,
                sourceBranch = "",
                targetBranch = "",
                state = st,
                isDraft = item.draft,
                createdAt = parseIso8601ToEpochMillis(item.createdAt),
                updatedAt = parseIso8601ToEpochMillis(item.updatedAt),
                htmlUrl = item.htmlUrl,
                assigneeIds = item.assignees.map { it.id.toString() },
                reviewStatesLoaded = false,
            )
        }
        val hasNext = page * 50 < minOf(res.totalCount, 1000) && res.items.size >= 50
        return PageResult(items, hasNext = hasNext, nextCursor = if (hasNext) (page + 1).toString() else null)
    }

    /**
     * Open PRs across all repositories visible to this token.
     * Combines TWO complementary tracks per cursor step so fine-grained PATs / org-scoped tokens are covered:
     *  1. GitHub Search (`is:pr is:open user:<owner1> user:<owner2> ...` OR qualifiers) — same Search API that
     *     powers working authored/assigned discovery, scoped server-side by GitHub to token-visible repos.
     *  2. REST `/user/repos` repositories with full `/pulls?state=open` pagination (per_page=100, up to 1000 PRs/repo)
     *     for immediate non-index-lagged results on repos where `/pulls` is permitted.
     * Tracks advance independently and both positions are saved in the JSON `nextCursor`. Partial per-repo failures
     * never wipe out Search results; hard failures surface when no results could be obtained from either track.
     */
    override suspend fun listAllOpenPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        if (cursor == "DONE") return PageResult(emptyList(), hasNext = false, nextCursor = null)
        val state = parseAllOpenCursor(cursor)
        val searchQueries = buildAllOpenSearchQueries()

        val searchItems = mutableListOf<PullRequestSummary>()
        var searchFailure: String? = null
        var nextB = state.b
        var nextAfter = state.after
        var nextSp = state.sp
        var nextRp = state.rp

        if (nextB in searchQueries.indices) {
            val q = searchQueries[nextB]
            try {
                var usedGraphQl = false
                val pageResult: PageResult<PullRequestSummary> = if (useGraphQl) {
                    try {
                        val p = searchGraphQlPrs(q, nextAfter, 50).let { it.copy(items = it.items.map { pr -> pr.copy(reviewStatesLoaded = false) }) }
                        usedGraphQl = true
                        p
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: ProviderException) {
                        if (!shouldFallbackFromGraphQl(e)) throw e
                        searchAllOpenViaRest(q, nextSp)
                    } catch (_: Exception) {
                        searchAllOpenViaRest(q, nextSp)
                    }
                } else {
                    searchAllOpenViaRest(q, nextSp)
                }
                for (pr in pageResult.items) {
                    if (pr.state == PrState.OPEN) searchItems.add(pr.copy(reviewStatesLoaded = false))
                }
                if (pageResult.hasNext) {
                    if (usedGraphQl) {
                        nextAfter = pageResult.nextCursor?.takeIf { it != "DONE" }
                    } else {
                        nextSp += 1
                    }
                } else {
                    nextB += 1
                    nextAfter = null
                    nextSp = 1
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                searchFailure = e.message ?: e.javaClass.simpleName
                nextB += 1
                nextAfter = null
                nextSp = 1
            }
        }

        val repoItems = java.util.concurrent.ConcurrentHashMap<String, PullRequestSummary>()
        var repoFailure: Throwable? = null
        var repoAllPullsFailed = false

        if (nextRp > 0) {
            try {
                val repos = getCachedUserReposPage(nextRp)
                val activeRepos = repos.filter { !it.archived }
                val failedRepos = java.util.concurrent.atomic.AtomicInteger(0)
                val firstRepoErr = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)

                coroutineScope {
                    val sem = Semaphore(6)
                    activeRepos.map { repoDto ->
                        async {
                            sem.withPermit {
                                val fullName = repoDto.fullName
                                val ownerLogin = repoDto.owner?.login?.ifBlank { null } ?: fullName.substringBefore('/')
                                try {
                                    var prPage = 1
                                    while (prPage <= 10) {
                                        val prDtos = executeProviderCall(providerHint = "github", maxAttempts = 2) {
                                            api.listRepoPulls(ownerLogin, repoDto.name, state = "open", perPage = 100, page = prPage)
                                        }
                                        for (dto in prDtos) {
                                            val pr = mapGhPull(dto, fullName, emptyList(), null, reviewStatesLoaded = false)
                                            if (pr.state == PrState.OPEN) {
                                                repoItems["${pr.repositoryId}:${pr.id}"] = pr.copy(reviewStatesLoaded = false)
                                            }
                                        }
                                        if (prDtos.size < 100) break
                                        prPage++
                                    }
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (e: Throwable) {
                                    failedRepos.incrementAndGet()
                                    firstRepoErr.compareAndSet(null, e)
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (activeRepos.isNotEmpty() && failedRepos.get() == activeRepos.size) {
                    repoAllPullsFailed = true
                    repoFailure = firstRepoErr.get()
                }
                nextRp = if (repos.size >= 100) nextRp + 1 else -1
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                repoFailure = e
            }
        }

        val combined = LinkedHashMap<String, PullRequestSummary>()
        for (pr in repoItems.values) combined["${pr.repositoryId}:${pr.id}"] = pr
        for (pr in searchItems) {
            val key = "${pr.repositoryId}:${pr.id}"
            combined[key] = if (combined.containsKey(key)) {
                com.prworkspace.app.domain.pr.PrSummaryMerger.mergeWithCache(pr, combined[key])
            } else pr
        }
        val items = combined.values.sortedWith(compareByDescending<PullRequestSummary> { it.updatedAt }.thenByDescending { it.number })

        val searchDone = nextB >= searchQueries.size
        val repoDone = nextRp < 0
        val hasNext = !(searchDone && repoDone)

        if (items.isEmpty()) {
            val repoErrMsg = repoFailure?.let { it.message ?: it.javaClass.simpleName }
            if (searchFailure != null && repoErrMsg != null) {
                throw IllegalStateException("All open PRs discovery failed. Search: $searchFailure. Repos: $repoErrMsg")
            }
            if (searchFailure == null && repoFailure != null && state.rp > 0 && nextRp == state.rp) {
                throw IllegalStateException("Could not list token repositories to load All open PRs: $repoErrMsg")
            }
            if (searchFailure != null && repoAllPullsFailed) {
                throw IllegalStateException("All open PRs discovery failed. Search: $searchFailure. Repos: $repoErrMsg")
            }
        }

        return PageResult(
            items = items,
            hasNext = hasNext,
            nextCursor = if (hasNext) encodeAllOpenCursor(AllOpenCursor(nextB, nextAfter, nextSp, nextRp)) else "DONE",
        )
    }

    override suspend fun countAllOpenPullRequests(): Int? = coroutineScope {
        val queries = buildAllOpenSearchQueries()
        if (queries.isEmpty()) return@coroutineScope 0
        val counts = queries.map { q ->
            async {
                try {
                    if (useGraphQl) {
                        val envelope = graphqlCall(OPEN_PR_COUNT_QUERY, mapOf("q" to q), isMutation = false)
                        envelope.objAt("data")?.objAt("search")?.get("issueCount")?.int(0)
                            ?: restAllOpenCount(q)
                    } else {
                        restAllOpenCount(q)
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    try {
                        restAllOpenCount(q)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll()
        if (counts.all { it == null }) null else counts.filterNotNull().sum()
    }

    private suspend fun restAllOpenCount(q: String): Int? {
        val res = executeProviderCall(providerHint = "github") {
            api.searchIssues(q, perPage = 1, page = 1)
        }
        return res.totalCount
    }

    private fun shouldFallbackFromGraphQl(e: ProviderException): Boolean = when (e) {
        is ProviderException.UnauthorizedException, is ProviderException.ForbiddenException,
        is ProviderException.RateLimitException, is ProviderException.NotFoundException -> false
        else -> true
    }

    private suspend fun listAssignedViaRest(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        val page = cursor?.toIntOrNull() ?: 1
        val half = (pageSize / 2).coerceIn(15, 50)
        return coroutineScope {
            val rr = async {
                executeProviderCall(providerHint = "github") {
                    api.searchIssues("is:pr is:open review-requested:@me", perPage = half, page = page)
                }
            }
            val asg = async {
                executeProviderCall(providerHint = "github") {
                    api.searchIssues("is:pr is:open assignee:@me", perPage = half, page = page)
                }
            }
            val rrRes = rr.await()
            val asRes = asg.await()
            val items = (rrRes.items + asRes.items).distinctBy { "${it.repositoryUrl}:${it.number}" }
            val prs = hydrateSearchItems(items, withReviews = false)
            val moreRr = page * half < minOf(rrRes.totalCount, 1000) && rrRes.items.size >= half
            val moreAs = page * half < minOf(asRes.totalCount, 1000) && asRes.items.size >= half
            PageResult(prs, hasNext = moreRr || moreAs, nextCursor = (page + 1).toString())
        }
    }

    private suspend fun listAuthoredViaRest(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
        val page = cursor?.toIntOrNull() ?: 1
        val size = pageSize.coerceIn(10, 100)
        val res = executeProviderCall(providerHint = "github") {
            api.searchIssues("is:pr is:open author:@me", perPage = size, page = page)
        }
        val prs = hydrateSearchItems(res.items, withReviews = false)
        val hasNext = page * size < minOf(res.totalCount, 1000) && res.items.size >= size
        return PageResult(prs, hasNext = hasNext, nextCursor = (page + 1).toString())
    }

    private suspend fun hydrateSearchItems(items: List<GhSearchItem>, withReviews: Boolean): List<PullRequestSummary> =
        coroutineScope {
            val semaphore = Semaphore(6)
            items.map { item ->
                async {
                    semaphore.withPermit {
                        val full = item.repositoryUrl?.substringAfter("/repos/")
                            ?: item.htmlUrl.removePrefix("https://github.com/").substringBefore("/pull/")
                        if (full.isBlank() || !full.contains('/')) return@withPermit null
                        try {
                            val loaded = getPullRequest(PrKey(full, item.number))
                            if (withReviews) loaded else loaded.copy(reviewStatesLoaded = false)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.mapNotNull { it.await() }
        }

    private suspend fun searchGraphQlPrs(queryText: String, after: String?, first: Int): PageResult<PullRequestSummary> {
        val vars = mutableMapOf<String, Any?>("q" to queryText, "first" to first)
        if (after != null) vars["after"] = after
        val envelope = graphqlCall(PR_SEARCH_QUERY, vars, isMutation = false)
        val data = envelope.objAt("data")
        val search = data?.objAt("search")
            ?: throw ProviderException.ValidationException("GraphQL search returned no data payload.")
        val nodes = search.arrAt("nodes").orEmpty()
        val prs = nodes.mapNotNull { element ->
            val node = element.asObj() ?: return@mapNotNull null
            val number = node["number"]?.long(0L) ?: 0L
            val repoFull = node.objAt("repository")?.strAt("nameWithOwner").orEmpty()
            if (number <= 0L || repoFull.isBlank()) return@mapNotNull null
            mapGraphQlPrNode(node, repoFull, number)
        }
        val pageInfo = search.objAt("pageInfo")
        val hasNext = pageInfo?.get("hasNextPage")?.bool(false) == true
        val endCursor = pageInfo?.strAt("endCursor")
        return PageResult(
            items = prs,
            hasNext = hasNext && endCursor != null,
            nextCursor = if (hasNext && endCursor != null) endCursor else "DONE",
            totalCount = search["issueCount"]?.int(0),
        )
    }

    private fun mapGraphQlPrNode(node: JsonObject, repoFull: String, number: Long): PullRequestSummary {
        val author = node.objAt("author")
        val authorDbId = author?.get("databaseId")?.long(0L) ?: 0L
        val authorLogin = author?.strAt("login").orEmpty()
        val mappedAuthorId = if (authorDbId > 0L) authorDbId.toString() else "login:$authorLogin"

        val reviewerIds = node.objAt("reviewRequests")?.arrAt("nodes").orEmpty().mapNotNull { rn ->
            val reviewer = rn.asObj()?.objAt("requestedReviewer") ?: return@mapNotNull null
            val id = reviewer["databaseId"]?.long(0L) ?: 0L
            if (id > 0L) id.toString() else null
        }.distinct()

        val assigneeIds = node.objAt("assignees")?.arrAt("nodes").orEmpty().mapNotNull { a ->
            val id = a.asObj()?.get("databaseId")?.long(0L) ?: 0L
            if (id > 0L) id.toString() else null
        }.distinct()

        val reviewEvents = node.objAt("reviews")?.arrAt("nodes").orEmpty().mapNotNull { r ->
            val ro = r.asObj() ?: return@mapNotNull null
            val ra = ro.objAt("author")
            val rid = (ra?.get("databaseId")?.long(0L) ?: 0L).let { if (it > 0L) it.toString() else "login:${ra?.strAt("login").orEmpty()}" }
            val st = ro.strAt("state").orEmpty().uppercase()
            val state = when (st) {
                "APPROVED" -> ReviewEventState.APPROVED
                "CHANGES_REQUESTED" -> ReviewEventState.CHANGES_REQUESTED
                "DISMISSED" -> ReviewEventState.DISMISSED
                else -> return@mapNotNull null
            }
            ReviewEvent(
                id = ro.strAt("id") ?: "",
                reviewerId = rid,
                reviewerLogin = ra?.strAt("login").orEmpty(),
                state = state,
                submittedAt = parseIso8601ToEpochMillis(ro.strAt("submittedAt")),
                body = ro.strAt("body"),
            )
        }

        val requestedChanges = ReviewStateCalculator.currentRequestedChangeReviewerIds(reviewEvents)
        val ghState = node.strAt("state").orEmpty().uppercase()
        val state = when (ghState) {
            "MERGED" -> PrState.MERGED
            "CLOSED" -> PrState.CLOSED
            else -> PrState.OPEN
        }
        val gqlMergeable = node.strAt("mergeable").orEmpty().uppercase()
        val mergeability = when (gqlMergeable) {
            "MERGEABLE" -> MergeabilityState.READY
            "CONFLICTING" -> MergeabilityState.CONFLICTED
            "UNKNOWN" -> MergeabilityState.CHECKING
            else -> MergeabilityState.UNKNOWN
        }

        return PullRequestSummary(
            id = number.toString(),
            repositoryId = repoFull,
            repositoryFullName = repoFull,
            number = number,
            title = node.strAt("title").orEmpty(),
            description = node.strAt("body"),
            authorId = mappedAuthorId,
            authorLogin = authorLogin,
            authorAvatarUrl = author?.strAt("avatarUrl"),
            sourceBranch = node.strAt("headRefName").orEmpty(),
            targetBranch = node.strAt("baseRefName").orEmpty(),
            sourceSha = node.strAt("headRefOid"),
            targetSha = node.strAt("baseRefOid"),
            state = state,
            isDraft = node.get("isDraft")?.bool(false) ?: false,
            createdAt = parseIso8601ToEpochMillis(node.strAt("createdAt")),
            updatedAt = parseIso8601ToEpochMillis(node.strAt("updatedAt")),
            htmlUrl = node.strAt("url").orEmpty(),
            reviewerIds = reviewerIds,
            assigneeIds = assigneeIds,
            requestedChangeReviewerIds = requestedChanges,
            mergeability = mergeability,
            mergeableRaw = when (gqlMergeable) {
                "MERGEABLE" -> true
                "CONFLICTING" -> false
                else -> null
            },
            reviewSummary = ReviewStateCalculator.summaryForAccount(reviewEvents, accountId, reviewerIds),
        )
    }

    private suspend fun graphqlCall(query: String, variables: Map<String, Any?>, isMutation: Boolean): JsonObject {
        val envelope = if (isMutation) {
            callNonRetrying(providerHint = "github") {
                api.graphql(buildJsonObject { put("query", query); put("variables", variablesToJson(variables)) })
            }
        } else {
            executeProviderCall(providerHint = "github", maxAttempts = 2) {
                api.graphql(buildJsonObject { put("query", query); put("variables", variablesToJson(variables)) })
            }
        }
        val errors = envelope.arrAt("errors")
        val data = envelope.objAt("data")
        if (!errors.isNullOrEmpty() && (data == null || data.isEmpty())) {
            val firstErr = errors.firstOrNull()?.asObj()
            val msg = firstErr?.strAt("message").orEmpty().ifBlank { "GraphQL error" }
            val type = firstErr?.strAt("type").orEmpty().uppercase()
            val lower = msg.lowercase()
            when {
                type == "UNAUTHORIZED" || lower.contains("bad credentials") ->
                    throw ProviderException.UnauthorizedException("GitHub token rejected: $msg")
                type == "FORBIDDEN" || type == "INSUFFICIENT_SCOPES" || lower.contains("permission") || lower.contains("scope") ->
                    throw ProviderException.ForbiddenException("GitHub GraphQL permission error: $msg")
                else -> throw ProviderException.ValidationException("GitHub GraphQL error: ${Redactor.redact(msg).take(220)}")
            }
        }
        return envelope
    }

    override suspend fun enrichReviewStates(prs: List<PullRequestSummary>): List<PullRequestSummary> = coroutineScope {
        val semaphore = Semaphore(4)
        prs.map { pr ->
            async {
                semaphore.withPermit {
                    try {
                        val reviews = getReviews(pr.prKey())
                        pr.copy(
                            requestedChangeReviewerIds = ReviewStateCalculator.currentRequestedChangeReviewerIds(reviews),
                            reviewSummary = ReviewStateCalculator.summaryForAccount(reviews, accountId, pr.reviewerIds),
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        pr
                    }
                }
            }
        }.awaitAll()
    }

    private fun PullRequestSummary.prKey(): PrKey = PrKey(repositoryFullName, number)

    override suspend fun getPullRequest(prKey: PrKey): PullRequestSummary {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val dto = executeProviderCall(providerHint = "github") { api.getPull(owner, repo, prKey.number) }
        var reviewsLoaded = false
        val reviews = try {
            val r = getReviews(prKey)
            reviewsLoaded = true
            r
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
        val checks = fetchCheckSummary(owner, repo, dto.head?.sha)
        return mapGhPull(dto, prKey.repositoryFullName, reviews, checks, reviewStatesLoaded = reviewsLoaded)
    }

    private suspend fun fetchCheckSummary(owner: String, repo: String, headSha: String?): CheckSummary? {
        if (headSha.isNullOrBlank()) return null
        return try {
            val st = executeProviderCall(providerHint = "github", maxAttempts = 1) {
                api.combinedStatus(owner, repo, headSha)
            }
            val counts = st.statuses.groupingBy { it.state.lowercase() }.eachCount()
            val success = counts["success"] ?: 0
            val failure = (counts["failure"] ?: 0) + (counts["error"] ?: 0)
            val pending = counts["pending"] ?: 0
            val state = when (st.state.lowercase()) {
                "success" -> CheckState.SUCCESS
                "failure", "error" -> CheckState.FAILURE
                "pending" -> CheckState.PENDING
                else -> if (st.totalCount == 0) CheckState.UNKNOWN else CheckState.PENDING
            }
            CheckSummary(state = state, successCount = success, failureCount = failure, pendingCount = pending, totalCount = st.totalCount)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
    }

    private fun mapGhPull(
        dto: GhPull,
        fallbackRepoFullName: String,
        reviews: List<ReviewEvent>,
        checks: CheckSummary?,
        reviewStatesLoaded: Boolean = true,
    ): PullRequestSummary {
        val repoFull = dto.base?.repo?.fullName ?: fallbackRepoFullName
        val state = when {
            dto.merged == true || dto.state.equals("merged", true) -> PrState.MERGED
            dto.state.equals("closed", true) -> PrState.CLOSED
            else -> PrState.OPEN
        }
        val mergeable = dto.mergeable
        val mergeState = dto.mergeableState?.lowercase()
        val mergeability = when {
            mergeable == false || mergeState == "dirty" -> MergeabilityState.CONFLICTED
            mergeable == null || mergeState == "unknown" -> MergeabilityState.CHECKING
            mergeState == "blocked" -> MergeabilityState.BLOCKED
            mergeable == true -> MergeabilityState.READY
            else -> MergeabilityState.UNKNOWN
        }
        val reviewerIds = dto.requestedReviewers.map { it.id.toString() }
        val assigneeIds = dto.assignees.map { it.id.toString() }
        val requestedChanges = ReviewStateCalculator.currentRequestedChangeReviewerIds(reviews)

        return PullRequestSummary(
            id = dto.number.toString(),
            repositoryId = repoFull,
            repositoryFullName = repoFull,
            number = dto.number,
            title = dto.title,
            description = dto.body,
            authorId = dto.user?.id?.toString() ?: "",
            authorLogin = dto.user?.login.orEmpty(),
            authorAvatarUrl = dto.user?.avatarUrl,
            sourceBranch = dto.head?.ref.orEmpty(),
            targetBranch = dto.base?.ref.orEmpty(),
            sourceSha = dto.head?.sha,
            targetSha = dto.base?.sha,
            state = state,
            isDraft = dto.draft,
            createdAt = parseIso8601ToEpochMillis(dto.createdAt),
            updatedAt = parseIso8601ToEpochMillis(dto.updatedAt),
            htmlUrl = dto.htmlUrl,
            reviewerIds = reviewerIds,
            assigneeIds = assigneeIds,
            requestedChangeReviewerIds = requestedChanges,
            mergeability = mergeability,
            mergeableRaw = mergeable,
            mergeableStateRaw = dto.mergeableState,
            reviewSummary = ReviewStateCalculator.summaryForAccount(reviews, accountId, reviewerIds),
            checkSummary = checks,
            additions = dto.additions,
            deletions = dto.deletions,
            changedFilesCount = dto.changedFiles,
            reviewStatesLoaded = reviewStatesLoaded,
        )
    }

    override suspend fun getCapabilities(pr: PullRequestSummary): ProviderCapabilities {
        val repo = runCatchingNonCancellation { getRepoCached(pr.repositoryFullName) }
        val pushAllowed = repo?.permissions?.push != false
        val canMergeStrategy = (repo?.allowMergeCommit ?: true) && pushAllowed && !pr.isArchivedLike
        val canSquashStrategy = (repo?.allowSquashMerge ?: true) && pushAllowed && !pr.isArchivedLike
        val reviewAllowed = pr.isOpen && !pr.isDraft
        val mergeBlocked = when {
            !pr.isOpen -> "Pull request is not open"
            pr.isDraft -> "Publish the draft pull request before merging"
            pr.mergeability == MergeabilityState.CONFLICTED -> "Resolve merge conflicts before merging"
            repo?.archived == true -> "Repository is archived"
            else -> null
        }
        return ProviderCapabilities(
            canMerge = canMergeStrategy,
            canSquash = canSquashStrategy,
            canUpdateBranchInApp = true,
            canRequestChanges = reviewAllowed && pr.authorId != accountId,
            supportsInlineComments = true,
            supportsFullChecks = false,
            mergeBlockedReason = mergeBlocked,
            canApprove = reviewAllowed && pr.authorId != accountId,
        )
    }

    private val PullRequestSummary.isArchivedLike: Boolean get() = false

    override suspend fun getComments(prKey: PrKey): List<Comment> {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val out = mutableListOf<Comment>()
        for (page in 1..10) {
            val list = executeProviderCall(providerHint = "github") {
                api.listIssueComments(owner, repo, prKey.number, perPage = 100, page = page)
            }
            out.addAll(list.map { it.toDomain() })
            if (list.size < 100) break
        }
        return out.sortedBy { it.createdAt }
    }

    override suspend fun getInlineComments(prKey: PrKey): List<Comment> {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val out = mutableListOf<Comment>()
        for (page in 1..10) {
            val list = executeProviderCall(providerHint = "github") {
                api.listReviewComments(owner, repo, prKey.number, perPage = 100, page = page)
            }
            out.addAll(list.map { it.toDomain() })
            if (list.size < 100) break
        }
        return out.sortedBy { it.createdAt }
    }

    override suspend fun getReviews(prKey: PrKey): List<ReviewEvent> {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val out = LinkedHashMap<Long, GhReview>()
        for (page in 1..10) {
            val list = executeProviderCall(providerHint = "github") {
                api.listReviews(owner, repo, prKey.number, perPage = 100, page = page)
            }
            for (r in list) out[r.id] = r
            if (list.size < 100) break
        }
        return out.values.map { r ->
            val state = when (r.state.uppercase()) {
                "APPROVED" -> ReviewEventState.APPROVED
                "CHANGES_REQUESTED" -> ReviewEventState.CHANGES_REQUESTED
                "DISMISSED" -> ReviewEventState.DISMISSED
                "PENDING" -> ReviewEventState.PENDING
                else -> ReviewEventState.COMMENTED
            }
            ReviewEvent(
                id = r.id.toString(),
                reviewerId = r.user?.id?.toString() ?: "",
                reviewerLogin = r.user?.login.orEmpty(),
                state = state,
                submittedAt = parseIso8601ToEpochMillis(r.submittedAt),
                body = r.body,
            )
        }.sortedBy { it.submittedAt }
    }

    override suspend fun getCommits(prKey: PrKey, page: Int, perPage: Int): PageResult<CommitInfo> {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val size = perPage.coerceIn(1, 100)
        val list = executeProviderCall(providerHint = "github") {
            api.listPullCommits(owner, repo, prKey.number, perPage = size, page = page.coerceAtLeast(1))
        }
        return PageResult(
            items = list.map { it.toDomainCommit() },
            hasNext = list.size >= size,
            nextCursor = (page + 1).toString(),
        )
    }

    override suspend fun addGeneralComment(prKey: PrKey, body: String): Comment {
        require(body.isNotBlank()) { "Comment cannot be empty" }
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val created = callNonRetrying(providerHint = "github") {
            api.createIssueComment(owner, repo, prKey.number, buildJsonObject { put("body", body.trim()) })
        }
        return created.toDomain()
    }

    override suspend fun addInlineComment(prKey: PrKey, target: InlineTarget, body: String, headSha: String): Comment {
        require(body.isNotBlank()) { "Comment cannot be empty" }
        require(target.path.isNotBlank() && target.line > 0) { "Inline comment anchor line is invalid or outside the diff" }
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val payload = GhInlineCommentBody(
            body = body.trim(),
            commitId = headSha,
            path = target.path,
            line = target.line,
            side = if (target.side == InlineSide.NEW) "RIGHT" else "LEFT",
        )
        val created = callNonRetrying(providerHint = "github") {
            api.createReviewComment(owner, repo, prKey.number, payload)
        }
        return created.toDomain().copy(side = target.side, line = created.line ?: target.line)
    }

    override suspend fun getChangedFilesPage(
        prKey: PrKey,
        page: Int,
        perPage: Int,
        previousLoadedCount: Int,
    ): FileListPage {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        val safePage = page.coerceAtLeast(1)
        val list = executeProviderCall(providerHint = "github") {
            api.listPullFiles(owner, repo, prKey.number, perPage = 100, page = safePage)
        }
        val files = list.map { it.toChangedFile() }
        val totalLoaded = previousLoadedCount + files.size
        val pageFull = list.size >= 100
        val hitGithubCap = safePage >= 30 && pageFull
        return FileListPage(
            files = files,
            page = safePage,
            hasNext = pageFull && !hitGithubCap,
            totalLoadedFiles = totalLoaded,
            isListTruncatedByProvider = hitGithubCap,
            providerLimitNote = if (hitGithubCap) {
                "GitHub caps the pull request files API at 3,000 files. There may be more files than shown — this list is not complete. Open in GitHub to view all files."
            } else null,
        )
    }

    private fun GhFile.toChangedFile(): ChangedFile = ChangedFile(
        path = filename,
        previousPath = previousFilename,
        status = when (status.lowercase()) {
            "added" -> FileChangeStatus.ADDED
            "removed" -> FileChangeStatus.REMOVED
            "renamed" -> FileChangeStatus.RENAMED
            else -> FileChangeStatus.MODIFIED
        },
        additions = additions,
        deletions = deletions,
        sha = sha,
        isBinary = isBinaryExtension(filename),
        isGenerated = DiffEngine.isGeneratedPath(filename),
        hasPatch = patch != null,
        webUrl = blobUrl,
    )

    override suspend fun loadFileDiff(
        pr: PullRequestSummary,
        file: ChangedFile,
        sessionBudget: SessionDiffBudget,
        config: DiffBudgetConfig,
    ): FileDiffState {
        if (file.isBinary || isBinaryExtension(file.path)) {
            return FileDiffState.Unavailable(
                com.prworkspace.app.core.model.DiffUnavailableReason.BINARY,
                "Binary file — text diff preview is unavailable. Open in GitHub to inspect.",
            )
        }
        val cacheKey = diffCache?.cacheKey(workspace.id, pr, file.path)
        diffCache?.read(cacheKey ?: "")?.let { return it }
        if (sessionBudget.remainingBytes() <= 0L) {
            return FileDiffState.Unavailable(
                com.prworkspace.app.core.model.DiffUnavailableReason.BUDGET_EXHAUSTED,
                "Session download budget (${config.maxSessionDownloadBytes / (1024 * 1024)} MiB) reached. Extend the budget to load more diffs.",
            )
        }
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        val parentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]

        var primaryFailure: String? = null

        // Path 1 (preferred when GitHub includes inline patch): fetch this file's patch via paginated /files
        // and parse on Default dispatcher. Avoids streaming the whole PR diff for one small file.
        if (file.hasPatch == true) {
            try {
                val fromFiles = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    var foundState: FileDiffState? = null
                    for (page in 1..30) {
                        if (parentJob?.isActive == false) break
                        val dtos = executeProviderCall(providerHint = "github", idempotent = true, maxAttempts = 2) {
                            api.listPullFiles(owner, repo, pr.number, perPage = 100, page = page)
                        }
                        val match = dtos.firstOrNull { it.filename == file.path }
                        if (match != null) {
                            val patchText = match.patch
                            if (!patchText.isNullOrEmpty()) {
                                val patchBytes = patchText.toByteArray(Charsets.UTF_8)
                                if (patchBytes.size <= config.maxInlinePatchBytes) {
                                    val parsed = DiffEngine.parseFilePatch(
                                        input = java.io.ByteArrayInputStream(patchBytes),
                                        targetPath = file.path,
                                        config = config,
                                        sessionBudget = sessionBudget,
                                        fileKnownGenerated = file.isGenerated,
                                        patchBodyOnly = true,
                                        shouldStop = { parentJob?.isActive == false },
                                    )
                                    if (parsed is FileDiffState.Loaded && parsed.lines.isNotEmpty()) {
                                        foundState = parsed
                                        break
                                    }
                                }
                            }
                            // Found file but inline patch unusable -> fall back to diff stream.
                            break
                        }
                        if (dtos.size < 100) break
                    }
                    foundState
                }
                if (fromFiles != null) {
                    if (fromFiles is FileDiffState.Loaded && cacheKey != null) diffCache?.write(cacheKey, fromFiles)
                    return fromFiles
                }
                primaryFailure = "inline files API had no complete patch"
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                primaryFailure = Redactor.redact(e.message ?: e.javaClass.simpleName ?: "files API error")
            }
        }

        // Path 2 (fallback): stream application/vnd.github.diff on IO dispatcher, stop after target file.
        return try {
            val state = streamProviderBody(providerHint = "github", openCall = {
                api.getPullDiff(owner, repo, pr.number)
            }) { stream ->
                DiffEngine.parseFilePatch(
                    input = stream,
                    targetPath = file.path,
                    config = config,
                    sessionBudget = sessionBudget,
                    fileKnownGenerated = file.isGenerated,
                    patchBodyOnly = false,
                    shouldStop = { parentJob?.isActive == false },
                )
            }
            if (state is FileDiffState.Loaded && cacheKey != null) diffCache?.write(cacheKey, state)
            state
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val detail = Redactor.redact(e.message ?: e.javaClass.simpleName ?: "stream failed")
            val combined = if (primaryFailure != null) "$detail ($primaryFailure)" else detail
            FileDiffState.Error(message = combined, retryable = true)
        }
    }

    override suspend fun listBranches(repositoryFullName: String, page: Int, perPage: Int): PageResult<BranchInfo> {
        val (owner, repo) = splitRepo(repositoryFullName)
        val repoInfo = runCatchingNonCancellation { getRepoCached(repositoryFullName) }
        val list = executeProviderCall(providerHint = "github") {
            api.listBranches(owner, repo, perPage = perPage.coerceIn(1, 100), page = page.coerceAtLeast(1))
        }
        val size = perPage.coerceIn(1, 100)
        return PageResult(
            items = list.map { BranchInfo(it.name, it.commit.sha, isDefault = it.name == repoInfo?.defaultBranch) },
            hasNext = list.size >= size,
            nextCursor = (page + 1).toString(),
        )
    }

    override suspend fun listReviewerCandidates(repositoryFullName: String, query: String): List<ReviewerCandidate> {
        val (owner, repo) = splitRepo(repositoryFullName)
        val list = executeProviderCall(providerHint = "github") {
            api.listAssignees(owner, repo, perPage = 100, page = 1)
        }
        val mapped = list.map { ReviewerCandidate(it.id.toString(), it.login, it.name?.ifBlank { null } ?: it.login, it.avatarUrl) }
        return if (query.isBlank()) mapped else {
            val q = query.trim().lowercase()
            mapped.filter { it.login.lowercase().contains(q) || it.displayName.lowercase().contains(q) }
        }
    }

    override suspend fun compareBranches(repositoryFullName: String, targetBranch: String, sourceBranch: String): CompareResult {
        val (owner, repo) = splitRepo(repositoryFullName)
        val range = "${urlEncodeRef(targetBranch)}...${urlEncodeRef(sourceBranch)}"
        val res = executeProviderCall(providerHint = "github") { api.compare(owner, repo, range) }
        val rawFiles = res.files
        val filesTruncated = rawFiles != null && rawFiles.size >= 300
        val commitsCapped = res.commits.size >= 250
        val notes = mutableListOf<String>()
        if (filesTruncated) notes.add("GitHub compare returns at most 300 changed files — preview file list is not complete")
        if (commitsCapped) notes.add("GitHub compare returns at most 250 commits — commit preview is truncated")
        return CompareResult(
            aheadBy = res.aheadBy,
            behindBy = res.behindBy,
            status = res.status,
            mergeBaseSha = res.mergeBaseCommit?.sha,
            commits = res.commits.take(250).map { it.toDomainCommit() },
            files = rawFiles.orEmpty().map { it.toChangedFile() },
            filesTruncated = filesTruncated,
            note = if (notes.isEmpty()) null else notes.joinToString(" • "),
        )
    }

    override suspend fun createDraftPullRequest(input: CreatePrInput): CreatedDraft {
        val (owner, repo) = splitRepo(input.repositoryFullName)
        val created = callNonRetrying(providerHint = "github") {
            api.createPull(
                owner, repo,
                GhCreatePrBody(
                    title = input.title.trim(),
                    head = input.sourceBranch,
                    base = input.targetBranch,
                    body = input.description.takeIf { it.isNotBlank() },
                    draft = true,
                ),
            )
        }
        val summary = mapGhPull(created, input.repositoryFullName, emptyList(), null)
        return CreatedDraft(pr = summary, nodeId = created.nodeId)
    }

    override suspend fun assignReviewers(pr: PullRequestSummary, reviewers: List<ReviewerCandidate>): Unit {
        val logins = reviewers.map { it.login.trim() }.filter { it.isNotBlank() }.distinct()
        if (logins.isEmpty()) return
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        callNonRetrying(providerHint = "github") {
            api.requestReviewers(owner, repo, pr.number, GhRequestReviewersBody(logins))
        }
    }

    override suspend fun publishPullRequest(pr: PullRequestSummary): PullRequestSummary {
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        val fresh = executeProviderCall(providerHint = "github") { api.getPull(owner, repo, pr.number) }
        val nodeId = fresh.nodeId
            ?: throw ProviderException.ValidationException("GitHub did not return the PR node ID needed to publish the draft.")
        graphqlCall(
            MARK_READY_MUTATION,
            mapOf("id" to nodeId),
            isMutation = true,
        )
        return getPullRequest(pr.prKey())
    }

    override suspend fun cancelPullRequest(pr: PullRequestSummary): PullRequestSummary {
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        val updated = callNonRetrying(providerHint = "github") {
            api.updatePull(owner, repo, pr.number, buildJsonObject { put("state", "closed") })
        }
        return mapGhPull(updated, pr.repositoryFullName, emptyList(), null)
    }

    override suspend fun checkMergeability(pr: PullRequestSummary): MergeabilityResult {
        val fresh = executeProviderCall(providerHint = "github", maxAttempts = 2) {
            val (owner, repo) = splitRepo(pr.repositoryFullName)
            api.getPull(owner, repo, pr.number)
        }
        val mapped = mapGhPull(fresh, pr.repositoryFullName, emptyList(), null)
        val blockers = when (mapped.mergeability) {
            MergeabilityState.CONFLICTED -> listOf("Git merge conflicts with ${mapped.targetBranch}")
            MergeabilityState.BLOCKED -> listOf("Branch protection, required reviews, or status checks are blocking merge (no Git conflict reported)")
            MergeabilityState.CHECKING -> listOf("GitHub is still computing mergeability — conflict status is not yet known")
            MergeabilityState.UNKNOWN -> listOf("Conflict status could not be determined — never assumed conflict-free")
            MergeabilityState.READY -> emptyList()
        }
        return MergeabilityResult(
            state = mapped.mergeability,
            gitConflictFree = when (mapped.mergeability) {
                MergeabilityState.READY, MergeabilityState.BLOCKED -> true
                MergeabilityState.CONFLICTED -> false
                else -> null
            },
            blockers = blockers,
        )
    }

    override suspend fun approve(prKey: PrKey, body: String?): Unit {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        callNonRetrying(providerHint = "github") {
            api.createReview(owner, repo, prKey.number, GhCreateReviewBody("APPROVE", body?.ifBlank { null }))
        }
    }

    override suspend fun requestChanges(prKey: PrKey, body: String?): Unit {
        val (owner, repo) = splitRepo(prKey.repositoryFullName)
        callNonRetrying(providerHint = "github") {
            api.createReview(owner, repo, prKey.number, GhCreateReviewBody("REQUEST_CHANGES", body?.ifBlank { null }))
        }
    }

    override suspend fun merge(
        pr: PullRequestSummary,
        method: MergeStrategy,
        message: String?,
        closeSourceBranch: Boolean,
    ): MergeResultInfo {
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        val expectedSha = pr.sourceSha ?: run {
            val fresh = executeProviderCall(providerHint = "github") { api.getPull(owner, repo, pr.number) }
            fresh.head?.sha ?: throw ProviderException.ConflictException("Head SHA missing — refresh the pull request before merging.")
        }
        val body = buildJsonObject {
            put("merge_method", if (method == MergeStrategy.MERGE_COMMIT) "merge" else "squash")
            put("sha", expectedSha)
            if (!message.isNullOrBlank()) put("commit_message", message.trim())
        }

        val response = callNonRetrying(providerHint = "github") {
            api.mergePull(owner, repo, pr.number, body)
        }
        if (!response.merged) {
            val msg = response.message ?: "GitHub did not confirm the merge."
            throw ProviderException.ConflictException(msg)
        }

        var note = "Merged via ${if (method == MergeStrategy.MERGE_COMMIT) "merge commit" else "squash"}."
        if (closeSourceBranch && !pr.sourceBranch.equals(pr.targetBranch) && pr.sourceSha != null) {
            // Best-effort branch deletion after confirmed merge (never fail an already-merged PR on cleanup error).
            try {
                val deleted = deleteBranchBestEffort(owner, repo, pr.sourceBranch)
                if (deleted) note += " Source branch deleted."
            } catch (_: Exception) {
            }
        }
        return MergeResultInfo(status = MergeStatus.MERGED, message = note)
    }

    private suspend fun deleteBranchBestEffort(owner: String, repo: String, branch: String): Boolean {
        val cleanBranch = branch.removePrefix("refs/heads/")
        val encoded = urlEncodeRef(cleanBranch).replace("%2F", "/")
        val url = baseUrl.trimEnd('/') + "/repos/$owner/$repo/git/refs/heads/$encoded"
        val request = okhttp3.Request.Builder().url(url).delete().build()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            okHttpClient.newCall(request).execute().use { it.code in 200..299 }
        }
    }

    override suspend fun updateBranch(pr: PullRequestSummary): UpdateBranchResult {
        val (owner, repo) = splitRepo(pr.repositoryFullName)
        val headSha = pr.sourceSha ?: throw ProviderException.ConflictException("Head SHA unknown — refresh the pull request first.")
        val resp = try {
            api.updateBranch(owner, repo, pr.number, buildJsonObject { put("expected_head_sha", headSha) })
        } catch (e: java.io.IOException) {
            throw ProviderException.OfflineException("Network error while requesting branch update.", e)
        }
        return if (resp.code() in 200..299) {
            resp.body()?.close()
            UpdateBranchResult(true, "GitHub is updating the source branch with target changes.")
        } else {
            val err = try {
                resp.errorBody()?.string()?.take(4096)
            } catch (_: Exception) {
                null
            } finally {
                resp.errorBody()?.close()
            }
            throw ProviderException.fromHttp(resp.code(), err, resp.headers().toMultimap(), "github")
        }
    }

    override suspend fun pollMergeTask(pr: PullRequestSummary, taskUrl: String): OperationState<MergeResultInfo> {
        val fresh = runCatchingNonCancellation { getPullRequest(pr.prKey()) } ?: return OperationState.RetryableError("Unable to refresh PR")
        return if (fresh.state == PrState.MERGED) {
            OperationState.Success(MergeResultInfo(MergeStatus.MERGED, "Merged."))
        } else {
            OperationState.RetryableError("Pull request is not merged (state=${fresh.state.name}).")
        }
    }

    private suspend fun <T> runCatchingNonCancellation(block: suspend () -> T): T? = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    private fun GhIssueComment.toDomain(): Comment = Comment(
        id = id.toString(),
        authorId = user?.id?.toString() ?: "",
        authorName = user?.login.orEmpty(),
        authorAvatarUrl = user?.avatarUrl,
        body = body.orEmpty(),
        createdAt = parseIso8601ToEpochMillis(createdAt),
        updatedAt = parseIso8601ToEpochMillis(updatedAt),
    )

    private fun GhReviewComment.toDomain(): Comment = Comment(
        id = id.toString(),
        authorId = user?.id?.toString() ?: "",
        authorName = user?.login.orEmpty(),
        authorAvatarUrl = user?.avatarUrl,
        body = body.orEmpty(),
        createdAt = parseIso8601ToEpochMillis(createdAt),
        updatedAt = parseIso8601ToEpochMillis(updatedAt),
        path = path,
        line = line,
        originalLine = originalLine,
        position = position,
        side = if (side.equals("LEFT", true)) InlineSide.OLD else InlineSide.NEW,
        diffHunk = diffHunk,
        replyToId = replyToId?.toString(),
    )

    private fun GhCommit.toDomainCommit(): CommitInfo {
        val name = author?.login?.takeIf { it.isNotBlank() } ?: details?.author?.name.orEmpty()
        return CommitInfo(
            sha = sha,
            message = details?.message.orEmpty().lineSequence().firstOrNull().orEmpty(),
            authorName = name,
            authorAvatarUrl = author?.avatarUrl,
            authoredAt = parseIso8601ToEpochMillis(details?.author?.date),
            htmlUrl = htmlUrl,
        )
    }

    private fun isBinaryExtension(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "png", "jpg", "jpeg", "gif", "webp", "ico", "bmp", "tiff", "psd", "ai", "sketch",
            "zip", "gz", "tar", "bz2", "xz", "7z", "rar", "jar", "war", "apk", "aab", "ipa", "so", "dylib", "dll", "exe", "bin",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "mp3", "mp4", "wav", "ogg", "mov", "avi", "webm", "ttf", "otf", "woff", "woff2", "eot", "class", "pyc",
        )
    }

    private fun variablesToJson(vars: Map<String, Any?>): JsonObject = buildJsonObject {
        for ((k, v) in vars) {
            when (v) {
                null -> {}
                is String -> put(k, v)
                is Int -> put(k, v)
                is Long -> put(k, v)
                is Boolean -> put(k, v)
                is JsonObject -> put(k, v)
                else -> put(k, v.toString())
            }
        }
    }

    companion object {
        val PR_SEARCH_QUERY = """
            query(${'$'}q: String!, ${'$'}first: Int!, ${'$'}after: String) {
              search(query: ${'$'}q, type: ISSUE, first: ${'$'}first, after: ${'$'}after) {
                issueCount
                pageInfo { hasNextPage endCursor }
                nodes {
                  ... on PullRequest {
                    id number title body isDraft state mergeable createdAt updatedAt url
                    headRefName baseRefName headRefOid baseRefOid
                    author { login ... on User { databaseId avatarUrl } ... on Bot { avatarUrl } }
                    repository { nameWithOwner url }
                    assignees(first: 30) { nodes { ... on User { databaseId } } }
                    reviewRequests(first: 30) { nodes { requestedReviewer { ... on User { databaseId } } } }
                    reviews(last: 100, states: [CHANGES_REQUESTED, APPROVED, DISMISSED]) {
                      nodes { id state submittedAt body author { login ... on User { databaseId } } }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val OPEN_PR_COUNT_QUERY = """
            query(${'$'}q: String!) {
              search(query: ${'$'}q, type: ISSUE) { issueCount }
            }
        """.trimIndent()

        val MARK_READY_MUTATION = """
            mutation(${'$'}id: ID!) {
              markPullRequestReadyForReview(input: {pullRequestId: ${'$'}id}) {
                pullRequest { id isDraft }
              }
            }
        """.trimIndent()
    }
}

