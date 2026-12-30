package app.mindspen.android.ui.notes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role as SemanticsRole
import app.mindspen.android.ui.ThemeMode
import app.mindspen.android.ui.ThemeStore
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material3.AlertDialog
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import app.mindspen.android.ui.ExportDialog
import app.mindspen.android.ui.ImportDialog
import app.mindspen.android.ui.TransferStatusDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.saveable.rememberSaveable
import app.mindspen.android.data.NoteFilter
import app.mindspen.android.data.NotebookItem
import app.mindspen.android.data.Role
import app.mindspen.android.ui.ChangePasswordDialog
import app.mindspen.android.ui.DeleteNotebookDialog
import app.mindspen.android.ui.DeleteNotebooksDialog
import app.mindspen.android.ui.EraseDialog
import app.mindspen.android.ui.SharedBadge
import app.mindspen.android.ui.UsersDialog
import app.mindspen.android.ui.describeSharing
import app.mindspen.android.ui.InvitesDialog
import app.mindspen.android.ui.NameDialog
import app.mindspen.android.ui.ShareDialog
import app.mindspen.android.ui.notebookIcon
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.core.plural
import app.mindspen.android.data.NoteListItem
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.sync.SyncPhase
import app.mindspen.android.sync.SyncProgress
import app.mindspen.android.sync.SyncStatus
import java.text.NumberFormat
import java.util.Locale
import app.mindspen.android.ui.BulkDialog
import app.mindspen.android.ui.ScrollbarBox
import app.mindspen.android.ui.Sending
import app.mindspen.android.ui.SendingDialog
import app.mindspen.android.ui.friendlyDate

