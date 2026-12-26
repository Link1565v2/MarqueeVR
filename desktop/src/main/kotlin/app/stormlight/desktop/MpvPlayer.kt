package app.stormlight.desktop

import app.stormlight.AppModel
import app.stormlight.Player
import app.stormlight.VolumeBoost
import app.stormlight.cinema.VideoFormat
import app.stormlight.files.MpvTracks
import app.stormlight.playback.PlaybackPlan
import com.sun.jna.CallbackReference
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.lwjgl.glfw.GLFW.glfwGetProcAddress

/**
 * Plays a [PlaybackPlan] with libmpv. [Player] functions run on the UI thread, and the `render`
 * functions on the graphics thread. [onUi] hands mpv's events to the UI thread.
 */
class MpvPlayer(private val onUi: (() -> Unit) -> Unit) : Player, app.stormlight.scene.VideoSource {
  lateinit var model: AppModel

  private val lib = PcSystem.current.loadMpv()
  private val mpv = checkNotNull(lib.mpv_create()) { "libmpv could not start." }
  private var renderer: Pointer? = null
  private var plan: PlaybackPlan? = null
  private val events: Thread

  /** Counts loads, so that late events from the previous film are ignored. */
  @Volatile private var generation = 0
  @Volatile private var position = 0.0
  @Volatile private var duration = 0.0

  private val _subtitle = MutableStateFlow("")
  /** The current line, for 3D films where mpv can't draw subtitles into the picture. */
  val subtitle: StateFlow<String> = _subtitle

  @Volatile
  var videoWidth = 0
    private set

  @Volatile
  var videoHeight = 0
    private set

  override val positionMs
    get() = (position * 1000).toLong()

  override val durationMs
    get() = (duration * 1000).toLong()

  init {
    mapOf(
            "config" to "no",
            "load-scripts" to "no",
            "ytdl" to "no",
            "input-default-bindings" to "no",
            "vo" to "libmpv",
            "idle" to "yes",
            // A photo stays until something else is shown.
            "image-display-duration" to "inf",
            "hwdec" to "auto-safe",
            "tls-verify" to "yes",
            "sub-auto" to "no",
            "audio-file-auto" to "no",
            "osd-level" to "0",
            "cache" to "yes",
            "demuxer-max-bytes" to "256MiB",
            "demuxer-readahead-secs" to "60",
            "audio-client-name" to "StormLight",
        )
        .forEach { (name, value) -> check(lib.mpv_set_option_string(mpv, name, value), name) }
    // (mpv's own silent output, which keeps time as a real one does)
    if (Silence.on) check(lib.mpv_set_option_string(mpv, "ao", "null"), "ao")
    check(lib.mpv_initialize(mpv), "start")
    lib.mpv_request_log_messages(mpv, "warn")
    observe("time-pos", LibMpv.FORMAT_DOUBLE)
    observe("duration", LibMpv.FORMAT_DOUBLE)
    observe("paused-for-cache", LibMpv.FORMAT_FLAG)
    observe("dwidth", LibMpv.FORMAT_INT64)
    observe("dheight", LibMpv.FORMAT_INT64)
    observe("sub-text", LibMpv.FORMAT_STRING)
    events = thread(name = "mpv events", isDaemon = true) { eventLoop() }
  }

  // ---- Player ----

  override fun load(plan: PlaybackPlan) {
    this.plan = plan
    generation++
    reset()
    command("change-list", "http-header-fields", "clr", "")
    plan.headers.forEach { (name, value) ->
      command("change-list", "http-header-fields", "append", "$name: $value")
    }
    set("start", "${plan.startMs / 1000.0}")
    // mpv numbers tracks from 1 in file order. A converted stream only has the wanted ones.
    val audio = plan.part.audio.indexOfFirst { it.id == plan.audio?.id }
    set("aid", if (plan.isHls || audio < 0) "auto" else "${audio + 1}")
    val inFile = plan.part.subtitles.filterNot { it.isExternal }
    val subtitle = inFile.indexOfFirst { it.id == plan.subtitle?.id }
    set("sid", if (plan.isHls || subtitle < 0) "no" else "${subtitle + 1}")
    // Phone videos (clips) often carry an edit list that starts between key frames, which
    // decodes as green blocks; skipping the edit list starts them on a whole frame instead.
    set("demuxer-lavf-o", if (plan.item.type == "clip") "ignore_editlist=1" else "")
    // (a moving GIF goes round and round)
    set("loop-file", if (photo) "inf" else "no")
    set("pause", "no")
    command("loadfile", plan.url)
  }

