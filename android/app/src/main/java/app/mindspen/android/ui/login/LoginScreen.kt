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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.mindspen.android.ui.NewPasswordFields
import app.mindspen.android.ui.usableNewPassword
import java.io.IOException

/** Komunikat dla ekranów sprzed zalogowania. */
internal fun authMessage(e: Exception, server: String): String = when (e) {
    is ApiException -> when (e.code) {
        "invalid_credentials" -> "Nieprawidłowy e-mail lub hasło"
        "invite_invalid" -> "Zaproszenie jest nieważne, zostało już użyte albo jest na inny adres"
        "email_taken" -> "Konto z tym adresem już istnieje — zaloguj się"
        "email_code_invalid" -> "Kod jest nieprawidłowy albo wygasł. Sprawdź najnowszą wiadomość albo wyślij kod ponownie"
        "mail_failed" -> "Nie udało się wysłać wiadomości na ten adres. Sprawdź go i spróbuj ponownie"
        "rate_limited" -> "Za dużo prób. Spróbuj za kilka minut"
        "validation_failed" -> "Sprawdź dane (hasło: co najmniej 10 znaków)"
        else -> e.message ?: "Błąd serwera"
    }
    is IllegalArgumentException -> "Nieprawidłowy adres serwera"
    is IOException -> "Brak połączenia z serwerem ($server)"
    else -> throw e
}

/**
 * Logowanie albo rejestracja z linkiem zaproszenia. Jeśli link nie przyszedł mailem, adres trzeba potwierdzić kodem
 * z wiadomości — konto powstaje dopiero wtedy.
 */
@Composable
fun LoginScreen(container: AppContainer) {
    var server by remember { mutableStateOf(BuildConfig.DEFAULT_SERVER_URL) }
    // Zapamiętane także, gdy system zamknie aplikację w czasie szukania kodu w poczcie; hasło celowo nie
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    var invite by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    /** Drugi krok zakładania konta: adres, na który poszedł kod. */
    var codeSentTo by rememberSaveable { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<String?>(null) }
    var forgot by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // Zostają tylko po wygaśnięciu sesji (UserData)
    val unsent by remember { container.db.outbox().observeCount() }.collectAsStateWithLifecycle(0)

    LaunchedEffect(Unit) { container.session.lastServerUrl()?.let { server = it } }

    fun run(work: suspend () -> Unit) {
        busy = true
        error = null
        info = null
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

    suspend fun sendCode() {
        container.api.sendEmailCode(server, inviteToken(invite), email)
        codeSentTo = email.trim()
        code = ""
    }

    fun submit() = run {
        val device = Build.MODEL ?: "Android"
        when {
            !register -> container.login(server, email, password, device)
            codeSentTo != null -> container.register(server, inviteToken(invite), email, password, name, device, code)
            else -> {
                val check = container.api.checkInvite(server, inviteToken(invite))
                if (check.valid && check.confirmEmail) sendCode()
                else container.register(server, inviteToken(invite), email, password, name, device, emailCode = null)
            }
        }
    }

    if (forgot) ForgotPasswordDialog(container, server, email) { forgot = false }

    // Tło z motywu aplikacji: bez niego zostaje tło okna, a to zależy od motywu telefonu (jasny tekst na białym)
    Surface(Modifier.fillMaxSize()) { Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Mind's Pen", style = MaterialTheme.typography.displaySmall)
        Text(
            if (codeSentTo != null) "Potwierdź adres e-mail" else if (register) "Załóż konto z zaproszenia" else "Zaloguj się",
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
        codeSentTo?.let { address ->
            CodeStep(address, code, onCode = { code = it }, password = password, onPassword = { password = it }, repeat = repeat, onRepeat = { repeat = it }, busy = busy, error = error, info = info,
                onSubmit = ::submit, onResend = { run { sendCode(); info = "Wysłaliśmy nowy kod. Poprzedni już nie działa." } },
                onBack = { codeSentTo = null; error = null })
            return@Column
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
        if (register) {
            NewPasswordFields(password, repeat, { password = it }, { repeat = it }, first = true)
        } else {
            OutlinedTextField(password, { password = it }, label = { Text("Hasło") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = ::submit, enabled = !busy && email.isNotBlank() && password.isNotBlank() && (!register || (invite.isNotBlank() && name.isNotBlank() && usableNewPassword(password, repeat))),
            modifier = Modifier.fillMaxWidth()) {
            if (busy) CircularProgressIndicator(strokeWidth = 2.dp) else Text(if (register) "Załóż konto" else "Zaloguj")
        }
        TextButton(onClick = { register = !register; error = null }, modifier = Modifier.fillMaxWidth()) {
            Text(if (register) "Mam już konto" else "Mam zaproszenie")
        }
        if (!register) {
            TextButton(onClick = { forgot = true }, modifier = Modifier.fillMaxWidth()) { Text("Nie pamiętam hasła") }
        }
        Text("Wersja ${app.mindspen.android.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    } }
}

@Composable
private fun CodeStep(
    address: String, code: String, onCode: (String) -> Unit, password: String, onPassword: (String) -> Unit, repeat: String, onRepeat: (String) -> Unit,
    busy: Boolean, error: String?, info: String?, onSubmit: () -> Unit, onResend: () -> Unit, onBack: () -> Unit,
) {
    // System zamknął aplikację, gdy była w tle: hasła nie zapisujemy, więc trzeba wpisać je drugi raz
    val askPassword = remember { password.isEmpty() }
    Text("Wysłaliśmy kod na adres $address. Wpisz go, żeby założyć konto. Nie ma wiadomości? Zajrzyj do spamu.")
    OutlinedTextField(code, { v -> onCode(v.filter(Char::isDigit).take(6)) }, label = { Text("Kod z wiadomości (6 cyfr)") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
    if (askPassword) NewPasswordFields(password, repeat, onPassword, onRepeat, first = true)
    info?.let { Text(it) }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(onClick = onSubmit, enabled = !busy && code.length == 6 && usableNewPassword(password, repeat), modifier = Modifier.fillMaxWidth()) {
        if (busy) CircularProgressIndicator(strokeWidth = 2.dp) else Text("Załóż konto")
    }
    TextButton(onClick = onResend, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Wyślij kod ponownie") }
    TextButton(onClick = onBack, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Zmień dane") }
}

/** Akceptuje cały link z zaproszenia albo sam kod. */
internal fun inviteToken(input: String): String =
    Regex("[?&]invite=([^&\\s]+)").find(input)?.groupValues?.get(1) ?: input.trim()