/** Ekran główny: menu z notatnikami, wyszukiwanie, lista notatek, „+”. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(container: AppContainer, openNote: (id: String, isNew: Boolean) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filterKey by rememberSaveable { mutableStateOf("all") }
    val filter: NoteFilter = when {
        filterKey == "trash" -> NoteFilter.Trash
        filterKey == "shared" -> NoteFilter.Shared
        filterKey.startsWith("nb:") -> NoteFilter.Notebook(filterKey.removePrefix("nb:"))
        else -> NoteFilter.All
    }
    val notebooks by remember { container.notes.observeNotebooks() }.collectAsStateWithLifecycle(initialValue = null)
    val notes by remember(query, filterKey) { container.notes.observeNotes(query, filter) }
        .collectAsStateWithLifecycle(initialValue = null)
    val anyShared by remember { container.notes.observeAnySharedWithMe() }.collectAsStateWithLifecycle(initialValue = false)
    val pending by container.db.outbox().observeCount().collectAsStateWithLifecycle(initialValue = 0)
    val status by container.sync.status.collectAsStateWithLifecycle()
    val progress by container.sync.progress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var refreshing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    /** Notatnik, którego dotyczy okno „Udostępnij” albo „Zmień nazwę” (wybrany albo wskazany na liście w menu). */
    var targetId by remember { mutableStateOf<String?>(null) }
    val current = (filter as? NoteFilter.Notebook)?.let { f -> notebooks?.firstOrNull { it.notebook.id == f.id } }
    val trash = filter == NoteFilter.Trash
    var sending by remember { mutableStateOf<Sending?>(null) }
    /** Pliki wybrane do importu — czekają na potwierdzenie w oknie. */
    var importing by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // Własnych rozszerzeń nie da się wskazać w wyborze plików, więc widać wszystkie; zły plik import opisze
    val pickImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> importing = uris.map { it.toString() } }
    /** Notatnik w oknie „Usuń notatnik” — trzymany osobno, bo po usunięciu znika z listy, zanim okno się zamknie. */
    var deleting by remember { mutableStateOf<NotebookItem?>(null) }

    // Zaznaczanie wielu notatek; null — zwykła lista. Liczą się tylko zaznaczone notatki widoczne na liście,
    // żeby po zmianie wyszukiwania nie usunąć czegoś, czego nie widać
    var marked by remember(filterKey) { mutableStateOf<Set<String>?>(null) }
    val marking = marked != null
    // Do kosza wyrzuca się przez notatnik — notatki udostępnione mi pojedynczo i z notatników tylko do czytania zostają
    val editable = remember(notebooks) { notebooks.orEmpty().filter { it.canEdit }.map { it.notebook.id }.toSet() }
    val selectable = remember(marking, notes, editable) {
        if (marking) notes.orEmpty().filter { it.note.notebookId in editable }.map { it.note.id } else emptyList()
    }
    val markedIds = remember(marked, selectable) { selectable.filter { it in marked.orEmpty() } }
    val canMark = !trash && filter != NoteFilter.Shared && current?.canEdit != false && !notes.isNullOrEmpty()
    BackHandler(enabled = marking) { marked = null }
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    val canCreate = !marking && !trash && current?.canEdit != false

    // Notatnik usunięty albo odebrano dostęp — wracamy do wszystkich notatek
    LaunchedEffect(notebooks, filterKey) {
        if (filter is NoteFilter.Notebook && notebooks != null && current == null && filterKey !in justCreated) filterKey = "all"
    }
    // Inny notatnik albo wyszukiwanie — nowa lista zaczyna się od góry (ale nie po powrocie z notatki)
    val listKey = "$filterKey|$query"
    var listShownFor by rememberSaveable { mutableStateOf(listKey) }
    LaunchedEffect(listKey) {
        if (listKey != listShownFor) {
            listShownFor = listKey
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            container.scheduler.syncNow()
            delay(800)
            refreshing = false
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !marking,
        drawerContent = {
            NotebookDrawer(
                container = container, notebooks = notebooks.orEmpty(), anyShared = anyShared, filterKey = filterKey,
                onSelect = { key ->
                    filterKey = key
                    query = ""
                    scope.launch { drawer.close() }
                },
                onShare = { scope.launch { drawer.close() }; targetId = it.notebook.id; dialog = "share" },
                onRename = { scope.launch { drawer.close() }; targetId = it.notebook.id; dialog = "rename" },
                onDelete = { scope.launch { drawer.close() }; deleting = it },
                onDeleteMany = { scope.launch { drawer.close() }; dialog = "deleteMany" },
                onCreate = { scope.launch { drawer.close() }; dialog = "create" },
                onInvites = { scope.launch { drawer.close() }; dialog = "invites" },
                onUsers = { scope.launch { drawer.close() }; dialog = "users" },
                onPassword = { scope.launch { drawer.close() }; dialog = "password" },
                onTheme = { scope.launch { drawer.close() }; dialog = "theme" },
                onExport = { scope.launch { drawer.close() }; dialog = "export" },
                onErase = { scope.launch { drawer.close() }; dialog = "erase" },
                onImport = { scope.launch { drawer.close() }; pickImport.launch(arrayOf("*/*")) },
                onSignOut = { scope.launch { container.signOut() } },
            )
        },
    ) {
        Scaffold(
            topBar = {
                Column(Modifier.statusBarsPadding()) {
                    if (marking) {
                        val all = markedIds.isNotEmpty() && markedIds.size == selectable.size
                        MarkingBar(
                            count = markedIds.size, all = all, onClose = { marked = null },
                            onAll = { marked = if (all) emptySet() else selectable.toSet() },
                            onTrash = { dialog = "trashNotes" },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (marking) {
                            Spacer(Modifier.width(16.dp))
                        } else {
                            IconButton(onClick = { scope.launch { drawer.open() } }, modifier = Modifier.padding(start = 4.dp)) {
                                Icon(Icons.Default.Menu, "Notatniki")
                            }
                        }
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = {
                                Text(when {
                                    trash -> "Szukaj w koszu"
                                    current != null -> "Szukaj w: ${current.name}"
                                    else -> "Szukaj w notatkach"
                                }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Wyczyść") }
                                }
                            },
                            singleLine = true,
                            shape = MaterialTheme.shapes.extraLarge,
                            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                            modifier = Modifier.weight(1f),
                        )
                        SyncIcon(status, pending)
                        if (!marking && (trash || canMark || (current != null && !current.isInbox))) {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Więcej") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    if (trash) {
                                        DropdownMenuItem(text = { Text("Opróżnij kosz") }, onClick = { menu = false; dialog = "emptyTrash" })
                                    }
                                    if (canMark) {
                                        DropdownMenuItem(text = { Text("Zaznacz notatki") }, onClick = { menu = false; marked = emptySet() })
                                    }
                                    if (current != null && !current.isInbox) {
                                        NotebookMenuItems(
                                            current,
                                            onShare = { menu = false; targetId = current.notebook.id; dialog = "share" },
                                            onRename = { menu = false; targetId = current.notebook.id; dialog = "rename" },
                                            onDelete = { menu = false; deleting = current },
                                        )
                                    }
                                }
                            }
                        } else {
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                    if (status == SyncStatus.SYNCING) SyncProgressRow(progress)
                }
            },
            floatingActionButton = {
                if (canCreate) {
                    FloatingActionButton(onClick = {
                        scope.launch {
                            val target = current?.takeIf { it.canEdit }?.notebook?.id ?: container.session.current()?.inboxNotebookId
                            openNote(container.notes.createNote(notebookId = target), true)
                        }
                    }) { Icon(Icons.Default.Add, contentDescription = "Nowa notatka") }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { refreshing = true },
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                val list = notes
                when {
                    list == null -> Unit
                    list.isEmpty() -> EmptyState(searching = query.isNotBlank(), trash = trash, shared = filter == NoteFilter.Shared)
                    else -> {
                        // Lista stoi na początku, a u góry przybyła notatka (np. z synchronizacji) — ma być widoczna.
                        // LazyColumn sam trzymałby dotychczasową pierwszą notatkę i nowa schowałaby się nad ekranem
                        remember(list) {
                            Snapshot.withoutReadObservation {
                                // Nie canScrollBackward: przed pierwszym rysowaniem (powrót z notatki) zawsze mówi „nie”
                                if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                                    listState.requestScrollToItem(0)
                                }
                            }
                        }
                        ScrollbarBox(listState, Modifier.fillMaxSize()) {
                            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp), modifier = Modifier.fillMaxSize()) {
                                items(list, key = { it.note.id }) { item ->
                                    NoteRow(
                                        item = item,
                                        trash = trash,
                                        canManage = item.note.notebookId in editable,
                                        mark = marked?.let { if (item.note.notebookId !in editable) null else item.note.id in it },
                                        marking = marking,
                                        onOpen = {
                                            val id = item.note.id
                                            marked?.let { marked = if (id in it) it - id else it + id } ?: openNote(id, false)
                                        },
                                        onMark = if (canMark && item.note.notebookId in editable) ({ marked = setOf(item.note.id) }) else null,
                                        onTogglePin = { scope.launch { container.notes.setPinned(item.note.id, !item.note.pinned) } },
                                        onTrash = {
                                            scope.launch {
                                                container.notes.moveToTrash(item.note.id)
                                                val r = snackbar.showSnackbar("Przeniesiono do kosza", actionLabel = "Cofnij")
                                                if (r == SnackbarResult.ActionPerformed) container.notes.restoreFromTrash(item.note.id)
                                            }
                                        },
                                        onRestore = { scope.launch { container.notes.restoreFromTrash(item.note.id) } },
                                        onDeleteForever = { scope.launch { container.notes.deleteForever(item.note.id) } },
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                            ScrollTopButton(listState, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
                        }
                    }
                }
            }
        }
    }

    val target = notebooks?.firstOrNull { it.notebook.id == targetId }
    when (dialog) {
        "create" -> NameDialog("Nowy notatnik", onDismiss = { dialog = null }, onSave = { name ->
            scope.launch {
                val id = container.notes.createNotebook(name)
                justCreated += "nb:$id"
                filterKey = "nb:$id"
            }
        })
        "rename" -> target?.let { nb ->
            NameDialog("Zmień nazwę notatnika", initial = nb.name, onDismiss = { dialog = null },
                onSave = { name -> scope.launch { container.notes.renameNotebook(nb.notebook.id, name) } })
        }
        "share" -> target?.let { ShareDialog(container, it) { dialog = null } }
        "deleteMany" -> DeleteNotebooksDialog(
            container, notebooks.orEmpty().filter(::isOwn), onDone = { ids -> if (filterKey.removePrefix("nb:") in ids) filterKey = "all" },
            onSending = { sending = it }, onDismiss = { dialog = null },
        )
        "erase" -> EraseDialog(container, notebooks.orEmpty(), onExport = { dialog = "export" }, onDone = { filterKey = "all" }) { dialog = null }
        "invites" -> InvitesDialog(container) { dialog = null }
        "users" -> UsersDialog(container) { dialog = null }
        "password" -> ChangePasswordDialog(container) { dialog = null }
        "theme" -> ThemeDialog(container.theme) { dialog = null }
        "export" -> ExportDialog(container, notebooks.orEmpty(), current?.notebook?.id) { dialog = null }
        "emptyTrash" -> BulkDialog(
            container, question = "Opróżnić kosz?", action = "Usuń na zawsze",
            text = "Wszystkie notatki z kosza zostaną usunięte na zawsze, na wszystkich urządzeniach.",
            sending = Sending("Opróżnianie kosza", "Kosz jest pusty. Usuwam notatki z serwera…"),
            run = { container.notes.emptyTrash() }, onSending = { sending = it }, onDismiss = { dialog = null },
        )
        "trashNotes" -> {
            // Lista z chwili otwarcia okna: to, o co pytamy, jest tym, co zniknie
            val ids = remember { markedIds }
            BulkDialog(
                container, question = "Przenieść do kosza ${plural(ids.size, "notatkę", "notatki", "notatek")}?",
                action = "Przenieś do kosza", text = "Przez ${NotesRepository.TRASH_DAYS} dni można je przywrócić z kosza.",
                sending = Sending("Przenoszenie do kosza", "Notatki są już w koszu. Zapisuję zmiany na serwerze…"),
                run = { container.notes.moveManyToTrash(ids) }, onDone = { marked = null },
                onSending = { sending = it }, onDismiss = { dialog = null },
            )
        }
    }
    deleting?.let {
        DeleteNotebookDialog(container, it, onDone = { if (filterKey == "nb:${it.notebook.id}") filterKey = "all" }, onSending = { s -> sending = s }, onDismiss = { deleting = null })
    }
    if (importing.isNotEmpty()) ImportDialog(container, importing.map(Uri::parse), notebooks.orEmpty()) { importing = emptyList() }
    TransferStatusDialog(container)
    sending?.let { SendingDialog(container, it) { sending = null } }
}

/** „Na górę” — pojawia się, gdy początek listy jest daleko (kilka notatek wcześniej łatwiej po prostu przewinąć). */
@Composable
private fun ScrollTopButton(state: LazyListState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val visible by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 4 } }
    AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
        FilledTonalButton(
            onClick = {
                scope.launch {
                    // Z daleka najpierw skok w pobliże początku — płynne przewijanie tysięcy notatek trwałoby za długo
                    if (state.firstVisibleItemIndex > 30) state.scrollToItem(30)
                    state.animateScrollToItem(0)
                }
            },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(Icons.Default.ArrowUpward, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Na górę")
        }
    }
}

