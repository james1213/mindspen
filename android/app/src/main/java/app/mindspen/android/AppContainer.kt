package app.mindspen.android

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import app.mindspen.android.api.ApiClient
import app.mindspen.android.api.SessionExpiredException
import app.mindspen.android.api.TokenResponse
import app.mindspen.android.auth.KeystoreCipher
import app.mindspen.android.auth.SessionStore
import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.AttachmentImporter
import app.mindspen.android.data.BlobStore
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.UserData
import app.mindspen.android.sync.SyncEngine
import app.mindspen.android.sync.SyncScheduler
import app.mindspen.android.sync.SyncSocket
import app.mindspen.android.transfer.NotesExporter
import app.mindspen.android.transfer.NotesImporter
import app.mindspen.android.transfer.TransferManager
import java.util.concurrent.TimeUnit

/** Ręczne „wstrzykiwanie zależności” — jedna instancja na aplikację. */
class AppContainer(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()
    val session = SessionStore(context, KeystoreCipher())
    val theme = app.mindspen.android.ui.ThemeStore(context)
    val editorMode = app.mindspen.android.ui.editor.EditorModeStore(context)
    val db = AppDatabase.create(context)
    /** Zmienia się po usunięciu wszystkich danych: synchronizacja zaczęta wcześniej nie może ich dopisać z powrotem. */
    @Volatile private var dataVersion = 0
    /** Trwa usuwanie wszystkich danych — synchronizacja czeka, żeby niczego nie wysłać z powrotem. */
    @Volatile private var erasing = false
    val store = LocalStore(db) { session.current()?.userId ?: "" }
    val api = ApiClient(http, session)
    val blobs = BlobStore(java.io.File(context.filesDir, "blobs"))
    val importer = AttachmentImporter(context.contentResolver, blobs, db)
    val sync = SyncEngine(store, api, { session.current()?.userId }, { session.current()?.inboxNotebookId },
        currentSession = { session.current()?.let { "${it.sessionId}/$dataVersion" }.takeIf { !erasing } }, dropFiles = { userData.dropFiles() }, localFile = blobs::file)
    val scheduler = SyncScheduler(context, scope)
    val notes = NotesRepository(store, { session.current()?.inboxNotebookId }, { session.current()?.userId }) { scheduler.requestSoon() }
    private val transferDir = java.io.File(context.cacheDir, "transfer")
    private val userData = UserData(store, blobs, transferDir) { session.current() != null }
    /** Eksport i import notatek (.mindspen, .enex). */
    val transfer = TransferManager(
        context, scope,
        NotesExporter(db, notes, blobs, transferDir, BuildConfig.VERSION_NAME, api::downloadBlob),
        NotesImporter(db, notes, blobs, importer, transferDir),
        transferDir,
    )
    val socket = SyncSocket(http, session, api, scheduler, scope)

    private val downloads = mutableMapOf<String, Deferred<java.io.File>>()
    private val downloadsLock = Mutex()

    /**
     * Plik z pamięci telefonu, a gdy go nie ma — pobrany z serwera (api/README.md, rozdział 7: miniatura od razu,
     * oryginał dopiero przy otwarciu). Równoczesne prośby o ten sam plik pobierają go raz.
     */
    suspend fun blobFile(sha256: String): java.io.File {
        val local = blobs.file(sha256)
        if (local.isFile) return local
        val job = downloadsLock.withLock {
            downloads.getOrPut(sha256) {
                scope.async(Dispatchers.IO) {
                    try {
                        api.downloadBlob(sha256, local)
                        local
                    } finally {
                        downloadsLock.withLock { downloads.remove(sha256) }
                    }
                }
            }
        }
        return job.await()
    }

    init {
        // Koniec sesji z dowolnego powodu (wylogowanie, wygaśnięcie, przerwane wylogowanie przed zamknięciem aplikacji)
        // czyści dane w telefonie; bez zalogowanej osoby nie ma w nim czyichś notatek
        scope.launch {
            var last: String? = null
            session.session.collect { s ->
                if (s == null) {
                    stopWork()
                    if (last != null) delay(CLOSE_MS) // zamykany edytor dopisuje jeszcze ostatni tekst
                    userData.expire(last)
                }
                last = s?.userId
            }
        }
    }

    suspend fun login(serverUrl: String, email: String, password: String, deviceName: String) =
        enter(serverUrl) { api.login(serverUrl, email, password, deviceName) }

    suspend fun register(
        serverUrl: String, inviteToken: String, email: String, password: String, displayName: String, deviceName: String,
        emailCode: String?,
    ) = enter(serverUrl) { api.register(serverUrl, inviteToken, email, password, displayName, deviceName, emailCode) }

    /** Zalogowanie: dane poprzedniej osoby znikają, zanim zapisze się sesja nowej. Działa do końca także po zamknięciu ekranu. */
    private suspend fun enter(serverUrl: String, logIn: suspend () -> TokenResponse) = scope.async {
        val tokens = logIn()
        userData.enter(tokens.user.id) { session.signIn(serverUrl, tokens) }
        scheduler.schedulePeriodic()
        scheduler.syncNow()
        socket.connect()
    }.await()

    /** Usuwa wszystkie notatki i notatniki tej osoby z serwera i z telefonu (razem z niewysłanymi zmianami). */
    suspend fun eraseEverything(password: String) = scope.async {
        val user = session.current()?.userId ?: throw SessionExpiredException()
        transfer.stop()
        erasing = true
        try {
            api.eraseMyData(password)
            dataVersion++
            userData.startOver(user)
        } finally {
            erasing = false
            scheduler.syncNow()
        }
    }.await()

    /** Wylogowanie usuwa z telefonu wszystkie dane konta. */
    suspend fun signOut() = scope.launch {
        stopWork()
        api.logout()
        userData.leave()
    }.join()

    private suspend fun stopWork() {
        transfer.stop()
        socket.disconnect()
        scheduler.cancelAll()
    }

    private companion object {
        const val CLOSE_MS = 1_500L
    }
}
