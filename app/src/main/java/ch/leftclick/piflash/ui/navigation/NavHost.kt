package ch.leftclick.piflash.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.ui.screens.ConfigScreen
import ch.leftclick.piflash.ui.screens.DeviceScreen
import ch.leftclick.piflash.ui.screens.FlashProgressScreen
import ch.leftclick.piflash.ui.screens.HomeScreen
import ch.leftclick.piflash.ui.screens.SettingsScreen
import ch.leftclick.piflash.ui.screens.SuccessScreen
import ch.leftclick.piflash.ui.viewmodel.FlashViewModel

object Routes {
    const val HOME = "home"
    const val DEVICE = "device"
    const val CONFIG = "config"
    const val PROGRESS = "progress"
    const val SUCCESS = "success"
    const val SETTINGS = "settings"
}

@Composable
fun PiFlashNavHost(viewModel: FlashViewModel) {
    val nav = rememberNavController()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val currentRoute = nav.currentBackStackEntryAsState().value?.destination?.route

    // Reconcile the (possibly process-death-restored) back stack with the
    // session's truth: a running flash always shows Progress, and a
    // restored Progress/Success with no live session behind it is dead
    // weight that must not trap the user.
    LaunchedEffect(state.isFlashing, state.progress.phase, currentRoute) {
        when {
            // CONFIG excluded: the normal flash-start path navigates to
            // Progress itself, and Config must stay under it for retry.
            state.isFlashing && currentRoute != null &&
                currentRoute != Routes.PROGRESS && currentRoute != Routes.CONFIG ->
                nav.navigate(Routes.PROGRESS) {
                    launchSingleTop = true
                    popUpTo(nav.graph.startDestinationId) { inclusive = false }
                }
            currentRoute == Routes.PROGRESS &&
                state.progress.phase == FlashPhase.IDLE && !state.isFlashing ->
                if (!nav.popBackStack(Routes.HOME, inclusive = false)) {
                    nav.navigate(Routes.HOME) { launchSingleTop = true }
                }
            currentRoute == Routes.SUCCESS &&
                state.progress.phase != FlashPhase.SUCCESS ->
                if (!nav.popBackStack(Routes.HOME, inclusive = false)) {
                    nav.navigate(Routes.HOME) { launchSingleTop = true }
                }
        }
    }

    var showNotificationRationale by rememberSaveable { mutableStateOf(false) }
    var notificationDismissed by rememberSaveable { mutableStateOf(false) }
    var flashPendingPermission by rememberSaveable { mutableStateOf(false) }

    fun beginFlash() {
        if (viewModel.startFlash()) {
            nav.navigate(Routes.PROGRESS) { launchSingleTop = true }
        }
    }

    // POST_NOTIFICATIONS is asked at flash time, with a rationale, not on
    // every cold start. The flash proceeds either way; without permission
    // the progress/cancel notification is simply not visible.
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        if (flashPendingPermission) {
            flashPendingPermission = false
            beginFlash()
        }
    }

    fun requestFlash() {
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPermission && !notificationDismissed) {
            showNotificationRationale = true
        } else {
            beginFlash()
        }
    }

    if (showNotificationRationale) {
        AlertDialog(
            onDismissRequest = { showNotificationRationale = false },
            title = { Text("Show flash progress?") },
            text = {
                Text(
                    "While the card is being written, PiFlash shows progress " +
                        "and a cancel button in a notification, so you can " +
                        "leave the app without losing track of the flash."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showNotificationRationale = false
                        flashPendingPermission = true
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                ) { Text("Allow notifications") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNotificationRationale = false
                        notificationDismissed = true
                        beginFlash()
                    }
                ) { Text("Flash without") }
            }
        )
    }

    if (state.flashInterrupted && !state.isFlashing) {
        AlertDialog(
            onDismissRequest = { viewModel.acknowledgeInterrupted() },
            title = { Text("Previous flash was interrupted") },
            text = {
                Text(
                    state.progress.message.ifBlank {
                        "The previous flash did not finish. The card is " +
                            "incomplete — do not boot from it; flash it again."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.acknowledgeInterrupted() }) {
                    Text("Got it")
                }
            }
        )
    }

    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                state = state,
                onImagePicked = viewModel::onImagePicked,
                onContinue = { nav.navigate(Routes.DEVICE) },
                onOpenTemplates = { nav.navigate(Routes.CONFIG) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) }
            )
        }
        composable(Routes.DEVICE) {
            DeviceScreen(
                state = state,
                onSelect = viewModel::selectDevice,
                onAcknowledge = viewModel::acknowledgeErase,
                onBack = { nav.popBackStack() },
                onContinue = { nav.navigate(Routes.CONFIG) }
            )
        }
        composable(Routes.CONFIG) {
            ConfigScreen(
                state = state,
                onChange = viewModel::updateConfig,
                onApplyPreset = viewModel::applyPreset,
                onSavePreset = viewModel::savePreset,
                onDeletePreset = viewModel::deletePreset,
                onBack = { nav.popBackStack() },
                onFlash = { requestFlash() }
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                state = state,
                onLanguage = viewModel::setLanguage,
                onThemeMode = viewModel::setThemeMode,
                onAccent = viewModel::setAccent,
                onBack = { nav.popBackStack() }
            )
        }
        composable(Routes.PROGRESS) {
            // No backing out mid-flash into Config to change image/device
            // under a running write. Cancel is the way out.
            BackHandler(enabled = state.isFlashing) { }
            FlashProgressScreen(
                state = state,
                onCancel = viewModel::cancelFlash,
                onRetry = {
                    viewModel.reset()
                    if (!nav.popBackStack(Routes.CONFIG, inclusive = false)) {
                        nav.popBackStack(Routes.HOME, inclusive = false)
                    }
                },
                onDone = {
                    if (state.progress.phase == FlashPhase.SUCCESS) {
                        nav.navigate(Routes.SUCCESS) { popUpTo(Routes.HOME) { inclusive = false } }
                    }
                }
            )
        }
        composable(Routes.SUCCESS) {
            SuccessScreen(
                state = state,
                onHome = {
                    viewModel.reset()
                    nav.popBackStack(Routes.HOME, inclusive = false)
                }
            )
        }
    }
}
