package app.stormlight.stormamp

import app.stormlight.AppModel
import app.stormlight.Outside
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaItem
import app.stormlight.plex.Part
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put

/** Where in StormAmp's part of the menu the viewer is. */
sealed interface MusicPage {
  /** Mixes made for the viewer, and their playlists. */
  data object Home : MusicPage

  data object Artists : MusicPage

  data class ArtistOf(val key: String, val title: String) : MusicPage

  data class AlbumOf(val key: String, val title: String) : MusicPage

  data class PlaylistOf(val id: String, val title: String) : MusicPage

  data class MixOf(val id: String, val title: String) : MusicPage

  data object Search : MusicPage

  data object Videos : MusicPage

  data object Books : MusicPage

  data class BookOf(val id: String, val title: String) : MusicPage
}

/** What is playing: songs in a row, or a book's files. */
data class NowPlaying(
    val queue: List<Track>,
    val index: Int,
    /** Where the songs came from: an album's or playlist's name. */
    val from: String,
    val playing: Boolean = true,
    val buffering: Boolean = true,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val error: String? = null,
    /** The book these are the files of. */
    val book: BookItem? = null,
    /** The song's music video, when StormAmp has one: the player bar offers it. */
    val video: MusicVideo? = null,
) {
  val track
    get() = queue[index]

  val hasNext
    get() = index < queue.lastIndex
}

data class MusicState(
    /** False until a StormAmp is connected (and, with several, until it is clear which one). */
    val connected: Boolean = false,
    val address: String? = null,
    val page: MusicPage = MusicPage.Home,
    val canGoBack: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val mixes: List<Mix> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val artist: ArtistPage? = null,
    val artistVideos: List<MusicVideo> = emptyList(),
    val album: AlbumPage? = null,
    val playlist: PlaylistPage? = null,
    val mix: MixPage? = null,
    val query: String = "",
    val results: SearchResult? = null,
    /** Every video, when StormAmp can list them; null when it can't (they are on each artist's page then). */
    val videos: List<MusicVideo>? = emptyList(),
    /** StormAmp is still looking through its videos: the list isn't whole yet, and is asked for again shortly. */
    val videosPending: Boolean = false,
    val booksOn: Boolean = true,
    val going: List<Book> = emptyList(),
    val books: List<Book> = emptyList(),
    val book: BookItem? = null,
    val now: NowPlaying? = null,
    /** What moves on the big screen while a song plays. */
    val visualiser: Visualiser = Visualiser.StormAmp,
    /** The name of the one StormAmp's own page is drawing, once it has said. */
    val vizName: String? = null,
    /** StormAmp's visualiser menu is open in the menu: [vizMenu] is its page, once the page has given it. */
    val vizMenuOpen: Boolean = false,
    val vizMenu: VizMenu? = null,
    /** Why the menu has nothing to show, when it hasn't. */
    val vizMenuNote: String? = null,
    /** The whole menu is put away while the song plays, to leave the big screen clear ([Music.hideMenu]). */
    val menuHidden: Boolean = false,
)

/** What the big screen shows with a song; [Off] is the cover and names alone. */
enum class Visualiser(val label: String) {
  /** StormAmp's own, drawn by its page on the big screen. */
  StormAmp("Visualiser"),
  Off("Cover only"),
}

/** One page of StormAmp's visualiser menu, as its page gives it. [parent]: the page above; none for the first. */
data class VizMenu(val id: String, val title: String, val parent: String?, val rows: List<VizRow>) {
  val first
    get() = parent == null
}

/**
 * A row of it. [picks]: pressing it chooses it ([ticks]: as a tick box, any number of them); [more]: it has a
 * page of its own behind it; [on]: chosen or ticked now ([some]: a box with part of what is in it ticked);
 * [off]: greyed, and does nothing; [shows]: it can be put on the screen without ticking it; [heading]: only
 * words; [line]: a line between rows.
 */
