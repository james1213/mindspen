package pl.notatki.android.ui.editor

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.encodeToJsonElement
import pl.notatki.android.core.AppJson
import pl.notatki.android.core.BlockShortcuts
import pl.notatki.android.core.Ids
import pl.notatki.android.core.TextEdits
import pl.notatki.android.data.BlockRecord
import pl.notatki.android.data.Mark
import pl.notatki.android.data.NotesRepository
import pl.notatki.android.data.NotesRepository.Companion.obj

/** Blok w edytorze: stan pola tekstowego trzymany lokalnie, żeby pisanie nigdy nie czekało na bazę. */
data class EditorBlock(
    val id: String,
    val type: String,
    val level: Int?,
    val indent: Int,
    val checked: Boolean,
    val value: TextFieldValue,
    val marks: List<Mark>,
    val conflictOf: String?,
)

data class FocusRequest(val blockId: String, val token: Long = System.nanoTime())

private val LIST_TYPES = setOf("bullet", "numbered", "checkbox")

/**
 * Edytor blokowy. Interfejs zmienia się od razu, a zapisy do bazy idą po kolei przez kolejkę
 * działającą w zasięgu aplikacji — nic nie ginie nawet po wyjściu z ekranu w trakcie pisania.
 */
class EditorViewModel(
    private val repo: NotesRepository,
    private val appScope: CoroutineScope,
    val noteId: String,
    isNew: Boolean,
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

    private val ops = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val textSaves = mutableMapOf<String, Job>()
    /** Bloki ze zmianami jeszcze niezapisanymi w bazie — zmiany z bazy ich nie nadpisują. */
    private val pendingWrites = mutableMapOf<String, Int>()
    private val deleted = mutableSetOf<String>()

    init {
        appScope.launch(Dispatchers.Main.immediate) {
            for (op in ops) runCatching { op() }.onFailure { Log.e("Editor", "Zapis nieudany", it) }
        }
        viewModelScope.launch {
            pinned = repo.note(noteId)?.pinned ?: false
            blocks += repo.blocks(noteId).map(::toEditor)
            if (blocks.isEmpty()) appendParagraph()
            loaded = true
            if (isNew) requestFocus(blocks.last().id, blocks.last().value.text.length)
            repo.observeBlocks(noteId).collect(::merge)
        }
    }

    // ------------------------------------------------------------------ pisanie

    fun onValueChange(id: String, new: TextFieldValue) {
        val i = indexOf(id).takeIf { it >= 0 } ?: return
        val b = blocks[i]
        if ('\n' in new.text) return split(i, b, new)
        if (b.type == "paragraph" && new.text != b.value.text) {
            BlockShortcuts.detect(new.text)?.let { m ->
                val removed = new.text.length - m.text.length
                val marks = TextEdits.adjustMarks(b.value.text, new.text, b.marks)
                    .map { it.copy(start = it.start - removed, end = it.end - removed) }.filter { it.start >= 0 && it.end > it.start }
                val updated = b.copy(type = m.type, level = m.level,
                    value = TextFieldValue(m.text, TextRange((new.selection.start - removed).coerceAtLeast(0))), marks = marks)
                blocks[i] = updated
                saveStructure(updated)
                return
            }
        }
        val textChanged = new.text != b.value.text
        blocks[i] = b.copy(value = new, marks = if (textChanged) TextEdits.adjustMarks(b.value.text, new.text, b.marks) else b.marks)
        if (textChanged) scheduleTextSave(id)
    }

    /** Enter dzieli blok; Enter w pustym punkcie listy kończy listę. Wklejone wiele linii = wiele bloków. */
    private fun split(i: Int, b: EditorBlock, new: TextFieldValue) {
        val text = new.text
        val k = text.indexOf('\n')
        val before = text.substring(0, k)
        val after = text.substring(k + 1)
        val listLike = b.type in LIST_TYPES
        if (listLike && before.isEmpty() && after.isEmpty()) {
            val updated = b.copy(type = "paragraph", level = null, indent = 0, value = TextFieldValue(""), marks = emptyList())
            blocks[i] = updated
            saveStructure(updated)
            return
        }
        val adjusted = TextEdits.adjustMarks(b.value.text, text, b.marks)
        val current = b.copy(value = TextFieldValue(before, TextRange(before.length)), marks = TextEdits.splitMarks(adjusted, k).first)
        blocks[i] = current
        saveText(current.id)
        val created = EditorBlock(
            id = Ids.v7(), type = if (listLike) b.type else "paragraph", level = null,
            indent = if (listLike) b.indent else 0, checked = false,
            value = TextFieldValue(after, TextRange(0)), marks = TextEdits.splitMarks(adjusted, k + 1).second, conflictOf = null,
        )
        blocks.add(i + 1, created)
        enqueueCreate(afterId = current.id, block = created)
        if ('\n' in after) onValueChange(created.id, created.value) else requestFocus(created.id, 0)
    }

    /** Backspace na początku: najpierw zamienia blok w zwykły akapit, potem łączy z poprzednim. */
    fun onBackspaceAtStart(id: String) {
        val i = indexOf(id).takeIf { it >= 0 } ?: return
        val b = blocks[i]
        if (b.type != "paragraph") {
            val updated = b.copy(type = "paragraph", level = null, indent = 0)
            blocks[i] = updated
            saveStructure(updated)
            return
        }
        if (i == 0) return
        val prev = blocks[i - 1]
        val joinAt = prev.value.text.length
        val merged = prev.copy(
            value = TextFieldValue(prev.value.text + b.value.text, TextRange(joinAt)),
            marks = prev.marks + b.marks.map { it.copy(start = it.start + joinAt, end = it.end + joinAt) },
        )
        blocks[i - 1] = merged
        blocks.removeAt(i)
        textSaves.remove(b.id)?.cancel()
        saveText(merged.id)
        delete(b.id)
        requestFocus(merged.id, joinAt)
    }

    fun onFocusChanged(id: String, focused: Boolean) {
        if (focused) focusedId = id
        else if (focusedId == id) {
            focusedId = null
            flushText(id)
        }
    }

    fun consumeFocus(request: FocusRequest) {
        if (focus == request) focus = null
    }

    // ------------------------------------------------------------------ pasek narzędzi i menu

    fun toggleChecked(id: String) {
        val i = indexOf(id).takeIf { it >= 0 } ?: return
        val updated = blocks[i].copy(checked = !blocks[i].checked)
        blocks[i] = updated
        saveStructure(updated)
    }

    /** Przełącza typ bloku z fokusem (drugie dotknięcie wraca do akapitu). */
    fun toggleType(type: String) {
        val id = focusedId ?: blocks.lastOrNull()?.id ?: return
        val i = indexOf(id)
        val b = blocks[i]
        val updated = if (b.type == type) b.copy(type = "paragraph", level = null)
        else b.copy(type = type, level = if (type == "heading") 1 else null, checked = false)
        blocks[i] = updated
        saveStructure(updated)
        requestFocus(id, b.value.selection.start)
    }

    /** Dotknięcie pustego miejsca pod notatką: kursor na końcu (albo nowy akapit za listą/nagłówkiem). */
    fun focusEnd() {
        val last = blocks.lastOrNull() ?: return appendParagraph().let { requestFocus(it.id, 0) }
        if (last.type == "paragraph" && last.value.text.isEmpty()) return requestFocus(last.id, 0)
        if (last.type != "paragraph") return requestFocus(appendParagraph().id, 0)
        requestFocus(last.id, last.value.text.length)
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

    override fun onCleared() {
        flushAll()
        ops.trySend { repo.discardIfEmpty(noteId) }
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
        val text = b.value.text
        val marks = b.marks
        enqueue(id) { repo.updateText(noteId, id, text, marks) }
    }

    private fun saveStructure(b: EditorBlock) {
        textSaves.remove(b.id)?.cancel()
        val patch = obj(
            "type" to b.type, "level" to b.level, "indent" to b.indent, "checked" to b.checked,
            "text" to b.value.text, "marks" to AppJson.encodeToJsonElement(b.marks),
        )
        enqueue(b.id) { repo.updateBlock(noteId, b.id, patch) }
    }

    private fun enqueueCreate(afterId: String?, block: EditorBlock) = enqueue(block.id) {
        repo.insertBlockAfter(noteId, afterId, block.type, block.value.text, block.marks, block.level, block.indent, block.id)
    }

    private fun delete(id: String) {
        deleted += id
        enqueue(id) { repo.deleteBlock(noteId, id) }
    }

    private fun appendParagraph(): EditorBlock {
        val b = EditorBlock(Ids.v7(), "paragraph", null, 0, false, TextFieldValue(""), emptyList(), null)
        val after = blocks.lastOrNull()?.id
        blocks += b
        enqueueCreate(after, b)
        return b
    }

    private fun enqueue(id: String, op: suspend () -> Unit) {
        pendingWrites[id] = (pendingWrites[id] ?: 0) + 1
        ops.trySend {
            try {
                op()
            } finally {
                val left = (pendingWrites[id] ?: 1) - 1
                if (left <= 0) pendingWrites.remove(id) else pendingWrites[id] = left
            }
        }
    }

    private fun requestFocus(id: String, cursor: Int) {
        val i = indexOf(id)
        if (i >= 0) blocks[i] = blocks[i].copy(value = blocks[i].value.copy(selection = TextRange(cursor)))
        focus = FocusRequest(id)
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
            val i = indexOf(rec.id)
            if (i >= 0) {
                if (!isBusy(rec.id)) {
                    val fresh = toEditor(rec)
                    val cur = blocks[i]
                    val sel = cur.value.selection
                    val merged = fresh.copy(value = TextFieldValue(rec.text, TextRange(minOf(sel.start, rec.text.length), minOf(sel.end, rec.text.length))))
                    if (merged != cur) blocks[i] = merged
                }
                previous = i
            } else {
                previous += 1
                blocks.add(previous.coerceAtMost(blocks.size), toEditor(rec))
            }
        }
        if (blocks.isEmpty() && loaded) appendParagraph()
    }

    private fun indexOf(id: String) = blocks.indexOfFirst { it.id == id }

    private fun toEditor(r: BlockRecord) = EditorBlock(
        id = r.id, type = r.type, level = r.level, indent = r.indent, checked = r.checked,
        value = TextFieldValue(r.text), marks = r.marks, conflictOf = r.conflictOf,
    )
}
