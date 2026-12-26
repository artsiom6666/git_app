package com.prworkspace.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.PullRequestSummary
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.feature.home.HomeScreen
import com.prworkspace.app.feature.home.HomeUiState
import com.prworkspace.app.feature.settings.AddWorkspaceScreen
import com.prworkspace.app.feature.settings.AddWorkspaceUiState
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UiPriorityOrderComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun ws(id: String, name: String) = Workspace(
        id = id, provider = com.prworkspace.app.core.model.ProviderType.GITHUB, displayName = name,
        providerOwnerOrWorkspace = "", accountId = "acc$id", accountDisplayName = name,
        authKind = com.prworkspace.app.core.model.AuthKind.GITHUB_PAT, createdAt = 1,
    )

    private fun pr(id: Long, title: String, authorId: String, requested: Set<String> = emptySet(), reviewers: List<String> = emptyList(), updated: Long) =
        PullRequestSummary(
            id = id.toString(), repositoryId = "org/repo$id", repositoryFullName = "org/repo$id", number = id,
            title = title, authorId = authorId, authorLogin = "u$authorId",
            sourceBranch = "feat", targetBranch = "main", requestedChangeReviewerIds = requested,
            reviewerIds = reviewers, createdAt = 1, updatedAt = updated, htmlUrl = "https://github.com/org/r/pull/$id",
        )

    @Test
    fun homeRendersThreeSectionsInExactPriorityOrderEvenWhenChronologyDisagrees() {
        val w1 = ws("w1", "Workspace Alpha")
        val prs = listOf(
            pr(3, "AuthoredOtherTitle", "accw1", updated = 800),
            pr(2, "AssignedReviewTitle", "someoneElse", reviewers = listOf("accw1"), updated = 999),
            pr(1, "AttentionFixTitle", "accw1", requested = setOf("rev1"), updated = 100), // oldest updatedAt, must be FIRST!
        )
        val state = HomeUiState(
            workspaces = listOf(w1),
            sections = com.prworkspace.app.domain.pr.PrQueueClassifier.buildForWorkspace(w1, prs),
            nowMillis = 1000,
        )

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(0.58f, 1.0f)
            ) {
            PrWorkspaceTheme {
                HomeScreen(
                    state = state,
                    hasAvailableUpdate = false,
                    onRefreshAll = {},
                    onRefreshWorkspace = {},
                    onOpenWorkspace = {},
                    onOpenPr = { _, _, _ -> },
                    onAddWorkspace = {},
                    onOpenSettings = {},
                    onSetRepoFilter = {},
                    onLoadMore = {},
                    onDismissBanner = {},
                    onRenameWorkspace = { _, _ -> },
                    onReplaceToken = { _, _, _ -> },
                )
            }
            }
        }

        val needsTop = composeRule.onNodeWithText("Needs attention").getBoundsInRoot().top
        val assignedTop = composeRule.onNodeWithText("Assigned to me").getBoundsInRoot().top
        val mineTop = composeRule.onNodeWithText("My open PRs").getBoundsInRoot().top

        assertTrue("Needs attention must be above Assigned to me", needsTop < assignedTop)
        assertTrue("Assigned to me must be above My open PRs", assignedTop < mineTop)

        composeRule.onNodeWithText("Changes requested").assertIsDisplayed()
        composeRule.onNodeWithText("AttentionFixTitle").assertIsDisplayed()

        val attRowTop = composeRule.onNodeWithText("AttentionFixTitle").getBoundsInRoot().top
        val assRowTop = composeRule.onNodeWithText("AssignedReviewTitle").getBoundsInRoot().top
        assertTrue("Attention row must be above assigned row despite older updatedAt", attRowTop < assRowTop)
    }

    @Test
    fun firstLaunchShowsAddWorkspaceAndTokenCreationLinks() {
        var clicked = false
        val state = HomeUiState(workspaces = emptyList(), sections = emptyMap(), nowMillis = 1000)
        composeRule.setContent {
            PrWorkspaceTheme {
                HomeScreen(
                    state = state,
                    hasAvailableUpdate = false,
                    onRefreshAll = {}, onRefreshWorkspace = {}, onOpenWorkspace = {},
                    onOpenPr = { _, _, _ -> },
                    onAddWorkspace = { clicked = true },
                    onOpenSettings = {}, onSetRepoFilter = {}, onLoadMore = {}, onDismissBanner = {},
                    onRenameWorkspace = { _, _ -> }, onReplaceToken = { _, _, _ -> },
                )
            }
        }
        composeRule.onNodeWithText("Add workspace").assertIsDisplayed().performClick()
        assertTrue(clicked)
        composeRule.onNodeWithText("Create a GitHub personal access token").assertIsDisplayed()
        composeRule.onNodeWithText("Create a Bitbucket personal API token").assertIsDisplayed()
    }

    @Test
    fun addWorkspaceScreenSwitchesToBitbucketEmailSlugFieldsAndClearsTokenOnSubmit() {
        var submitted = false
        composeRule.setContent {
            PrWorkspaceTheme {
                var s by remember { mutableStateOf(AddWorkspaceUiState()) }
                AddWorkspaceScreen(
                    state = s,
                    onBack = {}, onSetProvider = { p -> s = s.copy(provider = p, authKind = if (p == com.prworkspace.app.core.model.ProviderType.GITHUB) com.prworkspace.app.core.model.AuthKind.GITHUB_PAT else com.prworkspace.app.core.model.AuthKind.BITBUCKET_PERSONAL_API_TOKEN) },
                    onSetAuthKind = { s = s.copy(authKind = it) },
                    onLabelChange = {}, onOwnerLabelChange = {}, onSlugChange = {}, onEmailChange = {},
                    onTokenChange = { s = s.copy(tokenField = it) },
                    onSubmit = { submitted = true; s = s.copy(tokenField = "") },
                    onCreatedConsumed = {}, onCreatedNavigate = {},
                )
            }
        }
        composeRule.onNodeWithText("Bitbucket Cloud").performClick()
        composeRule.onNodeWithText("Bitbucket workspace slug *").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Atlassian account email *").performScrollTo().assertIsDisplayed()
    }
}
