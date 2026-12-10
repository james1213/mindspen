package app.mindspen.android.core

/** Skróty Markdown na początku bloku: „- ”, „1. ”, „[] ”, „# ”, „> ”. */
object BlockShortcuts {
    data class Match(val type: String, val level: Int?, val text: String)

    private val rules = listOf(
        "### " to Match("heading", 3, ""),
        "## " to Match("heading", 2, ""),
        "# " to Match("heading", 1, ""),
        "- " to Match("bullet", null, ""),
        "* " to Match("bullet", null, ""),
        "1. " to Match("numbered", null, ""),
        "[] " to Match("checkbox", null, ""),
        "[ ] " to Match("checkbox", null, ""),
        "> " to Match("quote", null, ""),
    )

    /** Zwraca nowy typ bloku i tekst bez znacznika albo null, gdy tekst nie zaczyna się od skrótu. */
    fun detect(text: String): Match? = rules.firstOrNull { text.startsWith(it.first) }
        ?.let { (prefix, m) -> m.copy(text = text.removePrefix(prefix)) }
}
