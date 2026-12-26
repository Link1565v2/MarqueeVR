package app.stormlight.quest

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class StereoMixerTest {
  /** Plays [frame] for a tenth of a second and returns the last left and right samples. */
  private fun play(boost: Int, vararg frame: Int): Pair<Int, Int> {
    val mixer = StereoMixer().apply { setBoost(boost) }
    assertEquals(2, mixer.configure(AudioFormat(48_000, frame.size, C.ENCODING_PCM_16BIT)).channelCount)
    mixer.flush()
    val input = ByteBuffer.allocateDirect(4_800 * frame.size * 2).order(ByteOrder.nativeOrder())
    repeat(4_800) { frame.forEach { input.putShort(it.toShort()) } }
    input.flip()
    mixer.queueInput(input)
    assertEquals(0, input.remaining())
    val output = mixer.output
    assertEquals(4_800 * 4, output.remaining())
    var last = 0 to 0
    while (output.hasRemaining()) {
      last = output.short.toInt() to output.short.toInt()
      assertTrue(abs(last.first) <= 31_000 && abs(last.second) <= 31_000)
    }
    return last
  }

  @Test
  fun keepsStereoAsItIs() = assertEquals(1000 to -2000, play(0, 1000, -2000))

  @Test
  fun voicesReachBothSides() {
    val (left, right) = play(0, 0, 0, 1000, 0, 0, 0)
    assertEquals(850, left)
    assertEquals(850, right)
  }

  @Test
  fun surroundStaysOnItsSide() {
    assertEquals(600 to 0, play(0, 0, 0, 0, 0, 1000, 0))
    assertEquals(0 to 600, play(0, 0, 0, 0, 0, 0, 1000))
  }

  @Test
  fun boostIsLouderButNeverDistorts() {
    val (left, _) = play(6, 1000, 1000)
    assertEquals(1995f, left.toFloat(), 3f)
    val (loud, _) = play(12, 30_000, 30_000, 30_000, 30_000, 30_000, 30_000)
    assertTrue(loud in 30_900..31_000)
  }
}
