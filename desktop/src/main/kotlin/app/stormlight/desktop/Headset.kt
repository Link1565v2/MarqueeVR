package app.stormlight.desktop

import app.stormlight.cinema.PadButton
import app.stormlight.cinema.PadMap
import app.stormlight.cinema.Posture
import app.stormlight.scene.HandInput
import app.stormlight.scene.*

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.tan
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL43C.*
import org.lwjgl.openxr.*
import org.lwjgl.openxr.KHROpenGLEnable.*
import org.lwjgl.openxr.XR10.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.NULL

class HeadsetException(message: String) : Exception(message)

/** A headset through OpenXR, which works with SteamVR and other PC runtimes. */
class Headset(private val window: Long) {
  private val instance: XrInstance
  private val session: XrSession
  private val local: XrSpace
  private val head: XrSpace
  private val eyes: List<Eye>
  private val actions: XrActionSet
  private val aims: List<XrSpace>
  /** One for each [PadButton], in order. What they do is up to [pads]. */
  private lateinit var buttons: List<XrAction>
  private lateinit var stick: XrAction
  private lateinit var aim: XrAction
  private val hands = LongArray(2)

  /** The controllers' own models, where the VR software has them. */
  private var models: HeadsetModels? = null
  private var hasModels = false
  private var system = 0L

  var name = ""
    private set

  /** True when the runtime can show the real room behind the app. */
  var passthrough = false
    private set

  var state = XR_SESSION_STATE_IDLE
    private set

  var running = false
    private set

  /** Set when the runtime or the headset is gone. */
  var lost = false
    private set

  /** Set when the VR software told the app to leave (Exit VR in its menu), rather than failing. */
  var exiting = false
    private set

  val input = List(2) { HandInput(it) }

  /** What the controllers' buttons do. */
  var pads = PadMap()

  /** Where the viewer's head is and which way it looks, in the cinema, as of this frame. */
  var viewerHead: app.stormlight.party.Head? = null
    private set

  val eyeWidth
    get() = eyes[0].target.width

  val eyeHeight
    get() = eyes[0].target.height

  /** Turns the runtime's coordinates into "head at the origin, facing the screen". */
  private var anchor: Matrix4f? = null

  private class Eye(
      val chain: XrSwapchain,
      val framebuffers: IntArray,
      val target: EyeTarget,
  )

  init {
    MemoryStack.stackPush().use { stack ->
      instance = createInstance(stack)
      var made = emptyList<Eye>()
      try {
        findSystem(stack)
        session = createSession(stack, window)
        local = space(stack, XR_REFERENCE_SPACE_TYPE_LOCAL)
        head = space(stack, XR_REFERENCE_SPACE_TYPE_VIEW)
        made = createEyes(stack)
        eyes = made
        actions = createActions(stack)
        aims = hands.map { aimSpace(stack, it) }
        if (hasModels) models = HeadsetModels(session, hands)
      } catch (e: Throwable) {
        // Whatever went wrong, nothing is left behind: the eyes' pictures are this app's to delete,
        // and everything the VR software made goes with the instance.
        made.forEach { runCatching { release(it) } }
        runCatching { xrDestroyInstance(instance) }
        keep()
        throw e
      }
    }
  }

  // ---- Setup ----

