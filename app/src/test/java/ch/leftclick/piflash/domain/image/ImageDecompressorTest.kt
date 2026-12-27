package ch.leftclick.piflash.domain.image

import android.content.Context
import ch.leftclick.piflash.domain.model.ImageCompression
import ch.leftclick.piflash.domain.model.SelectedImage
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Only the size-estimate dispatch that needs no Android framework is
 * covered here (audit issue 17). The gzip-ISIZE and xz-index tail parsing
 * and ImageAnalyzer's extension classification are not reachable from a
 * JVM test today: they go through Context/ContentResolver/Uri and
 * ParcelFileDescriptor, and the parsing helpers are private. Covering
 * them needs a main-source extraction (pure ByteArray -> Long helpers),
 * which is out of scope for this batch; see the batch report.
 */
class ImageDecompressorTest {

    private fun image(compression: ImageCompression, sizeBytes: Long): SelectedImage {
        val image = mockk<SelectedImage>()
        every { image.compression } returns compression
        every { image.sizeBytes } returns sizeBytes
        return image
    }

    @Test
    fun uncompressedImageEstimateIsItsSize() {
        val context = mockk<Context>()
        val decompressor = ImageDecompressor(context)
        assertEquals(
            4_294_967_296L,
            decompressor.estimateUncompressedSize(image(ImageCompression.NONE, 4_294_967_296L))
        )
        verify { context wasNot Called }
    }

    @Test
    fun unknownCompressionEstimateIsUnknown() {
        val context = mockk<Context>()
        val decompressor = ImageDecompressor(context)
        assertEquals(
            -1L,
            decompressor.estimateUncompressedSize(image(ImageCompression.UNKNOWN, 1234L))
        )
        verify { context wasNot Called }
    }
}
