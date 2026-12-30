package app.mindspen.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Dane w telefonie należą do jednej osoby — jej id jest w bazie ([OWNER]). Nowa osoba zaczyna zawsze z pustą bazą:
 * sesja zapisuje się dopiero po wyczyszczeniu danych poprzedniej ([enter]).
 *
 * Po wylogowaniu znika wszystko. Po wygaśnięciu sesji zostają tylko zmiany, których serwer jeszcze nie ma — czekają na
 * zalogowanie tej samej osoby, a gdy zaloguje się ktoś inny, też są usuwane. Odpowiednik web/src/data/userData.ts.
 */
class UserData(
    private val store: LocalStore,
    private val blobs: BlobStore,
    /** Pliki tymczasowe eksportu i importu. */
    private val temp: File,
    private val signedIn: () -> Boolean,
) {
    private val db = store.db
    private val lock = Mutex()

    /** Logowanie: [signIn] zapisuje sesję, gdy w telefonie nie ma już danych nikogo innego. */
    suspend fun enter(userId: String, signIn: suspend () -> Unit) = lock.withLock {
        if (db.meta().get(OWNER) != userId) {
            wipe()
            db.meta().put(SyncMeta(OWNER, userId))
        }
        signIn()
    }

    /** Dane tej osoby na serwerze zostały usunięte: telefon zaczyna od pustej bazy, osoba zostaje zalogowana. */
    suspend fun startOver(userId: String) = lock.withLock {
        wipe()
        db.meta().put(SyncMeta(OWNER, userId))
    }

    /** Wylogowanie: usuwa wszystko. */
    suspend fun leave() = lock.withLock { if (!signedIn()) wipe() }

    /** Sesja wygasła: usuwa wszystko, co jest już na serwerze. [userId] — czyja była (null = nieznana, np. po starcie). */
    suspend fun expire(userId: String?) = lock.withLock {
        if (signedIn()) return@withLock // ktoś zdążył się zalogować — danymi zajęło się logowanie
        val owner = db.meta().get(OWNER) ?: userId
        if (owner == null || !keepUnsent()) return@withLock wipe()
        db.meta().put(SyncMeta(OWNER, owner))
        dropFiles()
        temp.deleteRecursively()
    }

    private suspend fun keepUnsent(): Boolean {
        store.trimToUnsent()
        return db.outbox().count() > 0
    }

    /** Usuwa pliki, które nie czekają na wysłanie (serwer je ma — wrócą, gdy będą potrzebne). */
    suspend fun dropFiles() {
        db.uploads().deleteUnused()
        val waiting = db.uploads().all().map { it.sha256 }.toSet()
        withContext(Dispatchers.IO) { blobs.clear(except = waiting) }
    }

    private suspend fun wipe() = withContext(Dispatchers.IO) {
        db.clearAllTables()
        blobs.clear()
        temp.deleteRecursively()
        Unit
    }

    companion object {
        /** Klucz w `sync_meta`: czyje są dane. Brak wpisu — baza sprzed 0.9.10, mogły się w niej wymieszać dane kilku osób. */
        const val OWNER = "owner"
    }
}
