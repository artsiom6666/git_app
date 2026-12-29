package com.prworkspace.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.common.Clock
import com.prworkspace.app.core.common.OperationState
import com.prworkspace.app.core.model.AccountInfo
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.BranchInfo
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.CompareResult
import com.prworkspace.app.core.model.CreatePrInput
import com.prworkspace.app.core.model.CreatedDraft
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineTarget
import com.prworkspace.app.core.model.MergeResultInfo
import com.prworkspace.app.core.model.MergeStrategy
import com.prworkspace.app.core.model.MergeabilityResult
import com.prworkspace.app.core.model.PrKey
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Repository
import com.prworkspace.app.core.model.ReviewEvent
import com.prworkspace.app.core.model.ReviewerCandidate
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.security.TokenCipher
import com.prworkspace.app.core.security.TokenVault
import com.prworkspace.app.data.local.CommentEntity
import com.prworkspace.app.data.local.PrWorkspaceDatabase
import com.prworkspace.app.data.local.toDomain
import com.prworkspace.app.data.local.toEntity
import com.prworkspace.app.data.remote.DiffDiskCache
import com.prworkspace.app.data.remote.ProviderSessionManager
import com.prworkspace.app.data.repository.PrRepository
import com.prworkspace.app.data.repository.WorkspaceRepository
import com.prworkspace.app.domain.pr.DiffBudgetConfig
import com.prworkspace.app.domain.pr.FileListPage
import com.prworkspace.app.domain.pr.GitHostingProvider
import com.prworkspace.app.domain.pr.PageResult
import com.prworkspace.app.domain.pr.PrActionUseCases
import com.prworkspace.app.domain.pr.SessionDiffBudget
import com.prworkspace.app.domain.pr.UpdateBranchResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PrSyncDeferralAndCloseInstrumentedTest {
    private lateinit var db: PrWorkspaceDatabase
    private val fixedClock = Clock { 1_700_000_000_000L }
    private val ws = Workspace(
        id = "ws-sync-defer", provider = ProviderType.BITBUCKET, displayName = "BB",
        providerOwnerOrWorkspace = "pqw", accountId = "{me}", accountDisplayName = "Me",
        authKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN, bitbucketEmail = "me@example.com", createdAt = 1L,
    )

    private class FakeProvider(
        override val workspaceId: String,
    ) : GitHostingProvider {
        override val providerType: ProviderType = ProviderType.BITBUCKET
        val allOpenListCalls = AtomicInteger(0)
        val allOpenCountCalls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)
        var failComments = false
        var allOpenPr: PullRequestSummary = samplePr(101, "Other repo open PR")

        override suspend fun validateWorkspace() = AccountInfo("1", "me", "Me")
        override suspend fun listRepositories(page: Int, perPage: Int) = PageResult<Repository>(emptyList(), false)
        override suspend fun listAssignedPullRequests(cursor: String?, pageSize: Int) =
            PageResult(listOf(samplePr(7, "Assigned")), hasNext = false)
        override suspend fun listAuthoredPullRequests(cursor: String?, pageSize: Int) =
            PageResult(listOf(samplePr(8, "Authored")), hasNext = false)
        override suspend fun listAllOpenPullRequests(cursor: String?, pageSize: Int): PageResult<PullRequestSummary> {
            allOpenListCalls.incrementAndGet()
            return PageResult(listOf(allOpenPr), hasNext = false, nextCursor = null)
        }
        override suspend fun countAllOpenPullRequests(): Int? {
            allOpenCountCalls.incrementAndGet()
            return 137
        }
        override suspend fun enrichReviewStates(prs: List<PullRequestSummary>) = prs
        override suspend fun getPullRequest(prKey: PrKey): PullRequestSummary =
            samplePr(prKey.number, "PR ${prKey.number}").copy(state = if (cancelCalls.get() > 0) PrState.DECLINED else PrState.OPEN)
        override suspend fun getCapabilities(pr: PullRequestSummary) = ProviderCapabilities(
            canMerge = true, canSquash = true, canUpdateBranchInApp = false,
            canRequestChanges = true, supportsInlineComments = true,
        )
        override suspend fun getComments(prKey: PrKey): List<Comment> = emptyList()
        override suspend fun getInlineComments(prKey: PrKey): List<Comment> = emptyList()
        override suspend fun getAllComments(prKey: PrKey): Pair<List<Comment>, List<Comment>> {
            if (failComments) throw IllegalStateException("comments endpoint unavailable")
            return Pair(emptyList(), emptyList())
        }
        override suspend fun getReviews(prKey: PrKey) = emptyList<ReviewEvent>()
        override suspend fun getCommits(prKey: PrKey, page: Int, perPage: Int) = PageResult<com.prworkspace.app.core.model.CommitInfo>(emptyList(), false)
        override suspend fun addGeneralComment(prKey: PrKey, body: String) = error("unused")
        override suspend fun addInlineComment(prKey: PrKey, target: InlineTarget, body: String, headSha: String) = error("unused")
        override suspend fun getChangedFilesPage(prKey: PrKey, page: Int, perPage: Int, previousLoadedCount: Int) =
            FileListPage(emptyList(), page, false, previousLoadedCount)
        override suspend fun loadFileDiff(pr: PullRequestSummary, file: ChangedFile, sessionBudget: SessionDiffBudget, config: DiffBudgetConfig): FileDiffState = FileDiffState.NotLoaded
        override suspend fun listBranches(repositoryFullName: String, page: Int, perPage: Int) = PageResult<BranchInfo>(emptyList(), false)
        override suspend fun listReviewerCandidates(repositoryFullName: String, query: String) = emptyList<ReviewerCandidate>()
        override suspend fun compareBranches(repositoryFullName: String, targetBranch: String, sourceBranch: String) =
            CompareResult(0, 0, "identical", null, emptyList(), emptyList(), false)
        override suspend fun createDraftPullRequest(input: CreatePrInput) = CreatedDraft(samplePr(99, "Draft"))
        override suspend fun assignReviewers(pr: PullRequestSummary, reviewers: List<ReviewerCandidate>) = Unit
        override suspend fun publishPullRequest(pr: PullRequestSummary) = pr
        override suspend fun cancelPullRequest(pr: PullRequestSummary): PullRequestSummary {
            cancelCalls.incrementAndGet()
            return pr.copy(state = PrState.DECLINED)
        }
        override suspend fun checkMergeability(pr: PullRequestSummary) = MergeabilityResult(com.prworkspace.app.core.model.MergeabilityState.READY)
        override suspend fun approve(prKey: PrKey, body: String?) = Unit
        override suspend fun requestChanges(prKey: PrKey, body: String?) = Unit
        override suspend fun merge(pr: PullRequestSummary, method: MergeStrategy, message: String?, closeSourceBranch: Boolean) =
            MergeResultInfo(com.prworkspace.app.core.model.MergeStatus.MERGED)
        override suspend fun updateBranch(pr: PullRequestSummary) = UpdateBranchResult(true, "updated")
        override suspend fun pollMergeTask(pr: PullRequestSummary, taskUrl: String): OperationState<MergeResultInfo> = OperationState.Running

        companion object {
            fun samplePr(number: Long, title: String) = PullRequestSummary(
                id = number.toString(), repositoryId = "pqw/repo", repositoryFullName = "pqw/repo", number = number,
                title = title, authorId = "{other}", authorLogin = "other", sourceBranch = "feat-$number", targetBranch = "main",
                state = PrState.OPEN, createdAt = 1, updatedAt = 2, htmlUrl = "https://bitbucket.org/pqw/repo/pull-requests/$number",
            )
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, PrWorkspaceDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildStack(fake: FakeProvider): Triple<PrRepository, PrActionUseCases, ProviderSessionManager> = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cipher = object : TokenCipher {
            override fun encrypt(plaintext: CharArray) = com.prworkspace.app.core.security.EncryptedToken(byteArrayOf(1), String(plaintext).toByteArray(Charsets.UTF_8))
            override fun decrypt(payload: com.prworkspace.app.core.security.EncryptedToken) = String(payload.ciphertext).toCharArray()
        }
        val tokenVault = TokenVault(db.credentialDao(), cipher)
        val sessionManager = ProviderSessionManager(context, db.workspaceDao(), tokenVault, fixedClock, DiffDiskCache(context.cacheDir))
        db.workspaceDao().upsert(ws.toEntity())
        val workspaceRepository = WorkspaceRepository(
            db.workspaceDao(), db.repositoryDao(), db.draftDao(), db.asyncOperationDao(), db.workspaceCleanupDao(),
            tokenVault, sessionManager, fixedClock, DiffDiskCache(context.cacheDir),
        )
        val prRepository = PrRepository(
            workspaceRepository, sessionManager, db.pullRequestDao(), db.repositoryDao(), db.commentDao(),
            db.reviewDao(), db.syncStateDao(), db.draftDao(), db.asyncOperationDao(), fixedClock,
        )
        // Seed the session cache so providerFor returns our fake without token/network calls.
        val sessionsField = ProviderSessionManager::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val sessions = sessionsField.get(sessionManager) as MutableMap<Any, Any>
        val identityMethod = ProviderSessionManager::class.java.getDeclaredMethod("identityOf", Workspace::class.java).apply { isAccessible = true }
        val identity = identityMethod.invoke(sessionManager, ws)
        sessions[ws.id] = Pair(identity, fake)
        Triple(prRepository, PrActionUseCases(sessionManager, prRepository, fixedClock), sessionManager)
    }

    @Test
    fun syncDefersAllOpenItemsAndLoadsCountOnlyUntilSectionOpened() = runBlocking {
        val fake = FakeProvider(ws.id)
        val (repo, _, _) = buildStack(fake)

        repo.syncWorkspace(ws.id, maxPagesPerQueue = 1)
        assertEquals("Default sync must NOT fetch All open PR pages", 0, fake.allOpenListCalls.get())

        val count = repo.refreshAllOpenCount(ws.id)
        assertEquals(137, count)
        assertEquals(1, fake.allOpenCountCalls.get())
        assertEquals("Count refresh must NOT fetch All open PR items", 0, fake.allOpenListCalls.get())

        val loaded = repo.refreshAllOpenQueue(ws.id, maxPages = 2)
        assertTrue(loaded.isSuccess)
        assertEquals(1, fake.allOpenListCalls.get())
        assertTrue(repo.getCachedPrs(ws.id).any { it.number == 101L })
    }

    @Test
    fun closePullRequestClosesViaProviderAndDoesNotReloadAllOpen() = runBlocking {
        val fake = FakeProvider(ws.id)
        val (repo, useCases, _) = buildStack(fake)
        repo.refreshAllOpenQueue(ws.id, maxPages = 1)
        assertEquals(1, fake.allOpenListCalls.get())

        val result = useCases.closePullRequest(ws.id, FakeProvider.samplePr(101, "Other repo open PR"))
        assertTrue("Expected Success, got $result", result is OperationState.Success)
        assertEquals(1, fake.cancelCalls.get())
        assertEquals(PrState.DECLINED, repo.getCachedPr(ws.id, PrKey("pqw/repo", 101))?.state)
        assertEquals("Close PR must not trigger an All open list sync", 1, fake.allOpenListCalls.get())
    }

    @Test
    fun failedInlineCommentRefreshKeepsCachedCommentsVisible() = runBlocking {
        val fake = FakeProvider(ws.id)
        val (repo, _, _) = buildStack(fake)
        val pr = FakeProvider.samplePr(101, "Cached PR")
        db.pullRequestDao().upsert(pr.toEntity(ws.id, 1L))
        db.commentDao().upsertAll(
            listOf(
                CommentEntity(
                    workspaceId = ws.id, repoId = pr.repositoryId, prId = pr.id, commentKey = "inline:55",
                    isInline = true, authorId = "rev", authorName = "Reviewer", authorAvatarUrl = null,
                    body = "Cached inline review comment", createdAt = 1, updatedAt = 1, path = "src/A.kt",
                    line = 12, originalLine = 12, position = null, side = "NEW", diffHunk = null, replyToId = null, isResolved = false,
                )
            )
        )
        fake.failComments = true

        val snap = repo.getPrDetails(ws.id, PrKey(pr.repositoryFullName, pr.number), forceRefresh = true)
        val details = snap.details
        assertNotNull(details)
        assertEquals(listOf("Cached inline review comment"), details!!.inlineComments.map { it.body })
        assertNotNull(snap.errorMessage)
        assertEquals(1, db.commentDao().getForPr(ws.id, pr.repositoryId, pr.id).size)
    }
}
