package com.prworkspace.app

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.FileDiffState
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.MyReviewState
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestDetails
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.ReviewSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.domain.pr.DiffEngine
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.feature.home.HomeScreen
import com.prworkspace.app.feature.home.HomeUiState
import com.prworkspace.app.feature.home.WorkspaceQueueUiState
import com.prworkspace.app.feature.home.WorkspaceScreen
import com.prworkspace.app.feature.prdetail.PrDetailScreen
import com.prworkspace.app.feature.prdetail.PrDetailTab
import com.prworkspace.app.feature.prdetail.PrDetailUiState
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import com.prworkspace.app.ui.theme.ThemeMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Renders production screens with synthetic cached data (no tokens, no external accounts)
 * and captures PNG screenshots for visual verification of layout, dark/light themes, and diff viewer.
 */
@RunWith(AndroidJUnit4::class)
class E2ECacheAndScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun saveScreenshot(name: String) {
        composeRule.waitForIdle()
        Thread.sleep(400)
        composeRule.waitForIdle()
        val bitmap: Bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(ctx.filesDir, "shots").apply { mkdirs() }
        val out = File(dir, "$name.png")
        FileOutputStream(out).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    private fun sampleWorkspaces() = listOf(
        Workspace(
            id = "ws-gh-1", provider = ProviderType.GITHUB, displayName = "GitHub Core",
            providerOwnerOrWorkspace = "acme", accountId = "101", accountDisplayName = "artsiom",
            authKind = AuthKind.GITHUB_PAT, enabled = true, createdAt = 1L, lastSuccessfulSyncAt = 1_700_000_000_000L, health = com.prworkspace.app.core.model.WorkspaceHealth.HEALTHY,
        ),
        Workspace(
            id = "ws-bb-1", provider = ProviderType.BITBUCKET, displayName = "Bitbucket Team",
            providerOwnerOrWorkspace = "acme-team", accountId = "{bb-acc-1}", accountDisplayName = "Artem",
            authKind = AuthKind.BITBUCKET_PERSONAL_API_TOKEN, enabled = true, createdAt = 2L, lastSuccessfulSyncAt = 1_700_000_000_000L, health = com.prworkspace.app.core.model.WorkspaceHealth.HEALTHY,
        ),
    )

    private fun samplePrs() = listOf(
        PullRequestSummary(
            id = "42", repositoryId = "acme/core-api", repositoryFullName = "acme/core-api", number = 42,
            title = "Fix race in workspace token refresh", authorId = "101", authorLogin = "artsiom",
            sourceBranch = "fix/token-refresh", targetBranch = "main", sourceSha = "9f8c7d6b5a4e3c2d1f0a9b8c7d6e5f4a3b2c1d0e", isDraft = false,
            requestedChangeReviewerIds = setOf("rev-2"), reviewerIds = listOf("rev-2"),
            reviewSummary = ReviewSummary(approvals = 1, changesRequested = 1, myReviewState = MyReviewState.COMMENTED),
            mergeability = MergeabilityState.READY, updatedAt = 1_700_000_010_000L, createdAt = 1_700_000_000_000L,
            htmlUrl = "https://github.com/acme/core-api/pull/42",
        ),
        PullRequestSummary(
            id = "108", repositoryId = "acme/mobile-sdk", repositoryFullName = "acme/mobile-sdk", number = 108,
            title = "Add retry backoff policy for network interceptor", authorId = "202", authorLogin = "jane.dev",
            sourceBranch = "feat/backoff", targetBranch = "develop", isDraft = true,
            reviewerIds = listOf("101"), reviewSummary = ReviewSummary(approvals = 0, pendingReviewers = 2, myReviewState = MyReviewState.NONE),
            mergeability = MergeabilityState.UNKNOWN, updatedAt = 1_700_000_500_000L, createdAt = 1_700_000_000_000L,
            htmlUrl = "https://github.com/acme/mobile-sdk/pull/108",
        ),
        PullRequestSummary(
            id = "31", repositoryId = "acme/core-api", repositoryFullName = "acme/core-api", number = 31,
            title = "Migrate local preferences to DataStore", authorId = "101", authorLogin = "artsiom",
            sourceBranch = "chore/datastore", targetBranch = "main", isDraft = false,
            mergeability = MergeabilityState.CONFLICTED, updatedAt = 1_699_999_900_000L, createdAt = 1_699_999_000_000L,
            htmlUrl = "https://github.com/acme/core-api/pull/31",
        ),
    )

