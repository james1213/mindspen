package app.mindspen.android.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import app.mindspen.android.auth.SessionStore
import app.mindspen.android.core.AppJson
import app.mindspen.android.sync.SyncApi
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Błąd HTTP z polem `code` (Problem Details — api/README.md, rozdział 9). */
class ApiException(val status: Int, val code: String, message: String) : IOException(message)

/** Sesja zakończona (wylogowanie zdalne, kradzież tokenu, wygaśnięcie) — trzeba zalogować się ponownie. */
class SessionExpiredException : IOException("Sesja wygasła — zaloguj się ponownie")

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val displayName: String,
    val role: String,
    val inboxNotebookId: String,
    val createdAt: String,
)

@Serializable
data class MemberDto(val userId: String, val displayName: String, val email: String, val role: String)

@Serializable
data class InviteDto(
    val id: String,
    val email: String? = null,
    val createdAt: String,
    val expiresAt: String,
    val usedAt: String? = null,
    /** Kiedy serwer wysłał zaproszenie mailem. */
    val mailedAt: String? = null,
)

@Serializable
data class InviteCheck(val valid: Boolean, val email: String? = null, val confirmEmail: Boolean = false)

@Serializable
data class InviteCreated(val invite: InviteDto, val token: String, val url: String)

@Serializable
data class PasswordResetLink(val url: String, val expiresAt: String)

@Serializable
data class TokenResponse(
    val accessToken: String,
    val accessTokenExpiresAt: String,
    val refreshToken: String? = null,
    val refreshTokenExpiresAt: String,
    val sessionId: String,
    val user: UserDto,
)

/** Klient REST serwera. Odświeża access token przy 401 i powtarza żądanie raz. */
class ApiClient(private val http: OkHttpClient, private val session: SessionStore) : SyncApi {

