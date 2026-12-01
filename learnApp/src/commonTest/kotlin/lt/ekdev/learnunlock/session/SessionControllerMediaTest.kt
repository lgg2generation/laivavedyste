package lt.ekdev.learnunlock.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.media.LessonMedia
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.WatchProgress
import lt.ekdev.learnunlock.domain.media.WatchedSpan
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.TestClock

/**
 * FR-16 and FR-23 on #6's controller set-up. The **video store**: the standard store with
 * lesson L a `youtube` lesson (`https://www.youtube.com/watch?v=zjkBMFhNj_g`, 60-300 s);
 * "a sample at t" is the raw JSON string `evaluateJavascript` returns.
 */
class SessionControllerMediaTest {

    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val watchKey = "video_watch:L"

    private fun lessonL(type: String, mediaUrl: String?, start: Int? = null, end: Int? = null, body: String? = "# L\nRead me.") =
        StandardStore.lessons.last().let {
            StoredLesson(it.id, it.topicId, type, it.title, body, mediaUrl, start, end, null, LessonStatus.ACTIVE, it.position, it.createdAt, it.updatedAt)
        }

    private suspend fun TestScope.store(l: StoredLesson): LocalStore {
        val store = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))
        store.replaceContent(StandardStore.topics, StandardStore.lessons.dropLast(1) + l, StandardStore.cards, StandardStore.history, maxReviews = 20)
        return store
    }

    private suspend fun TestScope.videoStore() = store(lessonL("youtube", "https://www.youtube.com/watch?v=zjkBMFhNj_g", 60, 300))

    private fun sample(t: Int) = "\"{\\\"t\\\":$t,\\\"d\\\":600,\\\"s\\\":1,\\\"e\\\":null,\\\"u\\\":\\\"https://www.youtube.com/watch?v=zjkBMFhNj_g\\\"}\""

    private fun TestScope.driver(store: LocalStore, clock: TestClock = TestClock(t0)) = SessionDriver(this, store, clock)

    /** Opens and answers the reviews until the lesson is shown. */
    private fun SessionDriver.toLesson(): SessionState.Lesson {
        open()
        var guard = 0
        while (state is SessionState.Card) {
            check(++guard < 10)
            answer()
        }
        return assertIs<SessionState.Lesson>(state)
    }

    private val SessionDriver.video: LessonMedia.Video
        get() = assertIs<LessonMedia.Video>(assertIs<SessionState.Lesson>(state).media)

    private fun SessionDriver.play(seconds: IntRange) = seconds.forEach { send(SessionAction.VideoSample(sample(it))) }

    @Test
    fun fr16_videoLessonReadOnlyAfter80Percent() = runTest {
        val clock = TestClock(t0)
        val d = driver(videoStore(), clock)
        val lesson = d.toLesson()
        assertEquals("L", lesson.lesson.id)
        assertEquals(LessonPurpose.NewLesson, lesson.purpose)
        assertIs<LessonMedia.Video>(lesson.media)

        d.send(SessionAction.LessonRead)
        assertEquals(lesson, d.state)
        d.play(60..251)
        val at251 = d.state
        d.send(SessionAction.LessonRead)
        assertEquals(at251, d.state)
        assertNull(d.plan(SessionPlan.META_KEY)?.lessonReadAtMs)

        d.play(252..252)
        assertTrue(d.video.watch.isDone)
        clock.now = Instant.parse("2026-12-01T06:10:00Z")
        d.send(SessionAction.LessonRead)
        assertEquals(clock.now.toEpochMilliseconds(), d.plan(SessionPlan.META_KEY)?.lessonReadAtMs)
        assertEquals(listOf(WatchedSpan(60_000, 252_000)), WatchProgress.decode(d.store.metaValue(watchKey))?.spans)
        assertEquals(StandardStore.L2, assertIs<SessionState.Card>(d.state).card.id)
    }

    @Test
    fun fr16_videoThatCannotPlayDoesNotBlock() = runTest {
        for (action in listOf(
            SessionAction.VideoSample("\"{\\\"t\\\":0,\\\"d\\\":0,\\\"s\\\":-1,\\\"e\\\":150}\""),
            SessionAction.VideoUnavailable(UnavailableReason.TIMEOUT),
        )) {
            val d = driver(videoStore())
            d.toLesson()
            d.send(action)
            val expected = if (action is SessionAction.VideoSample) UnavailableReason.EMBED_BLOCKED else UnavailableReason.TIMEOUT
            assertEquals(expected, d.video.watch.unavailable)
            d.send(SessionAction.LessonRead)
            assertNotNull(d.plan(SessionPlan.META_KEY)?.lessonReadAtMs)
            assertEquals(StandardStore.L2, assertIs<SessionState.Card>(d.state).card.id)
        }
    }

    @Test
    fun fr16_watchedPartsSurviveLeavingTheScreen() = runTest {
        val store = videoStore()
        val d = driver(store)
        d.toLesson()
        d.play(60..150)
        d.send(SessionAction.LeaveScreen)
        assertEquals(listOf(WatchedSpan(60_000, 150_000)), WatchProgress.decode(store.metaValue(watchKey))?.spans)

        val again = driver(store)
        again.open()
        assertEquals("L", assertIs<SessionState.Lesson>(again.state).lesson.id)
        assertEquals(90_000, again.video.watch.progress.watchedMs())

        store.putMeta(watchKey, "garbage")
        val third = driver(store)
        third.open()
        assertEquals(0, third.video.watch.progress.watchedMs())
    }

    @Test
    fun fr16_videoBehindACardClosesAtOnce() = runTest {
        val d = driver(videoStore())
        d.toLesson()
        d.play(60..252)
        d.send(SessionAction.LessonRead)
        val card = assertIs<SessionState.Card>(d.state)
        assertEquals(StandardStore.L2, card.card.id)
        assertIs<CardKind.Choice>(card.card.kind)
        d.send(SessionAction.Pick("gRPC"))
        d.send(SessionAction.Continue)
        val detour = assertIs<SessionState.Lesson>(d.state)
        assertEquals("L", detour.lesson.id)
        assertEquals(LessonPurpose.AfterCard(StandardStore.L2), detour.purpose)
        assertIs<LessonMedia.Video>(detour.media)
        d.send(SessionAction.CloseLesson)
        assertEquals("l1", assertIs<SessionState.Card>(d.state).card.id)
    }

    @Test
    fun fr23_imageLessonIsReadWhenOpened() = runTest {
        val d = driver(store(lessonL("image", "https://example.org/d.png", body = "Caption.")))
        val lesson = d.toLesson()
        assertEquals(LessonMedia.Image("https://example.org/d.png", mayLoad = true), lesson.media)
        assertEquals("Caption.", lesson.lesson.bodyMd)
        d.send(SessionAction.LessonRead)
        assertNotNull(d.plan(SessionPlan.META_KEY)?.lessonReadAtMs)
        assertEquals(StandardStore.L2, assertIs<SessionState.Card>(d.state).card.id)
    }

    @Test
    fun fr16_badVideoUrlIsUnavailable() = runTest {
        val d = driver(store(lessonL("youtube", "https://vimeo.com/123")))
        d.toLesson()
        assertEquals(UnavailableReason.BAD_URL, d.video.watch.unavailable)
        val bad = driver(store(lessonL("youtube", "https://youtu.be/zjkBMFhNj_g", 300, 60)))
        bad.toLesson()
        assertEquals(UnavailableReason.BAD_CLIP, bad.video.watch.unavailable)
    }
}
