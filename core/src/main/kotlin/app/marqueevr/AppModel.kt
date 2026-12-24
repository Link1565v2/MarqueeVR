package app.marqueevr

import app.marqueevr.cinema.BarHide
import app.marqueevr.cinema.CinemaSettings
import app.marqueevr.cinema.PadMap
import app.marqueevr.cinema.Environment
import app.marqueevr.cinema.ScreenMemory
import app.marqueevr.cinema.Seat
import app.marqueevr.cinema.VideoFormat
import app.marqueevr.cinema.VideoFormats
import app.marqueevr.playback.DeviceCapabilities
import app.marqueevr.playback.PlaybackOptions
import app.marqueevr.playback.PlaybackPlan
import app.marqueevr.playback.PlaybackPlanner
import app.marqueevr.playback.Quality
import app.marqueevr.plex.ClientIdentity
import app.marqueevr.plex.Hub
import app.marqueevr.plex.LibrarySection
import app.marqueevr.plex.Marker
import app.marqueevr.plex.MediaItem
import app.marqueevr.plex.Part
import app.marqueevr.plex.PlexAccount
import app.marqueevr.plex.PlexException
import app.marqueevr.plex.PlexHttp
import app.marqueevr.plex.PlexResource
import app.marqueevr.plex.PlexServer
import app.marqueevr.plex.TimelineState
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small persistent settings storage, provided by each platform. */
interface Store {
  fun get(key: String): String?

  fun set(key: String, value: String?)
}

/** The video player, provided by each platform. Called on the main thread. */
interface Player {
  val positionMs: Long
  val durationMs: Long

  fun load(plan: PlaybackPlan)

  fun setPlaying(playing: Boolean)

  fun seekTo(positionMs: Long)

  fun stop()

  /** Makes everything louder, without letting loud scenes distort. */
  fun setBoost(boost: VolumeBoost)

  /** Plays a little faster or slower, to stay in step with others in a room. */
  fun setSpeed(speed: Float) {}
}

/**
 * Watching with others: told about the viewer's own choices before they happen. Each returns true
 * when it has dealt with the choice itself, and nothing more should happen here.
 */
interface Shared {
  /** True while this app follows someone else's film, so it shouldn't move on by itself. */
  val following: Boolean

  fun play(item: MediaItem, startMs: Long): Boolean

  fun setPlaying(playing: Boolean): Boolean

  fun seek(positionMs: Long): Boolean

  fun close(): Boolean

  fun placeChanged(environment: Environment)
}

/**
 * Something that isn't Plex's using the player (StormAmp's music and videos): told what the player does with it.
 * A song plays with nothing in [AppModel.playing]; a video is there like a film ([AppModel.playOutside]).
 */
interface Outside {
  fun ended()

  fun failed(message: String)

  /** The viewer asked for what comes after this video. */
  fun nextWanted() {}

  /** The video was closed, by the viewer or by a film starting. */
  fun closed() {}
}

enum class VolumeBoost(val label: String, val decibels: Int) {
  Off("Off", 0),
  Medium("Medium", 6),
  High("High", 12),
}

sealed interface Route {
  data class SignIn(val code: String? = null, val error: String? = null) : Route

  data class PickServer(
      val servers: List<PlexResource> = emptyList(),
      val busy: Boolean = true,
      val error: String? = null,
  ) : Route

  data object Home : Route

  data class Library(val section: LibrarySection) : Route

  data object Search : Route

  data object Together : Route

  data class Detail(val item: MediaItem) : Route
}

data class Grid(
    val items: List<MediaItem> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val sort: String = "titleSort:asc",
)

