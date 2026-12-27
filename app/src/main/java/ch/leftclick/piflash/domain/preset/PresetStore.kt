package ch.leftclick.piflash.domain.preset

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import android.util.Log
import ch.leftclick.piflash.domain.model.ConfigPreset
import ch.leftclick.piflash.domain.model.PiConfiguration
import ch.leftclick.piflash.domain.model.SshAuthMode
import ch.leftclick.piflash.domain.model.WifiSecurity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists user presets and the last-used configuration to `presets.json`.
 *
 * Secret handling (audit issue 6): the Pi password and Wi-Fi password are
 * never written in plaintext. Each is encrypted with AES-256-GCM under a key
 * generated inside the Android Keystore (alias [KEY_ALIAS], never leaves the
 * keystore, not user-auth bound so background saves keep working) and stored
 * as `passwordEnc` / `wifiPasswordEnc` = `v1.<base64 iv>.<base64 ciphertext>`,
 * with the field name bound as GCM additional authenticated data. This
 * protects the file at rest / if extracted; it does not protect against a
 * rooted, unlocked device. If encryption is unavailable the secret is omitted
 * from disk rather than falling back to plaintext (it stays in memory for
 * the session and must be re-entered after a restart). Legacy files that
 * still contain plaintext `password` / `wifiPassword` are migrated: [load]
 * reads them, then atomically rewrites the file encrypted, purging the
 * plaintext.
 *
 * Write safety: every write goes to a temp file in the same directory, is
 * fsynced, atomically renamed over `presets.json`, and the directory is
 * fsynced. Writes are serialized with a [Mutex] and carry a monotonic
 * sequence number assigned when the save is *requested*; a write whose
 * sequence is not newer than the last one written is dropped, so an older
 * snapshot can never overwrite a newer one. Prefer [enqueueSave] (called
 * synchronously at edit time, e.g. on the main thread): it only records the
 * latest snapshot and a single drain coroutine coalesces bursts
 * (debounced [debounceMs], capped at [MAX_COALESCE_MS]) onto IO. The legacy
 * synchronous [save] is kept for compatibility but must not be launched
 * concurrently with snapshots captured earlier — its sequence is assigned
 * when it runs, so a late-running older snapshot would look newer.
 *
 * Corruption: an unparseable file is quarantined to
 * `presets.json.corrupt-<sha256-prefix>` (see [lastQuarantinedFile] /
 * [lastLoadError]) instead of being silently treated as empty; individually
 * malformed preset entries are skipped, the rest still loads, and a
 * quarantine copy of the original is kept. Quarantine files may contain
 * legacy plaintext secrets — they live in app-private storage, but the UI
 * should surface/delete them rather than keep them forever.
 *
 * Call [load] before the first [enqueueSave]; a pending save is a full
 * snapshot and would overwrite whatever is on disk.
 */
