package pl.notatki.android

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import pl.notatki.android.api.ApiClient
import pl.notatki.android.auth.KeystoreCipher
import pl.notatki.android.auth.SessionStore
import pl.notatki.android.data.AppDatabase
import pl.notatki.android.data.LocalStore
import pl.notatki.android.data.NotesRepository
import pl.notatki.android.sync.SyncEngine
import pl.notatki.android.sync.SyncScheduler
import pl.notatki.android.sync.SyncSocket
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
    val db = AppDatabase.create(context)
    val store = LocalStore(db) { session.current()?.userId ?: "" }
    val api = ApiClient(http, session)
    val sync = SyncEngine(store, api, { session.current()?.userId }, { session.current()?.inboxNotebookId })
    val scheduler = SyncScheduler(context, scope)
    val notes = NotesRepository(store, { session.current()?.inboxNotebookId }) { scheduler.requestSoon() }
    val socket = SyncSocket(http, session, api, scheduler, scope)

    /** Po zalogowaniu: pierwsza synchronizacja i kanał powiadomień. */
    fun onSignedIn() {
        scheduler.schedulePeriodic()
        scheduler.syncNow()
        socket.connect()
    }

    /** Wylogowanie usuwa z telefonu wszystkie dane konta. */
    suspend fun signOut() {
        socket.disconnect()
        scheduler.cancelAll()
        api.logout()
        withContext(Dispatchers.IO) { db.clearAllTables() }
    }
}
