package app.stormlight.scene

import app.stormlight.PlayingState
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.CinemaSettings
import app.stormlight.cinema.Collider
import app.stormlight.cinema.Figure
import app.stormlight.cinema.Environment
import app.stormlight.cinema.Mesh3
import app.stormlight.cinema.Projection
import app.stormlight.cinema.Scene
import app.stormlight.cinema.ScreenPlacement
import app.stormlight.cinema.Stereo
import app.stormlight.cinema.V3
import app.stormlight.cinema.VideoFormat
import app.stormlight.cinema.VideoFormats
import app.stormlight.cinema.Venue
import app.stormlight.cinema.scenery
import app.stormlight.cinema.surround
import app.stormlight.cinema.wrap
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.joml.Matrix4f
import org.joml.Vector3f
import app.stormlight.scene.gl.*

/**
 * A flat panel. Uses the same coordinates as [CinemaLayout]: +X right, +Y up, +Z towards the
 * screen. [tilt] leans the top away from the viewer, and [yaw] turns the panel to the right.
 */
class Board(
    val centre: Vector3f,
    val width: Float,
    val height: Float,
    val tilt: Float = 0f,
    val yaw: Float = 0f,
) {
  private val right = Vector3f(1f, 0f, 0f).rotateY(yaw)
  private val up = Vector3f(0f, cos(tilt), sin(tilt)).rotateY(yaw)
  private val normal = Vector3f(0f, sin(tilt), -cos(tilt)).rotateY(yaw)

  fun point(u: Float, v: Float): Vector3f =
      Vector3f(centre).fma((u - 0.5f) * width, right).fma((0.5f - v) * height, up)

  class Hit(val u: Float, val v: Float, val distance: Float) {
    val inside
      get() = u in 0f..1f && v in 0f..1f
  }

  fun hit(ray: Ray): Hit? {
    val facing = ray.direction.dot(normal)
    if (facing > -0.01f) return null
    val distance = Vector3f(centre).sub(ray.origin).dot(normal) / facing
    if (distance <= 0) return null
    val offset = ray.at(distance).sub(centre)
    return Hit(offset.dot(right) / width + 0.5f, 0.5f - offset.dot(up) / height, distance)
  }
}

/** [up]: for a controller, the way its top faces, so its model turns with the wrist. */
class Ray(val origin: Vector3f, val direction: Vector3f, val up: Vector3f? = null) {
  fun at(distance: Float): Vector3f = Vector3f(origin).fma(distance, direction)
}

/** A panel in the scene with its picture on the graphics card, made there on first use. */
class SceneBoard(val panel: Surface) {
  val picture by lazy { Picture(panel.width, panel.height) }
  var board: Board? = null
}

/** One eye's view of the scene: [view] maps the world to the eye. */
class EyeView(val projection: Matrix4f, val view: Matrix4f, val left: Boolean)

/**
 * Draws the rooms, the film and the panels. Runs on the graphics thread only.
 *
 * [perVertexLight]: work out the room's light at the corners of its triangles, as the Quest version
 * does, for headsets with a phone's graphics. Only surface texture and polished reflections stay per
 * pixel, and the random values for that are looked up rather than worked out.
 * [bothEyes]: draw the two eyes in one go, into a picture with a layer for each (multiview).
 */
class Stage(private val player: VideoSource, perVertexLight: Boolean = false, private val bothEyes: Boolean = false) {
  private fun program(vertex: String, fragment: String, vararg perEye: String) =
      Program(vertex, fragment, if (bothEyes) perEye.toList() else emptyList())

  private val room =
      if (perVertexLight)
          program(
              LIT_ROOM_VERTEX.replace("//LIGHTING", SMALL_FILM + lighting()),
              LIT_ROOM_FRAGMENT.replace("//LIGHTING", SMALL_FILM + STORED_GRAIN + lighting()),
              "mat4 camera", "vec4 eye")
      else program(ROOM_VERTEX, ROOM_FRAGMENT.replace("//LIGHTING", lighting()), "mat4 camera", "vec4 eye")
  private val image = program(IMAGE_VERTEX, IMAGE_FRAGMENT, "mat4 camera", "vec4 part")
  private val model = program(MODEL_VERTEX, MODEL_FRAGMENT, "mat4 camera")
  private val points = program(STAR_VERTEX, STAR_FRAGMENT, "mat4 camera")

  /** Random greys for fabric, carpet and wood, where they are looked up. */
  private val grain = if (perVertexLight) grain() else null

  /** Places are modelled in the background the first time they are visited. */
  private val models = HashMap<Environment, Pair<Int, CompletableFuture<Triple<Scene, RoomBlocks, Collider>>>>()
  private val roomChairs = HashMap<Environment, Int>()
  private val scenes = HashMap<Environment, Scene>()
  private val rooms = HashMap<Environment, VertexBuffer>()
  private val roomBlocks = HashMap<Environment, RoomBlocks>()
  private val stars = VertexBuffer(3, 3).apply { upload(starField()) }
  private val screen = VertexBuffer(3, 2)
  private val surround = VertexBuffer(3, 3, 2, 4)
  private val snackMesh = VertexBuffer(3, 3, 2, 4)

  /** The snacks [snackMesh] holds, as they were when it was made. */
  private var snacksMade: List<Figure> = emptyList()
  private val colliders = HashMap<Environment, Collider>()

  /** Tomatoes, popcorn and what holds them, to draw this frame. */
  var snacks: List<Figure> = emptyList()

  /** What thrown things bounce off in the place shown now, once it is ready. */
  val collider: Collider?
    get() = colliders[settings.environment]

  /** Where the film is, or would be. */
  val screenPlacement: ScreenPlacement
    get() = placement ?: CinemaLayout.screen(settings, 16f / 9f)
  private var surroundFor: Any? = null
  private val quad = VertexBuffer(3, 2)
  private val handMeshes = List(2) { VertexBuffer(3, 2) }

  private val black = Picture.solid(0xFF000000.toInt())
  private val white = Picture.solid(-1)

