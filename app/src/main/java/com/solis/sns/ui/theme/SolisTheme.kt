package com.solis.sns.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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

@Composable
fun SolisTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = SolisTypography,
        content = content,
    )
}
