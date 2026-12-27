package ch.leftclick.piflash.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import ch.leftclick.piflash.domain.prefs.Accent

/**
 * PiFlash color system.
 *
 * One identity: warm rose-tinted neutrals (light background #FAF6F4 family,
 * dark warm near-black #171214 family) shared by every accent, so surfaces
 * never fall back to the stock Material lavender-grey. Each accent is a
 * fully specified scheme — every Material 3 color role is assigned below —
 * not an accent-only override. The bright brand raspberry is reserved for
 * brand moments (logo, splash); UI primary is deepened so it stays calm
 * and is never confused with the semantic error/destructive red.
 */

/** Bright brand raspberry. Brand moments only — not a UI role color. */
val Raspberry = Color(0xFFC51A4A)

/** Deepened UI primary for the Raspberry accent (light). */
val RaspberryPrimary = Color(0xFFA4133C)

/**
 * Semantic colors that must read the same regardless of the chosen accent
 * (including Dynamic). Destructive/error is a true red, deliberately
 * distinct from the magenta-leaning brand primary: in an app whose core
 * action erases a card, color has to be able to warn.
 *
 * Access via `MaterialTheme.semanticColors` or [LocalPiFlashColors].
 * Never use these as the only signal — pair with icon and text.
 */
data class PiFlashColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    /** Solid fill for destructive confirms (strong in both modes). */
    val destructive: Color,
    val onDestructive: Color,
    val destructiveContainer: Color,
    val onDestructiveContainer: Color,
    /** Bright brand color, for brand moments only. */
    val brand: Color,
    val onBrand: Color,
    val isDark: Boolean
)

val PiFlashLightColors = PiFlashColors(
    success = Color(0xFF177245),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFD9EEDD),
    onSuccessContainer = Color(0xFF0E3B21),
    warning = Color(0xFF9A6200),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFBEBC8),
    onWarningContainer = Color(0xFF4A3200),
    destructive = Color(0xFFB3261E),
    onDestructive = Color(0xFFFFFFFF),
    destructiveContainer = Color(0xFFF9DDD9),
    onDestructiveContainer = Color(0xFF4A100C),
    brand = Raspberry,
    onBrand = Color(0xFFFFFFFF),
    isDark = false
)

val PiFlashDarkColors = PiFlashColors(
    success = Color(0xFF8FD0A4),
    onSuccess = Color(0xFF0C3520),
    successContainer = Color(0xFF1E4D30),
    onSuccessContainer = Color(0xFFD9EEDD),
    warning = Color(0xFFF2C66D),
    onWarning = Color(0xFF4A3200),
    warningContainer = Color(0xFF5C4200),
    onWarningContainer = Color(0xFFFBEBC8),
    destructive = Color(0xFFC93A32),
    onDestructive = Color(0xFFFFFFFF),
    destructiveContainer = Color(0xFF7A1F1A),
    onDestructiveContainer = Color(0xFFF9DDD9),
    brand = Raspberry,
    onBrand = Color(0xFFFFFFFF),
    isDark = true
)

val LocalPiFlashColors = staticCompositionLocalOf { PiFlashLightColors }

/** Semantic colors for the current theme: `MaterialTheme.semanticColors.success` etc. */
val MaterialTheme.semanticColors: PiFlashColors
    @Composable get() = LocalPiFlashColors.current

fun semanticColors(dark: Boolean): PiFlashColors =
    if (dark) PiFlashDarkColors else PiFlashLightColors

/**
 * The exact primary that [accentScheme] applies, for picker swatches.
 * Pass the current [dark] value so the swatch matches the applied primary
 * in both modes. For [Accent.DYNAMIC] the applied primary comes from the
 * system wallpaper scheme, so pass it as [dynamicPrimary] (e.g.
 * `MaterialTheme.colorScheme.primary` while Dynamic is active); without it
 * a neutral grey is returned — never a decorative gradient.
 */
fun accentSwatch(
    accent: Accent,
    dark: Boolean = false,
    dynamicPrimary: Color? = null
): Color = when (accent) {
    Accent.DYNAMIC -> dynamicPrimary ?: Color(0xFF8A7F83)
    else -> accentPalette(accent, dark).primary
}

/**
 * Full color scheme for [accent]. [Accent.DYNAMIC] falls back to the
 * Raspberry scheme here; `PiFlashTheme` substitutes the system dynamic
 * scheme when available.
 */
fun accentScheme(accent: Accent, dark: Boolean): ColorScheme {
    val effective = if (accent == Accent.DYNAMIC) Accent.RASPBERRY else accent
    val palette = accentPalette(effective, dark)
    return if (dark) darkScheme(palette) else lightScheme(palette)
}

/** Primary/secondary/tertiary families for one accent in one mode. */
private data class AccentPalette(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val inversePrimary: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color
)