/** Pasek trybu zaznaczania: ile wybrano, zaznacz / odznacz wszystkie, do kosza. */
@Composable
private fun MarkingBar(count: Int, all: Boolean, onClose: () -> Unit, onAll: () -> Unit, onTrash: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Zakończ zaznaczanie") }
        Text("Wybrano $count", style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f))
        TextButton(onClick = onAll) { Text(if (all) "Odznacz wszystkie" else "Zaznacz wszystkie") }
        IconButton(onClick = onTrash, enabled = count > 0) {
            Icon(Icons.Outlined.Delete, "Przenieś do kosza",
                tint = if (count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
        }
    }
}

/** Wybór motywu: zgodny z systemem, jasny, ciemny, sepia, czarny (zapamiętany na tym telefonie). */
@Composable
private fun ThemeDialog(store: ThemeStore, onDismiss: () -> Unit) {
    val current by store.mode.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Motyw") },
        text = {
            Column {
                ThemeMode.entries.forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = mode == current, role = SemanticsRole.RadioButton) { store.set(mode) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = mode == current, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                            Text(mode.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } },
    )
}

/** Świeżo utworzone notatniki — pojawiają się na liście chwilę po przełączeniu filtra. */
private val justCreated = mutableSetOf<String>()

/** Własny notatnik, który da się usunąć (nie Skrzynka i nie udostępniony przez kogoś). */
private fun isOwn(item: NotebookItem) = item.role == Role.OWNER && !item.isInbox

