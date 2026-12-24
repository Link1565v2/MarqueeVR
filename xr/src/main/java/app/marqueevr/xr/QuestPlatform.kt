// Copied from the Meta version (quest/), which another change will share instead.
package app.marqueevr.xr

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import app.marqueevr.AppModel
import app.marqueevr.BuildConfig
import app.marqueevr.Store
import app.marqueevr.playback.DeviceCapabilities
import app.marqueevr.plex.MediaStream
import app.marqueevr.plex.PlexAccount
import app.marqueevr.plex.PlexHttp
import app.marqueevr.ui.LocalPoster
import app.marqueevr.ui.MarqueeTheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope

/** Settings in the app's private storage, which is excluded from backups. */
class PreferenceStore(context: Context) : Store {
  private val preferences = context.getSharedPreferences("marquee", Context.MODE_PRIVATE)

  override fun get(key: String): String? = preferences.getString(key, null)

  override fun set(key: String, value: String?) =
      preferences.edit().run { if (value == null) remove(key) else putString(key, value) }.apply()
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
          "mpeg4" -> "video/mp4v-es"
          else -> return false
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
        .also { player.model = it }

@Composable
fun QuestUi(model: AppModel, content: @Composable () -> Unit) {
  CompositionLocalProvider(
      LocalPoster provides
          { url, modifier ->
            val request =
                ImageRequest.Builder(LocalContext.current).data(url).crossfade(true).apply {
                  // StormAmp's pictures go with its sign-in, and never with Plex's.
                  val outside = app.marqueevr.stormamp.StormAmpApi.headersFor(url)
                  if (outside != null) outside.forEach { (name, value) -> addHeader(name, value) }
                  else model.server?.let { addHeader("X-Plex-Token", it.token) }
                }
            AsyncImage(request.build(), null, modifier, contentScale = ContentScale.Crop)
          },
  ) {
    MarqueeTheme(content)
  }
}
