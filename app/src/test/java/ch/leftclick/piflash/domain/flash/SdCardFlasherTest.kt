package ch.leftclick.piflash.domain.flash

import ch.leftclick.piflash.domain.image.ImageDecompressor
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.FlashProgress
import ch.leftclick.piflash.domain.model.ImageCompression
import ch.leftclick.piflash.domain.model.SelectedImage
import ch.leftclick.piflash.domain.usb.BlockDeviceWriter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Write-loop / progress math (audit issue 17) with the decompressor and
 * block writer mocked: no Android framework, no USB, no real image file.
 *
 * Assumed stable surface: SdCardFlasher(decompressor).flash(image, writer,
 * estimatedSize): Flow<FlashProgress>, writer.blockSize / capacityBytes /
 * writeBlocks(lba, data, length) / synchronizeCache().
 *
 * Deliberately not pinned: internal buffer size (assertions are over the
 * concatenated writes and cumulative LBAs) and exact WRITING emission
 * counts (emissions are throttled to 1 Hz against the wall clock, so
 * counts would be timing-dependent). Phase order, byte totals, padding,
 * capacity guard and LBA sequencing are deterministic.
 */
class SdCardFlasherTest {

    private class Write(val lba: Long, val length: Int, val bytes: ByteArray)

    private class Harness(
        stream: InputStream,
        capacityBytes: Long = Long.MAX_VALUE,
        blockSize: Int = 512
    ) {
        val writes = mutableListOf<Write>()
        val writer: BlockDeviceWriter = mockk()
        val decompressor: ImageDecompressor = mockk()
        val image: SelectedImage = mockk()
        val flasher = SdCardFlasher(decompressor)

        init {
            every { writer.blockSize } returns blockSize
            every { writer.capacityBytes } returns capacityBytes
            every { writer.writeBlocks(any(), any(), any()) } answers {
                val data = secondArg<ByteArray>()
                val length = thirdArg<Int>()
                // The flasher reuses its buffer: snapshot what was written.
                writes += Write(firstArg(), length, data.copyOf(length))
            }
            every { writer.synchronizeCache() } returns Unit
            every { decompressor.openStream(any()) } returns stream
            every { image.displayName } returns "test.img"
            every { image.sizeBytes } returns 0L
            every { image.uncompressedBytes } returns -1L
            every { image.compression } returns ImageCompression.NONE
        }

        suspend fun run(estimatedSize: Long): List<FlashProgress> =
            flasher.flash(image, writer, estimatedSize).toList()

        /** All written bytes concatenated, in write order. */
        fun writtenBytes(): ByteArray {
            val out = ByteArray(writes.sumOf { it.length })
            var at = 0
            for (write in writes) {
                write.bytes.copyInto(out, at)
                at += write.length
            }
            return out
        }

        fun assertSequentialBlockAlignedWrites(blockSize: Int = 512) {
            var expectedLba = 0L
            for (write in writes) {
                assertEquals(expectedLba, write.lba)
                assertEquals(0, write.length % blockSize)
                expectedLba += write.length / blockSize
            }
        }
    }

