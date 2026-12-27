package ch.leftclick.piflash.domain.pios

import ch.leftclick.piflash.domain.usb.BlockDeviceWriter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MBR partition-table parsing (audit issue 17). The writer is mocked, so
 * no USB/Android code runs; only the 512-byte sector layout is exercised.
 * Assumes the stable writer surface: blockSize + readBlocks(lba, length).
 */
class PiOsDetectorTest {

    private data class Entry(val type: Int, val startLba: Long, val sectorCount: Long)

    private fun mbr(
        entries: List<Entry>,
        signature: Boolean = true
    ): ByteArray {
        val sector = ByteArray(512)
        entries.forEachIndexed { i, entry ->
            val off = 446 + i * 16
            sector[off + 4] = entry.type.toByte()
            putLe32(sector, off + 8, entry.startLba)
            putLe32(sector, off + 12, entry.sectorCount)
        }
        if (signature) {
            sector[510] = 0x55
            sector[511] = 0xAA.toByte()
        }
        return sector
    }

    private fun putLe32(buf: ByteArray, off: Int, value: Long) {
        for (i in 0 until 4) buf[off + i] = ((value ushr (8 * i)) and 0xFF).toByte()
    }

    private fun detectorFor(sector: ByteArray): Pair<PiOsDetector, BlockDeviceWriter> {
        val writer = mockk<BlockDeviceWriter>()
        every { writer.blockSize } returns 512
        every { writer.readBlocks(0L, 512) } returns sector
        return PiOsDetector() to writer
    }

    @Test
    fun findsFatPartition() {
        val (detector, writer) = detectorFor(
            mbr(listOf(Entry(type = 0x0C, startLba = 8192, sectorCount = 524288)))
        )
        val boot = detector.findFatBoot(writer)
        assertEquals(BootPartition(8192L, 524288L, BootPartition.Style.LEGACY_BOOT), boot)
        verify(exactly = 1) { writer.readBlocks(0L, 512) }
    }

    @Test
    fun recognisesAllFatPartitionTypes() {
        for (type in listOf(0x0B, 0x0C, 0x0E, 0x06, 0x04)) {
            val (detector, writer) = detectorFor(
                mbr(listOf(Entry(type = type, startLba = 2048, sectorCount = 1000)))
            )
            assertEquals("type $type", 2048L, detector.findFatBoot(writer)?.startLba)
        }
    }

    @Test
    fun skipsNonFatPartitions() {
        val (detector, writer) = detectorFor(
            mbr(
                listOf(
                    Entry(type = 0x83, startLba = 1000, sectorCount = 5000), // Linux
                    Entry(type = 0x0C, startLba = 8192, sectorCount = 524288)
                )
            )
        )
        assertEquals(8192L, detector.findFatBoot(writer)?.startLba)
    }

    @Test
    fun firstFatPartitionWins() {
        val (detector, writer) = detectorFor(
            mbr(
                listOf(
                    Entry(type = 0x0B, startLba = 2048, sectorCount = 1000),
                    Entry(type = 0x0C, startLba = 8192, sectorCount = 2000)
                )
            )
        )
        val boot = detector.findFatBoot(writer)
        assertEquals(2048L, boot?.startLba)
        assertEquals(1000L, boot?.sectorCount)
    }

    @Test
    fun noFatPartitionReturnsNull() {
        val (detector, writer) = detectorFor(
            mbr(
                listOf(
                    Entry(type = 0x83, startLba = 1000, sectorCount = 5000),
                    Entry(type = 0x82, startLba = 6000, sectorCount = 1000)
                )
            )
        )
        assertNull(detector.findFatBoot(writer))
    }

    @Test
    fun emptyPartitionTableReturnsNull() {
        val (detector, writer) = detectorFor(mbr(emptyList()))
        assertNull(detector.findFatBoot(writer))
    }

    @Test
    fun missingMbrSignatureReturnsNull() {
        val (detector, writer) = detectorFor(
            mbr(
                listOf(Entry(type = 0x0C, startLba = 8192, sectorCount = 524288)),
                signature = false
            )
        )
        assertNull(detector.findFatBoot(writer))
    }

    @Test
    fun startAndCountAreUnsigned32Bit() {
        val (detector, writer) = detectorFor(
            mbr(listOf(Entry(type = 0x0C, startLba = 0xFFFFFFFFL, sectorCount = 0x80000000L)))
        )
        val boot = detector.findFatBoot(writer)
        assertEquals(0xFFFFFFFFL, boot?.startLba)
        assertEquals(0x80000000L, boot?.sectorCount)
    }
}
