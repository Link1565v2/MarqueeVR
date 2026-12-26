package app.stormlight.quest

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player as Media3Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.stormlight.AppModel
import app.stormlight.Player
import app.stormlight.VolumeBoost
import app.stormlight.files.FileNames
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaStream
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Plays a [PlaybackPlan] with ExoPlayer and reports back to the [AppModel]. */
@OptIn(UnstableApi::class)
class QuestPlayer(private val context: Context) : Player {
  lateinit var model: AppModel

  private val _cues = MutableStateFlow<List<Cue>>(emptyList())
  val cues: StateFlow<List<Cue>> = _cues

  private var exo: ExoPlayer? = null
  private val painter = PhotoPainter()

  /** Plays what Android can't, in ExoPlayer's place. */
  private var mpv: MpvVideo? = null

  /** The address of the last video that turned out to need [mpv]: loaded again (other subtitles), it goes straight there. */
  private var needsMpv: String? = null

  /** Told how big a photo is before it is drawn, where the surface doesn't find its own size. */
  var onPhotoSize: ((Int, Int) -> Unit)? = null

  /** Every photo gets a surface made to its size, so it isn't drawn on the one of the photo before. */
  var surfacePerPhoto = false
  private var surface: Surface? = null
  private var plan: PlaybackPlan? = null
  private var tracksChosen = false
  private var mixer = StereoMixer()

  /** Where the film was when its player was last closed, so the place isn't lost with it. */
  private var lastPositionMs = 0L

  override val positionMs: Long
    get() = mpv?.positionMs ?: exo?.currentPosition ?: lastPositionMs

  override val durationMs: Long
    get() = mpv?.durationMs ?: exo?.duration?.takeIf { it != C.TIME_UNSET } ?: 0

  fun setSurface(surface: Surface?) {
    this.surface = surface
    exo?.setVideoSurface(surface)
    mpv?.setSurface(surface)
    redrawPhoto()
  }

  /** The surface is new, or has another size: a photo, unlike a film, has no next picture to fill it. */
  fun redrawPhoto() {
    surface?.let { if (exo == null && mpv == null) painter.draw(it, onPhotoSize) }
  }

  private fun loadPhoto(plan: PlaybackPlan) {
    painter.load(plan, model.http.client) { size, error ->
      if (this.plan !== plan) return@load
      if (size == null) model.onPlayerError(error.orEmpty())
      else {
        model.onVideoSize(size.first, size.second)
        model.onBuffering(false)
        if (!surfacePerPhoto) redrawPhoto()
      }
    }
  }

  override fun setBoost(boost: VolumeBoost) {
    mixer.setBoost(boost.decibels)
    mpv?.setBoost(boost)
  }

  override fun setSpeed(speed: Float) {
    exo?.setPlaybackSpeed(speed)
    mpv?.setSpeed(speed)
  }

