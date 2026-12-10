package app.mindspen.android.core

import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

/** Identyfikatory — api/README.md, rozdział 2. */
object Ids {
    private val random = SecureRandom()

    /** UUIDv7: czas w ms + losowość — rekordy tworzone na urządzeniu, także offline. */
    fun v7(now: Instant = Instant.now()): String {
        val msb = (now.toEpochMilli() shl 16) or 0x7000L or (random.nextInt().toLong() and 0x0FFFL)
        val lsb = (random.nextLong() and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE
        return UUID(msb, lsb).toString()
    }

    /** UUIDv3 = MD5 z bajtów UTF-8 nazwy, bez przestrzeni nazw. */
    fun nameUuid(name: String): String = UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8)).toString()

    fun conflictCopy(opId: String) = nameUuid("conflict-copy:${opId.lowercase()}")
    fun noteTag(noteId: String, tagId: String) = nameUuid("note-tag:${noteId.lowercase()}:${tagId.lowercase()}")
    fun notebookMember(notebookId: String, userId: String) =
        nameUuid("notebook-member:${notebookId.lowercase()}:${userId.lowercase()}")
}
