package app.marqueevr.xr

import android.app.Activity
import app.marqueevr.cinema.CinemaLayout
import app.marqueevr.cinema.PadMap
import app.marqueevr.cinema.ScreenPlacement
import app.marqueevr.cinema.Stereo
import app.marqueevr.cinema.V3
import app.marqueevr.party.Head
import app.marqueevr.scene.HandInput
import app.marqueevr.scene.HandShape
import app.marqueevr.scene.Ray
import app.marqueevr.scene.Stage
import app.marqueevr.scene.gl.GL_FRAMEBUFFER_SRGB
import app.marqueevr.scene.gl.glEnable
import app.marqueevr.scene.gl.GL_FRAMEBUFFER
import app.marqueevr.scene.gl.glBindFramebuffer
import app.marqueevr.scene.gl.glViewport
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.tan
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f

/** The OpenXR session, in xr.cpp. Every call belongs to the graphics thread. */
object XrNative {
  init {
    System.loadLibrary("marqueexr")
  }

  /** Starts OpenXR and an OpenGL ES context on this thread. Returns why it failed, or null. */
  @JvmStatic external fun create(activity: Activity): String?

  /** The eye picture's width and height, whether the real room can show, whether eyes are smoothed. */
  @JvmStatic external fun info(): IntArray

  @JvmStatic external fun name(): String

  /** Running (bit 0), lost (bit 1), and the session state from bit 8. */
  @JvmStatic external fun poll(): Int

  /** Waits for the next frame and fills [frame] (see the layout in xr.cpp). */
  @JvmStatic external fun beginFrame(frame: FloatArray): Boolean

  /** The framebuffer for the eye's next picture, or -1. */
  @JvmStatic external fun acquire(eye: Int): Int

  @JvmStatic external fun release(eye: Int)

  /** Copies the film's picture to its own layer (see xr.cpp). False when the layer can't show it. */
  @JvmStatic external fun film(framebuffer: Int, width: Int, height: Int, fresh: Boolean): Boolean

  /** The headset's own model of a hand, in the cinema (see xr.cpp). Returns the size [out] needs. */
  @JvmStatic external fun handMesh(hand: Int, matrix: FloatArray, out: FloatArray): Int

  /** [screen]: where the film's own layer goes, or null when it isn't used. */
  @JvmStatic external fun endFrame(drawn: Boolean, room: Boolean, screen: FloatArray?): Boolean

  @JvmStatic external fun error(): String

  @JvmStatic external fun destroy()
}

class HeadsetException(message: String) : Exception(message)

/**
 * A headset through OpenXR on Android. The same maths as the PC's Headset.kt: the runtime's
 * coordinates are turned into "head at the seat, facing the screen".
 */
class XrHeadset(activity: Activity) {
  val name: String
  val passthrough: Boolean
  val eyeWidth: Int
  val eyeHeight: Int

  var state = 0
    private set

  var running = false
    private set

  var lost = false
    private set

  val input = List(2) { HandInput(it) }

  /** What the controllers' buttons do. */
  var pads = PadMap()

  private val curvedLayers: Boolean

  /** Where the viewer's head is and which way it looks, in the cinema, as of this frame. */
  var viewerHead: Head? = null
    private set

  private var anchor: Matrix4f? = null
  private val frame = FloatArray(HANDS + 2 * JOINT_FLOATS)

  init {
    XrNative.create(activity)?.let {
      XrNative.destroy()
      throw HeadsetException(it)
    }
    val info = XrNative.info()
    eyeWidth = info[0]
    eyeHeight = info[1]
    passthrough = info[2] != 0
    curvedLayers = info[4] != 0
    name = XrNative.name()
  }

  fun recentre() {
    anchor = null
    facingFor = null
    tilt = 0f
  }

  /** The place [facing] was set for: it's set again only in another place or on recentring. */
  var facingFor: Any? = null

  private var headPose: Matrix4f? = null

  /** Which way the head's up and forward point in the room, for the developer capture's log. */
  fun headDirections(): String {
    val pose = headPose ?: return "no head"
    val up = pose.transformDirection(Vector3f(0f, 1f, 0f))
    val forward = pose.transformDirection(Vector3f(0f, 0f, -1f))
    return "up %.2f %.2f %.2f, forward %.2f %.2f %.2f".format(up.x, up.y, up.z, forward.x, forward.y, forward.z)
  }

  /** True when the viewer looks more than 45 degrees away from where the screen is. */
  fun turnedAway(): Boolean {
    val anchor = anchor ?: return false
    val pose = headPose ?: return false
    val forward = Matrix4f(anchor).mul(pose).transformDirection(Vector3f(0f, 0f, -1f))
    return abs(atan2(-forward.x, -forward.z)) > Math.toRadians(45.0).toFloat()
  }

  fun pollEvents() {
    val bits = XrNative.poll()
    running = bits and 1 != 0
    lost = bits and 2 != 0
    // Recentred from the headset's own menu: the seat is found again from where the viewer looks now.
    if (bits and 4 != 0) recentre()
    state = bits shr 8
  }

