package com.prworkspace.app

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.update.AvailableUpdate
import com.prworkspace.app.core.update.ReleaseAssetInfo
import com.prworkspace.app.core.update.ReleaseMetadata
import com.prworkspace.app.feature.settings.AppUpdateDialogContent
import com.prworkspace.app.feature.settings.UpdateUiState
import com.prworkspace.app.ui.theme.PrWorkspaceTheme
import com.prworkspace.app.ui.theme.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateDialogLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun updateDialogButtonsDoNotOverlapOnNarrowScreen() {
        val meta = ReleaseMetadata(
            schemaVersion = 1, versionCode = 6, versionName = "0.1.0-dev.6",
            commitSha = "38e0d63ba0a17fe220330c1cfdc078a54c65fed7", apkAssetName = "app-release.apk",
            apkSha256 = "a".repeat(64), minSdk = 26,
        )
        val update = AvailableUpdate(
            versionCode = 6, versionName = "0.1.0-dev.6", commitSha = "38e0d63ba0a1",
            releaseTag = "v0.1.0-dev.6", releaseNotes = "Automated release notes line 1\nline 2",
            releaseHtmlUrl = "https://github.com/artsiom6666/git_app/releases/tag/v0.1.0-dev.6",
            metadata = meta,
            apkAsset = ReleaseAssetInfo(1L, "app-release.apk", 100L, "https://github.com/artsiom6666/git_app/releases/download/v0.1.0-dev.6/app-release.apk"),
        )

        composeRule.setContent {
            PrWorkspaceTheme(mode = ThemeMode.LIGHT) {
                AppUpdateDialogContent(
                    state = UpdateUiState(
                        availableUpdate = update,
                        showUpdateDialog = true,
                        installedVersionLabel = "0.1.0-dev.2 (2)",
                    ),
                    onDismissLater = {}, onDismissStatus = {}, onConfirmAction = {}, onOpenRelease = {},
                )
            }
        }

        val later = composeRule.onNodeWithText("Later").getBoundsInRoot()
        val download = composeRule.onNodeWithText("Download and install").getBoundsInRoot()
        val openRelease = composeRule.onNodeWithText("Open release in browser").getBoundsInRoot()

        assertFalse("Later must not overlap Download and install", overlaps(later, download))
        assertFalse("Later must not overlap Open release", overlaps(later, openRelease))
        assertFalse("Download and install must not overlap Open release", overlaps(download, openRelease))

        Thread.sleep(400)
        val bmp = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val out = java.io.File(ctx.filesDir, "update_dialog_fixed.png")
        java.io.FileOutputStream(out).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun overlaps(a: DpRect, b: DpRect): Boolean = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}
