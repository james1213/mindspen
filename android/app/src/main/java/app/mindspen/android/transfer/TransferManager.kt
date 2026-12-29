package app.mindspen.android.transfer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Co dzieje się z eksportem albo importem — żyje dłużej niż ekran, więc obrócenie telefonu niczego nie przerywa. */
sealed interface TransferState {
    data object Idle : TransferState
    data class Running(val importing: Boolean, val progress: TransferProgress?) : TransferState
    /** [inDownloads] = false — starszy Android: pliki czekają na „Udostępnij”. */
    data class Exported(val result: ExportResult, val uris: List<Uri>, val names: List<String>, val inDownloads: Boolean) : TransferState
    data class Imported(val result: ImportResult) : TransferState
    data class Failed(val importing: Boolean, val message: String) : TransferState
}

/** Uruchamia eksport i import w zakresie aplikacji i zapisuje gotowe pliki w folderze Pobrane. */
class TransferManager(
    private val context: Context, private val scope: CoroutineScope, private val exporter: NotesExporter, private val importer: NotesImporter,
    private val tempDir: File,
) {
    private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
    val state: StateFlow<TransferState> = _state
    private var job: Job? = null

    fun export(format: TransferFormat, notebookIds: Set<String>) = start(importing = false) {
        val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Downloads() else SharedFiles()
        try {
            val result = exporter.export(format, notebookIds, ::progress, target::create)
            target.finish()
            // Gdy plik o tej nazwie już był, system dopisuje numer — pokazujemy nazwę, pod którą naprawdę jest
            TransferState.Exported(result, target.uris, target.uris.map { source(it).name }, inDownloads = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        } catch (e: Throwable) {
            target.discard() // bez połówek plików po przerwaniu albo błędzie
            throw e
        }
    }

    fun import(uris: List<Uri>, notebookId: String?, skipExisting: Boolean) = start(importing = true) {
        TransferState.Imported(importer.import(uris.map(::source), notebookId, skipExisting, ::progress))
    }

    fun cancel() {
        job?.cancel()
    }

    /** Przerywa i czeka na koniec — przed wylogowaniem, żeby import nie dopisał nic do wyczyszczonej bazy. */
    suspend fun stop() {
        job?.cancelAndJoin()
        dismiss()
    }

    /** Zamyka okno z wynikiem. */
    fun dismiss() {
        if (_state.value !is TransferState.Running) _state.value = TransferState.Idle
    }

    private fun progress(p: TransferProgress) {
        (_state.value as? TransferState.Running)?.let { _state.value = it.copy(progress = p) }
    }

    private fun start(importing: Boolean, action: suspend () -> TransferState) {
        if (_state.value is TransferState.Running) return
        _state.value = TransferState.Running(importing, null)
        job = scope.launch {
            _state.value = try {
                tempDir.deleteRecursively() // resztki po przerwanej wcześniej pracy
                action()
            } catch (_: CancellationException) {
                TransferState.Idle
            } catch (e: Exception) {
                Log.e("Transfer", "Nie udało się", e)
                TransferState.Failed(importing, if (e is IOException) "Nie udało się odczytać albo zapisać pliku. Sprawdź, czy w telefonie jest wolne miejsce." else e.message ?: e.toString())
            }
        }
    }

    /** Nazwa i rozmiar wskazanego pliku. */
    fun source(uri: Uri): ImportSource {
        val resolver = context.contentResolver
        var name = uri.lastPathSegment ?: "plik"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        return ImportSource(name, size) { resolver.openInputStream(uri) ?: throw IOException("Nie można odczytać pliku") }
    }

    /** Okno „Udostępnij” dla gotowych plików (np. wysłanie na Dysk albo mailem). */
    fun shareIntent(uris: List<Uri>): Intent {
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.setType(MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, "Udostępnij kopię notatek").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private interface Target {
        val uris: List<Uri>
        fun create(fileName: String): OutputStream
        fun finish()
        fun discard()
    }

    /** Folder Pobrane (Android 10+): bez pytania o uprawnienia. Do końca eksportu pliki są ukryte. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private inner class Downloads : Target {
        override val uris = mutableListOf<Uri>()
        private val resolver = context.contentResolver

        override fun create(fileName: String): OutputStream {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, MIME)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Nie można utworzyć pliku")
            uris += uri
            return resolver.openOutputStream(uri) ?: throw IOException("Nie można zapisać pliku")
        }

        override fun finish() = uris.forEach { resolver.update(it, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) }

        override fun discard() = uris.forEach { runCatching { resolver.delete(it, null, null) } }
    }

    /** Android 8–9: zapis do Pobranych wymagałby uprawnienia, więc pliki przekazuje „Udostępnij”. */
    private inner class SharedFiles : Target {
        override val uris = mutableListOf<Uri>()
        private val dir = File(context.cacheDir, "export").apply {
            deleteRecursively()
            mkdirs()
        }

        override fun create(fileName: String): OutputStream {
            val file = File(dir, fileName)
            uris += FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            return file.outputStream()
        }

        override fun finish() = Unit
        override fun discard() {
            dir.deleteRecursively()
        }
    }

    private companion object {
        /** Ogólny typ: przy własnych rozszerzeniach inny typ potrafi dopisać do nazwy drugie rozszerzenie. */
        const val MIME = "application/octet-stream"
    }
}
