package ch.leftclick.piflash.domain.pios

import ch.leftclick.piflash.domain.usb.BlockDeviceWriter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Only the failure contract is pinned here: with no FAT boot partition the
 * writer must fail loudly and write nothing. The on-disk directory/cluster
 * layout is deliberately not asserted — it is best-effort today and a
 * proper FAT allocation fix should not have to fight these tests.
 */
class FatBootWriterTest {

    @Test
    fun noFatBootPartitionFailsWithoutWriting() {
        val writer = mockk<BlockDeviceWriter>(relaxed = true)
        val detector = mockk<PiOsDetector>()
        every { detector.findFatBoot(writer) } returns null

        val e = assertThrows(IllegalStateException::class.java) {
            FatBootWriter(writer, detector).writeFiles(mapOf("ssh" to ByteArray(0)))
        }
        assertTrue(e.message!!.contains("No FAT boot partition"))
        verify(exactly = 0) { writer.writeBlocks(any(), any(), any()) }
    }
}