data class VizRow(
    val id: String,
    val label: String,
    val heading: Boolean = false,
    val ticks: Boolean = false,
    val picks: Boolean = false,
    val more: Boolean = false,
    val on: Boolean = false,
    val some: Boolean = false,
    val off: Boolean = false,
    val shows: Boolean = false,
    val note: String? = null,
    val line: Boolean = false,
)

/**
 * StormAmp in the menu: its library to look through, and its songs, videos and books played with StormLight's own
 * player. Songs play while the viewer is here and stop when they leave ([leave]) or a film starts; a video
 * goes on the screen as a film does.
 */
class Music(private val scope: CoroutineScope, private val model: AppModel, private val link: StormAmpLink) : Outside {
  private val _state = MutableStateFlow(MusicState())
  val state: StateFlow<MusicState> = _state.asStateFlow()

  private var api: StormAmpApi? = null
  private val stack = ArrayDeque<MusicPage>()
  private var pageJob: Job? = null
  private var searchJob: Job? = null
  private var tickJob: Job? = null
  private var session = ""
  private var triedPlain = false
  /** The videos a video on the screen is one of, to carry on through. */
  private var videoQueue: List<MusicVideo> = emptyList()
  private var videoAt = -1
  /** The songs to come back to after the video of one of them ([watchVideo]). */
  private var resume: NowPlaying? = null
  private var videoRanOut = false
  /** Each artist's videos, as asked for, to find a song's. */
  private val songVideos = HashMap<String, ArtistVideos>()
  private var videoJob: Job? = null
  /** Whether StormAmp's part of the menu is the page open. */
  private var shown = false

  init {
    model.outside = this
    // A film (or a video of StormAmp's) has the player now: the song is over.
    scope.launch { model.playing.collect { if (it != null) drop() } }
    scope.launch {
      link.state.collect { connect() }
    }
  }

  /** The client for pictures: StormAmp's address and what each request for one carries. */
  val site: StormAmpApi?
    get() = api

  // ---- Looking through it ----

  /** The viewer came to StormAmp in the menu. */
  fun open() {
    shown = true
    connect()
    if (api != null && _state.value.mixes.isEmpty() && _state.value.playlists.isEmpty()) load(_state.value.page)
  }

  /** The StormAmp at [address], picked from several. */
  fun use(address: String) {
    val picked = link.api(address) ?: return
    if (picked.address != api?.address) {
      stop()
      api = picked
      StormAmpApi.current = picked
      stack.clear()
      _state.value = MusicState(connected = true, address = picked.address)
    }
    load(_state.value.page)
  }

  private fun connect() {
    val found = link.api()
    if (found?.address == api?.address && found?.headers == api?.headers) return
    if (api != null) stop()
    api = found
    StormAmpApi.current = found
    stack.clear()
    _state.value = MusicState(connected = found != null, address = found?.address)
    if (found != null) load(MusicPage.Home)
  }

  /** A tab along the top: a fresh start from there. */
  fun tab(page: MusicPage) {
    stack.clear()
    show(page)
  }

  fun go(page: MusicPage) {
    stack.addLast(_state.value.page)
    show(page)
  }

  /** One step back. False when there is nowhere to go back to, and the menu's own Back is wanted. */
  fun back(): Boolean {
    if (!shown) return false
    if (_state.value.vizMenuOpen) return vizMenuBack().let { true }
    val before = stack.removeLastOrNull() ?: return false
    show(before)
    return true
  }

  private fun show(page: MusicPage) {
    _state.update { it.copy(page = page, canGoBack = stack.isNotEmpty(), error = null) }
    load(page)
  }

  fun retry() = load(_state.value.page)

