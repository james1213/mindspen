package app.mindspen.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.mindspen.android.AppContainer
import app.mindspen.android.api.ApiException
import app.mindspen.android.api.InviteDto
import app.mindspen.android.api.MemberDto
import app.mindspen.android.core.plural
import app.mindspen.android.data.NoteAccess
import app.mindspen.android.data.NoteRecord
import app.mindspen.android.data.NotebookItem
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.data.Role
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ROLE_LABEL = mapOf("owner" to "właściciel", "editor" to "może edytować", "viewer" to "tylko czyta")

fun notebookIcon(item: NotebookItem): ImageVector = when {
    item.isInbox -> Icons.Outlined.Inbox
    else -> Icons.Outlined.Folder
}

/** Ikona udostępnienia — ta sama przy notatnikach i notatkach. [label] czyta czytnik ekranu: komu albo przez kogo. */
@Composable
fun SharedBadge(label: String, modifier: Modifier = Modifier, size: Dp = 16.dp) =
    Icon(Icons.Outlined.Group, label, modifier.size(size), tint = MaterialTheme.colorScheme.primary)

fun describeSharing(sharedWith: String?, sharedBy: String?): String? =
    sharedBy?.let { "Udostępnia: $it" } ?: sharedWith?.let { "Udostępniona: $it" }

private fun message(e: Throwable, notFound: String = "Nie znaleziono."): String = when {
    e is ApiException && e.status == 404 -> notFound
    e is ApiException && e.code == "member_exists" -> "Ta osoba ma już dostęp."
    e is ApiException && e.status == 403 -> "Nie masz do tego uprawnień."
    e is ApiException && e.code == "validation_failed" -> "Sprawdź wpisany adres e-mail."
    e is ApiException -> e.message ?: "Błąd serwera"
    else -> "Brak połączenia z serwerem. Spróbuj ponownie."
}

/** Nowy notatnik albo zmiana nazwy. */
@Composable
fun NameDialog(title: String, initial: String = "", onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, singleLine = true,
                placeholder = { Text("np. Zakupy, Dom, Przepisy") }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()); onDismiss() }) { Text("Zapisz") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/** Co stanie się z notatkami z usuwanych notatników. */
private fun notesFate(from: String, count: Int, trashNotes: Boolean): String =
    if (trashNotes) "Notatki z $from ($count) trafią do kosza. Przez ${NotesRepository.TRASH_DAYS} dni można je przywrócić. "
    else "Notatki z $from ($count) zostaną przeniesione do Skrzynki. "

/** Pole wyboru, w którym działa dotknięcie całego wiersza. */
@Composable
private fun CheckRow(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = SemanticsRole.Checkbox, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        content()
    }
}

