package ch.leftclick.piflash.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.leftclick.piflash.ui.theme.PiFlashShapes
import ch.leftclick.piflash.ui.theme.PiFlashSpacing
import ch.leftclick.piflash.ui.theme.semanticColors

/**
 * PiFlash buttons: 56dp pill, labelLarge, optional leading icon.
 *
 * Labels should name the consequence, not the gesture — e.g.
 * "Erase SanDisk 64 GB and flash", not "Continue" or "OK". Long labels
 * wrap to two centered lines rather than truncating the device name.
 * Pass `Modifier.fillMaxWidth()` for the sticky bottom CTA.
 */

@Composable
fun PiFlashPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null
) {
    Button(
        onClick = { if (!loading) onClick() },
        modifier = modifier.heightIn(min = PiFlashSpacing.buttonHeight),
        enabled = enabled,
        shape = PiFlashShapes.button,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    ) {
        ButtonContent(text = text, loading = loading, icon = icon, spinnerColor = MaterialTheme.colorScheme.onPrimary)
    }
}

/**
 * For actions that destroy data. Uses the semantic destructive red —
 * never the brand primary — and should be paired with a plain-language
 * consequence label and a safer cancel next to it.
 */
@Composable
fun PiFlashDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null
) {
    val semantic = MaterialTheme.semanticColors
    Button(
        onClick = { if (!loading) onClick() },
        modifier = modifier.heightIn(min = PiFlashSpacing.buttonHeight),
        enabled = enabled,
        shape = PiFlashShapes.button,
        colors = ButtonDefaults.buttonColors(
            containerColor = semantic.destructive,
            contentColor = semantic.onDestructive
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    ) {
        ButtonContent(text = text, loading = loading, icon = icon, spinnerColor = semantic.onDestructive)
    }
}

/** Tonal secondary action (cancel, back, choose another, …). */
@Composable
fun PiFlashSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null
) {
    FilledTonalButton(
        onClick = { if (!loading) onClick() },
        modifier = modifier.heightIn(min = PiFlashSpacing.buttonHeight),
        enabled = enabled,
        shape = PiFlashShapes.button,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    ) {
        ButtonContent(
            text = text,
            loading = loading,
            icon = icon,
            spinnerColor = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun ButtonContent(
    text: String,
    loading: Boolean,
    icon: ImageVector?,
    spinnerColor: Color
) {
    when {
        loading -> {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = spinnerColor,
                strokeWidth = 2.dp
            )
            Spacer(Modifier.width(10.dp))
        }
        icon != null -> {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}
