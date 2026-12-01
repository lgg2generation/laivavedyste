package lt.ekdev.learnunlock.domain.media

import lt.ekdev.learnunlock.domain.markdown.isOpenableLink

enum class NavDecision { OPEN_EXTERNALLY, BLOCK }

/**
 * A main-frame navigation away from the player page (FR-16): an `http`/`https` URL with a
 * host and no whitespace, control or bidirectional characters opens outside the app (the
 * same rule as lesson links, FR-18); everything else (`intent:`, `javascript:`, `file:`,
 * `data:`, `market:` ...) is blocked. The page itself never navigates.
 */
fun playerNavigation(url: String): NavDecision =
    if (isOpenableLink(url)) NavDecision.OPEN_EXTERNALLY else NavDecision.BLOCK
