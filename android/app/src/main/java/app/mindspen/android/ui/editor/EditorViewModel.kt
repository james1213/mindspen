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
import app.mindspen.android.core.MarkOps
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

/** Stan bloku do Cofnij/Ponów. */
private data class SnapBlock(
    val id: String, val type: String, val level: Int?, val indent: Int, val checked: Boolean, val text: String,
    val marks: List<Mark>, val conflictOf: String?, val attachmentId: String?,
)

private class Snapshot(var blocks: List<SnapBlock>, var focusId: String?)

private const val HISTORY_LIMIT = 100
/** Pisanie w tym samym bloku z przerwami krótszymi niż tyle ms to jeden krok cofania. */
private const val TYPING_GROUP_MS = 1200L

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

    // Historia Cofnij/Ponów: stany notatki sprzed zmian
    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var lastTyping: Pair<String, Long>? = null
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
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
        checkpoint(typingIn = block.id)
        val adjusted = TextEdits.adjustMarks(old, new, block.marks)

        val k = new.indexOf('\n')
        if (k >= 0) {
            val before = new.substring(0, k)
            val after = new.substring(k + 1)
            val listLike = block.type in LIST_TYPES
            lastTyping = null // Enter zaraz po pisaniu cofa się razem z wpisanym tekstem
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
        checkpoint()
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
        checkpoint()
        block.checked = !block.checked
        saveStructure(block)
    }

    /** Przełącza typ bloku z fokusem (drugie dotknięcie wraca do akapitu). */
    fun toggleType(type: String) {
        val block = blocks.firstOrNull { it.id == focusedId } ?: blocks.lastOrNull() ?: return
        checkpoint()
        if (block.type == type) changeType(block, "paragraph", null)
        else changeType(block, type, if (type == "heading") 1 else null)
        requestFocus(block, block.state.selection.start)
    }

    /** Blok z kursorem i jego zaznaczenie (dla paska formatowania). */
    fun focusedBlock(): EditorBlock? = blocks.firstOrNull { it.id == focusedId }

    /** B / I / U / S / zakreślenie na zaznaczeniu bloku z kursorem. */
    fun toggleMark(type: String) {
        val b = focusedBlock() ?: return
        val sel = b.state.selection
        if (sel.collapsed) return
        checkpoint()
        b.marks = MarkOps.toggle(b.marks, type, sel.min, sel.max)
        saveText(b.id)
    }

    fun linkAt(b: EditorBlock): Mark? = MarkOps.linkAt(b.marks, b.state.selection.min)

    /** Kolor, czcionka albo rozmiar zaznaczenia ([value] = null — domyślny). */
    fun setStyle(type: String, value: String?) {
        val b = focusedBlock() ?: return
        val sel = b.state.selection
        if (sel.collapsed) return
        checkpoint()
        b.marks = MarkOps.setValue(b.marks, type, sel.min, sel.max, value)
        saveText(b.id)
    }

    /** Link na zakresie albo jego usunięcie (`href` = null). */
    fun setLink(b: EditorBlock, start: Int, end: Int, href: String?) {
        if (end <= start) return
        checkpoint()
        b.marks = MarkOps.setLink(b.marks, start, end, href)
        saveText(b.id)
        requestFocus(b, end)
    }

    /** Wcięcie punktu listy (0–6). */
    fun setIndent(b: EditorBlock, indent: Int) {
        if (b.type !in LIST_TYPES) return
        val value = indent.coerceIn(0, 6)
        if (value == b.indent) return
        checkpoint()
        b.indent = value
        saveStructure(b)
    }

    // ------------------------------------------------------------------ przeciąganie bloków

    /** Początek przeciągania: stan do cofnięcia. */
    fun beginDrag() = checkpoint()

    /** W trakcie przeciągania: lista zmienia kolejność od razu (animacja), zapis dopiero na końcu. */
    fun dragMove(fromId: String, toId: String) {
        val from = blocks.indexOfFirst { it.id == fromId }
        val to = blocks.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0) return
        blocks.add(to, blocks.removeAt(from))
    }

    /** Koniec przeciągania: nowa pozycja bloku między sąsiadami. */
    fun endDrag(id: String) {
        val i = blocks.indexOfFirst { it.id == id }
        if (i < 0) return
        val after = blocks.getOrNull(i - 1)?.id
        flushText(id)
        enqueue(id) { repo.moveBlock(noteId, id, after) }
    }

    // ------------------------------------------------------------------ Cofnij / Ponów

    /**
     * Zapamiętuje stan przed zmianą. Pisanie w jednym bloku łączy się w jeden krok (do przerwy ~1 s),
     * każda zmiana struktury to osobny krok.
     */
    private fun checkpoint(typingIn: String? = null) {
        if (readOnly || !loaded) return
        val now = System.currentTimeMillis()
        if (typingIn != null) {
            val last = lastTyping
            lastTyping = typingIn to now
            if (last != null && last.first == typingIn && now - last.second < TYPING_GROUP_MS) return
        } else {
            lastTyping = null
        }
        undoStack.addLast(snapshot())
        if (undoStack.size > HISTORY_LIMIT) undoStack.removeFirst()
        redoStack.clear()
        post { updateHistoryState() } // stan Compose zmieniamy poza transakcją pola tekstowego
    }

    private fun snapshot() = Snapshot(
        blocks.map { SnapBlock(it.id, it.type, it.level, it.indent, it.checked, it.text, it.marks, it.conflictOf, it.attachmentId) },
        focusedId,
    )

    private fun updateHistoryState() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun undo() {
        val target = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(snapshot())
        restore(target)
    }

    fun redo() {
        val target = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(snapshot())
        restore(target)
    }

    /**
     * Przywraca zapamiętany stan jako zwykłe zmiany: usuwa bloki, których w nim nie było, odtwarza brakujące
     * (z nowym id — usuniętego rekordu nie da się wskrzesić), poprawia treść i kolejność.
     */
    private fun restore(target: Snapshot) {
        flushAll()
        lastTyping = null
        val targetIds = target.blocks.mapTo(HashSet()) { it.id }
        for (b in blocks.toList()) if (b.id !in targetIds) {
            textSaves.remove(b.id)?.cancel()
            delete(b.id)
        }
        val current = blocks.associateBy { it.id }
        val keptIndex = blocks.filter { it.id in targetIds }.mapIndexed { i, b -> b.id to i }.toMap()
        val renamed = mutableMapOf<String, String>()
        val next = mutableListOf<EditorBlock>()
        var prevId: String? = null
        var lastKept = -1
        for (t in target.blocks) {
            val existing = current[t.id]
            if (existing == null) {
                val copy = EditorBlock(Ids.v7(), t.type, t.level, t.indent, t.checked, t.text, t.marks, t.conflictOf, t.attachmentId)
                renamed[t.id] = copy.id
                val after = prevId
                enqueue(copy.id) {
                    repo.insertBlockAfter(noteId, after, copy.type, copy.text, copy.marks, copy.level, copy.indent, copy.id,
                        copy.attachmentId, copy.checked)
                }
                next += copy
                prevId = copy.id
                continue
            }
            val index = keptIndex.getValue(t.id)
            if (index < lastKept) {
                val after = prevId
                enqueue(t.id) { repo.moveBlock(noteId, t.id, after) }
            } else {
                lastKept = index
            }
            val changed = existing.type != t.type || existing.level != t.level || existing.indent != t.indent ||
                existing.checked != t.checked || existing.text != t.text || existing.marks != t.marks
            if (changed) {
                existing.type = t.type
                existing.level = t.level
                existing.indent = t.indent
                existing.checked = t.checked
                existing.marks = t.marks
                if (existing.text != t.text) existing.state.edit { replace(0, length, t.text) }
                saveStructure(existing)
            }
            next += existing
            prevId = t.id
        }
        if (renamed.isNotEmpty()) {
            (undoStack + redoStack).forEach { snap ->
                snap.blocks = snap.blocks.map { b -> renamed[b.id]?.let { b.copy(id = it) } ?: b }
                snap.focusId = snap.focusId?.let { renamed[it] ?: it }
            }
        }
        blocks.clear()
        blocks.addAll(next)
        if (blocks.isEmpty()) appendParagraph()
        updateHistoryState()
        val focusId = target.focusId?.let { renamed[it] ?: it }
        blocks.firstOrNull { it.id == focusId && it.type !in NotesRepository.NON_TEXT }?.let { requestFocus(it, it.text.length) }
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
        checkpoint()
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
        // Rekord załącznika znika na serwerze — tego bloku nie da się przywrócić, więc nie ma go też w historii
        (undoStack + redoStack).forEach { snap -> snap.blocks = snap.blocks.filter { it.id != block.id } }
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
