package lt.ekdev.learnunlock.domain.blocker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone

/** FR-09: what is blocked, read from the window, and what never is. */
class BlockListTest {

    private val zone = TimeZone.of("Europe/Vilnius")
    private val locked = GateStatus.Initial
    private val open = GateStatus.Initial.copy(state = GateState.OPEN, unlockedMs = 1_200_000, remainingMs = 1_200_000)

    @Test
    fun fr09_blockedApps() {
        val expected = mapOf(
            "com.instagram.android" to "Instagram",
            "com.instagram.lite" to "Instagram",
            "com.facebook.katana" to "Facebook",
            "com.facebook.lite" to "Facebook",
            "com.linkedin.android" to "LinkedIn",
            "com.google.android.youtube" to "YouTube",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.ss.android.ugc.trill" to "TikTok",
            "com.zhiliaoapp.musically.go" to "TikTok",
            "com.twitter.android" to "X",
            "com.reddit.frontpage" to "Reddit",
        )
        assertEquals(expected, BlockList.BLOCKED_APPS)
        for ((pkg, label) in expected) {
            assertEquals(Decision.Block(label), BlockList.decide(pkg, null, locked), pkg)
        }
        assertEquals(Decision.Count("Instagram"), BlockList.decide("com.instagram.android", null, open))
    }

    @Test
    fun fr09_anEmergencyIsTrackedAndEnds() {
        val input = GateInput(
            session = null,
            heldCardIds = emptySet(),
            hasActiveContent = true,
            answers = emptyList(),
            usage = null,
            emergencies = listOf(
                EmergencyUnlock("e", Instant.parse("2026-12-01T06:00:00Z"), Instant.parse("2026-12-01T06:05:00Z"), "Instagram"),
            ),
        )
        val during = GateRules.evaluate(input, Instant.parse("2026-12-01T06:04:59Z"), zone)
        val after = GateRules.evaluate(input, Instant.parse("2026-12-01T06:05:00Z"), zone)
        assertEquals(Decision.Free("Instagram"), BlockList.decide("com.instagram.android", null, during))
        assertEquals(Decision.Block("Instagram"), BlockList.decide("com.instagram.android", null, after))
    }

    @Test
    fun fr09_blockedSitesInChromeAndSamsungInternet() {
        val chrome = mapOf(
            "instagram.com/p/1" to "Instagram",
            "https://m.facebook.com/" to "Facebook",
            "WWW.YOUTUBE.COM" to "YouTube",
            "youtu.be/abc" to "YouTube",
            "x.com" to "X",
            "old.reddit.com/r/kotlin" to "Reddit",
            "www.tiktok.com/@a" to "TikTok",
            "https://user@instagram.com/" to "Instagram",
            "instagram.com." to "Instagram",
        )
        for ((text, label) in chrome) {
            assertEquals(Decision.Block(label), BlockList.decide("com.android.chrome", text, locked), text)
        }
        assertEquals(Decision.Block("X"), BlockList.decide("com.sec.android.app.sbrowser", "https://twitter.com/home", locked))
        assertEquals(Decision.Count("YouTube"), BlockList.decide("com.android.chrome", "youtube.com", open))
    }

    @Test
    fun fr09_lookAlikeHostsAndSearchesAreNotBlocked() {
        val texts = listOf(
            "box.com",
            "notinstagram.com",
            "instagram.com.example.org/x",
            "https://instagram.com@example.org/",
            "google.com/search?q=instagram.com",
            "instagram",
            "",
            null,
        )
        for (text in texts) {
            assertEquals(Decision.Allow, BlockList.decide("com.android.chrome", text, locked), text.toString())
        }
    }

    @Test
    fun fr09_otherBrowsersAddressBarsAreNotRead() {
        assertEquals(Decision.Allow, BlockList.decide("org.mozilla.firefox", "instagram.com", locked))
        assertEquals(Decision.Allow, BlockList.decide("lt.ekdev.learnunlock", "instagram.com", locked))
    }

    @Test
    fun fr09_neverBlockAppsStayOpen() {
        val required = setOf(
            "com.google.android.dialer", "com.samsung.android.dialer", "com.android.incallui",
            "com.samsung.android.incallui", "com.android.phone", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.whatsapp", "com.facebook.orca", "org.telegram.messenger",
            "org.thoughtcrime.securesms", "com.viber.voip", "com.google.android.apps.maps", "com.waze",
            "com.android.settings", "com.android.systemui", "lt.ekdev.learnunlock", "lt.laivavedys.testai",
        )
        assertTrue(BlockList.NEVER_BLOCK.containsAll(required), "missing: ${required - BlockList.NEVER_BLOCK}")
        for (pkg in BlockList.NEVER_BLOCK + "lt.example.bank") {
            assertEquals(Decision.Allow, BlockList.decide(pkg, "instagram.com", locked), pkg)
        }
        assertEquals(emptySet(), BlockList.NEVER_BLOCK intersect BlockList.BLOCKED_APPS.keys)
        assertEquals(emptySet(), BlockList.NEVER_BLOCK intersect BlockList.BROWSERS.keys)
    }

    @Test
    fun fr09_aBlockedAppLeftVisibleInPictureInPictureStaysTracked() {
        val visible = listOf("com.google.android.apps.maps", "com.google.android.youtube", "com.android.systemui")
        val pkg = BlockList.visibleBlockedApp(visible)
        assertEquals("com.google.android.youtube", pkg)
        val label = BlockList.BLOCKED_APPS.getValue("com.google.android.youtube")
        assertEquals(Decision.Block("YouTube"), BlockList.decideTarget(label, locked))
        assertEquals(Decision.Count("YouTube"), BlockList.decideTarget(label, open))

        assertEquals(null, BlockList.visibleBlockedApp(listOf("com.google.android.apps.maps", "com.android.systemui")))
        assertEquals(null, BlockList.visibleBlockedApp(listOf("com.android.chrome", "com.whatsapp")))
    }
}
