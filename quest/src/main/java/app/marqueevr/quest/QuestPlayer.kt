package app.marqueevr.quest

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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.marqueevr.AppModel
import app.marqueevr.Player
import app.marqueevr.VolumeBoost
import app.marqueevr.playback.PlaybackPlan
import app.marqueevr.plex.MediaStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Plays a [PlaybackPlan] with ExoPlayer and reports back to the [AppModel]. */
@OptIn(UnstableApi::class)
class QuestPlayer(private val context: Context) : Player {
  lateinit var model: AppModel

  private val _cues = MutableStateFlow<List<Cue>>(emptyList())
  val cues: StateFlow<List<Cue>> = _cues

  private var exo: ExoPlayer? = null
  private var surface: Surface? = null
  private var plan: PlaybackPlan? = null
  private var tracksChosen = false
  private var mixer = StereoMixer()

  /** Where the film was when its player was last closed, so the place isn't lost with it. */
  private var lastPositionMs = 0L

  override val positionMs: Long
    get() = exo?.currentPosition ?: lastPositionMs

  override val durationMs: Long
    get() = exo?.duration?.takeIf { it != C.TIME_UNSET } ?: 0

  fun setSurface(surface: Surface?) {
    this.surface = surface
    exo?.setVideoSurface(surface)
  }

  override fun setBoost(boost: VolumeBoost) = mixer.setBoost(boost.decibels)

  override fun setSpeed(speed: Float) {
    exo?.setPlaybackSpeed(speed)
  }

  override fun load(plan: PlaybackPlan) {
    this.plan = plan
    tracksChosen = false
    release()
    lastPositionMs = plan.startMs
    val mixer = StereoMixer().also { it.setBoost(model.boost.value.decibels) }
    this.mixer = mixer
    val http = OkHttpDataSource.Factory(model.http.client).setDefaultRequestProperties(plan.headers)
    val player =
        ExoPlayer.Builder(context, Renderers(context, mixer))
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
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

  private fun mediaItem(plan: PlaybackPlan): MediaItem {
    val builder = MediaItem.Builder().setUri(plan.url)
    if (plan.isHls) builder.setMimeType(MimeTypes.APPLICATION_M3U8)
    val url = plan.subtitleUrl
    val mime = plan.subtitle?.let(::subtitleMime)
    if (url != null && mime != null) {
      builder.setSubtitleConfigurations(
          listOf(
              MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
                  .setId(SIDECAR)
                  .setMimeType(mime)
                  .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                  .build(),
          ),
      )
    }
    return builder.build()
  }

  override fun setPlaying(playing: Boolean) {
    exo?.playWhenReady = playing
  }

  override fun seekTo(positionMs: Long) {
    exo?.seekTo(positionMs)
  }

  override fun stop() = release()

  fun release() {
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
      Log.w("MarqueeVR", "Playback failed: ${error.errorCodeName}", error)
      // The connection failing isn't the file's fault, and is no reason to have the server convert it.
      val network =
          error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
              error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
      if (exo === player) {
        model.onPlayerError("Playback stopped (${error.errorCodeName}).", network = network)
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
      Log.i("MarqueeVR", "Sound: ${audioTrackConfig.sampleRate} Hz, buffer ${audioTrackConfig.bufferSize} bytes")
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
      val name = if (state == Media3Player.STATE_BUFFERING) "waiting" else "state $state"
      Log.i("MarqueeVR", "Film $name at ${eventTime.currentPlaybackPositionMs} ms")
    }

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
      Log.i("MarqueeVR", "Picture: $decoderName, started in $initializationDurationMs ms")
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
      Log.w("MarqueeVR", "Sound ran dry: buffer $bufferSizeMs ms, last fed $elapsedSinceLastFeedMs ms ago")
    }

    override fun onDroppedVideoFrames(
        eventTime: AnalyticsListener.EventTime,
        droppedFrames: Int,
        elapsedMs: Long,
    ) {
      Log.i("MarqueeVR", "Skipped $droppedFrames film frames in $elapsedMs ms")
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
