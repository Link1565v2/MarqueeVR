package app.stormlight.desktop

import app.stormlight.scene.ControllerModels
import app.stormlight.scene.LoadedModel
import app.stormlight.scene.Pixels
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import org.joml.Matrix4f
import org.lwjgl.openxr.*
import org.lwjgl.openxr.EXTInteractionRenderModel.*
import org.lwjgl.openxr.EXTRenderModel.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

/**
 * The models of the controllers in use, from the VR software: SteamVR has one for every controller it knows,
 * and moves its buttons and trigger. The same as xr.cpp's standardModel. [hands]: the paths of the two hands.
 */
class HeadsetModels(private val session: XrSession, private val hands: LongArray) {
  private class Model(val handle: XrRenderModelEXT, val space: XrSpace, val parts: List<String>)

  // Those before are left to the session, as the graphics thread may still be using one.
  private val now = arrayOfNulls<Model>(2).let { java.util.concurrent.atomic.AtomicReferenceArray(it) }
  private val models = ControllerModels(::load, ::pixels, log = { println(it) })

  fun changed() = models.changed()

  /** A new model of the controller in [hand], once, when there is one. */
  fun take(hand: Int): LoadedModel? = models.take(hand)

  /** The space that says where the model in [hand] is. */
  fun space(hand: Int): XrSpace? = now[hand]?.space

  /** Where the parts that move are at [time], by name, each on the one above it. Null for one that doesn't show. */
  fun moved(hand: Int, time: Long, matrix: (XrPosef) -> Matrix4f): Map<String, Matrix4f?> {
    val model = now[hand]?.takeIf { it.parts.isNotEmpty() } ?: return emptyMap()
    MemoryStack.stackPush().use { stack ->
      val info = XrRenderModelStateGetInfoEXT.calloc(stack).`type$Default`().displayTime(time)
      val nodes = XrRenderModelNodeStateEXT.calloc(model.parts.size, stack)
      val state = XrRenderModelStateEXT.calloc(stack).`type$Default`().nodeStates(nodes)
      if (xrGetRenderModelStateEXT(model.handle, info, state) < 0) return emptyMap()
      return model.parts.withIndex().associate { (i, name) ->
        name to if (nodes[i].isVisible) matrix(nodes[i].nodePose()) else null
      }
    }
  }

  fun close() = models.close()

  private fun load(hand: Int, known: LongArray): ByteArray? {
    MemoryStack.stackPush().use { stack ->
      val any = XrInteractionRenderModelIdsEnumerateInfoEXT.calloc(stack).`type$Default`()
      val count = stack.callocInt(1)
      if (xrEnumerateInteractionRenderModelIdsEXT(session, any, count, null) < 0 || count[0] == 0) return null
      val ids = stack.callocLong(count[0])
      if (xrEnumerateInteractionRenderModelIdsEXT(session, any, count, ids) < 0) return null
      for (i in 0 until minOf(count[0], ids.capacity())) load(hand, ids[i], known)?.let { return it }
    }
    return null
  }

