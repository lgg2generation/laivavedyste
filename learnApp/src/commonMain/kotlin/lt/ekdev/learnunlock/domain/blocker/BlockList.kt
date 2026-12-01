package lt.ekdev.learnunlock.domain.blocker

/** What the blocker does with the window in front (FR-09). */
sealed interface Decision {
    /** Not a target: leave it alone and stop tracking. */
    data object Allow : Decision

    /** A blocked app or site, allowed while the gate is `OPEN`; its time is charged. */
    data class Count(val label: String) : Decision

    /** Allowed during an emergency unlock: tracked (so it closes when the unlock ends), not charged. */
    data class Free(val label: String) : Decision

    /** Close it and show the block screen. */
    data class Block(val label: String) : Decision
}

/**
 * The blocked apps and sites as data, and the decision for one window (FR-09). Copied from
 * Laivavedys's `BlockerService` (ADR-0001) plus TikTok, X and Reddit. Only packages in
 * [BLOCKED_APPS] and the address bars of [BROWSERS] can ever be blocked; [NEVER_BLOCK] is
 * checked first anyway, as a guard against a future list edit.
 */
object BlockList {

    val BLOCKED_APPS: Map<String, String> = mapOf(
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

    /** Blocked when the address-bar host is the domain or a subdomain of it. */
    val BLOCKED_SITES: Map<String, String> = mapOf(
        "instagram.com" to "Instagram",
        "facebook.com" to "Facebook",
        "fb.com" to "Facebook",
        "linkedin.com" to "LinkedIn",
        "youtube.com" to "YouTube",
        "youtu.be" to "YouTube",
        "tiktok.com" to "TikTok",
        "x.com" to "X",
        "twitter.com" to "X",
        "reddit.com" to "Reddit",
        "redd.it" to "Reddit",
    )

    /** Browsers whose address bar is read, with the view ids of that bar. No other browser is read. */
    val BROWSERS: Map<String, List<String>> = mapOf(
        "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
        "com.sec.android.app.sbrowser" to listOf(
            "com.sec.android.app.sbrowser:id/location_bar_edit_text",
            "com.sec.android.app.sbrowser:id/sbrowser_url_bar",
        ),
    )

    /** Windows that sit on top of an app without the user leaving it. */
    val OVERLAY_PACKAGES: Set<String> = setOf(
        "com.android.systemui",
        "com.samsung.android.honeyboard",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.app.cocktailbarservice",
    )

    /** Phone, in-call, SMS, messaging, maps, settings and own apps: never blocked (FR-09). */
    val NEVER_BLOCK: Set<String> = setOf(
        // Phone, dialer and in-call
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.incallui",
        "com.samsung.android.incallui",
        "com.android.phone",
        "com.android.server.telecom",
        "com.google.android.contacts",
        "com.samsung.android.app.contacts",
        // SMS and messaging
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.facebook.orca",
        "com.facebook.mlite",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        // Maps and navigation
        "com.google.android.apps.maps",
        "com.waze",
        // System
        "com.android.settings",
        "com.android.systemui",
        // Own apps
        "lt.ekdev.learnunlock",
        "lt.laivavedys.testai",
    )

    /**
     * The blocked site's label for an address-bar [text], or null. The host is the text
     * trimmed and lowercased, without scheme, cut at the first `/`, `?` or `#`, without user
     * info (up to the last `@`), cut at `:` and without a trailing dot. A search or a query
     * that mentions a domain is not a host match.
     */
    fun siteOf(text: String?): String? {
        if (text == null) return null
        var host = text.trim().lowercase()
        val scheme = host.indexOf("://")
        if (scheme >= 0) host = host.substring(scheme + 3)
        host = host.takeWhile { it != '/' && it != '?' && it != '#' }
        host = host.substringAfterLast('@')
        host = host.substringBefore(':').removeSuffix(".")
        if (host.isEmpty()) return null
        return BLOCKED_SITES.entries.firstOrNull { (domain, _) -> host == domain || host.endsWith(".$domain") }?.value
    }

    /** The decision for package [pkg] in front, with [addressBarText] when it is one of [BROWSERS]. */
    fun decide(pkg: String, addressBarText: String?, status: GateStatus): Decision {
        if (pkg in NEVER_BLOCK) return Decision.Allow
        val label = BLOCKED_APPS[pkg] ?: if (pkg in BROWSERS) siteOf(addressBarText) else null
        return if (label == null) Decision.Allow else decideTarget(label, status)
    }

    /**
     * A blocked app that is still visible although another app is in front (picture in
     * picture, split screen): the first of [visiblePackages] (packages of the windows on
     * screen, no content) that is in [BLOCKED_APPS] and not in [NEVER_BLOCK], or null. The
     * service keeps tracking it, charging its time while open and closing it when the gate
     * no longer allows it.
     */
    fun visibleBlockedApp(visiblePackages: Collection<String>): String? =
        visiblePackages.firstOrNull { it in BLOCKED_APPS && it !in NEVER_BLOCK }

    /**
     * The decision for a target already found by [decide] (the service re-decides it on
     * every tick, without reading the window again): `Free` during an emergency, `Count`
     * while open, else `Block`.
     */
    fun decideTarget(label: String, status: GateStatus): Decision = when (status.state) {
        GateState.EMERGENCY -> Decision.Free(label)
        GateState.OPEN -> Decision.Count(label)
        else -> Decision.Block(label)
    }
}