/** Opcje notatnika (nie Skrzynki): udostępnianie, zmiana nazwy, usunięcie / opuszczenie. */
@Composable
private fun NotebookMenuItems(item: NotebookItem, onShare: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    val owner = item.role == Role.OWNER
    DropdownMenuItem(text = { Text(if (owner) "Udostępnij…" else "Kto ma dostęp") },
        leadingIcon = { Icon(Icons.Outlined.Group, null) }, onClick = onShare)
    if (item.canEdit) DropdownMenuItem(text = { Text("Zmień nazwę") }, onClick = onRename)
    DropdownMenuItem(text = { Text(if (owner) "Usuń notatnik" else "Opuść notatnik", color = MaterialTheme.colorScheme.error) }, onClick = onDelete)
}

/** Menu z lewej: wszystkie notatki, notatniki, kosz, zaproszenia (administrator), wylogowanie. */
@Composable
private fun NotebookDrawer(
    container: AppContainer,
    notebooks: List<NotebookItem>,
    /** Czy pokazać „Udostępnione mi” (ktoś udostępnił mi pojedynczą notatkę). */
    anyShared: Boolean,
    filterKey: String,
    onSelect: (String) -> Unit,
    onShare: (NotebookItem) -> Unit,
    onRename: (NotebookItem) -> Unit,
    onDelete: (NotebookItem) -> Unit,
    onDeleteMany: () -> Unit,
    onCreate: () -> Unit,
    onInvites: () -> Unit,
    onUsers: () -> Unit,
    onPassword: () -> Unit,
    onTheme: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onErase: () -> Unit,
    onSignOut: () -> Unit,
) {
    val session by container.session.session.collectAsStateWithLifecycle()
    ModalDrawerSheet {
        LazyColumn(Modifier.padding(horizontal = 12.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 20.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("Mind's Pen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(" ${app.mindspen.android.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, bottom = 3.dp))
                    }
                    Text(session?.displayName ?: "", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                NavigationDrawerItem(
                    label = { Text("Wszystkie notatki") }, selected = filterKey == "all",
                    icon = { Icon(Icons.AutoMirrored.Outlined.Notes, null) }, onClick = { onSelect("all") },
                )
                if (anyShared || filterKey == "shared") {
                    NavigationDrawerItem(
                        label = { Text("Udostępnione mi") }, selected = filterKey == "shared",
                        icon = { Icon(Icons.Outlined.Group, null) }, onClick = { onSelect("shared") },
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Notatniki", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            items(notebooks, key = { it.notebook.id }) { nb ->
                NavigationDrawerItem(
                    label = { Text(nb.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    badge = {
                        var options by remember { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (nb.role == Role.VIEWER) Text("tylko czyta", style = MaterialTheme.typography.labelSmall)
                            if (nb.shared) SharedBadge("Notatnik udostępniony", Modifier.padding(start = 8.dp), size = 18.dp)
                            if (!nb.isInbox) {
                                Box {
                                    IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, "Opcje notatnika „${nb.name}”") }
                                    DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                                        NotebookMenuItems(
                                            nb, onShare = { options = false; onShare(nb) }, onRename = { options = false; onRename(nb) },
                                            onDelete = { options = false; onDelete(nb) },
                                        )
                                    }
                                }
                            }
                        }
                    },
                    selected = filterKey == "nb:${nb.notebook.id}",
                    icon = { Icon(notebookIcon(nb), null) },
                    onClick = { onSelect("nb:${nb.notebook.id}") },
                )
            }
            item {
                NavigationDrawerItem(label = { Text("Nowy notatnik") }, selected = false,
                    icon = { Icon(Icons.Default.Add, null) }, onClick = onCreate)
                if (notebooks.count(::isOwn) > 1) {
                    NavigationDrawerItem(label = { Text("Usuń kilka notatników") }, selected = false,
                        icon = { Icon(Icons.Outlined.Delete, null) }, onClick = onDeleteMany)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                NavigationDrawerItem(label = { Text("Kosz") }, selected = filterKey == "trash",
                    icon = { Icon(Icons.Outlined.Delete, null) }, onClick = { onSelect("trash") })
                if (session?.role == "admin") {
                    NavigationDrawerItem(label = { Text("Użytkownicy") }, selected = false,
                        icon = { Icon(Icons.Outlined.ManageAccounts, null) }, onClick = onUsers)
                    NavigationDrawerItem(label = { Text("Zaproszenia") }, selected = false,
                        icon = { Icon(Icons.Outlined.MailOutline, null) }, onClick = onInvites)
                }
                NavigationDrawerItem(label = { Text("Motyw") }, selected = false,
                    icon = { Icon(Icons.Outlined.Palette, null) }, onClick = onTheme)
                NavigationDrawerItem(label = { Text("Eksport notatek") }, selected = false,
                    icon = { Icon(Icons.Outlined.FileUpload, null) }, onClick = onExport)
                NavigationDrawerItem(label = { Text("Import notatek") }, selected = false,
                    icon = { Icon(Icons.Outlined.FileDownload, null) }, onClick = onImport)
                NavigationDrawerItem(label = { Text("Usuń wszystkie notatki", color = MaterialTheme.colorScheme.error) }, selected = false,
                    icon = { Icon(Icons.Outlined.DeleteForever, null, tint = MaterialTheme.colorScheme.error) }, onClick = onErase)
                NavigationDrawerItem(label = { Text("Zmień hasło") }, selected = false,
                    icon = { Icon(Icons.Outlined.Key, null) }, onClick = onPassword)
                NavigationDrawerItem(
                    label = { Text("Wyloguj (${session?.email ?: ""})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    selected = false, icon = { Icon(Icons.AutoMirrored.Outlined.Logout, null) }, onClick = onSignOut,
                )
                Spacer(Modifier.padding(bottom = 24.dp))
            }
        }
    }
}

@Composable
private fun SyncIcon(status: SyncStatus, pending: Int) {
    val (icon, label) = when {
        status == SyncStatus.OFFLINE -> Icons.Outlined.CloudOff to "Brak połączenia — zmiany zapisane na telefonie"
        pending > 0 || status == SyncStatus.SYNCING -> Icons.Outlined.CloudUpload to "Synchronizowanie…"
        else -> Icons.Outlined.Cloud to "Zsynchronizowano"
    }
    Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp).size(20.dp))
}

/** Mniej zmian niż tyle synchronizuje się w mgnieniu oka — licznik tylko by migał. */
private const val WORTH_COUNTING = 100

/** Postęp dużej synchronizacji: „Pobieram 12 500/30 600” i cienki pasek. */
@Composable
private fun SyncProgressRow(progress: SyncProgress?) {
    val p = progress ?: return
    if (if (p.phase == SyncPhase.FILES) (p.total ?: 0) < 2 else (p.total ?: p.done) < WORTH_COUNTING) return
    val format = remember { NumberFormat.getIntegerInstance(Locale.forLanguageTag("pl-PL")) }
    val verb = when (p.phase) {
        SyncPhase.PULL -> "Pobieram"
        SyncPhase.PUSH -> "Wysyłam"
        SyncPhase.FILES -> "Wysyłam pliki"
    }
    val total = p.total
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (total == null) "$verb ${format.format(p.done)}…" else "$verb ${format.format(p.done)}/${format.format(total)}",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (total == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { p.done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteRow(
    item: NoteListItem, trash: Boolean,
    /** Przypinanie i kosz — tylko przez notatnik, nie dla notatek udostępnionych pojedynczo ani tylko do czytania. */
    canManage: Boolean,
    /** W trybie zaznaczania: czy zaznaczona; null — nie wolno jej zaznaczyć (tylko do czytania). */
    mark: Boolean?, marking: Boolean,
    /** Dotknięcie: otwarcie notatki, a w trybie zaznaczania — zaznaczenie albo odznaczenie. */
    onOpen: () -> Unit,
    /** Zaczyna zaznaczanie od tej notatki; null — niedostępne. */
    onMark: (() -> Unit)?,
    onTogglePin: () -> Unit, onTrash: () -> Unit, onRestore: () -> Unit, onDeleteForever: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val click = if (marking) {
        Modifier.toggleable(value = mark == true, enabled = mark != null, role = SemanticsRole.Checkbox) { onOpen() }
            .background(if (mark == true) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
    } else {
        Modifier.combinedClickable(onClick = onOpen, onLongClick = if (canManage) ({ menu = true }) else null)
    }
    Box {
        Row(Modifier.fillMaxWidth().then(click), verticalAlignment = Alignment.CenterVertically) {
            if (marking) {
                Checkbox(checked = mark == true, onCheckedChange = null, enabled = mark != null, modifier = Modifier.padding(start = 20.dp))
            }
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.note.pinned) {
                        Icon(Icons.Default.PushPin, contentDescription = "Przypięta", modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                    }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            item.heading?.takeIf { it.isNotBlank() } ?: when {
                                item.images == 1 -> "Zdjęcie"
                                item.images > 1 -> "Zdjęcia (${item.images})"
                                item.files == 1 -> "Plik"
                                item.files > 1 -> "Pliki (${item.files})"
                                else -> "Nowa notatka"
                            },
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        describeSharing(item.sharedWith, item.sharedBy)?.let { SharedBadge(it, Modifier.padding(start = 8.dp)) }
                    }
                    Text(friendlyDate(if (trash) item.note.trashedAt ?: item.note.editedAt else item.note.editedAt),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item.notebookName?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (item.notebookShared) SharedBadge("Notatnik udostępniony", Modifier.padding(start = 6.dp), size = 14.dp)
                    }
                }
                item.snippet?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (trash) {
                DropdownMenuItem(text = { Text("Przywróć") }, onClick = { menu = false; onRestore() })
                DropdownMenuItem(text = { Text("Usuń na zawsze", color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onDeleteForever() })
            } else {
                DropdownMenuItem(text = { Text(if (item.note.pinned) "Odepnij" else "Przypnij") },
                    onClick = { menu = false; onTogglePin() })
                onMark?.let { DropdownMenuItem(text = { Text("Zaznacz") }, onClick = { menu = false; it() }) }
                DropdownMenuItem(text = { Text("Przenieś do kosza") }, onClick = { menu = false; onTrash() })
            }
        }
    }
}

@Composable
private fun EmptyState(searching: Boolean, trash: Boolean, shared: Boolean) {
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        item {
            Text(
                when {
                    searching -> "Nic nie znaleziono"
                    trash -> "Kosz jest pusty.\nNotatki trafiają tu po usunięciu i znikają po 30 dniach."
                    shared -> "Nikt nie udostępnił Ci teraz żadnej pojedynczej notatki."
                    else -> "Brak notatek.\nDotknij +, żeby zapisać pierwszą myśl."
                },
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp),
            )
        }
    }
}
