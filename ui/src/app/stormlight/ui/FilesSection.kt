package app.stormlight.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stormlight.files.Access
import app.stormlight.files.FileNames
import app.stormlight.files.FileRow
import app.stormlight.files.FileServer
import app.stormlight.files.FileSort
import app.stormlight.files.Files
import app.stormlight.files.FilesPage
import app.stormlight.files.FilesState
import app.stormlight.files.ServerField
import app.stormlight.files.ServerForm
import app.stormlight.files.ServerKind
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** The viewer's own files: where they are, folders of them, and the servers they are on. */
@Composable
internal fun FilesSection(files: Files, inRoom: Boolean) {
  val state by files.state.collectAsState()
  val form = state.form
  when (val page = state.page) {
    is FilesPage.Folder -> FolderPage(page, state, files)
    is FilesPage.Form -> if (form != null) FormPage(form, files)
    is FilesPage.Start -> StartPage(state, files, inRoom)
  }
}

private val Wide = Modifier.widthIn(max = 720.dp)

@Composable private fun edge() = if (LocalNarrow.current) 16.dp else 32.dp

// ---- Where to look ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartPage(state: FilesState, files: Files, inRoom: Boolean) {
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(edge(), 24.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Label("Files", size = 30, weight = FontWeight.Bold)
    if (inRoom) {
      Label(
          "You're in a room. These files play only for you: the others see that nothing is on, and aren't told what it is.",
          Wide.padding(bottom = 6.dp), color = Palette.Bulb, lines = 3)
    }
    state.error?.let { Label(it, Wide, color = Palette.Alert, lines = 4) }

    Heading(files.deviceLabel)
    if (state.access != Access.Full) AskAccess(state.access, files)
    if (state.access != Access.None) {
      // Side by side: a PC can have a dozen drives, and the network is to be seen under them.
      FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        state.roots.forEach { root ->
          Pill(root.name, icon = if (root.removable) Icons.Default.Usb else Icons.Default.Storage) { files.openRoot(root) }
        }
      }
    }

    Heading("On your network")
    state.servers.forEach { server ->
      key(server.id) {
        PlaceRow(server.title, about(server), Icons.Default.Dns, "Edit", { files.edit(server) }) { files.openServer(server) }
      }
    }
    state.found?.forEach { found ->
      PlaceRow(found.name, "Found: ${found.kind.label}, ${host(found.address)}", Icons.Default.Search, "Add", { files.add(found) }) { files.add(found) }
    }
    if (state.found?.isEmpty() == true) {
      Label(
          if (state.servers.isEmpty()) "Nothing was found. Check that the device is switched on and sharing, or add it by its address."
          else "Nothing new was found. You can still add a server by its address.",
          Wide, color = Palette.Muted, lines = 3)
    }
    Row(
        Modifier.padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (state.finding) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        Label("Looking for shares and media servers…", color = Palette.Muted)
      } else {
        Pill("Find on my network", icon = Icons.Default.Search, selected = state.servers.isEmpty()) { files.find() }
      }
    }
    Label("Or add one by its address:", Modifier.padding(top = 10.dp), color = Palette.Muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      ServerKind.entries.forEach { kind -> Pill(kind.label) { files.add(kind) } }
    }
  }
}

@Composable
private fun Heading(text: String) = Label(text, Modifier.padding(start = 4.dp, top = 12.dp), size = 14, color = Palette.Muted)

/** Why Android has to be asked, before it asks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskAccess(access: Access, files: Files) {
  // The answer is given on a page of Android's, which doesn't say when it is done.
  LaunchedEffect(Unit) {
    while (true) {
      delay(1_000)
      files.checkAccess()
    }
  }
  Column(
      Wide.fillMaxWidth().clip(CardShape).background(Palette.Raised).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Label(
        if (access == Access.None) "StormLight needs your permission to see the videos and photos stored here"
        else "Only videos and photos can be seen now",
        size = 18, weight = FontWeight.Medium, lines = 2)
    Label(
        (if (access == Access.None) "Android offers two kinds. " else "") +
            "“All files” lets StormLight find subtitles beside a video and open USB drives. Android opens a settings " +
            "page for it: switch StormLight on there, then come back. " +
            (if (access == Access.None) "“Only videos and photos” leaves out subtitle files. " else "") +
            "Either way StormLight only reads: it never changes or deletes a file, and sends none anywhere.",
        color = Palette.Muted, lines = 16)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Pill("Allow all files", selected = true) { files.askAccess(videosOnly = false) }
      if (access == Access.None) Pill("Only videos and photos") { files.askAccess(videosOnly = true) }
    }
  }
}

@Composable
private fun PlaceRow(
    title: String,
    about: String?,
    icon: ImageVector,
    button: String? = null,
    onButton: () -> Unit = {},
    onClick: () -> Unit,
) {
  Row(
      Wide.fillMaxWidth()
          .clip(CardShape)
          .background(Palette.Raised)
          .clickable(onClick = onClick)
          .heightIn(min = 60.dp)
          .padding(horizontal = 16.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Icon(icon, null, Modifier.size(26.dp), tint = Palette.Bulb)
    Column(Modifier.weight(1f)) {
      Label(title, size = 18, weight = FontWeight.Medium)
      if (about != null) Label(about, size = 14, color = Palette.Muted)
    }
    if (button != null) Pill(button, onClick = onButton)
  }
}

private fun about(server: FileServer) =
    listOf(server.kind.label, host(server.address).takeIf { it != server.title }, if (server.kind.signsIn && server.user.isBlank()) "guest" else null)
        .filterNotNull().joinToString(", ")

/** An address without the parts only a program needs. */
private fun host(address: String) = address.substringAfter("://").trimStart('\\', '/').substringBefore('/').substringBefore('\\')

