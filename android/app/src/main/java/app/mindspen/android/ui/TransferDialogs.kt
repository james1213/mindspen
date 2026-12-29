package app.mindspen.android.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mindspen.android.AppContainer
import app.mindspen.android.core.plural
import app.mindspen.android.data.NotebookItem
import app.mindspen.android.sync.SyncPhase
import app.mindspen.android.transfer.ExportResult
import app.mindspen.android.transfer.ImportResult
import app.mindspen.android.transfer.TransferFormat
import app.mindspen.android.transfer.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ALL = ""

/** Wybór formatu i notatnika do eksportu. Postęp i wynik pokazuje [TransferStatusDialog]. */
@Composable
fun ExportDialog(container: AppContainer, notebooks: List<NotebookItem>, current: String?, onDismiss: () -> Unit) {
    var format by rememberSaveable { mutableStateOf(TransferFormat.MINDSPEN) }
    var source by rememberSaveable { mutableStateOf(current ?: ALL) }
    val sync by container.sync.progress.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eksport notatek") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormatOption("Mind's Pen (.mindspen)", "Przenosi wszystko: bloki, przypięcia, notatniki, tagi i pliki. Do kopii i przenosin między kontami.",
                    format == TransferFormat.MINDSPEN) { format = TransferFormat.MINDSPEN }
                FormatOption("Evernote (.enex)", "Do wczytania w Evernote i innych programach. Bez bloków i przypięć.",
                    format == TransferFormat.ENEX) { format = TransferFormat.ENEX }
                val all = if (format == TransferFormat.ENEX) "Wszystkie (osobny plik dla każdego)" else "Wszystkie notatniki"
                Choice("Co wyeksportować", listOf(ALL to all) + notebooks.map { it.notebook.id to it.name }, source) { source = it }
                Hint("Notatki w koszu są pomijane.")
                if (sync?.phase == SyncPhase.PULL) Hint("Trwa pobieranie notatek z serwera. Poczekaj, aż się skończy — inaczej w pliku będzie tylko to, co już tu jest.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                container.transfer.export(format, if (source == ALL) notebooks.map { it.notebook.id }.toSet() else setOf(source))
                onDismiss()
            }) { Text("Eksportuj") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/** Co zrobić z plikami wybranymi do importu. */
@Composable
fun ImportDialog(container: AppContainer, uris: List<Uri>, notebooks: List<NotebookItem>, onDismiss: () -> Unit) {
    var target by rememberSaveable { mutableStateOf(ALL) }
    var skipExisting by rememberSaveable { mutableStateOf(true) }
    val names by produceState(emptyList<String>(), uris) {
        value = withContext(Dispatchers.IO) { uris.map { runCatching { container.transfer.source(it).name }.getOrDefault("plik") } }
    }
    val native = names.any { !it.endsWith(".enex", ignoreCase = true) }
    val enex = names.any { it.endsWith(".enex", ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import notatek") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(names.joinToString("\n"))
                val own = when {
                    !enex -> "Te same notatniki co w pliku"
                    native -> "Notatniki jak w plikach"
                    else -> "Nowy notatnik o nazwie pliku"
                }
                Choice("Dokąd", listOf(ALL to own) + notebooks.filter { it.canEdit }.map { it.notebook.id to it.name }, target) { target = it }
                if (native) {
                    Row(
                        Modifier.fillMaxWidth().toggleable(skipExisting, role = Role.Checkbox) { skipExisting = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(skipExisting, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp, top = 8.dp, bottom = 8.dp))
                        Text("Pomiń notatki, które już tu są")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = names.isNotEmpty(), onClick = {
                container.transfer.import(uris, target.ifEmpty { null }, skipExisting)
                onDismiss()
            }) { Text("Importuj") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/** Postęp i wynik eksportu albo importu — niezależnie od tego, czy ekran był w międzyczasie zamykany. */
@Composable
fun TransferStatusDialog(container: AppContainer) {
    val state by container.transfer.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    when (val s = state) {
        TransferState.Idle -> {}
        is TransferState.Running -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(if (s.importing) "Importuję notatki" else "Eksportuję notatki") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(s.progress?.name ?: "Przygotowuję…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val part = s.progress?.part
                    if (part == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { part }, modifier = Modifier.fillMaxWidth())
                    Hint((s.progress?.let { "Gotowe: ${plural(it.done, "notatka", "notatki", "notatek")}. " } ?: "") + "Nie zamykaj aplikacji.")
                }
            },
            confirmButton = { TextButton(onClick = container.transfer::cancel) { Text("Przerwij") } },
        )
        is TransferState.Exported -> AlertDialog(
            onDismissRequest = container.transfer::dismiss,
            title = { Text("Eksport notatek") },
            text = { Exported(s.result, s.names, s.inDownloads) },
            confirmButton = { TextButton(onClick = container.transfer::dismiss) { Text("Gotowe") } },
            dismissButton = {
                if (s.uris.isNotEmpty()) TextButton(onClick = { context.startActivity(container.transfer.shareIntent(s.uris)) }) { Text("Udostępnij") }
            },
        )
        is TransferState.Imported -> AlertDialog(
            onDismissRequest = container.transfer::dismiss,
            title = { Text("Import notatek") },
            text = { Imported(s.result) },
            confirmButton = { TextButton(onClick = container.transfer::dismiss) { Text("Gotowe") } },
        )
        is TransferState.Failed -> AlertDialog(
            onDismissRequest = container.transfer::dismiss,
            title = { Text(if (s.importing) "Import się nie udał" else "Eksport się nie udał") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = container.transfer::dismiss) { Text("OK") } },
        )
    }
}

@Composable
private fun Exported(result: ExportResult, names: List<String>, inDownloads: Boolean) = ResultColumn {
    if (result.notes == 0) {
        Text("Nie ma czego eksportować — tu nie ma żadnych notatek.")
        return@ResultColumn
    }
    val files = if (result.attachments > 0) " i ${plural(result.attachments, "załącznik", "załączniki", "załączników")}" else ""
    Text("Wyeksportowano ${plural(result.notes, "notatkę", "notatki", "notatek")}$files.")
    if (inDownloads) Text(if (result.files.size == 1) "Plik jest w folderze Pobrane:" else "Pliki są w folderze Pobrane:")
    else Text("Wybierz „Udostępnij”, aby zapisać ${if (result.files.size == 1) "plik" else "pliki"}, np. na Dysku Google:")
    Hint(names.joinToString("\n"))
    if (result.problems.isNotEmpty()) {
        Text("Nie udało się pobrać ${plural(result.problems.size, "pliku", "plików", "plików")} z serwera. Sprawdź połączenie i wyeksportuj jeszcze raz.",
            color = MaterialTheme.colorScheme.error)
        Hint(result.problems.joinToString("\n"))
    }
}

@Composable
private fun Imported(result: ImportResult) = ResultColumn {
    val files = if (result.attachments > 0) " i ${plural(result.attachments, "załącznik", "załączniki", "załączników")}" else ""
    Text("Zaimportowano ${plural(result.notes, "notatkę", "notatki", "notatek")}$files.")
    if (result.skipped > 0) Hint("Pominięto ${plural(result.skipped, "notatkę", "notatki", "notatek")}, bo już tu ${if (result.skipped == 1) "jest" else "są"}.")
    if (result.notes > 0) Hint("Notatki wyślą się na serwer w tle i pojawią na pozostałych urządzeniach.")
    if (result.tables > 0) Hint("Tabele (${result.tables}) zamieniono na wiersze tekstu z komórkami rozdzielonymi „|”.")
    if (result.encrypted > 0) Hint("Zaszyfrowanych fragmentów (${result.encrypted}) nie da się przenieść — zostały oznaczone w notatkach.")
    if (result.problems.isNotEmpty()) Text(result.problems.joinToString("\n"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ResultColumn(content: @Composable () -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun FormatOption(name: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick), verticalAlignment = Alignment.Top) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 12.dp, top = 2.dp))
        Column {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Hint(hint)
        }
    }
}

/** Pole wyboru z listą rozwijaną. */
@Composable
private fun Choice(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Hint(label)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == selected }?.second ?: options.first().second, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        open = false
                        onSelect(id)
                    })
                }
            }
        }
    }
}
