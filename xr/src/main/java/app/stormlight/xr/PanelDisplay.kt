package app.stormlight.xr

import android.app.Presentation
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.stormlight.scene.Picture
import app.stormlight.scene.PointerKind
import app.stormlight.scene.Surface
import app.stormlight.scene.framebufferFor

/**
 * A Compose screen on a panel in the scene. It runs on a private display of its own, which draws
 * into an [ExternalTexture] that is copied into the panel's picture whenever it changes. Pointers
 * become touches (a press, a drag, a release) and mouse hovers and scrolls.
 */
class PanelDisplay(
    private val activity: ComponentActivity,
    widthDp: Int,
    heightDp: Int,
    private val density: Float,
    private val copy: () -> ExternalCopy,
    private val content: @Composable () -> Unit,
) : Surface {
  override val width = (widthDp * density).toInt()
  override val height = (heightDp * density).toInt()

  @Volatile override var visible = false

  private val main = Handler(Looper.getMainLooper())
  private var texture: ExternalTexture? = null
  private var framebuffer = 0
  private var framebufferFor = 0

  // The main thread's.
  private var display: VirtualDisplay? = null
  private var presentation: Presentation? = null
  private var downAt = 0L
  private var touching = false
  private var closed = false

  /** Graphics thread: makes the display the first time, then copies in each new picture. */
  override fun upload(picture: Picture) {
    val texture =
        texture
            ?: ExternalTexture(width, height).also {
              texture = it
              main.post { show(it) }
            }
    if (!texture.latch()) return
    if (framebufferFor != picture.id) {
      framebuffer = framebufferFor(picture.id)
      framebufferFor = picture.id
    }
    copy().draw(texture, framebuffer, width, height)
    picture.updateMips()
  }

  private fun show(texture: ExternalTexture) {
    // Asked for from the graphics thread; by the time it runs here the app may be closing.
    if (closed || activity.isFinishing || activity.isDestroyed) return
    val manager = activity.getSystemService(DisplayManager::class.java)
    val made =
        manager.createVirtualDisplay(
            "StormLight panel", width, height, (160 * density).toInt(), texture.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) ?: return
    display = made
    presentation =
        Presentation(activity, made.display, android.R.style.Theme_Translucent_NoTitleBar).apply {
          // In the panel's own context, and at its own scale: the headset's may be another, which
          // would lay the menu out as if the panel were smaller and leave its libraries no room.
          val view =
              ComposeView(context).apply {
                setViewTreeLifecycleOwner(activity)
                setViewTreeSavedStateRegistryOwner(activity)
                setContent {
                  CompositionLocalProvider(LocalDensity provides Density(this@PanelDisplay.density, 1f), content = content)
                }
              }
          window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
          setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
          window?.decorView?.let {
            it.setViewTreeLifecycleOwner(activity)
            it.setViewTreeSavedStateRegistryOwner(activity)
          }
          show()
        }
  }

  private val root: View?
    get() = presentation?.window?.decorView

  /** Main thread, from XrApp's onUi. */
  override fun pointer(type: PointerKind, u: Float, v: Float, pressed: Boolean, scroll: Float) {
    val view = root ?: return
    val x = u * width
    val y = v * height
    val now = SystemClock.uptimeMillis()
    when (type) {
      PointerKind.Press -> {
        downAt = now
        touching = true
        touch(view, MotionEvent.ACTION_DOWN, x, y, now)
      }
      PointerKind.Release ->
          if (touching) {
            touching = false
            touch(view, MotionEvent.ACTION_UP, x, y, now)
          }
      PointerKind.Move ->
          if (touching) touch(view, MotionEvent.ACTION_MOVE, x, y, now) else mouse(view, MotionEvent.ACTION_HOVER_MOVE, x, y, now)
      PointerKind.Enter -> mouse(view, MotionEvent.ACTION_HOVER_ENTER, x, y, now)
      PointerKind.Exit -> {
        if (touching) {
          touching = false
          touch(view, MotionEvent.ACTION_CANCEL, x, y, now)
        }
        mouse(view, MotionEvent.ACTION_HOVER_EXIT, x, y, now)
      }
      // The PC's scroll counts down the page; Android's wheel counts up it.
      PointerKind.Scroll -> mouse(view, MotionEvent.ACTION_SCROLL, x, y, now, -scroll / 3f)
    }
  }

  private fun touch(view: View, action: Int, x: Float, y: Float, now: Long) {
    val event = MotionEvent.obtain(downAt, now, action, x, y, 0)
    event.source = InputDevice.SOURCE_TOUCHSCREEN
    view.dispatchTouchEvent(event)
    event.recycle()
  }

  private fun mouse(view: View, action: Int, x: Float, y: Float, now: Long, wheel: Float = 0f) {
    val properties = MotionEvent.PointerProperties().apply {
      id = 0
      toolType = MotionEvent.TOOL_TYPE_MOUSE
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      if (wheel != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, wheel)
    }
    val event =
        MotionEvent.obtain(
            now, now, action, 1, arrayOf(properties), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    view.dispatchGenericMotionEvent(event)
    event.recycle()
  }

  /** Main thread. */
  fun close() {
    closed = true
    presentation?.dismiss()
    presentation = null
    display?.release()
    display = null
  }
}
