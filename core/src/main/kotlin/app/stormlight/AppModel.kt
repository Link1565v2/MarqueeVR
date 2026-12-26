package app.stormlight

import app.stormlight.cinema.BarHide
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.Environment
import app.stormlight.cinema.ScreenMemory
import app.stormlight.cinema.Seat
import app.stormlight.cinema.VideoFormat
import app.stormlight.cinema.VideoFormats
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.playback.PlaybackOptions
import app.stormlight.playback.PlaybackPlan
import app.stormlight.playback.PlaybackPlanner
import app.stormlight.playback.Quality
import app.stormlight.plex.ClientIdentity
import app.stormlight.plex.Hub
import app.stormlight.plex.LibrarySection
import app.stormlight.plex.Marker
import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import app.stormlight.plex.Part
import app.stormlight.plex.PhotoKind
import app.stormlight.plex.HomeUser
import app.stormlight.plex.PLEX_TOKEN_HEADER
import app.stormlight.plex.PlexAccount
import app.stormlight.plex.PlexException
import app.stormlight.plex.PlexHttp
import app.stormlight.plex.PlexResource
import app.stormlight.plex.PlexServer
import app.stormlight.plex.PlexUser
import app.stormlight.plex.TimelineState
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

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
 * Something that isn't Plex's using the player (StormAmp's music and videos, the viewer's own files): told what
 * the player does with it.
 * A song plays with nothing in [AppModel.playing]; a video is there like a film ([AppModel.playOutside]).
 */
interface Outside {
  fun ended()

  fun failed(message: String)

  /** The viewer asked for what comes after this video. */
  fun nextWanted() {}

  /** The video was closed, by the viewer or by a film starting. */
  fun closed() {}

  /** Where the video has reached: every few seconds, when it is paused, and as it closes. */
  fun progress(item: MediaItem, positionMs: Long, durationMs: Long) {}

  /** What to tell the viewer when the player says [message]: whoever supplied the video may know better why. */
  fun explain(message: String): String = message

  /** The viewer picked subtitles, or switched them off. */
  fun subtitlesPicked(on: Boolean) {}
}

enum class VolumeBoost(val label: String, val decibels: Int) {
  Off("Off", 0),
  Medium("Medium", 6),
  High("High", 12),
}

sealed interface Route {
  /** [note]: why they are asked to sign in again. */
  data class SignIn(val code: String? = null, val error: String? = null, val note: String? = null) : Route

  /**
   * "Who's watching?": the people of the account's Plex Home, to choose from. [asking] is the one whose PIN is
   * being entered, and [digits] how much of it there is; the PIN itself is kept out of here.
   */
  data class Who(
      val people: List<HomeUser> = emptyList(),
      val busy: Boolean = true,
      val error: String? = null,
      val asking: HomeUser? = null,
      val digits: Int = 0,
      /** Someone is watching already, and can stay who they are. */
      val canLeave: Boolean = false,
      /** "Always ask" is picked on the page, not "Always use this user". It counts once someone is let in. */
      val ask: Boolean = false,
  ) : Route

  data class PickServer(
      val servers: List<PlexResource> = emptyList(),
      val busy: Boolean = true,
      val error: String? = null,
  ) : Route

  data object Home : Route

  data class Library(val section: LibrarySection) : Route

  /** An album of a photo library: photos, videos and albums inside it. */
  data class Album(val item: MediaItem) : Route

  data object Search : Route

  data object Together : Route

  data class Detail(val item: MediaItem) : Route
}

data class Grid(
    val items: List<MediaItem> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val sort: String = "titleSort:asc",
    /** What of a photo library is listed. */
    val kind: PhotoKind = PhotoKind.Photos,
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

/** The account's Plex Home, as far as this device knows it. */
data class HomeState(
    val people: List<HomeUser> = emptyList(),
    /** Who was chosen; null when nobody has been, or there is nobody to choose between. */
    val watching: HomeUser? = null,
    /** Whether "Who's watching?" comes up each time the app starts. */
    val askAtStart: Boolean = false,
) {
  /** There is someone to switch to, or back to. */
  val shared
    get() = people.size > 1 || watching != null
}

/** Who is watching, as this device remembers it. Kept in [Store], which holds the main sign-in the same way. */
@Serializable
private data class Watching(
    val user: HomeUser,
    /** The account the device is linked to, which uses the main sign-in. */
    val main: Boolean = false,
    /** Anyone else's own token. */
    val token: String? = null,
) {
  override fun toString() = "Watching(${user.key}, main=$main)"
}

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
    /** Something worth knowing that doesn't stop the film (its sound can't be played here, say). */
    val note: String? = null,
) {
  /** Not from the Plex server: StormAmp's, or a file of the viewer's own. */
  val isOutside
    get() = item.ratingKey.startsWith(AppModel.OUTSIDE)

  /** A picture that stays, shown by [PhotoShow]. */
  val isPhoto
    get() = item.type == "photo"

  /** The intro or credits section playing right now, if the server has found one. */
  val skippable: Marker?
    get() =
        item.markers.firstOrNull {
          (it.type == "intro" || it.type == "credits") &&
              positionMs in it.startTimeOffset until it.endTimeOffset
        }
}

/** How clearing Plex's Continue Watching goes. */
sealed interface PlexClearing {
  data object Idle : PlexClearing

  data object Busy : PlexClearing

