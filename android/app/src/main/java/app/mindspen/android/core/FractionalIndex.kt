package app.mindspen.android.core

/**
 * Indeksy ułamkowe (base62, z częścią całkowitą) — port api/tools/fractional-index.mjs.
 * Wektory testowe: api/fixtures/fractional-index.json.
 */
object FractionalIndex {
    const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val ZERO = '0'
    private const val MAX_DIGIT = 'z'
    private val SMALLEST_INTEGER = "A" + "0".repeat(26)

    /** Klucz ściśle pomiędzy [a] i [b]; null = brak sąsiada z tej strony. */
    fun keyBetween(a: String?, b: String?): String {
        if (a != null) validate(a)
        if (b != null) validate(b)
        require(a == null || b == null || a < b) { "$a >= $b" }
        if (a == null) {
            if (b == null) return "a$ZERO"
            val ib = integerPart(b)
            val fb = b.substring(ib.length)
            if (ib == SMALLEST_INTEGER) return ib + midpoint("", fb)
            if (ib < b) return ib
            return decrementInteger(ib) ?: throw IllegalArgumentException("cannot decrement any more")
        }
        if (b == null) {
            val ia = integerPart(a)
            val fa = a.substring(ia.length)
            return incrementInteger(ia) ?: (ia + midpoint(fa, null))
        }
        val ia = integerPart(a)
        val fa = a.substring(ia.length)
        val ib = integerPart(b)
        val fb = b.substring(ib.length)
        if (ia == ib) return ia + midpoint(fa, fb)
        val i = incrementInteger(ia) ?: throw IllegalArgumentException("cannot increment any more")
        return if (i < b) i else ia + midpoint(fa, null)
    }

    fun validate(key: String) {
        require(key.isNotEmpty()) { "empty order key" }
        require(key.all { DIGITS.indexOf(it) >= 0 }) { "invalid character: $key" }
        require(key != SMALLEST_INTEGER) { "invalid order key: $key" }
        val i = integerPart(key)
        val f = key.substring(i.length)
        require(!f.endsWith(ZERO)) { "invalid order key: $key" }
    }

    private fun midpoint(a: String, b: String?): String {
        require(b == null || a < b) { "$a >= $b" }
        require(!a.endsWith(ZERO) && (b == null || !b.endsWith(ZERO))) { "trailing zero" }
        if (b != null) {
            var n = 0
            while (n < b.length && (if (n < a.length) a[n] else ZERO) == b[n]) n++
            if (n > 0) return b.substring(0, n) + midpoint(a.substring(minOf(n, a.length)), b.substring(n))
        }
        val digitA = if (a.isEmpty()) 0 else DIGITS.indexOf(a[0])
        val digitB = if (b != null) DIGITS.indexOf(b[0]) else DIGITS.length
        if (digitB - digitA > 1) return DIGITS[Math.round(0.5 * (digitA + digitB)).toInt()].toString()
        if (b != null && b.length > 1) return b.substring(0, 1)
        return DIGITS[digitA].toString() + midpoint(if (a.isEmpty()) "" else a.substring(1), null)
    }

    private fun integerLength(head: Char): Int = when (head) {
        in 'a'..'z' -> head - 'a' + 2
        in 'A'..'Z' -> 'Z' - head + 2
        else -> throw IllegalArgumentException("invalid order key head: $head")
    }

    private fun integerPart(key: String): String {
        val len = integerLength(key[0])
        require(len <= key.length) { "invalid order key: $key" }
        return key.substring(0, len)
    }

    private fun incrementInteger(x: String): String? {
        require(x.length == integerLength(x[0])) { "invalid integer part: $x" }
        val head = x[0]
        val digs = StringBuilder(x.substring(1))
        var carry = true
        var i = digs.length - 1
        while (carry && i >= 0) {
            val d = DIGITS.indexOf(digs[i]) + 1
            if (d == DIGITS.length) digs.setCharAt(i, ZERO) else { digs.setCharAt(i, DIGITS[d]); carry = false }
            i--
        }
        if (!carry) return "$head$digs"
        if (head == 'Z') return "a$ZERO"
        if (head == 'z') return null
        val h = head + 1
        if (h > 'a') digs.append(ZERO) else digs.setLength(digs.length - 1)
        return "$h$digs"
    }

    private fun decrementInteger(x: String): String? {
        require(x.length == integerLength(x[0])) { "invalid integer part: $x" }
        val head = x[0]
        val digs = StringBuilder(x.substring(1))
        var borrow = true
        var i = digs.length - 1
        while (borrow && i >= 0) {
            val d = DIGITS.indexOf(digs[i]) - 1
            if (d == -1) digs.setCharAt(i, MAX_DIGIT) else { digs.setCharAt(i, DIGITS[d]); borrow = false }
            i--
        }
        if (!borrow) return "$head$digs"
        if (head == 'a') return "Z$MAX_DIGIT"
        if (head == 'A') return null
        val h = head - 1
        if (h < 'Z') digs.append(MAX_DIGIT) else digs.setLength(digs.length - 1)
        return "$h$digs"
    }
}
