package app.stormlight.xr

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.stormlight.cinema.Stereo
import app.stormlight.cinema.Venue
import app.stormlight.scene.Ray
import app.stormlight.scene.Stage
import app.stormlight.scene.gl.GL
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import app.stormlight.BuildConfig
import app.stormlight.TestBuild

/**
 * StormLight on a standalone headset through OpenXR. The main thread runs the app's state and its
 * panels; a graphics thread owns OpenXR and draws the cinema, as the PC version's window does.
 */
class XrActivity : ComponentActivity() {
  init {
    TestBuild.on = BuildConfig.TEST_BUILD // Before anything below asks.
  }

  private lateinit var app: XrApp
  private var copy: ExternalCopy? = null
  @Volatile private var stopping = false
  private var graphics: Thread? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    app = XrApp(this) { checkNotNull(copy) }
    app.micAllowed = { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    // Asked for only when the viewer turns the microphone on, in a room.
    lifecycleScope.launch {
      // Once each time the microphone goes on, not again for every other change in the room.
      app.together.state.map { it.mic && app.together.active }.distinctUntilChanged().drop(1).collect { wanted ->
        if (wanted && !app.micAllowed()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
      }
    }
    askForHands()
    graphics = Thread(::run, "graphics").apply { start() }
  }

  /** Android XR asks the viewer before an app may see their hands; other headsets don't know this question. */
  private fun askForHands() {
    val known = runCatching { packageManager.getPermissionInfo(HANDS, 0) }.isSuccess
    if (known && checkSelfPermission(HANDS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(HANDS), HANDS_REQUEST)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != MIC_REQUEST || grantResults.isEmpty()) return
    // Said no: the microphone shows as off, which it is.
    if (!app.micAllowed()) app.together.setMic(false)
    // The voice follows the room's state, so nudge it to look again.
    app.updateVoice()
  }

  /** The app's parts are closed once, by whichever of the two threads is last to need them. */
  private val closed = java.util.concurrent.atomic.AtomicBoolean()

  private fun closeApp() {
    if (closed.compareAndSet(false, true)) app.close()
  }

  override fun onDestroy() {
    stopping = true
    graphics?.join(3000)
    // A graphics thread still held up by the headset is still using the app's parts: it closes
    // them itself when it gets away (see run), rather than having them pulled out from under it.
    if (graphics?.isAlive != true) closeApp()
    super.onDestroy()
  }

  /** Says why the app is closing, where the viewer can see it. */
  private fun explain(message: String?) {
    runOnUiThread { Toast.makeText(this, message ?: "StormLight had to close.", Toast.LENGTH_LONG).show() }
  }

  private fun run() {
    val headset =
        try {
          XrHeadset(this)
        } catch (e: HeadsetException) {
          Log.e(TAG, "No headset: ${e.message}")
          runOnUiThread {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            finish()
          }
          return
        }
    Log.i(TAG, "Headset: ${headset.name}, passthrough: ${headset.passthrough}, eyes ${headset.eyeWidth}x${headset.eyeHeight}")
    try {
      // (Inside the try: a graphics chip that won't take the app's drawing programs is a reason
      // to say so and close, with the headset let go, not to fall over.)
      val gl = EsGl()
      GL.api = gl
      GL.header = EsGl.HEADER
      copy = ExternalCopy(gl.srgbSwitch)
      runOnUiThread { app.setPassthrough(headset.passthrough) }
      app.video.prepare()
      val stage =
          try {
            Stage(app.video, perVertexLight = true, bothEyes = headset.bothEyes)
          } catch (e: IllegalStateException) {
            if (!headset.bothEyes) throw e
            Log.w(TAG, "The chip won't draw both eyes at once", e)
            headset.separateEyes()
            Stage(app.video, perVertexLight = true)
          }
      val layer = app.video.layer(headset.curvedLayers)
      headset.afterLeftEye = { width, height -> captureIfAsked(width, height, headset) }
      var last = System.nanoTime()
      while (!stopping) {
        headset.pollEvents()
        app.updateFocus(headset.state)
        if (headset.lost) break
        if (!headset.running) {
          Thread.sleep(20)
          continue
        }
        val now = System.nanoTime()
        val seconds = ((now - last) / 1e9f).coerceAtMost(0.1f)
        last = now
        stage.filmLayer = layer.takeIf { app.model.sharpFilm.value }
        frame(headset, stage, seconds)
      }
      // The headset ended it for a reason of its own (a session that wouldn't start, say).
      if (headset.lost && !stopping) XrNative.error().takeIf { it.isNotEmpty() }?.let(::explain)
    } catch (e: Exception) {
      Log.e(TAG, "The headset stopped", e)
      if (!stopping) explain(e.message)
    } finally {
      headset.close()
      runOnUiThread {
        // Closed here when onDestroy gave up waiting for this thread.
        if (isDestroyed) closeApp() else if (!isFinishing) finish()
      }
    }
  }

  private fun frame(vr: XrHeadset, stage: Stage, seconds: Float) {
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
          stage.controllers = vr.input.map { hand -> hand.ray.takeIf { !hand.bare } }
          for (hand in 0..1) vr.newModel(hand)?.let(stage.controllerModels[hand]::use)
          app.updateSnacks(stage, app.hands(vr), seconds)
          app.updatePeople(vr.viewerHead, app.hands(vr))
          stage.marked = app.marked
          stage.aim = app.aim
          stage.handle = app.handle
          stage.grabBars = app.grabBars
          stage.padlock = app.padlock
        },
        draw = { eyes ->
          // A bare hand's pointer line runs along the headset's own aim, from where that starts,
          // as in the Meta version: not from the fingertip.
          if (eyes[0].left) {
            stage.hands = vr.handShapes(stage.eye)
            for (hand in 0..1) {
              stage.controllerModels[hand].at = vr.heldAt(hand, stage.eye)
              stage.controllerModels[hand].moved = vr.movedParts(hand, stage.controllerModels[hand].file)
            }
          }
          stage.draw(eyes, app.boards, rays)
        },
        screen = { stage.placement.takeIf { stage.filmBehind } },
        split = { app.model.playing.value?.format?.stereo ?: Stereo.Mono },
    )
  }

  private var nextCaptureCheck = 0L
  private var checkedErrors = false

  /**
   * A developer check that needs no camera: when a file called "capture" appears in the app's own
   * folder on the headset (Android/data/app.stormlight.xr/files), the app's own picture for the left
   * eye is saved there as eye.png. Only what the app draws, never the room.
   */
  private fun captureIfAsked(width: Int, height: Int, headset: XrHeadset) {
    if (!checkedErrors) {
      checkedErrors = true
      val error = android.opengl.GLES30.glGetError()
      Log.i(TAG, "First frame drawn, OpenGL error: $error")
    }
    // The developer's test clicks and captures: only in a build made for debugging.
    if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
    val now = System.nanoTime()
    if (now < nextCaptureCheck) return
    nextCaptureCheck = now + 1_000_000_000L
    val folder = getExternalFilesDir(null) ?: return
    // "click" holds "panel u v": one test click, as from a controller (see XrApp.testClick).
    val click = java.io.File(folder, "click")
    if (click.isFile) {
      val numbers = click.readText().trim().split(' ').mapNotNull(String::toFloatOrNull)
      click.delete()
      if (numbers.size == 3) {
        Log.i(TAG, "Test click on panel ${numbers[0].toInt()} at ${numbers[1]}, ${numbers[2]}")
        app.testClick(numbers[0].toInt(), numbers[1], numbers[2])
      }
    }
    val request = java.io.File(folder, "capture")
    if (!request.delete()) return
    Log.i(TAG, "Capture: head ${headset.headDirections()}")
    val pixels = java.nio.ByteBuffer.allocateDirect(width * height * 4)
    XrNative.readLeft(true)
    android.opengl.GLES30.glReadPixels(0, 0, width, height, android.opengl.GLES30.GL_RGBA, android.opengl.GLES30.GL_UNSIGNED_BYTE, pixels)
    XrNative.readLeft(false)
    Thread {
      val picture = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
      picture.copyPixelsFromBuffer(pixels.rewind())
      val upright = android.graphics.Bitmap.createBitmap(
          picture, 0, 0, width, height, android.graphics.Matrix().apply { preScale(1f, -1f) }, false)
      java.io.File(folder, "eye.png").outputStream().use { upright.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
      Log.i(TAG, "Saved the left eye's picture")
    }.start()
  }

  companion object {
    private const val TAG = "StormLightXr"
    private const val MIC_REQUEST = 1
    private const val HANDS_REQUEST = 2
    private const val HANDS = "android.permission.HAND_TRACKING"
  }
}
