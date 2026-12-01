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
    fun nfr04_blockerStringsAreEnglish() {
        assertEquals("Earn more time", Strings.gateEarnMoreTime)
        assertEquals("Emergency unlock (5 min)", Strings.gateEmergencyButton)
        assertEquals("Turn on blocker", Strings.blockerTurnOn)
    }

    @Test
    fun nfr04_mediaStringsAreEnglish() {
        assertEquals("I've watched it - start the cards", Strings.videoMarkWatched)
        assertEquals("Continue without watching", Strings.videoContinueWithout)
        assertEquals("Image not loaded:", Strings.imageNotLoaded)
    }

    @Test
    fun nfr04_explainStringsAreEnglish() {
        assertEquals("Couldn't grade this now. Rate yourself.", Strings.explainGradeUnavailable)
        assertEquals("Speech needs on-device recognition. Type your answer.", Strings.explainTypeOnly)
        assertEquals("Rate myself", Strings.explainRateMyself)
        assertEquals("Score 2 of 3 - Suggested: Good", Strings.explainScoreLine(2, Strings.rateGood))
    }

    @Test
    fun nfr04_shareStringsAreEnglish() {
        assertEquals("Sent - it will be drafted into your inbox", Strings.shareSent)
        assertEquals("No web link found in what was shared", Strings.shareNoLink)
        assertEquals("Shared links waiting to send:", Strings.sharePending)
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
            Strings.sessionStart,
            Strings.sessionContinue,
            Strings.sessionReview,
            Strings.sessionHome,
            Strings.sessionPhaseReviews,
            Strings.sessionPhaseLesson,
            Strings.sessionPhaseLessonCards,
            Strings.sessionCardOf,
            Strings.sessionCardsDone,
            Strings.sessionReviewsToday,
            Strings.sessionTypeHint,
            Strings.sessionShowAnswer,
            Strings.sessionYourAnswer,
            Strings.sessionNoAnswerTyped,
            Strings.sessionAnswer,
            Strings.sessionWhy,
            Strings.rateAgain,
            Strings.rateHard,
            Strings.rateGood,
            Strings.rateEasy,
            Strings.sessionCorrect,
            Strings.sessionIncorrect,
            Strings.sessionShowLesson,
            Strings.sessionContinueButton,
            Strings.sessionLessonRead,
            Strings.sessionBackToCards,
            Strings.sessionComplete,
            Strings.sessionLoadFailed,
            Strings.sessionRetry,
            Strings.blockerTitle,
            Strings.blockerIntro,
            Strings.blockerPrivacy,
            Strings.blockerSetupTitle,
            Strings.blockerSetupStep1,
            Strings.blockerSetupStep2,
            Strings.blockerSetupLaivavedys,
            Strings.blockerAppInfo,
            Strings.blockerTurnOn,
            Strings.gateLockedSession,
            Strings.gateLockedRedo,
            Strings.gateNoContent,
            Strings.gateOpen,
            Strings.gateOutOfTime,
            Strings.gateTowardNext,
            Strings.gateEmergency,
            Strings.gateEmergenciesLeft,
            Strings.gateNextEmergency,
            Strings.gateEarnMoreTime,
            Strings.gateRedoPrefix,
            Strings.gateRedoSuffix,
            Strings.gateOpenSession,
            Strings.gateEmergencyButton,
            Strings.gateClose,
            Strings.gateIsLocked,
            Strings.gateBlockedApps,
            Strings.gateOneMinuteLeft,
            Strings.gateLeft,
            Strings.practiceTitle,
            Strings.redoTitle,
            Strings.practiceNothingLeft,
            Strings.redoNothingLeft,
            Strings.inboxTitle,
            Strings.inboxRefresh,
            Strings.inboxTryAgain,
            Strings.inboxApprove,
            Strings.inboxArchive,
            Strings.inboxBack,
            Strings.inboxOpen,
            Strings.inboxDigest,
            Strings.inboxAddedByHand,
            Strings.inboxRelevance,
            Strings.inboxCards,
            Strings.inboxCorrectOption,
            Strings.inboxNoDrafts,
            Strings.inboxEmpty,
            Strings.inboxWaitingOne,
            Strings.inboxWaitingMany,
            Strings.inboxNotConfigured,
            Strings.inboxUnauthorized,
            Strings.inboxOffline,
            Strings.inboxActionOffline,
            Strings.inboxServerError,
            Strings.inboxBadResponse,
            Strings.inboxAlreadyHandled,
            Strings.inboxDismiss,
            Strings.inboxReadDraft,
            Strings.videoWatchedPercent,
            Strings.videoWatchedDone,
            Strings.videoMarkWatched,
            Strings.videoUnavailable,
            Strings.videoUnavailableReasonBadUrl,
            Strings.videoUnavailableReasonBadClip,
            Strings.videoUnavailableReasonTimeout,
            Strings.videoUnavailableReasonOffline,
            Strings.videoUnavailableReasonBadRequest,
            Strings.videoUnavailableReasonPlayerError,
            Strings.videoUnavailableReasonNotFound,
            Strings.videoUnavailableReasonEmbedBlocked,
            Strings.videoUnavailableReasonNotSupported,
            Strings.videoContinueWithout,
            Strings.videoTooSmall,
            Strings.imageNotLoaded,
            Strings.imageUnavailableOffline,
            Strings.imageFailedBlocked,
            Strings.imageFailedStatus,
            Strings.imageFailedNotImage,
            Strings.imageFailedTooLarge,
            Strings.imageFailedRedirects,
            Strings.imageLoading,
            Strings.imageOpenViewer,
            Strings.imageCloseViewer,
            Strings.imageZoomHint,
            Strings.explainHint,
            Strings.explainSpeak,
            Strings.explainStopListening,
            Strings.explainListening,
            Strings.explainCheck,
            Strings.explainGrading,
            Strings.explainRateMyself,
            Strings.explainFeedback,
            Strings.explainMissing,
            Strings.explainGradeUnavailable,
            Strings.explainTypeOnly,
            Strings.explainYourAnswer,
            Strings.shareSent,
            Strings.shareAlreadyQueued,
            Strings.shareSavedOffline,
            Strings.shareSavedNoSettings,
            Strings.shareSavedUnauthorized,
            Strings.shareRejected,
            Strings.shareNoLink,
            Strings.shareQueueFull,
            Strings.sharePending,
            Strings.shareRejectedCount,
            Strings.shareDailyLimit,
        )
        assertEquals(expected.toSet(), Strings.all.toSet())
    }
}
