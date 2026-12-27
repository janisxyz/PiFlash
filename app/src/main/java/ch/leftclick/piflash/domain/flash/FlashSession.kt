package ch.leftclick.piflash.domain.flash

import android.content.Context
import android.hardware.usb.UsbDevice
import ch.leftclick.piflash.domain.image.ImageDecompressor
import ch.leftclick.piflash.domain.model.FlashError
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.FlashProgress
import ch.leftclick.piflash.domain.model.FlashSummary
import ch.leftclick.piflash.domain.model.ImageCompression
import ch.leftclick.piflash.domain.model.PiConfiguration
import ch.leftclick.piflash.domain.model.SelectedImage
import ch.leftclick.piflash.domain.pios.FatBootWriter
import ch.leftclick.piflash.domain.pios.PiOsConfigurator
import ch.leftclick.piflash.domain.usb.BlockDeviceWriter
import ch.leftclick.piflash.domain.usb.UsbStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns flash execution.
 *
 * The process-wide instance from [get] is Application-scoped: it runs the
 * write in its own scope, so finishing the Activity or swiping the task away
 * cannot cancel a flash mid-card. [FlashForegroundService] and the UI both
 * only observe [progress]; neither owns the job.
 *
 * A marker is persisted (synchronously) before the card is touched and
 * cleared only when a terminal state is reached. If the process dies
 * mid-flash, the next process finds the marker and surfaces an explicit
 * "interrupted" state instead of a fresh IDLE screen over a half-written
 * card.
 */
