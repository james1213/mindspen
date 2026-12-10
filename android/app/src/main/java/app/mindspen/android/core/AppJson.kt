package app.mindspen.android.core

import kotlinx.serialization.json.Json

/** Wspólna konfiguracja JSON: pełne rekordy (także wartości domyślne), tolerancja nowych pól z serwera. */
val AppJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = true
}
