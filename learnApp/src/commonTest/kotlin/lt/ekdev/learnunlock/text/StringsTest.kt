package lt.ekdev.learnunlock.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StringsTest {

    @Test
    fun nfr04_homeScreenStringsAreEnglish() {
        assertEquals("Learn to Unlock", Strings.appTitle)
        assertEquals("Today's session", Strings.todaySessionTitle)
    }

    @Test
    fun nfr04_everyStringIsNonBlankPrintableAscii() {
        assertTrue(Strings.all.isNotEmpty())
        for (s in Strings.all) {
            assertTrue(s.isNotBlank(), "blank string in Strings")
            assertTrue(s.all { it in ' '..'~' }, "non-printable-ASCII character in \"$s\"")
        }
    }

    @Test
    fun nfr04_allListsEveryString() {
        val expected = listOf(
            Strings.appTitle,
            Strings.greetingMorning,
            Strings.greetingAfternoon,
            Strings.greetingEvening,
            Strings.todaySessionTitle,
            Strings.todaySessionPlaceholder,
            Strings.settingsUrlInvalid,
            Strings.settingsTokenInvalid,
            Strings.settingsTokenMissing,
            Strings.syncTitle,
            Strings.syncNotConfigured,
            Strings.syncNever,
            Strings.syncLastSync,
            Strings.syncRunning,
            Strings.syncQueued,
            Strings.syncRejected,
            Strings.syncErrorOffline,
            Strings.syncErrorUnauthorized,
            Strings.syncErrorServer,
            Strings.syncErrorCursorStuck,
            Strings.syncErrorBadResponse,
            Strings.syncOnPhone,
            Strings.syncNewLesson,
            Strings.syncNoNewLesson,
            Strings.syncServer,
            Strings.syncNow,
            Strings.settingsOpen,
            Strings.settingsTitle,
            Strings.settingsUrl,
            Strings.settingsUrlHint,
            Strings.settingsToken,
            Strings.settingsTokenKeep,
            Strings.settingsSave,
            Strings.settingsBack,
            Strings.syncErrorLocal,
            Strings.settingsSaveFailed,
            Strings.settingsSaving,
            Strings.markdownImageNotLoaded,
            Strings.sessionSummaryNotStarted,
            Strings.sessionSummaryInProgress,
            Strings.sessionSummaryDone,
            Strings.sessionNothingToLearn,
            Strings.sessionSaveFailed,
        )
        assertEquals(expected.toSet(), Strings.all.toSet())
    }
}