  private fun load(page: MusicPage) {
    val api = api ?: return
    pageJob?.cancel()
    pageJob = scope.launch {
      _state.update { it.copy(loading = true, error = null) }
      try {
        when (page) {
          MusicPage.Home -> {
            // Either may be missing (no plays read yet) without the other being held back.
            val mixes = attempt { api.forYou().mixes }
            val playlists = api.playlists().sortedWith(compareBy({ it.smart }, { it.title.lowercase() }))
            _state.update { it.copy(mixes = mixes ?: emptyList(), playlists = playlists) }
          }
          MusicPage.Artists -> if (_state.value.artists.isEmpty()) api.artists().let { list -> _state.update { it.copy(artists = list) } }
          is MusicPage.ArtistOf -> {
            _state.update { it.copy(artist = null, artistVideos = emptyList()) }
            val found = api.artist(page.key)
            _state.update { it.copy(artist = found) }
            val videos = attempt { api.videos(page.key).videos } ?: emptyList()
            _state.update { it.copy(artistVideos = videos.map { v -> v.copy(artistKey = page.key, artist = found.artist.title) }) }
          }
          is MusicPage.AlbumOf -> {
            _state.update { it.copy(album = null) }
            api.album(page.key).let { found -> _state.update { it.copy(album = found) } }
          }
          is MusicPage.PlaylistOf -> {
            _state.update { it.copy(playlist = null) }
            api.playlist(page.id).let { found -> _state.update { it.copy(playlist = found) } }
          }
          is MusicPage.MixOf -> {
            _state.update { it.copy(mix = null) }
            api.mix(page.id).let { found -> _state.update { it.copy(mix = found) } }
          }
          MusicPage.Search -> {}
          MusicPage.Videos ->
              try {
                var tries = 0
                while (true) {
                  val all = ArrayList<MusicVideo>()
                  var at: Int? = 0
                  var ready = true
                  // (a page at a time; the count of pages is bounded in case StormAmp never says it is the last)
                  var pages = 0
                  while (at != null && pages++ < 50) {
                    val part = api.allVideos(at)
                    ready = ready && part.ready
                    all += part.videos
                    at = part.next?.takeIf { it > at!! }
                  }
                  val pending = !ready && ++tries <= 12
                  _state.update { it.copy(videos = all, videosPending = pending, loading = false) }
                  if (!pending) break
                  delay(15_000)
                }
              } catch (e: StormAmpException) {
                // An older StormAmp has no list of them all.
                if (e.status == 404) _state.update { it.copy(videos = null) } else throw e
              }
          MusicPage.Books -> {
            val on = attempt { api.booksState() }
            if (on != null && !(on.on && on.allowed)) {
              _state.update { it.copy(booksOn = false) }
            } else {
              val home = api.booksHome()
              _state.update { it.copy(booksOn = true, going = home.going) }
              val all = ArrayList<Book>()
              var at = 0
              while (true) {
                val list = api.books("all", at)
                all += list.books
                _state.update { it.copy(books = all.toList()) }
                if (list.books.isEmpty() || list.per <= 0 || (at + 1) * list.per >= list.total || at >= 40) break
                at++
              }
            }
          }
          is MusicPage.BookOf -> {
            _state.update { it.copy(book = null) }
            api.book(page.id).let { found -> _state.update { it.copy(book = found) } }
          }
        }
      } catch (e: IOException) {
        _state.update { it.copy(error = e.message ?: "StormAmp didn't answer.") }
      } finally {
        _state.update { it.copy(loading = false) }
      }
    }
  }

  /** Null when StormAmp wouldn't say, for the parts a page can do without. */
  private suspend fun <T> attempt(ask: suspend () -> T): T? =
      try {
        ask()
      } catch (_: IOException) {
        null
      }

  // ---- Searching ----

  fun type(text: String) = search(_state.value.query + text)

  fun erase() = search(_state.value.query.dropLast(1))

  fun search(query: String) {
    _state.update { it.copy(query = query) }
    val api = api ?: return
    searchJob?.cancel()
    if (query.trim().length < 2) {
      _state.update { it.copy(results = null) }
      return
    }
    searchJob = scope.launch {
      // Not for every letter of a word being typed.
      delay(350)
      try {
        val found = api.search(query.trim())
        _state.update { it.copy(results = found, error = null) }
      } catch (e: IOException) {
        _state.update { it.copy(error = e.message) }
      }
    }
  }

