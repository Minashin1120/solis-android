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
    primary = Color(0xFFB85008),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFDEBD8),
    onPrimaryContainer = Color(0xFF471B00),
    secondary = Color(0xFF3E4C66),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7ECF5),
    onSecondaryContainer = Color(0xFF182235),
    tertiary = Color(0xFF2E6B5E),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF7F5F0),
    onBackground = Color(0xFF171614),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171614),
    surfaceVariant = Color(0xFFEFECE4),
    onSurfaceVariant = Color(0xFF5D5A53),
    outline = Color(0xFFE2DDD3),
    outlineVariant = Color(0xFFE9E5DC),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
)

private val ModernDarkColors = darkColorScheme(
    primary = Color(0xFFF2A45A),
    onPrimary = Color(0xFF2B1400),
    primaryContainer = Color(0xFF3A2411),
    onPrimaryContainer = Color(0xFFFFDEC0),
    secondary = Color(0xFFA9B7D0),
    onSecondary = Color(0xFF131D2E),
    secondaryContainer = Color(0xFF222B3B),
    onSecondaryContainer = Color(0xFFDFE7F5),
    tertiary = Color(0xFF66C7B3),
    onTertiary = Color(0xFF072922),
    background = Color(0xFF0E1014),
    onBackground = Color(0xFFF0EDE6),
    surface = Color(0xFF161920),
    onSurface = Color(0xFFF0EDE6),
    surfaceVariant = Color(0xFF202530),
    onSurfaceVariant = Color(0xFFA7A39A),
    outline = Color(0xFF2B303C),
    outlineVariant = Color(0xFF252A36),
    error = Color(0xFFFF7A7A),
    onError = Color(0xFF330808),
)

private val SolisTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, lineHeight = 25.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp),
)

private val ModernSolisTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp, letterSpacing = (-0.15).sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp, letterSpacing = (-0.1).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 24.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 21.sp, letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp),
)

/** Theme-aware semantic colors shared across all screens and both UI modes. */
data class SolisSemanticColors(
    val likeActive: Color,
    val repostActive: Color,
    val bookmarkActive: Color,
    val warning: Color,
    val subtleSurface: Color,
    val cardBorder: Color,
    val scrim: Color,
    val threadLine: Color,
)

private val ClassicLightSemanticColors = SolisSemanticColors(
    likeActive = Color(0xFFE0245E),
    repostActive = Color(0xFF00BA7C),
    bookmarkActive = Color(0xFF1D9BF0),
    warning = Color(0xFFD97706),
    subtleSurface = Color(0xFFF7F9F9),
    cardBorder = Color(0xFFEFF3F4),
    scrim = Color(0x99000000),
    threadLine = Color(0xFFCFD9DE),
)

private val ClassicDarkSemanticColors = SolisSemanticColors(
    likeActive = Color(0xFFF91880),
    repostActive = Color(0xFF00BA7C),
    bookmarkActive = Color(0xFF1D9BF0),
    warning = Color(0xFFF59E0B),
    subtleSurface = Color(0xFF16181C),
    cardBorder = Color(0xFF2F3336),
    scrim = Color(0xB3000000),
    threadLine = Color(0xFF3E4144),
)

private val ModernLightSemanticColors = SolisSemanticColors(
    likeActive = Color(0xFFD93860),
    repostActive = Color(0xFF2E6B5E),
    bookmarkActive = Color(0xFFB85008),
    warning = Color(0xFFC26D0A),
    subtleSurface = Color(0xFFF7F5F0),
    cardBorder = Color(0xFFE7E2D8),
    scrim = Color(0x9912100E),
    threadLine = Color(0xFFD7D1C5),
)

private val ModernDarkSemanticColors = SolisSemanticColors(
    likeActive = Color(0xFFFF5C8A),
    repostActive = Color(0xFF66C7B3),
    bookmarkActive = Color(0xFFF2A45A),
    warning = Color(0xFFF4B65E),
    subtleSurface = Color(0xFF1C2029),
    cardBorder = Color(0xFF282D3A),
    scrim = Color(0xB308090C),
    threadLine = Color(0xFF383F50),
)

/** Visual-only layout tokens for the optional UI refresh mode. */
data class SolisUiTokens(
    val refresh: Boolean,
    val timelineHorizontalMargin: Dp,
    val postCardVerticalMargin: Dp,
    val postCardCornerRadius: Dp,
    val quotedCardCornerRadius: Dp,
    val sectionCardCornerRadius: Dp,
    val mediaCornerRadius: Dp,
    val postCardHorizontalPadding: Dp,
    val postCardVerticalPadding: Dp,
    val bottomNavCornerRadius: Dp,
    val bottomNavHorizontalPadding: Dp,
    val bottomNavVerticalPadding: Dp,
    val topBarTitleWeight: FontWeight,
    val topBarMatchesBackground: Boolean,
    val useCardDividers: Boolean,
) {
    companion object {
        fun forMode(refresh: Boolean): SolisUiTokens =
            if (refresh) RefreshUiTokens else ClassicUiTokens
    }
}

private val ClassicUiTokens = SolisUiTokens(
    refresh = false,
    timelineHorizontalMargin = 0.dp,
    postCardVerticalMargin = 0.dp,
    postCardCornerRadius = 0.dp,
    quotedCardCornerRadius = 12.dp,
    sectionCardCornerRadius = 12.dp,
    mediaCornerRadius = 12.dp,
    postCardHorizontalPadding = 16.dp,
    postCardVerticalPadding = 12.dp,
    bottomNavCornerRadius = 0.dp,
    bottomNavHorizontalPadding = 0.dp,
    bottomNavVerticalPadding = 0.dp,
    topBarTitleWeight = FontWeight.Black,
    topBarMatchesBackground = false,
    useCardDividers = true,
)

private val RefreshUiTokens = SolisUiTokens(
    refresh = true,
    timelineHorizontalMargin = 12.dp,
    postCardVerticalMargin = 5.dp,
    postCardCornerRadius = 20.dp,
    quotedCardCornerRadius = 14.dp,
    sectionCardCornerRadius = 18.dp,
    mediaCornerRadius = 14.dp,
    postCardHorizontalPadding = 16.dp,
    postCardVerticalPadding = 14.dp,
    bottomNavCornerRadius = 22.dp,
    bottomNavHorizontalPadding = 10.dp,
    bottomNavVerticalPadding = 4.dp,
    topBarTitleWeight = FontWeight.Bold,
    topBarMatchesBackground = true,
    useCardDividers = false,
)

val LocalSolisUiTokens = staticCompositionLocalOf { ClassicUiTokens }
val LocalSolisSemanticColors = staticCompositionLocalOf { ClassicLightSemanticColors }

/** Whether adult-post images are blurred (body text is never blurred). */
val LocalAdultImageBlurEnabled = staticCompositionLocalOf { true }

@Composable
fun SolisTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    uiRefreshMode: Boolean = false,
    adultImageBlurEnabled: Boolean = true,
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
    val semanticColors = when {
        uiRefreshMode && dark -> ModernDarkSemanticColors
        uiRefreshMode -> ModernLightSemanticColors
        dark -> ClassicDarkSemanticColors
        else -> ClassicLightSemanticColors
    }
    val typography = if (uiRefreshMode) ModernSolisTypography else SolisTypography
    val tokens = SolisUiTokens.forMode(uiRefreshMode)
    CompositionLocalProvider(
        LocalSolisUiTokens provides tokens,
        LocalSolisSemanticColors provides semanticColors,
        LocalAdultImageBlurEnabled provides adultImageBlurEnabled,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