// ---- A folder ----

@Composable
private fun FolderPage(page: FilesPage.Folder, state: FilesState, files: Files) {
  val narrow = LocalNarrow.current
  Column(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxWidth().padding(if (narrow) 8.dp else 20.dp, 14.dp, if (narrow) 8.dp else 28.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", size = 48.dp) { files.back() }
      Label(page.title, Modifier.weight(1f), size = if (narrow) 20 else 26, weight = FontWeight.SemiBold)
      if (!narrow) Sorts(state, files)
      RoundButton(Icons.Default.Refresh, "Read the folder again", size = 48.dp) { files.refresh() }
    }
    if (narrow) {
      Row(
          Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Sorts(state, files)
      }
    }
    val error = state.error
    if (error != null) {
      Column(Modifier.padding(edge(), 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Label(error, Wide, size = 18, color = Palette.Alert, lines = 5)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Pill("Try again", selected = true) { files.refresh() }
          state.servers.find { it.id == page.server }?.let { server -> Pill("Edit", icon = Icons.Default.Edit) { files.edit(server) } }
        }
      }
    }
    when {
      state.rows.isNotEmpty() ->
          // A new list for each folder, so one opened after a long one starts at its top.
          key(page) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(if (narrow) 8.dp else 24.dp, 4.dp, if (narrow) 8.dp else 24.dp, 24.dp),
            ) {
              items(state.rows, key = { it.entry.path }) { row -> EntryRow(row, files) }
            }
          }
      state.loading ->
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
      error == null ->
          Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) {
            Label("There are no videos, photos or folders in here.", size = 18, color = Palette.Muted, lines = 2)
          }
    }
  }
}

@Composable
private fun Sorts(state: FilesState, files: Files) =
    FileSort.entries.forEach { sort -> Pill(sort.label, selected = state.sort == sort) { files.setSort(sort) } }

@Composable
private fun EntryRow(row: FileRow, files: Files) {
  val entry = row.entry
  Row(
      Modifier.fillMaxWidth()
          .clip(CardShape)
          .clickable { if (entry.folder) files.openFolder(entry) else files.play(entry) }
          .heightIn(min = 60.dp)
          .padding(horizontal = 14.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Icon(
        if (entry.folder) Icons.Default.Folder else if (FileNames.isImage(entry.name)) Icons.Default.Image else Icons.Default.Movie, null, Modifier.size(28.dp),
        tint = if (entry.folder) Palette.Bulb else Palette.Muted)
    Column(Modifier.weight(1f)) {
      Label(entry.name, size = 18, weight = FontWeight.Medium, lines = 2)
      if (!entry.folder) {
        val facts =
            listOfNotNull(
                if (row.positionMs > 0) "Resume at ${clock(row.positionMs)}" else null,
                if (row.durationMs > 0) runtime(row.durationMs) else null,
                if (entry.size > 0) size(entry.size) else null,
                if (entry.modified > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.modified)) else null,
            )
        Label(facts.joinToString("   "), size = 14, color = Palette.Muted)
        if (row.progress > 0f) {
          Box(Modifier.padding(top = 4.dp).widthIn(max = 260.dp).fillMaxWidth().height(4.dp).background(Palette.Raised2)) {
            Box(Modifier.fillMaxWidth(row.progress).fillMaxHeight().background(Palette.Bulb))
          }
        }
      }
    }
    if (row.watched) Icon(Icons.Default.Check, "Watched", Modifier.size(24.dp), tint = Palette.Bulb)
    if (row.positionMs > 0) {
      if (LocalNarrow.current) RoundButton(Icons.Default.Replay, "Start over", size = 48.dp) { files.play(entry, fromStart = true) }
      else Pill("Start over", icon = Icons.Default.Replay) { files.play(entry, fromStart = true) }
    }
  }
}

