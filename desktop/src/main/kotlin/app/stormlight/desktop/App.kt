package app.stormlight.desktop

import app.stormlight.scene.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.SeatPick
import app.stormlight.Route
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Hand
import app.stormlight.cinema.Snack
import app.stormlight.cinema.hit
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Venue
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Projection
import app.stormlight.cinema.V3
import app.stormlight.cinema.VideoFormat
import app.stormlight.plex.PlexAccount
import app.stormlight.ui.BrowsePanel
import app.stormlight.cinema.Figure
import app.stormlight.party.HandState
import app.stormlight.party.Head
import app.stormlight.party.RoomMode
import app.stormlight.party.Together
import app.stormlight.ui.ControlsPanel
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.StormAmpLink
import app.stormlight.stormamp.Visualiser
import app.stormlight.update.UpdateKind
import app.stormlight.update.UpdateSource
import app.stormlight.update.Updates
import app.stormlight.ui.MusicScreen
import java.util.concurrent.Executors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.ViewInAr
import app.stormlight.ui.PcSettings
import app.stormlight.ui.PcSwitch
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.openxr.XR10.XR_SESSION_STATE_FOCUSED

/**
 * Connects the app's state, the panels and the input. State and Compose panels live on the UI
 * thread. The public functions here belong to the graphics thread, which reads state and posts
 * input back.
 */
class App(options: Options, quit: () -> Unit) {
  private val executor = Executors.newSingleThreadExecutor { Thread(it, "ui") }
  private val dispatcher = executor.asCoroutineDispatcher()
  private val scope = CoroutineScope(SupervisorJob() + dispatcher)

  val player = MpvPlayer(::onUi)
  private val environments = MutableStateFlow(Environment.menu - Environment.Room)
  private val posters = Posters { model }

  lateinit var model: AppModel
    private set

  lateinit var together: Together
    private set
  private lateinit var voice: DesktopVoice

  /** The speakers and microphones, and which to use. */
  lateinit var sound: DesktopSound
    private set

  val boards: List<SceneBoard>

  /** StormAmp, the music player: the link to it, and its part of the menu with the songs it plays. */
  lateinit var stormAmp: StormAmpLink
    private set

  lateinit var music: Music
    private set

  /** The viewer's own files, in the menu. */
  lateinit var files: app.stormlight.files.Files
  private lateinit var updates: Updates
    private set

  /** On Linux, where the tray's icon may have no place to show, its two switches are in Settings as well. */
  private val pcSettings =
      if (PcSystem.current !== LinuxSystem) PcSettings()
      else {
        val headset = HeadsetSwitch(options.data)
        val startup = PcSystem.current.startup
        PcSettings(
            listOf(
                PcSwitch("Use a VR headset", { if (it) "On: looks for one each time StormLight opens" else "Off: opens on the monitor, from the next time" },
                    Icons.Default.ViewInAr, { headset.on }, { headset.on = it }),
                PcSwitch(PcSystem.current.startupLabel, { if (it) "On: waits in the background and passes friends on to your rooms" else "Off: StormLight runs only when you open it" },
                    Icons.Default.PowerSettingsNew, { startup.on }, startup::set),
            ),
            steamTitle = "Add to Steam")
      }

  /** StormAmp's own visualisers on the big screen: a page of its own, only looked at (Chromium, started when first wanted). */
  private val web = WebPanel(1920, 1200, 1.5, options.cache)

  /** [Music.typing] as the UI thread last saw it, for the window's thread to read. */
  @Volatile private var musicSearch = false

  /** True while StormAmp's search is open in the menu: what the keyboard types goes to [Music.type]. */
  val musicTyping
    get() = musicSearch && !barMode

  /** True while a headset shows the cinema: just the film on the monitor isn't offered then. */
  val headsetOn = MutableStateFlow(false)

  /** How the window shows now, and the view just picked from the menu, for the window to take up. */
  val viewMode = MutableStateFlow(app.stormlight.ui.ViewMode.Window)
  @Volatile var viewWanted: app.stormlight.ui.ViewMode? = null
  private val view =
      app.stormlight.ui.ViewSwitch(viewMode) {
        // The window first: it then knows this full screen was asked for, not just the film's own.
        viewWanted = it
        // With a song on, "just the film" is just its visualiser, for this song's while only.
        if (songShown) plainSong = it == app.stormlight.ui.ViewMode.FilmFull
        else model.setPlainFilm(it == app.stormlight.ui.ViewMode.FilmFull)
      }

