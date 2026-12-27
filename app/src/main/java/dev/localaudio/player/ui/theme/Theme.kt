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

// A single app-wide preference also drives Canvas draw callbacks outside composition.
internal val lightPalette = androidx.compose.runtime.mutableStateOf(false)

// 「曜石黄铜 · 静谧声学」 palette: obsidian layers, brushed brass primary, mineral teal only for verified states.
val Obsidian: Color get() = if (lightPalette.value) Color(0xFFF8F7F3) else Color(0xFF090A0C)
val Surface1: Color get() = if (lightPalette.value) Color(0xFFFFFFFF) else Color(0xFF111317)
val Surface2: Color get() = if (lightPalette.value) Color(0xFFF1EFE8) else Color(0xFF171A20)
val Surface3: Color get() = if (lightPalette.value) Color(0xFFE8E5DC) else Color(0xFF20242D)
val Amber: Color get() = if (lightPalette.value) Color(0xFF875515) else Color(0xFFD4A359)
val AmberDeep: Color get() = if (lightPalette.value) Color(0xFF714407) else Color(0xFFA9783A)
val Teal: Color get() = if (lightPalette.value) Color(0xFF16665F) else Color(0xFF6FA89F)
val Violet: Color get() = if (lightPalette.value) Color(0xFF555869) else Color(0xFF8B8F99)
val TextPrimary: Color get() = if (lightPalette.value) Color(0xFF1B2026) else Color(0xFFF2EFE9)
val TextSecondary: Color get() = if (lightPalette.value) Color(0xFF454C55) else Color(0xFFA7ABB5)
val TextTertiary: Color get() = if (lightPalette.value) Color(0xFF585E65) else Color(0xFF7F8591)
val OutlineSoft: Color get() = if (lightPalette.value) Color(0xFFD6D3CE) else Color(0xFF232730)
val Danger: Color get() = if (lightPalette.value) Color(0xFFAB3636) else Color(0xFFD96C6C)
val TealDeep: Color get() = if (lightPalette.value) Color(0xFF125953) else Color(0xFF3E7F76)
val Stroke: Color get() = if (lightPalette.value) Color(0x20201F27) else Color(0x12FFFFFF)
val SurfaceElevated: Color get() = if (lightPalette.value) Color(0xFFFFFFFF) else Color(0xFF171A20)

// Derived UI tokens for v1.5 surfaces (hairlines, selected/current row tints, badge containers).
/** Subtle 1dp divider / card hairline. */
internal val Hairline: Color get() = if (lightPalette.value) Color(0x24201F27) else Color(0x1AFFFFFF)
/** Background tint for a selected chip, segment or list item. */
internal val SelectedTint: Color get() = Amber.copy(alpha = if (lightPalette.value) 0.12f else 0.18f)
/** Background tint for the currently playing queue row. */
internal val RowCurrentTint: Color get() = Amber.copy(alpha = if (lightPalette.value) 0.10f else 0.12f)
/** Container tint for verified / lossless / local-first badges. */
internal val VerifiedTint: Color get() = Teal.copy(alpha = if (lightPalette.value) 0.12f else 0.16f)
/** Container tint for destructive or error-adjacent actions. */
internal val DangerTint: Color get() = Danger.copy(alpha = if (lightPalette.value) 0.10f else 0.14f)
/** Neutral container tint for secondary rows, placeholders and empty states. */
internal val NeutralTint: Color get() = TextSecondary.copy(alpha = if (lightPalette.value) 0.08f else 0.12f)
/** Foreground color drawn on top of Amber / accent-filled controls. */
internal val OnAccent: Color get() = if (lightPalette.value) Color(0xFFFFFFFF) else Color(0xFF1A1205)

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

private val AppColors get() = if (lightPalette.value) androidx.compose.material3.lightColorScheme(
    primary = Amber,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF3E4C8),
    onPrimaryContainer = Color(0xFF3B2607),
    secondary = Teal,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7EAE6),
    onSecondaryContainer = Color(0xFF0B3B36),
    tertiary = Violet,
    onTertiary = Color(0xFFFFFFFF),
    background = Obsidian,
    onBackground = TextPrimary,
    surface = Surface1,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = Surface2,
    surfaceContainerHigh = Surface3,
    surfaceContainerHighest = Surface3,
    outline = TextTertiary,
    outlineVariant = OutlineSoft,
    error = Danger,
    onError = Color(0xFFFFFFFF)
) else darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF1A1205),
    primaryContainer = Color(0xFF2E2414),
    onPrimaryContainer = Color(0xFFF7E4C2),
    secondary = Teal,
    onSecondary = Color(0xFF06201C),
    secondaryContainer = Color(0xFF16302B),
    onSecondaryContainer = Color(0xFFC9E5DF),
    tertiary = Violet,
    onTertiary = Color(0xFF15171B),
    background = Obsidian,
    onBackground = TextPrimary,
    surface = Surface1,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = Surface2,
    surfaceContainerHigh = Surface3,
    surfaceContainerHighest = Color(0xFF262B35),
    outline = TextTertiary,
    outlineVariant = OutlineSoft,
    error = Danger,
    onError = Color(0xFF2B0000)
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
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
