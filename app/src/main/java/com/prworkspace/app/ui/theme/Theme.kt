package com.prworkspace.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

enum class ThemeMode { SYSTEM, LIGHT, DARK }

private val LightColors = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF334155),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9),
    background = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFB91C1C),
    errorContainer = Color(0xFFFEE2E2),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF0B1E3D),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFFCBD5E1),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF334155),
    onSecondaryContainer = Color(0xFFF1F5F9),
    surface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFF1E293B),
    background = Color(0xFF020617),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF475569),
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF7F1D1D),
)

@Immutable
data class AppSemanticColors(
    val attention: Color,
    val onAttention: Color,
    val attentionContainer: Color,
    val success: Color,
    val diffAddBg: Color,
    val diffAddText: Color,
    val diffDelBg: Color,
    val diffDelText: Color,
    val diffHunkBg: Color,
    val diffHunkText: Color,
)

private val LightSemantic = AppSemanticColors(
    attention = Color(0xFFB45309),
    onAttention = Color.White,
    attentionContainer = Color(0xFFFEF3C7),
    success = Color(0xFF15803D),
    diffAddBg = Color(0xFFE6FFEC),
    diffAddText = Color(0xFF0F172A),
    diffDelBg = Color(0xFFFFEBE9),
    diffDelText = Color(0xFF0F172A),
    diffHunkBg = Color(0xFFDBEAFE),
    diffHunkText = Color(0xFF1E3A8A),
)

private val DarkSemantic = AppSemanticColors(
    attention = Color(0xFFFBBF24),
    onAttention = Color(0xFF1C1917),
    attentionContainer = Color(0xFF422006),
    success = Color(0xFF4ADE80),
    diffAddBg = Color(0xFF12261E),
    diffAddText = Color(0xFFE2E8F0),
    diffDelBg = Color(0xFF2D1517),
    diffDelText = Color(0xFFE2E8F0),
    diffHunkBg = Color(0xFF172554),
    diffHunkText = Color(0xFFBFDBFE),
)

val LocalSemanticColors = staticCompositionLocalOf { LightSemantic }

val LocalSemantic: AppSemanticColors
    @Composable get() = LocalSemanticColors.current

@Composable
fun PrWorkspaceTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = if (dark) DarkColors else LightColors
    androidx.compose.runtime.CompositionLocalProvider(
        LocalSemanticColors provides (if (dark) DarkSemantic else LightSemantic)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}
