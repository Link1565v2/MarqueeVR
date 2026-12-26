// Copied from the Meta version (quest/), which another change will share instead.
package app.stormlight.xr

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import app.stormlight.party.Together
import app.stormlight.party.Voice
import kotlin.concurrent.thread

/**
 * The microphone and the other people's voices. The microphone only runs while the viewer is in a
 * room with it switched on.
 */
class VoiceIo(
    private val together: Together,
    /** Called, from the microphone's thread, when it stops by itself or can't be started. */
    private val onMicFailed: () -> Unit = {},
) {
  @Volatile private var listening = false
  @Volatile private var talking = false
  private var speaker: Thread? = null
  private var microphone: Thread? = null

  @Synchronized
  fun set(listening: Boolean, talking: Boolean) {
    this.listening = listening
    this.talking = talking
    if (listening && speaker?.isAlive != true) speaker = thread(name = "StormLight voices") { play() }
    if (talking && microphone?.isAlive != true) microphone = thread(name = "StormLight microphone") { record() }
  }

  private fun play() {
    val frame = ShortArray(Voice.FRAME * 2)
    var track = speakerTrack() ?: return
    try {
      while (listening) {
        if (!together.speaker(frame)) frame.fill(0)
        // Blocks until there's room, which keeps time.
        val wrote = track.write(frame, 0, frame.size)
        if (wrote == AudioTrack.ERROR_DEAD_OBJECT) {
          // The sound system restarted, or the sound goes somewhere else now: a new track carries on.
          release(track)
          Thread.sleep(200)
          track = speakerTrack() ?: return
        } else if (wrote < 0) {
          // Anything else would fail again at once, for ever, without waiting.
          return
        }
      }
    } catch (_: Exception) {
      // Nothing more is heard until the room's state next changes, which starts this again.
    } finally {
      release(track)
    }
  }

  private fun release(track: AudioTrack) {
    try {
      track.release()
    } catch (_: Exception) {}
  }

  /** A playing track for the voices, or null if the sound system won't give one. */
  private fun speakerTrack(): AudioTrack? {
    val track =
        try {
          buildTrack()
        } catch (_: Exception) {
          return null
        }
    try {
      track.play()
    } catch (_: Exception) {
      release(track)
      return null
    }
    return track
  }

  private fun buildTrack(): AudioTrack {
    val size = AudioTrack.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
    return AudioTrack.Builder()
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
  }

  private fun record() {
    // Switched off and straight back on, before this thread had finished, starts over here.
    while (talking) {
      val stopped =
          try {
            capture()
          } catch (_: Exception) {
            false
          }
      if (!stopped) {
        // Still wanted, so it stopped by itself: the caller hears, and the menu needn't say "on".
        if (talking) onMicFailed()
        return
      }
    }
  }

  /** Sends the microphone until it is switched off, which returns true. False if it failed. */
  @SuppressLint("MissingPermission") // Only started once the permission is granted.
  private fun capture(): Boolean {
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
          return false
        }
    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
      recorder.release()
      return false
    }
    // The film comes out of the headset's speakers, close to the microphone.
    var echo: AcousticEchoCanceler? = null
    var noise: NoiseSuppressor? = null
    val frame = ShortArray(Voice.FRAME)
    try {
      // Both are extras: the microphone works without them where they can't be had.
      try {
        echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId) else null
        noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId) else null
        echo?.enabled = true
        noise?.enabled = true
      } catch (_: Exception) {}
      recorder.startRecording()
      while (talking) {
        var got = 0
        while (got < frame.size && talking) {
          val n = recorder.read(frame, got, frame.size - got)
          if (n <= 0) return false
          got += n
        }
        together.microphone(frame)
      }
      return true
    } finally {
      // Stopping a recorder that never started throws, and so may the rest once the sound system has gone.
      try {
        recorder.stop()
      } catch (_: Exception) {}
      try {
        recorder.release()
        echo?.release()
        noise?.release()
      } catch (_: Exception) {}
    }
  }
}
