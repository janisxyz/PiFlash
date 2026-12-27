package ch.leftclick.piflash.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ch.leftclick.piflash.ui.theme.MonoTextStyle
import ch.leftclick.piflash.ui.theme.PiFlashShapes
import ch.leftclick.piflash.ui.theme.PiFlashSpacing
import ch.leftclick.piflash.ui.theme.semanticColors

/**
 * Error state: icon, plain-language title, what happened / what to do,
 * the raw technical detail behind an expander (selectable, for bug
 * reports), and a retry action. Announced as a polite live region.
 *
 * [title] and [message] must be written for the user, not pasted from an
 * exception; the exception text belongs in [detail].
 */
@Composable
fun PiFlashErrorCard(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    detail: String? = null,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    showDetailLabel: String = "Show details",
    hideDetailLabel: String = "Hide details"
) {
    val semantic = MaterialTheme.semanticColors
    var expanded by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = PiFlashShapes.card,
        color = semantic.destructiveContainer,
        contentColor = semantic.onDestructiveContainer
    ) {
        Column(Modifier.padding(PiFlashSpacing.cardPadding)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = semantic.destructive
                )
                Spacer(Modifier.size(PiFlashSpacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                    if (!message.isNullOrBlank()) {
                        Spacer(Modifier.height(PiFlashSpacing.xxs))
                        Text(text = message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            if (!detail.isNullOrBlank()) {
                Spacer(Modifier.height(PiFlashSpacing.xs))
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = PiFlashSpacing.touchTarget)
                ) {
                    Text(
                        text = if (expanded) hideDetailLabel else showDetailLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = semantic.onDestructiveContainer
                    )
                    Spacer(Modifier.size(PiFlashSpacing.xxs))
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = semantic.onDestructiveContainer
                    )
                }
                AnimatedVisibility(visible = expanded) {
                    Surface(
                        shape = PiFlashShapes.small,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                        contentColor = semantic.onDestructiveContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SelectionContainer {
                            Text(
                                text = detail,
                                style = MonoTextStyle,
                                modifier = Modifier.padding(PiFlashSpacing.sm)
                            )
                        }
                    }
                }
            }

            if (retryLabel != null && onRetry != null) {
                Spacer(Modifier.height(PiFlashSpacing.md))
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = PiFlashSpacing.touchTarget),
                    shape = PiFlashShapes.button,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.destructive,
                        contentColor = semantic.onDestructive
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.size(PiFlashSpacing.xs))
                    Text(text = retryLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Success/completion state with optional next-step text and action. */
@Composable
fun PiFlashSuccessCard(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val semantic = MaterialTheme.semanticColors
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = PiFlashShapes.card,
        color = semantic.successContainer,
        contentColor = semantic.onSuccessContainer
    ) {
        Column(Modifier.padding(PiFlashSpacing.cardPadding)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = semantic.success
                )
                Spacer(Modifier.size(PiFlashSpacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                    if (!message.isNullOrBlank()) {
                        Spacer(Modifier.height(PiFlashSpacing.xxs))
                        Text(text = message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(PiFlashSpacing.md))
                PiFlashPrimaryButton(
                    text = actionLabel,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * Empty state: tonal circle, line icon, one sentence, one action.
 * [icon] is decorative; the title carries the meaning for TalkBack.
 */
@Composable
fun PiFlashEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PiFlashSpacing.xl, vertical = PiFlashSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(PiFlashSpacing.md))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        if (!message.isNullOrBlank()) {
            Spacer(Modifier.height(PiFlashSpacing.xs))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(PiFlashSpacing.lg))
            PiFlashSecondaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

/**
 * Loading placeholder: calm alpha pulse over tonal blocks shaped like
 * the content that will replace them. Set [rows] to the expected number
 * of list rows; [showHeader] adds a title-sized block on top.
 */
@Composable
fun PiFlashLoadingSkeleton(
    modifier: Modifier = Modifier,
    rows: Int = 3,
    showHeader: Boolean = true
) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeletonAlpha"
    )
    val blockColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(PiFlashSpacing.sm)
    ) {
        if (showHeader) {
            SkeletonBlock(color = blockColor, alpha = alpha, height = 24, widthFraction = 0.45f)
            Spacer(Modifier.height(PiFlashSpacing.xs))
        }
        repeat(rows.coerceAtLeast(0)) { index ->
            SkeletonBlock(
                color = blockColor,
                alpha = alpha,
                height = 64,
                widthFraction = if (index == rows - 1) 0.72f else 1f
            )
        }
    }
}

@Composable
private fun SkeletonBlock(color: Color, alpha: Float, height: Int, widthFraction: Float) {
    Box(
        Modifier
            .fillMaxWidth(widthFraction)
            .height(height.dp)
            .alpha(alpha)
            .clip(PiFlashShapes.small)
            .background(color)
    )
}