  /** True while the player bar has the say: a film or a song is on, and the menu isn't asked for over it. */
  val barMode
    get() = music.barMode

  /** True while a song is what the big screen shows. */
  val songShown
    get() = model.playing.value == null && music.onScreen

  /**
   * Just the song's visualiser fills the window, with no cinema or menu round it (F, or Full screen in the
   * menus), until F or Esc. Never kept: the menu is where songs are chosen, so each visit starts in the cinema.
   */
  @Volatile var plainSong = false

  /**
   * Where the player bar goes while the window shows just the film (see
   * [app.stormlight.cinema.PlainView]), or null while it shows the cinema.
   */
  @Volatile var plainBar: Board? = null

  /**
   * Where the player bar goes while the window shows the cinema without a headset: along the
   * bottom of the view. The tray it sits on in a headset is below what a window shows, so on a
   * monitor the bar was never seen. Null in a headset.
   */
  @Volatile var windowBar: Board? = null

  // ---- Moving the menu and the player bar ----

  /**
   * The bars under the menu and the player bar that move them. In a headset a panel goes round the
   * viewer, as in the headset versions ([PanelMove]).
   */
  private lateinit var bars: PanelBars
  val grabBars
    get() = bars.shown

  /** True while the pointer is on one of those bars, or holds it. */
  val onGrabBar
    get() = bars.hovered != null || panelGrip != null

  /** How far a panel has been slid on a monitor, in its own widths and heights. */
  private class Slide(val key: String) {
    @Volatile var across = 0f
    @Volatile var up = 0f
  }

  /**
   * On a monitor the panels lie flat against the view, and turning them about the viewer skews
   * them. So without a headset they slide flat instead, across and up.
   */
  private val slides = arrayOf(Slide("menu_slide"), Slide("bar_slide"))
  private val flat
    get() = !headsetOn.value
  private lateinit var settings: app.stormlight.Store

  /** A panel being slid, by the spot at [u], [v] on it that was taken hold of. */
  private class PanelGrip(val index: Int, val u: Float, val v: Float)

  private var panelGrip: PanelGrip? = null
  private var panelHeld = false

  /** [board] slid flat, across and up its own plane. */
  private fun slid(board: Board, slide: Slide): Board {
    if (slide.across == 0f && slide.up == 0f) return board
    val centre = Vector3f(board.point(0.5f + slide.across, 0.5f - slide.up))
    return Board(centre, board.width, board.height, board.tilt, board.yaw)
  }

  /** The menu (0) or the player bar (1) under a pointer, or null. */
  private fun panelUnder(ray: Ray): Int? =
      (0..1)
          .mapNotNull { i -> boards[i].board?.hit(ray)?.takeIf { it.inside && (i == 0 || it.v >= 1 - barFilled) }?.let { i to it.distance } }
          .minByOrNull { it.second }
          ?.first

  /**
   * Moves the menu or the player bar along with the mouse on a monitor. The middle button takes
   * hold anywhere on a panel, and the left one ([pulled]) of the bar under it. Returns whether a
   * panel is being moved.
   */
  fun movePanel(ray: Ray, middle: Boolean, pulled: Boolean): Boolean {
    bars.hovered = bars.at(ray)?.first
    val held = middle || pulled
    val started = held && !panelHeld
    panelHeld = held
    if (!held) {
      panelGrip?.let { grip ->
        val slide = slides[grip.index]
        val place = "${slide.across},${slide.up}"
        onUi { settings.set(slide.key, place) }
      }
      panelGrip = null
      return false
    }
    if (started) {
      val index = bars.hovered ?: if (middle) panelUnder(ray) else null
      panelGrip = index?.let { i -> boards[i].board?.hit(ray)?.let { PanelGrip(i, it.u, it.v) } }
    }
    val grip = panelGrip ?: return false
    // The spot that was taken hold of stays under the pointer.
    val slide = slides[grip.index]
    boards[grip.index].board?.hit(ray)?.let { hit ->
      slide.across = (slide.across + hit.u - grip.u).coerceIn(-SLIDE_ACROSS, SLIDE_ACROSS)
      slide.up = (slide.up - (hit.v - grip.v)).coerceIn(-SLIDE_DOWN, SLIDE_UP)
    }
    bars.hovered = grip.index
    lastActivity = System.nanoTime()
    return true
  }

