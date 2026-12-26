package app.stormlight.files

import app.stormlight.AppModel
import app.stormlight.Outside
import app.stormlight.Photo
import app.stormlight.Store
import app.stormlight.cinema.VideoFormats
import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where in the Files part of the menu the viewer is. */
sealed interface FilesPage {
  /** This device's places, the saved servers, and adding another. */
  data object Start : FilesPage

  /** A folder: [server] null for this device. */
  data class Folder(val server: String?, val path: String, val title: String) : FilesPage

  /** Adding a server, or changing one. */
  data object Form : FilesPage
}

enum class FileSort(val label: String) {
  Name("A to Z"),
  Newest("Newest"),
}

enum class ServerField(val label: String) {
  Address("Address"),
  Folder("Share or folder (optional)"),
  User("Name (leave empty for guest)"),
  Password("Password"),
  Name("What to call it (optional)"),
}

/** A server being added or changed, and which box is being typed in. */
data class ServerForm(
    val server: FileServer,
    val fresh: Boolean,
    val field: ServerField = ServerField.Address,
    val showPassword: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
) {
  val fields
    get() =
        ServerField.entries.filter {
          when (it) {
            ServerField.User, ServerField.Password -> server.kind.signsIn
            ServerField.Folder -> server.kind == ServerKind.Smb || server.kind == ServerKind.Ftp
            else -> true
          }
        }

  fun value(field: ServerField) =
      when (field) {
        ServerField.Address -> server.address
        ServerField.Folder -> server.folder
        ServerField.User -> server.user
        ServerField.Password -> server.password
        ServerField.Name -> server.name
      }

  override fun toString() = "ServerForm($server, $field, busy=$busy, error=$error)"
}

