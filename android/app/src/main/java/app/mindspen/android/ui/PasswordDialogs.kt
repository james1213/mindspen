package app.mindspen.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.api.ApiException
import app.mindspen.android.api.PasswordResetLink
import app.mindspen.android.api.UserDto
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Wymóg serwera (api/openapi.yaml, Password). */
private const val MIN_PASSWORD = 10

private fun message(e: Exception): String = when {
    e is ApiException && e.status == 403 -> "Nie masz do tego uprawnień."
    e is ApiException && e.status == 404 -> "Serwer jest w starszej wersji i jeszcze tego nie potrafi. Zaktualizuj go i spróbuj ponownie."
    e is ApiException -> e.message ?: "Błąd serwera"
    else -> "Brak połączenia z serwerem. Spróbuj ponownie."
}

@Composable
private fun PasswordField(value: String, label: String, enabled: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
    value, { onChange(it.take(200)) }, label = { Text(label) }, singleLine = true, enabled = enabled,
    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    modifier = Modifier.fillMaxWidth(),
)

/** Zmiana własnego hasła. */
@Composable
fun ChangePasswordDialog(container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    if (done) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Hasło zmienione") },
            text = { Text("W tym telefonie nic się nie zmienia. Na pozostałych urządzeniach trzeba będzie zalogować się nowym hasłem.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } },
        )
        return
    }
    val problem = when {
        next.isNotEmpty() && next.length < MIN_PASSWORD -> "Hasło jest za krótkie — potrzeba co najmniej $MIN_PASSWORD znaków."
        repeat.isNotEmpty() && repeat != next -> "Hasła się różnią."
        else -> null
    }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Zmień hasło") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PasswordField(current, "Obecne hasło", !working) { current = it }
                PasswordField(next, "Nowe hasło (min. $MIN_PASSWORD znaków)", !working) { next = it }
                PasswordField(repeat, "Powtórz nowe hasło", !working) { repeat = it }
                Text(problem ?: "Pozostałe urządzenia zostaną wylogowane.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !working && current.isNotEmpty() && next.length >= MIN_PASSWORD && next == repeat, onClick = {
                working = true
                error = null
                scope.launch {
                    try {
                        container.api.changePassword(current, next)
                        done = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = if (e is ApiException && e.code == "validation_failed") "Obecne hasło jest nieprawidłowe." else message(e)
                    } finally {
                        working = false
                    }
                }
            }) { Text(if (working) "Zmieniam…" else "Zmień hasło") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("Anuluj") } },
    )
}

/** Konta (administrator): link do ustawienia nowego hasła dla osoby, która zapomniała starego. */
@Composable
fun UsersDialog(container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var users by remember { mutableStateOf<List<UserDto>?>(null) }
    var link by remember { mutableStateOf<Pair<String, PasswordResetLink>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun attempt(action: suspend () -> Unit) {
        error = null
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = message(e)
        }
    }
    LaunchedEffect(Unit) { attempt { users = container.api.users() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Użytkownicy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gdy ktoś zapomni hasła, utwórz dla niego link. Ustawi z niego nowe hasło bez podawania starego. " +
                    "Wysyłaj go tylko tej osobie: kto ma link, ten przejmie konto.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (users == null && error == null) Text("Wczytuję…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(users.orEmpty(), key = { it.id }) { u ->
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Text(u.displayName, style = MaterialTheme.typography.bodyLarge)
                            Text(u.email + if (u.role == "admin") " · administrator" else "", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val mine = link?.takeIf { it.first == u.id }?.second
                            if (mine != null) {
                                Text(mine.url, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                                Text("Działa raz, do ${time(mine.expiresAt)}. Wcześniejszy link przestał działać. Po ustawieniu hasła " +
                                    "wszystkie urządzenia tej osoby zostaną wylogowane.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = {
                                        shareText(context, "Ustaw nowe hasło do Mind's Pen: ${mine.url}", "Wyślij link")
                                    }) { Text("Wyślij…") }
                                    TextButton(onClick = { copyText(context, mine.url) }) { Text("Kopiuj") }
                                }
                            } else {
                                TextButton(onClick = {
                                    scope.launch { attempt { link = u.id to container.api.createPasswordReset(u.id) } }
                                }) { Text("Link do zmiany hasła") }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } },
    )
}

private fun time(iso: String): String = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("pl-PL"))
    .withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
