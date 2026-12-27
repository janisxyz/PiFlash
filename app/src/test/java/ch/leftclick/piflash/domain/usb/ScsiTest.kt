package ch.leftclick.piflash.domain.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure SCSI Bulk-Only Transport byte-layout tests (audit issue 17).
 * No Android framework, no USB: [Scsi] is a plain object over ByteArrays.
 */
class ScsiTest {

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { values[it].toByte() }

    // ---- CBW construction -------------------------------------------------

    @Test
    fun cbwLayoutIsLittleEndianWithOutFlag() {
        val cdb = Scsi.write10(lba = 0x01020304L, blocks = 0x0102)
        val cbw = Scsi.buildCbw(
            tag = 0x11223344,
            dataLength = 512,
            directionOut = true,
            lun = 2,
            cdb = cdb
        )
        assertEquals(Scsi.CBW_SIZE, cbw.size)
        // dCBWSignature "USBC" little-endian, then tag, then transfer length.
        assertArrayEquals(bytes(0x55, 0x53, 0x42, 0x43), cbw.copyOfRange(0, 4))
        assertArrayEquals(bytes(0x44, 0x33, 0x22, 0x11), cbw.copyOfRange(4, 8))
        assertArrayEquals(bytes(0x00, 0x02, 0x00, 0x00), cbw.copyOfRange(8, 12))
        assertEquals(0x00, cbw[12].toInt() and 0xFF) // bmCBWFlags: OUT
        assertEquals(2, cbw[13].toInt() and 0xFF) // bCBWLUN
        assertEquals(10, cbw[14].toInt() and 0xFF) // bCBWCBLength inferred for WRITE(10)
        assertArrayEquals(cdb, cbw.copyOfRange(15, 25))
        // CDB field is zero-padded to 16 bytes.
        assertArrayEquals(ByteArray(6), cbw.copyOfRange(25, 31))
    }

    @Test
    fun cbwInDirectionSetsFlagBit7() {
        val cbw = Scsi.buildCbw(1, 36, directionOut = false, lun = 0, cdb = Scsi.inquiry())
        assertEquals(0x80, cbw[12].toInt() and 0xFF)
        assertEquals(6, cbw[14].toInt() and 0xFF)
    }

    @Test
    fun cbwMasksLunToFourBitsAndCdbLengthToFiveBits() {
        val cbw = Scsi.buildCbw(
            tag = 7,
            dataLength = 0,
            directionOut = true,
            lun = 0x1F,
            cdb = Scsi.testUnitReady(),
            cdbLength = 0x3F
        )
        assertEquals(0x0F, cbw[13].toInt() and 0xFF)
        assertEquals(0x1F, cbw[14].toInt() and 0xFF)
    }

    @Test
    fun cbwTruncatesCdbLongerThanSixteenBytes() {
        val longCdb = ByteArray(20) { (it + 1).toByte() }
        val cbw = Scsi.buildCbw(1, 0, directionOut = true, lun = 0, cdb = longCdb, cdbLength = 16)
        assertArrayEquals(longCdb.copyOfRange(0, 16), cbw.copyOfRange(15, 31))
    }

    @Test
    fun cbwWithEmptyCdbIsAllZeroPadding() {
        val cbw = Scsi.buildCbw(1, 0, directionOut = true, lun = 0, cdb = ByteArray(0))
        assertEquals(6, cbw[14].toInt() and 0xFF) // inferred default
        assertArrayEquals(ByteArray(16), cbw.copyOfRange(15, 31))
    }

    // ---- CDB length inference ----------------------------------------------

    @Test
    fun inferCdbLengthKnownOpcodes() {
        for (op in listOf(0x00, 0x03, 0x12, 0x1A, 0x1B)) {
            assertEquals("op $op", 6, Scsi.inferCdbLength(bytes(op)))
        }
        for (op in listOf(0x25, 0x28, 0x2A, 0x35)) {
            assertEquals("op $op", 10, Scsi.inferCdbLength(bytes(op)))
        }
        for (op in listOf(0x9E, 0x88, 0x8A, 0x91)) {
            assertEquals("op $op", 16, Scsi.inferCdbLength(bytes(op)))
        }
    }

