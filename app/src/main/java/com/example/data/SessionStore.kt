package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.network.UserResponse
import java.security.KeyStore
import timber.log.Timber
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val Context.sessionDataStore by preferencesDataStore(name = "skip_session")

private val KEY_TOKEN = stringPreferencesKey("token")
private val KEY_REFRESH_TOKEN = stringPreferencesKey("refreshToken")
private val KEY_USER_ID = stringPreferencesKey("userId")
private val KEY_NAME = stringPreferencesKey("name")
private val KEY_EMAIL = stringPreferencesKey("email")
private val KEY_CREATED_AT = stringPreferencesKey("createdAt")
private val KEY_USERNAME = stringPreferencesKey("username")

data class StoredSession(val token: String, val refreshToken: String, val user: UserResponse)

/**
 * AES-GCM with a key held in the Android Keystore, so the tokens on disk are
 * useless without this device. Both directions return null on failure: losing the
 * key costs the user a sign-in, which beats crashing.
 */
private object TokenCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "skip_session"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    @Synchronized
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    } catch (e: Exception) {
        Timber.tag("SessionStore").w(e, "Could not encrypt the session; it won't be saved")
        null
    }

    fun decrypt(stored: String): String? = try {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        }
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    } catch (e: Exception) {
        null
    }
}

/**
 * Persists the signed-in session so the app survives a restart. Tokens are
 * encrypted, and the file is excluded from backups (see res/xml).
 */
object SessionStore {

    suspend fun save(context: Context, token: String, refreshToken: String, user: UserResponse) {
        val (access, refresh) = encryptPair(token, refreshToken) ?: return
        context.sessionDataStore.edit { prefs ->
            prefs[KEY_TOKEN] = access
            prefs[KEY_REFRESH_TOKEN] = refresh
            prefs[KEY_USER_ID] = user.userId
            prefs[KEY_NAME] = user.name
            prefs[KEY_EMAIL] = user.email
            prefs[KEY_CREATED_AT] = user.createdAt
            prefs[KEY_USERNAME] = user.username
        }
    }

    /** Updates just the token pair, after a silent refresh. */
    suspend fun saveTokens(context: Context, token: String, refreshToken: String) {
        val (access, refresh) = encryptPair(token, refreshToken) ?: return
        context.sessionDataStore.edit { prefs ->
            prefs[KEY_TOKEN] = access
            prefs[KEY_REFRESH_TOKEN] = refresh
        }
    }

    private suspend fun encryptPair(token: String, refreshToken: String): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val access = TokenCipher.encrypt(token) ?: return@withContext null
            val refresh = TokenCipher.encrypt(refreshToken) ?: return@withContext null
            access to refresh
        }

    suspend fun load(context: Context): StoredSession? {
        val prefs = context.sessionDataStore.data.first()
        val storedToken = prefs[KEY_TOKEN] ?: return null
        val storedRefresh = prefs[KEY_REFRESH_TOKEN] ?: return null
        val userId = prefs[KEY_USER_ID] ?: return null
        val name = prefs[KEY_NAME] ?: return null
        val email = prefs[KEY_EMAIL] ?: return null
        val createdAt = prefs[KEY_CREATED_AT] ?: return null
        val (token, refreshToken) = withContext(Dispatchers.IO) {
            TokenCipher.decrypt(storedToken) to TokenCipher.decrypt(storedRefresh)
        }
        if (token == null || refreshToken == null) {
            // Unreadable: key lost, or plaintext left by a version before encryption.
            clear(context)
            return null
        }
        return StoredSession(token, refreshToken, UserResponse(userId, name, email, createdAt, prefs[KEY_USERNAME].orEmpty()))
    }

    suspend fun clear(context: Context) {
        context.sessionDataStore.edit { it.clear() }
    }
}
