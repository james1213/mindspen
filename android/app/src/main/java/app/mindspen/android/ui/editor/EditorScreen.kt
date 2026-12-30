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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.mindspen.android.ui.MoveNoteDialog
import app.mindspen.android.ui.ScrollbarBox
import app.mindspen.android.ui.ShareNoteDialog
import app.mindspen.android.ui.SharedBadge
import app.mindspen.android.ui.describeSharing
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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.input.insert
import app.mindspen.android.data.NoteAccess
import app.mindspen.android.data.NotesRepository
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
import androidx.compose.material.icons.outlined.Group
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
        EditorViewModel(container.notes, container.scope, noteId, isNew, container.importer::import,
            linesMode = container.editorMode.lines.value)
    }
    val linesMode by container.editorMode.lines.collectAsStateWithLifecycle()
    LaunchedEffect(linesMode) { vm.updateLinesMode(linesMode) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.saveNow() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val note by remember(noteId) { container.db.notes().observe(noteId) }.collectAsStateWithLifecycle(initialValue = null)
    val notebooks by remember { container.notes.observeNotebooks() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val notebook = notebooks.firstOrNull { it.notebook.id == note?.notebookId }
    val access by remember(noteId) { container.notes.observeAccess(noteId) }.collectAsStateWithLifecycle(initialValue = NoteAccess())
    var sharing by remember { mutableStateOf(false) }
    val trashed = note?.trashedAt != null
    var moving by remember { mutableStateOf(false) }
    // Wyjście z edytora tylko raz, nawet gdy notatka zniknie w chwili naciśnięcia „Wróć”
    var left by remember(noteId) { mutableStateOf(false) }
    val leave = {
        if (!left) {
            left = true
            onBack()
        }
    }
    // Notatka usunięta na innym urządzeniu, odebrany dostęp albo właściciel wyrzucił ją do kosza — wracamy do listy
    LaunchedEffect(noteId) {
        combine(container.notes.observeNote(noteId), container.notes.observeAccess(noteId)) { n, a -> n to a }
            .dropWhile { (n, _) -> n == null }
            .first { (n, a) -> n == null || n.deleted || (n.trashedAt != null && a.sharedWithMe) }
        leave()
    }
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
                            enabled = !vm.readOnly && access.manage,
                            label = { Text(nb.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(notebookIcon(nb), null, Modifier.size(18.dp)) },
                            trailingIcon = if (nb.shared) ({ SharedBadge("Notatnik udostępniony") }) else null,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Wróć") } },
                actions = {
                    val shared = describeSharing(access.sharedWith.joinToString().ifEmpty { null }, access.sharedBy)
                    if (!trashed && (access.share || shared != null)) {
                        IconButton(onClick = { sharing = true }) {
                            if (shared != null) SharedBadge(shared, size = 24.dp) else Icon(Icons.Outlined.Group, "Udostępnij notatkę")
                        }
                    }
                    if (!vm.readOnly && access.manage) {
                        IconButton(onClick = vm::togglePin) {
                            Icon(if (vm.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                if (vm.pinned) "Odepnij" else "Przypnij")
                        }
                        IconButton(onClick = { vm.moveToTrash(); leave() }) { Icon(Icons.Default.Delete, "Przenieś do kosza") }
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
                                leave()
                            }
                        }) { Text("Usuń na zawsze", color = MaterialTheme.colorScheme.error) }
                    }
                }
            } else if (vm.readOnly && vm.loaded && access.sharedWithMe) {
                Banner("Tylko do odczytu — tę notatkę udostępnia Ci ${access.sharedBy}.") {}
            } else if (vm.readOnly && vm.loaded && notebook != null) {
                Banner("Tylko do odczytu — możesz czytać notatki z notatnika „${notebook.name}”, ale nie zmieniać.") {}
            }
            val listState = rememberLazyListState()
            // Przeciąganie bloków za uchwyt: lista przestawia się od razu, zapis po puszczeniu
            val reorder = rememberReorderableLazyListState(listState) { from, to ->
                val fromId = from.key as? String
                val toId = to.key as? String
                if (fromId == null || toId == null) return@rememberReorderableLazyListState
                if (vm.linesMode) {
                    if (vm.blocks.any { it.id == toId }) vm.dragMove(fromId, toId)
                } else if (vm.items.any { it.key == toId }) {
                    vm.dragMoveItem(fromId, toId)
                }
            }
            val numbers = listNumbers(vm.blocks)
            ScrollbarBox(listState, Modifier.weight(1f).fillMaxWidth(), weight = { approximateLines(vm, it) }) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 4.dp, end = 20.dp)) {
                    item(key = "title") { Box(Modifier.padding(start = 20.dp)) { TitleField(vm) } }
                    if (!vm.linesMode) {
                        // Ciągły tekst: pola z wieloma liniami; przeciągać można bloki (ramki) oraz zdjęcia i pliki
                        itemsIndexed(vm.items, key = { _, it -> it.key }) { _, item ->
                            ReorderableItem(reorder, key = item.key) { dragging ->
                                val block = (item as? BlockItem)?.block
                                val movable = !vm.readOnly && when (item) {
                                    is RunItem -> vm.block(item.run.ids.firstOrNull())?.groupId != null
                                    is BlockItem -> item.block.type in NotesRepository.NON_TEXT
                                }
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    modifier = Modifier.then(if (dragging) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier),
                                ) {
                                    if (movable) {
                                        Icon(
                                            Icons.Default.DragIndicator, "Przeciągnij, aby przenieść",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                            modifier = Modifier.padding(top = 12.dp).size(20.dp).draggableHandle(
                                                onDragStarted = { vm.beginDrag(); vm.beginItemDrag() },
                                                onDragStopped = { vm.endItemDrag(item.key) },
                                            ),
                                        )
                                    } else {
                                        Spacer(Modifier.width(20.dp))
                                    }
                                    Box(Modifier.weight(1f)) {
                                        when {
                                            item is RunItem -> RunField(vm, item.run, numbers)
                                            block != null && (block.type == "image" || block.type == "file") ->
                                                AttachmentBlockView(container, vm, block, readOnly = vm.readOnly)
                                            block != null -> BlockRow(vm, block, number = numbers[block.id] ?: 1)
                                        }
                                    }
                                }
                            }
                        }
                    } else itemsIndexed(vm.blocks, key = { _, b -> b.id }) { index, block ->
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
                                        // Linia w bloku: kreska po lewej
                                        Row {
                                            if (block.groupId != null) {
                                                Box(Modifier.padding(vertical = 4.dp).width(3.dp).height(28.dp)
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
                                                Spacer(Modifier.width(6.dp))
                                            }
                                            BlockRow(vm, block, number = numbers[block.id] ?: listNumber(vm.blocks, index))
                                        }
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
            }
            if (!vm.readOnly) Toolbar(vm)
        }
    }
    if (moving) {
        MoveNoteDialog(notebooks, note?.notebookId, onMove = { id -> scope.launch { container.notes.moveNote(noteId, id) } },
            onCreate = { name -> scope.launch { container.notes.moveToNewNotebook(noteId, name) } },
            onDismiss = { moving = false })
    }
    note?.takeIf { sharing }?.let { n ->
        ShareNoteDialog(
            container, n, title = n.title?.ifBlank { null } ?: vm.autoTitle.ifEmpty { "Nowa notatka" }, access = access, notebook = notebook,
            onLeft = { sharing = false; leave() }, onDismiss = { sharing = false },
        )
    }
}

