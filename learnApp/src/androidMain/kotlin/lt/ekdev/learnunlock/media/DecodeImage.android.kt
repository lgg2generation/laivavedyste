package lt.ekdev.learnunlock.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import lt.ekdev.learnunlock.domain.media.sampleSize

private const val MAX_SOURCE_SIDE = 100_000

/** Bounds first, then a power-of-two [sampleSize] decode in ARGB_8888: at most 2048 x 2048 x 4 B in memory. */
actual fun decodeImage(bytes: ByteArray, maxSide: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0 || w > MAX_SOURCE_SIDE || h > MAX_SOURCE_SIDE) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize(w, h, maxSide)
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    } catch (e: OutOfMemoryError) {
        null
    } ?: return null
    return bitmap.asImageBitmap()
}
