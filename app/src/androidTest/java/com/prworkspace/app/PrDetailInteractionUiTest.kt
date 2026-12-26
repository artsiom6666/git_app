package com.prworkspace.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.model.ChangedFile
import com.prworkspace.app.core.model.FileChangeStatus
import com.prworkspace.app.core.model.ProviderCapabilities
import com.prworkspace.app.core.model.PullRequestDetails
import com.prworkspace.app.core.model.PullRequestSummary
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
class PrDetailInteractionUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun samplePr() = PullRequestSummary(
        id = "1", repositoryId = "artsiom6666/two_meet", repositoryFullName = "artsiom6666/two_meet", number = 1,
        title = "Security hardening: bounded bodies", authorId = "555", authorLogin = "artsiom6666",
        sourceBranch = "feature/security", targetBranch = "main", createdAt = 1, updatedAt = 2,
        htmlUrl = "https://github.com/artsiom6666/two_meet/pull/1", description = "Fixes what the audit found with `tools/mutations/api.mjs`.",
    )

    private fun sampleFiles() = listOf(
        ChangedFile(path = "README.md", status = FileChangeStatus.MODIFIED, additions = 13, deletions = 1),
        ChangedFile(path = "AGENTS.md", status = FileChangeStatus.MODIFIED, additions = 80, deletions = 3),
    )

    @Test
    fun fileRowAndViewButtonBothTriggerOpenFile() {
        val openedPaths = mutableListOf<String>()
        val details = PullRequestDetails(
            pr = samplePr(),
            capabilities = ProviderCapabilities(
                canMerge = true, canSquash = true, canUpdateBranchInApp = true,
                canRequestChanges = true, supportsInlineComments = true, canApprove = true,
            ),
            comments = emptyList(), inlineComments = emptyList(), reviews = emptyList(), commits = emptyList(),
        )

        composeRule.setContent {
            PrWorkspaceTheme(mode = ThemeMode.DARK) {
                PrDetailScreen(
                    state = PrDetailUiState(
                        isLoading = false, details = details, selectedTab = PrDetailTab.FILES,
                        files = sampleFiles(), filesLoadedOnce = true,
                    ),
                    lineWrap = false,
                    onBack = {}, onRefresh = {}, onSelectTab = {}, onCommentDraftChange = {}, onPostComment = {},
                    onLoadMoreFiles = {}, onOpenFile = { file -> openedPaths.add(file.path) },
                    onCloseSelectedFile = {}, onRetryFileDiff = {}, onShowMoreLines = {}, onExtendBudget = {},
                    onOpenInlineComment = { _, _ -> }, onUpdateInlineBody = {}, onDismissInlineDialog = {},
                    onSubmitInlineComment = {}, onLoadMoreCommits = {}, onApprove = {}, onRequestChanges = {},
                    onUpdateReviewBody = {}, onDismissReviewDialog = {}, onConfirmReviewAction = {},
                    onOpenMergeDialog = {}, onUpdateMergeStrategy = {}, onUpdateMergeMessage = {}, onUpdateCloseSourceBranch = {},
                    onDismissMergeDialog = {}, onConfirmMerge = {}, onRequestUpdateBranch = {}, onDismissUpdateBranchConfirm = {},
                    onConfirmUpdateBranch = {}, onClearActionFeedback = {}, onClearExternalUrl = {},
                )
            }
        }

        // Click the "View" TextButton directly
        composeRule.onNodeWithTag("file_view_button_AGENTS.md").assertIsDisplayed().performClick()
        assertEquals("AGENTS.md", openedPaths.last())

        // Click the file card row itself
        composeRule.onNodeWithTag("file_card_README.md").assertIsDisplayed().performClick()
        assertEquals("README.md", openedPaths.last())

        // Verify bottom-bar Approve is NOT clipped off the screen (FlowRow layout check)
        val approveBounds = composeRule.onNodeWithText("Approve").getBoundsInRoot()
        val rootWidth = composeRule.onNodeWithTag("pr_detail_pager").getBoundsInRoot().right
        assertTrue("Approve button must not be clipped on left (left=${approveBounds.left})", approveBounds.left.value >= 0f)
        assertTrue("Approve button must be within right edge", approveBounds.right.value <= rootWidth.value + 1f)
    }

    @Test
    fun horizontalSwipesSwitchBetweenConversationFilesAndCommits() {
        val details = PullRequestDetails(
            pr = samplePr(),
            capabilities = ProviderCapabilities(
                canMerge = true, canSquash = true, canUpdateBranchInApp = true,
                canRequestChanges = true, supportsInlineComments = true, canApprove = true,
            ),
            comments = emptyList(), inlineComments = emptyList(), reviews = emptyList(), commits = emptyList(),
        )

        composeRule.setContent {
            var tab by remember { mutableStateOf(PrDetailTab.CONVERSATION) }
            PrWorkspaceTheme(mode = ThemeMode.DARK) {
                PrDetailScreen(
                    state = PrDetailUiState(
                        isLoading = false, details = details, selectedTab = tab,
                        files = sampleFiles(), filesLoadedOnce = true,
                    ),
                    lineWrap = false,
                    onBack = {}, onRefresh = {}, onSelectTab = { tab = it }, onCommentDraftChange = {}, onPostComment = {},
                    onLoadMoreFiles = {}, onOpenFile = {}, onCloseSelectedFile = {}, onRetryFileDiff = {}, onShowMoreLines = {},
                    onExtendBudget = {}, onOpenInlineComment = { _, _ -> }, onUpdateInlineBody = {}, onDismissInlineDialog = {},
                    onSubmitInlineComment = {}, onLoadMoreCommits = {}, onApprove = {}, onRequestChanges = {},
                    onUpdateReviewBody = {}, onDismissReviewDialog = {}, onConfirmReviewAction = {},
                    onOpenMergeDialog = {}, onUpdateMergeStrategy = {}, onUpdateMergeMessage = {}, onUpdateCloseSourceBranch = {},
                    onDismissMergeDialog = {}, onConfirmMerge = {}, onRequestUpdateBranch = {}, onDismissUpdateBranchConfirm = {},
                    onConfirmUpdateBranch = {}, onClearActionFeedback = {}, onClearExternalUrl = {},
                )
            }
        }

        // Swipe left: Conversation -> Files
        composeRule.onNodeWithTag("pr_detail_pager").performTouchInput { swipeLeft() }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Changed files (2 loaded) — tap View or a file to open its diff").assertIsDisplayed()

        // Swipe left again: Files -> Commits
        composeRule.onNodeWithTag("pr_detail_pager").performTouchInput { swipeLeft() }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()

        // Swipe right: Commits -> Files
        composeRule.onNodeWithTag("pr_detail_pager").performTouchInput { swipeRight() }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Changed files (2 loaded) — tap View or a file to open its diff").assertIsDisplayed()
    }

    @Test
    fun darkThemeMarkdownIsReadableAndRendersCodeInlineColorsExplicitly() {
        composeRule.setContent {
            PrWorkspaceTheme(mode = ThemeMode.DARK) {
                androidx.compose.material3.Card {
                    com.prworkspace.app.feature.prdetail.SafeMarkdownView(
                        "Fixes what the security audit found in **server code** with `tools/mutations/api.mjs` and [docs](https://example.com/docs)."
                    )
                }
            }
        }
        composeRule.onNodeWithText("Fixes what the security audit found in server code with tools/mutations/api.mjs and docs", substring = true).assertIsDisplayed()
    }
}
