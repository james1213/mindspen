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
import app.mindspen.android.core.RunEdit
import app.mindspen.android.core.RunLine
import app.mindspen.android.core.SaveDelay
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
    groupId: String? = null,
) {
    var type by mutableStateOf(type)
    /** Grupa („blok” do przesuwania); null = zwykły ciągły tekst. */
    var groupId by mutableStateOf(groupId)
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
    val marks: List<Mark>, val conflictOf: String?, val attachmentId: String?, val groupId: String?,
)

private class Snapshot(var blocks: List<SnapBlock>, var focusId: String?)

private const val HISTORY_LIMIT = 100
/** Pisanie w tym samym bloku z przerwami krótszymi niż tyle ms to jeden krok cofania. */
private const val TYPING_GROUP_MS = 1200L

/** Prośba o kursor dla elementu listy: bloku (tryb „każda linia osobno”) albo pola ciągłego tekstu. */
data class FocusRequest(val blockId: String, val token: Long = System.nanoTime())

/** Typy linii, które w trybie ciągłego tekstu łączą się w jedno pole. */
private val RUN_TYPES = setOf("paragraph", "heading", "bullet", "numbered", "checkbox", "quote")

/** Pole ciągłego tekstu: kolejne linie notatki (bloki [ids]) połączone znakiem nowej linii. */
class TextRun(val key: String) {
    val state = TextFieldState()
    var ids by mutableStateOf(emptyList<String>())
}

/** Element listy w edytorze: pole ciągłego tekstu albo pojedynczy blok (zdjęcie, plik, kod…). */
sealed interface EditorItem {
    val key: String
    val ids: List<String>
}

class RunItem(val run: TextRun) : EditorItem {
    override val key get() = run.key
    override val ids get() = run.ids
}