  data class Done(val count: Int) : PlexClearing

  data class Failed(val message: String) : PlexClearing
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
  // ---- Who is watching ----

  /** The person chosen in the Plex Home. Null: the account itself, with no Home to choose from (or none chosen yet). */
  private var watching: Watching? =
      store.get(KEY_WATCHING)?.let { runCatching { PlexHttp.json.decodeFromString<Watching>(it) }.getOrNull() }
          // (anyone but the main user is nobody without a token of their own: never the main user instead)
          ?.takeIf { it.main || !it.token.isNullOrEmpty() }

  /** The device is linked to an account, but nobody has been chosen yet: nothing is asked of Plex for anyone. */
  @Volatile
  var choosing: Boolean =
      store.get(KEY_TOKEN) != null && (store.get(KEY_ASK) != null || (watching == null && store.get(KEY_ALONE) == null))
    private set

  /**
   * Whose settings [mine] are: empty for the first main user of this device (their settings are where they always
   * were), otherwise a Plex id, or [NOBODY].
   */
  @Volatile
  var person: String = if (choosing && store.get(KEY_ASK) != null) NOBODY else store.get(KEY_PERSON).orEmpty()
    private set

  /**
   * [store], for what belongs to a person and not to the device: hidden libraries, incognito, their places in
   * their own files, saved file servers and friends' houses. Someone else in the Home has their own.
   */
  val mine: Store =
      object : Store {
        private fun own(key: String) = person.let { if (it.isEmpty()) key else "$key@$it" }

        override fun get(key: String) = store.get(own(key))

        override fun set(key: String, value: String?) = store.set(own(key), value)
      }

  private val _home =
      MutableStateFlow(HomeState(watching = watching?.user, askAtStart = store.get(KEY_ASK) != null))
  val home: StateFlow<HomeState> = _home.asStateFlow()

  /** Whose the main sign-in is; asked for when the page of people is. */
  private var owner: PlexUser? = null

  /** The PIN as far as it has been entered. Never stored, shown or put in a message. */
  private var pin = ""
  private var whoJob: Job? = null

  /** Everything being done for the person watching, which ends when they do: no late reply reaches the next one. */
  private var personal = personalScope()

  private fun personalScope() = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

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

  private val _menuOver = MutableStateFlow(false)
  /**
   * The menu was asked for while a film or a song is on (Menu on the player bar): it shows in the bar's place,
   * with the film or song carrying on behind it, until it is put away again or something else is played.
   */
  val menuOver: StateFlow<Boolean> = _menuOver.asStateFlow()

  fun showMenu(over: Boolean) {
    _menuOver.value = over
  }

  /** Photos on the screen, from Plex or the viewer's own. */
  val photos = PhotoShow(scope, this, store)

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
   * around it (see [app.stormlight.cinema.PlainView]). Only versions with a flat screen offer it.
   */
  val plainFilm: StateFlow<Boolean> = _plainFilm.asStateFlow()

  private val _incognito = MutableStateFlow(mine.get(KEY_INCOGNITO) == "true")
  /** While on, nothing of what is watched is kept here or told to Plex or StormAmp. Stays on until switched off. */
  val incognito: StateFlow<Boolean> = _incognito.asStateFlow()

  /** The key of the video open that began, or went on, in incognito: it stays unrecorded until it is closed. */
  private var unrecorded: String? = null

  private val _plexClearing = MutableStateFlow<PlexClearing>(PlexClearing.Idle)
  val plexClearing: StateFlow<PlexClearing> = _plexClearing.asStateFlow()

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
  private val personHooks = ArrayList<() -> Unit>()
  private val historyHooks = ArrayList<() -> Unit>()

  /** How many times a dropped connection has been answered by starting the film again where it was. */
  private var networkRetries = 0
  private var networkRetryAtMs = 0L

  fun start() {
    player.setBoost(boost.value)
    if (store.get(KEY_TOKEN) == null) signIn() else if (choosing) whoIsWatching() else pickServer(autoConnect = true)
  }

  // ---- Account ----

  fun signIn(note: String? = null) {
    signInJob?.cancel()
    signInJob = scope.launch {
      while (true) {
        setRoute(Route.SignIn(note = note))
        val pin =
            try {
              account.createPin()
            } catch (e: Exception) {
              setRoute(Route.SignIn(error = e.userMessage(), note = note))
              return@launch
            }
        setRoute(Route.SignIn(code = pin.code, note = note))
        // Codes expire after a while. Fetch a new one so the screen never shows a dead code.
        val token = account.awaitToken(pin) ?: continue
        store.set(KEY_TOKEN, token)
        choosing = true
        whoIsWatching()
        return@launch
      }
    }
  }

  /**
   * Has [hook] run whenever the viewer signs out or someone else in the Plex Home takes over, while the sign-in is
   * still there to use: for whatever else was signed in with it or belongs to this person (StormAmp, a room,
   * pictures).
   */
  fun onSignOut(hook: () -> Unit) {
    signOutHooks += hook
  }

  /** Has [hook] run once someone else is watching, or nobody is: what is kept in [mine] is now that person's. */
  fun onPersonChange(hook: () -> Unit) {
    personHooks += hook
  }

  fun signOut() = signOut(null)