/** A row of a folder: a folder in it, or a video and how far the viewer got. */
data class FileRow(val entry: Entry, val positionMs: Long = 0, val durationMs: Long = 0, val watched: Boolean = false) {
  val progress
    get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

data class FilesState(
    /** True while Files is what the menu shows. */
    val shown: Boolean = false,
    val page: FilesPage = FilesPage.Start,
    val access: Access = Access.Full,
    val roots: List<LocalRoot> = emptyList(),
    val servers: List<FileServer> = emptyList(),
    val rows: List<FileRow> = emptyList(),
    val sort: FileSort = FileSort.Name,
    val loading: Boolean = false,
    val error: String? = null,
    val finding: Boolean = false,
    /** What the last look round the network found that isn't saved; null before one. */
    val found: List<FoundServer>? = null,
    val form: ServerForm? = null,
)

/** How far the viewer got in a file. */
@Serializable
private data class FilePlace(val at: Long = 0, val of: Long = 0, val seen: Boolean = false)

/**
 * The viewer's own files in the menu: this device's storage, network shares and media servers, without Plex.
 * Runs on the main thread, as [AppModel] does, and does its waiting on [io]. Files are only ever read.
 */
class Files(
    private val scope: CoroutineScope,
    private val model: AppModel,
    private val store: Store,
    private val local: LocalFiles,
    private val finder: FindServers = FindServers(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val connect: (FileServer) -> FileSource = ::sourceFor,
) : Outside {
  private val _state =
      MutableStateFlow(
          FilesState(
              servers = FileServer.read(model.mine.get(KEY_SERVERS)),
              sort = FileSort.entries.find { it.name == store.get(KEY_SORT) } ?: FileSort.Name))
  val state: StateFlow<FilesState> = _state.asStateFlow()

  val deviceLabel
    get() = local.label

  private val gate = FileGate()
  private val here = LocalSource()
  private val sources = HashMap<String, FileSource>()
  private val back = ArrayDeque<FilesPage>()
  private var job: Job? = null
  private var findJob: Job? = null
  private var playJob: Job? = null

  /** Everything in the open folder, subtitles too, for finding what goes with a video. */
  private var listed: List<Entry> = emptyList()

  /** Oldest first, so that the ones not watched for longest are forgotten when there are too many. */
  private val places: LinkedHashMap<String, FilePlace> = savedPlaces()

  private fun savedPlaces() =
      model.mine.get(KEY_PLACES)
          ?.let { runCatching { Json.decodeFromString<LinkedHashMap<String, FilePlace>>(it) }.getOrNull() }
          ?: LinkedHashMap()

  /** Whose servers and places these are ([AppModel.person]). */
  private var person = model.person

  /** What plays: its source, folder and the videos of that folder in the order they were listed. */
  private class Playing(val server: String?, val folder: String, val video: Entry, val videos: List<Entry>, val beside: List<Entry>)

  private var playing: Playing? = null

  init {
    model.onClearHistory {
      places.clear()
      model.mine.set(KEY_PLACES, null)
      sortAgain()
    }
    model.onPersonChange { if (model.person != person) changePerson() }
  }

  /**
   * Someone else is watching. The servers saved here (and their passwords) and how far each video was watched are
   * the last person's, and may be more than this one is allowed: each has their own.
   */
  private fun changePerson() {
    person = model.person
    listOf(job, findJob, playJob).forEach { it?.cancel() }
    playing = null
    listed = emptyList()
    back.clear()
    places.clear()
    places.putAll(savedPlaces())
    val open = synchronized(sources) { sources.values.toList().also { sources.clear() } }
    scope.launch(io) { open.forEach { runCatching { it.close() } } }
    _state.update {
      FilesState(shown = it.shown, servers = FileServer.read(model.mine.get(KEY_SERVERS)), sort = it.sort)
    }
    if (_state.value.shown) refresh()
  }

  // ---- Looking round ----

  /** The viewer opened Files in the menu. Shows the page they left, with a fresh list. */
  fun open() {
    _state.update { it.copy(shown = true) }
    refresh()
  }

  /** They went elsewhere in the menu. */
  fun leave() = _state.update { it.copy(shown = false) }

  /** Reads the open page again. */
  fun refresh() {
    when (val page = _state.value.page) {
      is FilesPage.Start -> loadStart()
      is FilesPage.Folder -> loadFolder(page)
      is FilesPage.Form -> Unit
    }
  }

  private fun loadStart() {
    job?.cancel()
    _state.update { it.copy(access = local.access, loading = false, error = null) }
    job = scope.launch {
      val roots = withContext(io) { runCatching { local.roots() }.getOrDefault(emptyList()) }
      _state.update { it.copy(roots = roots) }
    }
  }

  private fun go(page: FilesPage) {
    back.addLast(_state.value.page)
    show(page)
  }

  private fun show(page: FilesPage) {
    job?.cancel()
    listed = emptyList()
    _state.update { it.copy(page = page, rows = emptyList(), loading = false, error = null, form = if (page is FilesPage.Form) it.form else null) }
    refresh()
  }

  fun openRoot(root: LocalRoot) = go(FilesPage.Folder(null, root.path, root.name))

  fun openServer(server: FileServer) = go(FilesPage.Folder(server.id, "", server.title))

  fun openFolder(entry: Entry) {
    val page = _state.value.page as? FilesPage.Folder ?: return
    go(FilesPage.Folder(page.server, entry.path, entry.name))
  }

  /** Back a page, if Files is what the menu shows and there is one: false leaves the button to others. */
  fun back(): Boolean {
    if (!_state.value.shown || _state.value.page is FilesPage.Start) return false
    show(back.removeLastOrNull() ?: FilesPage.Start)
    return true
  }

  /** Straight back to the first page. */
  fun home() {
    back.clear()
    show(FilesPage.Start)
  }

  private fun loadFolder(page: FilesPage.Folder) {
    job?.cancel()
    _state.update { it.copy(loading = true, error = null) }
    job = scope.launch {
      try {
        val entries = withContext(io) { source(page.server).list(page.path) }
        val sort = _state.value.sort
        val rows = withContext(io) { rows(entries, sort) { place(page.server, it) } }
        listed = entries
        _state.update { it.copy(rows = rows, loading = false) }
      } catch (e: IOException) {
        _state.update { it.copy(loading = false, error = (e as? FileException)?.message ?: "That folder couldn't be read.") }
      }
    }
  }

  fun setSort(sort: FileSort) {
    store.set(KEY_SORT, sort.name)
    _state.update { it.copy(sort = sort) }
    sortAgain()
  }

  /** Puts the rows in order again, with where the viewer has got to in each. */
  private fun sortAgain() {
    val page = _state.value.page as? FilesPage.Folder ?: return
    val entries = listed
    if (entries.isEmpty()) return
    val sort = _state.value.sort
    scope.launch {
      val rows = withContext(io) { rows(entries, sort) { place(page.server, it) } }
      if (listed === entries) _state.update { it.copy(rows = rows) }
    }
  }

  private fun source(server: String?): FileSource {
    if (server == null) return here
    val saved = _state.value.servers.find { it.id == server } ?: throw FileException("That server isn't saved any more.")
    return synchronized(sources) { sources.getOrPut(server) { connect(saved) } }
  }

  private fun drop(server: String) {
    val old = synchronized(sources) { sources.remove(server) } ?: return
    scope.launch(io) { runCatching { old.close() } }
  }

  // ---- What this device lets the app read ----

  fun askAccess(videosOnly: Boolean) = local.ask(videosOnly)

  /** The viewer may have answered by now: looks again, and shows what they let in. */
  fun checkAccess() {
    if (_state.value.access != local.access) refresh()
  }

  // ---- Servers ----

  fun find() {
    if (_state.value.finding) return
    _state.update { it.copy(finding = true, found = null) }
    findJob = scope.launch {
      val found = runCatching { finder.look() }.getOrDefault(emptyList())
      _state.update { now ->
        val saved = now.servers.map { it.kind to it.address }
        now.copy(finding = false, found = found.filter { (it.kind to it.address) !in saved })
      }
    }
  }

  fun add(kind: ServerKind) {
    val server = FileServer(kind = kind)
    openForm(ServerForm(server, fresh = true))
  }

  /** Adds what a look round found: a media server as it is, and a share once the viewer says who they are. */
  fun add(found: FoundServer) {
    val server = FileServer(kind = found.kind, name = found.name, address = found.address)
    if (found.kind.signsIn) openForm(ServerForm(server, fresh = true, field = ServerField.User))
    else {
      keep(server)
      openServer(server)
    }
  }

  fun edit(server: FileServer) = openForm(ServerForm(server, fresh = false))

  private fun openForm(form: ServerForm) {
    _state.update { it.copy(form = form) }
    go(FilesPage.Form)
  }

  fun remove(server: FileServer) {
    drop(server.id)
    // Its places go with it.
    places.keys.removeAll { it.startsWith("${server.id}/") }
    model.mine.set(KEY_PLACES, Json.encodeToString(places))
    save(_state.value.servers.filter { it.id != server.id })
    home()
  }

  private fun save(servers: List<FileServer>) {
    model.mine.set(KEY_SERVERS, FileServer.write(servers).takeIf { servers.isNotEmpty() })
    _state.update { it.copy(servers = servers) }
  }

  private fun keep(server: FileServer) {
    val servers = _state.value.servers
    drop(server.id)
    save(if (servers.any { it.id == server.id }) servers.map { if (it.id == server.id) server else it } else servers + server)
    _state.update { now -> now.copy(found = now.found?.filter { it.address != server.address }) }
  }

  /** True while a box of the form takes typing. */
  val typing
    get() = _state.value.shown && _state.value.page is FilesPage.Form && _state.value.form?.busy == false

  private fun change(what: (ServerForm) -> ServerForm) = _state.update { it.copy(form = it.form?.let(what)) }

  fun pick(field: ServerField) = change { it.copy(field = field) }

  fun showPassword(on: Boolean) = change { it.copy(showPassword = on) }

  fun set(field: ServerField, text: String) = change { form ->
    val value = text.filter { it >= ' ' }.take(300)
    val server = form.server
    form.copy(
        error = null,
        server =
            when (field) {
              ServerField.Address -> server.copy(address = value)
              ServerField.Folder -> server.copy(folder = value)
              ServerField.User -> server.copy(user = value)
              ServerField.Password -> server.copy(password = value)
              ServerField.Name -> server.copy(name = value)
            })
  }

  fun type(text: String) {
    val form = _state.value.form ?: return
    if (typing) set(form.field, form.value(form.field) + text)
  }

  fun erase() {
    val form = _state.value.form ?: return
    if (typing) set(form.field, form.value(form.field).dropLast(1))
  }

  /** On to the next box (Tab), round to the first after the last. */
  fun nextField() = change { it.copy(field = it.fields[(it.fields.indexOf(it.field) + 1) % it.fields.size]) }

  /** Saves the form's server once it has answered, or [anyway], for one that is switched off now. */
  fun saveForm(anyway: Boolean = false) {
    val form = _state.value.form ?: return
    if (form.busy) return
    // A sign-in typed into the address would show wherever the address does.
    val address = form.server.address.trim().replace(Regex("^([a-zA-Z]+://)?[^/\\\\]*@"), "$1")
    if (address.isEmpty()) return change { it.copy(error = "Type the server's address first.", field = ServerField.Address) }
    val server = form.server.copy(address = address, folder = form.server.folder.trim(), user = form.server.user.trim(), name = form.server.name.trim())
    if (anyway) return kept(server)
    change { it.copy(busy = true, error = null) }
    job?.cancel()
    job = scope.launch {
      val error =
          withContext(io) {
            val source = connect(server)
            try {
              source.list("")
              null
            } catch (e: IOException) {
              (e as? FileException)?.message ?: "That server couldn't be read."
            } finally {
              runCatching { source.close() }
            }
          }
      if (error == null) kept(server) else change { it.copy(busy = false, error = error) }
    }
  }

  private fun kept(server: FileServer) {
    keep(server)
    back.clear()
    back.addLast(FilesPage.Start)
    show(FilesPage.Folder(server.id, "", server.title))
  }

  // ---- Playing ----

  fun play(entry: Entry, fromStart: Boolean = false) {
    val page = _state.value.page as? FilesPage.Folder ?: return
    // What a guest watches is the host's to choose, and the room would close this again at once.
    if (model.roomGuest.value) {
      _state.update { it.copy(error = "Only the host chooses what plays in a room. Leave the room to watch your own files.") }
      return
    }
    if (FileNames.isImage(entry.name)) return showPhotos(page.server, entry)
    // (closing a photo also ends what was being offered to the player, so it goes first)
    if (model.playing.value?.isPhoto == true) model.closePlayer()
    val videos = _state.value.rows.map { it.entry }.filter { !it.folder && FileNames.isVideo(it.name) }
    start(page.server, page.path, entry, videos, listed, fromStart)
  }

  /** The photos of the open folder, in the order they are listed, from [photo]. */
  private fun showPhotos(server: String?, photo: Entry) {
    playJob?.cancel()
    val images = _state.value.rows.map { it.entry }.filter { !it.folder && FileNames.isImage(it.name) }
    val day = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
    val photos =
        images.map { image ->
          Photo(
              key(server, image.path), FileNames.title(image.name),
              if (image.modified > 0) day.format(java.util.Date(image.modified)) else "", VideoFormats.detect(image.name)) {
                withContext(io) {
                  gate.clear()
                  val source = source(server)
                  Photo.Address(image.url ?: if (server == null) image.path else gate.offer(source, image.path, image.name))
                }
              }
        }
    model.photos.open(photos, images.indexOf(photo), reason = { gate.failure }) { gate.clear() }
  }

  private fun start(server: String?, folder: String, video: Entry, videos: List<Entry>, beside: List<Entry>, fromStart: Boolean) {
    playJob?.cancel()
    playJob = scope.launch {
      try {
        val source = source(server)
        val subtitles = withContext(io) { subtitles(source, video, videos, beside) }
        gate.clear()
        // Files on this device are opened by the player itself, and a media server gives its own addresses.
        fun address(entry: Entry) = entry.url ?: if (server == null) entry.path else gate.offer(source, entry.path, entry.name)
        val streams =
            withContext(io) {
              subtitles.mapIndexed { i, file ->
                MediaStream(
                    id = FIRST_BESIDE + i, streamType = MediaStream.SUBTITLE, codec = FileNames.extension(file.name),
                    key = address(file), displayTitle = FileNames.subtitleLabel(file.name, video.name))
              }
            }
        val url = withContext(io) { address(video) }
        val key = key(server, video.path)
        val place = places[key]
        val on = store.get(KEY_SUBTITLES) != "false"
        val item =
            item(server, video).copy(duration = place?.of?.takeIf { it > 0 } ?: video.durationMs)
        val next = videos.getOrNull(videos.indexOfFirst { it.path == video.path } + 1)
        playing = Playing(server, folder, video, videos, beside)
        model.playOutside(
            item, url, emptyMap(), next?.let { item(server, it) },
            startMs = if (fromStart || place == null || place.seen) 0 else place.at,
            format = VideoFormats.detect(video.name),
            subtitles = streams,
            subtitle = streams.firstOrNull().takeIf { on },
            owner = this@Files)
      } catch (e: IOException) {
        _state.update { it.copy(error = (e as? FileException)?.message ?: "That video couldn't be opened.") }
      }
    }
  }

  private fun item(server: String?, video: Entry) =
      MediaItem(
          ratingKey = AppModel.OUTSIDE + "file/" + key(server, video.path),
          // Straight from a camera: the player takes those a little differently (see MpvPlayer.load).
          type = if (video.path.split('/', '\\').any { it.equals("DCIM", ignoreCase = true) }) "clip" else "movie",
          title = FileNames.title(video.name))

  /** The subtitle files for [video]: beside it, or in a folder there called Subs or the like. */
  private fun subtitles(source: FileSource, video: Entry, videos: List<Entry>, beside: List<Entry>): List<Entry> {
    val near = beside.filter { !it.folder && FileNames.isSubtitle(it.name) && FileNames.belongs(it.name, video.name) }
    val inside =
        beside.filter { it.folder && FileNames.isSubtitleFolder(it.name) }.flatMap { folder ->
          try {
            source.list(folder.path).filter { file ->
              !file.folder && FileNames.isSubtitle(file.name) &&
                  // Beside a film on its own they are all its, whatever they are called.
                  (videos.size == 1 || FileNames.belongs(file.name, video.name))
            }
          } catch (_: IOException) {
            emptyList() // The film plays without them.
          }
        }
    return (near.sortedWith(compareBy({ it.name.length }, { it.name })) + inside.sortedWith(compareBy(FileNames.natural) { it.name }))
        .take(MOST_SUBTITLES)
  }

  private fun next(): Entry? {
    val now = playing ?: return null
    return now.videos.getOrNull(now.videos.indexOfFirst { it.path == now.video.path } + 1)
  }

  // ---- Told by the player ----

  override fun progress(item: MediaItem, positionMs: Long, durationMs: Long) {
    // (by the video itself: the next one may already be the one [playing] is about)
    val key = item.ratingKey.removePrefix(AppModel.OUTSIDE + "file/")
    if (durationMs <= 0) return
    val seen = positionMs >= durationMs * SEEN
    val old = places[key]
    // A look at the first moments isn't worth remembering, unless it takes the place of a later one.
    if (old == null && !seen && positionMs < WORTH_KEEPING_MS) return
    val place = FilePlace(if (seen) 0 else positionMs, durationMs, seen || (old?.seen == true && positionMs < WORTH_KEEPING_MS))
    if (place == old) return
    places.remove(key)
    places[key] = place
    while (places.size > MOST_PLACES) places.remove(places.keys.first())
    model.mine.set(KEY_PLACES, Json.encodeToString(places))
  }

  /** Why it stopped, when it was the way to the file and not the file. */
  override fun explain(message: String) = gate.failure ?: message

  /** (Only for sound with nothing on the screen, which files never are.) */
  override fun failed(message: String) {}

  override fun ended() {
    val state = model.playing.value
    // A connection lost partway can look like the end of the film to a player.
    val short = state != null && state.durationMs > 0 && state.positionMs < state.durationMs * SEEN
    if (short && gate.failure != null) return model.onPlayerError(gate.failure!!)
    val now = playing
    val next = next()
    // The next episode follows on; the next film in a folder is only offered.
    if (now != null && next != null && FileNames.sameShow(now.video.name, next.name)) nextWanted() else model.closePlayer()
  }

  override fun nextWanted() {
    val now = playing ?: return
    start(now.server, now.folder, next() ?: return, now.videos, now.beside, fromStart = false)
  }

  override fun closed() {
    playJob?.cancel()
    playing = null
    gate.clear()
    sortAgain()
  }

  override fun subtitlesPicked(on: Boolean) = store.set(KEY_SUBTITLES, "$on")

  /** The app is closing. */
  fun close() {
    listOf(job, findJob, playJob).forEach { it?.cancel() }
    gate.close()
    val open = synchronized(sources) { sources.values.toList().also { sources.clear() } }
    // Saying goodbye to a server can take a while, and nothing waits for it.
    Thread { open.forEach { runCatching { it.close() } } }.apply { isDaemon = true }.start()
  }

  private fun key(server: String?, path: String) = "${server ?: "here"}/$path"

  private fun place(server: String?, entry: Entry) = places[key(server, entry.path)]

  private fun rows(entries: List<Entry>, sort: FileSort, place: (Entry) -> FilePlace?): List<FileRow> {
    val files = entries.filter { !it.folder && !FileNames.isHidden(it.name) }
    val videos = files.filter { FileNames.isVideo(it.name) }
    val films = videos.mapTo(HashSet()) { FileNames.title(it.name).lowercase() }
    val images = files.filter { FileNames.isImage(it.name) && !FileNames.isArtwork(it.name, films) }
    val shown = entries.filter { it.folder && !FileNames.isHidden(it.name) } + videos + images
    val byName = compareBy(FileNames.natural) { e: Entry -> e.name }
    val order = if (sort == FileSort.Newest) compareByDescending<Entry> { it.modified }.then(byName) else byName
    return shown.sortedWith(compareByDescending<Entry> { it.folder }.then(order)).map { entry ->
      val at = if (entry.folder) null else place(entry)
      FileRow(entry, at?.at ?: 0, at?.of?.takeIf { it > 0 } ?: entry.durationMs, at?.seen == true)
    }
  }

  private companion object {
    const val KEY_SERVERS = "file_servers"
    const val KEY_PLACES = "file_places"
    const val KEY_SORT = "file_sort"
    const val KEY_SUBTITLES = "file_subtitles"
    const val FIRST_BESIDE = 1_000_000L
    const val MOST_SUBTITLES = 40
    const val MOST_PLACES = 500
    const val WORTH_KEEPING_MS = 15_000L
    const val SEEN = 0.95
  }
}
