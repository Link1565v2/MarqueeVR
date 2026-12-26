package app.stormlight.quest

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import app.stormlight.AppModel
import app.stormlight.TestBuild
import app.stormlight.BuildConfig
import app.stormlight.R
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Hand
import app.stormlight.cinema.PadAction
import app.stormlight.cinema.PullRound
import app.stormlight.cinema.SeatPick
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.Snacks
import app.stormlight.cinema.Venue
import app.stormlight.party.HandState
import app.stormlight.party.Head
import app.stormlight.party.Together
import app.stormlight.cinema.V3
import app.stormlight.ui.BrowsePanel
import app.stormlight.ui.ControlsPanel
import app.stormlight.ui.MusicScreen
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import com.meta.spatial.core.Entity
import com.meta.spatial.core.PerformanceLevel
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Query
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.SystemBase
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.SessionState
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.AvatarSystem
import com.meta.spatial.toolkit.Controller
import com.meta.spatial.toolkit.ControllerType
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Microgestures
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.runtime.MicrogestureBits
import com.meta.spatial.vr.HandMicrogestureLocomotionSystem
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.stormlight.stormamp.Music
import app.stormlight.stormamp.StormAmpLink
import app.stormlight.android.AppInstaller
import app.stormlight.update.UpdateKind
import app.stormlight.update.Updates

@kotlin.OptIn(com.meta.spatial.core.SpatialSDKExperimentalAPI::class)
class ImmersiveActivity : AppSystemActivity() {
  init {
    TestBuild.on = BuildConfig.TEST_BUILD // Before anything below asks.
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val player by lazy { QuestPlayer(applicationContext) }
  private val model: AppModel by lazy { createModel(applicationContext, scope, player) }
  private val together by lazy {
    Together(model, scope, PreferenceStore(applicationContext), model.http.client)
  }
  // A microphone that stops by itself shows as off in the menu too.
  private val voice by lazy { VoiceIo(together) { runOnUiThread { together.setMic(false) } } }
  private val stormAmp by lazy {
    StormAmpLink(
        scope,
        PreferenceStore(applicationContext),
        model::plexAccountToken,
        model::accountName,
        { model.serverId },
        "StormLight on Quest",
    )
  }
  // StormAmp's music: made once, on the main thread (onSceneReady), after the model and the link.
  private val music by lazy { Music(scope, model, stormAmp) }
  // The viewer's own files, in the menu.
  private val files by lazy {
    app.stormlight.files.Files(scope, model, PreferenceStore(applicationContext), DeviceFiles(this, "This headset"))
  }
  private val updates by lazy {
    Updates(
        scope, PreferenceStore(applicationContext), BuildConfig.VERSION_NAME, UpdateKind.Quest, AppInstaller(this),
        busy = { model.playing.value != null || together.active || music.state.value.now?.playing == true },
    )
  }
  private var stage: CinemaStage? = null

  private var lastActivity = 0L
  private var resumeOnFocus = false

  override fun registerFeatures(): List<SpatialFeature> = listOf(VRFeature(this), ComposeFeature())

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // The viewer stays in their seat, and the thumbsticks only scroll and resize.
    systemManager.unregisterSystem<LocomotionSystem>()
    // Thumb swipes on a bare hand are the app's own too (see onThumb), not the SDK's walking.
    runCatching { systemManager.unregisterSystem<HandMicrogestureLocomotionSystem>() }
    systemManager.registerSystem(
        RemoteSystem(
            { model.pads.value }, ::onActions,
            ::onButtons, ::onGrip, ::onStick, ::onAim, ::onPinch, ::handGrabs, ::onPointers, ::onSpread, ::onPull,
            ::onThumb, { model.handsLocked.value }, ::onMiddle, ::movesPanel,
            // Locked bare hands press nothing on the menus either; only snacks are theirs.
            { bare -> stage?.lockPresses(bare && model.handsLocked.value) }) {
              hands = it
            })
  }

  override fun onSceneReady() {
    super.onSceneReady()
    scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
    // Three refreshes for every frame of a 24 fps film, and more time to draw each one.
    scene.requestExactDisplayRate(72f)
    spatial.setPerformanceLevel(PerformanceLevel.SUSTAINED_HIGH)
    scene.setViewOrigin(0f, 0f, 0f, 0f)
    scene.setLightingEnvironment(
        ambientColor = Vector3(1f),
        sunColor = Vector3(0f),
        sunDirection = Vector3(0f, 1f, 0f),
    )
    val store = PreferenceStore(applicationContext)
    val stage =
        CinemaStage(this, player, PanelMove(store::get, store::set)) { model.pads.value }.also { this.stage = it }
    scope.launch {
      // Position changes twice a second, but the scene only cares about the rest.
      combine(model.playing, model.cinema) { playing, cinema ->
            playing?.copy(positionMs = 0, durationMs = 0, buffering = false) to cinema
          }
          .distinctUntilChanged()
          .collect { (playing, cinema) ->
            val started = playing != null && !stage.controlsVisible && !wasPlaying
            wasPlaying = playing != null
            stage.update(playing, grip?.settings ?: cinema)
            if (started) showControls()
          }
    }
    scope.launch { player.cues.collect { stage.setHasCues(it.isNotEmpty()) } }
    val music = music
    scope.launch {
      // A song is on the big screen while one is loaded and no film plays, with the player bar as a film has.
      combine(music.state.map { it.now != null }, model.playing.map { it != null }) { song, film -> song && !film }
          .distinctUntilChanged()
          .collect {
            stage.showMusic(it)
            if (it && music.barMode) showControls()
          }
    }
    scope.launch {
      // Menu, on the player bar: the menu over the film or the song, until it is put away for the bar again.
      model.menuOver.collect { over ->
        stage.showMenuOver(over)
        if (!over && music.mediaOn) showControls()
      }
    }
    scope.launch {
      // The lights go down for a song as for a film.
      music.state.map { it.now?.let { now -> now.playing && now.error == null } == true }
          .distinctUntilChanged()
          .collect { stage.songPlaying = it }
    }
    snacks.onThrow = together::threw
    scope.launch {
      // An invitation during a film brings up the player bar, where it shows.
      together.state.map { it.invite }.distinctUntilChanged().collect { invite ->
        if (invite != null && model.playing.value != null) showControls()
      }
    }
    scope.launch {
      together.state.collect { updateVoice() }
    }
    // Signing out of Plex leaves nothing of that person's behind: StormAmp sign-ins and the room.
    model.onSignOut {
      stormAmp.personLeaves()
      together.leave()
    }
    // StormAmp goes on as whoever is picked.
    model.onPersonChange { stormAmp.follow(model.linked) }
    model.start()
    updates.start()
  }