  /**
   * Waits for the next frame and draws it. [prepare] runs once with fresh [input], then [draw] runs
   * once per eye. [eye] is where the viewer's head belongs in the cinema.
   */
  fun frame(
      eye: () -> Vector3f,
      showsRoom: () -> Boolean,
      prepare: () -> Unit,
      draw: (projection: Matrix4f, view: Matrix4f, left: Boolean) -> Unit,
      screen: () -> ScreenPlacement? = { null },
      split: () -> Stereo = { Stereo.Mono },
  ) {
    if (!XrNative.beginFrame(frame)) throw HeadsetException(XrNative.error())
    if (anchor == null) anchor = measureAnchor()
    readInput(eye())
    prepare()
    // The sticks may have turned or moved the viewer in prepare: put the controllers where they
    // are in the new view, or they'd trail it by a frame.
    moveRays(eye())
    val drawn = frame[0] > 0 && frame[1] > 0
    if (drawn) {
      val world = worldFromLocal(eye())
      for (i in 0..1) {
        val framebuffer = XrNative.acquire(i)
        if (framebuffer < 0) throw HeadsetException(XrNative.error())
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glViewport(0, 0, eyeWidth, eyeHeight)
        draw(projection(10 + 11 * i + 7), Matrix4f(world).mul(pose(10 + 11 * i)).invert(), i == 0)
        if (i == 0) afterLeftEye?.invoke(eyeWidth, eyeHeight)
        XrNative.release(i)
      }
    }
    val film = screen()?.let { filmLayer(it, split(), eye()) }
    if (!XrNative.endFrame(drawn, passthrough && showsRoom(), film)) throw HeadsetException(XrNative.error())
  }

  private val models = Array(2) { FloatArray(0) }

  /** The viewer's bare hands to draw, as [Stage.hands] wants them. */
  fun handShapes(eye: Vector3f): List<FloatArray> {
    val matrix = worldFromLocal(eye).get(FloatArray(16))
    val head = viewerHead?.at?.let { Vector3f(it.x, it.y, it.z) } ?: eye
    return input.mapIndexedNotNull { i, hand ->
      val joints = hand.joints ?: return@mapIndexedNotNull null
      val size = XrNative.handMesh(i, matrix, models[i])
      if (size == 0) return@mapIndexedNotNull HandShape.mesh(joints, head)
      if (size != models[i].size) {
        models[i] = FloatArray(size)
        XrNative.handMesh(i, matrix, models[i])
      }
      models[i]
    }
  }

  private val thumbs = IntArray(2)

  private var filmCount = -1

  /**
   * Puts the film's newest picture on a layer of its own, straight to the display, which is
   * sharper than by way of the scene. False where that can't be done.
   */
  fun showFilm(stage: Stage): Boolean {
    val film = stage.film ?: return false
    val place = stage.placement ?: return false
    if (place.radius != null && !curvedLayers) return false
    glEnable(GL_FRAMEBUFFER_SRGB) // Colours are copied as they are only while this is on.
    val shown = XrNative.film(stage.filmFramebuffer, film.width, film.height, stage.filmCount != filmCount)
    if (shown) filmCount = stage.filmCount
    return shown
  }

  /** The film layer's place in the runtime's coordinates (see endFrame in xr.cpp). */
  private fun filmLayer(place: ScreenPlacement, split: Stereo, eye: Vector3f): FloatArray {
    fun axis(v: V3) = CinemaLayout.turn(v, place.yaw, place.pitch).let { Vector3f(it.x, it.y, -it.z) }
    val right = axis(V3(1f, 0f, 0f))
    val up = axis(V3(0f, 1f, 0f))
    val towards = axis(V3(0f, 0f, -1f))
    // A curved layer is placed by the middle of its circle.
    val at = Vector3f(place.x, place.y, -place.z).fma(place.radius ?: 0f, towards)
    val pose =
        Matrix4f(
            right.x, right.y, right.z, 0f, up.x, up.y, up.z, 0f, towards.x, towards.y, towards.z, 0f, at.x, at.y, at.z, 1f)
    val local = worldFromLocal(eye).invert().mul(pose)
    val p = local.getTranslation(Vector3f())
    val q = local.getNormalizedRotation(Quaternionf())
    val eyes = when (split) { Stereo.Mono -> 0f; Stereo.SideBySide -> 1f; Stereo.OverUnder -> 2f }
    return floatArrayOf(p.x, p.y, p.z, q.x, q.y, q.z, q.w, place.width, place.height, place.radius ?: 0f, eyes)
  }

  /** Runs once the left eye is drawn, with its framebuffer still bound: for the developer capture. */
  var afterLeftEye: ((width: Int, height: Int) -> Unit)? = null

  // ---- Positions ----

  /** The way the viewer faces in the cinema, in radians to the right. */
  var facing = 0f

  /** How far the view is tilted up, in radians, by nudges of the left stick in a cinema. */
  var tilt = 0f

  private fun worldFromLocal(eye: Vector3f): Matrix4f =
      Matrix4f().translation(eye.x, eye.y, -eye.z).rotateY(-facing).rotateX(tilt).mul(anchor ?: Matrix4f())