    @Test
    fun inferCdbLengthFallsBackToOpcodeGroup() {
        assertEquals(6, Scsi.inferCdbLength(ByteArray(0)))
        assertEquals(6, Scsi.inferCdbLength(bytes(0x04))) // group 0
        assertEquals(10, Scsi.inferCdbLength(bytes(0x40))) // group 2
        assertEquals(10, Scsi.inferCdbLength(bytes(0x60))) // group 3 (unknown -> 10)
        assertEquals(16, Scsi.inferCdbLength(bytes(0x84))) // group 4
        assertEquals(10, Scsi.inferCdbLength(bytes(0xA0))) // group 5 (unknown -> 10)
    }

    // ---- CDB builders --------------------------------------------------------

    @Test
    fun fixedCdbs() {
        assertArrayEquals(bytes(0x12, 0, 0, 0, 36, 0), Scsi.inquiry())
        assertArrayEquals(bytes(0x00, 0, 0, 0, 0, 0), Scsi.testUnitReady())
        assertArrayEquals(bytes(0x03, 0, 0, 0, 18, 0), Scsi.requestSense())
        assertArrayEquals(bytes(0x1B, 0, 0, 0, 0x01, 0), Scsi.startStopUnit(start = true))
        assertArrayEquals(bytes(0x1B, 0, 0, 0, 0x00, 0), Scsi.startStopUnit(start = false))
        assertArrayEquals(bytes(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0), Scsi.readCapacity10())
        assertArrayEquals(bytes(0x1A, 0, 0x3F, 0, 64, 0), Scsi.modeSense6())
        assertArrayEquals(bytes(0x1A, 0, 0x3F, 0, 32, 0), Scsi.modeSense6(allocation = 32))
        val sync = Scsi.synchronizeCache10()
        assertEquals(10, sync.size)
        assertEquals(0x35, sync[0].toInt() and 0xFF)
        assertArrayEquals(ByteArray(9), sync.copyOfRange(1, 10))
    }

    @Test
    fun readCapacity16Cdb() {
        val cdb = Scsi.readCapacity16()
        assertEquals(16, cdb.size)
        assertEquals(0x9E, cdb[0].toInt() and 0xFF)
        assertEquals(0x10, cdb[1].toInt() and 0xFF) // service action READ CAPACITY(16)
        assertEquals(32, cdb[13].toInt() and 0xFF) // allocation length low byte
    }

    @Test
    fun readAndWrite10EncodeLbaAndBlocksBigEndian() {
        assertArrayEquals(
            bytes(0x28, 0, 0x01, 0x02, 0x03, 0x04, 0, 0x01, 0x02, 0),
            Scsi.read10(lba = 0x01020304L, blocks = 0x0102)
        )
        assertArrayEquals(
            bytes(0x2A, 0, 0x01, 0x02, 0x03, 0x04, 0, 0x01, 0x02, 0),
            Scsi.write10(lba = 0x01020304L, blocks = 0x0102)
        )
        assertArrayEquals(
            bytes(0x2A, 0, 0, 0, 0, 0, 0, 0, 1, 0),
            Scsi.write10(lba = 0L, blocks = 1)
        )
    }

    @Test
    fun readWrite10TruncateLbaAndBlocksToFieldWidth() {
        // READ/WRITE(10) has a 32-bit LBA and 16-bit transfer length; values
        // wider than the field wrap in the encoding (callers must chunk).
        val cdb = Scsi.write10(lba = 0x1_0000_0001L, blocks = 0x1_0001)
        assertArrayEquals(bytes(0, 0, 0, 1), cdb.copyOfRange(2, 6))
        assertArrayEquals(bytes(0, 1), cdb.copyOfRange(7, 9))
    }

    // ---- CSW parsing ---------------------------------------------------------

    private fun csw(tag: Int, residue: Int, status: Int): ByteArray {
        val raw = ByteArray(Scsi.CSW_SIZE)
        // "USBS" little-endian
        raw[0] = 0x55; raw[1] = 0x53; raw[2] = 0x42; raw[3] = 0x53
        for (i in 0 until 4) raw[4 + i] = ((tag ushr (8 * i)) and 0xFF).toByte()
        for (i in 0 until 4) raw[8 + i] = ((residue ushr (8 * i)) and 0xFF).toByte()
        raw[12] = status.toByte()
        return raw
    }

