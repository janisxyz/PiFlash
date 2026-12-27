package ch.leftclick.piflash.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import ch.leftclick.piflash.domain.flash.FlashSession
import ch.leftclick.piflash.domain.image.ImageAnalyzer
import ch.leftclick.piflash.domain.model.ConfigPreset
import ch.leftclick.piflash.domain.model.ConfigTemplates
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.FlashProgress
import ch.leftclick.piflash.domain.model.PiConfiguration
import ch.leftclick.piflash.domain.model.SelectedImage
import ch.leftclick.piflash.domain.model.UsbStorageDevice
import ch.leftclick.piflash.domain.prefs.Accent
import ch.leftclick.piflash.domain.prefs.AppPreferences
import ch.leftclick.piflash.domain.prefs.AppSettings
import ch.leftclick.piflash.domain.prefs.ThemeMode
import ch.leftclick.piflash.domain.preset.PresetStore
import ch.leftclick.piflash.domain.usb.UsbStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class UiState(
    val image: SelectedImage? = null,
    val devices: List<UsbStorageDevice> = emptyList(),
    val selectedDevice: UsbStorageDevice? = null,
    val config: PiConfiguration = PiConfiguration(),
    val templates: List<ConfigPreset> = ConfigTemplates.all,
    val presets: List<ConfigPreset> = emptyList(),
    val activePresetId: String? = null,
    val progress: FlashProgress = FlashProgress(FlashPhase.IDLE),
    val error: String? = null,
    val acknowledgedErase: Boolean = false,
    val languageTag: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.RASPBERRY,
    /** Mirrors the Application-scoped session; survives this ViewModel. */
    val isFlashing: Boolean = false,
    /** Cancel requested, writes not yet stopped. */
    val cancelling: Boolean = false,
    /** Previous process died mid-flash; card may be incomplete. */
    val flashInterrupted: Boolean = false
)

/**
 * UI state only. Flash execution lives in the Application-scoped
 * [FlashSession], so clearing this ViewModel (swipe-away, Activity finish)
 * never cancels a write; a recreated ViewModel re-attaches to the running
 * flash by collecting the session state.
 */
class FlashViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = UsbStorageManager(app)
    private val analyzer = ImageAnalyzer(app)
    private val session = FlashSession.get(app)
    private val presetStore = PresetStore(app.filesDir)
    private val prefs = AppPreferences(app)
    private val uiPrefs = app.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Serializes preset/config IO so an older snapshot can't win. */
    private val presetMutex = Mutex()

    /** Set on first user edit; the async last-config load must not clobber it. */
    @Volatile
    private var configEdited = false

    private val imagePickSeq = AtomicInteger(0)

    init {
        val settings = prefs.load()
        _state.update {
            it.copy(
                languageTag = settings.languageTag,
                themeMode = settings.themeMode,
                accent = settings.accent
            )
        }
        // Re-attach to the session: a running flash, a terminal result, or
        // an interrupted marker from a dead process all land here, which is
        // what makes process-death restore show truth instead of a dead
        // Progress screen.
        viewModelScope.launch {
            combine(
                session.progress,
                session.isFlashing,
                session.cancelling,
                session.interrupted
            ) { progress, flashing, cancelling, interrupted ->
                SessionSnapshot(progress, flashing, cancelling, interrupted)
            }.collect { snap ->
                _state.update { prev ->
                    prev.copy(
                        progress = snap.progress,
                        isFlashing = snap.isFlashing,
                        cancelling = snap.cancelling,
                        flashInterrupted = snap.interrupted,
                        error = when {
                            snap.progress.phase == FlashPhase.FAILED ->
                                snap.progress.message.ifBlank { "Flash failed" }
                            snap.progress.phase == FlashPhase.IDLE -> prev.error
                            else -> snap.progress.error?.message
                        }
                    )
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (saved, last) = presetStore.load()
                _state.update {
                    it.copy(
                        presets = saved,
                        // Init race: edits made before this load finished win.
                        config = if (configEdited) it.config else last ?: it.config
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(error = "Could not load saved presets: ${t.message}") }
            }
        }
        restoreImageSelection()
        viewModelScope.launch {
            usb.observeDevices().collect { list ->
                // Decide inside update (CAS may re-run the lambda), but act
                // on the decision only after it commits: requesting USB
                // permission is a side effect and must not repeat.
                var permissionTarget: UsbStorageDevice? = null
                _state.update { prev ->
                    val refreshed = prev.selectedDevice?.let { sel ->
                        list.find { sameDevice(it, sel) }
                    }
                    val auto = when {
                        refreshed != null -> refreshed
                        prev.selectedDevice == null && list.size == 1 -> list.first()
                        prev.selectedDevice != null && list.none { sameDevice(it, prev.selectedDevice!!) } -> null
                        else -> prev.selectedDevice
                    }
                    permissionTarget =
                        if (auto != null && !auto.hasPermission &&
                            prev.selectedDevice == null && list.size == 1
                        ) {
                            auto
                        } else {
                            null
                        }
                    prev.copy(
                        devices = list,
                        selectedDevice = auto
                    )
                }
                permissionTarget?.let { usb.requestPermission(it.device) }
            }
        }
    }

    private data class SessionSnapshot(
        val progress: FlashProgress,
        val isFlashing: Boolean,
        val cancelling: Boolean,
        val interrupted: Boolean
    )

    private fun sameDevice(a: UsbStorageDevice, b: UsbStorageDevice): Boolean =
        a.vendorId == b.vendorId && a.productId == b.productId && a.device.deviceName == b.device.deviceName

    fun onImagePicked(uri: Uri) {
        if (session.isFlashing.value) return
        val seq = imagePickSeq.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // OpenDocument offers a persistable grant; taking it keeps
                // the image usable after process death.
                runCatching {
                    getApplication<Application>().contentResolver
                        .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val img = analyzer.analyzeAsync(uri)
                if (seq != imagePickSeq.get()) return@launch
                uiPrefs.edit().putString(KEY_IMAGE_URI, uri.toString()).apply()
                _state.update { it.copy(image = img, error = null) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (seq == imagePickSeq.get()) {
                    _state.update { it.copy(error = t.message ?: "Could not read that image") }
                }
            }
        }
    }

    private fun restoreImageSelection() {
        val saved = uiPrefs.getString(KEY_IMAGE_URI, null) ?: return
        val seq = imagePickSeq.get()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val img = analyzer.analyzeAsync(Uri.parse(saved))
                _state.update { prev ->
                    if (prev.image == null && seq == imagePickSeq.get()) {
                        prev.copy(image = img)
                    } else {
                        prev
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                // Grant gone or file moved: forget it rather than erroring
                // on every cold start.
                uiPrefs.edit().remove(KEY_IMAGE_URI).apply()
            }
        }
    }

    fun selectDevice(device: UsbStorageDevice) {
        if (session.isFlashing.value) return
        if (!device.hasPermission) {
            usb.requestPermission(device.device)
        }
        _state.update { prev ->
            val switching = prev.selectedDevice != null && !sameDevice(prev.selectedDevice!!, device)
            prev.copy(
                selectedDevice = device,
                acknowledgedErase = if (switching) false else prev.acknowledgedErase,
                error = null
            )
        }
    }

    fun acknowledgeErase(value: Boolean) {
        var permissionTarget: UsbStorageDevice? = null
        _state.update { prev ->
            val selected = prev.selectedDevice ?: prev.devices.singleOrNull()
            permissionTarget = selected?.takeIf { !it.hasPermission }
            prev.copy(
                acknowledgedErase = value,
                selectedDevice = selected ?: prev.selectedDevice
            )
        }
        permissionTarget?.let { usb.requestPermission(it.device) }
    }

    fun updateConfig(transform: (PiConfiguration) -> PiConfiguration) {
        configEdited = true
        _state.update { it.copy(config = transform(it.config), activePresetId = null) }
        persistConfig()
    }

    fun applyPreset(preset: ConfigPreset) {
        configEdited = true
        val current = _state.value.config
        val incoming = preset.config
        val next = if (preset.builtIn) {
            incoming.copy(
                password = incoming.password.ifBlank { current.password },
                sshPublicKey = incoming.sshPublicKey.ifBlank { current.sshPublicKey },
                wifiSsid = if (incoming.enableWifi) incoming.wifiSsid.ifBlank { current.wifiSsid } else incoming.wifiSsid,
                wifiPassword = if (incoming.enableWifi) incoming.wifiPassword.ifBlank { current.wifiPassword } else incoming.wifiPassword
            )
        } else {
            incoming
        }
        _state.update { it.copy(config = next, activePresetId = preset.id, error = null) }
        persistConfig()
    }

    fun savePreset(name: String) {
        val trimmed = name.trim().ifBlank { _state.value.config.hostname.ifBlank { "Preset" } }
        val current = _state.value.config
        viewModelScope.launch(Dispatchers.IO) {
            try {
                presetMutex.withLock {
                    val existing = _state.value.presets.find { it.name.equals(trimmed, ignoreCase = true) }
                    val preset = ConfigPreset(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = trimmed,
                        config = current,
                        savedAt = System.currentTimeMillis(),
                        builtIn = false
                    )
                    val next = (_state.value.presets.filter { it.id != preset.id } + preset)
                        .sortedBy { it.name.lowercase() }
                    presetStore.enqueueSave(next, current)
                    presetStore.flush()
                    _state.update { it.copy(presets = next, activePresetId = preset.id) }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(error = "Could not save preset: ${t.message}") }
            }
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                presetMutex.withLock {
                    val next = _state.value.presets.filter { it.id != id }
                    presetStore.enqueueSave(next, _state.value.config)
                    presetStore.flush()
                    _state.update {
                        it.copy(
                            presets = next,
                            activePresetId = if (it.activePresetId == id) null else it.activePresetId
                        )
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(error = "Could not delete preset: ${t.message}") }
            }
        }
    }

    fun setLanguage(tag: String) {
        _state.update { it.copy(languageTag = tag) }
        persistSettings()
    }

    fun setThemeMode(mode: ThemeMode) {
        _state.update { it.copy(themeMode = mode) }
        persistSettings()
    }

    fun setAccent(accent: Accent) {
        _state.update { it.copy(accent = accent) }
        persistSettings()
    }

    private fun persistSettings() {
        val s = _state.value
        runCatching { prefs.save(AppSettings(s.languageTag, s.themeMode, s.accent)) }
            .onFailure { e ->
                _state.update { it.copy(error = "Could not save settings: ${e.message}") }
            }
    }

    private fun persistConfig() {
        // Sequence is assigned synchronously at edit time; the store
        // coalesces and writes atomically on its own IO drain, so an
        // older snapshot can never overwrite a newer one.
        val s = _state.value
        presetStore.enqueueSave(s.presets, s.config)
    }

    /**
     * Returns true when the progress screen should be shown: either this
     * call started the flash, or one is already running/cancelling and the
     * user should watch that instead of starting a second writer.
     */
    fun startFlash(): Boolean {
        if (session.isFlashing.value) return true
        val s = _state.value
        val image = s.image ?: run {
            _state.update { it.copy(error = "Pick an image first") }
            return false
        }
        val device = s.selectedDevice ?: run {
            _state.update { it.copy(error = "Select the SD card reader first") }
            return false
        }
        if (!s.acknowledgedErase) {
            _state.update { it.copy(error = "Confirm that the SD card will be erased") }
            return false
        }
        if (!device.hasPermission) {
            usb.requestPermission(device.device)
            _state.update { it.copy(error = "Grant USB permission, then try again") }
            return false
        }
        persistConfig()
        _state.update { it.copy(error = null) }
        val accepted = session.start(image, device.device, s.config)
        if (!accepted && !session.isFlashing.value) {
            _state.update { it.copy(error = "Could not start the flash") }
            return false
        }
        return true
    }

    /**
     * Asks the session to cancel. CANCELLED is only reported once writes
     * have actually stopped; until then the UI shows the cancelling state.
     */
    fun cancelFlash() {
        session.cancel()
    }

    fun reset() {
        if (!session.reset()) return
        _state.update {
            it.copy(
                error = null,
                acknowledgedErase = false
            )
        }
    }

    fun acknowledgeInterrupted() {
        session.acknowledgeInterrupted()
        _state.update { it.copy(error = null, acknowledgedErase = false) }
    }

    private companion object {
        const val UI_PREFS = "piflash_ui_state"
        const val KEY_IMAGE_URI = "image_uri"
    }
}

class FlashViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return FlashViewModel(app) as T
    }
}
