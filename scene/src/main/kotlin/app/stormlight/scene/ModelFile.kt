package app.stormlight.scene

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f

/**
 * A model from a binary glTF file, as far as a headset's controllers need it: triangles with one
 * picture each, standing still and not lit. Its y points up and its z towards the holder (OpenGL's way).
 */
class ModelFile(val parts: List<Part>, val pictures: List<ByteArray>) {
  /** [vertices]: position (3) and texture position (2). [picture]: which of [pictures], or null for none. */
  class Part(
      val vertices: FloatArray,
      val order: IntArray,
      val picture: Int?,
      val colour: FloatArray,
      val seeThrough: Boolean,
  )

  companion object {
    /** Throws an IllegalArgumentException or IndexOutOfBoundsException when [file] isn't such a file. */
    fun read(file: ByteArray): ModelFile = Reader(file).model()
  }

  private class Reader(file: ByteArray) {
    private val bytes = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
    private val json: JsonObject
    private var data = 0

    init {
      require(file.size >= 20 && bytes.getInt(0) == 0x46546C67 && bytes.getInt(4) == 2) { "Not a binary glTF 2 file" }
      val length = bytes.getInt(12)
      require(bytes.getInt(16) == 0x4E4F534A && length in 0..file.size - 20) { "No description in the model" }
      json = Json.parseToJsonElement(String(file, 20, length, Charsets.UTF_8).trimEnd('\u0000', ' ')).jsonObject
      data = 20 + length + 8
    }

    private fun list(name: String): JsonArray = json[name]?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.number(name: String): Int? = (this[name] as? JsonPrimitive)?.int

    private fun JsonObject.floats(name: String): FloatArray? =
        this[name]?.jsonArray?.map { it.jsonPrimitive.float }?.toFloatArray()

    private fun JsonElement.at(vararg names: String): JsonObject? =
        names.fold(this as? JsonObject) { found, name -> found?.get(name) as? JsonObject }

    /** Where a buffer view starts, how long it is, and the step between its items (0: none given). */
    private fun view(index: Int): Triple<Int, Int, Int> {
      val view = list("bufferViews")[index].jsonObject
      require((view.number("buffer") ?: 0) == 0) { "The model's data is in another file" }
      return Triple(data + (view.number("byteOffset") ?: 0), view.number("byteLength") ?: 0, view.number("byteStride") ?: 0)
    }

    /** An accessor's numbers, [width] for each item. */
    private fun numbers(index: Int, width: Int): FloatArray {
      val accessor = list("accessors")[index].jsonObject
      require("sparse" !in accessor) { "Sparse data in the model" }
      val type = accessor.number("componentType")
      val size = when (type) { 5120, 5121 -> 1; 5122, 5123 -> 2; 5125, 5126 -> 4; else -> throw IllegalArgumentException("Data type $type") }
      val whole = (accessor["normalized"] as? JsonPrimitive)?.content == "true"
      val (start, _, stride) = view(requireNotNull(accessor.number("bufferView")))
      val from = start + (accessor.number("byteOffset") ?: 0)
      val step = if (stride > 0) stride else size * width
      val count = accessor.number("count") ?: 0
      require(count in 0..1_000_000) { "Too big a model" }
      return FloatArray(count * width) { i ->
        val at = from + i / width * step + i % width * size
        when (type) {
          5120 -> bytes.get(at).let { if (whole) maxOf(it / 127f, -1f) else it.toFloat() }
          5121 -> (bytes.get(at).toInt() and 0xFF).let { if (whole) it / 255f else it.toFloat() }
          5122 -> bytes.getShort(at).let { if (whole) maxOf(it / 32767f, -1f) else it.toFloat() }
          5123 -> (bytes.getShort(at).toInt() and 0xFFFF).let { if (whole) it / 65535f else it.toFloat() }
          5125 -> bytes.getInt(at).toFloat() // (Exact up to 16 million, far more corners than there may be.)
          else -> bytes.getFloat(at)
        }
      }
    }

