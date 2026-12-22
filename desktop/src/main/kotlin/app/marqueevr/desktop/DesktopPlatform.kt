package app.marqueevr.desktop

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.marqueevr.AppModel
import app.marqueevr.Store
import app.marqueevr.playback.DeviceCapabilities
import app.marqueevr.plex.MediaStream
import app.marqueevr.ui.LocalPoster
import app.marqueevr.ui.MarqueeTheme
import com.sun.jna.platform.win32.Crypt32Util
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage

/** Settings in one file that Windows encrypts for the current user, since it holds the sign-in. */
class FileStore(folder: File) : Store {
  private val file = File(folder.apply { mkdirs() }, "settings.dat")
  private val values = Properties()

  init {
    if (file.exists()) {
      try {
        values.load(ByteArrayInputStream(Crypt32Util.cryptUnprotectData(file.readBytes())))
      } catch (e: RuntimeException) {
        System.err.println("Settings could not be read, so starting fresh: ${e.message}")
      }
    }
  }

  override fun get(key: String): String? = values.getProperty(key)

  @Synchronized
  override fun set(key: String, value: String?) {
    if (value == null) values.remove(key) else values.setProperty(key, value)
    val plain = ByteArrayOutputStream().also { values.store(it, null) }.toByteArray()
    file.writeBytes(Crypt32Util.cryptProtectData(plain))
  }
}

/** mpv decodes practically everything, so the server rarely has to convert. */
object DesktopCapabilities : DeviceCapabilities {
  override val maxAudioChannels = 6

  override fun canOpen(container: String) = true

  // Dolby Vision profile 5 has no standard picture to fall back on.
  override fun canDecodeVideo(stream: MediaStream) = stream.dolbyVisionProfile != 5

  override fun canDecodeAudio(stream: MediaStream) = true

  override fun canRenderSubtitle(stream: MediaStream) = true
}

/** Downloads posters and keeps the recent ones in memory. */
class Posters(private val model: () -> AppModel) {
  private val limit = Semaphore(6)
  private val recent =
      object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ImageBitmap>) = size > 250
      }

  fun cached(url: String): ImageBitmap? = synchronized(recent) { recent[url] }

  suspend fun load(url: String): ImageBitmap? =
      limit.withPermit {
        withContext(Dispatchers.IO) {
          val model = model()
          val request = Request.Builder().url(url)
          model.server?.let { request.header("X-Plex-Token", it.token) }
          try {
            model.http.client.newCall(request.build()).execute().use { response ->
              val bytes = response.body?.bytes()
              if (!response.isSuccessful || bytes == null) null
              else SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
            }
          } catch (_: IOException) {
            null
          } catch (_: IllegalArgumentException) {
            null // Not a picture.
          }
        }
      }?.also { synchronized(recent) { recent[url] = it } }
}

@Composable
fun DesktopUi(posters: Posters, content: @Composable () -> Unit) {
  CompositionLocalProvider(
      LocalPoster provides
          { url, modifier ->
            var picture by remember(url) { mutableStateOf(posters.cached(url)) }
            LaunchedEffect(url) { if (picture == null) picture = posters.load(url) }
            picture?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
          },
  ) {
    MarqueeTheme(content)
  }
}