  // ---- Playing songs ----

  /** Plays [tracks] from the one at [index]; those that can't be played are left out. */
  fun play(tracks: List<Track>, index: Int, from: String, book: BookItem? = null, startMs: Long = 0) {
    val wanted = tracks.getOrNull(index) ?: return
    val queue = tracks.filter { !it.extOnly && it.ratingKey.isNotEmpty() }
    val at = queue.indexOf(wanted).takeIf { it >= 0 } ?: return
    // A video of StormAmp's, or a film, gives way.
    resume = null
    if (model.playing.value != null) model.closePlayer()
    report("stopped")
    _state.update { it.copy(now = NowPlaying(queue, at, from, book = book)) }
    start(startMs)
  }

  fun playBook(book: BookItem) {
    val (index, startMs) = book.resume()
    play(book.tracks, index, book.title, book, startMs)
  }

  private fun start(startMs: Long = 0, plain: Boolean = false) {
    val api = api ?: return
    val now = _state.value.now ?: return
    val track = now.track
    triedPlain = plain
    session = UUID.randomUUID().toString()
    _state.update {
      it.copy(now = now.copy(playing = true, buffering = true, positionMs = startMs, durationMs = track.duration, error = null))
    }
    // As a film is handed to the player, though nothing of it goes on the screen. (When the song as it is won't
    // play, StormAmp sends it as MP3 instead.)
    val url = api.streamUrl(track) + if (plain) "?fmt=mp3&whole=1" else ""
    model.player.load(
        PlaybackPlan(
            item = MediaItem(ratingKey = AppModel.OUTSIDE + track.ratingKey, type = "track", title = track.title),
            part = Part(), url = url, headers = api.headers, session = session, conversion = null, audio = null,
            subtitle = null, subtitleUrl = null, startMs = startMs))
    tick()
    findVideo(api, track)
  }

  private fun tick() {
    tickJob?.cancel()
    val mine = session
    tickJob = scope.launch {
      var ticks = 0
      while (session == mine) {
        delay(TICK_MS)
        val player = model.player
        _state.update { state ->
          val now = state.now ?: return@update state
          if (now.error != null) return@update state
          val at = player.positionMs
          state.copy(
              now =
                  now.copy(
                      positionMs = if (at > 0 || now.positionMs < 1500) at else now.positionMs,
                      durationMs = player.durationMs.takeIf { it > 0 } ?: now.durationMs,
                      // The player says when it stalls only to the film's side of the app: once it moves, it plays.
                      buffering = now.buffering && at <= now.positionMs))
        }
        if (++ticks % REPORT_TICKS == 0) report(if (_state.value.now?.playing == true) "playing" else "paused")
      }
    }
  }

  /** Tells StormAmp how far the song has got: a play counts from there, and a book's place is kept. */
  private fun report(what: String) {
    val api = api ?: return
    val now = _state.value.now ?: return
    val track = now.track
    if (now.error != null || !(track.inLibrary || track.book != null) || isPrivate(track)) return
    scope.launch {
      try {
        api.timeline(track, what, now.positionMs, now.durationMs, link.deviceKey, link.deviceName)
      } catch (_: IOException) {
        // It hears again in a few seconds.
      }
    }
  }

  /** The song or book last played in incognito: the rest of it isn't told either, once that is switched off. */
  private var unrecorded: String? = null

  private fun isPrivate(track: Track): Boolean {
    if (model.incognito.value) unrecorded = track.ratingKey else if (unrecorded != track.ratingKey) unrecorded = null
    return unrecorded != null
  }

  fun toggle() {
    val now = _state.value.now ?: return
    if (now.error != null) return start(now.positionMs)
    model.player.setPlaying(!now.playing)
    _state.update { it.copy(now = now.copy(playing = !now.playing)) }
    report(if (now.playing) "paused" else "playing")
  }

