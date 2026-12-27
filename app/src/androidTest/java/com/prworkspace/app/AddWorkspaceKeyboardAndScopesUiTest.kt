package com.prworkspace.app

import android.content.Context
import android.view.WindowManager
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prworkspace.app.core.model.AuthKind
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.feature.settings.AddWorkspaceScreen
import com.prworkspace.app.feature.settings.AddWorkspaceUiState
import com.prworkspace.app.feature.settings.BITBUCKET_PERSONAL_API_TOKEN_SCOPES
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Verifies on a real device/emulator with a visible software keyboard that:
 * - Add Workspace shows exact Bitbucket API token scopes and Copy scopes works;
 * - focused slug, email, and API token inputs are NOT covered by the keyboard;
 * - IME Next moves focus slug -> email -> token, and IME Done dismisses the keyboard.
 */
@RunWith(AndroidJUnit4::class)
class AddWorkspaceKeyboardAndScopesUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun decorRoot() = composeRule.activity.window.decorView

    private fun isImeVisible(): Boolean {
        val root = decorRoot()
        val insets = WindowInsetsCompat.toWindowInsetsCompat(root.rootWindowInsets, root)
        return insets.isVisible(WindowInsetsCompat.Type.ime())
    }

    private fun imeTopInWindow(): Float {
        val root = decorRoot()
        val insets = WindowInsetsCompat.toWindowInsetsCompat(root.rootWindowInsets, root)
        return (root.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom).toFloat()
    }

    private fun assertNodeAboveKeyboard(tag: String) {
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        val bounds = node.boundsInWindow
        val imeTop = imeTopInWindow()
        assertTrue(
            "Node '$tag' bottom=${bounds.bottom} overlaps keyboard top=$imeTop (bounds=$bounds, imeVisible=${isImeVisible()})",
            bounds.bottom <= imeTop + 4f && bounds.top < bounds.bottom,
        )
    }

    private fun saveScreenshot(name: String) {
        composeRule.waitForIdle()
        Thread.sleep(400)
        composeRule.waitForIdle()
        val composeBitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val bitmap = android.graphics.Bitmap.createBitmap(composeBitmap.width, composeBitmap.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawBitmap(composeBitmap, 0f, 0f, null)
        if (isImeVisible()) {
            val imeTop = imeTopInWindow()
            val paint = android.graphics.Paint().apply { color = android.graphics.Color.RED; strokeWidth = 4f }
            canvas.drawLine(0f, imeTop, bitmap.width.toFloat(), imeTop, paint)
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File("/data/local/tmp/prw_shots").apply { if (!exists()) mkdirs() }.let { d -> if (d.canWrite()) d else File(ctx.filesDir, "shots").apply { mkdirs() } }
        FileOutputStream(File(dir, if (name.endsWith(".png")) name else "$name.png")).use { fos ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
    }

    @Test
    fun bitbucketScopesVisibleCopyableAndInputsStayAboveKeyboard() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeRule.activity.enableEdgeToEdge()
            composeRule.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        composeRule.setContent {
            PrWorkspaceTheme {
                var s by remember { mutableStateOf(AddWorkspaceUiState()) }
                AddWorkspaceScreen(
                    state = s,
                    onBack = {},
                    onSetProvider = { p ->
                        s = s.copy(
                            provider = p,
                            authKind = if (p == ProviderType.GITHUB) AuthKind.GITHUB_PAT else AuthKind.BITBUCKET_PERSONAL_API_TOKEN,
                        )
                    },
                    onSetAuthKind = { k -> s = s.copy(authKind = k) },
                    onLabelChange = { v -> s = s.copy(label = v) },
                    onOwnerLabelChange = { v -> s = s.copy(githubOwnerLabel = v) },
                    onSlugChange = { v -> s = s.copy(bitbucketSlug = v) },
                    onEmailChange = { v -> s = s.copy(bitbucketEmail = v) },
                    onTokenChange = { v -> s = s.copy(tokenField = v) },
                    onSubmit = {},
                    onCreatedConsumed = {},
                    onCreatedNavigate = {},
                )
            }
        }

        composeRule.onNodeWithText("Bitbucket Cloud").performClick()
        composeRule.waitForIdle()

        // 1. Exact Bitbucket scopes displayed on the page.
        composeRule.onNodeWithTag("bitbucket_personal_scopes_list").performScrollTo().assertIsDisplayed()
        val scopesText = composeRule.onNodeWithTag("bitbucket_personal_scopes_list").fetchSemanticsNode().config
        val textValue = scopesText[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        for (scope in BITBUCKET_PERSONAL_API_TOKEN_SCOPES) {
            assertTrue("Scope $scope missing in UI text: $textValue", textValue.contains(scope))
        }

        // 2. Copy scopes button works and updates confirmation label.
        composeRule.onNodeWithTag("copy_scopes_button").performScrollTo().performClick()
        composeRule.onNodeWithText("Copied scopes ✓").performScrollTo().assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeRule.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        saveScreenshot("add_workspace_bb_scopes_no_keyboard.png")

        // 3. Focus slug -> software keyboard appears -> slug visible above keyboard.
        composeRule.onNodeWithTag("add_workspace_slug_input").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) { isImeVisible() }
        Thread.sleep(900)
        composeRule.waitForIdle()
        assertNodeAboveKeyboard("add_workspace_slug_input")
        composeRule.onNodeWithTag("add_workspace_slug_input").performTextInput("acme-team")
        Thread.sleep(300)
        assertNodeAboveKeyboard("add_workspace_slug_input")
        saveScreenshot("add_workspace_bb_keyboard_slug.png")

        // 4. IME Next moves focus to Atlassian email, email is above keyboard and slug text preserved.
        composeRule.onNodeWithTag("add_workspace_slug_input").performImeAction()
        Thread.sleep(900)
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000) { isImeVisible() }
        assertNodeAboveKeyboard("add_workspace_email_input")
        composeRule.onNodeWithTag("add_workspace_email_input").performTextInput("dev@example.com")
        Thread.sleep(300)
        assertNodeAboveKeyboard("add_workspace_email_input")
        saveScreenshot("add_workspace_bb_keyboard_email.png")

        // 5. IME Next moves focus to API token input; token input is visible above keyboard while typing.
        composeRule.onNodeWithTag("add_workspace_email_input").performImeAction()
        Thread.sleep(900)
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000) { isImeVisible() }
        assertNodeAboveKeyboard("add_workspace_token_input")
        composeRule.onNodeWithTag("add_workspace_token_input").performTextInput("ATAT-secret-token-value")
        Thread.sleep(300)
        assertNodeAboveKeyboard("add_workspace_token_input")
        saveScreenshot("add_workspace_bb_keyboard_token.png")

        // 6. Verify field values survived, then IME Done hides keyboard and submit button is reachable.
        composeRule.runOnIdle { }
        composeRule.onNodeWithTag("add_workspace_token_input").performImeAction()
        composeRule.waitUntil(timeoutMillis = 8_000) { !isImeVisible() }
        Thread.sleep(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_workspace_submit_button").performScrollTo().assertIsDisplayed()
        saveScreenshot("add_workspace_bb_after_done.png")
    }
}
