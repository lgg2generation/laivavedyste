package lt.ekdev.learnunlock.domain.media

/** A point or a vector in viewport pixels. */
data class ZoomPoint(val x: Float, val y: Float)

/** A size in pixels. */
data class ZoomSize(val width: Float, val height: Float)

const val MIN_ZOOM = 1f
const val MAX_ZOOM = 5f
const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * The image viewer's zoom (FR-23): [scale] 1..5 about the viewport centre, then
 * [offsetX]/[offsetY] translation. The content is the image fitted into the viewport and
 * centred at scale 1. Pure; the viewer's gestures only feed it.
 */
data class ZoomState(val scale: Float = MIN_ZOOM, val offsetX: Float = 0f, val offsetY: Float = 0f) {

    /** Zoom by [zoom] about [centroid], then add [pan], then [clamp]. */
    fun transform(centroid: ZoomPoint, pan: ZoomPoint, zoom: Float, viewport: ZoomSize, content: ZoomSize): ZoomState {
        val newScale = (scale * zoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val k = newScale / scale
        val cx = centroid.x - viewport.width / 2
        val cy = centroid.y - viewport.height / 2
        val x = cx * (1 - k) + offsetX * k + pan.x
        val y = cy * (1 - k) + offsetY * k + pan.y
        return ZoomState(newScale, x, y).clamp(viewport, content)
    }

    /** At 1×: 2.5× about [at] (clamped); at any other scale: back to 1×. */
    fun doubleTap(at: ZoomPoint, viewport: ZoomSize, content: ZoomSize): ZoomState =
        if (scale == MIN_ZOOM) {
            ZoomState().transform(at, ZoomPoint(0f, 0f), DOUBLE_TAP_ZOOM, viewport, content)
        } else {
            ZoomState()
        }

    /**
     * No edge of the scaled content moves inside the viewport on an axis where the content
     * is larger than it; centred on an axis where it is smaller. Scale 1 has no offset.
     */
    fun clamp(viewport: ZoomSize, content: ZoomSize): ZoomState {
        val s = scale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (s == MIN_ZOOM) return ZoomState()
        return ZoomState(s, bound(offsetX, content.width * s, viewport.width), bound(offsetY, content.height * s, viewport.height))
    }

    private fun bound(offset: Float, scaled: Float, viewport: Float): Float {
        val max = (scaled - viewport) / 2
        return if (max <= 0f) 0f else offset.coerceIn(-max, max)
    }
}