  private fun createInstance(stack: MemoryStack): XrInstance {
    PcSystem.current.vr.chooseRuntime()
    val count = stack.mallocInt(1)
    val listed =
        try {
          xrEnumerateInstanceExtensionProperties(null as ByteBuffer?, count, null)
        } catch (e: UnsatisfiedLinkError) {
          throw HeadsetException("OpenXR could not be loaded (${e.message}).")
        }
    if (listed < 0) throw HeadsetException("No VR software was found. Start SteamVR first.")
    val extensions = XrExtensionProperties.calloc(count[0])
    extensions.forEach { it.`type$Default`() }
    xrEnumerateInstanceExtensionProperties(null as ByteBuffer?, count, extensions)
    val offered = extensions.map { it.extensionNameString() }
    extensions.free()
    val supported = XR_KHR_OPENGL_ENABLE_EXTENSION_NAME in offered
    hasModels = offered.containsAll(HeadsetModels.EXTENSIONS)
    val used = listOf(XR_KHR_OPENGL_ENABLE_EXTENSION_NAME) + if (hasModels) HeadsetModels.EXTENSIONS else emptyList()
    if (!supported) throw HeadsetException("This VR software doesn't support OpenGL apps.")

    val app =
        XrApplicationInfo.calloc(stack)
            .applicationName(stack.UTF8("StormLight"))
            .applicationVersion(1)
            .engineName(stack.UTF8("StormLight"))
            .apiVersion(XR_MAKE_VERSION(1, 0, 34))
    val info =
        XrInstanceCreateInfo.calloc(stack)
            .`type$Default`()
            .applicationInfo(app)
            .enabledExtensionNames(stack.pointers(*used.map { stack.UTF8(it) }.toTypedArray()))
    val result = stack.mallocPointer(1)
    val created = xrCreateInstance(info, result)
    if (created < 0) throw HeadsetException("The VR software isn't ready (error $created).")
    return XrInstance(result[0], info)
  }

  private fun findSystem(stack: MemoryStack) {
    val info =
        XrSystemGetInfo.calloc(stack)
            .`type$Default`()
            .formFactor(XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY)
    val id = stack.mallocLong(1)
    val found = xrGetSystem(instance, info, id)
    if (found == XR_ERROR_FORM_FACTOR_UNAVAILABLE) {
      throw HeadsetException("No headset is connected.")
    }
    check(found, "find the headset")
    system = id[0]

    val properties = XrSystemProperties.calloc(stack).`type$Default`()
    check(xrGetSystemProperties(instance, system, properties), "read the headset's name")
    name = properties.systemNameString()

    val modes = stack.mallocInt(8)
    val count = stack.mallocInt(1)
    check(
        xrEnumerateEnvironmentBlendModes(instance, system, VIEWS, count, modes),
        "list the display modes",
    )
    passthrough = (0 until count[0]).any { modes[it] == XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND }
  }

  private fun createSession(stack: MemoryStack, window: Long): XrSession {
    val needs = XrGraphicsRequirementsOpenGLKHR.calloc(stack).`type$Default`()
    check(xrGetOpenGLGraphicsRequirementsKHR(instance, system, needs), "check OpenGL support")
    val binding = PcSystem.current.vr.binding(stack, window)
    val info =
        XrSessionCreateInfo.calloc(stack).`type$Default`().next(binding).systemId(system)
    val result = stack.mallocPointer(1)
    check(xrCreateSession(instance, info, result), "start a VR session")
    keep()
    return XrSession(result[0], instance)
  }

  private fun identity(stack: MemoryStack): XrPosef =
      XrPosef.calloc(stack).apply { orientation().w(1f) }

  private fun space(stack: MemoryStack, type: Int): XrSpace {
    val info =
        XrReferenceSpaceCreateInfo.calloc(stack)
            .`type$Default`()
            .referenceSpaceType(type)
            .poseInReferenceSpace(identity(stack))
    val result = stack.mallocPointer(1)
    check(xrCreateReferenceSpace(session, info, result), "track the headset")
    return XrSpace(result[0], session)
  }

