/** Najdłużej tyle pisany tekst może czekać na zapis, gdy ktoś pisze bez przerwy. */
export const MAX_UNSAVED_MS = 2_000;

/**
 * Za ile ms zapisać: `pause` po ostatnim klawiszu, ale nie później niż MAX_UNSAVED_MS od pierwszej niezapisanej
 * zmiany (`since`). Odpowiednik SaveDelay.kt.
 */
export const saveDelay = (pause: number, since: number, now: number) =>
  Math.max(0, Math.min(pause, since + MAX_UNSAVED_MS - now));