  private var wasPlaying = false

  /** False while the app isn't in front (the system menu is open, or the headset is coming off). */
  private var focused = true

  /** Whether the app shows, though maybe behind the system menu; and [seen], whether anyone is there to see it. */
  private var inView = true
  private var seen by mutableStateOf(true)

  /** False from the headset coming off until it is back on. */
  private var worn = true

  /** True once the microphone has been asked for, until it is switched off: one question each time. */
  private var micAsked = false

  private fun micAllowed() =
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  /**
   * Voices and the microphone follow the room, and both stop while the headset is off or the app
   * isn't in front, so nothing is sent from a headset lying on a table.
   */
  private fun updateVoice() {
    val present = focused && worn
    val talk = together.state.value.mic && together.active
    if (!talk) {
      micAsked = false
    } else if (present && !micAllowed() && !micAsked) {
      // Asking again while the question is still up is answered at once with nothing, so ask once.
      micAsked = true
      requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
    }
    voice.set(listening = present && together.active, talking = present && talk && micAllowed())
  }

  /** The headset went on or off, or the app came to the front or left it. */
  private fun presenceChanged() {
    seen = inView && worn
    // Before the scene is ready there is no room or music yet; the room's state sets the voices then.
    if (stage == null) return
    updateVoice()
    // StormAmp's song pauses with the film, and waits to be started again.
    if (!(focused && worn)) music.pause()
  }