private fun size(bytes: Long) =
    when {
      bytes >= 1_000_000_000 -> "${bytes / 100_000_000 / 10.0} GB"
      bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
      else -> "${(bytes / 1_000).coerceAtLeast(1)} KB"
    }

// ---- Adding and changing a server ----

@Composable
private fun FormPage(form: ServerForm, files: Files) {
  val server = form.server
  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (LocalNarrow.current) 16.dp else 24.dp, 14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", size = 48.dp) { files.back() }
      Column {
        Label(if (form.fresh) "Add: ${server.kind.label}" else server.title, size = 24, weight = FontWeight.SemiBold, lines = 2)
        Label(server.kind.about, size = 14, color = Palette.Muted)
      }
    }
    form.fields.forEach { field -> FormField(field, form, files) }
    val open = if (server.kind == ServerKind.Dav) !server.address.trim().startsWith("https://", ignoreCase = true) else server.kind == ServerKind.Ftp
    if (open && server.user.isNotBlank()) {
      Label(
          if (server.kind == ServerKind.Ftp) "FTP sends your password unprotected. Use it on your own network only."
          else "Without https:// your password is sent unprotected. Use it on your own network only.",
          Wide, size = 15, color = Palette.Muted, lines = 2)
    }
    form.error?.let { Label(it, Wide, color = Palette.Alert, lines = 4) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (form.busy) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        Label("Connecting…", color = Palette.Muted)
      } else {
        Pill(if (form.fresh) "Connect" else "Save", selected = true) { files.saveForm() }
        // For one that is only switched off now.
        if (form.error != null && server.address.isNotBlank()) Pill("Save anyway") { files.saveForm(anyway = true) }
        if (server.kind.signsIn) {
          Pill(if (form.showPassword) "Hide password" else "Show password") { files.showPassword(!form.showPassword) }
        }
        if (!form.fresh) {
          var sure by remember { mutableStateOf(false) }
          Pill(if (sure) "Press again to remove" else "Remove") { if (sure) files.remove(server) else sure = true }
        }
      }
    }
  }
}

@Composable
private fun FormField(field: ServerField, form: ServerForm, files: Files) {
  val value = form.value(field)
  val hidden = field == ServerField.Password && !form.showPassword
  val hint =
      when (field) {
        ServerField.Address -> form.server.kind.hint
        ServerField.Folder -> if (form.server.kind == ServerKind.Smb) "Leave empty to see them all" else "Leave empty to start at the top"
        else -> ""
      }
  if (!LocalPointerKeyboard.current) {
    OutlinedTextField(
        value = value,
        onValueChange = { files.set(field, it) },
        modifier = Wide.fillMaxWidth().onFocusChanged { if (it.isFocused) files.pick(field) },
        label = { Text(field.label) },
        placeholder = { Text(hint) },
        textStyle = TextStyle(fontSize = 18.sp, color = Palette.Text),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        // (so that a phone's keyboard doesn't learn a password, or put a capital in an address)
        keyboardOptions = KeyboardOptions(
            keyboardType = if (field == ServerField.Password) KeyboardType.Password else if (field == ServerField.Address) KeyboardType.Uri else KeyboardType.Text,
            autoCorrectEnabled = false),
        singleLine = true,
    )
    return
  }
  // Typed on the menu's own keys (or a PC's keyboard), so the box only shows what is typed and which one it goes in.
  val chosen = form.field == field
  Row(
      Wide.fillMaxWidth()
          .clip(CardShape)
          .background(Palette.Raised)
          .border(2.dp, if (chosen) Palette.Bulb else Color.Transparent, CardShape)
          .clickable { files.pick(field) }
          .heightIn(min = 48.dp)
          .padding(horizontal = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Label(field.label, Modifier.width(250.dp), color = Palette.Muted)
    val shown = if (hidden) "•".repeat(value.length) else value
    // The end is what matters while typing, so a long one loses its start.
    val tail = if (chosen && shown.length > 36) "…" + shown.takeLast(36) else shown
    Label(
        if (chosen) "$tail|" else tail.ifEmpty { hint }, Modifier.weight(1f), size = 18,
        color = if (value.isEmpty() && !chosen) Palette.Muted else Palette.Text)
    if (chosen && value.isEmpty() && hint.isNotEmpty()) Label("e.g. $hint".takeIf { field == ServerField.Address } ?: hint, size = 14, color = Palette.Muted)
  }
}