  private val photo
    get() = plan?.item?.type == "photo"

  /**
   * A photo's size on the screen: cameras take far bigger ones than any headset can show, and every
   * bit of them would be kept in the graphics card's memory. Those that go all round need more.
   */
  private fun fit(width: Int, height: Int): Pair<Int, Int> {
    val most = if (width == height * 2) 8192 else 4096
    val longest = maxOf(width, height)
    if (!photo || longest <= most) return width to height
    return (width.toLong() * most / longest).toInt().coerceAtLeast(1) to (height.toLong() * most / longest).toInt().coerceAtLeast(1)
  }

  private fun tellSize(width: Int, height: Int) = fit(width, height).let { (w, h) -> model.onVideoSize(w, h) }

  override fun setPlaying(playing: Boolean) = set("pause", if (playing) "no" else "yes")

  override fun seekTo(positionMs: Long) {
    position = positionMs / 1000.0
    command("seek", "${positionMs / 1000.0}", "absolute")
  }

  override fun setBoost(boost: VolumeBoost) =
      set(
          "af",
          if (boost == VolumeBoost.Off) ""
          else "lavfi=[volume=${boost.decibels}dB,alimiter=limit=0.95:level=false]",
      )

  override fun setSpeed(speed: Float) = set("speed", "%.4f".format(java.util.Locale.ROOT, speed))

  override fun stop() {
    generation++
    plan = null
    reset()
    command("stop")
  }

  /** Flat 2D films get mpv's own subtitles, with full styling. 3D needs one line per eye. */
  fun setSubtitleStyle(format: VideoFormat, scale: Float) {
    set("sub-visibility", if (format == VideoFormat()) "yes" else "no")
    set("sub-scale", "$scale")
  }

  private fun reset() {
    position = 0.0
    duration = 0.0
    videoWidth = 0
    videoHeight = 0
    _subtitle.value = ""
  }

  // ---- Rendering ----

  private val getProcAddress =
      object : LibMpv.GetProcAddress {
        override fun invoke(context: Pointer?, name: String): Pointer? =
            glfwGetProcAddress(name).takeIf { it != 0L }?.let(::Pointer)
      }

  fun createRenderer() {
    val init = Memory(16)
    init.setPointer(0, CallbackReference.getFunctionPointer(getProcAddress))
    init.setPointer(8, null)
    val type = Memory(8).apply { setString(0, "opengl") }
    val result = PointerByReference()
    val params = LibMpv.renderParams(LibMpv.RENDER_API_TYPE to type, LibMpv.RENDER_GL_INIT to init)
    check(lib.mpv_render_context_create(result, mpv, params), "create the video output")
    renderer = result.value
  }

  private val fbo = Memory(16)
  private val noWait = Memory(4).apply { setInt(0, 0) }
  private val frameParams =
      LibMpv.renderParams(
          LibMpv.RENDER_GL_FBO to fbo,
          LibMpv.RENDER_BLOCK_FOR_TARGET_TIME to noWait,
      )

  /** True when a new picture is due. */
  override fun hasNewFrame(): Boolean =
      renderer?.let { lib.mpv_render_context_update(it) and LibMpv.UPDATE_FRAME != 0L } ?: false

  override fun render(framebuffer: Int, width: Int, height: Int, format: Int) {
    fbo.setInt(0, framebuffer)
    fbo.setInt(4, width)
    fbo.setInt(8, height)
    fbo.setInt(12, format)
    renderer?.let { lib.mpv_render_context_render(it, frameParams) }
  }

  /** Call on the graphics thread, last. */
  fun close() {
    closed = true
    renderer?.let(lib::mpv_render_context_free)
    renderer = null
    closing = true
    lib.mpv_wakeup(mpv)
    events.join(2_000)
    lib.mpv_terminate_destroy(mpv)
  }

  @Volatile private var closing = false

  /**
   * Set as closing starts. After it, set, get and command do nothing: a call from another thread
   * that arrives late (a sound device changing, the UI's last word) must not reach an mpv that has
   * been destroyed.
   */
  @Volatile private var closed = false

  // ---- Events ----