  private fun signOut(note: String?) {
    // One that fails mustn't keep the rest, or the sign-out itself, from happening.
    signOutHooks.forEach { runCatching(it) }
    // Closed outright, not through a room: a room may choose to keep the film open, and it's ending here.
    endPerson()
    signInJob?.cancel()
    whoJob?.cancel()
    // In a Home, whoever signs out may be a child: the main user's saved servers and history aren't theirs to find.
    if (_home.value.shared) store.set(KEY_PERSON, NOBODY)
    listOf(KEY_TOKEN, KEY_SERVER, KEY_WATCHING, KEY_ALONE, KEY_ASK).forEach { store.set(it, null) }
    watching = null
    owner = null
    choosing = false
    _home.value = HomeState()
    nowPerson(store.get(KEY_PERSON).orEmpty())
    signIn(note)
  }

  /** Ends all that was going on for the person watching, and takes everything of theirs off the screen. */
  private fun endPerson() {
    followClose()
    personal.cancel()
    personal = personalScope()
    server = null
    pin = ""
    backStack.clear()
    _plexClearing.value = PlexClearing.Idle
    _browse.value = BrowseState()
  }

  /** [mine] is [name]'s from here. */
  private fun nowPerson(name: String) {
    person = name
    _incognito.value = mine.get(KEY_INCOGNITO) == "true"
    personHooks.forEach { runCatching(it) }
  }

  /** The token of whoever is watching. Null while nobody is: the main sign-in never stands in for someone. */
  private fun token(): String? = if (choosing) null else watching?.token ?: store.get(KEY_TOKEN)

  // ---- The Plex Home ----

  /** The viewer wants to switch user, or somebody has to be chosen: shows who there is. */
  fun whoIsWatching() = whoIsWatching(null)

  private fun whoIsWatching(note: String?) {
    val main = store.get(KEY_TOKEN) ?: return signIn()
    whoJob?.cancel()
    pin = ""
    val known = _home.value.people
    // Someone with no Home sees what they always did.
    val quiet = choosing && known.isEmpty() && watching == null && note == null
    setRoute(if (quiet) Route.PickServer() else Route.Who(known, busy = true, error = note, canLeave = !choosing, ask = _home.value.askAtStart))
    whoJob = scope.launch {
      try {
        val (people, me) =
            coroutineScope {
              val people = async { account.homeUsers(main) }
              val me = async { account.me(main) }
              people.await() to me.await()
            }
        owner = me
        _home.update { it.copy(people = people) }
        // (a managed user left over from a Home that is gone doesn't become the main user by themselves)
        if (people.size <= 1 && (watching == null || watching?.main == true)) alone(me)
        else setRoute(Route.Who(people, busy = false, error = note, canLeave = !choosing, ask = _home.value.askAtStart))
      } catch (e: PlexException) {
        when {
          e.status == 401 -> signOut(ENDED)
          // Plex wouldn't say, for an account that never had a Home here: carry on as before there were any.
          quiet && e.status != 429 -> alone(null)
          else -> setRoute(Route.Who(known, busy = false, error = e.userMessage(), canLeave = !choosing, ask = _home.value.askAtStart))
        }
      } catch (e: IOException) {
        setRoute(Route.Who(known, busy = false, error = e.userMessage(), canLeave = !choosing, ask = _home.value.askAtStart))
      }
    }
  }

  /** There is nobody to choose between. [me] is null when that isn't known for sure, so it's asked again next time. */
  private fun alone(me: PlexUser?) {
    if (me != null) store.set(KEY_ALONE, "true")
    val id = me?.id ?: me?.uuid.orEmpty()
    val name =
        if (id.isEmpty()) person
        else if (person == NOBODY) personOf(id, main = true)
        // (never in a Home here: the settings are the device's, whichever account it is linked to)
        else "".also { store.set(KEY_FIRST, id) }
    store.set(KEY_WATCHING, null)
    watching = null
    choosing = false
    _home.update { it.copy(watching = null) }
    store.set(KEY_PERSON, name.ifEmpty { null })
    // (a file of their own may be playing, which signing in doesn't stop)
    nowPerson(name)
    pickServer(autoConnect = true)
  }

  /** What [person] is for the user with [id]. The first main user here keeps the settings there were before any others. */
  private fun personOf(id: String, main: Boolean): String {
    val first = store.get(KEY_FIRST)
    if (first == null && main && id.isNotEmpty()) store.set(KEY_FIRST, id)
    return if (main && (first == null || first == id) || first != null && first == id) "" else id
  }

  /** One of the people on the page is picked: their PIN is asked for first, if they have one. */
  fun chooseUser(user: HomeUser) {
    val page = _browse.value.route as? Route.Who ?: return
    if (page.busy) return
    pin = ""
    when {
      !choosing && user.key == watching?.user?.key -> {
        setAskAtStart(page.ask)
        leaveWho()
      }
      user.hasPin -> setRoute(page.copy(asking = user, digits = 0, error = null))
      else -> switchTo(user)
    }
  }

  /**
   * "Always ask" or "Always use this user", on the page. Kept only when someone is let in: were it kept at once,
   * it would be a way past the PIN of whoever watched last, by starting the app again.
   */
  fun askOnPage(on: Boolean) {
    val page = _browse.value.route as? Route.Who ?: return
    if (!page.busy) setRoute(page.copy(ask = on))
  }

