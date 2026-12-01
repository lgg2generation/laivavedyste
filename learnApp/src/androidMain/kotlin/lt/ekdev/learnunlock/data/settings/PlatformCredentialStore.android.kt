package lt.ekdev.learnunlock.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ekdev.learnunlock.domain.settings.Credentials

/**
 * The token is encrypted with a non-exportable AES-256-GCM key in the Android Keystore
 * (alias [KEY_ALIAS]); the ciphertext, its IV and the plain URL live in private
 * SharedPreferences [PREFS] (FR-19, design §5). `allowBackup="false"` keeps them out of
 * backups up to Android 11; `res/xml/data_extraction_rules.xml` excludes the file from
 * cloud backup and device-to-device transfer on Android 12+.
 *
 * A token that cannot be decrypted (key invalidated, prefs from elsewhere) is cleared, the
 * key alias deleted, and [load] returns null. A failed [save] deletes the alias and retries
 * once with a new key; if that fails too it throws [CredentialStorageException]. Nothing
 * here logs, and no exception text leaves this class.
 */
actual class PlatformCredentialStore(context: Context) : CredentialStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override suspend fun load(): Credentials? = withContext(Dispatchers.IO) {
        val url = prefs.getString(KEY_URL, null)
        val cipherText = prefs.getString(KEY_TOKEN, null)
        val iv = prefs.getString(KEY_IV, null)
        if (url == null || cipherText == null || iv == null) {
            if (url != null || cipherText != null || iv != null) clearNow()
            return@withContext null
        }
        val token = try {
            val key = existingKey() ?: throw GeneralSecurityException()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, Base64.decode(iv, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP)).decodeToString()
        } catch (e: Exception) { // GeneralSecurityException, ProviderException, bad Base64: never logged
            null
        }
        if (token == null) {
            clearNow()
            deleteKeyQuietly()
            null
        } else {
            Credentials(url, token)
        }
    }

    override suspend fun save(credentials: Credentials): Unit = withContext(Dispatchers.IO) {
        val (cipherText, iv) = try {
            encrypt(credentials.token)
        } catch (e: GeneralSecurityException) {
            retryWithNewKey(credentials.token)
        } catch (e: ProviderException) {
            retryWithNewKey(credentials.token)
        }
        val written = prefs.edit()
            .putString(KEY_URL, credentials.url)
            .putString(KEY_TOKEN, Base64.encodeToString(cipherText, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .commit()
        if (!written) throw CredentialStorageException()
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { clearNow() }

    private fun retryWithNewKey(token: String): Pair<ByteArray, ByteArray> {
        deleteKeyQuietly()
        return try {
            encrypt(token)
        } catch (e: GeneralSecurityException) {
            throw CredentialStorageException()
        } catch (e: ProviderException) {
            throw CredentialStorageException()
        }
    }

    private fun encrypt(token: String): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
        return cipher.doFinal(token.encodeToByteArray()) to cipher.iv
    }

    private fun clearNow() {
        prefs.edit().remove(KEY_URL).remove(KEY_TOKEN).remove(KEY_IV).commit()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? =
        (keyStore().getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun deleteKeyQuietly() {
        try {
            keyStore().deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            // Nothing to delete or the Keystore is unavailable; the next save creates a key.
        }
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "learnunlock_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val PREFS = "learnunlock_backend" // also named in res/xml/data_extraction_rules.xml
        const val KEY_URL = "url"
        const val KEY_TOKEN = "token_ct"
        const val KEY_IV = "token_iv"
    }
}