  private fun eventLoop() {
    var current = 0
    var loaded = false
    while (!closing) {
      val event = lib.mpv_wait_event(mpv, 1.0)
      val data = event.getPointer(16)
      when (event.getInt(0)) {
        LibMpv.EVENT_SHUTDOWN -> return
        LibMpv.EVENT_LOG_MESSAGE -> log(data)
        LibMpv.EVENT_START_FILE -> {
          current = generation
          loaded = false
          tell(current) { model.onBuffering(true) }
        }
        LibMpv.EVENT_FILE_LOADED -> {
          loaded = true
          tell(current) {
            plan?.subtitleUrl?.let { command("sub-add", it, "select") }
            if (plan?.item?.ratingKey?.startsWith(AppModel.OUTSIDE) == true) model.onTracks(MpvTracks.read(get("track-list")))
          }
        }
        LibMpv.EVENT_PLAYBACK_RESTART ->
            tell(current) {
              // Two photos of one size in a row: mpv sees no change to report.
              if (photo) tellSize(get("dwidth")?.toIntOrNull() ?: 0, get("dheight")?.toIntOrNull() ?: 0)
              model.onBuffering(false)
            }
        LibMpv.EVENT_END_FILE -> {
          val reason = data.getInt(0)
          val error = data.getInt(4)
          if (reason == LibMpv.END_EOF && loaded) tell(current) { model.onEnded() }
          else if (reason == LibMpv.END_EOF || reason == LibMpv.END_ERROR) {
            val detail = lib.mpv_error_string(error)
            tell(current) { model.onPlayerError("Playback stopped ($detail).") }
          }
        }
        LibMpv.EVENT_PROPERTY_CHANGE -> property(data, current)
      }
    }
  }

  /** Runs [action] unless the film has changed since. File 0 means nothing was loaded yet. */
  private fun tell(file: Int, action: () -> Unit) {
    if (file != 0) onUi { if (file == generation) action() }
  }

  private fun property(data: Pointer, file: Int) {
    val name = data.getPointer(0).getString(0)
    val value = data.getPointer(16)?.takeIf { data.getInt(8) != 0 }
    when (name) {
      "time-pos" -> value?.let { position = it.getDouble(0) }
      "duration" -> value?.let { duration = it.getDouble(0) }
      "paused-for-cache" -> {
        val waiting = value?.getInt(0) == 1
        tell(file) { model.onBuffering(waiting) }
      }
      "dwidth" -> value?.let { videoWidth = it.getLong(0).toInt() }
      "dheight" -> {
        value?.let { videoHeight = it.getLong(0).toInt() }
        val width = videoWidth
        val height = videoHeight
        if (value != null) tell(file) { tellSize(width, height) }
      }
      "sub-text" -> _subtitle.value = value?.getPointer(0)?.getString(0, "UTF-8").orEmpty()
    }
  }

  private fun log(data: Pointer) {
    val source = data.getPointer(0).getString(0)
    val text = data.getPointer(16).getString(0, "UTF-8").trim()
    System.err.println("mpv/$source: $text")
  }

  // ---- Helpers ----

  private fun observe(name: String, format: Int) =
      check(lib.mpv_observe_property(mpv, 0, name, format), name)

  private fun set(name: String, value: String) {
    if (closed) return
    lib.mpv_set_property_string(mpv, name, value)
  }

  /**
   * Plays through the sound device named [description] (as the system names it, the same names
   * [DesktopSound] lists), or the system's default for null or one mpv doesn't list.
   */
  fun setAudioDevice(description: String?) {
    if (closed || Silence.on) return
    val list = get("audio-device-list")?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() }
    val device =
        (list as? kotlinx.serialization.json.JsonArray)?.firstNotNullOfOrNull { entry ->
          val o = entry as? kotlinx.serialization.json.JsonObject ?: return@firstNotNullOfOrNull null
          val text = (o["description"] as? kotlinx.serialization.json.JsonPrimitive)?.content
          (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { description != null && text == description }
        }
    set("audio-device", device ?: "auto")
    println("Sound: ${description ?: PcSystem.current.defaultSound} -> ${device ?: "auto"}")
  }

  fun get(name: String): String? =
      if (closed) null
      else
          lib.mpv_get_property_string(mpv, name)?.let { text ->
            text.getString(0, "UTF-8").also { lib.mpv_free(text) }
          }

  private fun command(vararg args: String) {
    if (closed) return
    val result = lib.mpv_command(mpv, arrayOf(*args, null))
    if (result < 0) System.err.println("mpv: ${args[0]}: ${lib.mpv_error_string(result)}")
  }

  private fun check(result: Int, what: String) =
      check(result >= 0) { "libmpv: $what: ${lib.mpv_error_string(result)}" }
}
