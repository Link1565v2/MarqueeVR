package app.stormlight.xr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import app.stormlight.scene.ModelFile
import app.stormlight.scene.Pixels
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The headset's own models of its controllers. They are fetched and read on a thread of their own,
 * which takes a moment, and only once a controller is held: until then, and on a headset without
 * models, the stage draws its simple one. [folder]: where a test build keeps a copy of each.
 */
class ControllerModels(private val folder: File?) {
  private class Side {
    /** The model it has, as the headset's key and version of it. */
    val known = LongArray(2)
    var tries = 0
    var nextTry = 0L
    @Volatile var asking = false
    @Volatile var found = false
    @Volatile var fresh: Pair<ModelFile, List<Pixels?>>? = null
  }

  private val sides = List(2) { Side() }
  private val thread = Executors.newSingleThreadExecutor { Thread(it, "controller models") }

  /** Other controllers may be in use now: ask again. */
  fun changed() = sides.forEach {
    it.tries = 0
    it.nextTry = 0
    it.found = false
  }

  /** Graphics thread, every frame [hand] holds a controller: its model, once, when there is a new one. */
  fun take(hand: Int): Pair<ModelFile, List<Pixels?>>? {
    val side = sides[hand]
    side.fresh?.let {
      side.fresh = null
      return it
    }
    val now = System.nanoTime()
    if (side.asking || side.found || side.tries >= TRIES || now < side.nextTry) return null
    side.asking = true
    side.tries++
    side.nextTry = now + 2_000_000_000L
    thread.execute {
      try {
        val file = XrNative.loadModel(hand, side.known)
        side.found = file != null
        if (file != null && file.isNotEmpty()) {
          keep(hand, file)
          val model = ModelFile.read(file)
          side.fresh = model to model.pictures.map(::pixels)
        }
      } catch (e: Exception) {
        // (A kind of model the app can't read: the simple controller stays.)
        Log.w(TAG, "Controller model $hand can't be used", e)
      } finally {
        side.asking = false
      }
    }
    return null
  }

  /** A picture in the model, or null for a kind that can't be read: that part is shaded plainly instead. */
  private fun pixels(file: ByteArray): Pixels? {
    val picture = BitmapFactory.decodeByteArray(file, 0, file.size)
    if (picture == null) {
      Log.w(TAG, "A controller model's picture can't be read: ${file.take(12).joinToString(" ") { "%02x".format(it) }}")
      return null
    }
    val rgba = ByteBuffer.allocateDirect(picture.width * picture.height * 4)
    picture.copy(Bitmap.Config.ARGB_8888, false).copyPixelsToBuffer(rgba)
    rgba.flip()
    return Pixels(picture.width, picture.height, rgba)
  }

  private fun keep(hand: Int, file: ByteArray) {
    try {
      folder?.let { File(it, "controller-$hand.glb").writeBytes(file) }
    } catch (e: java.io.IOException) {
      Log.w(TAG, "No copy of controller model $hand", e)
    }
  }

  /** Before the headset's session ends, which a load must not outlive. */
  fun close() {
    thread.shutdown()
    thread.awaitTermination(5, TimeUnit.SECONDS)
  }

  private companion object {
    const val TAG = "StormLightXr"
    const val TRIES = 5
  }
}
