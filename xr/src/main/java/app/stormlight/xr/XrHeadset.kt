package app.stormlight.xr

import android.app.Activity
import android.util.Log
import app.stormlight.TestBuild
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.Posture
import app.stormlight.cinema.ScreenPlacement
import app.stormlight.cinema.Stereo
import app.stormlight.cinema.V3
import app.stormlight.party.Head
import app.stormlight.scene.HandInput
import app.stormlight.scene.HandShape
import app.stormlight.scene.LoadedModel
import app.stormlight.scene.ModelFile
import app.stormlight.scene.Ray
import app.stormlight.scene.EyeView
import app.stormlight.scene.gl.GL_FRAMEBUFFER
import app.stormlight.scene.gl.glBindFramebuffer
import app.stormlight.scene.gl.glViewport
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.tan
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f

/** The OpenXR session, in xr.cpp. Every call belongs to the graphics thread. */
object XrNative {
  init {
    System.loadLibrary("stormlightxr")
  }

  /** Starts OpenXR and an OpenGL ES context on this thread. Returns why it failed, or null. */
  @JvmStatic external fun create(activity: Activity): String?

  /**
   * The eye picture's width and height, whether the real room can show, whether eyes are smoothed,
   * whether a layer can be curved, and whether both eyes are drawn at once.
   */
  @JvmStatic external fun info(): IntArray

  @JvmStatic external fun name(): String

  /** Running (bit 0), lost (bit 1), and the session state from bit 8. */
  @JvmStatic external fun poll(): Int

  /** Waits for the next frame and fills [frame] (see the layout in xr.cpp). */
  @JvmStatic external fun beginFrame(frame: FloatArray): Boolean

  /** Goes back to a picture for each eye by itself, before the first frame. */
  @JvmStatic external fun separateEyes(): Boolean

  /** Makes glReadPixels read the left eye's picture ([on]), then puts things back. */
  @JvmStatic external fun readLeft(on: Boolean)

  /** The framebuffer for the eye's next picture (eye 0's for both, when they are drawn at once), or -1. */
  @JvmStatic external fun acquire(eye: Int): Int

  @JvmStatic external fun release(eye: Int)

  /** The film's own layer (see xr.cpp): whether it has a picture, and drawing the next one into it. */
  @JvmStatic external fun filmReady(width: Int, height: Int): Boolean

  @JvmStatic external fun filmBegin(width: Int, height: Int): Int

  @JvmStatic external fun filmEnd(): Boolean

  /** The headset's own model of a hand, in the cinema (see xr.cpp). Returns the size [out] needs. */
  @JvmStatic external fun handMesh(hand: Int, matrix: FloatArray, out: FloatArray): Int

  /** The headset's own model of a controller, as a glTF file (see xr.cpp). Slow, on a thread of its own. */
  @JvmStatic external fun loadModel(hand: Int, known: LongArray): ByteArray?

  /** The names of the parts of a controller's model that the headset moves, and where they are now (see xr.cpp). */
  @JvmStatic external fun modelParts(hand: Int): Array<String>

  @JvmStatic external fun modelState(hand: Int, out: FloatArray): Int

  /** A KTX2 picture as RGBA, the top row first, or null. [size] gets its width and height. */
  @JvmStatic external fun readKtx(file: ByteArray, size: IntArray): ByteArray?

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
  private val controllerModels = controllerModels(activity.getExternalFilesDir(null).takeIf { TestBuild.on })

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

  /** Whether a layer of the headset's own can be curved. */
  val curvedLayers: Boolean

  /** Whether both eyes are drawn at once (multiview). */
  var bothEyes: Boolean
    private set

  /** Where the viewer's head is and which way it looks, in the cinema, as of this frame. */
  var viewerHead: Head? = null
    private set

