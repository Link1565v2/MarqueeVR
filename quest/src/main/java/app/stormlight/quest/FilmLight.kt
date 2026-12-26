package app.stormlight.quest

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import com.meta.spatial.runtime.SceneTexture
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * Follows the colours of the film, so that it can light the room. The film itself goes straight to
 * the display. This only looks at small copies of it, which it blurs and passes to [show].
 *
 * The picture it makes has three copies of the film below each other, each blurrier than the last.
 * The shaders choose between them, see filmColour in theatre.vert and theatre.frag.
 */
class FilmLight(private val show: (SceneTexture) -> Unit) {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Handler(HandlerThread("film light").apply { start() }.looper)
  private val copy = Bitmap.createBitmap(WIDTH * 4, HEIGHT * 4, Bitmap.Config.ARGB_8888)
  private val pixels = IntArray(copy.width * copy.height)
  private val light = FloatArray(WIDTH * HEIGHT * 3)
  private val blurred = Array(3) { FloatArray(light.size) }
  private val passing = FloatArray(light.size)
  private var fresh = true

  // The graphics chip may still read the last picture while the next one is written.
  private val textures =
      List(3) {
        SceneTexture(Bitmap.createBitmap(WIDTH, HEIGHT * 3, Bitmap.Config.ARGB_8888))
      }
  private var next = 0

  @Volatile private var surface: Surface? = null
  private val look = Runnable { look() }

  fun follow(surface: Surface?) {
    if (surface === this.surface) return
    this.surface = surface
    worker.removeCallbacks(look)
    if (surface != null) {
      worker.post { fresh = true }
      worker.post(look)
    }
  }

  private fun look() {
    val surface = surface ?: return
    if (!surface.isValid) return
    try {
      PixelCopy.request(surface, copy, { result -> looked(surface, result) }, worker)
    } catch (e: IllegalArgumentException) {
      Log.w("StormLight", "The film can't light the room", e) // The screen was just taken away.
    }
  }

  private fun looked(from: Surface, result: Int) {
    if (from !== surface) return
    if (result == PixelCopy.SUCCESS) {
      val picture = blur()
      main.post {
        if (from !== surface) return@post
        val texture = textures[next]
        next = (next + 1) % textures.size
        texture.update(picture, WIDTH, HEIGHT * 3, WIDTH * 4)
        show(texture)
      }
    } else if (result != PixelCopy.ERROR_SOURCE_NO_DATA) Log.w("StormLight", "Film light: error $result")
    worker.postDelayed(look, if (result == PixelCopy.SUCCESS) 40 else 250)
  }

  private fun blur(): ByteBuffer {
    copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
    // Squares are close to real brightness, which is what has to be averaged.
    val keep = if (fresh) 0f else 0.4f // Hides the flicker of small bright details.
    fresh = false
    for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
      var r = 0
      var g = 0
      var b = 0
      for (row in 0..3) for (column in 0..3) {
        val pixel = pixels[(y * 4 + row) * copy.width + x * 4 + column]
        val red = pixel shr 16 and 255
        val green = pixel shr 8 and 255
        val blue = pixel and 255
        r += red * red
        g += green * green
        b += blue * blue
      }
      val i = (y * WIDTH + x) * 3
      light[i] = light[i] * keep + r / 16f * (1 - keep)
      light[i + 1] = light[i + 1] * keep + g / 16f * (1 - keep)
      light[i + 2] = light[i + 2] * keep + b / 16f * (1 - keep)
    }
    spread(light, blurred[0], 1)
    spread(blurred[0], blurred[1], 2)
    spread(blurred[1], blurred[2], 5)
    val picture = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 3 * 4)
    for (level in blurred) for (i in 0 until WIDTH * HEIGHT) {
      for (c in 0..2) picture.put(sqrt(level[i * 3 + c]).toInt().coerceIn(0, 255).toByte())
      picture.put(-1)
    }
    picture.flip()
    return picture
  }

  /** Averages each spot with its neighbours, first along the rows and then along the columns. */
  private fun spread(from: FloatArray, to: FloatArray, radius: Int) {
    val share = 1f / (2 * radius + 1)
    for (y in 0 until HEIGHT) for (x in 0 until WIDTH) for (c in 0..2) {
      var sum = 0f
      for (d in -radius..radius) sum += from[(y * WIDTH + (x + d).coerceIn(0, WIDTH - 1)) * 3 + c]
      passing[(y * WIDTH + x) * 3 + c] = sum * share
    }
    for (y in 0 until HEIGHT) for (x in 0 until WIDTH) for (c in 0..2) {
      var sum = 0f
      for (d in -radius..radius) {
        sum += passing[((y + d).coerceIn(0, HEIGHT - 1) * WIDTH + x) * 3 + c]
      }
      to[(y * WIDTH + x) * 3 + c] = sum * share
    }
  }

  companion object {
    private const val WIDTH = 64
    private const val HEIGHT = 36
  }
}
