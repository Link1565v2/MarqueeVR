package app.stormlight.playback

import app.stormlight.plex.MediaItem
import app.stormlight.plex.MediaStream
import app.stormlight.plex.Part
import app.stormlight.plex.PlexException
import app.stormlight.plex.PlexServer
import java.util.UUID

/** What the current device can play without help from the server. */
interface DeviceCapabilities {
  /** Channels to ask for when the server converts audio. */
  val maxAudioChannels: Int

  fun canOpen(container: String): Boolean

  fun canDecodeVideo(stream: MediaStream): Boolean

  fun canDecodeAudio(stream: MediaStream): Boolean

  fun canRenderSubtitle(stream: MediaStream): Boolean
}

enum class Quality(val label: String, val kbps: Int?, val resolution: String) {
  Original("Original", null, "3840x2160"),
  Uhd40("4K · 40 Mbps", 40_000, "3840x2160"),
  Hd20("1080p · 20 Mbps", 20_000, "1920x1080"),
  Hd12("1080p · 12 Mbps", 12_000, "1920x1080"),
  Hd8("1080p · 8 Mbps", 8_000, "1920x1080"),
  Hd4("720p · 4 Mbps", 4_000, "1280x720"),
}

data class PlaybackOptions(
    val quality: Quality = Quality.Original,
    val convertHdr: Boolean = false,
    /** Set after a file failed to play directly. */
    val forceConversion: Boolean = false,
)

/** Everything a video player needs to start. */
data class PlaybackPlan(
    val item: MediaItem,
    val part: Part,
    val url: String,
    val headers: Map<String, String>,
    val session: String,
    /** Why the server is converting the file, or null when the original is played untouched. */
    val conversion: String?,
    val audio: MediaStream?,
    val subtitle: MediaStream?,
    /** A separate subtitle file to load alongside the video. */
    val subtitleUrl: String?,
    val startMs: Long,
) {
  val isHls
    get() = conversion != null
}

class PlaybackPlanner(private val device: DeviceCapabilities) {

  /** Why the server has to convert this file, or null if the device can play it as it is. */
  fun conversionReason(
      part: Part,
      container: String?,
      bitrate: Int,
      options: PlaybackOptions,
  ): String? {
    val video = part.video
    val audio = part.selectedAudio
    val subtitle = part.selectedSubtitle
    val cap = options.quality.kbps
    return when {
      options.forceConversion -> "the file couldn't be played directly"
      container == null || !device.canOpen(container) ->
          "unsupported file type (${container ?: "unknown"})"
      video != null && !device.canDecodeVideo(video) ->
          "unsupported video (${video.codec.uppercase()})"
      video != null && video.isHdr && options.convertHdr -> "HDR conversion is on"
      audio != null && !device.canDecodeAudio(audio) ->
          "unsupported audio (${audio.codec.uppercase()})"
      subtitle != null && !device.canRenderSubtitle(subtitle) ->
          "unsupported subtitles (${subtitle.codec.uppercase()})"
      cap != null && bitrate > cap -> "quality is limited to ${options.quality.label}"
      else -> null
    }
  }

  suspend fun plan(
      server: PlexServer,
      item: MediaItem,
      startMs: Long,
      options: PlaybackOptions,
  ): PlaybackPlan {
    val media = item.media.firstOrNull()
    val part = media?.parts?.firstOrNull() ?: throw PlexException("This item has no playable file.")
    val split = media.parts.size > 1
    val reason =
        if (split) "the film is split across several files"
        else conversionReason(part, part.container ?: media.container, media.bitrate, options)
    val session = UUID.randomUUID().toString()
    val subtitle = part.selectedSubtitle
    val sidecar = subtitle?.takeIf { it.isExternal && device.canRenderSubtitle(it) }

    val url =
        if (reason == null) server.url(part.key)
        else {
          val params =
              conversionParams(
                  item = item,
                  partIndex = if (split) -1 else 0,
                  session = session,
                  startMs = startMs,
                  local = server.isLocal,
                  options = options,
                  video = part.video,
                  burnSubtitles = subtitle != null && sidecar == null,
              )
          val decision = server.decide(params)
          val code = decision.transcodeDecisionCode ?: decision.generalDecisionCode ?: 0
          if (code >= 2000) {
            throw PlexException(
                decision.transcodeDecisionText
                    ?: decision.generalDecisionText
                    ?: "The server can't convert this file.",
            )
          }
          server.url("/video/:/transcode/universal/start.m3u8", *params.toTypedArray())
        }

    return PlaybackPlan(
        item = item,
        part = part,
        url = url.toString(),
        headers = server.requestHeaders(),
        session = session,
        conversion = reason,
        audio = part.selectedAudio,
        subtitle = subtitle,
        subtitleUrl = sidecar?.key?.let { server.url(it).toString() },
        startMs = startMs,
    )
  }

  /** Asks the server to copy the video untouched where it can, and only convert what it must. */
  internal fun conversionParams(
      item: MediaItem,
      partIndex: Int,
      session: String,
      startMs: Long,
      local: Boolean,
      options: PlaybackOptions,
      video: MediaStream?,
      burnSubtitles: Boolean,
  ): List<Pair<String, String>> {
    val hevc =
        !options.forceConversion && video?.codec == "hevc" && device.canDecodeVideo(video)
    val codecs = if (hevc) "h264%2Chevc" else "h264"
    val profile =
        listOfNotNull(
                "add-transcode-target(type=videoProfile&context=streaming&protocol=hls" +
                    "&container=mpegts&videoCodec=$codecs&audioCodec=aac&replace=true)",
                "add-limitation(scope=videoAudioCodec&scopeName=aac&type=upperBound" +
                    "&name=audio.channels&value=${device.maxAudioChannels}&replace=true)",
                if (hevc && options.convertHdr) {
                  "add-limitation(scope=videoCodec&scopeName=hevc&type=upperBound" +
                      "&name=video.bitDepth&value=8&replace=true)"
                } else null,
            )
            .joinToString("+")
    return listOf(
        "path" to "/library/metadata/${item.ratingKey}",
        "mediaIndex" to "0",
        "partIndex" to "$partIndex",
        "protocol" to "hls",
        "fastSeek" to "1",
        "directPlay" to "0",
        "directStream" to "1",
        "directStreamAudio" to "1",
        "offset" to "${startMs / 1000}",
        "location" to if (local) "lan" else "wan",
        "videoQuality" to "100",
        "videoResolution" to options.quality.resolution,
        "maxVideoBitrate" to "${options.quality.kbps ?: 200_000}",
        "subtitles" to if (burnSubtitles) "burn" else "none",
        "session" to session,
        "transcodeSessionId" to session,
        "X-Plex-Session-Identifier" to session,
        "X-Plex-Client-Profile-Name" to "Generic",
        "X-Plex-Client-Profile-Extra" to profile,
    )
  }
}
