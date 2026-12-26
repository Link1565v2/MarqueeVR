package app.stormlight.desktop

import app.stormlight.files.LocalRoot
import app.stormlight.update.UpdateInstaller
import app.stormlight.update.UpdateKind
import java.io.File
import org.lwjgl.system.MemoryStack

/**
 * What StormLight asks of the computer's own system, once for Windows ([WindowsSystem]) and once for Linux
 * ([LinuxSystem]). Everything else in the PC version is the same on both.
 */
interface PcSystem {
  /** As Plex lists the device. */
  val name: String

  /** Whose the usual speaker and microphone are, as the Sound page says it. */
  val defaultSound: String

  /** The tray's switch for [startup]. */
  val startupLabel: String

  /** Where settings go when the launcher didn't say. */
  val settingsFolder: File

  /** Before anything else in the program: where libraries unpack to, and the like. */
  fun prepare(options: Options) {}

  /** Before the window system starts. */
  fun prepareWindow() {}

  /** Keeps the settings file from being read by others. How well is up to the system. */
  fun vault(options: Options): Vault

  /** The folders and drives Files offers. */
  fun places(): List<LocalRoot>

  fun loadMpv(): LibMpv

  /** What Chromium needs told here to start at all. */
  val chromiumSwitches: List<String>
    get() = emptyList()

  val voices: VoiceDevices
  val vr: VrWindow
  val startup: Startup
  val steam: Steam

  /** Whether a program by this name (without ".exe") is running. */
  fun isRunning(program: String): Boolean

  val updateKind: UpdateKind

  fun updater(options: Options, quit: () -> Unit): UpdateInstaller

  /** Hides what the settings file says. Throws a RuntimeException for a file that isn't this user's. */
  interface Vault {
    fun lock(plain: ByteArray): ByteArray

    fun unlock(locked: ByteArray): ByteArray
  }

  /** Starting with the computer: the tray alone, without the cinema. */
  interface Startup {
    val on: Boolean

    fun set(on: Boolean)
  }

  interface Steam {
    /** Steam's own folder, or null without Steam. */
    fun folder(): File?

    /** Has Steam open an address of its own ("steam://..."). */
    fun open(address: String): Boolean
  }

  /** How the VR software is given the window's OpenGL. */
  interface VrWindow {
    /** Before each look for a headset: makes sure there is VR software to ask, where the system leaves that to the user. */
    fun chooseRuntime() {}

    /** The structure for xrCreateSession, in [stack]. */
    fun binding(stack: MemoryStack, window: Long): Long

    /** After a call to the VR software that may have let go of the window's OpenGL: takes it back. */
    fun keep(window: Long) {}
  }

  /** The devices voices in a room go through. */
  interface VoiceDevices {
    fun speakers(): List<String>

    fun microphones(): List<String>

    /** 16-bit stereo at [rate], or null if it can't be opened. A null [name] is the system's own choice. */
    fun speaker(name: String?, rate: Int, buffer: Int): VoiceOut?

    /** 16-bit mono at [rate]. */
    fun microphone(name: String?, rate: Int, buffer: Int): VoiceIn?
  }

  interface VoiceOut : AutoCloseable {
    fun write(bytes: ByteArray)
  }

  interface VoiceIn : AutoCloseable {
    /** Reads into [bytes] from [at]. 0 or less when the microphone is gone. */
    fun read(bytes: ByteArray, at: Int): Int
  }

  companion object {
    val current: PcSystem by lazy { if (System.getProperty("os.name").startsWith("Windows")) WindowsSystem else LinuxSystem }
  }
}

/** Java's own sound, which takes a device by name: all there is to it on Windows, and the last resort on Linux. */
internal object JavaVoices : PcSystem.VoiceDevices {
  private fun mixers() = javax.sound.sampled.AudioSystem.getMixerInfo().filter { it.description.startsWith("Direct Audio Device") }

  override fun speakers() = mixers().filter { it.description.endsWith("Playback") && it.name != "Primary Sound Driver" }.map { it.name }

  override fun microphones() = mixers().filter { it.description.endsWith("Capture") && it.name != "Primary Sound Capture Driver" }.map { it.name }

  private fun mixer(name: String?, kind: String) =
      name?.let { javax.sound.sampled.AudioSystem.getMixerInfo().find { it.name == name && it.description.endsWith(kind) } }

  override fun speaker(name: String?, rate: Int, buffer: Int): PcSystem.VoiceOut? {
    val format = javax.sound.sampled.AudioFormat(rate.toFloat(), 16, 2, true, false)
    val info = mixer(name, "Playback")
    val line =
        runCatching { if (info != null) javax.sound.sampled.AudioSystem.getSourceDataLine(format, info) else javax.sound.sampled.AudioSystem.getSourceDataLine(format) }
            .getOrNull() ?: return null
    try {
      line.open(format, buffer * 4)
      line.start()
    } catch (_: Exception) {
      line.close()
      return null
    }
    return object : PcSystem.VoiceOut {
      override fun write(bytes: ByteArray) {
        line.write(bytes, 0, bytes.size)
      }

      override fun close() = line.close()
    }
  }

  override fun microphone(name: String?, rate: Int, buffer: Int): PcSystem.VoiceIn? {
    val format = javax.sound.sampled.AudioFormat(rate.toFloat(), 16, 1, true, false)
    val info = mixer(name, "Capture")
    val line =
        runCatching { if (info != null) javax.sound.sampled.AudioSystem.getTargetDataLine(format, info) else javax.sound.sampled.AudioSystem.getTargetDataLine(format) }
            .getOrNull() ?: return null
    try {
      line.open(format, buffer * 8)
      line.start()
    } catch (_: Exception) {
      line.close()
      return null
    }
    return object : PcSystem.VoiceIn {
      override fun read(bytes: ByteArray, at: Int) = line.read(bytes, at, bytes.size - at)

      override fun close() = line.close()
    }
  }
}
