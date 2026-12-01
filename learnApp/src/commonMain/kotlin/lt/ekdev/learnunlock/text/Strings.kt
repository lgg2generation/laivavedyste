package lt.ekdev.learnunlock.text

/**
 * Every string shown in the Compose UI, in English (NFR-04).
 * Add each new string to [all] too, so the test checks it.
 */
object Strings {
    const val appTitle = "Learn to Unlock"

    const val greetingMorning = "Good morning"
    const val greetingAfternoon = "Good afternoon"
    const val greetingEvening = "Good evening"

    const val todaySessionTitle = "Today's session"

    const val settingsUrlInvalid =
        "Use https://, or http:// only to a Tailscale name ending in .ts.net. No path or query."
    const val settingsTokenInvalid = "The token is 20 to 512 letters, digits, - or _."
    const val settingsTokenMissing = "Enter the device token."

    const val syncTitle = "Sync"
    const val syncNotConfigured = "Not set up. Open Settings to enter the backend address and token."
    const val syncNever = "Not synced yet."
    const val syncLastSync = "Last sync:"
    const val syncRunning = "Syncing..."
    const val syncQueued = "Waiting to sync:"
    const val syncRejected = "Not accepted by the server:"
    const val syncErrorOffline = "Last sync failed: the backend could not be reached."
    const val syncErrorUnauthorized = "Last sync failed: the device token was not accepted. Check Settings."
    const val syncErrorServer = "Last sync failed: the server had an error."
    const val syncErrorCursorStuck = "Last sync stopped: too many reviews share one time on the server."
    const val syncErrorBadResponse = "Last sync failed: the backend sent an answer the app cannot read."
    const val syncOnPhone = "Reviews due on this phone:"
    const val syncNewLesson = "New lesson:"
    const val syncNoNewLesson = "none"
    const val syncServer = "Reviews due on the server:"
    const val syncNow = "Sync now"
    const val settingsOpen = "Settings"
    const val settingsTitle = "Backend settings"
    const val settingsUrl = "Backend URL"
    const val settingsUrlHint = "https://... or http://<machine>.<tailnet>.ts.net:8000"
    const val settingsToken = "Device token"
    const val settingsTokenKeep = "Leave empty to keep the stored token."
    const val settingsSave = "Save"
    const val settingsBack = "Back"
    const val syncErrorLocal = "Last sync failed: the app could not read or write its local data."
    const val settingsSaveFailed = "The settings could not be stored on this phone. Try again."
    const val settingsSaving = "Saving..."

    const val markdownImageNotLoaded = "Image not loaded:"

    const val sessionSummaryNotStarted = "Not started. Reviews due:"
    const val sessionSummaryInProgress = "In progress. Cards done:"
    const val sessionSummaryDone = "Done for today."
    const val sessionNothingToLearn = "Nothing to learn today."
    const val sessionSaveFailed = "The answer could not be saved on this phone. Try again."
    const val sessionStart = "Start session"
    const val sessionContinue = "Continue session"
    const val sessionReview = "Review today's session"
    const val sessionHome = "Home"
    const val sessionPhaseReviews = "Reviews"
    const val sessionPhaseLesson = "New lesson"
    const val sessionPhaseLessonCards = "Lesson cards"
    const val sessionCardOf = "Card"
    const val sessionCardsDone = "Cards done:"
    const val sessionReviewsToday = "Reviews today:"
    const val sessionTypeHint = "Type your answer"
    const val sessionShowAnswer = "Show answer"
    const val sessionYourAnswer = "Your answer"
    const val sessionNoAnswerTyped = "No answer typed"
    const val sessionAnswer = "Answer"
    const val sessionWhy = "Why"
    const val rateAgain = "Again"
    const val rateHard = "Hard"
    const val rateGood = "Good"
    const val rateEasy = "Easy"
    const val sessionCorrect = "Correct"
    const val sessionIncorrect = "Not quite"
    const val sessionShowLesson = "Show lesson"
    const val sessionContinueButton = "Continue"
    const val sessionLessonRead = "I've read it - start the cards"
    const val sessionBackToCards = "Back to the cards"
    const val sessionComplete = "Session complete"
    const val sessionLoadFailed = "Today's session could not be read on this phone."
    const val sessionRetry = "Try again"

