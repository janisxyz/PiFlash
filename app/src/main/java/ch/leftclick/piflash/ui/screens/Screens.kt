package ch.leftclick.piflash.ui.screens

import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.leftclick.piflash.domain.model.ConfigPreset
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.PiConfiguration
import ch.leftclick.piflash.domain.model.SshAuthMode
import ch.leftclick.piflash.domain.model.UsbStorageDevice
import ch.leftclick.piflash.domain.model.WifiSecurity
import ch.leftclick.piflash.domain.model.formatBytes
import ch.leftclick.piflash.domain.model.formatEta
import ch.leftclick.piflash.domain.model.formatSpeed
import ch.leftclick.piflash.ui.i18n.LocalUiText
import ch.leftclick.piflash.ui.i18n.UiText
import ch.leftclick.piflash.ui.viewmodel.UiState

// ---------------------------------------------------------------------------
// Screen-level building blocks. These intentionally use only the stable
// MaterialTheme colorScheme / shapes / typography API so the theme and
// components packages can evolve underneath without touching the screens.
// ---------------------------------------------------------------------------

private val ScreenMargin = 20.dp
private val PillShape = RoundedCornerShape(percent = 50)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    val t = LocalUiText.current
    TopAppBar(
        title = {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = t.back
                    )
                }
            }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground
        )
    )
}