  fun seekTo(positionMs: Long) {
    val now = _state.value.now ?: return
    val to = positionMs.coerceIn(0, (now.durationMs - 1000).coerceAtLeast(0))
    model.player.seekTo(to)
    _state.update { it.copy(now = now.copy(positionMs = to)) }
  }

  fun next() = step(1)

  /** Back to the start of the song, or to the one before when it has only just begun. */
  fun previous() {
    val now = _state.value.now ?: return
    if (now.positionMs > 4000 || now.index == 0) seekTo(0) else step(-1)
  }

  fun jump(index: Int) {
    val now = _state.value.now ?: return
    step(index - now.index)
  }

  private fun step(by: Int) {
    val now = _state.value.now ?: return
    val to = now.index + by
    if (by == 0 || to !in now.queue.indices) return
    report("stopped")
    _state.update { it.copy(now = now.copy(index = to)) }
    start()
  }

  /** Stops the song and puts the player away. */
  fun stop() {
    if (_state.value.now == null) return
    model.player.stop()
    drop()
  }

  /** The viewer left StormAmp's part of the menu: songs play only there. */
  fun leave() {
    shown = false
    stop()
  }

  /** True while StormAmp's part of the menu is open on its Search page: what is typed goes to [type]. */
  val typing
    get() = shown && api != null && _state.value.page == MusicPage.Search

  /** Pauses the song (the headset came off, or the app isn't in front). */
  fun pause() {
    if (_state.value.now?.playing == true && _state.value.now?.error == null) toggle()
  }

  /** True while a song plays or waits: the big screen shows it then ([app.stormlight.ui] MusicScreen). */
  val onScreen
    get() = _state.value.now != null && model.playing.value == null

  /** Forgets the song without touching the player, which something else has now. */
  private fun drop() {
    if (_state.value.now == null) return
    report("stopped")
    session = ""
    tickJob?.cancel()
    menuJob?.cancel()
    _state.update { it.copy(now = null, vizMenuOpen = false, vizMenu = null, vizMenuNote = null, menuHidden = false) }
  }

  // ---- Playing videos ----

  /** Looks for the music video of [track], for the player bar's button. */
  private fun findVideo(api: StormAmpApi, track: Track) {
    videoJob?.cancel()
    val artist = track.artistKey?.takeIf { track.inLibrary && track.book == null } ?: return
    videoJob = scope.launch {
      val all = songVideos[artist] ?: (attempt { api.videos(artist) } ?: return@launch).also { songVideos[artist] = it }
      val best = all.tracks[track.ratingKey]?.firstNotNullOfOrNull { key -> all.videos.firstOrNull { it.ratingKey == key } } ?: return@launch
      _state.update { s ->
        if (s.now?.track?.ratingKey != track.ratingKey) s
        else s.copy(now = s.now.copy(video = best.copy(artistKey = artist, artist = track.artist)))
      }
    }
  }

  /** Puts the menu away while a song plays, so nothing stands in front of the big screen. */
  fun hideMenu() = _state.update { it.copy(menuHidden = it.now != null) }

  /** Brings the menu back. False when it wasn't away. */
  fun showMenu(): Boolean {
    if (!_state.value.menuHidden) return false
    _state.update { it.copy(menuHidden = false) }
    return true
  }

  /** Away or back, as a tap at nothing does with the player bar during a film. Nothing without a song. */
  fun toggleMenu() {
    if (!showMenu()) hideMenu()
  }

  /** StormAmp's visualisers on the big screen, or the cover alone. */
  fun setVisualiser(on: Boolean) =
      _state.update { it.copy(visualiser = if (on && !noVizPage) Visualiser.StormAmp else Visualiser.Off) }

  // ---- StormAmp's visualiser menu: its page says what is in it, a page of rows at a time, and does what is picked ----

