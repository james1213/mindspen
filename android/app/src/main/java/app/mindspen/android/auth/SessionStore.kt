package app.mindspen.android.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import app.mindspen.android.api.TokenResponse
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Session(
    val serverUrl: String,
    val userId: String,
    val email: String,
    val displayName: String,
    val inboxNotebookId: String,
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    /** admin / member — administrator może tworzyć zaproszenia; null = jeszcze nieznana (sesja sprzed 0.3). */
    val role: String? = null,
)

/** Szyfrowanie tokenów przed zapisem na dysk. */
interface TokenCipher {
    fun encrypt(plain: String): String
    fun decrypt(encrypted: String): String?
}

/** Klucz AES w Android Keystore — nie da się go wyciągnąć z telefonu. */
class KeystoreCipher(private val alias: String = "mindspen_tokens") : TokenCipher {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    override fun decrypt(encrypted: String): String? = runCatching {
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }.getOrNull()
}

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "session")

/** Zalogowany użytkownik i tokeny (zaszyfrowane) w DataStore. */
class SessionStore(context: Context, private val cipher: TokenCipher) {

    private object Keys {
        val server = stringPreferencesKey("serverUrl")
        val userId = stringPreferencesKey("userId")
        val email = stringPreferencesKey("email")
        val displayName = stringPreferencesKey("displayName")
        val inbox = stringPreferencesKey("inboxNotebookId")
        val sessionId = stringPreferencesKey("sessionId")
        val access = stringPreferencesKey("accessToken")
        val refresh = stringPreferencesKey("refreshToken")
        val lastServer = stringPreferencesKey("lastServerUrl")
        val role = stringPreferencesKey("role")
    }

    private val store = context.sessionDataStore
    private val _session = MutableStateFlow(runBlocking { load() })
    val session: StateFlow<Session?> = _session

    fun current(): Session? = _session.value

    /** Ostatnio używany adres serwera (podpowiedź na ekranie logowania). */
    suspend fun lastServerUrl(): String? = store.data.first()[Keys.lastServer]

    private suspend fun load(): Session? {
        val p = store.data.first()
        return Session(
            serverUrl = p[Keys.server] ?: return null,
            userId = p[Keys.userId] ?: return null,
            email = p[Keys.email] ?: "",
            displayName = p[Keys.displayName] ?: "",
            inboxNotebookId = p[Keys.inbox] ?: return null,
            sessionId = p[Keys.sessionId] ?: "",
            accessToken = p[Keys.access]?.let(cipher::decrypt) ?: return null,
            refreshToken = p[Keys.refresh]?.let(cipher::decrypt) ?: return null,
            role = p[Keys.role],
        )
    }

    suspend fun signIn(serverUrl: String, t: TokenResponse) {
        val s = Session(serverUrl.trimEnd('/'), t.user.id, t.user.email, t.user.displayName, t.user.inboxNotebookId,
            t.sessionId, t.accessToken, t.refreshToken ?: error("Brak refresh tokenu w odpowiedzi"), t.user.role)
        save(s)
    }

    suspend fun updateTokens(t: TokenResponse) {
        val s = current() ?: return
        save(s.copy(accessToken = t.accessToken, refreshToken = t.refreshToken ?: s.refreshToken,
            displayName = t.user.displayName, role = t.user.role))
    }

    /** Rola i imię z profilu (GET /me) — dla sesji zapisanych przed wersją 0.3. */
    suspend fun updateProfile(role: String, displayName: String) {
        val s = current() ?: return
        save(s.copy(role = role, displayName = displayName))
    }

    private suspend fun save(s: Session) {
        store.edit { p ->
            p[Keys.server] = s.serverUrl
            p[Keys.lastServer] = s.serverUrl
            p[Keys.userId] = s.userId
            p[Keys.email] = s.email
            p[Keys.displayName] = s.displayName
            p[Keys.inbox] = s.inboxNotebookId
            p[Keys.sessionId] = s.sessionId
            p[Keys.access] = cipher.encrypt(s.accessToken)
            p[Keys.refresh] = cipher.encrypt(s.refreshToken)
            s.role?.let { p[Keys.role] = it }
        }
        _session.value = s
    }

    suspend fun clear() {
        store.edit { p ->
            listOf(Keys.server, Keys.userId, Keys.email, Keys.displayName, Keys.inbox, Keys.sessionId, Keys.access, Keys.refresh, Keys.role)
                .forEach { p.remove(it) }
        }
        _session.value = null
    }
}