/** Persistent 4-step indicator: Image -> Target -> Configure -> Review. */
@Composable
private fun Stepper(current: Int, t: UiText) {
    val labels = listOf(t.stepImage, t.stepTarget, t.stepConfigure, t.stepReview)
    val description = t.stepOf.format(current, labels.size, labels[current - 1])
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                labels[current - 1],
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                "$current / ${labels.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            labels.forEachIndexed { index, label ->
                val step = index + 1
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(PillShape)
                            .background(
                                if (step <= current) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (step < current) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (step == current) FontWeight.SemiBold
                            else FontWeight.Normal,
                            color = if (step == current) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Sticky bottom action area shared by every step. */
@Composable
private fun StickyActions(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = ScreenMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun PrimaryCta(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = PillShape,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SecondaryCta(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = PillShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SectionHeader(title: String, hint: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Error state: icon + plain-language title + detail + optional retry. */
@Composable
private fun ErrorCard(
    title: String,
    detail: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (detail.isNotBlank()) {
                    Text(detail, style = MaterialTheme.typography.bodyMedium)
                }
                if (retryLabel != null && onRetry != null) {
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(retryLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** Empty state: tonal circle + icon + one sentence + optional action. */
@Composable
private fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(30.dp)
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                PrimaryCta(label = actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
private fun InfoNote(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            Icons.Filled.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

private data class SummaryEntry(val label: String, val value: String, val detail: String? = null)

/** Accumulating summary of the choices made so far. */
@Composable
private fun SummaryCard(title: String, entries: List<SummaryEntry>) {
    if (entries.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            entries.forEachIndexed { index, entry ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        entry.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.38f)
                    )
                    Column(
                        modifier = Modifier.weight(0.62f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            entry.value,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        if (entry.detail != null) {
                            Text(
                                entry.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Full-row checkbox with a 56dp target; the box itself is decorative. */
@Composable
private fun CheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.medium)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Choice chip: selection is a check mark plus weight, never colour alone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.heightIn(min = 48.dp),
        leadingIcon = if (selected) {
            {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else null,
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    )
}

@Composable
private fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
    password: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        shape = MaterialTheme.shapes.medium,
        visualTransformation = if (password) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = modifier.heightIn(min = 56.dp)
    )
}

private fun deviceIdentity(dev: UsbStorageDevice): String {
    val capacity = dev.capacityBytes?.let { formatBytes(it) }
    val ids = "VID ${dev.vendorId.toString(16).uppercase()} · " +
        "PID ${dev.productId.toString(16).uppercase()}"
    return if (capacity != null) "$capacity · $ids" else ids
}

// ---------------------------------------------------------------------------
// Step 1 — Image
// ---------------------------------------------------------------------------

@Composable
fun HomeScreen(
    state: UiState,
    onImagePicked: (Uri) -> Unit,
    onContinue: () -> Unit,
    onOpenTemplates: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val t = LocalUiText.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImagePicked)
    }
    val pickImage = { picker.launch(arrayOf("*/*")) }

    Scaffold(
        topBar = {
            AppTopBar(title = t.appName) {
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Settings, contentDescription = t.settings)
                }
            }
        },
        bottomBar = {
            StickyActions {
                PrimaryCta(
                    label = t.continueLabel,
                    onClick = onContinue,
                    enabled = state.image != null
                )
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Stepper(current = 1, t = t)
            val image = state.image
            if (image != null) {
                Text(
                    t.homeIntro,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (image == null) {
                EmptyState(
                    icon = Icons.Filled.Image,
                    title = t.noImageTitle,
                    body = t.homeIntro,
                    actionLabel = t.chooseImage,
                    onAction = pickImage
                )
            } else {
                SummaryCard(
                    title = t.summaryTitle,
                    entries = listOf(
                        SummaryEntry(
                            label = t.stepImage,
                            value = image.displayName,
                            detail = buildString {
                                append(formatBytes(image.sizeBytes))
                                append(" · ")
                                append(image.compression.name)
                                if (image.uncompressedBytes > 0) {
                                    append(" · ")
                                    append(formatBytes(image.uncompressedBytes))
                                }
                            }
                        )
                    )
                )
                SecondaryCta(
                    label = t.chooseDifferentImage,
                    onClick = pickImage,
                    icon = Icons.Filled.Image
                )
            }

            state.error?.let { error ->
                ErrorCard(
                    title = t.errorTitle,
                    detail = error,
                    retryLabel = t.retry,
                    onRetry = pickImage
                )
            }

            SecondaryCta(label = t.editTemplates, onClick = onOpenTemplates)
        }
    }
}

// ---------------------------------------------------------------------------
// Step 2 — Target
// ---------------------------------------------------------------------------

@Composable
fun DeviceScreen(
    state: UiState,
    onSelect: (UsbStorageDevice) -> Unit,
    onAcknowledge: (Boolean) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit
) {
    val t = LocalUiText.current
    fun isSelected(dev: UsbStorageDevice): Boolean {
        val sel = state.selectedDevice ?: return false
        return sel.vendorId == dev.vendorId &&
            sel.productId == dev.productId &&
            sel.device.deviceName == dev.device.deviceName
    }

    val canContinue = state.selectedDevice != null &&
        state.acknowledgedErase &&
        (state.selectedDevice?.hasPermission == true)

    Scaffold(
        topBar = { AppTopBar(title = t.sdCard, onBack = onBack) },
        bottomBar = {
            StickyActions {
                PrimaryCta(
                    label = when {
                        state.selectedDevice == null -> t.selectADevice
                        !state.acknowledgedErase -> t.confirmEraseToContinue
                        state.selectedDevice?.hasPermission != true -> t.waitingUsbPermission
                        else -> t.continueLabel
                    },
                    onClick = onContinue,
                    enabled = canContinue
                )
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Stepper(current = 2, t = t)

            state.image?.let { image ->
                SummaryCard(
                    title = t.summaryTitle,
                    entries = listOf(
                        SummaryEntry(
                            label = t.stepImage,
                            value = image.displayName,
                            detail = formatBytes(image.sizeBytes)
                        )
                    )
                )
            }

            if (state.devices.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.Usb,
                    title = t.noReaderTitle,
                    body = t.plugInReader
                )
            }

            state.devices.forEach { dev ->
                val selected = isSelected(dev)
                val permission = when {
                    selected && dev.hasPermission -> t.selectedPermissionGranted
                    selected && !dev.hasPermission -> t.selectedWaitingPermission
                    dev.hasPermission -> t.permissionGrantedTap
                    else -> t.tapToSelectAllow
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 76.dp)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onSelect(dev) }
                        )
                        .semantics {
                            contentDescription = buildString {
                                append(dev.name)
                                append(", ")
                                append(deviceIdentity(dev))
                                append(", ")
                                append(permission)
                                if (selected) {
                                    append(", ")
                                    append(t.selectedLabel)
                                }
                            }
                            this.selected = selected
                        },
                    shape = MaterialTheme.shapes.large,
                    border = if (selected) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (selected) Icons.Filled.Check else Icons.Filled.Memory,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                dev.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                deviceIdentity(dev),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                permission,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (selected) FontWeight.Medium
                                else FontWeight.Normal,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (selected) {
                            Text(
                                t.selectedLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Erase acknowledgement — destructive, so it reads as one.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            t.eraseWarning,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    CheckRow(
                        label = t.eraseAcknowledge,
                        checked = state.acknowledgedErase,
                        onCheckedChange = onAcknowledge
                    )
                }
            }

            state.error?.let { error ->
                ErrorCard(
                    title = t.errorTitle,
                    detail = error,
                    retryLabel = if (state.selectedDevice != null) t.retry else null,
                    onRetry = state.selectedDevice?.let { dev -> { onSelect(dev) } }
                )
            }

            if (state.selectedDevice != null && state.selectedDevice?.hasPermission != true) {
                InfoNote(t.usbPermissionHint)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Step 3 — Configure, then Step 4 — Review (same destination; onFlash only
// fires from the destructive review confirmation, navigation unchanged)
// ---------------------------------------------------------------------------

@Composable
fun ConfigScreen(
    state: UiState,
    onChange: ((PiConfiguration) -> PiConfiguration) -> Unit,
    onApplyPreset: (ConfigPreset) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onBack: () -> Unit,
    onFlash: () -> Unit
) {
    val t = LocalUiText.current
    val c = state.config
    fun set(block: PiConfiguration.() -> PiConfiguration) = onChange { it.block() }
    val credentialsOk = c.username.isNotBlank() &&
        (c.password.isNotBlank() || c.sshPublicKey.isNotBlank())
    val hasImage = state.image != null
    val hasDevice = state.selectedDevice != null &&
        state.selectedDevice?.hasPermission == true
    val canFlash = credentialsOk && hasImage && hasDevice && state.acknowledgedErase
    var showSave by remember { mutableStateOf(false) }
    var saveName by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<ConfigPreset?>(null) }
    var showReview by remember { mutableStateOf(false) }

    BackHandler(enabled = showReview) { showReview = false }

    if (showReview && canFlash) {
        ReviewStep(
            state = state,
            onCancel = { showReview = false },
            onConfirm = onFlash
        )
        return
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = { AppTopBar(title = t.headlessSetup, onBack = onBack) },
        bottomBar = {
            StickyActions {
                PrimaryCta(
                    label = when {
                        !credentialsOk -> t.flashNeedsCredentials
                        !hasImage && !hasDevice -> t.flashNeedsImageAndCard
                        !hasImage -> t.flashNeedsImage
                        !hasDevice -> t.flashNeedsCard
                        !state.acknowledgedErase -> t.flashNeedsAck
                        else -> t.reviewCta
                    },
                    onClick = { showReview = true },
                    enabled = canFlash
                )
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Stepper(current = 3, t = t)

            val summary = buildList {
                state.image?.let {
                    add(SummaryEntry(t.stepImage, it.displayName, formatBytes(it.sizeBytes)))
                }
                state.selectedDevice?.let {
                    add(SummaryEntry(t.stepTarget, it.name, deviceIdentity(it)))
                }
            }
            SummaryCard(title = t.summaryTitle, entries = summary)

            if (!hasDevice) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Text(
                            t.noCardBanner,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            state.error?.let { error ->
                ErrorCard(title = t.errorTitle, detail = error)
            }

            // Templates
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.templates, hint = t.templatesHint)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.templates.forEach { preset ->
                        ChoiceChip(
                            label = t.presetLabel(preset),
                            selected = state.activePresetId == preset.id,
                            onClick = { onApplyPreset(preset) }
                        )
                    }
                }
            }

            // Saved presets
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.yourPresets)
                if (state.presets.isEmpty()) {
                    Text(
                        t.noPresetsYet,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            state.presets.forEachIndexed { index, preset ->
                                val active = state.activePresetId == preset.id
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier.padding(horizontal = 20.dp)
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .selectable(
                                            selected = active,
                                            role = Role.RadioButton,
                                            onClick = { onApplyPreset(preset) }
                                        )
                                        .semantics {
                                            contentDescription = if (active) {
                                                "${preset.name}, ${t.selectedLabel}"
                                            } else {
                                                preset.name
                                            }
                                            this.selected = active
                                        }
                                        .padding(start = 20.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (active) {
                                        Icon(
                                            Icons.Filled.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    } else {
                                        Spacer(Modifier.size(22.dp))
                                    }
                                    Text(
                                        preset.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (active) FontWeight.SemiBold
                                        else FontWeight.Normal,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { pendingDelete = preset },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "${t.delete} ${preset.name}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                SecondaryCta(
                    label = if (state.activePresetId != null &&
                        state.presets.any { it.id == state.activePresetId }
                    ) {
                        t.updateOrSavePreset
                    } else {
                        t.saveAsPreset
                    },
                    onClick = {
                        saveName = state.presets.find { it.id == state.activePresetId }?.name
                            ?: c.hostname.ifBlank { "Preset" }
                        showSave = true
                    }
                )
            }

            // Identity
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.identity)
                Field(c.hostname, { v -> set { copy(hostname = v) } }, label = t.hostname)
                Field(c.username, { v -> set { copy(username = v) } }, label = t.username)
                Field(
                    c.password,
                    { v -> set { copy(password = v) } },
                    label = t.password,
                    password = true,
                    keyboardType = KeyboardType.Password
                )
            }

            // SSH
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.ssh)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChoiceChip(
                        label = t.enableSsh,
                        selected = c.enableSsh,
                        onClick = { set { copy(enableSsh = !enableSsh) } }
                    )
                    ChoiceChip(
                        label = t.sshPassword,
                        selected = c.sshAuthMode == SshAuthMode.PASSWORD,
                        onClick = { set { copy(sshAuthMode = SshAuthMode.PASSWORD) } }
                    )
                    ChoiceChip(
                        label = t.sshKey,
                        selected = c.sshAuthMode == SshAuthMode.KEY,
                        onClick = { set { copy(sshAuthMode = SshAuthMode.KEY) } }
                    )
                    ChoiceChip(
                        label = t.sshBoth,
                        selected = c.sshAuthMode == SshAuthMode.BOTH,
                        onClick = { set { copy(sshAuthMode = SshAuthMode.BOTH) } }
                    )
                }
                Field(
                    c.sshPublicKey,
                    { v -> set { copy(sshPublicKey = v) } },
                    label = t.sshPublicKey,
                    singleLine = false,
                    minLines = 2
                )
            }

            // Wi-Fi
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.wifi)
                CheckRow(
                    label = t.configureWifi,
                    checked = c.enableWifi,
                    onCheckedChange = { v -> set { copy(enableWifi = v) } }
                )
                Field(
                    c.wifiSsid,
                    { v -> set { copy(wifiSsid = v) } },
                    label = t.ssid,
                    enabled = c.enableWifi
                )
                Field(
                    c.wifiPassword,
                    { v -> set { copy(wifiPassword = v) } },
                    label = t.wifiPassword,
                    enabled = c.enableWifi,
                    password = true,
                    keyboardType = KeyboardType.Password
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChoiceChip(
                        label = t.wpa2,
                        selected = c.wifiSecurity == WifiSecurity.WPA2,
                        onClick = { set { copy(wifiSecurity = WifiSecurity.WPA2) } },
                        enabled = c.enableWifi
                    )
                    ChoiceChip(
                        label = t.wpa3,
                        selected = c.wifiSecurity == WifiSecurity.WPA3,
                        onClick = { set { copy(wifiSecurity = WifiSecurity.WPA3) } },
                        enabled = c.enableWifi
                    )
                    ChoiceChip(
                        label = t.openWifi,
                        selected = c.wifiSecurity == WifiSecurity.OPEN,
                        onClick = { set { copy(wifiSecurity = WifiSecurity.OPEN) } },
                        enabled = c.enableWifi
                    )
                }
            }

            // Region
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionHeader(title = t.region)
                Field(
                    c.country,
                    { v -> set { copy(country = v.uppercase()) } },
                    label = t.country,
                    keyboardType = KeyboardType.Ascii
                )
                Field(c.timezone, { v -> set { copy(timezone = v) } }, label = t.timezone)
            }

            // First boot
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionHeader(title = t.firstBoot)
                CheckRow(
                    label = t.aptUpdateUpgrade,
                    checked = c.aptUpdateUpgrade,
                    onCheckedChange = { v -> set { copy(aptUpdateUpgrade = v) } }
                )
                CheckRow(
                    label = t.installCoolify,
                    checked = c.installCoolify,
                    onCheckedChange = { v -> set { copy(installCoolify = v) } }
                )
            }
        }
    }

    if (showSave) {
        AlertDialog(
            onDismissRequest = { showSave = false },
            shape = MaterialTheme.shapes.extraLarge,
            title = {
                Text(
                    t.savePresetTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        t.savePresetHint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Field(
                        value = saveName,
                        onValueChange = { saveName = it },
                        label = t.name
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSavePreset(saveName)
                        showSave = false
                    },
                    enabled = saveName.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        t.save,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSave = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(t.cancel, style = MaterialTheme.typography.labelLarge) }
            }
        )
    }

    pendingDelete?.let { preset ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = MaterialTheme.shapes.extraLarge,
            title = {
                Text(
                    t.deletePresetTitle.format(preset.name),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(t.deletePresetBody, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeletePreset(preset.id)
                        pendingDelete = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        t.delete,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(t.cancel, style = MaterialTheme.typography.labelLarge) }
            }
        )
    }
}

/**
 * Step 4 — Review. Deliberately distinct from every other step: the card
 * that will be erased is named large, the deletion is stated in plain
 * language, the confirm carries the consequence in its label and uses the
 * error colour, and keeping the card unchanged is the safer, thumb-nearest
 * action at the bottom of the sticky bar.
 */
@Composable
private fun ReviewStep(
    state: UiState,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val t = LocalUiText.current
    val c = state.config
    val device = state.selectedDevice

    Scaffold(
        topBar = { AppTopBar(title = t.reviewTitle, onBack = onCancel) },
        bottomBar = {
            StickyActions {
                if (device != null) {
                    Button(
                        onClick = onConfirm,
                        shape = PillShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            t.eraseAndFlash.format(device.name),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                // Safer default: tonal, full width, closest to the thumb.
                Button(
                    onClick = onCancel,
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                ) {
                    Text(
                        t.keepCard,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Stepper(current = 4, t = t)

            if (device != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onError,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    device.name,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    deviceIdentity(device),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        Text(
                            t.deletionLine.format(device.name),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            val sshValue = if (!c.enableSsh) {
                t.stateOff
            } else {
                val mode = when (c.sshAuthMode) {
                    SshAuthMode.PASSWORD -> t.sshPassword
                    SshAuthMode.KEY -> t.sshKey
                    SshAuthMode.BOTH -> t.sshBoth
                }
                "${t.stateOn} · $mode"
            }
            val wifiValue = if (!c.enableWifi) {
                t.stateOff
            } else {
                c.wifiSsid.ifBlank { t.stateOn }
            }
            SummaryCard(
                title = t.summaryTitle,
                entries = buildList {
                    state.image?.let {
                        add(
                            SummaryEntry(
                                t.stepImage,
                                it.displayName,
                                "${formatBytes(it.sizeBytes)} · ${it.compression.name}"
                            )
                        )
                    }
                    device?.let {
                        add(SummaryEntry(t.stepTarget, it.name, deviceIdentity(it)))
                    }
                    add(SummaryEntry(t.hostname, c.hostname.ifBlank { "—" }))
                    add(SummaryEntry(t.username, c.username.ifBlank { "—" }))
                    add(SummaryEntry(t.ssh, sshValue))
                    add(SummaryEntry(t.wifi, wifiValue))
                    add(SummaryEntry(t.timezone, c.timezone.ifBlank { "—" }))
                }
            )

            InfoNote(t.dontUnplug)
        }
    }
}

// ---------------------------------------------------------------------------
// Flashing
// ---------------------------------------------------------------------------

@Composable
fun FlashProgressScreen(
    state: UiState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDone: () -> Unit
) {
    val t = LocalUiText.current
    val p = state.progress
    val view = LocalView.current
    val busy = p.phase != FlashPhase.SUCCESS &&
        p.phase != FlashPhase.FAILED &&
        p.phase != FlashPhase.CANCELLED &&
        p.phase != FlashPhase.IDLE

    DisposableEffect(p.phase) {
        val window = (view.context as? android.app.Activity)?.window
        if (busy) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(p.phase) {
        if (p.phase == FlashPhase.SUCCESS) onDone()
    }

    val percent = if (p.totalBytes > 0) {
        ((p.bytesWritten * 100) / p.totalBytes).toInt().coerceIn(0, 100)
    } else {
        null
    }
    val message = p.message.ifBlank {
        when (p.phase) {
            FlashPhase.PREPARING -> t.msgPreparing
            FlashPhase.WRITING -> t.msgWriting
            FlashPhase.SYNCING -> t.msgSyncing
            FlashPhase.CONFIGURING -> t.msgConfiguring
            else -> ""
        }
    }

    Scaffold(
        topBar = { AppTopBar(title = t.flashing) },
        bottomBar = {
            StickyActions {
                when (p.phase) {
                    FlashPhase.FAILED, FlashPhase.CANCELLED ->
                        PrimaryCta(label = t.back, onClick = onRetry)
                    FlashPhase.SUCCESS ->
                        PrimaryCta(label = t.done, onClick = onDone)
                    else ->
                        SecondaryCta(label = t.cancel, onClick = onCancel)
                }
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(
                                    when (p.phase) {
                                        FlashPhase.FAILED ->
                                            MaterialTheme.colorScheme.errorContainer
                                        FlashPhase.SUCCESS ->
                                            MaterialTheme.colorScheme.primaryContainer
                                        else -> MaterialTheme.colorScheme.secondaryContainer
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                busy -> CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 3.dp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                p.phase == FlashPhase.FAILED -> Icon(
                                    Icons.Filled.Error,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(28.dp)
                                )
                                p.phase == FlashPhase.SUCCESS -> Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(28.dp)
                                )
                                else -> Icon(
                                    Icons.Filled.SdCard,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                t.phaseTitle(p.phase),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (message.isNotBlank()) {
                                Text(
                                    message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (percent != null && (p.phase == FlashPhase.WRITING || p.phase == FlashPhase.VERIFYING)) {
                            Text(
                                "$percent%",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    when {
                        p.totalBytes > 0 && (p.phase == FlashPhase.WRITING || p.phase == FlashPhase.VERIFYING) -> {
                            LinearProgressIndicator(
                                progress = { p.fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(PillShape)
                                    .semantics {
                                        contentDescription = "$percent%"
                                    },
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                            Text(
                                "${formatBytes(p.bytesWritten)} / " +
                                    formatBytes(p.totalBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "${formatSpeed(p.bytesPerSecond)} · ETA " +
                                    formatEta(
                                        p.totalBytes - p.bytesWritten,
                                        p.bytesPerSecond
                                    ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        busy -> {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(PillShape),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                            if (p.bytesWritten > 0) {
                                Text(
                                    t.writtenSoFar.format(formatBytes(p.bytesWritten)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        p.phase == FlashPhase.SUCCESS -> {
                            LinearProgressIndicator(
                                progress = { 1f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(PillShape),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        }
                        else -> Unit
                    }
                }
            }

            p.error?.let { error ->
                ErrorCard(
                    title = t.errorTitle,
                    detail = error.message,
                    retryLabel = t.back,
                    onRetry = onRetry
                )
            }

            if (busy) {
                InfoNote(t.dontUnplug)
                InfoNote(t.cancelSafety)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Done
// ---------------------------------------------------------------------------

@Composable
fun SuccessScreen(state: UiState, onHome: () -> Unit) {
    val t = LocalUiText.current
    val s = state.progress.summary

    Scaffold(
        topBar = { AppTopBar(title = t.readyTitle) },
        bottomBar = {
            StickyActions {
                PrimaryCta(label = t.flashAnother, onClick = onHome)
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenMargin, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(44.dp)
                )
            }
            Text(
                t.cardFlashed,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold
            )

            SummaryCard(
                title = t.summaryTitle,
                entries = buildList {
                    add(
                        SummaryEntry(
                            t.hostname,
                            s?.hostname ?: state.config.hostname
                        )
                    )
                    val imageName = s?.imageName ?: state.image?.displayName
                    if (!imageName.isNullOrBlank()) {
                        add(SummaryEntry(t.stepImage, imageName))
                    }
                    s?.deviceName?.takeIf { it.isNotBlank() }?.let {
                        add(SummaryEntry(t.stepTarget, it))
                    }
                }
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    listOf(t.successStepEject, t.insertCard).forEachIndexed { index, step ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "${index + 1}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Text(
                                step,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(top = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
