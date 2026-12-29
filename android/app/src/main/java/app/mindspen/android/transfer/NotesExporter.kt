package app.mindspen.android.transfer

import android.util.Log
import app.mindspen.android.core.AppJson
import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.AttachmentRecord
import app.mindspen.android.data.BlobStore
import app.mindspen.android.data.BlockRecord
import app.mindspen.android.data.NoteRecord
import app.mindspen.android.data.NotebookItem
import app.mindspen.android.data.NotesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Eksport notatników (bez kosza) do pliku .mindspen albo .enex — odpowiednik web/src/native/nativeExport.ts
 * i web/src/export/evernoteExport.ts. Pliki powstają strumieniem, więc rozmiaru nie ogranicza pamięć telefonu.
 */
class NotesExporter(
    private val db: AppDatabase,
    private val notes: NotesRepository,
    private val blobs: BlobStore,
    private val tempDir: File,
    private val version: String,
    /** Pobiera z serwera plik, którego nie ma w telefonie. */
    private val download: suspend (sha256: String, target: File) -> Unit,
) {
    private class Group(val item: NotebookItem, val notes: List<NoteRecord>)

    private class Content(val heading: String, val blocks: List<BlockRecord>, val tags: List<String>, val attachments: Map<String, AttachmentRecord>)

    private inner class Run(val groups: List<Group>, val tagNames: Map<String, String>, val onProgress: (TransferProgress) -> Unit) {
        val problems = mutableListOf<String>()
        var attachments = 0
        private val total = groups.sumOf { it.notes.size }
        private var done = 0

        suspend fun content(group: Group, note: NoteRecord): Content {
            currentCoroutineContext().ensureActive()
            if (done % 10 == 0) onProgress(TransferProgress(group.item.name, done, done.toFloat() / total))
            done++
            val blocks = db.blocks().forNote(note.id)
            val used = blocks.mapNotNull { it.attachmentId }.toSet()
            return Content(
                noteHeading(note.title, blocks), blocks, db.noteTags().forNote(note.id).mapNotNull { tagNames[it.tagId] },
                if (used.isEmpty()) emptyMap() else db.attachments().forNote(note.id).filter { it.id in used }.associateBy { it.id },
            )
        }

        /** Plik z telefonu albo (tymczasowo) z serwera; false — nie udało się. Pobrane oryginały nie zostają w telefonie. */
        suspend fun withFile(sha256: String, action: suspend (File) -> Unit): Boolean {
            val local = blobs.file(sha256)
            if (local.isFile) {
                action(local)
                return true
            }
            val tmp = File(tempDir, "$sha256.eksport")
            try {
                try {
                    download(sha256, tmp)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Export", "Brak pliku $sha256", e)
                    return false
                }
                action(tmp)
                return true
            } finally {
                tmp.delete()
            }
        }

        fun missing(content: Content, fileName: String) {
            problems += "„${content.heading.ifEmpty { "Bez tytułu" }}”: $fileName"
        }
    }

    /** [create] otwiera plik o podanej nazwie; zamyka go eksport. */
    suspend fun export(
        format: TransferFormat, notebookIds: Set<String>, onProgress: (TransferProgress) -> Unit = {}, create: suspend (fileName: String) -> OutputStream,
    ): ExportResult = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val groups = notes.observeNotebooks().first().filter { it.notebook.id in notebookIds }.map { item ->
            Group(item, db.notes().inNotebook(item.notebook.id).filter { it.trashedAt == null }.sortedBy { it.createdAt })
        }
        val run = Run(groups, db.tags().all().associate { it.id to it.name }, onProgress)
        val files = when (format) {
            TransferFormat.MINDSPEN -> native(run, create)
            TransferFormat.ENEX -> enex(run, create)
        }
        ExportResult(files, run.attachments, run.problems)
    }

    // ------------------------------------------------------------------ .mindspen (web/FORMAT.md)

    private suspend fun native(run: Run, create: suspend (String) -> OutputStream): List<ExportedFile> {
        if (run.groups.isEmpty()) return emptyList()
        val total = run.groups.sumOf { it.notes.size }
        val name = run.groups.singleOrNull()?.item?.name ?: "Mind's Pen ${LocalDate.now()}"
        val fileName = exportFileName(name, TransferFormat.MINDSPEN.extension)
        ZipOutputStream(create(fileName).buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(NativeFormat.MANIFEST))
            zip.write(manifest(run.groups, total).toString().toByteArray())
            zip.closeEntry()
            // Notatki zbieramy obok: ZIP zapisuje się po kolei, a pliki idą w trakcie
            val lines = File.createTempFile("notatki-", ".tmp", tempDir)
            try {
                val added = mutableSetOf<String>()
                lines.bufferedWriter().use { out ->
                    for (group in run.groups) for (note in group.notes) {
                        val content = run.content(group, note)
                        out.append(note(note, content).toString()).append('\n')
                        for (a in content.attachments.values) for (sha in listOfNotNull(a.sha256, a.thumbnailSha256)) {
                            if (!added.add(sha)) continue
                            val ok = run.withFile(sha) { file ->
                                zip.setLevel(Deflater.NO_COMPRESSION) // zdjęcia są już skompresowane
                                zip.putNextEntry(ZipEntry(NativeFormat.filePath(sha)))
                                file.inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                            // Bez miniatury notatka jest nadal kompletna — nie ma czego zgłaszać
                            if (sha == a.sha256) if (ok) run.attachments++ else run.missing(content, a.fileName)
                        }
                    }
                }
                zip.setLevel(Deflater.DEFAULT_COMPRESSION)
                zip.putNextEntry(ZipEntry(NativeFormat.NOTES))
                lines.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            } finally {
                lines.delete()
            }
        }
        return listOf(ExportedFile(fileName, total))
    }

    private fun manifest(groups: List<Group>, total: Int): JsonObject = buildJsonObject {
        put("format", "mindspen")
        put("version", NativeFormat.VERSION)
        put("app", version)
        put("exportedAt", Instant.now().toString())
        put("notes", total)
        putJsonArray("notebooks") {
            for (g in groups) add(buildJsonObject {
                put("id", g.item.notebook.id)
                put("name", g.item.name)
                if (g.item.isInbox) put("inbox", true)
                g.item.notebook.icon?.let { put("icon", it) }
            })
        }
    }

    /** Notatka bez pól domyślnych; grupy i kopie konfliktowe numerami zamiast identyfikatorów. */
    private fun note(note: NoteRecord, content: Content): JsonObject = buildJsonObject {
        put("id", note.id)
        put("notebook", note.notebookId)
        note.title?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
        if (note.pinned) put("pinned", true)
        put("createdAt", note.createdAt)
        put("editedAt", note.editedAt)
        if (content.tags.isNotEmpty()) putJsonArray("tags") { content.tags.forEach { add(it) } }
        val index = content.blocks.withIndex().associate { (i, b) -> b.id to i }
        val groups = mutableMapOf<String, Int>()
        putJsonArray("blocks") {
            for (b in content.blocks) add(buildJsonObject {
                if (b.type != "paragraph") put("type", b.type)
                if (b.text.isNotEmpty()) put("text", b.text)
                if (b.marks.isNotEmpty()) put("marks", AppJson.encodeToJsonElement(b.marks))
                b.level?.let { put("level", it) }
                if (b.indent != 0) put("indent", b.indent)
                if (b.checked) put("checked", true)
                b.language?.let { put("language", it) }
                b.groupId?.let { put("group", groups.getOrPut(it) { groups.size + 1 }) }
                b.conflictOf?.let(index::get)?.let { put("conflictOf", it) }
                b.attachmentId?.let(content.attachments::get)?.let { a ->
                    put("file", buildJsonObject {
                        put("sha256", a.sha256)
                        put("mimeType", a.mimeType)
                        put("fileName", a.fileName)
                        put("size", a.size)
                        a.width?.let { put("width", it) }
                        a.height?.let { put("height", it) }
                        a.thumbnailSha256?.let { put("thumbnail", it) }
                    })
                }
            })
        }
    }

    // ------------------------------------------------------------------ .enex

    /** Plik na każdy niepusty notatnik: Evernote robi z pliku notatnik o tej samej nazwie. */
    private suspend fun enex(run: Run, create: suspend (String) -> OutputStream): List<ExportedFile> {
        val used = mutableSetOf<String>()
        return run.groups.filter { it.notes.isNotEmpty() }.map { group ->
            val fileName = exportFileName(group.item.name, TransferFormat.ENEX.extension, used)
            create(fileName).buffered().use { out ->
                EnexWriter.header(out, version)
                for (note in group.notes) enexNote(run, out, note, run.content(group, note))
                EnexWriter.footer(out)
            }
            ExportedFile(fileName, group.notes.size)
        }
    }

    private suspend fun enexNote(run: Run, out: OutputStream, note: NoteRecord, content: Content) {
        // Treść wskazuje pliki skrótem MD5 i stoi przed nimi, więc pobrane pliki muszą doczekać końca notatki
        val kept = mutableListOf<File>()
        try {
            val media = mutableMapOf<String, EnmlMedia>()
            val resources = mutableListOf<EnexResource>()
            for ((sha, same) in content.attachments.values.groupBy { it.sha256 }) {
                val a = same.first()
                var hash: String? = null
                val ok = run.withFile(sha) { file ->
                    val stable = if (file == blobs.file(sha)) file else File(tempDir, "$sha.notatka").also { file.copyTo(it, overwrite = true); kept += it }
                    hash = md5(stable)
                    resources += EnexResource(stable, a.mimeType, a.fileName, a.width, a.height)
                }
                if (ok) run.attachments++ else run.missing(content, a.fileName)
                same.forEach { media[it.id] = EnmlMedia(hash, it.mimeType, it.fileName) }
            }
            val lines = content.blocks.map { EnmlLine(it.type, it.text, it.marks, it.level, it.indent, it.checked, it.attachmentId) }
            val enml = EnexWriter.enml(lines) { media[it] ?: EnmlMedia(null, "", "załącznik") }
            EnexWriter.note(out, content.heading, note.createdAt, note.editedAt, content.tags, enml, resources)
        } finally {
            kept.forEach { it.delete() }
        }
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
