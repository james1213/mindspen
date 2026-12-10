package app.mindspen.android.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import app.mindspen.android.Fixtures

/** Każdy rekord ze scenariuszy serwera da się odczytać i zapisać bez utraty pól. */
class RecordsSerializationTest {
    @Test
    fun allFixtureRecordsRoundTrip() {
        var count = 0
        for (file in Fixtures.syncScenarios()) {
            val fx = Fixtures.read("sync/" + file.name).jsonObject
            val records = fx["given"]!!.jsonObject["records"]!!.jsonArray + fx["then"]!!.jsonObject["records"]!!.jsonArray
            for (r in records) {
                val json = r.jsonObject
                val entity = json["entity"]!!.jsonPrimitive.content
                val decoded = RecordCodec.decode(entity, json)
                val encoded: JsonObject = RecordCodec.encode(entity, decoded)
                assertEquals("${file.name}: $entity", json, encoded)
                count++
            }
        }
        assert(count > 500)
    }
}
