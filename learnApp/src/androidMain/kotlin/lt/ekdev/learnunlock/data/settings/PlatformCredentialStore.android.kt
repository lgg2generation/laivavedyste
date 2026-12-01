package lt.ekdev.learnunlock.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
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
 * SharedPreferences (FR-19, design §5). `allowBackup="false"` keeps them off backups.
 * A token that cannot be decrypted (key invalidated, prefs from elsewhere) is cleared
 * and [load] returns null. Nothing here logs.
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
            val key = existingKey() ?: throw IllegalStateException("no key")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, Base64.decode(iv, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP)).decodeToString()
        } catch (e: Exception) { // GeneralSecurityException, bad Base64, missing key: never logged
            null
        }
        if (token == null) {
            clearNow()
            null
        } else {
            Credentials(url, token)
        }
    }

    override suspend fun save(credentials: Credentials): Unit = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
        val cipherText = cipher.doFinal(credentials.token.encodeToByteArray())
        prefs.edit()
            .putString(KEY_URL, credentials.url)
            .putString(KEY_TOKEN, Base64.encodeToString(cipherText, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .commit()
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { clearNow() }

    private fun clearNow() {
        prefs.edit().remove(KEY_URL).remove(KEY_TOKEN).remove(KEY_IV).commit()
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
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
        const val PREFS = "learnunlock_backend"
        const val KEY_URL = "url"
        const val KEY_TOKEN = "token_ct"
        const val KEY_IV = "token_iv"
    }
}