  /** Puts the menu and the player bar back where they belong (the Home key). */
  fun resetPanels() {
    bars.move.reset()
    for (slide in slides) {
      slide.across = 0f
      slide.up = 0f
      onUi { settings.set(slide.key, null) }
    }
  }

  /** The boards a pointer can click: the menu and the player bar. (A song on the big screen is only looked at.) */
  val pointable: List<SceneBoard>
    get() = listOf(boards[0], boards[1])

  init {
    val panels =
        runBlocking(dispatcher) {
          val api = options.account?.toHttpUrl()
          // One copy of the settings: two would each write back their own and lose the other's.
          val store = FileStore(options)
          settings = store
          bars = PanelBars(PanelMove(store::get) { key, value -> onUi { store.set(key, value) } })
          for (slide in slides) {
            val saved = store.get(slide.key)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            if (saved?.size == 2) {
              slide.across = saved[0].coerceIn(-SLIDE_ACROSS, SLIDE_ACROSS)
              slide.up = saved[1].coerceIn(-SLIDE_DOWN, SLIDE_UP)
            }
          }
          model =
              AppModel(
                  scope = scope,
                  store = store,
                  device = DesktopCapabilities,
                  platform = PcSystem.current.name,
                  deviceName = "PC VR",
                  version = VERSION,
                  player = player,
                  accountFactory = { if (api != null) PlexAccount(it, api) else PlexAccount(it) },
              )
          player.model = model
          together = Together(model, scope, store, model.http.client)
          // Before the panels, which show the sound page.
          voice = DesktopVoice(together)
          sound = DesktopSound(store, player, voice)
          // From the tray, the tray passes rooms on; otherwise this window does.
          if (!options.tray) together.offerForwarding()
          stormAmp =
              StormAmpLink(
                  scope,
                  store,
                  model::plexAccountToken,
                  model::accountName,
                  { model.serverId },
                  "StormLight on PC",
              )
          music = Music(scope, model, stormAmp)
          files = app.stormlight.files.Files(scope, model, store, PcFiles)
          model.onClearHistory { posters.forget() }
          updates =
              Updates(
                  scope, store, VERSION, PcSystem.current.updateKind, PcSystem.current.updater(options, quit),
                  options.updates?.let(UpdateSource::local) ?: UpdateSource.GitHub,
                  busy = { model.playing.value != null || together.active || music.state.value.now?.playing == true },
              )
          // Signing out of Plex takes the previous person's StormAmp sign-ins and room with it.
          model.onSignOut {
            stormAmp.personLeaves()
            posters.forget()
            together.leave()
          }
          // StormAmp goes on as whoever is picked.
          model.onPersonChange { stormAmp.follow(model.linked) }
          listOf(
              UiPanel(1280, 800, 1.5f, dispatcher) { Browse() },
              UiPanel(1056, 653, 1.5f, dispatcher) { Controls() },
              UiPanel(1280, 240, 1f, dispatcher) { Subtitles() },
              // The big screen while a song plays, 16:10. Its bars move every frame, so it is drawn at 1280 by
              // 800 rather than the menu's 1920 by 1200: under half the work for the UI thread each time.
              UiPanel(1280, 800, 1f, dispatcher) { DesktopUi(posters) { MusicScreen(music) } },
          )
        }
    player.createRenderer()
    // The menu, the player bar, the subtitles, the song on the big screen (MUSIC), and StormAmp's own
    // visualisers there instead (WEB).
    boards = panels.map(::SceneBoard) + SceneBoard(web)
    web.onTitle = { title -> onUi { music.vizTitle(title) } }
    web.onFailed = { onUi { music.vizFailed() } }
    web.onConsole = { line -> if (line.startsWith(Music.VIZ_SAYS)) onUi { music.vizMessage(line) } }
    // StormAmp's page is open only while it shows; put away, Chromium draws nothing and has no sign-in.
    scope.launch {
      combine(music.state, model.playing) { state, playing ->
            state.visualiser == Visualiser.StormAmp && state.now != null && playing == null
          }
          .distinctUntilChanged()
          .collectLatest { shown ->
            if (!shown) return@collectLatest web.close()
            while (true) {
              // (opening again the page that is open does nothing; another StormAmp's replaces it)
              val url = music.vizUrl
              if (url == null) web.close()
              else {
                web.open(url, music.vizCookie?.second)
                music.vizScript()?.let(web::run)
              }
              delay(500)
            }
          }
    }
    scope.launch { music.vizCommands.collect { web.run(it) } }
    scope.launch {
      while (true) {
        // A panel that isn't showing draws nothing (see UiPanel.tick).
        panels.forEach(UiPanel::tick)
        musicSearch = music.typing
        delay(12)
      }
    }
    scope.launch {
      combine(model.playing, model.cinema) { playing, cinema ->
            Triple(playing?.plan?.session, playing?.format, cinema.subtitleScale)
          }
          .distinctUntilChanged()
          .collect { (_, format, scale) -> format?.let { player.setSubtitleStyle(it, scale) } }
    }
    scope.launch {
      together.state.collect { voice.set(listening = together.active, talking = together.active && it.mic) }
    }
    onUi {
      model.start()
      updates.start()
    }
  }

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

