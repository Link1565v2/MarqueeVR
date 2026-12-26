package app.stormlight.xr


import app.stormlight.plex.PlexAccount
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stormlight.AppModel
import app.stormlight.BuildConfig
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.SeatPick
import app.stormlight.cinema.PullRound
import app.stormlight.scene.HandInput
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Figure
import app.stormlight.cinema.Hand
import app.stormlight.cinema.Projection
import app.stormlight.cinema.Snack
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.V3
import app.stormlight.cinema.Venue
import app.stormlight.cinema.VideoFormat
import app.stormlight.cinema.hit
import app.stormlight.party.HandState
import app.stormlight.party.Head
import app.stormlight.party.Together
import app.stormlight.scene.Board
import app.stormlight.scene.PanelBars
import app.stormlight.scene.PointerKind
import app.stormlight.scene.Ray
import app.stormlight.scene.SceneBoard
import app.stormlight.scene.Stage
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.StormAmpLink
import app.stormlight.android.AppInstaller
import app.stormlight.update.UpdateKind
import app.stormlight.update.Updates
import app.stormlight.ui.BrowsePanel
import app.stormlight.ui.ControlsPanel
import app.stormlight.ui.MusicScreen
import androidx.annotation.OptIn
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.joml.Quaternionf
import org.joml.Vector3f

/**
 * Connects the app's state, the panels and the input, as the PC's App.kt does. State and Compose
 * panels live on the main thread. The public functions here belong to the graphics thread, which
 * reads state and posts input back.
 */
