package app.stormlight.quest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import app.stormlight.PlayingState
import app.stormlight.R
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Collider
import app.stormlight.cinema.Figure
import app.stormlight.cinema.Posture
import app.stormlight.cinema.Shown
import app.stormlight.cinema.Snack
import app.stormlight.cinema.SnackModels
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.Projection
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.PanelMove
import app.stormlight.cinema.PanelPose
import app.stormlight.cinema.ScreenPlacement
import app.stormlight.cinema.Stereo
import app.stormlight.cinema.V3
import app.stormlight.cinema.VideoFormat
import app.stormlight.cinema.VideoFormats
import app.stormlight.cinema.Scene
import app.stormlight.cinema.Venue
import app.stormlight.cinema.scenery
import app.stormlight.cinema.surround
import com.meta.spatial.core.Color4
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import com.meta.spatial.core.Vector4
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.DepthTest
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.MaterialSidedness
import com.meta.spatial.runtime.PanelSceneObject
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneMaterialAttribute
import com.meta.spatial.runtime.SceneMaterialDataType
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.StereoMode
import com.meta.spatial.runtime.TriangleMesh
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.CylinderShapeOptions
import com.meta.spatial.toolkit.Equirect180ShapeOptions
import com.meta.spatial.toolkit.Equirect360ShapeOptions
import com.meta.spatial.toolkit.Hittable
import com.meta.spatial.toolkit.Material
import com.meta.spatial.toolkit.MediaPanelRenderOptions
import com.meta.spatial.toolkit.MediaPanelSettings
import com.meta.spatial.toolkit.MediaPanelShapeOptions
import com.meta.spatial.toolkit.Mesh
import com.meta.spatial.toolkit.MeshCollision
import com.meta.spatial.toolkit.MeshCreationSystem
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PanelCreationSystem
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.PixelDisplayOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.SceneObjectSystem
import com.meta.spatial.toolkit.Sphere
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.TransformParent
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.VideoSurfacePanelRegistration
import com.meta.spatial.toolkit.Visible
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.concurrent.thread
import kotlin.random.Random