class PresetStore(
    filesDir: File,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS
) {
    private val file = File(filesDir, FILE_NAME)

    /** Serializes all file IO (load, migration rewrite, saves). */
    private val writeMutex = Mutex()

    /** Guards sequence/pending/waiter state; never held across IO. */
    private val stateLock = Any()

    /** Drain scope: intentionally not tied to a ViewModel so a last edit
     *  still lands if the ViewModel is cleared while the process lives. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var nextSeq = 0L
    private var lastWrittenSeq = 0L
    private var pending: PendingSave? = null
    private var drainJob: Job? = null
    private var expediteUpToSeq = 0L
    private val flushWaiters = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()

    private val keyLock = Any()
    @Volatile private var cachedKey: SecretKey? = null

    /** Human-readable description of the last load problem, or null. */
    @Volatile var lastLoadError: String? = null
        private set

    /** Quarantine copy created by the last corrupt load, if any. */
    @Volatile var lastQuarantinedFile: File? = null
        private set

    /** Message of the last failed write, or null after a successful one. */
    @Volatile var lastWriteError: String? = null
        private set

    private data class PendingSave(
        val seq: Long,
        val presets: List<ConfigPreset>,
        val lastConfig: PiConfiguration?,
        /** First-enqueue time of the current burst, for the coalesce cap. */
        val enqueuedAtMs: Long
    )

    /**
     * Blocking load; call off the main thread (or use [loadAsync]).
     * Returns empty/null when no file exists yet. Corrupt content is
     * quarantined and reported via [lastLoadError], not silently swallowed.
     */
    fun load(): Pair<List<ConfigPreset>, PiConfiguration?> =
        runBlocking { writeMutex.withLock { loadLocked() } }

    suspend fun loadAsync(): Pair<List<ConfigPreset>, PiConfiguration?> =
        withContext(Dispatchers.IO) { load() }

    private fun loadLocked(): Pair<List<ConfigPreset>, PiConfiguration?> {
        lastLoadError = null
        if (!file.exists()) return emptyList<ConfigPreset>() to null
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            lastLoadError = "Could not read presets: ${e.message}"
            Log.w(TAG, lastLoadError!!, e)
            return emptyList<ConfigPreset>() to null
        }
        val root = try {
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            quarantine(bytes, moveOriginal = true)
            lastLoadError = "Presets file was corrupt and has been quarantined"
            Log.w(TAG, lastLoadError!!, e)
            return emptyList<ConfigPreset>() to null
        }

        var sawLegacyPlaintext = false
        var skipped = 0
        if (root.has("presets") && root.optJSONArray("presets") == null) skipped++
        val presetsArray = root.optJSONArray("presets") ?: JSONArray()
        val list = buildList {
            for (i in 0 until presetsArray.length()) {
                val parsed = runCatching { presetFrom(presetsArray.getJSONObject(i)) }
                    .onFailure { Log.w(TAG, "Skipping malformed preset entry $i", it) }
                    .getOrNull()
                if (parsed == null) {
                    skipped++
                } else {
                    sawLegacyPlaintext = sawLegacyPlaintext || parsed.second
                    add(parsed.first)
                }
            }
        }
        var last: PiConfiguration? = null
        if (root.has("lastConfig") && !root.isNull("lastConfig")) {
            val parsed = runCatching { configFrom(root.getJSONObject("lastConfig")) }
                .onFailure { Log.w(TAG, "Skipping malformed lastConfig", it) }
                .getOrNull()
            if (parsed == null) {
                skipped++
            } else {
                sawLegacyPlaintext = sawLegacyPlaintext || parsed.second
                last = parsed.first
            }
        }

        if (skipped > 0) {
            // Keep the original recoverable before any later save rewrites it.
            quarantine(bytes, moveOriginal = false)
            lastLoadError = "Skipped $skipped malformed preset entr" +
                (if (skipped == 1) "y" else "ies") + "; original quarantined"
        }
        val sorted = list.sortedBy { it.name.lowercase() }
        if (sawLegacyPlaintext) {
            // Purge plaintext secrets from disk now, not at next save.
            // Already holding writeMutex and just read this exact content,
            // so this cannot clobber a newer save; a pending newer snapshot
            // is written by the drain afterwards.
            runCatching { writeFileAtomically(serialize(sorted, last)) }
                .onFailure { Log.w(TAG, "Legacy plaintext migration rewrite failed", it) }
        }
        return sorted to last
    }

    /**
     * Records [presets]/[lastConfig] as the latest snapshot and returns its
     * sequence number. Non-blocking and safe to call on the main thread at
     * edit time — calling it in edit order is what makes the sequence
     * meaningful. Bursts are debounced/coalesced into one IO write.
     */
    fun enqueueSave(presets: List<ConfigPreset>, lastConfig: PiConfiguration?): Long {
        synchronized(stateLock) {
            val seq = ++nextSeq
            pending = PendingSave(
                seq = seq,
                presets = presets.toList(),
                lastConfig = lastConfig,
                enqueuedAtMs = pending?.enqueuedAtMs ?: System.currentTimeMillis()
            )
            ensureDrainLocked()
            return seq
        }
    }

    /**
     * Suspends until the currently pending snapshot (if any) is written,
     * skipping the debounce delay. Throws if that write fails, so callers
     * can surface IO errors instead of crashing or losing them.
     */
    suspend fun flush() {
        val waiter = synchronized(stateLock) {
            val target = pending?.seq ?: return
            if (target <= lastWrittenSeq) {
                pending = null
                return
            }
            expediteUpToSeq = maxOf(expediteUpToSeq, target)
            CompletableDeferred<Unit>().also {
                flushWaiters += target to it
                ensureDrainLocked()
            }
        }
        waiter.await()
    }

    /** [enqueueSave] + [flush]; for explicit saves (preset save/delete,
     *  before flashing) where durability matters more than coalescing. */
    suspend fun saveAndFlush(presets: List<ConfigPreset>, lastConfig: PiConfiguration?) {
        enqueueSave(presets, lastConfig)
        flush()
    }

    /**
     * Legacy synchronous save, kept API-compatible. Blocks the calling
     * thread on IO — never call on the main thread, and do not launch it
     * concurrently with earlier-captured snapshots (see class docs);
     * prefer [enqueueSave] / [saveAndFlush]. Throws on IO failure.
     */
    fun save(presets: List<ConfigPreset>, lastConfig: PiConfiguration?) {
        val seq = synchronized(stateLock) { ++nextSeq }
        runBlocking { writeSequenced(seq, presets.toList(), lastConfig) }
    }

    private fun ensureDrainLocked() {
        if (drainJob?.isActive != true) {
            drainJob = scope.launch { drainLoop() }
        }
    }

    private suspend fun drainLoop() {
        while (true) {
            val first = synchronized(stateLock) { pending } ?: return
            // Debounce: wait until the pending snapshot has been stable for
            // debounceMs, capped so continuous typing cannot starve writes,
            // unless flush() expedited this sequence.
            val deadlineMs = first.enqueuedAtMs + MAX_COALESCE_MS
            var lastSeenSeq = first.seq
            var lastChangeAtMs = System.currentTimeMillis()
            while (true) {
                val current = synchronized(stateLock) { pending } ?: return
                val now = System.currentTimeMillis()
                if (current.seq != lastSeenSeq) {
                    lastSeenSeq = current.seq
                    lastChangeAtMs = now
                }
                val expedited = synchronized(stateLock) { current.seq <= expediteUpToSeq }
                if (expedited || now - lastChangeAtMs >= debounceMs || now >= deadlineMs) break
                delay(25)
            }
            val latest = synchronized(stateLock) { pending } ?: return
            try {
                writeSequenced(latest.seq, latest.presets, latest.lastConfig)
            } catch (e: Exception) {
                // Pending snapshot is retained; next enqueueSave/flush retries.
                // flush() waiters for it were already completed exceptionally.
                Log.w(TAG, "Preset write failed; will retry on next save/flush", e)
                return
            }
            // Loop: exits when pending was cleared, or writes a snapshot
            // that arrived while this one was being written.
        }
    }

    private suspend fun writeSequenced(
        seq: Long,
        presets: List<ConfigPreset>,
        lastConfig: PiConfiguration?
    ) {
        writeMutex.withLock {
            val superseded = synchronized(stateLock) { seq <= lastWrittenSeq }
            if (superseded) {
                // A newer snapshot is already on disk; older must not win.
                completeWaiters(seq, null)
                return
            }
            try {
                writeFileAtomically(serialize(presets, lastConfig))
            } catch (e: Exception) {
                synchronized(stateLock) { lastWriteError = e.message }
                completeWaiters(seq, e)
                throw e
            }
            synchronized(stateLock) {
                if (seq > lastWrittenSeq) lastWrittenSeq = seq
                if (pending?.seq?.let { it <= seq } == true) pending = null
                lastWriteError = null
            }
            completeWaiters(seq, null)
        }
    }

    private fun completeWaiters(upToSeq: Long, error: Throwable?) {
        val ready = synchronized(stateLock) {
            val (done, rest) = flushWaiters.partition { it.first <= upToSeq }
            flushWaiters.clear()
            flushWaiters += rest
            done
        }
        ready.forEach { (_, waiter) ->
            if (error == null) waiter.complete(Unit)
            else waiter.completeExceptionally(error)
        }
    }

    private fun serialize(presets: List<ConfigPreset>, lastConfig: PiConfiguration?): String {
        val root = JSONObject()
        root.put("version", SCHEMA_VERSION)
        val arr = JSONArray()
        presets.filter { !it.builtIn }.forEach { arr.put(presetTo(it)) }
        root.put("presets", arr)
        if (lastConfig != null) root.put("lastConfig", configTo(lastConfig))
        return root.toString(2)
    }

    /** Temp file + fsync + atomic rename + directory fsync. */
    private fun writeFileAtomically(text: String) {
        val dir = file.parentFile ?: File(".")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create ${dir.absolutePath}")
        }
        val tmp = File(dir, ".${file.name}.tmp-${UUID.randomUUID()}")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                throw IOException("Could not rename ${tmp.name} over ${file.name}")
            }
            fsyncDirectory(dir)
            restrictToOwner(file)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun fsyncDirectory(dir: File) {
        runCatching {
            val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        }.onFailure { Log.w(TAG, "Directory fsync failed", it) }
    }

    private fun restrictToOwner(target: File) {
        runCatching {
            target.setReadable(true, true)
            target.setWritable(true, true)
        }
    }

    private fun quarantine(bytes: ByteArray, moveOriginal: Boolean) {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(12)
        val dir = file.parentFile ?: File(".")
        val dest = File(dir, "${file.name}.corrupt-$hash")
        lastQuarantinedFile = dest
        runCatching {
            when {
                dest.exists() -> if (moveOriginal) file.delete()
                moveOriginal -> if (!file.renameTo(dest)) {
                    file.copyTo(dest)
                    file.delete()
                }
                else -> file.copyTo(dest)
            }
            if (dest.exists()) restrictToOwner(dest)
        }.onFailure { Log.w(TAG, "Could not quarantine corrupt presets file", it) }
    }

    private fun presetTo(p: ConfigPreset) = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("savedAt", p.savedAt)
        put("config", configTo(p.config))
    }

    /** Returns the preset plus whether it contained legacy plaintext secrets. */
    private fun presetFrom(o: JSONObject): Pair<ConfigPreset, Boolean> {
        val (config, legacy) = configFrom(o.getJSONObject("config"))
        return ConfigPreset(
            id = o.getString("id"),
            name = o.getString("name"),
            savedAt = o.optLong("savedAt", 0L),
            builtIn = false,
            config = config
        ) to legacy
    }

    private fun configTo(c: PiConfiguration) = JSONObject().apply {
        put("hostname", c.hostname)
        put("username", c.username)
        // Secrets: Keystore-encrypted only; omitted entirely when empty or
        // when encryption is unavailable. Never plaintext (see class docs).
        encryptSecret(FIELD_PASSWORD, c.password)?.let { put("passwordEnc", it) }
        put("enableSsh", c.enableSsh)
        put("sshAuthMode", c.sshAuthMode.name)
        put("sshPublicKey", c.sshPublicKey)
        put("enableWifi", c.enableWifi)
        put("wifiSsid", c.wifiSsid)
        encryptSecret(FIELD_WIFI_PASSWORD, c.wifiPassword)?.let { put("wifiPasswordEnc", it) }
        put("wifiHidden", c.wifiHidden)
        put("wifiSecurity", c.wifiSecurity.name)
        put("country", c.country)
        put("timezone", c.timezone)
        put("locale", c.locale)
        put("keyboardLayout", c.keyboardLayout)
        put("aptUpdateUpgrade", c.aptUpdateUpgrade)
        put("installCoolify", c.installCoolify)
    }

    /**
     * Returns the config plus whether legacy plaintext secret fields were
     * present (so [loadLocked] can rewrite the file encrypted). Encrypted
     * fields win over legacy ones; an undecryptable secret (e.g. keystore
     * key invalidated) becomes empty rather than failing the whole load.
     */
    private fun configFrom(o: JSONObject): Pair<PiConfiguration, Boolean> {
        val legacy = o.has("password") || o.has("wifiPassword")

        fun secret(encryptedKey: String, legacyKey: String, field: String): String {
            val encrypted = o.optString(encryptedKey, "")
            if (encrypted.isNotEmpty()) return decryptSecret(field, encrypted) ?: ""
            return o.optString(legacyKey, "")
        }

        val config = PiConfiguration(
            hostname = o.optString("hostname", "raspberrypi"),
            username = o.optString("username", "pi"),
            password = secret("passwordEnc", "password", FIELD_PASSWORD),
            enableSsh = o.optBoolean("enableSsh", true),
            sshAuthMode = runCatching {
                SshAuthMode.valueOf(o.optString("sshAuthMode", SshAuthMode.PASSWORD.name))
            }.getOrDefault(SshAuthMode.PASSWORD),
            sshPublicKey = o.optString("sshPublicKey", ""),
            enableWifi = o.optBoolean("enableWifi", true),
            wifiSsid = o.optString("wifiSsid", ""),
            wifiPassword = secret("wifiPasswordEnc", "wifiPassword", FIELD_WIFI_PASSWORD),
            wifiHidden = o.optBoolean("wifiHidden", false),
            wifiSecurity = runCatching {
                WifiSecurity.valueOf(o.optString("wifiSecurity", WifiSecurity.WPA2.name))
            }.getOrDefault(WifiSecurity.WPA2),
            country = o.optString("country", "CH"),
            timezone = o.optString("timezone", "Europe/Zurich"),
            locale = o.optString("locale", "en_GB.UTF-8"),
            keyboardLayout = o.optString("keyboardLayout", "ch"),
            aptUpdateUpgrade = o.optBoolean("aptUpdateUpgrade", false),
            installCoolify = o.optBoolean("installCoolify", false)
        )
        return config to legacy
    }

    // -- Secret encryption (AES-256-GCM, Android Keystore) -------------------

    /** Returns `v1.<iv>.<ciphertext>` (base64), or null for an empty secret
     *  or when encryption is unavailable — never a plaintext fallback. */
    private fun encryptSecret(field: String, plaintext: String): String? {
        if (plaintext.isEmpty()) return null
        return try {
            encryptWith(field, plaintext, getOrCreateKey(forceRegenerate = false))
        } catch (e: KeyPermanentlyInvalidatedException) {
            // Key is unusable forever; replacing it loses only ciphertext
            // that could no longer be decrypted anyway. In-memory secrets
            // in this snapshot are re-encrypted under the new key.
            Log.w(TAG, "Keystore key permanently invalidated; regenerating", e)
            runCatching {
                encryptWith(field, plaintext, getOrCreateKey(forceRegenerate = true))
            }.onFailure { Log.w(TAG, "Secret encryption failed; omitting from disk", it) }
                .getOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "Secret encryption failed; omitting from disk", e)
            null
        }
    }

    private fun encryptWith(field: String, plaintext: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(field.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$SECRET_FORMAT_VERSION.$iv.$body"
    }

    private fun decryptSecret(field: String, encoded: String): String? {
        return try {
            val parts = encoded.split(".")
            require(parts.size == 3 && parts[0] == SECRET_FORMAT_VERSION) {
                "Unknown secret format"
            }
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(forceRegenerate = false),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(field.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            // Includes key invalidation and tampered ciphertext. The rest
            // of the config still loads; the user re-enters the secret.
            Log.w(TAG, "Secret decryption failed; treating as empty", e)
            null
        }
    }

    private fun getOrCreateKey(forceRegenerate: Boolean): SecretKey =
        synchronized(keyLock) {
            if (!forceRegenerate) cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (forceRegenerate) {
                runCatching { keyStore.deleteEntry(KEY_ALIAS) }
                cachedKey = null
            } else {
                val existing = runCatching {
                    keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                }.getOrNull()
                if (existing != null) {
                    cachedKey = existing
                    return existing
                }
            }
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generator.generateKey().also { cachedKey = it }
        }

    companion object {
        private const val TAG = "PresetStore"
        private const val FILE_NAME = "presets.json"
        private const val SCHEMA_VERSION = 2
        private const val DEFAULT_DEBOUNCE_MS = 300L
        private const val MAX_COALESCE_MS = 2_000L

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "piflash_preset_secrets_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val SECRET_FORMAT_VERSION = "v1"

        // GCM AAD values; also prevent swapping one secret field for another.
        private const val FIELD_PASSWORD = "password"
        private const val FIELD_WIFI_PASSWORD = "wifiPassword"
    }
}
