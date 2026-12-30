package app.mindspen.android.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import app.mindspen.android.data.applyPatch

/**
 * Atrapa serwera dla testów klienta: stosuje łatki „ostatni zapis wygrywa”, nadaje wersje i seq.
 * Pełne reguły serwera sprawdzają testy serwera — tu chodzi o zachowanie klienta.
 */
class FakeServer(private val userId: String) : SyncApi {
    val records = linkedMapOf<String, JsonObject>()
    val revoked = mutableListOf<JsonObject>()
    var seq = 0L
    val pushed = mutableListOf<JsonObject>()
    /** Notatniki, w których użytkownik nie może tworzyć notatek. */
    val readOnlyNotebooks = mutableSetOf<String>()
    /** Notatki, w których nie wolno dodawać bloków (np. odebrano uprawnienia). */
    val readOnlyNotes = mutableSetOf<String>()
    /** Odrzuca każdy nowy blok (serwer w złym stanie) — klient nie może się zapętlić. */
    var rejectAllNewBlocks = false
    val blobs = mutableMapOf<String, ByteArray>()
    /** Kolejność zdarzeń: „blob:<sha>” i „push:<entity>” — do sprawdzania, że pliki idą przed rekordami. */
    val events = mutableListOf<String>()
    val tooLarge = mutableSetOf<String>()
    /** Wywoływane w trakcie push — symuluje pisanie użytkownika w czasie wysyłki. */
    var duringPush: (suspend () -> Unit)? = null
    /** Zerwane połączenie: BEFORE — zmiany nie dotarły, AFTER — serwer je zapisał, ale odpowiedź przepadła. */
    enum class Fail { BEFORE, AFTER }
    var failNextPush: Fail? = null
    /** Inny wyjątek niż błąd sieci (np. zatrzymanie pracy w tle przez system). */
    var failure: () -> Exception = { java.io.IOException("timeout") }
    /** Wyniki już przetworzonych operacji (powtórzony opId niczego nie zmienia). */
    private val processed = mutableMapOf<String, JsonObject>()

    /** Notatniki znane serwerowi oprócz tych z [records]; null — nie sprawdzaj, czy notatnik notatki istnieje. */
    var knownNotebooks: Set<String>? = null

    override suspend fun hasBlob(sha256: String) = sha256 in blobs

    override suspend fun putBlob(sha256: String, file: java.io.File) {
        if (sha256 in tooLarge) throw app.mindspen.android.api.ApiException(413, "payload_too_large", "Too large")
        events += "blob:$sha256"
        blobs[sha256] = file.readBytes()
    }

    override suspend fun push(changes: List<JsonObject>): List<JsonObject> {
        val fail = failNextPush
        failNextPush = null
        val typing = duringPush
        duringPush = null
        typing?.invoke()
        if (fail == Fail.BEFORE) throw failure()
        val results = changes.map { c -> processed.getOrPut(c["opId"]!!.jsonPrimitive.content) { applyChange(c) } }
        if (fail == Fail.AFTER) throw failure()
        return results
    }