    const val blockerTitle = "App blocker"
    const val blockerIntro = "Instagram, Facebook, LinkedIn, YouTube, TikTok, X and Reddit stay locked until today's session is done. Phone, messages, maps and banking apps are never blocked."
    const val blockerPrivacy = "The blocker sees only which app is in front and the address bar of Chrome and Samsung Internet. It stores and sends nothing."
    const val blockerSetupTitle = "Turn it on (once):"
    const val blockerSetupStep1 = "1. Tap Turn on blocker, open Installed apps, choose Learn to Unlock: app blocker and switch it on."
    const val blockerSetupStep2 = "2. If Android says Restricted setting: tap App info, open the menu at the top right, choose Allow restricted settings, then repeat step 1. This is needed because the app is not from the Play Store."
    const val blockerSetupLaivavedys = "If the Laivavedys lock is on too, switch it off to avoid two block screens."
    const val blockerAppInfo = "App info"
    const val blockerTurnOn = "Turn on blocker"
    const val gateLockedSession = "Locked until today's session is done. Cards done:"
    const val gateLockedRedo = "Locked. Cards that need a real answer:"
    const val gateNoContent = "No learning content yet. Open Settings and sync."
    const val gateOpen = "Open. Time left:"
    const val gateOutOfTime = "Out of time."
    const val gateTowardNext = "Cards toward the next +20 min:"
    const val gateEmergency = "Emergency unlock. Time left:"
    const val gateEmergenciesLeft = "Emergency unlocks left this week:"
    const val gateNextEmergency = "Next emergency unlock:"
    const val gateEarnMoreTime = "Earn more time"
    const val gateRedoPrefix = "Answer"
    const val gateRedoSuffix = "cards properly"
    const val gateOpenSession = "Open today's session"
    const val gateEmergencyButton = "Emergency unlock (5 min)"
    const val gateClose = "Close"
    const val gateIsLocked = "is locked"
    const val gateBlockedApps = "Social media"
    const val gateOneMinuteLeft = "1 minute left"
    const val gateLeft = "left"
    const val practiceTitle = "Practice round"
    const val redoTitle = "Redo round"
    const val practiceNothingLeft = "Nothing left to practise today."
    const val redoNothingLeft = "Every card of today's session has a real answer."

