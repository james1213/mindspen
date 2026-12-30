package app.mindspen.android.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import app.mindspen.android.core.AppJson

/** Zamiana rekordów na JSON i z powrotem według pola `entity`. */
object RecordCodec {
    @Suppress("UNCHECKED_CAST")
    fun serializer(entity: String): KSerializer<Any> = when (entity) {
        "notebook" -> NotebookRecord.serializer()
        "notebookMember" -> NotebookMemberRecord.serializer()
        "note" -> NoteRecord.serializer()
        "block" -> BlockRecord.serializer()
        "tag" -> TagRecord.serializer()
        "noteTag" -> NoteTagRecord.serializer()
        "attachment" -> AttachmentRecord.serializer()
        "noteMember" -> NoteMemberRecord.serializer()
        else -> throw IllegalArgumentException("Nieznana encja: $entity")
    } as KSerializer<Any>

    fun decode(entity: String, json: JsonObject): Any = AppJson.decodeFromJsonElement(serializer(entity), json)

    fun encode(entity: String, record: Any): JsonObject = AppJson.encodeToJsonElement(serializer(entity), record).jsonObject
}
