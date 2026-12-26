package app.stormlight.desktop

import app.stormlight.TestBuild
import app.stormlight.cinema.Venue
import app.stormlight.scene.*

import app.stormlight.cinema.V3
import app.stormlight.cinema.CinemaLayout
import app.stormlight.cinema.Environment
import app.stormlight.cinema.PlainView
import app.stormlight.ui.ViewMode
import app.stormlight.party.Head
import app.stormlight.party.RoomMode
import app.stormlight.party.Together
import app.stormlight.cinema.Hand
import app.stormlight.AppModel
import app.stormlight.Route
import app.stormlight.plex.MediaItem
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import kotlin.math.atan
import kotlin.math.tan
import kotlin.system.exitProcess
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.glfw.GLFW.*
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import app.stormlight.scene.gl.GL as SceneGl
import org.lwjgl.opengl.GL43C.*
import org.lwjgl.openxr.XR10.XR_SESSION_STATE_FOCUSED
import org.lwjgl.openxr.XR10.XR_SESSION_STATE_VISIBLE
import org.lwjgl.system.MemoryUtil

class Options(args: Array<String>) {
  private val values =
      args.toList().chunked(2).filter { it.size == 2 }.associate { (name, value) -> name to value }

  /**
   * A different account address, for tools/fake_plex.py. The Plex sign-in is sent there, so only
   * an address on this PC is taken, unless the app is run for development (-Dstormlight.dev=true).
   */
  val account by lazy {
    values["--account"]?.let { address ->
      if (System.getProperty("stormlight.dev") == "true" || isThisPc(address)) address
      else null.also { System.err.println("--account is ignored: only an address on this PC (127.0.0.1, localhost or [::1]) is allowed.") }
    }
  }

  private fun isThisPc(address: String): Boolean {
    val uri = runCatching { java.net.URI(address) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.rawUserInfo == null && host in setOf("127.0.0.1", "localhost", "[::1]")
  }

  /** A stand-in for GitHub's releases, tools/fake_releases.py: like [account], only on this PC. */
  val updates by lazy {
    (values["--updates"] ?: System.getenv("STORMLIGHT_UPDATES"))?.takeIf(::isThisPc)
  }
  val data = values["--data"]?.let(::File) ?: PcSystem.current.settingsFolder

  /** What can be fetched or made again (the web pages' own files, updates), where that has a place of its own. */
  val cache = values["--cache"]?.let(::File) ?: data

  /** Messages, and what belongs to this computer rather than the user's choices, likewise. */
  val state = values["--state"]?.let(::File) ?: data

  /** Steps for an automatic test. See [Script]. */
  val script = values["--script"]?.let(::File)

  /**
   * Nothing is heard: always so in a test (a script, or a stand-in for Plex), which would otherwise
   * play over whatever the PC's owner is doing. "--sound on" lets a test be heard, "off" mutes any run.
   */
  val silent = values["--sound"] == "off" || values["--sound"] != "on" && (script != null || values["--account"] != null)

  /** Started from the tray, which passes rooms on itself. */
  val tray = values["--tray"] == "true"

  /** Asked to open on the monitor this once, whatever the tray's headset switch says. */
  val window = values["--window"] == "true"

  /** Asked to close whatever runs in the background. */
  val quit = values["--quit"] == "true"

  /** Open the cinema as soon as the tray starts (not when Windows starts it). */
  val open = values["--open"] != "false"

  /**
   * Started as a game, from Steam or Virtual Desktop: open the cinema with the headset, and keep
   * running until it closes, so they know the game is on.
   */
  val play = values["--play"] == "true"

  /** False to watch on the monitor only, without looking for a headset (which may start SteamVR). */
  val vr = values["--vr"] != "off"

  /** Where messages go, when not to the console. */
  val log = values["--log"]?.let(::File)

  /** Sends messages to [log], keeping the last run's beside it. */
  fun useLog() {
    val file = log ?: return
    runCatching {
      file.parentFile?.mkdirs()
      if (file.exists()) file.copyTo(File(file.path + ".old"), overwrite = true)
      val out = java.io.PrintStream(java.io.FileOutputStream(file), true, Charsets.UTF_8)
      System.setOut(out)
      System.setErr(out)
    }
  }
}

fun main(args: Array<String>) {
  try {
    val options = Options(args)
    options.useLog()
    Silence.on = options.silent
    PcSystem.current.prepare(options)
    MainWindow(options).run()
  } catch (e: Throwable) {
    e.printStackTrace()
    JOptionPane.showMessageDialog(
        null, e.message ?: e.toString(), "StormLight stopped", JOptionPane.ERROR_MESSAGE)
    exitProcess(1)
  }
}

/**
 * The window on the monitor. It mirrors the headset, or shows the cinema directly when there isn't
 * one. Drag with the right mouse button to look around.
 */
class MainWindow(private val options: Options) {
  private val window: Long
  private val app: App
  private val stage: Stage
  private var headset: Headset? = null
  private var connectRequested = false

