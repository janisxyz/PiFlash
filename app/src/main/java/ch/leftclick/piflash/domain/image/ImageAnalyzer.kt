package ch.leftclick.piflash.domain.image

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import ch.leftclick.piflash.domain.model.ImageCompression
import ch.leftclick.piflash.domain.model.SelectedImage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Resolves a picked document URI to a [SelectedImage]: display name, size,
 * compression kind, and estimated uncompressed size (XZ/GZIP tail peek).
 *
 * All of that is ContentResolver IO plus up to ~256 KB of reads through a
 * document provider that may be slow, so it must not run on the main thread
 * (audit issue 11). Use [analyzeAsync] from the picker callback:
 *
 * ```
 * viewModelScope.launch {
 *     try {
 *         val image = analyzer.analyzeAsync(uri)
 *         // update state
 *     } catch (e: CancellationException) {
 *         throw e
 *     } catch (e: Exception) {
 *         // surface e.message
 *     }
 * }
 * ```
 *
 * Note `runCatching { analyzeAsync(...) }` would also catch
 * CancellationException; prefer the try/catch above. Persisting read access
 * to [uri] across process death is AppPreferences.persistImageUri's job and
 * should happen while the picker grant is still alive.
 */
class ImageAnalyzer(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    private val decompressor = ImageDecompressor(context)

    /**
     * Runs the analysis on [ioDispatcher] (IO by default). Cancellation is
     * checked between the blocking provider calls; a single in-flight
     * ContentResolver query/read cannot be interrupted.
     */
    suspend fun analyzeAsync(uri: Uri): SelectedImage =
        withContext(ioDispatcher) {
            ensureActive()
            analyzeBlocking(uri) { ensureActive() }
        }

    /**
     * Blocking analysis, kept for API compatibility. Do not call on the
     * main thread; prefer [analyzeAsync].
     */
    @Deprecated(
        "Blocking ContentResolver IO; use analyzeAsync(uri) from a coroutine",
        ReplaceWith("analyzeAsync(uri)")
    )
    fun analyze(uri: Uri): SelectedImage = analyzeBlocking(uri)

    private fun analyzeBlocking(
        uri: Uri,
        checkCancelled: () -> Unit = {}
    ): SelectedImage {
        val name = queryName(uri) ?: uri.lastPathSegment ?: "image.img"
        checkCancelled()
        val size = querySize(uri)
        val lower = name.lowercase()
        val compression = when {
            lower.endsWith(".img.xz") || lower.endsWith(".xz") -> ImageCompression.XZ
            lower.endsWith(".img.gz") || lower.endsWith(".gz") -> ImageCompression.GZIP
            lower.endsWith(".img") || lower.endsWith(".iso") -> ImageCompression.NONE
            else -> ImageCompression.UNKNOWN
        }
        if (compression == ImageCompression.UNKNOWN) {
            throw IllegalArgumentException("Unsupported image: $name. Use .img, .img.xz or .img.gz")
        }
        val img = SelectedImage(uri, name, size, compression)
        checkCancelled()
        val uncompressed = runCatching { decompressor.estimateUncompressedSize(img) }.getOrDefault(-1L)
        return img.copy(uncompressedBytes = uncompressed)
    }

    private fun queryName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && !c.isNull(i)) return c.getString(i)
            }
        }
        return null
    }

    private fun querySize(uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                // SIZE may be null for some providers; getLong would read 0.
                if (i >= 0 && !c.isNull(i)) return c.getLong(i)
            }
        }
        return -1L
    }
}