private fun accentPalette(accent: Accent, dark: Boolean): AccentPalette = when (accent) {
    Accent.DYNAMIC, Accent.RASPBERRY -> if (dark) AccentPalette(
        primary = Color(0xFFFFB3C6),
        onPrimary = Color(0xFF5E0B26),
        primaryContainer = Color(0xFF8C1036),
        onPrimaryContainer = Color(0xFFFFD9E2),
        inversePrimary = RaspberryPrimary,
        secondary = Color(0xFFD8C0B8),
        onSecondary = Color(0xFF3A2A24),
        secondaryContainer = Color(0xFF55413A),
        onSecondaryContainer = Color(0xFFF1E4DC),
        tertiary = Color(0xFFB4CBD3),
        onTertiary = Color(0xFF1E333B),
        tertiaryContainer = Color(0xFF364A52),
        onTertiaryContainer = Color(0xFFDCE8EC)
    ) else AccentPalette(
        primary = RaspberryPrimary,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFF9DCE4),
        onPrimaryContainer = Color(0xFF5C0A24),
        inversePrimary = Color(0xFFFFB3C6),
        secondary = Color(0xFF6F5B52),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF1E4DC),
        onSecondaryContainer = Color(0xFF2B1D16),
        tertiary = Color(0xFF50626B),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFDCE8EC),
        onTertiaryContainer = Color(0xFF12242B)
    )

    Accent.TEAL -> if (dark) AccentPalette(
        primary = Color(0xFF8FD2CC),
        onPrimary = Color(0xFF063B37),
        primaryContainer = Color(0xFF14524D),
        onPrimaryContainer = Color(0xFFCDECE8),
        inversePrimary = Color(0xFF0E6B66),
        secondary = Color(0xFFB7CBC6),
        onSecondary = Color(0xFF24352F),
        secondaryContainer = Color(0xFF3A4D47),
        onSecondaryContainer = Color(0xFFDFE9E6),
        tertiary = Color(0xFFBCC9E2),
        onTertiary = Color(0xFF26334A),
        tertiaryContainer = Color(0xFF3D4B66),
        onTertiaryContainer = Color(0xFFDEE5F2)
    ) else AccentPalette(
        primary = Color(0xFF0E6B66),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFCDECE8),
        onPrimaryContainer = Color(0xFF06302D),
        inversePrimary = Color(0xFF8FD2CC),
        secondary = Color(0xFF4E625F),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFDFE9E6),
        onSecondaryContainer = Color(0xFF1C2B28),
        tertiary = Color(0xFF55637A),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFDEE5F2),
        onTertiaryContainer = Color(0xFF1D2739)
    )

    Accent.INDIGO -> if (dark) AccentPalette(
        primary = Color(0xFFB9C2F5),
        onPrimary = Color(0xFF232D6E),
        primaryContainer = Color(0xFF35439B),
        onPrimaryContainer = Color(0xFFDFE3FA),
        inversePrimary = Color(0xFF3F51B5),
        secondary = Color(0xFFC4C6D8),
        onSecondary = Color(0xFF2C2F42),
        secondaryContainer = Color(0xFF43465C),
        onSecondaryContainer = Color(0xFFE2E3EE),
        tertiary = Color(0xFFE0B9D2),
        onTertiary = Color(0xFF44293E),
        tertiaryContainer = Color(0xFF5C3D54),
        onTertiaryContainer = Color(0xFFF2DDEB)
    ) else AccentPalette(
        primary = Color(0xFF3F51B5),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDFE3FA),
        onPrimaryContainer = Color(0xFF1B2560),
        inversePrimary = Color(0xFFB9C2F5),
        secondary = Color(0xFF5A5E73),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE2E3EE),
        onSecondaryContainer = Color(0xFF262A3A),
        tertiary = Color(0xFF71536A),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFF2DDEB),
        onTertiaryContainer = Color(0xFF3A2435)
    )

    // Ochre, not brand yellow: kept distinct from the warning token.
    Accent.AMBER -> if (dark) AccentPalette(
        primary = Color(0xFFF0B97E),
        onPrimary = Color(0xFF4F2D05),
        primaryContainer = Color(0xFF74400D),
        onPrimaryContainer = Color(0xFFFBE3C8),
        inversePrimary = Color(0xFF93500E),
        secondary = Color(0xFFD8C7AC),
        onSecondary = Color(0xFF3A3020),
        secondaryContainer = Color(0xFF524635),
        onSecondaryContainer = Color(0xFFEFE3D2),
        tertiary = Color(0xFFBCCCA9),
        onTertiary = Color(0xFF2B3622),
        tertiaryContainer = Color(0xFF414F36),
        onTertiaryContainer = Color(0xFFE1EAD6)
    ) else AccentPalette(
        primary = Color(0xFF93500E),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFBE3C8),
        onPrimaryContainer = Color(0xFF4A2703),
        inversePrimary = Color(0xFFF0B97E),
        secondary = Color(0xFF6B5B45),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFEFE3D2),
        onSecondaryContainer = Color(0xFF322719),
        tertiary = Color(0xFF55624A),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFE1EAD6),
        onTertiaryContainer = Color(0xFF26301F)
    )

    Accent.FOREST -> if (dark) AccentPalette(
        primary = Color(0xFF9BD3A4),
        onPrimary = Color(0xFF17401F),
        primaryContainer = Color(0xFF245631),
        onPrimaryContainer = Color(0xFFD3EDD6),
        inversePrimary = Color(0xFF2F6B3C),
        secondary = Color(0xFFB9CCBA),
        onSecondary = Color(0xFF27352A),
        secondaryContainer = Color(0xFF3D4D3F),
        onSecondaryContainer = Color(0xFFE0EAE0),
        tertiary = Color(0xFFA9CDD6),
        onTertiary = Color(0xFF213B42),
        tertiaryContainer = Color(0xFF35545E),
        onTertiaryContainer = Color(0xFFD6E9ED)
    ) else AccentPalette(
        primary = Color(0xFF2F6B3C),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD3EDD6),
        onPrimaryContainer = Color(0xFF12351B),
        inversePrimary = Color(0xFF9BD3A4),
        secondary = Color(0xFF516353),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE0EAE0),
        onSecondaryContainer = Color(0xFF253129),
        tertiary = Color(0xFF3D6470),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFD6E9ED),
        onTertiaryContainer = Color(0xFF1B333A)
    )
}