    private val json = "application/json".toMediaType()
    private val octetStream = "application/octet-stream".toMediaType()
    /** Pliki do 100 MB przez wolną sieć komórkową — dłuższe limity czasu niż dla zwykłych zapytań. */
    private val blobHttp = http.newBuilder().readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES).build()
    private val refreshMutex = Mutex()

    private data class Raw(val status: Int, val body: String)

    // ------------------------------------------------------------------ logowanie

    /** Sesję zapisuje wołający (AppContainer.enter) — dopiero po wyczyszczeniu danych poprzedniej osoby. */
    suspend fun login(serverUrl: String, email: String, password: String, deviceName: String): TokenResponse {
        val body = JsonObject(
            mapOf(
                "email" to JsonPrimitive(email.trim()), "password" to JsonPrimitive(password),
                "client" to JsonPrimitive("android"), "deviceName" to JsonPrimitive(deviceName),
            ),
        )
        return tokenCall(serverUrl, "/auth/login", body)
    }

    suspend fun register(
        serverUrl: String, inviteToken: String, email: String, password: String, displayName: String, deviceName: String,
        emailCode: String?,
    ): TokenResponse {
        val body = JsonObject(
            mapOf(
                "inviteToken" to JsonPrimitive(inviteToken.trim()), "email" to JsonPrimitive(email.trim()),
                "password" to JsonPrimitive(password), "displayName" to JsonPrimitive(displayName.trim()),
                "client" to JsonPrimitive("android"), "deviceName" to JsonPrimitive(deviceName),
                "emailCode" to JsonPrimitive(emailCode),
            ),
        )
        return tokenCall(serverUrl, "/auth/register", body)
    }

    /** Czy zaproszenie jest ważne i czy przy zakładaniu konta trzeba podać kod z wiadomości. */
    suspend fun checkInvite(serverUrl: String, inviteToken: String): InviteCheck =
        AppJson.decodeFromString(InviteCheck.serializer(), publicCall(serverUrl, "GET", "/invites/check/${android.net.Uri.encode(inviteToken)}", null))

    /** Wysyła kod, który trzeba podać przy zakładaniu konta. */
    suspend fun sendEmailCode(serverUrl: String, inviteToken: String, email: String) {
        publicCall(serverUrl, "POST", "/auth/register/code",
            JsonObject(mapOf("inviteToken" to JsonPrimitive(inviteToken), "email" to JsonPrimitive(email.trim()))))
    }

    /** „Nie pamiętam hasła”: link na adres konta. Serwer nie zdradza, czy takie konto istnieje. */
    suspend fun requestPasswordReset(serverUrl: String, email: String) {
        publicCall(serverUrl, "POST", "/auth/password-reset/request", JsonObject(mapOf("email" to JsonPrimitive(email.trim()))))
    }

    /** Czy serwer wysyła pocztę; starszy serwer tego nie mówi, czyli nie. */
    suspend fun sendsMail(serverUrl: String): Boolean =
        AppJson.parseToJsonElement(publicCall(serverUrl, "GET", "/health", null)).jsonObject["mail"]?.jsonPrimitive?.booleanOrNull == true

    suspend fun logout() {
        try {
            authed("POST", "/auth/logout", null)
        } catch (_: IOException) {
            // wylogowujemy lokalnie także bez sieci
        }
        session.clear()
    }

    private suspend fun tokenCall(serverUrl: String, path: String, body: JsonObject): TokenResponse {
        return AppJson.decodeFromString(TokenResponse.serializer(), publicCall(serverUrl, "POST", path, body))
    }

    /** Zapytanie bez logowania; zwraca treść odpowiedzi. */
    private suspend fun publicCall(serverUrl: String, method: String, path: String, body: JsonObject?): String {
        val raw = execute(request(serverUrl, method, path, body, token = null))
        if (raw.status !in 200..299) throw problem(raw)
        return raw.body
    }

    // ------------------------------------------------------------------ synchronizacja

    override suspend fun push(changes: List<JsonObject>): List<JsonObject> {
        val response = authed("POST", "/sync/push", JsonObject(mapOf("changes" to JsonArray(changes))))
        return response["results"]!!.jsonArray.map { it.jsonObject }
    }

    override suspend fun changes(cursor: Long, notebookId: String?, countRemaining: Boolean): JsonObject {
        // noteSharing — ta wersja zna notatki udostępnione pojedynczo (rekordy noteMember)
        val query = "?noteSharing=true&cursor=$cursor" + (notebookId?.let { "&notebookId=$it" } ?: "") + (if (countRemaining) "&countRemaining=true" else "")
        return authed("GET", "/sync/changes$query", null)
    }

    // ------------------------------------------------------------------ hasło i konta

    /** Zmiana własnego hasła; kończy wszystkie inne sesje (urządzenia). */
    suspend fun changePassword(current: String, next: String) {
        authed("POST", "/me/password", JsonObject(mapOf("currentPassword" to JsonPrimitive(current), "newPassword" to JsonPrimitive(next))))
    }

    /** Wszystkie konta (administrator). */
    suspend fun users(): List<UserDto> =
        AppJson.decodeFromJsonElement(ListSerializer(UserDto.serializer()), authedElement("GET", "/users", null))

    /** Zakłada konto od ręki, bez zaproszenia i bez wysyłania poczty (administrator). */
    suspend fun createUser(displayName: String, email: String, password: String): UserDto =
        AppJson.decodeFromJsonElement(UserDto.serializer(), authed("POST", "/users", JsonObject(mapOf(
            "displayName" to JsonPrimitive(displayName.trim()), "email" to JsonPrimitive(email.trim()), "password" to JsonPrimitive(password),
        ))))

    /** Jednorazowy link do ustawienia nowego hasła bez podawania starego (administrator). */
    suspend fun createPasswordReset(userId: String): PasswordResetLink =
        AppJson.decodeFromJsonElement(PasswordResetLink.serializer(), authed("POST", "/users/$userId/password-reset", null))

    /**
     * Usuwa na serwerze wszystkie własne notatki i notatniki tej osoby (api/README.md, rozdział 3). Bez cofania.
     * Duża baza to kilka sekund pracy serwera, stąd dłuższy limit czasu niż dla zwykłych zapytań.
     */
    suspend fun eraseMyData(password: String) {
        val body = JsonObject(mapOf("password" to JsonPrimitive(password))).toString()
        blobCall { token, base -> Request.Builder().url("$base/me/erase").post(body.toRequestBody(json)).auth(token).build() }
            .use { if (!it.isSuccessful) throw problem(Raw(it.code, it.body.string())) }
    }

    /** Odświeża rolę i imię z profilu (GET /me). */
    suspend fun refreshProfile() {
        val user = AppJson.decodeFromJsonElement(UserDto.serializer(), authed("GET", "/me", null))
        session.updateProfile(user.role, user.displayName)
    }

    // ------------------------------------------------------------------ udostępnianie i zaproszenia

    suspend fun members(notebookId: String): List<MemberDto> =
        AppJson.decodeFromJsonElement(ListSerializer(MemberDto.serializer()), authedElement("GET", "/notebooks/$notebookId/members", null))

    suspend fun addMember(notebookId: String, email: String, role: String): MemberDto = AppJson.decodeFromJsonElement(
        MemberDto.serializer(),
        authed("POST", "/notebooks/$notebookId/members",
            JsonObject(mapOf("email" to JsonPrimitive(email.trim()), "role" to JsonPrimitive(role)))),
    )

    suspend fun changeMemberRole(notebookId: String, userId: String, role: String) {
        authed("PATCH", "/notebooks/$notebookId/members/$userId", JsonObject(mapOf("role" to JsonPrimitive(role))))
    }

    /** Usunięcie członka (właściciel) albo opuszczenie notatnika (sam członek). */
    suspend fun removeMember(notebookId: String, userId: String) {
        authed("DELETE", "/notebooks/$notebookId/members/$userId", null)
    }

    /** Osoby z dostępem do jednej notatki (właściciel pierwszy). */
    suspend fun noteMembers(noteId: String): List<MemberDto> =
        AppJson.decodeFromJsonElement(ListSerializer(MemberDto.serializer()), authedElement("GET", "/notes/$noteId/members", null))

    suspend fun addNoteMember(noteId: String, email: String, role: String) {
        authed("POST", "/notes/$noteId/members", JsonObject(mapOf("email" to JsonPrimitive(email.trim()), "role" to JsonPrimitive(role))))
    }

    suspend fun changeNoteMemberRole(noteId: String, userId: String, role: String) {
        authed("PATCH", "/notes/$noteId/members/$userId", JsonObject(mapOf("role" to JsonPrimitive(role))))
    }

    /** Odebranie dostępu (właściciel) albo rezygnacja z notatki (sama ta osoba). */
    suspend fun removeNoteMember(noteId: String, userId: String) {
        authed("DELETE", "/notes/$noteId/members/$userId", null)
    }

    suspend fun invites(): List<InviteDto> =
        AppJson.decodeFromJsonElement(ListSerializer(InviteDto.serializer()), authedElement("GET", "/invites", null))

    /** [sendMail] — serwer wysyła zaproszenie na [email]; jeśli się nie uda, `mailedAt` jest puste i zostaje link. */
    suspend fun createInvite(email: String?, sendMail: Boolean): InviteCreated = AppJson.decodeFromJsonElement(
        InviteCreated.serializer(),
        authed("POST", "/invites", JsonObject(mapOf(
            "email" to (email?.trim()?.takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it) } ?: JsonNull),
            "expiresInDays" to JsonPrimitive(14), "sendMail" to JsonPrimitive(sendMail),
        ))),
    )

    suspend fun cancelInvite(inviteId: String) {
        authed("DELETE", "/invites/$inviteId", null)
    }

    // ------------------------------------------------------------------ pliki (api/README.md, rozdział 7)

    override suspend fun hasBlob(sha256: String): Boolean {
        val code = blobCall { token, base -> Request.Builder().url("$base/blobs/$sha256").head().auth(token).build() }
            .use { it.code }
        return when (code) {
            in 200..299 -> true
            404 -> false
            else -> throw ApiException(code, "http_$code", "Błąd serwera ($code)")
        }
    }

    override suspend fun putBlob(sha256: String, file: File) {
        blobCall { token, base ->
            Request.Builder().url("$base/blobs/$sha256").put(file.asRequestBody(octetStream)).auth(token).build()
        }.use { if (!it.isSuccessful) throw problem(Raw(it.code, it.body.string())) }
    }

    /** Pobiera plik do [target] (przez plik tymczasowy — bez połówek przy zerwanym połączeniu). */
    suspend fun downloadBlob(sha256: String, target: File) {
        blobCall { token, base -> Request.Builder().url("$base/blobs/$sha256").get().auth(token).build() }.use { r ->
            if (!r.isSuccessful) throw problem(Raw(r.code, r.body.string()))
            withContext(Dispatchers.IO) {
                val tmp = File(target.parentFile, "${target.name}.part")
                tmp.outputStream().use { out -> r.body.byteStream().use { it.copyTo(out) } }
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    throw IOException("Nie udało się zapisać pliku")
                }
            }
        }
    }

    /** Żądanie z tokenem; po 401 odświeża token i ponawia raz. Wołający zamyka odpowiedź. */
    private suspend fun blobCall(build: (token: String, base: String) -> Request): Response {
        val s = session.current() ?: throw SessionExpiredException()
        val base = s.serverUrl.trimEnd('/') + "/api/v1"
        val first = call(build(s.accessToken, base))
        if (first.code != 401) return first
        first.close()
        if (!refresh(s.accessToken)) throw SessionExpiredException()
        val fresh = session.current() ?: throw SessionExpiredException()
        return call(build(fresh.accessToken, base))
    }

    private suspend fun call(request: Request): Response = withContext(Dispatchers.IO) { blobHttp.newCall(request).execute() }

    private fun Request.Builder.auth(token: String) = header("Authorization", "Bearer $token")

    // ------------------------------------------------------------------ tokeny

    /** Wymusza odświeżenie access tokenu (np. gdy WebSocket odrzucił stary). */
    suspend fun refreshNow(): Boolean {
        val current = session.current() ?: return false
        return refresh(current.accessToken)
    }

    private suspend fun authed(method: String, path: String, body: JsonObject?): JsonObject =
        authedElement(method, path, body) as? JsonObject ?: JsonObject(emptyMap())

    private suspend fun authedElement(method: String, path: String, body: JsonObject?): JsonElement {
        val s = session.current() ?: throw SessionExpiredException()
        var raw = execute(request(s.serverUrl, method, path, body, s.accessToken))
        if (raw.status == 401) {
            if (!refresh(s.accessToken)) throw SessionExpiredException()
            val fresh = session.current() ?: throw SessionExpiredException()
            raw = execute(request(fresh.serverUrl, method, path, body, fresh.accessToken))
            if (raw.status == 401) {
                session.clear()
                throw SessionExpiredException()
            }
        }
        if (raw.status !in 200..299) throw problem(raw)
        return if (raw.body.isBlank()) JsonObject(emptyMap()) else AppJson.parseToJsonElement(raw.body)
    }

    /** Refresh token jest jednorazowy — odświeżamy tylko raz naraz (inaczej serwer uzna to za kradzież). */
    private suspend fun refresh(failedAccessToken: String): Boolean = refreshMutex.withLock {
        val s = session.current() ?: return false
        if (s.accessToken != failedAccessToken) return true // ktoś już odświeżył
        val raw = execute(
            request(s.serverUrl, "POST", "/auth/refresh", JsonObject(mapOf("refreshToken" to JsonPrimitive(s.refreshToken))), null),
        )
        if (raw.status == 401) {
            session.clear()
            return false
        }
        if (raw.status !in 200..299) throw problem(raw)
        val tokens = AppJson.decodeFromString(TokenResponse.serializer(), raw.body)
        session.updateTokens(tokens)
        true
    }

    // ------------------------------------------------------------------ HTTP

    private fun request(serverUrl: String, method: String, path: String, body: JsonObject?, token: String?): Request {
        val builder = Request.Builder().url(serverUrl.trimEnd('/') + "/api/v1" + path)
        if (token != null) builder.header("Authorization", "Bearer $token")
        builder.method(method, body?.toString()?.toRequestBody(json) ?: if (method == "POST" || method == "PATCH") "".toRequestBody(json) else null)
        return builder.build()
    }

    private suspend fun execute(request: Request): Raw = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { Raw(it.code, it.body.string()) }
    }

    private fun problem(raw: Raw): ApiException {
        val parsed = runCatching { AppJson.parseToJsonElement(raw.body).jsonObject }.getOrNull()
        val code = parsed?.get("code")?.jsonPrimitive?.content ?: "http_${raw.status}"
        val detail = parsed?.get("detail")?.jsonPrimitive?.content ?: "Błąd serwera (${raw.status})"
        return ApiException(raw.status, code, detail)
    }
}
