package lt.ekdev.learnunlock.media

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Largest side of a decoded lesson image, in px. */
const val MAX_IMAGE_SIDE = 2048

sealed interface ImageLoad {
    class Ok(val image: ImageBitmap) : ImageLoad
    data class Failed(val kind: ImageFailure) : ImageLoad
}

/** Loads an image lesson's picture (FR-23); the lesson view remembers the result while shown. Nothing is cached. */
interface LessonImageLoader {
    suspend fun load(url: String): ImageLoad
}

/** [ImageFetcher] then [decode] (by default [decodeImage]) on [decodeDispatcher]; a decode failure is [ImageFailure.NOT_AN_IMAGE]. */
class DefaultLessonImageLoader(
    private val fetcher: ImageFetcher,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val decode: (ByteArray) -> ImageBitmap? = { decodeImage(it, MAX_IMAGE_SIDE) },
) : LessonImageLoader {
    override suspend fun load(url: String): ImageLoad =
        when (val fetched = fetcher.fetch(url)) {
            is ImageFetch.Failed -> ImageLoad.Failed(fetched.kind)
            is ImageFetch.Ok -> withContext(decodeDispatcher) { decode(fetched.bytes) }
                ?.let { ImageLoad.Ok(it) } ?: ImageLoad.Failed(ImageFailure.NOT_AN_IMAGE)
        }
}
