package app.mindspen.android.core

/** Liczba z polską odmianą: 1 notatka, 2 notatki, 5 notatek. */
fun plural(n: Int, one: String, few: String, many: String): String {
    val word = when {
        n == 1 -> one
        n % 10 in 2..4 && n % 100 !in 12..14 -> few
        else -> many
    }
    return "$n $word"
}
