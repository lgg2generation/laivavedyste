package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals

/** FR-23: the viewer's zoom stays inside the image. */
class ZoomStateTest {

    private val viewport = ZoomSize(1000f, 1000f)
    private val square = ZoomSize(1000f, 1000f)
    private val wide = ZoomSize(1000f, 500f)
    private val centre = ZoomPoint(500f, 500f)
    private val none = ZoomPoint(0f, 0f)

    @Test
    fun fr23_zoomStaysInsideTheImage() {
        val one = ZoomState()
        assertEquals(ZoomState(2.5f, 0f, 0f), one.doubleTap(centre, viewport, square))
        val corner = one.doubleTap(ZoomPoint(0f, 0f), viewport, square)
        assertEquals(ZoomState(2.5f, 750f, 750f), corner)
        assertEquals(ZoomState(), corner.doubleTap(centre, viewport, square))

        assertEquals(5f, one.transform(centre, none, 10f, viewport, square).scale)
        val two = ZoomState(2f, 100f, 100f)
        assertEquals(ZoomState(), two.transform(centre, none, 0.1f, viewport, square))
        val panned = ZoomState(2f, 0f, 0f).transform(centre, ZoomPoint(2000f, 0f), 1f, viewport, square)
        assertEquals(ZoomState(2f, 500f, 0f), panned)

        val wideZoom = ZoomState().transform(centre, none, 1.5f, viewport, wide)
            .transform(centre, ZoomPoint(1000f, 1000f), 1f, viewport, wide)
        assertEquals(ZoomState(1.5f, 250f, 0f), wideZoom)
    }
}
