package com.finvault.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object FvRadius {
    val Card = 20.dp
    val Hero = 24.dp
    val Inner = 14.dp
    val Control = 12.dp
}

object FvColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0A0A0C)
    val SurfaceContainer = Color(0xFF111113)
    val SurfaceContainerHigh = Color(0xFF1A1A1E)
    val SurfaceVariant = Color(0xFF242429)
    val Outline = Color(0xFF34343B)
    val OutlineVariant = Color(0xFF232328)
    val OnSurface = Color(0xFFFAFAFA)
    val OnSurfaceVariant = Color(0xFF8E8E93)

    // Desaturated, functional data accents (reserved for charts, deltas & dues)
    val Mint = Color(0xFF30A46C)
    val MintContainer = Color(0xFF11291D)
    val Coral = Color(0xFFE5484D)
    val CoralContainer = Color(0xFF2F1517)
    val Blue = Color(0xFF5B8DEF)
    val BlueContainer = Color(0xFF15223B)
    val Purple = Color(0xFF8E75DB)
    val PurpleContainer = Color(0xFF231C36)
    val Amber = Color(0xFFE59838)
    val AmberContainer = Color(0xFF2B2010)
    val Orange = Color(0xFFD97736)
    val Pink = Color(0xFFD1669E)
    val Sky = Color(0xFF56A3D9)
    val Slate = Color(0xFF8E8E93)

    val Income = Mint
    val Expense = Coral
    val Transfer = Blue
    val Invest = Purple
}

private val colorScheme = darkColorScheme(
    primary = Color(0xFFFAFAFA),
    onPrimary = Color(0xFF09090B),
    primaryContainer = Color(0xFF26262B),
    onPrimaryContainer = Color(0xFFFAFAFA),
    secondary = Color(0xFFA1A1AA),
    onSecondary = Color(0xFF09090B),
    secondaryContainer = Color(0xFF1E1E22),
    onSecondaryContainer = Color(0xFFE4E4E7),
    tertiary = FvColors.Purple,
    onTertiary = Color(0xFF161028),
    tertiaryContainer = FvColors.PurpleContainer,
    onTertiaryContainer = Color(0xFFE2D9FB),
    error = FvColors.Coral,
    onError = Color(0xFF2A090A),
    errorContainer = FvColors.CoralContainer,
    onErrorContainer = Color(0xFFFFD5D6),
    background = FvColors.Background,
    onBackground = FvColors.OnSurface,
    surface = FvColors.Surface,
    onSurface = FvColors.OnSurface,
    surfaceVariant = FvColors.SurfaceVariant,
    onSurfaceVariant = FvColors.OnSurfaceVariant,
    surfaceContainerLowest = FvColors.Background,
    surfaceContainerLow = FvColors.Surface,
    surfaceContainer = FvColors.SurfaceContainer,
    surfaceContainerHigh = FvColors.SurfaceContainerHigh,
    surfaceContainerHighest = FvColors.SurfaceVariant,
    outline = FvColors.Outline,
    outlineVariant = FvColors.OutlineVariant,
    inverseSurface = FvColors.OnSurface,
    inverseOnSurface = FvColors.Background,
    scrim = Color(0xCC000000)
)

private val base = Typography()

private val typography = Typography(
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
    bodyLarge = base.bodyLarge,
    bodyMedium = base.bodyMedium,
    bodySmall = base.bodySmall
)

/** Section "eyebrow" style used for small uppercase headings. */
val EyebrowStyle: TextStyle
    @Composable get() = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.1.sp
    )

/** Applies tabular lining numerals so currency columns stay aligned. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** When true, monetary amounts are masked (privacy mode). */
val LocalHideAmounts = staticCompositionLocalOf { false }

@Composable
fun FinVaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        content = content
    )
}
