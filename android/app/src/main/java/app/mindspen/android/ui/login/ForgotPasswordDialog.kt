package app.mindspen.android.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer

/** „Nie pamiętam hasła”: link do nowego hasła na adres konta. Nowe hasło ustawia się w przeglądarce. */
@Composable
internal fun ForgotPasswordDialog(container: AppContainer, server: String, initialEmail: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(initialEmail) }
    /** null — jeszcze nie wiadomo, czy serwer wysyła pocztę. */
    var mail by remember { mutableStateOf<Boolean?>(null) }
    var sentTo by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(work: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                work()
            } catch (e: Exception) {
                error = authMessage(e, server)
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { run { mail = container.api.sendsMail(server) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nowe hasło") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    mail == false -> Text("Ten serwer nie wysyła poczty. Poproś administratora o link do zmiany hasła.")
                    // Serwer nie mówi, czy takie konto jest — my też nie udajemy, że wiemy
                    sentTo != null -> Text("Jeśli jest konto z adresem $sentTo, za chwilę przyjdzie wiadomość z linkiem. " +
                        "Link działa przez godzinę. Nie ma jej? Zajrzyj do spamu.")
                    else -> {
                        Text("Wyślemy Ci mailem link, z którego ustawisz nowe hasło.")
                        OutlinedTextField(email, { email = it }, label = { Text("E-mail") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (mail == false || sentTo != null) {
                TextButton(onClick = onDismiss) { Text("Gotowe") }
            } else {
                TextButton(enabled = !busy && email.isNotBlank(), onClick = {
                    run {
                        container.api.requestPasswordReset(server, email)
                        sentTo = email.trim()
                    }
                }) { Text(if (busy && mail != null) "Wysyłam…" else "Wyślij link") }
            }
        },
        dismissButton = {
            if (mail != false && sentTo == null) TextButton(onClick = onDismiss) { Text("Anuluj") }
        },
    )
}