  override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
    super.onRequestPermissionsResult(code, permissions, results)
    // No results means the question was interrupted, not answered.
    if (code != MIC_REQUEST || results.isEmpty()) return
    if (micAllowed()) updateVoice() else together.setMic(false)
  }

  private var lockShown = false
  private var wasFailed = false

  override fun onSceneTick() {
    super.onSceneTick()
    val stage = stage ?: return
    // A padlock in the corner for a moment, however the hands were locked or unlocked.
    val locked = model.handsLocked.value
    if (locked != lockShown) {
      lockShown = locked
      stage.showPadlock(locked)
    }
    stage.tick()
    throwSnacks(stage)
    val playing = model.playing.value
    // A photo that can't be shown says so on the bar, which may have put itself away.
    if (playing?.isPhoto == true && playing.error != null && !wasFailed) showControls(true)
    wasFailed = playing?.error != null
    val idle = model.barHide.value.due(SystemClock.uptimeMillis() - lastActivity)
    val invited = together.state.value.invite != null
    if (stage.controlsVisible && idle && !invited && playing?.playing == true && playing.error == null) {
      showControls(false)
    }
    // A song's bar too, unless its visualiser menu is open above it.
    if (stage.controlsVisible && idle && !invited && playing == null && stage.songPlaying && !music.state.value.vizMenuOpen) {
      showControls(false)
    }
  }

  // ---- Tomatoes and popcorn ----

  private val snacks = Snacks()
  private var hands = emptyList<Hand>()
  private var snacksFor: CinemaSettings? = null
  private var lastTick = 0L

  /**
   * Whether a bare hand at [at] that pinches now takes hold of a snack, rather than pointing: it
   * is in reach of one, or already holding on.
   */
  private fun handGrabs(id: Int, at: V3, aiming: Boolean): Boolean =
      snacks.tray != null &&
          // With a seat lit up, the pinch of the hand that points at it is for that seat, however
          // near the snacks that hand is.
          (snacks.gripping(id) || (!(aiming && seats.marked != null) && snacks.canGrab(at, bare = true)))

  /** Moves the snacks on by a frame, with the controllers' grip buttons, or pinches, as hands. */
  private fun throwSnacks(stage: CinemaStage) {
    val now = SystemClock.uptimeMillis()
    val seconds = if (lastTick == 0L) 0f else (now - lastTick) / 1000f
    lastTick = now
    val cinema = model.cinema.value
    val old = snacksFor
    if (old?.environment != cinema.environment || !cinema.snacks) snacks.clear()
    if (old?.environment != cinema.environment || old.chair != cinema.chair || old.seat != cinema.seat) {
      // Whatever was held stays where it was.
      snacks.drop()
    }
    snacksFor = cinema
    val on = cinema.snacks && stage.showsPlace && Venue.of(cinema.environment) != null
    snacks.tray = if (on) Snacks.tray(cinema) else null
    snacks.collider = stage.collider
    snacks.screen = stage.screenPlacement
    snacks.look = scene.getViewerPose().forward().let { V3(it.x, it.y, it.z) }
    val thrown = together.takeThrown()
    if (on) snacks.launch(thrown)
    if (on) snacks.step(hands, seconds)
    stage.showSnacks(if (on) snacks.shown() else emptyList())
    showPeople(stage, cinema, seconds)
  }

  // ---- Watching together ----

  /** Sends where the viewer's head and hands are, and draws everyone else. */
  private fun showPeople(stage: CinemaStage, cinema: CinemaSettings, seconds: Float) {
    if (!together.active) {
      stage.showFigures("people", emptyList())
      return
    }
    val pose = scene.getViewerPose()
    val forward = pose.forward()
    val up = pose.q * Vector3(0f, 1f, 0f)
    together.update(
        cinema,
        Head(V3(pose.t.x, pose.t.y, pose.t.z), V3(forward.x, forward.y, forward.z), V3(up.x, up.y, up.z)),
        hands.map { HandState(it.at, snacks.holding(it.id)) },
    )
    stage.showFigures("people", if (stage.showsPlace) together.figures(cinema, seconds) else emptyList())
  }

  // ---- Input ----

  /** Buttons set to something the usual ones don't do, as [PadAction.bit]s. */
  private fun onActions(pressed: Int) {
    if (pressed and PadAction.Recentre.bit != 0) {
      stage?.recenter()
      stage?.resetPanels()
    }
    if (model.playing.value == null) return
    if (pressed and PadAction.PlayPause.bit != 0) model.togglePlaying()
    if (pressed and PadAction.SkipBack.bit != 0) model.seekBy(-10_000)
    if (pressed and PadAction.SkipAhead.bit != 0) model.seekBy(30_000)
  }

  /** [pressed] are buttons that went down this frame. [held] are all buttons down now. */
  private fun onButtons(pressed: Int, held: Int, bare: Boolean) {
    val stage = stage ?: return
    if (bare && held != 0) handBeamUntil = SystemClock.uptimeMillis() + HAND_BEAM_MS
    // B or Y puts the jump line away first, if it shows; the next press goes on to the rest.
    // (Not for bare hands, whose B or Y is a middle-finger pinch: see onMiddle.)
    if (!bare && pressed and BACK != 0 && hideAim()) return
    if (!music.barMode) {
      if (!bare && pressed and BACK != 0) {
        // Back a page inside Files or StormAmp's part of the menu, if that is where the viewer is.
        if (!files.back() && !music.back()) model.back()
      }
      return
    }
    if (held != 0) lastActivity = SystemClock.uptimeMillis()
    when {
      // A or X brings the player bar up; B or Y puts it away. The trigger leaves it be.
      pressed and SHOW != 0 -> if (!stage.controlsVisible) showControls()
      // A bare hand's B or Y is its middle-finger pinch, which counts once let go: see onMiddle.
      bare && pressed and HIDE != 0 -> Unit
      pressed and HIDE != 0 -> if (stage.controlsVisible) showControls(false)
    }
  }

  /** A hand that is moving the screen, with the screen's place so far. */
  private class Grip(
      val hand: Entity,
      val from: Quaternion,
      val start: V3,
      var settings: CinemaSettings,
  ) {
    var direction = start
    var time = SystemClock.uptimeMillis()
  }

  private var grip: Grip? = null

  /** Moves the screen along with a [hand] that holds its grip button, or lets go of it. */
  private fun onGrip(hand: Entity?, buttons: Int) {
    val stage = stage ?: return
    val turned = hand?.tryGetComponent<Transform>()?.transform?.q
    val place = model.cinema.value.environment
    val left = grip?.let { it.settings.environment != place } ?: false
    if (hand == null || turned == null || !stage.screenMoves || left) {
      if (hand == null) refused = null
      grip?.takeIf { it.settings.environment == place }?.let { model.setCinema(it.settings) }
      grip = null
      return
    }
    if (grip == null) {
      // Only a grip that starts on the bar under the screen takes hold of the screen.
      if (refused == hand) return
      val pose = hand.tryGetComponent<Transform>()?.transform
      if (pose == null || stage.handleAim(pose.t, pose.forward()) != 2) {
        refused = hand
        return
      }
    }
    lastGripAt = SystemClock.uptimeMillis()
    val grip =
        grip?.takeIf { it.hand == hand }
            ?: (grip?.settings ?: model.cinema.value)
                .let { Grip(hand, turned, CinemaLayout.direction(it), it) }
                .also { grip = it }
    val now = SystemClock.uptimeMillis()
    val seconds = (now - grip.time).coerceAtMost(100) / 1000f
    grip.time = now
    // The screen turns as much as the hand did, gently enough to hide a tremble.
    val start = Vector3(grip.start.x, grip.start.y, grip.start.z)
    val goal = (turned * grip.from.inverse()) * start
    val ease = 1 - exp(-seconds * 18)
    val next = grip.direction + (V3(goal.x, goal.y, goal.z) - grip.direction) * ease
    grip.direction = next * (1 / next.length().coerceAtLeast(0.001f))
    val aimed = CinemaLayout.aimed(grip.settings, grip.direction)
    grip.settings = CinemaLayout.resized(aimed, growth(buttons, seconds))
    stage.update(model.playing.value, grip.settings)
  }

  /** The hand that holds the bar under the menu or the player bar, to move it. */
  private var barHand: Entity? = null
  private var barTime = 0L

  /** Hands with a trigger, pinch or grip held already: one that begins off a bar doesn't take hold of it. */
  private val closedHands = HashSet<Entity>()

  /**
   * Moves the menu or the player bar with a [hand] whose trigger, pinch or grip began on the bar
   * under it, until it is let go. True while it does, when nothing else it presses counts.
   */
  private fun movesPanel(hand: Entity, closed: Boolean, buttons: Int, allowed: Boolean): Boolean {
    val stage = stage ?: return false
    val began = if (closed) closedHands.add(hand) else false.also { closedHands.remove(hand) }
    val pose = hand.tryGetComponent<Transform>()?.transform
    if (hand == barHand && !closed) releaseBar()
    if (began && allowed && barHand == null && pose != null && stage.takePanel(pose.t, pose.forward())) {
      barHand = hand
      barTime = SystemClock.uptimeMillis()
    }
    if (hand != barHand) return false
    val now = SystemClock.uptimeMillis()
    val seconds = (now - barTime).coerceAtMost(100) / 1000f
    barTime = now
    lastActivity = now
    lastGripAt = now
    if (pose != null) stage.dragPanel(pose.t, pose.forward(), growth(buttons, seconds), seconds)
    return true
  }

  private fun releaseBar() {
    barHand = null
    stage?.releasePanel()
  }

  /** The screen's size while two pinching hands stretch it, until they let go. */
  private var spreading: CinemaSettings? = null

  /**
   * Two bare hands that both pinch resize the screen: apart for bigger, together for smaller.
   * [amount] is how much they moved since the last frame, or null once either lets go.
   */
  private fun onSpread(amount: Float?) {
    val stage = stage ?: return
    if (amount == null || !stage.screenMoves) {
      spreading?.let { model.setCinema(it) }
      spreading = null
      return
    }
    val next = CinemaLayout.resized(spreading ?: model.cinema.value, amount)
    spreading = next
    lastActivity = SystemClock.uptimeMillis()
    stage.update(model.playing.value, next)
  }

  private var barToggledAt = 0L

  /** One pinch can be seen as a thumb tap as well, or twice, which would undo itself. */
  private fun toggleBarByHand() {
    val stage = stage ?: return
    val now = SystemClock.uptimeMillis()
    if (now - barToggledAt < 400) return
    barToggledAt = now
    showControls(!stage.controlsVisible)
  }

  /** When a hand last held the screen's bar: a middle-finger pinch that did is no tap. */
  private var lastGripAt = 0L

  /**
   * A bare hand's middle-finger pinch, which arrives as B or Y (the headset can take a ring-finger
   * pinch for one). A short one brings the player bar up or puts it away, or goes back in the
   * menus. [held] for a second, it locks the hands, so that no gesture does
   * anything until it is held again, and nothing on a menu is pressed; only picking up and throwing
   * snacks still works meanwhile.
   */
  private fun onMiddle(held: Boolean) {
    val now = SystemClock.uptimeMillis()
    if (now - lastGripAt < 300) return
    val playing = music.barMode
    if (held) {
      val lock = !model.handsLocked.value
      model.setHandsLocked(lock)
      // The bar going away, or coming up, shows that it took.
      if (lock) {
        handBeamUntil = 0
        hideAim()
        if (playing) showControls(false)
      } else {
        handBeamUntil = now + HAND_BEAM_MS
        if (playing) showControls()
      }
    } else if (!model.handsLocked.value) {
      handBeamUntil = now + HAND_BEAM_MS
      when {
        playing -> toggleBarByHand()
        else -> if (!files.back() && !music.back()) model.back()
      }
    }
  }

  private var pullHand: Entity? = null
  private var pull: PullRound? = null
  /** How far this pull has turned the view so far, in degrees to the right. */
  private var pullTurned = 0f
  private var pullWait = 0L

  /**
   * A bare [hand] that pinches: pulled sideways it turns the view, unless the pinch began on a menu.
   * True when the view turned.
   */
  private fun onPull(hand: Entity?): Boolean {
    val stage = stage
    val pose = hand?.tryGetComponent<Transform>()?.transform
    if (stage == null || pose == null) {
      pullHand = null
      pull = null
      return false
    }
    val head = scene.getViewerPose().t
    val bearing = atan2(pose.t.x - head.x, pose.t.z - head.z)
    if (hand != pullHand) {
      pullHand = hand
      pullTurned = 0f
      val hit = scene.lineSegmentIntersect(pose.t, pose.t + pose.forward() * BEAM_REACH)?.entity
      val onMenu = stage.isPanel(hit) && !(stage.isBar(hit) && stage.onBar(pose.t, pose.forward()) == false)
      pull = if (onMenu) null else PullRound(bearing)
      return false
    }
    val now = SystemClock.uptimeMillis()
    // Hands are in the turned view only a frame or two after it turns.
    if (now < pullWait) return false
    val way = pull?.moved(bearing - Math.toRadians(pullTurned.toDouble()).toFloat()) ?: 0
    if (way == 0) return false
    stage.nudge(way * CinemaLayout.NUDGE)
    pullTurned += way * CinemaLayout.NUDGE
    pullWait = now + 100
    lastActivity = now
    return true
  }

  /**
   * Thumb gestures of a bare hand, the thumb sliding along the side of the index finger like a
   * small joystick: forward and back resize a screen that floats a step, or raise and lower the
   * viewer in the modelled places; left and right turn the view; and a tap brings the player bar
   * up or puts it away. [swiped] holds [MicrogestureBits].
   */
  private fun onThumb(swiped: Int) {
    val stage = stage ?: return
    if (model.handsLocked.value) return
    lastActivity = SystemClock.uptimeMillis()
    handBeamUntil = lastActivity + HAND_BEAM_MS
    val forward = MicrogestureBits.LeftMicrogestureSwipeForward or MicrogestureBits.RightMicrogestureSwipeForward
    val back = MicrogestureBits.LeftMicrogestureSwipeBack or MicrogestureBits.RightMicrogestureSwipeBack
    val left = MicrogestureBits.LeftMicrogestureSwipeLeft or MicrogestureBits.RightMicrogestureSwipeLeft
    val right = MicrogestureBits.LeftMicrogestureSwipeRight or MicrogestureBits.RightMicrogestureSwipeRight
    val tap = MicrogestureBits.LeftMicrogestureTapThumb or MicrogestureBits.RightMicrogestureTapThumb
    val grow = (if (swiped and forward != 0) 1 else 0) - (if (swiped and back != 0) 1 else 0)
    if (grow != 0 && !stage.screenMoves) {
      stage.nudgeUp(grow)
    } else if (grow != 0 && spreading == null && grip == null) {
      model.setCinema(CinemaLayout.resized(model.cinema.value, grow * THUMB_RESIZE))
    }
    val across = (if (swiped and right != 0) 1 else 0) - (if (swiped and left != 0) 1 else 0)
    if (across != 0) stage.nudge(across * CinemaLayout.NUDGE)
    if (swiped and tap != 0 && music.barMode) toggleBarByHand()
  }

  private fun growth(buttons: Int, seconds: Float): Float {
    var growth = 0f
    if (buttons and STICK_UP != 0) growth += seconds * 0.8f
    if (buttons and STICK_DOWN != 0) growth -= seconds * 0.8f
    return growth
  }

  /** A hand whose grip began off the bar, so it doesn't take hold of the screen until let go. */
  private var refused: Entity? = null

  private var nudging = 0
  private var nextNudge = 0L
  private var nudgingUp = 0
  private var nextNudgeUp = 0L

  /** True while a controller points at the menu or the player bar, where the stick scrolls. */
  private var onPanel = false

  /**
   * Either stick pushed left or right turns the view a little that way. The left stick up or down
   * tilts a floating screen, as if looking higher or lower; the right stick up or down raises or
   * lowers the viewer. Each repeats every so often while held. (While the screen's bar is held,
   * up and down resize it instead.)
   */
  private fun onStick(buttons: Int) {
    val now = SystemClock.uptimeMillis()
    val across = (if (buttons and STICK_RIGHT != 0) 1 else 0) - (if (buttons and STICK_LEFT != 0) 1 else 0)
    if (across == 0) {
      nudging = 0
    } else if (across != nudging || now >= nextNudge) {
      nextNudge = now + if (across == nudging) NUDGE_REPEAT_MS else NUDGE_HOLD_MS
      nudging = across
      lastActivity = now
      stage?.nudge(across * CinemaLayout.NUDGE)
    }
    val tilt = (if (buttons and ButtonBits.ButtonThumbLU != 0) 1 else 0) - (if (buttons and ButtonBits.ButtonThumbLD != 0) 1 else 0)
    val rise = (if (buttons and ButtonBits.ButtonThumbRU != 0) 1 else 0) - (if (buttons and ButtonBits.ButtonThumbRD != 0) 1 else 0)
    // Tilting is +-2, rising +-1, so a change from one to the other counts as a new push.
    val up = if (tilt != 0) tilt * 2 else rise
    if (up == 0 || onPanel || across != 0) {
      nudgingUp = 0
    } else if (up != nudgingUp || now >= nextNudgeUp) {
      nextNudgeUp = now + if (up == nudgingUp) NUDGE_REPEAT_MS else NUDGE_HOLD_MS
      nudgingUp = up
      lastActivity = now
      val cinema = model.cinema.value
      if (tilt == 0) {
        stage?.nudgeUp(rise)
      } else if (cinema.environment.isFree && stage?.screenMoves == true) {
        // Looking higher: the screen sits lower in view. (The Quest can't tilt a whole cinema.)
        model.setCinema(CinemaLayout.tilted(cinema, -tilt * CinemaLayout.NUDGE_TILT))
      }
    }
  }

  /** Until when bare hands show a pointer line: a while after a pinch or a thumb gesture. */
  private var handBeamUntil = 0L

  /**
   * Draws a beam from each controller to what it points at. Bare hands get one too for a while
   * after they did something, except on a panel, where the system draws its own.
   */
  private fun onPointers(active: List<Entity>) {
    val stage = stage ?: return
    // A hand that went out of sight lets go.
    closedHands.retainAll(active.toSet())
    if (barHand != null && barHand !in active) releaseBar()
    val overGrab = HashSet<Int>()
    val now = SystemClock.uptimeMillis()
    val handBeams = now < handBeamUntil || seats.showing(now)
    var panel = false
    val overBar = ArrayList<Boolean?>()
    var pressing = false
    val pointers =
        active.mapNotNull { entity ->
          val controller = entity.getComponent<Controller>()
          val pose = entity.tryGetComponent<Transform>()?.transform ?: return@mapNotNull null
          val onBar = stage.onBar(pose.t, pose.forward())
          overBar += onBar
          val grab = stage.grabBarAt(pose.t, pose.forward())
          grab?.let { overGrab += it.first }
          pressing = pressing || controller.buttonState and ButtonBits.AllButtonClickMask != 0
          val bare = controller.type == ControllerType.HAND
          if (bare && !handBeams) return@mapNotNull null
          val hit =
              scene.lineSegmentIntersect(pose.t, pose.t + pose.forward() * BEAM_REACH)
                  ?.takeUnless { onBar == false && stage.isBar(it.entity) }
          if (bare) {
            if (stage.isPanel(hit?.entity)) return@mapNotNull null
          } else if (stage.isPanel(hit?.entity)) panel = true
          Triple(pose.t, pose.q, listOfNotNull(hit?.distance, grab?.second).minOrNull() ?: BEAM_MISS)
        }
    // Not while a button is down: a slider being dragged keeps its hold wherever the hand goes.
    if (!pressing) stage.passPointers(overBar)
    onPanel = panel
    stage.showBeams(pointers)
    stage.showGrabBars(overGrab)
  }

  /**
   * Marks the chair a [hand] points at while the controllers show, and sits the viewer there when
   * its trigger is [pulled]. Returns true for a jump.
   */
  /** Until when seats can be aimed at: a few seconds after a trigger pull or a new seat marked. */
  private val seats = SeatPick()

  /** Puts the jump line and halo away until the next trigger pull. True if they showed. */
  private fun hideAim(): Boolean {
    val showed = seats.hide(SystemClock.uptimeMillis())
    stage?.pointAt(null)
    return showed
  }

  /** A bare hand began to pinch. [same]: it is the hand that was pointing already. */
  private fun onPinch(same: Boolean) = seats.press(SystemClock.uptimeMillis(), same)

  private fun onAim(hand: Entity?, pulled: Boolean): Boolean {
    val stage = stage ?: return false
    val now = SystemClock.uptimeMillis()
    val aimPose = hand?.tryGetComponent<Transform>()?.transform
    // On the bar under a panel, or holding it, nothing behind that counts.
    val onGrabBar = barHand != null || aimPose?.let { stage.grabBarAt(it.t, it.forward()) } != null
    stage.showHandle(if (grip != null) 2 else if (onGrabBar) 0 else aimPose?.let { stage.handleAim(it.t, it.forward()) } ?: 0)
    // Seats can be picked with the player bar closed too: the halo shows only on a seat aimed at.
    val pose = hand?.tryGetComponent<Transform>()?.transform
    var chair: Int? = null
    if (pose != null && grip == null && !onGrabBar) {
      val way = pose.forward()
      chair = stage.chairAt(pose.t, way)?.takeIf { found ->
        // Someone else sits there.
        if (together.taken(found)) return@takeIf false
        // A panel in front of the chair gets the pointer instead.
        val away =
            CinemaLayout.chairDistance(
                model.cinema.value, found, V3(pose.t.x, pose.t.y, pose.t.z), V3(way.x, way.y, way.z))
        val panel =
            scene.lineSegmentIntersect(pose.t, pose.t + way * 60f)
                // (Not the see-through part above the player bar.)
                ?.takeUnless { stage.isBar(it.entity) && stage.onBar(pose.t, way) == false }
        away != null && (panel == null || panel.distance > away)
      }
    }
    val picked = seats.aim(chair, pulled, now)
    stage.pointAt(seats.marked, pose?.t, pose?.forward())
    if (picked == null) return false
    lastActivity = SystemClock.uptimeMillis()
    model.setCinema(CinemaLayout.jumped(model.cinema.value, picked))
    return true
  }

  private fun showControls(visible: Boolean = true) {
    lastActivity = SystemClock.uptimeMillis()
    stage?.setControlsVisible(visible)
    // The controllers always show, with their beams, so the viewer can see what they point at.
    systemManager.findSystem<AvatarSystem>().apply {
      setShowControllers(true)
      setShowHands(true)
    }
  }

  // ---- Lifecycle ----

  override fun onSessionStateChanged(state: SessionState) {
    super.onSessionStateChanged(state)
    when (state) {
      // The system menu is open, or the headset is coming off.
      SessionState.VISIBLE -> {
        if (model.playing.value?.playing == true) {
          resumeOnFocus = true
          model.setPlaying(false)
        }
      }
      SessionState.FOCUSED -> {
        if (resumeOnFocus) model.setPlaying(true)
        resumeOnFocus = false
      }
      else -> Unit
    }
    focused = state == SessionState.FOCUSED
    inView = focused || state == SessionState.VISIBLE
    // The app only comes to the front on someone's head, whether or not the headset said it was put on.
    if (focused) worn = true
    presenceChanged()
  }

  override fun onHMDMounted() {
    super.onHMDMounted()
    worn = true
    presenceChanged()
  }

  override fun onHMDUnmounted() {
    super.onHMDUnmounted()
    resumeOnFocus = false
    model.setPlaying(false)
    worn = false
    presenceChanged()
  }

  override fun onRecenter(isUserInitiated: Boolean) {
    super.onRecenter(isUserInitiated)
    stage?.recenter()
    if (isUserInitiated) stage?.resetPanels()
  }

  override fun onSpatialShutdown() {
    voice.set(listening = false, talking = false)
    together.leave()
    model.closePlayer()
    files.close()
    player.release()
    super.onSpatialShutdown()
  }

  override fun onDestroy() {
    super.onDestroy()
    scope.cancel()
  }

  // ---- Panels ----

  override fun registerPanels(): List<PanelRegistration> =
      listOf(
          panel(R.id.browse_panel, CinemaStage.MENU_WIDTH, CinemaStage.MENU_HEIGHT, 656f) {
            Box { BrowsePanel(model, together = together, keyboard = true, stormAmp = stormAmp, music = music, files = files, updates = updates)
            }
          },
          // 16:10, the song that plays; only looked at, and scaled to the screen's size (CinemaStage).
          panel(R.id.stormamp_panel, CinemaStage.MUSIC_WIDTH, 1.0f, 800f) { MusicScreen(music) { VizPage(music, seen) } },
          panel(R.id.controls_panel, CinemaStage.BAR_WIDTH, CinemaStage.BAR_HEIGHT, 1320f) {
            val activity =
                Modifier.pointerInput(Unit) {
                  awaitPointerEventScope {
                    while (true) {
                      awaitPointerEvent(PointerEventPass.Initial)
                      lastActivity = SystemClock.uptimeMillis()
                    }
                  }
                }
            Box(activity) { ControlsPanel(model, together = together, onFilled = { stage?.barFilled = it }, music = music) { showControls(false) } }
          },
          panel(R.id.subtitle_panel, 3.2f, 1.8f, 400f) { Subtitles() },
      )

  private fun panel(
      id: Int,
      width: Float,
      height: Float,
      dpPerMeter: Float,
      content: @Composable () -> Unit,
  ) =
      ComposeViewPanelRegistration(
          id,
          composeViewCreator = { _, context ->
            ComposeView(context).apply { setContent { QuestUi(model, content) } }
          },
          settingsCreator = {
            UIPanelSettings(
                shape = QuadShapeOptions(width = width, height = height),
                display = DpPerMeterDisplayOptions(dpPerMeter = dpPerMeter),
                style = PanelStyleOptions(themeResourceId = R.style.PanelTheme),
            )
          },
      )

  @OptIn(UnstableApi::class)
  @Composable
  private fun Subtitles() {
    val cues by player.cues.collectAsState()
    val cinema by model.cinema.collectAsState()
    AndroidView(
        factory = {
          SubtitleView(it).apply {
            layoutParams =
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
          }
        },
        update = {
          it.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * cinema.subtitleScale)
          it.setCues(cues)
        },
    )
  }

  companion object {
    /** How much one thumb swipe grows or shrinks the screen: about an eighth. */
    private const val THUMB_RESIZE = 0.12f
    private const val HAND_BEAM_MS = 8_000L
    private const val MIC_REQUEST = 7
    private val SHOW = ButtonBits.ButtonA or ButtonBits.ButtonX
    private val HIDE = ButtonBits.ButtonB or ButtonBits.ButtonY
    private val BACK = ButtonBits.ButtonB or ButtonBits.ButtonY
    private val STICK_UP = ButtonBits.ButtonThumbLU or ButtonBits.ButtonThumbRU
    private val STICK_DOWN = ButtonBits.ButtonThumbLD or ButtonBits.ButtonThumbRD
    private val STICK_LEFT = ButtonBits.ButtonThumbLL or ButtonBits.ButtonThumbRL
    private val STICK_RIGHT = ButtonBits.ButtonThumbLR or ButtonBits.ButtonThumbRR
    private const val NUDGE_HOLD_MS = 450L
    private const val BEAM_REACH = 40f
    private const val BEAM_MISS = 5f
    private const val NUDGE_REPEAT_MS = 250L
  }
}

