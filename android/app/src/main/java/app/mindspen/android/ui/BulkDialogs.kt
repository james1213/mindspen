package app.mindspen.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.sync.SyncStatus

/** Tytuł i opis okna z postępem wysyłania dużej zmiany na serwer. */
data class Sending(val title: String, val label: String)

/** Mniej zmian niż tyle wysyła się w mgnieniu oka — pasek tylko by mignął. */
private const val WORTH_SHOWING = 100

/** Czy po tej operacji warto pokazać postęp wysyłania (dużo zmian i jest połączenie z serwerem). */
suspend fun worthShowingProgress(container: AppContainer): Boolean =
    container.sync.status.value != SyncStatus.OFFLINE && container.db.outbox().count() >= WORTH_SHOWING

/**
 * Zmiana wielu notatek: działa do końca także po zamknięciu okna albo obróceniu telefonu
 * (zakres aplikacji, nie ekranu).
 */
suspend fun <T> runToEnd(container: AppContainer, action: suspend () -> T): T = container.scope.async { action() }.await()

/** Potwierdzenie operacji na wielu notatkach; po niej — gdy zmian jest dużo — okno z postępem ([onSending]). */
@Composable
fun BulkDialog(
    container: AppContainer, question: String, text: String, action: String, sending: Sending,
    run: suspend () -> Unit, onDone: () -> Unit = {}, onSending: (Sending) -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(question) },
        text = { Text(text) },
        confirmButton = {
            TextButton(enabled = !working, onClick = {
                working = true
                scope.launch {
                    runToEnd(container, run)
                    val show = worthShowingProgress(container)
                    onDone()
                    onDismiss()
                    if (show) onSending(sending)
                }
            }) { Text(if (working) "Usuwam…" else action, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/**
 * Postęp wysyłania na serwer. Na telefonie zmiana jest już zapisana, więc okno można zamknąć w każdej chwili —
 * reszta wyśle się w tle. Samo się zamyka po wysłaniu albo po utracie połączenia.
 */
@Composable
fun SendingDialog(container: AppContainer, sending: Sending, onDismiss: () -> Unit) {
    var left by remember { mutableStateOf<Int?>(null) }
    var total by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        container.scheduler.syncNow()
        combine(container.db.outbox().observeCount(), container.sync.status) { count, status -> count to status }
            .collect { (count, status) ->
                total = maxOf(total, count)
                left = count
                if (count == 0 || status == SyncStatus.OFFLINE) onDismiss()
            }
    }
    val sent = total - (left ?: total)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(sending.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(sending.label)
                LinearProgressIndicator(progress = { if (total == 0) 0f else sent.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Text((if (total > 0) "Wysłano $sent z $total zmian. " else "") + "Możesz zamknąć to okno — reszta wyśle się w tle.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Zamknij") } },
    )
}