data class BrowseState(
    val route: Route = Route.SignIn(),
    val serverName: String = "",
    /** The libraries shown in the menu. */
    val sections: List<LibrarySection> = emptyList(),
    /** Every film, TV and photo library on the server, shown or hidden. */
    val allSections: List<LibrarySection> = emptyList(),
    val hubs: List<Hub> = emptyList(),
    val grid: Grid = Grid(),
    val query: String = "",
    val results: List<MediaItem> = emptyList(),
    val detail: MediaItem? = null,
    val children: List<MediaItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

data class PlayingState(
    val plan: PlaybackPlan? = null,
    val item: MediaItem,
    val format: VideoFormat = VideoFormat(),
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val playing: Boolean = true,
    val buffering: Boolean = true,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val next: MediaItem? = null,
    val error: String? = null,
) {
  /** The intro or credits section playing right now, if the server has found one. */
  val skippable: Marker?
    get() =
        item.markers.firstOrNull {
          (it.type == "intro" || it.type == "credits") &&
              positionMs in it.startTimeOffset until it.endTimeOffset
        }
}

/** All app state and behaviour that doesn't depend on a headset or an operating system. */
class AppModel(
    private val scope: CoroutineScope,
    private val store: Store,
    device: DeviceCapabilities,
    platform: String,
    deviceName: String,
    version: String,
    val player: Player,
    accountFactory: (PlexHttp) -> PlexAccount = { PlexAccount(it) },
) {
  private val identity =
      ClientIdentity(
          clientId =
              store.get(KEY_CLIENT)
                  ?: UUID.randomUUID().toString().also { store.set(KEY_CLIENT, it) },
          platform = platform,
          device = deviceName,
          version = version,
      )
  val http = PlexHttp(identity)
  private val account = accountFactory(http)
  private val planner = PlaybackPlanner(device)

  private val _browse = MutableStateFlow(BrowseState())
  val browse: StateFlow<BrowseState> = _browse.asStateFlow()

  private val _playing = MutableStateFlow<PlayingState?>(null)
  val playing: StateFlow<PlayingState?> = _playing.asStateFlow()

  private val _roomGuest = MutableStateFlow(false)
  /** True while watching as a guest in someone's room: only the host controls playback. */
  val roomGuest: StateFlow<Boolean> = _roomGuest.asStateFlow()

  fun setRoomGuest(guest: Boolean) {
    _roomGuest.value = guest
  }

  private val _cinema = MutableStateFlow(loadCinema())
  private val screens = ScreenMemory(store.get(KEY_SCREENS))
  val cinema: StateFlow<CinemaSettings> = _cinema.asStateFlow()

  private val _options = MutableStateFlow(loadOptions())
  val options: StateFlow<PlaybackOptions> = _options.asStateFlow()

  private val _boost =
      MutableStateFlow(
          VolumeBoost.entries.find { it.name == store.get(KEY_BOOST) } ?: VolumeBoost.Medium)
  val boost: StateFlow<VolumeBoost> = _boost.asStateFlow()

  private val _accent = MutableStateFlow(store.get(KEY_ACCENT)?.lowercase()?.takeIf { HEX.matches(it) })

  /** The menus' colour, as #rrggbb, or null for Plex orange. Each device's own. */
  val accent: StateFlow<String?> = _accent.asStateFlow()

  private val _barHide = MutableStateFlow(BarHide.parse(store.get(KEY_BAR_HIDE)))
  /** Whether and when the player bar puts itself away. */
  val barHide: StateFlow<BarHide> = _barHide.asStateFlow()

  private val _handsLocked = MutableStateFlow(false)
  /** True while bare hands' gestures are switched off, until the app is next started. */
  val handsLocked: StateFlow<Boolean> = _handsLocked.asStateFlow()

  fun setHandsLocked(locked: Boolean) {
    _handsLocked.value = locked
  }

  private val _sharpFilm = MutableStateFlow(store.get(KEY_SHARP_FILM) != "false")
  /** Whether the headset may show the film on a layer of its own (the OpenXR version). */
  val sharpFilm: StateFlow<Boolean> = _sharpFilm.asStateFlow()

  private val _plainFilm = MutableStateFlow(store.get(KEY_PLAIN_FILM) == "true")
  /**
   * Whether a film shows as a plain picture filling the window or the phone's screen, with no cinema
   * around it (see [app.marqueevr.cinema.PlainView]). Only versions with a flat screen offer it.
   */
  val plainFilm: StateFlow<Boolean> = _plainFilm.asStateFlow()

  private val _pads = MutableStateFlow(PadMap.parse(store.get(KEY_PADS)))
  /** What the controllers' buttons do. */
  val pads: StateFlow<PadMap> = _pads.asStateFlow()

  // (read by a room's own threads as well as the main one)
  @Volatile
  var server: PlexServer? = null
    private set

  /** Set while in a room with others. */
  var shared: Shared? = null

  private val backStack = ArrayDeque<Route>()
  private var signInJob: Job? = null
  private var routeJob: Job? = null
  private var gridJob: Job? = null
  private var searchJob: Job? = null
  private var playJob: Job? = null
  private var reportJob: Job? = null
  private var saveJob: Job? = null
  private val signOutHooks = ArrayList<() -> Unit>()

  /** How many times a dropped connection has been answered by starting the film again where it was. */
  private var networkRetries = 0
  private var networkRetryAtMs = 0L

  fun start() {
    player.setBoost(boost.value)
    val token = store.get(KEY_TOKEN)
    if (token == null) signIn() else pickServer(autoConnect = true)
  }

  // ---- Account ----

  fun signIn() {
    signInJob?.cancel()
    signInJob = scope.launch {
      while (true) {
        setRoute(Route.SignIn())
        val pin =
            try {
              account.createPin()
            } catch (e: Exception) {
              setRoute(Route.SignIn(error = e.userMessage()))
              return@launch
            }
        setRoute(Route.SignIn(code = pin.code))
        // Codes expire after a while. Fetch a new one so the screen never shows a dead code.
        val token = account.awaitToken(pin) ?: continue
        store.set(KEY_TOKEN, token)
        pickServer(autoConnect = true)
        return@launch
      }
    }
  }

  /**
   * Has [hook] run whenever the viewer signs out, while the sign-in is still there to use: for whatever else
   * was signed in with it or belongs to this person (StormAmp, a room).
   */
  fun onSignOut(hook: () -> Unit) {
    signOutHooks += hook
  }

  fun signOut() {
    // One that fails mustn't keep the rest, or the sign-out itself, from happening.
    signOutHooks.forEach { runCatching(it) }
    // Closed outright, not through a room: a room may choose to keep the film open, and it's ending here.
    followClose()
    listOf(signInJob, routeJob, gridJob, searchJob).forEach { it?.cancel() }
    store.set(KEY_TOKEN, null)
    store.set(KEY_SERVER, null)
    server = null
    backStack.clear()
    _browse.value = BrowseState()
    signIn()
  }

  fun pickServer(autoConnect: Boolean = false) {
    val token = store.get(KEY_TOKEN) ?: return signIn()
    backStack.clear()
    setRoute(Route.PickServer())
    launchRoute {
      try {
        val servers = account.servers(token)
        val remembered = servers.find { it.clientIdentifier == store.get(KEY_SERVER) }
        val choice = remembered ?: servers.singleOrNull()
        setRoute(
            Route.PickServer(
                servers,
                busy = false,
                error = if (servers.isEmpty()) "This Plex account has no servers." else null,
            ),
        )
        if (autoConnect && choice != null) openServer(choice, token)
      } catch (e: PlexException) {
        if (e.status == 401) signOut()
        else setRoute(Route.PickServer(busy = false, error = e.userMessage()))
      } catch (e: IOException) {
        setRoute(Route.PickServer(busy = false, error = e.userMessage()))
      }
    }
  }

  fun connect(resource: PlexResource) {
    val token = store.get(KEY_TOKEN) ?: return signIn()
    launchRoute { openServer(resource, token) }
  }

  private suspend fun openServer(resource: PlexResource, token: String) {
    val picker = _browse.value.route as? Route.PickServer ?: Route.PickServer()
    setRoute(picker.copy(busy = true, error = null))
    try {
      val connected = account.connect(resource, token)
      server = connected
      store.set(KEY_SERVER, resource.clientIdentifier)
      val sections = connected.sections()
      val hidden = hiddenLibraries(connected, sections)
      _browse.update {
        BrowseState(
            route = Route.Home,
            serverName = connected.name,
            sections = sections.filter { s -> s.key !in hidden },
            allSections = sections,
        )
      }
      loadHome()
    } catch (e: IOException) {
      setRoute(picker.copy(busy = false, error = e.userMessage()))
    }
  }

  // ---- Browsing ----

  fun openHome() {
    backStack.clear()
    setRoute(Route.Home)
    launchRoute { loadHome() }
  }

  private suspend fun loadHome() = loading {
    val hubs = it.home(shownKeys())
    _browse.update { state -> state.copy(hubs = hubs) }
  }

  fun openLibrary(section: LibrarySection) {
    backStack.clear()
    setRoute(Route.Library(section))
    _browse.update { it.copy(grid = Grid(sort = it.grid.sort)) }
    loadMore()
  }

  fun setSort(sort: String) {
    gridJob?.cancel()
    _browse.update { it.copy(grid = Grid(sort = sort)) }
    loadMore()
  }

  /** Loads the next page of the open library. Safe to call repeatedly while scrolling. */
  fun loadMore() {
    val section = (_browse.value.route as? Route.Library)?.section ?: return
    val grid = _browse.value.grid
    val server = server ?: return
    if (grid.loading || (grid.total > 0 && grid.items.size >= grid.total)) return
    _browse.update { it.copy(grid = grid.copy(loading = true), error = null) }
    gridJob?.cancel()
    gridJob = scope.launch {
      try {
        val page = server.browse(section, grid.sort, grid.items.size, PAGE_SIZE)
        _browse.update {
          it.copy(grid = grid.copy(items = grid.items + page.items, total = page.total))
        }
      } catch (e: IOException) {
        _browse.update { it.copy(grid = grid.copy(loading = false), error = e.userMessage()) }
      }
    }
  }

  fun openTogether() {
    backStack.clear()
    setRoute(Route.Together)
  }

  fun openSearch() {
    backStack.clear()
    setRoute(Route.Search)
  }

  fun search(query: String) {
    _browse.update { it.copy(query = query) }
    searchJob?.cancel()
    searchJob = scope.launch {
      delay(350) // Wait for a pause in typing.
      if (query.isBlank()) _browse.update { it.copy(results = emptyList()) }
      else
          loading {
            val results = it.search(query.trim(), shownKeys())
            _browse.update { state -> state.copy(results = results) }
          }
    }
  }

  fun openItem(item: MediaItem) {
    backStack.addLast(_browse.value.route)
    showDetail(item)
  }

  private fun showDetail(item: MediaItem) {
    setRoute(Route.Detail(item))
    _browse.update { it.copy(detail = item, children = emptyList()) }
    launchRoute { loadDetail(item) }
  }

  private suspend fun loadDetail(item: MediaItem) = loading { server ->
    val full = server.item(item.ratingKey)
    val children = if (full.isContainer) server.children(item.ratingKey) else emptyList()
    _browse.update { it.copy(detail = full, children = children) }
  }

  fun back() {
    when (val previous = backStack.removeLastOrNull() ?: return) {
      is Route.Detail -> showDetail(previous.item)
      else -> {
        routeJob?.cancel()
        setRoute(previous)
        _browse.update { it.copy(loading = false) }
      }
    }
  }

  val canGoBack
    get() = backStack.isNotEmpty()

  fun setWatched(item: MediaItem, watched: Boolean) {
    launchRoute {
      loading { it.setWatched(item, watched) }
      loadDetail(item)
    }
  }

  // ---- Playback ----

  /** Who is told about a song or video that isn't Plex's. */
  var outside: Outside? = null

  /**
   * Puts a video that isn't Plex's on the screen, with the player bar, as a film is. [item]'s key begins
   * [OUTSIDE]; nothing is told to Plex about it, and nobody in a room is taken along.
   */
  fun playOutside(item: MediaItem, url: String, headers: Map<String, String>, next: MediaItem? = null) {
    playJob?.cancel()
    endSession(continuing = true)
    networkRetries = 0
    val plan =
        PlaybackPlan(
            item = item, part = Part(file = item.title), url = url, headers = headers,
            session = java.util.UUID.randomUUID().toString(), conversion = null, audio = null, subtitle = null,
            subtitleUrl = null, startMs = 0)
    _playing.value = PlayingState(plan = plan, item = item, durationMs = item.duration, next = next)
    player.load(plan)
    startReporting(plan)
  }

  private val PlayingState.isOutside
    get() = item.ratingKey.startsWith(OUTSIDE)

  fun play(item: MediaItem, fromStart: Boolean = false) {
    val startMs = if (fromStart) 0 else item.viewOffset
    if (shared?.play(item, startMs) == true) return
    startPlayback(item, startMs, _options.value)
  }

  private fun startPlayback(
      item: MediaItem,
      startMs: Long,
      options: PlaybackOptions,
      keepFormat: VideoFormat? = null,
  ) {
    val server = server ?: return
    playJob?.cancel()
    if (_playing.value?.item?.ratingKey != item.ratingKey) networkRetries = 0
    endSession(continuing = true)
    _playing.value =
        PlayingState(item = item, positionMs = startMs, format = keepFormat ?: VideoFormat())
    playJob = scope.launch {
      try {
        val full = server.item(item.ratingKey)
        val plan = planner.plan(server, full, startMs, options)
        val video = plan.part.video
        _playing.value =
            PlayingState(
                plan = plan,
                item = full,
                format = keepFormat ?: VideoFormats.detect(plan.part.file),
                videoWidth = video?.width ?: 0,
                videoHeight = video?.height ?: 0,
                positionMs = startMs,
                durationMs = full.duration,
            )
        player.load(plan)
        startReporting(plan)
        // The film is playing by now: not finding what comes after it mustn't mark it as failed.
        val next =
            try {
              if (full.type == "episode") server.nextEpisode(full) else null
            } catch (_: IOException) {
              null
            } catch (_: IllegalArgumentException) {
              null
            }
        _playing.update { it?.copy(next = next) }
      } catch (e: IOException) {
        _playing.update { it?.copy(error = e.userMessage(), buffering = false) }
      } catch (_: IllegalArgumentException) {
        // (something in the server's reply that nothing could be made of)
        _playing.update { it?.copy(error = "The Plex server sent something this app can't play.", buffering = false) }
      }
    }
  }

  private fun startReporting(plan: PlaybackPlan) {
    reportJob?.cancel()
    reportJob = scope.launch {
      var ticks = 0
      while (true) {
        _playing.update {
          // Once it has failed the player may have nothing loaded and say 0: the place it reached is kept,
          // for "Try again" and for what the server is told.
          if (it == null || it.error != null) it
          else
              it.copy(
                  positionMs = player.positionMs,
                  durationMs = player.durationMs.takeIf { ms -> ms > 0 } ?: it.durationMs,
              )
        }
        // Playing on well past where a dropped connection was retried: the next drop gets its own retry.
        if (networkRetries > 0 && player.positionMs > networkRetryAtMs + RETRY_PROVEN_MS) networkRetries = 0
        if (ticks % REPORT_TICKS == 0) launch { report(plan) }
        ticks++
        delay(TICK_MS)
      }
    }
  }

  private suspend fun report(plan: PlaybackPlan) {
    val state = _playing.value ?: return
    val server = server ?: return
    if (state.error != null || state.isOutside) return
    val timeline =
        when {
          !state.playing -> TimelineState.Paused
          state.buffering -> TimelineState.Buffering
          else -> TimelineState.Playing
        }
    try {
      if (plan.isHls) server.keepConversionAlive(plan.session)
      val ended =
          server.timeline(plan.item, timeline, state.positionMs, state.durationMs, plan.session)
      if (ended != null) {
        // (an answer about a film since replaced says nothing about this one)
        if (_playing.value?.plan !== plan) return
        // The player is about to be emptied, so nothing more is read from it: the position stays where it was.
        reportJob?.cancel()
        player.stop()
        _playing.update { it?.copy(error = ended, playing = false, buffering = false) }
      }
    } catch (_: IOException) {
      // Progress reports are best effort. Losing one must not interrupt the film.
    }
  }

  /** Tells the server playback has ended and frees its converter. */
  private fun endSession(continuing: Boolean) {
    reportJob?.cancel()
    val state = _playing.value ?: return
    val plan = state.plan ?: return
    if (state.isOutside) {
      player.stop()
      if (!continuing) outside?.closed()
      return
    }
    val server = server ?: return
    player.stop()
    scope.launch {
      withContext(NonCancellable) {
        try {
          server.timeline(
              plan.item,
              TimelineState.Stopped,
              state.positionMs,
              state.durationMs,
              plan.session,
          )
          if (plan.isHls) server.stopConversion(plan.session)
          if (!continuing) refreshAfterPlayback(plan.item)
        } catch (_: IOException) {
          // The server drops abandoned sessions by itself.
        }
      }
    }
  }

  private suspend fun refreshAfterPlayback(item: MediaItem) {
    if (_browse.value.route is Route.Detail && _browse.value.detail?.ratingKey == item.ratingKey) {
      loadDetail(item)
    }
    loadHome()
  }

  fun closePlayer() {
    if (_playing.value?.isOutside != true && shared?.close() == true) return
    followClose()
  }

  // ---- Following someone else's film ----

  /** Closes the film without telling anyone. */
  fun followClose() {
    playJob?.cancel()
    endSession(continuing = false)
    _playing.value = null
  }

  fun togglePlaying() {
    _playing.value?.let { setPlaying(!it.playing) }
  }

  fun setPlaying(playing: Boolean) {
    val state = _playing.value ?: return
    if (state.playing == playing) return
    if (!state.isOutside && shared?.setPlaying(playing) == true) return
    followPlaying(playing)
  }

  fun followPlaying(playing: Boolean) {
    val state = _playing.value ?: return
    if (state.playing == playing) return
    player.setPlaying(playing)
    _playing.update { it?.copy(playing = playing) }
    state.plan?.let { scope.launch { report(it) } }
  }

  fun seekTo(positionMs: Long) {
    val state = _playing.value ?: return
    if (!state.isOutside && shared?.seek(positionMs) == true) return
    followSeek(positionMs)
  }

  fun followSeek(positionMs: Long) {
    val state = _playing.value ?: return
    val target = positionMs.coerceIn(0, (state.durationMs - 1_000).coerceAtLeast(0))
    player.seekTo(target)
    _playing.update { it?.copy(positionMs = target) }
  }

  fun seekBy(deltaMs: Long) {
    _playing.value?.let { seekTo(it.positionMs + deltaMs) }
  }

  fun skipMarker() {
    val state = _playing.value ?: return
    val marker = state.skippable ?: return
    // Credits that run to the end of an episode go straight to the next one.
    val atEnd = marker.endTimeOffset >= state.durationMs - 5_000
    if (marker.type == "credits" && atEnd && state.next != null) play(state.next, fromStart = true)
    else seekTo(marker.endTimeOffset)
  }

  /** Starts the film or episode with [ratingKey] on this server, [startMs] in. */
  fun followOpen(ratingKey: String, startMs: Long, playing: Boolean) {
    val server = server ?: return
    scope.launch {
      try {
        val item = server.item(ratingKey)
        startPlayback(item, startMs, _options.value)
        if (!playing) {
          // Paused at the same spot as everyone else, once it has started.
          playJob?.join()
          followPlaying(false)
        }
      } catch (e: IOException) {
        _playing.value = null
      } catch (_: IllegalArgumentException) {
        _playing.value = null
      }
    }
  }

  fun setSpeed(speed: Float) = player.setSpeed(speed)

  /** The Plex server's own id, which is the same for everyone who uses it. */
  val serverId: String?
    get() = server?.machineId

  /** Connects to the server with id [machineId], if this account can use it. */
  suspend fun switchServer(machineId: String): Boolean {
    if (server?.machineId == machineId) return true
    val token = store.get(KEY_TOKEN) ?: return false
    return try {
      val resource = account.servers(token).find { it.clientIdentifier == machineId } ?: return false
      openServer(resource, token)
      server?.machineId == machineId
    } catch (_: IOException) {
      false
    }
  }

  /**
   * This account's own token for the server with id [machineId], which is good on that server only,
   * or null when the server isn't shared with this account.
   */
  suspend fun serverToken(machineId: String): String? {
    val token = store.get(KEY_TOKEN) ?: return null
    return try {
      account.servers(token).find { it.clientIdentifier == machineId }?.accessToken
    } catch (_: IOException) {
      null
    }
  }

  /**
   * This account's token for the server with id [machineId], and whether the account owns that
   * server; null when the server isn't shared with this account. The owner's token is good for
   * everything the account can do, so it is never handed to anyone: see [app.marqueevr.party.Wire.PROOF].
   */
  suspend fun serverAccess(machineId: String): Pair<String, Boolean>? {
    val token = store.get(KEY_TOKEN) ?: return null
    return try {
      val resource = account.servers(token).find { it.clientIdentifier == machineId } ?: return null
      (resource.accessToken ?: token.takeIf { resource.owned })?.let { it to resource.owned }
    } catch (_: IOException) {
      null
    }
  }

  /** Who the server open now is shared with, or null when plex.tv couldn't say. */
  suspend fun sharedUsers(): List<app.marqueevr.plex.SharedUser>? {
    val token = store.get(KEY_TOKEN) ?: return null
    val machine = server?.machineId ?: return null
    return try {
      account.sharedUsers(token, machine)
    } catch (_: IOException) {
      null
    }
  }

  /** True when the server open now lets in someone with [token]. */
  suspend fun serverAccepts(token: String): Boolean = server?.accepts(token) ?: false

  /** The Plex account's own token, handed to StormAmp only once the viewer says yes (stormamp.StormAmpLink). */
  fun plexAccountToken(): String? = store.get(KEY_TOKEN)

  /** The Plex account's name, for others in a room to see. */
  suspend fun accountName(): String? {
    val token = store.get(KEY_TOKEN) ?: return null
    return try {
      account.user(token)
    } catch (_: IOException) {
      null
    }
  }

  fun playNext() {
    if (_playing.value?.isOutside == true) return outside?.nextWanted() ?: Unit
    _playing.value?.next?.let { play(it, fromStart = true) }
  }

  fun selectAudio(id: Long) = changeStreams(audioId = id)

  /** Zero turns subtitles off. */
  fun selectSubtitle(id: Long) = changeStreams(subtitleId = id)

  private fun changeStreams(audioId: Long? = null, subtitleId: Long? = null) {
    val state = _playing.value ?: return
    val plan = state.plan ?: return
    val server = server ?: return
    scope.launch {
      try {
        server.selectStreams(plan.part.id, audioId, subtitleId)
        restart()
      } catch (e: IOException) {
        _playing.update { it?.copy(error = e.userMessage()) }
      }
    }
  }

  // ---- Libraries ----

  private fun shownKeys() = _browse.value.sections.map { it.key }.toSet()

  /**
   * The libraries hidden on [server]: the ones unticked, plus photo libraries not ticked yet, which
   * start hidden so their pictures' videos don't fill Home.
   */
  private fun hiddenLibraries(server: PlexServer, sections: List<LibrarySection>): Set<String> {
    val picks = libraryPicks(server)
    return sections.filter { (picks[it.key] ?: (it.type != "photo")) == false }.map { it.key }.toSet()
  }

  private fun libraryPicks(server: PlexServer): Map<String, Boolean> =
      store.get(KEY_LIBRARIES + server.machineId)
          ?.split(',')
          ?.mapNotNull { pair -> pair.split('=').takeIf { it.size == 2 }?.let { it[0] to (it[1] == "1") } }
          ?.toMap() ?: emptyMap()

  /** Shows or hides the library with [key] in the menu, home rows and search, on this server. */
  fun showLibrary(key: String, shown: Boolean) {
    val server = server ?: return
    val all = _browse.value.allSections
    val picks = libraryPicks(server) + (key to shown)
    val hidden = all.filter { (picks[it.key] ?: (it.type != "photo")) == false }.map { it.key }.toSet()
    // At least one library stays, or there'd be nothing to browse.
    if (all.none { it.key !in hidden }) return
    store.set(
        KEY_LIBRARIES + server.machineId,
        picks.entries.joinToString(",") { "${it.key}=${if (it.value) 1 else 0}" },
    )
    _browse.update { it.copy(sections = all.filter { s -> s.key !in hidden }) }
    scope.launch { loadHome() }
  }

  fun setAccent(hex: String?) {
    val colour = hex?.lowercase()?.takeIf { HEX.matches(it) && it != PLEX_ORANGE }
    _accent.value = colour
    store.set(KEY_ACCENT, colour)
  }

  fun setBarHide(new: BarHide) {
    _barHide.value = new
    store.set(KEY_BAR_HIDE, "$new")
  }

  fun setSharpFilm(on: Boolean) {
    _sharpFilm.value = on
    store.set(KEY_SHARP_FILM, "$on")
  }

  fun setPlainFilm(on: Boolean) {
    _plainFilm.value = on
    store.set(KEY_PLAIN_FILM, "$on")
  }

  fun setPads(new: PadMap) {
    _pads.value = new
    store.set(KEY_PADS, "$new")
  }

  fun setBoost(boost: VolumeBoost) {
    _boost.value = boost
    store.set(KEY_BOOST, boost.name)
    player.setBoost(boost)
  }

  fun setOptions(options: PlaybackOptions) {
    _options.value = options
    store.set(KEY_QUALITY, options.quality.name)
    store.set(KEY_HDR, options.convertHdr.toString())
    if (_playing.value != null) restart()
  }

  private fun restart(forceConversion: Boolean = false) {
    val state = _playing.value ?: return
    val plan = state.plan
    if (state.isOutside && plan != null) {
      // Not Plex's to plan again: the same address, from where it had reached.
      _playing.update { it?.copy(error = null, buffering = true) }
      player.load(plan.copy(startMs = state.positionMs))
      return
    }
    startPlayback(
        state.item,
        state.positionMs,
        _options.value.copy(forceConversion = forceConversion),
        state.format,
    )
  }

  fun retry() {
    networkRetries = 0
    restart()
  }

  fun setFormat(format: VideoFormat) = _playing.update { it?.copy(format = format) }

  /** Moving to another place brings back the screen as it was there. */
  fun setCinema(new: CinemaSettings) {
    val old = _cinema.value
    followCinema(new)
    if (new.environment != old.environment) shared?.placeChanged(new.environment)
  }

  /** Changes the place without telling anyone. */
  fun followCinema(new: CinemaSettings) {
    val settings = screens.change(_cinema.value, new)
    _cinema.value = settings
    // Sliders change this many times a second, so it's saved once they settle.
    saveJob?.cancel()
    saveJob = scope.launch {
      delay(300)
      saveCinema(settings)
    }
  }

  private fun saveCinema(settings: CinemaSettings) {
    store.set(KEY_SCREENS, "$screens")
    store.set(
        KEY_CINEMA,
        with(settings) {
          listOf(
                  environment, seat, screenScale, curve, distance, screenGlow, subtitleScale, yaw,
                  pitch, chair, snacks,
              )
              .joinToString(",")
        },
    )
  }

  // ---- Called by the player ----

  fun onBuffering(buffering: Boolean) = _playing.update { it?.copy(buffering = buffering) }

  fun onVideoSize(width: Int, height: Int) {
    if (width > 0 && height > 0) {
      _playing.update { it?.copy(videoWidth = width, videoHeight = height) }
    }
  }

  fun onEnded() {
    val state = _playing.value
    if (state == null || state.isOutside) return outside?.ended() ?: if (state != null) closePlayer() else Unit
    // Someone else decides what happens next.
    if (shared?.following == true) return
    val next = _playing.value?.next
    if (next != null) play(next, fromStart = true) else closePlayer()
  }

  /** [network] is true when it was the connection that failed, not the file or the playing of it. */
  fun onPlayerError(message: String, network: Boolean = false) {
    val state = _playing.value ?: return outside?.failed(message) ?: Unit
    val plan = state.plan ?: return
    when {
      state.isOutside && !(network && networkRetries == 0) -> _playing.update { it?.copy(error = message, buffering = false) }
      plan.conversion != null -> _playing.update { it?.copy(error = message, buffering = false) }
      // A dropped connection says nothing against the file, so it's started again as it was, where it was,
      // once; converting it would cost the server work and the picture quality for the rest of the film.
      network ->
          if (networkRetries == 0) {
            networkRetries = 1
            networkRetryAtMs = state.positionMs
            restart()
          } else _playing.update { it?.copy(error = message, buffering = false) }
      // A file that should have played but didn't gets a second chance through the server.
      else -> restart(forceConversion = true)
    }
  }

  // ---- Helpers ----

  private fun setRoute(route: Route) = _browse.update { it.copy(route = route, error = null) }

  private fun launchRoute(block: suspend () -> Unit) {
    routeJob?.cancel()
    routeJob = scope.launch { block() }
  }

  private suspend fun loading(block: suspend (PlexServer) -> Unit) {
    val server = server ?: return
    _browse.update { it.copy(loading = true, error = null) }
    val error =
        try {
          block(server)
          null
        } catch (e: IOException) {
          e.userMessage()
        }
    _browse.update { it.copy(loading = false, error = error) }
  }

  private fun loadCinema(): CinemaSettings {
    val saved = store.get(KEY_CINEMA)?.split(',') ?: return CinemaSettings()
    return runCatching {
          CinemaSettings(
              Environment.valueOf(saved[0]),
              Seat.valueOf(saved[1]),
              saved[2].toFloat(),
              saved[3].toFloat(),
              saved[4].toFloat(),
              saved[5].toBoolean(),
              saved[6].toFloat(),
              saved.getOrNull(7)?.toFloat() ?: 0f,
              saved.getOrNull(8)?.toFloat() ?: 0f,
              saved.getOrNull(9)?.toInt() ?: -1,
              saved.getOrNull(10)?.toBoolean() ?: true,
          )
        }
        .getOrDefault(CinemaSettings())
  }

  private fun loadOptions() =
      PlaybackOptions(
          quality = Quality.entries.find { it.name == store.get(KEY_QUALITY) } ?: Quality.Original,
          convertHdr = store.get(KEY_HDR).toBoolean(),
      )

  private fun Throwable.userMessage(): String =
      when (this) {
        is PlexException -> message ?: "Something went wrong with Plex."
        is IOException -> "No connection. Check your network and try again."
        else -> message ?: "Something went wrong."
      }

  companion object {
    /** How the key of something that isn't Plex's begins ([playOutside]). */
    const val OUTSIDE = "outside:"
    private const val KEY_CLIENT = "client_id"
    private const val KEY_TOKEN = "token"
    private const val KEY_SERVER = "server"
    private const val KEY_CINEMA = "cinema"
    private const val KEY_SCREENS = "screens"
    private const val KEY_QUALITY = "quality"
    private const val KEY_ACCENT = "menu_colour"
    private const val KEY_BAR_HIDE = "player_bar_hides"
    private const val KEY_SHARP_FILM = "film_on_own_layer"
    private const val KEY_PADS = "controller_buttons"
    private const val KEY_PLAIN_FILM = "just_the_film"
    private const val KEY_LIBRARIES = "libraries_"
    private val HEX = Regex("#[0-9a-f]{6}")

    /** The menus' colour unless another is picked. */
    const val PLEX_ORANGE = "#e5a00d"
    private const val KEY_BOOST = "volume_boost"
    private const val KEY_HDR = "convert_hdr"
    private const val PAGE_SIZE = 60
    private const val TICK_MS = 500L
    private const val REPORT_TICKS = 20 // every 10 seconds
    private const val RETRY_PROVEN_MS = 10_000L
  }
}