/** Turns the controllers into a remote control. */
private class RemoteSystem(
    private val pads: () -> PadMap,
    private val onActions: (pressed: Int) -> Unit,
    private val onButtons: (pressed: Int, held: Int, bare: Boolean) -> Unit,
    private val onGrip: (hand: Entity?, buttons: Int) -> Unit,
    private val onStick: (buttons: Int) -> Unit,
    private val onAim: (hand: Entity?, pulled: Boolean) -> Boolean,
    private val onPinch: (same: Boolean) -> Unit,
    private val grabs: (id: Int, at: V3, aiming: Boolean) -> Boolean,
    private val onPointers: (List<Entity>) -> Unit,
    private val onSpread: (amount: Float?) -> Unit,
    private val onPull: (hand: Entity?) -> Boolean,
    private val onThumb: (swiped: Int) -> Unit,
    private val locked: () -> Boolean,
    private val onMiddle: (held: Boolean) -> Unit,
    private val movesPanel: (hand: Entity, closed: Boolean, buttons: Int, allowed: Boolean) -> Boolean,
    private val onKind: (bare: Boolean) -> Unit,
    private val onHands: (List<Hand>) -> Unit,
) : SystemBase() {
  /** How far apart two pinching bare hands were last frame, while they stretch the screen. */
  private var spread: Float? = null
  /** Bare hands that are pinching, each with its trigger bit, or 0 once the pinch is spoken for. */
  private val pinches = HashMap<Entity, Int>()
  /** Bare hands whose middle finger pinches, each with when it began, or 0 once it counted as held. */
  private val middles = HashMap<Entity, Long>()
  /** The bare hand whose pinch turns the view, once it has. */
  private var pulling: Entity? = null
  private var gripping: Entity? = null
  /** The controller that last pressed a button, which picks chairs. */
  private var aiming: Entity? = null

  override fun execute() {
    var pressed = 0
    var actions = 0
    var held = 0
    var sticks = 0
    val grips = HashMap<Entity, Int>()
    val active = ArrayList<Entity>()
    var pulled = false
    val hands = ArrayList<Hand>()
    val pinching = ArrayList<V3>()
    var pincher: Entity? = null
    for (entity in Query.where { has(Controller.id) }.eval().filter { it.isLocal() }) {
      val controller = entity.getComponent<Controller>()
      if (!controller.isActive) continue
      active += entity
      var buttons = controller.buttonState
      var down = controller.changedButtons and buttons
      val at = entity.tryGetComponent<Transform>()?.transform?.t?.let { V3(it.x, it.y, it.z) }
      if (controller.type == ControllerType.HAND) {
        // The headset reports a finger-and-thumb pinch as A (right hand) or X (left), never as a
        // trigger. Here it stands for the trigger: it aims at seats, jumps and picks up snacks.
        // (A middle-finger pinch arrives as B or Y, a fist as the grip.)
        buttons = pinchAsTrigger(buttons)
        down = pinchAsTrigger(down)
        // A bare hand has no grip button: a pinch, or a fist, near a snack picks it up instead
        // of pointing, and opening the hand throws it.
        val closed = buttons and (TRIGGER or GRIP) != 0
        // One that began on the bar under the menu or the player bar moves that, and nothing else.
        if (movesPanel(entity, closed, 0, !locked())) {
          if (at != null) hands += Hand(entity.id.toInt(), at, false, bare = true, tracked = true)
          pinches.remove(entity)
          middles.remove(entity)
          aiming = entity
          continue
        }
        val grabbing = closed && at != null && grabs(entity.id.toInt(), at, aiming == entity)
        if (at != null) hands += Hand(entity.id.toInt(), at, grabbing, bare = true, tracked = true)
        if (grabbing) {
          buttons = buttons and (TRIGGER or GRIP).inv()
          down = down and (TRIGGER or GRIP).inv()
          pinches[entity] = 0
          middles.remove(entity)
        }
        if (locked()) {
          // Locked hands still pick up and throw snacks. Beyond that they only unlock, by the
          // middle finger held.
          pinches.remove(entity)
          middle(entity, buttons and MIDDLE != 0, taps = false)
          continue
        }
        if (!grabbing && at != null && buttons and TRIGGER != 0) {
          pinching += at
          pincher = entity
        }
        middle(entity, buttons and MIDDLE != 0, taps = true)
        // A pinch counts as a trigger pull only once it is let go, and only if the other hand
        // didn't pinch too meanwhile: the first pinch of a two-hand stretch must not also bring
        // up the player bar or the jump line.
        if (down and TRIGGER != 0) {
          pinches[entity] = down and TRIGGER
          // It points from now on, so what lights up is what letting go will pick.
          onPinch(aiming == entity)
          aiming = entity
        }
        down = down and TRIGGER.inv()
        // With the middle finger pinching too, the index finger only came along.
        if (buttons and (GRIP or MIDDLE) != 0 && entity in pinches) pinches[entity] = 0
        if (buttons and TRIGGER == 0) pinches.remove(entity)?.let { down = down or it }
      } else {
        actions = actions or PadButtons.actions(pads(), down)
        buttons = PadButtons.usual(pads(), buttons)
        down = PadButtons.usual(pads(), down)
        if (movesPanel(entity, buttons and (TRIGGER or GRIP) != 0, buttons, true)) {
          if (at != null) hands += Hand(entity.id.toInt(), at, false)
          aiming = entity
          continue
        }
        if (at != null) hands += Hand(entity.id.toInt(), at, buttons and GRIP != 0)
      }
      if (down != 0) aiming = entity
      if (down and TRIGGER != 0) pulled = true
      pressed = pressed or down
      sticks = sticks or buttons
      held = held or (buttons and ButtonBits.AllButtonClickMask)
      if (buttons and GRIP != 0) grips[entity] = buttons
    }
    // A hand that went out of sight mid-pinch pulls nothing when it comes back.
    pinches.keys.retainAll(active.toSet())
    middles.keys.retainAll(active.toSet())
    // The first hand keeps the screen until it lets go.
    val hand = gripping?.takeIf { it in grips } ?: grips.keys.firstOrNull()
    if (hand != null || gripping != null) onGrip(hand, grips[hand] ?: 0)
    gripping = hand
    // While a hand holds the screen, only that hand's stick resizes it.
    if (hand == null) onStick(sticks)
    onHands(hands)
    onPointers(active)
    // Both bare hands pinching stretch the screen between them, and do nothing else meanwhile.
    if (pinching.size == 2) {
      val apart = (pinching[0] - pinching[1]).length().coerceAtLeast(0.03f)
      spread?.let { onSpread(ln(apart / it)) }
      spread = apart
      pinches.keys.forEach { pinches[it] = 0 }
      pulled = false
      pressed = pressed and TRIGGER.inv()
    } else if (spread != null) {
      spread = null
      onSpread(null)
    }
    // One bare hand that pinches at nothing and pulls sideways turns the view, and is no click then.
    val puller = pincher?.takeIf { pinching.size == 1 && gripping == null && (it == pulling || pinches[it] != 0) }
    if (onPull(puller)) {
      pulling = puller
      puller?.let { pinches[it] = 0 }
    } else if (puller == null) pulling = null
    var swiped = 0
    for (entity in Query.where { has(Microgestures.id) }.eval()) {
      val thumb = entity.getComponent<Microgestures>()
      swiped = swiped or (thumb.changedMicrogestures and thumb.microgestureState)
    }
    if (swiped != 0) onThumb(swiped)
    if (aiming !in active) aiming = active.lastOrNull()
    // A trigger that sits the viewer somewhere else does nothing more.
    if (onAim(aiming, pulled)) pressed = pressed and TRIGGER.inv()
    val bare = active.any { it.getComponent<Controller>().type == ControllerType.HAND }
    onKind(bare)
    if (pressed != 0 || held != 0) onButtons(pressed, held, bare)
    if (actions != 0) onActions(actions)
  }

  /** Follows a bare hand's middle-finger pinch: a short one [taps], one held for a second locks. */
  private fun middle(hand: Entity, pinched: Boolean, taps: Boolean) {
    val now = SystemClock.uptimeMillis()
    val began = middles[hand]
    if (pinched) {
      if (began == null) {
        middles[hand] = now
      } else if (began != 0L && now - began >= MIDDLE_HOLD_MS) {
        middles[hand] = 0
        onMiddle(true)
      }
    } else if (began != null) {
      middles.remove(hand)
      if (taps && began != 0L && now - began < MIDDLE_TAP_MS) onMiddle(false)
    }
  }

  companion object {
    private const val MIDDLE_TAP_MS = 700L
    private const val MIDDLE_HOLD_MS = 1_000L
    private val MIDDLE = ButtonBits.ButtonB or ButtonBits.ButtonY
    private val GRIP = ButtonBits.ButtonSqueezeL or ButtonBits.ButtonSqueezeR
    private val TRIGGER = ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR

    /** A bare hand's [buttons] with its pinch (A or X) turned into that hand's trigger. */
    private fun pinchAsTrigger(buttons: Int): Int {
      var out = buttons and (ButtonBits.ButtonA or ButtonBits.ButtonX).inv()
      if (buttons and ButtonBits.ButtonA != 0) out = out or ButtonBits.ButtonTriggerR
      if (buttons and ButtonBits.ButtonX != 0) out = out or ButtonBits.ButtonTriggerL
      return out
    }
  }
}
