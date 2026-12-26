package com.prworkspace.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.data.github.GitHubApi
import com.prworkspace.app.data.github.GitHubProvider
import com.prworkspace.app.data.remote.retrofitConverterFactory
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.SessionDiffBudget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit

/**
 * Runs provider loadFileDiff from Dispatchers.Main ON A REAL ANDROID DEVICE so BlockGuard's
 * NetworkOnMainThreadException protection is active. Proves regression that real user hit.
 */
@RunWith(AndroidJUnit4::class)
class DiffLoadingOnMainInstrumentedTest {

    private fun workspace() = Workspace(
        id = "ws-test", provider = ProviderType.GITHUB, displayName = "GH", providerOwnerOrWorkspace = "",
        accountId = "555", accountDisplayName = "dev", authKind = AuthKind.GITHUB_PAT, createdAt = 1L,
    )

    private fun provider(server: MockWebServer): GitHubProvider {
        val client = OkHttpClient.Builder().build()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/").toString())
            .client(client)
            .addConverterFactory(retrofitConverterFactory())
            .build()
        return GitHubProvider(
            workspace = workspace(),
            api = retrofit.create(GitHubApi::class.java),
            okHttpClient = client,
            clock = Clock { 1_700_000_000_000L },
            baseUrl = server.url("/").toString(),
            allowedHosts = setOf("127.0.0.1", "localhost"),
            allowHttpForTests = true,
            diffCache = null,
            useGraphQl = false,
        )
    }

    private fun pr() = PullRequestSummary(
        id = "1", repositoryId = "octo/r", repositoryFullName = "octo/r", number = 1,
        title = "t", authorId = "999", authorLogin = "author", sourceBranch = "feat", targetBranch = "main",
        sourceSha = "headsha1", targetSha = "basesha1", createdAt = 1, updatedAt = 2,
        htmlUrl = "https://github.com/octo/r/pull/1",
    )

    @Test
    fun loadFileDiffViaInlineFilesPatchRunsFromMainThreadWithoutNetworkOnMainException() = runBlocking {
        MockWebServer().use { server ->
            // JSON files list with patch body starting directly at @@ (GitHub /files format — no diff --git header)
            val patchEscaped = "@@ -1,3 +1,4 @@\\n line one\\n-old line\\n+new line one\\n+new line two\\n context"
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""[{"sha":"s1","filename":"apps/api/src/export.ts","status":"modified","additions":2,"deletions":1,"patch":"$patchEscaped"}]""")
            )

            val file = ChangedFile(
                path = "apps/api/src/export.ts", status = FileChangeStatus.MODIFIED,
                additions = 2, deletions = 1, hasPatch = true,
            )

            val prov = provider(server)
            val state = withContext(Dispatchers.Main) {
                prov.loadFileDiff(pr(), file, SessionDiffBudget(), DiffBudgetConfig())
            }
            assertTrue("Expected Loaded from files patch, got $state", state is FileDiffState.Loaded)
            val loaded = state as FileDiffState.Loaded
            assertTrue(loaded.lines.any { it.text == "new line one" && it.commentable })
            assertTrue(loaded.lines.filter { it.commentable }.all { it.inlineTarget?.path == "apps/api/src/export.ts" })

            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/repos/octo/r/pulls/1/files"))
        }
    }

    @Test
    fun loadFileDiffStreamsFullDiffFallbackFromMainThreadWhenHasPatchFalse() = runBlocking {
        MockWebServer().use { server ->
            val diffBody = """
diff --git a/first.txt b/first.txt
--- a/first.txt
+++ b/first.txt
@@ -1 +1 @@
-a
+b
diff --git a/target.txt b/target.txt
--- a/target.txt
+++ b/target.txt
@@ -5 +5,2 @@
 ctx
+added target
""".trimIndent() + "\n"
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/vnd.github.diff")
                    .setBody(diffBody)
            )
            val file = ChangedFile(path = "target.txt", status = FileChangeStatus.MODIFIED, hasPatch = false)
            val prov = provider(server)
            val state = withContext(Dispatchers.Main) {
                prov.loadFileDiff(pr(), file, SessionDiffBudget(), DiffBudgetConfig())
            }
            assertTrue("Expected Loaded from stream fallback, got $state", state is FileDiffState.Loaded)
            val loaded = state as FileDiffState.Loaded
            assertTrue(loaded.lines.any { it.text == "added target" && it.newLineNumber == 6 && it.commentable })
            val req = server.takeRequest()
            assertEquals("application/vnd.github.diff", req.getHeader("Accept"))
        }
    }

    @Test
    fun filesApiFailureFallsBackToDiffStreamAutomatically() = runBlocking {
        MockWebServer().use { server ->
            // First /files lookup fails 500 -> fallback diff stream succeeds
            server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))
            server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/vnd.github.diff")
                    .setBody("diff --git a/a.ts b/a.ts\n--- a/a.ts\n+++ b/a.ts\n@@ -1 +1 @@\n-x\n+y\n")
            )
            val file = ChangedFile(path = "a.ts", status = FileChangeStatus.MODIFIED, hasPatch = true)
            val prov = provider(server)
            val state = withContext(Dispatchers.Main) {
                prov.loadFileDiff(pr(), file, SessionDiffBudget(), DiffBudgetConfig())
            }
            assertTrue("Expected Loaded after fallback, got $state", state is FileDiffState.Loaded)
        }
    }
}
