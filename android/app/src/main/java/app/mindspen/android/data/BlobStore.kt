package app.mindspen.android.data

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Pliki (oryginały i miniatury) w pamięci telefonu, adresowane skrótem SHA-256 jak na serwerze
 * (api/README.md, rozdział 7). Katalog prywatny aplikacji — znika przy odinstalowaniu i wylogowaniu.
 */
class BlobStore(private val dir: File) {
    init {
        dir.mkdirs()
    }

    fun file(sha256: String): File = File(dir, sha256)

    fun has(sha256: String): Boolean = file(sha256).isFile

    /** Zapisuje strumień, licząc przy tym skrót; zwraca skrót i rozmiar. Zapis przez plik tymczasowy — bez połówek. */
    fun write(input: InputStream, maxBytes: Long = Long.MAX_VALUE): Pair<String, Long> {
        val tmp = File.createTempFile("in-", ".tmp", dir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw FileTooLargeException()
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val target = file(sha)
            if (target.isFile) tmp.delete() else if (!tmp.renameTo(target)) error("Nie udało się zapisać pliku")
            return sha to total
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun write(bytes: ByteArray): Pair<String, Long> = write(bytes.inputStream())

    /** Usuwa pliki (wylogowanie — wszystkie; po wygaśnięciu sesji zostają czekające na wysłanie). */
    fun clear(except: Set<String> = emptySet()) {
        dir.listFiles()?.forEach { if (it.name !in except) it.delete() }
    }
}

class FileTooLargeException : IllegalArgumentException("Plik jest większy niż 100 MB")
