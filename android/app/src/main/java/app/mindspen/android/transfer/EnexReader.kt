package app.mindspen.android.transfer

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.xml.parsers.SAXParserFactory

/** Plik z notatki Evernote: bajty w pliku tymczasowym, [hash] to ich MD5 (tak wskazuje go <en-media hash="…">). */
class EnexFile(val file: File, val mimeType: String, val fileName: String?, val hash: String)

class EnexNote(
    val title: String, val created: Instant?, val updated: Instant?, val tags: List<String>, val content: String,
    val files: List<EnexFile>, val sourceUrl: String?,
)

/**
 * Plik eksportu Evernote (.enex) czytany strumieniem: w pamięci jest najwyżej treść jednej notatki, a załączniki
 * trafiają od razu na dysk ([tempDir]) — eksport z telefonu pełnego zdjęć nie zmieściłby się w pamięci.
 */
class EnexReader(private val tempDir: File) {
    /** Wywołuje [onNote] dla każdej notatki; po jego zakończeniu pliki tymczasowe notatki są usuwane. */
    fun read(input: InputStream, onNote: (EnexNote) -> Unit) {
        val parser = SAXParserFactory.newInstance().newSAXParser()
        try {
            parser.parse(InputSource(input), Handler(onNote))
        } catch (e: SAXException) {
            (e.exception as? Stop)?.let { throw it.reason }
            throw TransferException(if (e is NotEnex) "to nie jest plik Mind's Pen (.mindspen) ani Evernote (.enex)" else "plik jest uszkodzony albo niepełny")
        }
    }

    private class NotEnex : SAXException("not enex")

    /** Błąd (albo przerwanie) z [read] → onNote, przeniesiony przez parser. */
    private class Stop(val reason: Throwable) : Exception(reason)

    private inner class Handler(private val onNote: (EnexNote) -> Unit) : DefaultHandler() {
        private val path = ArrayDeque<String>()
        private val text = StringBuilder()
        private var fields = mutableMapOf<String, String>()
        private var tags = mutableListOf<String>()
        private var files = mutableListOf<EnexFile>()
        private var data: Base64File? = null

        /** Nic nie pobieramy z sieci ani z dysku: DTD Evernote i ewentualne zewnętrzne encje są puste. */
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
            if (path.isEmpty() && qName != "en-export") throw NotEnex()
            path.addLast(qName)
            text.setLength(0)
            when (qName) {
                "note" -> clear()
                "resource" -> listOf("mime", "file-name").forEach(fields::remove)
                "data" -> if (path.contains("resource")) {
                    data?.discard()
                    data = Base64File(tempDir)
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (path.lastOrNull() == "data" && data != null) data!!.append(ch, start, length) else text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            path.removeLastOrNull()
            when (qName) {
                "tag" -> text.trim().toString().takeIf { it.isNotEmpty() }?.let(tags::add)
                "resource" -> {
                    data?.finish()?.let { (file, hash) ->
                        files += EnexFile(file, fields["mime"]?.ifEmpty { null } ?: "application/octet-stream", fields["file-name"]?.ifEmpty { null }, hash)
                    }
                    data = null
                }
                "note" -> {
                    val note = EnexNote(
                        fields["title"].orEmpty(), date(fields["created"]), date(fields["updated"]), tags, fields["content"].orEmpty(), files,
                        fields["source-url"]?.ifEmpty { null },
                    )
                    try {
                        onNote(note)
                    } catch (e: Throwable) {
                        throw SAXException(Stop(e))
                    } finally {
                        clear()
                    }
                }
                // source-url bywa też w resource-attributes — liczy się ten z notatki
                "source-url" -> if (path.lastOrNull() == "note-attributes") fields[qName] = text.trim().toString()
                "title", "created", "updated", "content" -> if (path.lastOrNull() == "note") fields[qName] = text.trim().toString()
                "mime", "file-name" -> fields[qName] = text.trim().toString()
            }
            text.setLength(0)
        }

        override fun endDocument() = clear()

        override fun fatalError(e: org.xml.sax.SAXParseException) {
            val notEnex = path.isEmpty()
            clear()
            throw if (notEnex) NotEnex() else e
        }

        private fun clear() {
            files.forEach { it.file.delete() }
            data?.discard()
            data = null
            fields = mutableMapOf()
            tags = mutableListOf()
            files = mutableListOf()
        }
    }

    /** Base64 (z dowolnymi białymi znakami) dekodowany po kawałku do pliku, razem ze skrótem MD5. */
    private class Base64File(dir: File) {
        private val file = File.createTempFile("enex-", ".tmp", dir)
        private val out: OutputStream = file.outputStream().buffered()
        private val md5 = MessageDigest.getInstance("MD5")
        private val buffer = ByteArray(64 * 1024)
        private var size = 0
        private var ok = true

        fun append(ch: CharArray, start: Int, length: Int) {
            for (i in start until start + length) {
                val c = ch[i]
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '=') {
                    buffer[size++] = c.code.toByte()
                    if (size == buffer.size) decode() // wielokrotność 4, więc pełne trójki bajtów
                }
            }
        }

        private fun decode() {
            if (size == 0 || !ok) return
            try {
                val bytes = Base64.getDecoder().decode(if (size == buffer.size) buffer else buffer.copyOf(size))
                md5.update(bytes)
                out.write(bytes)
            } catch (_: IllegalArgumentException) {
                ok = false
            }
            size = 0
        }

        /** Gotowy plik i jego MD5; null — uszkodzony base64. */
        fun finish(): Pair<File, String>? {
            decode()
            out.close()
            if (ok) return file to md5.digest().joinToString("") { "%02x".format(it) }
            file.delete()
            return null
        }

        fun discard() {
            out.close()
            file.delete()
        }
    }

    companion object {
        private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        /** Data Evernote `20231231T235959Z`; null, gdy niepoprawna. */
        fun date(s: String?): Instant? =
            runCatching { LocalDateTime.parse(s!!.trim(), DATE).toInstant(ZoneOffset.UTC) }.getOrNull()
    }
}
