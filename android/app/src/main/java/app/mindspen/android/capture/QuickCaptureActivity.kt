package app.mindspen.android.capture

import android.content.Intent
import android.os.Bundle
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
import app.mindspen.android.ui.MindsPenTheme

/**
 * Szybki zapis: jedno pole tekstowe z klawiaturą od razu. Uruchamiany ze skrótu ikony, kafelka
 * w szybkich ustawieniach i z „Udostępnij”. Zapis trafia do Skrzynki; wyjście (wstecz, dotknięcie obok)
 * też zapisuje — myśl nigdy nie ginie. Pusty tekst niczego nie tworzy.
 */
class QuickCaptureActivity : ComponentActivity() {

    private var saved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as MindsPenApp).container
        if (container.session.current() == null) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge()
        val shared = sharedText(intent)
        setContent {
            MindsPenTheme {
                QuickCapture(initial = shared, onDone = ::save, onOpenApp = {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
        }
    }

    private fun sharedText(intent: Intent?): String {
        if (intent?.action != Intent.ACTION_SEND) return ""
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        return listOf(subject, text).filter { it.isNotEmpty() }.distinct().joinToString("\n")
    }

    private fun save(text: String) {
        if (saved) return
        saved = true
        val container = (application as MindsPenApp).container
        if (text.isBlank()) {
            finish()
            return
        }
        lifecycleScope.launch {
            container.notes.quickCapture(text)
            container.scheduler.syncNow()
            Toast.makeText(this@QuickCaptureActivity, "Zapisano w Skrzynce", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}

@Composable
private fun QuickCapture(initial: String, onDone: (String) -> Unit, onOpenApp: () -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { onDone(value.text) }

    Box(
        Modifier.fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDone(value.text) }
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
                    onValueChange = { value = it },
                    placeholder = { Text("Co masz na myśli?") },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).focusRequester(focus),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onOpenApp) { Text("Otwórz Mind's Pen") }
                    Button(onClick = { onDone(value.text) }, enabled = value.text.isNotBlank()) { Text("Zapisz") }
                }
            }
        }
    }
}
