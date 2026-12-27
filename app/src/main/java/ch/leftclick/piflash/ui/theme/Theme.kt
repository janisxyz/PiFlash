package ch.leftclick.piflash.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import ch.leftclick.piflash.domain.prefs.Accent
import ch.leftclick.piflash.domain.prefs.ThemeMode

/**
 * Shape tokens. Cards 24dp, inputs 20dp, buttons full pill, chips 12dp.
 * Text fields do not pick up [input] from [material] automatically —
 * pass `shape = PiFlashShapes.input` to text fields explicitly.
 */
object PiFlashShapes {
    val card = RoundedCornerShape(24.dp)
    val input = RoundedCornerShape(20.dp)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val dialog = RoundedCornerShape(28.dp)
    val chip = RoundedCornerShape(12.dp)
    val button: Shape = CircleShape
    val small = RoundedCornerShape(12.dp)

    /** Mapping handed to [MaterialTheme]. */
    val material: Shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = chip,
        medium = input,
        large = card,
        extraLarge = dialog
    )
}

/** Spacing tokens on a 4dp scale, plus the semantic aliases screens use. */
object PiFlashSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 40.dp

    /** Horizontal screen margin. */
    val screenMargin = 20.dp

    /** Inner padding for cards and summary surfaces. */
    val cardPadding = 20.dp

    /** Gap between major sections on a screen. */
    val sectionSpacing = 28.dp

    /** Gap between related items inside a section. */
    val itemSpacing = 12.dp

    /** Minimum touch target. */
    val touchTarget = 48.dp

    /** Primary/destructive/secondary button height. */
    val buttonHeight = 56.dp
}

@Composable
fun PiFlashTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    accent: Accent = Accent.RASPBERRY,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val dynamicOk = accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = when {
        dynamicOk && darkTheme -> dynamicDarkColorScheme(context)
        dynamicOk && !darkTheme -> dynamicLightColorScheme(context)
        else -> accentScheme(accent, darkTheme)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            val controller = WindowCompat.getInsetsController(window, view)
            // Keyed to the app theme, not the system theme, so bar icons
            // stay legible when the two disagree.
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalPiFlashColors provides semanticColors(darkTheme)) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = PiFlashShapes.material,
            content = content
        )
    }
}
