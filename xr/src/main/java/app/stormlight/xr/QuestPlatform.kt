// Copied from the Meta version (quest/), which another change will share instead.
package app.stormlight.xr

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import app.stormlight.AppModel
import app.stormlight.BuildConfig
import app.stormlight.Store
import app.stormlight.files.Access
import app.stormlight.files.LocalFiles
import app.stormlight.files.LocalRoot
import app.stormlight.playback.DeviceCapabilities
import app.stormlight.plex.MediaStream
import app.stormlight.plex.PlexAccount
import app.stormlight.plex.PlexHttp
import app.stormlight.ui.LocalPoster
import app.stormlight.ui.StormLightTheme
import coil.annotation.ExperimentalCoilApi
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import java.io.File
import kotlinx.coroutines.CoroutineScope

/** Settings in the app's private storage, which is excluded from backups. */
class PreferenceStore(context: Context) : Store {
  private val preferences = context.getSharedPreferences("stormlight", Context.MODE_PRIVATE)

  override fun get(key: String): String? = preferences.getString(key, null)

  override fun set(key: String, value: String?) =
      preferences.edit().run { if (value == null) remove(key) else putString(key, value) }.apply()
}

/**
 * This device's own storage and any USB drive Android has opened. Android shows an app nothing of it until the
 * viewer agrees: to every file, on a settings page of Android's, or to videos alone, with a question.
 */
class DeviceFiles(private val activity: Activity, override val label: String) : LocalFiles {
  private val media =
      if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
      else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

  override val access: Access
    get() {
      val some = media.all { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
      // Before Android 11 the one permission was for everything.
      val all = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else some
      return if (all) Access.Full else if (some) Access.Videos else Access.None
    }

  override fun roots(): List<LocalRoot> {
    val storage = activity.getSystemService(StorageManager::class.java)
    val drives =
        storage.storageVolumes
            .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
            .mapNotNull { volume ->
              @Suppress("DEPRECATION")
              val folder =
                  if (Build.VERSION.SDK_INT >= 30) volume.directory
                  else if (volume.isPrimary) Environment.getExternalStorageDirectory()
                  else volume.uuid?.let { File("/storage/$it") }
              folder?.let {
                LocalRoot(if (volume.isPrimary) "All storage" else volume.getDescription(activity), it.path, removable = !volume.isPrimary)
              }
            }
    val home = drives.firstOrNull { !it.removable }?.path ?: return drives
    val usual = listOf("Movies", "Pictures", "DCIM", "Download").map { LocalRoot(it, "$home/$it") }.filter { File(it.path).isDirectory }
    return usual + drives
  }

  override fun ask(videosOnly: Boolean) {
    if (videosOnly || Build.VERSION.SDK_INT < 30) return activity.requestPermissions(media, ASK)
    val mine = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
    try {
      activity.startActivity(mine)
    } catch (_: ActivityNotFoundException) {
      try {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
      } catch (_: ActivityNotFoundException) {
        // This device has no such page: videos alone are better than nothing.
        activity.requestPermissions(media, ASK)
      }
    }
  }

  private companion object {
    const val ASK = 31
  }
}

/** Asks the headset which formats it can decode, instead of assuming a particular model. */
class QuestCapabilities : DeviceCapabilities {
  private val decoders =
      MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }

  override val maxAudioChannels = 2

  override fun canOpen(container: String) =
      container.lowercase() in setOf("mkv", "mp4", "mov", "m4v", "webm", "mpegts", "ts", "avi")

  override fun canDecodeVideo(stream: MediaStream): Boolean {
    val mime =
        when (stream.codec.lowercase()) {
          "h264" -> "video/avc"
          "hevc",
          "h265" -> "video/hevc"
          "av1" -> "video/av01"
          "vp9" -> "video/x-vnd.on2.vp9"
          "vp8" -> "video/x-vnd.on2.vp8"
          else -> return false // MPEG-4 (DivX, Xvid) too: Android says it can, and smears it.
        }
    // 10-bit H.264 has no hardware support, and Dolby Vision profile 5 has no standard picture.
    if (mime == "video/avc" && stream.bitDepth > 8) return false
    if (stream.dolbyVisionProfile == 5) return false
    return decoders.any { codec ->
      mime in codec.supportedTypes &&
          (stream.width <= 0 ||
              stream.height <= 0 ||
              codec.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(
                  stream.width,
                  stream.height,
              ) == true)
    }
  }

  override fun canDecodeAudio(stream: MediaStream): Boolean {
    val codec = stream.codec.lowercase()
    if (codec.startsWith("pcm")) return true
    val mime =
        when (codec) {
          "aac" -> "audio/mp4a-latm"
          "mp3" -> "audio/mpeg"
          "flac" -> "audio/flac"
          "opus" -> "audio/opus"
          "vorbis" -> "audio/vorbis"
          "ac3" -> "audio/ac3"
          "eac3" -> "audio/eac3"
          "dca" -> "audio/vnd.dts"
          "truehd" -> "audio/true-hd"
          else -> return false
        }
    return decoders.any { mime in it.supportedTypes }
  }

  override fun canRenderSubtitle(stream: MediaStream) =
      QuestPlayer.subtitleMime(stream) != null ||
          (!stream.isExternal && stream.codec.lowercase() in setOf("pgs", "mov_text"))
}

fun createModel(
    context: Context,
    scope: CoroutineScope,
    player: QuestPlayer,
    accountFactory: (PlexHttp) -> PlexAccount = { PlexAccount(it) },
): AppModel =
    AppModel(
            scope = scope,
            store = PreferenceStore(context),
            device = QuestCapabilities(),
            platform = "Android",
            deviceName = Build.MODEL,
            version = BuildConfig.VERSION_NAME,
            player = player,
            accountFactory = accountFactory,
        )
        .also {
          player.model = it
          // (posters are kept on the device, and say what was looked at)
          it.onClearHistory { forgetPictures(context.applicationContext) }
          it.onSignOut { forgetPictures(context.applicationContext) }
        }

@OptIn(ExperimentalCoilApi::class)
private fun forgetPictures(context: Context) {
  context.imageLoader.memoryCache?.clear()
  Thread { runCatching { context.imageLoader.diskCache?.clear() } }.start()
}

@Composable
fun QuestUi(model: AppModel, content: @Composable () -> Unit) {
  CompositionLocalProvider(
      LocalPoster provides
          { url, modifier ->
            val request =
                ImageRequest.Builder(LocalContext.current).data(url).crossfade(true).apply {
                  if (model.incognito.value) diskCachePolicy(CachePolicy.READ_ONLY)
                  // Each picture goes with the sign-in of the server it is on, and no other's.
                  model.pictureHeaders(url).forEach { (name, value) -> addHeader(name, value) }
                  // Kept apart for each person in the Plex Home: one asked for by the last of them may still arrive.
                  val key = "${model.person} $url"
                  memoryCacheKey(key).diskCacheKey(key)
                }
            AsyncImage(request.build(), null, modifier, contentScale = ContentScale.Crop)
          },
  ) {
    StormLightTheme(content)
  }
}
