package app.mindspen.android.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.math.max

/** Plik gotowy do dołączenia: zapisany w telefonie i czekający na wysyłkę. */
data class ImportedFile(
    val isImage: Boolean,
    val sha256: String,
    val mimeType: String,
    val fileName: String,
    val size: Long,
    val width: Int?,
    val height: Int?,
    val thumbnailSha256: String?,
)

/**
 * Przygotowanie plików przed wysłaniem — api/README.md, rozdział 7 (te same zasady co w wersji webowej):
 * zdjęcia zmniejszone do 2560 px na dłuższym boku (JPEG 85%, z obrotem z EXIF i bez danych EXIF, np. GPS),
 * miniatura 512 px jako osobny plik; małe PNG/GIF/WebP bez zmian; limit 100 MB.
 */
class AttachmentImporter(private val resolver: ContentResolver, private val blobs: BlobStore, private val db: AppDatabase) {
    companion object {
        const val MAX_FILE_SIZE = 100L * 1024 * 1024
        const val MAX_SIDE = 2560
        const val THUMB_SIDE = 512
        private const val KEEP_AS_IS_MAX_BYTES = 2L * 1024 * 1024
        private val KEEP_AS_IS_TYPES = setOf("image/png", "image/gif", "image/webp")

        /** Nazwa pliku (do 255 znaków); po przekodowaniu zdjęcia do JPEG — z rozszerzeniem .jpg. */
        fun fileNameFor(name: String?, mimeType: String, isImage: Boolean): String {
            var n = name?.trim().orEmpty().ifEmpty { if (isImage) "zdjecie" else "plik" }
            if (isImage && mimeType == "image/jpeg" && !Regex("\\.jpe?g$", RegexOption.IGNORE_CASE).containsMatchIn(n)) {
                n = n.replace(Regex("\\.[^.]{1,5}$"), "") + ".jpg"
            }
            if (n.length <= 255) return n
            val ext = Regex("\\.[^.]{1,10}$").find(n)?.value.orEmpty()
            return n.take(255 - ext.length) + ext
        }
    }

    suspend fun import(uri: Uri): ImportedFile = withContext(Dispatchers.IO) {
        val (name, declaredSize) = describe(uri)
        if (declaredSize != null && declaredSize > MAX_FILE_SIZE) throw FileTooLargeException()
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        store(name, mime, declaredSize) { resolver.openInputStream(uri) }
    }

    /** Plik z importu notatek (np. załącznik z Evernote) — te same zasady co dla pliku wybranego w telefonie. */
    suspend fun import(file: File, name: String?, mimeType: String): ImportedFile = withContext(Dispatchers.IO) {
        if (file.length() > MAX_FILE_SIZE) throw FileTooLargeException()
        store(name, mimeType, file.length()) { file.inputStream() }
    }

    private suspend fun store(name: String?, mime: String, declaredSize: Long?, open: () -> InputStream?): ImportedFile {
        val image = if (mime.startsWith("image/")) prepareImage(mime, declaredSize, open) else null
        val result = if (image != null) {
            val (sha, size) = image.data?.let { blobs.write(it) } ?: copy(open)
            val thumb = image.thumbnail?.let { blobs.write(it).first }
            ImportedFile(true, sha, image.mimeType, fileNameFor(name, image.mimeType, true), size, image.width, image.height, thumb)
        } else {
            val (sha, size) = copy(open)
            ImportedFile(false, sha, mime, fileNameFor(name, mime, false), size, null, null, null)
        }
        val now = System.currentTimeMillis()
        db.uploads().upsert(PendingUpload(result.sha256, now))
        result.thumbnailSha256?.let { db.uploads().upsert(PendingUpload(it, now)) }
        return result
    }

    private fun copy(open: () -> InputStream?): Pair<String, Long> =
        open()?.use { blobs.write(it, MAX_FILE_SIZE) } ?: error("Nie można odczytać pliku")

    private fun describe(uri: Uri): Pair<String?, Long?> {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }
                val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getLong(it) }
                return name to size
            }
        }
        return uri.lastPathSegment to null
    }

    /** `data` = null: oryginał zostaje bez zmian (kopiujemy plik). */
    private class Prepared(val data: ByteArray?, val mimeType: String, val width: Int, val height: Int, val thumbnail: ByteArray?)

    private fun prepareImage(mime: String, declaredSize: Long?, open: () -> InputStream?): Prepared? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // W trybie inJustDecodeBounds decodeStream zawsze zwraca null — liczą się tylko wypełnione wymiary
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null // np. format, którego telefon nie odczyta
        val rotation = open()?.use { exifRotation(it) } ?: 0
        val (w, h) = if (rotation % 180 == 0) bounds.outWidth to bounds.outHeight else bounds.outHeight to bounds.outWidth
        val longest = max(w, h)
        val keep = mime in KEEP_AS_IS_TYPES && longest <= MAX_SIDE && (declaredSize ?: Long.MAX_VALUE) <= KEEP_AS_IS_MAX_BYTES

        // Dekodujemy od razu w zmniejszonej rozdzielczości (potęga 2), żeby nie zabrakło pamięci przy zdjęciach 50 Mpx
        val decode = BitmapFactory.Options().apply { inSampleSize = sampleSize(longest, MAX_SIDE) }
        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, decode) } ?: return null
        val full = scaleAndRotate(decoded, if (keep) longest else MAX_SIDE, rotation)
        try {
            val data = if (keep) null else jpeg(full, 85)
            val outW = if (keep) w else full.width
            val outH = if (keep) h else full.height
            val bigEnough = longest > THUMB_SIDE * 1.25 || (data?.size?.toLong() ?: declaredSize ?: 0L) > 300 * 1024
            val thumbnail = if (bigEnough) {
                val t = scaleAndRotate(full, THUMB_SIDE, 0)
                jpeg(t, 80).also { if (t !== full) t.recycle() }
            } else {
                null
            }
            return Prepared(data, if (keep) mime else "image/jpeg", outW, outH, thumbnail)
        } finally {
            full.recycle()
        }
    }

    private fun exifRotation(input: InputStream): Int = when (
        runCatching { ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    ) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
        else -> 0
    }

    private fun sampleSize(longest: Int, target: Int): Int {
        var s = 1
        while (longest / (s * 2) >= target) s *= 2
        return s
    }

    /** Zmniejsza (gdy trzeba) do `maxSide` na dłuższym boku i obraca; zwraca nową bitmapę, a źródło zwalnia. */
    private fun scaleAndRotate(src: Bitmap, maxSide: Int, rotation: Int): Bitmap {
        val scale = minOf(1f, maxSide.toFloat() / max(src.width, src.height))
        if (scale >= 1f && rotation == 0) return src
        val m = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
        }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray {
        // Przezroczystość (PNG) → białe tło, jak w wersji webowej
        val opaque = if (bitmap.hasAlpha()) {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
            }
        } else {
            bitmap
        }
        return ByteArrayOutputStream().use { out ->
            opaque.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (opaque !== bitmap) opaque.recycle()
            out.toByteArray()
        }
    }
}