/** Ile mniej więcej linii zajmuje pozycja edytora (tytuł, pola tekstu, bloki, puste miejsce na dole) — do paska przewijania. */
private fun approximateLines(vm: EditorViewModel, index: Int): Float {
    fun lines(count: Int, characters: Int) = count + characters / 45f
    fun block(b: EditorBlock) = if (b.type == "image") 10f else lines(1, b.text.length)
    if (index == 0) return 2f
    if (vm.linesMode) return vm.blocks.getOrNull(index - 1)?.let(::block) ?: 10f
    return when (val item = vm.items.getOrNull(index - 1)) {
        is RunItem -> lines(item.run.ids.size, item.run.state.text.length)
        is BlockItem -> block(item.block)
        null -> 10f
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

/** Numery punktów list numerowanych (kolejne bloki „numbered” na tym samym wcięciu). */
private fun listNumbers(blocks: List<EditorBlock>): Map<String, Int> =
    blocks.withIndex().filter { it.value.type == "numbered" }.associate { (i, b) -> b.id to listNumber(blocks, i) }

/** Wcięcie tekstu linii w polu ciągłego tekstu (miejsce na znacznik listy) — w sp. */
private fun runIndent(b: EditorBlock): Int = when (b.type) {
    "bullet", "numbered", "checkbox" -> b.indent * 20 + 26
    "quote" -> 16
    else -> 0
}

/**
 * Położenie linii w wyświetlanym tekście pola. Znaki nowej linii pokazujemy jako spację [LINE_END]
 * (linie dzielą style akapitów — sam znak nowej linii w stylu akapitu dawałby dodatkową pustą linię), a pusta
 * ostatnia linia dostaje niewidoczny znak, żeby kursor stał w nowej linii.
 */
private class RunLineGeo(val block: EditorBlock, val start: Int, val length: Int, val paragraphEnd: Int, val filler: Boolean)

private fun runGeometry(vm: EditorViewModel, run: TextRun, text: String): List<RunLineGeo> {
    val lines = text.split('\n')
    val out = mutableListOf<RunLineGeo>()
    var start = 0
    lines.forEachIndexed { k, line ->
        val last = k == lines.lastIndex
        val b = vm.block(run.ids.getOrNull(k))
        val filler = last && line.isEmpty()
        val paragraphEnd = start + line.length + 1 // znak końca linii albo niewidoczny znak pustej ostatniej linii
        if (b != null) out += RunLineGeo(b, start, line.length, if (last && !filler) start + line.length else paragraphEnd, filler)
        start += line.length + 1
    }
    return out
}

/**
 * Spacja na końcu linii jest rozciągnięta szerzej niż ekran (spacje na końcu nie zawijają wiersza). Pozycja za nią
 * to już początek następnej linii, a Android wybiera pozycję najbliższą palcowi — przy wąskim znaku dotknięcie końca
 * wiersza przerzucało kursor do następnej linii i nie dało się go postawić za ostatnią literą.
 * Nie zwiększać skali bez potrzeby: przy zbyt dużym znaku (ok. 2000×) Android liczy jego szerokość jako zero.
 */
internal const val LINE_END_CHAR = "\u2003"
internal val LINE_END = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 150f))

