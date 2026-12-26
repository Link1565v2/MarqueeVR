package app.stormlight.party

import app.stormlight.cinema.V3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * IMA ADPCM: four bits a sample, a quarter of the size of plain audio, and simple enough to need no
 * library on either headset. Each frame starts afresh, so a lost frame doesn't spoil the next.
 */
object Adpcm {
  private val STEPS = intArrayOf(
      7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
      73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449,
      494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272,
      2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
      10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767)
  private val INDEX = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

  /** Three bytes of starting state, then two samples a byte. */
  fun encode(pcm: ShortArray): ByteArray {
    val out = ByteArray(3 + (pcm.size + 1) / 2)
    var predicted = pcm.firstOrNull()?.toInt() ?: 0
    var index = 20
    out[0] = (predicted shr 8).toByte()
    out[1] = predicted.toByte()
    out[2] = index.toByte()
    for (i in pcm.indices) {
      val step = STEPS[index]
      var diff = pcm[i] - predicted
      var nibble = 0
      if (diff < 0) {
        nibble = 8
        diff = -diff
      }
      var delta = step shr 3
      if (diff >= step) { nibble = nibble or 4; diff -= step; delta += step }
      if (diff >= step shr 1) { nibble = nibble or 2; diff -= step shr 1; delta += step shr 1 }
      if (diff >= step shr 2) { nibble = nibble or 1; delta += step shr 2 }
      predicted = (if (nibble and 8 != 0) predicted - delta else predicted + delta).coerceIn(-32768, 32767)
      index = (index + INDEX[nibble and 7]).coerceIn(0, 88)
      val at = 3 + i / 2
      out[at] = if (i % 2 == 0) nibble.toByte() else (out[at].toInt() or (nibble shl 4)).toByte()
    }
    return out
  }

  fun decode(data: ByteArray, samples: Int): ShortArray {
    val out = ShortArray(samples)
    if (data.size < 3) return out
    var predicted = ((data[0].toInt() shl 8) or (data[1].toInt() and 0xFF)).toShort().toInt()
    var index = data[2].toInt().coerceIn(0, 88)
    for (i in 0 until minOf(samples, (data.size - 3) * 2)) {
      val byte = data[3 + i / 2].toInt()
      val nibble = if (i % 2 == 0) byte and 0x0F else (byte shr 4) and 0x0F
      val step = STEPS[index]
      var delta = step shr 3
      if (nibble and 4 != 0) delta += step
      if (nibble and 2 != 0) delta += step shr 1
      if (nibble and 1 != 0) delta += step shr 2
      predicted = (if (nibble and 8 != 0) predicted - delta else predicted + delta).coerceIn(-32768, 32767)
      index = (index + INDEX[nibble and 7]).coerceIn(0, 88)
      out[i] = predicted.toShort()
    }
    return out
  }
}

/** Decides when the microphone is worth sending: only while someone is talking. */
class VoiceGate(private val threshold: Float = 500f, private val holdFrames: Int = 20) {
  private var open = 0

  fun pass(frame: ShortArray): Boolean {
    var sum = 0.0
    for (s in frame) sum += s.toDouble() * s
    val level = sqrt(sum / frame.size.coerceAtLeast(1))
    if (level > threshold) open = holdFrames else if (open > 0) open--
    return open > 0
  }
}

/**
 * Everyone else's voices, mixed into stereo for the listener, each coming from where that person
 * sits: louder close by, and from the left or right.
 */
class VoiceMixer {
  private class Stream {
    val frames = ArrayDeque<ShortArray>()
    var started = false
    @Volatile var lastHeard = 0L
  }

  private val streams = ConcurrentHashMap<Int, Stream>()
  /** Where each member's head is, in the listener's world. */
  val places = ConcurrentHashMap<Int, V3>()
  @Volatile var listener = V3(0f, 1.2f, 0f)
  /** The way the listener faces, in degrees to the right. */
  @Volatile var listenerYaw = 0f

  fun add(id: Int, frame: ShortArray) {
    val stream = streams.getOrPut(id) { Stream() }
    synchronized(stream) {
      stream.frames.addLast(frame)
      // Behind by more than a fifth of a second: catch up rather than lag for ever.
      while (stream.frames.size > MAX_BUFFERED) stream.frames.removeFirst()
      stream.lastHeard = System.currentTimeMillis()
    }
  }

  fun remove(id: Int) {
    streams.remove(id)
    places.remove(id)
  }

  fun clear() {
    streams.clear()
    places.clear()
  }

  /** Who has been heard in the last moment. */
  fun talking(): Set<Int> {
    val now = System.currentTimeMillis()
    return streams.filterValues { now - it.lastHeard < 400 }.keys
  }

  /** Fills [out] with one frame of interleaved stereo: [Voice.FRAME] samples each side. */
  fun mix(out: ShortArray): Boolean {
    val left = FloatArray(Voice.FRAME)
    val right = FloatArray(Voice.FRAME)
    var any = false
    for ((id, stream) in streams) {
      val frame =
          synchronized(stream) {
            // A little in hand first, so a late frame doesn't break up the sound.
            if (!stream.started && stream.frames.size < START_BUFFERED) return@synchronized null
            stream.started = stream.frames.isNotEmpty()
            stream.frames.removeFirstOrNull()
          } ?: continue
      any = true
      val (l, r) = gains(places[id])
      for (i in 0 until minOf(frame.size, Voice.FRAME)) {
        left[i] += frame[i] * l
        right[i] += frame[i] * r
      }
    }
    for (i in 0 until Voice.FRAME) {
      out[2 * i] = left[i].coerceIn(-32768f, 32767f).toInt().toShort()
      out[2 * i + 1] = right[i].coerceIn(-32768f, 32767f).toInt().toShort()
    }
    return any
  }

  private fun gains(at: V3?): Pair<Float, Float> {
    if (at == null) return 0.8f to 0.8f
    val way = at - listener
    val distance = way.length()
    val loud = (1.6f / (1f + distance * 0.6f)).coerceIn(0.25f, 1.2f)
    val yaw = listenerYaw * PI.toFloat() / 180
    // How far to the right of straight ahead, from -1 on the left to 1 on the right.
    val angle = atan2(way.x, way.z) - yaw
    val side = sin(angle).coerceIn(-1f, 1f) * 0.8f
    val pan = (side + 1) * PI.toFloat() / 4
    return loud * cos(pan) * 1.41f to loud * sin(pan) * 1.41f
  }

  companion object {
    private const val START_BUFFERED = 3
    private const val MAX_BUFFERED = 10
  }
}

object Voice {
  const val RATE = 16_000
  /** Twenty milliseconds. */
  const val FRAME = 320
}
