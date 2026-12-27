package ch.leftclick.piflash.domain.flash

import ch.leftclick.piflash.domain.image.ImageDecompressor
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.FlashProgress
import ch.leftclick.piflash.domain.model.SelectedImage
import ch.leftclick.piflash.domain.model.formatBytes
import ch.leftclick.piflash.domain.usb.BlockDeviceWriter
import ch.leftclick.piflash.domain.usb.UsbOem
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.InputStream
import java.security.MessageDigest

class SdCardFlasher(
    private val decompressor: ImageDecompressor
) {
    fun flash(
        image: SelectedImage,
        writer: BlockDeviceWriter,
        estimatedSize: Long
    ): Flow<FlashProgress> = flow {
        val job = currentCoroutineContext()[Job]
        // Bind blocking USB transfers to this job: writeBlocks/readBlocks/
        // synchronizeCache check it between transfers, so cancellation stops
        // the next transfer instead of only being seen between image buffers.
        // Left bound after flash() returns so the configure phase on the same
        // writer/job is covered too.
        writer.cancellationCheck = { job?.isActive == false }
        emit(
            FlashProgress(
                FlashPhase.PREPARING,
                totalBytes = estimatedSize,
                message = "Opening image · LUN ${writer.selectedLun} · " +
                    "card ${formatBytes(writer.capacityBytes)}"
            )
        )
        // Capacity pre-check, before the image is even opened and long before
        // the first write erases anything. estimatedSize is the uncompressed
        // size when known (exact for raw/xz; 0 = unknown, e.g. some gzip).
        if (writer.capacityBytes <= 0) {
            throw IllegalStateException(
                "Card capacity is unknown; refusing to write blind (LUN ${writer.selectedLun})."
            )
        }
        if (estimatedSize > 0) {
            val block0 = writer.blockSize.toLong()
            val required = ((estimatedSize + block0 - 1) / block0) * block0
            if (required > writer.capacityBytes) {
                throw IllegalStateException(
                    "Image (${formatBytes(estimatedSize)}) is larger than the SD card " +
                        "(${formatBytes(writer.capacityBytes)}, LUN ${writer.selectedLun}). " +
                        "Nothing was written."
                )
            }
        }
        currentCoroutineContext().ensureActive()
        val block = writer.blockSize
        val blocksPerBuf = if (UsbOem.quirkyUsbStack) 64 else 256
        val buf = ByteArray(block * blocksPerBuf)
        var written = 0L
        val start = System.nanoTime()
        var lastEmitNs = 0L
        var lastBytes = 0L
        var lastSpeed = 0.0
        var lba = 0L
        var verified = 0L
        // Full readback verification: SHA-256 per ~8 MiB segment of exactly
        // the bytes written (including final block padding), compared against
        // the card after sync. Segmenting localizes any mismatch.
        val segmentTargetBytes = 8L * 1024 * 1024
        val writeDigest = MessageDigest.getInstance("SHA-256")
        val segmentHashes = mutableListOf<Pair<Long, ByteArray>>()
        var segmentBytes = 0L

        fun totalNow(): Long =
            if (estimatedSize > 0) maxOf(estimatedSize, written) else 0L

        suspend fun emitWriting(force: Boolean) {
            val now = System.nanoTime()
            if (!force && lastEmitNs != 0L && now - lastEmitNs < 1_000_000_000L) return
            val dt = if (lastEmitNs == 0L) (now - start) / 1e9 else (now - lastEmitNs) / 1e9
            if (dt > 0) lastSpeed = (written - lastBytes) / dt
            lastEmitNs = now
            lastBytes = written
            val total = totalNow()
            emit(
                FlashProgress(
                    phase = FlashPhase.WRITING,
                    bytesWritten = written,
                    totalBytes = total,
                    bytesPerSecond = lastSpeed,
                    message = if (total > 0) {
                        "Writing ${formatBytes(written)} / ${formatBytes(total)} @ LBA $lba"
                    } else {
                        "Writing ${formatBytes(written)} (decompressing) @ LBA $lba"
                    }
                )
            )
        }

        suspend fun emitVerifying(force: Boolean) {
            val now = System.nanoTime()
            if (!force && lastEmitNs != 0L && now - lastEmitNs < 1_000_000_000L) return
            val dt = if (lastEmitNs == 0L) 0.0 else (now - lastEmitNs) / 1e9
            if (dt > 0) lastSpeed = (verified - lastBytes) / dt
            lastEmitNs = now
            lastBytes = verified
            emit(
                FlashProgress(
                    phase = FlashPhase.VERIFYING,
                    bytesWritten = verified,
                    totalBytes = written,
                    bytesPerSecond = lastSpeed,
                    message = "Verifying ${formatBytes(verified)} / ${formatBytes(written)} " +
                        "read back from LUN ${writer.selectedLun}"
                )
            )
        }

        decompressor.openStream(image).use { stream ->
            emitWriting(force = true)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = readFully(stream, buf, job)
                if (n <= 0) break
                val aligned = if (n % block == 0) n else {
                    val padded = ((n / block) + 1) * block
                    if (padded > buf.size) throw IllegalStateException("Pad overflow")
                    java.util.Arrays.fill(buf, n, padded, 0.toByte())
                    padded
                }
                // Streaming bound for unknown/underestimated sizes (pre-check
                // above covers the known-size case before any write). This
                // throws before the over-capacity buffer is written, but the
                // card is already partially overwritten at this point.
                if (written + aligned > writer.capacityBytes) {
                    throw IllegalStateException(
                        "Image is larger than the SD card " +
                            "(${formatBytes(writer.capacityBytes)}, LUN ${writer.selectedLun}); " +
                            "stopped at ${formatBytes(written)}. The card is partially " +
                            "written and must be reflashed."
                    )
                }
                currentCoroutineContext().ensureActive()
                writer.writeBlocks(lba, buf, aligned)
                writeDigest.update(buf, 0, aligned)
                segmentBytes += aligned
                if (segmentBytes >= segmentTargetBytes) {
                    segmentHashes += segmentBytes to writeDigest.digest()
                    segmentBytes = 0L
                }
                written += aligned
                lba += aligned / block
                emitWriting(force = false)
            }
        }
        if (written <= 0L) {
            // An empty/truncated image must never flow into sync/configure
            // and be reported as a successful flash.
            throw IllegalStateException(
                "Image stream produced no data; nothing was written to LUN ${writer.selectedLun}."
            )
        }
        if (segmentBytes > 0) {
            segmentHashes += segmentBytes to writeDigest.digest()
            segmentBytes = 0L
        }
        emitWriting(force = true)
        currentCoroutineContext().ensureActive()
        emit(
            FlashProgress(
                FlashPhase.SYNCING,
                bytesWritten = written,
                totalBytes = totalNow().coerceAtLeast(written),
                bytesPerSecond = lastSpeed,
                message = "Flushing to card…"
            )
        )
        // Genuine sync failure propagates (only a genuinely unsupported
        // SYNCHRONIZE CACHE is ignored, inside the writer): no CONFIGURING /
        // SUCCESS is emitted while data may still be in volatile cache.
        writer.synchronizeCache()
        currentCoroutineContext().ensureActive()

        // Full readback verification of every written byte, segment by
        // segment, before any config is applied or success reported.
        lastEmitNs = 0L
        lastBytes = 0L
        lastSpeed = 0.0
        emitVerifying(force = true)
        var verifyLba = 0L
        var segmentStart = 0L
        for ((segmentLength, expectedHash) in segmentHashes) {
            val readDigest = MessageDigest.getInstance("SHA-256")
            var remaining = segmentLength
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                val chunk = minOf(buf.size.toLong(), remaining).toInt()
                val data = writer.readBlocks(verifyLba, chunk)
                readDigest.update(data)
                verifyLba += chunk / block
                verified += chunk
                remaining -= chunk
                emitVerifying(force = false)
            }
            if (!MessageDigest.isEqual(expectedHash, readDigest.digest())) {
                throw IllegalStateException(
                    "Verification failed: card contents differ from the image at " +
                        "${formatBytes(segmentStart)}–${formatBytes(segmentStart + segmentLength)} " +
                        "(LUN ${writer.selectedLun}). Do not use this card; reflash it " +
                        "or try another card/reader."
                )
            }
            segmentStart += segmentLength
        }
        currentCoroutineContext().ensureActive()
        emitVerifying(force = true)
        val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
        val avg = if (elapsed > 0) written / elapsed else 0.0
        emit(
            FlashProgress(
                phase = FlashPhase.CONFIGURING,
                bytesWritten = written,
                totalBytes = written,
                bytesPerSecond = avg,
                message = "Image written and verified — applying headless config"
            )
        )
    }

    private fun readFully(stream: InputStream, buf: ByteArray, job: Job?): Int {
        var off = 0
        while (off < buf.size) {
            // A single stream.read (decompression) cannot be interrupted, but
            // cancellation is honored between reads instead of filling the
            // whole buffer first.
            if (job?.isActive == false) {
                throw kotlinx.coroutines.CancellationException("Cancelled")
            }
            val n = stream.read(buf, off, buf.size - off)
            if (n < 0) return off
            off += n
        }
        return off
    }
}
