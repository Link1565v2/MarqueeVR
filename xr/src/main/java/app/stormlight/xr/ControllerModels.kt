package app.stormlight.xr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import app.stormlight.scene.ControllerModels
import app.stormlight.scene.Pixels
import java.io.File
import java.nio.ByteBuffer

private const val TAG = "StormLightXr"

/** The headset's models of its controllers. [folder]: where a test build keeps a copy of each. */
fun controllerModels(folder: File?) =
    ControllerModels(
        load = XrNative::loadModel,
        read = ::pixels,
        log = { Log.i(TAG, it) },
        keep = { hand, file ->
          try {
            folder?.let { File(it, "controller-$hand.glb").writeBytes(file) }
          } catch (e: java.io.IOException) {
            Log.w(TAG, "No copy of controller model $hand", e)
          }
        },
    )

private fun pixels(file: ByteArray): Pixels? {
  // (The Quest's are of a kind that Android can't read.)
  if (file.size > 4 && file[0] == 0xAB.toByte() && file[1] == 'K'.code.toByte()) {
    val size = IntArray(2)
    val read = XrNative.readKtx(file, size) ?: return null
    val rgba = ByteBuffer.allocateDirect(read.size)
    rgba.put(read).flip()
    return Pixels(size[0], size[1], rgba)
  }
  val picture = BitmapFactory.decodeByteArray(file, 0, file.size, BitmapFactory.Options().apply { inPremultiplied = false }) ?: return null
  if (picture.config != Bitmap.Config.ARGB_8888) return null
  val rgba = ByteBuffer.allocateDirect(picture.width * picture.height * 4)
  picture.copyPixelsToBuffer(rgba)
  rgba.flip()
  return Pixels(picture.width, picture.height, rgba)
}