class BlockItem(val block: EditorBlock) : EditorItem {
    override val key get() = block.id
    override val ids get() = listOf(block.id)
}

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
    linesMode: Boolean = false,
) : ViewModel() {

    /** Tryb „każda linia osobno” (dawny edytor); domyślnie ciągły tekst. */
    var linesMode by mutableStateOf(linesMode)
        private set
    /** Elementy listy w trybie ciągłego tekstu. */
    var items by mutableStateOf<List<EditorItem>>(emptyList())
        private set
    private val runs = mutableMapOf<String, TextRun>()
    private val runTransforms = mutableMapOf<String, InputTransformation>()
    /** Pole ciągłego tekstu z kursorem. */
    var focusedRun by mutableStateOf<TextRun?>(null)
        private set
    /** Pole, którego zmianę z klawiatury właśnie przetwarzamy — jego tekstu nie wolno teraz zmieniać z zewnątrz. */
    private var transforming: TextRun? = null
    /** W trakcie przeciągania lista elementów zmienia się tylko na ekranie. */
    private var dragging = false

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
    /** Tekst czekający na zapis; [since] — od kiedy ([SaveDelay]). */
    private class WaitingSave(private val job: Job, val since: Long) {
        fun cancel() = job.cancel()
    }
    private val textSaves = mutableMapOf<String, WaitingSave>()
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
            launch {
                var since: Long? = null
                snapshotFlow { titleState.text.toString() }.drop(1).collectLatest {
                    val now = SaveDelay.now()
                    delay(SaveDelay.next(600, since ?: now.also { t -> since = t }, now))
                    since = null
                    saveTitle()
                }
            }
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
            syncRuns()
            loaded = true
            // Każda zmiana linii (z bazy, Cofnij, pasek narzędzi…) odświeża pola ciągłego tekstu
            launch {
                snapshotFlow {
                    blocks.map { listOf(it.id, it.type, it.groupId, it.conflictOf, it.state.text.toString()) }
                }.drop(1).collect { if (!dragging) syncRuns() }
            }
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
                groupId = block.groupId,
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
        val selected = selectedLines().map { it.first }
        if (selected.isNotEmpty()) {
            // Ciągły tekst: wszystkie zaznaczone linie naraz
            checkpoint()
            val all = selected.all { it.type == type }
            selected.forEach { if (all) changeType(it, "paragraph", null) else changeType(it, type, if (type == "heading") 1 else null) }
            return
        }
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
        val parts = selectedLines().filter { (_, from, to) -> to > from }
        if (parts.isNotEmpty()) {
            checkpoint()
            val all = parts.all { (b, from, to) -> MarkOps.has(b.marks, type, from, to) }
            for ((b, from, to) in parts) {
                val cleared = MarkOps.setValue(b.marks, type, from, to, null)
                b.marks = if (all) cleared else MarkOps.normalize(cleared + Mark(type, from, to))
                saveText(b.id)
            }
            return
        }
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
        val parts = selectedLines().filter { (_, from, to) -> to > from }
        if (parts.isNotEmpty()) {
            checkpoint()
            for ((b, from, to) in parts) {
                b.marks = MarkOps.setValue(b.marks, type, from, to, value)
                saveText(b.id)
            }
            return
        }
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
        // Linia przejmuje blok, w który ją upuszczono (albo z niego wychodzi)
        val b = blocks[i]
        val prev = blocks.getOrNull(i - 1)?.groupId
        val next = blocks.getOrNull(i + 1)?.groupId
        val group = when {
            b.groupId != null && (prev == b.groupId || next == b.groupId) -> b.groupId
            prev != null && prev == next -> prev
            else -> null
        }
        if (group != b.groupId) setGroup(b, group)
        fixSplitGroups()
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
        blocks.map { SnapBlock(it.id, it.type, it.level, it.indent, it.checked, it.text, it.marks, it.conflictOf, it.attachmentId, it.groupId) },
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
                val copy = EditorBlock(Ids.v7(), t.type, t.level, t.indent, t.checked, t.text, t.marks, t.conflictOf, t.attachmentId,
                    t.groupId)
                renamed[t.id] = copy.id
                val after = prevId
                enqueue(copy.id) {
                    repo.insertBlockAfter(noteId, after, copy.type, copy.text, copy.marks, copy.level, copy.indent, copy.id,
                        copy.attachmentId, copy.checked, copy.groupId)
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
                existing.checked != t.checked || existing.text != t.text || existing.marks != t.marks ||
                existing.groupId != t.groupId
            if (changed) {
                existing.groupId = t.groupId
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
        syncRuns()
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
        saveNow()
        // Zdjęcie jeszcze się przygotowuje — notatka nie jest „pusta”, nawet jeśli nie ma w niej tekstu
        if (importsInProgress == 0) ops.trySend { repo.discardIfEmpty(noteId) }
        ops.close()
    }

    // ------------------------------------------------------------------ zapisy

    private fun scheduleTextSave(id: String) {
        val now = SaveDelay.now()
        val since = textSaves.remove(id)?.also { it.cancel() }?.since ?: now
        val job = viewModelScope.launch {
            delay(SaveDelay.next(400, since, now))
            textSaves.remove(id)
            saveText(id)
        }
        textSaves[id] = WaitingSave(job, since)
    }

    /** Wyjście z aplikacji w trakcie pisania: zapis od razu, bo system może ją zaraz zamknąć. */
    fun saveNow() {
        saveTitle()
        flushAll()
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
            "text" to b.text, "marks" to AppJson.encodeToJsonElement(b.marks), "groupId" to b.groupId,
        )
        enqueue(b.id) { repo.updateBlock(noteId, b.id, patch) }
    }

    private fun enqueueCreate(afterId: String?, block: EditorBlock) {
        val type = block.type
        val text = block.text
        val marks = block.marks
        val level = block.level
        val indent = block.indent
        val groupId = block.groupId
        enqueue(block.id) { repo.insertBlockAfter(noteId, afterId, type, text, marks, level, indent, block.id, groupId = groupId) }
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
        if (!linesMode && inRun(block)) {
            // Ciągły tekst: kursor w polu, w którym jest ta linia
            if (transforming == null) syncRuns()
            val run = runs.values.firstOrNull { block.id in it.ids } ?: return
            if (run !== transforming) {
                val lens = run.ids.map { id -> blocks.firstOrNull { it.id == id }?.text?.length ?: 0 }
                val pos = RunEdit.lineStart(lens, run.ids.indexOf(block.id)) + cursor.coerceIn(0, block.text.length)
                run.state.edit { selection = TextRange(pos.coerceIn(0, length)) }
            }
            focus = FocusRequest(run.key)
            return
        }
        block.state.edit { selection = TextRange(cursor.coerceIn(0, length)) }
        focus = FocusRequest(block.id)
    }

    // ------------------------------------------------------------------ ciągły tekst

    private fun inRun(b: EditorBlock) = b.type in RUN_TYPES && b.conflictOf == null

    fun block(id: String?) = blocks.firstOrNull { it.id == id }

    /** Zmiana trybu edytora (przełącznik w pasku). */
    fun updateLinesMode(value: Boolean) {
        if (value == linesMode) return
        flushAll()
        linesMode = value
        focusedRun = null
        syncRuns()
    }

    /**
     * Układa linie w pola ciągłego tekstu: kolejne linie tekstu z tym samym blokiem (albo bez bloku) to jedno
     * pole; zdjęcia, pliki, kreski, kod i kopie konfliktowe są osobno. Istniejące pola zostają (fokus, klawiatura).
     */
    fun syncRuns() {
        if (linesMode) {
            items = blocks.map { BlockItem(it) }
            return
        }
        val used = mutableSetOf<TextRun>()
        val out = mutableListOf<EditorItem>()
        var segment = mutableListOf<EditorBlock>()
        fun flush() {
            if (segment.isEmpty()) return
            val ids = segment.map { it.id }
            val run = runs.values.filter { it !in used }
                .map { r -> r to r.ids.count { it in ids } }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }?.first ?: TextRun(Ids.v7())
            used += run
            setRunLines(run, ids)
            out += RunItem(run)
            segment = mutableListOf()
        }
        for (b in blocks) {
            if (inRun(b)) {
                if (segment.isNotEmpty() && segment.last().groupId != b.groupId) flush()
                segment += b
            } else {
                flush()
                out += BlockItem(b)
            }
        }
        flush()
        runs.clear()
        used.forEach { runs[it.key] = it }
        if (focusedRun != null && focusedRun !in used) focusedRun = null
        items = out
    }

    /** Linie pola i jego tekst; kursor zostaje w tej samej linii. */
    private fun setRunLines(run: TextRun, ids: List<String>) {
        val texts = ids.map { id -> block(id)?.text.orEmpty() }
        val joined = texts.joinToString("\n")
        val oldIds = run.ids
        run.ids = ids
        if (run === transforming || run.state.text.toString() == joined) return
        val sel = run.state.selection
        val (line, offset) = RunEdit.locate(run.state.text.split('\n').map { it.length }, sel.start)
        val at = ids.indexOf(oldIds.getOrNull(line))
        val pos = if (at >= 0) RunEdit.lineStart(texts.map { it.length }, at) + minOf(offset, texts[at].length)
        else minOf(sel.start, joined.length)
        run.state.edit {
            replace(0, length, joined)
            selection = TextRange(pos.coerceIn(0, length))
        }
    }

    /** Reguły pisania w polu ciągłego tekstu (odpowiednik [inputTransformation] dla jednej linii). */
    fun runTransformation(run: TextRun): InputTransformation =
        runTransforms.getOrPut(run.key) { InputTransformation { transformRun(run) } }

    private fun TextFieldBuffer.transformRun(run: TextRun) {
        if (changes.changeCount == 0) return
        val old = originalText.toString()
        val ids = run.ids
        val lines = ids.mapNotNull { block(it) }
        if (lines.isEmpty() || lines.size != ids.size || lines.joinToString("\n") { it.text } != old) {
            // Pole nie nadąża za zmianą z zewnątrz — ten znak odrzucamy, pole się odświeży
            revertAllChanges()
            post { syncRuns() }
            return
        }
        var oStart = Int.MAX_VALUE
        var oEnd = -1
        for (k in 0 until changes.changeCount) {
            val r = changes.getOriginalRange(k)
            oStart = minOf(oStart, r.min)
            oEnd = maxOf(oEnd, r.max)
        }
        val new = asCharSequence().toString()
        val inserted = new.substring(oStart, new.length - (old.length - oEnd))
        val lens = lines.map { it.text.length }
        val (i, a) = RunEdit.locate(lens, oStart)
        val (j, b) = RunEdit.locate(lens, oEnd)
        val first = lines[i]
        transforming = run
        try {
            if (inserted == "\n" && i == j && a == b && first.text.isEmpty()) {
                // Enter w pustym punkcie listy kończy listę…
                if (first.type in LIST_TYPES) {
                    revertAllChanges()
                    checkpoint()
                    changeType(first, "paragraph", null)
                    return
                }
                // …a w pustej ostatniej linii bloku — wychodzi z bloku
                if (first.groupId != null && i == lines.lastIndex && i > 0) {
                    revertAllChanges()
                    checkpoint()
                    setGroup(first, null)
                    post {
                        syncRuns()
                        requestFocus(first, 0)
                    }
                    return
                }
            }
            // Backspace na początku punktu listy / nagłówka: najpierw zwykły akapit (albo mniejsze wcięcie)
            if (inserted.isEmpty() && j == i + 1 && b == 0 && a == first.text.length &&
                originalSelection.collapsed && originalSelection.start == oEnd
            ) {
                val line = lines[j]
                if (line.type != "paragraph") {
                    revertAllChanges()
                    checkpoint()
                    if (line.type in LIST_TYPES && line.indent > 0) {
                        line.indent -= 1
                        saveStructure(line)
                    } else {
                        changeType(line, "paragraph", null)
                    }
                    return
                }
            }
            if (i == j && '\n' !in inserted) checkpoint(typingIn = first.id) else checkpoint()
            val replaced = RunEdit.replace(lines.map { RunLine(it.text, it.marks) }, i, a, j, b, inserted)
            val oldRange = lines.subList(i, j + 1)
            val result = mutableListOf<EditorBlock>()
            replaced.forEachIndexed { k, line ->
                val existing = oldRange.getOrNull(k)
                if (existing != null) {
                    if (existing.text != line.text) existing.state.edit { replace(0, length, line.text) }
                    existing.marks = line.marks
                    scheduleTextSave(existing.id)
                    result += existing
                } else {
                    // Nowa linia (Enter, wklejony tekst): lista trwa dalej, nagłówek przechodzi w akapit
                    val prev = result.last()
                    val listLike = first.type in LIST_TYPES
                    val created = EditorBlock(
                        Ids.v7(), if (listLike) first.type else "paragraph", null, if (listLike) first.indent else 0, false,
                        line.text, line.marks, null, groupId = first.groupId,
                    )
                    blocks.add(blocks.indexOf(prev) + 1, created)
                    enqueueCreate(afterId = prev.id, block = created)
                    result += created
                }
            }
            for (k in replaced.size until oldRange.size) {
                val gone = oldRange[k]
                blocks.remove(gone)
                textSaves.remove(gone.id)?.cancel()
                delete(gone.id)
            }
            run.ids = ids.subList(0, i) + result.map { it.id } + ids.subList(j + 1, ids.size)
            if (replaced.size > 1 || oldRange.size > 1) lastTyping = null
            // Skrót Markdown na początku akapitu („- ”, „[] ”, „# ”…)
            if (replaced.size == 1 && first.type == "paragraph") {
                BlockShortcuts.detect(first.text)?.let { m ->
                    val removed = first.text.length - m.text.length
                    val start = RunEdit.lineStart(lines.subList(0, i).map { it.text.length }, i)
                    replace(start, start + removed, "")
                    first.state.edit { replace(0, length, m.text) }
                    first.marks = first.marks.map { it.copy(start = it.start - removed, end = it.end - removed) }
                        .filter { it.start >= 0 && it.end > it.start }
                    changeType(first, m.type, m.level)
                }
            }
        } finally {
            transforming = null
        }
    }

    /** Kursor przesunął się w polu ciągłego tekstu — linia z kursorem (pasek narzędzi, zapis poprzedniej). */
    fun caretMoved(run: TextRun) {
        if (focusedRun !== run) return
        val id = lineAt(run, run.state.selection.start) ?: return
        if (focusedId != id) {
            focusedId?.let(::flushText)
            focusedId = id
        }
    }

    fun onRunFocusChanged(run: TextRun, focused: Boolean) {
        if (focused) {
            focusedRun = run
            caretMoved(run)
        } else if (focusedRun === run) {
            focusedRun = null
            focusedId?.let {
                focusedId = null
                flushText(it)
            }
        }
    }

    private fun lineAt(run: TextRun, pos: Int): String? {
        val (line, _) = RunEdit.locate(run.state.text.split('\n').map { it.length }, pos)
        return run.ids.getOrNull(line)
    }

    /** Zaznaczenie w polu ciągłego tekstu: linie i zakres znaków w każdej z nich (puste, gdy brak pola z kursorem). */
    fun selectedLines(): List<Triple<EditorBlock, Int, Int>> {
        val run = focusedRun ?: return emptyList()
        if (linesMode) return emptyList()
        val sel = run.state.selection
        val lens = run.state.text.split('\n').map { it.length }
        val (i, a) = RunEdit.locate(lens, sel.min)
        val (j, b) = RunEdit.locate(lens, sel.max)
        return (i..j).mapNotNull { k ->
            val line = block(run.ids.getOrNull(k)) ?: return@mapNotNull null
            Triple(line, if (k == i) a else 0, if (k == j) b else line.text.length)
        }
    }

    /** Czy jest zaznaczony tekst (pokazujemy wtedy pasek formatowania). */
    fun hasSelection(): Boolean {
        val run = focusedRun
        if (!linesMode && run != null) return !run.state.selection.collapsed
        val b = focusedBlock() ?: return false
        return !b.state.selection.collapsed
    }

    /** Stan przycisku formatowania dla zaznaczenia. */
    fun selectionHas(type: String): Boolean {
        val parts = selectedLines().filter { (_, from, to) -> to > from }
        if (parts.isNotEmpty()) return parts.all { (b, from, to) -> MarkOps.has(b.marks, type, from, to) }
        val b = focusedBlock() ?: return false
        return MarkOps.has(b.marks, type, b.state.selection.min, b.state.selection.max)
    }

    fun selectionValue(type: String): String? {
        val parts = selectedLines().filter { (_, from, to) -> to > from }
        if (parts.isNotEmpty()) return parts.map { (b, from, to) -> MarkOps.valueOn(b.marks, type, from, to) }.distinct().singleOrNull()
        val b = focusedBlock() ?: return null
        return MarkOps.valueOn(b.marks, type, b.state.selection.min, b.state.selection.max)
    }

    /** Linia i zakres dla okna linku (link tylko w obrębie jednej linii). */
    fun linkTarget(): Triple<EditorBlock, Int, Int>? {
        val parts = selectedLines()
        if (parts.isNotEmpty()) return parts.singleOrNull()
        val b = focusedBlock() ?: return null
        return Triple(b, b.state.selection.min, b.state.selection.max)
    }

    /** Pozycja kursora w linii z kursorem (ciągły tekst albo pojedyncza linia). */
    fun caretInLine(): Int {
        val parts = selectedLines()
        if (parts.isNotEmpty()) return parts.first().second
        return focusedBlock()?.state?.selection?.min ?: 0
    }

    // ------------------------------------------------------------------ bloki (grupy linii)

    /** Linie, które przesuwają się razem z [id]: cały jego blok albo sama linia. */
    fun unitOf(id: String): List<String> {
        val i = blocks.indexOfFirst { it.id == id }
        if (i < 0) return emptyList()
        val g = blocks[i].groupId ?: return listOf(id)
        var a = i
        var z = i
        while (blocks.getOrNull(a - 1)?.groupId == g) a--
        while (blocks.getOrNull(z + 1)?.groupId == g) z++
        return blocks.subList(a, z + 1).map { it.id }
    }

    /** Czy linia z kursorem jest w bloku (stan przycisku). */
    fun inGroup(): Boolean = focusedBlock()?.groupId != null

    /**
     * Przycisk „Blok”: zaznaczone linie stają się blokiem do przesuwania; w bloku — blok rozpada się z powrotem
     * na zwykły tekst. W trybie „każda linia osobno” linia dołącza do bloku powyżej (albo zaczyna nowy).
     */
    fun toggleGroup() {
        if (readOnly) return
        val focused = focusedBlock() ?: return
        val caret = caretInLine()
        val lines = selectedLines().map { it.first }.ifEmpty { listOf(focused) }
        checkpoint()
        val g = lines.first().groupId
        if (g != null && lines.all { it.groupId == g }) {
            unitOf(lines.first().id).forEach { id -> block(id)?.let { setGroup(it, null) } }
        } else {
            val above = blocks.getOrNull(blocks.indexOf(lines.first()) - 1)?.groupId
            val id = if (linesMode && lines.size == 1 && above != null) above else Ids.v7()
            lines.forEach { setGroup(it, id) }
            fixSplitGroups()
        }
        syncRuns()
        requestFocus(focused, caret)
    }

    private fun setGroup(b: EditorBlock, groupId: String?) {
        if (b.groupId == groupId) return
        b.groupId = groupId
        textSaves.remove(b.id)?.cancel()
        val text = b.text
        val marks = b.marks
        enqueue(b.id) {
            repo.updateBlock(noteId, b.id, obj("groupId" to groupId, "text" to text, "marks" to AppJson.encodeToJsonElement(marks)))
        }
    }

    /** Blok rozcięty na dwie części — druga część dostaje własne id. */
    private fun fixSplitGroups() {
        val seen = mutableSetOf<String>()
        var prev: String? = null
        var renamed: String? = null
        for (b in blocks) {
            val g = b.groupId
            if (g != null && g == prev) {
                renamed?.let { setGroup(b, it) }
                continue
            }
            renamed = null
            prev = g
            if (g == null) continue
            if (g in seen) {
                renamed = Ids.v7()
                setGroup(b, renamed)
            }
            seen += g
        }
    }

    /** Linie [ids] (kolejne) trafiają za [afterId] (null = na początek). */
    private fun moveUnit(ids: List<String>, afterId: String?) {
        if (readOnly || ids.isEmpty() || afterId in ids) return
        val moving = blocks.filter { it.id in ids }
        val rest = blocks.filter { it.id !in ids }.toMutableList()
        val to = if (afterId == null) 0 else rest.indexOfFirst { it.id == afterId } + 1
        if (afterId != null && to == 0) return
        if (to == blocks.indexOf(moving.first())) return
        checkpoint()
        moving.forEach { flushText(it.id) }
        rest.addAll(to, moving)
        blocks.clear()
        blocks.addAll(rest)
        var after = afterId
        for (b in moving) {
            val a = after
            enqueue(b.id) { repo.moveBlock(noteId, b.id, a) }
            after = b.id
        }
        syncRuns()
    }

    /** Strzałki ↑/↓ w pasku: blok z kursorem (albo linia) o jedno miejsce w górę / w dół. */
    fun moveFocusedBy(direction: Int) {
        val focused = focusedBlock() ?: return
        val caret = caretInLine()
        val unit = unitOf(focused.id)
        val first = blocks.indexOfFirst { it.id == unit.first() }
        val last = first + unit.size - 1
        if (direction < 0 && first > 0) {
            val prev = unitOf(blocks[first - 1].id)
            moveUnit(unit, blocks.getOrNull(blocks.indexOfFirst { it.id == prev.first() } - 1)?.id)
        } else if (direction > 0 && last < blocks.lastIndex) {
            moveUnit(unit, unitOf(blocks[last + 1].id).last())
        } else {
            return
        }
        requestFocus(focused, caret)
    }

    /** Przeciąganie w trybie ciągłego tekstu: elementy zmieniają kolejność tylko na ekranie. */
    fun dragMoveItem(fromKey: String, toKey: String) {
        val list = items.toMutableList()
        val from = list.indexOfFirst { it.key == fromKey }
        val to = list.indexOfFirst { it.key == toKey }
        if (from < 0 || to < 0) return
        list.add(to, list.removeAt(from))
        items = list
    }

    fun beginItemDrag() {
        dragging = true
    }

    /** Koniec przeciągania: blok (wszystkie jego linie) trafia za element, za którym go upuszczono. */
    fun endItemDrag(key: String) {
        dragging = false
        val i = items.indexOfFirst { it.key == key }
        if (i < 0) return syncRuns()
        val ids = items[i].ids
        moveUnit(ids, items.getOrNull(i - 1)?.ids?.lastOrNull())
        syncRuns()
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
        if (b.groupId != rec.groupId) b.groupId = rec.groupId
    }

    private fun toEditor(r: BlockRecord) =
        EditorBlock(r.id, r.type, r.level, r.indent, r.checked, r.text, r.marks, r.conflictOf, r.attachmentId, r.groupId)
}
