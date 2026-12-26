package com.prworkspace.app

import com.prworkspace.app.ui.theme.DarkColors
import com.prworkspace.app.ui.theme.DarkSemantic
import com.prworkspace.app.ui.theme.LightColors
import com.prworkspace.app.ui.theme.LightSemantic
import com.prworkspace.app.ui.theme.wcagContrastRatio
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    @Test
    fun darkThemeBodySecondaryLinkAndDiffColorsMeetWcagAA() {
        val surfaces = listOf(
            DarkColors.background,
            DarkColors.surface,
            DarkColors.surfaceContainerLow,
            DarkColors.surfaceContainer,
            DarkColors.surfaceVariant,
        )
        for (bg in surfaces) {
            val bodyRatio = wcagContrastRatio(DarkColors.onSurface, bg)
            val secondaryRatio = wcagContrastRatio(DarkColors.onSurfaceVariant, bg)
            assertTrue("Dark onSurface on $bg ratio=$bodyRatio must be >= 4.5", bodyRatio >= 4.5f)
            assertTrue("Dark onSurfaceVariant on $bg ratio=$secondaryRatio must be >= 4.5", secondaryRatio >= 4.5f)
        }
        val linkOnCard = wcagContrastRatio(DarkColors.primary, DarkColors.surfaceContainerLow)
        assertTrue("Dark link/primary on card ratio=$linkOnCard must be >= 4.5", linkOnCard >= 4.5f)

        assertTrue(wcagContrastRatio(DarkSemantic.diffAddText, DarkSemantic.diffAddBg) >= 4.5f)
        assertTrue(wcagContrastRatio(DarkSemantic.diffDelText, DarkSemantic.diffDelBg) >= 4.5f)
        assertTrue(wcagContrastRatio(DarkSemantic.diffHunkText, DarkSemantic.diffHunkBg) >= 4.5f)
        assertTrue(wcagContrastRatio(DarkColors.onSurface, DarkSemantic.diffAddBg) >= 4.5f)
        assertTrue(wcagContrastRatio(DarkColors.onSurface, DarkSemantic.diffDelBg) >= 4.5f)
        assertTrue("Dark attention color on dark card", wcagContrastRatio(DarkSemantic.attention, DarkColors.surfaceContainerLow) >= 4.5f)
        // Inline code chip text in dark: onSurface on surfaceVariant (used as codeBg)
        assertTrue("Dark inline code contrast", wcagContrastRatio(DarkColors.onSurface, DarkColors.surfaceVariant) >= 4.5f)
    }

    @Test
    fun lightThemeBodySecondaryLinkAndDiffColorsMeetWcagAA() {
        val surfaces = listOf(
            LightColors.background,
            LightColors.surface,
            LightColors.surfaceContainerLow,
            LightColors.surfaceContainer,
            LightColors.surfaceVariant,
        )
        for (bg in surfaces) {
            assertTrue(wcagContrastRatio(LightColors.onSurface, bg) >= 4.5f)
            assertTrue(wcagContrastRatio(LightColors.onSurfaceVariant, bg) >= 4.5f)
        }
        assertTrue(wcagContrastRatio(LightColors.primary, LightColors.surfaceContainerLow) >= 4.5f)
        assertTrue(wcagContrastRatio(LightSemantic.diffAddText, LightSemantic.diffAddBg) >= 4.5f)
        assertTrue(wcagContrastRatio(LightSemantic.diffDelText, LightSemantic.diffDelBg) >= 4.5f)
        assertTrue(wcagContrastRatio(LightSemantic.diffHunkText, LightSemantic.diffHunkBg) >= 4.5f)
        assertTrue(wcagContrastRatio(LightSemantic.attention, LightColors.surfaceContainerLow) >= 4.5f)
    }
}
