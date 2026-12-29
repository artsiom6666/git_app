package com.prworkspace.app

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.data.bitbucket.BitbucketApi
import com.prworkspace.app.data.bitbucket.BitbucketProvider
import com.prworkspace.app.data.github.GitHubApi
import com.prworkspace.app.data.github.GitHubProvider
import com.prworkspace.app.data.remote.ProviderHosts
import com.prworkspace.app.data.remote.SafeAuthInterceptor
import com.prworkspace.app.data.remote.retrofitConverterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher as MockDispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import java.util.concurrent.atomic.AtomicInteger

class AllOpenCountAndCommentsTest {
    private val fixedClock = Clock { 1_700_000_000_000L }

    private fun bbProvider(server: MockWebServer): BitbucketProvider {
        val ws = Workspace(
            id = "bb-1", provider = ProviderType.BITBUCKET, displayName = "BB",
            providerOwnerOrWorkspace = "pqw", accountId = "{me}", accountDisplayName = "Me",
            authKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN, bitbucketEmail = "me@example.com", createdAt = 1L,
        )
        val client = OkHttpClient.Builder().addInterceptor(
            SafeAuthInterceptor(
                allowedHosts = setOf("127.0.0.1", "localhost"),
                tokenProvider = { ProviderHosts.basicHeaderValue(ws.bitbucketEmail!!, "token") },
                allowBasicBase64Token = true, allowHttpForTests = true,
            )
        ).build()
        val api = Retrofit.Builder().baseUrl(server.url("/2.0/")).client(client)
            .addConverterFactory(retrofitConverterFactory()).build().create(BitbucketApi::class.java)
        return BitbucketProvider(ws, api, fixedClock, setOf("127.0.0.1", "localhost"), allowHttpForTests = true, diffCache = null)
    }

    private fun ghProvider(server: MockWebServer, useGraphQl: Boolean): GitHubProvider {
        val ws = Workspace(
            id = "gh-1", provider = ProviderType.GITHUB, displayName = "GH", providerOwnerOrWorkspace = "",
            accountId = "5", accountDisplayName = "Me", authKind = AuthKind.GITHUB_PAT, createdAt = 1L,
        )
        val client = OkHttpClient.Builder().addInterceptor(
            SafeAuthInterceptor(
                allowedHosts = setOf("127.0.0.1", "localhost"),
                tokenProvider = { "ghp_test" }, allowHttpForTests = true,
            )
        ).build()
        val api = Retrofit.Builder().baseUrl(server.url("/")).client(client)
            .addConverterFactory(retrofitConverterFactory()).build().create(GitHubApi::class.java)
        return GitHubProvider(
            workspace = ws, api = api, okHttpClient = client, clock = fixedClock,
            baseUrl = server.url("/").toString(), diffCache = null, useGraphQl = useGraphQl,
        )
    }

    @Test
    fun `bitbucket countAllOpenPullRequests uses workspace size with pagelen 1 and no repo fan-out`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"size":137,"pagelen":1,"values":[{"id":1}]}"""))
            val provider = bbProvider(server)
            val count = provider.countAllOpenPullRequests()
            assertEquals(137, count)
            assertEquals(1, server.requestCount)
            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/2.0/workspaces/pqw/pullrequests"))
            assertEquals("1", req.requestUrl!!.queryParameter("pagelen"))
            assertEquals("OPEN", req.requestUrl!!.queryParameter("state"))
            assertEquals("draft = false", req.requestUrl!!.queryParameter("q"))
            assertEquals("size", req.requestUrl!!.queryParameter("fields"))
        }
    }

    @Test
    fun `bitbucket countAllOpenPullRequests falls back without BBQL on 400`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"BBQL unsupported"}}"""))
            server.enqueue(MockResponse().setBody("""{"size":41,"values":[]}"""))
            val count = bbProvider(server).countAllOpenPullRequests()
            assertEquals(41, count)
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals("draft = false", first.requestUrl!!.queryParameter("q"))
            assertNull(second.requestUrl!!.queryParameter("q"))
        }
    }

    @Test
    fun `github countAllOpenPullRequests fetches only issueCount without loading PR lists`() = runBlocking {
        MockWebServer().use { server ->
            val pullsCalls = AtomicInteger(0)
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/user" -> MockResponse().setBody("""{"id":5,"login":"me"}""")
                        path == "/user/orgs" -> MockResponse().setBody("""[{"login":"FinOrg"}]""")
                        path == "/user/repos" -> MockResponse().setBody("[]")
                        path == "/graphql" -> {
                            val body = request.body.readUtf8()
                            if (body.contains("issueCount")) {
                                MockResponse().setBody("""{"data":{"search":{"issueCount":58}}}""")
                            } else {
                                MockResponse().setResponseCode(400).setBody("""{"message":"unexpected PR search query"}""")
                            }
                        }
                        path.endsWith("/pulls") -> {
                            pullsCalls.incrementAndGet()
                            MockResponse().setBody("[]")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val count = ghProvider(server, useGraphQl = true).countAllOpenPullRequests()
            assertEquals(58, count)
            assertEquals(0, pullsCalls.get())
        }
    }

    @Test
    fun `github countAllOpenPullRequests uses REST per_page=1 total_count when GraphQL disabled`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : MockDispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/user" -> MockResponse().setBody("""{"id":5,"login":"me"}""")
                        path == "/user/orgs" -> MockResponse().setBody("[]")
                        path == "/user/repos" -> MockResponse().setBody("[]")
                        path == "/search/issues" -> {
                            assertEquals("1", request.requestUrl!!.queryParameter("per_page"))
                            MockResponse().setBody("""{"total_count":23,"incomplete_results":false,"items":[]}""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val count = ghProvider(server, useGraphQl = false).countAllOpenPullRequests()
            assertEquals(23, count)
            assertTrue(server.requestCount <= 4)
        }
    }

    @Test
    fun `bitbucket getAllComments fetches once and groups parentless-inline replies under inline comments`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"size":4,"values":[
                        {"id":10,"content":{"raw":"General note"},"user":{"display_name":"Alice"},"created_on":"2026-12-28T10:00:00Z"},
                        {"id":20,"content":{"raw":"Inline issue @me"},"user":{"display_name":"Bob"},"inline":{"path":"src/Foo.kt","to":24},"created_on":"2026-12-28T10:05:00Z"},
                        {"id":21,"content":{"raw":"Reply on thread"},"user":{"display_name":"Cara"},"parent":{"id":20},"created_on":"2026-12-28T10:06:00Z"},
                        {"id":30,"content":{"raw":"Left side note"},"user":{"display_name":"Dan"},"inline":{"path":"src/Foo.kt","from":8},"created_on":"2026-12-28T10:07:00Z"}
                    ]}"""
                )
            )
            val provider = bbProvider(server)
            val (general, inline) = provider.getAllComments(PrKey("pqw/repo", 5))

            assertEquals(1, server.requestCount)
            assertEquals(listOf(10L), general.map { it.id.toLong() })
            assertEquals(listOf(20L, 21L, 30L), inline.map { it.id.toLong() })
            val reply = inline.first { it.id == "21" }
            assertEquals("20", reply.replyToId)
            assertEquals("src/Foo.kt", reply.path)
            assertEquals(24, reply.line)
            assertEquals(InlineSide.NEW, reply.side)
            val left = inline.first { it.id == "30" }
            assertEquals(InlineSide.OLD, left.side)
            assertEquals(8, left.line)
        }
    }
}
