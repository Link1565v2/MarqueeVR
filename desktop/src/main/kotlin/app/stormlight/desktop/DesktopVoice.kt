package app.stormlight.desktop

import app.stormlight.party.Together
import app.stormlight.party.Voice
import kotlin.concurrent.thread

/**
 * The microphone and the other people's voices, through the devices [DesktopSound] picks (null:
 * the system's default). A change of device reopens the line.
 */
class DesktopVoice(private val together: Together) {
  @Volatile private var listening = false
  @Volatile private var talking = false
  @Volatile private var speakerDevice: String? = null
  @Volatile private var microphoneDevice: String? = null

  fun devices(speaker: String?, microphone: String?) {
    speakerDevice = speaker
    microphoneDevice = microphone
  }

  private var speaker: Thread? = null
  private var microphone: Thread? = null

  @Synchronized
  fun set(listening: Boolean, talking: Boolean) {
    this.listening = listening
    this.talking = talking
    if (listening && speaker?.isAlive != true) speaker = thread(name = "voices", isDaemon = true) { play() }
    if (talking && microphone?.isAlive != true) microphone = thread(name = "microphone", isDaemon = true) { record() }
  }

  private fun play() {
    while (listening) {
      val device = speakerDevice
      playOn(device)
      if (listening && device == speakerDevice) Thread.sleep(1000) // It failed: try again shortly.
    }
  }

  private fun playOn(device: String?) {
    val frame = ShortArray(Voice.FRAME * 2)
    val bytes = ByteArray(frame.size * 2)
    val line = PcSystem.current.voices.speaker(device, Voice.RATE, bytes.size) ?: return
    try {
      while (listening && device == speakerDevice) {
        if (!together.speaker(frame) || Silence.on) frame.fill(0)
        for (i in frame.indices) {
          bytes[2 * i] = frame[i].toByte()
          bytes[2 * i + 1] = (frame[i].toInt() shr 8).toByte()
        }
        line.write(bytes)
      }
    } catch (_: Exception) {
    } finally {
      line.close()
    }
  }

  private fun record() {
    while (talking) {
      val device = microphoneDevice
      recordOn(device)
      if (talking && device == microphoneDevice) Thread.sleep(1000) // It failed: try again shortly.
    }
  }

  private fun recordOn(device: String?) {
    val bytes = ByteArray(Voice.FRAME * 2)
    val frame = ShortArray(Voice.FRAME)
    val line = PcSystem.current.voices.microphone(device, Voice.RATE, bytes.size) ?: return
    try {
      while (talking && device == microphoneDevice) {
        var got = 0
        while (got < bytes.size && talking && device == microphoneDevice) {
          val n = line.read(bytes, got)
          if (n <= 0) return
          got += n
        }
        for (i in frame.indices) frame[i] = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort()
        together.microphone(frame)
      }
    } catch (_: Exception) {
    } finally {
      line.close()
    }
  }
}
