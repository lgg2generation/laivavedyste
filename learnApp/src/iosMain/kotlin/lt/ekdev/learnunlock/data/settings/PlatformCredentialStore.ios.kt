package lt.ekdev.learnunlock.data.settings

import lt.ekdev.learnunlock.domain.settings.Credentials

/** In memory only (not persisted) until iOS ships; the Keychain comes then (FR-19). */
actual class PlatformCredentialStore : CredentialStore {
    private var stored: Credentials? = null

    override suspend fun load(): Credentials? = stored

    override suspend fun save(credentials: Credentials) {
        stored = credentials
    }

    override suspend fun clear() {
        stored = null
    }
}
