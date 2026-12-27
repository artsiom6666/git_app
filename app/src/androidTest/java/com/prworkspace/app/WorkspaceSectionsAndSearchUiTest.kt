package com.prworkspace.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PrState
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.domain.pr.PrQueueClassifier
import com.prworkspace.app.domain.pr.WorkspaceOpenPrs
import com.prworkspace.app.feature.home.WorkspaceQueueUiState
import com.prworkspace.app.feature.home.WorkspaceScreen
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class WorkspaceSectionsAndSearchUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun headerState(tag: String): String {
        val config = composeRule.onNodeWithTag(tag).fetchSemanticsNode().config
        return config[SemanticsProperties.ContentDescription].joinToString(" ")
    }

    private fun saveShot(name: String) {
        composeRule.waitForIdle()
        Thread.sleep(300)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(ctx.filesDir, "shots").apply { mkdirs() }
        FileOutputStream(File(dir, if (name.endsWith(".png")) name else "$name.png")).use { fos ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun sectionsCollapsedByDefaultAllOpenSectionAndSearchWork() {
        val ws = Workspace(
            id = "ws1", provider = ProviderType.GITHUB, displayName = "Work GitHub", providerOwnerOrWorkspace = "",
            accountId = "me-id", accountDisplayName = "Me", authKind = AuthKind.GITHUB_PAT, createdAt = 1L,
        )
        fun pr(number: Long, title: String, author: String, repo: String = "acme/web", reviewerIds: List<String> = emptyList(), cr: Set<String> = emptySet()) =
            PullRequestSummary(
                id = number.toString(), repositoryId = repo, repositoryFullName = repo, number = number,
                title = title, authorId = author, authorLogin = author, sourceBranch = "feat-$number", targetBranch = "main",
                state = PrState.OPEN, createdAt = 1000L, updatedAt = 1000L + number, htmlUrl = "https://github.com/$repo/pull/$number",
                reviewerIds = reviewerIds, requestedChangeReviewerIds = cr,
            )

        val p1 = pr(10, "Fix login crash", "me-id", cr = setOf("rev"))
        val p2 = pr(11, "Review billing UI", "alice", reviewerIds = listOf("me-id"))
        val p3 = pr(42, "Refactor auth middleware", "bob", repo = "acme/auth")
        val allPrs = listOf(p1, p2, p3)
        val prioritySections = PrQueueClassifier.buildForWorkspace(ws, allPrs)
        val allOpenItems = WorkspaceOpenPrs.forWorkspace(allPrs, ws)

        var openedRepo: String? = null
        var openedNum: Long? = null

        composeRule.setContent {
            PrWorkspaceTheme {
                var s by remember {
                    mutableStateOf(
                        WorkspaceQueueUiState(
                            workspace = ws,
                            sections = prioritySections,
                            allOpenPrs = allOpenItems,
                            expandedSections = emptySet(),
                            searchQuery = "",
                            nowMillis = 1_700_000_000_000L,
                        )
                    )
                }
                WorkspaceScreen(
                    state = s,
                    onBack = {},
                    onRefresh = {},
                    onCreatePr = {},
                    onOpenPr = { repo, num -> openedRepo = repo; openedNum = num },
                    onSetRepoFilter = { r -> s = s.copy(repositoryFilter = r) },
                    onLoadMore = {},
                    onDismissBanner = {},
                    onRename = {},
                    onReplaceToken = { _, _ -> },
                    onRemoveWorkspace = {},
                    onSearchChange = { q -> s = s.copy(searchQuery = q) },
                    onToggleSection = { id ->
                        val next = if (id in s.expandedSections) s.expandedSections - id else s.expandedSections + id
                        s = s.copy(expandedSections = next)
                    },
                )
            }
        }

        // 1. All 4 section headers exist and all sections are CLOSED by default.
        composeRule.onNodeWithTag("ws_section_header_NEEDS_ATTENTION").assertIsDisplayed()
        composeRule.onNodeWithTag("ws_section_header_ASSIGNED_TO_ME").assertIsDisplayed()
        composeRule.onNodeWithTag("ws_section_header_MY_OPEN_PRS").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ws_section_header_ALL_OPEN").performScrollTo().assertIsDisplayed()

        assertTrue(headerState("ws_section_header_NEEDS_ATTENTION").contains("collapsed"))
        assertTrue(headerState("ws_section_header_ALL_OPEN").contains("collapsed"))
        composeRule.onNodeWithText("Fix login crash").assertDoesNotExist()
        composeRule.onNodeWithText("Review billing UI").assertDoesNotExist()
        composeRule.onNodeWithText("Refactor auth middleware").assertDoesNotExist()

        // Collapse Load more is hidden while all sections closed.
        composeRule.onNodeWithText("Load more").assertDoesNotExist()
        saveShot("ws_sections_collapsed_default")

        // 2. Expand Assigned to me and All open PRs -> shared PR appears twice without key collision.
        composeRule.onNodeWithTag("ws_section_header_ASSIGNED_TO_ME").performClick()
        composeRule.onNodeWithTag("ws_section_header_ALL_OPEN").performClick()
        composeRule.onNodeWithContentDescription("Assigned to me: Review billing UI in acme/web").assertIsDisplayed()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasContentDescription("All open PRs: Review billing UI in acme/web"))
        composeRule.onNodeWithContentDescription("All open PRs: Review billing UI in acme/web").assertIsDisplayed()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasContentDescription("All open PRs: Refactor auth middleware in acme/auth"))
        composeRule.onNodeWithContentDescription("All open PRs: Refactor auth middleware in acme/auth").assertIsDisplayed()
        saveShot("ws_sections_expanded_all_open")

        // Tap All open-only PR card -> opens correct repo & PR number.
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasContentDescription("All open PRs: Refactor auth middleware in acme/auth"))
        composeRule.onNodeWithContentDescription("All open PRs: Refactor auth middleware in acme/auth").performClick()
        assertEquals("acme/auth", openedRepo)
        assertEquals(42L, openedNum)

        // 3. Search by #number auto-expands matching results across all open PRs and filters non-matches.
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_search_input"))
        composeRule.onNodeWithTag("ws_search_input").performClick()
        composeRule.onNodeWithTag("ws_search_input").performTextInput("#42")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ws_search_input").performImeAction()
        Thread.sleep(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasText("Refactor auth middleware"))
        composeRule.onNodeWithText("Refactor auth middleware").assertIsDisplayed()
        composeRule.onNodeWithText("Review billing UI").assertDoesNotExist()
        composeRule.onNodeWithText("Fix login crash").assertDoesNotExist()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_search_match_count"))
        composeRule.onNodeWithText("1 match").assertIsDisplayed()
        saveShot("ws_search_42")

        // 4. Search with zero matches shows empty state + Clear search restores sections.
        composeRule.onNodeWithTag("ws_search_input").performTextInput("zzzznotfound")
        composeRule.onNodeWithTag("ws_search_input").performImeAction()
        Thread.sleep(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_search_empty"))
        composeRule.onNodeWithTag("ws_search_empty").assertIsDisplayed()
        composeRule.onNodeWithText("Clear search").performClick()
        composeRule.waitForIdle()

        // Clear search returned to previously expanded sections (ASSIGNED_TO_ME & ALL_OPEN were expanded).
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_section_header_ALL_OPEN"))
        assertTrue(headerState("ws_section_header_ALL_OPEN").contains("expanded"))

        // Collapse all via header taps and verify everything hides again.
        composeRule.onNodeWithTag("ws_section_header_ALL_OPEN").performClick()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_section_header_ASSIGNED_TO_ME"))
        composeRule.onNodeWithTag("ws_section_header_ASSIGNED_TO_ME").performClick()
        composeRule.onNodeWithTag("ws_sections_list").performScrollToNode(hasTestTag("ws_section_header_ALL_OPEN"))
        assertTrue(headerState("ws_section_header_ALL_OPEN").contains("collapsed"))
        assertTrue(headerState("ws_section_header_ASSIGNED_TO_ME").contains("collapsed"))
        composeRule.onNodeWithText("Review billing UI").assertDoesNotExist()
    }
}
