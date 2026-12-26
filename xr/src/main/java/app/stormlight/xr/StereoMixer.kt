// Copied from the Meta version (quest/), which another change will share instead.
package app.stormlight.xr

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/**
 * Mixes surround sound down to the headset's two speakers and makes it louder. The headset's own
 * mixer leaves voices in surround films very quiet. Peaks are turned down so they don't distort.
 */
@OptIn(UnstableApi::class)
class StereoMixer : BaseAudioProcessor() {
  @Volatile private var wanted = 1f
  private var gain = 1f
  private var limit = 1f
  private var recover = 0f
  private var left = FloatArray(0)
  private var right = FloatArray(0)

  fun setBoost(decibels: Int) {
    wanted = 10f.pow(decibels / 20f)
  }

  override fun onConfigure(input: AudioFormat): AudioFormat {
    if (input.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(input)
    return AudioFormat(input.sampleRate, 2, C.ENCODING_PCM_16BIT)
  }

  override fun onFlush() {
    val channels = inputAudioFormat.channelCount
    if (channels <= 0) return
    left = mix(channels, 0)
    right = mix(channels, 1)
    gain = wanted
    limit = 1f
    recover = 1 - exp(-1f / (0.25f * inputAudioFormat.sampleRate))
  }

  /** How much of each channel goes to one [side]. Voices are in the centre, so that stays strong. */
  private fun mix(channels: Int, side: Int): FloatArray {
    // Front left and right, centre, bass, then pairs of surround speakers.
    fun pair(channel: Int) = if (channel % 2 == side) 1f else 0f
    return FloatArray(channels) { channel ->
      when {
        channels == 1 -> 1f
        channel < 2 -> pair(channel)
        channels == 3 -> CENTRE
        channels == 4 -> SURROUND * pair(channel)
        channel == 2 -> CENTRE
        channels == 5 -> SURROUND * pair(channel + 1)
        channel == 3 -> BASS
        channels == 7 && channel == 4 -> SURROUND * 0.7f
        channels == 7 -> SURROUND * pair(channel + 1)
        else -> SURROUND * pair(channel)
      }
    }
  }

  override fun queueInput(input: ByteBuffer) {
    val channels = inputAudioFormat.channelCount
    val frames = input.remaining() / (channels * 2)
    val output = replaceOutputBuffer(frames * 4)
    repeat(frames) {
      var l = 0f
      var r = 0f
      for (channel in 0 until channels) {
        val sample = input.short.toFloat()
        l += sample * left[channel]
        r += sample * right[channel]
      }
      gain += (wanted - gain) * 0.001f // Glides, because a jump would click.
      l *= gain
      r *= gain
      val peak = max(abs(l), abs(r))
      limit += (1 - limit) * recover
      if (peak * limit > CEILING) limit = CEILING / peak
      output.putShort((l * limit).toInt().toShort())
      output.putShort((r * limit).toInt().toShort())
    }
    output.flip()
  }

  private companion object {
    const val CENTRE = 0.85f
    const val SURROUND = 0.6f
    const val BASS = 0.4f
    const val CEILING = 31_000f
  }
}
