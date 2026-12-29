package app.mindspen.android.transfer

import app.mindspen.android.core.MarkOps
import app.mindspen.android.data.Mark
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Linia notatki z ENML. */
data class EnmlBlock(
    val type: String,
    val text: String = "",
    val marks: List<Mark> = emptyList(),
    val level: Int? = null,
    val indent: Int = 0,
    val checked: Boolean = false,
    /** Załącznik (image/file): MD5 bajtów z <en-media hash>. */
    val media: String? = null,
)

class EnmlResult(val blocks: List<EnmlBlock>, val tables: Int, val encrypted: Int)

/**
 * ENML (treść notatki Evernote, XHTML) → linie notatki — port web/src/import/enml.ts; zgodność obu sprawdzają wspólne
 * przypadki api/fixtures/transfer/enml-read.json. To, co nie ma odpowiednika, upraszczamy: tabela → wiersze z komórkami
 * rozdzielonymi „ | ”, zaszyfrowany fragment → informacja w tekście.
 */
class EnmlReader private constructor() {
    private data class Style(
        val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
        val code: Boolean = false, val highlight: Boolean = false, val href: String? = null, val color: String? = null,
        val font: String? = null, val size: String? = null,
    )

    private data class Item(val kind: String, val indent: Int, val checked: Boolean)

    private data class Ctx(
        val style: Style = Style(),
        /** Białe znaki dosłownie (pre). */
        val pre: Boolean = false,
        /** Blok kodu (pre albo `-en-codeblock`). */
        val code: Boolean = false,
        val heading: Int? = null,
        val quote: Boolean = false,
        /** Rodzaj bieżącej listy i jej zagłębienie (0 = poza listą). */
        val list: String? = null,
        val depth: Int = 0,
        /** Jesteśmy w <li> — linia jest pozycją listy. */
        val item: Item? = null,
        /** Komórka tabeli: elementy blokowe nie łamią linii. */
        val inline: Boolean = false,
    )

    private val blocks = mutableListOf<EnmlBlock>()
    private var tables = 0
    private var encrypted = 0
    private val text = StringBuilder()
    private var marks = mutableListOf<Mark>()
    private var todo: Boolean? = null
    /** Kontekst z chwili, gdy linia dostała pierwszą treść (decyduje o typie linii). */
    private var lineCtx: Ctx? = null

    private fun append(raw: String, ctx: Ctx) {
        var s = raw
        if (!ctx.pre) {
            s = SPACES.replace(s, " ")
            if (text.isEmpty() || text.endsWith(' ')) s = s.removePrefix(" ")
            s = s.replace('\u00a0', ' ')
        }
        if (s.isEmpty()) return
        if (ctx.pre && '\n' in s) {
            s.replace("\r\n", "\n").replace('\r', '\n').split("\n").forEachIndexed { i, part ->
                if (i > 0) flush(ctx, true)
                if (part.isNotEmpty()) append(part, ctx)
            }
            return
        }
        if (lineCtx == null) lineCtx = ctx
        val start = text.length
        text.append(s)
        addMarks(ctx.style, start, text.length)
    }

    private fun addMarks(s: Style, start: Int, end: Int) {
        fun add(type: String) = marks.add(Mark(type, start, end))
        if (s.bold) add("bold")
        if (s.italic) add("italic")
        if (s.underline) add("underline")
        if (s.strike) add("strike")
        if (s.code) add("code")
        if (s.highlight) add("highlight")
        s.href?.let { marks.add(Mark("link", start, end, href = it)) }
        s.color?.let { marks.add(Mark("color", start, end, value = it)) }
        s.font?.let { marks.add(Mark("font", start, end, value = it)) }
        s.size?.let { marks.add(Mark("size", start, end, value = it)) }
    }

    private fun clearLine() {
        text.setLength(0)
        marks = mutableListOf()
        todo = null
        lineCtx = null
    }

