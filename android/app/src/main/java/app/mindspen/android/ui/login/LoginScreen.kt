package app.mindspen.android.ui.login

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.BuildConfig
import app.mindspen.android.api.ApiException
import java.io.IOException

/** Logowanie albo rejestracja z linkiem zaproszenia. */
@Composable
fun LoginScreen(container: AppContainer) {
    var server by remember { mutableStateOf(BuildConfig.DEFAULT_SERVER_URL) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var register by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // Zostają tylko po wygaśnięciu sesji (UserData)
    val unsent by remember { container.db.outbox().observeCount() }.collectAsStateWithLifecycle(0)

    LaunchedEffect(Unit) { container.session.lastServerUrl()?.let { server = it } }

    fun submit() {
        busy = true
        error = null
        scope.launch {
            try {
                val device = Build.MODEL ?: "Android"
                if (register) {
                    container.register(server, inviteToken(invite), email, password, name, device)
                } else {
                    container.login(server, email, password, device)
                }
            } catch (e: ApiException) {
                error = when (e.code) {
                    "invalid_credentials" -> "Nieprawidłowy e-mail lub hasło"
                    "invite_invalid" -> "Zaproszenie jest nieważne lub zostało już użyte"
                    "email_taken" -> "Konto z tym adresem już istnieje — zaloguj się"
                    "rate_limited" -> "Za dużo prób. Spróbuj za kilka minut"
                    "validation_failed" -> "Sprawdź dane (hasło: co najmniej 10 znaków)"
                    else -> e.message
                }
            } catch (e: IOException) {
                error = "Brak połączenia z serwerem ($server)"
            } catch (e: IllegalArgumentException) {
                error = "Nieprawidłowy adres serwera"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Mind's Pen", style = MaterialTheme.typography.displaySmall)
        Text(
            if (register) "Załóż konto z zaproszenia" else "Zaloguj się",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (unsent > 0) {
            Text(
                "W telefonie czekają zmiany, których nie udało się wysłać ($unsent). Wyślą się po zalogowaniu na to samo " +
                    "konto; jeśli zaloguje się ktoś inny, zostaną usunięte.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        OutlinedTextField(server, { server = it }, label = { Text("Adres serwera") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        if (register) {
            OutlinedTextField(invite, { invite = it }, label = { Text("Link lub kod zaproszenia") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(name, { name = it }, label = { Text("Imię") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(email, { email = it }, label = { Text("E-mail") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Hasło") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = ::submit, enabled = !busy && email.isNotBlank() && password.isNotBlank(),
            modifier = Modifier.fillMaxWidth()) {
            if (busy) CircularProgressIndicator(strokeWidth = 2.dp) else Text(if (register) "Załóż konto" else "Zaloguj")
        }
        TextButton(onClick = { register = !register; error = null }, modifier = Modifier.fillMaxWidth()) {
            Text(if (register) "Mam już konto" else "Mam zaproszenie")
        }
        if (!register) {
            Text("Nie pamiętasz hasła? Poproś administratora o link do jego zmiany.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Text("Wersja ${app.mindspen.android.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Akceptuje cały link z zaproszenia albo sam kod. */
internal fun inviteToken(input: String): String =
    Regex("[?&]invite=([^&\\s]+)").find(input)?.groupValues?.get(1) ?: input.trim()