    private fun data(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun exactBlockMultipleWritesPayloadAndSyncs() = runTest {
        val payload = data(1024)
        val h = Harness(ByteArrayInputStream(payload))
        val progress = h.run(estimatedSize = 1024)

        h.assertSequentialBlockAlignedWrites()
        assertArrayEquals(payload, h.writtenBytes())
        verify(exactly = 1) { h.writer.synchronizeCache() }

        assertEquals(FlashPhase.PREPARING, progress.first().phase)
        assertEquals(1024L, progress.first().totalBytes)
        assertEquals(FlashPhase.CONFIGURING, progress.last().phase)
        assertEquals(1024L, progress.last().bytesWritten)
        assertEquals(1024L, progress.last().totalBytes)
        // SYNCING is reported immediately before the hand-off to CONFIGURING.
        val phases = progress.map { it.phase }
        assertEquals(FlashPhase.SYNCING, phases[phases.lastIndex - 1])
        // Reported progress never goes backwards.
        val written = progress.map { it.bytesWritten }
        assertEquals(written.sorted(), written)
    }

    @Test
    fun finalPartialBlockIsZeroPaddedToBlockSize() = runTest {
        val payload = data(1500)
        val h = Harness(ByteArrayInputStream(payload))
        val progress = h.run(estimatedSize = 1500)

        h.assertSequentialBlockAlignedWrites()
        val written = h.writtenBytes()
        assertEquals(1536, written.size) // 3 x 512
        assertArrayEquals(payload, written.copyOf(1500))
        assertArrayEquals(ByteArray(36), written.copyOfRange(1500, 1536))
        // Progress counts padded bytes actually written to the card, and
        // the total grows to cover the padding rather than exceeding 100%.
        assertEquals(1536L, progress.last().bytesWritten)
        assertEquals(1536L, progress.last().totalBytes)
        assertEquals(1f, progress.last().fraction, 0f)
    }

    @Test
    fun largeImageWritesSequentialLbas() = runTest {
        val payload = data(200_000)
        val h = Harness(ByteArrayInputStream(payload))
        val progress = h.run(estimatedSize = 200_000)

        h.assertSequentialBlockAlignedWrites()
        val written = h.writtenBytes()
        assertEquals(200192, written.size) // padded up to a 512 multiple
        assertArrayEquals(payload, written.copyOf(payload.size))
        assertArrayEquals(ByteArray(192), written.copyOfRange(payload.size, written.size))
        assertEquals(200192L, progress.last().bytesWritten)
        verify(exactly = 1) { h.writer.synchronizeCache() }
    }

    @Test
    fun shortReadsAreCoalescedBeforeWriting() = runTest {
        val payload = data(5000)
        val delegate = ByteArrayInputStream(payload)
        val trickle = object : InputStream() {
            override fun read(): Int = delegate.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                delegate.read(b, off, minOf(len, 100))
        }
        val h = Harness(trickle)
        h.run(estimatedSize = 5000)

        h.assertSequentialBlockAlignedWrites()
        val written = h.writtenBytes()
        assertEquals(5120, written.size)
        assertArrayEquals(payload, written.copyOf(5000))
    }

    @Test
    fun emptyImageWritesNothingButStillSyncs() = runTest {
        val h = Harness(ByteArrayInputStream(ByteArray(0)))
        val progress = h.run(estimatedSize = 0)

        assertTrue(h.writes.isEmpty())
        verify(exactly = 1) { h.writer.synchronizeCache() }
        assertEquals(FlashPhase.CONFIGURING, progress.last().phase)
        assertEquals(0L, progress.last().bytesWritten)
    }

    @Test
    fun unknownEstimateReportsZeroTotalUntilWrittenKnown() = runTest {
        val h = Harness(ByteArrayInputStream(data(1024)))
        val progress = h.run(estimatedSize = 0)

        val writing = progress.filter { it.phase == FlashPhase.WRITING }
        assertTrue(writing.isNotEmpty())
        assertTrue(writing.all { it.totalBytes == 0L })
        assertTrue(writing.all { it.fraction == 0f })
        assertEquals(1024L, progress.last().totalBytes)
        assertEquals(1f, progress.last().fraction, 0f)
    }

    @Test
    fun estimateLargerThanImageIsKeptWhileWriting() = runTest {
        val h = Harness(ByteArrayInputStream(data(1024)))
        val progress = h.run(estimatedSize = 4096)

        val writing = progress.filter { it.phase == FlashPhase.WRITING }
        assertTrue(writing.all { it.totalBytes == 4096L })
        // Final total settles on the bytes actually written.
        assertEquals(1024L, progress.last().totalBytes)
    }

    @Test
    fun imageExactlyFillingCardSucceeds() = runTest {
        val h = Harness(ByteArrayInputStream(data(1500)), capacityBytes = 1536)
        val progress = h.run(estimatedSize = 1500)
        assertEquals(1536L, progress.last().bytesWritten)
        verify(exactly = 1) { h.writer.synchronizeCache() }
    }

    @Test
    fun imageLargerThanCardFailsAndDoesNotSync() = runTest {
        val h = Harness(ByteArrayInputStream(data(1500)), capacityBytes = 1024)
        try {
            h.run(estimatedSize = 1500)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("larger than the SD card"))
        }
        // Whatever was written before the guard tripped fits the card.
        assertTrue(h.writes.sumOf { it.length } <= 1024)
        verify(exactly = 0) { h.writer.synchronizeCache() }
    }

    @Test
    fun cancellationFromStreamPropagatesAndDoesNotSync() = runTest {
        val cancelling = object : InputStream() {
            override fun read(): Int = throw CancellationException("cancelled")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                throw CancellationException("cancelled")
        }
        val h = Harness(cancelling)
        try {
            h.run(estimatedSize = 1024)
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
        assertTrue(h.writes.isEmpty())
        verify(exactly = 0) { h.writer.synchronizeCache() }
    }
}