  private fun measureAnchor(): Matrix4f? {
    if (frame[2] == 0f) return null
    val pose = pose(3)
    val position = pose.getTranslation(Vector3f())
    val forward = pose.transformDirection(Vector3f(0f, 0f, -1f))
    return Matrix4f().rotateY(-atan2(-forward.x, -forward.z)).translate(-position.x, -position.y, -position.z)
  }

  /** The pose of 7 floats at [at]: position, then orientation. */
  private fun pose(at: Int): Matrix4f =
      Matrix4f()
          .translationRotate(
              frame[at], frame[at + 1], frame[at + 2],
              Quaternionf(frame[at + 3], frame[at + 4], frame[at + 5], frame[at + 6]))

  /** The field of view at [at]: left, right, up, down. */
  private fun projection(at: Int): Matrix4f =
      Matrix4f()
          .setFrustum(
              NEAR * tan(frame[at]),
              NEAR * tan(frame[at + 1]),
              NEAR * tan(frame[at + 3]),
              NEAR * tan(frame[at + 2]),
              NEAR,
              FAR,
          )

  // ---- Input ----

  private fun readInput(eye: Vector3f) {
    val world = worldFromLocal(eye)
    viewerHead =
        if (frame[2] == 0f) null
        else {
          val pose = pose(3)
          headPose = Matrix4f(pose)
          val matrix = Matrix4f(world).mul(pose)
          val at = matrix.transformPosition(Vector3f())
          val forward = matrix.transformDirection(Vector3f(0f, 0f, -1f)).normalize()
          val up = matrix.transformDirection(Vector3f(0f, 1f, 0f)).normalize()
          Head(V3(at.x, at.y, -at.z), V3(forward.x, forward.y, -forward.z), V3(up.x, up.y, -up.z))
        }
    for (i in 0..1) {
      val base = 32 + 12 * i
      val hand = input[i]
      hand.bare = frame[base + 11] > 0
      val thumb = if (hand.bare) frame[base + 11].toInt() - 1 else 0
      hand.swiped = thumb and thumbs[i].inv()
      thumbs[i] = thumb
      // Nothing is held while another app has the controllers (the headset's own menu, say).
      // A pinch always selects, whatever the trigger was changed to.
      hand.hold(frame[base + 8].toInt().takeIf { it >= 0 }, if (hand.bare) BARE else pads)
      hand.x = frame[base + 9]
      hand.y = frame[base + 10]
      hand.ray = if (frame[base] == 0f) null else Ray(Vector3f(), Vector3f(), Vector3f()).also { place(it, world, base) }
      placeFingers(i, world)
    }
  }

  /** Moves each controller's ray, in place, so everything holding it follows. */
  private fun moveRays(eye: Vector3f) {
    val world = worldFromLocal(eye)
    for (h in 0..1) {
      input[h].ray?.let { place(it, world, 32 + 12 * h) }
      placeFingers(h, world)
    }
  }

  /** Puts a bare hand's joints in the cinema. */
  private fun placeFingers(i: Int, world: Matrix4f) {
    val hand = input[i]
    if (!hand.bare) {
      hand.joints = null
      hand.fingers = null
      return
    }
    val joints = hand.joints ?: FloatArray(JOINT_FLOATS).also { hand.joints = it }
    val from = HANDS + JOINT_FLOATS * i
    val at = Vector3f()
    for (j in 0 until JOINT_FLOATS step 4) {
      world.transformPosition(at.set(frame[from + j], frame[from + j + 1], frame[from + j + 2]))
      joints[j] = at.x
      joints[j + 1] = at.y
      joints[j + 2] = -at.z
      joints[j + 3] = frame[from + j + 3]
    }
    fun tip(j: Int) = Vector3f(joints[j * 4], joints[j * 4 + 1], joints[j * 4 + 2])
    hand.fingers = tip(THUMB_TIP).add(tip(INDEX_TIP)).mul(0.5f)
  }

  private fun place(ray: Ray, world: Matrix4f, base: Int) {
    val matrix = Matrix4f(world).mul(pose(base + 1))
    val origin = matrix.transformPosition(Vector3f())
    val direction = matrix.transformDirection(Vector3f(0f, 0f, -1f)).normalize()
    val up = matrix.transformDirection(Vector3f(0f, 1f, 0f)).normalize()
    ray.origin.set(origin.x, origin.y, -origin.z)
    ray.direction.set(direction.x, direction.y, -direction.z)
    ray.up?.set(up.x, up.y, -up.z)
  }

  fun close() = XrNative.destroy()

  companion object {
    const val NEAR = 0.05f
    const val FAR = 1200f

    /** Where the bare hands' joints start in the frame array, and how many floats each hand has. */
    private const val HANDS = 56
    private const val JOINT_FLOATS = 4 * HandShape.JOINTS
    private val BARE = PadMap()
    private const val THUMB_TIP = 5
    private const val INDEX_TIP = 10

    /** XR_SESSION_STATE_FOCUSED: the app has the controllers, with no system menu over it. */
    const val FOCUSED = 5
  }
}
