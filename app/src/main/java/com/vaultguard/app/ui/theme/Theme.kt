package com.vaultguard.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 视觉体系：墨蓝（稳重、可信）+ 暖金（精致、克制）+ 宣纸白（干净、耐看）。
 * 所有颜色集中在此处维护，页面不出现硬编码的主题色。
 */
object BrandColors {
    /** 解锁页深色渐变底色 */
    val InkDeep = Color(0xFF0D1D2E)
    val InkMid = Color(0xFF1A3654)
    val InkBottom = Color(0xFF102438)
    /** 深色底上的暖金点缀 */
    val Gold = Color(0xFFD9B77C)
    val GoldSoft = Color(0xFFE7CFA3)
    /** 墨蓝浅色底 */
    val InkOnGold = Color(0xFF152739)
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF1C3B5A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD8E4F2),
    onPrimaryContainer = Color(0xFF0B2438),
    inversePrimary = Color(0xFFA9C8E8),
    secondary = Color(0xFF8A6A35),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF3E8D2),
    onSecondaryContainer = Color(0xFF3A2A10),
    tertiary = Color(0xFF2E6B63),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2EAE4),
    onTertiaryContainer = Color(0xFF0D302B),
    background = Color(0xFFF4F5F7),
    onBackground = Color(0xFF141A21),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141A21),
    surfaceVariant = Color(0xFFECEFF4),
    onSurfaceVariant = Color(0xFF5A6472),
    surfaceTint = Color(0xFF1C3B5A),
    inverseSurface = Color(0xFF1F252D),
    inverseOnSurface = Color(0xFFEEF1F5),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    outline = Color(0xFFC4CAD4),
    outlineVariant = Color(0xFFE3E7ED),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE3E6EB),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFBFC),
    surfaceContainer = Color(0xFFF2F4F7),
    surfaceContainerHigh = Color(0xFFEDF0F4),
    surfaceContainerHighest = Color(0xFFE8EBF0)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA9C8E8),
    onPrimary = Color(0xFF0D2A41),
    primaryContainer = Color(0xFF1E3D5C),
    onPrimaryContainer = Color(0xFFD8E4F2),
    inversePrimary = Color(0xFF1C3B5A),
    secondary = Color(0xFFD9B77C),
    onSecondary = Color(0xFF3A2A10),
    secondaryContainer = Color(0xFF42321A),
    onSecondaryContainer = Color(0xFFF3E8D2),
    tertiary = Color(0xFF8FC9BF),
    onTertiary = Color(0xFF0D302B),
    tertiaryContainer = Color(0xFF1E4A44),
    onTertiaryContainer = Color(0xFFD2EAE4),
    background = Color(0xFF0D131A),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF141B23),
    onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF212A35),
    onSurfaceVariant = Color(0xFFA7B2C0),
    surfaceTint = Color(0xFFA9C8E8),
    inverseSurface = Color(0xFFE6EAF0),
    inverseOnSurface = Color(0xFF1A2027),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    outline = Color(0xFF6E7A8A),
    outlineVariant = Color(0xFF2C3643),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF343D4A),
    surfaceDim = Color(0xFF0D131A),
    surfaceContainerLowest = Color(0xFF080C11),
    surfaceContainerLow = Color(0xFF11171F),
    surfaceContainer = Color(0xFF171E27),
    surfaceContainerHigh = Color(0xFF1D252F),
    surfaceContainerHighest = Color(0xFF232C37)
)

/** 中文界面下适当加大行高与字距，标题略收紧字距，观感更沉稳 */
private val AppTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 52.sp, lineHeight = 60.sp, letterSpacing = 0.sp
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 42.sp, lineHeight = 50.sp, letterSpacing = 0.sp
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 34.sp, lineHeight = 42.sp, letterSpacing = 0.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 38.sp, letterSpacing = 0.6.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,
        fontSize = 27.sp, lineHeight = 36.sp, letterSpacing = 1.6.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp, lineHeight = 30.sp, letterSpacing = 0.8.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 28.sp, letterSpacing = 0.3.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.2.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.2.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 26.sp, letterSpacing = 0.3.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 23.sp, letterSpacing = 0.2.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 19.sp, letterSpacing = 0.2.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.6.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.6.sp
    )
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun VaultGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}
