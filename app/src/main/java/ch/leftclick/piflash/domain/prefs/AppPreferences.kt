package ch.leftclick.piflash.domain.prefs

import android.content.Context
import android.content.Intent
import android.net.Uri

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class Accent { DYNAMIC, RASPBERRY, TEAL, INDIGO, AMBER, FOREST }

data class AppSettings(
    val languageTag: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.RASPBERRY
)

/**
 * Language/theme/accent settings, plus the persistable picked-image URI
 * (audit issue 10: a document-picker grant normally dies with the process,
 * so the selected image could not be restored after process death).
 *
 * The image URI is deliberately kept out of [AppSettings]/[save]: settings
 * saves are built from UI state that does not track the URI, and folding it
 * in would let a theme change silently clear the stored image. Use
 * [persistImageUri] / [persistedImageUri] / [clearPersistedImageUri].
 */
class AppPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("piflash_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings = AppSettings(
        languageTag = prefs.getString(KEY_LANGUAGE, "") ?: "",
        themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM),
        accent = runCatching {
            Accent.valueOf(prefs.getString(KEY_ACCENT, Accent.RASPBERRY.name) ?: Accent.RASPBERRY.name)
        }.getOrDefault(Accent.RASPBERRY)
    )

    fun save(settings: AppSettings) {
        // apply(): in-memory state is immediate and writes are ordered
        // in-process; losing the very last change to sudden process death
        // is acceptable for language/theme/accent.
        prefs.edit()
            .putString(KEY_LANGUAGE, settings.languageTag)
            .putString(KEY_THEME, settings.themeMode.name)
            .putString(KEY_ACCENT, settings.accent.name)
            .apply()
    }

    /**
     * Takes a persistable read grant for a picker-returned [uri] and stores
     * the URI so the image can be restored after process death. Call while
     * the temporary picker grant is alive (right in/after the picker
     * callback; a prompt IO coroutine is fine). Any previously persisted
     * image grant is released so grants do not accumulate toward the
     * per-app persisted-grant limit.
     *
     * Uses a synchronous commit — the whole point is surviving sudden
     * process death — so prefer calling off the main thread. Returns false
     * if the provider does not offer a persistable grant (the image then
     * works for this session only) or the commit fails; nothing is stored
     * in that case.
     */
    fun persistImageUri(uri: Uri): Boolean {
        if (!takePersistableReadPermission(appContext, uri)) return false
        val previous = prefs.getString(KEY_IMAGE_URI, null)
        val committed = prefs.edit().putString(KEY_IMAGE_URI, uri.toString()).commit()
        if (committed && previous != null && previous != uri.toString()) {
            releasePersistableReadPermission(previous)
        }
        return committed
    }

    /**
     * The stored image URI, but only while its persisted read grant is
     * still held. A stale entry (grant revoked/released, file provider
     * gone) is cleared and null is returned. The caller should still
     * handle SecurityException when actually opening the URI and call
     * [clearPersistedImageUri] if that fails.
     */
    fun persistedImageUri(): Uri? {
        val stored = prefs.getString(KEY_IMAGE_URI, null) ?: return null
        val uri = try {
            Uri.parse(stored)
        } catch (e: Exception) {
            prefs.edit().remove(KEY_IMAGE_URI).apply()
            return null
        }
        val granted = appContext.contentResolver.persistedUriPermissions.any {
            it.isReadPermission && (it.uri == uri || it.uri.toString() == stored)
        }
        if (!granted) {
            prefs.edit().remove(KEY_IMAGE_URI).apply()
            return null
        }
        return uri
    }

    /** Releases the persisted grant (if any) and forgets the stored URI. */
    fun clearPersistedImageUri() {
        prefs.getString(KEY_IMAGE_URI, null)?.let { releasePersistableReadPermission(it) }
        prefs.edit().remove(KEY_IMAGE_URI).apply()
    }

    private fun releasePersistableReadPermission(uriString: String) {
        try {
            appContext.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // Grant already gone; nothing to release.
        }
    }

    companion object {
        private const val KEY_LANGUAGE = "language"
        private const val KEY_THEME = "theme"
        private const val KEY_ACCENT = "accent"
        private const val KEY_IMAGE_URI = "image_uri"

        /**
         * Takes a persistable read grant for [uri] without storing it.
         * Returns false instead of throwing when the provider did not offer
         * a persistable grant (SecurityException). Prefer
         * [AppPreferences.persistImageUri] for the picked image so the URI
         * and grant lifecycle stay together.
         */
        fun takePersistableReadPermission(context: Context, uri: Uri): Boolean =
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                true
            } catch (e: Exception) {
                false
            }
    }
}
