package com.finvault.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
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
    val Background = Color(0xFFF6F5F1)
    val Surface = Color(0xFFFDFCF9)
    val SurfaceContainer = Color(0xFFFFFFFF)
    val SurfaceContainerHigh = Color(0xFFEFECE4)
    val SurfaceVariant = Color(0xFFE4E0D5)
    val Outline = Color(0xFFC9C4B8)
    val OutlineVariant = Color(0xFFE5E2DA)
    val OnSurface = Color(0xFF141619)
    val OnSurfaceVariant = Color(0xFF5F656D)

    // Rich, high-contrast functional accents for warm paper
    val Mint = Color(0xFF15803D)
    val MintContainer = Color(0xFFE6F4EB)
    val Coral = Color(0xFFC2413B)
    val CoralContainer = Color(0xFFFCEBE9)
    val Blue = Color(0xFF2563EB)
    val BlueContainer = Color(0xFFEAF0FD)
    val Purple = Color(0xFF5B4B9E)
    val PurpleContainer = Color(0xFFEFECF9)
    val Amber = Color(0xFFB45309)
    val AmberContainer = Color(0xFFFEF3E2)
    val Orange = Color(0xFFC2591B)
    val Pink = Color(0xFFAE3E76)
    val Sky = Color(0xFF0E7490)
    val Slate = Color(0xFF64686E)

    val Income = Mint
    val Expense = Coral
    val Transfer = Blue
    val Invest = Purple
}

private val colorScheme = lightColorScheme(
    primary = Color(0xFF141619),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEAE7DF),
    onPrimaryContainer = Color(0xFF141619),
    secondary = Color(0xFF474D56),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFECE4),
    onSecondaryContainer = Color(0xFF141619),
    tertiary = FvColors.Purple,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = FvColors.PurpleContainer,
    onTertiaryContainer = Color(0xFF2E235C),
    error = FvColors.Coral,
    onError = Color(0xFFFFFFFF),
    errorContainer = FvColors.CoralContainer,
    onErrorContainer = Color(0xFF6B1D19),
    background = FvColors.Background,
    onBackground = FvColors.OnSurface,
    surface = FvColors.Surface,
    onSurface = FvColors.OnSurface,
    surfaceVariant = FvColors.SurfaceVariant,
    onSurfaceVariant = FvColors.OnSurfaceVariant,
    surfaceContainerLowest = FvColors.SurfaceContainer,
    surfaceContainerLow = FvColors.Surface,
    surfaceContainer = FvColors.SurfaceContainer,
    surfaceContainerHigh = FvColors.SurfaceContainerHigh,
    surfaceContainerHighest = FvColors.SurfaceVariant,
    outline = FvColors.Outline,
    outlineVariant = FvColors.OutlineVariant,
    inverseSurface = FvColors.OnSurface,
    inverseOnSurface = FvColors.SurfaceContainer,
    scrim = Color(0x52000000)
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