/** Wygląd pola ciągłego tekstu: styl każdej linii (nagłówek, cytat, wcięcie listy) i formatowanie w tekście. */
private fun runOutput(
    vm: EditorViewModel, run: TextRun, dark: Boolean, colors: androidx.compose.material3.ColorScheme,
    typography: androidx.compose.material3.Typography,
) = OutputTransformation {
    val raw = asCharSequence().toString()
    val geo = runGeometry(vm, run, raw)
    raw.forEachIndexed { i, c -> if (c == '\n') replace(i, i + 1, LINE_END_CHAR) }
    if (raw.isEmpty() || raw.endsWith('\n')) insert(raw.length, "\u200B")
    raw.forEachIndexed { i, c -> if (c == '\n') addStyle(LINE_END, i, i + 1) }
    for (g in geo) {
        val b = g.block
        val start = g.start
        val end = g.start + g.length
        // Każda linia to osobny akapit z tą samą wysokością linii i wcięciem na znacznik listy
        val lineHeight = when (b.type) {
            "heading" -> when (b.level) { 1 -> typography.headlineSmall; 2 -> typography.titleLarge; else -> typography.titleMedium }.lineHeight
            else -> typography.bodyLarge.lineHeight
        }
        val indent = runIndent(b)
        if (g.paragraphEnd > start) {
            addStyle(ParagraphStyle(textIndent = TextIndent(indent.sp, indent.sp), lineHeight = lineHeight), start, g.paragraphEnd.coerceAtMost(length))
        }
        if (end <= start) continue
        when (b.type) {
            "heading" -> {
                val t = when (b.level) { 1 -> typography.headlineSmall; 2 -> typography.titleLarge; else -> typography.titleMedium }
                addStyle(SpanStyle(fontSize = t.fontSize, fontWeight = FontWeight.SemiBold), start, end)
            }
            "quote" -> addStyle(SpanStyle(fontStyle = FontStyle.Italic, color = colors.onSurfaceVariant), start, end)
            "checkbox" -> if (b.checked) addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = colors.onSurfaceVariant), start, end)
        }
        for (m in b.marks) {
            val s = (start + m.start).coerceIn(start, end)
            val e = (start + m.end).coerceIn(start, end)
            if (e > s) markStyle(m, dark)?.let { addStyle(it, s, e) }
        }
    }
}