    private fun flush(ctx: Ctx, forced: Boolean = false) {
        val c = lineCtx ?: ctx
        // Białe znaki na brzegach linii (w kodzie zostawiamy wcięcie na początku)
        val lead = if (c.code) 0 else text.length - text.trimStart().length
        val body = (if (c.code) text.trimEnd() else text.trim()).toString()
        val state = todo
        if (body.isEmpty() && !forced && state == null) return clearLine()
        val lineMarks = MarkOps.normalize(
            marks.map { it.copy(start = max(0, it.start - lead), end = min(body.length, it.end - lead)) }.filter { it.end > it.start },
        )
        blocks += when {
            state != null -> EnmlBlock("checkbox", body, lineMarks, indent = c.item?.indent ?: 0, checked = state)
            c.code -> EnmlBlock("code", body, lineMarks.filter { it.type != "font" })
            c.heading != null -> EnmlBlock("heading", body, lineMarks, level = c.heading)
            c.item != null -> EnmlBlock(c.item.kind, body, lineMarks, indent = c.item.indent, checked = c.item.checked)
            c.quote -> EnmlBlock("quote", body, lineMarks)
            else -> EnmlBlock("paragraph", body, lineMarks)
        }
        clearLine()
    }

    private fun blockBreak(ctx: Ctx) {
        if (!ctx.inline) flush(ctx)
        else if (text.isNotEmpty() && !text.endsWith(' ')) append(" ", ctx.copy(pre = true))
    }

