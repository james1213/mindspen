package app.mindspen.android

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import app.mindspen.android.api.ApiClient
import app.mindspen.android.auth.KeystoreCipher
import app.mindspen.android.auth.SessionStore
import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.AttachmentImporter
import app.mindspen.android.data.BlobStore
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.NotesRepository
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
    val store = LocalStore(db) { session.current()?.userId ?: "" }
    val api = ApiClient(http, session)
    val blobs = BlobStore(java.io.File(context.filesDir, "blobs"))
    val importer = AttachmentImporter(context.contentResolver, blobs, db)
    val sync = SyncEngine(store, api, { session.current()?.userId }, { session.current()?.inboxNotebookId }, blobs::file)
    val scheduler = SyncScheduler(context, scope)
    val notes = NotesRepository(store, { session.current()?.inboxNotebookId }, { session.current()?.userId }) { scheduler.requestSoon() }
    private val transferDir = java.io.File(context.cacheDir, "transfer")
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

    /** Po zalogowaniu: pierwsza synchronizacja i kanał powiadomień. */
    fun onSignedIn() {
        scheduler.schedulePeriodic()
        scheduler.syncNow()
        socket.connect()
    }

    /** Wylogowanie usuwa z telefonu wszystkie dane konta. */
    suspend fun signOut() {
        transfer.stop()
        socket.disconnect()
        scheduler.cancelAll()
        api.logout()
        withContext(Dispatchers.IO) {
            db.clearAllTables()
            blobs.clear()
        }
    }
}
