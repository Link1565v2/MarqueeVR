package app.stormlight.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File

/** The parts of libmpv's C interface this app uses. */
@Suppress("FunctionName")
interface LibMpv : Library {
  fun mpv_create(): Pointer?

  fun mpv_initialize(mpv: Pointer): Int

  fun mpv_set_option_string(mpv: Pointer, name: String, value: String): Int

  fun mpv_set_property_string(mpv: Pointer, name: String, value: String): Int

  fun mpv_get_property_string(mpv: Pointer, name: String): Pointer?

  fun mpv_free(data: Pointer)

  fun mpv_command(mpv: Pointer, args: Array<String?>): Int

  fun mpv_observe_property(mpv: Pointer, id: Long, name: String, format: Int): Int

  fun mpv_request_log_messages(mpv: Pointer, level: String): Int

  fun mpv_wait_event(mpv: Pointer, timeout: Double): Pointer

  fun mpv_wakeup(mpv: Pointer)

  fun mpv_error_string(error: Int): String

  fun mpv_terminate_destroy(mpv: Pointer)

  fun mpv_render_context_create(result: PointerByReference, mpv: Pointer, params: Pointer): Int

  fun mpv_render_context_update(context: Pointer): Long

  fun mpv_render_context_render(context: Pointer, params: Pointer): Int

  fun mpv_render_context_free(context: Pointer)

  interface GetProcAddress : Callback {
    fun invoke(context: Pointer?, name: String): Pointer?
  }

  companion object {
    const val EVENT_SHUTDOWN = 1
    const val EVENT_LOG_MESSAGE = 2
    const val EVENT_START_FILE = 6
    const val EVENT_END_FILE = 7
    const val EVENT_FILE_LOADED = 8
    const val EVENT_PLAYBACK_RESTART = 21
    const val EVENT_PROPERTY_CHANGE = 22

    const val END_EOF = 0
    const val END_ERROR = 4

    const val FORMAT_STRING = 1
    const val FORMAT_FLAG = 3
    const val FORMAT_INT64 = 4
    const val FORMAT_DOUBLE = 5

    const val RENDER_API_TYPE = 1
    const val RENDER_GL_INIT = 2
    const val RENDER_GL_FBO = 3
    const val RENDER_BLOCK_FOR_TARGET_TIME = 12
    const val UPDATE_FRAME = 1L

    fun load(): LibMpv {
      val folder = File(System.getProperty("stormlight.native") ?: "native")
      val file = File(folder, "libmpv-2.dll")
      check(file.exists()) { "libmpv-2.dll is missing from ${folder.absolutePath}. See the README." }
      return Native.load(
          file.absolutePath,
          LibMpv::class.java,
          mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
      )
    }

    /** A C array of mpv_render_param, ending with an empty entry. */
    fun renderParams(vararg params: Pair<Int, Pointer>): Memory =
        Memory((params.size + 1) * 16L).apply {
          clear()
          params.forEachIndexed { i, (type, data) ->
            setInt(i * 16L, type)
            setPointer(i * 16L + 8, data)
          }
        }
  }
}