  private var menuJob: Job? = null
  /** An answer that comes in pieces, so far. */
  private val saying = StringBuilder()

  /** Opens the menu at its first page (and shuts it, when it is open). The visualiser comes on for it. */
  fun vizMenu() {
    if (_state.value.vizMenuOpen) return vizMenuClose()
    if (_state.value.now == null) return
    setVisualiser(true)
    _state.update { it.copy(vizMenuOpen = true, vizMenu = null, vizMenuNote = if (noVizPage) NO_PAGE else null) }
    if (!noVizPage) ask("menu", "")
  }

  fun vizMenuClose() {
    menuJob?.cancel()
    _state.update { it.copy(vizMenuOpen = false, vizMenu = null, vizMenuNote = null) }
  }

  /** One page back in the menu, or out of it from its first. */
  fun vizMenuBack() {
    val above = _state.value.vizMenu?.parent ?: return vizMenuClose()
    ask("menu", above)
  }

  /** A row was pressed: its page opens when that is all it does, and otherwise it is chosen, or its box ticked. */
  fun vizPick(row: VizRow) {
    if (!_state.value.vizMenuOpen || row.heading || row.off) return
    if (row.more && !row.picks) return vizMore(row)
    ask("pick", row.id)
  }

  /** The page behind a row that has one. */
  fun vizMore(row: VizRow) {
    if (_state.value.vizMenuOpen && row.more) ask("menu", row.id)
  }

  /** Puts a shape, scene or picture on the screen now, without ticking it. */
  fun vizShow(row: VizRow) {
    if (_state.value.vizMenuOpen && row.shows && !row.off) ask("show", row.id)
  }

  /**
   * Has the page call its stormViz.[call] with [id] and say what it gave, on its console, where the version
   * hears it ([vizMessage]); in pieces, a long page being more than a console line is sure to carry. Asked again
   * while there is no answer (the page may still be opening), but something chosen is sent only once.
   */
  private fun ask(call: String, id: String) {
    menuJob?.cancel()
    val quoted = JsonPrimitive(id).toString()
    val script =
        "(function(){var v=window.stormViz,m=null,k=!!(v&&v.menu&&v.pick);try{if(k&&v.$call)m=v.$call($quoted)}catch(e){}" +
            "var s=JSON.stringify({ready:!!v,has:k,menu:m||null}),n=Math.ceil(s.length/$SLICE)||1;" +
            "for(var i=0;i<n;i++)console.log(\"$VIZ_SAYS\"+i+\"/\"+n+\":\"+s.substr(i*$SLICE,$SLICE))})()"
    val here = _state.value.vizMenu?.id ?: ""
    menuJob = scope.launch {
      repeat(8) {
        _vizCommands.emit(script)
        delay(2500)
        // (no word back from something chosen: the page it was on, as it is now)
        if (call != "menu") return@launch ask("menu", here)
      }
      _state.update { if (it.vizMenuOpen && it.vizMenu == null) it.copy(vizMenuNote = NO_ANSWER) else it }
    }
  }

  /** A line the page wrote on its console. Only its answers about the menu are read. */
  fun vizMessage(line: String) {
    if (!line.startsWith(VIZ_SAYS) || line.length > 20_000 || !_state.value.vizMenuOpen) return
    // "piece/pieces:text", the pieces in order.
    val piece = line.substring(VIZ_SAYS.length)
    val head = piece.substringBefore(':')
    val at = head.substringBefore('/').toIntOrNull() ?: return
    val of = head.substringAfter('/', "").toIntOrNull() ?: return
    if (at == 0) saying.setLength(0)
    if (saying.length > 400_000) return
    saying.append(piece.substringAfter(':'))
    if (at != of - 1) return
    val said = runCatching { Json.parseToJsonElement(saying.toString()) as? JsonObject }.getOrNull()
    saying.setLength(0)
    // Not there yet: asked again shortly (ask).
    if (said == null || (said["ready"] as? JsonPrimitive)?.booleanOrNull != true) return
    if ((said["has"] as? JsonPrimitive)?.booleanOrNull != true) {
      menuJob?.cancel()
      return _state.update { it.copy(vizMenu = null, vizMenuNote = NO_MENU) }
    }
    // (nothing given: the page is asked for next, see ask)
    val menu = (said["menu"] as? JsonObject)?.let(::menuOf) ?: return
    menuJob?.cancel()
    _state.update { it.copy(vizMenu = menu, vizMenuNote = null) }
  }

