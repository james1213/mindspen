package app.mindspen.android.transfer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.mindspen.android.Fixtures
import app.mindspen.android.core.AppJson
import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.AttachmentImporter
import app.mindspen.android.data.BlobStore
import app.mindspen.android.data.ImportedBlock
import app.mindspen.android.data.ImportedFile
import app.mindspen.android.data.ImportedNote
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.Mark
import app.mindspen.android.data.NoteFilter
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.NotesRepository.Companion.obj
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Eksport i import notatek. Wspólne przypadki z api/fixtures/transfer (druga strona: web/src/native/shared.test.ts)
 * pilnują, że telefon i komputer czytają nawzajem swoje pliki.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class TransferTest {
    private val inbox = "0190a000-0000-7000-8001-000000000001"
    private val open = mutableListOf<AppDatabase>()

    /** Konto z własną bazą, plikami i Skrzynką. */
    private inner class Account(val me: String) {
        val dir: File = kotlin.io.path.createTempDirectory("konto").toFile()
        val db = AppDatabase.create(ApplicationProvider.getApplicationContext(), name = null).also { open += it }
        val store = LocalStore(db) { me }
        val notes = NotesRepository(store, { inbox }, { me }) {}
        val blobs = BlobStore(File(dir, "blobs"))
        val server = mutableMapOf<String, ByteArray>()
        private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        private val temp = File(dir, "temp")
        val importer = NotesImporter(db, notes, blobs, AttachmentImporter(resolver, blobs, db), temp)
        val exporter = NotesExporter(db, notes, blobs, temp, "wzór") { sha, target ->
            target.writeBytes(server[sha] ?: throw java.io.IOException("offline"))
        }

        suspend fun setUp() = apply {
            store.put(obj("id" to inbox, "entity" to "notebook", "kind" to "inbox", "name" to "Skrzynka", "ownerId" to me, "version" to 1, "seq" to 1,
                "createdAt" to "2026-01-01T00:00:00Z", "createdBy" to me, "updatedAt" to "2026-01-01T00:00:00Z", "updatedBy" to me, "deleted" to false))
        }

        suspend fun export(format: TransferFormat, vararg ids: String): Pair<ExportResult, Map<String, ByteArray>> {
            val out = linkedMapOf<String, ByteArrayOutputStream>()
            val all = ids.toSet().ifEmpty { notes.observeNotebooks().first().map { it.notebook.id }.toSet() }
            val result = exporter.export(format, all) { name -> ByteArrayOutputStream().also { out[name] = it } }
            assertEquals(result.files.map { it.fileName }, out.keys.toList())
            assertTrue("pliki tymczasowe zostały", temp.listFiles().orEmpty().isEmpty())
            return result to out.mapValues { it.value.toByteArray() }
        }

        suspend fun import(name: String, bytes: ByteArray, notebookId: String? = null, skipExisting: Boolean = true): ImportResult =
            importer.import(listOf(ImportSource(name, bytes.size.toLong()) { bytes.inputStream() }), notebookId, skipExisting)
                .also { assertTrue("pliki tymczasowe zostały", temp.listFiles().orEmpty().isEmpty()) }

        fun file(text: String, mime: String, name: String, image: Boolean = false, thumb: String? = null): ImportedFile {
            val (sha, size) = blobs.write(text.toByteArray())
            return ImportedFile(image, sha, mime, name, size, if (image) 800 else null, if (image) 600 else null, thumb?.let { blobs.write(it.toByteArray()).first })
        }

        /** Zawartość konta bez identyfikatorów — jak `snapshot` w teście web. */
        suspend fun snapshot(): JsonElement {
            val tags = db.tags().all().associate { it.id to it.name }
            val books = notes.observeNotebooks().first()
            val live = db.notes().live().sortedBy { Instant.parse(it.createdAt) }
            fun text(v: String?) = v?.let(::JsonPrimitive) ?: JsonNull
            fun number(v: Number?) = v?.let(::JsonPrimitive) ?: JsonNull
            return buildJsonObject {
                put("notebooks", buildJsonArray { books.forEach { add(JsonPrimitive(it.name)) } })
                put("notes", buildJsonArray {
                    for (note in live) add(buildJsonObject {
                        val blocks = db.blocks().forNote(note.id)
                        val groups = blocks.mapNotNull { it.groupId }.distinct()
                        val files = db.attachments().forNote(note.id).associateBy { it.id }
                        put("notebook", books.first { it.notebook.id == note.notebookId }.name)
                        put("title", text(note.title))
                        put("pinned", note.pinned)
                        put("createdAt", Instant.parse(note.createdAt).toEpochMilli())
                        put("editedAt", Instant.parse(note.editedAt).toEpochMilli())
                        put("tags", buildJsonArray { db.noteTags().forNote(note.id).map { tags.getValue(it.tagId) }.sorted().forEach { add(JsonPrimitive(it)) } })
                        put("blocks", buildJsonArray {
                            for (b in blocks) add(buildJsonObject {
                                put("type", b.type)
                                put("text", b.text)
                                put("marks", AppJson.encodeToJsonElement(b.marks))
                                put("level", number(b.level))
                                put("indent", b.indent)
                                put("checked", b.checked)
                                put("language", text(b.language))
                                put("group", number(b.groupId?.let(groups::indexOf)))
                                put("conflictOf", number(b.conflictOf?.let { id -> blocks.indexOfFirst { it.id == id } }))
                                val f = files[b.attachmentId]
                                put("file", if (f == null) JsonNull else buildJsonObject {
                                    put("sha256", f.sha256)
                                    put("mimeType", f.mimeType)
                                    put("fileName", f.fileName)
                                    put("size", f.size)
                                    put("width", number(f.width))
                                    put("height", number(f.height))
                                    put("thumbnail", text(f.thumbnailSha256))
                                })
                            })
                        })
                    })
                })
            }
        }
    }

    @After
    fun tearDown() = open.forEach { it.close() }

    private fun fixture(name: String) = File(Fixtures.dir, "transfer/$name")
    private fun JsonObject.string(name: String) = this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.marks() = AppJson.decodeFromString<List<Mark>>(getValue("marks").toString())

    @Test
    fun enmlIsReadLikeInWebApp() {
        for (case in Fixtures.read("transfer/enml-read.json").jsonArray.map { it.jsonObject }) {
            val enml = case.string("enml")!!
            val result = EnmlReader.read(enml)
            val expected = case.getValue("blocks").jsonArray.map { it.jsonObject }.map { b ->
                EnmlBlock(b.string("type")!!, b.string("text")!!, b.marks(), b.string("level")?.toInt(), b.string("indent")!!.toInt(),
                    b.string("checked") == "true", b.string("media"))
            }
            assertEquals(enml, expected.joinToString("\n"), result.blocks.joinToString("\n"))
            val stats = case.getValue("stats").jsonObject
            assertEquals(enml, stats["tables"]!!.jsonPrimitive.int to stats["encrypted"]!!.jsonPrimitive.int, result.tables to result.encrypted)
        }
    }

    @Test
    fun enmlIsWrittenLikeInWebApp() {
        for (case in Fixtures.read("transfer/enml-write.json").jsonArray.map { it.jsonObject }) {
            val lines = case.getValue("blocks").jsonArray.map { it.jsonObject }.map { b ->
                EnmlLine(b.string("type")!!, b.string("text")!!, b.marks(), b.string("level")?.toInt(), b.string("indent")!!.toInt(),
                    b.string("checked") == "true", b.string("attachmentId"))
            }
            val enml = EnexWriter.enml(lines) { id ->
                if (id == "img") EnmlMedia("0".repeat(32), "image/png", "x") else EnmlMedia(null, "", "umowa <1>.pdf")
            }
            assertEquals(case.string("enml"), enml)
        }
    }

    /** Pliki z web i własne (zapisane przez [filesForWebApp]) dają tę samą zawartość co w aplikacji web. */
    @Test
    fun filesFromBothAppsGiveTheSameNotes() = runTest {
        for (app in listOf("web", "android")) for (type in listOf("mindspen", "enex")) {
            val account = Account("odbiorca").setUp()
            assertEquals(emptyList<String>(), account.import("Dom.$type", fixture("$app.$type").readBytes()).problems)
            assertEquals("$app.$type", Fixtures.read("transfer/expected-$type.json"), account.snapshot())
        }
    }

    /**
     * Konto odtworzone z pliku web i wyeksportowane przez telefon musi wrócić bez zmian. Z -Dfixtures.update=true zapisuje
     * przy tym android.mindspen i android.enex, które wczytuje test web.
     */
    @Test
    fun filesForWebApp() = runTest {
        val a = Account("wzor").setUp()
        a.import("web.mindspen", fixture("web.mindspen").readBytes())
        val dom = a.notes.observeNotebooks().first().first { it.name == "Dom i ogród" }.notebook.id
        val (native, nativeFiles) = a.export(TransferFormat.MINDSPEN)
        val (enex, enexFiles) = a.export(TransferFormat.ENEX, dom)
        assertEquals(listOf(2, 2), listOf(native.notes, native.attachments))
        assertEquals(listOf(ExportedFile("Dom i ogród.enex", 1)), enex.files)
        val exported = mapOf("mindspen" to nativeFiles.values.single(), "enex" to enexFiles.values.single())
        for ((type, bytes) in exported) {
            if (System.getProperty("fixtures.update") == "true") fixture("android.$type").writeBytes(bytes)
            val b = Account("odbiorca").setUp()
            assertEquals(emptyList<String>(), b.import("Dom.$type", bytes).problems)
            assertEquals(type, Fixtures.read("transfer/expected-$type.json"), b.snapshot())
        }
    }

    @Test
    fun repeatedImportSkipsNotesThatAreHere() = runTest {
        val a = Account("a").setUp()
        a.notes.createNote("Pierwsza")
        val second = a.notes.createNote("Druga")
        val bytes = a.export(TransferFormat.MINDSPEN).second.values.single()
        assertEquals(2, a.import("x", bytes).skipped)
        a.notes.moveToTrash(second)
        assertEquals(ImportResult(notes = 1, skipped = 1), a.import("x", bytes)) // z kosza da się odzyskać

        val b = Account("b").setUp()
        assertEquals(2, b.import("x", bytes).notes)
        assertEquals(ImportResult(skipped = 2), b.import("x", bytes)) // inne id, ale ta sama chwila i tytuł
        assertEquals(2, b.import("x", bytes, notebookId = inbox, skipExisting = false).notes)
        assertEquals(4, b.notes.observeNotes("", NoteFilter.Notebook(inbox)).first().size)
        assertEquals(2, b.notes.observeNotes("pierwsza").first().size) // wyszukiwanie zna zaimportowane notatki
        assertTrue(b.db.outbox().nextBatch(100).all { it.baseVersion == 0L })
    }

    @Test
    fun missingFilesAreReportedAndDownloadedOnesAreNotKept() = runTest {
        val a = Account("a").setUp()
        val remote = a.file("z serwera", "application/pdf", "zdalny.pdf")
        val lost = a.file("zaginiony", "application/pdf", "zaginiony.pdf")
        a.notes.importNotes(listOf(ImportedNote(inbox, "Umowy", false, null, null, emptyList(), listOf(ImportedBlock("file", file = remote), ImportedBlock("file", file = lost)))))
        a.server[remote.sha256] = a.blobs.file(remote.sha256).readBytes()
        a.blobs.clear()

        for (format in TransferFormat.entries) {
            val (result, files) = a.export(format)
            assertEquals(1, result.attachments)
            assertEquals(listOf("„Umowy”: zaginiony.pdf"), result.problems)
            assertTrue(a.blobs.file(remote.sha256).exists().not())
            val b = Account("b").setUp()
            b.import("x", files.values.single())
            val blocks = b.db.blocks().forNote(b.db.notes().live().single().id)
            assertEquals(listOf("file" to "", "paragraph" to "[Brak pliku: zaginiony.pdf]"), blocks.map { it.type to it.text })
        }
    }

    @Test
    fun unusableFilesAreExplained() = runTest {
        val a = Account("a").setUp()
        fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        }.toByteArray()
        suspend fun problem(bytes: ByteArray) = a.import("plik", bytes).problems.single()
        assertTrue(problem(zip("mindspen.json" to """{"format":"mindspen","version":2}""")).contains("nowszej wersji"))
        assertTrue(problem(zip("inne.txt" to "x")).contains("nie jest plik"))
        assertTrue(problem("PK i nic więcej".toByteArray()).contains("uszkodzony"))
        assertTrue(problem("<html/>".toByteArray()).contains("nie jest plik"))
        assertTrue(problem("zwykły tekst".toByteArray()).contains("nie jest plik"))
        val note = """{"notebook":"?","createdAt":"2026-01-01T00:00:00Z","blocks":[{"text":"dobra"}]}"""
        val partly = a.import("plik", zip("mindspen.json" to """{"format":"mindspen","version":1}""", "notes.ndjson" to "$note\n{zepsuta\n"))
        assertEquals(1, partly.notes)
        assertTrue(partly.problems.single().contains("uszkodzone notatki (1)"))
        // Ucięty plik Evernote: to, co przed uszkodzeniem, zostaje
        val cut = fixture("web.enex").readText().replace("</en-export>", "<note><title>uc")
        val result = a.import("Ucięty.enex", cut.toByteArray())
        assertEquals(1, result.notes)
        assertTrue(result.problems.single().contains("uszkodzony"))
    }

    @Test
    fun valuesOutOfRangeAreCorrected() {
        val note = NativeFormat.note(
            """{"id":"x","title":"${"t".repeat(500)}","createdAt":"kiedyś","tags":["ok",5],"blocks":[
              {"type":"heading","level":9,"text":"abc","indent":99,"marks":[{"type":"bold","start":1,"end":50},{"type":"link","start":0,"end":2,"href":"javascript:alert(1)"},
              {"type":"color","start":0,"end":1,"value":"pstrokaty"},{"type":"italic","start":2,"end":2}]},{"type":"wideo","text":5},{"type":"image","file":{"sha256":"../../zly"}},null]}""",
        )!!
        assertEquals(200, note.title!!.length)
        assertEquals(listOf("ok"), note.tags)
        assertEquals(listOf(Mark("bold", 1, 3)), note.blocks[0].marks)
        assertEquals(listOf(3, 6), listOf(note.blocks[0].level, note.blocks[0].indent))
        assertEquals(List(3) { "paragraph" to null }, note.blocks.drop(1).map { it.type to it.file })
        assertNull(NativeFormat.note("[]"))
    }

    @Test
    fun cancelledImportKeepsWhatWasRead() = runTest {
        val a = Account("a").setUp()
        repeat(30) { a.notes.createNote("Notatka $it") }
        val bytes = a.export(TransferFormat.MINDSPEN).second.values.single()
        val b = Account("b").setUp()
        val source = ImportSource("x", bytes.size.toLong()) { bytes.inputStream() }
        val outcome = runCatching { b.importer.import(listOf(source)) { if (it.done == 20) throw CancellationException("dość") } }
        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertEquals(20, b.db.notes().live().size)
    }

    @Test
    fun fileNames() {
        val used = mutableSetOf<String>()
        assertEquals(
            listOf("Dom plany 2026.enex", "dom plany 2026 (2).enex", "Notatnik.enex", "Dom plany 2026 (3).enex"),
            listOf("Dom: plany/2026?", "dom plany 2026", "...", "Dom plany 2026").map { exportFileName(it, "enex", used) },
        )
        assertEquals("Przepisy babci", NotesImporter.notebookNameFor("Przepisy_babci.enex"))
    }
}