/** Everything in the 3D scene: the rooms, the screen, and where the panels float. */
class CinemaStage(
    private val activity: AppSystemActivity,
    private val player: QuestPlayer,
    private val panelMove: PanelMove,
    private val pads: () -> PadMap,
) {
  private val scene
    get() = activity.scene

  private val black = SceneTexture(Color.valueOf(0f, 0f, 0f))
  private val roomMaterial = createRoomMaterial()
  private val filmLight = FilmLight { roomMaterial.setTexture("emissive", it) }

  /** Places are modelled in the background on the first visit. Null while that runs. */
  private val rooms = HashMap<Environment, List<Entity>?>()
  private val scenes = HashMap<Environment, Scene>()
  private val colliders = HashMap<Environment, Collider>()

  /** The chair each place was last modelled for. The chairs nearby get the most detail. */
  private val roomSeats = HashMap<Environment, Int>()
  private var roomCount = 0

  /** The canvas, border and curtains around the picture, rebuilt when its size changes. */
  private var surround: Entity? = null
  private var surroundFor: Triple<Environment, ScreenPlacement, Boolean>? = null
  private var surroundCount = 0
  private val stars: Entity

  private val browse =
      Entity.create(Panel(R.id.browse_panel), Transform(), Hittable(MeshCollision.NoCollision), Visible(false))
  private val controls =
      Entity.create(Panel(R.id.controls_panel), Transform(), Hittable(MeshCollision.NoCollision), Visible(false))

  /**
   * StormAmp's song, where the screen is, while one plays (and no film does). Only looked at: it is never
   * pointed at, so beams and pinches pass through it to whatever is behind.
   */
  private val music =
      Entity.create(Panel(R.id.stormamp_panel), Transform(), Hittable(MeshCollision.NoCollision), Visible(false))
  private var musicShown = false

  init {
    player.surfacePerPhoto = true
  }

  /** The menu was asked for over a film or a song (Menu on the player bar). */
  private var menuOver = false

  /** A song is playing, with no film: the house lights go down for it as they do for a film. */
  var songPlaying = false

  /** The menu shows while nothing is on, and when it is asked for over a film or a song. */
  private val menuShows
    get() = (playing == null && !musicShown) || menuOver

  /** The player bar may show: a film or a song is on, and the menu isn't over it. */
  private val barAllowed
    get() = (playing != null || musicShown) && !menuOver

  fun showMenuOver(over: Boolean) {
    menuOver = over
    showPanel(browse, menuShows && headHeight != null)
    if (!barAllowed && controlsVisible) setControlsVisible(false)
  }

  fun showMusic(shown: Boolean) {
    musicShown = shown
    placeMusic()
    // The screen's frame and curtains fit the song's picture while it shows, and the film's again after.
    updateSurround((playing?.format?.projection ?: Projection.Flat) == Projection.Flat)
    showMusicPanel()
    // A song has the player bar in the menu's place, as a film has.
    showPanel(browse, menuShows && headHeight != null)
    if (!barAllowed && controlsVisible) setControlsVisible(false)
  }

  private fun placeMusic() {
    if (!musicShown) return
    val place = CinemaLayout.page(settings)
    music.setComponents(
        Transform(Pose(Vector3(place.x, place.y, place.z), facing(place.yaw, place.pitch))),
        Scale(Vector3(place.width / MUSIC_WIDTH)),
    )
  }

  /** Shows the song's panel or not; shown, it still can't be pointed at (unlike [showPanel]'s). */
  private fun showMusicPanel() {
    music.setComponents(Visible(musicShown && playing == null), Hittable(MeshCollision.NoCollision))
  }

  /**
   * Shows or hides a panel. A hidden one can't be pointed at either: otherwise the menu, hidden
   * during a film, would still catch the beam and the pointer right in front of the viewer.
   */
  private fun showPanel(panel: Entity, visible: Boolean) {
    shownPanels[panel] = visible
    // (While one is being moved, the trigger that holds its bar must not press what is on it. Nor do locked
    // bare hands press anything: see lockPresses.)
    val catches = visible && panelMove.held == null && !pressesLocked
    panel.setComponents(
        Visible(visible),
        Hittable(if (catches) MeshCollision.LineTest else MeshCollision.NoCollision),
    )
    if (visible) withPanel(panel) { PadButtons.follow(it, pads) }
    if (panel == controls) barCatches = catches
  }

  private val shownPanels = HashMap<Entity, Boolean>()
  private var pressesLocked = false

  /**
   * Locked bare hands press nothing on the menu or the player bar either: while [locked], neither can be
   * pointed at. They still show.
   */
  fun lockPresses(locked: Boolean) {
    if (locked == pressesLocked) return
    pressesLocked = locked
    for (panel in listOf(browse, controls)) showPanel(panel, shownPanels[panel] == true)
  }

  /** How much of the player bar's panel is filled, from the bottom: the rest is see-through. */
  @Volatile var barFilled = 1f
  private var barCatches = false

  /** Whether a pointer is on the player bar's panel (true), its see-through part (false), or neither. */
  fun onBar(from: Vector3, way: Vector3): Boolean? {
    if (!controlsVisible) return null
    val pose = controls.tryGetComponent<Transform>()?.transform ?: return null
    val scale = controls.tryGetComponent<Scale>()?.scale?.x ?: 1f
    val back = pose.q.inverse()
    val at = back * (from - pose.t)
    val along = back * way
    if (abs(along.z) < 1e-4f) return null
    val far = -at.z / along.z
    if (far <= 0f) return null
    val x = (at.x + along.x * far) / scale
    val y = (at.y + along.y * far) / scale
    if (abs(x) > BAR_WIDTH / 2 || abs(y) > BAR_HEIGHT / 2) return null
    return y <= BAR_HEIGHT * (barFilled - 0.5f)
  }

  /**
   * Lets pointers through the see-through part of the player bar's panel, where its settings
   * sheet would open, rather than stopping them in mid-air. The SDK only knows whole panels, so
   * the panel is out of the pointers' way while one is over that part and none is on the rest.
   */
  fun passPointers(on: List<Boolean?>) {
    if (!controlsVisible || panelMove.held != null || pressesLocked) return
    val catches = on.any { it == true } || on.none { it == false }
    if (catches == barCatches) return
    barCatches = catches
    controls.setComponent(Hittable(if (catches) MeshCollision.LineTest else MeshCollision.NoCollision))
  }
  private val subtitles =
      Entity.create(
          Panel(R.id.subtitle_panel),
          Transform(),
          Hittable(MeshCollision.NoCollision),
          Visible(false),
      )

  private var screen: Screen? = null
  private var settings = CinemaSettings()
  private var playing: PlayingState? = null
  private var placement: ScreenPlacement? = null
  private var shownFormat: VideoFormat? = null
  private var placedFor: CinemaSettings? = null

  /** The shape the film's panel really has, which a moving slider can be ahead of. */
  private var shaped: ScreenPlacement? = null
  private var settling: Runnable? = null
  private var pivot = 0f
  private var shownRoom: Any? = null
  private var headHeight: Float? = null

  /** Frames in a row on which the head's height made no sense. */
  private var headTries = 0

  /** True while [headHeight] is a stand-in, until the head is somewhere that can be measured. */
  private var headGuessed = false
  private var houseLights = 1f
  private var hasCues = false
  private var subtitlesWait: (() -> Unit)? = null

  var controlsVisible = false
    private set

  init {
    activity.registerMeshCreator("mesh://stormlight_stars") {
      SceneMesh.skybox(
          500f,
          SceneMaterial(SceneTexture(starField()), AlphaMode.OPAQUE, SceneMaterial.UNLIT_SHADER),
      )
    }
    stars = hidden("mesh://stormlight_stars")
  }

  // ---- State ----

  fun update(playing: PlayingState?, settings: CinemaSettings) {
    this.playing = playing
    this.settings = settings
    updateRoom()
    updateScreen()
    val moved = placedFor?.let { CinemaLayout.chair(it) } != CinemaLayout.chair(settings)
    if (placedFor?.environment != settings.environment || moved) {
      placeViewer()
    } else if (controlsVisible) placePanels()
  }

  /** True while there is a screen that the viewer can move. */
  val screenMoves
    get() =
        settings.environment.isFree &&
            playing?.plan != null &&
            playing?.format?.projection == Projection.Flat

  fun setControlsVisible(visible: Boolean) {
    controlsVisible = visible && barAllowed
    if (controlsVisible) placePanels()
    showPanel(controls, controlsVisible)
  }

  fun setHasCues(hasCues: Boolean) {
    this.hasCues = hasCues
    if (hasCues && screen != null) {
      subtitlesWait?.invoke()
      subtitlesWait = null
    }
    subtitles.setComponent(Visible(hasCues && screen != null))
  }

  /** Called every frame. */
  fun tick() {
    if (headHeight == null || headGuessed) measureHead() else followPosture()
    placePadlock()
    val target = if (playing?.playing == true || (playing == null && songPlaying)) 0f else 1f
    if (abs(target - houseLights) > 0.002f) {
      houseLights += (target - houseLights) * 0.03f
      updateLighting()
    }
  }

  fun recenter() {
    // Wherever the viewer looks now becomes the way to the screen.
    headHeight = null // Measured again next frame, because the viewer may have sat down.
    headGuessed = false
    headTries = 0
    placedFor = null
  }

  // ---- Viewer and panels ----

  private fun measureHead() {
    val y = scene.getViewerPose().t.y
    // The floor the viewer is on now, which is level 0 until they are first seated.
    val floor = placedFor?.let { CinemaLayout.seat(it)[1] + raised } ?: 0f
    val height = listOf(y - floor, y).firstOrNull { it in 0.6f..2.2f }
    if (height == null && (headGuessed || ++headTries < HEAD_TRIES)) return
    // Lying down, or a floor level set wrongly: after a couple of seconds the nearest sensible
    // height does, rather than leaving the viewer with no menu. A real one still replaces it.
    headHeight = height ?: (y - floor).coerceIn(0.6f, 2.2f)
    headGuessed = height == null
    headTries = 0
    placeViewer()
  }

  /** How far a viewer who really sits is raised where people stand. */
  private var raised = 0f
  private val posture = Posture()

  /**
   * Someone who gets up or sits down where people stand is measured again: the lift that made them stand while
   * they sat would make a giant of them.
   */
  private fun followPosture() {
    val head = headHeight ?: return
    val placed = placedFor ?: return
    if (Venue.of(placed.environment)?.standing != true) return posture.reset()
    val now = scene.getViewerPose().t.y - (CinemaLayout.seat(placed)[1] + raised + lift)
    if (now !in 0.6f..2.2f || !posture.changed(now - head, SystemClock.uptimeMillis())) return
    headHeight = now
    placeViewer()
  }

  private fun placeViewer() {
    val head = headHeight ?: return
    raised = CinemaLayout.standingLift(settings, head)
    val before = placedFor
    placedFor = settings
    val seat = CinemaLayout.seat(settings)
    if (before != null && before.environment == settings.environment) {
      // Another seat, or another setting, in the same place: the viewer moves, and whichever way
      // they face stays as it is. (The scene keeps the head's heading when given no turn.)
      scene.setViewOrigin(seat[0], seat[1] + raised + lift, seat[2])
    } else {
      // Opening, another place, or recentring: the way the viewer looks faces the screen.
      lift = 0f
      scene.setViewOrigin(seat[0], seat[1] + raised, seat[2], CinemaLayout.facing(settings))
    }
    pointAt(null)
    placePanels()
    placeMusic()
    showPanel(browse, menuShows)
    showMusicPanel()
  }

  private fun placePanels() {
    val head = headHeight ?: return
    val seat = CinemaLayout.seat(settings)
    val eye = Vector3(seat[0], seat[1] + head + raised + lift, seat[2])
    val place = CinemaLayout.panels(settings)
    panelEye = V3(eye.x, eye.y, eye.z)
    val menu =
        panelMove.pose(0, panelEye, CinemaLayout.turn(settings, place.menu), CinemaLayout.facing(settings), 0f)
    browse.setComponents(Transform(menu.pose()), Scale(Vector3(place.menuScale)))
    grabBars[0] = PanelMove.bar(menu, MENU_WIDTH * place.menuScale, MENU_HEIGHT * place.menuScale)
    // Below the screen and tilted up, like a tray, clear of the seat in front.
    val tray = CinemaLayout.turn(settings, place.tray)
    val (yaw, pitch) = CinemaLayout.heading(settings)
    val bar = panelMove.pose(1, panelEye, tray, yaw, 22f - pitch)
    controls.setComponents(Transform(bar.pose()), Scale(Vector3(place.trayScale)))
    grabBars[1] = PanelMove.bar(bar, BAR_WIDTH * place.trayScale, BAR_HEIGHT * place.trayScale)
  }

  private fun PanelPose.pose() = Pose(Vector3(centre.x, centre.y, centre.z), facing(yaw, -tilt))

  // ---- The bars under the menu and the player bar ----

  /** The viewer's eyes, as the panels were last placed round them. */
  private var panelEye = V3(0f, 0f, 0f)
  private val grabBars = arrayOfNulls<CinemaLayout.Handle>(2)

  /** What each grab bar last showed as, so that one lying still needs nothing sent. */
  private val grabBarsShown = arrayOfNulls<Pair<CinemaLayout.Handle, Boolean>>(2)

  /** Each panel's bar, faint and bright. */
  private val grabBarParts: List<List<Entity>> by lazy {
    registerBars()
    List(2) { BAR_MESHES.map(::hidden) }
  }

  private fun grabBar(index: Int): CinemaLayout.Handle? {
    val shows = headHeight != null && if (index == 0) menuShows else controlsVisible
    return grabBars[index].takeIf { shows }
  }

  /** The panel whose bar a pointer is on, and how far along the pointer: 0 the menu, 1 the player bar. */
  fun grabBarAt(from: Vector3, way: Vector3): Pair<Int, Float>? =
      (0..1)
          .mapNotNull { i ->
            grabBar(i)?.let { PanelMove.hit(it, V3(from.x, from.y, from.z), V3(way.x, way.y, way.z)) }?.let { i to it }
          }
          .minByOrNull { it.second }

  /** Shows the bars of the panels that show, bright for one in [lit] or held. */
  fun showGrabBars(lit: Set<Int>) {
    for (i in 0..1) {
      val bar = grabBar(i)
      val shown = bar?.let { it to (i == panelMove.held || (panelMove.held == null && i in lit)) }
      if (shown == grabBarsShown[i]) continue
      grabBarsShown[i] = shown
      grabBarParts[i].forEachIndexed { part, entity ->
        if (shown == null) entity.setComponent(Visible(false))
        else
            entity.setComponents(
                Transform(
                    Pose(
                        Vector3(shown.first.centre.x, shown.first.centre.y, shown.first.centre.z),
                        facing(shown.first.yaw, shown.first.pitch))),
                Scale(Vector3(shown.first.width)),
                Visible((part == 1) == shown.second),
            )
      }
    }
  }

  /** A pointer takes hold of the bar it is on. False when it is on neither. */
  fun takePanel(from: Vector3, way: Vector3): Boolean {
    val index = grabBarAt(from, way)?.first ?: return false
    val bar = grabBar(index) ?: return false
    panelMove.take(index, panelEye, bar.centre, V3(from.x, from.y, from.z), V3(way.x, way.y, way.z))
    showPanel(if (index == 0) browse else controls, true)
    return true
  }

  /** The held panel follows the pointer, and goes further away for a positive [push]. */
  fun dragPanel(from: Vector3, way: Vector3, push: Float, seconds: Float) {
    // (One that went away while held stays where it was.)
    if (panelMove.held?.let(::grabBar) == null) return
    panelMove.drag(panelEye, V3(from.x, from.y, from.z), V3(way.x, way.y, way.z), push, seconds)
    placePanels()
  }

  fun releasePanel() {
    if (panelMove.held == null) return
    panelMove.release()
    showPanel(browse, menuShows && headHeight != null)
    showPanel(controls, controlsVisible)
  }

  /** Puts the menu and the player bar back in their usual places. */
  fun resetPanels() {
    panelMove.reset()
    placePanels()
  }

  private fun facing(yaw: Float, pitch: Float) =
      Quaternion(0f, yaw, 0f) * Quaternion(-pitch, 0f, 0f)

  // ---- Tomatoes and popcorn ----

  /** What thrown things bounce off in the place shown now, once it is ready. */
  val collider: Collider?
    get() = colliders[settings.environment]

  /** Where the film is, or would be. */
  val screenPlacement: ScreenPlacement
    get() = screenPlace()

  /** True while the place itself is shown, rather than a 180 or 360 degree film. */
  val showsPlace: Boolean
    get() = (playing?.format?.projection ?: Projection.Flat) == Projection.Flat

  private val pools = HashMap<String, ArrayList<Entity>>()
  private val drawn = HashMap<Entity, Figure>()
  private val registered = HashSet<String>()

  fun showSnacks(shown: List<Shown>) = showFigures("snacks", shown.map(Figure::of))

  /**
   * Draws [figures] for [group]: each model has a pool of copies, and unused ones are hidden. Each
   * group keeps its own pools, so one group never hides another's.
   */
  fun showFigures(group: String, figures: List<Figure>) {
    val byName = figures.groupBy { it.name }
    for ((key, pool) in pools) {
      if (!key.startsWith("$group/")) continue
      val wanted = byName[key.substringAfter('/')].orEmpty()
      place(pool, wanted)
    }
    for ((name, wanted) in byName) {
      val key = "$group/$name"
      if (key in pools) continue
      val pool = ArrayList<Entity>().also { pools[key] = it }
      place(pool, wanted)
    }
  }

  private fun place(pool: ArrayList<Entity>, wanted: List<Figure>) {
    while (pool.size < wanted.size) pool += figureEntity(wanted[pool.size])
    for ((i, entity) in pool.withIndex()) {
      val item = wanted.getOrNull(i)
      val last = drawn[entity]
      if (item == null) {
        if (last != null) {
          entity.setComponent(Visible(false))
          drawn.remove(entity)
        }
        continue
      }
      // Things lying still need nothing sent.
      if (last != null && last.same(item)) continue
      drawn[entity] = item
      val turn = facing(item.yaw, item.pitch) * Quaternion(0f, 0f, item.roll)
      entity.setComponents(
          Transform(Pose(Vector3(item.at.x, item.at.y, item.at.z), turn)),
          Scale(Vector3(item.scale)),
          Visible(true),
      )
    }
  }

  private fun figureEntity(figure: Figure): Entity {
    val name = "mesh://stormlight_figure_${figure.name}"
    if (registered.add(name)) {
      val mesh = figure.mesh
      activity.registerMeshCreator(name) {
        val triangles =
            TriangleMesh(
                mesh.vertexCount,
                mesh.indices.size,
                intArrayOf(0, mesh.indices.size),
                arrayOf(roomMaterial),
            )
        triangles.updateGeometry(0, mesh.positions, mesh.normals, mesh.uvs, mesh.colors)
        triangles.updatePrimitives(0, mesh.indices)
        SceneMesh.fromTriangleMesh(triangles, false)
      }
    }
    return hidden(name)
  }

  // ---- Jumping to another chair ----

  private var pointed: Int? = null

  /**
   * A halo over the chair the viewer points at: a bright band with a soft glow either side, hidden
   * by anything nearer, and a faint copy of the band that shows through, so it can always be found.
   */
  private val haloMaterial by lazy { glowMaterial(Color.argb(255, 255, 224, 140), through = false) }
  private val haloGlowMaterial by lazy { glowMaterial(Color.argb(40, 255, 214, 120), through = false) }
  private val haloThroughMaterial by lazy { glowMaterial(Color.argb(100, 255, 224, 140), through = true) }
  private val halo: List<Entity> by lazy {
    activity.registerMeshCreator("mesh://stormlight_halo") { ringMesh(0.92f, 1.08f, haloMaterial) }
    activity.registerMeshCreator("mesh://stormlight_halo_inner") { ringMesh(0.74f, 0.92f, haloGlowMaterial) }
    activity.registerMeshCreator("mesh://stormlight_halo_outer") { ringMesh(1.08f, 1.28f, haloGlowMaterial) }
    activity.registerMeshCreator("mesh://stormlight_halo_through") { ringMesh(0.92f, 1.08f, haloThroughMaterial) }
    listOf("mesh://stormlight_halo_through", "mesh://stormlight_halo_inner", "mesh://stormlight_halo_outer", "mesh://stormlight_halo")
        .map(::hidden)
  }

  /** A flat colour that glows; [through] shows it through whatever is in front, else it is hidden. */
  private fun glowMaterial(colour: Int, through: Boolean): SceneMaterial {
    val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
    return SceneMaterial(SceneTexture(pixel), AlphaMode.TRANSLUCENT, SceneMaterial.UNLIT_SHADER).apply {
      setDepthTest(if (through) DepthTest.ALWAYS else DepthTest.LESS_OR_EQUAL)
      setDepthWrite(DepthWrite.DISABLE)
    }
  }

  /** The curve to the chair pointed at, drawn as a line of dots, and the ring where it lands. */
  private val jumpMaterial by lazy {
    val colour = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(140, 216, 255)) }
    SceneMaterial(SceneTexture(colour), AlphaMode.TRANSLUCENT, SceneMaterial.UNLIT_SHADER).apply {
      // Seen through the seats and cars in front, as in most VR games.
      setDepthTest(DepthTest.ALWAYS)
      setDepthWrite(DepthWrite.DISABLE)
    }
  }
  private val arcDots: List<Entity> by lazy {
    activity.registerMeshCreator("mesh://stormlight_jump_dot") { SceneMesh.sphere(0.014f, jumpMaterial) }
    List(ARC_DOTS) { hidden("mesh://stormlight_jump_dot") }
  }
  /** The ring where a jump lands: in full where nothing nearer covers it, faintly through it. */
  private val ring: List<Entity> by lazy {
    val solid = glowMaterial(Color.rgb(140, 216, 255), through = false)
    val faint = glowMaterial(Color.argb(100, 140, 216, 255), through = true)
    activity.registerMeshCreator("mesh://stormlight_jump_ring") { ringMesh(0.86f, 1.06f, solid) }
    activity.registerMeshCreator("mesh://stormlight_jump_ring_through") { ringMesh(0.86f, 1.06f, faint) }
    listOf("mesh://stormlight_jump_ring_through", "mesh://stormlight_jump_ring").map(::hidden)
  }

  // ---- The bar under a floating screen ----

  /** The bar, faint while the pointer is on the screen, and bright while on it or holding it. */
  private val handleBars: List<Entity> by lazy {
    registerBars()
    BAR_MESHES.map(::hidden)
  }
  private var barsRegistered = false

  /** The bar's two looks, also used under the menu and the player bar. */
  private fun registerBars() {
    if (barsRegistered) return
    barsRegistered = true
    val faint = glowMaterial(Color.argb(110, 235, 235, 240), through = false)
    val bright = glowMaterial(Color.argb(235, 255, 255, 255), through = false)
    activity.registerMeshCreator(BAR_MESHES[0]) { pillMesh(faint) }
    activity.registerMeshCreator(BAR_MESHES[1]) { pillMesh(bright) }
  }
  private var handleShown = 0

  /** What a pointer is on: 0 neither, 1 the floating screen, 2 the bar under it. */
  fun handleAim(origin: Vector3, direction: Vector3): Int {
    if (!screenMoves) return 0
    val place = screenPlace()
    val handle = CinemaLayout.handle(settings, place) ?: return 0
    return CinemaLayout.handleAim(handle, place, V3(origin.x, origin.y, origin.z), V3(direction.x, direction.y, direction.z))
  }

  /** Shows the bar: 0 hidden, 1 faint, 2 bright. */
  fun showHandle(state: Int) {
    val shown = if (screenMoves) state else 0
    val handle = if (shown == 0) null else CinemaLayout.handle(settings, screenPlace())
    if (handle == null) {
      if (handleShown != 0) handleBars.forEach { it.setComponent(Visible(false)) }
      handleShown = 0
      return
    }
    handleShown = shown
    for ((i, bar) in handleBars.withIndex()) {
      bar.setComponents(
          Transform(Pose(Vector3(handle.centre.x, handle.centre.y, handle.centre.z), facing(handle.yaw, handle.pitch))),
          Scale(Vector3(handle.width)),
          Visible(i == shown - 1),
      )
    }
  }

  /** A bar with round ends, one metre wide, standing up and seen from either side. */
  private fun pillMesh(material: SceneMaterial): SceneMesh {
    val half = 0.5f / CinemaLayout.HANDLE_ASPECT
    val straight = 0.5f - half
    val steps = 12
    val outline = ArrayList<Pair<Float, Float>>()
    for (end in 0..1) {
      val sign = if (end == 0) 1f else -1f
      for (i in 0..steps) {
        val angle = (-90f + 180f * i / steps) * Math.PI.toFloat() / 180f
        outline += (sign * (straight + cos(angle) * half)) to (sign * sin(angle) * half)
      }
    }
    val count = outline.size + 1
    val positions = FloatArray(count * 3)
    val normals = FloatArray(count * 3)
    val uvs = FloatArray(count * 2)
    val colors = IntArray(count) { -1 }
    for ((i, point) in outline.withIndex()) {
      positions[(i + 1) * 3] = point.first
      positions[(i + 1) * 3 + 1] = point.second
    }
    for (v in 0 until count) normals[v * 3 + 2] = -1f
    val indices = IntArray(outline.size * 6)
    for (i in outline.indices) {
      val a = i + 1
      val b = (i + 1) % outline.size + 1
      intArrayOf(0, a, b, 0, b, a).copyInto(indices, i * 6)
    }
    val triangles = TriangleMesh(count, indices.size, intArrayOf(0, indices.size), arrayOf(material))
    triangles.updateGeometry(0, positions, normals, uvs, colors)
    triangles.updatePrimitives(0, indices)
    return SceneMesh.fromTriangleMesh(triangles, false)
  }

  /** Turns the view [degrees] to the right about the viewer, as a stick nudge does. */
  fun nudge(degrees: Float) {
    scene.updateViewOrigin(0f, degrees)
  }

  /** How far the viewer is raised in a cinema by nudges up and down, in metres. */
  private var lift = 0f

  /** Raises the viewer a little ([way] 1) or lowers them (-1). */
  fun nudgeUp(way: Int) {
    if (headHeight == null) return
    lift = (lift + way * CinemaLayout.NUDGE_LIFT).coerceIn(-CinemaLayout.MAX_LIFT, CinemaLayout.MAX_LIFT)
    val seat = CinemaLayout.seat(settings)
    scene.setViewOrigin(seat[0], seat[1] + raised + lift, seat[2])
    placePanels()
  }

  /** True for the menu and the player bar. */
  fun isPanel(entity: Entity?) = entity != null && (entity == browse || entity == controls)

  fun isBar(entity: Entity?) = entity != null && entity == controls

  // ---- The padlock ----

  /** A small padlock, shut and open, that shows in a corner of the view when bare hands lock or unlock. */
  private val padlocks: List<Entity> by lazy {
    val amber = glowMaterial(Color.argb(255, 255, 196, 84), through = true)
    val white = glowMaterial(Color.argb(240, 255, 255, 255), through = true)
    activity.registerMeshCreator("mesh://stormlight_padlock_shut") { padlockMesh(open = false, amber) }
    activity.registerMeshCreator("mesh://stormlight_padlock_open") { padlockMesh(open = true, white) }
    listOf(hidden("mesh://stormlight_padlock_shut"), hidden("mesh://stormlight_padlock_open"))
  }
  private var padlockUntil = 0L
  private var padlockOpen = false
  private var padlockShown = false

  /** Shows the padlock for a moment: shut for [locked], open for not. */
  fun showPadlock(locked: Boolean) {
    padlockOpen = !locked
    padlockUntil = SystemClock.uptimeMillis() + PADLOCK_MS
  }

  /** Keeps the padlock up and to the right of where the viewer looks, then puts it away. */
  private fun placePadlock() {
    val show = SystemClock.uptimeMillis() < padlockUntil
    if (!show && !padlockShown) return
    padlockShown = show
    val head = scene.getViewerPose()
    val at = head.t + head.q * Vector3(0.2f, 0.14f, 0.8f)
    padlocks.forEachIndexed { i, padlock ->
      if (show && (i == 1) == padlockOpen) {
        padlock.setComponents(Transform(Pose(at, head.q)), Visible(true))
      } else {
        padlock.setComponent(Visible(false))
      }
    }
  }

  /** A padlock about 5 cm tall, upright and facing along Z: a body with a shackle, lifted out on one side when [open]. */
  private fun padlockMesh(open: Boolean, material: SceneMaterial): SceneMesh {
    val size = 0.045f
    val points = ArrayList<Float>()
    val indices = ArrayList<Int>()
    fun corner(x: Float, y: Float): Int {
      points += x * size
      points += y * size
      points += 0f
      return points.size / 3 - 1
    }
    // Both ways round, so it shows whichever way it faces.
    fun face(a: Int, b: Int, c: Int, d: Int) { indices += listOf(a, b, c, b, d, c, a, c, b, b, c, d) }
    fun rect(x0: Float, x1: Float, y0: Float, y1: Float) = face(corner(x0, y0), corner(x1, y0), corner(x0, y1), corner(x1, y1))
    rect(-0.5f, 0.5f, -0.7f, 0f)
    val lift = if (open) 0.45f else 0.2f
    rect(-0.36f, -0.22f, 0f, lift)
    rect(0.22f, 0.36f, if (open) lift - 0.15f else 0f, lift)
    val sides = 12
    var last: Pair<Int, Int>? = null
    for (i in 0..sides) {
      val angle = i * Math.PI.toFloat() / sides
      val inner = corner(cos(angle) * 0.22f, lift + sin(angle) * 0.22f)
      val outer = corner(cos(angle) * 0.36f, lift + sin(angle) * 0.36f)
      last?.let { face(it.first, it.second, inner, outer) }
      last = inner to outer
    }
    val count = points.size / 3
    val normals = FloatArray(count * 3).also { for (v in 0 until count) it[v * 3 + 2] = 1f }
    val triangles = TriangleMesh(count, indices.size, intArrayOf(0, indices.size), arrayOf(material))
    triangles.updateGeometry(0, points.toFloatArray(), normals, FloatArray(count * 2), IntArray(count) { -1 })
    triangles.updatePrimitives(0, indices.toIntArray())
    return SceneMesh.fromTriangleMesh(triangles, false)
  }

  // ---- The pointer beams ----

  /** A beam from each controller to what it points at, with a dot there, as in most VR apps. */
  private val beams: List<Pair<Entity, Entity>> by lazy {
    val line = glowMaterial(Color.argb(140, 255, 255, 255), through = false)
    val dot = glowMaterial(Color.argb(235, 255, 255, 255), through = false)
    activity.registerMeshCreator("mesh://stormlight_beam") { beamMesh(line) }
    activity.registerMeshCreator("mesh://stormlight_beam_tip") { SceneMesh.sphere(0.006f, dot) }
    List(2) { hidden("mesh://stormlight_beam") to hidden("mesh://stormlight_beam_tip") }
  }
  private var beamsShown = 0

  /** Draws a beam for each pointer: where it starts, its turn (+Z along the beam), and its length. */
  fun showBeams(pointers: List<Triple<Vector3, Quaternion, Float>>) {
    val count = minOf(pointers.size, beams.size)
    for ((i, pair) in beams.withIndex()) {
      val (beam, tip) = pair
      if (i >= count) {
        if (i < beamsShown) {
          beam.setComponent(Visible(false))
          tip.setComponent(Visible(false))
        }
        continue
      }
      val (from, turn, length) = pointers[i]
      beam.setComponents(Transform(Pose(from, turn)), Scale(Vector3(1f, 1f, length)), Visible(true))
      tip.setComponents(Transform(Pose(from + turn * Vector3(0f, 0f, length), Quaternion())), Visible(true))
    }
    beamsShown = count
  }

  /** A thin beam one metre long along +Z, crossed so it shows from every side, narrowing away. */
  private fun beamMesh(material: SceneMaterial): SceneMesh {
    val near = 0.0022f
    val far = 0.0012f
    val positions = floatArrayOf(
        -near, 0f, 0f, near, 0f, 0f, -far, 0f, 1f, far, 0f, 1f,
        0f, -near, 0f, 0f, near, 0f, 0f, -far, 1f, 0f, far, 1f,
    )
    val normals = FloatArray(positions.size).also { for (v in 0 until 8) it[v * 3 + if (v < 4) 1 else 0] = 1f }
    val uvs = FloatArray(16)
    val colors = IntArray(8) { -1 }
    val indices = intArrayOf(0, 1, 2, 1, 3, 2, 0, 2, 1, 1, 2, 3, 4, 5, 6, 5, 7, 6, 4, 6, 5, 5, 6, 7)
    val triangles = TriangleMesh(8, indices.size, intArrayOf(0, indices.size), arrayOf(material))
    triangles.updateGeometry(0, positions, normals, uvs, colors)
    triangles.updatePrimitives(0, indices)
    return SceneMesh.fromTriangleMesh(triangles, false)
  }

  /** A flat ring from [inner] to [outer] metres out, lying on the ground. */
  private fun ringMesh(inner: Float, outer: Float, material: SceneMaterial): SceneMesh {
    val sides = 48
    val positions = FloatArray((sides + 1) * 2 * 3)
    val normals = FloatArray(positions.size)
    val uvs = FloatArray((sides + 1) * 2 * 2)
    val colors = IntArray((sides + 1) * 2) { -1 }
    for (i in 0..sides) {
      val angle = i * 2 * Math.PI.toFloat() / sides
      for ((k, radius) in floatArrayOf(inner, outer).withIndex()) {
        val v = i * 2 + k
        positions[v * 3] = cos(angle) * radius
        positions[v * 3 + 2] = sin(angle) * radius
        normals[v * 3 + 1] = 1f
        uvs[v * 2] = i.toFloat() / sides
        uvs[v * 2 + 1] = k.toFloat()
      }
    }
    val indices = IntArray(sides * 6)
    for (i in 0 until sides) {
      val a = i * 2
      intArrayOf(a, a + 1, a + 2, a + 1, a + 3, a + 2).copyInto(indices, i * 6)
    }
    val triangles = TriangleMesh(colors.size, indices.size, intArrayOf(0, indices.size), arrayOf(material))
    triangles.updateGeometry(0, positions, normals, uvs, colors)
    triangles.updatePrimitives(0, indices)
    return SceneMesh.fromTriangleMesh(triangles, false)
  }

  private var arcShown = false

  /** Draws the curve from a pointer at [from] along [direction] down to the chair pointed at. */
  private fun showArc(from: Vector3?, direction: Vector3?) {
    val chair = pointed
    val landing = chair?.let { CinemaLayout.landing(settings, it) }
    if (from == null || direction == null || landing == null) {
      if (arcShown) {
        arcDots.forEach { it.setComponent(Visible(false)) }
        ring.forEach { it.setComponent(Visible(false)) }
        arcShown = false
      }
      return
    }
    arcShown = true
    val points =
        CinemaLayout.jumpArc(V3(from.x, from.y, from.z), V3(direction.x, direction.y, direction.z), landing, ARC_DOTS + 1)
    for ((i, dot) in arcDots.withIndex()) {
      val p = points[i + 1]
      dot.setComponents(Transform(Pose(Vector3(p.x, p.y, p.z), Quaternion())), Visible(true))
    }
    for (part in ring) {
      part.setComponents(
          Transform(Pose(Vector3(landing.x, landing.y, landing.z), Quaternion())),
          Scale(Vector3(CinemaLayout.landingRadius(settings))),
          Visible(true),
      )
    }
  }

  /** The chair a pointer from [origin] along [direction] is on, which is then marked. */
  fun chairAt(origin: Vector3, direction: Vector3): Int? {
    if (playing?.format?.projection?.let { it != Projection.Flat } == true) return null
    return CinemaLayout.chairAt(
        settings, V3(origin.x, origin.y, origin.z), V3(direction.x, direction.y, direction.z), pointed)
  }

  /** Marks [chair], or nothing, with the curve from a pointer at [from] along [direction]. */
  fun pointAt(chair: Int?, from: Vector3? = null, direction: Vector3? = null) {
    val changed = chair != pointed
    pointed = chair
    showArc(from, direction)
    if (!changed) return
    val found = chair?.let { CinemaLayout.halo(settings, it, from?.let { f -> V3(f.x, f.y, f.z) }) }
    if (found == null) {
      halo.forEach { it.setComponent(Visible(false)) }
      return
    }
    val (middle, radius) = found
    // Leaning a little towards the viewer, so it reads as a ring from a seat.
    val viewer = from ?: Vector3(middle.x, middle.y, middle.z - 1f)
    val toward = Math.toDegrees(atan2((viewer.x - middle.x).toDouble(), (viewer.z - middle.z).toDouble())).toFloat()
    val pose = Pose(Vector3(middle.x, middle.y, middle.z), Quaternion(0f, toward, 0f) * Quaternion(-CinemaLayout.HALO_TILT, 0f, 0f))
    halo.forEach { it.setComponents(Transform(pose), Scale(Vector3(radius)), Visible(true)) }
  }

  // ---- Rooms ----

  private fun updateRoom() {
    val flat = (playing?.format?.projection ?: Projection.Flat) == Projection.Flat
    val environment = settings.environment
    // Only the halls look different from another seat.
    val seat = CinemaLayout.modelSeat(settings)
    if (environment.hasScenery && roomSeats[environment] != seat) model(environment, seat)
    // Places have many parts, so they are left alone while a slider moves.
    val shown = Triple(flat, environment, roomCount)
    if (shown != shownRoom) {
      shownRoom = shown
      scene.enablePassthrough(environment == Environment.Room && flat)
      for ((place, blocks) in rooms) {
        blocks?.forEach { it.setComponent(Visible(flat && place == environment)) }
      }
      stars.setComponent(Visible(flat && environment.stars))
    }
    updateSurround(flat)
    showPanel(browse, menuShows && headHeight != null)
    showMusicPanel()
    if (!barAllowed && controlsVisible) setControlsVisible(false)
  }

  private fun updateLighting() {
    val place = placement ?: CinemaLayout.screen(settings, 16f / 9f)
    roomMaterial.setAttribute(
        "emissiveFactor",
        Vector4(place.x, place.y, place.z, place.width),
    )
    val stereo = playing?.format?.stereo
    roomMaterial.setAttribute(
        "albedoFactor",
        Vector4(
            place.height,
            // Night never gets darker than the moon allows.
            if (settings.environment.stars) 0.25f + 0.75f * houseLights else houseLights,
            if (stereo == Stereo.SideBySide) 0.5f else 1f,
            if (stereo == Stereo.OverUnder) 0.5f else 1f,
        ),
    )
  }

  private fun updateSurround(flat: Boolean) {
    val environment = settings.environment
    val scene = scenes[environment].takeIf { flat }
    if (scene == null) {
      surround?.let { discard(listOf(it)) }
      surround = null
      surroundFor = null
      return
    }
    // A song's picture covers the screen as a film does, and as close to it: no canvas behind either.
    val page = musicShown && playing?.plan == null
    val wanted =
        Triple(environment, if (page) CinemaLayout.page(settings) else screenPlace(), page || playing?.plan != null)
    if (wanted == surroundFor) return
    surroundFor = wanted
    // Waits for a slider to settle, because every size needs a new mesh.
    activity.window.decorView.postDelayed(
        {
          if (surroundFor == wanted && !activity.isDestroyed) {
            val old = surround
            val mesh = surround(environment, wanted.second, scene, film = wanted.third)
            surround = room("surround${surroundCount++}", mesh).also { it.setComponent(Visible(true)) }
            old?.let { discard(listOf(it)) }
          }
        },
        if (surround == null) 0 else 120,
    )
  }

  /** Where the film is, or an empty 16:9 screen while there is none. */
  private fun screenPlace(): ScreenPlacement =
      playing?.takeIf { it.plan != null }?.let(::place) ?: CinemaLayout.screen(settings, 16f / 9f)

  /** The old version of the place stays until the new one is ready. */
  private fun model(environment: Environment, seat: Int) {
    roomSeats[environment] = seat
    thread(name = "scenery") {
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) // The film comes first.
      val scene = checkNotNull(scenery(environment, seat.takeIf { it >= 0 }))
      val blocks = scene.mesh.blocks(BLOCK)
      val collider = Collider(scene)
      activity.runOnUiThread {
        if (activity.isDestroyed || roomSeats[environment] != seat) return@runOnUiThread
        val old = rooms[environment]
        scenes[environment] = scene
        colliders[environment] = collider
        rooms[environment] =
            blocks.mapIndexed { i, block -> room("${environment.name}_${roomCount}_$i", block) }
        roomCount++
        updateRoom()
        // The new one needs a moment to appear.
        if (old != null) activity.window.decorView.postDelayed({ discard(old) }, 200)
      }
    }
  }

  /** Removes parts of a place for good. The SDK would otherwise keep their meshes in memory. */
  private fun discard(parts: List<Entity>) {
    val names = parts.map { it.getComponent<Mesh>().mesh.toString() }
    parts.forEach { it.destroy() }
    if (activity.isDestroyed) return
    names.forEach(activity::unregisterMeshCreator)
    val meshes = activity.systemManager.findSystem<MeshCreationSystem>().meshManager
    meshes.sweepUnusedMeshes(
        meshes.cachedMeshTokens().filter { token -> names.any { it in token } }.toSet(),
    )
  }

  private fun room(name: String, mesh: Mesh3): Entity {
    activity.registerMeshCreator("mesh://stormlight_$name") {
      val triangles =
          TriangleMesh(
              mesh.vertexCount,
              mesh.indices.size,
              intArrayOf(0, mesh.indices.size),
              arrayOf(roomMaterial),
          )
      triangles.updateGeometry(0, mesh.positions, mesh.normals, mesh.uvs, mesh.colors)
      triangles.updatePrimitives(0, mesh.indices)
      SceneMesh.fromTriangleMesh(triangles, false)
    }
    return hidden("mesh://stormlight_$name")
  }

  private fun hidden(mesh: String) =
      Entity.create(
          Mesh(Uri.parse(mesh)),
          Hittable(MeshCollision.NoCollision),
          Transform(),
          Visible(false),
      )

  private fun createRoomMaterial(): SceneMaterial =
      SceneMaterial.custom(
              "theatre",
              arrayOf(
                  SceneMaterialAttribute("emissive", SceneMaterialDataType.Texture2D),
                  SceneMaterialAttribute("grain", SceneMaterialDataType.Texture2D),
                  SceneMaterialAttribute("emissiveFactor", SceneMaterialDataType.Vector4),
                  SceneMaterialAttribute("albedoFactor", SceneMaterialDataType.Vector4),
              ),
          )
          .apply {
            setSidedness(MaterialSidedness.DOUBLE_SIDED)
            setTexture("emissive", black)
            setTexture("grain", SceneTexture(grain()))
            setAttribute("emissiveFactor", Vector4(0f, 4.7f, -0.45f, 14f))
            setAttribute("albedoFactor", Vector4(7f, 1f, 1f, 1f))
          }

  /** Random greys for fabric, carpet and wood. */
  private fun grain(): Bitmap {
    val random = Random(3)
    val greys = IntArray(256 * 256) { random.nextInt(256).let { Color.rgb(it, it, it) } }
    return Bitmap.createBitmap(greys, 256, 256, Bitmap.Config.ARGB_8888)
  }

  private fun starField(): Bitmap {
    val bitmap = Bitmap.createBitmap(4096, 2048, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(3, 4, 9))
    val random = Random(7)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    repeat(5_000) {
      // Spread evenly over the sphere, so stars don't bunch up overhead.
      val y = (Math.acos(1 - 2 * random.nextDouble()) / Math.PI * bitmap.height).toFloat()
      val brightness = 60 + (195 * random.nextFloat() * random.nextFloat()).toInt()
      val warmth = random.nextInt(-18, 18)
      paint.color =
          Color.rgb(
              (brightness + warmth).coerceIn(0, 255),
              brightness,
              (brightness - warmth).coerceIn(0, 255),
          )
      canvas.drawCircle(random.nextFloat() * bitmap.width, y, 0.6f + random.nextFloat(), paint)
    }
    return bitmap
  }

  // ---- Screen ----

  /** The panel showing the film. Frames go straight to the display, which keeps them whole. */
  private class Screen(val id: Int, val entity: Entity, val session: String) {
    var surface: Surface? = null
  }

  private fun updateScreen() {
    val state = playing
    val plan = state?.plan
    if (state == null || plan == null) {
      // While the next episode loads, keep showing the room but drop the finished picture.
      destroyScreen()
      updateLighting()
      return
    }
    // A photo's panel is made to its size, so it waits for that; the photo before it stays up meanwhile.
    if (state.isPhoto && state.buffering) return
    val lightsRoom =
        settings.screenGlow &&
            state.format.projection == Projection.Flat &&
            settings.environment.hasScenery
    val current = screen
    if (current == null || current.session != plan.session) {
      destroyScreen()
      createScreen(state, plan.session)
    } else if (shownFormat != state.format) reshape(state)
    else if (placement != place(state)) move(current, place(state))
    filmLight.follow(screen?.surface.takeIf { lightsRoom })
    if (!lightsRoom) roomMaterial.setTexture("emissive", black)
    updateLighting()
  }

  private fun place(state: PlayingState): ScreenPlacement =
      CinemaLayout.screen(
          settings,
          VideoFormats.eyeAspect(state.videoWidth, state.videoHeight, state.format.stereo),
      )

  private fun createScreen(state: PlayingState, session: String) {
    val id = nextPanelId++
    activity.registerPanel(
        VideoSurfacePanelRegistration(
            id,
            surfaceConsumer = { _, surface ->
              // A surface that arrives for a screen already replaced is not the film's.
              screen?.takeIf { it.id == id }?.let {
                player.setSurface(surface)
                it.surface = surface
                updateScreen()
              }
            },
            settingsCreator = { directSettings(state) },
        ),
    )
    val entity = Entity.create(Panel(id), Transform(), Visible(true))
    screen = Screen(id, entity, session)
    subtitles.setComponent(TransformParent(entity))
    reshape(state)
  }

  private fun destroyScreen() {
    val old = screen ?: return
    screen = null
    placement = null
    shaped = null
    player.setSurface(null)
    filmLight.follow(null)
    roomMaterial.setTexture("emissive", black)
    subtitles.setComponent(TransformParent(Entity.nullEntity()))
    subtitles.setComponent(Visible(false))
    old.entity.destroy()
    activity.panelRegistrations.remove(old.id)
    activity.systemManager.findSystem<PanelCreationSystem>().panelCreator.remove(old.id)
  }

  /**
   * Follows a slider or a hand. Moving and scaling the panel is cheap, but giving it a new shape
   * can make the film stutter, so that waits until the viewer is done.
   */
  private fun move(target: Screen, place: ScreenPlacement) {
    placement = place
    val real = shaped ?: return // Still being made, and then it gets the latest place.
    pose(target, place, place.width / real.width)
    val bends = abs(place.bend - real.bend) > 0.01f
    if (!bends && place.width == real.width && place.height == real.height) return
    val view = activity.window.decorView
    if (settling != null) {
      if (bends) return // A curve can't be scaled into place, so it changes in steps.
      view.removeCallbacks(settling)
    }
    val settle = Runnable {
      settling = null
      val state = playing
      if (screen === target && state?.plan != null) reshape(state)
    }
    settling = settle
    view.postDelayed(settle, 250)
  }

  /** How far around the viewer a curved screen reaches. */
  private val ScreenPlacement.bend
    get() = radius?.let { width / it } ?: 0f

  private fun pose(target: Screen, place: ScreenPlacement, scale: Float) {
    val back = CinemaLayout.turn(V3(0f, 0f, pivot * scale), place.yaw, place.pitch)
    val position = Vector3(place.x - back.x, place.y - back.y, place.z - back.z)
    target.entity.setComponents(
        Transform(Pose(position, facing(place.yaw, place.pitch))),
        Scale(Vector3(scale)),
    )
  }

  /** Changes the size, curve or 3D layout without interrupting the film. */
  private fun reshape(state: PlayingState) {
    val target = screen ?: return
    val place = place(state)
    placement = place
    shownFormat = state.format
    val config = directSettings(state).toPanelConfigOptions()
    withPanel(target.entity) { panel ->
      if (screen !== target) return@withPanel
      panel.reshape(config)
      val flat = state.format.projection == Projection.Flat
      pivot = if (flat) pivotOffset(panel, place.radius) else 0f
      shaped = place
      if (flat) {
        val latest = placement ?: place
        pose(target, latest, latest.width / place.width)
      } else {
        val seat = CinemaLayout.seat(settings)
        val eyes = Vector3(seat[0], seat[1] + (headHeight ?: 1.2f) + raised, seat[2])
        val ahead = Quaternion(0f, CinemaLayout.facing(settings), 0f)
        target.entity.setComponents(Transform(Pose(eyes, ahead)), Scale(Vector3(1f)))
      }
      placeSubtitles(flat, place)
    }
  }

  /** Subtitles sit just in front of the picture, or float ahead of the viewer in 180/360 video. */
  private fun placeSubtitles(flat: Boolean, place: ScreenPlacement) {
    // Giving a panel a new shape is slow, so this waits until there are words to show.
    subtitlesWait = { shapeSubtitles(flat, place) }
    setHasCues(hasCues)
  }

  private fun shapeSubtitles(flat: Boolean, place: ScreenPlacement) {
    val radius = place.radius
    val shape =
        when {
          !flat -> QuadShapeOptions(3.2f, 1.8f)
          radius != null -> CylinderShapeOptions(radius, place.width, place.height)
          else -> QuadShapeOptions(place.width, place.height)
        }
    val style = PanelStyleOptions(themeResourceId = R.style.PanelTheme)
    val config = UIPanelSettings(shape = shape, style = style).toPanelConfigOptions()
    withPanel(subtitles) { it.reshape(config) }
    val position = if (flat) Vector3(0f, 0f, -0.04f) else Vector3(0f, -0.2f, 3f)
    subtitles.setComponent(Transform(Pose(position, Quaternion())))
  }

  /**
   * Distance from a curved panel's origin to its surface. The origin could be either the middle of
   * the surface or the axis of the cylinder, so this is measured from the real mesh.
   */
  private fun pivotOffset(panel: PanelSceneObject, radius: Float?): Float {
    radius ?: return 0f
    val bounds = panel.mesh?.computeCombinedBounds() ?: return 0f
    val furthest = maxOf(abs(bounds.min.z), abs(bounds.max.z))
    return if (furthest > radius * 0.6f) radius else 0f
  }

  private fun shape(place: ScreenPlacement): MediaPanelShapeOptions =
      place.radius?.let { CylinderShapeOptions(it, place.width, place.height) }
          ?: QuadShapeOptions(place.width, place.height)

  private fun shape(state: PlayingState): MediaPanelShapeOptions =
      when (state.format.projection) {
        Projection.Flat -> shape(place(state))
        Projection.Dome180 -> Equirect180ShapeOptions(radius = 50f)
        Projection.Sphere360 -> Equirect360ShapeOptions(radius = 50f)
      }

  private fun pixels(state: PlayingState) =
      PixelDisplayOptions(
          state.videoWidth.takeIf { it > 0 } ?: 1920,
          state.videoHeight.takeIf { it > 0 } ?: 1080,
      )

  private fun directSettings(state: PlayingState) =
      MediaPanelSettings(
          shape = shape(state),
          display = pixels(state),
          rendering =
              MediaPanelRenderOptions(
                  stereoMode = stereoMode(state.format.stereo),
                  zIndex = if (state.format.projection == Projection.Flat) 0 else -1,
              ),
      )

  /** Panels are created a frame or two after their entity, so this waits for them. */
  private fun withPanel(entity: Entity, tries: Int = 60, action: (PanelSceneObject) -> Unit) {
    val pending = activity.systemManager.findSystem<SceneObjectSystem>().getSceneObject(entity)
    if (pending != null) pending.thenAccept { (it as? PanelSceneObject)?.let(action) }
    else if (tries > 0) {
      activity.window.decorView.postDelayed({ withPanel(entity, tries - 1, action) }, 30)
    }
  }

  companion object {
    private const val PADLOCK_MS = 1_800L
    /** The music panel's own width, in metres (ImmersiveActivity's panel), scaled to the screen's. */
    const val MUSIC_WIDTH = 1.6f
    /** The menu panel's own size, in metres. */
    const val MENU_WIDTH = 1.95f
    const val MENU_HEIGHT = 1.22f
    private val BAR_MESHES = listOf("mesh://stormlight_handle_faint", "mesh://stormlight_handle_bright")
    /** The player bar panel's own size, in metres, with room for a settings sheet. */
    const val BAR_WIDTH = 0.8f
    const val BAR_HEIGHT = 0.495f
    /** Frames to wait for a head height that makes sense: about two seconds at 72 a second. */
    private const val HEAD_TRIES = 144
    /** Size in metres of the parts that are skipped when out of view. */
    private const val BLOCK = 6f

    private var nextPanelId = 1_600_000

    private fun stereoMode(stereo: Stereo) =
        when (stereo) {
          Stereo.Mono -> StereoMode.None
          Stereo.SideBySide -> StereoMode.LeftRight
          Stereo.OverUnder -> StereoMode.UpDown
        }
  }
}

private const val ARC_DOTS = 22
