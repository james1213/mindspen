package app.mindspen.android.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val time = DateTimeFormatter.ofPattern("HH:mm")
private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("pl"))
private val full = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("pl"))

/** „14:05”, „wczoraj”, „12 gru”, „3 mar 2025”. */
fun friendlyDate(iso: String, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
    val t = runCatching { Instant.parse(iso).atZone(zone) }.getOrNull() ?: return ""
    val d = t.toLocalDate()
    return when {
        d == today -> t.format(time)
        d == today.minusDays(1) -> "wczoraj"
        d.year == today.year -> t.format(dayMonth)
        else -> t.format(full)
    }
}
