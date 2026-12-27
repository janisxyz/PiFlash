package ch.leftclick.piflash.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.leftclick.piflash.ui.theme.MonoTextStyle
import ch.leftclick.piflash.ui.theme.PiFlashShapes
import ch.leftclick.piflash.ui.theme.PiFlashSpacing

/**
 * One label/value line in a summary — the accumulating "what you picked"
 * record shown across the flow and on the review step.
 *
 * [emphasized] renders the value larger (device identity on review).
 * [monoValue] renders the value in monospace (serials, hashes).
 * [valueColor] is for semantic values only (e.g. a warning); selection
 * or state must never be conveyed by value color alone.
 */
@Composable
fun PiFlashSummaryRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    icon: ImageVector? = null,
    emphasized: Boolean = false,
    monoValue: Boolean = false,
    valueColor: Color = Color.Unspecified,
    showDivider: Boolean = false
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.size(PiFlashSpacing.sm))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!supportingText.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = supportingText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.size(PiFlashSpacing.sm))
            Text(
                text = value,
                style = when {
                    monoValue -> MonoTextStyle
                    emphasized -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.bodyMedium
                },
                color = if (valueColor == Color.Unspecified) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    valueColor
                },
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        if (showDivider) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/**
 * Tonal card that groups [PiFlashSummaryRow]s. Rows use on-surface text
 * colors, so keep [containerColor] a neutral surface tone; for the
 * destructive review summary use a dedicated error-container surface
 * with its own text colors instead of tinting this card.
 */
@Composable
fun PiFlashSummaryCard(
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = PiFlashShapes.card,
        color = if (containerColor == Color.Unspecified) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            containerColor
        }
    ) {
        Column(
            Modifier.padding(
                horizontal = PiFlashSpacing.cardPadding,
                vertical = PiFlashSpacing.xs
            ),
            content = content
        )
    }
}
