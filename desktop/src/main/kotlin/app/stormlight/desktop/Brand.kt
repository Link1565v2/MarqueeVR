package app.stormlight.desktop

import app.stormlight.TestBuild
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.lwjgl.glfw.GLFW.glfwSetWindowIcon
import org.lwjgl.glfw.GLFWImage
import org.lwjgl.system.MemoryUtil

/** StormLight's icon, which tools/MakeBrand.java draws into resources/brand from branding/stormlight-mark.svg. */
internal object Brand {
  private val SIZES = intArrayOf(16, 20, 24, 32, 40, 48, 64, 128, 256)

  private fun image(size: Int): BufferedImage? =
      Brand::class.java.getResourceAsStream("/brand/${if (TestBuild.on) "test-" else ""}icon-$size.png")?.use { runCatching { ImageIO.read(it) }.getOrNull() }

  /** The smallest picture that is at least this many pixels across, for the tray. */
  fun icon(size: Int): BufferedImage? = image(SIZES.firstOrNull { it >= size } ?: SIZES.last())

  /**
   * Gives the cinema's window its icon. The window belongs to the Java runtime, not to StormLight.exe,
   * so without this the taskbar and Alt+Tab show Windows' blank placeholder.
   */
  fun setWindowIcon(window: Long) {
    val images = SIZES.toList().mapNotNull(::image)
    if (images.isEmpty()) return
    val list = GLFWImage.malloc(images.size)
    val buffers =
        images.mapIndexed { i, image ->
          val pixels = MemoryUtil.memAlloc(image.width * image.height * 4)
          for (y in 0 until image.height) for (x in 0 until image.width) {
            val argb = image.getRGB(x, y)
            pixels.put((argb shr 16).toByte()).put((argb shr 8).toByte()).put(argb.toByte()).put((argb ushr 24).toByte())
          }
          pixels.flip()
          list[i].set(image.width, image.height, pixels)
          pixels
        }
    glfwSetWindowIcon(window, list)
    buffers.forEach { MemoryUtil.memFree(it) }
    MemoryUtil.memFree(list)
  }
}