  override fun load(plan: PlaybackPlan) {
    this.plan = plan
    tracksChosen = false
    if (plan.item.type == "photo") {
      closeFilm()
      return loadPhoto(plan)
    }
    release()
    lastPositionMs = plan.startMs
    // Android has nothing at all that reads Windows Media files.
    if (mpvCan(plan) && (needsMpv == plan.url || FileNames.extension(plan.url.substringBefore('?')) in setOf("wmv", "asf"))) return loadMpv(plan)
    val mixer = StereoMixer().also { it.setBoost(model.boost.value.decibels) }
    this.mixer = mixer
    val http = OkHttpDataSource.Factory(model.http.client).setDefaultRequestProperties(plan.headers)
    val player =
        ExoPlayer.Builder(context, Renderers(context, mixer))
            // (files on the device itself are read as they are, everything else over http)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setTargetBufferBytes(96 * 1024 * 1024) // Smooths out high-bitrate 4K files.
                    .setBufferDurationsMs(20_000, 60_000, 1_500, 4_000)
                    .build(),
            )
            .build()
    exo = player
    player.setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build(),
        true,
    )
    player.addListener(Events(player))
    player.addAnalyticsListener(Dropouts())
    surface?.let(player::setVideoSurface)
    player.setMediaItem(mediaItem(plan), plan.startMs)
    player.playWhenReady = true
    player.prepare()
  }

  // ---- What Android can't play ----

  /** Plex's own videos are converted by the server instead, and mpv isn't given Android's list of trusted sites for https. */
  private fun mpvCan(plan: PlaybackPlan) =
      plan.item.ratingKey.startsWith(AppModel.OUTSIDE) && !plan.isHls && !plan.url.startsWith("https:", ignoreCase = true)

  /** Hands the video that [player] can't play to mpv, from where it is. False if mpv can't have it either. */
  private fun handOver(player: ExoPlayer): Boolean {
    val plan = plan ?: return false
    if (exo !== player || !mpvCan(plan) || needsMpv == plan.url) return false
    val from = player.currentPosition.takeIf { it > 0 } ?: plan.startMs
    release()
    loadMpv(plan.copy(startMs = from))
    return true
  }

  private fun loadMpv(plan: PlaybackPlan) {
    this.plan = plan
    needsMpv = plan.url
    lastPositionMs = plan.startMs
    Log.i("StormLight", "Playing with mpv")
    val video =
        try {
          MpvVideo(context, plan, model.boost.value, FromMpv())
        } catch (e: Exception) {
          return mpvFailed(e.javaClass.simpleName)
        } catch (e: LinkageError) {
          return mpvFailed(e.javaClass.simpleName) // Not made for this kind of processor.
        }
    mpv = video
    video.setSurface(surface)
    if (model.playing.value?.playing == false) video.setPlaying(false)
  }

  private fun mpvFailed(why: String) {
    Log.w("StormLight", "mpv: $why")
    release()
    model.onPlayerError("This device can't play this kind of file, or the file is damaged.")
  }

  private inner class FromMpv : MpvVideo.Told {
    override fun size(width: Int, height: Int) {
      onPhotoSize?.invoke(width.coerceAtMost(4096), height.coerceAtMost(4096))
      model.onVideoSize(width, height)
    }

    override fun tracks(found: List<MediaStream>) = model.onTracks(found)

    override fun buffering(waiting: Boolean) = model.onBuffering(waiting)

    override fun subtitle(line: String) {
      _cues.value = if (line.isBlank()) emptyList() else listOf(Cue.Builder().setText(line).build())
    }

    override fun ended() = model.onEnded()

    override fun failed() = mpvFailed("could not play it")

    override fun interrupted() = model.setPlaying(false)
  }

  private fun mediaItem(plan: PlaybackPlan): MediaItem {
    val builder = MediaItem.Builder().setUri(address(plan.url))
    if (plan.isHls) builder.setMimeType(MimeTypes.APPLICATION_M3U8)
    val url = plan.subtitleUrl
    val mime = plan.subtitle?.let(::subtitleMime)
    if (url != null && mime != null) {
      builder.setSubtitleConfigurations(
          listOf(
              MediaItem.SubtitleConfiguration.Builder(address(url))
                  .setId(SIDECAR)
                  .setMimeType(mime)
                  .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                  .build(),
          ),
      )
    }
    return builder.build()
  }

  /** A web address, or the path of a file on this device, whose name may hold signs that mean something in one. */
  private fun address(text: String): Uri = if (text.startsWith("/")) Uri.fromFile(File(text)) else Uri.parse(text)

  /**
   * Tells the menu what is inside a file that isn't Plex's, and says so if this device can't show or play it:
   * there is no server here to convert it.
   */
  private fun report(player: ExoPlayer, tracks: Tracks) {
    val picture = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    // Android says it can show MPEG-4 (DivX, Xvid), but smears most of it.
    val smeared = picture.any { it.mediaTrackGroup.getFormat(0).sampleMimeType == MimeTypes.VIDEO_MP4V }
    if (picture.isNotEmpty() && (smeared || picture.none { it.isSupported })) {
      player.setVideoSurface(null)
      Handler(player.applicationLooper).post {
        if (exo !== player || handOver(player)) return@post
        release()
        model.onPlayerError("This device can't show this kind of video (${name(picture)}). The PC version may.")
      }
      return
    }
    var sounds = 0
    var texts = 0
    val found =
        tracks.groups.mapNotNull { group ->
          val format = group.mediaTrackGroup.getFormat(0)
          if (format.id?.endsWith(SIDECAR) == true) return@mapNotNull null
          val codec = (format.codecs?.takeIf { format.sampleMimeType == null } ?: format.sampleMimeType.orEmpty()).substringAfter('/')
          val type = when (group.type) {
            C.TRACK_TYPE_AUDIO -> MediaStream.AUDIO
            C.TRACK_TYPE_TEXT -> MediaStream.SUBTITLE
            else -> return@mapNotNull null
          }
          val number = if (type == MediaStream.AUDIO) ++sounds else ++texts
          val label = FileNames.trackLabel(number.toLong(), format.language, format.label, kind(codec), format.channelCount.coerceAtLeast(0))
          MediaStream(
              id = type * 1000L + number, streamType = type, codec = codec, selected = group.isSelected,
              displayTitle = if (group.isSupported) label else "$label, can't be played here")
        }
    val sound = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val silent = sound.isNotEmpty() && sound.none { it.isSupported }
    model.onTracks(found, if (silent) "No sound: this device can't play this file's kind (${name(sound)})" else null)
  }

  private fun name(groups: List<Tracks.Group>) = kind(groups.first().mediaTrackGroup.getFormat(0).sampleMimeType.orEmpty().substringAfter('/'))

  /** What people call a format, for the names Android has for them. */
  private fun kind(mime: String) =
      when (mime) {
        "mp4a-latm" -> "AAC"
        "vnd.dts", "vnd.dts.hd", "vnd.dts.hd;profile=lbr" -> "DTS"
        "true-hd" -> "TrueHD"
        "eac3-joc" -> "eac3"
        "x-subrip" -> "SRT"
        "x-ssa" -> "ASS"
        "x-quicktime-tx3g", "x-media3-cues" -> "text"
        "pgs", "vobsub", "dvbsubs" -> "picture"
        "avc" -> "H.264"
        "hevc" -> "HEVC"
        "av01" -> "AV1"
        "dolby-vision" -> "Dolby Vision"
        "mp4v-es" -> "MPEG-4"
        else -> mime.removePrefix("x-").removePrefix("vnd.")
      }

  override fun setPlaying(playing: Boolean) {
    exo?.playWhenReady = playing
    mpv?.setPlaying(playing)
  }

  override fun seekTo(positionMs: Long) {
    exo?.seekTo(positionMs)
    mpv?.seekTo(positionMs)
  }

  override fun stop() = release()

  fun release() {
    painter.clear()
    closeFilm()
  }

  private fun closeFilm() {
    mpv?.let {
      lastPositionMs = it.positionMs
      it.close()
    }
    mpv = null
    exo?.let {
      lastPositionMs = it.currentPosition
      it.release()
    }
    exo = null
    _cues.value = emptyList()
  }

  /** Switches to the tracks chosen in Plex, which may not be the file's defaults. */
  private fun chooseTracks(player: ExoPlayer, tracks: Tracks) {
    val plan = plan ?: return
    if (tracksChosen || tracks.isEmpty) return
    tracksChosen = true
    if (plan.item.ratingKey.startsWith(AppModel.OUTSIDE)) report(player, tracks)
    val parameters = player.trackSelectionParameters.buildUpon()
    if (!plan.isHls) {
      find(tracks, C.TRACK_TYPE_AUDIO, plan.audio, plan.part.audio)?.let {
        parameters.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0))
      }
    }
    val subtitle =
        when {
          plan.subtitle == null -> null
          plan.subtitleUrl != null ->
              tracks.groups.find {
                it.type == C.TRACK_TYPE_TEXT &&
                    it.mediaTrackGroup.getFormat(0).id?.endsWith(SIDECAR) == true
              }
          plan.isHls -> null // Already part of the picture.
          else ->
              find(
                  tracks,
                  C.TRACK_TYPE_TEXT,
                  plan.subtitle,
                  plan.part.subtitles.filterNot { it.isExternal },
              )
        }
    parameters.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitle == null)
    subtitle?.let {
      parameters.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0))
    }
    player.trackSelectionParameters = parameters.build()
  }

  /**
   * Matches a Plex stream to a track in the file. Track numbers normally start at 1 and Plex
   * indexes at 0. Files with unusual numbering fall back to counting tracks in order.
   */
  private fun find(
      tracks: Tracks,
      type: Int,
      wanted: MediaStream?,
      streams: List<MediaStream>,
  ): Tracks.Group? {
    wanted ?: return null
    val groups = tracks.groups.filter { it.type == type }
    val number = wanted.index?.plus(1)?.toString()
    return groups.find {
      number != null && it.mediaTrackGroup.getFormat(0).id?.substringAfterLast(':') == number
    } ?: groups.getOrNull(streams.indexOfFirst { it.id == wanted.id })
  }

  private inner class Events(private val player: ExoPlayer) : Media3Player.Listener {
    override fun onPlaybackStateChanged(playbackState: Int) {
      if (exo !== player) return
      model.onBuffering(playbackState == Media3Player.STATE_BUFFERING)
      if (playbackState == Media3Player.STATE_ENDED) model.onEnded()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      if (exo !== player) return
      // Keep the controls honest when the system pauses playback, such as for a call.
      model.setPlaying(playWhenReady)
      val bySystem =
          reason == Media3Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
              reason == Media3Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
      if (!playWhenReady && bySystem && stillPlaying()) {
        // A guest in a room can't pause, so the film is still meant to be playing, and the host's
        // next "play" would change nothing: carry on by itself once the interruption has passed.
        Handler(player.applicationLooper).postDelayed(
            { if (exo === player && !player.playWhenReady && stillPlaying()) player.playWhenReady = true },
            RESUME_AFTER_MS,
        )
      }
    }

    private fun stillPlaying() = model.playing.value?.playing == true

    override fun onVideoSizeChanged(videoSize: VideoSize) {
      if (exo !== player) return
      val width = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt()
      model.onVideoSize(width, videoSize.height)
    }

    override fun onTracksChanged(tracks: Tracks) {
      if (exo === player) chooseTracks(player, tracks)
    }

    override fun onCues(cueGroup: CueGroup) {
      if (exo === player) _cues.value = cueGroup.cues
    }

    override fun onPlayerError(error: PlaybackException) {
      Log.w("StormLight", "Playback failed: ${error.errorCodeName}", error)
      // The connection failing isn't the file's fault, and is no reason to have the server convert it.
      val network =
          error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
              error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
      if (exo === player) {
        val unknown =
            plan?.item?.ratingKey?.startsWith(AppModel.OUTSIDE) == true &&
                error.errorCode in setOf(
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)
        // (not from inside its own call, which it hasn't finished with)
        Handler(player.applicationLooper).post {
          if (exo !== player || unknown && handOver(player)) return@post
          model.onPlayerError(
              if (unknown) "This device can't play this kind of file, or the file is damaged."
              else "Playback stopped (${error.errorCodeName}).",
              network = network)
        }
      }
    }
  }

  /** Keeps enough sound ready to ride out moments when the headset is busy drawing. */
  private class Renderers(context: Context, private val mixer: StereoMixer) :
      DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(mixer))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(
                DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(750_000)
                    .setMaxPcmBufferDurationUs(1_500_000)
                    .build(),
            )
            .build()
  }

  /** Notes sound and picture dropouts in the log, where they help to explain a rough film. */
  private class Dropouts : AnalyticsListener {
    override fun onAudioTrackInitialized(
        eventTime: AnalyticsListener.EventTime,
        audioTrackConfig: AudioSink.AudioTrackConfig,
    ) {
      Log.i("StormLight", "Sound: ${audioTrackConfig.sampleRate} Hz, buffer ${audioTrackConfig.bufferSize} bytes")
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
      val name = if (state == Media3Player.STATE_BUFFERING) "waiting" else "state $state"
      Log.i("StormLight", "Film $name at ${eventTime.currentPlaybackPositionMs} ms")
    }

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
      Log.i("StormLight", "Picture: $decoderName, started in $initializationDurationMs ms")
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
      Log.w("StormLight", "Sound ran dry: buffer $bufferSizeMs ms, last fed $elapsedSinceLastFeedMs ms ago")
    }

    override fun onDroppedVideoFrames(
        eventTime: AnalyticsListener.EventTime,
        droppedFrames: Int,
        elapsedMs: Long,
    ) {
      Log.i("StormLight", "Skipped $droppedFrames film frames in $elapsedMs ms")
    }
  }

  companion object {
    private const val SIDECAR = "sidecar"
    private const val RESUME_AFTER_MS = 1_500L

    fun subtitleMime(stream: MediaStream): String? =
        when (stream.codec.lowercase()) {
          "srt",
          "subrip" -> MimeTypes.APPLICATION_SUBRIP
          "ass",
          "ssa" -> MimeTypes.TEXT_SSA
          "vtt",
          "webvtt" -> MimeTypes.TEXT_VTT
          "ttml" -> MimeTypes.APPLICATION_TTML
          else -> null
        }
  }
}