  /** The one look for a headset as the app starts, still to come. */
  private var firstLook = options.vr

  /** When a running SteamVR may next pull the window into the headset. */
  private var nextAutoConnect = 0L
  private var steamVrSeen = false

  /** The "just the film" switch as the last frame saw it. */
  private var plainSeen = false

  /**
   * The controls card. It shows the first time the window opens without a headset, until a click
   * or a key; F1 brings it back.
   */
  private val hintsSeen = File(options.data, "hints-seen")
  private var hintsShown = !hintsSeen.exists()

  private fun hideHints() {
    if (!hintsShown) return
    hintsShown = false
    runCatching { hintsSeen.createNewFile() }
  }

  /** The window's place and size before going full screen, or null when it isn't. */
  private var windowed: IntArray? = null

  /** Whether just the film was showing last frame, and whether showing it made the window full screen. */
  private var plainWanted = false
  private var plainFilledScreen = false

  /**
   * Just the film fills the monitor as well, whenever it shows: switched on during a film, or a
   * film starting with it already on (from Settings, or remembered). When it stops showing, only
   * that is undone.
   */
  private fun followPlainSwitch(wanted: Boolean) {
    val before = plainWanted
    plainWanted = wanted
    if (before == wanted) return
    if (wanted && windowed == null) {
      toggleFullScreen()
      plainFilledScreen = true
    } else if (!wanted) {
      if (plainFilledScreen && windowed != null) toggleFullScreen()
      plainFilledScreen = false
    }
  }

  private fun board(panel: PlainView.Panel) =
      Board(Vector3f(panel.centre.x, panel.centre.y, panel.centre.z), panel.width, panel.height)
  private var handCursor = 0L
  private var cursorIsHand = false

  private var yaw = 0f

  /** The bar under a floating screen as a test script shows it. */
  var scriptHandle = 0

  /** Hands a test script holds out, standing in for controllers. */
  var scriptHands: List<Hand> = emptyList()

  /** A scripted throw: the hand swings to the second point in a tenth of a second, then lets go. */
  var scriptFling: Pair<V3, Long>? = null

  /** A point [x], [y], [z] metres from the viewer's eyes. */
  fun nearEye(x: Float, y: Float, z: Float) =
      V3(stage.eye.x + x, stage.eye.y + y, stage.eye.z + z)

  private fun flingStep() {
    val (to, start) = scriptFling ?: return
    val from = scriptHands.firstOrNull()?.at ?: return
    val t = (System.nanoTime() - start) / 1e8f
    scriptHands =
        if (t < 1f) listOf(Hand(0, from + (to - from) * (1 / 72f / 0.1f).coerceAtMost(1f), true))
        else listOf(Hand(0, from, false)).also { scriptFling = null }
  }
  private var pitch = 0f
  private var rightDragged = 0.0
  private var middleDragged = 0.0
  private var mouseX = 0.0
  private var mouseY = 0.0
  private var scroll = 0f

  /** The finished picture, before it goes to the window. */
  private var picture: Picture? = null
  private var framebuffer = 0
  private var target: EyeTarget? = null