  fun close() {
    voice.set(listening = false, talking = false)
    runBlocking(dispatcher) {
      together.leave()
      music.stop()
      model.closePlayer()
      files.close()
    }
    Thread.sleep(400) // Time to tell the server where the viewer stopped.
    // Nothing may reach mpv once it's destroyed: the sound devices' thread stops, the UI's work
    // is cancelled, and whatever the UI thread is in the middle of finishes first.
    sound.close()
    scope.cancel()
    web.close()
    runCatching { executor.submit(Runnable {}).get() }
    player.close()
    executor.shutdown()
  }

  // ---- Panel contents ----

  @Composable
  private fun Browse() =
      DesktopUi(posters) {
        val state by model.browse.collectAsState()
        val places by environments.collectAsState()
        val headset by headsetOn.collectAsState()
        BrowsePanel(model, places, together, sound, keyboard = true, stormAmp = stormAmp, music = music, files = files, steam = SteamAgain.action, pc = pcSettings, plain = true, view = view.takeUnless { headset }, updates = updates)
      }

  @Composable
  private fun Controls() =
      DesktopUi(posters) {
        val places by environments.collectAsState()
        val headset by headsetOn.collectAsState()
        ControlsPanel(model, places, onSheet = { sheetOpen = it }, together = together, onFilled = { barFilled = it }, plain = !headset, view = view.takeUnless { headset }, music = music) {
          showControls(false)
        }
      }

