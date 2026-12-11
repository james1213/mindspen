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

/** Ekran główny: wyszukiwanie, lista notatek, „+”. Nic więcej — porządkowanie jest w menu notatki. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(container: AppContainer, openNote: (id: String, isNew: Boolean) -> Unit) {
    var query by remember { mutableStateOf("") }
    val notes by remember(query) { container.notes.observeNotes(query) }.collectAsStateWithLifecycle(initialValue = null)
    val pending by container.db.outbox().observeCount().collectAsStateWithLifecycle(initialValue = 0)
    val status by container.sync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var refreshing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(refreshing) {
        if (refreshing) {
            container.scheduler.syncNow()
            delay(800)
            refreshing = false
        }
    }

    Scaffold(
        topBar = {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Szukaj w notatkach") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Wyczyść") }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                SyncIcon(status, pending)
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Więcej") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Wyloguj (${container.session.current()?.email ?: ""})") },
                            onClick = {
                                menu = false
                                scope.launch { container.signOut() }
                            },
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                scope.launch { openNote(container.notes.createNote(), true) }
            }) { Icon(Icons.Default.Add, contentDescription = "Nowa notatka") }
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
                list.isEmpty() -> EmptyState(searching = query.isNotBlank())
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), modifier = Modifier.fillMaxSize()) {
                    items(list, key = { it.note.id }) { item ->
                        NoteRow(
                            item = item,
                            onOpen = { openNote(item.note.id, false) },
                            onTogglePin = { scope.launch { container.notes.setPinned(item.note.id, !item.note.pinned) } },
                            onTrash = {
                                scope.launch {
                                    container.notes.moveToTrash(item.note.id)
                                    val r = snackbar.showSnackbar("Przeniesiono do kosza", actionLabel = "Cofnij")
                                    if (r == SnackbarResult.ActionPerformed) container.notes.restoreFromTrash(item.note.id)
                                }
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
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
private fun NoteRow(item: NoteListItem, onOpen: () -> Unit, onTogglePin: () -> Unit, onTrash: () -> Unit) {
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
                    item.title?.takeIf { it.isNotBlank() } ?: when {
                        item.images == 1 -> "Zdjęcie"
                        item.images > 1 -> "Zdjęcia (${item.images})"
                        item.files == 1 -> "Plik"
                        item.files > 1 -> "Pliki (${item.files})"
                        else -> "Nowa notatka"
                    },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text(friendlyDate(item.note.editedAt), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item.snippet?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (item.note.pinned) "Odepnij" else "Przypnij") },
                onClick = { menu = false; onTogglePin() })
            DropdownMenuItem(text = { Text("Przenieś do kosza") }, onClick = { menu = false; onTrash() })
        }
    }
}

@Composable
private fun EmptyState(searching: Boolean) {
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        item {
            Text(
                if (searching) "Nic nie znaleziono" else "Brak notatek.\nDotknij +, żeby zapisać pierwszą myśl.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp),
            )
        }
    }
}