/** Usunięcie kilku własnych notatników naraz: wybór z listy i jedno potwierdzenie. */
@Composable
fun DeleteNotebooksDialog(
    container: AppContainer, items: List<NotebookItem>, onDone: (List<String>) -> Unit, onSending: (Sending) -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val all = remember { items } // lista z chwili otwarcia: usuwane notatniki nie znikają spod palca
    var counts by remember { mutableStateOf<Map<String, Int>?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var trashNotes by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { counts = container.notes.notebookNoteCounts() }
    val picked = all.filter { it.notebook.id in chosen }
    val notes = picked.sumOf { counts?.get(it.notebook.id) ?: 0 }
    val everything = picked.size == all.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Usuń kilka notatników") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Zaznaczono ${picked.size} z ${all.size}", Modifier.weight(1f))
                    TextButton(enabled = !working, onClick = { chosen = if (everything) emptySet() else all.map { it.notebook.id }.toSet() }) {
                        Text(if (everything) "Odznacz" else "Zaznacz wszystkie")
                    }
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(all, key = { it.notebook.id }) { nb ->
                        val id = nb.notebook.id
                        CheckRow(id in chosen, enabled = !working, onChange = { on -> chosen = if (on) chosen + id else chosen - id }) {
                            Column {
                                Text(nb.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    (if (nb.shared) "udostępniony · " else "") +
                                        (counts?.let { plural(it[id] ?: 0, "notatka", "notatki", "notatek") } ?: ""),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
                CheckRow(trashNotes, enabled = !working, onChange = { trashNotes = it }) { Text("Usuń też notatki") }
                if (picked.isNotEmpty()) {
                    Text(
                        (if (notes > 0) notesFate("zaznaczonych notatników", notes, trashNotes) else "W zaznaczonych notatnikach nie ma notatek. ") +
                            (if (picked.any { it.shared }) "Udostępnione notatniki znikną u wszystkich osób, które mają do nich dostęp." else ""),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !working && picked.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = {
                    working = true
                    val ids = picked.map { it.notebook.id }
                    scope.launch {
                        runToEnd(container) { container.notes.deleteNotebooks(ids, trashNotes) }
                        if (worthShowingProgress(container)) {
                            onSending(Sending("Usuwanie notatników",
                                "Notatki są już w ${if (trashNotes) "koszu" else "Skrzynce"}. Zapisuję zmiany na serwerze…"))
                        }
                        onDone(ids)
                        onDismiss()
                    }
                },
            ) {
                Text(when {
                    working -> "Usuwam…"
                    picked.isEmpty() -> "Usuń"
                    else -> "Usuń ${plural(picked.size, "notatnik", "notatniki", "notatników")}"
                })
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/** Usunięcie notatnika (właściciel) albo opuszczenie cudzego. */
@Composable
fun DeleteNotebookDialog(
    container: AppContainer, item: NotebookItem, onDone: () -> Unit, onSending: (Sending) -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val owner = item.role == Role.OWNER
    var count by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var trashNotes by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(item) { count = container.notes.notebookNoteCounts()[item.notebook.id] ?: 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (owner) "Usunąć notatnik „${item.name}”?" else "Opuścić notatnik „${item.name}”?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (owner) {
                        when {
                            count == null -> ""
                            count == 0 -> "Notatnik jest pusty. "
                            else -> notesFate("tego notatnika", count!!, trashNotes)
                        } +
                            (if (item.shared) "Notatnik zniknie u wszystkich osób, którym go udostępniono." else "")
                    } else {
                        "Przestaniesz widzieć notatki z tego notatnika. Właściciel może udostępnić go ponownie."
                    },
                )
                if (owner && (count ?: 0) > 0) {
                    CheckRow(trashNotes, enabled = !working, onChange = { trashNotes = it }) { Text("Usuń też notatki") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !working,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = {
                    working = true
                    scope.launch {
                        try {
                            if (owner) {
                                runToEnd(container) { container.notes.deleteNotebook(item.notebook.id, trashNotes) }
                                if (worthShowingProgress(container)) {
                                    onSending(Sending("Usuwanie notatnika „${item.name}”",
                                        "Notatki są już w ${if (trashNotes) "koszu" else "Skrzynce"}. Zapisuję zmiany na serwerze…"))
                                }
                            } else {
                                val me = container.session.current()?.userId ?: return@launch
                                container.api.removeMember(item.notebook.id, me)
                                container.scheduler.syncNow() // serwer odebrał dostęp — synchronizacja usunie notatnik
                            }
                            onDone()
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = message(e)
                            working = false
                        }
                    }
                },
            ) { Text(if (working) "Usuwam…" else if (owner) "Usuń notatnik" else "Opuść") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}

/** Udostępnianie notatnika: lista osób, role, dodawanie po adresie e-mail. */
@Composable
fun ShareDialog(container: AppContainer, item: NotebookItem, onDismiss: () -> Unit) {
    val id = item.notebook.id
    val owner = item.role == Role.OWNER
    SharePeopleDialog(
        container, title = "Udostępnij „${item.name}”", owner = owner, synced = item.synced, canTransfer = true, onDismiss = onDismiss,
        missing = "Notatnik nie dotarł jeszcze na serwer — sprawdź połączenie i spróbuj za chwilę.",
        list = { container.api.members(id) }, add = { email, role -> container.api.addMember(id, email, role) },
        change = { userId, role -> container.api.changeMemberRole(id, userId, role) }, remove = { container.api.removeMember(id, it) },
    ) {
        if (!owner) Text("Osoby może dodawać tylko właściciel notatnika.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Udostępnianie jednej notatki. Osoba, której ją udostępniono, widzi tu, kto ma dostęp, i może z niej zrezygnować. */
@Composable
fun ShareNoteDialog(
    container: AppContainer, note: NoteRecord, title: String, access: NoteAccess, notebook: NotebookItem?,
    /** Zrezygnowano z notatki — zniknie z tego konta. */
    onLeft: () -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val id = note.id
    var error by remember { mutableStateOf<String?>(null) }
    SharePeopleDialog(
        container, title = if (access.share) "Udostępnij notatkę „$title”" else "Kto ma dostęp do „$title”", owner = access.share,
        synced = note.version > 0, canTransfer = false, onDismiss = onDismiss,
        missing = "Nie ma tej notatki na serwerze. Sprawdź połączenie i czy serwer jest zaktualizowany, potem spróbuj ponownie.",
        list = { container.api.noteMembers(id) }, add = { email, role -> container.api.addNoteMember(id, email, role) },
        change = { userId, role -> container.api.changeNoteMemberRole(id, userId, role) }, remove = { container.api.removeNoteMember(id, it) },
    ) {
        val hint = when {
            access.share -> "Osoba, którą dodasz, zobaczy tylko tę notatkę, bez reszty notatnika. Nie może jej przenieść ani usunąć."
            !access.sharedWithMe -> "Udostępniać może tylko właściciel notatnika."
            else -> null
        }
        if (notebook?.shared == true) {
            Text("Notatkę widzą też wszyscy, którym udostępniono notatnik „${notebook.name}”.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        hint?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (access.sharedWithMe) {
            TextButton(onClick = {
                val me = container.session.current()?.userId ?: return@TextButton
                scope.launch {
                    try {
                        container.api.removeNoteMember(id, me)
                        container.scheduler.syncNow() // serwer odebrał dostęp — synchronizacja usunie notatkę z telefonu
                        onLeft()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = message(e)
                    }
                }
            }) { Text("Usuń z moich notatek", color = MaterialTheme.colorScheme.error) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** Lista osób z dostępem i formularz dodawania — wspólne dla notatnika i notatki. */
@Composable
private fun SharePeopleDialog(
    container: AppContainer, title: String,
    /** Czy wolno mi zarządzać dostępem. */
    owner: Boolean,
    synced: Boolean, canTransfer: Boolean,
    /** Komunikat, gdy serwer tego nie zna. */
    missing: String,
    list: suspend () -> List<MemberDto>, add: suspend (email: String, role: String) -> Unit,
    change: suspend (userId: String, role: String) -> Unit, remove: suspend (userId: String) -> Unit,
    onDismiss: () -> Unit, footer: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val admin = container.session.current()?.role == "admin"
    var members by remember { mutableStateOf<List<MemberDto>?>(null) }
    var email by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("editor") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            if (!synced) container.sync.sync() // nowy notatnik albo notatka musi najpierw trafić na serwer
            members = list()
        } catch (e: Exception) {
            error = message(e, missing)
        }
    }
    LaunchedEffect(Unit) { load() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(members.orEmpty(), key = { it.userId }) { m ->
                        MemberRow(m, editable = owner && m.role != "owner", canTransfer = canTransfer) { value ->
                            scope.launch {
                                error = null
                                try {
                                    if (value == "remove") remove(m.userId) else change(m.userId, value)
                                    load()
                                    container.scheduler.syncNow()
                                } catch (e: Exception) {
                                    error = message(e)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
                if (members == null && error == null) Text("Wczytywanie…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (owner) {
                    OutlinedTextField(
                        value = email, onValueChange = { email = it }, singleLine = true,
                        label = { Text("E-mail osoby z kontem w Mind's Pen") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RoleChooser(role, includeAdmin = false) { role = it }
                        Box(Modifier.weight(1f))
                        Button(enabled = !busy && email.isNotBlank(), onClick = {
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    add(email, role)
                                    email = ""
                                    load()
                                    container.scheduler.syncNow()
                                } catch (e: Exception) {
                                    error = message(e, if (admin) {
                                        "Nie ma konta z tym adresem. Najpierw wyślij tej osobie zaproszenie (menu → Zaproszenia)."
                                    } else {
                                        "Nie ma konta z tym adresem. Poproś administratora o zaproszenie dla tej osoby."
                                    })
                                } finally {
                                    busy = false
                                }
                            }
                        }) { Text("Dodaj") }
                    }
                }
                footer()
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } },
    )
}

@Composable
private fun MemberRow(m: MemberDto, editable: Boolean, canTransfer: Boolean, onChange: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(m.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(m.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            TextButton(enabled = editable, onClick = { menu = true }) { Text(ROLE_LABEL[m.role] ?: m.role) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("może edytować") }, onClick = { menu = false; onChange("editor") })
                DropdownMenuItem(text = { Text("tylko czyta") }, onClick = { menu = false; onChange("viewer") })
                if (canTransfer) DropdownMenuItem(text = { Text("przekaż notatnik (zostanie właścicielem)") }, onClick = { menu = false; onChange("owner") })
                DropdownMenuItem(text = { Text("usuń dostęp", color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onChange("remove") })
            }
        }
    }
}

@Composable
private fun RoleChooser(role: String, @Suppress("SameParameterValue") includeAdmin: Boolean, onChange: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menu = true }) { Text(ROLE_LABEL[role] ?: role) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("może edytować") }, onClick = { menu = false; onChange("editor") })
            DropdownMenuItem(text = { Text("tylko czyta") }, onClick = { menu = false; onChange("viewer") })
            if (includeAdmin) Unit
        }
    }
}

/** Zaproszenia (administrator): nowy link, wysłanie przez „Udostępnij”, lista, anulowanie. */
@Composable
fun InvitesDialog(container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var invites by remember { mutableStateOf<List<InviteDto>?>(null) }
    var email by remember { mutableStateOf("") }
    /** Serwer wysyła pocztę — wtedy zwykle wystarczy wpisać adres; link do przekazania zostaje jako drugi sposób. */
    var mail by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var sentTo by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try {
            invites = container.api.invites()
        } catch (e: Exception) {
            error = message(e)
        }
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(Unit) {
        runCatching { container.session.current()?.let { mail = container.api.sendsMail(it.serverUrl) } }
            .onFailure { if (it is CancellationException) throw it }
    }

    fun create(send: Boolean) {
        busy = true
        error = null
        link = null
        sentTo = null
        scope.launch {
            try {
                val created = container.api.createInvite(email, send)
                if (created.invite.mailedAt != null) sentTo = created.invite.email else link = created.url
                email = ""
                load()
                if (send && created.invite.mailedAt == null) error = "Nie udało się wysłać wiadomości. Przekaż link samodzielnie."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zaproszenia") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (mail) "Zaproszona osoba dostanie mailem link do założenia konta."
                    else "Link z zaproszeniem pozwala założyć konto. Wyślij go, np. SMS-em albo w komunikatorze.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = email, onValueChange = { email = it }, singleLine = true,
                    label = { Text(if (mail) "E-mail osoby" else "E-mail (opcjonalnie — tylko na ten adres)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && (!mail || email.isNotBlank()), onClick = { create(send = mail) }) {
                    Text(if (mail) "Wyślij zaproszenie" else "Utwórz link")
                }
                if (mail) {
                    TextButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { create(send = false) }) { Text("Utwórz link do przekazania") }
                }
                sentTo?.let { Text("Zaproszenie wysłane na $it.") }
                link?.let { url ->
                    Text(url, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { shareText(context, "Zaproszenie do Mind's Pen: $url", "Wyślij zaproszenie") }) { Text("Wyślij…") }
                        TextButton(onClick = { copyText(context, url) }) { Text("Kopiuj") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 200.dp)) {
                    items(invites.orEmpty(), key = { it.id }) { inv ->
                        val active = inv.usedAt == null && Instant.parse(inv.expiresAt).isAfter(Instant.now())
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(inv.email ?: "dowolny adres", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(status(inv), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (active) {
                                IconButton(onClick = {
                                    scope.launch {
                                        runCatching { container.api.cancelInvite(inv.id) }.onFailure { error = message(it) }
                                        load()
                                    }
                                }) { Icon(Icons.Default.Close, "Anuluj zaproszenie", Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } },
    )
}

private fun status(inv: InviteDto): String = when {
    inv.usedAt != null -> "wykorzystane"
    Instant.parse(inv.expiresAt).isBefore(Instant.now()) -> "wygasło"
    else -> (if (inv.mailedAt != null) "wysłane, " else "") + "ważne do " + DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("pl-PL"))
        .withZone(ZoneId.systemDefault()).format(Instant.parse(inv.expiresAt))
}

internal fun shareText(context: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}

internal fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link", text))
    Toast.makeText(context, "Skopiowano", Toast.LENGTH_SHORT).show()
}

/** Przeniesienie notatki do innego notatnika (tylko te, w których wolno pisać) albo do nowego ([onCreate] dostaje nazwę). */
@Composable
fun MoveNoteDialog(
    notebooks: List<NotebookItem>, currentId: String?, onMove: (String) -> Unit, onCreate: (String) -> Unit, onDismiss: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        NameDialog("Nowy notatnik dla tej notatki", onSave = onCreate, onDismiss = onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Przenieś do notatnika") },
        text = {
            Column {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(notebooks.filter { it.canEdit && it.notebook.id != currentId }, key = { it.notebook.id }) { nb ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onMove(nb.notebook.id); onDismiss() }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(notebookIcon(nb), null, tint = MaterialTheme.colorScheme.primary)
                            Text(nb.name, modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
                // Poza przewijaną listą — widoczny także przy wielu notatnikach
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary)
                    Text("Nowy notatnik", modifier = Modifier.padding(start = 16.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } },
    )
}
