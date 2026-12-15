package com.voxen.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.voxen.app.core.model.ThemeMode

/**
 * Voxen 专属 "Ink & Paper（墨与纸）" 极简商业视觉系统：
 * 95% 高定黑白灰层级 + 极细 0.5dp 边界 + 克制的语义色，彻底告别默认 Material 工程感。
 */
@Immutable
data class VoxenColors(
    val canvas: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val surfacePressed: Color,
    val hairline: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val accentFill: Color,
    val onAccentFill: Color,
    val infoBlue: Color,
    val successGreen: Color,
    val dangerRed: Color,
    val isDark: Boolean,
)

private val LightVoxenColors = VoxenColors(
    canvas = Color(0xFFF7F7F5),
    surface = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFEEEEEC),
    surfacePressed = Color(0xFFE4E4E0),
    hairline = Color(0xFFE6E6E2),
    inkPrimary = Color(0xFF141414),
    inkSecondary = Color(0xFF646469),
    inkMuted = Color(0xFF9A9AA0),
    accentFill = Color(0xFF141414),
    onAccentFill = Color(0xFFFFFFFF),
    infoBlue = Color(0xFF3B6EF6),
    successGreen = Color(0xFF1F9D63),
    dangerRed = Color(0xFFD64541),
    isDark = false,
)

private val DarkVoxenColors = VoxenColors(
    canvas = Color(0xFF0D0D0F),
    surface = Color(0xFF161619),
    surfaceSubtle = Color(0xFF212126),
    surfacePressed = Color(0xFF2B2B31),
    hairline = Color(0xFF27272D),
    inkPrimary = Color(0xFFF5F5F3),
    inkSecondary = Color(0xFFA0A0A8),
    inkMuted = Color(0xFF6B6B73),
    accentFill = Color(0xFFF5F5F3),
    onAccentFill = Color(0xFF121214),
    infoBlue = Color(0xFF5B87FF),
    successGreen = Color(0xFF2DC07A),
    dangerRed = Color(0xFFE85D58),
    isDark = true,
)

val LocalVoxenColors = staticCompositionLocalOf { LightVoxenColors }

private val VoxenTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 31.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun VoxenTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = if (dark) DarkVoxenColors else LightVoxenColors
    val m3Scheme = if (dark) {
        darkColorScheme(
            primary = colors.accentFill,
            onPrimary = colors.onAccentFill,
            background = colors.canvas,
            onBackground = colors.inkPrimary,
            surface = colors.surface,
            onSurface = colors.inkPrimary,
            surfaceVariant = colors.surfaceSubtle,
            onSurfaceVariant = colors.inkSecondary,
            outline = colors.hairline,
            error = colors.dangerRed,
        )
    } else {
        lightColorScheme(
            primary = colors.accentFill,
            onPrimary = colors.onAccentFill,
            background = colors.canvas,
            onBackground = colors.inkPrimary,
            surface = colors.surface,
            onSurface = colors.inkPrimary,
            surfaceVariant = colors.surfaceSubtle,
            onSurfaceVariant = colors.inkSecondary,
            outline = colors.hairline,
            error = colors.dangerRed,
        )
    }

    CompositionLocalProvider(LocalVoxenColors provides colors) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = VoxenTypography,
            content = content,
        )
    }
}

object VoxenPalette {
    val current: VoxenColors
        @Composable get() = LocalVoxenColors.current

    // 悬浮球恒定墨黑体系（保证在任意浅/深色第三方 App 之上皆清晰优雅）
    val OrbInk = Color(0xFF141414)
    val OrbDimmed = Color(0xFF6B6B70)
    val OrbSurface = Color(0xFF1B1B1E)
    val OrbSweep = Color(0xFF47474C)
    val OrbButton = Color(0xFF343439)
    val OrbWhite = Color(0xFFF8F8F8)
    val OrbSecondaryText = Color(0xFFA7A7AE)
    val OrbInfoBlue = Color(0xFF4D7CFE)
    val OrbErrorRed = Color(0xFFE5534B)
}
