package app.mindspen.android.transfer

import app.mindspen.android.data.BlockRecord

/** Formaty plików: pełny własny i Evernote. */
enum class TransferFormat(val extension: String) { MINDSPEN("mindspen"), ENEX("enex") }

/** Postęp: [name] — notatnik albo plik; [part] = null — nie wiadomo, ile zostało. */
data class TransferProgress(val name: String, val done: Int, val part: Float?)

data class ExportedFile(val fileName: String, val notes: Int)

data class ExportResult(
    val files: List<ExportedFile>, val attachments: Int,
    /** Pliki, których nie udało się pobrać — w notatce jest zamiast nich informacja. */
    val problems: List<String>,
) {
    val notes get() = files.sumOf { it.notes }
}

data class ImportResult(
    val notes: Int = 0, val attachments: Int = 0, val tables: Int = 0, val encrypted: Int = 0,
    /** Notatki pominięte, bo już tu są (tylko .mindspen). */
    val skipped: Int = 0,
    val problems: List<String> = emptyList(),
)

/** Tytuł jak na liście: własny, pierwsza linijka albo „Zdjęcie”; pusty, gdy notatka nie ma treści. */
fun noteHeading(ownTitle: String?, blocks: List<Pair<String, String>>): String {
    ownTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    blocks.firstOrNull { it.second.isNotBlank() }?.let { return it.second.trim() }
    val images = blocks.count { it.first == "image" }
    val files = blocks.count { it.first == "file" }
    return when {
        images == 1 -> "Zdjęcie"
        images > 1 -> "Zdjęcia ($images)"
        files == 1 -> "Plik"
        files > 1 -> "Pliki ($files)"
        else -> ""
    }
}

fun noteHeading(ownTitle: String?, blocks: Iterable<BlockRecord>): String = noteHeading(ownTitle, blocks.map { it.type to it.text })

private val FORBIDDEN = Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]+")
private val SPACES = Regex("\\s+")

/** Nazwa pliku bez znaków niedozwolonych (także w Windows) i bez powtórzeń. */
fun exportFileName(name: String, extension: String, used: MutableSet<String> = mutableSetOf()): String {
    val base = SPACES.replace(FORBIDDEN.replace(name, " "), " ").trim(' ', '.').take(120).ifEmpty { "Notatnik" }
    val unique = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }.first { used.add(it.lowercase()) }
    return "$unique.$extension"
}
