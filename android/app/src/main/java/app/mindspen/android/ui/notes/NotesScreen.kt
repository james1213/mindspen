package app.mindspen.android.ui.notes

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role as SemanticsRole
import app.mindspen.android.ui.ThemeMode
import app.mindspen.android.ui.ThemeStore
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.AlertDialog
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
import app.mindspen.android.ui.DeleteNotebookDialog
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
import androidx.compose.runtime.getValue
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
import app.mindspen.android.data.NoteListItem
import app.mindspen.android.sync.SyncStatus
import app.mindspen.android.ui.friendlyDate

/** Ekran główny: menu z notatnikami, wyszukiwanie, lista notatek, „+”. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(container: AppContainer, openNote: (id: String, isNew: Boolean) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filterKey by rememberSaveable { mutableStateOf("all") }
    val filter: NoteFilter = when {
        filterKey == "trash" -> NoteFilter.Trash
        filterKey.startsWith("nb:") -> NoteFilter.Notebook(filterKey.removePrefix("nb:"))
        else -> NoteFilter.All
    }
    val notebooks by remember { container.notes.observeNotebooks() }.collectAsStateWithLifecycle(initialValue = null)
    val notes by remember(query, filterKey) { container.notes.observeNotes(query, filter) }
        .collectAsStateWithLifecycle(initialValue = null)
    val pending by container.db.outbox().observeCount().collectAsStateWithLifecycle(initialValue = 0)
    val status by container.sync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var refreshing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val current = (filter as? NoteFilter.Notebook)?.let { f -> notebooks?.firstOrNull { it.notebook.id == f.id } }
    val trash = filter == NoteFilter.Trash
    val canCreate = !trash && current?.canEdit != false

    // Notatnik usunięty albo odebrano dostęp — wracamy do wszystkich notatek
    LaunchedEffect(notebooks, filterKey) {
        if (filter is NoteFilter.Notebook && notebooks != null && current == null && filterKey !in justCreated) filterKey = "all"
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
        drawerContent = {
            NotebookDrawer(
                container = container, notebooks = notebooks.orEmpty(), filterKey = filterKey,
                onSelect = { key ->
                    filterKey = key
                    query = ""
                    scope.launch { drawer.close() }
                },
                onCreate = { scope.launch { drawer.close() }; dialog = "create" },
                onInvites = { scope.launch { drawer.close() }; dialog = "invites" },
                onTheme = { scope.launch { drawer.close() }; dialog = "theme" },
                onSignOut = { scope.launch { container.signOut() } },
            )
        },
    ) {
        Scaffold(
            topBar = {
                Row(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { scope.launch { drawer.open() } }, modifier = Modifier.padding(start = 4.dp)) {
                        Icon(Icons.Default.Menu, "Notatniki")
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
                    if (trash || (current != null && !current.isInbox)) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Więcej") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (trash) {
                                    DropdownMenuItem(text = { Text("Opróżnij kosz") }, onClick = { menu = false; dialog = "emptyTrash" })
                                } else if (current != null) {
                                    DropdownMenuItem(
                                        text = { Text(if (current.role == Role.OWNER) "Udostępnij…" else "Kto ma dostęp") },
                                        leadingIcon = { Icon(Icons.Outlined.Group, null) },
                                        onClick = { menu = false; dialog = "share" },
                                    )
                                    if (current.canEdit) {
                                        DropdownMenuItem(text = { Text("Zmień nazwę") }, onClick = { menu = false; dialog = "rename" })
                                    }
                                    DropdownMenuItem(
                                        text = { Text(if (current.role == Role.OWNER) "Usuń notatnik" else "Opuść notatnik",
                                            color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; dialog = "delete" },
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.width(8.dp))
                    }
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
                    list.isEmpty() -> EmptyState(searching = query.isNotBlank(), trash = trash)
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), modifier = Modifier.fillMaxSize()) {
                        items(list, key = { it.note.id }) { item ->
                            NoteRow(
                                item = item,
                                trash = trash,
                                onOpen = { openNote(item.note.id, false) },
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
                }
            }
        }
    }

    when (dialog) {
        "create" -> NameDialog("Nowy notatnik", onDismiss = { dialog = null }, onSave = { name ->
            scope.launch {
                val id = container.notes.createNotebook(name)
                justCreated += "nb:$id"
                filterKey = "nb:$id"
            }
        })
        "rename" -> current?.let { nb ->
            NameDialog("Zmień nazwę notatnika", initial = nb.name, onDismiss = { dialog = null },
                onSave = { name -> scope.launch { container.notes.renameNotebook(nb.notebook.id, name) } })
        }
        "share" -> current?.let { ShareDialog(container, it) { dialog = null } }
        "delete" -> current?.let { DeleteNotebookDialog(container, it, onDone = { filterKey = "all" }, onDismiss = { dialog = null }) }
        "invites" -> InvitesDialog(container) { dialog = null }
        "theme" -> ThemeDialog(container.theme) { dialog = null }
        "emptyTrash" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Opróżnić kosz?") },
            text = { Text("Wszystkie notatki z kosza zostaną usunięte na zawsze, na wszystkich urządzeniach.") },
            confirmButton = {
                TextButton(onClick = { dialog = null; scope.launch { container.notes.emptyTrash() } }) {
                    Text("Usuń na zawsze", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Anuluj") } },
        )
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

/** Menu z lewej: wszystkie notatki, notatniki, kosz, zaproszenia (administrator), wylogowanie. */
@Composable
private fun NotebookDrawer(
    container: AppContainer,
    notebooks: List<NotebookItem>,
    filterKey: String,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onInvites: () -> Unit,
    onTheme: () -> Unit,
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
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Notatniki", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            items(notebooks, key = { it.notebook.id }) { nb ->
                NavigationDrawerItem(
                    label = { Text(nb.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    badge = { if (nb.role == Role.VIEWER) Text("tylko czyta", style = MaterialTheme.typography.labelSmall) },
                    selected = filterKey == "nb:${nb.notebook.id}",
                    icon = { Icon(notebookIcon(nb), null) },
                    onClick = { onSelect("nb:${nb.notebook.id}") },
                )
            }
            item {
                NavigationDrawerItem(label = { Text("Nowy notatnik") }, selected = false,
                    icon = { Icon(Icons.Default.Add, null) }, onClick = onCreate)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                NavigationDrawerItem(label = { Text("Kosz") }, selected = filterKey == "trash",
                    icon = { Icon(Icons.Outlined.Delete, null) }, onClick = { onSelect("trash") })
                if (session?.role == "admin") {
                    NavigationDrawerItem(label = { Text("Zaproszenia") }, selected = false,
                        icon = { Icon(Icons.Outlined.MailOutline, null) }, onClick = onInvites)
                }
                NavigationDrawerItem(label = { Text("Motyw") }, selected = false,
                    icon = { Icon(Icons.Outlined.Palette, null) }, onClick = onTheme)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteRow(
    item: NoteListItem, trash: Boolean, onOpen: () -> Unit, onTogglePin: () -> Unit, onTrash: () -> Unit,
    onRestore: () -> Unit, onDeleteForever: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.note.pinned) {
                    Icon(Icons.Default.PushPin, contentDescription = "Przypięta", modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    item.heading?.takeIf { it.isNotBlank() } ?: when {
                        item.images == 1 -> "Zdjęcie"
                        item.images > 1 -> "Zdjęcia (${item.images})"
                        item.files == 1 -> "Plik"
                        item.files > 1 -> "Pliki (${item.files})"
                        else -> "Nowa notatka"
                    },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text(friendlyDate(if (trash) item.note.trashedAt ?: item.note.editedAt else item.note.editedAt),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item.notebookName?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            item.snippet?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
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
                DropdownMenuItem(text = { Text("Przenieś do kosza") }, onClick = { menu = false; onTrash() })
            }
        }
    }
}

@Composable
private fun EmptyState(searching: Boolean, trash: Boolean) {
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        item {
            Text(
                when {
                    searching -> "Nic nie znaleziono"
                    trash -> "Kosz jest pusty.\nNotatki trafiają tu po usunięciu i znikają po 30 dniach."
                    else -> "Brak notatek.\nDotknij +, żeby zapisać pierwszą myśl."
                },
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp),
            )
        }
    }
}
