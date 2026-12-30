package app.mindspen.android.core

/** Kiedy zapisać pisany tekst (odpowiednik web/src/core/saveDelay.ts). */
object SaveDelay {
    /** Najdłużej tyle tekst może czekać na zapis, gdy ktoś pisze bez przerwy. */
    const val MAX_UNSAVED_MS = 2_000L

    /**
     * Za ile ms zapisać: [pause] po ostatnim klawiszu, ale nie później niż [MAX_UNSAVED_MS] od pierwszej
     * niezapisanej zmiany ([since]).
     */
    fun next(pause: Long, since: Long, now: Long): Long = minOf(pause, since + MAX_UNSAVED_MS - now).coerceAtLeast(0)

    /** Czas do odmierzania przerw — nie zmienia się przy przestawieniu zegara. */
    fun now(): Long = System.nanoTime() / 1_000_000
}