  init {
    GLFWErrorCallback.createPrint(System.err).set()
    PcSystem.current.prepareWindow()
    check(glfwInit()) { "The window system could not start." }
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4)
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5)
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE)
    // (Linux desktops go by it to match the window with its menu entry; nothing elsewhere)
    val id = if (TestBuild.on) "stormlight-test" else "stormlight" // (GLFW uses these only when both are set)
    glfwWindowHintString(GLFW_X11_CLASS_NAME, id)
    glfwWindowHintString(GLFW_X11_INSTANCE_NAME, id)
    window = glfwCreateWindow(1280, 720, TITLE, 0, 0)
    check(window != 0L) { "This PC's graphics driver doesn't support OpenGL 4.5." }
    Brand.setWindowIcon(window)
    glfwMakeContextCurrent(window)
    GL.createCapabilities()
    // As many pictures as the monitor shows and no more, whether or not a headset is ever looked for.
    glfwSwapInterval(1)
    SceneGl.api = LwjglGl
    app = App(options) { glfwSetWindowShouldClose(window, true) }
    stage = Stage(app.player)
    handCursor = glfwCreateStandardCursor(GLFW_HAND_CURSOR)
    if (!options.vr) glfwSetWindowTitle(window, "$TITLE - F1 for the mouse and keyboard controls")
    glfwSetKeyCallback(window) { _, key, _, action, _ -> if (action != GLFW_RELEASE) key(key) }
    glfwSetCharCallback(window) { _, code -> typed(String(Character.toChars(code))) }
    glfwSetScrollCallback(window) { _, _, y -> scroll -= y.toFloat() * 3 }
    // A right click puts the player bar away; dragging with the right button looks around instead.
    glfwSetMouseButtonCallback(window) { _, button, action, _ ->
      if (button == GLFW_MOUSE_BUTTON_RIGHT) {
        if (action == GLFW_PRESS) rightDragged = 0.0
        else if (action == GLFW_RELEASE && rightDragged < 6.0) app.hideControls()
      }
      // A middle click shows or hides the player bar; dragging with it moves a floating screen instead.
      if (button == GLFW_MOUSE_BUTTON_MIDDLE) {
        if (action == GLFW_PRESS) middleDragged = 0.0
        else if (action == GLFW_RELEASE && middleDragged < 6.0) app.togglePlayerBar()
      }
    }
    glfwSetCursorPosCallback(window) { _, x, y ->
      // Holding the right button looks around.
      if (glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_RIGHT) == GLFW_PRESS) {
        rightDragged += kotlin.math.abs(x - mouseX) + kotlin.math.abs(y - mouseY)
        yaw -= ((x - mouseX) * 0.003).toFloat()
        pitch = (pitch + (y - mouseY) * 0.003).toFloat().coerceIn(-1.5f, 1.5f)
      }
      if (glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_MIDDLE) == GLFW_PRESS) {
        middleDragged += kotlin.math.abs(x - mouseX) + kotlin.math.abs(y - mouseY)
      }
      mouseX = x
      mouseY = y
    }
  }

  fun run() {
    val script = options.script?.let { Script(it, this) }
    var last = System.nanoTime()
    while (!glfwWindowShouldClose(window)) {
      glfwPollEvents()
      script?.step()
      // Just the film is for the monitor: while it is on, the app doesn't go into a headset by
      // itself, and switching it on in a headset comes out of it. F5 still goes in when asked.
      val onMonitor = app.model.plainFilm.value
      if (onMonitor && !plainSeen && headset != null) disconnect("Just the film is on, so it shows on the monitor.")
      plainSeen = onMonitor
      if (connectRequested) connect()
      else if (firstLook) {
        firstLook = false
        if (!onMonitor) connect()
      } else if (options.vr) {
        // SteamVR starting (a headset switched on or plugged in) takes the window into the headset.
        // Only its starting: leaving the headset from SteamVR's menu leaves it running.
        val running = SteamVr.running
        val ready = System.nanoTime() > nextAutoConnect
        if (running && !steamVrSeen && headset == null && ready && !onMonitor) connect()
        // A SteamVR closing is noted at once; one starting waits for the gap after a disconnect.
        if (!running || ready) steamVrSeen = running
      }
      faceScreenAfterJump()
      val now = System.nanoTime()
      val seconds = ((now - last) / 1e9f).coerceAtMost(0.1f)
      last = now
      val vr = headset
      if (vr == null) windowFrame(seconds)
      else {
        try {
          vrFrame(vr, seconds)
        } catch (e: HeadsetException) {
          disconnect(e.message.orEmpty())
        }
      }
    }
    app.close()
    headset?.close()
    glfwDestroyWindow(window)
    glfwTerminate()
    exitProcess(0)
  }

  private var lastPlace: Environment? = null
  private var lastChair = -1

  /**
   * After a jump to another chair, the screen is ahead. With the mouse the view turns back to it.
   * In a headset nothing turns: the screen stays ahead of the viewer's body, wherever they were
   * looking to pick the seat.
   */
  private fun faceScreenAfterJump() {
    val cinema = app.model.cinema.value
    val chair = CinemaLayout.chair(cinema)
    if (cinema.environment == lastPlace && chair != lastChair) {
      val vr = headset
      if (vr == null) look(0f, 0f)
    }
    lastPlace = cinema.environment
    lastChair = chair
  }

  // ---- Headset ----

  private fun connect() {
    connectRequested = false
    if (headset != null) return
    try {
      val vr = Headset(window)
      headset = vr
      steamVrSeen = true
      app.sound.headset = true
      app.headsetOn.value = true
      app.plainBar = null
      app.windowBar = null
      app.hints = null
      glfwSwapInterval(0) // The headset sets the pace.
      glfwSetWindowTitle(window, "$TITLE - ${vr.name}")
      println("Headset: ${vr.name}, passthrough: ${vr.passthrough}")
      app.setPassthrough(vr.passthrough)
    } catch (e: Throwable) {
      // Anything at all, not only what the headset code expects (a broken VR install can fail in
      // other ways): the app carries on in its window, with whatever was half made put away.
      if (e !is HeadsetException) e.printStackTrace()
      disconnect(e.message ?: e.toString())
    }
  }

  private fun disconnect(reason: String) {
    println("No headset: $reason")
    runCatching { headset?.close() }
    headset = null
    app.sound.headset = false
    app.headsetOn.value = false
    app.headsetGone()
    // Not straight back in: SteamVR may still be closing.
    nextAutoConnect = System.nanoTime() + AUTO_CONNECT_GAP_NS
    stage.controllers = emptyList()
    stage.controllerModels.forEach { it.at = null }
    app.setPassthrough(false)
    glfwSwapInterval(1)
    glfwSetWindowTitle(window, "$TITLE - $reason F5 tries again, F1 shows the mouse and keyboard controls.")
  }

  private fun vrFrame(vr: Headset, seconds: Float) {
    vr.pollEvents()
    app.updateFocus(vr.state)
    app.seen(vr.running && vr.state >= XR_SESSION_STATE_VISIBLE && vr.state <= XR_SESSION_STATE_FOCUSED)
    if (vr.lost) {
      // Started as a game, Exit VR ends the game: Steam and Virtual Desktop go by the app closing.
      if (vr.exiting && options.play) return glfwSetWindowShouldClose(window, true)
      return disconnect("The VR software closed.")
    }
    if (!vr.running) {
      Thread.sleep(20)
      return
    }
    var rays = emptyList<Pair<Ray, Float>>()
    vr.frame(
        eye = { stage.eye },
        showsRoom = { stage.showsRoom },
        prepare = {
          stage.lift = app.lift
          stage.passthrough = vr.passthrough
          stage.update(app.model.playing.value, app.model.cinema.value, seconds)
          // Forward stays as it is through jumps to other seats in the same place.
          val place = app.model.cinema.value.environment
          vr.standing = Venue.of(place)?.standing == true
          if (vr.facingFor != place) {
            vr.facing = stage.facing
            vr.facingFor = place
          }
          app.updateBoards(stage)
          rays = app.controllers(vr, seconds)
          stage.controllers = vr.input.map { it.ray }
          vr.placeModels(stage.controllerModels, stage.eye)
          app.updateSnacks(stage, app.hands(vr), seconds)
          app.updatePeople(vr.viewerHead, app.hands(vr))
          stage.marked = app.marked
          stage.aim = app.aim
          stage.handle = app.handle
          stage.grabBars = app.grabBars
        },
        draw = { projection, view, left -> stage.draw(projection, view, left, app.boards, rays) },
    )
    val (width, height) = size()
    resize(vr.eyeWidth, vr.eyeHeight)
    vr.mirror(width, height, framebuffer)
    glfwSwapBuffers(window)
  }

  // ---- Window only ----

  private fun windowFrame(seconds: Float) {
    val (width, height) = size()
    app.seen(width > 0 && height > 0)
    if (width == 0 || height == 0) {
      Thread.sleep(50)
      return
    }
    keyLook(seconds)
    if (mouseDown() || glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_RIGHT) == GLFW_PRESS) hideHints()
    stage.passthrough = false
    // Just the film: the same scene, as a flat screen in the void with the camera fitted to it.
    val playing = app.model.playing.value
    val cinema = app.model.cinema.value
    // A view picked from the menu: full screen or a window, as asked, whatever just the film did.
    app.viewWanted?.let { wanted ->
      app.viewWanted = null
      if ((wanted != ViewMode.Window) != (windowed != null)) toggleFullScreen()
      plainFilledScreen = false
    }
    // Just a song's visualiser, the same way: its page where the screen is, and nothing else.
    if (app.plainSong && (!app.songShown || headset != null)) app.plainSong = false
    val plainSong = app.plainSong
    // (The menu, asked for over the film or the song, is in the cinema: just the film waits until it is put away.)
    val plainOn = (PlainView.shows(app.model.plainFilm.value, playing) || plainSong) && app.barMode
    followPlainSwitch(plainOn)
    // In a window it is a window, even with just the film switched on for the next film.
    app.viewMode.value =
        if (windowed == null) ViewMode.Window else if (app.model.plainFilm.value || plainSong) ViewMode.FilmFull else ViewMode.CinemaFull
    stage.update(playing, if (plainOn) PlainView.settings(cinema) else cinema, seconds)
    val plain =
        if (plainOn) {
          (if (plainSong) CinemaLayout.page(PlainView.settings(cinema)) else stage.placement)
              ?.let { PlainView.of(it, stage.eye.z, width.toFloat() / height) }
        } else null
    app.plainBar = plain?.bottomPanel(BAR_SHAPE)?.let(::board)
    app.windowBar = if (plain == null) windowBar(width, height) else null
    app.hints =
        if (!hintsShown) null
        else app.hintsCard.fitting(width, height)?.also { it.board = hintsBoard(it.panel, height, plain) }
    app.updateBoards(stage)
    val ray =
        if (plain != null) {
          val (x, y) = scriptMouse ?: (mouseX.toFloat() to mouseY.toFloat())
          val way = plain.direction(x / width, y / height)
          Ray(Vector3f(plain.eye.x, plain.eye.y, plain.eye.z), Vector3f(way.x, way.y, way.z))
        } else mouseRay(width, height)
    val dragging =
        scriptDrag || glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_MIDDLE) == GLFW_PRESS
    // A middle-drag that starts on the menu or the player bar moves that, not the screen; and so
    // does a plain drag of the bar under it.
    val panelMoving = app.movePanel(ray, dragging, mouseDown() && !app.mouseBusy)
    val onGrabBar = app.onGrabBar
    val moving = app.moveScreen(ray.direction.takeIf { dragging && !panelMoving }, -scroll * 0.03f)
    val onPanel = app.pointable.any { it.board?.hit(ray)?.inside == true }
    val mouseHands = if (plain != null) emptyList() else app.mouseHands(ray, mouseDown(), onPanel || onGrabBar)
    // The wheel resizes a floating screen, unless it's over a menu, which it scrolls.
    val wheelGrows = !moving && !onPanel && scroll != 0f && app.growScreen(-scroll * 0.03f)
    // A left click is for buttons and seats only: the player bar is the middle button's.
    // With just the film, a click on it brings the bar up as well, as in any video player.
    app.point(ray, mouseDown() && !panelMoving && !app.mouseBusy && mouseHands.isEmpty(), if (moving || wheelGrows) 0f else scroll, wakes = plain != null)
    val hand = plain == null && (app.mouseOnSnacks || app.mouseBusy || onGrabBar)
    if (hand != cursorIsHand) {
      cursorIsHand = hand
      glfwSetCursor(window, if (hand) handCursor else 0L)
    }
    flingStep()
    val hands = scriptHands.ifEmpty { mouseHands }
    // A test's hands are drawn as controllers, pointing the way the view looks.
    stage.controllers = scriptHands.map { Ray(Vector3f(it.at.x, it.at.y, it.at.z), Vector3f(ray.direction)) }
    app.updateSnacks(stage, hands, seconds)
    app.updatePeople(windowHead(), hands)
    stage.marked = app.marked
          stage.aim = app.aim
          stage.handle = maxOf(app.handle, scriptHandle)
    stage.grabBars = app.grabBars
    scroll = 0f

    if (target?.width != width || target?.height != height) {
      target?.delete()
      target = EyeTarget(width, height)
    }
    resize(width, height)
    val projection =
        Matrix4f().setPerspective(plain?.let { 2 * atan(it.tan) } ?: FOV, width.toFloat() / height, Headset.NEAR, Headset.FAR)
    val eye = if (plain != null) Vector3f(plain.eye.x, plain.eye.y, plain.eye.z) else Vector3f(stage.eye).add(scriptStep)
    val view =
        if (plain != null) Matrix4f().translate(-eye.x, -eye.y, eye.z)
        else Matrix4f().rotateX(-pitch).rotateY(yaw + stage.facing).translate(-eye.x, -eye.y, eye.z)
    target!!.begin()
    // The first is drawn last, so the menu shows through the card's round corners.
    stage.draw(projection, view, true, listOfNotNull(app.hints) + app.boards, emptyList())
    target!!.resolveTo(framebuffer)
    glDisable(GL_FRAMEBUFFER_SRGB)
    blit(framebuffer, 0, width, height)
    glfwSwapBuffers(window)
  }

  private fun size(): Pair<Int, Int> {
    val width = IntArray(1)
    val height = IntArray(1)
    glfwGetFramebufferSize(window, width, height)
    return width[0] to height[0]
  }

  private fun resize(width: Int, height: Int) {
    if (picture?.width == width && picture?.height == height) return
    picture?.delete()
    if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
    picture = Picture(width, height).also { framebuffer = framebufferFor(it.id) }
  }

  private fun mouseRay(width: Int, height: Int): Ray {
    val scale = tan(FOV / 2)
    val (x, y) = scriptMouse ?: (mouseX.toFloat() to mouseY.toFloat())
    val direction =
        Vector3f(
                (x / width * 2 - 1) * scale * width / height,
                (1 - y / height * 2) * scale,
                1f,
            )
            .rotateX(-pitch)
            .rotateY(yaw + stage.facing)
            .normalize()
    return Ray(Vector3f(stage.eye), direction)
  }

  /** The window's view as a head, for others in a room to see where it looks. */
  private fun windowHead(): Head {
    val eye = Vector3f(stage.eye).add(scriptStep)
    val forward = Vector3f(0f, 0f, 1f).rotateX(-pitch).rotateY(yaw + stage.facing)
    val up = Vector3f(0f, 1f, 0f).rotateX(-pitch).rotateY(yaw + stage.facing)
    return Head(V3(eye.x, eye.y, eye.z), V3(forward.x, forward.y, forward.z), V3(up.x, up.y, up.z))
  }

  /** W A S D and the number pad's arrows turn the view, unless typing. */
  private fun keyLook(seconds: Float) {
    if (typing()) return
    fun held(vararg keys: Int) = keys.any { glfwGetKey(window, it) == GLFW_PRESS }
    val turn = 1.6f * seconds
    if (held(GLFW_KEY_A, GLFW_KEY_LEFT, GLFW_KEY_KP_4)) yaw -= turn
    if (held(GLFW_KEY_D, GLFW_KEY_RIGHT, GLFW_KEY_KP_6)) yaw += turn
    if (held(GLFW_KEY_W, GLFW_KEY_UP, GLFW_KEY_KP_8)) pitch = (pitch + turn).coerceIn(-1.5f, 1.5f)
    if (held(GLFW_KEY_S, GLFW_KEY_DOWN, GLFW_KEY_KP_2)) pitch = (pitch - turn).coerceIn(-1.5f, 1.5f)
  }

  /**
   * The controls card, in the middle of the view and facing it, close enough to be in front of
   * everything. Each pixel of [card] covers one of the window's, which is [height] of them high.
   */
  private fun hintsBoard(card: Surface, height: Int, plain: PlainView?): Board {
    val away = 0.3f
    val pixel = 2 * away * (plain?.tan ?: tan(FOV / 2)) / height
    if (plain != null) {
      val centre = Vector3f(plain.eye.x, plain.eye.y, plain.eye.z + away)
      return Board(centre, card.width * pixel, card.height * pixel)
    }
    val turn = yaw + stage.facing
    val forward = Vector3f(0f, 0f, 1f).rotateX(-pitch).rotateY(turn)
    val centre = Vector3f(stage.eye).add(scriptStep).fma(away, forward)
    return Board(centre, card.width * pixel, card.height * pixel, -pitch, turn)
  }

  /**
   * The player bar in the window's view of the cinema: along the bottom of the view and facing
   * it, wherever the mouse has turned it, as it is with just the film.
   */
  private fun windowBar(width: Int, height: Int): Board {
    val away = 0.4f
    val half = away * tan(FOV / 2)
    // Short enough, and high enough, for the bar under it that moves it.
    val across = minOf(2 * half * width / height * 0.8f, 2 * half * 0.89f * BAR_SHAPE)
    val tall = across / BAR_SHAPE
    val turn = yaw + stage.facing
    val forward = Vector3f(0f, 0f, 1f).rotateX(-pitch).rotateY(turn)
    val up = Vector3f(0f, 1f, 0f).rotateX(-pitch).rotateY(turn)
    val centre = Vector3f(stage.eye).add(scriptStep).fma(away, forward).fma(tall / 2 - half * 0.87f, up)
    return Board(centre, across, tall, -pitch, turn)
  }

  private fun toggleFullScreen() {
    val old = windowed
    if (old != null) {
      glfwSetWindowMonitor(window, 0L, old[0], old[1], old[2], old[3], GLFW_DONT_CARE)
      windowed = null
      return
    }
    val x = IntArray(1)
    val y = IntArray(1)
    val w = IntArray(1)
    val h = IntArray(1)
    glfwGetWindowPos(window, x, y)
    glfwGetWindowSize(window, w, h)
    windowed = intArrayOf(x[0], y[0], w[0], h[0])
    val monitor = glfwGetPrimaryMonitor()
    val mode = glfwGetVideoMode(monitor) ?: return
    glfwSetWindowMonitor(window, monitor, 0, 0, mode.width(), mode.height(), mode.refreshRate())
  }

  private fun mouseDown() =
      scriptDown || glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_LEFT) == GLFW_PRESS

  // ---- Keyboard ----

  private fun searching() =
      !app.barMode && app.model.browse.value.route is Route.Search

  /** StormAmp's search is open in the menu: the keyboard types there. */
  private fun inMusic() = app.musicTyping

  /** A server is being added in Files: the keyboard types in its form. */
  private fun inFiles() = !app.barMode && app.files.typing

  /** A PIN is asked for: its digits can be typed. */
  private fun inPin() = !app.barMode && (app.model.browse.value.route as? Route.Who)?.asking != null

  fun typed(text: String) {
    if (inPin()) app.onUi { app.model.typePin(text) }
    else if (inFiles()) app.onUi { app.files.type(text) }
    else if (inMusic()) app.onUi { app.music.type(text) }
    else if (searching()) app.onUi { type(app.model, text) }
    else if (joining()) app.onUi { app.together.type(text) }
  }

  private fun joining() =
      !app.barMode && app.model.browse.value.route is Route.Together &&
          app.together.state.value.mode == RoomMode.Off

  private fun typing() = searching() || joining() || inMusic() || inFiles() || inPin()

  fun key(key: Int) {
    if (key != GLFW_KEY_F1) hideHints()
    when (key) {
      GLFW_KEY_F5 -> connectRequested = true
      GLFW_KEY_F1 -> if (hintsShown) hideHints() else hintsShown = true
      GLFW_KEY_F11 -> if (headset != null) headset?.recentre() else toggleFullScreen()
      GLFW_KEY_ENTER ->
          if (glfwGetKey(window, GLFW_KEY_LEFT_ALT) == GLFW_PRESS) toggleFullScreen()
          else if (inFiles()) app.onUi { app.files.saveForm() }
      GLFW_KEY_TAB -> if (inFiles()) app.onUi { app.files.nextField() }
      // Paste, for a long password.
      GLFW_KEY_V ->
          if (inFiles() && glfwGetKey(window, GLFW_KEY_LEFT_CONTROL) == GLFW_PRESS) {
            glfwGetClipboardString(window)?.let { text -> app.onUi { app.files.type(text) } }
          }
      GLFW_KEY_HOME -> {
        headset?.recentre()
        look(0f, 0f)
        app.resetPanels()
      }
      // Just the film, filling the monitor, and back to the cinema. In a headset it comes out to the monitor.
      GLFW_KEY_F ->
          if (!typing()) {
            // With a song on, it is the song's visualiser that fills the window.
            if (app.songShown && headset == null) app.plainSong = !app.plainSong
            else app.onUi { app.model.setPlainFilm(!app.model.plainFilm.value) }
          }
      // As in StormAmp's own full screen: the arrows change the visualiser.
      GLFW_KEY_LEFT -> if (app.plainSong) app.onUi { app.music.vizPrevious() }
      GLFW_KEY_RIGHT -> if (app.plainSong) app.onUi { app.music.vizNext() }
      GLFW_KEY_T -> if (!typing() && app.plainBar == null) app.pick(popcorn = false)
      GLFW_KEY_P -> if (!typing() && app.plainBar == null) app.pick(popcorn = true)
      GLFW_KEY_M -> if (!typing() && app.together.active) app.onUi { app.together.setMic(!app.together.state.value.mic) }
      GLFW_KEY_ESCAPE -> app.escape()
      GLFW_KEY_BACKSPACE ->
          if (inPin()) app.onUi { app.model.erasePin() }
          else if (inFiles()) app.onUi { app.files.erase() }
          else if (inMusic()) app.onUi { app.music.erase() }
          else if (searching()) app.onUi { erase(app.model) } else if (joining()) app.onUi { app.together.erase() }
      GLFW_KEY_SPACE -> if (!typing()) app.togglePlaying()
      // The arrows look around, so skipping is on J and L, as on many video players.
      GLFW_KEY_J -> if (!typing()) app.seek(-10_000)
      GLFW_KEY_L -> if (!typing()) app.seek(30_000)
    }
  }

  // ---- Automatic tests ----

  var scriptMouse: Pair<Float, Float>? = null
  var scriptDown = false
  var scriptDrag = false

  /** Moves the window's view away from the seat, to inspect a model. */
  var scriptStep = Vector3f()

  fun look(yawDegrees: Float, pitchDegrees: Float) {
    yaw = Math.toRadians(yawDegrees.toDouble()).toFloat()
    pitch = Math.toRadians(pitchDegrees.toDouble()).toFloat()
  }

  fun resizeWindow(width: Int, height: Int) = glfwSetWindowSize(window, width, height)

  fun scrollBy(amount: Float) {
    scroll += amount
  }

  fun change(action: (AppModel) -> Unit) = app.onUi { action(app.model) }

  fun together(action: (Together) -> Unit) = app.onUi { action(app.together) }

  fun stormAmp(action: (app.stormlight.stormamp.StormAmpLink) -> Unit) = app.onUi { action(app.stormAmp) }

  fun music(action: (app.stormlight.stormamp.Music) -> Unit) = app.onUi { action(app.music) }

  fun roomCode(): String = app.together.state.value.code

  fun room(): String = app.together.state.value.let { "${it.mode} code=${it.code} people=${it.people.map { p -> p.name }} notice=${it.notice} drift=${app.together.drift} film=${app.model.playing.value?.item?.title} chair=${app.model.cinema.value.chair} forwarding=${it.forwarding} passingTo=${it.passingTo} problem=${it.forwardProblem} invitable=${it.invitable} invited=${it.invited} open=${it.openRooms.map { r -> "${r.host}@${r.address}:${r.title}:${r.people}:${r.invited}" }} invite=${it.invite?.host}" }

  /** What the menu shows, and for whom. */
  fun menu(): String =
      app.model.browse.value.let {
        "${it.route} person=${app.model.person} watching=${app.model.home.value.watching?.name} server=${it.serverName} " +
            "sections=${it.sections.map { s -> s.title }} hubs=${it.hubs.map { h -> h.title to h.metadata.size }} " +
            "query=${it.query} results=${it.results.size} error=${it.error} playing=${app.model.playing.value?.item?.title} " +
            "stormAmp=${app.stormAmp.state.value.connections.size} fileServers=${app.files.state.value.servers.size}"
      }

  fun status(): String {
    val playing = app.model.playing.value
    val state = playing?.copy(plan = null, item = MediaItem(), next = null)
    val mpv = listOf("hwdec-current", "aid", "sid", "audio-codec-name", "current-ao", "frame-drop-count", "af", "audio-out-params")
    return "${playing?.item?.title} ${playing?.plan?.conversion} $state " +
        mpv.joinToString { "$it=${app.player.get(it)}" }
  }

  fun close() = glfwSetWindowShouldClose(window, true)

  fun screenshot(file: File) {
    val shot = picture ?: return
    val pixels = MemoryUtil.memAlloc(shot.width * shot.height * 4)
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
    glReadPixels(0, 0, shot.width, shot.height, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels)
    val colours = pixels.asIntBuffer()
    val image = BufferedImage(shot.width, shot.height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until shot.height) for (x in 0 until shot.width) {
      image.setRGB(x, shot.height - 1 - y, colours[y * shot.width + x])
    }
    MemoryUtil.memFree(pixels)
    ImageIO.write(image, "png", file)
  }

  companion object {
    private val TITLE = TestBuild.appName
    private const val FOV = 1.15f

    /** The player bar's panel: its width over its height. */
    private const val BAR_SHAPE = 1056f / 653f
  }
}

private const val AUTO_CONNECT_GAP_NS = 15_000_000_000L

/**
 * Whether SteamVR is running, looked at every few seconds on a thread of its own. It starts when a
 * headset is switched on or plugged in (or Virtual Desktop streams through it). Only a running
 * SteamVR counts: connecting would otherwise start it on a PC that's only meant for the monitor.
 */
private object SteamVr {
  @Volatile var running = false
    private set

  init {
    kotlin.concurrent.thread(name = "SteamVR watch", isDaemon = true) {
      while (true) {
        running =
            runCatching { PcSystem.current.isRunning("vrserver") }.getOrDefault(false)
        Thread.sleep(3000)
      }
    }
  }
}