private fun lightScheme(p: AccentPalette): ColorScheme = lightColorScheme(
    primary = p.primary,
    onPrimary = p.onPrimary,
    primaryContainer = p.primaryContainer,
    onPrimaryContainer = p.onPrimaryContainer,
    inversePrimary = p.inversePrimary,
    secondary = p.secondary,
    onSecondary = p.onSecondary,
    secondaryContainer = p.secondaryContainer,
    onSecondaryContainer = p.onSecondaryContainer,
    tertiary = p.tertiary,
    onTertiary = p.onTertiary,
    tertiaryContainer = p.tertiaryContainer,
    onTertiaryContainer = p.onTertiaryContainer,
    background = Color(0xFFFAF6F4),
    onBackground = Color(0xFF201A1C),
    surface = Color(0xFFFAF6F4),
    onSurface = Color(0xFF201A1C),
    surfaceVariant = Color(0xFFEDE0E2),
    onSurfaceVariant = Color(0xFF55494D),
    surfaceTint = p.primary,
    inverseSurface = Color(0xFF362E30),
    inverseOnSurface = Color(0xFFF7ECEE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DDD9),
    onErrorContainer = Color(0xFF4A100C),
    outline = Color(0xFF85757A),
    outlineVariant = Color(0xFFD8C9CE),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFCFA),
    surfaceDim = Color(0xFFE7DDD9),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5EFEC),
    surfaceContainer = Color(0xFFEFE7E3),
    surfaceContainerHigh = Color(0xFFE9DFDA),
    surfaceContainerHighest = Color(0xFFE3D7D1)
)

private fun darkScheme(p: AccentPalette): ColorScheme = darkColorScheme(
    primary = p.primary,
    onPrimary = p.onPrimary,
    primaryContainer = p.primaryContainer,
    onPrimaryContainer = p.onPrimaryContainer,
    inversePrimary = p.inversePrimary,
    secondary = p.secondary,
    onSecondary = p.onSecondary,
    secondaryContainer = p.secondaryContainer,
    onSecondaryContainer = p.onSecondaryContainer,
    tertiary = p.tertiary,
    onTertiary = p.onTertiary,
    tertiaryContainer = p.tertiaryContainer,
    onTertiaryContainer = p.onTertiaryContainer,
    background = Color(0xFF171214),
    onBackground = Color(0xFFEFE3E6),
    surface = Color(0xFF171214),
    onSurface = Color(0xFFEFE3E6),
    surfaceVariant = Color(0xFF45383C),
    onSurfaceVariant = Color(0xFFCBB8BD),
    surfaceTint = p.primary,
    inverseSurface = Color(0xFFEFE3E6),
    inverseOnSurface = Color(0xFF362E30),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF7A1F1A),
    onErrorContainer = Color(0xFFF9DDD9),
    outline = Color(0xFF9A858C),
    outlineVariant = Color(0xFF4C3E42),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3E3437),
    surfaceDim = Color(0xFF171214),
    surfaceContainerLowest = Color(0xFF100C0E),
    surfaceContainerLow = Color(0xFF20191C),
    surfaceContainer = Color(0xFF241C1F),
    surfaceContainerHigh = Color(0xFF2E2428),
    surfaceContainerHighest = Color(0xFF392D31)
)
