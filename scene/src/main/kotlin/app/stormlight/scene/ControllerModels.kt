package app.stormlight.scene

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The headset's own models of its controllers. They are fetched and read on a thread of their own,
 * which takes a moment, and only once a controller is held: until then, and on a headset without
 * models, the stage draws its simple one.
 *
 * [load] gets the model for a hand as a glTF file, or null without one (yet). It is given the model the app
 * has, as two numbers that name it. It brings them up to date, and returns an empty file when that is still the
 * right model. [read] reads a picture, or returns null.
 */
class ControllerModels(
    private val load: (hand: Int, known: LongArray) -> ByteArray?,
    private val read: (ByteArray) -> Pixels?,
    private val log: (String) -> Unit,
    private val keep: (hand: Int, file: ByteArray) -> Unit = { _, _ -> },
) {
  private class Side {
    val known = LongArray(2)
    @Volatile var tries = 0
    @Volatile var nextTry = 0L
    @Volatile var asking = false
    @Volatile var found = false
    @Volatile var fresh: LoadedModel? = null
  }

  private val sides = List(2) { Side() }
  private val thread = Executors.newSingleThreadExecutor { Thread(it, "controller models").apply { isDaemon = true } }

  /** Other controllers may be in use now: ask again. */
  fun changed() = sides.forEach {
    it.tries = 0
    it.nextTry = 0
    it.found = false
  }

  /** Graphics thread, every frame [hand] holds a controller: its model, once, when there is a new one. */
  fun take(hand: Int): LoadedModel? {
    val side = sides[hand]
    side.fresh?.let {
      side.fresh = null
      return it
    }
    val now = System.nanoTime()
    if (side.asking || side.found || side.tries >= TRIES || now < side.nextTry) return null
    side.asking = true
    side.found = true
    side.tries++
    side.nextTry = now + 2_000_000_000L
    thread.execute {
      try {
        val file = load(hand, side.known)
        if (file == null) side.found = false
        else if (file.isNotEmpty()) {
          keep(hand, file)
          val model = ModelFile.read(file)
          side.fresh = LoadedModel(model, model.pictures.map(::picture))
        }
      } catch (e: Exception) {
        // (A kind of model the app can't read: the simple controller stays.)
        log("Controller model $hand can't be used: $e")
      } finally {
        side.asking = false
      }
    }
    return null
  }

  private fun picture(file: ByteArray): Pixels? =
      read(file).also {
        if (it == null) log("A controller model's picture can't be read: ${file.take(12).joinToString(" ") { b -> "%02x".format(b) }}")
      }

  /** Before the headset's session ends, which a load must not outlive. */
  fun close() {
    thread.shutdown()
    thread.awaitTermination(5, TimeUnit.SECONDS)
  }

  private companion object {
    const val TRIES = 5
  }
}
