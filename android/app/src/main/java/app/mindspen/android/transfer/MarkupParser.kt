package app.mindspen.android.transfer

/**
 * Wyrozumiały parser XML/XHTML dla treści notatek Evernote — port web/src/import/markup.ts. Nie zgłasza błędów:
 * niezamknięte znaczniki domyka sam, nieznane encje zostawia jako tekst.
 */
sealed interface MarkupNode

class MarkupText(val text: String) : MarkupNode

class MarkupElement(val name: String, val attrs: Map<String, String>) : MarkupNode {
    val children = mutableListOf<MarkupNode>()
}

object MarkupParser {
    /** Znaczniki bez zawartości (w ENML zwykle i tak zapisane jako `<br/>`). */
    private val VOID = setOf("br", "hr", "img", "en-media", "en-todo", "col", "input", "meta", "link", "wbr", "area", "source")

    private val ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0", "ensp" to " ", "emsp" to " ",
        "thinsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…", "laquo" to "«", "raquo" to "»", "lsquo" to "‘",
        "rsquo" to "’", "sbquo" to "‚", "ldquo" to "“", "rdquo" to "”", "bdquo" to "„", "bull" to "•", "middot" to "·",
        "copy" to "©", "reg" to "®", "trade" to "™", "deg" to "°", "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢",
        "sect" to "§", "para" to "¶", "times" to "×", "divide" to "÷", "plusmn" to "±", "frac12" to "½", "frac14" to "¼",
        "frac34" to "¾", "sup2" to "²", "sup3" to "³", "micro" to "µ", "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓",
        "harr" to "↔", "check" to "✓", "iexcl" to "¡", "iquest" to "¿", "shy" to "",
        "aacute" to "á", "Aacute" to "Á", "eacute" to "é", "Eacute" to "É", "iacute" to "í", "Iacute" to "Í", "oacute" to "ó",
        "Oacute" to "Ó", "uacute" to "ú", "Uacute" to "Ú", "agrave" to "à", "egrave" to "è", "ograve" to "ò", "acirc" to "â",
        "ecirc" to "ê", "ocirc" to "ô", "auml" to "ä", "Auml" to "Ä", "ouml" to "ö", "Ouml" to "Ö", "uuml" to "ü", "Uuml" to "Ü",
        "szlig" to "ß", "ccedil" to "ç", "ntilde" to "ñ", "aring" to "å", "oslash" to "ø", "aelig" to "æ",
    )
    private val ENTITY = Regex("&(#x[0-9a-f]+|#\\d+|[a-z][a-z0-9]*);", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("([^\\s=/]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+)))?")
    private val NAME = Regex("^[^\\s/>]+")

    /** Zamienia encje (`&amp;`, `&#261;`, `&#x105;`) na znaki. */
    fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        return ENTITY.replace(s) { m ->
            val e = m.groupValues[1]
            if (e[0] == '#') {
                val code = (if (e[1] == 'x' || e[1] == 'X') e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()) ?: 0
                if (code in 1..0x10ffff) String(Character.toChars(code)) else m.value
            } else {
                ENTITIES[e] ?: ENTITIES[e.lowercase()] ?: m.value
            }
        }
    }

    private fun attrs(src: String): Map<String, String> = ATTR.findAll(src).associate { m ->
        val value = m.groups[2] ?: m.groups[3] ?: m.groups[4]
        m.groupValues[1].lowercase() to decodeEntities(value?.value.orEmpty())
    }

    /** Drzewo dokumentu. Korzeń ma nazwę `#root`. */
    fun parse(src: String): MarkupElement {
        val root = MarkupElement("#root", emptyMap())
        val stack = mutableListOf(root)
        fun text(s: String) {
            if (s.isNotEmpty()) stack.last().children += MarkupText(s)
        }
        /** Koniec szukanego fragmentu albo koniec tekstu. */
        fun after(needle: String, from: Int): Int = src.indexOf(needle, from).let { if (it < 0) src.length else it + needle.length }

        var i = 0
        while (i < src.length) {
            val lt = src.indexOf('<', i)
            if (lt < 0) {
                text(decodeEntities(src.substring(i)))
                break
            }
            if (lt > i) text(decodeEntities(src.substring(i, lt)))
            val next = src.getOrNull(lt + 1)
            when {
                src.startsWith("<![CDATA[", lt) -> {
                    val end = src.indexOf("]]>", lt)
                    text(src.substring(lt + 9, if (end < 0) src.length else end))
                    i = if (end < 0) src.length else end + 3
                }
                src.startsWith("<!--", lt) -> i = after("-->", lt)
                next == '!' || next == '?' -> {
                    // <!DOCTYPE …> (może zawierać [ … ]) i <?xml … ?>
                    var end = src.indexOf('>', lt)
                    val bracket = src.indexOf('[', lt)
                    if (bracket in 0 until end) end = src.indexOf('>', maxOf(0, src.indexOf(']', bracket)))
                    i = if (end < 0) src.length else end + 1
                }
                next == '/' -> {
                    val end = src.indexOf('>', lt)
                    val name = src.substring(lt + 2, if (end < 0) src.length else end).trim().lowercase()
                    // Zamykamy do pasującego znacznika; zamknięcie bez otwarcia ignorujemy
                    val at = stack.indexOfLast { it.name == name }
                    if (at > 0) while (stack.size > at) stack.removeAt(stack.size - 1)
                    i = if (end < 0) src.length else end + 1
                }
                else -> {
                    // Znacznik otwierający; '>' w cudzysłowie atrybutu nie kończy znacznika
                    var j = lt + 1
                    var quote: Char? = null
                    while (j < src.length) {
                        val ch = src[j]
                        if (quote != null) {
                            if (ch == quote) quote = null
                        } else if (ch == '"' || ch == '\'') quote = ch
                        else if (ch == '>') break
                        j++
                    }
                    val body = src.substring(lt + 1, j)
                    val name = NAME.find(body)?.value
                    if (name == null) {
                        text("<")
                        i = lt + 1
                    } else {
                        val el = MarkupElement(name.lowercase(), attrs(body.substring(name.length).removeSuffix("/")))
                        stack.last().children += el
                        if (!body.endsWith("/") && el.name !in VOID) stack += el
                        i = j + 1
                    }
                }
            }
        }
        return root
    }
}