  private fun createEyes(stack: MemoryStack): List<Eye> {
    val count = stack.mallocInt(1)
    val views = XrViewConfigurationView.calloc(2, stack)
    views.forEach { it.`type$Default`() }
    check(
        xrEnumerateViewConfigurationViews(instance, system, VIEWS, count, views),
        "read the display size",
    )
    val formats = stack.mallocLong(64)
    check(xrEnumerateSwapchainFormats(session, count, formats), "read the display formats")
    if ((0 until count[0]).none { formats[it] == GL_SRGB8_ALPHA8.toLong() }) {
      throw HeadsetException("The headset doesn't offer a colour format this app can use.")
    }
    val made = ArrayList<Eye>()
    try {
      repeat(2) { made += createEye(stack, views[it]) }
    } catch (e: Throwable) {
      made.forEach { runCatching { release(it) } } // (the first eye, when the second fails)
      throw e
    }
    return made
  }

  /** Frees an eye's pictures in OpenGL. Its images in the VR software go with the session. */
  private fun release(eye: Eye) {
    eye.target.delete()
    glDeleteFramebuffers(eye.framebuffers)
  }

  private fun createEye(stack: MemoryStack, view: XrViewConfigurationView): Eye {
    val width = view.recommendedImageRectWidth()
    val height = view.recommendedImageRectHeight()
    val usage = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT or XR_SWAPCHAIN_USAGE_TRANSFER_DST_BIT
    val info =
        XrSwapchainCreateInfo.calloc(stack)
            .`type$Default`()
            .usageFlags(usage.toLong())
            .format(GL_SRGB8_ALPHA8.toLong())
            .sampleCount(1)
            .width(width)
            .height(height)
            .faceCount(1)
            .arraySize(1)
            .mipCount(1)
    val result = stack.mallocPointer(1)
    check(xrCreateSwapchain(session, info, result), "create the display images")
    keep()
    val chain = XrSwapchain(result[0], session)
    val count = stack.mallocInt(1)
    check(xrEnumerateSwapchainImages(chain, count, null), "read the display images")
    val images = XrSwapchainImageOpenGLKHR.calloc(count[0], stack)
    images.forEach { it.`type$Default`() }
    val header = XrSwapchainImageBaseHeader.create(images.address(), images.capacity())
    check(xrEnumerateSwapchainImages(chain, count, header), "read the display images")
    val framebuffers = IntArray(count[0]) { framebufferFor(images[it].image()) }
    return Eye(chain, framebuffers, EyeTarget(width, height))
  }

  private fun createActions(stack: MemoryStack): XrActionSet {
    val info =
        XrActionSetCreateInfo.calloc(stack)
            .`type$Default`()
            .actionSetName(stack.UTF8("remote"))
            .localizedActionSetName(stack.UTF8("Remote control"))
    val result = stack.mallocPointer(1)
    check(xrCreateActionSet(instance, info, result), "set up the controllers")
    val set = XrActionSet(result[0], instance)
    hands[0] = path(stack, "/user/hand/left")
    hands[1] = path(stack, "/user/hand/right")

    fun action(id: String, label: String, type: Int): XrAction {
      val create =
          XrActionCreateInfo.calloc(stack)
              .`type$Default`()
              .actionName(stack.UTF8(id))
              .localizedActionName(stack.UTF8(label))
              .actionType(type)
              .countSubactionPaths(2)
              .subactionPaths(stack.longs(hands[0], hands[1]))
      val handle = stack.mallocPointer(1)
      check(xrCreateAction(set, create, handle), "set up the controllers")
      return XrAction(handle[0], set)
    }
    aim = action("aim", "Point", XR_ACTION_TYPE_POSE_INPUT)
    // The names from before the buttons could be changed, which SteamVR's own bindings go by.
    val select = action("select", "Trigger", XR_ACTION_TYPE_BOOLEAN_INPUT)
    val grip = action("grip", "Grip", XR_ACTION_TYPE_BOOLEAN_INPUT)
    val main = action("main", "Lower button", XR_ACTION_TYPE_BOOLEAN_INPUT)
    val back = action("back", "Upper button", XR_ACTION_TYPE_BOOLEAN_INPUT)
    val press = action("stick_press", "Stick, pressed in", XR_ACTION_TYPE_BOOLEAN_INPUT)
    buttons = listOf(select, grip, main, back, press)
    stick = action("stick", "Scroll and resize", XR_ACTION_TYPE_VECTOR2F_INPUT)

    suggest(
        "valve/index_controller",
        aim to "aim/pose",
        select to "trigger/click",
        main to "a/click",
        back to "b/click",
        // Force, because fingers rest on the grip of these.
        grip to "squeeze/force",
        stick to "thumbstick",
        press to "thumbstick/click",
    )
    suggest(
        "oculus/touch_controller",
        aim to "aim/pose",
        select to "trigger/value",
        main to "x/click|a/click",
        back to "y/click|b/click",
        grip to "squeeze/value",
        stick to "thumbstick",
        press to "thumbstick/click",
    )
    suggest(
        "htc/vive_controller",
        aim to "aim/pose",
        select to "trigger/click",
        back to "menu/click",
        grip to "squeeze/click",
        stick to "trackpad",
        press to "trackpad/click",
    )
    suggest(
        "microsoft/motion_controller",
        aim to "aim/pose",
        select to "trigger/value",
        back to "menu/click",
        grip to "squeeze/click",
        stick to "thumbstick",
        press to "thumbstick/click",
    )
    suggest(
        "khr/simple_controller",
        aim to "aim/pose",
        select to "select/click",
        back to "menu/click",
    )

    val attach =
        XrSessionActionSetsAttachInfo.calloc(stack)
            .`type$Default`()
            .actionSets(stack.pointers(set))
    check(xrAttachSessionActionSets(session, attach), "set up the controllers")
    return set
  }

