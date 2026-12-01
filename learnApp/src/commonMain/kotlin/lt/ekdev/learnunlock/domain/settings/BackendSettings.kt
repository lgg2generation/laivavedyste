package lt.ekdev.learnunlock.domain.settings

import lt.ekdev.learnunlock.text.Strings

/**
 * The backend address and this device's bearer token (FR-19). [toString] never prints the
 * token, so a log line or an error message built from it cannot leak it.
 */
class Credentials(val url: String, val token: String) {
    override fun equals(other: Any?): Boolean =
        other is Credentials && other.url == url && other.token == token

    override fun hashCode(): Int = 31 * url.hashCode() + token.hashCode()

    override fun toString(): String = "Credentials(url=$url, token=***)"
}

enum class SettingsField { URL, TOKEN }

/** Outcome of [BackendSettings.validate]: the normalised URL, or an error message per field. */
data class SettingsValidation(val normalizedUrl: String?, val errors: Map<SettingsField, String>) {
    val isValid: Boolean get() = errors.isEmpty()

    // Never print the input token; field names and Strings messages only.
    override fun toString(): String = "SettingsValidation(url=$normalizedUrl, errors=$errors)"
}

/**
 * Rules for the settings screen (FR-19, `add-app-sync` design §5).
 *
 * URL: `https://<host>[:port]`, or `http://` only to a `*.ts.net` (Tailscale MagicDNS)
 * subdomain. The host is lowercased and one trailing `.` dropped first, as Android's
 * network security config compares hosts, so the check and the config agree. No user
 * info, path, query or fragment; a trailing `/` is dropped.
 *
 * Token: 20–512 characters of `A–Z a–z 0–9 _ -` (`secrets.token_urlsafe`), so it is
 * always a valid header value.
 */
object BackendSettings {

    private val URL_SHAPE = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(.*)$")
    private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")
    private val PORT = Regex("^[0-9]{1,5}$")
    private val TOKEN = Regex("^[A-Za-z0-9_-]{20,512}$")
    const val TAILNET_SUFFIX = ".ts.net"

    fun validate(url: String, token: String): SettingsValidation {
        val errors = mutableMapOf<SettingsField, String>()
        val normalized = normalizeUrl(url)
        if (normalized == null) errors[SettingsField.URL] = Strings.settingsUrlInvalid
        if (!TOKEN.matches(token)) errors[SettingsField.TOKEN] = Strings.settingsTokenInvalid
        return SettingsValidation(normalized, errors)
    }

    /** The URL in its stored form, or null when it breaks a rule above. */
    fun normalizeUrl(url: String): String? {
        val match = URL_SHAPE.matchEntire(url.trim()) ?: return null
        val scheme = match.groupValues[1].lowercase()
        val authority = match.groupValues[2]
        val rest = match.groupValues[3]
        if (rest != "" && rest != "/") return null
        if ('@' in authority || authority.startsWith("[")) return null
        val colon = authority.lastIndexOf(':')
        val rawHost = if (colon >= 0) authority.substring(0, colon) else authority
        val port = if (colon >= 0) authority.substring(colon + 1) else null
        if (port != null && (!PORT.matches(port) || port.toInt() !in 1..65535)) return null
        val host = rawHost.lowercase().removeSuffix(".")
        if (!HOST.matches(host)) return null
        when (scheme) {
            "https" -> Unit
            "http" -> if (!host.endsWith(TAILNET_SUFFIX)) return null
            else -> return null
        }
        return "$scheme://$host" + (port?.let { ":${it.toInt()}" } ?: "")
    }
}