/** Pole ciągłego tekstu: kolejne linie notatki w jednym polu — zaznaczanie działa przez wiele linii. */
@Composable
private fun RunField(vm: EditorViewModel, run: TextRun, numbers: Map<String, Int>) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(vm.focus) {
        val f = vm.focus
        if (f != null && f.blockId == run.key) {
            requester.requestFocus()
            vm.consumeFocus(f)
        }
    }
    LaunchedEffect(run) { snapshotFlow { run.state.selection }.collect { vm.caretMoved(run) } }
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val dark = colors.background.luminance() < 0.5f
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val grouped = vm.block(run.ids.firstOrNull())?.groupId != null
    Box(
        Modifier.fillMaxWidth().then(
            if (grouped) Modifier.padding(vertical = 4.dp).border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp) else Modifier,
        ),
    ) {
        BasicTextField(
            state = run.state,
            readOnly = vm.readOnly,
            inputTransformation = vm.runTransformation(run),
            outputTransformation = remember(run, dark, colors, typography) { runOutput(vm, run, dark, colors, typography) },
            textStyle = typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            onTextLayout = { getResult -> layout = getResult() },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .focusRequester(requester)
                .onFocusChanged { vm.onRunFocusChanged(run, it.isFocused) }
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Backspace && run.state.selection == TextRange(0)) {
                        vm.block(run.ids.firstOrNull())?.let(vm::onBackspaceAtStart)
                        true
                    } else {
                        false
                    }
                },
        )
        layout?.let { RunMarkers(vm, run, it, numbers) }
    }
}

