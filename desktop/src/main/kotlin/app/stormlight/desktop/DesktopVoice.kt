package app.stormlight.desktop

import app.stormlight.party.Together
import app.stormlight.party.Voice
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread

/**
 * The microphone and the other people's voices, through the devices [DesktopSound] picks (null:
 * Windows' default). A change of device reopens the line.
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

  private fun mixer(name: String?, kind: String): Mixer.Info? =
      name?.let { AudioSystem.getMixerInfo().find { it.name == name && it.description.endsWith(kind) } }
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
    val format = AudioFormat(Voice.RATE.toFloat(), 16, 2, true, false)
    val info = mixer(device, "Playback")
    val line =
        runCatching { (if (info != null) AudioSystem.getSourceDataLine(format, info) else AudioSystem.getSourceDataLine(format)) as SourceDataLine }
            .getOrNull() ?: return
    val frame = ShortArray(Voice.FRAME * 2)
    val bytes = ByteArray(frame.size * 2)
    try {
      line.open(format, bytes.size * 4)
      line.start()
      while (listening && device == speakerDevice) {
        if (!together.speaker(frame)) frame.fill(0)
        for (i in frame.indices) {
          bytes[2 * i] = frame[i].toByte()
          bytes[2 * i + 1] = (frame[i].toInt() shr 8).toByte()
        }
        line.write(bytes, 0, bytes.size)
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
    val format = AudioFormat(Voice.RATE.toFloat(), 16, 1, true, false)
    val info = mixer(device, "Capture")
    val line =
        runCatching { (if (info != null) AudioSystem.getTargetDataLine(format, info) else AudioSystem.getTargetDataLine(format)) as TargetDataLine }
            .getOrNull() ?: return
    val bytes = ByteArray(Voice.FRAME * 2)
    val frame = ShortArray(Voice.FRAME)
    try {
      line.open(format, bytes.size * 8)
      line.start()
      while (talking && device == microphoneDevice) {
        var got = 0
        while (got < bytes.size && talking && device == microphoneDevice) {
          val n = line.read(bytes, got, bytes.size - got)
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
