package lt.ekdev.learnunlock.domain.media

import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.LessonType

private const val MAX_URL_LENGTH = 2048

/**
 * Which image URLs the phone may fetch (FR-23, `add-rich-media` design §3). Name-based
 * only: a public name that resolves to a LAN or tailnet address is not caught (accepted:
 * only Edgar's token creates image lessons; no credentials are sent).
 */
object ImagePolicy {

    /** Names (and their subdomains) that only exist on a LAN, the tailnet or the device. */
    private val PRIVATE_NAMES = listOf("localhost", "ts.net", "local", "internal", "lan", "home.arpa")

    /**
     * `https` only; no user info, no port but 443, at most 2048 characters, no whitespace,
     * control or bidirectional characters; the host, lowercased and without one trailing
     * dot, has at least two LDH labels (not starting or ending with a hyphen), a last label
     * with a letter (no IPv4 form; bracketed IPv6 fails LDH), and is not `localhost` or a
     * name ending in `.ts.net`, `.local`, `.internal`, `.lan`, `.home.arpa` or `.localhost`.
     */
    fun check(url: String): Boolean {
        if (url.length > MAX_URL_LENGTH) return false
        if (url.any { it.isWhitespace() || isHidden(it) }) return false
        if (!url.startsWith("https://", ignoreCase = true)) return false
        val rest = url.substring(8)
        val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.any { it == '@' || it == '\\' || it == '[' || it == ']' }) return false
        val hostPart = authority.substringBefore(':')
        if (':' in authority && authority.substringAfter(':') != "443") return false
        var host = hostPart.lowercase()
        if (host.endsWith(".")) host = host.dropLast(1)
        if (PRIVATE_NAMES.any { host == it || host.endsWith(".$it") }) return false
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { !isLdhLabel(it) }) return false
        return labels.last().any { it in 'a'..'z' }
    }

    /** Only an `active` `image` lesson whose URL passes [check] loads its image. */
    fun mayLoad(type: String, status: LessonStatus, mediaUrl: String?): Boolean =
        type == LessonType.IMAGE && status == LessonStatus.ACTIVE && mediaUrl != null && check(mediaUrl)

    private fun isLdhLabel(label: String): Boolean =
        label.length in 1..63 && label.first() != '-' && label.last() != '-' &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

    private fun isHidden(c: Char): Boolean =
        c.isISOControl() || c.isSurrogate() || c.category == CharCategory.FORMAT ||
            c.code == 0x200E || c.code == 0x200F || c.code in 0x202A..0x202E || c.code in 0x2066..0x2069
}

/** The smallest power of two that brings the longer side of a [width] × [height] image to at most [maxSide]. */
fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
    val longer = maxOf(width, height).toLong()
    var size = 1
    while (longer > maxSide.toLong() * size && size < (1 shl 30)) size *= 2
    return size
}
