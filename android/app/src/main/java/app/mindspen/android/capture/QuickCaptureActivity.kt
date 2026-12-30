package app.mindspen.android.capture

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.mindspen.android.MainActivity
import app.mindspen.android.MindsPenApp
import app.mindspen.android.ui.MindsPenScreen

/**
 * Szybki zapis: jedno pole tekstowe z klawiaturą od razu. Uruchamiany ze skrótu ikony, kafelka
 * w szybkich ustawieniach i z „Udostępnij”. Zapis trafia do Skrzynki; każde wyjście (wstecz, dotknięcie obok,
 * ekran główny, przejście do innej aplikacji) też zapisuje — myśl nigdy nie ginie. Pusty tekst niczego nie tworzy.
 */
class QuickCaptureActivity : ComponentActivity() {

    private var saved = false
    /** Pisany tekst — tutaj, a nie w interfejsie, żeby był dostępny przy wyjściu z ekranu. */
    private var value by mutableStateOf(TextFieldValue())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as MindsPenApp).container
        if (container.session.current() == null) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge()
        // Po obrocie ekranu albo gdy system zamknął aplikację przy wygaszonym ekranie — to, co już było wpisane
        val text = savedInstanceState?.getString(TEXT) ?: sharedText(intent)
        value = TextFieldValue(text, TextRange(savedInstanceState?.getInt(CURSOR) ?: text.length))
        streams = sharedStreams(intent)
        setContent {
            MindsPenScreen(container.theme) {
                QuickCapture(value, { value = it }, attachments = streams.size, onDone = ::save, onOpenApp = {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(TEXT, value.text)
        outState.putInt(CURSOR, value.selection.end)
    }

    /**
     * Wyjście bez „Zapisz” (ekran główny, inna aplikacja): do tego okna nie da się wrócić z listy ostatnich, więc
     * zapisujemy i zamykamy. Po samym wygaszeniu ekranu okno czeka dalej, z tekstem zachowanym przez system.
     */
    override fun onStop() {
        super.onStop()
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        if (screenOn && !isFinishing && !isChangingConfigurations) save()
    }

    /** Udostępnione zdjęcia/pliki (Udostępnij → Szybka notatka). */
    private var streams: List<Uri> = emptyList()

    private fun sharedStreams(intent: Intent?): List<Uri> = when (intent?.action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

    private fun sharedText(intent: Intent?): String {
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) return ""
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        return listOf(subject, text).filter { it.isNotEmpty() }.distinct().joinToString("\n")
    }

    private fun save() {
        if (saved) return
        saved = true
        val text = value.text
        val container = (application as MindsPenApp).container
        if (text.isBlank() && streams.isEmpty()) {
            finish()
            return
        }
        lifecycleScope.launch {
            // Pliki odczytujemy, póki ekran jest otwarty — uprawnienie do udostępnionego pliku kończy się razem z nim
            var failed = 0
            val files = streams.mapNotNull { uri ->
                runCatching { container.importer.import(uri) }.getOrElse { failed++; null }
            }
            container.notes.quickCapture(text, files)
            container.scheduler.syncNow()
            val info = if (failed > 0) "Zapisano w Skrzynce (nie udało się dodać plików: $failed)" else "Zapisano w Skrzynce"
            Toast.makeText(this@QuickCaptureActivity, info, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private companion object {
        const val TEXT = "text"
        const val CURSOR = "cursor"
    }
}

@Composable
private fun QuickCapture(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, attachments: Int, onDone: () -> Unit, onOpenApp: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { onDone() }

    Box(
        Modifier.fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDone() }
            .statusBarsPadding().imePadding().padding(12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Card(
            shape = MaterialTheme.shapes.extraLarge,
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
            modifier = Modifier.fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Column(Modifier.padding(8.dp)) {
                TextField(
                    value = value,
                    onValueChange = onChange,
                    placeholder = { Text("Co masz na myśli?") },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).focusRequester(focus),
                )
                if (attachments > 0) {
                    Text(
                        if (attachments == 1) "Dołączony 1 plik" else "Dołączone pliki: $attachments",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onOpenApp) { Text("Otwórz Mind's Pen") }
                    Button(onClick = onDone, enabled = value.text.isNotBlank() || attachments > 0) { Text("Zapisz") }
                }
            }
        }
    }
}