  /** A white circle with a soft edge, for the pointer's end. */
  private val disc by lazy {
    val size = 64
    Picture(size, size).apply {
      val pixels = ByteBuffer.allocateDirect(size * size * 4)
      for (y in 0 until size) for (x in 0 until size) {
        val away = sqrt((x - 31.5f) * (x - 31.5f) + (y - 31.5f) * (y - 31.5f))
        val cover = ((30f - away) / 3f).coerceIn(0f, 1f)
        // Premultiplied, in screen colours; the edge's colour is linear light once read back.
        val light = (255 * Math.pow(cover.toDouble(), 1 / 2.2)).toInt().toByte()
        pixels.put(light).put(light).put(light).put((255 * cover).toInt().toByte())
      }
      pixels.flip()
      upload(pixels)
    }
  }
  private var video: Picture? = null
  private var videoFramebuffer = 0
  private var hasPicture = false

  private var settings = CinemaSettings()
  private var format = VideoFormat()
  private var shape: Any? = null
  private var houseLights = 1f

  /** Where the viewer's eyes are when they look straight ahead, sitting down or, where people stand, standing. */
  var eye = Vector3f(0f, EYE_HEIGHT, 0f)
    private set

  /** The way the viewer faces, in radians to the right: at the screen from any chair. */
  var facing = 0f
    private set

  /** Where the controller in each of the viewer's hands is, pointing the way it aims. */
  var controllers: List<Ray?> = emptyList()

  /** The headset's own models of them, drawn instead of the simple ones once there are any. */
  val controllerModels = List(2) { ControllerModel() }

  /** The viewer's bare hands as triangles, each corner as [HandShape.mesh] makes them. */
  var hands: List<FloatArray> = emptyList()
    set(value) {
      field = value
      value.forEachIndexed { i, triangles -> handMeshes[i].upload(triangles) }
    }

  /**
   * Leaves a hole where the flat screen is, for a headset that shows the film there itself, on a
   * layer behind the scene. What is in front of the screen still covers it. The scene then has only a
   * small copy of the film, for the light it throws on the room.
   */
  var filmBehind = false
    private set

  /** That layer, while it may be used. Set before [update]. */
  var filmLayer: FilmLayer? = null

  /** The chair the viewer points at, which is marked. */
  var marked: Int? = null

  /** The pointer aimed at [marked], which the curve to it leaves from. */
  var aim: Ray? = null

  /** The bar under a floating screen: 0 hidden, 1 faint, 2 bright. */
  var handle = 0

  /** The grab bars under the menu and the player bar, each with whether it is lit ([PanelBars.shown]). */
  var grabBars: List<Pair<CinemaLayout.Handle, Boolean>> = emptyList()

  /** A small padlock in a corner of the view: shut for true, open for false, none for null. */
  var padlock: Boolean? = null

  /** How far the viewer is raised in a cinema, by nudges up and down, in metres. */
  var lift = 0f

  /**
   * Whether the headset can show the real room. Without it (or in a window), a host's Passthrough
   * shows as Black void here, while the viewer still counts as in the host's place.
   */
  var passthrough = false

  val showsRoom
    get() = passthrough && settings.environment == Environment.Room && format.projection == Projection.Flat

  /** Where the flat screen is, or null without one. */
  var placement: ScreenPlacement? = null
    private set

  /**
   * A web page shown where the screen is (CinemaLayout.page), or null: the screen's frame and curtains are
   * built round it, flat as it is, with no canvas behind it.
   */
  var page: ScreenPlacement? = null

  /** A song is playing, with no film: the house lights go down for it as they do for a film. */
  var songPlaying = false

  /** Once per frame, before drawing the eyes. */
  fun update(playing: PlayingState?, settings: CinemaSettings, seconds: Float) {
    this.settings = settings
    format = playing?.format ?: VideoFormat()
    val seat = CinemaLayout.seat(settings)
    eye = Vector3f(seat[0], seat[1] + CinemaLayout.eyeHeight(settings) + lift, seat[2])
    facing = Math.toRadians(CinemaLayout.facing(settings).toDouble()).toFloat()
    updateVideo(playing)
    val target = if (playing?.playing == true || (playing == null && songPlaying)) 0f else 1f
    houseLights += (target - houseLights) * (1 - Math.pow(0.1, seconds.toDouble())).toFloat()
  }

  private fun updateVideo(playing: PlayingState?) {
    if (playing?.plan == null) {
      hasPicture = false
      filmBehind = false
      placement = null
      missed = false
      if (player.hasNewFrame()) player.render(sparePicture(), 1, 1, GL_SRGB8_ALPHA8)
      return
    }
    val width = playing.videoWidth
    val height = playing.videoHeight
    val place =
        CinemaLayout.screen(settings, VideoFormats.eyeAspect(width, height, format.stereo))
    placement = place.takeIf { format.projection == Projection.Flat }
    val wanted = listOf(place, format.projection, eye.takeIf { placement == null })
    if (wanted != shape) {
      shape = wanted
      screen.upload(
          when (format.projection) {
            Projection.Flat -> screenMesh(place)
            Projection.Dome180 -> sphereMesh(PI.toFloat())
            Projection.Sphere360 -> sphereMesh(2 * PI.toFloat())
          },
      )
    }
    // A photo is a single frame. If it came before its size was known, or the size of the one before it was
    // still the known one, no other frame follows to put that right.
    val fresh = player.hasNewFrame() || missed || (hasPicture && taken != width to height)
    if (width > 0 && height > 0) {
      missed = false
      if (fresh || hasPicture) takePicture(width, height, fresh)
    } else {
      filmBehind = false
      if (fresh) {
        player.render(sparePicture(), 1, 1, GL_SRGB8_ALPHA8)
        missed = true
      }
    }
  }

