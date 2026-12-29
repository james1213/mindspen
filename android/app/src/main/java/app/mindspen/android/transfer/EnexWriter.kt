package app.mindspen.android.transfer

import app.mindspen.android.core.MarkOps
import app.mindspen.android.data.Mark
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/** Linia notatki do zapisania w ENML. */
data class EnmlLine(
    val type: String, val text: String, val marks: List<Mark>, val level: Int?, val indent: Int, val checked: Boolean, val attachmentId: String?,
)

/** Plik wstawiony w treść; [hash] = null — nie udało się go zdobyć (w treści zostaje informacja z nazwą). */
class EnmlMedia(val hash: String?, val mimeType: String, val fileName: String)

class EnexResource(val file: File, val mimeType: String, val fileName: String, val width: Int?, val height: Int?)

/**
 * Zapis notatek w formacie Evernote — port web/src/export/enexWriter.ts (ten sam wynik: enml-write.json w api/fixtures/transfer).
 * Kolejność elementów i dozwolone znaczniki: http://xml.evernote.com/pub/evernote-export4.dtd i enml2.dtd.
 */
object EnexWriter {
    private const val DOCTYPE = "<!DOCTYPE en-export SYSTEM \"http://xml.evernote.com/pub/evernote-export4.dtd\">"
    private const val NOTE_DOCTYPE = "<!DOCTYPE en-note SYSTEM \"http://xml.evernote.com/pub/enml2.dtd\">"
    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    private val COLORS = mapOf(
        "red" to "#c62828", "orange" to "#d35400", "yellow" to "#c9a100", "green" to "#2e7d32", "blue" to "#1565c0",
        "purple" to "#7b1fa2", "gray" to "#757575",
    )
    private val FONTS = mapOf("serif" to "Georgia, serif", "mono" to "Courier New, monospace", "hand" to "Comic Sans MS, cursive")
    private val SIZES = mapOf("small" to "12px", "large" to "20px", "huge" to "28px")

