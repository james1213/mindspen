package app.mindspen.android.ui.editor

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material3.AssistChip
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.mindspen.android.ui.MoveNoteDialog
import app.mindspen.android.ui.notebookIcon
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.StrikethroughS
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import app.mindspen.android.core.MarkOps
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.em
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
import androidx.compose.foundation.text.input.OutputTransformation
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mindspen.android.AppContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(container: AppContainer, noteId: String, isNew: Boolean, onBack: () -> Unit) {
    val vm: EditorViewModel = viewModel(key = noteId) {
        EditorViewModel(container.notes, container.scope, noteId, isNew, container.importer::import)
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val note by remember(noteId) { container.db.notes().observe(noteId) }.collectAsStateWithLifecycle(initialValue = null)
    val notebooks by remember { container.notes.observeNotebooks() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val notebook = notebooks.firstOrNull { it.notebook.id == note?.notebookId }
    val trashed = note?.trashedAt != null
    var moving by remember { mutableStateOf(false) }
    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    // Notatnik notatki — dotknięcie przenosi do innego
                    notebook?.let { nb ->
                        AssistChip(
                            onClick = { moving = true },
                            enabled = !vm.readOnly,
                            label = { Text(nb.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(notebookIcon(nb), null, Modifier.size(18.dp)) },
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Wróć") } },
                actions = {
                    if (!vm.readOnly) {
                        IconButton(onClick = vm::togglePin) {
                            Icon(if (vm.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                if (vm.pinned) "Odepnij" else "Przypnij")
                        }
                        IconButton(onClick = { vm.moveToTrash(); onBack() }) { Icon(Icons.Default.Delete, "Przenieś do kosza") }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (trashed) {
                Banner(if (notebook?.canEdit == true) "Notatka jest w koszu — usunie się na zawsze po 30 dniach." else "Notatka jest w koszu.") {
                    if (notebook?.canEdit == true) {
                        TextButton(onClick = { scope.launch { container.notes.restoreFromTrash(noteId) } }) { Text("Przywróć") }
                        TextButton(onClick = {
                            scope.launch {
                                container.notes.deleteForever(noteId)
                                onBack()
                            }
                        }) { Text("Usuń na zawsze", color = MaterialTheme.colorScheme.error) }
                    }
                }
            } else if (vm.readOnly && vm.loaded && notebook != null) {
                Banner("Tylko do odczytu — możesz czytać notatki z notatnika „${notebook.name}”, ale nie zmieniać.") {}
            }
            val listState = rememberLazyListState()
            // Przeciąganie bloków za uchwyt: lista przestawia się od razu, zapis po puszczeniu
            val reorder = rememberReorderableLazyListState(listState) { from, to ->
                val fromId = from.key as? String
                val toId = to.key as? String
                if (fromId != null && toId != null && vm.blocks.any { it.id == toId }) vm.dragMove(fromId, toId)
            }
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 4.dp, end = 20.dp)) {
                item(key = "title") { Box(Modifier.padding(start = 20.dp)) { TitleField(vm) } }
                itemsIndexed(vm.blocks, key = { _, b -> b.id }) { index, block ->
                    ReorderableItem(reorder, key = block.id) { dragging ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.then(if (dragging) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier),
                        ) {
                            if (vm.readOnly) {
                                Spacer(Modifier.width(20.dp))
                            } else {
                                Icon(
                                    Icons.Default.DragIndicator, "Przeciągnij, aby przenieść",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                    modifier = Modifier.padding(top = 8.dp).size(20.dp).draggableHandle(
                                        onDragStarted = { vm.beginDrag() },
                                        onDragStopped = { vm.endDrag(block.id) },
                                    ),
                                )
                            }
                            Box(Modifier.weight(1f)) {
                                if (block.type == "image" || block.type == "file") {
                                    AttachmentBlockView(container, vm, block, readOnly = vm.readOnly)
                                } else {
                                    BlockRow(vm, block, number = listNumber(vm.blocks, index))
                                }
                            }
                        }
                    }
                }
                item {
                    // Dotknięcie pod tekstem = pisz dalej
                    Spacer(
                        Modifier.fillMaxWidth().height(240.dp)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { vm.focusEnd() },
                    )
                }
            }
            if (!vm.readOnly) Toolbar(vm)
        }
    }
    if (moving) {
        MoveNoteDialog(notebooks, note?.notebookId, onMove = { id -> scope.launch { container.notes.moveNote(noteId, id) } },
            onDismiss = { moving = false })
    }
}

/** Tytuł notatki; pusty = pierwsza linijka (szara podpowiedź). Enter przechodzi do treści. */
@Composable
private fun TitleField(vm: EditorViewModel) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.onSurface)
    BasicTextField(
        state = vm.titleState,
        readOnly = vm.readOnly,
        textStyle = style,
        cursorBrush = SolidColor(colors.primary),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        onKeyboardAction = { vm.focusStart() },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)
            .semantics { contentDescription = "Tytuł notatki" }
            .onFocusChanged {
                vm.titleFocused = it.isFocused
                if (!it.isFocused) vm.saveTitle()
            },
        decorator = { inner ->
            Box {
                if (vm.titleState.text.isEmpty()) {
                    Text(vm.autoTitle.ifEmpty { "Tytuł" }, style = style.copy(color = colors.onSurfaceVariant.copy(alpha = 0.55f)),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        },
    )
}

/** Pasek informacji nad notatką (kosz, tylko do odczytu) z opcjonalnymi przyciskami. */
@Composable
private fun Banner(text: String, actions: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row { actions() }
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
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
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
                    "checkbox" -> Checkbox(checked = block.checked, onCheckedChange = { vm.toggleChecked(block) },
                        enabled = !vm.readOnly, modifier = Modifier.size(36.dp))
                    "bullet" -> Prefix("•", style)
                    "numbered" -> Prefix("$number.", style)
                    "quote" -> Box(Modifier.padding(top = 6.dp, end = 10.dp).width(3.dp).height(20.dp).background(colors.outline))
                    else -> Unit
                }
            }
            BasicTextField(
                state = block.state,
                readOnly = vm.readOnly,
                inputTransformation = vm.inputTransformation(block),
                outputTransformation = remember(block, dark) { marksOutput(block, dark) },
                textStyle = style,
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.weight(1f).padding(vertical = if (block.type == "checkbox") 8.dp else 6.dp)
                    .focusRequester(requester)
                    .onFocusChanged { vm.onFocusChanged(block, it.isFocused) }
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Backspace && block.state.selection == TextRange(0)) {
                            vm.onBackspaceAtStart(block)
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

/** Przyciski nad klawiaturą — tylko to, czego używa się najczęściej: listy, nagłówek i dodanie zdjęcia/pliku. */
@Composable
private fun Toolbar(vm: EditorViewModel) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf<LinkEdit?>(null) }
    link?.let { l ->
        LinkDialog(l.href, onDismiss = { link = null }, onSave = { href -> vm.setLink(l.block, l.start, l.end, href) })
    }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        cameraUri?.let { if (ok) vm.addAttachments(listOf(it)) }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { vm.addAttachments(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addAttachments(it) }
    Surface(tonalElevation = 2.dp) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            val focused = vm.focusedBlock()
            val selection = focused?.state?.selection
            if (focused != null && selection != null && !selection.collapsed) {
                FormatRow(vm, focused, selection.min, selection.max) { link = it }
                return@Column
            }
            Row(Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                IconButton(onClick = { vm.undo() }, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Cofnij") }
                IconButton(onClick = { vm.redo() }, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Ponów") }
                IconButton(onClick = { vm.toggleType("checkbox") }) { Icon(Icons.Default.CheckBox, "Lista zadań") }
                IconButton(onClick = { vm.toggleType("bullet") }) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Lista") }
                IconButton(onClick = { vm.toggleType("heading") }) { Icon(Icons.Default.Title, "Nagłówek") }
                if (focused != null && focused.type in setOf("bullet", "numbered", "checkbox")) {
                    IconButton(onClick = { vm.setIndent(focused, focused.indent - 1) }, enabled = focused.indent > 0) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Zmniejsz wcięcie")
                    }
                    IconButton(onClick = { vm.setIndent(focused, focused.indent + 1) }, enabled = focused.indent < 6) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Zwiększ wcięcie")
                    }
                }
                // Kursor w linku: edycja, otwarcie, usunięcie
                val linkHere = focused?.let { vm.linkAt(it) }
                if (focused != null && linkHere != null) {
                    IconButton(onClick = { link = LinkEdit(focused, linkHere.start, linkHere.end, linkHere.href.orEmpty()) }) {
                        Icon(Icons.Default.Link, "Link", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.AttachFile, "Dodaj zdjęcie lub plik") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Zrób zdjęcie") },
                            leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                            onClick = {
                                menu = false
                                val uri = newCameraUri(context)
                                cameraUri = uri
                                camera.launch(uri)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Z galerii") },
                            leadingIcon = { Icon(Icons.Default.Image, null) },
                            onClick = {
                                menu = false
                                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Plik") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                            onClick = {
                                menu = false
                                files.launch(arrayOf("*/*"))
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Plik na zdjęcie z aparatu (katalog tymczasowy aplikacji, udostępniony aparatowi przez FileProvider). */
private fun newCameraUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
    return FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "IMG_$stamp.jpg"))
}

/** Wyświetla formatowanie (marks) bez zmiany tekstu — indeksy znaków się nie przesuwają. */
private fun marksOutput(block: EditorBlock, dark: Boolean) = OutputTransformation {
    val len = length
    for (m in block.marks) {
        val start = m.start.coerceIn(0, len)
        val end = m.end.coerceIn(0, len)
        if (end <= start) continue
        val style = when (m.type) {
            "bold" -> SpanStyle(fontWeight = FontWeight.Bold)
            "italic" -> SpanStyle(fontStyle = FontStyle.Italic)
            "underline", "link" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
            "highlight" -> SpanStyle(background = androidx.compose.ui.graphics.Color(0x55FFE082))
            "color" -> SpanStyle(color = textColor(m.value, dark) ?: continue)
            "font" -> SpanStyle(fontFamily = when (m.value) {
                "serif" -> FontFamily.Serif
                "mono" -> FontFamily.Monospace
                "hand" -> FontFamily.Cursive
                else -> continue
            })
            "size" -> SpanStyle(fontSize = when (m.value) {
                "small" -> 0.85.em
                "large" -> 1.3.em
                "huge" -> 1.7.em
                else -> continue
            })
            else -> continue
        }
        addStyle(style, start, end)
    }
}

/** Kolor tekstu z nazwy (kontrakt zapisuje nazwy, nie kody) — odcień zależny od jasnego/ciemnego motywu. */
fun textColor(name: String?, dark: Boolean): androidx.compose.ui.graphics.Color? {
    val (light, darkTone) = when (name) {
        "red" -> 0xFFC62828 to 0xFFEF9A9A
        "orange" -> 0xFFD35400 to 0xFFFFB74D
        "yellow" -> 0xFFA87B00 to 0xFFFFF176
        "green" -> 0xFF2E7D32 to 0xFFA5D6A7
        "blue" -> 0xFF1565C0 to 0xFF90CAF9
        "purple" -> 0xFF7B1FA2 to 0xFFCE93D8
        "gray" -> 0xFF757575 to 0xFF9E9E9E
        else -> return null
    }
    return androidx.compose.ui.graphics.Color(if (dark) darkTone else light)
}

private val STYLE_OPTIONS = mapOf(
    "color" to listOf(null to "Domyślny", "red" to "Czerwony", "orange" to "Pomarańczowy", "yellow" to "Żółty",
        "green" to "Zielony", "blue" to "Niebieski", "purple" to "Fioletowy", "gray" to "Szary"),
    "font" to listOf(null to "Domyślna", "serif" to "Szeryfowa", "mono" to "Stała szerokość", "hand" to "Odręczna"),
    "size" to listOf("small" to "Mały", null to "Normalny", "large" to "Duży", "huge" to "Bardzo duży"),
)

/** Przycisk z menu koloru / czcionki / rozmiaru dla zaznaczenia. */
@Composable
private fun StyleButton(vm: EditorViewModel, type: String, icon: ImageVector, label: String, current: String?) {
    var open by remember { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Box {
        IconButton(onClick = { open = true }) {
            Icon(icon, label, tint = if (current != null) MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            STYLE_OPTIONS.getValue(type).forEach { (value, name) ->
                DropdownMenuItem(
                    text = {
                        Text(name, style = when (type) {
                            "color" -> TextStyle(color = textColor(value, dark) ?: MaterialTheme.colorScheme.onSurface)
                            "font" -> TextStyle(fontFamily = when (value) {
                                "serif" -> FontFamily.Serif; "mono" -> FontFamily.Monospace; "hand" -> FontFamily.Cursive
                                else -> FontFamily.Default
                            })
                            else -> TextStyle()
                        }, fontWeight = if (value == current) FontWeight.Bold else null)
                    },
                    onClick = {
                        open = false
                        vm.setStyle(type, value)
                    },
                )
            }
        }
    }
}

/** Link do ustawienia albo edycji: blok i zakres tekstu. */
private class LinkEdit(val block: EditorBlock, val start: Int, val end: Int, val href: String)

/** Pasek po zaznaczeniu tekstu: pogrubienie, kursywa, podkreślenie, przekreślenie, zakreślenie, link. */
@Composable
private fun FormatRow(vm: EditorViewModel, block: EditorBlock, start: Int, end: Int, onLink: (LinkEdit) -> Unit) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        @Composable
        fun Mark(type: String, icon: ImageVector, label: String) {
            val on = MarkOps.has(block.marks, type, start, end)
            IconToggleButton(checked = on, onCheckedChange = { vm.toggleMark(type) }) {
                Icon(icon, label, tint = if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
        }
        Mark("bold", Icons.Default.FormatBold, "Pogrubienie")
        Mark("italic", Icons.Default.FormatItalic, "Kursywa")
        Mark("underline", Icons.Default.FormatUnderlined, "Podkreślenie")
        Mark("strike", Icons.Default.StrikethroughS, "Przekreślenie")
        Mark("highlight", Icons.Default.BorderColor, "Zakreślenie")
        StyleButton(vm, "color", Icons.Default.FormatColorText, "Kolor tekstu", MarkOps.valueOn(block.marks, "color", start, end))
        StyleButton(vm, "font", Icons.Default.FontDownload, "Czcionka", MarkOps.valueOn(block.marks, "font", start, end))
        StyleButton(vm, "size", Icons.Default.FormatSize, "Rozmiar tekstu", MarkOps.valueOn(block.marks, "size", start, end))
        IconButton(onClick = { onLink(LinkEdit(block, start, end, MarkOps.linkAt(block.marks, start)?.href.orEmpty())) }) {
            Icon(Icons.Default.Link, "Link")
        }
    }
}

/** Adres linku: bez schematu dopisujemy https://; „Usuń link” zdejmuje go z tekstu. */
@Composable
private fun LinkDialog(initial: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    val context = LocalContext.current
    var href by remember { mutableStateOf(initial) }
    fun normalized(v: String): String? {
        val t = v.trim()
        if (t.isEmpty()) return null
        return if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(t)) t else "https://$t"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.isEmpty()) "Wstaw link" else "Link") },
        text = {
            OutlinedTextField(href, { href = it }, singleLine = true, placeholder = { Text("np. mindspen.com") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(enabled = href.isNotBlank(), onClick = { onSave(normalized(href)); onDismiss() }) { Text("Zapisz") }
        },
        dismissButton = {
            Row {
                if (initial.isNotEmpty()) {
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(initial))) }
                        onDismiss()
                    }) { Text("Otwórz") }
                    TextButton(onClick = { onSave(null); onDismiss() }) { Text("Usuń link", color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(onClick = onDismiss) { Text("Anuluj") }
                }
            }
        },
    )
}