  private var anchor: Matrix4f? = null
  private val frame = FloatArray(GRIPS + 2 * 8 + 2 * 2)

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
    bothEyes = info[5] != 0
    name = XrNative.name()
  }

  /** Draws the eyes one by one from now on. Before the first frame. */
  fun separateEyes() {
    if (!XrNative.separateEyes()) throw HeadsetException(XrNative.error())
    bothEyes = false
  }

  fun recentre() {
    anchor = null
    facingFor = null
    tilt = 0f
  }

  /** The place [facing] was set for: it's set again only in another place or on recentring. */
  var facingFor: Any? = null

  private var headPose: Matrix4f? = null

  /** Whether the viewer is somewhere people stand. */
  var standing = false

  private val posture = Posture()

  /**
   * Where people stand, the viewer's eyes are at standing height whether they really stand or sit. Should they get
   * up or sit down there, that is measured again: added to the height they have already, it would make a giant of them.
   */
  private fun followPosture() {
    val anchor = anchor ?: return
    val head = headPose ?: return
    if (!standing) return posture.reset()
    val up = Matrix4f(anchor).mul(head).getTranslation(Vector3f()).y
    if (posture.changed(up, System.nanoTime() / 1_000_000)) this.anchor = Matrix4f().translation(0f, -up, 0f).mul(anchor)
  }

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
    if (bits and 8 != 0) controllerModels.changed()
    state = bits shr 8
  }

  /**
   * Waits for the next frame and draws it. [prepare] runs once with fresh [input], then [draw] runs
   * once per eye, or once for both. [eye] is where the viewer's head belongs in the cinema.
   */
  fun frame(
      eye: () -> Vector3f,
      showsRoom: () -> Boolean,
      prepare: () -> Unit,
      draw: (eyes: List<EyeView>) -> Unit,
      screen: () -> ScreenPlacement? = { null },
      split: () -> Stereo = { Stereo.Mono },
  ) {
    if (!XrNative.beginFrame(frame)) throw HeadsetException(XrNative.error())
    if (anchor == null) anchor = measureAnchor() else followPosture()
    readInput(eye())
    prepare()
    // The sticks may have turned or moved the viewer in prepare: put the controllers where they
    // are in the new view, or they'd trail it by a frame.
    moveRays(eye())
    val drawn = frame[0] > 0 && frame[1] > 0
    if (drawn) {
      val world = worldFromLocal(eye())
      val eyes = List(2) { i ->
        EyeView(projection(10 + 11 * i + 7), Matrix4f(world).mul(pose(10 + 11 * i)).invert(), left = i == 0)
      }
      for ((i, seen) in (if (bothEyes) listOf(eyes) else eyes.map(::listOf)).withIndex()) {
        val framebuffer = XrNative.acquire(i)
        if (framebuffer < 0) throw HeadsetException(XrNative.error())
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glViewport(0, 0, eyeWidth, eyeHeight)
        draw(seen)
        if (i == 0) afterLeftEye?.invoke(eyeWidth, eyeHeight)
        XrNative.release(i)
      }
    }
    val film = screen()?.let { filmLayer(it, split(), eye()) }
    if (!XrNative.endFrame(drawn, passthrough && showsRoom(), film)) throw HeadsetException(XrNative.error())
  }

  private val models = Array(2) { FloatArray(0) }

  /** The viewer's bare hands to draw, as the stage's hands want them. */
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

  /** A new model of the controller in [hand], once, when the headset has one. While it is held. */
  fun newModel(hand: Int): LoadedModel? =
      if (frame[GRIPS + 8 * hand] > 0) controllerModels.take(hand)?.also {
        parts[hand] = XrNative.modelParts(hand)
        logAim(hand)
      } else null

  /** For checking that a model points where its controller does: that way, seen from where it is held. */
  private fun logAim(hand: Int) {
    if (!TestBuild.on || frame[32 + 12 * hand] == 0f) return
    val aim = pose(GRIPS + 8 * hand + 1).invert().mul(pose(32 + 12 * hand + 1))
    val way = aim.transformDirection(Vector3f(0f, 0f, -1f))
    val at = aim.getTranslation(Vector3f())
    Log.i("StormLightXr", "Controller $hand points %.2f %.2f %.2f from %.3f %.3f %.3f".format(way.x, way.y, way.z, at.x, at.y, at.z))
  }

  /** Where the controller in [hand] is held, for its model, or null when that isn't known. */
  fun heldAt(hand: Int, eye: Vector3f): Matrix4f? =
      if (frame[GRIPS + 8 * hand] > 0) worldFromLocal(eye).mul(pose(GRIPS + 8 * hand + 1)) else null

  private val parts = Array(2) { emptyArray<String>() }
  private var states = FloatArray(0)

  /** Where the buttons and such of the controller in [hand] are, by name: the headset says, or [model] is moved here. */
  fun movedParts(hand: Int, model: ModelFile?): Map<String, Matrix4f?> {
    val names = parts[hand]
    if (names.isEmpty()) return pressed(hand, model)
    if (states.size < names.size * 8) states = FloatArray(names.size * 8)
    if (XrNative.modelState(hand, states) != names.size) return emptyMap()
    return names.withIndex().associate { (i, name) -> name to if (states[i * 8] > 0) pose(i * 8 + 1, states) else null }
  }

  private fun pressed(hand: Int, model: ModelFile?): Map<String, Matrix4f?> {
    val at = 32 + 12 * hand
    val held = frame[at + 8].toInt().coerceAtLeast(0) // (-1: another app has the controllers.)
    fun down(button: PadButton) = if (held and button.bit != 0) 1f else 0f
    val pulls = GRIPS + 2 * 8 + 2 * hand
    return model?.pressed(
        trigger = frame[pulls], grip = frame[pulls + 1], main = down(PadButton.Lower), back = down(PadButton.Upper),
        stick = down(PadButton.Stick), x = frame[at + 9], y = frame[at + 10]).orEmpty()
  }

  private val thumbs = IntArray(2)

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
  private fun pose(at: Int, frame: FloatArray = this.frame): Matrix4f =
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

  fun close() {
    controllerModels.close()
    XrNative.destroy()
  }

  companion object {
    const val NEAR = 0.05f
    const val FAR = 1200f

    /** Where the bare hands' joints start in the frame array, and how many floats each hand has. */
    private const val HANDS = 56
    private const val JOINT_FLOATS = 4 * HandShape.JOINTS

    /** Where the held controllers' poses start in the frame array. */
    private const val GRIPS = HANDS + 2 * JOINT_FLOATS
    private val BARE = PadMap()
    private const val THUMB_TIP = 5
    private const val INDEX_TIP = 10

    /** XR_SESSION_STATE_FOCUSED: the app has the controllers, with no system menu over it. */
    const val FOCUSED = 5

    /** XR_SESSION_STATE_VISIBLE: the viewer sees the app, though maybe behind the system menu. */
    const val VISIBLE = 4
  }
}
