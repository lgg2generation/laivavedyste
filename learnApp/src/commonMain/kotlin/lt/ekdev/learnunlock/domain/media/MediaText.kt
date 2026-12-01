package lt.ekdev.learnunlock.domain.media

import lt.ekdev.learnunlock.text.Strings

/** "Watched of the clip (80% needed): 42%" under the player (FR-16). */
fun videoProgressLine(percent: Int): String = Strings.videoWatchedPercent + " " + percent.coerceIn(0, 100) + "%"

/** The reason line of the unavailable fallback. */
fun unavailableText(reason: UnavailableReason): String = when (reason) {
    UnavailableReason.BAD_URL -> Strings.videoUnavailableReasonBadUrl
    UnavailableReason.BAD_CLIP -> Strings.videoUnavailableReasonBadClip
    UnavailableReason.TOO_SMALL -> Strings.videoTooSmall
    UnavailableReason.TIMEOUT -> Strings.videoUnavailableReasonTimeout
    UnavailableReason.OFFLINE -> Strings.videoUnavailableReasonOffline
    UnavailableReason.BAD_REQUEST -> Strings.videoUnavailableReasonBadRequest
    UnavailableReason.PLAYER_ERROR -> Strings.videoUnavailableReasonPlayerError
    UnavailableReason.NOT_FOUND -> Strings.videoUnavailableReasonNotFound
    UnavailableReason.EMBED_BLOCKED -> Strings.videoUnavailableReasonEmbedBlocked
    UnavailableReason.NOT_SUPPORTED -> Strings.videoUnavailableReasonNotSupported
}
