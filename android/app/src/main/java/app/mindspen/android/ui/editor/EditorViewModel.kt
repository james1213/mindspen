package app.mindspen.android.ui.editor

import android.util.Log
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import kotlinx.coroutines.launch
import kotlinx.serialization.json.encodeToJsonElement
import android.net.Uri
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.BlockShortcuts
import app.mindspen.android.core.Ids
import app.mindspen.android.core.TextEdits
import app.mindspen.android.data.BlockRecord
import app.mindspen.android.data.FileTooLargeException
import app.mindspen.android.data.ImportedFile
import app.mindspen.android.data.Mark
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.NotesRepository.Companion.obj

private val LIST_TYPES = setOf("bullet", "numbered", "checkbox")

/**
 * Blok w edytorze. Tekst żyje w [TextFieldState] — zmiany z klawiatury, skróty i podział bloku
 * dzieją się w jednej transakcji pola, więc klawiatura nie gubi znaków nawet przy bardzo szybkim pisaniu.
 */
class EditorBlock(
    val id: String,
    type: String,
    level: Int?,
    indent: Int,
    checked: Boolean,
    text: String,
    marks: List<Mark>,
    val conflictOf: String?,
    val attachmentId: String? = null,
) {
    var type by mutableStateOf(type)
    var level by mutableStateOf(level)
    var indent by mutableStateOf(indent)
    var checked by mutableStateOf(checked)
    var marks by mutableStateOf(marks)
    val state = TextFieldState(text)
    val text: String get() = state.text.toString()
}

data class FocusRequest(val blockId: String, val token: Long = System.nanoTime())

/**
 * Edytor blokowy. Interfejs zmienia się od razu, a zapisy do bazy idą po kolei przez kolejkę
 * działającą w zasięgu aplikacji — nic nie ginie nawet po wyjściu z ekranu w trakcie pisania.
 */