  /** Puts the film's newest picture where it shows: on the headset's own layer, or here in full. */
  private fun takePicture(width: Int, height: Int, fresh: Boolean) {
    val layer = filmLayer
    // (A layer that wasn't in use has an old picture, or none.)
    val behind = placement?.let { layer?.show(it, width, height, fresh || !filmBehind) } == true
    // Paused, the picture stays; but going to or from the layer needs the other size of it.
    if (!fresh && behind == filmBehind) return
    filmBehind = behind
    taken = width to height
    // mpv writes finished screen colours, which must be stored as they are.
    glDisable(GL_FRAMEBUFFER_SRGB)
    val target =
        if (behind) {
          val small = videoPicture((width + SMALL - 1) / SMALL, (height + SMALL - 1) / SMALL)
          layer!!.small(videoFramebuffer, small.width, small.height)
          small
        } else {
          videoPicture(width, height).also { player.render(videoFramebuffer, width, height, GL_SRGB8_ALPHA8) }
        }
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    target.updateMips()
    hasPicture = true
  }

  /** A frame came that had no size to be drawn at yet. */
  private var missed = false

  /** The size the picture was last drawn at. */
  private var taken = 0 to 0

  private fun videoPicture(width: Int, height: Int): Picture {
    video?.let { if (it.width == width && it.height == height) return it }
    video?.delete()
    if (videoFramebuffer != 0) glDeleteFramebuffers(videoFramebuffer)
    return Picture(width, height).also {
      video = it
      videoFramebuffer = framebufferFor(it.id)
    }
  }

  private var spare = 0

  /** mpv waits for its frames to be drawn, even when there is nowhere to show them. */
  private fun sparePicture(): Int {
    if (spare == 0) spare = framebufferFor(Picture(1, 1).id)
    return spare
  }

  /** [view] maps the world to the eye. [rays] are pointers to show, with their length. */
  fun draw(
      projection: Matrix4f,
      view: Matrix4f,
      leftEye: Boolean,
      boards: List<SceneBoard>,
      rays: List<Pair<Ray, Float>>,
  ) = draw(listOf(EyeView(projection, view, leftEye)), boards, rays)

  /** Draws for one eye, or with bothEyes for the two of [eyes] at once. */
  fun draw(eyes: List<EyeView>, boards: List<SceneBoard>, rays: List<Pair<Ray, Float>>) {
    val view = eyes[0].view
    glEnable(GL_FRAMEBUFFER_SRGB)
    glEnable(GL_DEPTH_TEST)
    glDepthMask(true)
    glDisable(GL_CULL_FACE)
    glDisable(GL_SCISSOR_TEST)
    glDisable(GL_STENCIL_TEST)
    glColorMask(true, true, true, true)
    glEnable(GL_BLEND)
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    glBindSampler(0, 0)
    glActiveTexture(GL_TEXTURE0)
    val flat = format.projection == Projection.Flat
    val environment = settings.environment
    if (flat && environment.stars) glClearColor(0.0009f, 0.0012f, 0.0027f, 1f)
    else glClearColor(0f, 0f, 0f, if (showsRoom) 0f else 1f)
    glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)

    // The app's z points the other way from OpenGL's.
    val cameras = eyes.map { Matrix4f(it.projection).mul(it.view).scale(1f, 1f, -1f) }

    if (flat && environment.stars) {
      glDepthMask(false)
      glEnable(GL_PROGRAM_POINT_SIZE)
      points.use()
      cameras.forEachIndexed { i, camera -> points.set("camera", i, Matrix4f(camera).translate(eye)) }
      stars.draw(GL_POINTS)
      glDepthMask(true)
    }
    if (flat && environment.hasScenery) {
      roomFor(environment)?.let { drawRoom(it, cameras, eyes) }
    }

    image.use()
    cameras.forEachIndexed { i, camera -> image.set("camera", i, camera) }
    if (hasPicture) {
      image.set("tint", 1f, 1f, 1f, 1f)
      eyes.forEachIndexed { i, eye ->
        val second = if (eye.left) 0f else 0.5f
        when (format.stereo) {
          Stereo.Mono -> image.set("part", i, 0f, 0f, 1f, 1f)
          Stereo.SideBySide -> image.set("part", i, second, 0f, 0.5f, 1f)
          Stereo.OverUnder -> image.set("part", i, 0f, second, 1f, 0.5f)
        }
      }
      glBindTexture(GL_TEXTURE_2D, video!!.id)
      val hole = filmBehind && placement != null
      if (hole) glDisable(GL_BLEND)
      image.set("opaque", if (hole) 2f else 1f, 0f, 0f, 0f)
      screen.draw()
      if (hole) glEnable(GL_BLEND)
      image.set("opaque", 0f, 0f, 0f, 0f)
    }