    const val inboxTitle = "Inbox"
    const val inboxRefresh = "Refresh"
    const val inboxTryAgain = "Try again"
    const val inboxApprove = "Approve"
    const val inboxArchive = "Archive"
    const val inboxBack = "Back to the inbox"
    const val inboxOpen = "Open inbox"
    const val inboxDigest = "Weekly digest of skipped items"
    const val inboxAddedByHand = "Added by hand"
    const val inboxRelevance = "Relevance:"
    const val inboxCards = "Cards in this draft:"
    const val inboxCorrectOption = "(answer)"
    const val inboxNoDrafts = "Nothing waiting for review."
    const val inboxEmpty = "Inbox: nothing waiting"
    const val inboxWaitingOne = "Inbox: 1 draft waiting"
    const val inboxWaitingMany = "Inbox: %d drafts waiting"
    const val inboxNotConfigured = "Not set up. Open Settings to enter the backend address and token."
    const val inboxUnauthorized = "The device token was not accepted. Check Settings."
    const val inboxOffline = "The backend could not be reached. The inbox needs a connection."
    const val inboxActionOffline = "Could not reach the backend. The draft is back in the list."
    const val inboxServerError = "The server had an error. Try again later."
    const val inboxBadResponse = "The backend sent an answer the app cannot read."
    const val inboxAlreadyHandled = "That draft was already handled."
    const val inboxDismiss = "OK"
    const val inboxReadDraft = "Read draft"
    const val videoWatchedPercent = "Watched of the clip (80% needed):"
    const val videoWatchedDone = "Watched. The cards are next."
    const val videoMarkWatched = "I've watched it - start the cards"
    const val videoUnavailable = "This video can't play here."
    const val videoUnavailableReasonBadUrl = "The lesson's link is not a YouTube video."
    const val videoUnavailableReasonBadClip = "The lesson's clip times do not fit the video."
    const val videoUnavailableReasonTimeout = "The player did not load within 30 seconds."
    const val videoUnavailableReasonOffline = "The video could not load. Check the connection."
    const val videoUnavailableReasonBadRequest = "YouTube did not accept the request."
    const val videoUnavailableReasonPlayerError = "The player stopped with an error."
    const val videoUnavailableReasonNotFound = "The video was removed or is private."
    const val videoUnavailableReasonEmbedBlocked = "The video's owner does not allow playing it in other apps."
    const val videoUnavailableReasonNotSupported = "Videos play only in the Android app for now."
    const val videoContinueWithout = "Continue without watching"
    const val videoTooSmall = "The screen is too small for the player."
    const val imageNotLoaded = "Image not loaded:"
    const val imageUnavailableOffline = "Image unavailable offline."
    const val imageFailedBlocked = "The image address is not allowed."
    const val imageFailedStatus = "The image host answered with an error."
    const val imageFailedNotImage = "The file is not a supported image."
    const val imageFailedTooLarge = "The image is larger than 10 MB."
    const val imageFailedRedirects = "The image address redirects too often."
    const val imageLoading = "Loading image..."
    const val imageOpenViewer = "Open the image full screen"
    const val imageCloseViewer = "Close"
    const val imageZoomHint = "Pinch or double-tap to zoom."

    // Explain-it-back cards (FR-15).
    /** "Score 2 of 3 - Suggested: Good": the grade's score and the rating it suggests. */
    fun explainScoreLine(score: Int, suggested: String): String = "Score $score of 3 - Suggested: $suggested"

    const val explainHint = "Explain it in your own words"
    const val explainSpeak = "Speak"
    const val explainStopListening = "Stop listening"
    const val explainListening = "Listening..."
    const val explainCheck = "Check"
    const val explainGrading = "Checking your explanation..."
    const val explainRateMyself = "Rate myself"
    const val explainFeedback = "Feedback"
    const val explainMissing = "Missing"
    const val explainGradeUnavailable = "Couldn't grade this now. Rate yourself."
    const val explainTypeOnly = "Speech needs on-device recognition. Type your answer."
    const val explainYourAnswer = "Your explanation"

    const val shareSent = "Sent - it will be drafted into your inbox"
    const val shareAlreadyQueued = "Already sent earlier"
    const val shareSavedOffline = "Saved - will send on the next sync"
    const val shareSavedNoSettings = "Saved - set up the backend in Settings to send it"
    const val shareSavedUnauthorized = "Saved - the backend did not accept the token"
    const val shareRejected = "The backend refused this link"
    const val shareNoLink = "No web link found in what was shared"
    const val shareQueueFull = "Too many links waiting - sync first"
    const val sharePending = "Shared links waiting to send:"
    const val shareRejectedCount = "Shared links refused:"
    const val shareDailyLimit = "30 links shared today - try again tomorrow"

