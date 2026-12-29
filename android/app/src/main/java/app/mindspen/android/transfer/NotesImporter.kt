package app.mindspen.android.transfer

import app.mindspen.android.data.AppDatabase
import app.mindspen.android.data.AttachmentImporter
import app.mindspen.android.data.BlobStore
import app.mindspen.android.data.FileTooLargeException
import app.mindspen.android.data.ImportedBlock
import app.mindspen.android.data.ImportedFile
import app.mindspen.android.data.ImportedNote
import app.mindspen.android.data.Mark
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.PendingUpload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Plik wybrany do importu. */
class ImportSource(val name: String, val size: Long?, val open: () -> InputStream)

/**
 * Import plików .mindspen i .enex — odpowiednik web/src/import/importFiles.ts i web/src/native/nativeImport.ts.
 * Bez wskazanego notatnika .enex trafia do nowego notatnika o nazwie pliku, a .mindspen do notatników takich jak w pliku.
 */
class NotesImporter(
    private val db: AppDatabase,
    private val notes: NotesRepository,
    private val blobs: BlobStore,
    private val attachments: AttachmentImporter,
    private val tempDir: File,
) {
    suspend fun import(
        sources: List<ImportSource>, notebookId: String? = null, skipExisting: Boolean = true, onProgress: (TransferProgress) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val run = Run(notebookId, skipExisting, onProgress)
        try {
            for (source in sources) {
                currentCoroutineContext().ensureActive()
                try {
                    if (isZip(source)) run.native(source) else run.enex(source)
                } catch (e: TransferException) {
                    run.problems += "„${source.name}”: ${e.message}"
                }
                run.flush()
            }
        } finally {
            // Także po przerwaniu: przetworzone notatki (ich pliki są już zapisane) trafiają do bazy
            withContext(NonCancellable) { run.flush() }
            notes.changed()
        }
        run.result()
    }

    /** ZIP zaczyna się od „PK” — tym różni się .mindspen od tekstowego .enex (nazwa pliku nie ma znaczenia). */
    private fun isZip(source: ImportSource): Boolean = source.open().use { it.read() == 'P'.code && it.read() == 'K'.code }

    private inner class Run(val target: String?, val skipExisting: Boolean, val onProgress: (TransferProgress) -> Unit) {
        val problems = mutableListOf<String>()
        private var imported = 0
        private var files = 0
        private var tables = 0
        private var encrypted = 0
        private var skipped = 0
        private var batch = mutableListOf<ImportedNote>()
        private var batchLines = 0

        fun result() = ImportResult(imported, files, tables, encrypted, skipped, problems)

        suspend fun flush() {
            if (batch.isEmpty()) return
            val ready = batch
            batch = mutableListOf()
            batchLines = 0
            notes.importNotes(ready)
            imported += ready.size
        }

        private suspend fun add(note: ImportedNote) {
            batch += note
            batchLines += note.blocks.size + 1
            if (batch.size >= BATCH_NOTES || batchLines >= BATCH_LINES) flush()
        }

        // -------------------------------------------------------------- .mindspen

        suspend fun native(source: ImportSource) {
            // ZIP czyta się od spisu treści na końcu, więc plik z innej aplikacji (np. Dysku) musi najpierw być w całości tutaj
            val file = File.createTempFile("import-", ".zip", tempDir)
            try {
                source.open().use { input -> file.outputStream().use { input.copyTo(it) } }
                ZipFile(file).use { nativeNotes(source, it) }
            } catch (_: ZipException) {
                throw TransferException("plik jest uszkodzony albo niepełny")
            } finally {
                file.delete()
            }
        }

        private suspend fun nativeNotes(source: ImportSource, zip: ZipFile) {
            val manifest = zip.getEntry(NativeFormat.MANIFEST)?.let { e -> zip.getInputStream(e).use { it.readBytes().decodeToString() } }
            val notebooks = NativeFormat.notebooks(manifest.orEmpty())
            val entry = zip.getEntry(NativeFormat.NOTES) ?: throw TransferException("plik jest uszkodzony albo niepełny")
            fun reader() = zip.getInputStream(entry).bufferedReader()
            val total = reader().useLines { lines -> lines.count { it.isNotBlank() } }
            val exists: suspend (NativeNote) -> Boolean = if (skipExisting) existing() else { _ -> false }
            // Notatników nie tworzymy, jeśli nie ma nic do dodania
            var match: Notebooks? = if (target == null && total == 0) match(notebooks) else null
            var damaged = 0
            var done = 0
            reader().use { lines ->
                while (true) {
                    val line = lines.readLine() ?: break
                    if (line.isBlank()) continue
                    currentCoroutineContext().ensureActive()
                    if (done % 10 == 0) onProgress(TransferProgress(source.name, done, done.toFloat() / total))
                    done++
                    val note = NativeFormat.note(line)
                    if (note == null) {
                        damaged++
                        continue
                    }
                    if (exists(note)) {
                        skipped++
                        continue
                    }
                    val notebookId = target ?: (match ?: match(notebooks).also { match = it }).let { it.ids[note.notebook] ?: it.inbox }
                    add(ImportedNote(notebookId, note.title, note.pinned, note.createdAt, note.editedAt, note.tags, note.blocks.map { line(zip, note, it) }))
                }
            }
            if (damaged > 0) problems += "„${source.name}”: pominięto uszkodzone notatki ($damaged)"
        }

        private suspend fun line(zip: ZipFile, note: NativeNote, b: NativeBlock): ImportedBlock {
            val block = ImportedBlock(b.type, b.text, b.marks, b.level, b.indent, b.checked, b.language, b.group, b.conflictOf)
            val f = b.file ?: return block
            val size = store(zip, f.sha256)
            if (size == null) {
                // Linia zostaje, żeby było widać, że czegoś brakuje
                problems += "„${note.title ?: "Bez tytułu"}”: brakuje pliku ${f.fileName}"
                val text = "[Brak pliku: ${f.fileName}]" + if (b.text.isEmpty()) "" else " ${b.text}"
                return block.copy(type = "paragraph", text = text, marks = emptyList())
            }
            files++
            val thumbnail = f.thumbnail?.takeIf { store(zip, it) != null }
            return block.copy(file = ImportedFile(b.type == "image", f.sha256, f.mimeType, f.fileName, size, f.width, f.height, thumbnail))
        }

        /** Zapisuje plik bez żadnych zmian i dodaje do wysyłki; null — nie ma go w archiwum albo jest uszkodzony. */
        private suspend fun store(zip: ZipFile, sha256: String): Long? {
            val entry = zip.getEntry(NativeFormat.filePath(sha256)) ?: return null
            if (!blobs.has(sha256) && zip.getInputStream(entry).use { blobs.write(it) }.first != sha256) return null
            db.uploads().upsert(PendingUpload(sha256, System.currentTimeMillis()))
            return blobs.file(sha256).length()
        }

        /** Rozpoznaje notatki, które już tu są: to samo id albo ta sama chwila utworzenia i tytuł (kopia z wcześniejszego importu). */
        private suspend fun existing(): suspend (NativeNote) -> Boolean {
            val live = db.notes().live()
            val ids = live.map { it.id }.toSet()
            val byTime = live.groupBy { NativeFormat.instant(it.createdAt)?.toEpochMilli() }
            return { note ->
                note.id in ids || byTime[note.createdAt.toEpochMilli()].orEmpty().any { here ->
                    noteHeading(here.title, db.blocks().forNote(here.id)) == noteHeading(note.title, note.blocks.map { it.type to it.text })
                }
            }
        }

        /**
         * Notatniki z pliku → notatniki tutaj: Skrzynka do Skrzynki, a pozostałe do notatnika o tym samym id albo nazwie,
         * o ile wolno mi w nim pisać; brakujące są tworzone.
         */
        private suspend fun match(wanted: List<NativeNotebook>): Notebooks {
            val mine = notes.observeNotebooks().first().filter { it.canEdit }
            val inbox = mine.firstOrNull { it.isInbox }?.notebook?.id ?: throw TransferException("nie ma jeszcze Skrzynki — poczekaj na synchronizację")
            val regular = mine.filter { !it.isInbox }
            val taken = mutableSetOf<String>()
            val ids = wanted.associate { nb ->
                val id = (if (nb.inbox) inbox else null)
                    ?: regular.firstOrNull { it.notebook.id == nb.id }?.notebook?.id
                    // Dwa notatniki o tej samej nazwie w pliku nie mogą skleić się w jeden
                    ?: regular.firstOrNull { it.notebook.id !in taken && it.name.equals(nb.name, ignoreCase = true) }?.notebook?.id
                    ?: notes.createNotebook(nb.name, nb.icon)
                taken += id
                nb.id to id
            }
            return Notebooks(ids, inbox)
        }

        // -------------------------------------------------------------- .enex

        suspend fun enex(source: ImportSource) {
            val job = currentCoroutineContext()
            var notebook = target
            var done = 0
            var read = 0L
            source.open().use { raw ->
                val input = object : FilterInputStream(raw) {
                    override fun read() = super.read().also { if (it >= 0) read++ }
                    override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { if (it > 0) read += it }
                }
                onProgress(TransferProgress(source.name, 0, source.size?.let { 0f }))
                // Parser woła zwykłą funkcję, a zapis jest w korutynie; jesteśmy w wątku IO, więc można na niego poczekać
                EnexReader(tempDir).read(input) { note ->
                    job.ensureActive()
                    runBlocking {
                        val id = notebook ?: notes.createNotebook(notebookNameFor(source.name)).also { notebook = it }
                        add(convert(note, id))
                    }
                    done++
                    if (done % 5 == 0) onProgress(TransferProgress(source.name, done, source.size?.takeIf { it > 0 }?.let { (read.toFloat() / it).coerceAtMost(1f) }))
                }
            }
        }

        private suspend fun convert(note: EnexNote, notebookId: String): ImportedNote {
            val content = EnmlReader.read(note.content)
            tables += content.tables
            encrypted += content.encrypted
            val byHash = note.files.associateBy { it.hash }
            val ready = mutableMapOf<String, ImportedFile?>()
            suspend fun file(f: EnexFile): ImportedFile? {
                if (f.hash in ready) return ready[f.hash]
                val name = f.fileName ?: "${if (f.mimeType.startsWith("image/")) "zdjecie" else "plik"}.${EXTENSIONS[f.mimeType] ?: "bin"}"
                val imported = try {
                    attachments.import(f.file, name, f.mimeType).also { files++ }
                } catch (_: FileTooLargeException) {
                    problems += "„${note.title.ifEmpty { "Bez tytułu" }}”: plik $name jest większy niż 100 MB — pominięty"
                    null
                }
                ready[f.hash] = imported
                return imported
            }

            val lines = mutableListOf<ImportedBlock>()
            for (b in content.blocks) {
                if (b.media != null) {
                    byHash[b.media]?.let { file(it) }?.let { lines += ImportedBlock(b.type, file = it) }
                    continue
                }
                val text = b.text.take(MAX_TEXT)
                val marks = b.marks.map { it.copy(end = minOf(it.end, text.length)) }.filter { it.end > it.start }.take(MAX_MARKS)
                lines += ImportedBlock(b.type, text, marks, b.level, b.indent, b.checked)
            }
            // Pliki dołączone do notatki, ale niewstawione w treść — na końcu
            for (f in note.files) if (f.hash !in ready) file(f)?.let { lines += ImportedBlock("file", file = it) }
            // Artykuł zapisany z internetu — adres źródła na końcu
            val url = note.sourceUrl
            if (url != null && WEB.containsMatchIn(url) && url.length <= 2048 && lines.none { url in it.text }) {
                val label = "Źródło: "
                lines += ImportedBlock("paragraph", label + url, listOf(Mark("link", label.length, label.length + url.length, href = url)))
            }
            val title = SPACES.replace(note.title, " ").trim().take(200).ifEmpty { null }
            return ImportedNote(notebookId, title, false, note.created, note.updated ?: note.created, note.tags, lines)
        }
    }

    private class Notebooks(val ids: Map<String, String>, val inbox: String)

    companion object {
        /** Limity serwera (PatchValidator): tekst linii i liczba formatowań. */
        private const val MAX_TEXT = 100_000
        private const val MAX_MARKS = 2000
        /** Wielkość paczki zapisu: tyle notatek albo tyle linii (co pierwsze). */
        private const val BATCH_NOTES = 100
        private const val BATCH_LINES = 2000
        private val SPACES = Regex("\\s+")
        private val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)
        private val EXTENSIONS = mapOf(
            "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "application/pdf" to "pdf",
            "audio/mpeg" to "mp3", "audio/wav" to "wav", "audio/amr" to "amr", "text/plain" to "txt",
        )

        /** Nazwa notatnika z nazwy pliku: „Przepisy.enex” → „Przepisy”. */
        fun notebookNameFor(fileName: String): String =
            fileName.replace(Regex("\\.enex$", RegexOption.IGNORE_CASE), "").replace(Regex("_+"), " ").trim().ifEmpty { "Evernote" }.take(200)
    }
}
