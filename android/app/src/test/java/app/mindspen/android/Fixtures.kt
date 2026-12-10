package app.mindspen.android

import kotlinx.serialization.json.JsonElement
import app.mindspen.android.core.AppJson
import java.io.File

/** Wspólne przypadki testowe z api/fixtures (ścieżka ustawiana w app/build.gradle.kts). */
object Fixtures {
    val dir: File = File(System.getProperty("fixtures.dir") ?: error("Brak -Dfixtures.dir"))

    fun read(relative: String): JsonElement = AppJson.parseToJsonElement(File(dir, relative).readText())

    fun syncScenarios(): List<File> = File(dir, "sync").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
}
