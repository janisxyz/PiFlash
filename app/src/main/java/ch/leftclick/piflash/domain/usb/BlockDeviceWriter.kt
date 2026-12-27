package ch.leftclick.piflash.domain.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class BlockDeviceWriter(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    private val lun: Int = 0,
    /**
     * When true, [lun] is the LUN the user explicitly chose/confirmed: only that
     * LUN is probed and written, and initialization fails if it is not ready.
     * When false (legacy callers with no LUN choice), initialize() probes every
     * LUN and only proceeds if exactly one has media ready; if several do, it
     * refuses rather than guessing which card to erase.
     */
    private val requireExactLun: Boolean = false
) : AutoCloseable {

    var blockSize: Int = 512
        private set
    var capacityBytes: Long = 0L
        private set

    private var activeLun: Int = lun

    /** The LUN that will actually be read/written. Valid after [initialize]. */
    val selectedLun: Int get() = activeLun

    /** Highest LUN reported by GET MAX LUN. Valid after [initialize]. */
    var maxLun: Int = 0
        private set

    /**
     * Checked between blocking SCSI transfers (write/read chunks, retries,
     * sync). The blocking calls themselves cannot be interrupted, but a set
     * check stops the next transfer from starting after cancellation.
     * SdCardFlasher binds this to its coroutine job; it stays bound for the
     * configure phase that follows on the same writer/job.
     */
    @Volatile var cancellationCheck: (() -> Boolean)? = null

    private fun checkCancelled() {
        if (cancellationCheck?.invoke() == true) throw CancellationException("Cancelled")
    }

    private var tag: Int = 1
    private val ioTimeoutMs = 5_000
    private val initTimeoutMs = 2_000
    private val outRequest = UsbRequest()
    private val inRequest = UsbRequest()
    private val xferLock = Any()
    private var requestsReady = false
    private val usbThread = HandlerThread("piflash-usb").apply { start() }
    private val usbHandler = Handler(usbThread.looper)
    @Volatile private var lastOp: String = ""

    suspend fun initialize(onStatus: suspend (String) -> Unit = {}) {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        fun timedOut() = SystemClock.elapsedRealtime() > deadline

        onStatus("Claiming USB interface…")
        lastOp = "claimInterface"
        val claimed = onUsb(3_000) { connection.claimInterface(usbInterface, true) }
        if (!claimed) {
            throw ScsiException("Failed to claim USB mass-storage interface")
        }
        if (!UsbOem.quirkyUsbStack) {
            runCatching { onUsb(1_000) { connection.setInterface(usbInterface) } }
        }
        if (UsbOem.quirkyUsbStack) delay(200)
        // Note: if GET MAX LUN itself fails we can only assume a single-LUN
        // device (LUN 0); blindly probing 0..15 would wedge many readers.
        maxLun = runCatching { getMaxLun() }.getOrDefault(0).coerceIn(0, 15)
        if (requireExactLun && lun !in 0..maxLun) {
            throw ScsiException(
                "Chosen LUN $lun does not exist on this reader (max LUN $maxLun). " +
                    "Refusing to write a different LUN than the one confirmed."
            )
        }
        val candidates: List<Int> = if (requireExactLun) listOf(lun) else (0..maxLun).toList()
        var last: ScsiException? = null
        val readyLuns = mutableListOf<Int>()
        var probedAll = true
        for (tryLun in candidates) {
            currentCoroutineContext().ensureActive()
            if (timedOut()) {
                probedAll = false
                break
            }
            try {
                onStatus("Talking to reader (LUN $tryLun)…")
                runCatching { inquiry(tryLun) }.onFailure {
                    Log.w(TAG, "INQUIRY LUN $tryLun failed: ${it.message}")
                }
                waitUntilReady(tryLun, onStatus, deadline)
                readyLuns += tryLun
                // Keep probing the remaining LUNs (INQUIRY/TUR are read-only):
                // stopping at the first ready LUN is how the wrong card in a
                // multi-slot reader gets erased.
            } catch (e: ScsiException) {
                last = e
                if (e.asc == 0x3A || e.asc == 0x25) {
                    // 0x3A medium not present / 0x25 logical unit not
                    // supported: the device answered correctly, the bus is
                    // healthy, no reset needed for this empty/absent slot.
                    continue
                }
                if (readyLuns.isEmpty()) {
                    onStatus("LUN $tryLun not ready — resetting…")
                    resetRecovery()
                }
            }
        }
        when {
            readyLuns.size > 1 -> throw ScsiException(
                "This reader has media ready on multiple LUNs (${readyLuns.joinToString()}). " +
                    "PiFlash will not guess which one to erase: remove every card/drive " +
                    "except the target SD card and retry."
            )
            readyLuns.isEmpty() -> throw last ?: ScsiException(
                "The USB reader did not become ready in time. Unplug it, reinsert the SD card, and retry." +
                    if (UsbOem.quirkyUsbStack) "\n\n${UsbOem.otgHint}" else "",
                retryable = true
            )
            !probedAll && !requireExactLun -> throw ScsiException(
                "Could not check every LUN on this reader in time, so PiFlash cannot " +
                    "confirm LUN ${readyLuns.single()} is the only card present. " +
                    "Remove any other cards/drives and retry.",
                retryable = true
            )
        }
        activeLun = readyLuns.single()
        currentCoroutineContext().ensureActive()
        // Re-confirm the chosen LUN is still ready after probing/resetting
        // others, so the LUN bound here is the LUN that gets written.
        execute(
            Scsi.testUnitReady(), 0, true,
            lun = activeLun, retries = 1, timeoutMs = initTimeoutMs
        )
        onStatus("Reading card size (LUN $activeLun)…")
        val (lastLba, size) = readCapacity(activeLun)
        if (size < 512 || size > 65536 || (size and (size - 1)) != 0) {
            throw ScsiException("Reader reported an implausible block size ($size); refusing to write.")
        }
        if (lastLba < 0 || lastLba >= Long.MAX_VALUE / size) {
            throw ScsiException("Reader reported an implausible capacity; refusing to write.")
        }
        blockSize = size
        capacityBytes = (lastLba + 1L) * blockSize
        if (capacityBytes <= 0) {
            throw ScsiException("Reader reported zero capacity; refusing to write.")
        }
        if (isWriteProtected(activeLun)) {
            throw ScsiException("The SD card is write-protected. Slide the lock off and retry.")
        }
        onStatus("Card ready · LUN $activeLun · ${capacityBytes / (1024 * 1024)} MB")
    }

    fun writeBlocks(lba: Long, data: ByteArray, length: Int) {
        checkCancelled()
        require(length >= 0 && length % blockSize == 0) { "Write length must be a multiple of $blockSize" }
        require(length <= data.size)
        if (length == 0) return
        requireRange(lba, length / blockSize, "write")
        var offset = 0
        var at = lba
        var chunkBlocks = preferredWriteBlocks(length / blockSize)
        while (offset < length) {
            checkCancelled()
            val blocks = minOf(chunkBlocks, (length - offset) / blockSize)
            val bytes = blocks * blockSize
            try {
                val slice = if (offset == 0 && bytes == length) data else data.copyOfRange(offset, offset + bytes)
                scsiWrite(at, slice, bytes)
                offset += bytes
                at += blocks
            } catch (e: ScsiException) {
                if (e.retryable && chunkBlocks > 1) {
                    chunkBlocks = (chunkBlocks / 4).coerceAtLeast(1)
                    continue
                }
                throw e
            }
        }
    }

    fun readBlocks(lba: Long, length: Int): ByteArray {
        checkCancelled()
        require(length >= 0 && length % blockSize == 0) { "Read length must be a multiple of $blockSize" }
        if (length == 0) return ByteArray(0)
        requireRange(lba, length / blockSize, "read")
        val out = ByteArray(length)
        var offset = 0
        var at = lba
        while (offset < length) {
            checkCancelled()
            // Chunked: READ(10) block count is 16-bit, and one huge bulk
            // transfer is neither cancellable nor reliable on quirky stacks.
            val blocks = minOf(256, (length - offset) / blockSize)
            val bytes = blocks * blockSize
            val chunk = ByteArray(bytes)
            execute(scsiReadCdb(at, blocks), bytes, false, inBuf = chunk)
            chunk.copyInto(out, offset)
            offset += bytes
            at += blocks
        }
        return out
    }

    /**
     * Flush the device write cache. A genuinely unsupported command
     * (05/20/xx) is ignored inside execute(); every other failure —
     * medium/hardware error, not ready, timeout — propagates, so callers
     * never report success while data may still sit in volatile cache.
     */
    fun synchronizeCache() {
        checkCancelled()
        // Flushing a large dirty cache legitimately takes longer than the
        // normal 5 s transfer timeout; give it room instead of failing (or,
        // previously, silently swallowing the timeout).
        execute(
            Scsi.synchronizeCache10(), 0, true,
            ignoreUnsupported = true, retries = 1, timeoutMs = SYNC_TIMEOUT_MS
        )
        checkCancelled()
    }

    /** Refuse any transfer outside the capacity learned in [initialize], before it starts. */
    private fun requireRange(lba: Long, blocks: Int, op: String) {
        require(lba >= 0) { "LBA must be >= 0, was $lba" }
        require(blocks >= 1) { "Block count must be >= 1, was $blocks" }
        if (capacityBytes <= 0) {
            throw ScsiException(
                "Card capacity is unknown (writer not initialized); refusing to $op blind."
            )
        }
        val capacityBlocks = capacityBytes / blockSize
        if (lba > capacityBlocks - blocks) {
            throw ScsiException(
                "Refusing to $op beyond the card: LBA $lba + $blocks blocks exceeds " +
                    "$capacityBlocks blocks (LUN $activeLun)."
            )
        }
    }

    private fun scsiWrite(lba: Long, data: ByteArray, length: Int) {
        val blocks = length / blockSize
        val cdb = if (lba + blocks - 1 > 0xFFFFFFFFL) {
            Scsi.write16(lba, blocks)
        } else {
            Scsi.write10(lba, blocks)
        }
        execute(cdb, length, true, outBuf = data)
    }

    private fun scsiReadCdb(lba: Long, blocks: Int): ByteArray =
        if (lba + blocks - 1 > 0xFFFFFFFFL) Scsi.read16(lba, blocks) else Scsi.read10(lba, blocks)

    private fun preferredWriteBlocks(total: Int): Int {
        val maxByPacket = ((bulkOut.maxPacketSize * 32) / blockSize).coerceAtLeast(1)
        val cap = if (UsbOem.quirkyUsbStack) 32 else 256
        return minOf(total, maxByPacket, cap)
    }

    private fun inquiry(useLun: Int) {
        execute(Scsi.inquiry(), 36, false, inBuf = ByteArray(36), lun = useLun, retries = 2, timeoutMs = initTimeoutMs)
    }

    private suspend fun waitUntilReady(
        useLun: Int,
        onStatus: suspend (String) -> Unit,
        deadline: Long
    ) {
        var last: ScsiException? = null
        repeat(12) { attempt ->
            if (SystemClock.elapsedRealtime() > deadline) {
                throw last ?: ScsiException("Timed out waiting for the SD card", retryable = true)
            }
            lastOp = "TEST UNIT READY LUN $useLun #${attempt + 1}"
            onStatus("Waiting for SD card… (${attempt + 1}/12)")
            try {
                execute(
                    Scsi.testUnitReady(),
                    0,
                    true,
                    lun = useLun,
                    retries = 0,
                    timeoutMs = initTimeoutMs
                )
                return
            } catch (e: ScsiException) {
                last = e
                if (e.asc == 0x3A) {
                    throw ScsiException(Scsi.senseMessage(e.senseKey, e.asc, e.ascq), e.senseKey, e.asc, e.ascq)
                }
                if (attempt == 4) {
                    runCatching {
                        execute(
                            Scsi.startStopUnit(true),
                            0,
                            true,
                            lun = useLun,
                            ignoreUnsupported = true,
                            timeoutMs = initTimeoutMs
                        )
                    }
                }
                delay(120L * (attempt + 1).coerceAtMost(4))
            }
        }
        val e = last
        throw ScsiException(
            (e?.message ?: "Reader never became ready") + " ($lastOp)",
            e?.senseKey ?: -1,
            e?.asc ?: -1,
            e?.ascq ?: -1,
            retryable = true
        )
    }

    private fun readCapacity(useLun: Int): Pair<Long, Int> {
        val buf10 = ByteArray(8)
        var saturated10 = false
        try {
            execute(Scsi.readCapacity10(), 8, false, inBuf = buf10, lun = useLun, retries = 3, timeoutMs = initTimeoutMs)
            val (last, size) = Scsi.parseCapacity10(buf10)
            if (last != 0xFFFFFFFFL && size > 0) return last to size
            // 0xFFFFFFFF is the saturation marker: real capacity needs (16).
            saturated10 = last == 0xFFFFFFFFL
        } catch (e: ScsiException) {
            Log.w(TAG, "READ CAPACITY(10) failed: ${e.message}")
        }
        val buf16 = ByteArray(32)
        try {
            execute(Scsi.readCapacity16(), 32, false, inBuf = buf16, lun = useLun, retries = 2, timeoutMs = initTimeoutMs)
        } catch (e: ScsiException) {
            if (saturated10) {
                // Never guess/truncate capacity for a >2 TiB device: writing
                // with a wrong capacity risks wrapping onto low LBAs.
                throw ScsiException(
                    "This card/drive is larger than 2 TiB and the reader does not " +
                        "support READ CAPACITY(16), so its real size cannot be " +
                        "confirmed. Refusing to write. (${e.message})",
                    e.senseKey, e.asc, e.ascq
                )
            }
            throw e
        }
        val (last, size) = Scsi.parseCapacity16(buf16)
        if (size <= 0) throw ScsiException("READ CAPACITY returned block size 0")
        if (last < 0) throw ScsiException("READ CAPACITY(16) returned an implausible last LBA; refusing to write.")
        return last to size
    }

    private fun isWriteProtected(useLun: Int): Boolean {
        val buf = ByteArray(64)
        return try {
            execute(Scsi.modeSense6(), buf.size, false, inBuf = buf, lun = useLun, retries = 1, timeoutMs = initTimeoutMs)
            Scsi.isWriteProtected(buf)
        } catch (_: Exception) {
            false
        }
    }

    private fun execute(
        cdb: ByteArray,
        dataLength: Int,
        directionOut: Boolean,
        outBuf: ByteArray? = null,
        inBuf: ByteArray? = null,
        lun: Int = this.activeLun,
        retries: Int = 2,
        ignoreUnsupported: Boolean = false,
        timeoutMs: Int = ioTimeoutMs
    ) {
        var lastError: ScsiException? = null
        val attempts = retries + 1
        repeat(attempts) { attempt ->
            checkCancelled()
            try {
                lastOp = "SCSI op=0x${Integer.toHexString(cdb[0].toInt() and 0xFF)} lun=$lun len=$dataLength"
                val expectedTag = sendCbw(dataLength, directionOut, cdb, lun, timeoutMs)
                var earlyCsw: Csw? = null
                if (dataLength > 0) {
                    if (directionOut) bulkOutAll(outBuf ?: ByteArray(dataLength), dataLength, timeoutMs)
                    else earlyCsw = bulkInAll(inBuf ?: ByteArray(dataLength), dataLength, timeoutMs)
                }
                val csw = earlyCsw ?: readCsw(expectedTag, timeoutMs)
                when (csw.status) {
                    Scsi.STATUS_PASSED -> return
                    Scsi.STATUS_FAILED, Scsi.STATUS_PHASE_ERROR -> {
                        if (csw.status == Scsi.STATUS_PHASE_ERROR) resetRecovery()
                        val sense = requestSense(lun)
                        if (ignoreUnsupported && sense.unsupported) return
                        val retryable = sense.retryable || csw.status == Scsi.STATUS_PHASE_ERROR
                        val ex = ScsiException(sense.message, sense.senseKey, sense.asc, sense.ascq, retryable)
                        if (retryable && attempt < attempts - 1) {
                            Thread.sleep(30L * (attempt + 1))
                            lastError = ex
                        } else throw ex
                    }
                    else -> {
                        val sense = requestSense(lun)
                        throw ScsiException(
                            sense.message.ifBlank { "SCSI command failed (status=${csw.status})" },
                            sense.senseKey,
                            sense.asc,
                            sense.ascq,
                            retryable = true
                        )
                    }
                }
            } catch (e: ScsiException) {
                lastError = e
                if (!e.retryable || attempt >= attempts - 1) throw e
                checkCancelled()
                resetRecovery()
                Thread.sleep(30L * (attempt + 1))
            }
        }
        throw lastError ?: ScsiException("SCSI command failed", retryable = true)
    }

    private fun sendCbw(dataLength: Int, directionOut: Boolean, cdb: ByteArray, lun: Int, timeoutMs: Int): Int {
        val thisTag = tag++
        val packet = Scsi.buildCbw(thisTag, dataLength, directionOut, lun, cdb)
        val n = bulk(bulkOut, packet, Scsi.CBW_SIZE, timeoutMs)
        if (n != Scsi.CBW_SIZE) {
            clearHalt(bulkOut)
            throw ScsiException("CBW transfer failed (n=$n) during $lastOp", retryable = true)
        }
        return thisTag
    }

    private fun readCsw(expectedTag: Int, timeoutMs: Int, ignoreStatus: Boolean = false): Csw {
        val raw = ByteArray(Scsi.CSW_SIZE)
        var got = 0
        var tries = 0
        val tmp = ByteArray(Scsi.CSW_SIZE)
        while (got < Scsi.CSW_SIZE && tries < 6) {
            val n = bulk(bulkIn, tmp, Scsi.CSW_SIZE - got, timeoutMs)
            if (n <= 0) {
                clearHalt(bulkIn)
                if (tries == 2) resetRecovery()
                Thread.sleep(30L * (tries + 1))
                tries++
                continue
            }
            System.arraycopy(tmp, 0, raw, got, minOf(n, Scsi.CSW_SIZE - got))
            got += n
        }
        if (got < Scsi.CSW_SIZE) throw ScsiException(
            "USB reader dropped the reply (CSW n=$got). Keep PiFlash on screen.",
            retryable = true
        )
        val csw = Scsi.parseCsw(raw)
        if (csw.signature != Scsi.CSW_SIGNATURE) {
            clearHalt(bulkIn)
            throw ScsiException("Invalid CSW signature 0x${Integer.toHexString(csw.signature)}", retryable = true)
        }
        if (csw.tag != expectedTag) Log.w(TAG, "CSW tag mismatch expected=$expectedTag got=${csw.tag}")
        return csw
    }

    private fun requestSense(lun: Int): Sense {
        val thisTag = tag++
        val packet = Scsi.buildCbw(thisTag, 18, false, lun, Scsi.requestSense())
        val sent = bulk(bulkOut, packet, Scsi.CBW_SIZE, initTimeoutMs)
        if (sent != Scsi.CBW_SIZE) {
            clearHalt(bulkOut)
            return Sense(0, -1, 0, 0, ByteArray(0))
        }
        val data = ByteArray(18)
        val bounce = ByteArray(18)
        val n = bulk(bulkIn, bounce, 18, initTimeoutMs)
        if (n > 0) {
            if (Scsi.isCsw(bounce)) {
                return Sense(0, -1, 0, 0, ByteArray(0))
            }
            System.arraycopy(bounce, 0, data, 0, minOf(n, 18))
        }
        runCatching { readCsw(thisTag, initTimeoutMs, ignoreStatus = true) }
        if (n < 3) return Sense(0, -1, 0, 0, data)
        return Scsi.parseSense(data)
    }

    private fun bulkOutAll(data: ByteArray, length: Int, timeoutMs: Int) {
        var sent = 0
        val bounce = ByteArray((bulkOut.maxPacketSize * 64).coerceAtLeast(bulkOut.maxPacketSize))
        var stalls = 0
        while (sent < length) {
            val nwant = minOf(length - sent, bounce.size)
            System.arraycopy(data, sent, bounce, 0, nwant)
            val n = bulk(bulkOut, bounce, nwant, timeoutMs)
            if (n <= 0) {
                clearHalt(bulkOut)
                if (++stalls > 3) throw ScsiException("USB write failed at offset $sent (n=$n)", retryable = true)
                continue
            }
            sent += n
        }
    }

    private fun bulkInAll(data: ByteArray, length: Int, timeoutMs: Int): Csw? {
        var rec = 0
        val bounce = ByteArray((bulkIn.maxPacketSize * 64).coerceAtLeast(maxOf(bulkIn.maxPacketSize, Scsi.CSW_SIZE)))
        var stalls = 0
        while (rec < length) {
            val nwant = minOf(length - rec, bounce.size)
            val n = bulk(bulkIn, bounce, nwant, timeoutMs)
            if (n <= 0) {
                clearHalt(bulkIn)
                if (++stalls > 3) throw ScsiException("USB read failed (n=$n)", retryable = true)
                continue
            }
            if (rec == 0 && n >= Scsi.CSW_SIZE && Scsi.isCsw(bounce)) {
                return Scsi.parseCsw(bounce.copyOf(Scsi.CSW_SIZE))
            }
            System.arraycopy(bounce, 0, data, rec, minOf(n, length - rec))
            rec += n
        }
        return null
    }

    private fun massStorageReset() {
        val type = UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS or 0x01
        val r = onUsb(initTimeoutMs) {
            connection.controlTransfer(type, Scsi.REQ_MASS_STORAGE_RESET, 0, usbInterface.id, ByteArray(0), 0, initTimeoutMs)
        }
        if (r < 0) Log.w(TAG, "Bulk-Only reset returned $r")
        clearHalt(bulkIn)
        clearHalt(bulkOut)
        requestsReady = false
        Thread.sleep(20)
    }

    private fun getMaxLun(): Int {
        val type = UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_CLASS or 0x01
        val buf = ByteArray(1)
        val r = onUsb(initTimeoutMs) {
            connection.controlTransfer(type, Scsi.REQ_GET_MAX_LUN, 0, usbInterface.id, buf, 1, initTimeoutMs)
        }
        return if (r >= 1) buf[0].toInt() and 0x0F else 0
    }

    private fun clearHalt(ep: UsbEndpoint) {
        runCatching {
            onUsb(initTimeoutMs) {
                connection.controlTransfer(UsbConstants.USB_DIR_OUT or 0x02, 0x01, 0, ep.address, ByteArray(0), 0, initTimeoutMs)
            }
        }
    }

    private fun resetRecovery() = massStorageReset()

    private fun prepareRequests() {
        if (requestsReady) return
        if (!outRequest.initialize(connection, bulkOut) || !inRequest.initialize(connection, bulkIn)) {
            throw ScsiException("UsbRequest.initialize failed")
        }
        requestsReady = true
    }

    private fun <T> onUsb(timeoutMs: Int, block: () -> T): T {
        if (Thread.currentThread() === usbThread) return block()
        val box = AtomicReference<Any?>()
        val fail = AtomicReference<Throwable>()
        val done = CountDownLatch(1)
        val posted = usbHandler.post {
            try {
                box.set(block())
            } catch (t: Throwable) {
                fail.set(t)
            } finally {
                done.countDown()
            }
        }
        if (!posted) throw ScsiException("USB thread is dead", retryable = true)
        if (!done.await((timeoutMs + 500).toLong(), TimeUnit.MILLISECONDS)) {
            runCatching { inRequest.cancel() }
            runCatching { outRequest.cancel() }
            Log.e(TAG, "USB hung during $lastOp after ${timeoutMs}ms")
            runCatching { connection.close() }
            throw ScsiException(
                "USB hung during $lastOp (HyperOS ignored timeout). Force-stop PiFlash, unplug the reader, retry.",
                retryable = true
            )
        }
        fail.get()?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return box.get() as T
    }

    private fun bulk(ep: UsbEndpoint, data: ByteArray, length: Int, timeoutMs: Int): Int {
        return onUsb(timeoutMs) {
            if (UsbOem.quirkyUsbStack && length > 512) {
                requestBulk(ep, data, length, timeoutMs)
            } else {
                connection.bulkTransfer(ep, data, length, timeoutMs)
            }
        }
    }

    private fun requestBulk(ep: UsbEndpoint, data: ByteArray, length: Int, timeoutMs: Int): Int {
        prepareRequests()
        val out = ep.direction == UsbConstants.USB_DIR_OUT
        val req = if (out) outRequest else inRequest
        val buf = ByteBuffer.allocateDirect(length)
        if (out) {
            buf.put(data, 0, length)
            buf.flip()
        } else {
            buf.clear()
            buf.limit(length)
        }
        synchronized(xferLock) {
            if (!req.queue(buf)) {
                throw ScsiException("USB queue failed", retryable = true)
            }
            val done = connection.requestWait(timeoutMs.toLong())
            if (done == null) {
                req.cancel()
                runCatching { connection.requestWait(50) }
                throw ScsiException("USB timed out after ${timeoutMs}ms", retryable = true)
            }
            val n = buf.position()
            if (!out && n > 0) {
                buf.position(0)
                val take = minOf(n, data.size)
                buf.get(data, 0, take)
                return take
            }
            return if (out) length else n
        }
    }

    override fun close() {
        runCatching { inRequest.close() }
        runCatching { outRequest.close() }
        runCatching { onUsb(1_000) { connection.releaseInterface(usbInterface) } }
        runCatching { connection.close() }
        usbThread.quitSafely()
    }

    companion object {
        private const val TAG = "PiFlash.BOT"
        private const val SYNC_TIMEOUT_MS = 30_000

        fun from(
            device: UsbDevice,
            connection: UsbDeviceConnection,
            lun: Int = 0,
            requireExactLun: Boolean = false
        ): BlockDeviceWriter {
            if (!UsbOem.quirkyUsbStack) {
                runCatching {
                    if (device.configurationCount > 0) connection.setConfiguration(device.getConfiguration(0))
                }
            }
            data class Candidate(val iface: UsbInterface, val inn: UsbEndpoint, val out: UsbEndpoint, val score: Int)
            val candidates = ArrayList<Candidate>()
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass != UsbConstants.USB_CLASS_MASS_STORAGE) continue
                if (iface.interfaceProtocol == Scsi.PROTOCOL_UAS) continue
                var inEp: UsbEndpoint? = null
                var outEp: UsbEndpoint? = null
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep else outEp = ep
                }
                if (inEp == null || outEp == null) continue
                var score = 1
                if (iface.interfaceSubclass == Scsi.SUBCLASS_SCSI) score += 2
                if (iface.interfaceProtocol == Scsi.PROTOCOL_BOT) score += 3
                candidates += Candidate(iface, inEp, outEp, score)
            }
            val best = candidates.maxByOrNull { it.score }
                ?: throw ScsiException("No USB mass-storage Bulk-Only interface (UAS-only readers are not supported)")
            return BlockDeviceWriter(connection, best.iface, best.inn, best.out, lun, requireExactLun)
        }
    }
}
