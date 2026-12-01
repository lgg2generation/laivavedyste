package lt.ekdev.learnunlock.domain.inbox

/**
 * Model-written plain text (titles, reasons, card text) made safe to show (FR-22, SEC-01).
 * Walks by code point and writes as `\uXXXX` (one escape per UTF-16 unit) every control
 * (Cc) and format (Cf) character — bidirectional controls, zero-width characters, the
 * supplementary-plane format characters and tags — the Hangul fillers and every unpaired
 * surrogate. Every other character is kept, emoji included. `\n` and `\t` are kept;
 * `\r\n` and `\r` become `\n`. URLs shown as text use the stricter `visibleTarget` instead.
 */
fun safePlainText(text: String): String {
    val s = text.replace("\r\n", "\n").replace('\r', '\n')
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            val low = s[i + 1]
            val codePoint = 0x10000 + ((c.code - 0xD800) shl 10) + (low.code - 0xDC00)
            if (isSupplementaryFormat(codePoint)) {
                out.escape(c)
                out.escape(low)
            } else {
                out.append(c).append(low)
            }
            i += 2
            continue
        }
        when {
            c == '\n' || c == '\t' -> out.append(c)
            c.isSurrogate() || isHiddenBmp(c) -> out.escape(c)
            else -> out.append(c)
        }
        i++
    }
    return out.toString()
}

private fun StringBuilder.escape(c: Char) {
    append("\\u").append(c.code.toString(16).uppercase().padStart(4, '0'))
}

private fun isHiddenBmp(c: Char): Boolean {
    if (c.category == CharCategory.CONTROL || c.category == CharCategory.FORMAT) return true
    val code = c.code
    return code <= 0x1F || code in 0x7F..0x9F || code == 0x061C ||
        code in 0x200B..0x200F || code in 0x202A..0x202E || code in 0x2060..0x2064 || code in 0x2066..0x206F ||
        code == 0xFEFF || code in 0xFFF9..0xFFFB ||
        code == 0x115F || code == 0x1160 || code == 0x3164 || code == 0xFFA0 // Hangul fillers
}

// Kotlin common's CharCategory sees single UTF-16 units only, so the format characters
// outside the Basic Multilingual Plane are listed here.
private fun isSupplementaryFormat(cp: Int): Boolean =
    cp == 0x110BD || cp == 0x110CD || cp in 0x13430..0x1343F || cp in 0x1BCA0..0x1BCA3 ||
        cp in 0x1D173..0x1D17A || cp in 0xE0000..0xE007F