    @Test
    fun parseCswReadsLittleEndianFields() {
        val parsed = Scsi.parseCsw(csw(tag = 0x11223344, residue = 512, status = Scsi.STATUS_FAILED))
        assertEquals(Scsi.CSW_SIGNATURE, parsed.signature)
        assertEquals(0x11223344, parsed.tag)
        assertEquals(512, parsed.residue)
        assertEquals(Scsi.STATUS_FAILED, parsed.status)
    }

    @Test
    fun parseCswIgnoresTrailingBytesAndMasksStatus() {
        val raw = csw(tag = 3, residue = 0, status = 0x102) + bytes(0x7F, 0x7F)
        val parsed = Scsi.parseCsw(raw)
        assertEquals(3, parsed.tag)
        assertEquals(2, parsed.status)
    }

    @Test
    fun parseCswRejectsShortBuffer() {
        assertThrows(IllegalArgumentException::class.java) {
            Scsi.parseCsw(ByteArray(Scsi.CSW_SIZE - 1))
        }
    }

    @Test
    fun isCswChecksSignatureAtOffset() {
        val raw = bytes(0x00, 0x11) + csw(tag = 1, residue = 0, status = 0)
        assertTrue(Scsi.isCsw(raw, offset = 2))
        assertFalse(Scsi.isCsw(raw, offset = 0))
        assertFalse(Scsi.isCsw(bytes(0x55, 0x53, 0x42))) // too short for a signature
        assertFalse(Scsi.isCsw(ByteArray(0)))
        // A CBW signature is not a CSW signature.
        val cbw = Scsi.buildCbw(1, 0, directionOut = true, lun = 0, cdb = Scsi.testUnitReady())
        assertFalse(Scsi.isCsw(cbw))
    }

    // ---- Sense parsing / classification ---------------------------------------

    private fun senseRaw(code: Int, key: Int, asc: Int, ascq: Int): ByteArray {
        val raw = ByteArray(18)
        raw[0] = code.toByte()
        raw[2] = key.toByte()
        raw[12] = asc.toByte()
        raw[13] = ascq.toByte()
        return raw
    }

    @Test
    fun parseSenseMasksResponseCodeAndSenseKey() {
        val sense = Scsi.parseSense(senseRaw(code = 0xF0, key = 0xF2, asc = 0x3A, ascq = 0x01))
        assertEquals(0x70, sense.responseCode)
        assertEquals(Scsi.SENSE_NOT_READY, sense.senseKey)
        assertEquals(0x3A, sense.asc)
        assertEquals(0x01, sense.ascq)
        assertTrue(sense.notReady)
        assertTrue(sense.mediumNotPresent)
        assertFalse(sense.unitAttention)
        assertFalse(sense.retryable) // medium not present must not be retried blindly
    }

    @Test
    fun parseSenseToleratesShortBuffers() {
        val empty = Scsi.parseSense(ByteArray(0))
        assertEquals(0, empty.responseCode)
        assertEquals(0, empty.senseKey)
        assertEquals(0, empty.asc)
        assertEquals(0, empty.ascq)

        val partial = Scsi.parseSense(bytes(0x70, 0, 0x06))
        assertEquals(0x70, partial.responseCode)
        assertEquals(Scsi.SENSE_UNIT_ATTENTION, partial.senseKey)
        assertTrue(partial.unitAttention)
        assertTrue(partial.retryable)
        assertEquals(0, partial.asc)
    }

