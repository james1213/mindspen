package app.mindspen.android.ui.editor

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.mindspen.android.AppContainer
import app.mindspen.android.data.AttachmentRecord
import java.io.File
import kotlin.math.max

/** Blok zdjęcia albo pliku: miniatura / karta pliku, wysyłanie, usuwanie, podgląd na pełnym ekranie. */
@Composable
fun AttachmentBlockView(container: AppContainer, vm: EditorViewModel, block: EditorBlock, readOnly: Boolean = false) {
    val id = block.attachmentId
    val attachment by remember(id) {
        if (id == null) kotlinx.coroutines.flow.flowOf(null) else container.notes.observeAttachment(id)
    }.collectAsState(initial = null)
    val a = attachment
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        when {
            a == null -> Text("Załącznik jest niedostępny (jeszcze się synchronizuje albo został usunięty).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 44.dp, top = 8.dp, bottom = 8.dp))
            block.type == "image" -> ImageAttachment(container, a)
            else -> FileAttachment(container, a)
        }
        if (a != null) {
            val uploading by remember(a.sha256) { container.notes.observeUploadPending(a.sha256) }.collectAsState(false)
            if (uploading) {
                Surface(shape = RoundedCornerShape(50), tonalElevation = 4.dp,
                    modifier = Modifier.align(if (block.type == "image") Alignment.TopStart else Alignment.BottomStart).padding(6.dp)) {
                    Text("Wysyłanie…", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
        }
        if (!readOnly) {
            Surface(shape = RoundedCornerShape(50), tonalElevation = 4.dp,
                modifier = Modifier.align(if (block.type == "image") Alignment.TopEnd else Alignment.CenterEnd).padding(4.dp)) {
                IconButton(onClick = { vm.removeAttachment(block) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, "Usuń załącznik", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun ImageAttachment(container: AppContainer, a: AttachmentRecord) {
    var open by remember { mutableStateOf(false) }
    val bitmap = rememberBlobBitmap(container, a.thumbnailSha256 ?: a.sha256, maxSide = 1080)
    val ratio = if ((a.width ?: 0) > 0 && (a.height ?: 0) > 0) a.width!!.toFloat() / a.height!! else 4f / 3
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.4f, 3f)).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable { open = true },
        contentAlignment = Alignment.Center,
    ) {
        when (val b = bitmap.value) {
            is BlobBitmap.Ready -> Image(b.bitmap.asImageBitmap(), a.fileName, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize())
            is BlobBitmap.Failed -> Text("Nie udało się pobrać zdjęcia", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            BlobBitmap.Loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
    if (open) ImageViewer(container, a) { open = false }
}

/** Zdjęcie w pełnym rozmiarze, z przybliżaniem dwoma palcami. Oryginał pobierany dopiero teraz. */
@Composable
private fun ImageViewer(container: AppContainer, a: AttachmentRecord, onClose: () -> Unit) {
    val original = rememberBlobBitmap(container, a.sha256, maxSide = 4096)
    val preview = rememberBlobBitmap(container, a.thumbnailSha256 ?: a.sha256, maxSide = 1080)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val shown = (original.value as? BlobBitmap.Ready ?: preview.value as? BlobBitmap.Ready)?.bitmap
            if (shown != null) {
                Image(
                    shown.asImageBitmap(), a.fileName, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().transformable(transform)
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
            } else {
                Text(if (original.value is BlobBitmap.Failed) "Nie udało się pobrać zdjęcia." else "Pobieranie…",
                    color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(a.fileName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 8.dp))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Zamknij", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun FileAttachment(container: AppContainer, a: AttachmentRecord) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(end = 48.dp).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = !busy) {
                busy = true
                scope.launch {
                    try {
                        openFile(context, container.blobFile(a.sha256), a.fileName, a.mimeType)
                    } catch (_: Exception) {
                        Toast.makeText(context, "Nie udało się pobrać pliku", Toast.LENGTH_SHORT).show()
                    } finally {
                        busy = false
                    }
                }
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.fileName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (busy) "Pobieranie…" else formatSize(a.size), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Otwiera plik w innej aplikacji (kopia z czytelną nazwą w katalogu tymczasowym, udostępniona przez FileProvider). */
private suspend fun openFile(context: Context, blob: File, fileName: String, mimeType: String) {
    val copy = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "open").apply { mkdirs() }
        val safe = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        File(dir, safe).also { blob.copyTo(it, overwrite = true) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(intent, fileName))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "Brak aplikacji, która otworzy ten plik", Toast.LENGTH_SHORT).show()
    }
}

private sealed interface BlobBitmap {
    data object Loading : BlobBitmap
    data class Ready(val bitmap: Bitmap) : BlobBitmap
    data object Failed : BlobBitmap
}

/** Bitmapa pliku (z pamięci telefonu albo pobrana); przy błędzie ponawia z rosnącym odstępem. */
@Composable
private fun rememberBlobBitmap(container: AppContainer, sha256: String, maxSide: Int) =
    produceState<BlobBitmap>(BlobBitmap.Loading, sha256, maxSide) {
        for (attempt in 0..5) {
            val bitmap = runCatching {
                val file = container.blobFile(sha256)
                withContext(Dispatchers.IO) { decodeSampled(file, maxSide) }
            }.getOrNull()
            if (bitmap != null) {
                value = BlobBitmap.Ready(bitmap)
                return@produceState
            }
            value = BlobBitmap.Failed
            // Plik mógł jeszcze nie dotrzeć na serwer z innego urządzenia
            delay(5_000L shl attempt)
        }
    }

private fun decodeSampled(file: File, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Rozmiar pliku dla ludzi: „840 KB”, „3,2 MB”. */
fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) {
        v /= 1024
        i++
    }
    val text = if (v < 10) "%.1f".format(java.util.Locale.forLanguageTag("pl-PL"), v).removeSuffix(",0") else "%.0f".format(v)
    return "$text ${units[i]}"
}