/** Znaczniki list, pola wyboru i kreski cytatów obok linii pola ciągłego tekstu. */
@Composable
private fun RunMarkers(vm: EditorViewModel, run: TextRun, layout: TextLayoutResult, numbers: Map<String, Int>) {
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val textLength = layout.layoutInput.text.length
    for (g in runGeometry(vm, run, run.state.text.toString())) {
        val b = g.block
        if (b.type !in setOf("bullet", "numbered", "checkbox", "quote")) continue
        if (g.start > textLength) continue
        val firstLine = layout.getLineForOffset(g.start.coerceIn(0, textLength))
        val lastLine = layout.getLineForOffset((g.start + maxOf(g.length - 1, 0)).coerceIn(0, textLength))
        val top = with(density) { layout.getLineTop(firstLine).toDp() } + 6.dp
        val height = with(density) {
            (if (b.type == "quote") layout.getLineBottom(lastLine) - layout.getLineTop(firstLine)
            else layout.getLineBottom(firstLine) - layout.getLineTop(firstLine)).toDp()
        }
        val x = with(density) { (b.indent * 20).sp.toDp() }
        val width = with(density) { 24.sp.toDp() }
        Box(Modifier.offset(x = if (b.type == "quote") 2.dp else x, y = top).width(width).height(height), contentAlignment = Alignment.CenterStart) {
            when (b.type) {
                "bullet" -> Text("•", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                "numbered" -> Text("${numbers[b.id] ?: 1}.", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                "checkbox" -> Icon(
                    if (b.checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                    if (b.checked) "Zrobione" else "Do zrobienia",
                    tint = if (b.checked) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp).clickable(enabled = !vm.readOnly) { vm.toggleChecked(b) },
                )
                "quote" -> Box(Modifier.width(3.dp).fillMaxHeight().background(colors.outline))
            }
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
            if (block.type != "divider") requester.requestFocus()
            vm.consumeFocus(f)
        }
    }
    if (block.type == "divider") {
        // Kreska oddzielająca — bez pola tekstowego, nie ma w niej czego pisać
        HorizontalDivider(Modifier.padding(vertical = 18.dp), color = MaterialTheme.colorScheme.outline)
        return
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
            if (focused != null && vm.hasSelection()) {
                FormatRow(vm) { link = it }
                return@Column
            }
            Row(Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                IconButton(onClick = { vm.undo() }, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Cofnij") }
                IconButton(onClick = { vm.redo() }, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Ponów") }
                IconButton(onClick = { vm.toggleType("checkbox") }) { Icon(Icons.Default.CheckBox, "Lista zadań") }
                IconButton(onClick = { vm.toggleType("bullet") }) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Lista") }
                IconButton(onClick = { vm.toggleType("heading") }) { Icon(Icons.Default.Title, "Nagłówek") }
                // Blok do przesuwania: z zaznaczonych linii (albo linii z kursorem); w bloku — rozdzielenie
                IconToggleButton(checked = vm.inGroup(), onCheckedChange = { vm.toggleGroup() }, enabled = focused != null) {
                    Icon(Icons.Default.CropFree, if (vm.inGroup()) "Rozdziel blok" else "Zrób blok",
                        tint = if (vm.inGroup()) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                if (focused != null && (vm.inGroup() || vm.linesMode)) {
                    IconButton(onClick = { vm.moveFocusedBy(-1) }) { Icon(Icons.Default.ArrowUpward, "Przesuń w górę") }
                    IconButton(onClick = { vm.moveFocusedBy(1) }) { Icon(Icons.Default.ArrowDownward, "Przesuń w dół") }
                }
                if (focused != null && focused.type in setOf("bullet", "numbered", "checkbox")) {
                    IconButton(onClick = { vm.setIndent(focused, focused.indent - 1) }, enabled = focused.indent > 0) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Zmniejsz wcięcie")
                    }
                    IconButton(onClick = { vm.setIndent(focused, focused.indent + 1) }, enabled = focused.indent < 6) {
                        Icon(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Zwiększ wcięcie")
                    }
                }
                // Kursor w linku: edycja, otwarcie, usunięcie
                val linkHere = focused?.let { f -> MarkOps.linkAt(f.marks, vm.caretInLine()) }
                if (focused != null && linkHere != null) {
                    IconButton(onClick = { link = LinkEdit(focused, linkHere.start, linkHere.end, linkHere.href.orEmpty()) }) {
                        Icon(Icons.Default.Link, "Link", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                ModeToggle()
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
        addStyle(markStyle(m, dark) ?: continue, start, end)
    }
}

/** Styl formatowania w tekście (pogrubienie, kolor, rozmiar…). */
private fun markStyle(m: app.mindspen.android.data.Mark, dark: Boolean): SpanStyle? {
    return run {
        val style = when (m.type) {
            "bold" -> SpanStyle(fontWeight = FontWeight.Bold)
            "italic" -> SpanStyle(fontStyle = FontStyle.Italic)
            "underline", "link" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
            "highlight" -> SpanStyle(background = androidx.compose.ui.graphics.Color(0x55FFE082))
            "color" -> SpanStyle(color = textColor(m.value, dark) ?: return null)
            "font" -> SpanStyle(fontFamily = when (m.value) {
                "serif" -> FontFamily.Serif
                "mono" -> FontFamily.Monospace
                "hand" -> FontFamily.Cursive
                else -> return null
            })
            "size" -> SpanStyle(fontSize = when (m.value) {
                "small" -> 0.85.em
                "large" -> 1.3.em
                "huge" -> 1.7.em
                else -> return null
            })
            else -> return null
        }
        style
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

/** Pasek po zaznaczeniu tekstu (także przez kilka linii): pogrubienie, kursywa, … kolor, czcionka, rozmiar, link. */
@Composable
private fun FormatRow(vm: EditorViewModel, onLink: (LinkEdit) -> Unit) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        @Composable
        fun Mark(type: String, icon: ImageVector, label: String) {
            val on = vm.selectionHas(type)
            IconToggleButton(checked = on, onCheckedChange = { vm.toggleMark(type) }) {
                Icon(icon, label, tint = if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
        }
        Mark("bold", Icons.Default.FormatBold, "Pogrubienie")
        Mark("italic", Icons.Default.FormatItalic, "Kursywa")
        Mark("underline", Icons.Default.FormatUnderlined, "Podkreślenie")
        Mark("strike", Icons.Default.StrikethroughS, "Przekreślenie")
        Mark("highlight", Icons.Default.BorderColor, "Zakreślenie")
        StyleButton(vm, "color", Icons.Default.FormatColorText, "Kolor tekstu", vm.selectionValue("color"))
        StyleButton(vm, "font", Icons.Default.FontDownload, "Czcionka", vm.selectionValue("font"))
        StyleButton(vm, "size", Icons.Default.FormatSize, "Rozmiar tekstu", vm.selectionValue("size"))
        IconToggleButton(checked = vm.inGroup(), onCheckedChange = { vm.toggleGroup() }) {
            Icon(Icons.Default.CropFree, if (vm.inGroup()) "Rozdziel blok" else "Zrób blok z zaznaczonych linii",
                tint = if (vm.inGroup()) MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
        val target = vm.linkTarget()
        IconButton(enabled = target != null, onClick = {
            target?.let { (b, start, end) -> onLink(LinkEdit(b, start, end, MarkOps.linkAt(b.marks, start)?.href.orEmpty())) }
        }) {
            Icon(Icons.Default.Link, "Link")
        }
    }
}

/** Przełącznik trybu: ciągły tekst (domyślnie) albo każda linia osobno. Zapamiętany na tym urządzeniu. */
@Composable
private fun ModeToggle() {
    val store = (LocalContext.current.applicationContext as? app.mindspen.android.MindsPenApp)?.container?.editorMode ?: return
    val lines by store.lines.collectAsStateWithLifecycle()
    IconToggleButton(checked = lines, onCheckedChange = { store.setLines(it) }) {
        Icon(Icons.Default.ViewAgenda, if (lines) "Każda linia osobno (włączone)" else "Każda linia osobno",
            tint = if (lines) MaterialTheme.colorScheme.primary else LocalContentColor.current)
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
