package com.prworkspace.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.Comment
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.InlineSide
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.PullRequestDetails
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.domain.pr.InlineCommentThread
import com.prworkspace.app.feature.home.WorkspaceQueueUiState
import com.prworkspace.app.feature.home.WorkspaceScreen
import com.prworkspace.app.feature.prdetail.PrDetailScreen
import com.prworkspace.app.feature.prdetail.PrDetailTab
import com.prworkspace.app.feature.prdetail.PrDetailUiState
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import com.prworkspace.app.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrInlineAndCloseUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun samplePr(state: com.prworkspace.app.core.model.PrState = com.prworkspace.app.core.model.PrState.OPEN) = PullRequestSummary(
        id = "77", repositoryId = "pqw/pqwIdea", repositoryFullName = "pqw/pqwIdea", number = 77,
        title = "Refactor request handler", authorId = "other", authorLogin = "dev", sourceBranch = "feat", targetBranch = "main",
        state = state, createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_100_000L,
        htmlUrl = "https://bitbucket.org/pqw/pqwIdea/pull-requests/77",
    )

    private fun detailState(tab: PrDetailTab, prState: com.prworkspace.app.core.model.PrState = com.prworkspace.app.core.model.PrState.OPEN): PrDetailUiState {
        val inline = listOf(
            Comment(
                id = "501", authorId = "rev-1", authorName = "Reviewer Jane",
                body = "This null check still misses the empty string case.",
                createdAt = 1_700_000_020_000L, path = "src/main/Handler.kt", line = 14, side = InlineSide.NEW,
                diffHunk = "@@ -11,4 +11,6 @@\n     val name = input.name\n+    val clean = name.trim()\n+    if (clean.isNullOrBlank()) return",
            ),
            Comment(
                id = "502", authorId = "rev-1", authorName = "Reviewer Jane",
                body = "Also add a unit test for whitespace-only input.",
                createdAt = 1_700_000_030_000L, replyToId = "501",
            ),
        )
        return PrDetailUiState(
            isLoading = false,
            selectedTab = tab,
            details = PullRequestDetails(
                pr = samplePr(prState),
                capabilities = ProviderCapabilities(
                    canMerge = true, canSquash = true, canUpdateBranchInApp = false,
                    canRequestChanges = true, supportsInlineComments = true,
                ),
                comments = emptyList(), inlineComments = inline, reviews = emptyList(), commits = emptyList(),
            ),
            files = listOf(ChangedFile(path = "src/main/Handler.kt", status = FileChangeStatus.MODIFIED, additions = 2, deletions = 0)),
            filesLoadedOnce = true,
        )
    }

    private fun setDetailContent(stateHolder: androidx.compose.runtime.MutableState<PrDetailUiState>, opened: MutableList<String>, closed: MutableList<Boolean>) {
        composeRule.setContent {
            PrWorkspaceTheme(mode = ThemeMode.DARK) {
                val st = stateHolder.value
                PrDetailScreen(
                    state = st,
                    lineWrap = false,
                    onBack = {}, onRefresh = {}, onSelectTab = { stateHolder.value = st.copy(selectedTab = it) },
                    onCommentDraftChange = {}, onPostComment = {}, onLoadMoreFiles = {},
                    onOpenFile = { stateHolder.value = st.copy(selectedFilePath = it.path) }, onCloseSelectedFile = {},
                    onRetryFileDiff = {}, onShowMoreLines = {}, onExtendBudget = {},
                    onOpenInlineComment = { _, _ -> }, onUpdateInlineBody = {}, onDismissInlineDialog = {},
                    onSubmitInlineComment = {}, onLoadMoreCommits = {}, onApprove = {}, onRequestChanges = {},
                    onUpdateReviewBody = {}, onDismissReviewDialog = {}, onConfirmReviewAction = {},
                    onOpenMergeDialog = {}, onUpdateMergeStrategy = {}, onUpdateMergeMessage = {}, onUpdateCloseSourceBranch = {},
                    onDismissMergeDialog = {}, onConfirmMerge = {}, onRequestUpdateBranch = {}, onDismissUpdateBranchConfirm = {},
                    onConfirmUpdateBranch = {}, onClearActionFeedback = {}, onClearExternalUrl = {},
                    onRequestClosePr = { stateHolder.value = st.copy(showClosePrConfirm = true) },
                    onDismissClosePrConfirm = { stateHolder.value = st.copy(showClosePrConfirm = false) },
                    onConfirmClosePr = { closed.add(true) },
                    onOpenInlineThread = { thread: InlineCommentThread ->
                        opened.add(thread.root.id)
                        stateHolder.value = st.copy(
                            selectedTab = PrDetailTab.FILES,
                            selectedFilePath = thread.anchorPath,
                            highlightedInlineThreadId = thread.root.id,
                            scrollToInlineThreadId = thread.root.id,
                        )
                    },
                    onInlineScrollHandled = { stateHolder.value = stateHolder.value.copy(scrollToInlineThreadId = null) },
                )
            }
        }
    }

    @Test
    fun inlineReviewCommentIsVisibleInConversationWithContextAndOpensDiff() {
        val opened = mutableListOf<String>()
        val closed = mutableListOf<Boolean>()
        val holder = mutableStateOf(detailState(PrDetailTab.CONVERSATION))
        setDetailContent(holder, opened, closed)

        // Inline thread is rendered in the Conversation timeline (not only hidden inside a file diff).
        composeRule.onNodeWithTag("conversation_inline_thread_501").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("src/main/Handler.kt  •  Line 14", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("This null check still misses the empty string case.").performScrollTo().assertIsDisplayed()
        // Reply in the thread is grouped with its root rather than orphaned as a general comment.
        composeRule.onNodeWithText("Also add a unit test for whitespace-only input.").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("open_inline_diff_501").performScrollTo().performClick()
        assertEquals(listOf("501"), opened)
        assertTrue(holder.value.selectedTab == PrDetailTab.FILES)
        assertEquals("src/main/Handler.kt", holder.value.selectedFilePath)
    }

    @Test
    fun closePrButtonShowsConfirmationAndConfirmsClose() {
        val opened = mutableListOf<String>()
        val closed = mutableListOf<Boolean>()
        val holder = mutableStateOf(detailState(PrDetailTab.CONVERSATION))
        setDetailContent(holder, opened, closed)

        composeRule.onNodeWithTag("close_pr_button").performClick()
        composeRule.onNodeWithText("Close pull request #77?").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_close_pr_button").performClick()
        assertEquals(listOf(true), closed)
    }

    @Test
    fun closedPrDoesNotOfferCloseButton() {
        val holder = mutableStateOf(detailState(PrDetailTab.CONVERSATION, prState = com.prworkspace.app.core.model.PrState.CLOSED))
        setDetailContent(holder, mutableListOf(), mutableListOf())
        composeRule.onNodeWithTag("close_pr_button").assertDoesNotExist()
    }

    @Test
    fun allOpenHeaderShowsProviderTotalWithoutPreloadingItems() {
        val toggled = mutableListOf<String>()
        val holder = mutableStateOf(
            WorkspaceQueueUiState(
                allOpenPrs = emptyList(),
                allOpenTotalCount = 137,
                allOpenLoadedOnce = false,
            )
        )
        composeRule.setContent {
            PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                WorkspaceScreen(
                    state = holder.value,
                    onBack = {}, onRefresh = {}, onCreatePr = {}, onOpenPr = { _, _ -> },
                    onSetRepoFilter = {}, onLoadMore = {}, onDismissBanner = {},
                    onRename = {}, onReplaceToken = { _, _ -> }, onRemoveWorkspace = {},
                    onToggleSection = { toggled.add(it); holder.value = holder.value.copy(expandedSections = setOf(it), isAllOpenLoading = true) },
                    onRefreshAllOpenCount = {},
                )
            }
        }
        composeRule.onNodeWithTag("ws_section_header_ALL_OPEN").assertIsDisplayed().performClick()
        assertEquals(listOf("ALL_OPEN"), toggled)
        composeRule.onNodeWithText("137 open on provider • 0 loaded locally").assertIsDisplayed()
        composeRule.onNodeWithText("Loading All open PRs…").assertIsDisplayed()
    }
}
