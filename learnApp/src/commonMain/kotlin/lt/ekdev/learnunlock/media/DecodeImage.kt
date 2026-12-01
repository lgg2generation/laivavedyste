package lt.ekdev.learnunlock.media

import androidx.compose.ui.graphics.ImageBitmap

/**
 * Decodes PNG, JPEG, WebP or GIF [bytes], downsampled by a power of two until the longer
 * side is at most [maxSide] (`sampleSize`); null for anything that does not decode or has a
 * zero or absurd (> 100 000 px) side (FR-23).
 */
expect fun decodeImage(bytes: ByteArray, maxSide: Int): ImageBitmap?