    @Test
    fun isRetryableMatrix() {
        assertTrue(Scsi.isRetryable(-1, 0, 0)) // no sense data at all
        assertTrue(Scsi.isRetryable(Scsi.SENSE_NO_SENSE, 0, 0))
        assertTrue(Scsi.isRetryable(Scsi.SENSE_RECOVERED, 0, 0))
        assertTrue(Scsi.isRetryable(Scsi.SENSE_NOT_READY, 0x04, 0x01)) // becoming ready
        assertFalse(Scsi.isRetryable(Scsi.SENSE_NOT_READY, 0x3A, 0x00)) // medium not present
        assertTrue(Scsi.isRetryable(Scsi.SENSE_UNIT_ATTENTION, 0x28, 0))
        assertTrue(Scsi.isRetryable(Scsi.SENSE_ABORTED, 0, 0))
        assertFalse(Scsi.isRetryable(Scsi.SENSE_MEDIUM_ERROR, 0, 0))
        assertFalse(Scsi.isRetryable(Scsi.SENSE_HARDWARE, 0, 0))
        assertFalse(Scsi.isRetryable(Scsi.SENSE_ILLEGAL_REQUEST, 0x20, 0))
        assertFalse(Scsi.isRetryable(Scsi.SENSE_DATA_PROTECT, 0x27, 0))
    }

    @Test
    fun senseMessagesArePlainLanguagePerKey() {
        assertTrue(Scsi.senseMessage(Scsi.SENSE_NOT_READY, 0x3A, 0).contains("No memory card"))
        assertTrue(Scsi.senseMessage(Scsi.SENSE_DATA_PROTECT, 0x27, 0).contains("write-protected"))
        assertTrue(Scsi.senseMessage(Scsi.SENSE_NOT_READY, 0x04, 0x01).contains("not ready"))
        assertTrue(Scsi.senseMessage(Scsi.SENSE_UNIT_ATTENTION, 0x28, 0).contains("media change"))
        assertTrue(Scsi.senseMessage(Scsi.SENSE_MEDIUM_ERROR, 0, 0).contains("media error"))
        assertTrue(Scsi.senseMessage(Scsi.SENSE_HARDWARE, 0, 0).contains("hardware error"))
        assertTrue(Scsi.senseMessage(-1, 0, 0).contains("no SCSI sense"))
        // Unknown keys still surface the raw sense triple, hex-formatted.
        val illegal = Scsi.senseMessage(Scsi.SENSE_ILLEGAL_REQUEST, 0x20, 0x00)
        assertTrue(illegal.contains("05/20/00"))
        val generic = Scsi.senseMessage(0x0D, 0xAB, 0xCD)
        assertTrue(generic.contains("0d/ab/cd"))
    }

    // ---- Capacity / mode sense parsing -----------------------------------------

    @Test
    fun parseCapacity10IsBigEndianAndUnsigned() {
        val buf = bytes(0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x00, 0x02, 0x00)
        val (lastLba, blockSize) = Scsi.parseCapacity10(buf)
        assertEquals(0xFFFFFFFFL, lastLba) // sentinel: use READ CAPACITY(16)
        assertEquals(512, blockSize)

        val small = bytes(0x00, 0x1D, 0xC0, 0xAF, 0x00, 0x00, 0x10, 0x00)
        val (last2, block2) = Scsi.parseCapacity10(small)
        assertEquals(0x001DC0AFL, last2)
        assertEquals(4096, block2)
    }

    @Test
    fun parseCapacity16Reads64BitLastLba() {
        val buf = ByteArray(32)
        // lastLba = 0x00000001_00000000, block size 4096 at offset 8
        buf[3] = 0x01
        buf[10] = 0x10
        val (lastLba, blockSize) = Scsi.parseCapacity16(buf)
        assertEquals(0x1_0000_0000L, lastLba)
        assertEquals(4096, blockSize)
    }

    @Test
    fun isWriteProtectedReadsModeSense6DeviceSpecificByte() {
        assertTrue(Scsi.isWriteProtected(bytes(0, 0, 0x80, 0)))
        assertTrue(Scsi.isWriteProtected(bytes(63, 0, 0xFF, 0)))
        assertFalse(Scsi.isWriteProtected(bytes(63, 0, 0x7F, 0)))
        assertFalse(Scsi.isWriteProtected(bytes(0, 0))) // too short
        assertFalse(Scsi.isWriteProtected(ByteArray(0)))
    }

    @Test
    fun scsiExceptionDefaults() {
        val e = ScsiException("boom")
        assertEquals("boom", e.message)
        assertEquals(-1, e.senseKey)
        assertEquals(-1, e.asc)
        assertEquals(-1, e.ascq)
        assertFalse(e.retryable)
    }
}
