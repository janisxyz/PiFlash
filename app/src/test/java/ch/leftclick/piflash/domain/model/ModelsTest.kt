package ch.leftclick.piflash.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Progress math and formatting (audit issue 17). These types carry no
 * Android references of their own, so they run on the plain JVM even
 * though Models.kt also declares Android-typed data classes.
 */
class ModelsTest {

    // ---- FlashProgress.fraction -------------------------------------------

    @Test
    fun fractionIsZeroWhenTotalUnknown() {
        assertEquals(0f, FlashProgress(FlashPhase.WRITING, bytesWritten = 500, totalBytes = -1).fraction, 0f)
        assertEquals(0f, FlashProgress(FlashPhase.WRITING, bytesWritten = 500, totalBytes = 0).fraction, 0f)
        assertEquals(0f, FlashProgress(FlashPhase.IDLE).fraction, 0f)
    }

    @Test
    fun fractionIsWrittenOverTotal() {
        assertEquals(0f, FlashProgress(FlashPhase.WRITING, 0, 100).fraction, 0f)
        assertEquals(0.5f, FlashProgress(FlashPhase.WRITING, 50, 100).fraction, 0f)
        assertEquals(1f, FlashProgress(FlashPhase.WRITING, 100, 100).fraction, 0f)
        assertEquals(0.25f, FlashProgress(FlashPhase.WRITING, 1, 4).fraction, 0f)
    }

    @Test
    fun fractionIsClampedToUnitRange() {
        // Estimate smaller than reality (e.g. gzip ISIZE wrap) must not
        // push a progress bar past 100%.
        assertEquals(1f, FlashProgress(FlashPhase.WRITING, 150, 100).fraction, 0f)
        assertEquals(0f, FlashProgress(FlashPhase.WRITING, -50, 100).fraction, 0f)
    }

    // ---- formatBytes --------------------------------------------------------

    @Test
    fun formatBytesUnknownAndBytes() {
        assertEquals("—", formatBytes(-1))
        assertEquals("—", formatBytes(Long.MIN_VALUE))
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1023 B", formatBytes(1023))
    }

    @Test
    fun formatBytesScalesBy1024WithOneDecimal() {
        assertEquals("1.0 KB", formatBytes(1024))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("1.0 MB", formatBytes(1024L * 1024))
        assertEquals("1.0 GB", formatBytes(1024L * 1024 * 1024))
        assertEquals("64.0 GB", formatBytes(64L * 1024 * 1024 * 1024))
        assertEquals("1.0 TB", formatBytes(1024L * 1024 * 1024 * 1024))
    }

    @Test
    fun formatBytesCapsAtTerabytes() {
        val petabyte = 1024L * 1024 * 1024 * 1024 * 1024
        assertEquals("1024.0 TB", formatBytes(petabyte))
    }

    // ---- formatSpeed --------------------------------------------------------

    @Test
    fun formatSpeed() {
        assertEquals("—", formatSpeed(0.0))
        assertEquals("—", formatSpeed(-10.0))
        assertEquals("512 B/s", formatSpeed(512.0))
        assertEquals("1.5 KB/s", formatSpeed(1536.0))
        assertEquals("20.0 MB/s", formatSpeed(20.0 * 1024 * 1024))
        // Fractional byte rates truncate rather than round up.
        assertEquals("1023 B/s", formatSpeed(1023.9))
    }

    // ---- formatEta ------------------------------------------------------------

    @Test
    fun formatEtaUnknownInputs() {
        assertEquals("—", formatEta(remainingBytes = 0, bytesPerSecond = 100.0))
        assertEquals("—", formatEta(remainingBytes = -5, bytesPerSecond = 100.0))
        assertEquals("—", formatEta(remainingBytes = 100, bytesPerSecond = 0.0))
        assertEquals("—", formatEta(remainingBytes = 100, bytesPerSecond = -1.0))
    }

    @Test
    fun formatEtaMinutesAndSeconds() {
        assertEquals("0m 01s", formatEta(1, 1.0))
        assertEquals("0m 59s", formatEta(59, 1.0))
        assertEquals("1m 00s", formatEta(60, 1.0))
        assertEquals("2m 05s", formatEta(125, 1.0))
        // Sub-second remainder truncates: 119 bytes at 2 B/s is 59.5s -> 59s.
        assertEquals("0m 59s", formatEta(119, 2.0))
    }

    @Test
    fun formatEtaHoursDropSeconds() {
        assertEquals("1h 00m", formatEta(3600, 1.0))
        assertEquals("1h 01m", formatEta(3661, 1.0))
        assertEquals("25h 00m", formatEta(25L * 3600, 1.0))
    }

    // ---- Configuration defaults / templates -----------------------------------

    @Test
    fun piConfigurationDefaultsCarryNoSecrets() {
        val config = PiConfiguration()
        assertEquals("", config.password)
        assertEquals("", config.wifiPassword)
        assertEquals("", config.sshPublicKey)
        assertEquals(SshAuthMode.PASSWORD, config.sshAuthMode)
        assertEquals(WifiSecurity.WPA2, config.wifiSecurity)
        assertTrue(config.hostname.isNotBlank())
        assertTrue(config.username.isNotBlank())
    }

    @Test
    fun configTemplatesAreBuiltInUniqueAndSecretFree() {
        val templates = ConfigTemplates.all
        assertTrue(templates.isNotEmpty())
        assertEquals(templates.size, templates.map { it.id }.toSet().size)
        for (template in templates) {
            assertTrue(template.builtIn)
            assertTrue(template.name.isNotBlank())
            // A shipped template must never embed a credential.
            assertEquals("", template.config.password)
            assertEquals("", template.config.wifiPassword)
            assertEquals("", template.config.sshPublicKey)
        }
        // The catalogue keeps offering the distinct setups the UI promises:
        // one that installs extras over the network, one with Wi-Fi off.
        assertTrue(templates.any { it.config.installCoolify && it.config.aptUpdateUpgrade })
        assertTrue(templates.any { !it.config.enableWifi })
    }
}
