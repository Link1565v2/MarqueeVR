package app.marqueevr.quest

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import app.marqueevr.party.Together
import app.marqueevr.party.Voice
import kotlin.concurrent.thread

/**
 * The microphone and the other people's voices. The microphone only runs while the viewer is in a
 * room with it switched on.
 */
class VoiceIo(private val together: Together) {
  @Volatile private var listening = false
  @Volatile private var talking = false
  private var speaker: Thread? = null
  private var microphone: Thread? = null

  @Synchronized
  fun set(listening: Boolean, talking: Boolean) {
    this.listening = listening
    this.talking = talking
    if (listening && speaker?.isAlive != true) speaker = thread(name = "Marquee voices") { play() }
    if (talking && microphone?.isAlive != true) microphone = thread(name = "Marquee microphone") { record() }
  }

  private fun play() {
    val size = AudioTrack.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
    val track =
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(Voice.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(size, Voice.FRAME * 4 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    val frame = ShortArray(Voice.FRAME * 2)
    try {
      track.play()
      while (listening) {
        if (!together.speaker(frame)) frame.fill(0)
        // Blocks until there's room, which keeps time.
        track.write(frame, 0, frame.size)
      }
    } finally {
      track.release()
    }
  }

  @SuppressLint("MissingPermission") // Only started once the permission is granted.
  private fun record() {
    val size = AudioRecord.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val recorder =
        try {
          AudioRecord(
              MediaRecorder.AudioSource.VOICE_COMMUNICATION,
              Voice.RATE,
              AudioFormat.CHANNEL_IN_MONO,
              AudioFormat.ENCODING_PCM_16BIT,
              maxOf(size, Voice.FRAME * 2 * 8),
          )
        } catch (_: Exception) {
          return
        }
    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
      recorder.release()
      return
    }
    // The film comes out of the headset's speakers, close to the microphone.
    val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId) else null
    val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId) else null
    echo?.enabled = true
    noise?.enabled = true
    val frame = ShortArray(Voice.FRAME)
    try {
      recorder.startRecording()
      while (talking) {
        var got = 0
        while (got < frame.size && talking) {
          val n = recorder.read(frame, got, frame.size - got)
          if (n <= 0) return
          got += n
        }
        together.microphone(frame)
      }
    } finally {
      recorder.stop()
      recorder.release()
      echo?.release()
      noise?.release()
    }
  }
}
