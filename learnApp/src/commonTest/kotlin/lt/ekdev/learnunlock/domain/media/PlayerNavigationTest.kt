package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals

/** FR-16: every main-frame navigation leaves the app or is blocked. */
class PlayerNavigationTest {

    @Test
    fun fr16_navigationOutOfThePlayer() {
        val open = listOf("https://www.youtube.com/watch?v=zjkBMFhNj_g", "HTTPS://Example.org/a")
        val blocked = listOf(
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "file:///sdcard/x",
            "market://details?id=x",
            "https://example.org/\u202Eexe",
            "https:///nohost",
            "data:text/html,hi",
        )
        for (url in open) assertEquals(NavDecision.OPEN_EXTERNALLY, playerNavigation(url), url)
        for (url in blocked) assertEquals(NavDecision.BLOCK, playerNavigation(url), url)
    }
}
