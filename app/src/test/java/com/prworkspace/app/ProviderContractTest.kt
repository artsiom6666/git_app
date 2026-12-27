package com.prworkspace.app

import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.common.ProviderException
import com.prworkspace.app.core.common.toOperationState
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeStatus
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityState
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit

class ProviderContractTest {
    private val fixedClock = Clock { 1_700_000_000_000L }

    private fun bbWorkspace() = Workspace(
        id = "ws-bb-1", provider = ProviderType.BITBUCKET, displayName = "BB",
        providerOwnerOrWorkspace = "acme", accountId = "{acc-uuid-1}", accountDisplayName = "Dev",
        authKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN, bitbucketEmail = "dev@example.com", createdAt = 1L,
    )

    private fun ghWorkspace() = Workspace(
        id = "ws-gh-1", provider = ProviderType.GITHUB, displayName = "GH",
        providerOwnerOrWorkspace = "", accountId = "555", accountDisplayName = "Octo",
        authKind = AuthKind.GITHUB_PAT, createdAt = 1L,
    )

    private fun bbSetup(server: MockWebServer): Pair<BitbucketProvider, OkHttpClient> {
        val ws = bbWorkspace()
        val token = "ATATTsecret-token-xyz"
        val client = OkHttpClient.Builder()
            .addInterceptor(
                SafeAuthInterceptor(
                    allowedHosts = setOf("127.0.0.1", "localhost"),
                    tokenProvider = { ProviderHosts.basicHeaderValue(ws.bitbucketEmail!!, token) },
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
        val api = retrofit.create(BitbucketApi::class.java)
        val provider = BitbucketProvider(
            workspace = ws, api = api, clock = fixedClock,
            allowedHosts = setOf("127.0.0.1", "localhost"), allowHttpForTests = true, diffCache = null,
        )
        return provider to client
    }

    private fun ghSetup(server: MockWebServer, useGraphQl: Boolean = true): GitHubProvider {
        val ws = ghWorkspace()
        val token = "ghp_testtoken1234567890"
        val client = OkHttpClient.Builder()
            .addInterceptor(
                SafeAuthInterceptor(
                    allowedHosts = setOf("127.0.0.1", "localhost"),
                    tokenProvider = { token },
                    extraHeaders = mapOf("X-GitHub-Api-Version" to "2022-11-28"),
                    allowHttpForTests = true,
                )
            )
            .build()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/").toString())
            .client(client)
            .addConverterFactory(retrofitConverterFactory())
            .build()
        return GitHubProvider(
            workspace = ws, api = retrofit.create(GitHubApi::class.java), okHttpClient = client,
            clock = fixedClock, baseUrl = server.url("/").toString(), diffCache = null, useGraphQl = useGraphQl,
        )
    }

    @Test
    fun `bitbucket personal API token validates via Basic auth and extracts UUID identity`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("""{"uuid":"{acc-uuid-1}","account_id":"712020:abc","display_name":"Dev User","nickname":"dev"}"""))
            server.enqueue(MockResponse().setBody("""{"slug":"acme"}"""))

            val account = provider.validateWorkspace()
            assertEquals("{acc-uuid-1}", account.id)
            assertEquals("Dev User", account.displayName)

            val req1 = server.takeRequest()
            assertEquals("/2.0/user", req1.path)
            val expectedBasic = "Basic " + java.util.Base64.getEncoder().encodeToString("dev@example.com:ATATTsecret-token-xyz".toByteArray())
            assertEquals(expectedBasic, req1.getHeader("Authorization"))

            val req2 = server.takeRequest()
            assertEquals("/2.0/workspaces/acme", req2.path)
        }
    }

    @Test
    fun `bitbucket authored discovery uses workspace endpoint and maps participant states`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            val body = """
            {
              "size": 1, "page": 1, "pagelen": 50,
              "values": [
                {
                  "id": 17, "title": "Feature A", "state": "OPEN", "draft": false,
                  "author": {"uuid": "{acc-uuid-1}", "display_name": "Dev"},
                  "reviewers": [{"uuid": "{rev-uuid}"}],
                  "participants": [
                    {"user": {"uuid": "{rev-uuid}"}, "state": "changes_requested", "role": "REVIEWER"},
                    {"user": {"uuid": "{other-uuid}"}, "state": "approved", "role": "PARTICIPANT"}
                  ],
                  "source": {"branch": {"name": "feat"}, "commit": {"hash": "aaa111"}},
                  "destination": {"branch": {"name": "main", "merge_strategies": ["merge_commit", "squash"]}, "commit": {"hash": "bbb222"}, "repository": {"full_name": "acme/repo1"}},
                  "links": {"html": {"href": "https://bitbucket.org/acme/repo1/pull-requests/17"}},
                  "created_on": "2026-12-26T08:00:00Z", "updated_on": "2026-12-26T09:00:00Z"
                }
              ]
            }
            """.trimIndent()
            server.enqueue(MockResponse().setBody(body))

            val page = provider.listAuthoredPullRequests(null, 50)
            assertEquals(1, page.items.size)
            val pr = page.items.first()
            assertEquals("{acc-uuid-1}", pr.authorId)
            assertEquals(listOf("{rev-uuid}"), pr.reviewerIds)
            assertEquals(setOf("{rev-uuid}"), pr.requestedChangeReviewerIds)
            assertEquals("acme/repo1", pr.repositoryFullName)
            assertEquals(listOf("merge_commit", "squash"), pr.providerMergeStrategies)
            assertFalse(page.hasNext)

            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/2.0/workspaces/acme/pullrequests/"))
            assertTrue(req.path!!.contains("state=OPEN"))
        }
    }

    @Test
    fun `bitbucket assigned discovery filters reviewers and falls back on 400 BBQL error`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("""{"values":[{"full_name":"acme/r1","name":"r1","mainbranch":{"name":"main"}}],"page":1}"""))
            // Two-stage 400 fallback: combined reviewer+draft q rejected -> reviewer-only q rejected -> unfiltered local filter.
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Invalid BBQL"}}"""))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Invalid BBQL"}}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"values":[
                        {"id":1,"title":"For me","state":"OPEN","author":{"uuid":"{other}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"participants":[],"source":{"branch":{"name":"a"}},"destination":{"branch":{"name":"main"},"repository":{"full_name":"acme/r1"}},"links":{"html":{"href":"https://bitbucket.org/acme/r1/pull-requests/1"}},"updated_on":"2026-12-26T09:00:00Z"},
                        {"id":2,"title":"Not mine","state":"OPEN","author":{"uuid":"{other}"},"reviewers":[{"uuid":"{someone}"}],"participants":[],"source":{"branch":{"name":"b"}},"destination":{"branch":{"name":"main"},"repository":{"full_name":"acme/r1"}},"links":{"html":{"href":"https://bitbucket.org/acme/r1/pull-requests/2"}},"updated_on":"2026-12-26T09:01:00Z"},
                        {"id":3,"title":"Draft for me","state":"OPEN","draft":true,"author":{"uuid":"{other}"},"reviewers":[{"uuid":"{acc-uuid-1}"}],"participants":[],"source":{"branch":{"name":"d"}},"destination":{"branch":{"name":"main"},"repository":{"full_name":"acme/r1"}},"links":{"html":{"href":"https://bitbucket.org/acme/r1/pull-requests/3"}},"updated_on":"2026-12-26T09:02:00Z"}
                    ]}"""
                )
            )

            val page = provider.listAssignedPullRequests(null, 50)
            assertEquals(1, page.items.size)
            assertEquals(1L, page.items.first().number)
            assertFalse(page.items.first().isDraft)
            val firstReq = server.takeRequest()
            assertTrue(firstReq.path!!.startsWith("/2.0/repositories/acme"))

            val secondReq = server.takeRequest()
            assertTrue(secondReq.path!!.startsWith("/2.0/repositories/acme/r1/pullrequests"))
            assertTrue("Expected reviewer filter query in first request: ${secondReq.path}", secondReq.requestUrl!!.queryParameter("q")?.contains("reviewers.uuid") == true)
            val thirdReq = server.takeRequest()
            assertEquals("reviewers.uuid=\"{acc-uuid-1}\"", thirdReq.requestUrl!!.queryParameter("q"))
            val fourthReq = server.takeRequest()
            assertNull("Final fallback request must not repeat rejected q param", fourthReq.requestUrl!!.queryParameter("q"))
        }
    }

    @Test
    fun `bitbucket mergeability checks never claim clean while pending unknown or blocked`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            val pr = com.prworkspace.app.core.model.PullRequestSummary(
                    id = "7", repositoryId = "acme/r1", repositoryFullName = "acme/r1", number = 7,
                    title = "t", authorId = "{other}", authorLogin = "o", sourceBranch = "s", targetBranch = "main",
                    createdAt = 1, updatedAt = 2, htmlUrl = "https://bitbucket.org/acme/r1/pull-requests/7",
            )

            // 1. PENDING git check
            server.enqueue(MockResponse().setBody("""{"values":[{"type":"git_mergeability_check","status":"PENDING","required":true,"blocking":true}]}"""))
            var r = provider.checkMergeability(pr)
            assertEquals(MergeabilityState.CHECKING, r.state)
            assertNull(r.gitConflictFree)

            // 2. UNKNOWN git check (spec: UNKNOWN does not establish mergeability)
            server.enqueue(MockResponse().setBody("""{"values":[{"type":"git_mergeability_check","status":"UNKNOWN","required":true,"blocking":true}]}"""))
            r = provider.checkMergeability(pr)
            assertEquals(MergeabilityState.UNKNOWN, r.state)
            assertNull(r.gitConflictFree)

            // 3. FAILED with conflicts
            server.enqueue(MockResponse().setBody("""{"values":[{"type":"git_mergeability_check","status":"FAILED","required":true,"blocking":true,"reason":"conflicts"}]}"""))
            server.enqueue(MockResponse().setBody("""{"values":[{"new":{"path":"src/App.kt"}}]}"""))
            r = provider.checkMergeability(pr)
            assertEquals(MergeabilityState.CONFLICTED, r.state)
            assertEquals(false, r.gitConflictFree)
            assertEquals(listOf("src/App.kt"), r.conflictedPaths)

            // 4. Git clean but blocked by branch rule
            server.enqueue(MockResponse().setBody("""{"values":[
                {"type":"git_mergeability_check","status":"PASSED","required":true,"blocking":false,"reason":"clean"},
                {"type":"standard_merge_check","status":"FAILED","required":true,"blocking":true}
            ]}"""))
            r = provider.checkMergeability(pr)
            assertEquals(MergeabilityState.BLOCKED, r.state)
            assertEquals(true, r.gitConflictFree)
            assertTrue(r.blockers.isNotEmpty())

            // 5. Git clean and no blockers -> READY
            server.enqueue(MockResponse().setBody("""{"values":[{"type":"git_mergeability_check","status":"PASSED","required":true,"blocking":false,"reason":"clean"}]}"""))
            r = provider.checkMergeability(pr)
            assertEquals(MergeabilityState.READY, r.state)
            assertEquals(true, r.gitConflictFree)
        }
    }

    @Test
    fun `bitbucket async merge 202 polls task-status and only confirms after PR MERGED`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            val pr = com.prworkspace.app.core.model.PullRequestSummary(
                id = "7", repositoryId = "acme/r1", repositoryFullName = "acme/r1", number = 7,
                title = "t", authorId = "{other}", authorLogin = "o", sourceBranch = "feat", targetBranch = "main",
                sourceSha = "headsha123", createdAt = 1, updatedAt = 2, htmlUrl = "https://bitbucket.org/acme/r1/pull-requests/7",
            )
            val taskUrl = server.url("/2.0/repositories/acme/r1/pullrequests/7/merge/task-status/task99").toString()

            server.enqueue(
                MockResponse().setResponseCode(202)
                    .setHeader("Location", taskUrl)
            )
            val mergeResult = provider.merge(pr, MergeStrategy.SQUASH, "Custom msg", closeSourceBranch = true)
            assertEquals(MergeStatus.ASYNC_PENDING, mergeResult.status)
            assertEquals(taskUrl, mergeResult.taskUrl)

            val postReq = server.takeRequest()
            assertEquals("POST", postReq.method)
            val bodyStr = postReq.body.readUtf8()
            assertTrue(bodyStr.contains("\"merge_strategy\":\"squash\""))
            assertTrue(bodyStr.contains("\"close_source_branch\":true"))
            assertTrue(bodyStr.contains("Custom msg"))

            // Poll 1: task pending
            server.enqueue(MockResponse().setBody("""{"task_id":"task99","status":"PENDING"}"""))
            val poll1 = provider.pollMergeTask(pr, taskUrl)
            assertTrue(poll1 is OperationState.Running)

            // Poll 2: task returns PR with state MERGED -> triggers confirmation GET /pullrequests/7 which returns MERGED
            server.enqueue(MockResponse().setBody("""{"id":7,"state":"MERGED","title":"t"}"""))
            server.enqueue(MockResponse().setBody("""{"id":7,"state":"MERGED","title":"t","author":{"uuid":"{other}"},"source":{"branch":{"name":"feat"}},"destination":{"branch":{"name":"main"},"repository":{"full_name":"acme/r1"}}}"""))
            val poll2 = provider.pollMergeTask(pr, taskUrl)
            assertTrue(poll2 is OperationState.Success)

            // Refuses polling non-allowlisted host URL
            val badPoll = provider.pollMergeTask(pr, "https://evil.example.com/task/1")
            assertTrue(badPoll is OperationState.PermissionError)
        }
    }

    @Test
    fun `bitbucket merge task status response mapping covers 409 403 400`() {
        assertTrue(BitbucketProvider.evaluateMergeTaskResponse(202, null) is OperationState.Running)
        assertTrue(BitbucketProvider.evaluateMergeTaskResponse(200, "{\"state\":\"PENDING\"}") is OperationState.Running)
        assertTrue(BitbucketProvider.evaluateMergeTaskResponse(409, "{}") is OperationState.StaleHead)
        assertTrue(BitbucketProvider.evaluateMergeTaskResponse(403, "{}") is OperationState.PermissionError)
        assertTrue(BitbucketProvider.evaluateMergeTaskResponse(400, "{\"error\":{\"message\":\"queue left\"}}") is OperationState.RetryableError)
    }

    private fun bbTestPr(
        sourceSha: String? = "deadbeef01",
        targetSha: String? = "cafebabe02",
        sourceBranch: String = "feat",
        targetBranch: String = "main",
    ) = com.prworkspace.app.core.model.PullRequestSummary(
        id = "3", repositoryId = "acme/r1", repositoryFullName = "acme/r1", number = 3,
        title = "t", authorId = "{other}", authorLogin = "o", sourceBranch = sourceBranch, targetBranch = targetBranch,
        sourceSha = sourceSha, targetSha = targetSha, createdAt = 1, updatedAt = 2,
        htmlUrl = "https://bitbucket.org/acme/r1/pull-requests/3",
    )

    @Test
    fun `bitbucket per-path diff uses PR diff endpoint matching diffstat files`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            val diffBody = "diff --git a/src/a.txt b/src/a.txt\n--- a/src/a.txt\n+++ b/src/a.txt\n@@ -1,1 +1,2 @@\n ctx\n+added\n"
            server.enqueue(MockResponse().setBody(diffBody))

            val file = com.prworkspace.app.core.model.ChangedFile(path = "src/a.txt", status = com.prworkspace.app.core.model.FileChangeStatus.MODIFIED)
            val state = provider.loadFileDiff(bbTestPr(), file, com.prworkspace.app.domain.pr.SessionDiffBudget(), com.prworkspace.app.domain.pr.DiffBudgetConfig())
            assertTrue(state is com.prworkspace.app.core.model.FileDiffState.Loaded)
            assertEquals(1, (state as com.prworkspace.app.core.model.FileDiffState.Loaded).lines.count { it.kind == com.prworkspace.app.core.model.DiffLineKind.ADDITION })
            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/2.0/repositories/acme/r1/pullrequests/3/diff"))
            assertEquals("src/a.txt", req.requestUrl!!.queryParameter("path"))
        }
    }

    @Test
    fun `bitbucket file diff falls back to source-dot-dot-target topic diff when PR diff misses file`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody(""))
            val fallbackBody = "diff --git a/src/a.txt b/src/a.txt\n--- a/src/a.txt\n+++ b/src/a.txt\n@@ -1,1 +1,2 @@\n ctx\n+fallback\n"
            server.enqueue(MockResponse().setBody(fallbackBody))

            val file = com.prworkspace.app.core.model.ChangedFile(path = "src/a.txt", status = com.prworkspace.app.core.model.FileChangeStatus.MODIFIED)
            val state = provider.loadFileDiff(bbTestPr(), file, com.prworkspace.app.domain.pr.SessionDiffBudget(), com.prworkspace.app.domain.pr.DiffBudgetConfig())
            assertTrue("Expected Loaded but got $state", state is com.prworkspace.app.core.model.FileDiffState.Loaded)
            val first = server.takeRequest()
            assertTrue(first.path!!.startsWith("/2.0/repositories/acme/r1/pullrequests/3/diff"))
            val second = server.takeRequest()
            // Bitbucket revspec is <source>..<target> (first = source), NOT git diff order.
            assertTrue(second.requestUrl!!.encodedPath.startsWith("/2.0/repositories/acme/r1/diff/deadbeef01..cafebabe02"))
            assertEquals("true", second.requestUrl!!.queryParameter("topic"))
            assertEquals("src/a.txt", second.requestUrl!!.queryParameter("path"))
        }
    }

    @Test
    fun `bitbucket file diff fallback URL-encodes slashes in branch names`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setResponseCode(404))
            val fallbackBody = "diff --git a/src/a.txt b/src/a.txt\n--- a/src/a.txt\n+++ b/src/a.txt\n@@ -1,1 +1,2 @@\n ctx\n+x\n"
            server.enqueue(MockResponse().setBody(fallbackBody))

            val file = com.prworkspace.app.core.model.ChangedFile(path = "src/a.txt", status = com.prworkspace.app.core.model.FileChangeStatus.MODIFIED)
            val state = provider.loadFileDiff(
                bbTestPr(sourceSha = null, targetSha = null, sourceBranch = "feature/foo", targetBranch = "main"),
                file, com.prworkspace.app.domain.pr.SessionDiffBudget(), com.prworkspace.app.domain.pr.DiffBudgetConfig(),
            )
            assertTrue("Expected Loaded but got $state", state is com.prworkspace.app.core.model.FileDiffState.Loaded)
            server.takeRequest()
            val second = server.takeRequest()
            assertTrue("Encoded slash expected in spec segment: ${second.path}", second.requestUrl!!.encodedPath.contains("feature%2Ffoo..main"))
        }
    }

    @Test
    fun `diff parser handles missing diff-git headers, deleted files, renames, and quoted paths`() {
        fun parse(body: String, target: String, prev: String? = null): com.prworkspace.app.core.model.FileDiffState =
            com.prworkspace.app.domain.pr.DiffEngine.parseFilePatch(
                input = body.byteInputStream(), targetPath = target, previousPath = prev,
            )

        // Header-only unified diff without diff --git lines (some Bitbucket endpoints omit them).
        val noDiffGit = parse("--- a/src/a.txt\n+++ b/src/a.txt\n@@ -1,1 +1,2 @@\n ctx\n+added\n", "src/a.txt")
        assertTrue(noDiffGit is com.prworkspace.app.core.model.FileDiffState.Loaded)
        assertEquals(3, (noDiffGit as com.prworkspace.app.core.model.FileDiffState.Loaded).lines.size)

        // Deleted file has +++ /dev/null and must match via --- a/... (and diff --git).
        val deleted = parse("diff --git a/old.txt b/old.txt\ndeleted file mode 100644\n--- a/old.txt\n+++ /dev/null\n@@ -1,1 +0,0 @@\n-bye\n", "old.txt")
        assertTrue(deleted is com.prworkspace.app.core.model.FileDiffState.Loaded)
        assertEquals(1, (deleted as com.prworkspace.app.core.model.FileDiffState.Loaded).lines.count { it.kind == com.prworkspace.app.core.model.DiffLineKind.DELETION })

        // Renamed file matched by previousPath.
        val renamed = parse("diff --git a/old/name.kt b/new/name.kt\n--- a/old/name.kt\n+++ b/new/name.kt\n@@ -1,1 +1,1 @@\n-old\n+new\n", "other.kt", prev = "old/name.kt")
        assertTrue(renamed is com.prworkspace.app.core.model.FileDiffState.Loaded)

        // Quoted path with spaces in diff --git header.
        val spaced = parse("diff --git \"a/docs/my file.md\" \"b/docs/my file.md\"\n--- \"a/docs/my file.md\"\n+++ \"b/docs/my file.md\"\n@@ -1,1 +1,2 @@\n hi\n+there\n", "docs/my file.md")
        assertTrue("Expected quoted space path to match, got $spaced", spaced is com.prworkspace.app.core.model.FileDiffState.Loaded)
    }

    @Test
    fun `bitbucket compareBranches uses source-dot-dot-target revspec with topic=true`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("{\"name\":\"main\",\"target\":{\"hash\":\"cafebabe02\"}}"))
            server.enqueue(MockResponse().setBody("{\"name\":\"feat\",\"target\":{\"hash\":\"deadbeef01\"}}"))
            server.enqueue(MockResponse().setBody("{\"size\":1,\"values\":[{\"status\":\"modified\",\"lines_added\":1,\"lines_removed\":0,\"new\":{\"path\":\"src/a.txt\"}}]}"))
            server.enqueue(MockResponse().setBody("{\"size\":2,\"values\":[{\"hash\":\"h1\",\"message\":\"m1\",\"date\":\"2024-01-01T00:00:00Z\"}]}"))
            server.enqueue(MockResponse().setBody("{\"size\":0,\"values\":[]}"))

            val res = provider.compareBranches("acme/r1", "main", "feat")
            assertEquals(1, res.files.size)
            server.takeRequest()
            server.takeRequest()
            val diffstatReq = server.takeRequest()
            assertTrue(diffstatReq.requestUrl!!.encodedPath.startsWith("/2.0/repositories/acme/r1/diffstat/deadbeef01..cafebabe02"))
            assertEquals("true", diffstatReq.requestUrl!!.queryParameter("topic"))
        }
    }

    @Test
    fun `bitbucket listAllOpenPullRequests returns PRs without reviewer filter`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("{\"size\":2,\"page\":1,\"pagelen\":50,\"values\":[{\"name\":\"r1\",\"slug\":\"r1\",\"full_name\":\"acme/r1\"},{\"name\":\"r2\",\"slug\":\"r2\",\"full_name\":\"acme/r2\"}]}"))
            server.enqueue(MockResponse().setBody("{\"size\":1,\"values\":[{\"id\":31,\"title\":\"Other person PR 31\",\"state\":\"OPEN\",\"author\":{\"uuid\":\"{u-other}\",\"display_name\":\"Other\"},\"source\":{\"branch\":{\"name\":\"feat-31\"}},\"destination\":{\"branch\":{\"name\":\"main\"},\"repository\":{\"full_name\":\"acme/r1\"}}}]}"))
            server.enqueue(MockResponse().setBody("{\"size\":1,\"values\":[{\"id\":32,\"title\":\"Other person PR 32\",\"state\":\"OPEN\",\"author\":{\"uuid\":\"{u-other2}\",\"display_name\":\"Other2\"},\"source\":{\"branch\":{\"name\":\"feat-32\"}},\"destination\":{\"branch\":{\"name\":\"main\"},\"repository\":{\"full_name\":\"acme/r2\"}}}]}"))

            val page = provider.listAllOpenPullRequests(null, 50)
            assertEquals(setOf(31L, 32L), page.items.map { it.number }.toSet())
            assertTrue(page.items.all { !it.reviewStatesLoaded })

            server.takeRequest() // listRepos
            val seenPaths = mutableListOf<String>()
            repeat(server.requestCount - 1) {
                val req = server.takeRequest()
                seenPaths.add(req.path.orEmpty())
                assertTrue(
                    "No reviewer filter q expected: ${req.path}",
                    req.requestUrl!!.queryParameter("q")?.contains("reviewers") != true,
                )
                assertEquals("50", req.requestUrl!!.queryParameter("pagelen"))
            }
            assertTrue(seenPaths.any { it.startsWith("/2.0/repositories/acme/r1/pullrequests") })
            assertTrue(seenPaths.any { it.startsWith("/2.0/repositories/acme/r2/pullrequests") })
        }
    }

    @Test
    fun `bitbucket listAllOpenPullRequests uses pagelen 50 and loads all PR pages per repo`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("{\"size\":1,\"page\":1,\"values\":[{\"name\":\"big\",\"slug\":\"big\",\"full_name\":\"acme/big\"}]}"))
            val page1Prs = (1..50).joinToString(",", "[", "]") { i ->
                """{"id":$i,"title":"PR $i","state":"OPEN","author":{"uuid":"{u$i}","display_name":"Dev$i"},"destination":{"repository":{"full_name":"acme/big"},"branch":{"name":"main"}}}"""
            }
            val page2Prs = (51..75).joinToString(",", "[", "]") { i ->
                """{"id":$i,"title":"PR $i","state":"OPEN","author":{"uuid":"{u$i}","display_name":"Dev$i"},"destination":{"repository":{"full_name":"acme/big"},"branch":{"name":"main"}}}"""
            }
            server.enqueue(MockResponse().setBody("""{"size":75,"page":1,"pagelen":50,"next":"https://api.bitbucket.org/2.0/repositories/acme/big/pullrequests?page=2","values":$page1Prs}"""))
            server.enqueue(MockResponse().setBody("""{"size":75,"page":2,"pagelen":50,"values":$page2Prs}"""))

            val result = provider.listAllOpenPullRequests(null, 50)
            assertEquals(75, result.items.size)
            assertEquals(75, result.items.map { it.number }.toSet().size)
            assertFalse(result.hasNext)

            server.takeRequest() // listRepos
            val r1 = server.takeRequest()
            val r2 = server.takeRequest()
            assertEquals("50", r1.requestUrl!!.queryParameter("pagelen"))
            assertEquals("1", r1.requestUrl!!.queryParameter("page"))
            assertEquals("50", r2.requestUrl!!.queryParameter("pagelen"))
            assertEquals("2", r2.requestUrl!!.queryParameter("page"))
        }
    }

    @Test
    fun `bitbucket listAllOpenPullRequests throws when all repos fail instead of returning silent empty`() = runBlocking {
        MockWebServer().use { server ->
            val (provider, _) = bbSetup(server)
            server.enqueue(MockResponse().setBody("{\"size\":1,\"values\":[{\"name\":\"r1\",\"slug\":\"r1\",\"full_name\":\"acme/r1\"}]}"))
            server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"Invalid pagelen\"}}"))

            var thrown: Throwable? = null
            try {
                provider.listAllOpenPullRequests(null, 50)
            } catch (e: Throwable) {
                thrown = e
            }
            assertTrue("Expected exception when all repos failed, got silent success", thrown != null)
        }
    }

    private fun gqlSearchBody(numbers: List<Long>, hasNext: Boolean, endCursor: String, repo: String = "FinOrg/repo1"): String {
        val nodes = numbers.joinToString(",", "[", "]") { n ->
            """{"number":$n,"title":"Open PR $n","body":null,"isDraft":false,"state":"OPEN","createdAt":"2026-12-20T10:00:00Z","updatedAt":"2026-12-26T10:00:00Z","url":"https://github.com/$repo/pull/$n","headRefName":"feat$n","baseRefName":"main","headRefOid":"h$n","baseRefOid":"b1","author":{"login":"colleague$n","databaseId":$n},"repository":{"nameWithOwner":"$repo"},"assignees":{"nodes":[]},"reviewRequests":{"nodes":[]},"reviews":{"nodes":[]}}"""
        }
        val pageInfo = """{"hasNextPage":$hasNext,"endCursor":"$endCursor"}"""
        return """{"data":{"search":{"issueCount":${numbers.size},"pageInfo":$pageInfo,"nodes":$nodes}}}"""
    }

    @Test
    fun `github listAllOpenPullRequests finds PRs via owner search when per-repo pulls return 404`() = runBlocking {
        MockWebServer().use { server ->
            val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/user" -> MockResponse().setBody("""{"id":5,"login":"me"}""")
                        path == "/user/orgs" -> MockResponse().setBody("""[{"login":"FinOrg"}]""")
                        path == "/user/repos" -> MockResponse().setBody("""[{"id":1,"name":"repo1","full_name":"FinOrg/repo1","owner":{"id":77,"login":"FinOrg"},"archived":false}]""")
                        path == "/graphql" -> {
                            bodies.add(request.body.readUtf8())
                            MockResponse().setBody(gqlSearchBody(listOf(7L, 8L), hasNext = false, endCursor = "cEnd"))
                        }
                        path.endsWith("/pulls") -> MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val provider = ghSetup(server, useGraphQl = true)
            val page = provider.listAllOpenPullRequests(null, 50)
            assertEquals(setOf(7L, 8L), page.items.map { it.number }.toSet())
            assertFalse(page.hasNext)
            assertTrue(page.items.all { !it.reviewStatesLoaded && it.repositoryFullName == "FinOrg/repo1" })
            assertTrue(bodies.isNotEmpty())
            val parsed = bodies.map { com.prworkspace.app.data.remote.AppJson.parseToJsonElement(it).jsonObject }
            val queryTexts = parsed.map { it["query"]!!.jsonPrimitive.content }
            assertTrue(queryTexts.isNotEmpty())
            assertTrue(queryTexts.none { Regex("""\bviewer\b""").containsMatchIn(it) })
            val qVars = parsed.mapNotNull { (it["variables"] as? JsonObject)?.get("q")?.jsonPrimitive?.content }
            assertTrue(qVars.any { it.contains("user:FinOrg") })
        }
    }

    @Test
    fun `github listAllOpenPullRequests paginates search cursor without rescanning completed repo track`() = runBlocking {
        MockWebServer().use { server ->
            val repoListCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val gqlCalls = java.util.Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/user" -> MockResponse().setBody("""{"id":5,"login":"me"}""")
                        path == "/user/orgs" -> MockResponse().setBody("[]")
                        path == "/user/repos" -> {
                            repoListCalls.incrementAndGet()
                            MockResponse().setBody("""[{"id":1,"name":"repo1","full_name":"me/repo1","owner":{"id":5,"login":"me"},"archived":false}]""")
                        }
                        path == "/graphql" -> {
                            val body = request.body.readUtf8()
                            gqlCalls.add(body)
                            if (body.contains("c1")) {
                                MockResponse().setBody(gqlSearchBody(listOf(2L), hasNext = false, endCursor = "c2", repo = "me/repo1"))
                            } else {
                                MockResponse().setBody(gqlSearchBody(listOf(1L), hasNext = true, endCursor = "c1", repo = "me/repo1"))
                            }
                        }
                        path.endsWith("/pulls") -> MockResponse().setBody("[]")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val provider = ghSetup(server, useGraphQl = true)
            val p1 = provider.listAllOpenPullRequests(null, 50)
            assertEquals(listOf(1L), p1.items.map { it.number })
            assertTrue(p1.hasNext)
            assertTrue(p1.nextCursor!!.contains("c1"))

            val p2 = provider.listAllOpenPullRequests(p1.nextCursor, 50)
            assertEquals(listOf(2L), p2.items.map { it.number })
            assertFalse(p2.hasNext)

            assertEquals(2, gqlCalls.size)
            assertEquals(1, repoListCalls.get()) // repo track finished after page 1 (<100 repos) and was NOT re-scanned
        }
    }

    @Test
    fun `github listAllOpenPullRequests uses REST search when GraphQL disabled even if user-repos empty`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when {
                        path == "/user" -> MockResponse().setBody("""{"id":5,"login":"me"}""")
                        path == "/user/orgs" -> MockResponse().setBody("""[{"login":"OrgA"}]""")
                        path == "/user/repos" -> MockResponse().setBody("[]")
                        path == "/search/issues" -> MockResponse().setBody("""{"total_count":1,"incomplete_results":false,"items":[{"id":700,"number":12,"title":"Rest search PR","state":"open","user":{"id":88,"login":"zoe"},"repository_url":"https://api.github.com/repos/OrgA/app","html_url":"https://github.com/OrgA/app/pull/12","created_at":"2026-12-20T10:00:00Z","updated_at":"2026-12-26T10:00:00Z"}]}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val provider = ghSetup(server, useGraphQl = false)
            val page = provider.listAllOpenPullRequests(null, 50)
            assertEquals(1, page.items.size)
            assertEquals(12L, page.items.first().number)
            assertEquals("OrgA/app", page.items.first().repositoryFullName)
            assertEquals("Rest search PR", page.items.first().title)
        }
    }

    // ---- GitHub tests ----

    @Test
    fun `github GraphQL search normalizes reviewer identity and superseded reviews`() = runBlocking {
        MockWebServer().use { server ->
            val provider = ghSetup(server, useGraphQl = true)
            val body = """
            {
              "data": {
                "search": {
                  "issueCount": 2,
                  "pageInfo": {"hasNextPage": false, "endCursor": "end1"},
                  "nodes": [
                    {
                      "number": 101, "title": "CR active", "body": "desc", "isDraft": false, "state": "OPEN", "mergeable": "CONFLICTING",
                      "createdAt": "2026-12-20T10:00:00Z", "updatedAt": "2026-12-26T10:00:00Z", "url": "https://github.com/octo/repo/pull/101",
                      "headRefName": "feat1", "baseRefName": "main", "headRefOid": "sha1", "baseRefOid": "base1",
                      "author": {"login": "me", "databaseId": 555, "avatarUrl": "https://avatars/555"},
                      "repository": {"nameWithOwner": "octo/repo", "url": "https://github.com/octo/repo"},
                      "assignees": {"nodes": []},
                      "reviewRequests": {"nodes": [{"requestedReviewer": {"databaseId": 777}}]},
                      "reviews": {"nodes": [{"id": "R1", "state": "CHANGES_REQUESTED", "submittedAt": "2026-12-25T10:00:00Z", "author": {"login": "rev1", "databaseId": 777}}]}
                    },
                    {
                      "number": 102, "title": "Resolved CR", "body": null, "isDraft": false, "state": "OPEN", "mergeable": "MERGEABLE",
                      "createdAt": "2026-12-20T10:00:00Z", "updatedAt": "2026-12-26T11:00:00Z", "url": "https://github.com/octo/repo/pull/102",
                      "headRefName": "feat2", "baseRefName": "main", "headRefOid": "sha2", "baseRefOid": "base1",
                      "author": {"login": "me", "databaseId": 555},
                      "repository": {"nameWithOwner": "octo/repo"},
                      "assignees": {"nodes": []},
                      "reviewRequests": {"nodes": []},
                      "reviews": {"nodes": [
                        {"id": "R2", "state": "CHANGES_REQUESTED", "submittedAt": "2026-12-25T10:00:00Z", "author": {"login": "rev2", "databaseId": 888}},
                        {"id": "R3", "state": "APPROVED", "submittedAt": "2026-12-26T09:00:00Z", "author": {"login": "rev2", "databaseId": 888}}
                      ]}
                    }
                  ]
                }
              }
            }
            """.trimIndent()
            server.enqueue(MockResponse().setBody(body))

            val page = provider.listAuthoredPullRequests(null, 50)
            assertEquals(2, page.items.size)
            val first = page.items.first { it.number == 101L }
            val second = page.items.first { it.number == 102L }
            assertEquals("555", first.authorId)
            assertEquals(setOf("777"), first.requestedChangeReviewerIds)
            assertEquals(MergeabilityState.CONFLICTED, first.mergeability)
            assertTrue(second.requestedChangeReviewerIds.isEmpty())
            assertEquals(MergeabilityState.READY, second.mergeability)
            assertEquals("octo/repo", first.repositoryFullName)

            val req = server.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("/graphql", req.path)
            assertEquals("Bearer ghp_testtoken1234567890", req.getHeader("Authorization"))
            val sentBody = req.body.readUtf8()
            assertTrue(sentBody.contains("author:@me"))
            assertFalse(sentBody.contains("Bearer"))
        }
    }

    @Test
    fun `github REST fallback authored queue skips blocking review calls and merge state works`() = runBlocking {
        MockWebServer().use { server ->
            val provider = ghSetup(server, useGraphQl = false)
            server.enqueue(
                MockResponse().setBody(
                    """{"total_count":1,"incomplete_results":false,"items":[{"id":1001,"number":50,"title":"REST PR","state":"open","user":{"id":555,"login":"me"},"repository_url":"https://api.github.com/repos/octo/r","updated_at":"2026-12-26T10:00:00Z","created_at":"2026-12-26T09:00:00Z","html_url":"https://github.com/octo/r/pull/50"}]}"""
                )
            )
            // Hydration via getPullRequest (pull + reviews + status)
            server.enqueue(
                MockResponse().setBody(
                    """{"id":1001,"number":50,"title":"REST PR","state":"open","draft":false,"user":{"id":555,"login":"me"},"head":{"ref":"f","sha":"h1"},"base":{"ref":"main","sha":"b1","repo":{"id":1,"name":"r","full_name":"octo/r"}},"assignees":[],"requested_reviewers":[],"mergeable":true,"mergeable_state":"clean","html_url":"https://github.com/octo/r/pull/50","updated_at":"2026-12-26T10:00:00Z","created_at":"2026-12-26T09:00:00Z"}"""
                )
            )
            server.enqueue(MockResponse().setBody("[]")) // reviews
            server.enqueue(MockResponse().setBody("""{"state":"success","total_count":1,"statuses":[{"state":"success"}]}""")) // combined status

            val page = provider.listAuthoredPullRequests(null, 50)
            assertEquals(1, page.items.size)
            assertFalse("REST hydration without blocking reviews marks reviewStatesLoaded false", page.items.first().reviewStatesLoaded)
            assertTrue(page.items.first().checkSummary?.state == com.prworkspace.app.core.model.CheckState.SUCCESS)
        }
    }

    @Test
    fun `github inline comment uses commit_id line side and general comment uses issues endpoint`() = runBlocking {
        MockWebServer().use { server ->
            val provider = ghSetup(server)
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(
                    """{"id":900,"user":{"id":555,"login":"me"},"body":"Nice line","path":"src/Main.kt","line":12,"side":"RIGHT","created_at":"2026-12-26T10:00:00Z","updated_at":"2026-12-26T10:00:00Z"}"""
                )
            )
            val comment = provider.addInlineComment(PrKey("octo/r", 5), InlineTarget("src/Main.kt", 12, InlineSide.NEW, 10), "Nice line", "headsha99")
            assertEquals("900", comment.id)
            val req = server.takeRequest()
            assertEquals("/repos/octo/r/pulls/5/comments", req.path)
            val body = req.body.readUtf8()
            assertTrue(body.contains("\"commit_id\":\"headsha99\""))
            assertTrue(body.contains("\"line\":12"))
            assertTrue(body.contains("\"side\":\"RIGHT\""))

            // Deletion side maps to LEFT
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(
                    """{"id":901,"user":{"id":555,"login":"me"},"body":"Removed","path":"src/Main.kt","line":null,"original_line":4,"side":"LEFT","created_at":"2026-12-26T10:00:00Z"}"""
                )
            )
            provider.addInlineComment(PrKey("octo/r", 5), InlineTarget("src/Main.kt", 4, InlineSide.OLD), "Removed", "headsha99")
            val reqLeft = server.takeRequest().body.readUtf8()
            assertTrue(reqLeft.contains("\"side\":\"LEFT\""))
            assertTrue(reqLeft.contains("\"line\":4"))

            // General comment
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(
                    """{"id":902,"user":{"id":555,"login":"me"},"body":"General","created_at":"2026-12-26T10:00:00Z"}"""
                )
            )
            provider.addGeneralComment(PrKey("octo/r", 5), "General")
            assertEquals("/repos/octo/r/issues/5/comments", server.takeRequest().path)
        }
    }

    @Test
    fun `github changed files pagination enforces 3000 file cap with explicit truncation state`() = runBlocking {
        MockWebServer().use { server ->
            val provider = ghSetup(server)
            fun filesPageJson(count: Int) = "[" + (0 until count).joinToString(",") { i ->
                """{"sha":"s$i","filename":"file_$i.kt","status":"modified","additions":1,"deletions":0,"patch":"@@ -1 +1 @@\n-a\n+b"}"""
            } + "]"

            server.enqueue(MockResponse().setBody(filesPageJson(100)))
            val p1 = provider.getChangedFilesPage(PrKey("octo/r", 1), page = 1)
            assertEquals(100, p1.files.size)
            assertTrue(p1.hasNext)
            assertFalse(p1.isListTruncatedByProvider)

            server.enqueue(MockResponse().setBody(filesPageJson(42)))
            val p2 = provider.getChangedFilesPage(PrKey("octo/r", 1), page = 2, previousLoadedCount = 100)
            assertFalse(p2.hasNext)
            assertFalse(p2.isListTruncatedByProvider)

            server.enqueue(MockResponse().setBody(filesPageJson(100)))
            val p30 = provider.getChangedFilesPage(PrKey("octo/r", 1), page = 30, previousLoadedCount = 2900)
            assertFalse(p30.hasNext)
            assertTrue(p30.isListTruncatedByProvider)
            assertTrue(p30.providerLimitNote!!.contains("3,000"))
        }
    }

    @Test
    fun `github merge sends expected head SHA and handles stale head and publish draft GraphQL`() = runBlocking {
        MockWebServer().use { server ->
            val provider = ghSetup(server)
            val pr = com.prworkspace.app.core.model.PullRequestSummary(
                id = "11", repositoryId = "octo/r", repositoryFullName = "octo/r", number = 11,
                title = "Merge me", authorId = "999", authorLogin = "author", sourceBranch = "feat", targetBranch = "main",
                sourceSha = "expectedHeadSha", createdAt = 1, updatedAt = 2, htmlUrl = "https://github.com/octo/r/pull/11",
            )

            server.enqueue(MockResponse().setBody("""{"merged":true,"sha":"mergecommit1","message":"Pull Request successfully merged"}"""))
            val m1 = provider.merge(pr, MergeStrategy.SQUASH, "Squashed!", false)
            assertEquals(MergeStatus.MERGED, m1.status)
            val mergeReq = server.takeRequest()
            assertEquals("PUT", mergeReq.method)
            assertEquals("/repos/octo/r/pulls/11/merge", mergeReq.path)
            val mb = mergeReq.body.readUtf8()
            assertTrue(mb.contains("\"merge_method\":\"squash\""))
            assertTrue(mb.contains("\"sha\":\"expectedHeadSha\""))

            // Stale head conflict on GitHub merge -> ConflictException mapped to StaleHead
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"message":"Head branch was modified. Review and try the merge again."}"""))
            try {
                provider.merge(pr, MergeStrategy.MERGE_COMMIT, null, false)
                throw AssertionError("Expected ConflictException")
            } catch (e: ProviderException.ConflictException) {
                assertTrue(e.toOperationState(isMutation = true) is OperationState.StaleHead)
            }
            server.takeRequest() // drain 409 merge request from MockWebServer queue

            // Publish draft: fresh getPull -> node_id, then GraphQL markPullRequestReadyForReview, then getPull + reviews + status
            server.enqueue(MockResponse().setBody("""{"id":99,"number":11,"node_id":"PR_kwDO123","title":"Merge me","state":"open","draft":true,"user":{"id":999,"login":"author"},"head":{"ref":"feat","sha":"expectedHeadSha"},"base":{"ref":"main","sha":"b1"},"html_url":"https://github.com/octo/r/pull/11"}"""))
            server.enqueue(MockResponse().setBody("""{"data":{"markPullRequestReadyForReview":{"pullRequest":{"id":"PR_kwDO123","isDraft":false}}}}"""))
            server.enqueue(MockResponse().setBody("""{"id":99,"number":11,"node_id":"PR_kwDO123","title":"Merge me","state":"open","draft":false,"user":{"id":999,"login":"author"},"head":{"ref":"feat","sha":"expectedHeadSha"},"base":{"ref":"main","sha":"b1"},"html_url":"https://github.com/octo/r/pull/11"}"""))
            server.enqueue(MockResponse().setBody("[]")) // reviews
            val published = provider.publishPullRequest(pr)
            assertFalse(published.isDraft)
            server.takeRequest() // getPull
            val gqlReq = server.takeRequest()
            assertEquals("/graphql", gqlReq.path)
            assertTrue(gqlReq.body.readUtf8().contains("markPullRequestReadyForReview"))
        }
    }

    @Test
    fun `PrSummaryMerger preserves cached review attention only when fresh lacks review data`() {
        val cached = com.prworkspace.app.core.model.PullRequestSummary(
            id = "1", repositoryId = "o/r", repositoryFullName = "o/r", number = 1, title = "T",
            authorId = "me", authorLogin = "me", sourceBranch = "s", targetBranch = "m",
            requestedChangeReviewerIds = setOf("reviewer1"), reviewStatesLoaded = true,
            createdAt = 1, updatedAt = 1, htmlUrl = "",
        )
        // Fresh list lacks review data -> keep cached CR
        val lightFresh = cached.copy(requestedChangeReviewerIds = emptySet(), reviewStatesLoaded = false, updatedAt = 5)
        val mergedKeep = com.prworkspace.app.domain.pr.PrSummaryMerger.mergeWithCache(lightFresh, cached)
        assertEquals(setOf("reviewer1"), mergedKeep.requestedChangeReviewerIds)

        // Fresh list WITH review data (later approval resolved CR) -> CR cleared!
        val freshWithReview = cached.copy(requestedChangeReviewerIds = emptySet(), reviewStatesLoaded = true, updatedAt = 6)
        val mergedClear = com.prworkspace.app.domain.pr.PrSummaryMerger.mergeWithCache(freshWithReview, cached)
        assertTrue(mergedClear.requestedChangeReviewerIds.isEmpty())
        assertEquals("me", mergedClear.authorId)
    }
}