    /** Tekst w XML: bez znaków, których XML nie dopuszcza (sterujące, połówki par UTF-16). */
    fun escapeXml(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c < ' ' && c != '\t' && c != '\n' && c != '\r' || c == '\ufffe' || c == '\uffff' -> {}
                c.isHighSurrogate() && s.getOrNull(i + 1)?.isLowSurrogate() == true -> append(c).append(s[++i])
                c.isSurrogate() -> append('\ufffd')
                else -> append(c)
            }
            i++
        }
    }

    fun date(iso: String): String = DATE.format(NativeFormat.instant(iso) ?: Instant.now())

    private val DOUBLE = Regex(" {2,}")

    /** Tekst bez formatowania; spacje, które HTML by zwinął (na brzegach i podwójne), jako twarde. */
    private fun plain(text: String, first: Boolean, last: Boolean): String {
        var s = DOUBLE.replace(text.replace("\t", "    ")) { "\u00a0".repeat(it.value.length - 1) + " " }
        if (first) s = "\u00a0".repeat(s.length - s.trimStart(' ').length) + s.trimStart(' ')
        if (last) s = s.trimEnd(' ') + "\u00a0".repeat(s.length - s.trimEnd(' ').length)
        return escapeXml(s).replace("\n", "<br/>")
    }

    private fun styled(html: String, marks: List<Mark>): String {
        fun has(type: String) = marks.any { it.type == type }
        fun value(type: String) = marks.firstOrNull { it.type == type }?.value
        var s = html
        if (has("code")) s = "<code>$s</code>"
        if (has("strike")) s = "<s>$s</s>"
        if (has("underline")) s = "<u>$s</u>"
        if (has("italic")) s = "<i>$s</i>"
        if (has("bold")) s = "<b>$s</b>"
        val css = buildString {
            COLORS[value("color")]?.let { append("color:$it;") }
            FONTS[value("font")]?.let { append("font-family:$it;") }
            SIZES[value("size")]?.let { append("font-size:$it;") }
            if (has("highlight")) append("--en-highlight:yellow;background-color:#ffef9e;")
        }
        return if (css.isEmpty()) s else "<span style=\"$css\">$s</span>"
    }

    /** Linia tekstu z formatowaniem; pusta — `<br/>` (tak Evernote zapisuje pustą linię). */
    private fun inline(text: String, marks: List<Mark>): String {
        if (text.isEmpty()) return "<br/>"
        val all = MarkOps.normalize(marks.map { it.copy(start = maxOf(0, it.start), end = minOf(text.length, it.end)) })
        val cuts = (listOf(0, text.length) + all.flatMap { listOf(it.start, it.end) }).distinct().sorted()
        val out = StringBuilder()
        var href: String? = null
        for ((start, end) in cuts.zipWithNext()) {
            val here = all.filter { it.start <= start && it.end >= end }
            val link = here.firstOrNull { it.type == "link" }?.href
            if (link != href) {
                if (href != null) out.append("</a>")
                if (link != null) out.append("<a href=\"${escapeXml(link)}\">")
                href = link
            }
            out.append(styled(plain(text.substring(start, end), start == 0, end == text.length), here))
        }
        if (href != null) out.append("</a>")
        return out.toString()
    }

    private val LISTS = setOf("bullet", "numbered", "checkbox")

    /** Treść notatki jako dokument ENML. */
    fun enml(blocks: List<EnmlLine>, media: (attachmentId: String?) -> EnmlMedia): String {
        val out = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>$NOTE_DOCTYPE<en-note>")
        // Otwarte listy od zewnętrznej; w każdej otwarty jest też <li>
        val lists = mutableListOf<String>()
        fun closeLists(depth: Int) {
            while (lists.size > depth) out.append(if (lists.removeAt(lists.size - 1) == "numbered") "</li></ol>" else "</li></ul>")
        }
        blocks.forEachIndexed { i, b ->
            val html = { inline(b.text, b.marks) }
            if (b.type in LISTS) {
                val depth = maxOf(0, b.indent) + 1
                closeLists(depth)
                val li = if (b.type == "checkbox") "<li style=\"--en-checked:${b.checked};\">" else "<li>"
                if (lists.size == depth && lists[depth - 1] == b.type) {
                    out.append("</li>").append(li)
                } else {
                    closeLists(depth - 1)
                    // Wcięcie głębsze o więcej niż jeden poziom: pośrednie pozycje bez treści i bez znacznika
                    while (lists.size < depth - 1) {
                        lists += "bullet"
                        out.append("<ul><li style=\"list-style:none;\">")
                    }
                    lists += b.type
                    out.append(when (b.type) { "numbered" -> "<ol>"; "checkbox" -> "<ul style=\"--en-todo:true;\">"; else -> "<ul>" }).append(li)
                }
                out.append("<div>${html()}</div>")
                return@forEachIndexed
            }
            closeLists(0)
            when (b.type) {
                "heading" -> (b.level ?: 1).coerceIn(1, 3).let { out.append("<h$it>${html()}</h$it>") }
                "quote", "code" -> {
                    // Kolejne linie to jeden cytat albo blok kodu
                    val quote = b.type == "quote"
                    if (blocks.getOrNull(i - 1)?.type != b.type) {
                        out.append(if (quote) "<blockquote>" else "<div style=\"--en-codeblock:true;box-sizing:border-box;padding:8px;" +
                            "font-family:Monaco,Menlo,Consolas,monospace;\">")
                    }
                    if (quote) out.append("<div>${html()}</div>")
                    else b.text.split("\n").forEach { out.append("<div>${inline(it, emptyList())}</div>") }
                    if (blocks.getOrNull(i + 1)?.type != b.type) out.append(if (quote) "</blockquote>" else "</div>")
                }
                "divider" -> out.append("<hr/>")
                "image", "file" -> {
                    val m = media(b.attachmentId)
                    out.append(
                        if (m.hash == null) "<div><i>[Brak pliku: ${escapeXml(m.fileName)}]</i></div>"
                        else "<div><en-media type=\"${escapeXml(m.mimeType)}\" hash=\"${m.hash}\"/></div>",
                    )
                    if (b.text.isNotEmpty()) out.append("<div>${html()}</div>") // podpis
                }
                else -> out.append("<div>${html()}</div>")
            }
        }
        closeLists(0)
        return out.append("</en-note>").toString()
    }

    // ------------------------------------------------------------------ plik

    private val ONE_LINE = Regex("[\\s\\u0000-\\u001f\\u007f-\\u009f\\u00a0\\u2028\\u2029]+")

    /** Tytuł i tag: jedna linia, bez spacji na brzegach, do [max] znaków. */
    private fun oneLine(s: String, max: Int) = ONE_LINE.replace(s, " ").trim().take(max).trim()

    private fun OutputStream.text(s: String) = write(s.toByteArray(Charsets.UTF_8))

    fun header(out: OutputStream, version: String, now: Instant = Instant.now()) = out.text(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$DOCTYPE\n" +
            "<en-export export-date=\"${DATE.format(now)}\" application=\"Mind's Pen\" version=\"${escapeXml(version)}\">\n",
    )

    fun footer(out: OutputStream) = out.text("</en-export>\n")

    /** Element <note>; pliki czytane i kodowane strumieniem, bez wczytywania do pamięci. */
    fun note(
        out: OutputStream, title: String, created: String, updated: String, tags: List<String>, enml: String, resources: List<EnexResource>,
    ) {
        out.text("<note><title>${escapeXml(oneLine(title, 255).ifEmpty { "Bez tytułu" })}</title>")
        // W ENML nie ma „]]>”: znak > jest zawsze zapisany jako &gt;
        out.text("<content><![CDATA[$enml]]></content><created>${date(created)}</created><updated>${date(updated)}</updated>")
        tags.map { oneLine(it.replace(',', ' '), 100) }.filter { it.isNotEmpty() }.distinct().forEach { out.text("<tag>${escapeXml(it)}</tag>") }
        for (r in resources) {
            out.text("<resource><data encoding=\"base64\">")
            // Zamknięcie strumienia base64 dopisuje końcówkę — nie może zamknąć całego pliku
            Base64.getEncoder().wrap(object : java.io.FilterOutputStream(out) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() = Unit
            }).use { b64 -> r.file.inputStream().use { it.copyTo(b64, 48 * 1024) } }
            out.text("</data><mime>${escapeXml(r.mimeType)}</mime>")
            if ((r.width ?: 0) > 0 && (r.height ?: 0) > 0) out.text("<width>${r.width}</width><height>${r.height}</height>")
            out.text("<resource-attributes><file-name>${escapeXml(oneLine(r.fileName, 255))}</file-name></resource-attributes></resource>")
        }
        out.text("</note>\n")
    }
}
