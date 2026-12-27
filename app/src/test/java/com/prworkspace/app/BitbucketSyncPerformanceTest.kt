package com.prworkspace.app

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.MyReviewState
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.ReviewSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.data.bitbucket.BitbucketProvider
import com.prworkspace.app.data.remote.ProviderHosts
import com.prworkspace.app.data.remote.SafeAuthInterceptor
import com.prworkspace.app.data.remote.createBaseOkHttpClient
import com.prworkspace.app.data.remote.retrofitConverterFactory
import com.prworkspace.app.domain.pr.PrSummaryMerger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher as MockDispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BitbucketSyncPerformanceTest {
    private val fixedClock = Clock { 1_700_000_000_000L }

    private fun bbWorkspace() = Workspace(
        id = "ws-bb-perf", provider = ProviderType.BITBUCKET, displayName = "BB",
        providerOwnerOrWorkspace = "acme", accountId = "{acc-uuid-1}", accountDisplayName = "Dev",
        authKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN, bitbucketEmail = "dev@example.com", createdAt = 1L,
    )

    private fun bbProvider(server: MockWebServer, maxRequestsPerHost: Int = 16): BitbucketProvider {
        val ws = bbWorkspace()
        val token = ProviderHosts.basicHeaderValue(ws.bitbucketEmail!!, "ATATTsecret-token-xyz")
        val client = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { this.maxRequestsPerHost = maxRequestsPerHost })
            .addInterceptor(
                SafeAuthInterceptor(
                    allowedHosts = setOf("127.0.0.1", "localhost"),
                    tokenProvider = { token },
                    allowBasicBase64Token = true,
                    allowHttpForTests = true,
                )
            )
            .build()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/2.0/").toString())
            .client(client)
            .addConverterFactory(retrofitConverterFactory())
            .build()
        return BitbucketProvider(
            workspace = ws, api = retrofit.create(com.prworkspace.app.data.bitbucket.BitbucketApi::class.java),
            clock = fixedClock, allowedHosts = setOf("127.0.0.1", "localhost"),
            allowHttpForTests = true, diffCache = null,
        )
    }

    private fun reposJson(count: Int, page: Int, hasNext: Boolean): String {
        val values = (0 until count).joinToString(",") { i ->
            val idx = (page - 1) * 50 + i
            """{"uuid":"{r-$idx}","name":"repo-$idx","slug":"repo-$idx","full_name":"acme/repo-$idx","is_private":true,"mainbranch":{"name":"main"}}"""
        }
        val next = if (hasNext) ""","next":"https://api.bitbucket.org/2.0/repositories/acme?pagelen=50&page=${page + 1}" """ else ""
        return """{"size":$count,"page":$page,"pagelen":50$next,"values":[$values]}"""
    }

    @Test
    fun `SafeAuthInterceptor resolves token once across concurrent and sequential requests`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    Thread.sleep(30)
                    return MockResponse().setBody("ok")
                }
            }
            val calls = AtomicInteger(0)
            val interceptor = SafeAuthInterceptor(
                allowedHosts = setOf("127.0.0.1", "localhost"),
                tokenProvider = {
                    calls.incrementAndGet()
                    Thread.sleep(40)
                    "token-abc-123"
                },
                allowHttpForTests = true,
            )
            val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
            val url = server.url("/2.0/repositories/acme").toString()

            coroutineScope {
                (1..24).map {
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                            assertEquals(200, resp.code)
                            assertEquals("Bearer token-abc-123", resp.request.header("Authorization"))
                        }
                    }
                }.awaitAll()
            }
            // Sequential follow-up calls also reuse the cached header.
            repeat(5) {
                client.newCall(Request.Builder().url(url).build()).execute().close()
            }
            assertEquals(1, calls.get())
            repeat(29) {
                assertEquals("Bearer token-abc-123", server.takeRequest(2, TimeUnit.SECONDS)?.getHeader("Authorization"))
            }
        }
    }

    @Test
    fun `SafeAuthInterceptor does not cache null token permanently`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            server.enqueue(MockResponse().setBody("ok"))
            var token: String? = null
            val client = OkHttpClient.Builder().addInterceptor(
                SafeAuthInterceptor(
                    allowedHosts = setOf("127.0.0.1", "localhost"),
                    tokenProvider = { token },
                    allowHttpForTests = true,
                )
            ).build()
            client.newCall(Request.Builder().url(server.url("/a")).build()).execute().close()
            token = "late-token"
            client.newCall(Request.Builder().url(server.url("/b")).build()).execute().close()
            assertNull(server.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer late-token", server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `base OkHttp client allows parallel fan-out beyond default five per host`() {
        val client = createBaseOkHttpClient()
        assertTrue(client.dispatcher.maxRequestsPerHost >= 16)
        assertTrue(client.newBuilder().build().dispatcher.maxRequestsPerHost >= 16)
    }

    @Test
    fun `Bitbucket memoizes reviewer BBQL 400 fallback for rest of session`() = runBlocking {
        MockWebServer().use { server ->
            val qRequests = ConcurrentLinkedQueue<String>()
            val slugsWithoutQ = ConcurrentLinkedQueue<String>()
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    if (path == "/2.0/repositories/acme") {
                        return MockResponse().setBody(reposJson(20, 1, hasNext = false))
                    }
                    val q = request.requestUrl!!.queryParameter("q")
                    val slug = path.removePrefix("/2.0/repositories/acme/").removeSuffix("/pullrequests")
                    if (q != null) {
                        qRequests.add(slug)
                        return MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Invalid BBQL filter"}}""")
                    }
                    slugsWithoutQ.add(slug)
                    return MockResponse().setBody(
                        """{"size":2,"values":[
                            {"id":11,"title":"Mine","state":"OPEN","author":{"uuid":"{other}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"destination":{"repository":{"full_name":"acme/$slug"}}},
                            {"id":12,"title":"Other","state":"OPEN","author":{"uuid":"{other}"},"reviewers":[{"uuid":"{someone-else}"}],"destination":{"repository":{"full_name":"acme/$slug"}}}
                        ]}"""
                    )
                }
            }
            val provider = bbProvider(server)

            val page1 = provider.listAssignedPullRequests(null, 50)
            // Only first concurrent batch (at most ASSIGNED_BATCH_REPOS=16 repos) may attempt q filters;
            // each repo can try at most two q forms (draft+reviewer, then reviewer-only) before unfiltered fallback.
            assertTrue("Expected bounded first-batch q attempts, got ${qRequests.size}", qRequests.size in 1..32)
            // All 20 repos produced exactly one unfiltered fallback call, and local filter kept only my PRs.
            assertEquals(20, slugsWithoutQ.size)
            assertEquals(20, page1.items.size)
            assertTrue(page1.items.all { it.id == "11" && !it.reviewStatesLoaded })
            assertFalse(page1.hasNext)
            assertNull(page1.nextCursor)

            // A second sync in the same session must not retry q at all.
            qRequests.clear()
            val page2 = provider.listAssignedPullRequests(null, 50)
            assertEquals(20, page2.items.size)
            assertTrue("q filter must stay memoized as unsupported within session", qRequests.isEmpty())
        }
    }

    @Test
    fun `Bitbucket list requests use slim fields and share cached repo page`() = runBlocking {
        MockWebServer().use { server ->
            val repoListRequests = ConcurrentLinkedQueue<RecordedRequest>()
            val repoPullFields = ConcurrentLinkedQueue<String>()
            val authoredFields = ConcurrentLinkedQueue<String>()
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/2.0/repositories/acme" -> {
                            repoListRequests.add(request)
                            MockResponse().setBody(reposJson(2, 1, hasNext = false))
                        }
                        path.startsWith("/2.0/workspaces/acme/pullrequests/") -> {
                            authoredFields.add(request.requestUrl!!.queryParameter("fields").orEmpty())
                            MockResponse().setBody("""{"size":0,"values":[]}""")
                        }
                        path.endsWith("/pullrequests") -> {
                            repoPullFields.add(request.requestUrl!!.queryParameter("fields").orEmpty())
                            MockResponse().setBody("""{"size":0,"values":[]}""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val provider = bbProvider(server)
            provider.listAssignedPullRequests(null, 50)
            provider.listAllOpenPullRequests(null, 50)
            provider.listAuthoredPullRequests(null, 50)
            provider.listRepositories(1, 50)

            // Repo page 1 was fetched once and shared by Assigned, All open, and listRepositories.
            assertEquals(1, repoListRequests.size)
            assertEquals("-updated_on", repoListRequests.first().requestUrl!!.queryParameter("sort"))

            assertTrue(repoPullFields.isNotEmpty())
            for (f in repoPullFields) {
                assertTrue(f.contains("values.reviewers.uuid"))
                assertFalse(f.contains("values.participants"))
                assertFalse(f.contains("values.description"))
                assertFalse(f.contains("values.summary"))
                assertFalse(f.contains("values.assignees"))
            }
            assertEquals(1, authoredFields.size)
            assertTrue(authoredFields.first().contains("values.participants.user.uuid"))
            assertTrue(authoredFields.first().contains("values.participants.state"))
            assertFalse(authoredFields.first().contains("values.description"))
        }
    }

    @Test
    fun `Bitbucket Assigned bounds repos per cursor step and resumes without overlap`() = runBlocking {
        MockWebServer().use { server ->
            val queriedSlugs = ConcurrentLinkedQueue<String>()
            val repoPagesFetched = ConcurrentLinkedQueue<Int>()
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    if (path == "/2.0/repositories/acme") {
                        val page = request.requestUrl!!.queryParameter("page")?.toIntOrNull() ?: 1
                        repoPagesFetched.add(page)
                        return MockResponse().setBody(reposJson(50, page, hasNext = page < 3))
                    }
                    val slug = path.removePrefix("/2.0/repositories/acme/").removeSuffix("/pullrequests")
                    queriedSlugs.add(slug)
                    return MockResponse().setBody("""{"size":0,"values":[]}""")
                }
            }
            val provider = bbProvider(server)
            val p1 = provider.listAssignedPullRequests(null, 50)
            assertTrue(p1.hasNext)
            assertNotNull(p1.nextCursor)
            assertTrue("Cursor step must bound repo PR calls, got ${queriedSlugs.size}", queriedSlugs.size <= 64)
            assertEquals("Same repo page must be fetched once across batches", 1, repoPagesFetched.size)
            val firstBatchSlugs = queriedSlugs.toSet()
            assertEquals(queriedSlugs.size, firstBatchSlugs.size)

            queriedSlugs.clear()
            val p2 = provider.listAssignedPullRequests(p1.nextCursor, 50)
            assertTrue(p2.hasNext)
            assertTrue(queriedSlugs.isNotEmpty())
            assertTrue("Second cursor step must not re-scan repos from first step", queriedSlugs.none { it in firstBatchSlugs })
        }
    }

    @Test
    fun `Bitbucket All open fans out repositories concurrently beyond four in flight`() = runBlocking {
        MockWebServer().use { server ->
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    if (path == "/2.0/repositories/acme") {
                        return MockResponse().setBody(reposJson(8, 1, hasNext = false))
                    }
                    val cur = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, cur) }
                    Thread.sleep(150)
                    active.decrementAndGet()
                    val slug = path.removePrefix("/2.0/repositories/acme/").removeSuffix("/pullrequests")
                    return MockResponse().setBody(
                        """{"size":1,"values":[{"id":99,"title":"PR $slug","state":"OPEN","author":{"uuid":"{u}"},"destination":{"repository":{"full_name":"acme/$slug"}}}]}"""
                    )
                }
            }
            val provider = bbProvider(server, maxRequestsPerHost = 16)
            val result = provider.listAllOpenPullRequests(null, 50)
            assertEquals(8, result.items.size)
            assertTrue("Expected concurrent repo fan-out (>4 in flight), peak was ${peak.get()}", peak.get() >= 6)
        }
    }

    @Test
    fun `Bitbucket list queues exclude draft PRs via BBQL and client-side guard`() = runBlocking {
        MockWebServer().use { server ->
            val allOpenQ = ConcurrentLinkedQueue<String?>()
            val authoredQ = ConcurrentLinkedQueue<String?>()
            val assignedQ = ConcurrentLinkedQueue<String?>()
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    val q = request.requestUrl!!.queryParameter("q")
                    val mixedValues = """
                        {"id":101,"title":"Real open","state":"OPEN","draft":false,"author":{"uuid":"{other}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"destination":{"repository":{"full_name":"acme/{REPO}"}}},
                        {"id":102,"title":"Draft 1","state":"OPEN","draft":true,"author":{"uuid":"{acc-uuid-1}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"destination":{"repository":{"full_name":"acme/{REPO}"}}},
                        {"id":103,"title":"Draft 2","state":"OPEN","draft":true,"author":{"uuid":"{acc-uuid-1}"},"reviewers":[],"destination":{"repository":{"full_name":"acme/{REPO}"}}}
                    """.trimIndent()
                    return when {
                        path == "/2.0/repositories/acme" -> MockResponse().setBody(reposJson(2, 1, hasNext = false))
                        path.startsWith("/2.0/workspaces/acme/pullrequests/") -> {
                            authoredQ.add(q)
                            val v = mixedValues.replace("{REPO}", "authored").replace("\"{other}\"", "\"{acc-uuid-1}\"").replace("values", "values")
                            MockResponse().setBody("{\"size\":3,\"values\":[$v]}")
                        }
                        path.endsWith("/pullrequests") -> {
                            val slug = path.removePrefix("/2.0/repositories/acme/").removeSuffix("/pullrequests")
                            if (q != null && q.contains("reviewers.uuid")) assignedQ.add(q) else allOpenQ.add(q)
                            val v = mixedValues.replace("{REPO}", slug)
                            MockResponse().setBody("{\"size\":3,\"values\":[$v]}")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val provider = bbProvider(server)

            val allOpen = provider.listAllOpenPullRequests(null, 50)
            assertEquals(setOf(101L), allOpen.items.map { it.number }.toSet())
            assertEquals(2, allOpen.items.size) // one non-draft PR per repo (distinct repositoryId keys)
            assertTrue(allOpen.items.none { it.isDraft })
            assertTrue(allOpenQ.isNotEmpty() && allOpenQ.all { it == "draft = false" })

            val authored = provider.listAuthoredPullRequests(null, 50)
            assertEquals(listOf(101L), authored.items.map { it.number })
            assertTrue(authored.items.none { it.isDraft })
            assertEquals(listOf("draft = false"), authoredQ.toList())

            assignedQ.clear()
            val assigned = provider.listAssignedPullRequests(null, 50)
            assertTrue(assigned.items.isNotEmpty() && assigned.items.none { it.isDraft })
            assertTrue(assignedQ.isNotEmpty() && assignedQ.all { it == "reviewers.uuid=\"{acc-uuid-1}\" AND draft = false" })
        }
    }

    @Test
    fun `Bitbucket draft BBQL 400 disables draft q for session while still excluding drafts locally`() = runBlocking {
        MockWebServer().use { server ->
            val qAttempts = AtomicInteger(0)
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    if (path == "/2.0/repositories/acme") {
                        return MockResponse().setBody(reposJson(2, 1, hasNext = false))
                    }
                    val q = request.requestUrl!!.queryParameter("q")
                    if (q != null) {
                        qAttempts.incrementAndGet()
                        return MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Bad filter"}}""")
                    }
                    return MockResponse().setBody(
                        """{"size":3,"values":[
                            {"id":1,"title":"Real","state":"OPEN","draft":false,"author":{"uuid":"{acc-uuid-1}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"destination":{"repository":{"full_name":"acme/r1"}}},
                            {"id":2,"title":"Draft","state":"OPEN","draft":true,"author":{"uuid":"{acc-uuid-1}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"destination":{"repository":{"full_name":"acme/r1"}}}
                        ]}"""
                    )
                }
            }
            val provider = bbProvider(server)
            val allOpen = provider.listAllOpenPullRequests(null, 50)
            assertTrue(allOpen.items.isNotEmpty() && allOpen.items.none { it.isDraft })

            // draftQFilterSupported is now memoized false: authored request must not even try q=draft=false.
            qAttempts.set(0)
            val authored = provider.listAuthoredPullRequests(null, 50)
            assertEquals(0, qAttempts.get())
            assertEquals(1, authored.items.size)
            assertFalse(authored.items.first().isDraft)
        }
    }

    @Test
    fun `PrSummaryMerger preserves cached review summary when list omits participants`() {
        val cached = PullRequestSummary(
            id = "5", repositoryId = "acme/r", repositoryFullName = "acme/r", number = 5,
            title = "Title", authorId = "{author}", authorLogin = "author", sourceBranch = "a", targetBranch = "main",
            createdAt = 1, updatedAt = 2, htmlUrl = "https://bitbucket.org/acme/r/pull-requests/5",
            description = "Existing full description",
            reviewSummary = ReviewSummary(approvals = 2, changesRequested = 0, pendingReviewers = 1, myReviewState = MyReviewState.APPROVED),
            reviewStatesLoaded = true,
        )
        val freshList = cached.copy(
            title = "Updated title",
            description = null,
            reviewSummary = ReviewSummary(),
            requestedChangeReviewerIds = emptySet(),
            reviewStatesLoaded = false,
        )
        val merged = PrSummaryMerger.mergeWithCache(freshList, cached)
        assertEquals("Updated title", merged.title)
        assertEquals("Existing full description", merged.description)
        assertEquals(2, merged.reviewSummary?.approvals)
        assertEquals(MyReviewState.APPROVED, merged.reviewSummary?.myReviewState)
        assertTrue(merged.reviewStatesLoaded)
    }
}
