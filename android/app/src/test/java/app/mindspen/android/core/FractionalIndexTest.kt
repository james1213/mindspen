package app.mindspen.android.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import app.mindspen.android.Fixtures

class FractionalIndexTest {
    private val fx = Fixtures.read("fractional-index.json").jsonObject

    private fun str(e: JsonElement?): String? = if (e == null || e is JsonNull) null else e.jsonPrimitive.content

    @Test
    fun between() {
        for (c in fx["between"]!!.jsonArray) {
            val o = c.jsonObject
            assertEquals("keyBetween(${str(o["a"])}, ${str(o["b"])})", str(o["expected"]),
                FractionalIndex.keyBetween(str(o["a"]), str(o["b"])))
        }
    }

    @Test
    fun invalid() {
        for (c in fx["invalid"]!!.jsonArray) {
            val o = c.jsonObject
            assertThrows(IllegalArgumentException::class.java) { FractionalIndex.keyBetween(str(o["a"]), str(o["b"])) }
        }
    }

    @Test
    fun sequences() {
        val steps: Map<String, (String?) -> String> = mapOf(
            "append" to { p -> FractionalIndex.keyBetween(p, null) },
            "prepend" to { p -> FractionalIndex.keyBetween(null, p) },
            "insertAfterFirst" to { p -> FractionalIndex.keyBetween("a0", p ?: "a1") },
        )
        for ((name, step) in steps) {
            val expected = fx["sequences"]!!.jsonObject[name]!!.jsonObject["keys"]!!.jsonArray.map { it.jsonPrimitive.content }
            var last: String? = null
            val actual = expected.map { step(last).also { last = it } }
            assertEquals(name, expected, actual)
        }
    }
}