    private fun place(node: JsonObject): Matrix4f {
      node.floats("matrix")?.let { return Matrix4f().set(it) }
      val at = node.floats("translation") ?: floatArrayOf(0f, 0f, 0f)
      val turn = node.floats("rotation") ?: floatArrayOf(0f, 0f, 0f, 1f)
      val size = node.floats("scale") ?: floatArrayOf(1f, 1f, 1f)
      return Matrix4f().translationRotateScale(
          Vector3f(at[0], at[1], at[2]), Quaternionf(turn[0], turn[1], turn[2], turn[3]), Vector3f(size[0], size[1], size[2]))
    }

    fun model(): ModelFile {
      val parts = ArrayList<Part>()
      fun visit(index: Int, above: Matrix4f, depth: Int) {
        require(depth < 32) { "The model's parts go round in circles" }
        val node = list("nodes")[index].jsonObject
        val here = Matrix4f(above).mul(place(node))
        node.number("mesh")?.let { mesh ->
          list("meshes")[mesh].jsonObject["primitives"]!!.jsonArray.forEach { part(it.jsonObject, here)?.let(parts::add) }
        }
        node["children"]?.jsonArray?.forEach { visit(it.jsonPrimitive.int, here, depth + 1) }
      }
      val scene = list("scenes").getOrNull(json.number("scene") ?: 0)?.jsonObject
      scene?.get("nodes")?.jsonArray?.forEach { visit(it.jsonPrimitive.int, Matrix4f(), 0) }
      require(parts.isNotEmpty()) { "Nothing to draw in the model" }
      return ModelFile(parts, list("images").map { picture(it.jsonObject) })
    }

    private fun picture(image: JsonObject): ByteArray {
      val (start, length) = view(requireNotNull(image.number("bufferView")) { "A picture in another file" })
      return ByteArray(length) { bytes.get(start + it) }
    }

    private fun part(primitive: JsonObject, place: Matrix4f): Part? {
      if ((primitive.number("mode") ?: 4) != 4) return null // Lines and points aren't drawn.
      val attributes = primitive["attributes"]!!.jsonObject
      val at = numbers(attributes.number("POSITION") ?: return null, 3)
      val material = primitive.number("material")?.let { list("materials")[it].jsonObject }
      val paint = material?.at("pbrMetallicRoughness")
      val used = paint?.at("baseColorTexture")
      val uv = attributes.number("TEXCOORD_${used?.number("texCoord") ?: 0}")?.let { numbers(it, 2) }
      val shift = used?.at("extensions", "KHR_texture_transform")
      val offset = shift?.floats("offset") ?: floatArrayOf(0f, 0f)
      val scale = shift?.floats("scale") ?: floatArrayOf(1f, 1f)
      val corners = at.size / 3
      val point = Vector3f()
      val vertices = FloatArray(corners * 5)
      for (i in 0 until corners) {
        place.transformPosition(point.set(at[i * 3], at[i * 3 + 1], at[i * 3 + 2]))
        vertices[i * 5] = point.x
        vertices[i * 5 + 1] = point.y
        vertices[i * 5 + 2] = point.z
        vertices[i * 5 + 3] = (uv?.get(i * 2) ?: 0f) * scale[0] + offset[0]
        vertices[i * 5 + 4] = (uv?.get(i * 2 + 1) ?: 0f) * scale[1] + offset[1]
      }
      val order = primitive.number("indices")?.let { numbers(it, 1) }?.let { n -> IntArray(n.size) { n[it].toInt() } }
          ?: IntArray(corners) { it }
      require(order.all { it in 0 until corners }) { "A corner the model doesn't have" }
      val texture = used?.number("index")?.let { list("textures")[it].jsonObject }
      return Part(
          vertices,
          order,
          texture?.let { it.at("extensions", "KHR_texture_basisu")?.number("source") ?: it.number("source") },
          paint?.floats("baseColorFactor") ?: floatArrayOf(1f, 1f, 1f, 1f),
          (material?.get("alphaMode") as? JsonPrimitive)?.content == "BLEND",
      )
    }
  }
}
