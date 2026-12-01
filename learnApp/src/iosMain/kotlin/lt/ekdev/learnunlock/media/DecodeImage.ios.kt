package lt.ekdev.learnunlock.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/**
 * Skia decode (iOS is compiled, not shipped yet: the player and images come later). Refuses
 * a side over [maxSide] instead of downsampling.
 */
actual fun decodeImage(bytes: ByteArray, maxSide: Int): ImageBitmap? = try {
    val image = Image.makeFromEncoded(bytes)
    if (image.width <= 0 || image.height <= 0 || image.width > maxSide || image.height > maxSide) {
        image.close()
        null
    } else {
        image.toComposeImageBitmap()
    }
} catch (e: Exception) {
    null
}
