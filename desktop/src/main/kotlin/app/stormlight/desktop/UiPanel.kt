package app.stormlight.desktop

import app.stormlight.scene.*

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import kotlin.coroutines.CoroutineContext
import org.lwjgl.system.MemoryUtil

/**
 * Compose screens drawn to memory instead of a window. Everything runs on the UI thread except
 * [upload], which passes the newest picture to the graphics thread.
 */
@OptIn(ExperimentalComposeUiApi::class)
class UiPanel(
    override val width: Int,
    override val height: Int,
    density: Density,
    context: CoroutineContext,
    content: @Composable () -> Unit,
) : Surface {
  /** A panel laid out at [widthDp] by [heightDp], with [density] pixels to each. */
  constructor(
      widthDp: Int,
      heightDp: Int,
      density: Float,
      context: CoroutineContext,
      content: @Composable () -> Unit,
  ) : this((widthDp * density).toInt(), (heightDp * density).toInt(), Density(density), context, content)

  @Volatile override var visible = false

  private val scene =
      ImageComposeScene(width, height, density, coroutineContext = context, content = content)
  private val pixels = MemoryUtil.memAlloc(width * height * 4)
  private var changed = false
  private var drawn = false

  fun tick() {
    if (!visible || (drawn && !scene.hasInvalidations())) return
    drawn = true
    scene.render(System.nanoTime()).use { image ->
      val source = image.peekPixels() ?: return
      check(source.rowBytes == width * 4)
      synchronized(pixels) {
        MemoryUtil.memCopy(source.addr, MemoryUtil.memAddress(pixels), width * height * 4L)
        changed = true
      }
    }
  }

  /** Gives its memory back. It can't be drawn or uploaded after. */
  fun close() {
    visible = false
    scene.close()
    synchronized(pixels) {
      changed = false
      MemoryUtil.memFree(pixels)
    }
  }

  override fun upload(picture: Picture) {
    synchronized(pixels) {
      if (!changed) return
      changed = false
      picture.upload(MemoryUtil.memAddress(pixels))
    }
  }

  override fun pointer(kind: PointerKind, u: Float, v: Float, pressed: Boolean, scroll: Float) {
    val type =
        when (kind) {
          PointerKind.Enter -> PointerEventType.Enter
          PointerKind.Exit -> PointerEventType.Exit
          PointerKind.Move -> PointerEventType.Move
          PointerKind.Press -> PointerEventType.Press
          PointerKind.Release -> PointerEventType.Release
          PointerKind.Scroll -> PointerEventType.Scroll
        }
    scene.sendPointerEvent(
        eventType = type,
        position = Offset(u * width, v * height),
        scrollDelta = Offset(0f, scroll),
        timeMillis = System.nanoTime() / 1_000_000,
        buttons = PointerButtons(isPrimaryPressed = pressed),
        button =
            if (type == PointerEventType.Press || type == PointerEventType.Release) {
              PointerButton.Primary
            } else null,
    )
  }
}