    @Test
    fun captureHomeLightDarkWorkspaceAndAddScreens() {
        val wss = sampleWorkspaces()
        val prMap = mapOf("ws-gh-1" to listOf(samplePrs()[0], samplePrs()[1], samplePrs()[2]), "ws-bb-1" to emptyList())
        val sections = PrQueueClassifier.buildForWorkspaces(wss, prMap)
        val screen = mutableStateOf(0)
        val baseHomeState = HomeUiState(
            workspaces = wss, sections = sections,
            workspaceAssignedCounts = mapOf("ws-gh-1" to 1, "ws-bb-1" to 0),
            workspaceAttentionCounts = mapOf("ws-gh-1" to 1, "ws-bb-1" to 0),
            nowMillis = 1_700_000_600_000L,
        )

        composeRule.setContent {
            when (screen.value) {
                0 -> PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                    HomeScreen(
                        state = baseHomeState,
                        hasAvailableUpdate = false,
                        onRefreshAll = {}, onRefreshWorkspace = {}, onOpenWorkspace = {},
                        onOpenPr = { _, _, _ -> }, onAddWorkspace = {}, onOpenSettings = {},
                        onSetRepoFilter = {}, onLoadMore = {}, onDismissBanner = {},
                        onRenameWorkspace = { _, _ -> }, onReplaceToken = { _, _, _ -> },
                    )
                }
                1 -> PrWorkspaceTheme(mode = ThemeMode.DARK) {
                    HomeScreen(
                        state = baseHomeState,
                        hasAvailableUpdate = false,
                        onRefreshAll = {}, onRefreshWorkspace = {}, onOpenWorkspace = {},
                        onOpenPr = { _, _, _ -> }, onAddWorkspace = {}, onOpenSettings = {},
                        onSetRepoFilter = {}, onLoadMore = {}, onDismissBanner = {},
                        onRenameWorkspace = { _, _ -> }, onReplaceToken = { _, _, _ -> },
                    )
                }
                3 -> PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                    com.prworkspace.app.feature.settings.AddWorkspaceScreen(
                        state = com.prworkspace.app.feature.settings.AddWorkspaceUiState(),
                        onBack = {}, onSetProvider = {}, onSetAuthKind = {}, onLabelChange = {},
                        onOwnerLabelChange = {}, onSlugChange = {}, onEmailChange = {}, onTokenChange = {},
                        onSubmit = {}, onCreatedConsumed = {}, onCreatedNavigate = {},
                    )
                }
                4 -> PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                    val repo = com.prworkspace.app.core.model.Repository("acme/core-api", "acme/core-api", "core-api", "acme", true, "main", "https://github.com/acme/core-api", true, true)
                    com.prworkspace.app.feature.createpr.CreatePrScreen(
                        state = com.prworkspace.app.feature.createpr.CreatePrUiState(
                            repos = listOf(repo), selectedRepo = repo,
                            branches = listOf(com.prworkspace.app.core.model.BranchInfo("feat/login", "abc", false), com.prworkspace.app.core.model.BranchInfo("main", "def", true)),
                            sourceBranch = "feat/login", targetBranch = "main",
                            title = "Add passwordless sign-in option",
                        ),
                        onBack = {}, onLoadMoreRepos = {}, onSelectRepo = {}, onSelectSource = {}, onSelectTarget = {},
                        onLoadMoreBranches = {}, onTitleChange = {}, onDescriptionChange = {}, onCloseSourceChange = {},
                        onToggleReviewer = {}, onManualReviewerChange = {}, onAddManualReviewer = {}, onPreview = {},
                        onCreateDraft = {}, onRecheckConflicts = {}, onConflictAckChange = {}, onPublish = {},
                        onRequestCancelDraft = {}, onDismissCancelDraft = {}, onConfirmCancelDraft = {},
                        onDiscardLocalDraft = {}, onClearMessages = {}, onPublishedNavigate = { _, _ -> },
                        onPublishedConsumed = {}, onCancelledClose = {},
                    )
                }
                else -> PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                    val wsSections = PrQueueClassifier.buildForWorkspace(wss[0], listOf(samplePrs()[0], samplePrs()[2]))
                    WorkspaceScreen(
                        state = WorkspaceQueueUiState(workspace = wss[0], sections = wsSections, nowMillis = 1_700_000_600_000L),
                        onBack = {}, onRefresh = {}, onCreatePr = {}, onOpenPr = { _, _ -> },
                        onSetRepoFilter = {}, onLoadMore = {}, onDismissBanner = {},
                        onRename = {}, onReplaceToken = { _, _ -> }, onRemoveWorkspace = {},
                    )
                }
            }
        }

        screen.value = 0
        saveScreenshot("home_light")
        screen.value = 1
        saveScreenshot("home_dark")
        screen.value = 2
        saveScreenshot("workspace_screen")
        screen.value = 3
        saveScreenshot("add_workspace_github")
        screen.value = 4
        saveScreenshot("create_pr_screen")
        assertTrue(true)
    }

    private fun noOpDetailActionsState(
        details: PullRequestDetails,
        tab: PrDetailTab,
        files: List<ChangedFile> = emptyList(),
        selectedFilePath: String? = null,
        diffMap: Map<String, FileDiffState> = emptyMap(),
        mergeDialog: Boolean = false,
    ) = PrDetailUiState(
        isLoading = false, details = details, selectedTab = tab,
        files = files, selectedFilePath = selectedFilePath, fileDiffs = diffMap,
        renderedLineCounts = mapOf("core/security/TokenVault.kt" to 1000),
        showMergeDialog = mergeDialog,
    )

    @Test
    fun captureRichDiffMergeDialogAndConversationScreens() {
        val pr = samplePrs()[0]
        val patch = buildString {
            append("diff --git a/core/security/TokenVault.kt b/core/security/TokenVault.kt\n")
            append("--- a/core/security/TokenVault.kt\n+++ b/core/security/TokenVault.kt\n")
            append("@@ -18,5 +18,8 @@ class TokenVault {\n")
            append("     private val tag = \"vault\"\n")
            append("-    suspend fun load(id: String) = dao.get(id)\n")
            append("+    suspend fun load(id: String): String? {\n")
            append("+        val entry = dao.get(id) ?: return null\n")
            append("+        return cipher.decrypt(entry).toString()\n")
            append("+    }\n")
            append(" \n")
            append("     fun clear() = dao.clearAll()\n")
            append(" }\n")
        }
        val diffState = DiffEngine.parseFilePatch(patch.byteInputStream(), targetPath = "core/security/TokenVault.kt")
        val inline = listOf(
            Comment(
                id = "c1", authorId = "rev-2", authorName = "reviewer.jane",
                body = "Can we zero the `CharArray` buffer here in a `finally` block as well?",
                createdAt = 1_700_000_050_000L, path = "core/security/TokenVault.kt", line = 21, side = InlineSide.NEW,
            )
        )
        val details = PullRequestDetails(
            pr = pr,
            capabilities = ProviderCapabilities(
                canMerge = true, canSquash = true, canUpdateBranchInApp = true,
                canRequestChanges = false, supportsInlineComments = true, canApprove = false,
            ),
            comments = listOf(
                Comment(
                    id = "g1", authorId = "rev-2", authorName = "reviewer.jane",
                    body = "Thanks for tackling this — **looks close** — fix `CharArray` wipe in `tools/mutations/api.mjs` and check [guidelines](https://example.com/docs).\n\n- Reproduced locally\n- Need buffer wipe check",
                    createdAt = 1_700_000_030_000L,
                )
            ),
            inlineComments = inline, reviews = emptyList(), commits = emptyList(),
        )

        val files = listOf(
            ChangedFile("core/security/TokenVault.kt", status = FileChangeStatus.MODIFIED, additions = 5, deletions = 1, hasPatch = true),
            ChangedFile("assets/logo.png", status = FileChangeStatus.MODIFIED, additions = 0, deletions = 0, isBinary = true),
        )
        val screen = mutableStateOf(0)

        composeRule.setContent {
            val mode = if (screen.value == 3) ThemeMode.DARK else ThemeMode.LIGHT
            PrWorkspaceTheme(mode = mode) {
                val base = when (screen.value) {
                    0 -> noOpDetailActionsState(details, PrDetailTab.FILES, files, "core/security/TokenVault.kt", mapOf("core/security/TokenVault.kt" to diffState))
                    1 -> noOpDetailActionsState(details, PrDetailTab.CONVERSATION, mergeDialog = true)
                    else -> noOpDetailActionsState(details, PrDetailTab.CONVERSATION)
                }
                PrDetailScreen(
                    state = base,
                    lineWrap = false,
                    onBack = {}, onRefresh = {}, onSelectTab = {}, onCommentDraftChange = {}, onPostComment = {},
                    onLoadMoreFiles = {}, onOpenFile = {}, onCloseSelectedFile = {}, onRetryFileDiff = {},
                    onShowMoreLines = {}, onExtendBudget = {}, onOpenInlineComment = { _, _ -> }, onUpdateInlineBody = {},
                    onDismissInlineDialog = {}, onSubmitInlineComment = {}, onLoadMoreCommits = {}, onApprove = {},
                    onRequestChanges = {}, onUpdateReviewBody = {}, onDismissReviewDialog = {}, onConfirmReviewAction = {},
                    onOpenMergeDialog = {}, onUpdateMergeStrategy = {}, onUpdateMergeMessage = {}, onUpdateCloseSourceBranch = {},
                    onDismissMergeDialog = {}, onConfirmMerge = {}, onRequestUpdateBranch = {}, onDismissUpdateBranchConfirm = {},
                    onConfirmUpdateBranch = {}, onClearActionFeedback = {}, onClearExternalUrl = {},
                )
            }
        }

        screen.value = 0
        saveScreenshot("file_diff_viewer")
        screen.value = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Merge pull request").assertIsDisplayed()
        saveScreenshot("merge_dialog")
        screen.value = 2
        saveScreenshot("conversation_screen")
        screen.value = 3
        saveScreenshot("conversation_dark")
        assertTrue(true)
    }
}
