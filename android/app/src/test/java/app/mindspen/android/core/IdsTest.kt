package app.mindspen.android.core

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.mindspen.android.Fixtures

class IdsTest {
    private val fx = Fixtures.read("derived-ids.json").jsonObject

    private fun field(o: Map<String, *>, k: String) = (o[k] as kotlinx.serialization.json.JsonElement).jsonPrimitive.content

    @Test
    fun derivedIdsMatchFixtures() {
        for (c in fx["nameUuid"]!!.jsonArray.map { it.jsonObject }) assertEquals(field(c, "expected"), Ids.nameUuid(field(c, "name")))
        for (c in fx["conflictCopy"]!!.jsonArray.map { it.jsonObject }) assertEquals(field(c, "expected"), Ids.conflictCopy(field(c, "opId")))
        for (c in fx["noteTag"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(field(c, "expected"), Ids.noteTag(field(c, "noteId"), field(c, "tagId")))
        }
        for (c in fx["notebookMember"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(field(c, "expected"), Ids.notebookMember(field(c, "notebookId"), field(c, "userId")))
        }
    }

    @Test
    fun v7IsTimeOrdered() {
        val a = Ids.v7(java.time.Instant.ofEpochMilli(1_000))
        val b = Ids.v7(java.time.Instant.ofEpochMilli(2_000))
        assertTrue(a < b)
        assertEquals('7', a[14])
    }
}