    private fun walk(node: MarkupNode, ctx: Ctx) {
        val el = when (node) {
            is MarkupText -> return append(node.text, ctx)
            is MarkupElement -> node
        }
        if (el.name in SKIP) return
        val css = parseCss(el.attrs["style"])
        val style = styleFor(el, css, ctx.style, ctx.code)
        val inner = ctx.copy(style = style)
        fun kids(c: Ctx) = el.children.forEach { walk(it, c) }

        when (el.name) {
            "br" -> if (ctx.inline) blockBreak(ctx) else flush(ctx, true)
            "hr" -> if (!ctx.inline) {
                flush(ctx)
                blocks += EnmlBlock("divider")
            }
            "en-media" -> {
                val hash = el.attrs["hash"]?.lowercase()
                if (hash.isNullOrEmpty() || ctx.inline) return
                flush(ctx)
                blocks += EnmlBlock(if (el.attrs["type"].orEmpty().startsWith("image/")) "image" else "file", media = hash)
            }
            "en-todo" -> {
                if (ctx.inline) return append(if (isTrue(el.attrs["checked"])) "☑ " else "☐ ", ctx)
                if (text.isNotBlank()) flush(ctx)
                todo = isTrue(el.attrs["checked"])
                if (lineCtx == null) lineCtx = ctx
            }
            "en-crypt" -> {
                encrypted++
                blockBreak(ctx)
                append("🔒 Zaszyfrowany fragment z Evernote — nie da się go zaimportować", ctx.copy(style = Style(italic = true)))
                blockBreak(ctx)
            }
            "img" -> el.attrs["alt"]?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it, inner) }
            "table" -> {
                tables++
                blockBreak(ctx)
                for (row in tableRows(el)) {
                    row.forEachIndexed { i, cell ->
                        if (i > 0) {
                            val kept = text.trimEnd().length
                            text.setLength(kept)
                            marks = marks.map { it.copy(end = min(it.end, kept)) }.filter { it.end > it.start }.toMutableList()
                            append(" | ", ctx.copy(pre = true, style = Style()))
                        }
                        val cellStyle = styleFor(cell, parseCss(cell.attrs["style"]), style, ctx.code)
                        val cellCtx = inner.copy(inline = true, style = if (cell.name == "th") cellStyle.copy(bold = true) else cellStyle)
                        cell.children.forEach { walk(it, cellCtx) }
                    }
                    blockBreak(ctx)
                }
            }
            "ul", "ol" -> {
                if (ctx.inline) return kids(inner)
                flush(ctx)
                val kind = if (isTrue(css["--en-todo"])) "checkbox" else if (el.name == "ol") "numbered" else "bullet"
                kids(inner.copy(list = kind, depth = ctx.depth + 1, item = null))
                flush(ctx)
            }
            "li" -> {
                if (ctx.inline) return kids(inner)
                flush(ctx)
                val item = Item(ctx.list ?: "bullet", (ctx.depth - 1).coerceIn(0, MAX_INDENT), isTrue(css["--en-checked"]))
                kids(inner.copy(item = item))
                flush(inner.copy(item = item.copy(checked = false)))
            }
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                blockBreak(ctx)
                kids(inner.copy(heading = min(3, el.name[1] - '0'), style = style.copy(size = null)))
                blockBreak(ctx)
            }
            "blockquote" -> {
                blockBreak(ctx)
                kids(inner.copy(quote = true))
                blockBreak(ctx)
            }
            "pre" -> {
                blockBreak(ctx)
                kids(inner.copy(pre = true, code = !ctx.inline, style = style.copy(code = false, font = null)))
                blockBreak(ctx)
            }
            else -> when {
                isTrue(css["-en-codeblock"]) || isTrue(css["--en-codeblock"]) -> {
                    blockBreak(ctx)
                    kids(inner.copy(code = !ctx.inline, style = style.copy(code = false, font = null)))
                    blockBreak(ctx)
                }
                el.name in BLOCK -> {
                    blockBreak(ctx)
                    kids(inner)
                    blockBreak(ctx)
                }
                else -> kids(inner) // element w tekście (span, a, b, font…)
            }
        }
    }

    private fun read(enml: String): EnmlResult {
        val start = Ctx()
        walk(MarkupParser.parse(enml), start)
        flush(start)
        // Puste linie na początku i końcu notatki są zbędne
        fun blank(b: EnmlBlock) = b.type == "paragraph" && b.text.isEmpty()
        return EnmlResult(blocks.dropWhile(::blank).dropLastWhile(::blank), tables, encrypted)
    }

    companion object {
        private const val MAX_INDENT = 6
        private const val MAX_HREF = 2048
        private val SPACES = Regex("[ \t\r\n\u000c]+")
        private val HREF = Regex("^(https?:|mailto:|tel:|ftp:)", RegexOption.IGNORE_CASE)
        private val BLOCK = setOf(
            "div", "p", "section", "article", "header", "footer", "center", "address", "dl", "dt", "dd", "figure", "figcaption",
            "main", "nav", "aside", "en-note", "details", "summary", "body", "html", "form", "fieldset", "caption", "legend",
        )
        private val SKIP = setOf(
            "script", "style", "head", "title", "object", "embed", "iframe", "noscript", "svg", "button", "select", "textarea",
            "map", "applet", "video", "audio", "canvas",
        )

        fun read(enml: String): EnmlResult = EnmlReader().read(enml)

        private fun isTrue(v: String?) = v?.filterNot { it.isWhitespace() } == "true"

        /** Wiersze tabeli (także w thead/tbody/tfoot) jako listy komórek. */
        private fun tableRows(table: MarkupElement): List<List<MarkupElement>> = buildList {
            fun visit(el: MarkupElement) {
                for (c in el.children.filterIsInstance<MarkupElement>()) {
                    if (c.name == "tr") add(c.children.filterIsInstance<MarkupElement>().filter { it.name == "td" || it.name == "th" })
                    else if (c.name != "table") visit(c)
                }
            }
            visit(table)
        }

        // -------------------------------------------------------------- CSS i kolory

        private fun parseCss(style: String?): Map<String, String> {
            if (style.isNullOrEmpty()) return emptyMap()
            return style.split(';').filter { ':' in it }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim().lowercase() }
        }

        private val NAMED = mapOf(
            "black" to "#000000", "white" to "#ffffff", "red" to "#ff0000", "darkred" to "#8b0000", "maroon" to "#800000",
            "crimson" to "#dc143c", "orange" to "#ffa500", "darkorange" to "#ff8c00", "yellow" to "#ffff00", "gold" to "#ffd700",
            "green" to "#008000", "lime" to "#00ff00", "darkgreen" to "#006400", "olive" to "#808000", "teal" to "#008080",
            "blue" to "#0000ff", "navy" to "#000080", "darkblue" to "#00008b", "royalblue" to "#4169e1", "dodgerblue" to "#1e90ff",
            "aqua" to "#00ffff", "cyan" to "#00ffff", "purple" to "#800080", "violet" to "#ee82ee", "magenta" to "#ff00ff",
            "fuchsia" to "#ff00ff", "indigo" to "#4b0082", "pink" to "#ffc0cb", "brown" to "#a52a2a", "gray" to "#808080",
            "grey" to "#808080", "silver" to "#c0c0c0", "darkgray" to "#a9a9a9", "darkgrey" to "#a9a9a9", "lightgray" to "#d3d3d3",
        )
        private val IMPORTANT = Regex("\\s*!important$")
        private val HEX3 = Regex("#([0-9a-f]{3})")
        private val HEX6 = Regex("#([0-9a-f]{6})(?:[0-9a-f]{2})?")
        private val RGB = Regex("rgba?\\(\\s*(\\d+)[\\s,]+(\\d+)[\\s,]+(\\d+)(?:[\\s,/]+([\\d.]+%?))?\\s*\\)")

        private class Rgb(val r: Double, val g: Double, val b: Double, val a: Double)

        private fun rgb(color: String): Rgb? {
            val c = IMPORTANT.replace(color.trim().lowercase(), "")
            if (c in setOf("transparent", "inherit", "initial", "currentcolor")) return null
            val hex = NAMED[c] ?: c
            HEX3.matchEntire(hex)?.let { m ->
                val (r, g, b) = m.groupValues[1].map { "$it$it".toInt(16).toDouble() }
                return Rgb(r, g, b, 1.0)
            }
            HEX6.matchEntire(hex)?.let { m ->
                val (r, g, b) = m.groupValues[1].chunked(2).map { it.toInt(16).toDouble() }
                return Rgb(r, g, b, 1.0)
            }
            val m = RGB.matchEntire(c) ?: return null
            val alpha = m.groupValues[4]
            val a = when {
                alpha.isEmpty() -> 1.0
                alpha.endsWith("%") -> (alpha.dropLast(1).toDoubleOrNull() ?: return null) / 100
                else -> alpha.toDoubleOrNull() ?: return null
            }
            return Rgb(m.groupValues[1].toDouble(), m.groupValues[2].toDouble(), m.groupValues[3].toDouble(), a)
        }

        /** Kolor tekstu → jedna z nazw z api/README.md; czarny/biały/domyślny → brak koloru. */
        private fun mapColor(color: String): String? {
            val c = rgb(color) ?: return null
            if (c.a < 0.3) return null
            val (r, g, b) = listOf(c.r / 255, c.g / 255, c.b / 255)
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val l = (hi + lo) / 2
            val s = if (hi == lo) 0.0 else (hi - lo) / (1 - abs(2 * l - 1))
            if (s < 0.25 || hi - lo < 0.12) return if (l > 0.4 && l < 0.8) "gray" else null
            var h = when (hi) {
                r -> 60 * (((g - b) / (hi - lo)) % 6)
                g -> 60 * ((b - r) / (hi - lo) + 2)
                else -> 60 * ((r - g) / (hi - lo) + 4)
            }
            if (h < 0) h += 360
            return when {
                h < 15 || h >= 330 -> "red"
                h < 40 -> "orange"
                h < 70 -> "yellow"
                h < 170 -> "green"
                h < 260 -> "blue"
                else -> "purple"
            }
        }

        private val COLOR_TOKEN = Regex("#[0-9a-f]{3,8}|rgba?\\([^)]*\\)|[a-z]+", RegexOption.IGNORE_CASE)

        /** Tło fragmentu = zakreślenie (o ile to nie biel ani przezroczystość). */
        private fun isHighlight(color: String): Boolean {
            val c = COLOR_TOKEN.find(color)?.value?.let(::rgb) ?: return false
            return c.a > 0.2 && !(c.r > 240 && c.g > 240 && c.b > 240)
        }

        private val MONO = Regex("mono|courier|consolas|menlo|monaco|source code|fira code")
        private val HAND = Regex("comic|hand|marker|script|caveat|brush|chalk|cursive|kalam|indie")
        private val SERIF = Regex("serif|times|georgia|garamond|cambria|palatino|book antiqua|baskerville")

        private fun mapFont(family: String): String? {
            val f = family.lowercase()
            return when {
                MONO.containsMatchIn(f) -> "mono"
                HAND.containsMatchIn(f) -> "hand"
                "sans" in f -> null
                SERIF.containsMatchIn(f) -> "serif"
                else -> null
            }
        }

        private val SIZE_WORDS = mapOf(
            "xx-small" to "small", "x-small" to "small", "small" to "small", "medium" to null, "large" to "large", "x-large" to "huge",
            "xx-large" to "huge", "xxx-large" to "huge", "smaller" to "small", "larger" to "large",
        )
        private val SIZE = Regex("([\\d.]+)(px|pt|em|rem|%)?")

        /** Rozmiar CSS (px/pt/em/słowa) → small/large/huge; zwykły → null. */
        private fun mapSize(size: String): String? {
            val s = size.trim().lowercase()
            if (s in SIZE_WORDS) return SIZE_WORDS[s]
            val m = SIZE.matchEntire(s) ?: return null
            val n = m.groupValues[1].toDoubleOrNull() ?: return null
            val px = when (m.groupValues[2]) {
                "pt" -> n * 4 / 3
                "em", "rem" -> n * 16
                "%" -> n * 16 / 100
                else -> n
            }
            return when {
                px < 12.5 -> "small"
                px < 18.5 -> null
                px < 25 -> "large"
                else -> "huge"
            }
        }

        private val DIGITS = Regex("^\\d+")

        /** Styl po wejściu w element (znacznik + atrybut style). */
        private fun styleFor(el: MarkupElement, css: Map<String, String>, base: Style, inCode: Boolean): Style {
            var s = when (el.name) {
                "b", "strong" -> base.copy(bold = true)
                "i", "em", "cite", "dfn", "var" -> base.copy(italic = true)
                "u", "ins" -> base.copy(underline = true)
                "s", "strike", "del" -> base.copy(strike = true)
                "code", "tt", "kbd", "samp" -> if (inCode) base else base.copy(code = true)
                "mark" -> base.copy(highlight = true)
                "small" -> base.copy(size = "small")
                "big" -> base.copy(size = "large")
                "a" -> el.attrs["href"]?.trim()?.takeIf { it.length <= MAX_HREF && HREF.containsMatchIn(it) }?.let { base.copy(href = it) } ?: base
                "font" -> {
                    var f = base
                    el.attrs["color"]?.takeIf { it.isNotEmpty() }?.let { f = f.copy(color = mapColor(it)) }
                    el.attrs["face"]?.takeIf { it.isNotEmpty() }?.let { f = f.copy(font = mapFont(it)) }
                    val n = DIGITS.find(el.attrs["size"].orEmpty().trim())?.value?.toIntOrNull() ?: 0
                    if (n > 0) f = f.copy(size = if (n <= 2) "small" else if (n == 3) null else if (n <= 5) "large" else "huge")
                    f
                }
                else -> base
            }
            fun value(name: String) = css[name]?.takeIf { it.isNotEmpty() }
            value("font-weight")?.let { w ->
                s = s.copy(bold = w == "bold" || w == "bolder" || (DIGITS.find(w)?.value?.toIntOrNull() ?: 0) >= 600)
            }
            value("font-style")?.let { s = s.copy(italic = "italic" in it || "oblique" in it) }
            (css["text-decoration"] ?: css["text-decoration-line"])?.let { deco ->
                if ("underline" in deco) s = s.copy(underline = true)
                if ("line-through" in deco) s = s.copy(strike = true)
                if (deco == "none") s = s.copy(underline = false, strike = false)
            }
            value("color")?.let { s = s.copy(color = mapColor(it)) }
            val background = (css["background-color"] ?: css["background"]).orEmpty()
            if (value("--en-highlight") != null || css["-evernote-highlight"] == "true" || isHighlight(background)) s = s.copy(highlight = true)
            value("font-family")?.let { s = s.copy(font = if (inCode) null else mapFont(it)) }
            value("font-size")?.let { s = s.copy(size = mapSize(it)) }
            return s
        }
    }
}
