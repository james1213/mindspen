package app.mindspen.android.core

import java.text.Normalizer

/**
 * Ujednolicenie tekstu do wyszukiwania: małe litery, bez znaków diakrytycznych.
 * „ł” nie rozkłada się w Unicode na „l” + znak, więc mapujemy je ręcznie („Żółty” → „zolty”).
 */
object TextFold {
    private val special = mapOf('ł' to "l", 'ø' to "o", 'đ' to "d", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe")

    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            special[ch]?.let { out.append(it) } ?: out.append(ch)
        }
        return out.toString()
    }
}
