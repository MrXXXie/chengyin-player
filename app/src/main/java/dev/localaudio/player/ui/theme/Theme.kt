package dev.localaudio.player.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Obsidian = Color(0xFF0A0C10)
val Surface1 = Color(0xFF12161C)
val Surface2 = Color(0xFF1A2029)
val Surface3 = Color(0xFF252D3A)
val Amber = Color(0xFFF2B45C)
val AmberDeep = Color(0xFFD08A28)
val Teal = Color(0xFF6FD6C4)
val Violet = Color(0xFFB49BFF)
val TextPrimary = Color(0xFFF4F1EA)
val TextSecondary = Color(0xFF98A2B3)
val TextTertiary = Color(0xFF8A94A6)
val OutlineSoft = Color(0xFF2A3140)
val Danger = Color(0xFFFF6B6B)
val TealDeep = Color(0xFF3FB8A6)
val Stroke = Color(0x14FFFFFF)
val SurfaceElevated = Color(0xFF1E2531)

/** Tabular numerals for durations and positions. */
val TimeStyle = TextStyle(
    fontSize = 11.sp,
    lineHeight = 14.sp,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum"
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val AppColors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF201500),
    primaryContainer = Color(0xFF3B2A0C),
    onPrimaryContainer = Color(0xFFFFE3B5),
    secondary = Teal,
    onSecondary = Color(0xFF003730),
    secondaryContainer = Color(0xFF123B36),
    onSecondaryContainer = Color(0xFFB8F3E8),
    tertiary = Violet,
    onTertiary = Color(0xFF1A0F35),
    background = Obsidian,
    onBackground = TextPrimary,
    surface = Surface1,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = Surface2,
    surfaceContainerHigh = Surface3,
    surfaceContainerHighest = Color(0xFF2C3544),
    outline = OutlineSoft,
    outlineVariant = Color(0xFF222936),
    error = Danger,
    onError = Color(0xFF2B0000)
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp)
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppColors,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}
