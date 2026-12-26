package app.stormlight.desktop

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
import app.stormlight.AppModel
import app.stormlight.Store
import app.stormlight.files.LocalFiles
import app.stormlight.files.LocalRoot
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.plex.MediaStream
import app.stormlight.ui.LocalPoster
import app.stormlight.ui.StormLightTheme
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage

/** Settings in one file that [vault] keeps from being read by others, since it holds the sign-in. */
class FileStore(folder: File, private val vault: PcSystem.Vault) : Store {
  constructor(options: Options) : this(options.data, PcSystem.current.vault(options))

  private val file = File(folder.apply { mkdirs() }, "settings.dat")
  private val values = Properties()

  init {
    if (file.exists()) {
      try {
        values.load(ByteArrayInputStream(vault.unlock(file.readBytes())))
      } catch (e: RuntimeException) {
        System.err.println("Settings could not be read, so starting fresh: ${e.message}")
        keepUnreadable()
      } catch (e: IOException) {
        // The file is there but couldn't be opened just now. It's left as it is; settings start
        // fresh for this run.
        System.err.println("Settings could not be read, so starting fresh: ${e.message}")
      }
    }
  }

  /** Puts a file that can't be decrypted aside as settings.dat.bad, rather than writing over it. */
  private fun keepUnreadable() {
    try {
      Files.move(file.toPath(), File(file.path + ".bad").toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (e: IOException) {
      System.err.println("The unreadable settings could not be kept: ${e.message}")
    }
  }

  override fun get(key: String): String? = values.getProperty(key)

  @Synchronized
  override fun set(key: String, value: String?) {
    if (value == null) values.remove(key) else values.setProperty(key, value)
    val plain = ByteArrayOutputStream().also { values.store(it, null) }.toByteArray()
    // Written beside the file and swapped in whole: a crash part way leaves the old settings, and
    // the tray, reading the same file, never sees half of one.
    val fresh = File(file.path + ".tmp")
    fresh.writeBytes(vault.lock(plain))
    try {
      Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
      Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: IOException) {
      // Windows won't swap a file somebody has open (the tray, reading it this instant): written
      // in place then, as good as it was before.
      file.writeBytes(fresh.readBytes())
      fresh.delete()
    }
  }
}

/**
 * This PC's drives, and the folders the system keeps for people's videos. For tests, the property "stormlight.files"
 * names one folder to offer instead of all of them.
 */
object PcFiles : LocalFiles {
  override val label = "This PC"

  override fun roots(): List<LocalRoot> {
    System.getProperty("stormlight.files")?.let { return listOf(LocalRoot(File(it).name, it)) }
    return PcSystem.current.places()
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

  /** Counts the times all were forgotten: one asked for before then isn't kept when it comes. */
  private var turn = 0

  fun forget() = synchronized(recent) {
    turn++
    recent.clear()
  }

  suspend fun load(url: String): ImageBitmap? {
    val asked = synchronized(recent) { turn }
    return limit.withPermit {
        withContext(Dispatchers.IO) {
          val model = model()
          val request = Request.Builder().url(url)
          // Each picture goes with the sign-in of the server it is on, and no other's.
          model.pictureHeaders(url).forEach { (name, value) -> request.header(name, value) }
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
      }?.also { synchronized(recent) { if (turn == asked) recent[url] = it } }
  }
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
    StormLightTheme(content)
  }
}