  /** More of the PIN. Its last digit sends it. */
  fun typePin(text: String) {
    val page = _browse.value.route as? Route.Who ?: return
    val user = page.asking ?: return
    if (page.busy) return
    pin = (pin + text.filter { it in '0'..'9' }).take(PIN_LENGTH)
    setRoute(page.copy(digits = pin.length, error = null))
    if (pin.length == PIN_LENGTH) switchTo(user)
  }

  fun erasePin() {
    val page = _browse.value.route as? Route.Who ?: return
    if (page.busy || page.asking == null) return
    pin = pin.dropLast(1)
    setRoute(page.copy(digits = pin.length, error = null))
  }

  /** Back from the PIN to the people, and from there to where they were, if anyone was watching. */
  fun leaveWho() {
    val page = _browse.value.route as? Route.Who ?: return
    pin = ""
    whoJob?.cancel()
    when {
      page.asking != null -> setRoute(page.copy(asking = null, digits = 0, error = null, busy = false))
      choosing -> Unit
      server != null -> openHome()
      else -> pickServer(autoConnect = true)
    }
  }

  private fun switchTo(user: HomeUser) {
    val main = store.get(KEY_TOKEN) ?: return signIn()
    val page = _browse.value.route as? Route.Who ?: return
    val given = pin.takeIf { page.asking != null }
    setRoute(page.copy(busy = true, error = null))
    whoJob?.cancel()
    whoJob = scope.launch {
      fun failed(message: String, asking: HomeUser? = page.asking) {
        pin = ""
        setRoute(page.copy(busy = false, digits = 0, asking = asking, error = message))
      }
      try {
        // Asked for the main user too: it is Plex that checks their PIN.
        val token = account.switchUser(main, user, given)
        val own = owner?.let(user::isSame) == true
        become(Watching(user, main = own, token = if (own) null else token), personOf(user.id ?: user.key, own))
        setAskAtStart(page.ask)
      } catch (e: PlexException) {
        when {
          e.code == PlexAccount.WRONG_PIN ->
              failed(if (given == null) "${user.name} has a PIN. Enter it to carry on." else "That PIN isn't right. Try again.", user)
          e.status == 401 -> signOut(ENDED)
          e.status == 404 -> failed("${user.name} isn't in your Plex Home any more.", null)
          else -> failed(e.userMessage())
        }
      } catch (e: IOException) {
        failed(e.userMessage())
      }
    }
  }

  private fun become(next: Watching, name: String) {
    // The same person as last time (asked at the start, say) keeps their StormAmp.
    if (name != store.get(KEY_PERSON).orEmpty()) signOutHooks.forEach { runCatching(it) }
    endPerson()
    watching = next
    choosing = false
    store.set(KEY_WATCHING, PlexHttp.json.encodeToString(next))
    store.set(KEY_PERSON, name.ifEmpty { null })
    store.set(KEY_ALONE, null)
    _home.update { it.copy(watching = next.user) }
    nowPerson(name)
    pickServer(autoConnect = true)
  }

  /** The person watching can't go on (they left the Home, or their sign-in ended): somebody has to be chosen. */
  private fun nobody(note: String) {
    endPerson()
    choosing = true
    nowPerson(NOBODY)
    whoIsWatching(note)
  }

  /** Looks at the Home again once a server is open, for who is in it now and what they are called. */
  private suspend fun refreshHome() {
    val main = store.get(KEY_TOKEN) ?: return
    val people =
        try {
          account.homeUsers(main)
        } catch (_: IOException) {
          return // It's asked again when the page is opened.
        }
    _home.update { it.copy(people = people) }
    if (people.size > 1) store.set(KEY_ALONE, null)
    val now = watching ?: return
    val same = people.find { it.key == now.user.key }
    if (same == null) {
      if (!now.main && people.isNotEmpty()) nobody("${now.user.name} isn't in your Plex Home any more.")
    } else if (same != now.user) {
      watching = now.copy(user = same).also { store.set(KEY_WATCHING, PlexHttp.json.encodeToString(it)) }
      _home.update { it.copy(watching = same) }
    }
  }

  /** Whether "Who's watching?" comes up each time the app starts. */
  fun setAskAtStart(on: Boolean) {
    store.set(KEY_ASK, if (on) "true" else null)
    _home.update { it.copy(askAtStart = on) }
  }

