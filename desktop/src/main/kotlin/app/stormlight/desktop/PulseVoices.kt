package app.stormlight.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

/**
 * Speakers and microphones on Linux, by the names the desktop shows. PulseAudio's own library reaches both sound
 * systems desktops have, PulseAudio and PipeWire. Without either, Java's sound uses ALSA's default device.
 */
@Suppress("FunctionName")
internal object PulseVoices : PcSystem.VoiceDevices {
  private interface Simple : Library {
    fun pa_simple_new(
        server: String?, name: String, direction: Int, device: String?, stream: String,
        sample: Pointer, map: Pointer?, buffer: Pointer?, error: IntByReference,
    ): Pointer?

    fun pa_simple_write(line: Pointer, data: ByteArray, bytes: Long, error: IntByReference): Int

    fun pa_simple_read(line: Pointer, data: Pointer, bytes: Long, error: IntByReference): Int

    fun pa_simple_free(line: Pointer)
  }

  private interface Listing : Callback {
    fun invoke(context: Pointer?, info: Pointer?, end: Int, data: Pointer?)
  }

  private interface Pulse : Library {
    fun pa_mainloop_new(): Pointer?

    fun pa_mainloop_free(loop: Pointer)

    fun pa_mainloop_get_api(loop: Pointer): Pointer

    fun pa_mainloop_iterate(loop: Pointer, block: Int, result: Pointer?): Int

    fun pa_context_new(api: Pointer, name: String): Pointer?

    fun pa_context_connect(context: Pointer, server: String?, flags: Int, spawn: Pointer?): Int

    fun pa_context_get_state(context: Pointer): Int

    fun pa_context_disconnect(context: Pointer)

    fun pa_context_unref(context: Pointer)

    fun pa_context_get_sink_info_list(context: Pointer, listing: Listing, data: Pointer?): Pointer?

    fun pa_context_get_source_info_list(context: Pointer, listing: Listing, data: Pointer?): Pointer?

    fun pa_operation_get_state(operation: Pointer): Int

    fun pa_operation_unref(operation: Pointer)
  }

  private val UTF8 = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
  private val pulse by lazy { runCatching { Native.load("libpulse.so.0", Pulse::class.java, UTF8) }.getOrNull() }
  private val simple by lazy { runCatching { Native.load("libpulse-simple.so.0", Simple::class.java, UTF8) }.getOrNull() }

  private class Device(val id: String, val name: String)

  /** Everything plugged in, or null where there is no such sound system. */
  private fun list(microphones: Boolean): List<Device>? {
    val lib = pulse ?: return null
    val loop = lib.pa_mainloop_new() ?: return null
    val until = System.nanoTime() + 2_000_000_000
    fun turn(): Boolean {
      if (System.nanoTime() > until || lib.pa_mainloop_iterate(loop, 0, null) < 0) return false
      Thread.sleep(2)
      return true
    }
    var context: Pointer? = null
    try {
      context = lib.pa_context_new(lib.pa_mainloop_get_api(loop), "StormLight") ?: return null
      if (lib.pa_context_connect(context, null, NO_AUTOSPAWN, null) < 0) return null
      while (lib.pa_context_get_state(context) != READY) {
        if (lib.pa_context_get_state(context) >= FAILED || !turn()) return null
      }
      val found = ArrayList<Device>()
      val listing =
          object : Listing {
            override fun invoke(context: Pointer?, info: Pointer?, end: Int, data: Pointer?) {
              // Both kinds begin with the name (text), a number, and the description (text).
              if (end != 0 || info == null) return
              val id = info.getPointer(0)?.getString(0, "UTF-8") ?: return
              val name = info.getPointer(16)?.getString(0, "UTF-8") ?: id
              // (every speaker is also a "microphone" that hears what it plays)
              if (!microphones || !id.endsWith(".monitor")) found += Device(id, name)
            }
          }
      val asked =
          (if (microphones) lib.pa_context_get_source_info_list(context, listing, null) else lib.pa_context_get_sink_info_list(context, listing, null))
              ?: return null
      while (lib.pa_operation_get_state(asked) == RUNNING) if (!turn()) break
      lib.pa_operation_unref(asked)
      // The library may still hold the listing until the context goes, below.
      lib.pa_context_disconnect(context)
      java.lang.ref.Reference.reachabilityFence(listing)
      return found
    } finally {
      context?.let(lib::pa_context_unref)
      lib.pa_mainloop_free(loop)
    }
  }

  override fun speakers() = list(microphones = false)?.map { it.name }.orEmpty()

  override fun microphones() = list(microphones = true)?.map { it.name }.orEmpty()

  private fun open(name: String?, microphone: Boolean, rate: Int, channels: Int, buffer: Int): Pointer? {
    val lib = simple ?: return null
    // (a device by this name that isn't there now: the system's own choice)
    val device = name?.let { wanted -> list(microphone)?.firstOrNull { it.name == wanted }?.id }
    val sample = Memory(12).apply {
      clear()
      setInt(0, S16LE)
      setInt(4, rate)
      setByte(8, channels.toByte())
    }
    // Most, wanted, before starting, least asked for, and how much a microphone hands over at a time. -1: as usual.
    val sizes = Memory(20).apply {
      for (i in 0 until 5) setInt(i * 4L, -1)
      if (microphone) setInt(16, buffer) else setInt(4, buffer * 4)
    }
    return lib.pa_simple_new(null, "StormLight", if (microphone) RECORD else PLAYBACK, device, "Watch together", sample, null, sizes, IntByReference())
  }

  override fun speaker(name: String?, rate: Int, buffer: Int): PcSystem.VoiceOut? {
    val line = open(name, false, rate, 2, buffer) ?: return JavaVoices.speaker(null, rate, buffer)
    val lib = simple!!
    return object : PcSystem.VoiceOut {
      override fun write(bytes: ByteArray) {
        val error = IntByReference()
        if (lib.pa_simple_write(line, bytes, bytes.size.toLong(), error) < 0) throw java.io.IOException("sound error ${error.value}")
      }

      override fun close() = lib.pa_simple_free(line)
    }
  }

  override fun microphone(name: String?, rate: Int, buffer: Int): PcSystem.VoiceIn? {
    val line = open(name, true, rate, 1, buffer) ?: return JavaVoices.microphone(null, rate, buffer)
    val lib = simple!!
    val heard = Memory(buffer.toLong())
    return object : PcSystem.VoiceIn {
      override fun read(bytes: ByteArray, at: Int): Int {
        val count = minOf(bytes.size - at, buffer)
        if (lib.pa_simple_read(line, heard, count.toLong(), IntByReference()) < 0) return -1
        heard.read(0, bytes, at, count)
        return count
      }

      override fun close() = lib.pa_simple_free(line)
    }
  }

  private const val NO_AUTOSPAWN = 1
  private const val READY = 4
  private const val FAILED = 5
  private const val RUNNING = 0
  private const val PLAYBACK = 1
  private const val RECORD = 2
  private const val S16LE = 3
}
