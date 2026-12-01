package lt.ekdev.learnunlock.domain.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import lt.ekdev.learnunlock.text.Strings

/** FR-19: backend URL and token rules of the settings screen. */
class BackendSettingsTest {

    // 43 characters, as `secrets.token_urlsafe(32)` produces.
    private val token = "Zq3_x-9KpL2mN8vR4tY6wB1cD5fG7hJ0kS2aE4uI6oP"

    @Test
    fun fr19_backendUrlAndTokenValidation() {
        assertEquals(43, token.length)
        val valid = mapOf(
            "https://learn.example.org" to "https://learn.example.org",
            "http://minipc.tail1234.ts.net:8000/" to "http://minipc.tail1234.ts.net:8000",
            "http://MiniPC.Tail1234.TS.NET.:8000" to "http://minipc.tail1234.ts.net:8000",
        )
        for ((url, normalized) in valid) {
            val result = BackendSettings.validate(url, token)
            assertTrue(result.isValid, "$url: ${result.errors}")
            assertEquals(normalized, result.normalizedUrl)
        }

        val badUrls = listOf(
            "http://100.101.102.103:8000",
            "http://example.org",
            "http://ts.net",
            "http://evil-ts.net",
            "ftp://minipc.tail1234.ts.net",
            "https://user@host.ts.net",
            "https://host.ts.net/api?x=1",
            "https://host.ts.net/api",
            "https://host.ts.net#x",
            "https://host.ts.net:0",
            "https://host.ts.net:70000",
            "",
        )
        for (url in badUrls) {
            val result = BackendSettings.validate(url, token)
            assertEquals(mapOf(SettingsField.URL to Strings.settingsUrlInvalid), result.errors, "url '$url'")
        }

        for (bad in listOf(token.take(19), "abcdefghij klmnopqrstuvwxyz", "a".repeat(513))) {
            val result = BackendSettings.validate("https://learn.example.org", bad)
            assertEquals(mapOf(SettingsField.TOKEN to Strings.settingsTokenInvalid), result.errors)
        }
        assertTrue(BackendSettings.validate("https://learn.example.org", "a".repeat(20)).isValid)
        assertTrue(BackendSettings.validate("https://learn.example.org", "a".repeat(512)).isValid)
    }

    @Test
    fun fr19_tokenNeverAppearsInCredentialsText() {
        val creds = Credentials("http://minipc.tail1234.ts.net:8000", token)

        assertFalse(token in creds.toString())
        assertFalse(token in BackendSettings.validate("http://x.ts.net", token).toString())
        assertEquals("Credentials(url=http://minipc.tail1234.ts.net:8000, token=***)", creds.toString())
    }
}