  fun pickServer(autoConnect: Boolean = false) {
    val token = token() ?: return whoIsWatching()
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
                error = if (servers.isEmpty()) noServers() else null,
            ),
        )
        if (autoConnect && choice != null) openServer(choice, token)
      } catch (e: PlexException) {
        if (e.status == 401) watching?.takeIf { !it.main }?.let { nobody("${it.user.name}'s sign-in has ended. Choose who's watching again.") } ?: signOut(ENDED)
        else setRoute(Route.PickServer(busy = false, error = e.userMessage()))
      } catch (e: IOException) {
        setRoute(Route.PickServer(busy = false, error = e.userMessage()))
      }
    }
  }

  private fun noServers() =
      watching?.takeIf { !it.main }?.let { "${it.user.name} can't open any Plex server yet. Share a library with them in Plex first." }
          ?: "This Plex account has no servers."

  fun connect(resource: PlexResource) {
    val token = token() ?: return whoIsWatching()
    launchRoute { openServer(resource, token) }
  }

  private suspend fun openServer(resource: PlexResource, token: String) {
    val picker = _browse.value.route as? Route.PickServer ?: Route.PickServer()
    setRoute(picker.copy(busy = true, error = null))
    try {
      val connected = account.connect(resource, token)
      // (asked for by a room, say, as someone else took over: this sign-in isn't theirs)
      if (token != token()) return
      server = connected
      store.set(KEY_SERVER, resource.clientIdentifier)
      val sections = connected.sections()
      if (server !== connected) return
      val hidden = hiddenLibraries(connected, sections)
      _browse.update {
        BrowseState(
            route = Route.Home,
            serverName = connected.name,
            sections = sections.filter { s -> s.key !in hidden },
            allSections = sections,
        )
      }
      personal.launch { refreshHome() }
      loadHome()
    } catch (e: IOException) {
      if (token == token()) setRoute(picker.copy(busy = false, error = e.userMessage()))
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
    _browse.update {
      if (section.type == "photo") it.copy(grid = Grid(sort = photoSort, kind = PhotoKind.Photos))
      else it.copy(grid = Grid(sort = filmSort))
    }
    loadMore()
  }

  /** How the lists were last sorted: photos have a choice of their own, at first the newest taken. */
  private var filmSort = Grid().sort
  private var photoSort = BY_DAY

  /** What of the open photo library to list. */
  fun setPhotoKind(kind: PhotoKind) {
    gridJob?.cancel()
    _browse.update { it.copy(grid = Grid(sort = if (kind == PhotoKind.Albums && photoSort == BY_DAY) BY_ADDED else photoSort, kind = kind)) }
    loadMore()
  }

  fun setSort(sort: String) {
    gridJob?.cancel()
    if ((_browse.value.route as? Route.Library)?.section?.type == "photo") photoSort = sort else filmSort = sort
    _browse.update { it.copy(grid = Grid(sort = sort, kind = it.grid.kind)) }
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
    gridJob = personal.launch {
      try {
        val page = server.browse(section, grid.sort, grid.items.size, PAGE_SIZE, grid.kind)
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
    searchJob = personal.launch {
      delay(350) // Wait for a pause in typing.
      if (query.isBlank()) _browse.update { it.copy(results = emptyList()) }
      else
          loading {
            val results = it.search(query.trim(), shownKeys())
            _browse.update { state -> state.copy(results = results) }
          }
    }
  }

  /** Opens [item]'s page, or shows it, if it is a photo: [among] are the ones around it. */
  fun openItem(item: MediaItem, among: List<MediaItem> = listOf(item)) {
    if (item.isPhoto) return showPlexPhoto(item, among)
    backStack.addLast(_browse.value.route)
    if (item.isAlbum) showAlbum(item) else showDetail(item)
  }

  private fun showAlbum(album: MediaItem) {
    setRoute(Route.Album(album))
    _browse.update { it.copy(children = emptyList()) }
    launchRoute {
      loading { server ->
        val inside = server.children(album.ratingKey)
        _browse.update { it.copy(children = inside) }
      }
    }
  }

  private fun showPlexPhoto(item: MediaItem, among: List<MediaItem>) {
    val server = server ?: return
    if (_roomGuest.value) {
      _browse.update { it.copy(error = "Only the host chooses what plays in a room. Leave the room to look at photos.") }
      return
    }
    val state = _browse.value
    val photos = among.filter { it.isPhoto }
    fun of(photo: MediaItem): Photo {
      val part = photo.media.firstOrNull()?.parts?.firstOrNull()
      val format = VideoFormats.detect(part?.file ?: photo.title)
      return Photo(photo.ratingKey, photo.title, photo.originallyAvailableAt.orEmpty(), format) {
        // (some lists leave out where the file is)
        val known = part ?: server.item(photo.ratingKey).media.firstOrNull()?.parts?.firstOrNull()
        Photo.Address(server.photoUrl(photo, known), server.requestHeaders())
      }
    }
    // A library's grid holds only as much as has been scrolled to.
    val section = (state.route as? Route.Library)?.section
    val grid = state.grid
    val whole = section != null && among === grid.items && photos.size == among.size
    this.photos.open(
        photos.map(::of), photos.indexOf(item),
        count = if (whole) grid.total else photos.size,
        more = if (!whole) null else { from -> server.browse(section!!, grid.sort, from, PAGE_SIZE, grid.kind).items.map(::of) })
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
    if (_browse.value.route is Route.Who) return leaveWho()
    when (val previous = backStack.removeLastOrNull() ?: return) {
      is Route.Detail -> showDetail(previous.item)
      is Route.Album -> showAlbum(previous.item)
      else -> {
        routeJob?.cancel()
        setRoute(previous)
        _browse.update { it.copy(loading = false) }
      }
    }
  }

  val canGoBack
    get() = (_browse.value.route as? Route.Who)?.let { it.asking != null || it.canLeave } ?: backStack.isNotEmpty()

  fun setWatched(item: MediaItem, watched: Boolean) {
    launchRoute {
      loading { it.setWatched(item, watched) }
      loadDetail(item)
    }
  }

  // ---- History and incognito ----

  fun setIncognito(on: Boolean) {
    _incognito.value = on
    mine.set(KEY_INCOGNITO, if (on) "true" else null)
    if (on) unrecorded = _playing.value?.item?.ratingKey
  }

  /** Whether how far the open video has got may be kept or told to anyone. */
  private val recording
    get() = !_incognito.value && unrecorded.let { it == null || it != _playing.value?.item?.ratingKey }

  /** A video starts, or starts again: one that was private stays so. */
  private fun beginRecord(item: MediaItem) {
    unrecorded = item.ratingKey.takeIf { _incognito.value || it == unrecorded }
  }

  /** Has [hook] run when the viewer clears this device's history: for whatever else remembers what was watched. */
  fun onClearHistory(hook: () -> Unit) {
    historyHooks += hook
  }

  /** Forgets what was watched and searched for on this device. Nothing on a Plex server changes. */
  fun clearHistory() {
    historyHooks.forEach { runCatching(it) }
    searchJob?.cancel()
    _browse.update { it.copy(query = "", results = emptyList()) }
  }

  /**
   * Empties this account's Continue Watching on the server, for all its Plex apps. What is marked watched, and
   * how far each film got, stay with the films.
   */
  fun clearContinueWatching() {
    val server = server ?: return
    if (_plexClearing.value == PlexClearing.Busy) return
    _plexClearing.value = PlexClearing.Busy
    personal.launch {
      _plexClearing.value =
          try {
            PlexClearing.Done(server.clearContinueWatching())
          } catch (e: IOException) {
            PlexClearing.Failed(e.userMessage())
          }
      loadHome()
    }
  }

  /** The page that shows how clearing went is opened afresh. */
  fun forgetClearing() {
    if (_plexClearing.value != PlexClearing.Busy) _plexClearing.value = PlexClearing.Idle
  }

  // ---- Playback ----

  /** Who is told about a song or video that isn't Plex's. */
  var outside: Outside? = null

  /**
   * Puts a video that isn't Plex's on the screen, with the player bar, as a film is. [item]'s key begins
   * [OUTSIDE]; nothing is told to Plex about it, and nobody in a room is taken along. [url] may also be the
   * path of a file on this device. [subtitles] are files beside the video, each with its address as its key;
   * the tracks inside the video are added once the player has read them ([onTracks]). [owner] is told how it goes.
   */
  fun playOutside(
      item: MediaItem,
      url: String,
      headers: Map<String, String>,
      next: MediaItem? = null,
      startMs: Long = 0,
      format: VideoFormat = VideoFormat(),
      subtitles: List<MediaStream> = emptyList(),
      subtitle: MediaStream? = null,
      owner: Outside? = outside,
  ) {
    playJob?.cancel()
    endSession(continuing = true)
    networkRetries = 0
    videoOwner = owner
    beginRecord(item)
    val plan =
        PlaybackPlan(
            item = item, part = Part(file = item.title, streams = subtitles), url = url, headers = headers,
            session = UUID.randomUUID().toString(), conversion = null, audio = null, subtitle = subtitle,
            subtitleUrl = subtitle?.key, startMs = startMs)
    _playing.value =
        PlayingState(
            plan = plan, item = item, format = format, positionMs = startMs, durationMs = item.duration, next = next)
    player.load(plan)
    startReporting(plan)
  }

  // ---- Photos, for PhotoShow ----

  /** A photo is about to be loaded. The one before it, if there is one, stays on the screen meanwhile. */
  internal fun photoComing(item: MediaItem, owner: Outside) {
    val before = _playing.value
    if (before?.isPhoto != true) {
      playJob?.cancel()
      endSession(continuing = true)
    }
    networkRetries = 0
    videoOwner = owner
    beginRecord(item)
    _playing.value =
        if (before?.isPhoto == true) before.copy(item = item, buffering = true, error = null) else PlayingState(item = item)
  }

  internal fun showPhoto(item: MediaItem, url: String, headers: Map<String, String>, format: VideoFormat) {
    // (closed, or something else playing, while its address was found)
    if (_playing.value?.item !== item) return
    val plan =
        PlaybackPlan(
            item = item, part = Part(file = item.title), url = url, headers = headers, session = UUID.randomUUID().toString(),
            conversion = null, audio = null, subtitle = null, subtitleUrl = null, startMs = 0)
    _playing.update { it?.copy(plan = plan, format = format, buffering = true) }
    player.load(plan)
  }

  /** A photo that couldn't even be asked for. */
  internal fun photoFailed(item: MediaItem, message: String, owner: Outside) {
    if (_playing.value?.isPhoto != true) return
    videoOwner = owner
    player.stop()
    _playing.value = PlayingState(item = item, buffering = false, error = message)
  }

  /** Whose the video from [playOutside] is. */
  private var videoOwner: Outside? = null

  /**
   * The audio and subtitle tracks the player found inside the video, for one that isn't Plex's (Plex lists its
   * own). In the file's order; the one playing is marked selected. [note]: see [PlayingState.note].
   */
  fun onTracks(found: List<MediaStream>, note: String? = null) {
    val state = _playing.value ?: return
    val plan = state.plan ?: return
    if (!state.isOutside || state.isPhoto) return
    // Loading it again for another track reports them again: the list, and what was picked from it, stay.
    if (plan.part.streams.any { !it.isExternal }) return
    val part = plan.part.copy(streams = found + plan.part.streams)
    _playing.update {
      it?.copy(plan = plan.copy(part = part, audio = part.selectedAudio), note = note)
    }
  }

  fun play(item: MediaItem, fromStart: Boolean = false) {
    _menuOver.value = false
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
    beginRecord(item)
    _playing.value =
        PlayingState(item = item, positionMs = startMs, format = keepFormat ?: VideoFormat())
    playJob = personal.launch {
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
    if (state.isOutside) {
      if (state.error == null && recording) videoOwner?.progress(state.item, state.positionMs, state.durationMs)
      return
    }
    val server = server ?: return
    if (state.error != null) return
    val timeline =
        when {
          !state.playing -> TimelineState.Paused
          state.buffering -> TimelineState.Buffering
          else -> TimelineState.Playing
        }
    try {
      if (plan.isHls) server.keepConversionAlive(plan.session)
      if (!recording) return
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
    if (state.isPhoto) {
      player.stop()
      videoOwner?.closed()
      return
    }
    val plan = state.plan ?: return
    if (state.isOutside) {
      player.stop()
      if (recording) videoOwner?.progress(state.item, state.positionMs, state.durationMs)
      if (!continuing) videoOwner?.closed()
      return
    }
    val server = server ?: return
    val recorded = recording
    player.stop()
    scope.launch {
      withContext(NonCancellable) {
        try {
          if (recorded) server.timeline(
              plan.item,
              TimelineState.Stopped,
              state.positionMs,
              state.durationMs,
              plan.session,
          )
          if (plan.isHls) server.stopConversion(plan.session)
          if (!continuing && server === this@AppModel.server) refreshAfterPlayback(plan.item)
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
    unrecorded = null
    _playing.value = null
    _menuOver.value = false
  }

  /** For a photo: starts or stops the slideshow. */
  fun togglePlaying() {
    if (_playing.value?.isPhoto == true) return photos.toggleSlideshow()
    _playing.value?.let { setPlaying(!it.playing) }
  }

  fun setPlaying(playing: Boolean) {
    val state = _playing.value ?: return
    if (state.isPhoto) {
      // The headset taken off, or the app left: the photo waits.
      if (!playing) photos.setSlideshow(false)
      return
    }
    if (state.playing == playing) return
    if (!state.isOutside && shared?.setPlaying(playing) == true) return
    followPlaying(playing)
  }

  fun followPlaying(playing: Boolean) {
    val state = _playing.value ?: return
    if (state.playing == playing) return
    player.setPlaying(playing)
    _playing.update { it?.copy(playing = playing) }
    state.plan?.let { personal.launch { report(it) } }
  }

  fun seekTo(positionMs: Long) {
    val state = _playing.value ?: return
    if (state.isPhoto) return
    if (!state.isOutside && shared?.seek(positionMs) == true) return
    followSeek(positionMs)
  }

  fun followSeek(positionMs: Long) {
    val state = _playing.value ?: return
    val target = positionMs.coerceIn(0, (state.durationMs - 1_000).coerceAtLeast(0))
    player.seekTo(target)
    _playing.update { it?.copy(positionMs = target) }
  }

  /** For a photo: on to the next, or back to the one before. */
  fun seekBy(deltaMs: Long) {
    if (_playing.value?.isPhoto == true) return photos.step(if (deltaMs < 0) -1 else 1)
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
    personal.launch {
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
    val token = token() ?: return false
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
    val token = token() ?: return null
    return try {
      account.servers(token).find { it.clientIdentifier == machineId }?.accessToken?.takeIf { token == token() }
    } catch (_: IOException) {
      null
    }
  }

  /**
   * This account's token for the server with id [machineId], and whether the account owns that
   * server; null when the server isn't shared with this account. The owner's token is good for
   * everything the account can do, so it is never handed to anyone: see [app.stormlight.party.Wire.PROOF].
   */
  suspend fun serverAccess(machineId: String): Pair<String, Boolean>? {
    val token = token() ?: return null
    return try {
      val resource = account.servers(token).find { it.clientIdentifier == machineId } ?: return null
      (resource.accessToken ?: token.takeIf { resource.owned })?.takeIf { token == token() }?.let { it to resource.owned }
    } catch (_: IOException) {
      null
    }
  }

  /** Who the server open now is shared with, or null when plex.tv couldn't say. */
  suspend fun sharedUsers(): List<app.stormlight.plex.SharedUser>? {
    val token = token() ?: return null
    val machine = server?.machineId ?: return null
    return try {
      account.sharedUsers(token, machine).takeIf { token == token() }
    } catch (_: IOException) {
      null
    }
  }

  /** True when the server open now lets in someone with [token]. */
  suspend fun serverAccepts(token: String): Boolean = server?.accepts(token) ?: false

  /** The token of whoever is watching, handed to StormAmp only once they say yes (stormamp.StormAmpLink). */
  fun plexAccountToken(): String? = token()

  /** Whether this device is linked to a Plex account, even while nobody has been chosen to watch. */
  val linked: Boolean
    get() = store.get(KEY_TOKEN) != null

  /**
   * The token this device was linked with, whoever is watching. Only for what is about the house and not the
   * person: knowing this account's other devices by their announcements ([app.stormlight.party.RoomAnnounce]).
   */
  internal fun deviceToken(): String? = store.get(KEY_TOKEN)

  /** What a request for the picture at [url] carries: each sign-in goes only to the server it is for. */
  fun pictureHeaders(url: String): Map<String, String> =
      app.stormlight.stormamp.StormAmpApi.headersFor(url)
          ?: server?.takeIf { it.holds(url) }?.let { mapOf(PLEX_TOKEN_HEADER to it.token) }
          ?: emptyMap()

  /** The name of whoever is watching, for others in a room to see. */
  suspend fun accountName(): String? {
    val token = token() ?: return null
    watching?.takeIf { !it.main }?.let { return it.user.name }
    return try {
      account.user(token)?.takeIf { token == token() }
    } catch (_: IOException) {
      null
    }
  }

  fun playNext() {
    if (_playing.value?.isOutside == true) return videoOwner?.nextWanted() ?: Unit
    _playing.value?.next?.let { play(it, fromStart = true) }
  }

  fun selectAudio(id: Long) = changeStreams(audioId = id)

  /** Zero turns subtitles off. */
  fun selectSubtitle(id: Long) = changeStreams(subtitleId = id)

  private fun changeStreams(audioId: Long? = null, subtitleId: Long? = null) {
    val state = _playing.value ?: return
    val plan = state.plan ?: return
    if (state.isOutside) return changeOutside(plan, audioId, subtitleId)
    val server = server ?: return
    personal.launch {
      try {
        server.selectStreams(plan.part.id, audioId, subtitleId)
        restart()
      } catch (e: IOException) {
        _playing.update { it?.copy(error = e.userMessage()) }
      }
    }
  }

  /** Other tracks for a video that isn't Plex's: loaded again with them, from where it was. */
  private fun changeOutside(plan: PlaybackPlan, audioId: Long?, subtitleId: Long?) {
    val audio = if (audioId == null) plan.audio else plan.part.audio.find { it.id == audioId }
    val subtitle = if (subtitleId == null) plan.subtitle else plan.part.subtitles.find { it.id == subtitleId }
    if (subtitleId != null) videoOwner?.subtitlesPicked(subtitle != null)
    _playing.update {
      it?.copy(plan = plan.copy(audio = audio, subtitle = subtitle, subtitleUrl = subtitle?.key))
    }
    restart()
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
      mine.get(KEY_LIBRARIES + server.machineId)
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
    mine.set(
        KEY_LIBRARIES + server.machineId,
        picks.entries.joinToString(",") { "${it.key}=${if (it.value) 1 else 0}" },
    )
    _browse.update { it.copy(sections = all.filter { s -> s.key !in hidden }) }
    personal.launch { loadHome() }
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
    // (they are the Plex server's business: nothing changes for a video that isn't its own)
    if (_playing.value?.isOutside == false) restart()
  }

  private fun restart(forceConversion: Boolean = false) {
    val state = _playing.value ?: return
    val plan = state.plan
    if (state.isOutside && plan != null) {
      // Not Plex's to plan again: the same address, from where it had reached.
      _playing.update { it?.copy(error = null, playing = true, buffering = true) }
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
    if (_playing.value?.isPhoto == true) return photos.again()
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
    if (state == null) return outside?.ended() ?: Unit
    if (state.isOutside) return videoOwner?.ended() ?: closePlayer()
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
      // The photo before it was still up; it isn't this one.
      state.isPhoto -> {
        player.stop()
        _playing.update { it?.copy(plan = null, videoWidth = 0, videoHeight = 0, buffering = false, error = videoOwner?.explain(message) ?: message) }
      }
      state.isOutside && !(network && networkRetries == 0) ->
          _playing.update { it?.copy(error = videoOwner?.explain(message) ?: message, buffering = false) }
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
    routeJob = personal.launch { block() }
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
    /** Who was chosen in the Plex Home, with their token. */
    private const val KEY_WATCHING = "home_user"
    private const val KEY_ASK = "home_ask_at_start"
    /** The account had nobody to choose between when last looked at. */
    private const val KEY_ALONE = "home_alone"
    /** Whose settings were last in use ([person]), and who the first main user was. */
    private const val KEY_PERSON = "home_person"
    private const val KEY_FIRST = "home_first"
    /** [person] while nobody is chosen, and after someone of a Home signed out. */
    const val NOBODY = "nobody"
    /** How long Plex's PINs are. */
    const val PIN_LENGTH = 4
    private const val ENDED = "Your Plex sign-in has ended. Link this device again to carry on."
    private const val KEY_CINEMA = "cinema"
    private const val KEY_SCREENS = "screens"
    private const val KEY_QUALITY = "quality"
    private const val KEY_ACCENT = "menu_colour"
    private const val KEY_BAR_HIDE = "player_bar_hides"
    private const val KEY_SHARP_FILM = "film_on_own_layer"
    private const val KEY_PADS = "controller_buttons"
    private const val KEY_PLAIN_FILM = "just_the_film"
    private const val KEY_INCOGNITO = "incognito"
    private const val KEY_LIBRARIES = "libraries_"
    private val HEX = Regex("#[0-9a-f]{6}")

    /** The menus' colour unless another is picked. */
    const val PLEX_ORANGE = "#e5a00d"
    private const val KEY_BOOST = "volume_boost"
    private const val KEY_HDR = "convert_hdr"
    private const val PAGE_SIZE = 60
    private const val BY_ADDED = "addedAt:desc"
    private const val BY_DAY = "originallyAvailableAt:desc"
    private const val TICK_MS = 500L
    private const val REPORT_TICKS = 20 // every 10 seconds
    private const val RETRY_PROVEN_MS = 10_000L
  }
}
