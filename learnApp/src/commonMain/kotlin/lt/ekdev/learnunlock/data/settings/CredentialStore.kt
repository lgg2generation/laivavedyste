package lt.ekdev.learnunlock.data.settings

import lt.ekdev.learnunlock.domain.settings.Credentials

/**
 * Keeps the backend URL and device token (FR-19). [load] returns null when nothing is
 * stored or the stored token cannot be decrypted (the entry is then cleared, so the app
 * asks for settings again). Implementations never log the token.
 */
interface CredentialStore {
    suspend fun load(): Credentials?

    /** @throws CredentialStorageException when the credentials could not be stored. */
    suspend fun save(credentials: Credentials)

    suspend fun clear()
}

/** Storing credentials failed. Carries no message, so no key or token detail can leak. */
class CredentialStorageException : Exception()

/** The platform's store: Android Keystore encryption; in memory on iOS until iOS ships. */
expect class PlatformCredentialStore : CredentialStore