  private fun load(hand: Int, id: Long, known: LongArray): ByteArray? {
    MemoryStack.stackPush().use { stack ->
      val result = stack.callocPointer(1)
      if (xrCreateRenderModelEXT(session, XrRenderModelCreateInfoEXT.calloc(stack).`type$Default`().renderModelId(id), result) < 0)
          return null
      val handle = XrRenderModelEXT(result[0], session)
      var kept = false
      var asset: XrRenderModelAssetEXT? = null
      try {
        val ask = XrInteractionRenderModelTopLevelUserPathGetInfoEXT.calloc(stack).`type$Default`()
            .topLevelUserPaths(stack.longs(hands[0], hands[1]))
        val side = stack.callocLong(1)
        if (xrGetRenderModelPoseTopLevelUserPathEXT(handle, ask, side) < 0 || side[0] != hands[hand]) return null
        val about = XrRenderModelPropertiesGetInfoEXT.calloc(stack).`type$Default`()
        val properties = XrRenderModelPropertiesEXT.calloc(stack).`type$Default`()
        if (xrGetRenderModelPropertiesEXT(handle, about, properties) < 0) return null
        val from = XrRenderModelAssetCreateInfoEXT.calloc(stack).`type$Default`().cacheId(properties.cacheId())
        // (The file may take the VR software a moment: the app asks again.)
        if (xrCreateRenderModelAssetEXT(session, from, result) < 0) return null
        asset = XrRenderModelAssetEXT(result[0], session)
        val parts = names(asset, properties.animatableNodeCount()) ?: return null
        val name = MemoryUtil.memLongBuffer(properties.cacheId().address(), 2)
        val new = longArrayOf(name[0], name[1])
        val file = if (new.contentEquals(known)) ByteArray(0) else file(asset) ?: return null
        val where = XrRenderModelSpaceCreateInfoEXT.calloc(stack).`type$Default`().renderModel(handle)
        if (xrCreateRenderModelSpaceEXT(session, where, result) < 0) return null
        now[hand] = Model(handle, XrSpace(result[0], session), parts)
        kept = true
        new.copyInto(known)
        println("Controller model $hand: ${file.size} bytes, ${parts.size} moving parts")
        return file
      } finally {
        asset?.let { xrDestroyRenderModelAssetEXT(it) }
        if (!kept) xrDestroyRenderModelEXT(handle)
      }
    }
  }

  private fun names(asset: XrRenderModelAssetEXT, count: Int): List<String>? {
    if (count == 0) return emptyList()
    MemoryStack.stackPush().use { stack ->
      val nodes = XrRenderModelAssetNodePropertiesEXT.calloc(count, stack)
      val which = XrRenderModelAssetPropertiesGetInfoEXT.calloc(stack).`type$Default`()
      val told = XrRenderModelAssetPropertiesEXT.calloc(stack).`type$Default`().nodeProperties(nodes)
      if (xrGetRenderModelAssetPropertiesEXT(asset, which, told) < 0) return null
      return nodes.map { it.uniqueNameString() }
    }
  }

  private fun file(asset: XrRenderModelAssetEXT): ByteArray? {
    MemoryStack.stackPush().use { stack ->
      val all = XrRenderModelAssetDataGetInfoEXT.calloc(stack).`type$Default`()
      val data = XrRenderModelAssetDataEXT.calloc(stack).`type$Default`()
      if (xrGetRenderModelAssetDataEXT(asset, all, data) < 0 || data.bufferCountOutput() <= 0) return null
      val bytes = MemoryUtil.memAlloc(data.bufferCountOutput())
      try {
        data.bufferCapacityInput(bytes.capacity()).buffer(bytes)
        if (xrGetRenderModelAssetDataEXT(asset, all, data) < 0) return null
        return ByteArray(minOf(data.bufferCountOutput(), bytes.capacity())).also { bytes.get(0, it) }
      } finally {
        MemoryUtil.memFree(bytes)
      }
    }
  }

  companion object {
    /** All of these are needed for the models. */
    val EXTENSIONS = listOf("XR_EXT_uuid", XR_EXT_RENDER_MODEL_EXTENSION_NAME, XR_EXT_INTERACTION_RENDER_MODEL_EXTENSION_NAME)

    /** A PNG or JPEG picture, or null for another kind. */
    fun pixels(file: ByteArray): Pixels? {
      val image = ImageIO.read(ByteArrayInputStream(file)) ?: return null
      val colours = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
      val rgba = ByteBuffer.allocateDirect(colours.size * 4)
      for (c in colours) {
        rgba.put((c shr 16).toByte()).put((c shr 8).toByte()).put(c.toByte()).put((c ushr 24).toByte())
      }
      rgba.flip()
      return Pixels(image.width, image.height, rgba)
    }
  }
}