    val all: List<String> = listOf(
        appTitle,
        greetingMorning,
        greetingAfternoon,
        greetingEvening,
        todaySessionTitle,
        settingsUrlInvalid,
        settingsTokenInvalid,
        settingsTokenMissing,
        syncTitle,
        syncNotConfigured,
        syncNever,
        syncLastSync,
        syncRunning,
        syncQueued,
        syncRejected,
        syncErrorOffline,
        syncErrorUnauthorized,
        syncErrorServer,
        syncErrorCursorStuck,
        syncErrorBadResponse,
        syncOnPhone,
        syncNewLesson,
        syncNoNewLesson,
        syncServer,
        syncNow,
        settingsOpen,
        settingsTitle,
        settingsUrl,
        settingsUrlHint,
        settingsToken,
        settingsTokenKeep,
        settingsSave,
        settingsBack,
        syncErrorLocal,
        settingsSaveFailed,
        settingsSaving,
        markdownImageNotLoaded,
        sessionSummaryNotStarted,
        sessionSummaryInProgress,
        sessionSummaryDone,
        sessionNothingToLearn,
        sessionSaveFailed,
        sessionStart,
        sessionContinue,
        sessionReview,
        sessionHome,
        sessionPhaseReviews,
        sessionPhaseLesson,
        sessionPhaseLessonCards,
        sessionCardOf,
        sessionCardsDone,
        sessionReviewsToday,
        sessionTypeHint,
        sessionShowAnswer,
        sessionYourAnswer,
        sessionNoAnswerTyped,
        sessionAnswer,
        sessionWhy,
        rateAgain,
        rateHard,
        rateGood,
        rateEasy,
        sessionCorrect,
        sessionIncorrect,
        sessionShowLesson,
        sessionContinueButton,
        sessionLessonRead,
        sessionBackToCards,
        sessionComplete,
        sessionLoadFailed,
        sessionRetry,
        blockerTitle,
        blockerIntro,
        blockerPrivacy,
        blockerSetupTitle,
        blockerSetupStep1,
        blockerSetupStep2,
        blockerSetupLaivavedys,
        blockerAppInfo,
        blockerTurnOn,
        gateLockedSession,
        gateLockedRedo,
        gateNoContent,
        gateOpen,
        gateOutOfTime,
        gateTowardNext,
        gateEmergency,
        gateEmergenciesLeft,
        gateNextEmergency,
        gateEarnMoreTime,
        gateRedoPrefix,
        gateRedoSuffix,
        gateOpenSession,
        gateEmergencyButton,
        gateClose,
        gateIsLocked,
        gateBlockedApps,
        gateOneMinuteLeft,
        gateLeft,
        practiceTitle,
        redoTitle,
        practiceNothingLeft,
        redoNothingLeft,
        inboxTitle,
        inboxRefresh,
        inboxTryAgain,
        inboxApprove,
        inboxArchive,
        inboxBack,
        inboxOpen,
        inboxDigest,
        inboxAddedByHand,
        inboxRelevance,
        inboxCards,
        inboxCorrectOption,
        inboxNoDrafts,
        inboxEmpty,
        inboxWaitingOne,
        inboxWaitingMany,
        inboxNotConfigured,
        inboxUnauthorized,
        inboxOffline,
        inboxActionOffline,
        inboxServerError,
        inboxBadResponse,
        inboxAlreadyHandled,
        inboxDismiss,
        inboxReadDraft,
        videoWatchedPercent,
        videoWatchedDone,
        videoMarkWatched,
        videoUnavailable,
        videoUnavailableReasonBadUrl,
        videoUnavailableReasonBadClip,
        videoUnavailableReasonTimeout,
        videoUnavailableReasonOffline,
        videoUnavailableReasonBadRequest,
        videoUnavailableReasonPlayerError,
        videoUnavailableReasonNotFound,
        videoUnavailableReasonEmbedBlocked,
        videoUnavailableReasonNotSupported,
        videoContinueWithout,
        videoTooSmall,
        imageNotLoaded,
        imageUnavailableOffline,
        imageFailedBlocked,
        imageFailedStatus,
        imageFailedNotImage,
        imageFailedTooLarge,
        imageFailedRedirects,
        imageLoading,
        imageOpenViewer,
        imageCloseViewer,
        imageZoomHint,
        explainHint,
        explainSpeak,
        explainStopListening,
        explainListening,
        explainCheck,
        explainGrading,
        explainRateMyself,
        explainFeedback,
        explainMissing,
        explainGradeUnavailable,
        explainTypeOnly,
        explainYourAnswer,
        shareSent,
        shareAlreadyQueued,
        shareSavedOffline,
        shareSavedNoSettings,
        shareSavedUnauthorized,
        shareRejected,
        shareNoLink,
        shareQueueFull,
        sharePending,
        shareRejectedCount,
        shareDailyLimit,
    )
}
