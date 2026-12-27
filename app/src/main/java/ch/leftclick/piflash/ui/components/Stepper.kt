package ch.leftclick.piflash.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.leftclick.piflash.ui.theme.PiFlashSpacing

/**
 * Persistent flow indicator, e.g. Image → Target → Configure → Review.
 *
 * Completed steps show a check, the current step a filled ring with its
 * number, upcoming steps a muted ring — state is never color alone.
 * [currentStep] is zero-based. Pass [onStepClick] to allow jumping back
 * to completed steps (48dp targets); upcoming steps stay inert.
 */
@Composable
fun PiFlashStepper(
    steps: List<String>,
    currentStep: Int,
    modifier: Modifier = Modifier,
    onStepClick: ((Int) -> Unit)? = null
) {
    if (steps.isEmpty()) return
    val current = currentStep.coerceIn(0, steps.lastIndex)

    Row(modifier.fillMaxWidth()) {
        steps.forEachIndexed { index, label ->
            val completed = index < current
            val isCurrent = index == current
            val clickable = onStepClick != null && completed

            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (clickable) {
                            Modifier.clickable(role = Role.Button) { onStepClick?.invoke(index) }
                        } else {
                            Modifier
                        }
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = when {
                            completed -> "Step ${index + 1} of ${steps.size}: $label, completed"
                            isCurrent -> "Step ${index + 1} of ${steps.size}: $label, current"
                            else -> "Step ${index + 1} of ${steps.size}: $label"
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PiFlashSpacing.touchTarget),
                    contentAlignment = Alignment.Center
                ) {
                    // Connector halves behind the circle.
                    if (index > 0) {
                        Box(
                            Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxWidth(0.5f)
                                .height(2.dp)
                                .background(
                                    if (completed || isCurrent) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                )
                        )
                    }
                    if (index < steps.lastIndex) {
                        Box(
                            Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxWidth(0.5f)
                                .height(2.dp)
                                .background(
                                    if (completed) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                )
                        )
                    }
                    StepCircle(
                        number = index + 1,
                        completed = completed,
                        current = isCurrent
                    )
                }
                Text(
                    text = label,
                    style = if (isCurrent) {
                        MaterialTheme.typography.labelMedium
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                    color = when {
                        isCurrent -> MaterialTheme.colorScheme.onSurface
                        completed -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StepCircle(number: Int, completed: Boolean, current: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(
                when {
                    completed || current -> scheme.primary
                    else -> scheme.surfaceContainerHigh
                }
            )
            .then(
                if (current) {
                    Modifier.border(2.dp, scheme.primaryContainer, CircleShape)
                } else if (!completed) {
                    Modifier.border(1.dp, scheme.outlineVariant, CircleShape)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (completed) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = scheme.onPrimary
            )
        } else {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = if (current) scheme.onPrimary else scheme.onSurfaceVariant
            )
        }
    }
}
