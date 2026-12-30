package app.mindspen.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.api.ApiException
import app.mindspen.android.core.plural
import app.mindspen.android.data.NotebookItem
import app.mindspen.android.data.Role

private fun message(e: Exception): String = when {
    e is ApiException && e.code == "validation_failed" -> "Nieprawidłowe hasło."
    e is ApiException && e.code == "rate_limited" -> "Za dużo prób. Spróbuj ponownie za kilka minut."
    e is ApiException && e.status == 404 -> "Serwer jest w starszej wersji i jeszcze tego nie potrafi. Zaktualizuj go i spróbuj ponownie."
    e is ApiException -> e.message ?: "Błąd serwera"
    else -> "Brak połączenia z serwerem. Spróbuj ponownie."
}

/** Usunięcie na zawsze wszystkich własnych notatek i notatników; potwierdzenie hasłem, bo nie da się tego cofnąć. */
@Composable
fun EraseDialog(container: AppContainer, notebooks: List<NotebookItem>, onExport: () -> Unit, onDone: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    // Stan z chwili otwarcia okna: w trakcie usuwania opis się nie zmienia
    val own = remember { notebooks.filter { it.role == Role.OWNER } }
    val foreign = remember { notebooks.any { it.role != Role.OWNER } }
    var notes by remember { mutableStateOf<Int?>(null) }
    var password by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { notes = container.notes.notebookNoteCounts().let { c -> own.sumOf { c[it.notebook.id] ?: 0 } } }
    val regular = own.count { !it.isInbox }
    val shared = own.filter { it.shared }.joinToString { "„${it.name}”" }

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Usunąć wszystkie notatki i notatniki?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Usuniesz na zawsze " + (notes?.let { plural(it, "notatkę", "notatki", "notatek") } ?: "wszystkie notatki") +
                        (if (regular > 0) " i ${plural(regular, "notatnik", "notatniki", "notatników")}" else "") +
                        ", razem z koszem, zdjęciami i plikami — z serwera i ze wszystkich urządzeń.",
                )
                Text("Tego nie da się cofnąć.", fontWeight = FontWeight.Bold)
                if (shared.isNotEmpty()) Text("Udostępnione notatniki znikną też u innych osób: $shared.")
                Text("Zostanie konto z pustą Skrzynką${if (foreign) " i notatniki, które udostępnili Ci inni" else ""}.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onExport, enabled = !working) { Text("Najpierw zrób kopię (eksport)") }
                OutlinedTextField(
                    password, { password = it }, label = { Text("Hasło do konta") }, singleLine = true, enabled = !working,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !working && password.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = {
                    working = true
                    error = null
                    scope.launch {
                        try {
                            container.eraseEverything(password)
                            onDone()
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = message(e)
                            working = false
                        }
                    }
                },
            ) { Text(if (working) "Usuwam…" else "Usuń na zawsze") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("Anuluj") } },
    )
}