  /** Inputs are named below `input/`. A `|` separates left and right hand names. */
  private fun suggest(profile: String, vararg inputs: Pair<XrAction, String>) {
    MemoryStack.stackPush().use { stack ->
      val bindings = XrActionSuggestedBinding.calloc(inputs.size * 2, stack)
      var i = 0
      for ((action, input) in inputs) {
        val left = path(stack, "/user/hand/left/input/${input.substringBefore('|')}")
        val right = path(stack, "/user/hand/right/input/${input.substringAfter('|')}")
        bindings[i++].action(action).binding(left)
        bindings[i++].action(action).binding(right)
      }
      val suggested =
          XrInteractionProfileSuggestedBinding.calloc(stack)
              .`type$Default`()
              .interactionProfile(path(stack, "/interaction_profiles/$profile"))
              .suggestedBindings(bindings)
      val status = xrSuggestInteractionProfileBindings(instance, suggested)
      if (status < 0) System.err.println("Controller layout $profile was refused ($status).")
    }
  }

  private fun path(stack: MemoryStack, text: String): Long {
    val result = stack.mallocLong(1)
    check(xrStringToPath(instance, stack.UTF8(text), result), "set up $text")
    return result[0]
  }

  private fun aimSpace(stack: MemoryStack, hand: Long): XrSpace {
    val info =
        XrActionSpaceCreateInfo.calloc(stack)
            .`type$Default`()
            .action(aim)
            .subactionPath(hand)
            .poseInActionSpace(identity(stack))
    val result = stack.mallocPointer(1)
    check(xrCreateActionSpace(session, info, result), "track the controllers")
    return XrSpace(result[0], session)
  }

  // ---- Every frame ----

  fun recentre() {
    anchor = null // Measured again at the next frame.
    facingFor = null
    tilt = 0f
  }

  /** The place [facing] was set for: it's set again only in another place or on recentring. */
  var facingFor: Any? = null

  /** The head, as last tracked, in the runtime's coordinates. */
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

  /** True when the viewer looks more than 45 degrees away from where the screen is. */
  fun turnedAway(): Boolean {
    val anchor = anchor ?: return false
    val pose = headPose ?: return false
    val forward = Matrix4f(anchor).mul(pose).transformDirection(Vector3f(0f, 0f, -1f))
    return abs(atan2(-forward.x, -forward.z)) > Math.toRadians(45.0).toFloat()
  }

