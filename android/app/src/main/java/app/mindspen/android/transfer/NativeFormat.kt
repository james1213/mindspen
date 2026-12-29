package app.mindspen.android.transfer

import app.mindspen.android.core.AppJson
import app.mindspen.android.core.MarkOps
import app.mindspen.android.data.Mark
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/** Komunikat dla użytkownika: pliku nie da się wczytać. */
class TransferException(message: String) : Exception(message)

data class NativeNotebook(val id: String, val name: String, val inbox: Boolean, val icon: String?)

data class NativeFile(
    val sha256: String, val mimeType: String, val fileName: String, val size: Long, val width: Int?, val height: Int?, val thumbnail: String?,
)

data class NativeBlock(
    val type: String, val text: String, val marks: List<Mark>, val level: Int?, val indent: Int, val checked: Boolean, val language: String?,
    val group: Long?, val conflictOf: Int?, val file: NativeFile?,
)

data class NativeNote(
    val id: String, val notebook: String, val title: String?, val pinned: Boolean, val createdAt: Instant, val editedAt: Instant,
    val tags: List<String>, val blocks: List<NativeBlock>,
)

/**
 * Format .mindspen (opis: web/FORMAT.md, wersja web: web/src/native/format.ts). Plik mógł powstać gdzie indziej albo być
 * zmieniony ręcznie, a serwer odrzuca rekord z jednym złym polem w całości — dlatego przy odczycie każde pole jest
 * sprowadzane do dozwolonej wartości.
 */
object NativeFormat {
    const val VERSION = 1
    const val MANIFEST = "mindspen.json"
    const val NOTES = "notes.ndjson"
    fun filePath(sha256: String) = "files/$sha256"

    private const val MAX_TEXT = 100_000
    private const val MAX_MARKS = 2000
    private val TYPES = setOf("paragraph", "heading", "bullet", "numbered", "checkbox", "quote", "code", "divider", "image", "file")
    private val FLAGS = setOf("bold", "italic", "underline", "strike", "code", "highlight")
    private val HREF = Regex("^(https?:|mailto:|tel:|ftp:)", RegexOption.IGNORE_CASE)
    private val SHA = Regex("[0-9a-f]{64}")

    fun instant(iso: String): Instant? = runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrNull()

    private fun parse(json: String): JsonObject? = try {
        AppJson.parseToJsonElement(json) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.string(name: String, max: Int): String? = string(name)?.take(max)?.ifEmpty { null }
    private fun JsonObject.flag(name: String): Boolean = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
    private fun JsonObject.number(name: String, min: Long, max: Long): Long? =
        (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }?.toLong()?.coerceIn(min, max)
    private fun JsonObject.int(name: String, min: Int, max: Int): Int? = number(name, min.toLong(), max.toLong())?.toInt()
    private fun JsonObject.sha(name: String): String? = string(name)?.takeIf(SHA::matches)
    private fun JsonObject.date(name: String): Instant? =
        string(name)?.let(::instant)?.truncatedTo(ChronoUnit.MILLIS)?.takeIf { it.toString().length <= 24 }
    private fun JsonObject.items(name: String): List<JsonElement> = (this[name] as? JsonArray).orEmpty()

    fun notebooks(manifest: String): List<NativeNotebook> {
        val raw = parse(manifest)
        val version = raw?.number("version", 0, Long.MAX_VALUE)
        if (raw?.string("format") != "mindspen" || version == null) throw TransferException("to nie jest plik Mind's Pen")
        if (version > VERSION) throw TransferException("plik pochodzi z nowszej wersji aplikacji — zaktualizuj Mind's Pen i spróbuj ponownie")
        return raw.items("notebooks").filterIsInstance<JsonObject>().mapNotNull { n ->
            val id = n.string("id", 100) ?: return@mapNotNull null
            NativeNotebook(id, n.string("name", 200)?.trim()?.ifEmpty { null } ?: "Notatnik", n.flag("inbox"), n.string("icon", 16))
        }
    }

    /** Jedna linia notes.ndjson; null — uszkodzona. */
    fun note(line: String): NativeNote? {
        val raw = parse(line) ?: return null
        if (raw["blocks"] !is JsonArray) return null
        val created = raw.date("createdAt") ?: Instant.now().truncatedTo(ChronoUnit.MILLIS)
        return NativeNote(
            id = raw.string("id", 100).orEmpty(), notebook = raw.string("notebook", 100).orEmpty(), title = raw.string("title", 200),
            pinned = raw.flag("pinned"), createdAt = created, editedAt = raw.date("editedAt") ?: created,
            tags = raw.items("tags").mapNotNull { t -> (t as? JsonPrimitive)?.takeIf { it.isString }?.content },
            blocks = raw.items("blocks").map { block(it as? JsonObject ?: JsonObject(emptyMap())) },
        )
    }

    private fun block(b: JsonObject): NativeBlock {
        val text = b.string("text")?.take(MAX_TEXT).orEmpty()
        val f = b["file"] as? JsonObject
        val sha = f?.sha("sha256")
        val isFile = sha != null && b.string("type") in setOf("image", "file")
        val type = b.string("type")?.takeIf { it in TYPES && (isFile || (it != "image" && it != "file")) } ?: "paragraph"
        return NativeBlock(
            type, text, marks(b.items("marks"), text.length), level = if (type == "heading") b.int("level", 1, 3) ?: 1 else null,
            indent = b.int("indent", 0, 6) ?: 0, checked = b.flag("checked"), language = b.string("language", 32),
            group = b.number("group", 0, Long.MAX_VALUE), conflictOf = b.int("conflictOf", 0, Int.MAX_VALUE),
            file = if (f == null || sha == null || !isFile) null else NativeFile(
                sha, f.string("mimeType", 255) ?: "application/octet-stream", f.string("fileName", 255) ?: "plik",
                f.number("size", 0, Long.MAX_VALUE) ?: 0, f.int("width", 0, Int.MAX_VALUE), f.int("height", 0, Int.MAX_VALUE), f.sha("thumbnail"),
            ),
        )
    }

    private fun marks(items: List<JsonElement>, length: Int): List<Mark> = MarkOps.normalize(
        items.filterIsInstance<JsonObject>().mapNotNull { m ->
            val start = m.int("start", 0, length)
            val end = m.int("end", 0, length)
            val type = m.string("type")
            if (start == null || end == null || end <= start || type == null) return@mapNotNull null
            when (type) {
                in FLAGS -> Mark(type, start, end)
                "link" -> m.string("href")?.takeIf { it.length <= 2048 && HREF.containsMatchIn(it) }?.let { Mark(type, start, end, href = it) }
                in MarkOps.VALUES -> m.string("value")?.takeIf { it in MarkOps.VALUES.getValue(type) }?.let { Mark(type, start, end, value = it) }
                else -> null
            }
        },
    ).take(MAX_MARKS)
}
