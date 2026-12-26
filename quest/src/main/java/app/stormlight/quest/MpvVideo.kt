package app.stormlight.quest

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import app.stormlight.VolumeBoost
import app.stormlight.files.MpvTracks
import app.stormlight.playback.PlaybackPlan
import app.stormlight.plex.MediaStream
import dev.jdtech.mpv.MPVLib

/**
 * Plays one video with mpv, for the kinds Android has no reader or decoder of its own for (WMV, and most older AVI
 * files). mpv decodes them on the processor and draws onto the same surface ExoPlayer would have used. Everything
 * here is called, and answers, on the main thread. [close] it before anything else uses the surface.
 */
internal class MpvVideo(context: Context, private val plan: PlaybackPlan, boost: VolumeBoost, private val told: Told) :
    MPVLib.EventObserver {
  interface Told {
    /** How big the picture is, before the first of it is drawn. */
    fun size(width: Int, height: Int)

    fun tracks(found: List<MediaStream>)

    fun buffering(waiting: Boolean)

    fun subtitle(line: String)

    fun ended()

    fun failed()

    /** Another app has taken over the sound for good. */
    fun interrupted()
  }

  private val mpv = checkNotNull(MPVLib.create(context)) { "mpv could not start" }
  private val main = Handler(Looper.getMainLooper())
  private var closed = false
  private var surface: Surface? = null
  private var attached = false

  /** Paused at the first picture until its size is known and there is somewhere to draw it. */
  private var sized = false
  private var waitsForPicture = true
  private var wanted = true
  private var held = false

  @Volatile private var loaded = false
  @Volatile private var position = plan.startMs / 1000.0
  @Volatile private var duration = 0.0

  val positionMs
    get() = (position * 1000).toLong()

  val durationMs
    get() = (duration * 1000).toLong()

  private val sound = context.getSystemService(AudioManager::class.java)
  private val focus =
      AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
          .setAudioAttributes(
              AudioAttributes.Builder()
                  .setUsage(AudioAttributes.USAGE_MEDIA)
                  .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                  .build())
          .setOnAudioFocusChangeListener(::focusChanged, main)
          .build()

  init {
    // (its fuller messages hold the addresses it opens, which don't belong in a log)
    mpv.requestLogMessages("no")
    mapOf(
            "profile" to "fast",
            "config" to "no",
            "load-scripts" to "no",
            "ytdl" to "no",
            "input-default-bindings" to "no",
            "vo" to "null",
            "gpu-context" to "android",
            "opengl-es" to "yes",
            // The surface is the picture: the cinema's screen, or the phone's, already has its shape.
            "keepaspect" to "no",
            "hwdec" to "mediacodec-copy",
            // Not MPEG-4 (DivX, Xvid): Android's decoder smears it.
            "hwdec-codecs" to "h264,hevc,vp9,av1",
            "ao" to "audiotrack,opensles",
            "audio-channels" to "stereo",
            "sub-auto" to "no",
            "audio-file-auto" to "no",
            "sub-visibility" to "no", // Drawn by the app, as ExoPlayer's are.
            "osd-level" to "0",
            "cache" to "yes",
            "demuxer-max-bytes" to "96MiB",
            "demuxer-max-back-bytes" to "16MiB",
            "demuxer-readahead-secs" to "30",
            "tls-verify" to "yes",
            "pause" to "yes",
            "start" to "${plan.startMs / 1000.0}",
        )
        .forEach { (name, value) -> mpv.setOptionString(name, value) }
    mpv.init()
    mpv.addObserver(this)
    mpv.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
    mpv.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
    mpv.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
    mpv.observeProperty("dwidth", MPVLib.MpvFormat.MPV_FORMAT_INT64)
    mpv.observeProperty("dheight", MPVLib.MpvFormat.MPV_FORMAT_INT64)
    mpv.observeProperty("sub-text", MPVLib.MpvFormat.MPV_FORMAT_STRING)
    plan.headers.forEach { (name, value) -> command("change-list", "http-header-fields", "append", "$name: $value") }
    // mpv numbers tracks from 1 in file order.
    val audio = plan.part.audio.indexOfFirst { it.id == plan.audio?.id }
    set("aid", if (audio < 0) "auto" else "${audio + 1}")
    val subtitle = plan.part.subtitles.filterNot { it.isExternal }.indexOfFirst { it.id == plan.subtitle?.id }
    set("sid", if (subtitle < 0) "no" else "${subtitle + 1}")
    setBoost(boost)
    sound.requestAudioFocus(focus)
    command("loadfile", plan.url)
  }

  fun setSurface(new: Surface?) {
    if (closed || new === surface) return
    letGo()
    surface = new
    show()
  }

  /** Draws on the surface, once there is one and the picture's size is known. */
  private fun show() {
    val to = surface ?: return
    if (attached || !sized) return
    mpv.attachSurface(to)
    attached = true
    set("vo", "gpu")
    waitsForPicture = false
    pause()
  }

  private fun letGo() {
    if (!attached) return
    set("vo", "null") // (returns once it has stopped drawing)
    mpv.detachSurface()
    attached = false
  }

  fun setPlaying(playing: Boolean) {
    wanted = playing
    if (playing && !held) sound.requestAudioFocus(focus)
    pause()
  }

  private fun pause() = set("pause", if (wanted && !held && !waitsForPicture) "no" else "yes")

  private fun focusChanged(change: Int) {
    if (closed) return
    when (change) {
      AudioManager.AUDIOFOCUS_GAIN -> held = false
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> held = true
      AudioManager.AUDIOFOCUS_LOSS -> {
        held = false
        return told.interrupted()
      }
      else -> return
    }
    pause()
  }

  fun seekTo(positionMs: Long) {
    position = positionMs / 1000.0
    command("seek", "$position", "absolute")
  }

  fun setBoost(boost: VolumeBoost) =
      set("af", if (boost == VolumeBoost.Off) "" else "lavfi=[volume=${boost.decibels}dB,alimiter=limit=0.95:level=false]")

  fun setSpeed(speed: Float) = set("speed", "%.4f".format(java.util.Locale.ROOT, speed))

  fun close() {
    if (closed) return
    letGo()
    closed = true
    surface = null
    sound.abandonAudioFocusRequest(focus)
    mpv.removeObserver(this)
    mpv.destroy()
  }

  private fun set(name: String, value: String) {
    if (!closed) mpv.setPropertyString(name, value)
  }

  private fun command(vararg words: String) {
    if (!closed) mpv.command(arrayOf(*words))
  }

  // ---- From mpv, on a thread of its own ----

  private fun tell(what: () -> Unit) {
    main.post { if (!closed) what() }
  }

  override fun event(eventId: Int) {
    when (eventId) {
      MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
        loaded = true
        tell {
          plan.subtitleUrl?.let { command("sub-add", it, "select") }
          val list = mpv.getPropertyString("track-list")
          told.tracks(MpvTracks.read(list))
          if (!MpvTracks.hasPicture(list)) {
            waitsForPicture = false
            pause()
          }
        }
      }
      MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> tell { told.buffering(false) }
    }
  }

  override fun eventEndFile(reason: Int, error: Int) {
    when (reason) {
      MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF -> tell { if (loaded) told.ended() else told.failed() }
      MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR -> tell { told.failed() }
    }
  }

  override fun eventProperty(property: String, value: Double) {
    when (property) {
      "time-pos" -> position = value
      "duration" -> duration = value
    }
  }

  override fun eventProperty(property: String, value: Boolean) {
    if (property == "paused-for-cache") tell { told.buffering(value) }
  }

  override fun eventProperty(property: String, value: Long) {
    if (property == "dwidth" || property == "dheight") tell {
      // Both have changed by the time either is told: asked for, so a new width
      // never goes with an old height.
      val wide = mpv.getPropertyInt("dwidth") ?: return@tell
      val high = mpv.getPropertyInt("dheight") ?: return@tell
      if (wide <= 0 || high <= 0) return@tell
      told.size(wide, high)
      sized = true
      show()
    }
  }

  override fun eventProperty(property: String, value: String) {
    if (property == "sub-text") tell { told.subtitle(value) }
  }

  override fun eventProperty(property: String) {
    if (property == "sub-text") tell { told.subtitle("") }
  }
}