  fun pollEvents() {
    MemoryStack.stackPush().use { stack ->
      val event = XrEventDataBuffer.calloc(stack)
      while (true) {
        event.`type$Default`().next(NULL)
        if (xrPollEvent(instance, event) != XR_SUCCESS) return
        when (event.type()) {
          XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING -> lost = true
          XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING -> recentre()
          XR_TYPE_EVENT_DATA_INTERACTION_PROFILE_CHANGED,
          EXTInteractionRenderModel.XR_TYPE_EVENT_DATA_INTERACTION_RENDER_MODELS_CHANGED_EXT -> models?.changed()
          XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED ->
              changeState(stack, XrEventDataSessionStateChanged.create(event.address()).state())
        }
      }
    }
  }

  private fun changeState(stack: MemoryStack, new: Int) {
    state = new
    when (new) {
      XR_SESSION_STATE_READY -> {
        val info =
            XrSessionBeginInfo.calloc(stack).`type$Default`().primaryViewConfigurationType(VIEWS)
        check(xrBeginSession(session, info), "start showing pictures")
        running = true
      }
      XR_SESSION_STATE_STOPPING -> {
        running = false
        xrEndSession(session)
      }
      XR_SESSION_STATE_EXITING -> {
        exiting = true
        lost = true
      }
      XR_SESSION_STATE_LOSS_PENDING -> lost = true
    }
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
  ) {
    MemoryStack.stackPush().use { stack ->
      val frame = XrFrameState.calloc(stack).`type$Default`()
      check(xrWaitFrame(session, null, frame), "wait for a frame")
      check(xrBeginFrame(session, null), "begin a frame")
      keep()
      val time = frame.predictedDisplayTime()
      if (anchor == null) anchor = measureAnchor(stack, time) else followPosture()
      readInput(stack, time, eye())
      frameTime = time
      prepare()

      val end =
          XrFrameEndInfo.calloc(stack)
              .`type$Default`()
              .displayTime(time)
              .environmentBlendMode(XR_ENVIRONMENT_BLEND_MODE_OPAQUE)
      val layer = if (frame.shouldRender()) drawEyes(stack, time, eye(), draw) else null
      if (layer != null) {
        if (passthrough && showsRoom()) {
          end.environmentBlendMode(XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND)
          layer.layerFlags(XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT.toLong())
        }
        end.layerCount(1).layers(stack.pointers(layer.address()))
      }
      check(xrEndFrame(session, end), "show a frame")
      keep()
    }
  }

  private fun drawEyes(
      stack: MemoryStack,
      time: Long,
      eye: Vector3f,
      draw: (Matrix4f, Matrix4f, Boolean) -> Unit,
  ): XrCompositionLayerProjection? {
    val views = XrView.calloc(2, stack)
    views.forEach { it.`type$Default`() }
    val locate =
        XrViewLocateInfo.calloc(stack)
            .`type$Default`()
            .viewConfigurationType(VIEWS)
            .displayTime(time)
            .space(local)
    val tracking = XrViewState.calloc(stack).`type$Default`()
    val count = stack.mallocInt(1)
    check(xrLocateViews(session, locate, tracking, count, views), "track the eyes")
    val valid = XR_VIEW_STATE_ORIENTATION_VALID_BIT.toLong()
    if (tracking.viewStateFlags() and valid == 0L) return null

    val world = worldFromLocal(eye)
    val layers = XrCompositionLayerProjectionView.calloc(2, stack)
    val index = stack.mallocInt(1)
    eyes.forEachIndexed { i, target ->
      check(xrAcquireSwapchainImage(target.chain, null, index), "get a display image")
      val wait =
          XrSwapchainImageWaitInfo.calloc(stack).`type$Default`().timeout(XR_INFINITE_DURATION)
      check(xrWaitSwapchainImage(target.chain, wait), "get a display image")
      keep()
      val view = views[i]
      target.target.begin()
      draw(projection(view.fov()), Matrix4f(world).mul(matrix(view.pose())).invert(), i == 0)
      target.target.resolveTo(target.framebuffers[index[0]])
      check(xrReleaseSwapchainImage(target.chain, null), "finish a display image")
      keep()
      layers[i].`type$Default`().pose(view.pose()).fov(view.fov())
      layers[i].subImage().swapchain(target.chain)
      layers[i].subImage().imageRect().extent().set(target.target.width, target.target.height)
    }
    return XrCompositionLayerProjection.calloc(stack).`type$Default`().space(local).views(layers)
  }

