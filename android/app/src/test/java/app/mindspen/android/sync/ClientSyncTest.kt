package app.mindspen.android.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import app.mindspen.android.data.ImportedFile
import app.mindspen.android.data.Mark
import app.mindspen.android.data.NoteFilter
import app.mindspen.android.data.Role
import app.mindspen.android.data.SyncMeta
import app.mindspen.android.data.PendingUpload
import app.mindspen.android.data.UserData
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
    private lateinit var blobDir: java.io.File

    /** Plik „zaimportowany” jak przez AttachmentImporter: bajty w katalogu + wpis w kolejce wysyłki. */
    private suspend fun importFake(sha: String, thumb: String? = null): ImportedFile {
        java.io.File(blobDir, sha).writeText("zdjecie")
        db.uploads().upsert(PendingUpload(sha, 1))
        thumb?.let {
            java.io.File(blobDir, it).writeText("mini")
            db.uploads().upsert(PendingUpload(it, 2))
        }
        return ImportedFile(true, sha, "image/jpeg", "kot.jpg", 7, 800, 600, thumb)
    }

    @Before
    fun setUp() {
        db = AppDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        store = LocalStore(db) { me }
        notes = NotesRepository(store, { inbox }, { me }) {}
        server = FakeServer(me)
        blobDir = kotlin.io.path.createTempDirectory("blobs").toFile()
        engine = SyncEngine(store, server, { me }, { inbox }) { java.io.File(blobDir, it) }
        kotlinx.coroutines.runBlocking { db.meta().put(SyncMeta(UserData.OWNER, me)) } // jak po zalogowaniu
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
        val local = db.blocks().get(block.id)!!
        assertEquals("Chleb razowy", local.text)

        engine.sync()
        val after = db.blocks().get(block.id)!!
        assertEquals("Chleb razowy", after.text)
        assertTrue(after.checked) // zmiana z innego urządzenia też jest
    }

    private suspend fun syncFails() = assertTrue(runCatching { engine.sync() }.isFailure)

    private suspend fun assertOnlyText(noteId: String, blockId: String, text: String) {
        assertEquals(listOf(text to null), db.blocks().forNote(noteId).map { it.text to it.conflictOf })
        assertEquals(text, server.records.getValue("block:$blockId")["text"]!!.jsonPrimitive.content)
        assertEquals(0, db.outbox().count())
    }

    /** Słaba sieć i jedno urządzenie: żadnej „wersji z innego urządzenia” ani zgubionego tekstu. */
    @Test
    fun typingDuringFailedPushDoesNotConflictWithItself() = runTest {
        for (fail in FakeServer.Fail.entries) {
            val noteId = notes.createNote("Mleko")
            val block = notes.blocks(noteId).single()
            engine.sync()
            notes.updateText(noteId, block.id, "Mleko i", emptyList())
            server.failNextPush = fail
            server.duringPush = { notes.updateText(noteId, block.id, "Mleko i chleb", emptyList()) }
            syncFails()
            engine.sync()
            assertOnlyText(noteId, block.id, "Mleko i chleb")
        }
    }

    @Test
    fun typingAfterFailedPushOfNewNoteIsNotLost() = runTest {
        for (fail in FakeServer.Fail.entries) {
            val noteId = notes.createNote("Mleko")
            val block = notes.blocks(noteId).single()
            server.failNextPush = fail
            syncFails()
            notes.updateText(noteId, block.id, "Mleko i chleb", emptyList())
            engine.sync()
            assertOnlyText(noteId, block.id, "Mleko i chleb")
        }
    }

    /** System zamknął aplikację w trakcie wysyłki: wpis zostaje oznaczony jako wysłany i idzie jeszcze raz jako pierwszy. */
    @Test
    fun changeInterruptedByProcessDeathIsSentAgainInOrder() = runTest {
        val noteId = notes.createNote("Mleko")
        val block = notes.blocks(noteId).single()
        engine.sync()
        notes.updateText(noteId, block.id, "Mleko i", emptyList())
        db.outbox().markInFlight(db.outbox().nextBatch(500).map { it.opId })
        notes.updateText(noteId, block.id, "Mleko i chleb", emptyList())
        engine.sync()
        assertOnlyText(noteId, block.id, "Mleko i chleb")
    }

    @Test
    fun realRemoteChangeStillGivesConflictCopyWithNewestText() = runTest {
        for (fail in FakeServer.Fail.entries) {
            val noteId = notes.createNote("Mleko")
            val block = notes.blocks(noteId).single()
            engine.sync()
            notes.updateText(noteId, block.id, "Mleko i", emptyList())
            server.failNextPush = fail
            syncFails()
            server.remoteEdit("block", block.id, obj("text" to "Masło"))
            notes.updateText(noteId, block.id, "Mleko i chleb", emptyList())
            engine.sync()
            assertEquals("Masło", server.records.getValue("block:${block.id}")["text"]!!.jsonPrimitive.content)
            val copy = server.records.values.single { it["conflictOf"]?.jsonPrimitive?.content == block.id }
            assertEquals("Mleko i chleb", copy["text"]!!.jsonPrimitive.content)
            assertEquals(setOf("Masło", "Mleko i chleb"), db.blocks().forNote(noteId).map { it.text }.toSet())
            assertEquals(0, db.outbox().count())
        }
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
    fun serverRestoredFromBackupReloadsEverything() = runTest {
        val kept = notes.createNote("Stara treść")
        engine.sync()
        val backup = server.records.toMap()

        val block = notes.blocks(kept).single()
        notes.updateText(kept, block.id, "Nowsza treść", emptyList())
        val lost = notes.createNote("Po kopii")
        engine.sync()

        server.restore(backup)
        val offline = notes.createNote("Jeszcze niewysłana") // tej kopia nie może zgubić
        engine.sync()

        assertEquals("Stara treść", db.blocks().get(block.id)!!.text)
        assertNull(db.notes().get(lost))
        assertEquals(setOf(kept, offline), notes.observeNotes("").first().map { it.note.id }.toSet())
        assertTrue(notes.observeNotes("nowsza").first().isEmpty())
        assertEquals(1, notes.observeNotes("stara").first().size)

        // Dalsza praca bez przeszkód: nowy kursor nie powoduje kolejnego pobierania od zera
        notes.updateText(kept, block.id, "Dopisane później", emptyList())
        engine.sync()
        assertEquals("Dopisane później", server.records.getValue("block:${block.id}")["text"]!!.jsonPrimitive.content)
        assertEquals(0, db.outbox().count())
    }

    @Test
    fun searchFindsWordsFromDifferentLinesAndTitle() = runTest {
        val nb = notes.createNotebook("Dom")
        val shopping = notes.createNote("Mleko\nŻółty ser\nChleb", nb)
        val milkOnly = notes.createNote("Mleko dla kota")
        notes.setTitle(shopping, "Zakupy na sobotę")
        suspend fun found(query: String, filter: NoteFilter = NoteFilter.All) = notes.observeNotes(query, filter).first().map { it.note.id }

        assertEquals(listOf(shopping), found("chleb mle")) // różne linie, dowolna kolejność
        assertEquals(listOf(shopping), found("sobot zolty")) // tytuł i treść
        assertEquals(setOf(shopping, milkOnly), found("mleko").toSet())
        assertTrue(found("mleko rower").isEmpty()) // muszą być wszystkie słowa
        assertTrue(found("chleb kota").isEmpty()) // i to w jednej notatce
        assertEquals(listOf(shopping), found("mleko mleko chleb", NoteFilter.Notebook(nb)))
        assertEquals(listOf(milkOnly), found("mleko", NoteFilter.Notebook(inbox)))

        assertTrue(found("mleko chleb", NoteFilter.Trash).isEmpty())
        notes.moveToTrash(shopping)
        assertTrue(found("mleko chleb").isEmpty())
        assertEquals(listOf(shopping), found("mleko chleb", NoteFilter.Trash))
    }

    @Test
    fun searchAcceptsAnyPastedText() = runTest {
        val id = notes.createNote("Nie or and near \"cudzysłów\" (nawias) *")
        assertEquals(listOf(id), notes.observeNotes("nie OR (nawias) \"cudzysłów\" * -").first().map { it.note.id })
        notes.observeNotes((1..2_000).joinToString(" ") { "slowo$it" }).first() // bez przekroczenia limitów SQLite
        assertEquals(1, notes.observeNotes(" ,.- ").first().size) // bez słów: zwykła lista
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
        assertEquals("Odzyskane — serwer nie przyjął tych zmian", rescued.single().heading)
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
    fun filesAreUploadedBeforeAttachmentRecord() = runTest {
        val sha = "a".repeat(64)
        val thumb = "b".repeat(64)
        val noteId = notes.createNote("Kot")
        notes.addAttachment(noteId, notes.blocks(noteId).single().id, importFake(sha, thumb))
        engine.sync()

        val firstAttachment = server.events.indexOf("push:attachment")
        assertTrue(server.events.indexOf("blob:$sha") in 0 until firstAttachment)
        assertTrue(server.events.indexOf("blob:$thumb") in 0 until firstAttachment)
        assertTrue(db.uploads().all().isEmpty())
        val image = notes.blocks(noteId).last()
        assertEquals("image", image.type)
        assertEquals(sha, server.records["attachment:${image.attachmentId}"]!!["sha256"]!!.jsonPrimitive.content)
    }

    @Test
    fun fileAlreadyOnServerIsNotUploadedAgain() = runTest {
        val sha = "c".repeat(64)
        server.blobs[sha] = byteArrayOf(1)
        val noteId = notes.createNote("")
        notes.addAttachment(noteId, null, importFake(sha))
        engine.sync()
        assertTrue(server.events.none { it.startsWith("blob:") })
    }

    @Test
    fun tooLargeFileDoesNotBlockSync() = runTest {
        val sha = "d".repeat(64)
        server.tooLarge += sha
        val noteId = notes.createNote("Duży plik")
        notes.addAttachment(noteId, null, importFake(sha))
        engine.sync()
        assertEquals(0, db.outbox().count())
        assertTrue(db.uploads().all().isEmpty())
    }

    @Test
    fun deletingImageBlockDeletesAttachmentAndListShowsPhotoTitle() = runTest {
        val noteId = notes.createNote("")
        val blockId = Ids.v7()
        notes.addAttachment(noteId, null, importFake("e".repeat(64)), blockId)
        val item = notes.observeNotes("").first().single { it.note.id == noteId }
        assertEquals(1, item.images)
        notes.discardIfEmpty(noteId) // notatka ze zdjęciem nie jest „pusta”
        assertTrue(db.notes().get(noteId) != null)

        val attachmentId = db.blocks().get(blockId)!!.attachmentId!!
        notes.deleteAttachmentBlock(noteId, blockId)
        assertTrue(db.attachments().get(attachmentId)!!.deleted)
    }

    @Test
    fun newNotebookIsOwnedAndSentWithoutOwnerId() = runTest {
        val id = notes.createNotebook("  Zakupy ")
        val list = notes.observeNotebooks().first()
        assertEquals(listOf("Zakupy" to Role.OWNER), list.filter { !it.isInbox }.map { it.name to it.role })
        engine.sync()
        val pushed = server.pushed.single { it["id"]!!.jsonPrimitive.content == id }
        assertEquals("Zakupy", pushed["patch"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue("ownerId" !in pushed["patch"]!!.jsonObject)
    }

    @Test
    fun notesInNotebookFilterAndMove() = runTest {
        val nb = notes.createNotebook("Dom")
        val inNb = notes.createNote("W domu", nb)
        val inInbox = notes.createNote("W skrzynce")
        assertEquals(listOf(inNb), notes.observeNotes("", NoteFilter.Notebook(nb)).first().map { it.note.id })
        assertEquals("Dom", notes.observeNotes("").first().single { it.note.id == inNb }.notebookName)
        notes.moveNote(inInbox, nb)
        assertEquals(setOf(inNb, inInbox), notes.observeNotes("", NoteFilter.Notebook(nb)).first().map { it.note.id }.toSet())
    }

    @Test
    fun unsentNoteMovedToNewNotebookReachesServer() = runTest {
        server.knownNotebooks = setOf(inbox)
        val id = notes.createNote("Pisana przed chwilą")
        val nb = notes.moveToNewNotebook(id, "  Przepisy ")
        notes.setTitle(id, "Sernik")
        assertEquals("Przepisy", notes.observeNotes("").first().single().notebookName)
        engine.sync()
        assertEquals("Przepisy", server.records["notebook:$nb"]!!["name"]!!.jsonPrimitive.content)
        val sent = server.records["note:$id"]!!
        assertEquals(listOf(nb, "Sernik"), listOf(sent["notebookId"]!!.jsonPrimitive.content, sent["title"]!!.jsonPrimitive.content))
        assertEquals(nb, db.notes().get(id)!!.notebookId)
        assertTrue(db.outbox().nextBatch(10).isEmpty())
    }

    @Test
    fun lastChosenNotebookWinsBeforeSync() = runTest {
        server.knownNotebooks = setOf(inbox)
        fun onServer(id: String) = server.records["note:$id"]!!.let { it["notebookId"]!!.jsonPrimitive.content to it["title"]!!.jsonPrimitive.content }
        val id = notes.createNote("Wysłana")
        engine.sync()
        notes.setTitle(id, "Tytuł") // zmiana czekająca od przed utworzenia notatników
        val first = notes.moveToNewNotebook(id, "Pierwszy")
        notes.moveToNewNotebook(id, "Drugi")
        notes.moveNote(id, first)
        engine.sync()
        assertEquals(first to "Tytuł", onServer(id))

        // Nowy notatnik usunięty, zanim trafił na serwer — notatka wraca do Skrzynki
        notes.setTitle(id, "Inny")
        val third = notes.moveToNewNotebook(id, "Pomyłka")
        notes.deleteNotebook(third)
        engine.sync()
        assertEquals(inbox to "Inny", onServer(id))
        assertNull(server.records["notebook:$third"])
    }

    @Test
    fun deletingNotebookMovesNotesFirstAndIsLastInOutbox() = runTest {
        val nb = notes.createNotebook("Stary")
        val a = notes.createNote("a", nb)
        val b = notes.createNote("b", nb)
        engine.sync()
        notes.renameNotebook(nb, "Stary 2") // niewysłana zmiana notatnika PRZED przeniesieniami
        notes.moveToTrash(b)
        notes.deleteNotebook(nb)
        assertEquals(inbox, db.notes().get(a)!!.notebookId)
        assertEquals(inbox, db.notes().get(b)!!.notebookId)
        val last = db.outbox().nextBatch(500).last()
        assertEquals("notebook", last.entity)
        assertTrue(last.patch.contains("\"deleted\":true"))
    }

    @Test
    fun deletingNotebookWithNotesPutsThemInTrash() = runTest {
        val nb = notes.createNotebook("Nieudany import")
        val a = notes.createNote("alfa", nb)
        val b = notes.createNote("beta", nb)
        val other = notes.createNote("inna")
        notes.moveToTrash(b)
        val trashedBefore = db.notes().get(b)!!.trashedAt
        engine.sync()
        notes.setTitle(a, "Przepisy babci") // niewysłana zmiana tej samej notatki
        notes.deleteNotebook(nb, trashNotes = true)

        val forA = db.outbox().allPendingFor("note", a).single() // dopisane do tego samego wpisu
        assertTrue(forA.patch.contains("Przepisy babci") && forA.patch.contains(inbox) && forA.patch.contains("trashedAt"))
        assertEquals(listOf(other), notes.observeNotes("").first().map { it.note.id })
        assertEquals(setOf(a, b), notes.observeNotes("", NoteFilter.Trash).first().map { it.note.id }.toSet())
        assertEquals(trashedBefore, db.notes().get(b)!!.trashedAt)
        engine.sync()
        assertEquals("true", server.records["notebook:$nb"]!!["deleted"]!!.jsonPrimitive.content)
        assertEquals(inbox, server.records["note:$a"]!!["notebookId"]!!.jsonPrimitive.content)
        notes.restoreFromTrash(a)
        assertEquals(listOf(a), notes.observeNotes("babci").first().map { it.note.id })
    }

    private val sharedNote = "0190a000-0000-7000-8002-0000000000f1"
    private val foreignInbox = "0190a000-0000-7000-8001-0000000000f0"

    private fun serverRecord(id: String, entity: String, vararg extra: Pair<String, Any?>) = obj(
        "id" to id, "entity" to entity, "version" to 1, "createdAt" to "2026-12-01T00:00:00Z", "createdBy" to "anna",
        "updatedAt" to "2026-12-01T00:00:00Z", "updatedBy" to "anna", "deleted" to false, *extra,
    )

    private fun member(role: String, vararg extra: Pair<String, Any?>) = JsonObject(
        serverRecord("nm1", "noteMember", "noteId" to sharedNote, "userId" to me, "role" to role, "displayName" to "Ja", "ownerName" to "Anna") + obj(*extra),
    )

    /** Serwer wysyła dostęp, notatkę i jej linię — bez notatnika, do którego nie należę. */
    private fun shareWithMe(role: String) {
        server.serverWrite(member(role))
        server.serverWrite(serverRecord(sharedNote, "note", "notebookId" to foreignInbox, "title" to "Przepis", "pinned" to false,
            "trashedAt" to null, "editedAt" to "2026-12-01T00:00:00Z"))
        server.serverWrite(serverRecord("nb1", "block", "noteId" to sharedNote, "position" to "a0", "type" to "paragraph", "text" to "Mąka",
            "marks" to kotlinx.serialization.json.JsonArray(emptyList()), "contentVersion" to 1))
    }

    @Test
    fun noteSharedWithMeIsListedAndFollowsItsRole() = runTest {
        val own = notes.createNote("moja")
        assertEquals(false, notes.observeAnySharedWithMe().first())
        shareWithMe("viewer")
        engine.sync()
        assertEquals(setOf(own, sharedNote), notes.observeNotes("").first().map { it.note.id }.toSet())
        val item = notes.observeNotes("", NoteFilter.Shared).first().single()
        assertEquals(listOf("Przepis", "Anna"), listOf(item.heading, item.sharedBy))
        assertEquals(true, notes.observeAnySharedWithMe().first())
        assertEquals(listOf(sharedNote), notes.observeNotes("maka", NoteFilter.Shared).first().map { it.note.id })
        assertEquals(listOf(sharedNote), notes.observeNotes("maka").first().map { it.note.id })
        assertTrue(notes.observeReadOnly(sharedNote).first())

        server.serverWrite(member("editor", "version" to 2))
        engine.sync()
        val access = notes.observeAccess(sharedNote).first()
        assertEquals(listOf(true, false, false, true), listOf(access.edit, access.manage, access.share, access.sharedWithMe))
        assertEquals(0, notes.moveManyToTrash(listOf(sharedNote))) // kosz to sprawa właściciela
        notes.updateText(sharedNote, "nb1", "Mąka pszenna", emptyList())
        engine.sync()
        assertEquals("Mąka pszenna", server.records["block:nb1"]!!["text"]!!.jsonPrimitive.content)

        // Właściciel wyrzucił ją do kosza: u mnie znika, także z kosza
        server.serverWrite(JsonObject(server.records["note:$sharedNote"]!! + obj("trashedAt" to "2026-12-02T00:00:00Z", "version" to 9)))
        engine.sync()
        assertEquals(listOf(own), notes.observeNotes("").first().map { it.note.id })
        assertTrue(notes.observeNotes("", NoteFilter.Trash).first().isEmpty())
        assertTrue(notes.observeNotes("maka", NoteFilter.Trash).first().isEmpty())
        assertEquals(0, notes.emptyTrash())
    }

    @Test
    fun takingAccessBackRemovesTheNoteUnlessItIsInMyNotebook() = runTest {
        shareWithMe("editor")
        engine.sync()
        server.serverWrite(member("editor", "version" to 2, "deleted" to true))
        engine.sync()
        assertTrue(notes.observeNotes("").first().isEmpty())
        assertNull(db.blocks().get("nb1"))
        assertNull(db.noteMembers().get("nm1"))

        // Ta sama notatka widoczna przez notatnik zostaje, gdy znika sam osobny dostęp
        server.serverWrite(serverRecord(foreignInbox, "notebook", "kind" to "regular", "name" to "Rodzina", "icon" to null, "ownerId" to "anna"))
        server.serverWrite(serverRecord("m9", "notebookMember", "notebookId" to foreignInbox, "userId" to me, "role" to "editor", "displayName" to "Ja"))
        shareWithMe("viewer")
        engine.sync()
        val access = notes.observeAccess(sharedNote).first()
        assertEquals(listOf(true, true, false), listOf(access.edit, access.manage, access.sharedWithMe))
        assertTrue(notes.observeNotes("", NoteFilter.Shared).first().isEmpty())
        server.serverWrite(member("viewer", "version" to 3, "deleted" to true))
        engine.sync()
        assertEquals(listOf(sharedNote), notes.observeNotes("").first().map { it.note.id })
    }

    @Test
    fun myNoteShowsWhoItIsSharedWith() = runTest {
        server.serverWrite(serverRecord(inbox, "notebook", "kind" to "inbox", "name" to "Skrzynka", "icon" to null, "ownerId" to me))
        val id = notes.createNote("Lista")
        engine.sync()
        listOf("Bartek", "Celina").forEachIndexed { i, name ->
            server.serverWrite(serverRecord("x$i", "noteMember", "noteId" to id, "userId" to "u$i", "role" to "viewer", "displayName" to name, "ownerName" to "Ja"))
        }
        engine.sync()
        val access = notes.observeAccess(id).first()
        assertEquals(listOf("Bartek", "Celina"), access.sharedWith)
        assertEquals(listOf(true, false), listOf(access.share, access.sharedWithMe))
        val item = notes.observeNotes("").first().single()
        assertEquals(setOf("Bartek", "Celina"), item.sharedWith!!.split(", ").toSet())
        assertNull(item.sharedBy)
        notes.moveToTrash(id)
        assertEquals(listOf(id), notes.observeNotes("", NoteFilter.Trash).first().map { it.note.id })
    }

    @Test
    fun severalNotebooksAreDeletedTogether() = runTest {
        val (a, b, stays) = listOf("A", "B", "C").map { notes.createNotebook(it) }
        val inA = notes.createNote("w A", a)
        val inB = notes.createNote("w B", b)
        val inC = notes.createNote("w C", stays)
        engine.sync()
        val unsent = notes.createNotebook("Niewysłany")
        val inUnsent = notes.createNote("w niewysłanym", unsent)
        assertEquals(listOf(1, 1, 1), notes.notebookNoteCounts().let { c -> listOf(a, b, unsent).map { c[it] } })

        notes.deleteNotebooks(listOf(a, b, unsent, inbox), trashNotes = true) // Skrzynka jest pomijana
        assertEquals(listOf(inC), notes.observeNotes("").first().map { it.note.id })
        assertEquals(setOf(inA, inB, inUnsent), notes.observeNotes("", NoteFilter.Trash).first().map { it.note.id }.toSet())
        val queue = db.outbox().nextBatch(500)
        assertEquals(setOf(a, b), queue.takeLast(2).map { it.recordId }.toSet())
        assertTrue(queue.dropLast(2).none { it.entity == "notebook" })

        engine.sync()
        assertEquals(listOf("true", "true", "false"),
            listOf(a, b, stays).map { server.records["notebook:$it"]!!["deleted"]?.jsonPrimitive?.content ?: "false" })
        assertTrue("notebook:$unsent" !in server.records)
        assertTrue(listOf(inA, inB, inUnsent).all { server.records["note:$it"]!!["notebookId"]!!.jsonPrimitive.content == inbox })
    }

    @Test
    fun manyNotesToTrashAndEmptyTrashKeepSearchIndexConsistent() = runTest {
        val nbId = Ids.v7()
        val foreign = Ids.v7()
        val now = "2026-12-01T00:00:00Z"
        fun meta(id: String, entity: String, vararg extra: Pair<String, Any?>) = obj(
            "id" to id, "entity" to entity, "version" to 1, "seq" to 1, "createdAt" to now, "createdBy" to "x",
            "updatedAt" to now, "updatedBy" to "x", "deleted" to false, *extra,
        )
        store.put(meta(nbId, "notebook", "kind" to "regular", "name" to "Babcia", "icon" to null, "ownerId" to "x"))
        store.put(meta(Ids.v7(), "notebookMember", "notebookId" to nbId, "userId" to me, "role" to "viewer", "displayName" to "Ja"))
        store.put(meta(foreign, "note", "notebookId" to nbId, "pinned" to false, "trashedAt" to null, "editedAt" to now))

        val ids = (0 until 650).map { notes.createNote("notatka$it") } // więcej niż jedna paczka zapisu i wysyłki
        val stays = notes.createNote("zostaje")
        engine.sync()
        assertEquals(650, notes.moveManyToTrash(ids + foreign)) // cudza, tylko do czytania — pominięta
        assertEquals(setOf(stays, foreign), notes.observeNotes("").first().map { it.note.id }.toSet())
        assertEquals(1, notes.observeNotes("notatka649", NoteFilter.Trash).first().size)
        assertEquals(650, notes.emptyTrash())
        engine.sync()
        assertEquals(0, db.outbox().count())
        assertTrue(ids.all { server.records["note:$it"]!!["deleted"]!!.jsonPrimitive.content == "true" })
        assertTrue(notes.observeNotes("", NoteFilter.Trash).first().isEmpty())
    }

    @Test
    fun blockChangedAndDeletedElsewhereUpdatesSearch() = runTest {
        val id = notes.createNote("rower\nser")
        engine.sync()
        val (first, second) = notes.blocks(id)
        server.remoteEdit("block", first.id, obj("text" to "hulajnoga"))
        server.remoteEdit("block", second.id, obj("deleted" to true))
        engine.sync()
        assertEquals(listOf(id), notes.observeNotes("hulaj").first().map { it.note.id })
        assertTrue(notes.observeNotes("rower").first().isEmpty())
        assertTrue(notes.observeNotes("ser").first().isEmpty())
    }

    @Test
    fun progressCountsPushAndPull() = runTest {
        val seen = mutableListOf<SyncProgress>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { engine.progress.filterNotNull().collect { seen += it } }
        notes.createNote((0 until 1100).joinToString("\n") { "linia $it" }) // notatka + 1100 linii
        engine.sync()
        assertEquals(listOf(0, 500, 1000).map { SyncProgress(SyncPhase.PUSH, it, 1101) }, seen.filter { it.phase == SyncPhase.PUSH })
        assertNull(engine.progress.value) // po zakończeniu znika

        // Drugie urządzenie pobiera wszystko od zera, w paczkach po 500
        seen.clear()
        server.pageSize = 500
        db.meta().put(SyncMeta(SyncEngine.CURSOR, "0"))
        engine.sync()
        assertEquals(listOf(500, 1000).map { SyncProgress(SyncPhase.PULL, it, 1101) }, seen.toList())

        seen.clear()
        server.oldServer = true
        db.meta().put(SyncMeta(SyncEngine.CURSOR, "0"))
        engine.sync()
        assertEquals(listOf(500, 1000).map { SyncProgress(SyncPhase.PULL, it, null) }, seen.toList())
        job.cancel()
    }

    @Test
    fun unsyncedNotebookDisappearsLocally() = runTest {
        val nb = notes.createNotebook("Pomyłka")
        val n = notes.createNote("x", nb)
        notes.deleteNotebook(nb)
        engine.sync()
        assertTrue("notebook:$nb" !in server.records)
        assertEquals(inbox, server.records["note:$n"]!!["notebookId"]!!.jsonPrimitive.content)
    }

    @Test
    fun trashListDeleteForeverAndPurgeOlderThan30Days() = runTest {
        val old = notes.createNote("stara")
        val fresh = notes.createNote("świeża")
        notes.moveToTrash(old)
        notes.moveToTrash(fresh)
        db.notes().upsert(db.notes().get(old)!!.copy(trashedAt = "2020-01-01T00:00:00Z"))
        assertEquals(listOf(fresh, old), notes.observeNotes("", NoteFilter.Trash).first().map { it.note.id })
        assertTrue(notes.observeNotes("stara").first().isEmpty())
        assertEquals(1, notes.emptyTrash(30))
        notes.deleteForever(fresh)
        assertTrue(notes.observeNotes("", NoteFilter.Trash).first().isEmpty())
    }

    @Test
    fun viewerInSharedNotebookIsReadOnly() = runTest {
        val nbId = Ids.v7()
        val noteId = Ids.v7()
        val now = "2026-12-01T00:00:00Z"
        fun meta(id: String, entity: String, extra: Map<String, Any?>) = obj(
            *(mapOf("id" to id, "entity" to entity, "version" to 1, "seq" to 1, "createdAt" to now, "createdBy" to "x",
                "updatedAt" to now, "updatedBy" to "x", "deleted" to false) + extra).toList().toTypedArray(),
        )
        store.put(meta(nbId, "notebook", mapOf("kind" to "regular", "name" to "Babcia", "icon" to null, "ownerId" to "x")))
        store.put(meta(Ids.v7(), "notebookMember", mapOf("notebookId" to nbId, "userId" to me, "role" to "viewer", "displayName" to "Ja")))
        store.put(meta(Ids.v7(), "notebookMember", mapOf("notebookId" to nbId, "userId" to "x", "role" to "owner", "displayName" to "Babcia")))
        store.put(meta(noteId, "note", mapOf("notebookId" to nbId, "pinned" to false, "trashedAt" to now, "editedAt" to now)))
        val nb = notes.observeNotebooks().first().single { it.notebook.id == nbId }
        assertEquals(Role.VIEWER, nb.role)
        assertTrue(nb.shared)
        assertTrue(notes.observeReadOnly(noteId).first())
        assertEquals(0, notes.emptyTrash(30)) // cudzej notatki z kosza nie usuwamy
    }

    @Test
    fun customTitleOnListInSearchAndOnServerAndClearedBackToFirstLine() = runTest {
        val id = notes.createNote("Mleko\nchleb")
        assertEquals("Mleko" to "chleb", notes.observeNotes("").first().single { it.note.id == id }.let { it.heading to it.snippet })
        notes.setTitle(id, "  Zakupy   na sobotę ")
        assertEquals("Zakupy na sobotę" to "Mleko", notes.observeNotes("").first().single { it.note.id == id }.let { it.heading to it.snippet })
        assertEquals(listOf(id), notes.observeNotes("sobot").first().map { it.note.id })
        engine.sync()
        assertEquals("Zakupy na sobotę", server.records["note:$id"]!!["title"]!!.jsonPrimitive.content)
        notes.setTitle(id, "   ")
        assertNull(db.notes().get(id)!!.title)
        assertEquals("Mleko", notes.observeNotes("").first().single { it.note.id == id }.heading)
        assertTrue(notes.observeNotes("sobot").first().isEmpty())
    }

    @Test
    fun movingBlockChangesOrderOnServer() = runTest {
        val id = notes.createNote("A\nB\nC")
        val (a, _, c) = notes.blocks(id)
        notes.moveBlock(id, c.id, null)
        assertEquals(listOf("C", "A", "B"), notes.blocks(id).map { it.text })
        notes.moveBlock(id, a.id, notes.blocks(id).last().id)
        assertEquals(listOf("C", "B", "A"), notes.blocks(id).map { it.text })
        engine.sync()
        val serverOrder = server.records.values.filter { it["entity"]!!.jsonPrimitive.content == "block" && it["noteId"]?.jsonPrimitive?.content == id }
            .sortedBy { it["position"]!!.jsonPrimitive.content }.map { it["text"]!!.jsonPrimitive.content }
        assertEquals(listOf("C", "B", "A"), serverOrder)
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
