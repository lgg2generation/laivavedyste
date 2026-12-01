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
    const val todaySessionPlaceholder = "Your lessons and review cards will appear here."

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

    val all: List<String> = listOf(
        appTitle,
        greetingMorning,
        greetingAfternoon,
        greetingEvening,
        todaySessionTitle,
        todaySessionPlaceholder,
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
    )
}