class FlashSession(
    private val usb: UsbStorageManager,
    private val decompressor: ImageDecompressor,
    private val flasher: SdCardFlasher = SdCardFlasher(decompressor),
    private val configurator: PiOsConfigurator = PiOsConfigurator(),
    private val appContext: Context? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lock = Any()
    private var job: Job? = null
    private var runIdCounter = 0L

    @Volatile
    private var activeRunId = 0L

    @Volatile
    private var cancelRequested = false

    private val _progress = MutableStateFlow(FlashProgress(FlashPhase.IDLE))
    val progress: StateFlow<FlashProgress> = _progress.asStateFlow()

    private val _isFlashing = MutableStateFlow(false)
    val isFlashing: StateFlow<Boolean> = _isFlashing.asStateFlow()

    /** True from cancel request until the write has actually stopped. */
    private val _cancelling = MutableStateFlow(false)
    val cancelling: StateFlow<Boolean> = _cancelling.asStateFlow()

    /** A previous process died mid-flash; the card may be incomplete. */
    private val _interrupted = MutableStateFlow(false)
    val interrupted: StateFlow<Boolean> = _interrupted.asStateFlow()

    private val _foregroundActive = MutableStateFlow(false)
    private val _foregroundFailure = MutableStateFlow<String?>(null)

    init {
        restoreInterruptedMarker()
    }

    private fun markerPrefs() =
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun restoreInterruptedMarker() {
        val prefs = markerPrefs() ?: return
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return
        val image = prefs.getString(KEY_IMAGE, null)
        _interrupted.value = true
        _progress.value = FlashProgress(
            phase = FlashPhase.FAILED,
            message = "The previous flash" +
                (if (image.isNullOrBlank()) "" else " of $image") +
                " was interrupted before it finished. The card is incomplete — " +
                "do not boot from it; flash it again."
        )
        // Marker intentionally kept until acknowledged or a new flash starts,
        // so dying again before the user sees this still reports it.
    }

    private fun writeMarker(image: SelectedImage, device: UsbDevice) {
        // commit(), not apply(): this must survive an immediate process death.
        markerPrefs()?.edit()
            ?.putBoolean(KEY_ACTIVE, true)
            ?.putLong(KEY_STARTED_AT, System.currentTimeMillis())
            ?.putString(KEY_IMAGE, image.displayName)
            ?.putString(KEY_DEVICE, device.productName ?: device.deviceName)
            ?.commit()
    }

    private fun clearMarker() {
        markerPrefs()?.edit()?.clear()?.commit()
    }

    private fun FlashPhase.isTerminal(): Boolean =
        this == FlashPhase.SUCCESS || this == FlashPhase.FAILED || this == FlashPhase.CANCELLED

    /**
     * Single funnel for progress. Stale runs and anything arriving after a
     * terminal state are dropped, so late progress can never resurrect a
     * CANCELLED/FAILED/SUCCESS flash back to WRITING. After a cancel request
     * only byte counts move; the phase/message stay on "cancelling" until
     * the job has actually unwound.
     */
    private fun publish(runId: Long, next: FlashProgress) {
        synchronized(lock) {
            if (runId != activeRunId) return
            val current = _progress.value
            if (current.phase.isTerminal()) return
            if (cancelRequested && !next.phase.isTerminal()) {
                _progress.value = current.copy(
                    bytesWritten = maxOf(current.bytesWritten, next.bytesWritten),
                    totalBytes = if (next.totalBytes > 0) next.totalBytes else current.totalBytes
                )
                return
            }
            _progress.value = next
        }
    }

    /**
     * Starts a flash. Returns false if one is already running (the caller
     * should just show its progress). A restart requested while a cancelled
     * flash is still winding down is accepted and joins the old job before
     * touching the card, so two writers never overlap.
     */
    fun start(image: SelectedImage, device: UsbDevice, config: PiConfiguration): Boolean {
        val ctx = appContext
        if (ctx == null) {
            _progress.value = FlashProgress(
                phase = FlashPhase.FAILED,
                message = "Flash session has no application context; flash not started."
            )
            return false
        }
        lateinit var newJob: Job
        synchronized(lock) {
            if (_isFlashing.value && !cancelRequested) return false
            val runId = ++runIdCounter
            val previous = job
            activeRunId = runId
            cancelRequested = false
            _cancelling.value = false
            _interrupted.value = false
            _isFlashing.value = true
            _progress.value = FlashProgress(FlashPhase.PREPARING, message = "Starting…")
            newJob = scope.launch(start = CoroutineStart.LAZY) {
                execute(runId, previous, ctx, image, device, config)
            }
            job = newJob
        }
        newJob.start()
        return true
    }

    private suspend fun execute(
        runId: Long,
        previous: Job?,
        ctx: Context,
        image: SelectedImage,
        device: UsbDevice,
        config: PiConfiguration
    ) {
        try {
            // Restart-after-cancel: the old writer must be fully stopped
            // (blocking USB writes included) before this run opens the card.
            previous?.join()
            currentCoroutineContext().ensureActive()

            writeMarker(image, device)

            // The card is only touched once the foreground service is
            // actually up. If it cannot start, fail loudly instead of
            // writing unprotected (no wakelock, killable process).
            _foregroundActive.value = false
            _foregroundFailure.value = null
            FlashForegroundService.start(ctx).onFailure { e ->
                throw IllegalStateException(
                    "Could not start the foreground service (${e.message ?: e.javaClass.simpleName}). " +
                        "Flash not started — the card was not touched.",
                    e
                )
            }
            awaitForegroundService(ctx)

            run(image, device, config).collect { p ->
                // The flow's own CANCELLED is dropped: the catch below
                // publishes it once the job has fully unwound.
                if (p.phase == FlashPhase.CANCELLED) return@collect
                val normalized = normalize(p)
                if (normalized.phase.isTerminal() && runId == activeRunId) {
                    clearMarker()
                }
                publish(runId, normalized)
            }
            if (runId == activeRunId && !_progress.value.phase.isTerminal()) {
                clearMarker()
                publish(
                    runId,
                    FlashProgress(
                        phase = FlashPhase.FAILED,
                        message = "Flash ended unexpectedly before completing. " +
                            "The card may be incomplete — flash it again."
                    )
                )
            }
        } catch (c: CancellationException) {
            // Reached only after the flow unwound: blocking writes returned
            // and the writer was closed. If this run was cancelled while
            // still joining a previous one, wait for that writer too, so
            // CANCELLED is never reported while writes continue.
            withContext(NonCancellable) { previous?.join() }
            if (runId == activeRunId) clearMarker()
            publish(
                runId,
                FlashProgress(
                    phase = FlashPhase.CANCELLED,
                    message = "Cancelled. If writing had begun, the card is " +
                        "incomplete — flash it again before use."
                )
            )
            throw c
        } catch (t: Throwable) {
            if (runId == activeRunId) clearMarker()
            publish(
                runId,
                FlashProgress(
                    phase = FlashPhase.FAILED,
                    error = FlashError(t.message ?: t.javaClass.simpleName, t),
                    message = t.message ?: "Flash failed"
                )
            )
        } finally {
            synchronized(lock) {
                if (runId == activeRunId) {
                    clearMarker()
                    _isFlashing.value = false
                    _cancelling.value = false
                    cancelRequested = false
                }
            }
            scheduleServiceStop(runId, ctx)
        }
    }

    private suspend fun awaitForegroundService(ctx: Context) {
        val deadline = System.currentTimeMillis() + FGS_START_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (_foregroundActive.value) return
            _foregroundFailure.value?.let { reason ->
                throw IllegalStateException(
                    "Foreground service failed to start ($reason). " +
                        "Flash not started — the card was not touched."
                )
            }
            currentCoroutineContext().ensureActive()
            delay(50)
        }
        FlashForegroundService.stop(ctx)
        throw IllegalStateException(
            "Foreground service did not start in time. " +
                "Flash not started — the card was not touched."
        )
    }

    /**
     * Backstop only: the service normally stops itself when it observes the
     * terminal state (after posting the result notification). Guarded by
     * runId so it can never stop a newer flash's service.
     */
    private fun scheduleServiceStop(runId: Long, ctx: Context) {
        scope.launch {
            delay(SERVICE_STOP_BACKSTOP_MS)
            val shouldStop = synchronized(lock) {
                runId == activeRunId && !_isFlashing.value
            }
            if (shouldStop) FlashForegroundService.stop(ctx)
        }
    }

    private fun normalize(p: FlashProgress): FlashProgress {
        val msg = p.message.ifBlank { p.error?.message.orEmpty() }
            .ifBlank {
                if (p.phase == FlashPhase.FAILED) {
                    "Flash failed while talking to the USB reader"
                } else {
                    ""
                }
            }
        return p.copy(message = msg)
    }

    /**
     * Requests cancellation. The state stays on the current phase with a
     * "cancelling" message until the job has joined — blocking USB writes
     * and the configure phase only observe cancellation between operations,
     * and reporting CANCELLED before they stop is when users unplug.
     */
    fun cancel(reason: String? = null) {
        val target: Job?
        synchronized(lock) {
            if (!_isFlashing.value || cancelRequested) return
            cancelRequested = true
            _cancelling.value = true
            val current = _progress.value
            if (!current.phase.isTerminal()) {
                _progress.value = current.copy(
                    message = (reason?.let { "$it " } ?: "") +
                        "Cancelling — waiting for the current write to stop. " +
                        "Keep the card plugged in…"
                )
            }
            target = job
        }
        target?.cancel()
    }

    /** Cancels and suspends until writes have actually stopped. */
    suspend fun cancelAndJoin() {
        cancel()
        val target = synchronized(lock) { job }
        target?.join()
    }

    /** Clears a terminal/interrupted state back to IDLE. No-op mid-flash. */
    fun reset(): Boolean {
        synchronized(lock) {
            if (_isFlashing.value) return false
            activeRunId = ++runIdCounter
            cancelRequested = false
            _cancelling.value = false
            _interrupted.value = false
            _progress.value = FlashProgress(FlashPhase.IDLE)
        }
        clearMarker()
        return true
    }

    fun acknowledgeInterrupted() {
        synchronized(lock) {
            if (_isFlashing.value || !_interrupted.value) return
            _interrupted.value = false
            _progress.value = FlashProgress(FlashPhase.IDLE)
        }
        clearMarker()
    }

    // --- Foreground-service callbacks -------------------------------------

    /** Returns the run token the service must hand back on destroy. */
    internal fun onForegroundServiceStarted(): Long {
        _foregroundActive.value = true
        return activeRunId
    }

    internal fun onForegroundServiceFailed(reason: String) {
        _foregroundFailure.value = reason
        _foregroundActive.value = false
    }

    internal fun onForegroundServiceStopped(runToken: Long) {
        // Ignore a stale service instance dying after a newer run started.
        if (runToken != activeRunId) return
        _foregroundActive.value = false
        // Losing the FGS mid-flash means losing wakelock/process protection;
        // stop the write rather than continue unprotected. Terminal states
        // (normal self-stop) are unaffected.
        if (_isFlashing.value && !_progress.value.phase.isTerminal()) {
            cancel(reason = "Foreground service stopped.")
        }
    }

    /** The write itself. Collected only by [execute]; kept for testability. */
    fun run(
        image: SelectedImage,
        device: UsbDevice,
        config: PiConfiguration
    ): Flow<FlashProgress> = flow {
        val started = System.currentTimeMillis()
        try {
            emit(FlashProgress(FlashPhase.PREPARING, message = "Opening USB device…"))
            val connection = usb.openDevice(device)
            BlockDeviceWriter.from(device, connection).use { writer ->
                writer.initialize { msg ->
                    emit(FlashProgress(FlashPhase.PREPARING, message = msg))
                }
                val estimated = when {
                    image.uncompressedBytes > 0 -> image.uncompressedBytes
                    image.compression == ImageCompression.NONE -> image.sizeBytes
                    else -> 0L
                }
                emit(
                    FlashProgress(
                        FlashPhase.WRITING,
                        totalBytes = estimated,
                        message = if (estimated > 0) "Starting image write…" else "Starting image write (decompressing…)"
                    )
                )
                var actualWritten = 0L
                flasher.flash(image, writer, estimated).collect {
                    if (it.phase == FlashPhase.WRITING && it.bytesWritten > actualWritten) {
                        actualWritten = it.bytesWritten
                    }
                    emit(it)
                }
                // Configure/sync are blocking; never report SUCCESS for a
                // flash the user cancelled while they were running.
                currentCoroutineContext().ensureActive()
                emit(FlashProgress(FlashPhase.CONFIGURING, message = "Writing first-boot config"))
                val files = configurator.buildBootFiles(config)
                FatBootWriter(writer).writeFiles(files)
                currentCoroutineContext().ensureActive()
                writer.synchronizeCache()
                currentCoroutineContext().ensureActive()
                val duration = System.currentTimeMillis() - started
                val summary = FlashSummary(
                    bytesWritten = actualWritten,
                    durationMs = duration,
                    deviceName = (device.productName ?: device.deviceName) + " · LUN " + writer.selectedLun,
                    imageName = image.displayName,
                    hostname = config.hostname
                )
                emit(FlashProgress(FlashPhase.SUCCESS, message = "Done", summary = summary))
            }
        } catch (c: CancellationException) {
            emit(FlashProgress(FlashPhase.CANCELLED, message = "Cancelled"))
            throw c
        } catch (t: Throwable) {
            emit(
                FlashProgress(
                    phase = FlashPhase.FAILED,
                    error = FlashError(t.message ?: t.javaClass.simpleName, t),
                    message = t.message ?: "Flash failed"
                )
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "piflash_flash_session"
        private const val KEY_ACTIVE = "active"
        private const val KEY_STARTED_AT = "started_at"
        private const val KEY_IMAGE = "image_name"
        private const val KEY_DEVICE = "device_name"
        private const val FGS_START_TIMEOUT_MS = 5_000L
        private const val SERVICE_STOP_BACKSTOP_MS = 3_000L

        @Volatile
        private var instance: FlashSession? = null

        /** Application-scoped singleton; survives Activity/ViewModel death. */
        fun get(context: Context): FlashSession =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    FlashSession(
                        usb = UsbStorageManager(app),
                        decompressor = ImageDecompressor(app),
                        appContext = app
                    ).also { instance = it }
                }
            }
    }
}
