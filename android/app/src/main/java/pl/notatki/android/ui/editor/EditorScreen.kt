package pl.notatki.android.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import pl.notatki.android.AppContainer
import pl.notatki.android.data.Mark

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(container: AppContainer, noteId: String, isNew: Boolean, onBack: () -> Unit) {
    val vm: EditorViewModel = viewModel(key = noteId) { EditorViewModel(container.notes, container.scope, noteId, isNew) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Wróć") } },
                actions = {
                    IconButton(onClick = vm::togglePin) {
                        Icon(if (vm.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            if (vm.pinned) "Odepnij" else "Przypnij")
                    }
                    IconButton(onClick = { vm.moveToTrash(); onBack() }) { Icon(Icons.Default.Delete, "Przenieś do kosza") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp)) {
                itemsIndexed(vm.blocks, key = { _, b -> b.id }) { index, block ->
                    BlockRow(vm, block, number = listNumber(vm.blocks, index))
                }
                item {
                    // Dotknięcie pod tekstem = pisz dalej
                    Spacer(
                        Modifier.fillMaxWidth().height(240.dp)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.focusEnd() },
                    )
                }
            }
            Toolbar(vm)
        }
    }
}

/** Numer punktu listy numerowanej (kolejne bloki „numbered” na tym samym wcięciu). */
private fun listNumber(blocks: List<EditorBlock>, index: Int): Int {
    var n = 1
    var i = index - 1
    while (i >= 0 && blocks[i].type == "numbered" && blocks[i].indent == blocks[index].indent) {
        n++
        i--
    }
    return n
}

@Composable
private fun BlockRow(vm: EditorViewModel, block: EditorBlock, number: Int) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(vm.focus) {
        val f = vm.focus
        if (f != null && f.blockId == block.id) {
            requester.requestFocus()
            vm.consumeFocus(f)
        }
    }
    val colors = MaterialTheme.colorScheme
    val muted = block.type == "checkbox" && block.checked
    val style = styleFor(block).copy(
        color = if (muted || block.type == "quote") colors.onSurfaceVariant else colors.onSurface,
        textDecoration = if (muted) TextDecoration.LineThrough else null,
    )
    Column(Modifier.padding(start = (block.indent * 20).dp)) {
        if (block.conflictOf != null) {
            Text("Wersja z innego urządzenia — połącz ręcznie i usuń", style = MaterialTheme.typography.labelSmall,
                color = colors.tertiary, modifier = Modifier.padding(top = 6.dp))
        }
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth()
                .then(if (block.conflictOf != null) Modifier.background(colors.tertiaryContainer.copy(alpha = 0.3f)) else Modifier),
        ) {
            // Zawsze ten sam układ (znacznik + pole), żeby zmiana typu bloku nie tworzyła pola od nowa —
            // inaczej klawiatura gubi znaki wpisane w trakcie zmiany.
            Box {
                when (block.type) {
                    "checkbox" -> Checkbox(checked = block.checked, onCheckedChange = { vm.toggleChecked(block.id) },
                        modifier = Modifier.size(36.dp))
                    "bullet" -> Prefix("•", style)
                    "numbered" -> Prefix("$number.", style)
                    "quote" -> Box(Modifier.padding(top = 6.dp, end = 10.dp).width(3.dp).height(20.dp).background(colors.outline))
                    else -> Unit
                }
            }
            BasicTextField(
                value = block.value,
                onValueChange = { vm.onValueChange(block.id, it) },
                textStyle = style,
                cursorBrush = SolidColor(colors.primary),
                visualTransformation = MarksTransformation(block.marks),
                modifier = Modifier.weight(1f).padding(vertical = if (block.type == "checkbox") 8.dp else 6.dp)
                    .focusRequester(requester)
                    .onFocusChanged { vm.onFocusChanged(block.id, it.isFocused) }
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Backspace && block.value.selection == TextRange(0)) {
                            vm.onBackspaceAtStart(block.id)
                            true
                        } else {
                            false
                        }
                    },
            )
        }
    }
}

@Composable
private fun Prefix(text: String, style: TextStyle) {
    Text(text, style = style, modifier = Modifier.padding(top = 6.dp, end = 8.dp).width(20.dp))
}

@Composable
private fun styleFor(b: EditorBlock): TextStyle {
    val t = MaterialTheme.typography
    return when (b.type) {
        "heading" -> when (b.level) {
            1 -> t.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
            2 -> t.titleLarge.copy(fontWeight = FontWeight.SemiBold)
            else -> t.titleMedium.copy(fontWeight = FontWeight.SemiBold)
        }
        "quote" -> t.bodyLarge.copy(fontStyle = FontStyle.Italic)
        "code" -> t.bodyMedium.copy(fontFamily = FontFamily.Monospace)
        else -> t.bodyLarge
    }
}

/** Trzy przyciski nad klawiaturą — tylko to, czego używa się najczęściej. */
@Composable
private fun Toolbar(vm: EditorViewModel) {
    Surface(tonalElevation = 2.dp) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp)) {
                IconButton(onClick = { vm.toggleType("checkbox") }) { Icon(Icons.Default.CheckBox, "Lista zadań") }
                IconButton(onClick = { vm.toggleType("bullet") }) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Lista") }
                IconButton(onClick = { vm.toggleType("heading") }) { Icon(Icons.Default.Title, "Nagłówek") }
            }
        }
    }
}

/** Wyświetla formatowanie (marks) bez zmiany tekstu — indeksy znaków się nie przesuwają. */
private data class MarksTransformation(val marks: List<Mark>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val len = text.length
        val spans = marks.mapNotNull { m ->
            val start = m.start.coerceIn(0, len)
            val end = m.end.coerceIn(0, len)
            if (end <= start) return@mapNotNull null
            val style = when (m.type) {
                "bold" -> SpanStyle(fontWeight = FontWeight.Bold)
                "italic" -> SpanStyle(fontStyle = FontStyle.Italic)
                "underline", "link" -> SpanStyle(textDecoration = TextDecoration.Underline)
                "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
                "highlight" -> SpanStyle(background = androidx.compose.ui.graphics.Color(0x55FFE082))
                else -> return@mapNotNull null
            }
            AnnotatedString.Range(style, start, end)
        }
        return TransformedText(AnnotatedString(text.text, spanStyles = spans), OffsetMapping.Identity)
    }
}
