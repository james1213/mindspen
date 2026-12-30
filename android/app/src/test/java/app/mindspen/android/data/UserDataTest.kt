package app.mindspen.android.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.mindspen.android.api.SessionExpiredException
import app.mindspen.android.sync.FakeServer
import app.mindspen.android.sync.SyncApi
import app.mindspen.android.sync.SyncEngine
import java.io.File

/** Nikt nie może zobaczyć cudzych notatek: zmiana osoby w tym samym telefonie, także w trakcie synchronizacji. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class UserDataTest {
    private class User(val id: String, val inbox: String, val session: String)

    private val anna = User("0190a000-0000-7000-8000-0000000000a1", "0190a000-0000-7000-8001-000000000001", "s-anna")
    private val jan = User("0190a000-0000-7000-8000-0000000000b2", "0190a000-0000-7000-8001-000000000002", "s-jan")
    private val servers = mapOf(anna.id to FakeServer(anna.id), jan.id to FakeServer(jan.id))
    private var user: User? = null
    /** Wywoływane po policzeniu odpowiedzi serwera, zanim dotrze do telefonu. */
    private var beforeResponse: (suspend () -> Unit)? = null

    private lateinit var db: AppDatabase
    private lateinit var notes: NotesRepository
    private lateinit var engine: SyncEngine
    private lateinit var data: UserData
    private lateinit var blobDir: File

    /** Serwer odpowiada temu, czyj token jest w żądaniu. */
    private val api = object : SyncApi {
        private fun server() = servers.getValue(user!!.id)
        override suspend fun push(changes: List<JsonObject>) = server().push(changes)
        override suspend fun changes(cursor: Long, notebookId: String?, countRemaining: Boolean): JsonObject {
            val page = server().changes(cursor, notebookId, countRemaining)
            beforeResponse?.also { beforeResponse = null }?.invoke()
            return page
        }
        override suspend fun hasBlob(sha256: String) = server().hasBlob(sha256)
        override suspend fun putBlob(sha256: String, file: File) = server().putBlob(sha256, file)
    }

    @Before
    fun setUp() {
        db = AppDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        val store = LocalStore(db) { user?.id ?: "" }
        notes = NotesRepository(store, { user?.inbox }, { user?.id }) {}
        blobDir = kotlin.io.path.createTempDirectory("blobs").toFile()
        data = UserData(store, BlobStore(blobDir), File(blobDir.parentFile, "${blobDir.name}-tmp")) { user != null }
        engine = SyncEngine(store, api, { user?.id }, { user?.inbox }, currentSession = { user?.session },
            dropFiles = { data.dropFiles() }) { File(blobDir, it) }
    }

    @After
    fun tearDown() = db.close()

    private suspend fun logIn(who: User) = data.enter(who.id) { user = who }

    private suspend fun titles() = notes.observeNotes("", NoteFilter.All).first().map { it.heading }

    @Test
    fun nextPersonStartsWithEmptyDatabase() = runTest {
        logIn(anna)
        notes.createNote("Sekret Anny")
        engine.sync()
        // Sesja wygasła, a czyszczenie jeszcze się nie odbyło
        user = null
        logIn(jan)
        engine.sync()
        assertEquals(emptyList<String>(), titles())
        assertTrue(servers.getValue(jan.id).pushed.isEmpty())
    }

    @Test
    fun lateServerResponseIsNotSavedForNextPerson() = runTest {
        logIn(anna)
        notes.createNote("Sekret Anny")
        engine.sync()
        // Telefon pobiera notatki od nowa; zanim przyjdzie odpowiedź, Anna się wylogowuje i loguje się Jan
        db.meta().put(SyncMeta(SyncEngine.CURSOR, "0"))
        beforeResponse = {
            user = null
            data.leave()
            logIn(jan)
        }
        assertThrows(SessionExpiredException::class.java) { kotlinx.coroutines.runBlocking { engine.sync() } }
        assertEquals(emptyList<String>(), titles())
        assertNull(db.meta().get(SyncEngine.CURSOR))
        engine.sync()
        assertEquals(emptyList<String>(), titles())
    }

    @Test
    fun expiredSessionLeavesOnlyUnsentChangesForTheSamePerson() = runTest {
        logIn(anna)
        notes.createNote("Na serwerze")
        engine.sync()
        File(blobDir, "obrazek").writeText("x")
        notes.createNote("Napisane w pociągu")
        user = null
        data.expire(anna.id)
        assertEquals(listOf("Napisane w pociągu"), titles())
        assertFalse(File(blobDir, "obrazek").exists())

        logIn(anna)
        engine.sync()
        assertEquals(setOf("Na serwerze", "Napisane w pociągu"), titles().toSet())
        assertEquals(0, db.outbox().count())
    }

    @Test
    fun unsentChangesDisappearWhenSomeoneElseLogsIn() = runTest {
        logIn(anna)
        notes.createNote("Napisane w pociągu")
        user = null
        data.expire(anna.id)
        logIn(jan)
        engine.sync()
        assertEquals(emptyList<String>(), titles())
        assertTrue(servers.getValue(jan.id).pushed.isEmpty())
    }

    @Test
    fun expiredSessionWithoutUnsentChangesLeavesNothing() = runTest {
        logIn(anna)
        notes.createNote("Na serwerze")
        engine.sync()
        user = null
        data.expire(anna.id)
        assertEquals(emptyList<String>(), titles())
        assertNull(db.meta().get(UserData.OWNER))
    }

    @Test
    fun startingOverKeepsThePersonAndDropsUnsentChanges() = runTest {
        logIn(anna)
        notes.createNote("Na serwerze")
        engine.sync()
        notes.createNote("Jeszcze niewysłane")
        // Trwa synchronizacja zaczęta przed usunięciem: jej odpowiedź nie może przywrócić notatek
        db.meta().put(SyncMeta(SyncEngine.CURSOR, "0"))
        beforeResponse = {
            servers.getValue(anna.id).records.clear() // serwer usunął wszystko
            notes.createNote("Napisane w trakcie")
            user = User(anna.id, anna.inbox, "s-anna/1")
            data.startOver(anna.id)
        }
        assertThrows(SessionExpiredException::class.java) { kotlinx.coroutines.runBlocking { engine.sync() } }
        assertEquals(emptyList<String>(), titles())
        assertEquals(0, db.outbox().count())
        assertEquals(anna.id, db.meta().get(UserData.OWNER))
        engine.sync()
        notes.createNote("Nowy początek")
        engine.sync()
        assertEquals(listOf("Nowy początek"), titles())
    }

    @Test
    fun cleaningAfterExpiryDoesNotTouchNewSession() = runTest {
        logIn(anna)
        user = null
        logIn(jan)
        notes.createNote("Notatka Jana")
        data.expire(anna.id) // spóźnione
        assertEquals(listOf("Notatka Jana"), titles())
    }

    @Test
    fun mixedDatabaseFromOlderVersionIsDownloadedAgain() = runTest {
        // Anna i Jan w jednej bazie, bez zapisanego właściciela (wersje przed 0.9.10)
        user = anna
        notes.createNote("Sekret Anny")
        engine.sync()
        user = jan
        notes.createNote("Notatka Jana")
        engine.sync()
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_meta WHERE `key` = 'owner'")
        notes.createNote("Jeszcze niewysłana")
        assertTrue("Sekret Anny" in titles())
        engine.sync()
        assertEquals(setOf("Notatka Jana", "Jeszcze niewysłana"), titles().toSet())
        assertEquals(jan.id, db.meta().get(UserData.OWNER))
        engine.sync()
        assertEquals(2, titles().size)
    }
}