    for (i in eyes.indices) image.set("part", i, 0f, 0f, 1f, 1f)
    image.set("tint", 1f, 1f, 1f, 1f)
    if (!flat) glDisable(GL_DEPTH_TEST)
    for (item in boards.reversed()) { // Controls go on top of subtitles.
      val board = item.board ?: continue
      glBindTexture(GL_TEXTURE_2D, item.picture.id)
      quad.upload(board.vertices())
      quad.draw()
    }
    glBindTexture(GL_TEXTURE_2D, white.id)
    for ((bar, lit) in grabBars) drawBar(bar, lit)
    for ((ray, length) in rays) {
      val end = ray.at(length)
      image.set("tint", 0.35f, 0.27f, 0.14f, 0.5f)
      quad.upload(beam(ray, length))
      quad.draw()
      // A small round dot, as in the Quest version. It faces the viewer, a little nearer than what
      // it is on, and grows with distance so it looks about the same size everywhere.
      image.set("tint", 0.92f, 0.92f, 0.92f, 0.92f)
      glBindTexture(GL_TEXTURE_2D, disc.id)
      val viewer = view.invert(Matrix4f()).getTranslation(Vector3f())
      end.add(Vector3f(viewer.x, viewer.y, -viewer.z).sub(end).normalize(0.01f))
      val size = 0.004f + length * 0.005f
      val right = Vector3f(view.m00(), view.m10(), -view.m20())
      val up = Vector3f(view.m01(), view.m11(), -view.m21())
      quad.upload(grid(1, 1) { u, v -> Vector3f(end).fma((u - 0.5f) * size, right).fma((0.5f - v) * size, up) })
      quad.draw()
      glBindTexture(GL_TEXTURE_2D, white.id)
    }
    drawControllers()
    drawModels(cameras)
    drawHands()
    drawHandle()
    drawMarker()
    drawJump()
    drawPadlock(view, eyes[0].left)
    glEnable(GL_DEPTH_TEST)
  }

  private val padlockAt = Vector3f()
  private val padlockRight = Vector3f(1f, 0f, 0f)
  private val padlockUp = Vector3f(0f, 1f, 0f)

  /**
   * The padlock, up and to the right of where the viewer looks, over everything: a body with a
   * shackle, lifted out on one side when open. Both eyes draw it where the left eye put it, so it
   * sits at a real distance.
   */
  private fun drawPadlock(view: Matrix4f, leftEye: Boolean) {
    val locked = padlock ?: return
    if (leftEye) {
      val viewer = view.invert(Matrix4f()).getTranslation(Vector3f())
      padlockRight.set(view.m00(), view.m10(), -view.m20())
      padlockUp.set(view.m01(), view.m11(), -view.m21())
      val ahead = Vector3f(-view.m02(), -view.m12(), view.m22())
      padlockAt.set(viewer.x, viewer.y, -viewer.z).fma(0.8f, ahead).fma(0.2f, padlockRight).fma(0.14f, padlockUp)
    }
    val size = 0.045f
    fun at(x: Float, y: Float) = Vector3f(padlockAt).fma(x * size, padlockRight).fma(y * size, padlockUp)
    fun rect(x0: Float, x1: Float, y0: Float, y1: Float) {
      quad.upload(grid(1, 1) { u, v -> at(x0 + (x1 - x0) * u, y0 + (y1 - y0) * v) })
      quad.draw()
    }
    glDisable(GL_DEPTH_TEST)
    glBindTexture(GL_TEXTURE_2D, white.id)
    if (locked) image.set("tint", 1f, 0.77f, 0.33f, 1f) else image.set("tint", 0.94f, 0.94f, 0.94f, 0.94f)
    rect(-0.5f, 0.5f, -0.7f, 0f)
    val lift = if (locked) 0.2f else 0.45f
    rect(-0.36f, -0.22f, 0f, lift)
    rect(0.22f, 0.36f, if (locked) 0f else lift - 0.15f, lift)
    quad.upload(grid(12, 1) { u, v ->
      val angle = u * PI.toFloat()
      val r = 0.22f + 0.14f * v
      at(cos(angle) * r, lift + sin(angle) * r)
    })
    quad.draw()
  }

  /**
   * The controllers the headset has no model of, so the viewer can see their hands and reach for the snacks: a dark handle
   * reaching back from where each one aims, with a pale ring round its head.
   */
  private fun drawControllers() {
    if (controllers.isEmpty()) return
    glEnable(GL_DEPTH_TEST)
    for ((i, ray) in controllers.withIndex()) {
      if (ray == null || controllerModels.getOrNull(i)?.shown == true) continue
      val way = Vector3f(ray.direction).normalize()
      // The controller's own top when it's known, so the model rolls with the wrist and doesn't
      // flip over when it points straight up or down.
      val side = Vector3f(way).cross(ray.up ?: Vector3f(0f, 1f, 0f))
      if (side.length() < 0.01f) side.set(1f, 0f, 0f)
      side.normalize()
      val up = Vector3f(side).cross(way).normalize()
      // The handle leans back and down from the head, as a hand holds it.
      val back = Vector3f(way).mul(-1f).fma(-0.55f, up).normalize()
      val handleUp = Vector3f(side).cross(back).normalize()
      fun tube(from: Vector3f, along: Vector3f, length: Float, r0: Float, r1: Float, across: Vector3f, over: Vector3f) =
          grid(16, 1) { u, v ->
            val a = u * 2 * PI.toFloat()
            val r = r0 + (r1 - r0) * v
            Vector3f(from).fma(v * length, along).fma(cos(a) * r, across).fma(sin(a) * r, over)
          }
      val head = Vector3f(ray.origin).fma(-0.03f, way)
      image.set("tint", 0.07f, 0.07f, 0.08f, 1f)
      quad.upload(tube(head, back, 0.12f, 0.019f, 0.016f, side, handleUp))
      quad.draw()
      // The face of the head, and the ring round it.
      quad.upload(tube(head, way, 0.03f, 0.022f, 0.02f, side, up))
      quad.draw()
      image.set("tint", 0.5f, 0.5f, 0.54f, 1f)
      quad.upload(
          grid(32, 1) { u, v ->
            val a = u * 2 * PI.toFloat()
            val r = 0.034f + 0.008f * v
            Vector3f(head).fma(0.012f, way).fma(cos(a) * r, side).fma(sin(a) * r, up)
          })
      quad.draw()
    }
    glDisable(GL_DEPTH_TEST)
  }

  private fun drawModels(cameras: List<Matrix4f>) {
    val seen = controllerModels.filterIndexed { i, one -> one.shown && controllers.getOrNull(i) != null }
    if (seen.isEmpty()) return
    glEnable(GL_DEPTH_TEST)
    model.use()
    // (The cameras turn the app's z round, and the models point OpenGL's way already.)
    cameras.forEachIndexed { i, camera -> model.set("camera", i, Matrix4f(camera).scale(1f, 1f, -1f)) }
    // Dimmer with the house lights, so they don't glow in front of the film.
    val k = 0.35f + 0.65f * houseLights
    for ((part, place) in seen.flatMap { it.placed() }) {
      model.set("place", place)
      val c = part.colour
      val a = if (part.seeThrough) c[3] else 1f
      model.set("tint", k * a * c[0], k * a * c[1], k * a * c[2], a)
      model.set("look", k, if (part.seeThrough) 0f else 1f, part.from.cut, 0f)
      glBindTexture(GL_TEXTURE_2D, (part.picture ?: white).id)
      part.mesh.draw()
    }
    image.use()
    glBindTexture(GL_TEXTURE_2D, white.id)
    glDisable(GL_DEPTH_TEST)
  }

  /** Dark, lit a little from above, with a pale outline, like the hands in the headset's own menus. */
  private val shade by lazy {
    Picture(32, 32).apply {
      val pixels = ByteBuffer.allocateDirect(32 * 32 * 4)
      for (down in 0 until 32) for (edge in 0 until 32) {
        val rim = edge / 31f
        val light = (255 * (0.30f + 0.22f * (1 - down / 31f) + 0.48f * rim * rim * rim)).toInt().toByte()
        pixels.put(light).put(light).put(light).put(-1)
      }
      pixels.flip()
      upload(pixels)
    }
  }

  /** Bare hands. The real room shows real ones. */
  private fun drawHands() {
    if (hands.isEmpty() || showsRoom) return
    glEnable(GL_DEPTH_TEST)
    glBindTexture(GL_TEXTURE_2D, shade.id)
    // Dimmer with the house lights, so they don't glow in front of the film.
    val k = 0.3f + 0.4f * houseLights
    image.set("tint", k * 0.95f, k * 0.97f, k, 1f)
    for (i in hands.indices) handMeshes[i].draw()
    glBindTexture(GL_TEXTURE_2D, white.id)
    glDisable(GL_DEPTH_TEST)
  }

  /**
   * The curve from the pointer down to the chair pointed at, and a ring where it lands, as in most
   * VR games. Both show through the seats and cars in front.
   */
  private fun drawJump() {
    val chair = marked ?: return
    val ray = aim ?: return
    val landing = CinemaLayout.landing(settings, chair) ?: return
    // From the mouse, the curve starts a little below the eyes, where a hand would be.
    val from =
        if (ray.origin.distance(eye) < 0.05f) Vector3f(eye).add(0f, -0.3f, 0f).fma(0.3f, ray.direction)
        else Vector3f(ray.origin)
    val points =
        CinemaLayout.jumpArc(V3(from.x, from.y, from.z), V3(ray.direction.x, ray.direction.y, ray.direction.z), landing)
    val arc = ArrayList<FloatArray>()
    for (i in 1 until points.size - 1) {
      val a = Vector3f(points[i].x, points[i].y, points[i].z)
      val b = Vector3f(points[i + 1].x, points[i + 1].y, points[i + 1].z)
      val way = Vector3f(b).sub(a)
      val length = way.length()
      if (length < 1e-4f) continue
      arc += ribbon(Ray(a, way.normalize()), length, 0.006f)
    }
    throughAndOver { k ->
      tint(k, 0.5f, 0.78f, 0.92f, 0.92f)
      quad.upload(arc.reduce(FloatArray::plus))
      quad.draw()
      val radius = CinemaLayout.landingRadius(settings)
      val centre = Vector3f(landing.x, landing.y, landing.z)
      fun around(u: Float, r: Float) =
          Vector3f(centre).add(cos(u * 2 * PI.toFloat()) * r, 0f, sin(u * 2 * PI.toFloat()) * r)
      tint(k, 0.11f, 0.17f, 0.2f, 0.2f) // A faint disc inside.
      quad.upload(grid(48, 1) { u, v -> around(u, radius * 0.86f * v) })
      quad.draw()
      tint(k, 0.55f, 0.85f, 1f, 1f)
      quad.upload(grid(48, 1) { u, v -> around(u, radius * (0.86f + 0.2f * v)) })
      quad.draw()
    }
  }

  /** A ribbon [width] wide along a stretch of a line, crossed so it shows from every side. */
  private fun ribbon(ray: Ray, length: Float, width: Float): FloatArray {
    val side = Vector3f(ray.direction).cross(0f, 1f, 0f)
    if (side.length() < 0.01f) side.set(1f, 0f, 0f)
    side.normalize(width)
    val up = Vector3f(ray.direction).cross(side).normalize(width)
    return listOf(side, up).map { w -> grid(1, 1) { u, v -> ray.at(v * length).fma((u - 0.5f) * 2, w) } }
        .reduce(FloatArray::plus)
  }

  /**
   * A halo over the chair the viewer points at, leaning towards them a little so it reads as a
   * ring, with a soft glow round it. The ring where the jump lands is drawn as well.
   */
  /** The bar under a floating screen, which a grip takes hold of to move and resize it. */
  private fun drawHandle() {
    if (handle == 0) return
    val place = placement ?: return
    drawBar(CinemaLayout.handle(settings, place) ?: return, handle == 2)
  }

  /** A bar with round ends to take hold of, brighter when [lit]. */
  private fun drawBar(bar: CinemaLayout.Handle, lit: Boolean) {
    val centre = Vector3f(bar.centre.x, bar.centre.y, bar.centre.z)
    fun axis(v: V3) = CinemaLayout.turn(v, bar.yaw, bar.pitch).let { Vector3f(it.x, it.y, it.z) }
    val right = axis(V3(1f, 0f, 0f))
    val up = axis(V3(0f, 1f, 0f))
    val half = bar.height / 2
    val straight = bar.width / 2 - half
    // Round ends: around the outline, from the middle out.
    fun outline(u: Float): Pair<Float, Float> {
      val angle = u * 2 * PI.toFloat()
      val x = cos(angle) * half
      return (x + if (x >= 0) straight else -straight) to sin(angle) * half
    }
    if (lit) image.set("tint", 0.95f, 0.95f, 0.95f, 0.95f) else image.set("tint", 0.4f, 0.4f, 0.42f, 0.43f)
    quad.upload(grid(48, 1) { u, v ->
      val (x, y) = outline(u)
      Vector3f(centre).fma(x * v, right).fma(y * v, up)
    })
    quad.draw()
  }

  private fun drawMarker() {
    val chair = marked ?: return
    val (middle, radius) = CinemaLayout.halo(settings, chair, V3(eye.x, eye.y, eye.z)) ?: return
    val centre = Vector3f(middle.x, middle.y, middle.z)
    // Towards the viewer, along the ground, and across.
    val toward = Vector3f(eye.x - centre.x, 0f, eye.z - centre.z)
    if (toward.length() < 0.01f) toward.set(0f, 0f, -1f)
    toward.normalize()
    val across = Vector3f(toward).cross(0f, 1f, 0f).normalize()
    val tilt = Math.toRadians(CinemaLayout.HALO_TILT.toDouble()).toFloat()
    val depth = Vector3f(toward).mul(cos(tilt)).add(0f, sin(tilt), 0f)
    fun around(u: Float, r: Float): Vector3f {
      val a = u * 2 * PI.toFloat()
      return Vector3f(centre).fma(cos(a) * r, across).fma(sin(a) * r, depth)
    }
    throughAndOver { k ->
      // Soft glow first, fading out on both sides, then the bright band.
      tint(k, 0.13f, 0.11f, 0.06f, 0.12f)
      quad.upload(grid(64, 1) { u, v -> around(u, radius * (0.74f + 0.18f * v)) })
      quad.draw()
      quad.upload(grid(64, 1) { u, v -> around(u, radius * (1.08f + 0.2f * v)) })
      quad.draw()
      tint(k, 1f, 0.88f, 0.55f, 1f)
      quad.upload(grid(64, 1) { u, v -> around(u, radius * (0.92f + 0.16f * v)) })
      quad.draw()
    }
  }

  /**
   * Draws something twice: faintly through whatever is in front of it, so it can always be found,
   * then in full where nothing nearer covers it, so it never hides the snacks in a hand.
   */
  private fun throughAndOver(draw: (Float) -> Unit) {
    glDisable(GL_DEPTH_TEST)
    draw(0.4f)
    glEnable(GL_DEPTH_TEST)
    glDepthMask(false)
    draw(1f)
    glDepthMask(true)
    glDisable(GL_DEPTH_TEST)
  }

  /** Sets the colour, made fainter by [k]; colours are premultiplied, so all four scale. */
  private fun tint(k: Float, r: Float, g: Float, b: Float, a: Float) = image.set("tint", r * k, g * k, b * k, a * k)

  private fun drawRoom(mesh: VertexBuffer, cameras: List<Matrix4f>, eyes: List<EyeView>) {
    val environment = settings.environment
    // An empty screen waits for the next film.
    val place = placement ?: page ?: CinemaLayout.screen(settings, 16f / 9f)
    // A page covers the screen as a film does, and as close to it: no canvas behind either.
    val covered = hasPicture || (placement == null && page != null)
    val wanted = Triple(environment, place, covered)
    if (surroundFor != wanted) {
      surroundFor = wanted
      val model = surround(environment, place, scenes.getValue(environment), film = covered)
      surround.upload(RoomBlocks.packed(model), model.indices)
    }
    room.use()
    eyes.forEachIndexed { i, eye ->
      val viewer = eye.view.invert(Matrix4f()).getTranslation(Vector3f())
      room.set("camera", i, cameras[i])
      room.set("eye", i, viewer.x, viewer.y, -viewer.z, 1f)
    }
    room.set("screen", place.x, place.y, place.z, place.width)
    room.set(
        "params",
        place.height,
        // Night never gets darker than the moon allows.
        if (environment.stars) 0.25f + 0.75f * houseLights else houseLights,
        if (format.stereo == Stereo.SideBySide) 0.5f else 1f,
        if (format.stereo == Stereo.OverUnder) 0.5f else 1f,
    )
    grain?.let {
      room.set("grain", 1)
      room.set("smaller", if (filmBehind) SMALL_STEPS else 0f, 0f, 0f, 0f)
      glActiveTexture(GL_TEXTURE1)
      glBindTexture(GL_TEXTURE_2D, it.id)
      glActiveTexture(GL_TEXTURE0)
    }
    val film = video.takeIf { hasPicture && settings.screenGlow } ?: black
    glBindTexture(GL_TEXTURE_2D, film.id)
    roomBlocks.getValue(environment).visible(cameras, mesh::drawPart)
    surround.draw()
    if (snacks.isNotEmpty()) {
      makeSnacks()
      snackMesh.draw()
    }
  }

  /** Makes the snacks' mesh again only when one has moved, come or gone: not for each eye, nor each frame. */
  private fun makeSnacks() {
    val now = snacks
    val made = snacksMade
    if (now.size == made.size && now.indices.all { now[it].mesh === made[it].mesh && now[it].same(made[it]) }) return
    snacksMade = now
    val combined = Figure.combine(now)
    snackMesh.upload(RoomBlocks.packed(combined), combined.indices)
  }

  private fun grain(): Picture {
    val random = Random(3)
    val pixels = ByteBuffer.allocateDirect(256 * 256 * 4)
    repeat(256 * 256) {
      // Stored so that it reads back as an even spread from 0 to 1.
      val light = random.nextFloat()
      val stored = if (light <= 0.0031308f) light * 12.92f else 1.055f * Math.pow(light.toDouble(), 1 / 2.4).toFloat() - 0.055f
      val byte = (stored * 255 + 0.5f).toInt().toByte()
      pixels.put(byte).put(byte).put(byte).put(-1)
    }
    pixels.flip()
    return Picture(256, 256).apply { upload(pixels) }
  }

  // ---- Shapes ----

  /** The old version of a place stays until the one for the viewer's new chair is ready. */
  private fun roomFor(environment: Environment): VertexBuffer? {
    // Only the halls, and chairs like the ute's cab, look different from another chair.
    val chair = if (environment == settings.environment) CinemaLayout.modelSeat(settings) else -1
    val shown = rooms[environment]
    if (shown != null && roomChairs[environment] == chair) return shown
    val building = models[environment]
    if (building == null || (building.first != chair && building.second.isDone)) {
      models[environment] =
          chair to
              CompletableFuture.supplyAsync {
                checkNotNull(scenery(environment, chair.takeIf { it >= 0 })).let {
                  Triple(it, RoomBlocks(it.mesh), Collider(it))
                }
              }
      return shown
    }
    if (building.first != chair || !building.second.isDone) return shown
    val (scene, blocks, collider) = building.second.join()
    models.remove(environment)
    scenes[environment] = scene
    colliders[environment] = collider
    roomChairs[environment] = chair
    surroundFor = null
    return (shown ?: VertexBuffer(3, 3, 2, 4)).also {
      it.upload(blocks.vertices, blocks.indices)
      rooms[environment] = it
      roomBlocks[environment] = blocks
    }
  }

  private fun Board.vertices() =
      grid(1, 1) { u, v -> point(u, v) }

  private fun screenMesh(place: ScreenPlacement): FloatArray {
    return grid(if (place.radius == null) 1 else 48, 1) { u, v ->
      val p = place.wrap((u - 0.5f) * place.width, place.y + (0.5f - v) * place.height, 0f)
      val middle = V3(place.x, place.y, place.z)
      val turned = CinemaLayout.turn(p - middle, place.yaw, place.pitch) + middle
      Vector3f(turned.x, turned.y, turned.z)
    }
  }

  private fun sphereMesh(width: Float) =
      grid(64, 48) { u, v ->
        val side = (u - 0.5f) * width
        val height = (0.5f - v) * PI.toFloat()
        Vector3f(sin(side) * cos(height), sin(height), cos(side) * cos(height)).mul(50f).add(eye)
      }

  /** Two triangles per cell, each corner with its position and texture position. */
  private fun grid(columns: Int, rows: Int, point: (Float, Float) -> Vector3f): FloatArray {
    val out = FloatArray(columns * rows * 30)
    var i = 0
    for (row in 0 until rows) for (column in 0 until columns) {
      for ((x, y) in CORNERS) {
        val u = (column + x) / columns.toFloat()
        val v = (row + y) / rows.toFloat()
        val p = point(u, v)
        for (value in floatArrayOf(p.x, p.y, p.z, u, v)) out[i++] = value
      }
    }
    return out
  }

  /** A thin ribbon along the pointer, crossed so it shows from every side. */
  private fun beam(ray: Ray, length: Float): FloatArray {
    val side = Vector3f(ray.direction).cross(0f, 1f, 0f)
    if (side.length() < 0.01f) side.set(1f, 0f, 0f)
    side.normalize(0.0015f)
    val up = Vector3f(ray.direction).cross(side).normalize(0.0015f)
    return listOf(side, up).map { width ->
      grid(1, 1) { u, v -> ray.at(0.03f + v * (length - 0.03f)).fma((u - 0.5f) * 2, width) }
    }.reduce(FloatArray::plus)
  }

  private fun starField(): FloatArray {
    val random = Random(7)
    return FloatArray(5_000 * 6).also { out ->
      repeat(5_000) { i ->
        val y = random.nextFloat() * 2 - 1
        val angle = random.nextFloat() * 2 * PI.toFloat()
        val flat = sqrt(1 - y * y)
        val brightness = 0.05f + random.nextFloat() * random.nextFloat() * random.nextFloat()
        val warmth = (random.nextFloat() - 0.5f) * 0.25f
        floatArrayOf(
            cos(angle) * flat * 500, y * 500, sin(angle) * flat * 500,
            brightness * (1 + warmth), brightness, brightness * (1 - warmth),
        ).copyInto(out, i * 6)
      }
    }
  }

  companion object {
    /** Eye level for someone sitting down. */
    const val EYE_HEIGHT = 1.2f

    /** The film's small copy, beside a layer that shows it in full, has every so many of its pixels across and down. */
    private const val SMALL = 4

    /** How many steps of blur (halvings) smaller that is. */
    private const val SMALL_STEPS = 2f

    private val CORNERS = listOf(0 to 0, 1 to 0, 1 to 1, 0 to 0, 1 to 1, 0 to 1)

    private fun lighting() =
        checkNotNull(Stage::class.java.getResource("/theatreLighting.glsl")).readText()

    /** The film may be the small copy, which starts out some steps of blur along. */
    private const val SMALL_FILM =
        """
        #define STORED_FILM
        uniform vec4 smaller;
        vec3 filmColour(sampler2D film, vec2 uv, float blur) {
          return textureLod(film, uv, max(blur - smaller.x, 0.0)).rgb;
        }
        """

    /** Looking random values up is much quicker than working them out (as in quest/src/shaders/theatre.frag). */
    private const val STORED_GRAIN =
        """
        #define STORED_GRAIN
        uniform sampler2D grain;
        float noise(vec3 p) {
          vec2 at = vec2(p.x + 0.73 * p.y, p.z + 0.41 * p.y) / 256.0;
          return textureLod(grain, fract(at), 0.0).r;
        }
        """

    private const val ROOM_VERTEX =
        """
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec3 normal;
        layout(location = 2) in vec2 surface;
        layout(location = 3) in vec4 baked;
        uniform mat4 camera;
        out vec3 vPosition;
        out vec3 vNormal;
        out vec2 vSurface;
        out vec4 vBaked;
        void main() {
          vPosition = position;
          vNormal = normal;
          vSurface = surface;
          vBaked = vec4(baked.rgb * baked.rgb, baked.a);
          gl_Position = camera * vec4(position, 1.0);
        }
        """

    private const val ROOM_FRAGMENT =
        """
        in vec3 vPosition;
        in vec3 vNormal;
        in vec2 vSurface;
        in vec4 vBaked;
        uniform vec4 eye;
        uniform sampler2D film;
        uniform vec4 screen;
        uniform vec4 params;
        out vec4 outColor;
        //LIGHTING
        void main() {
          vec3 toEye = eye.xyz - vPosition;
          float away = length(toEye);
          toEye /= max(away, 0.001);
          vec3 smoothed = normalize(vNormal);
          float bend = max(length(dFdx(smoothed)), length(dFdy(smoothed)));
          vec3 normal = seenNormal(smoothed, toEye, vSurface.x);
          int kind = surfaceKind(vSurface);
          vec3 light = roomLight(film, vPosition, normal, vBaked, screen, params);
          vec4 paint = PALETTE[kind];
          vec3 albedo = material(kind, weave(kind), paint.rgb, vPosition, away);
          vec3 shine = reflections(
              film, vPosition, normal, toEye, paint.a, albedo, vBaked, screen,
              params, 0.05, bend);
          vec3 colour = albedo * metalLight(paint, light) + shine + ownGlow(paint, vSurface.y, params);
          outColor = vec4(exposed(colour), 1.0);
        }
        """

    /** The room for [perVertexLight], split the way quest/src/shaders/theatre.vert and .frag split it. */
    private const val LIT_ROOM_VERTEX =
        """
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec3 normal;
        layout(location = 2) in vec2 surface;
        layout(location = 3) in vec4 baked;
        uniform mat4 camera;
        uniform vec4 eye;
        uniform sampler2D film;
        uniform vec4 screen;
        uniform vec4 params;
        out vec4 vPlace;
        out vec3 vLight;
        out vec3 vShine;
        flat out vec3 vPaint;
        flat out vec4 vWeave;
        flat out int vKind;
        flat out float vGloss;
        out vec3 vNormal;
        out vec4 vBaked;
        //LIGHTING
        void main() {
          vec4 lit = vec4(baked.rgb * baked.rgb, baked.a);
          vec3 toEye = eye.xyz - position;
          float away = length(toEye);
          toEye /= max(away, 0.001);
          vec3 seen = seenNormal(normalize(normal), toEye, surface.x);
          vKind = surfaceKind(surface);
          vec4 paint = PALETTE[vKind];
          vPlace = vec4(position, away);
          vPaint = paint.rgb;
          vWeave = weave(vKind);
          vLight = metalLight(paint, roomLight(film, position, seen, lit, screen, params));
          vShine = ownGlow(paint, surface.y, params);
          vNormal = seen;
          vBaked = lit;
          // On polished surfaces, reflections worked out at the corners would show up as triangles.
          vGloss = paint.a >= 0.7 ? paint.a : 0.0;
          if (vGloss == 0.0) {
            vShine += reflections(film, position, seen, toEye, paint.a, paint.rgb, lit, screen, params, 0.55, 0.0);
          }
          gl_Position = camera * vec4(position, 1.0);
        }
        """

    private const val LIT_ROOM_FRAGMENT =
        """
        in vec4 vPlace;
        in vec3 vLight;
        in vec3 vShine;
        flat in vec3 vPaint;
        flat in vec4 vWeave;
        flat in int vKind;
        flat in float vGloss;
        in vec3 vNormal;
        in vec4 vBaked;
        uniform vec4 eye;
        uniform sampler2D film;
        uniform vec4 screen;
        uniform vec4 params;
        out vec4 outColor;
        //LIGHTING
        void main() {
          vec3 albedo = material(vKind, vWeave, vPaint, vPlace.xyz, vPlace.w);
          vec3 shine = vShine;
          if (vGloss > 0.0) {
            vec3 toEye = normalize(eye.xyz - vPlace.xyz);
            vec3 normal = normalize(vNormal);
            float bend = max(length(dFdx(normal)), length(dFdy(normal)));
            shine += reflections(
                film, vPlace.xyz, normal, toEye, vGloss, vPaint, vBaked, screen, params, 0.12, bend);
          }
          outColor = vec4(exposed(albedo * vLight + shine), 1.0);
        }
        """

    private const val IMAGE_VERTEX =
        """
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec2 uv;
        uniform mat4 camera;
        uniform vec4 part;
        out vec2 vUv;
        void main() {
          vUv = part.xy + uv * part.zw;
          gl_Position = camera * vec4(position, 1.0);
        }
        """

    private const val IMAGE_FRAGMENT =
        """
        in vec2 vUv;
        uniform sampler2D picture;
        uniform vec4 part;
        uniform vec4 tint;
        uniform vec4 opaque;
        out vec4 outColor;
        void main() {
          // Stay half a pixel inside, so the other eye's picture doesn't leak in at the edge.
          vec2 margin = 0.5 / vec2(textureSize(picture, 0));
          vec2 uv = clamp(vUv, part.xy + margin, part.xy + part.zw - margin);
          outColor = textureGrad(picture, uv, dFdx(vUv), dFdy(vUv)) * tint;
          if (opaque.x > 0.5) outColor.a = 1.0;
          if (outColor.a < 0.004) discard;
          if (opaque.x > 1.5) outColor = vec4(0.0);
        }
        """

    private const val MODEL_VERTEX =
        """
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec2 uv;
        layout(location = 2) in vec3 normal;
        uniform mat4 camera;
        uniform mat4 place;
        out vec2 vUv;
        out vec3 vNormal;
        void main() {
          vUv = uv;
          vNormal = mat3(place) * normal;
          gl_Position = camera * (place * vec4(position, 1.0));
        }
        """

    // look: how bright the light on it is, 1 when it can't be seen through, and the least cover that isn't a hole.
    private const val MODEL_FRAGMENT =
        """
        in vec2 vUv;
        in vec3 vNormal;
        uniform sampler2D picture;
        uniform vec4 tint;
        uniform vec4 look;
        out vec4 outColor;
        void main() {
          outColor = texture(picture, vUv);
          if (outColor.a < look.z) discard;
          outColor *= tint;
          if (look.y > 0.5) outColor.a = 1.0;
          else outColor.rgb *= texture(picture, vUv).a;
          // From above, with a little sheen, or black controllers would have no shape in the dark.
          float up = 0.5 + 0.5 * normalize(vNormal).y;
          outColor.rgb = outColor.rgb * (0.35 + 0.65 * up) + 0.035 * look.x * up * up * outColor.a;
        }
        """

    private const val STAR_VERTEX =
        """
        layout(location = 0) in vec3 position;
        layout(location = 1) in vec3 colour;
        uniform mat4 camera;
        out vec3 vColour;
        void main() {
          vColour = colour;
          gl_Position = camera * vec4(position, 1.0);
          gl_PointSize = 2.5;
        }
        """

    private const val STAR_FRAGMENT =
        """
        in vec3 vColour;
        out vec4 outColor;
        void main() { outColor = vec4(vColour, 1.0); }
        """
  }
}
