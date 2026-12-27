package ch.leftclick.piflash.domain.pios

import ch.leftclick.piflash.domain.model.PiConfiguration
import ch.leftclick.piflash.domain.model.SshAuthMode
import ch.leftclick.piflash.domain.model.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Config generation (audit issue 17): [PiOsConfigurator.buildBootFiles] is
 * pure apart from SecureRandom salt/password generation, so assertions pin
 * file set, structure and escaping, never an exact hash. The exact
 * SHA-512-crypt vector is covered by Sha512CryptTest.
 */
class PiOsConfiguratorTest {

    private val configurator = PiOsConfigurator()

    private fun base() = PiConfiguration(
        hostname = "pihost",
        username = "alice",
        password = "correct horse battery staple",
        enableSsh = true,
        enableWifi = true,
        wifiSsid = "HomeNet",
        wifiPassword = "wifi-secret",
        country = "CH",
        timezone = "Europe/Zurich"
    )

    private fun text(files: Map<String, ByteArray>, name: String): String =
        String(files.getValue(name), Charsets.UTF_8)

    // ---- Validation ---------------------------------------------------------

    @Test
    fun blankUsernameIsRejected() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            configurator.buildBootFiles(base().copy(username = "  "))
        }
        assertTrue(e.message!!.contains("Username"))
    }

    @Test
    fun blankPasswordAndBlankKeyIsRejected() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            configurator.buildBootFiles(base().copy(password = "", sshPublicKey = ""))
        }
        assertTrue(e.message!!.contains("password or an SSH public key"))
    }

    @Test
    fun keyOnlyConfigIsAccepted() {
        val files = configurator.buildBootFiles(
            base().copy(
                password = "",
                sshAuthMode = SshAuthMode.KEY,
                sshPublicKey = "ssh-ed25519 AAAAC3NzaC alice@example"
            )
        )
        // userconf still gets a (random-password) $6$ hash so the account exists.
        assertTrue(text(files, "userconf").startsWith("alice:\$6\$"))
    }

    // ---- userconf -------------------------------------------------------------

    @Test
    fun userconfIsSha512CryptLineDuplicatedAsTxt() {
        val files = configurator.buildBootFiles(base())
        val userconf = text(files, "userconf")
        assertEquals(userconf, text(files, "userconf.txt"))
        // username:<$6$ hash> with 16-char salt and 86-char digest;
        // plaintext never appears.
        assertTrue(userconf.endsWith("\n"))
        val parts = userconf.trimEnd('\n').split(':')
        assertEquals(listOf("alice"), parts.dropLast(1))
        val hashParts = parts.last().split('$')
        assertEquals(4, hashParts.size) // "", "6", salt, digest
        assertEquals("", hashParts[0])
        assertEquals("6", hashParts[1])
        assertEquals(16, hashParts[2].length)
        assertEquals(86, hashParts[3].length)
        val cryptAlphabet = "./0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        assertTrue(hashParts[2].all { it in cryptAlphabet })
        assertTrue(hashParts[3].all { it in cryptAlphabet })
        assertFalse(userconf.contains("correct horse"))
    }

    // ---- SSH marker files -------------------------------------------------------

    @Test
    fun sshEnabledWritesEmptyMarkerFiles() {
        val files = configurator.buildBootFiles(base())
        assertEquals(0, files.getValue("ssh").size)
        assertEquals(0, files.getValue("ssh.txt").size)
        assertTrue(text(files, "firstrun.sh").contains("systemctl enable ssh"))
    }

    @Test
    fun sshDisabledWritesNoMarkersAndNoSshSetup() {
        val files = configurator.buildBootFiles(
            base().copy(
                enableSsh = false,
                sshAuthMode = SshAuthMode.KEY,
                sshPublicKey = "ssh-ed25519 AAAA alice@example"
            )
        )
        assertFalse(files.containsKey("ssh"))
        assertFalse(files.containsKey("ssh.txt"))
        val firstrun = text(files, "firstrun.sh")
        assertFalse(firstrun.contains("systemctl enable ssh"))
        assertFalse(firstrun.contains("authorized_keys"))
    }

    // ---- Wi-Fi -------------------------------------------------------------------

    @Test
    fun wpa2Config() {
        val wpa = text(configurator.buildBootFiles(base()), "wpa_supplicant.conf")
        assertTrue(wpa.contains("ctrl_interface=DIR=/var/run/wpa_supplicant GROUP=netdev"))
        assertTrue(wpa.contains("country=CH"))
        assertTrue(wpa.contains("ssid=\"HomeNet\""))
        assertTrue(wpa.contains("key_mgmt=WPA-PSK"))
        assertTrue(wpa.contains("psk=\"wifi-secret\""))
        assertFalse(wpa.contains("scan_ssid"))
    }

    @Test
    fun wpa3ConfigUsesSaeAndPmf() {
        val wpa = text(
            configurator.buildBootFiles(base().copy(wifiSecurity = WifiSecurity.WPA3)),
            "wpa_supplicant.conf"
        )
        assertTrue(wpa.contains("key_mgmt=SAE"))
        assertTrue(wpa.contains("ieee80211w=2"))
        assertTrue(wpa.contains("psk=\"wifi-secret\""))
    }

    @Test
    fun openNetworkHasNoPskOrKeyManagement() {
        val wpa = text(
            configurator.buildBootFiles(
                base().copy(wifiSecurity = WifiSecurity.OPEN, wifiPassword = "ignored")
            ),
            "wpa_supplicant.conf"
        )
        assertTrue(wpa.contains("ssid=\"HomeNet\""))
        assertFalse(wpa.contains("psk="))
        assertFalse(wpa.contains("key_mgmt"))
        assertFalse(wpa.contains("ignored"))
    }

    @Test
    fun hiddenNetworkSetsScanSsid() {
        val wpa = text(
            configurator.buildBootFiles(base().copy(wifiHidden = true)),
            "wpa_supplicant.conf"
        )
        assertTrue(wpa.contains("scan_ssid=1"))
    }

    @Test
    fun wifiDisabledOrBlankSsidWritesNoWpaFile() {
        assertFalse(
            configurator.buildBootFiles(base().copy(enableWifi = false))
                .containsKey("wpa_supplicant.conf")
        )
        assertFalse(
            configurator.buildBootFiles(base().copy(wifiSsid = ""))
                .containsKey("wpa_supplicant.conf")
        )
    }

    @Test
    fun wifiQuotesAreEscaped() {
        val wpa = text(
            configurator.buildBootFiles(
                base().copy(wifiSsid = "a\"b", wifiPassword = "p\"w")
            ),
            "wpa_supplicant.conf"
        )
        assertTrue(wpa.contains("ssid=\"a\\\"b\""))
        assertTrue(wpa.contains("psk=\"p\\\"w\""))
    }

    // ---- firstrun.sh ---------------------------------------------------------------

    @Test
    fun firstrunSetsHostnameTimezoneAndSelfDeletes() {
        val firstrun = text(configurator.buildBootFiles(base()), "firstrun.sh")
        assertTrue(firstrun.startsWith("#!/bin/bash\n"))
        assertTrue(firstrun.contains("hostnamectl set-hostname 'pihost'"))
        assertTrue(firstrun.contains("echo 'pihost' > /etc/hostname"))
        assertTrue(firstrun.contains("timedatectl set-timezone 'Europe/Zurich'"))
        assertTrue(firstrun.contains("rm -f /boot/firstrun.sh /boot/firmware/firstrun.sh"))
        assertTrue(firstrun.trimEnd().endsWith("exit 0"))
    }

    @Test
    fun firstrunEscapesSingleQuotesInHostname() {
        val firstrun = text(
            configurator.buildBootFiles(base().copy(hostname = "o'clock")),
            "firstrun.sh"
        )
        // POSIX single-quote escaping: ' -> '\'' inside the quoted string.
        assertTrue(firstrun.contains("""hostnamectl set-hostname 'o'\''clock'"""))
    }

    @Test
    fun passwordModeIgnoresSuppliedKey() {
        val firstrun = text(
            configurator.buildBootFiles(
                base().copy(
                    sshAuthMode = SshAuthMode.PASSWORD,
                    sshPublicKey = "ssh-ed25519 AAAA alice@example"
                )
            ),
            "firstrun.sh"
        )
        assertFalse(firstrun.contains("authorized_keys"))
        assertFalse(firstrun.contains("PasswordAuthentication no"))
    }

    @Test
    fun keyModeInstallsKeyAndDisablesPasswordAuth() {
        val firstrun = text(
            configurator.buildBootFiles(
                base().copy(
                    sshAuthMode = SshAuthMode.KEY,
                    sshPublicKey = "  ssh-ed25519 AAAA alice@example  "
                )
            ),
            "firstrun.sh"
        )
        assertTrue(firstrun.contains("install -d -m 700 -o alice -g alice /home/alice/.ssh"))
        assertTrue(
            firstrun.contains(
                "echo 'ssh-ed25519 AAAA alice@example' >> /home/alice/.ssh/authorized_keys"
            )
        )
        assertTrue(firstrun.contains("chmod 600 /home/alice/.ssh/authorized_keys"))
        assertTrue(firstrun.contains("PasswordAuthentication no"))
    }

    @Test
    fun bothModeInstallsKeyButKeepsPasswordAuth() {
        val firstrun = text(
            configurator.buildBootFiles(
                base().copy(
                    sshAuthMode = SshAuthMode.BOTH,
                    sshPublicKey = "ssh-ed25519 AAAA alice@example"
                )
            ),
            "firstrun.sh"
        )
        assertTrue(firstrun.contains("authorized_keys"))
        assertFalse(firstrun.contains("PasswordAuthentication no"))
    }

    @Test
    fun noNetworkExtrasMeansNoPostbootUnit() {
        val firstrun = text(configurator.buildBootFiles(base()), "firstrun.sh")
        assertFalse(firstrun.contains("piflash-postboot"))
        assertFalse(firstrun.contains("apt-get"))
        assertFalse(firstrun.contains("coolify"))
    }

    @Test
    fun aptUpgradeAddsPostbootWithoutCoolify() {
        val firstrun = text(
            configurator.buildBootFiles(base().copy(aptUpdateUpgrade = true)),
            "firstrun.sh"
        )
        assertTrue(firstrun.contains("piflash-postboot.service"))
        assertTrue(firstrun.contains("apt-get update -y"))
        assertTrue(firstrun.contains("DEBIAN_FRONTEND=noninteractive"))
        assertFalse(firstrun.contains("coollabs"))
    }

    @Test
    fun coolifyAddsPostbootWithoutAptUpgrade() {
        val firstrun = text(
            configurator.buildBootFiles(base().copy(installCoolify = true)),
            "firstrun.sh"
        )
        assertTrue(firstrun.contains("piflash-postboot.service"))
        assertTrue(firstrun.contains("https://cdn.coollabs.io/coolify/install.sh"))
        assertFalse(firstrun.contains("apt-get update"))
    }

    @Test
    fun minimalConfigFileSet() {
        val files = configurator.buildBootFiles(
            base().copy(enableSsh = false, enableWifi = false)
        )
        assertEquals(setOf("userconf", "userconf.txt", "firstrun.sh"), files.keys)
    }
}