  @Composable
  private fun Subtitles() {
    val line by player.subtitle.collectAsState()
    val cinema by model.cinema.collectAsState()
    Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.BottomCenter) {
      Text(
          line,
          style =
              TextStyle(
                  color = Color.White,
                  fontSize = 46.sp * cinema.subtitleScale,
                  lineHeight = 54.sp * cinema.subtitleScale,
                  fontWeight = FontWeight.Medium,
                  textAlign = TextAlign.Center,
                  shadow = Shadow(Color.Black, blurRadius = 8f),
              ),
      )
    }
  }

  /** Makes the card that lists the mouse and keyboard controls, to fit the window. */
  val hintsCard = HintsCard(scope, dispatcher) { DesktopUi(posters, it) }

  /** That card, while the window shows it. It isn't one of [boards]: it goes in front of them all. */
  var hints: SceneBoard? = null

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
    val tune = music.state.value.now.takeIf { playing == null }
    // The bar comes up for a film or a song as it starts, and again when the menu over it is put away.
    val barFor = if (!barMode) 0 else if (playing != null) 1 else 2
    if (barFor == 0) controlsVisible = false else if (barFor != wasPlaying) showControls(true)
    wasPlaying = barFor
    stage.songPlaying = tune?.playing == true && tune.error == null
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
    // The menu gives way to the player bar while a film or a song is on, unless it is asked for over them.
    val justSong = plainSong && songShown && barFor != 0
    browse.board =
        if (barFor == 0) {
          val cinema = model.cinema.value
          val place = CinemaLayout.panels(cinema)
          val at = CinemaLayout.turn(cinema, place.menu)
          Board(Vector3f(eye).add(at.x, at.y, at.z), 1.95f * place.menuScale, 1.22f * place.menuScale, yaw = stage.facing)
        } else null
    // Below the screen and tilted up, like a tray, clear of the seat in front.
    controls.board =
        if (controlsVisible && plainBar != null) plainBar
        else if (controlsVisible && windowBar != null) windowBar
        else if (controlsVisible) {
          val cinema = model.cinema.value
          val place = CinemaLayout.panels(cinema)
          val at = CinemaLayout.turn(cinema, place.tray)
          val (yawDegrees, pitchDegrees) = CinemaLayout.heading(cinema)
          val pitch = toRadians(pitchDegrees)
          val yaw = toRadians(yawDegrees)
          Board(Vector3f(eye).add(at.x, at.y, at.z), 0.8f * place.trayScale, 0.495f * place.trayScale, TILT - pitch, yaw)
        } else null
    // Each where the viewer has moved it to.
    if (flat) {
      browse.board = browse.board?.let { slid(it, slides[0]) }
      controls.board = controls.board?.let { slid(it, slides[1]) }
      bars.under(0, browse.board)
      // Just the film has the bar along the bottom edge, with no room under it.
      bars.under(1, controls.board.takeIf { plainBar == null }, share = 0.12f)
    } else {
      browse.board = bars.place(0, browse.board, eye)
      controls.board = bars.place(1, controls.board, eye)
    }
    val separate = playing != null && playing.format != VideoFormat()
    subtitles.board =
        if (separate && player.subtitle.value.isNotBlank()) subtitleBoard(stage) else null
    hints?.let { it.panel.upload(it.picture) }
    // A song's cover, name and bars where the screen is, 16:10, while one plays and no film does.
    // The screen's frame and curtains fit it while it shows (Stage.page).
    val musicShown = playing == null && music.onScreen
    val screen = if (musicShown) CinemaLayout.page(model.cinema.value.let { if (justSong) app.stormlight.cinema.PlainView.settings(it) else it }) else null
    stage.page = screen
    val song =
        screen?.let {
          Board(Vector3f(it.x, it.y, it.z), it.width, it.height, -toRadians(it.pitch), toRadians(it.yaw))
        }
    // StormAmp's own visualisers, when picked, are its page in the same place instead.
    val page = musicShown && music.state.value.visualiser == Visualiser.StormAmp
    boards[MUSIC].board = song.takeUnless { page }
    boards[WEB].board = song.takeIf { page }
    for (item in boards) {
      item.panel.visible = item.board != null
      if (item.board != null) item.panel.upload(item.picture)
    }
  }

  private fun subtitleBoard(stage: Stage): Board {
    val eye = stage.eye
    val screen = stage.placement ?: return Board(Vector3f(eye).add(0f, -0.9f, 3f), 2.4f, 0.45f)
    val width = screen.width * 0.8f
    val height = width * 240 / 1280
    // A little in front, so 3D effects rarely poke through the text.
    val away = eye.distance(screen.x, screen.y, screen.z)
    val low = V3(0f, height / 2 - screen.height * 0.48f, -0.05f * away)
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

  // ---- Snacks with a mouse ----

  private var mouseHolding = false
  private var mouseWasDown = false

  /** Picked up with a key: held until a click throws it, rather than until the button goes up. */
  private var heldByKey = false

  /** A key asked for a tomato (0) or popcorn (1), picked up next frame. */
  @Volatile private var picking: Int? = null

  /** Picks up a tomato or a handful of popcorn, for a key. A click then throws it. */
  fun pick(popcorn: Boolean) {
    picking = if (popcorn) 1 else 0
  }

  /** True while the mouse holds a snack, so its button isn't also a click on anything else. */
  val mouseBusy
    get() = mouseHolding

  /** True while the pointer is on the basket or the tub, where a click picks something up. */
  @Volatile var mouseOnSnacks = false
    private set

  /**
   * The mouse as a hand: press on the basket or the tub to pick up, hold, and let go to throw at
   * whatever the pointer is on. Returns the hand while it holds something, which the room sees.
   */
  fun mouseHands(ray: Ray, down: Boolean, onPanel: Boolean): List<Hand> {
    val clicked = down && !mouseWasDown
    mouseWasDown = down
    val origin = V3(ray.origin.x, ray.origin.y, ray.origin.z)
    val direction = V3(ray.direction.x, ray.direction.y, ray.direction.z)
    val held = origin + direction * HOLD_AWAY
    val wanted = picking
    picking = null
    if (mouseHolding) {
      val throwNow = if (heldByKey) clicked else !down
      // Lost to a change of seat or place, or not there to begin with.
      if (snacks.holding(MOUSE) == null && !throwNow) {
        mouseHolding = false
        return emptyList()
      }
      if (!throwNow) return listOf(Hand(MOUSE, held, true))
      mouseHolding = false
      snacks.fling(MOUSE, aim(held, origin, direction))
      return emptyList()
    }
    val spots = snacks.reachSpots()
    if (wanted != null && grip == null) {
      val spot = spots.getOrNull(wanted) ?: return emptyList()
      mouseHolding = true
      heldByKey = true
      // The button may still be down from that click: it counts once it's let go and pressed again.
      return listOf(Hand(MOUSE, spot, true))
    }
    // The spot in the basket or tub the pointer passes closest to, if it passes close enough.
    val spot =
        if (onPanel || grip != null) null
        else
            spots
                .map { spot ->
                  val along = (spot - origin).dot(direction).coerceAtLeast(0f)
                  spot to (origin + direction * along - spot).length()
                }
                .filter { it.second < SPOT_SIZE }
                .minByOrNull { it.second }
                ?.first
    mouseOnSnacks = spot != null
    if (clicked && spot != null) {
      mouseHolding = true
      heldByKey = false
      return listOf(Hand(MOUSE, spot, true))
    }
    return emptyList()
  }

  /** How fast to throw from [from] to land where the pointer is: on the film, a wall, a seat. */
  private fun aim(from: V3, origin: V3, direction: V3): V3 {
    if (snacks.holding(MOUSE) == Snack.Popcorn) return direction * 5f + V3(0f, 1.5f, 0f)
    val far = origin + direction * 60f
    val target =
        listOfNotNull(snacks.screen?.hit(origin, far), snacks.collider?.hit(origin, far))
            .minByOrNull { it.along }
            ?.point ?: (origin + direction * 12f)
    val way = target - from
    // Longer throws get a higher arc; air slows a tomato a little, so it gets a bit extra.
    val time = (way.length() / 12f).coerceIn(0.2f, 1.6f)
    val straight = way * (1 / time)
    val drag = 1 + 0.02f * straight.length() * time / 2
    return V3(straight.x * drag, straight.y + 9.81f * time / 2, straight.z * drag)
  }

  /** Tells the room where the viewer's head and hands are. */
  fun updatePeople(head: Head?, hands: List<Hand>) {
    snacks.look = head?.forward
    together.update(model.cinema.value, head, hands.map { HandState(it.at, snacks.holding(it.id)) })
  }

  /** The controllers as hands, where their grip buttons pick things up. */
  fun hands(headset: Headset): List<Hand> =
      headset.input.mapIndexedNotNull { i, hand ->
        // As loose as a bare hand on the Quest: a controller's aim point isn't quite where the
        // hand closes.
        hand.ray?.origin?.let { Hand(i, V3(it.x, it.y, it.z), hand.grip, bare = true) }
      }

  // ---- Moving the screen ----

  private class Grip(val from: Vector3f, val start: V3, var settings: CinemaSettings)

  private var grip: Grip? = null

  /** True while there is a screen that floats freely. */
  private val screenMoves: Boolean
    get() {
      val playing = model.playing.value
      return playing?.plan != null &&
          plainBar == null &&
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
    if (barMode) showControls(!controlsVisible)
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
    if (barMode) {
      if (controlsVisible) showControls(false)
    } else {
      // A page back inside Files or StormAmp's part of the menu, or else in the menu itself.
      onUi { if (!files.back() && !music.back()) model.back() }
    }
  }

  /** The keyboard's Esc: during a film it shows or hides the player bar, and otherwise goes back. */
  fun escape() {
    if (hideAim()) return
    if (plainSong && songShown) {
      plainSong = false
      return
    }
    if (barMode) showControls(!controlsVisible) else back()
  }

  fun togglePlaying() {
    if (model.playing.value != null) onUi { model.togglePlaying() }
    else if (songShown && !musicTyping) onUi { music.toggle() }
  }

  fun seek(ms: Long) {
    if (model.playing.value != null) onUi { model.seekBy(ms) }
  }

  private fun wake() {
    if (barMode && !controlsVisible) showControls(true)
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
            ?: hits
                .filter { (item, hit) -> hit.inside && (item !== boards[1] || hit.v >= 1 - barFilled) }
                .minByOrNull { it.second.distance }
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
      // A click away from an open Full screen menu only closes it, as with a Windows menu.
      if (clicked && view.open) {
        onUi { view.clickedAway() }
        return null
      }
      // With just the film showing there are no seats to pick.
      if (plainBar != null) {
        seats.away()
        aim = null
      } else if (aimAtChair(ray, clicked)) return null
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

  // ---- Headset ----

  private var activeHand = 1
  private val backSince = LongArray(2)
  private var resumeOnFocus = false
  private var focused = true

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
  private fun nudge(headset: Headset, i: Int, hand: HandInput, now: Long) {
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

  fun controllers(headset: Headset, seconds: Float): List<Pair<Ray, Float>> {
    val now = System.nanoTime()
    headset.pads = model.pads.value
    var scroll = 0f
    // A trigger or grip that starts on the bar under the menu or the player bar moves that, and
    // so does a grip that starts anywhere on them.
    bars.hands(headset.input, seconds, gripped = ::panelUnder)
    bars.hand?.let {
      activeHand = headset.input.indexOf(it)
      lastActivity = now
    }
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
        if (hand.back) backSince[i] = now else if (backSince[i] != 0L) back()
      }
      if (hand.back && backSince[i] != 0L && now - backSince[i] > HOLD) {
        backSince[i] = 0L // Held, so releasing it does nothing more.
        headset.recentre()
        resetPanels()
      }
      if (moving && hand === holding) return@forEachIndexed // Its stick resizes the screen.
      if (hand.mainPressed) wake()
      if (hand.pressed and PadAction.PlayPause.bit != 0) togglePlaying()
      if (hand.pressed and PadAction.SkipBack.bit != 0) seek(-10_000)
      if (hand.pressed and PadAction.SkipAhead.bit != 0) seek(30_000)
      if (hand.pressed and PadAction.Recentre.bit != 0) {
        headset.recentre()
        resetPanels()
      }
      nudge(headset, i, hand, now)
      if (target != null && abs(hand.y) > 0.25f && abs(hand.y) > abs(hand.x)) scroll -= hand.y * seconds * 14
    }
    val preferred = headset.input[activeHand]
    val hand = if (preferred.ray != null) preferred else headset.input[1 - activeHand]
    bars.hovered = hand.ray?.let { bars.at(it)?.first }
    handle = if (moving) 2 else if (bars.hand != null) 0 else handleAim(hand.ray)
    val ray = hand.ray ?: return emptyList()
    val distance = point(ray, hand.select, scroll, wakes = false)
    // The beam always shows, so the viewer can see what they point at.
    return listOf(ray to (distance ?: 5f))
  }

  /**
   * The headset is gone: the next one starts afresh, rather than resuming a film because the last
   * one lost focus on its way out (the viewer may have paused it on purpose since).
   */
  fun headsetGone() {
    focused = true
    onUi { resumeOnFocus = false }
  }

  /** Whether the viewer sees anything of the app: not with the window minimised, or the headset off. */
  fun seen(yes: Boolean) {
    web.seen = yes
  }

  /** Pauses while the SteamVR menu is open or the headset is off. */
  fun updateFocus(state: Int) {
    val focused = state == XR_SESSION_STATE_FOCUSED
    if (focused == this.focused) return
    this.focused = focused
    onUi {
      // A song stops too, and stays stopped until the viewer starts it again.
      if (!focused) music.pause()
      if (!focused && model.playing.value?.playing == true) {
        resumeOnFocus = true
        model.setPlaying(false)
      } else if (focused && resumeOnFocus) {
        resumeOnFocus = false
        model.setPlaying(true)
      }
    }
  }

  companion object {

    private const val HOLD = 800_000_000L
    private const val TILT = 0.384f // 22 degrees
    private const val MOUSE = 0
    private const val HOLD_AWAY = 0.45f
    private const val SPOT_SIZE = 0.16f

    /** Which of [boards] is the song on the big screen. */
    private const val MUSIC = 3

    /** Which of [boards] is StormAmp's page of visualisers, in the same place. */
    private const val WEB = 4

    // How far a panel slides on a monitor, in its own widths and heights: never right out of reach.
    private const val SLIDE_ACROSS = 1.5f
    private const val SLIDE_DOWN = 1f
    private const val SLIDE_UP = 4f
  }
}
