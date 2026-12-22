package app.marqueevr.quest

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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import app.marqueevr.AppModel
import app.marqueevr.R
import app.marqueevr.cinema.CinemaLayout
import app.marqueevr.cinema.CinemaSettings
import app.marqueevr.cinema.Hand
import app.marqueevr.cinema.Snacks
import app.marqueevr.cinema.Venue
import app.marqueevr.party.HandState
import app.marqueevr.party.Head
import app.marqueevr.party.Together
import app.marqueevr.cinema.V3
import app.marqueevr.ui.BrowsePanel
import app.marqueevr.ui.ControlsPanel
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
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import kotlin.math.exp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.marqueevr.stormamp.StormAmpLink

@kotlin.OptIn(com.meta.spatial.core.SpatialSDKExperimentalAPI::class)
class ImmersiveActivity : AppSystemActivity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val player by lazy { QuestPlayer(applicationContext) }
  private val model: AppModel by lazy { createModel(applicationContext, scope, player) }
  private val together by lazy {
    Together(model, scope, PreferenceStore(applicationContext), model.http.client)
  }
  private val voice by lazy { VoiceIo(together) }
  private val stormAmp by lazy {
    StormAmpLink(
        scope,
        PreferenceStore(applicationContext),
        model::plexAccountToken,
        model::accountName,
        { model.serverId },
        "Marquee VR on Quest",
        ::questStormAmpCookie,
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
    systemManager.registerSystem(
        RemoteSystem(::onButtons, ::onGrip, ::onStick, ::onAim, ::handGrabs, ::onPointers) { hands = it })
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
    val stage = CinemaStage(this, player).also { this.stage = it }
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
    scope.launch {
      combine(stormAmp.state.map { it.showing != null }, model.playing.map { it != null }) { shown, film -> shown && !film }
          .distinctUntilChanged()
          .collect { stage.showStormAmp(it) }
    }
    // A film starting puts StormAmp away (its music keeps going until it's paused there).
    scope.launch { model.playing.map { it != null }.distinctUntilChanged().collect { if (it) stormAmp.hide() } }
    snacks.onThrow = together::threw
    scope.launch {
      // An invitation during a film brings up the player bar, where it shows.
      together.state.map { it.invite }.distinctUntilChanged().collect { invite ->
        if (invite != null && model.playing.value != null) showControls()
      }
    }
    scope.launch {
      together.state.collect { room ->
        val talk = room.mic && together.active
        if (talk && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
          requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
        }
        voice.set(listening = together.active, talking = talk && micAllowed())
      }
    }
    model.start()
  }

  private var wasPlaying = false

  private fun micAllowed() =
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
    super.onRequestPermissionsResult(code, permissions, results)
    if (code != MIC_REQUEST) return
    if (micAllowed()) voice.set(listening = together.active, talking = together.state.value.mic && together.active)
    else together.setMic(false)
  }

  override fun onSceneTick() {
    super.onSceneTick()
    val stage = stage ?: return
    stage.tick()
    throwSnacks(stage)
    val playing = model.playing.value
    val idle = SystemClock.uptimeMillis() - lastActivity > HIDE_AFTER_MS
    val invited = together.state.value.invite != null
    if (stage.controlsVisible && idle && !invited && playing?.playing == true && playing.error == null) {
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
  private fun handGrabs(id: Int, at: V3): Boolean =
      snacks.tray != null && (snacks.gripping(id) || snacks.canGrab(at, bare = true))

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

  /** [pressed] are buttons that went down this frame. [held] are all buttons down now. */
  private fun onButtons(pressed: Int, held: Int, bare: Boolean) {
    val stage = stage ?: return
    // B or Y puts the jump line away first, if it shows; the next press goes on to the rest.
    if (pressed and BACK != 0 && hideAim()) return
    if (model.playing.value == null) {
      if (pressed and BACK != 0) {
        if (stormAmp.state.value.showing != null) stormAmp.hide() else model.back()
      }
      return
    }
    if (held != 0) lastActivity = SystemClock.uptimeMillis()
    when {
      // A or X brings the player bar up; B or Y puts it away. The trigger leaves it be, except
      // with bare hands, which have no buttons: a pinch at nothing brings it up.
      pressed and SHOW != 0 -> if (!stage.controlsVisible) showControls()
      pressed and HIDE != 0 -> if (stage.controlsVisible) showControls(false)
      bare && pressed and PINCH != 0 && !stage.controlsVisible -> showControls()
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

  private fun growth(buttons: Int, seconds: Float): Float {
    var growth = 0f
    if (buttons and STICK_UP != 0) growth += seconds * 0.8f
    if (buttons and STICK_DOWN != 0) growth -= seconds * 0.8f
    return growth
  }

  /** A hand whose grip began off the bar, so it doesn't take hold of the screen until let go. */
  private var refused: Entity? = null

  private var lastPointed = 0L
  private var sheetOpen = false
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

  /** Draws a beam from each controller to what it points at. Bare hands have the system's own. */
  private fun onPointers(active: List<Entity>) {
    val stage = stage ?: return
    var panel = false
    val pointers =
        active.mapNotNull { entity ->
          if (entity.getComponent<Controller>().type == ControllerType.HAND) return@mapNotNull null
          val pose = entity.tryGetComponent<Transform>()?.transform ?: return@mapNotNull null
          val hit = scene.lineSegmentIntersect(pose.t, pose.t + pose.forward() * BEAM_REACH)
          if (stage.isPanel(hit?.entity)) panel = true
          Triple(pose.t, pose.q, hit?.distance ?: BEAM_MISS)
        }
    onPanel = panel
    stage.showBeams(pointers)
  }

  /**
   * Marks the chair a [hand] points at while the controllers show, and sits the viewer there when
   * its trigger is [pulled]. Returns true for a jump.
   */
  /** Until when seats can be aimed at: a few seconds after a trigger pull or a new seat marked. */
  private var aimUntil = 0L
  private var lastMarked: Int? = null

  /** Puts the jump line and halo away until the next trigger pull. True if they showed. */
  private fun hideAim(): Boolean {
    val showed = lastMarked != null && SystemClock.uptimeMillis() < aimUntil
    aimUntil = 0L
    lastMarked = null
    stage?.pointAt(null)
    return showed
  }

  private fun onAim(hand: Entity?, pulled: Boolean): Boolean {
    val stage = stage ?: return false
    val now = SystemClock.uptimeMillis()
    val aimPose = hand?.tryGetComponent<Transform>()?.transform
    stage.showHandle(if (grip != null) 2 else aimPose?.let { stage.handleAim(it.t, it.forward()) } ?: 0)
    // The jump line and halo rest after a few seconds; a trigger pull brings them back, and a
    // pull with a seat marked then jumps there.
    if (now >= aimUntil) {
      if (pulled) aimUntil = now + AIM_MS
      lastMarked = null
      stage.pointAt(null)
      return false
    }
    if (pulled) aimUntil = now + AIM_MS
    // Seats can be picked with the player bar closed too: the halo shows only on a seat aimed at.
    val pose = hand?.tryGetComponent<Transform>()?.transform
    var chair: Int? = null
    if (pose != null && grip == null) {
      val way = pose.forward()
      chair = stage.chairAt(pose.t, way)?.takeIf { found ->
        // Someone else sits there.
        if (together.taken(found)) return@takeIf false
        // A panel in front of the chair gets the pointer instead.
        val away =
            CinemaLayout.chairDistance(
                model.cinema.value, found, V3(pose.t.x, pose.t.y, pose.t.z), V3(way.x, way.y, way.z))
        val panel = scene.lineSegmentIntersect(pose.t, pose.t + way * 60f)
        away != null && (panel == null || panel.distance > away)
      }
    }
    if (chair != null && chair != lastMarked) aimUntil = now + AIM_MS
    lastMarked = chair
    stage.pointAt(chair, pose?.t, pose?.forward())
    if (chair == null || !pulled) return false
    lastActivity = SystemClock.uptimeMillis()
    model.setCinema(CinemaLayout.jumped(model.cinema.value, chair))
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
  }

  override fun onHMDUnmounted() {
    super.onHMDUnmounted()
    resumeOnFocus = false
    model.setPlaying(false)
  }

  override fun onRecenter(isUserInitiated: Boolean) {
    super.onRecenter(isUserInitiated)
    stage?.recenter()
  }

  override fun onSpatialShutdown() {
    voice.set(listening = false, talking = false)
    together.leave()
    model.closePlayer()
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
          panel(R.id.browse_panel, 1.95f, 1.22f, 656f) { BrowsePanel(model, together = together, keyboard = true, stormAmp = stormAmp) },
          // 16:10, the page and the strip along its bottom; scaled to the screen's size (CinemaStage).
          panel(R.id.stormamp_panel, CinemaStage.STORMAMP_WIDTH, 1.0f, 800f) { StormAmpScreen(stormAmp) },
          panel(R.id.controls_panel, 0.8f, 0.495f, 1320f) {
            val activity =
                Modifier.pointerInput(Unit) {
                  awaitPointerEventScope {
                    while (true) {
                      val event = awaitPointerEvent(PointerEventPass.Initial)
                      lastActivity = SystemClock.uptimeMillis()
                      lastPointed = if (event.type == PointerEventType.Exit) 0 else lastActivity
                    }
                  }
                }
            Box(activity) { ControlsPanel(model, onSheet = { sheetOpen = it }, together = together) { showControls(false) } }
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
    private const val HIDE_AFTER_MS = 6_000L
    private const val AIM_MS = 4_000L
    private const val MIC_REQUEST = 7
    private val SHOW = ButtonBits.ButtonA or ButtonBits.ButtonX
    private val HIDE = ButtonBits.ButtonB or ButtonBits.ButtonY
    private val PINCH = ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR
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
    private val onButtons: (pressed: Int, held: Int, bare: Boolean) -> Unit,
    private val onGrip: (hand: Entity?, buttons: Int) -> Unit,
    private val onStick: (buttons: Int) -> Unit,
    private val onAim: (hand: Entity?, pulled: Boolean) -> Boolean,
    private val grabs: (id: Int, at: V3) -> Boolean,
    private val onPointers: (List<Entity>) -> Unit,
    private val onHands: (List<Hand>) -> Unit,
) : SystemBase() {
  private var gripping: Entity? = null
  /** The controller that last pressed a button, which picks chairs. */
  private var aiming: Entity? = null

  override fun execute() {
    var pressed = 0
    var held = 0
    var sticks = 0
    val grips = HashMap<Entity, Int>()
    val active = ArrayList<Entity>()
    var pulled = false
    val hands = ArrayList<Hand>()
    for (entity in Query.where { has(Controller.id) }.eval().filter { it.isLocal() }) {
      val controller = entity.getComponent<Controller>()
      if (!controller.isActive) continue
      active += entity
      var buttons = controller.buttonState
      var down = controller.changedButtons and buttons
      val at = entity.tryGetComponent<Transform>()?.transform?.t?.let { V3(it.x, it.y, it.z) }
      if (controller.type == ControllerType.HAND) {
        // A bare hand has no grip button: a pinch, or a fist, near a snack picks it up instead
        // of pointing, and opening the hand throws it.
        val closed = buttons and (TRIGGER or GRIP) != 0
        val grabbing = closed && at != null && grabs(entity.id.toInt(), at)
        if (at != null) hands += Hand(entity.id.toInt(), at, grabbing, bare = true)
        if (grabbing) {
          buttons = buttons and (TRIGGER or GRIP).inv()
          down = down and (TRIGGER or GRIP).inv()
        }
      } else if (at != null) {
        hands += Hand(entity.id.toInt(), at, buttons and GRIP != 0)
      }
      if (down != 0) aiming = entity
      if (down and TRIGGER != 0) pulled = true
      pressed = pressed or down
      sticks = sticks or buttons
      held = held or (buttons and ButtonBits.AllButtonClickMask)
      if (buttons and GRIP != 0) grips[entity] = buttons
    }
    // The first hand keeps the screen until it lets go.
    val hand = gripping?.takeIf { it in grips } ?: grips.keys.firstOrNull()
    if (hand != null || gripping != null) onGrip(hand, grips[hand] ?: 0)
    gripping = hand
    // While a hand holds the screen, only that hand's stick resizes it.
    if (hand == null) onStick(sticks)
    onHands(hands)
    onPointers(active)
    if (aiming !in active) aiming = active.lastOrNull()
    // A trigger that sits the viewer somewhere else does nothing more.
    if (onAim(aiming, pulled)) pressed = pressed and TRIGGER.inv()
    val bare = active.any { it.getComponent<Controller>().type == ControllerType.HAND }
    if (pressed != 0 || held != 0) onButtons(pressed, held, bare)
  }

  companion object {
    private val GRIP = ButtonBits.ButtonSqueezeL or ButtonBits.ButtonSqueezeR
    private val TRIGGER = ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR
  }
}