class EditorViewModel(
    private val repo: NotesRepository,
    private val appScope: CoroutineScope,
    val noteId: String,
    isNew: Boolean,
    /** Przygotowanie pliku (zmniejszenie zdjęcia, skrót, zapis w telefonie) — AttachmentImporter. */
    private val importFile: suspend (Uri) -> ImportedFile = { error("brak") },
) : ViewModel() {

    val blocks = mutableStateListOf<EditorBlock>()
    var focus by mutableStateOf<FocusRequest?>(null)
        private set
    var focusedId by mutableStateOf<String?>(null)
        private set
    var pinned by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    /** Tylko czytanie: rola „viewer” w notatniku albo notatka w koszu — edytor niczego nie tworzy ani nie zapisuje. */
    var readOnly by mutableStateOf(true)
        private set
    /** Krótki komunikat dla użytkownika (np. plik za duży). */
    var message by mutableStateOf<String?>(null)
        private set

    private val ops = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val textSaves = mutableMapOf<String, Job>()
    /** Bloki ze zmianami jeszcze niezapisanymi w bazie — zmiany z bazy ich nie nadpisują. */
    private val pendingWrites = mutableMapOf<String, Int>()
    private val deleted = mutableSetOf<String>()

    /** Tytuł notatki: pusty = tytułem jest pierwsza linijka (pokazywana jako podpowiedź). */
    val titleState = TextFieldState()
    var titleFocused = false
    private var savedTitle: String? = null
    /** Podpowiedź w pustym polu tytułu: pierwsza niepusta linijka. */
    val autoTitle: String get() = blocks.firstOrNull { it.text.isNotBlank() }?.text?.trim().orEmpty()
    private var importsInProgress = 0
    private val transformations = mutableMapOf<String, InputTransformation>()

    init {
        appScope.launch(Dispatchers.Main.immediate) {
            for (op in ops) runCatching { op() }.onFailure { Log.e("Editor", "Zapis nieudany", it) }
        }
        viewModelScope.launch {
            val note = repo.note(noteId)
            pinned = note?.pinned ?: false
            savedTitle = note?.title
            titleState.setTextAndPlaceCursorAtEnd(note?.title.orEmpty())
            // Zapis tytułu po krótkiej przerwie w pisaniu
            launch { snapshotFlow { titleState.text.toString() }.drop(1).collectLatest { delay(600); saveTitle() } }
            // Tytuł zmieniony na innym urządzeniu — gdy nikt akurat nie pisze w tym polu
            launch {
                repo.observeNote(noteId).collect { n ->
                    if (n != null && !titleFocused && n.title != savedTitle) {
                        savedTitle = n.title
                        titleState.setTextAndPlaceCursorAtEnd(n.title.orEmpty())
                    }
                }
            }
            readOnly = repo.observeReadOnly(noteId).first()
            blocks += repo.blocks(noteId).map(::toEditor)
            if (blocks.isEmpty() && !readOnly) appendParagraph()
            loaded = true
            if (isNew && !readOnly) blocks.lastOrNull()?.let { requestFocus(it, it.text.length) }
            launch { repo.observeReadOnly(noteId).collect { readOnly = it } }
            repo.observeBlocks(noteId).collect(::merge)
        }
    }

    // ------------------------------------------------------------------ pisanie

    /**
     * Reguły pisania dla bloku: Enter dzieli blok, skróty Markdown zmieniają typ, formatowanie
     * przesuwa się razem z tekstem. Wszystko w tej samej transakcji co znak z klawiatury.
     */
    fun inputTransformation(block: EditorBlock): InputTransformation =
        transformations.getOrPut(block.id) { InputTransformation { transform(block) } }

    private fun TextFieldBuffer.transform(block: EditorBlock) {
        val old = originalText.toString()
        val new = asCharSequence().toString()
        if (new == old) return
        val adjusted = TextEdits.adjustMarks(old, new, block.marks)

        val k = new.indexOf('\n')
        if (k >= 0) {
            val before = new.substring(0, k)
            val after = new.substring(k + 1)
            val listLike = block.type in LIST_TYPES
            if (listLike && before.isEmpty() && after.isEmpty()) {
                // Enter w pustym punkcie listy kończy listę
                replace(0, length, "")
                block.marks = emptyList()
                post { changeType(block, "paragraph", null) }
                return
            }
            replace(0, length, before)
            block.marks = TextEdits.splitMarks(adjusted, k).first
            val afterMarks = TextEdits.splitMarks(adjusted, k + 1).second
            post { splitAfter(block, after, afterMarks, if (listLike) block.type else "paragraph", if (listLike) block.indent else 0) }
            return
        }

        if (block.type == "paragraph") {
            BlockShortcuts.detect(new)?.let { m ->
                val removed = new.length - m.text.length
                replace(0, removed, "")
                block.marks = adjusted.map { it.copy(start = it.start - removed, end = it.end - removed) }
                    .filter { it.start >= 0 && it.end > it.start }
                post { changeType(block, m.type, m.level) }
                return
            }
        }

        block.marks = adjusted
        post { scheduleTextSave(block.id) }
    }

    /** Zmiany struktury wykonujemy po zakończeniu transakcji pola tekstowego. */
    private fun post(action: () -> Unit) {
        viewModelScope.launch(Dispatchers.Main) { action() }
    }

    private fun splitAfter(block: EditorBlock, after: String, afterMarks: List<Mark>, type: String, indent: Int) {
        val i = blocks.indexOf(block).takeIf { it >= 0 } ?: return
        saveText(block.id)
        // Wklejone wiele linii = wiele bloków
        val lines = after.split('\n')
        var anchor = block
        var index = i
        lines.forEachIndexed { n, line ->
            val created = EditorBlock(
                id = Ids.v7(), type = type, level = null, indent = indent, checked = false, text = line,
                marks = if (n == 0 && lines.size == 1) afterMarks else emptyList(), conflictOf = null,
            )
            index += 1
            blocks.add(index, created)
            enqueueCreate(afterId = anchor.id, block = created)
            anchor = created
        }
        requestFocus(anchor, if (lines.size == 1) 0 else anchor.text.length)
    }

    private fun changeType(block: EditorBlock, type: String, level: Int?) {
        block.type = type
        block.level = level
        if (type == "paragraph") block.indent = 0
        if (type != "checkbox") block.checked = false
        saveStructure(block)
    }

    /** Backspace na początku: najpierw zamienia blok w zwykły akapit, potem łączy z poprzednim. */
    fun onBackspaceAtStart(block: EditorBlock) {
        val i = blocks.indexOf(block).takeIf { it >= 0 } ?: return
        if (block.type != "paragraph") return changeType(block, "paragraph", null)
        if (i == 0) return
        val prev = blocks[i - 1]
        if (prev.type == "divider") {
            blocks.removeAt(i - 1)
            delete(prev.id)
            return
        }
        if (prev.type in NotesRepository.NON_TEXT) return // zdjęcia nie łączymy z tekstem
        val joinAt = prev.text.length
        val appended = block.text
        prev.state.edit {
            append(appended)
            selection = TextRange(joinAt)
        }
        prev.marks = prev.marks + block.marks.map { it.copy(start = it.start + joinAt, end = it.end + joinAt) }
        blocks.removeAt(i)
        textSaves.remove(block.id)?.cancel()
        saveText(prev.id)
        delete(block.id)
        requestFocus(prev, joinAt)
    }

    fun onFocusChanged(block: EditorBlock, focused: Boolean) {
        if (focused) focusedId = block.id
        else if (focusedId == block.id) {
            focusedId = null
            flushText(block.id)
        }
    }

    fun consumeFocus(request: FocusRequest) {
        if (focus == request) focus = null
    }

    // ------------------------------------------------------------------ pasek narzędzi i menu

    fun toggleChecked(block: EditorBlock) {
        block.checked = !block.checked
        saveStructure(block)
    }

    /** Przełącza typ bloku z fokusem (drugie dotknięcie wraca do akapitu). */
    fun toggleType(type: String) {
        val block = blocks.firstOrNull { it.id == focusedId } ?: blocks.lastOrNull() ?: return
        if (block.type == type) changeType(block, "paragraph", null)
        else changeType(block, type, if (type == "heading") 1 else null)
        requestFocus(block, block.state.selection.start)
    }

    /** Dotknięcie pustego miejsca pod notatką: kursor na końcu (albo nowy akapit za listą/nagłówkiem). */
    fun focusEnd() {
        if (readOnly) return
        val last = blocks.lastOrNull()
        when {
            last == null || last.type != "paragraph" -> requestFocus(appendParagraph(), 0)
            else -> requestFocus(last, last.text.length)
        }
    }

    // ------------------------------------------------------------------ zdjęcia i pliki

    /**
     * Dodaje pliki jako bloki za blokiem z kursorem. Działa w zasięgu aplikacji — wyjście z ekranu
     * w trakcie przygotowywania zdjęć niczego nie przerywa.
     */
    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        var anchorId = blocks.firstOrNull { it.id == focusedId }?.id ?: blocks.lastOrNull()?.id
        importsInProgress++
        appScope.launch(Dispatchers.Main.immediate) {
          try {
            val errors = mutableListOf<String>()
            for (uri in uris) {
                val imported = try {
                    importFile(uri)
                } catch (e: Exception) {
                    errors += if (e is FileTooLargeException) "Plik jest większy niż 100 MB." else "Nie udało się dodać pliku."
                    continue
                }
                val b = EditorBlock(Ids.v7(), if (imported.isImage) "image" else "file", null, 0, false, "", emptyList(),
                    null, Ids.v7())
                val index = anchorId?.let { id -> blocks.indexOfFirst { it.id == id } + 1 } ?: 0
                blocks.add(index.coerceIn(0, blocks.size), b)
                val after = anchorId
                enqueue(b.id) { repo.addAttachment(noteId, after, imported, b.id, b.attachmentId!!) }
                anchorId = b.id
            }
            if (errors.isNotEmpty()) message = errors.distinct().joinToString(" ")
            // Za ostatnim zdjęciem pusty akapit, żeby od razu dało się pisać dalej
            val i = blocks.indexOfFirst { it.id == anchorId }
            if (i < 0 || blocks[i].type !in NotesRepository.NON_TEXT) return@launch
            val next = blocks.getOrNull(i + 1)
            if (next != null && next.type !in NotesRepository.NON_TEXT) {
                requestFocus(next, 0)
            } else {
                val p = EditorBlock(Ids.v7(), "paragraph", null, 0, false, "", emptyList(), null)
                blocks.add(i + 1, p)
                enqueueCreate(afterId = anchorId, block = p)
                requestFocus(p, 0)
            }
          } finally {
            importsInProgress--
          }
        }
    }

    fun removeAttachment(block: EditorBlock) {
        blocks.remove(block)
        deleted += block.id
        enqueue(block.id) { repo.deleteAttachmentBlock(noteId, block.id) }
        if (blocks.isEmpty()) appendParagraph()
    }

    fun consumeMessage() {
        message = null
    }

    fun togglePin() {
        pinned = !pinned
        val value = pinned
        ops.trySend { repo.setPinned(noteId, value) }
    }

    fun moveToTrash() {
        flushAll()
        ops.trySend { repo.moveToTrash(noteId) }
    }

    fun saveTitle() {
        if (readOnly) return
        val value = titleState.text.toString().replace(Regex("\\s+"), " ").trim().take(200).ifEmpty { null }
        if (value == savedTitle) return
        savedTitle = value
        enqueue("title") { repo.setTitle(noteId, value) }
    }

    /** Enter w polu tytułu: kursor na początek pierwszego bloku tekstu. */
    fun focusStart() {
        val first = blocks.firstOrNull { it.type !in NotesRepository.NON_TEXT }
        if (first != null) requestFocus(first, 0) else if (!readOnly) requestFocus(appendParagraph(), 0)
    }

    override fun onCleared() {
        saveTitle()
        flushAll()
        // Zdjęcie jeszcze się przygotowuje — notatka nie jest „pusta”, nawet jeśli nie ma w niej tekstu
        if (importsInProgress == 0) ops.trySend { repo.discardIfEmpty(noteId) }
        ops.close()
    }

    // ------------------------------------------------------------------ zapisy

    private fun scheduleTextSave(id: String) {
        textSaves.remove(id)?.cancel()
        textSaves[id] = viewModelScope.launch {
            delay(400)
            textSaves.remove(id)
            saveText(id)
        }
    }

    private fun flushText(id: String) {
        if (textSaves.remove(id)?.also { it.cancel() } != null) saveText(id)
    }

    private fun flushAll() = textSaves.keys.toList().forEach(::flushText)

    private fun saveText(id: String) {
        val b = blocks.firstOrNull { it.id == id } ?: return
        val text = b.text
        val marks = b.marks
        enqueue(id) { repo.updateText(noteId, id, text, marks) }
    }

    private fun saveStructure(b: EditorBlock) {
        textSaves.remove(b.id)?.cancel()
        val patch = obj(
            "type" to b.type, "level" to b.level, "indent" to b.indent, "checked" to b.checked,
            "text" to b.text, "marks" to AppJson.encodeToJsonElement(b.marks),
        )
        enqueue(b.id) { repo.updateBlock(noteId, b.id, patch) }
    }

    private fun enqueueCreate(afterId: String?, block: EditorBlock) {
        val type = block.type
        val text = block.text
        val marks = block.marks
        val level = block.level
        val indent = block.indent
        enqueue(block.id) { repo.insertBlockAfter(noteId, afterId, type, text, marks, level, indent, block.id) }
    }

    private fun delete(id: String) {
        deleted += id
        enqueue(id) { repo.deleteBlock(noteId, id) }
    }

    private fun appendParagraph(): EditorBlock {
        val b = EditorBlock(Ids.v7(), "paragraph", null, 0, false, "", emptyList(), null)
        val after = blocks.lastOrNull()?.id
        blocks += b
        enqueueCreate(after, b)
        return b
    }

    private fun enqueue(id: String, op: suspend () -> Unit) {
        pendingWrites[id] = (pendingWrites[id] ?: 0) + 1
        val queued = ops.trySend {
            try {
                op()
            } finally {
                val left = (pendingWrites[id] ?: 1) - 1
                if (left <= 0) pendingWrites.remove(id) else pendingWrites[id] = left
            }
        }
        // Ekran już zamknięty (np. zdjęcie przygotowywało się w tle) — zapis i tak musi się odbyć
        if (queued.isFailure) appScope.launch { runCatching { op() }.onFailure { Log.e("Editor", "Zapis nieudany", it) } }
    }

    private fun requestFocus(block: EditorBlock, cursor: Int) {
        block.state.edit { selection = TextRange(cursor.coerceIn(0, length)) }
        focus = FocusRequest(block.id)
    }

    // ------------------------------------------------------------------ zmiany z innych urządzeń

    private fun isBusy(id: String) = id == focusedId || id in textSaves || (pendingWrites[id] ?: 0) > 0

    /** Nakłada zmiany z bazy (np. z synchronizacji) na bloki, których użytkownik akurat nie edytuje. */
    private fun merge(db: List<BlockRecord>) {
        val dbIds = db.mapTo(HashSet()) { it.id }
        blocks.removeAll { it.id !in dbIds && !isBusy(it.id) }
        deleted.retainAll(dbIds)
        var previous = -1
        for (rec in db) {
            if (rec.id in deleted) continue
            val i = blocks.indexOfFirst { it.id == rec.id }
            if (i >= 0) {
                if (!isBusy(rec.id)) apply(blocks[i], rec)
                previous = i
            } else {
                previous += 1
                blocks.add(previous.coerceAtMost(blocks.size), toEditor(rec))
            }
        }
        if (blocks.isEmpty() && loaded && !readOnly) appendParagraph()
    }

    private fun apply(b: EditorBlock, rec: BlockRecord) {
        if (b.text != rec.text) {
            b.state.edit {
                val sel = selection
                replace(0, length, rec.text)
                selection = TextRange(minOf(sel.start, rec.text.length), minOf(sel.end, rec.text.length))
            }
        }
        if (b.type != rec.type) b.type = rec.type
        if (b.level != rec.level) b.level = rec.level
        if (b.indent != rec.indent) b.indent = rec.indent
        if (b.checked != rec.checked) b.checked = rec.checked
        if (b.marks != rec.marks) b.marks = rec.marks
    }

    private fun toEditor(r: BlockRecord) =
        EditorBlock(r.id, r.type, r.level, r.indent, r.checked, r.text, r.marks, r.conflictOf, r.attachmentId)
}
