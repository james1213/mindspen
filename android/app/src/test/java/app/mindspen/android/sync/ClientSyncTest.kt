package app.mindspen.android.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.Ids
import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.Mark
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.NotesRepository.Companion.obj

/** Zachowanie klienta: outbox, nakładanie niewysłanych zmian, rebase, utrata dostępu, wyszukiwanie. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class ClientSyncTest {
    private val me = "0190a000-0000-7000-8000-0000000000a1"
    private val inbox = "0190a000-0000-7000-8001-000000000001"
    private lateinit var db: AppDatabase
    private lateinit var store: LocalStore
    private lateinit var notes: NotesRepository
    private lateinit var server: FakeServer
    private lateinit var engine: SyncEngine

    @Before
    fun setUp() {
        db = AppDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        store = LocalStore(db) { me }
        notes = NotesRepository(store, { inbox }) {}
        server = FakeServer(me)
        engine = SyncEngine(store, server, { me }, { inbox })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun editsBeforeFirstSyncAreMergedIntoCreate() = runTest {
        val noteId = notes.createNote("Zakupy")
        val block = notes.blocks(noteId).single()
        notes.updateText(noteId, block.id, "Zakupy na weekend", emptyList())
        notes.updateText(noteId, block.id, "Zakupy na sobotę", emptyList())
        // notatka + blok: po jednym wpisie mimo trzech zmian
        assertEquals(2, db.outbox().count())
        engine.sync()
        assertEquals(0, db.outbox().count())
        val pushedBlock = server.pushed.single { it["entity"]!!.jsonPrimitive.content == "block" }
        assertEquals("Zakupy na sobotę", pushedBlock["patch"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(0L, pushedBlock["baseVersion"]!!.jsonPrimitive.content.toLong())
        assertEquals(1L, db.blocks().get(block.id)!!.version)
    }

    @Test
    fun editDuringPushIsRebasedOnNewVersion() = runTest {
        val noteId = notes.createNote("Mleko")
        val block = notes.blocks(noteId).single()
        server.duringPush = { notes.updateText(noteId, block.id, "Mleko 2%", emptyList()) }
        engine.sync()
        // druga zmiana poszła w drugiej paczce z wersją bazową 1, a lokalnie widać najnowszy tekst
        val second = server.pushed.last { it["entity"]!!.jsonPrimitive.content == "block" }
        assertEquals(1L, second["baseVersion"]!!.jsonPrimitive.content.toLong())
        assertEquals("Mleko 2%", db.blocks().get(block.id)!!.text)
        assertEquals(0, db.outbox().count())
    }

    @Test
    fun pullKeepsLocalUnsentChangesOnTop() = runTest {
        val noteId = notes.createNote("Chleb")
        val block = notes.blocks(noteId).single()
        engine.sync()
        server.remoteEdit("block", block.id, obj("checked" to true))
        notes.updateText(noteId, block.id, "Chleb razowy", emptyList()) // jeszcze niewysłane
        val before = db.outbox().allPendingFor("block", block.id).single()

        // tylko pull (push zablokowany na chwilę): stan serwera + lokalna zmiana na wierzchu
        db.outbox().markInFlight(listOf(before.opId))
        db.outbox().resetInFlight()
        val local = db.blocks().get(block.id)!!
        assertEquals("Chleb razowy", local.text)

        engine.sync()
        val after = db.blocks().get(block.id)!!
        assertEquals("Chleb razowy", after.text)
        assertTrue(after.checked) // zmiana z innego urządzenia też jest
    }

    @Test
    fun revokedNoteDisappearsWithBlocks() = runTest {
        val noteId = notes.createNote("Tajne\nPlan")
        engine.sync()
        server.revoke("note", noteId)
        engine.sync()
        assertNull(db.notes().get(noteId))
        assertTrue(db.blocks().forNote(noteId).isEmpty())
    }

    @Test
    fun removedMembershipWipesNotebook() = runTest {
        val shared = "0190a000-0000-7000-8001-000000000002"
        val memberId = "0190a000-0000-7000-800a-000000000001"
        fun meta(v: Int) = mapOf(
            "version" to JsonPrimitive(v), "seq" to JsonPrimitive(v), "createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"),
            "createdBy" to JsonPrimitive(me), "updatedAt" to JsonPrimitive("2026-12-01T00:00:00Z"),
            "updatedBy" to JsonPrimitive(me), "deleted" to JsonPrimitive(false),
        )
        server.records["notebook:$shared"] = JsonObject(mapOf("id" to JsonPrimitive(shared), "entity" to JsonPrimitive("notebook"),
            "kind" to JsonPrimitive("regular"), "name" to JsonPrimitive("Rodzina"), "icon" to JsonPrimitive(null as String?),
            "ownerId" to JsonPrimitive("someone")) + meta(1))
        server.records["notebookMember:$memberId"] = JsonObject(mapOf("id" to JsonPrimitive(memberId),
            "entity" to JsonPrimitive("notebookMember"), "notebookId" to JsonPrimitive(shared), "userId" to JsonPrimitive(me),
            "role" to JsonPrimitive("editor"), "displayName" to JsonPrimitive("Anna")) + meta(2))
        server.seq = 2
        engine.sync()
        assertEquals("Rodzina", db.notebooks().get(shared)!!.name)

        server.remoteEdit("notebookMember", memberId, obj("deleted" to true))
        engine.sync()
        assertNull(db.notebooks().get(shared))
        assertNull(db.members().get(memberId))
    }

    @Test
    fun searchFindsWordsWithoutPolishDiacritics() = runTest {
        notes.createNote("Zakupy\nŻółty ser i mleko")
        notes.createNote("Spotkanie w pracy")
        assertEquals(1, notes.observeNotes("zolty").first().size)
        assertEquals(1, notes.observeNotes("mle").first().size)
        assertEquals(2, notes.observeNotes("").first().size)
        assertEquals(0, notes.observeNotes("rower").first().size)
    }

    @Test
    fun rejectedNoteIsMovedToInboxInsteadOfLost() = runTest {
        val foreign = "0190a000-0000-7000-8001-0000000000ff"
        server.readOnlyNotebooks += foreign
        val noteId = Ids.v7()
        store.create("note", obj("id" to noteId, "notebookId" to foreign, "editedAt" to store.now()))
        store.create("block", obj("id" to Ids.v7(), "noteId" to noteId, "position" to "a0", "text" to "Ważna myśl"))

        engine.sync()

        assertEquals(inbox, db.notes().get(noteId)!!.notebookId)
        assertEquals(inbox, server.records["note:$noteId"]!!["notebookId"]!!.jsonPrimitive.content)
        assertTrue(server.records.values.any { it["text"]?.jsonPrimitive?.content == "Ważna myśl" })
        assertEquals(0, db.outbox().count())
    }

    @Test
    fun rejectedBlockInSharedNoteIsRescuedToNewNote() = runTest {
        val noteId = notes.createNote("Wspólna lista")
        engine.sync()
        server.readOnlyNotes += noteId // ktoś odebrał uprawnienia do edycji
        val block = notes.insertBlockAfter(noteId, notes.blocks(noteId).last().id, "paragraph", "Nie zgub mnie")
        engine.sync()

        assertNull(db.blocks().get(block.id))
        val rescued = notes.observeNotes("zgub").first()
        assertEquals(1, rescued.size)
        assertEquals("Odzyskane — serwer nie przyjął tych zmian", rescued.single().title)
        assertEquals(0, db.outbox().count())
    }

    @Test
    fun serverRejectingEveryBlockDoesNotLoop() = runTest {
        val noteId = notes.createNote("Lista")
        engine.sync()
        notes.insertBlockAfter(noteId, notes.blocks(noteId).last().id, "paragraph", "Nie zgub mnie")
        server.rejectAllNewBlocks = true
        engine.sync() // kończy się, zamiast tworzyć kolejne notatki „Odzyskane”

        assertEquals(0, db.outbox().count())
        assertEquals(2, notes.observeNotes("").first().size) // pierwotna + jedna „Odzyskane”
    }

    @Test
    fun textAndMarksAreAlwaysSentTogether() = runTest {
        val noteId = notes.createNote("Ważne")
        val block = notes.blocks(noteId).single()
        val bold = listOf(Mark("bold", 0, 5))
        notes.updateText(noteId, block.id, "Ważne", bold)
        engine.sync()

        notes.updateText(noteId, block.id, "Ważne!", bold) // zmienił się tylko tekst
        val patch = AppJson.parseToJsonElement(db.outbox().allPendingFor("block", block.id).single().patch).jsonObject
        assertEquals("Ważne!", patch["text"]!!.jsonPrimitive.content)
        assertEquals(1, patch["marks"]!!.jsonArray.size)
    }

    @Test
    fun emptyUnsyncedNoteIsDiscarded() = runTest {
        val noteId = notes.createNote()
        notes.discardIfEmpty(noteId)
        assertNull(db.notes().get(noteId))
        assertEquals(0, db.outbox().count())
    }

    @Suppress("unused")
    private fun parse(s: String) = AppJson.parseToJsonElement(s).jsonObject
}
