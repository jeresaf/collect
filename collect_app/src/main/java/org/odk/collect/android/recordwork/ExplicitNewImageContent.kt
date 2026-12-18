package org.odk.collect.android.recordwork

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

/**
 * Actual full native decode of a bounded immutable snapshot. Software pixels
 * only, partial-image rejection, no external files or retained bitmap. Android
 * versions without ImageDecoder fail closed in this candidate path.
 */
internal object ExplicitNewImageContent {
    data class Evidence(val mime: String, val width: Int, val height: Int,
                        val bytes: Int, val sha256: String)

    fun inspect(mime: String, actualImage: ByteArray): Evidence? {
        if (Build.VERSION.SDK_INT < 28 || actualImage.size !in 12..ExplicitNewImageContentProfile.MAX_BYTES)
            return null
        val snapshot = actualImage.copyOf()
        return try {
            val size = ExplicitNewImageContentProfile.inspect(mime,snapshot) ?: return null
            decode(mime,snapshot,size)
        } catch (_: Exception) {
            null
        } finally {
            snapshot.fill(0)
        }
    }

    @RequiresApi(28)
    private fun decode(mime: String, snapshot: ByteArray, size: ExplicitNewImageContentProfile.Dimensions): Evidence? {
        var decoded: Bitmap? = null
        return try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(snapshot))
            decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                require(info.mimeType == mime && info.size.width == size.width && info.size.height == size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setOnPartialImageListener { false }
            }
            val bitmap = requireNotNull(decoded)
            require(bitmap.width == size.width && bitmap.height == size.height &&
                bitmap.allocationByteCount.toLong() <= ExplicitNewImageContentProfile.MAX_PIXELS * 8)
            Evidence(mime,size.width,size.height,snapshot.size,ExplicitNewImageApproval.sha256(snapshot))
        } finally {
            decoded?.recycle()
        }
    }
}
