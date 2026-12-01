package lt.ekdev.learnunlock.ui.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import lt.ekdev.learnunlock.domain.markdown.visibleTarget
import lt.ekdev.learnunlock.domain.media.ZoomPoint
import lt.ekdev.learnunlock.domain.media.ZoomSize
import lt.ekdev.learnunlock.domain.media.ZoomState
import lt.ekdev.learnunlock.media.ImageFailure
import lt.ekdev.learnunlock.media.ImageLoad
import lt.ekdev.learnunlock.media.LessonImageLoader
import lt.ekdev.learnunlock.text.Strings

/**
 * Loads an image lesson's picture once per lesson shown (FR-23): only when [mayLoad], with
 * [loader]; null while loading or when nothing may load. Kept by the lesson, outside the
 * lazy list, so scrolling the image out and back never fetches it again. Nothing is cached.
 */
@Composable
fun rememberLessonImage(lessonId: String, url: String?, mayLoad: Boolean, loader: LessonImageLoader): ImageLoad? {
    var load by remember(lessonId, url) { mutableStateOf<ImageLoad?>(null) }
    LaunchedEffect(lessonId, url, mayLoad) {
        if (url != null && mayLoad) load = loader.load(url)
    }
    return load
}

/**
 * An image lesson's picture (FR-23): [load] from [rememberLessonImage] when [mayLoad] (else
 * "Image not loaded" and the URL as text), shown at content width; a tap opens the
 * full-screen viewer.
 */
@Composable
fun LessonImageView(url: String?, mayLoad: Boolean, load: ImageLoad?) {
    if (url == null || !mayLoad) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = Strings.imageNotLoaded, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (url != null) {
                Text(text = visibleTarget(url), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    var viewer by remember(url) { mutableStateOf(false) }
    when (val l = load) {
        null -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator()
            Text(text = Strings.imageLoading, color = MaterialTheme.colorScheme.onBackground)
        }
        is ImageLoad.Failed -> Text(
            text = failureText(l.kind),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is ImageLoad.Ok -> {
            val image = l.image
            Image(
                bitmap = image,
                contentDescription = Strings.imageOpenViewer,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1))
                    .heightIn(min = 48.dp)
                    .clickable { viewer = true },
            )
            if (viewer) ImageViewer(image, onClose = { viewer = false })
        }
    }
}

private fun failureText(kind: ImageFailure): String = when (kind) {
    ImageFailure.OFFLINE -> Strings.imageUnavailableOffline
    ImageFailure.BLOCKED_URL -> Strings.imageFailedBlocked
    ImageFailure.HTTP_STATUS -> Strings.imageFailedStatus
    ImageFailure.NOT_AN_IMAGE -> Strings.imageFailedNotImage
    ImageFailure.TOO_LARGE -> Strings.imageFailedTooLarge
    ImageFailure.TOO_MANY_REDIRECTS -> Strings.imageFailedRedirects
}

/** Full screen: pinch 1..5x, pan, double-tap; the close button sits above the image area, never on it. */
@Composable
private fun ImageViewer(image: ImageBitmap, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
            Column(modifier = Modifier.safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClose, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Text(text = Strings.imageCloseViewer, color = Color.White)
                    }
                    Text(text = Strings.imageZoomHint, style = MaterialTheme.typography.bodySmall, color = Color.White)
                }
                ZoomableImage(image, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun ZoomableImage(image: ImageBitmap, modifier: Modifier) {
    var zoom by remember { mutableStateOf(ZoomState()) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    // The image fitted into the viewport (ContentScale.Fit), the size ZoomState works on.
    fun content(): ZoomSize {
        val fit = minOf(viewport.width.toFloat() / image.width.coerceAtLeast(1), viewport.height.toFloat() / image.height.coerceAtLeast(1))
        return ZoomSize(image.width * fit, image.height * fit)
    }
    fun view() = ZoomSize(viewport.width.toFloat(), viewport.height.toFloat())
    Box(
        modifier = modifier
            .clipToBounds()
            .background(Color.Black)
            .onSizeChanged {
                viewport = it
                // A new viewport (rotation) re-clamps, so the image never leaves its bounds.
                zoom = zoom.clamp(view(), content())
            }
            .pointerInput(image) {
                detectTapGestures(onDoubleTap = { at -> zoom = zoom.doubleTap(ZoomPoint(at.x, at.y), view(), content()) })
            }
            .pointerInput(image) {
                detectTransformGestures { centroid, pan, gestureZoom, _ ->
                    zoom = zoom.transform(ZoomPoint(centroid.x, centroid.y), ZoomPoint(pan.x, pan.y), gestureZoom, view(), content())
                }
            },
    ) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offsetX
                    translationY = zoom.offsetY
                },
        )
    }
}