    private fun applyChange(c: JsonObject): JsonObject {
        pushed += c
        events += "push:${c["entity"]!!.jsonPrimitive.content}"
        val entity = c["entity"]!!.jsonPrimitive.content
        val id = c["id"]!!.jsonPrimitive.content
        val patch = c["patch"]!!.jsonObject
        val key = "$entity:$id"
        val current = records[key]
        val notebook = patch["notebookId"]?.jsonPrimitive?.content
        if (entity == "note" && notebook != null && knownNotebooks?.contains(notebook) == false && "notebook:$notebook" !in records) {
            return JsonObject(mapOf("opId" to c["opId"]!!, "status" to JsonPrimitive("rejected"), "reason" to JsonPrimitive("parent_not_found")))
        }
        if (current == null) {
            val reason = when {
                entity == "block" && rejectAllNewBlocks -> "forbidden"
                entity == "note" && patch["notebookId"]?.jsonPrimitive?.content in readOnlyNotebooks -> "forbidden"
                entity == "block" && "note:${patch["noteId"]?.jsonPrimitive?.content}" !in records -> "parent_not_found"
                entity == "block" && patch["noteId"]?.jsonPrimitive?.content in readOnlyNotes -> "forbidden"
                else -> null
            }
            if (reason != null) {
                return JsonObject(mapOf("opId" to c["opId"]!!, "status" to JsonPrimitive("rejected"),
                    "reason" to JsonPrimitive(reason)))
            }
        }
        // Reguła 12 z api/README.md: treść zmieniona po wersji bazowej — kopia konfliktowa zamiast nadpisania
        if (current != null && "text" in patch && patch["text"] != current["text"] &&
            (current["contentVersion"]?.jsonPrimitive?.long ?: 0) > c["baseVersion"]!!.jsonPrimitive.long
        ) {
            val copyId = app.mindspen.android.core.Ids.conflictCopy(c["opId"]!!.jsonPrimitive.content)
            val copy = current.applyPatch(JsonObject(mapOf("id" to JsonPrimitive(copyId), "text" to patch["text"]!!,
                "conflictOf" to JsonPrimitive(id), "version" to JsonPrimitive(1), "contentVersion" to JsonPrimitive(1),
                "seq" to JsonPrimitive(++seq))))
            records["block:$copyId"] = copy
            return JsonObject(mapOf("opId" to c["opId"]!!, "status" to JsonPrimitive("conflict"), "record" to current,
                "conflictCopy" to copy))
        }
        val version = (current?.get("version")?.jsonPrimitive?.long ?: 0) + 1
        val base = current ?: JsonObject(
            mapOf("id" to JsonPrimitive(id), "entity" to JsonPrimitive(entity), "createdBy" to JsonPrimitive(userId),
                "deleted" to JsonPrimitive(false)) +
                // Jak prawdziwy serwer: właścicielem nowego notatnika jest autor
                (if (entity == "notebook") mapOf("ownerId" to JsonPrimitive(userId), "kind" to JsonPrimitive("regular")) else emptyMap()),
        )
        val updated = base.applyPatch(patch).applyPatch(
            JsonObject(
                mapOf("version" to JsonPrimitive(version), "seq" to JsonPrimitive(++seq),
                    "updatedAt" to JsonPrimitive("2026-12-10T12:00:00Z"), "updatedBy" to JsonPrimitive(userId),
                    "contentVersion" to JsonPrimitive(version)).filterKeys { it != "contentVersion" || (entity == "block" && (current == null || "text" in patch)) },
            ),
        )
        records[key] = updated
        return JsonObject(mapOf("opId" to c["opId"]!!, "status" to JsonPrimitive("applied"), "record" to updated))
    }

    /** Rekord zapisany na serwerze przez kogoś innego (w całości, z nowym seq). */
    fun serverWrite(record: JsonObject) {
        records["${record["entity"]!!.jsonPrimitive.content}:${record["id"]!!.jsonPrimitive.content}"] =
            JsonObject(record + ("seq" to JsonPrimitive(++seq)))
    }

    /** Zmiana „z innego urządzenia”. */
    fun remoteEdit(entity: String, id: String, patch: JsonObject) {
        val key = "$entity:$id"
        val cur = records.getValue(key)
        val version = JsonPrimitive(cur["version"]!!.jsonPrimitive.long + 1)
        records[key] = cur.applyPatch(patch).applyPatch(
            JsonObject(mapOf("version" to version, "seq" to JsonPrimitive(++seq)) +
                (if ("text" in patch) mapOf("contentVersion" to version) else emptyMap())),
        )
    }

    fun revoke(entity: String, id: String) {
        revoked += JsonObject(mapOf("entity" to JsonPrimitive(entity), "id" to JsonPrimitive(id), "seq" to JsonPrimitive(++seq)))
    }

    /** Granica jak na prawdziwym serwerze: starszy kursor (poza 0) dostaje 410. */
    var purgedSeq = 0L

    /** Przywrócenie z kopii: stare rekordy z przesuniętymi numerami zmian (deploy/after-restore.sql). */
    fun restore(backup: Map<String, JsonObject>) {
        records.clear()
        purgedSeq = seq + 1_000_000_000
        seq = purgedSeq
        for ((key, r) in backup) records[key] = r.applyPatch(JsonObject(mapOf("seq" to JsonPrimitive(++seq))))
    }

    /** Ile rekordów w jednej paczce pull. */
    var pageSize = Int.MAX_VALUE
    /** Starszy serwer nie zna `countRemaining`. */
    var oldServer = false

    override suspend fun changes(cursor: Long, notebookId: String?, countRemaining: Boolean): JsonObject {
        if (cursor in 1 until purgedSeq) throw app.mindspen.android.api.ApiException(410, "cursor_expired", "Gone")
        val all = records.values.filter { it["seq"]!!.jsonPrimitive.long > cursor }.sortedBy { it["seq"]!!.jsonPrimitive.long }
        val recs = all.take(pageSize)
        val hasMore = recs.size < all.size
        val next = if (hasMore) recs.last()["seq"]!!.jsonPrimitive.long else seq
        val revs = revoked.filter { it["seq"]!!.jsonPrimitive.long in cursor + 1..next }
        return JsonObject(
            mapOf("records" to JsonArray(recs), "revoked" to JsonArray(revs), "cursor" to JsonPrimitive(next),
                "hasMore" to JsonPrimitive(hasMore)) +
                (if (countRemaining && !oldServer) mapOf("remaining" to JsonPrimitive(all.size - recs.size)) else emptyMap()),
        )
    }
}