  /** Shows the left eye on the monitor. [spare] is a framebuffer the size of an eye. */
  fun mirror(width: Int, height: Int, spare: Int) {
    val source = eyes[0].target
    source.resolveTo(spare)
    glDisable(GL_FRAMEBUFFER_SRGB)
    // Crop the tall eye picture to the window's shape.
    val shown = minOf(source.height, source.width * height / maxOf(width, 1))
    val bottom = (source.height - shown) / 2
    glBindFramebuffer(GL_READ_FRAMEBUFFER, spare)
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0)
    glBlitFramebuffer(
        0, bottom, source.width, bottom + shown,
        0, 0, width, height,
        GL_COLOR_BUFFER_BIT, GL_LINEAR,
    )
  }

  // ---- Positions ----

  /** The way the viewer faces in the cinema, in radians to the right. */
  var facing = 0f

  /** How far the view is tilted up, in radians, by nudges of the left stick in a cinema. */
  var tilt = 0f

  /** Puts the viewer's head at their seat, facing the screen, wherever they really sit. */
  private fun worldFromLocal(eye: Vector3f): Matrix4f =
      Matrix4f().translation(eye.x, eye.y, -eye.z).rotateY(-facing).rotateX(tilt).mul(anchor ?: Matrix4f())

  private fun measureAnchor(stack: MemoryStack, time: Long): Matrix4f? {
    val pose = locate(stack, head, time) ?: return null
    val position = pose.getTranslation(Vector3f())
    val forward = pose.transformDirection(Vector3f(0f, 0f, -1f))
    return Matrix4f()
        .rotateY(-atan2(-forward.x, -forward.z))
        .translate(-position.x, -position.y, -position.z)
  }

  private fun locate(stack: MemoryStack, space: XrSpace, time: Long): Matrix4f? {
    val location = XrSpaceLocation.calloc(stack).`type$Default`()
    if (xrLocateSpace(space, local, time, location) < 0) return null
    val needed =
        (XR_SPACE_LOCATION_ORIENTATION_VALID_BIT or XR_SPACE_LOCATION_POSITION_VALID_BIT).toLong()
    return if (location.locationFlags() and needed == needed) matrix(location.pose()) else null
  }

  private fun matrix(pose: XrPosef): Matrix4f {
    val p = pose.`position$`()
    val q = pose.orientation()
    return Matrix4f()
        .translationRotate(p.x(), p.y(), p.z(), Quaternionf(q.x(), q.y(), q.z(), q.w()))
  }

  private fun projection(fov: XrFovf): Matrix4f =
      Matrix4f()
          .setFrustum(
              NEAR * tan(fov.angleLeft()),
              NEAR * tan(fov.angleRight()),
              NEAR * tan(fov.angleDown()),
              NEAR * tan(fov.angleUp()),
              NEAR,
              FAR,
          )

  // ---- Input ----

  private fun readInput(stack: MemoryStack, time: Long, eye: Vector3f) {
    val active = XrActiveActionSet.calloc(1, stack)
    active[0].actionSet(actions)
    val sync = XrActionsSyncInfo.calloc(stack).`type$Default`().activeActionSets(active)
    // Anything but plain success means another app has the controllers right now.
    val live = xrSyncActions(session, sync) == XR_SUCCESS
    val world = worldFromLocal(eye)
    viewerHead =
        locate(stack, head, time)?.let { pose ->
          headPose = Matrix4f(pose)
          val matrix = Matrix4f(world).mul(pose)
          val at = matrix.transformPosition(Vector3f())
          val forward = matrix.transformDirection(Vector3f(0f, 0f, -1f)).normalize()
          val up = matrix.transformDirection(Vector3f(0f, 1f, 0f)).normalize()
          app.stormlight.party.Head(
              app.stormlight.cinema.V3(at.x, at.y, -at.z),
              app.stormlight.cinema.V3(forward.x, forward.y, -forward.z),
              app.stormlight.cinema.V3(up.x, up.y, -up.z),
          )
        }
    for (i in 0..1) {
      val hand = input[i]
      // Nothing is held while another app has the controllers (SteamVR's menu, say).
      hand.hold(
          if (live) PadButton.entries.filter { button(stack, buttons[it.ordinal], hands[i]) }.sumOf { it.bit } else null,
          pads)

      val value = XrActionStateVector2f.calloc(stack).`type$Default`()
      val info = request(stack, stick, hands[i])
      val moved =
          live && xrGetActionStateVector2f(session, info, value) == XR_SUCCESS && value.isActive
      hand.x = if (moved) value.currentState().x() else 0f
      hand.y = if (moved) value.currentState().y() else 0f

      hand.ray =
          locate(stack, aims[i], time)?.let { pose ->
            val matrix = Matrix4f(world).mul(pose)
            val origin = matrix.transformPosition(Vector3f())
            val direction = matrix.transformDirection(Vector3f(0f, 0f, -1f)).normalize()
            val up = matrix.transformDirection(Vector3f(0f, 1f, 0f)).normalize()
            Ray(
                Vector3f(origin.x, origin.y, -origin.z),
                Vector3f(direction.x, direction.y, -direction.z),
                Vector3f(up.x, up.y, -up.z),
            )
          }
    }
  }

  private var frameTime = 0L

  /**
   * Puts the headset's own models of the controllers in [into], where they are now, as seen from [eye]. Once a
   * frame, after the viewer has moved.
   */
  fun placeModels(into: List<ControllerModel>, eye: Vector3f) {
    val models = models ?: return
    MemoryStack.stackPush().use { stack ->
      for ((hand, model) in into.withIndex()) {
        if (input[hand].ray != null) models.take(hand)?.let(model::use)
        model.at = models.space(hand)?.let { locate(stack, it, frameTime) }?.let { worldFromLocal(eye).mul(it) }
        if (model.shown) model.moved = models.moved(hand, frameTime, ::matrix)
      }
    }
  }

  private fun request(stack: MemoryStack, action: XrAction, hand: Long): XrActionStateGetInfo =
      XrActionStateGetInfo.calloc(stack).`type$Default`().action(action).subactionPath(hand)

  private fun button(stack: MemoryStack, action: XrAction, hand: Long): Boolean {
    val value = XrActionStateBoolean.calloc(stack).`type$Default`()
    val result = xrGetActionStateBoolean(session, request(stack, action, hand), value)
    return result == XR_SUCCESS && value.isActive && value.currentState()
  }

  fun close() {
    models?.close()
    eyes.forEach {
      it.target.delete()
      glDeleteFramebuffers(it.framebuffers)
    }
    xrDestroySession(session)
    xrDestroyInstance(instance)
    keep()
  }

  /** The window's OpenGL is this thread's again, should the VR software have let go of it. */
  private fun keep() = PcSystem.current.vr.keep(window)

  private fun check(result: Int, what: String) {
    if (result < 0) throw HeadsetException("The VR software failed to $what (error $result).")
  }

  companion object {
    const val NEAR = 0.05f
    const val FAR = 1200f
    private const val VIEWS = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO
  }
}