  private fun menuOf(page: JsonObject): VizMenu {
    fun JsonObject.text(key: String, most: Int = 120) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(most)
    fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    val rows =
        (page["rows"] as? JsonArray).orEmpty().take(1500).mapNotNull { it as? JsonObject }.mapNotNull { row ->
          val kind = row.text("kind") ?: "pick"
          if (kind == "line") return@mapNotNull VizRow("", "", line = true)
          VizRow(
              id = row.text("id", 400) ?: if (kind == "heading") "" else return@mapNotNull null,
              label = row.text("label", 400) ?: return@mapNotNull null,
              heading = kind == "heading",
              ticks = kind == "check",
              picks = kind == "pick" || kind == "check",
              more = kind == "more" || row.flag("more"),
              on = row.flag("on"),
              some = row.flag("some"),
              off = row.flag("off"),
              shows = row.flag("show"),
              note = row.text("note"),
          )
        }
    return VizMenu(page.text("id", 400) ?: "", page.text("title") ?: "Visualiser", page.text("parent", 400), rows)
  }

  // ---- StormAmp's own visualisers, drawn by a page of its own that only shows (nothing in it is pressed) ----

  /** StormAmp's page didn't load (an older StormAmp, or no page on this device): the cover alone instead. */
  private var noVizPage = false

  /** The page to show on the big screen while [Visualiser.StormAmp] is picked and a song plays. */
  val vizUrl: String?
    get() = api?.let { it.address + VIZ_PATH }

  /** The StormAmp the page is of, and the sign-in cookie it needs there. */
  val vizCookie: Pair<String, String>?
    get() = api?.let { api -> api.headers["Cookie"]?.let { api.address to it } }

  private val _vizCommands = MutableSharedFlow<String>(extraBufferCapacity = 8)

  /** Script for the page, to run as it comes: a change of its style. */
  val vizCommands: SharedFlow<String> = _vizCommands

  fun vizNext() = _vizCommands.tryEmit("window.stormViz&&window.stormViz.next()").let {}

  fun vizPrevious() = _vizCommands.tryEmit("window.stormViz&&window.stormViz.prev()").let {}

  /**
   * Script that tells the page what plays and where it is up to. The version runs it in the page about twice a
   * second; null while nothing plays.
   */
  fun vizScript(): String? {
    val now = _state.value.now ?: return null
    val track = now.track
    val at = model.player.positionMs.takeIf { it > 0 } ?: now.positionMs
    val told = buildJsonObject {
      put("rk", track.ratingKey)
      put("title", track.title)
      put("artist", track.artist)
      put("album", track.album)
      put("albumKey", track.albumKey)
      put("positionMs", at)
      put("durationMs", now.durationMs)
      put("playing", now.playing && now.error == null)
    }
    return "window.stormViz&&window.stormViz.set($told)"
  }

  /** The page's title, which is the name of what it draws. */
  fun vizTitle(title: String) {
    // The page's own words for a sign-in StormAmp wouldn't take: nothing will be drawn there.
    if (title.trim() == "Not Signed In") return vizFailed()
    // (and for itself, until it knows what it draws)
    if (title.trim() == "StormAmp Visualiser") return _state.update { it.copy(vizName = null) }
    val name = title.trim().takeIf { it.isNotEmpty() && it.length <= 60 && !it.startsWith("http") }
    _state.update { it.copy(vizName = name) }
  }