class XrApp(activity: ComponentActivity, copy: () -> ExternalCopy) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  val player = QuestPlayer(activity.applicationContext)
  val video = VideoFeed(player, copy)
  private val environments = MutableStateFlow(Environment.menu - Environment.Room)

  /**
   * For testing with tools/fake_plex.py: a file called "test-account" in the app's own folder on the
   * headset (Android/data/app.stormlight.xr/files) holding an account address. Only adb and the app
   * can write there, so other apps can't send the sign-in somewhere else.
   */
  private val testAccount =
      activity.getExternalFilesDir(null)?.resolve("test-account")?.takeIf { it.isFile }?.readText()?.trim()
          ?.takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()

  val model: AppModel =
      createModel(activity.applicationContext, scope, player) {
        testAccount?.let { api -> PlexAccount(it, api) } ?: PlexAccount(it)
      }
  val together = Together(model, scope, PreferenceStore(activity.applicationContext), model.http.client)
  private val stormAmp: StormAmpLink =
      StormAmpLink(
          scope,
          PreferenceStore(activity.applicationContext),
          model::plexAccountToken,
          model::accountName,
          { model.serverId },
          "StormLight on ${android.os.Build.MODEL}",
      )
  /** StormAmp in the menu, and its songs. Made here, on the main thread, once. */
  private val music = Music(scope, model, stormAmp)
  /** The viewer's own files, in the menu. */
  private val files =
      app.stormlight.files.Files(scope, model, PreferenceStore(activity.applicationContext), DeviceFiles(activity, "This headset"))
  private val updates =
      Updates(
          scope, PreferenceStore(activity.applicationContext), BuildConfig.VERSION_NAME, UpdateKind.OpenXr, AppInstaller(activity),
          busy = { model.playing.value != null || together.active || music.state.value.now?.playing == true },
      )
  private val voice = VoiceIo(together) { activity.runOnUiThread { together.setMic(false) } }

  init {
    // Signing out of Plex leaves nothing of that person's behind: StormAmp sign-ins, the room.
    model.onSignOut {
      stormAmp.personLeaves()
      together.leave()
    }
    // StormAmp goes on as whoever is picked.
    model.onPersonChange { stormAmp.follow(model.linked) }
  }

  private val panels: List<PanelDisplay>
  val boards: List<SceneBoard>

  /** The boards a pointer can click: the menu and the player bar. The song on the big screen is only looked at. */
  val pointable: List<SceneBoard>
    get() = listOf(boards[0], boards[1])

  /** The bars under the menu and the player bar that move them. */
  private val bars =
      PreferenceStore(activity.applicationContext).let { store ->
        PanelBars(PanelMove(store::get) { key, value -> onUi { store.set(key, value) } })
      }
  val grabBars
    get() = bars.shown

  @Volatile private var subtitleShown = false

  init {
    panels =
        listOf(
            PanelDisplay(activity, 1280, 800, 1.5f, copy) { Browse() },
            PanelDisplay(activity, 1056, 653, 1.5f, copy) { Controls() },
            PanelDisplay(activity, 1280, 720, 1f, copy) { Subtitles() },
            // 16:10, the song playing, on the big screen.
            PanelDisplay(activity, 1280, 800, 1.5f, copy) { QuestUi(model) { MusicScreen(music) { VizPage(music, seen) } } },
        )
    boards = panels.map(::SceneBoard)
    scope.launch {
      player.cues.collect { cues -> subtitleShown = cues.any { it.bitmap != null || !it.text.isNullOrBlank() } }
    }
    scope.launch { together.state.collect { updateVoice() } }
    model.start()
    updates.start()
  }

  /**
   * Main thread: listens in a room, and talks while the microphone is on and allowed. Both stop
   * while the headset is off or its own menu is open, so nothing is sent from one on a table.
   */
  fun updateVoice() =
      voice.set(
          listening = focused && together.active,
          talking = focused && together.active && together.state.value.mic && micAllowed())

  /** Whether the viewer has let the app use the microphone; asked for when they turn it on. */
  var micAllowed: () -> Boolean = { false }

  fun onUi(action: () -> Unit) {
    scope.launch { action() }
  }

  /** Passthrough is only offered when the headset can do it. */
  fun setPassthrough(available: Boolean) {
    val offered = if (available) Environment.menu else Environment.menu - Environment.Room
    environments.value = offered
    onUi {
      val cinema = model.cinema.value
      if (cinema.environment !in offered) {
        model.setCinema(cinema.copy(environment = Environment.Theatre))
      }
    }
  }

  /** Main thread. */
  fun close() {
    voice.set(listening = false, talking = false)
    together.leave()
    model.closePlayer()
    files.close()
    panels.forEach(PanelDisplay::close)
    scope.cancel()
  }

  // ---- Panel contents ----

  @Composable
  private fun Browse() =
      QuestUi(model) {
        val places by environments.collectAsState()
        BrowsePanel(model, places, together, keyboard = true, stormAmp = stormAmp, music = music, files = files, updates = updates)
      }

  @Composable
  private fun Controls() =
      QuestUi(model) {
        val places by environments.collectAsState()
        ControlsPanel(model, places, onSheet = { sheetOpen = it }, together = together, onFilled = { barFilled = it }, sharpFilm = true, music = music) {
          showControls(false)
        }
      }

  /** Subtitles as text or as pictures, which discs use. */
  @OptIn(UnstableApi::class)
  @Composable
  private fun Subtitles() {
    val cues by player.cues.collectAsState()
    val cinema by model.cinema.collectAsState()
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { SubtitleView(it) },
        update = {
          it.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * cinema.subtitleScale)
          it.setCues(cues)
        },
    )
  }

  // ---- Where the panels float ----

  @Volatile private var controlsVisible = false
  @Volatile private var sheetOpen = false

  /**
   * How much of the player bar's panel is filled, from the bottom. The rest, where its settings
   * sheet opens, is see-through, and pointers pass through it.
   */
  @Volatile private var barFilled = 1f
  private var lastActivity = 0L
  /** What the player bar was last up for: nothing (0), a film (1) or a song (2). */
  private var wasPlaying = 0
  private var wasFailed = false
  private var shownInvite: app.stormlight.party.OpenRoom? = null

  /** Once per frame, after [Stage.update]. */
  fun updateBoards(stage: Stage) {
    placement = stage.placement
    val playing = model.playing.value
    val song = music.state.value.now.takeIf { playing == null }
    // The bar comes up for a film or a song as it starts, and again when the menu over it is put away.
    val barFor = if (!music.barMode) 0 else if (playing != null) 1 else 2
    if (barFor == 0) controlsVisible = false else if (barFor != wasPlaying) showControls(true)
    wasPlaying = barFor
    stage.songPlaying = song?.playing == true && song.error == null
    // An invitation during a film brings up the player bar, where it shows, and keeps it up.
    val invite = together.state.value.invite
    if (invite != null && playing != null && invite !== shownInvite) showControls(true)
    shownInvite = invite
    // A photo that can't be shown says so on the bar, which may have put itself away.
    if (playing?.isPhoto == true && playing.error != null && !wasFailed) showControls(true)
    wasFailed = playing?.error != null
    val idle = model.barHide.value.due((System.nanoTime() - lastActivity) / 1_000_000)
    if (idle && invite == null && playing?.playing == true && playing.error == null) controlsVisible = false
    if (idle && stage.songPlaying && !sheetOpen) controlsVisible = false

    val eye = stage.eye
    val (browse, controls, subtitles) = boards
    val musicShown = playing == null && music.onScreen
    // The screen's frame and curtains fit the song's picture while it shows (Stage.page).
    val page = if (musicShown) CinemaLayout.page(model.cinema.value) else null
    stage.page = page
    boards[3].board =
        page?.let { Board(Vector3f(it.x, it.y, it.z), it.width, it.height, -toRadians(it.pitch), toRadians(it.yaw)) }
    // The menu gives way to the player bar while a film or a song is on, unless it is asked for over them.
    browse.board =
        if (barFor == 0) {
          val cinema = model.cinema.value
          val place = CinemaLayout.panels(cinema)
          val at = CinemaLayout.turn(cinema, place.menu)
          Board(Vector3f(eye).add(at.x, at.y, at.z), 1.95f * place.menuScale, 1.22f * place.menuScale, yaw = stage.facing)
        } else null
    // Below the screen and tilted up, like a tray, clear of the seat in front.
    controls.board =
        if (controlsVisible) {
          val cinema = model.cinema.value
          val place = CinemaLayout.panels(cinema)
          val at = CinemaLayout.turn(cinema, place.tray)
          val (yawDegrees, pitchDegrees) = CinemaLayout.heading(cinema)
          val pitch = toRadians(pitchDegrees)
          val yaw = toRadians(yawDegrees)
          Board(Vector3f(eye).add(at.x, at.y, at.z), 0.8f * place.trayScale, 0.495f * place.trayScale, TILT - pitch, yaw)
        } else null
    // Each where the viewer has moved it to, by the bar under it.
    browse.board = bars.place(0, browse.board, eye)
    controls.board = bars.place(1, controls.board, eye)
    subtitles.board = if (playing != null && subtitleShown) subtitleBoard(stage) else null
    for (item in boards) {
      item.panel.visible = item.board != null
      if (item.board != null) item.panel.upload(item.picture)
    }
  }

  /** As wide as the picture and along its bottom edge, or ahead of the viewer in 180/360 video. */
  private fun subtitleBoard(stage: Stage): Board {
    val eye = stage.eye
    val screen = stage.placement ?: return Board(Vector3f(eye).add(0f, -0.2f, 3f), 3.2f, 1.8f)
    val width = minOf(screen.width, screen.height * 16 / 9).coerceAtLeast(screen.width * 0.75f)
    val height = width * 9 / 16
    // A little in front, so 3D effects rarely poke through the text.
    val away = eye.distance(screen.x, screen.y, screen.z)
    val low = V3(0f, (height - screen.height) / 2, -0.05f * away)
    val at = CinemaLayout.turn(low, screen.yaw, screen.pitch)
    val centre = Vector3f(screen.x + at.x, screen.y + at.y, screen.z + at.z)
    return Board(centre, width, height, -toRadians(screen.pitch), toRadians(screen.yaw))
  }

  private fun toRadians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()

  // ---- Tomatoes and popcorn ----

  private val snacks = Snacks()
  private var snacksFor: CinemaSettings? = null

  /** Moves the snacks on by [seconds], with the controllers' grip buttons as [hands]. */
  fun updateSnacks(stage: Stage, hands: List<Hand>, seconds: Float) {
    val cinema = model.cinema.value
    val old = snacksFor
    if (old?.environment != cinema.environment || !cinema.snacks) snacks.clear()
    if (old?.environment != cinema.environment || old.chair != cinema.chair || old.seat != cinema.seat) snacks.drop()
    snacksFor = cinema
    val flat = (model.playing.value?.format?.projection ?: Projection.Flat) == Projection.Flat
    val on = cinema.snacks && flat && Venue.of(cinema.environment) != null
    snacks.tray = if (on) Snacks.tray(cinema) else null
    snacks.collider = stage.collider
    snacks.screen = stage.screenPlacement
    snacks.onThrow = together::threw
    val thrown = together.takeThrown()
    if (on) snacks.launch(thrown)
    if (on) snacks.step(hands, seconds)
    val people = if (flat) together.figures(cinema, seconds) else emptyList()
    stage.snacks = (if (on) snacks.shown().map(Figure::of) else emptyList()) + people
  }

  /** Tells the room where the viewer's head and hands are. */
  fun updatePeople(head: Head?, hands: List<Hand>) {
    snacks.look = head?.forward
    together.update(model.cinema.value, head, hands.map { HandState(it.at, snacks.holding(it.id)) })
  }

  /** The controllers as hands, where their grip buttons pick things up. */
  fun hands(headset: XrHeadset): List<Hand> =
      headset.input.mapIndexedNotNull { i, hand ->
        // As loose as a bare hand on the Quest: a controller's aim point isn't quite where the
        // hand closes.
        val at = hand.fingers ?: hand.ray?.origin ?: return@mapIndexedNotNull null
        Hand(i, V3(at.x, at.y, at.z), if (hand.bare) grabs[i] else hand.grip, bare = true, tracked = hand.bare)
      }

  // ---- Moving the screen ----

  private class Grip(val from: Vector3f, val start: V3, var settings: CinemaSettings)

  private var grip: Grip? = null

  /** True while there is a screen that floats freely. */
  private val screenMoves: Boolean
    get() {
      val playing = model.playing.value
      return playing?.plan != null &&
          playing.format.projection == Projection.Flat &&
          model.cinema.value.environment.isFree
    }

  /** Resizes a free screen. Returns false where the stick should scroll instead. */
  fun growScreen(growth: Float): Boolean {
    if (!screenMoves || (sheetOpen && controlsVisible && target != null)) return false
    if (growth != 0f) onUi { model.setCinema(CinemaLayout.resized(model.cinema.value, growth)) }
    return true
  }

  /**
   * Moves the screen along with a pointer that holds it, and grows it by [growth]. Without a
   * [pointer] the screen stays where it is. Returns whether the screen is being moved.
   */
  fun moveScreen(pointer: Vector3f?, growth: Float): Boolean {
    if (pointer == null || !screenMoves) {
      grip = null
      return false
    }
    val grip =
        grip?.takeIf { it.settings.environment == model.cinema.value.environment }
            ?: model.cinema.value
                .let { Grip(Vector3f(pointer), CinemaLayout.direction(it), it) }
                .also { grip = it }
    // The screen turns as much as the pointer did.
    val turn = Quaternionf().rotationTo(grip.from, pointer)
    val goal = turn.transform(Vector3f(grip.start.x, grip.start.y, grip.start.z)).normalize()
    val aimed = CinemaLayout.aimed(grip.settings, V3(goal.x, goal.y, goal.z))
    val settings = CinemaLayout.resized(aimed, growth)
    if (settings != grip.settings) {
      grip.settings = settings
      onUi { model.setCinema(settings) }
    }
    return true
  }

  /** Shows or hides the player bar, as a middle click does with the mouse. */
  fun togglePlayerBar() {
    if (music.barMode) showControls(!controlsVisible)
  }

  /** Puts the player bar away, as a right click does with the mouse. */
  fun hideControls() {
    if (hideAim()) return
    if (controlsVisible) showControls(false)
  }

  /** Puts the jump line and halo away until the next click or trigger pull. True if they showed. */
  private fun hideAim(): Boolean {
    val showed = seats.hide(System.nanoTime() / 1_000_000)
    aim = null
    return showed
  }

  private fun showControls(visible: Boolean) {
    controlsVisible = visible
    lastActivity = System.nanoTime()
  }

  // ---- Remote control ----

  fun back() {
    // The jump line goes first, if it shows; the next press goes on to the rest.
    if (hideAim()) return
    if (music.barMode) {
      if (controlsVisible) showControls(false)
    } else {
      // A page back inside Files or StormAmp's part of the menu, or else in the menu itself.
      onUi { if (!files.back() && !music.back()) model.back() }
    }
  }

  fun togglePlaying() {
    if (model.playing.value != null) onUi { model.togglePlaying() }
    else if (music.barMode) onUi { music.toggle() }
  }

  fun seek(ms: Long) {
    if (model.playing.value != null) onUi { model.seekBy(ms) }
  }

  private fun wake() {
    if (music.barMode && !controlsVisible) showControls(true)
  }

  /** The chair the pointer is on, while the pointer shows. */
  val marked: Int?
    get() = seats.marked

  private val seats = SeatPick()

  /** The pointer on [marked], which the curve to it is drawn from. */
  @Volatile var aim: Ray? = null
    private set

  /** Marks the chair [ray] points at, and sits the viewer there when [clicked] (see [SeatPick]). */
  private fun aimAtChair(ray: Ray, clicked: Boolean): Boolean {
    // Seats can be picked with the player bar closed too.
    val cinema = model.cinema.value
    val chair =
        if (grip == null) {
          val origin = V3(ray.origin.x, ray.origin.y, ray.origin.z)
          CinemaLayout.chairAt(cinema, origin, V3(ray.direction.x, ray.direction.y, ray.direction.z), marked)
              ?.takeIf { !together.taken(it) } // Someone else sits there.
        } else null
    val picked = seats.aim(chair, clicked, System.nanoTime() / 1_000_000)
    aim = if (seats.marked != null) ray else null
    if (picked == null) return clicked && seats.marked != null
    lastActivity = System.nanoTime()
    onUi { model.setCinema(CinemaLayout.jumped(model.cinema.value, picked)) }
    return true
  }

  /** The panels a pointer meets that are there to be met: not the see-through part of the player bar's. */
  private fun panelsAt(ray: Ray) =
      pointable
          .mapNotNull { item -> item.board?.hit(ray)?.let { item to it } }
          .filter { (item, hit) -> hit.inside && (item !== boards[1] || hit.v >= 1 - barFilled) }

  private var target: SceneBoard? = null
  private var pressed = false
  private var wasDown = false

  /** Sends a pointer to the panel it touches. Returns the distance to it, or null. */
  /** [wakes]: a click at nothing brings the player bar up. Neither the mouse (middle click) nor controllers (A or X) use it now. */
  fun point(ray: Ray, down: Boolean, scroll: Float, wakes: Boolean = true): Float? {
    val clicked = down && !wasDown
    wasDown = down
    val hits = pointable.mapNotNull { item -> item.board?.hit(ray)?.let { item to it } }
    // A drag stays on its panel, even when the pointer slips off the edge.
    val found =
        hits.find { pressed && it.first === target }
            ?: panelsAt(ray).minByOrNull { it.second.distance }
    val old = target
    if (old != null && found?.first !== old) {
      val release = pressed
      onUi {
        if (release) old.panel.pointer(PointerKind.Release, -1f, -1f, false)
        old.panel.pointer(PointerKind.Exit, -1f, -1f, false)
      }
      pressed = false
    }
    target = found?.first
    if (found == null) {
      // On the bar under a menu, which moves it: nothing behind that counts.
      bars.at(ray)?.let { (_, distance) ->
        seats.away()
        aim = null
        return distance
      }
      if (aimAtChair(ray, clicked)) return null
      if (clicked && wakes) wake()
      return null
    }
    seats.away()
    aim = null
    val (item, hit) = found
    val before = pressed
    // Holding the trigger and sweeping onto a panel must not click it.
    if (clicked) pressed = true else if (!down) pressed = false
    val now = pressed
    if (down || scroll != 0f) lastActivity = System.nanoTime()
    val entered = old !== item
    onUi {
      if (entered) item.panel.pointer(PointerKind.Enter, hit.u, hit.v, false)
      item.panel.pointer(PointerKind.Move, hit.u, hit.v, before)
      if (now != before) {
        val type = if (now) PointerKind.Press else PointerKind.Release
        item.panel.pointer(type, hit.u, hit.v, now)
      }
      if (scroll != 0f) item.panel.pointer(PointerKind.Scroll, hit.u, hit.v, now, scroll)
    }
    return hit.distance
  }

  /** A developer check: a click at [u], [v] on panel [index] (0 the menu, 1 the player bar), as a controller would send it. */
  fun testClick(index: Int, u: Float, v: Float) {
    val panel = pointable.getOrNull(index)?.panel ?: return
    onUi {
      panel.pointer(PointerKind.Enter, u, v, false)
      panel.pointer(PointerKind.Move, u, v, false)
      panel.pointer(PointerKind.Press, u, v, true)
      panel.pointer(PointerKind.Release, u, v, false)
      panel.pointer(PointerKind.Exit, -1f, -1f, false)
    }
  }

  // ---- Headset ----

  private var activeHand = 1
  private val backSince = LongArray(2)
  private var resumeOnFocus = false
  @Volatile private var focused = true

  /** Handles one frame of controller input and returns the pointer to draw. */
  /** Where the film is, as last drawn. */
  @Volatile private var placement: app.stormlight.cinema.ScreenPlacement? = null

  /** The bar under a floating screen: 0 hidden, 1 faint (pointing at the screen), 2 bright. */
  var handle = 0
    private set

  /** What a pointer is on: 0 neither, 1 the floating screen, 2 the bar under it. */
  private fun handleAim(ray: Ray?): Int {
    if (ray == null || !screenMoves) return 0
    val place = placement ?: return 0
    val bar = CinemaLayout.handle(model.cinema.value, place) ?: return 0
    return CinemaLayout.handleAim(
        bar, place, V3(ray.origin.x, ray.origin.y, ray.origin.z), V3(ray.direction.x, ray.direction.y, ray.direction.z))
  }

  /** The controller holding the screen by its bar, and one whose grip began off the bar. */
  private var holdingHand: HandInput? = null
  private var refusedHand: HandInput? = null
  private val nudging = IntArray(2)
  private val nextNudge = LongArray(2)

  private val nudgingUp = IntArray(2)
  private val nextNudgeUp = LongArray(2)

  /** How far the viewer is raised in a cinema by nudges up and down, in metres, and where. */
  @Volatile var lift = 0f
    private set
  private var liftPlace: Environment? = null

  /**
   * A stick pushed left or right turns the view a little that way; up or down looks a little
   * higher or lower: a floating screen tilts, and in a cinema the viewer rises or sinks. Each
   * repeats every so often while held. Up and down scroll a menu that's pointed at instead.
   */
  private fun nudge(headset: XrHeadset, i: Int, hand: HandInput, now: Long) {
    val cinema = model.cinema.value
    if (liftPlace != cinema.environment) {
      lift = 0f
      headset.tilt = 0f
      liftPlace = cinema.environment
    }
    val way = if (abs(hand.x) > 0.6f && abs(hand.x) > abs(hand.y)) (if (hand.x > 0) 1 else -1) else 0
    if (way == 0) {
      nudging[i] = 0
    } else if (way != nudging[i] || now >= nextNudge[i]) {
      nextNudge[i] = now + if (way == nudging[i]) 250_000_000L else 450_000_000L
      nudging[i] = way
      lastActivity = now
      headset.facing += Math.toRadians((way * CinemaLayout.NUDGE).toDouble()).toFloat()
    }
    // The left stick tilts the view and the right one raises or lowers the viewer, unless swapped.
    val up = if (abs(hand.y) > 0.6f && abs(hand.y) > abs(hand.x) && target == null) (if (hand.y > 0) 1 else -1) else 0
    if (up == 0) {
      nudgingUp[i] = 0
    } else if (up != nudgingUp[i] || now >= nextNudgeUp[i]) {
      nextNudgeUp[i] = now + if (up == nudgingUp[i]) 250_000_000L else 450_000_000L
      nudgingUp[i] = up
      lastActivity = now
      if (i == model.pads.value.risingHand) {
        lift = (lift + up * CinemaLayout.NUDGE_LIFT).coerceIn(-CinemaLayout.MAX_LIFT, CinemaLayout.MAX_LIFT)
      } else if (cinema.environment.isFree) {
        // Looking higher: the screen sits lower in view.
        if (screenMoves) onUi { model.setCinema(CinemaLayout.tilted(model.cinema.value, -up * CinemaLayout.NUDGE_TILT)) }
      } else {
        // The whole cinema tilts, as if the viewer leaned back or forward.
        headset.tilt = (headset.tilt + up * Math.toRadians(CinemaLayout.NUDGE_TILT.toDouble()).toFloat())
            .coerceIn(-1.2f, 1.2f)
      }
    }
  }

  /** What a bare hand's pinch is for, from its start until it is let go. */
  private enum class Pinch { None, Pending, Panel, Bar, Turning, Spent }

  private val pinches = Array(2) { Pinch.None }
  private val grabs = BooleanArray(2)
  private var handBeamUntil = 0L
  private var lockSeen = false
  private var lockShownUntil = 0L

  /** The padlock to show in the corner for a moment after bare hands lock (true) or unlock (false). */
  val padlock: Boolean?
    get() {
      val locked = model.handsLocked.value
      val now = System.nanoTime()
      if (locked != lockSeen) {
        lockSeen = locked
        lockShownUntil = now + 1_800_000_000L
      }
      return locked.takeIf { now < lockShownUntil }
    }
  private var spread: Float? = null
  private val pulls = arrayOfNulls<PullRound>(2)

  /** Which way a hand is from the viewer's head, in radians to the right, however the view is turned. */
  private fun bearing(headset: XrHeadset, at: Vector3f): Float {
    val head = headset.viewerHead?.at ?: return 0f
    return atan2(at.x - head.x, at.z - head.z) - headset.facing
  }

  /** A pinch at nothing, pulled sideways, turns the view (see [PullRound]). */
  private fun pullRound(headset: XrHeadset, i: Int, at: Vector3f) {
    val pull = pulls[i] ?: return
    val way = pull.moved(bearing(headset, at))
    if (way == 0) return
    pinches[i] = Pinch.Turning
    headset.facing += way * Math.toRadians(CinemaLayout.NUDGE.toDouble()).toFloat()
    lastActivity = System.nanoTime()
  }

  private var barToggledAt = 0L

  /** One pinch can be seen as a thumb tap as well, or twice, which would undo itself. */
  private fun toggleBarByHand(now: Long) {
    if (now - barToggledAt < 400_000_000L) return
    barToggledAt = now
    togglePlayerBar()
  }

  /** Since when each bare hand has pinched with its middle finger, or 0 once that has been used. */
  private val middleSince = LongArray(2)

  /**
   * A bare hand's middle-finger pinch began or ended. During a film it counts at once, and brings
   * the player bar up or puts it away. In the menu it goes back when let go, as holding it locks
   * the hands (see [lockHands]).
   */
  private fun onMiddle(i: Int, down: Boolean, now: Long) {
    val since = middleSince[i]
    middleSince[i] = if (down) now else 0L
    if (model.handsLocked.value) return
    val playing = music.barMode
    if (down && playing) toggleBarByHand(now)
    if (!down && !playing && since != 0L && now - since < BACK_TAP) back()
  }

  /** Locked hands do nothing but pick up and throw snacks, as in the Meta version. */
  private fun lockHands(lock: Boolean, now: Long) {
    model.setHandsLocked(lock)
    // The bar going away, or coming up, shows that it took.
    if (lock) {
      handBeamUntil = 0L
      hideAim()
    } else handBeamUntil = now + HAND_BEAM
    if (music.barMode) showControls(!lock)
  }

  /** The thumb swiped or tapped on the side of the index finger, as in the Meta version. */
  private fun onThumb(headset: XrHeadset, swiped: Int, now: Long) {
    if (model.handsLocked.value) return
    lastActivity = now
    handBeamUntil = now + HAND_BEAM
    fun way(plus: Int, minus: Int) = (if (swiped and plus != 0) 1 else 0) - (if (swiped and minus != 0) 1 else 0)
    val across = way(HandInput.RIGHT, HandInput.LEFT)
    headset.facing += Math.toRadians((across * CinemaLayout.NUDGE).toDouble()).toFloat()
    val up = way(HandInput.FORWARD, HandInput.BACK)
    if (up != 0 && !screenMoves) {
      lift = (lift + up * CinemaLayout.NUDGE_LIFT).coerceIn(-CinemaLayout.MAX_LIFT, CinemaLayout.MAX_LIFT)
    } else if (up != 0 && spread == null && holdingHand == null) growScreen(up * THUMB_RESIZE)
    if (swiped and HandInput.TAP != 0) toggleBarByHand(now)
  }

  /**
   * Bare hands, as on the Quest. A pinch on a panel presses it at once. Near a snack it picks it
   * up, and on the bar under a floating screen it takes hold of that. Anywhere else it counts once
   * it is let go, and only if the other hand didn't pinch too: two of them stretch the screen.
   * Returns the hands whose pinch was let go at nothing.
   */
  private fun bareHands(headset: XrHeadset): BooleanArray {
    val taps = BooleanArray(2)
    val locked = model.handsLocked.value
    headset.input.forEachIndexed { i, hand ->
      val ray = hand.ray
      if (!hand.bare || ray == null) {
        pinches[i] = Pinch.None
        grabs[i] = false
        return@forEachIndexed
      }
      val at = hand.fingers ?: ray.origin
      grabs[i] =
          // (Locked hands still pick up and throw snacks.)
          hand.select && snacks.tray != null && pinches[i] != Pinch.Panel && pinches[i] != Pinch.Bar &&
              (snacks.gripping(i) ||
                  // (A hand that points at a marked seat means the seat, however near the snacks it is.)
                  !(i == activeHand && seats.marked != null) && snacks.canGrab(V3(at.x, at.y, at.z), bare = true))
      if (hand.selectPressed) {
        pinches[i] =
            when {
              grabs[i] -> Pinch.Spent
              // (Locked hands press nothing on a menu either: only snacks are theirs.)
              locked -> Pinch.Spent
              panelsAt(ray).isNotEmpty() -> Pinch.Panel
              handleAim(ray) == 2 -> Pinch.Bar
              else -> Pinch.Pending
            }
        pulls[i] = PullRound(bearing(headset, at))
        if (pinches[i] == Pinch.Pending) seats.press(System.nanoTime() / 1_000_000, same = i == activeHand)
      }
      if (grabs[i] && pinches[i] == Pinch.Pending) pinches[i] = Pinch.Spent
      if (locked) pinches[i] = Pinch.Spent
      if (hand.select && spread == null && (pinches[i] == Pinch.Pending || pinches[i] == Pinch.Turning)) {
        val other = headset.input[1 - i]
        if (!(other.bare && other.select)) pullRound(headset, i, at)
      }
      if (!hand.select) {
        // (Not when the headset only took a middle-finger pinch for one with the index finger.)
        taps[i] = !hand.back && pinches[i] == Pinch.Pending && panelsAt(ray).isEmpty()
        pinches[i] = Pinch.None
      }
      hand.grip = pinches[i] == Pinch.Bar
    }
    val (left, right) = headset.input
    val both = left.bare && right.bare && left.select && right.select
    val stretches = !locked && both && (spread != null || pinches.all { it == Pinch.Pending || it == Pinch.Turning })
    if (stretches) {
      val apart = (left.fingers ?: Vector3f()).distance(right.fingers ?: Vector3f()).coerceAtLeast(0.03f)
      spread?.let { growScreen(ln(apart / it)) }
      spread = apart
      pinches.fill(Pinch.Spent)
      lastActivity = System.nanoTime()
    } else spread = null
    return taps
  }

  fun controllers(headset: XrHeadset, seconds: Float): List<Pair<Ray, Float>> {
    val now = System.nanoTime()
    headset.pads = model.pads.value
    var scroll = 0f
    // A trigger, pinch or grip that starts on the bar under the menu or the player bar moves that.
    bars.hands(headset.input, seconds, locked = model.handsLocked.value)
    bars.hand?.let {
      activeHand = headset.input.indexOf(it)
      lastActivity = now
    }
    val taps = bareHands(headset)
    // Only a grip that starts on the bar under the screen takes hold of the screen.
    val gripping = headset.input.find { it.grip && it.ray != null }
    if (gripping == null || !screenMoves) {
      holdingHand = null
      refusedHand = null
    } else if (holdingHand?.grip != true && refusedHand !== gripping) {
      if (handleAim(gripping.ray) == 2) holdingHand = gripping else refusedHand = gripping
    }
    if (refusedHand?.grip == false) refusedHand = null
    val holding = holdingHand?.takeIf { it.grip && it.ray != null }
    val moving = moveScreen(holding?.ray?.direction, (holding?.y ?: 0f) * seconds * 0.8f)
    headset.input.forEachIndexed { i, hand ->
      if (hand.selectPressed) activeHand = i
      if (hand.backChanged) {
        if (hand.bare) {
          onMiddle(i, hand.back, now)
          backSince[i] = 0L
        } else if (hand.back) backSince[i] = now else if (backSince[i] != 0L) back()
      }
      if (!hand.bare) {
        middleSince[i] = 0L
      } else if (middleSince[i] != 0L && now - middleSince[i] > LOCK_HOLD) {
        middleSince[i] = 0L // Held, so releasing it does nothing more.
        lockHands(!model.handsLocked.value, now)
      }
      if (hand.back && backSince[i] != 0L && now - backSince[i] > HOLD) {
        backSince[i] = 0L // Held, so releasing it does nothing more.
        headset.recentre()
        bars.move.reset()
      }
      if (moving && hand === holding) return@forEachIndexed // Its stick resizes the screen.
      if (hand.bare && !model.handsLocked.value && (hand.select || hand.back)) handBeamUntil = now + HAND_BEAM
      if (hand.swiped != 0) onThumb(headset, hand.swiped, now)
      if (hand.mainPressed) wake()
      if (hand.pressed and PadAction.PlayPause.bit != 0) togglePlaying()
      if (hand.pressed and PadAction.SkipBack.bit != 0) seek(-10_000)
      if (hand.pressed and PadAction.SkipAhead.bit != 0) seek(30_000)
      if (hand.pressed and PadAction.Recentre.bit != 0) {
        headset.recentre()
        bars.move.reset()
      }
      nudge(headset, i, hand, now)
      if (target != null && abs(hand.y) > 0.25f && abs(hand.y) > abs(hand.x)) scroll -= hand.y * seconds * 14
    }
    val preferred = headset.input[activeHand]
    val hand = if (preferred.ray != null) preferred else headset.input[1 - activeHand]
    bars.hovered = hand.ray?.let { bars.at(it)?.first }
    handle = if (moving) 2 else if (bars.hand != null) 0 else handleAim(hand.ray)
    val ray = hand.ray ?: return emptyList()
    val shown = if (preferred.ray != null) activeHand else 1 - activeHand
    // On a panel a bare hand presses at once; elsewhere (seats) its pinch counts once it is let go.
    val down = if (hand.bare) pinches[shown] == Pinch.Panel || taps[shown] else hand.select
    val distance = point(ray, down, scroll, wakes = false)
    // A hand resting in a lap draws no line across the film.
    if (hand.bare && target == null && now >= handBeamUntil && !seats.showing(now / 1_000_000)) return emptyList()
    // The beam always shows, so the viewer can see what they point at.
    return listOf(ray to (distance ?: 5f))
  }

  /** Whether the viewer sees the app at all; not with the headset off. The main thread's. */
  private var seen by mutableStateOf(true)
  private var seenBefore = true

  /** Pauses while the system menu is open or the headset is off. */
  fun updateFocus(state: Int) {
    val sees = state == XrHeadset.VISIBLE || state == XrHeadset.FOCUSED
    if (sees != seenBefore) {
      seenBefore = sees
      onUi { seen = sees }
    }
    val focused = state == XrHeadset.FOCUSED
    if (focused == this.focused) return
    this.focused = focused
    onUi {
      if (!focused && model.playing.value?.playing == true) {
        resumeOnFocus = true
        model.setPlaying(false)
      } else if (focused && resumeOnFocus) {
        resumeOnFocus = false
        model.setPlaying(true)
      }
      updateVoice()
      // A song stops too, and waits for the viewer to start it again.
      if (!focused) music.pause()
    }
  }

  companion object {

    private const val HOLD = 800_000_000L
    private const val LOCK_HOLD = 1_000_000_000L
    private const val BACK_TAP = 700_000_000L
    private const val THUMB_RESIZE = 0.12f
    private const val HAND_BEAM = 8_000_000_000L
    private const val TILT = 0.384f // 22 degrees
  }
}
