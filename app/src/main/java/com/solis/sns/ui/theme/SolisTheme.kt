package com.solis.sns.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solis.sns.data.local.prefs.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF0F1419),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEFF3F4),
    onPrimaryContainer = Color(0xFF0F1419),
    secondary = Color(0xFF536471),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF7F9F9),
    onSecondaryContainer = Color(0xFF0F1419),
    tertiary = Color(0xFF1D9BF0),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0F1419),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F1419),
    surfaceVariant = Color(0xFFF7F9F9),
    onSurfaceVariant = Color(0xFF536471),
    outline = Color(0xFFEFF3F4),
    outlineVariant = Color(0xFFCFD9DE),
    error = Color(0xFFD93025),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFE7E9EA),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF16181C),
    onPrimaryContainer = Color(0xFFE7E9EA),
    secondary = Color(0xFF71767B),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF16181C),
    onSecondaryContainer = Color(0xFFE7E9EA),
    tertiary = Color(0xFF1D9BF0),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFF000000),
    onBackground = Color(0xFFE7E9EA),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFE7E9EA),
    surfaceVariant = Color(0xFF16181C),
    onSurfaceVariant = Color(0xFF71767B),
    outline = Color(0xFF2F3336),
    outlineVariant = Color(0xFF3E4144),
    error = Color(0xFFF4212E),
    onError = Color(0xFFFFFFFF),
)

private val ModernLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8EEFF),
    onPrimaryContainer = Color(0xFF142B66),
    secondary = Color(0xFF5B6475),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEEF2F8),
    onSecondaryContainer = Color(0xFF1B2436),
    tertiary = Color(0xFF6D5DF6),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFEEF2F8),
    onSurfaceVariant = Color(0xFF5F6B7D),
    outline = Color(0xFFDCE3EE),
    outlineVariant = Color(0xFFE6EBF2),
    error = Color(0xFFD93025),
    onError = Color(0xFFFFFFFF),
)

private val ModernDarkColors = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF0A1A3A),
    primaryContainer = Color(0xFF17233C),
    onPrimaryContainer = Color(0xFFDCE8FF),
    secondary = Color(0xFFAAB4C5),
    onSecondary = Color(0xFF111827),
    secondaryContainer = Color(0xFF202633),
    onSecondaryContainer = Color(0xFFE5EAF3),
    tertiary = Color(0xFFB7A8FF),
    onTertiary = Color(0xFF1A123D),
    background = Color(0xFF0B0D12),
    onBackground = Color(0xFFEDF1F8),
    surface = Color(0xFF141820),
    onSurface = Color(0xFFEDF1F8),
    surfaceVariant = Color(0xFF1D2330),
    onSurfaceVariant = Color(0xFFA5B0C2),
    outline = Color(0xFF2A3140),
    outlineVariant = Color(0xFF353D4E),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0808),
)

private val SolisTypography = Typography(
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp),
)

private val ModernSolisTypography = Typography(
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp),
)

/** Visual-only layout tokens for the optional UI refresh mode. */
data class SolisUiTokens(
    val refresh: Boolean,
    val timelineHorizontalMargin: Dp,
    val postCardVerticalMargin: Dp,
    val postCardCornerRadius: Dp,
    val postCardHorizontalPadding: Dp,
    val postCardVerticalPadding: Dp,
    val bottomNavCornerRadius: Dp,
    val bottomNavHorizontalPadding: Dp,
    val bottomNavVerticalPadding: Dp,
    val topBarTitleWeight: FontWeight,
)

private val ClassicUiTokens = SolisUiTokens(
    refresh = false,
    timelineHorizontalMargin = 0.dp,
    postCardVerticalMargin = 0.dp,
    postCardCornerRadius = 0.dp,
    postCardHorizontalPadding = 16.dp,
    postCardVerticalPadding = 12.dp,
    bottomNavCornerRadius = 0.dp,
    bottomNavHorizontalPadding = 0.dp,
    bottomNavVerticalPadding = 0.dp,
    topBarTitleWeight = FontWeight.Black,
)

private val RefreshUiTokens = SolisUiTokens(
    refresh = true,
    timelineHorizontalMargin = 12.dp,
    postCardVerticalMargin = 6.dp,
    postCardCornerRadius = 20.dp,
    postCardHorizontalPadding = 16.dp,
    postCardVerticalPadding = 16.dp,
    bottomNavCornerRadius = 24.dp,
    bottomNavHorizontalPadding = 12.dp,
    bottomNavVerticalPadding = 8.dp,
    topBarTitleWeight = FontWeight.Bold,
)

val LocalSolisUiTokens = staticCompositionLocalOf { ClassicUiTokens }

@Composable
fun SolisTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    uiRefreshMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colorScheme = when {
        uiRefreshMode && dark -> ModernDarkColors
        uiRefreshMode -> ModernLightColors
        dark -> DarkColors
        else -> LightColors
    }
    val typography = if (uiRefreshMode) ModernSolisTypography else SolisTypography
    val tokens = if (uiRefreshMode) RefreshUiTokens else ClassicUiTokens
    CompositionLocalProvider(LocalSolisUiTokens provides tokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