  /** The page couldn't be shown. */
  fun vizFailed() {
    noVizPage = true
    _state.update { it.copy(visualiser = Visualiser.Off, vizName = null, vizMenu = null, vizMenuNote = if (it.vizMenuOpen) NO_PAGE else null) }
  }

  /**
   * Swaps the song for its music video on the screen. Closing the video comes back to the song; when the video
   * runs to its end, the song after it plays.
   */
  fun watchVideo() {
    val now = _state.value.now ?: return
    val video = now.video ?: return
    playVideo(video)
    if (model.playing.value != null) resume = now
  }

  /** Puts [video] on the screen; the rest of [list] follows it. */
  fun playVideo(video: MusicVideo, list: List<MusicVideo> = listOf(video)) {
    val api = api ?: return
    val artist = video.artistKey ?: return
    resume = null
    videoRanOut = false
    stop()
    videoQueue = list.filter { it.artistKey != null }
    videoAt = videoQueue.indexOf(video)
    val next = videoQueue.getOrNull(videoAt + 1)
    model.playOutside(item(video), api.videoUrl(artist, video), api.headers, next?.let(::item))
  }

  private fun item(video: MusicVideo) =
      MediaItem(
          ratingKey = AppModel.OUTSIDE + "video/" + video.artistKey + "/" + video.ratingKey, type = "movie",
          title = video.title, grandparentTitle = video.artist, year = video.year, duration = video.duration)

  // ---- From the player ----

  override fun ended() {
    if (model.playing.value != null) return nextWanted()
    val now = _state.value.now ?: return
    val book = now.book
    if (now.hasNext) return step(1)
    report("stopped")
    if (book != null && !isPrivate(now.track)) api?.let { api -> scope.launch { attempt { api.bookFinished(book.id) } } }
    stop()
  }

  /** The video after the one on the screen, or the end of them. */
  override fun nextWanted() {
    val api = api
    val video = videoQueue.getOrNull(videoAt + 1)
    if (api == null || video == null) {
      videoRanOut = true
      return model.closePlayer()
    }
    playVideo(video, videoQueue)
  }

  override fun closed() {
    videoQueue = emptyList()
    videoAt = -1
    // Back to the songs the video was one of: the same song when the video was closed, the next when it ran out.
    val back = resume ?: return
    val ranOut = videoRanOut
    resume = null
    videoRanOut = false
    if (!shown) return
    scope.launch {
      // (This is told before the video is quite gone: wait for that, and leave it be if something else started.)
      withTimeoutOrNull(2000) { model.playing.first { it == null }.let { true } } ?: return@launch
      if (!shown || _state.value.now != null) return@launch
      val index = if (ranOut && back.hasNext) back.index + 1 else back.index
      if (ranOut && !back.hasNext) return@launch
      play(back.queue, index, back.from, back.book)
    }
  }

  override fun failed(message: String) {
    val now = _state.value.now ?: return
    // Once more, as MP3, for a file this device can't play as it is.
    if (!triedPlain && now.track.inLibrary) return start(now.positionMs, plain = true)
    session = ""
    tickJob?.cancel()
    _state.update { it.copy(now = now.copy(error = "This song wouldn't play.", buffering = false, playing = false)) }
  }

  companion object {
    private const val TICK_MS = 250L
    /** Every ten seconds, as StormAmp's own players do. */
    private const val REPORT_TICKS = 40
    /** StormAmp's page that only draws its visualiser. */
    const val VIZ_PATH = "/viz.html"
    /** How a console line from that page begins when it is an answer to [ask]. */
    const val VIZ_SAYS = "stormviz:"
    /** The most of an answer in one console line. */
    private const val SLICE = 6000
    private const val NO_PAGE = "StormAmp's visualisers couldn't be opened here."
    private const val NO_MENU = "This StormAmp doesn't have the visualiser menu yet. The arrows on the player bar still change it."
    private const val NO_ANSWER = "StormAmp's visualiser didn't answer."
  }
}
