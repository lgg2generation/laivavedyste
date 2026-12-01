package lt.ekdev.learnunlock.domain.settings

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
