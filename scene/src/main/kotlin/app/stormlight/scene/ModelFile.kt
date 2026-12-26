package app.stormlight.scene

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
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
 * picture each, on [nodes] that can move. Its y points up and its z towards the holder (OpenGL's way).
 */
class ModelFile(val parts: List<Part>, val pictures: List<ByteArray>, val nodes: List<Node>) {
  /** A place in the model, such as a button's: [place] is where it is on the one [above] it, which comes first. */
  class Node(val name: String?, val above: Int?, val place: Matrix4f) {
    /** Where its movement in the file takes it furthest: a button pressed right in, say. */
    var pressed: Matrix4f? = null
      internal set
  }

  /**
   * [vertices]: position (3), texture position (2) and the way it faces (3), as seen from [node], or from the
   * whole model without one. [picture]: which of [pictures], or null for none. [cut]: less cover than this is a hole.
   */
  class Part(
      val node: Int?,
      val vertices: FloatArray,
      val order: IntArray,
      val picture: Int?,
      val colour: FloatArray,
      val seeThrough: Boolean,
      val cut: Float,
  )

  /**
   * Where each node is in the model now, or null for one that is hidden. [moved] has the nodes the headset
   * moves, by name: where each is on the one above it, or null when it doesn't show.
   */
  fun places(moved: Map<String, Matrix4f?> = emptyMap()): List<Matrix4f?> {
    val places = ArrayList<Matrix4f?>(nodes.size)
    for (node in nodes) {
      val here = if (node.name != null && node.name in moved) moved[node.name] else node.place
      val above = node.above?.let { places[it] }
      places += if (here == null || (node.above != null && above == null)) null else Matrix4f(above ?: Matrix4f()).mul(here)
    }
    return places
  }

  /**
   * For [places], on a headset that leaves it to the app to move the buttons, as Meta's do: how far each is
   * pressed, from 0 to 1, and where the stick is, from -1 to 1 ([x] to the right, [y] forward).
   */
  fun pressed(trigger: Float, grip: Float, main: Float, back: Float, stick: Float, x: Float, y: Float): Map<String, Matrix4f?> {
    val moved = HashMap<String, Matrix4f?>()
    for (node in nodes) {
      val name = node.name ?: continue
      if (name == "b_thumbstick") {
        // Seen from this one, the controller's top is at -y and its front at -z.
        moved[name] = Matrix4f(node.place).translate(0f, STICK_PRESS * stick, 0f).rotateX(STICK_TILT * y).rotateZ(-STICK_TILT * x)
        continue
      }
      val amount = when (name) {
        "b_trigger_front" -> trigger
        "b_trigger_grip" -> grip
        "b_button_a", "b_button_x" -> main
        "b_button_b", "b_button_y" -> back
        else -> continue
      }
      moved[name] = between(node.place, node.pressed ?: continue, amount.coerceIn(0f, 1f))
    }
    return moved
  }

  private fun between(from: Matrix4f, to: Matrix4f, amount: Float): Matrix4f =
      Matrix4f().translationRotate(
          from.getTranslation(Vector3f()).lerp(to.getTranslation(Vector3f()), amount),
          from.getNormalizedRotation(Quaternionf()).slerp(to.getNormalizedRotation(Quaternionf()), amount))

  companion object {
    /** How far a stick leans (radians) and goes in (metres), as Meta's own movement of it has it. */
    private const val STICK_TILT = 0.39f
    private const val STICK_PRESS = 0.001f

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
      val nodes = ArrayList<Node>()
      val places = LinkedHashMap<Int, Matrix4f>()
      val own = HashMap<Int, Int>()
      fun visit(index: Int, above: Int?, depth: Int) {
        require(depth < 32) { "The model's parts go round in circles" }
        val node = list("nodes")[index].jsonObject
        require(index !in places) { "A part of the model is in two places" }
        val here = place(node)
        places[index] = Matrix4f(above?.let(places::get) ?: Matrix4f()).mul(here)
        own[index] = nodes.size
        nodes += Node((node["name"] as? JsonPrimitive)?.content, above?.let(own::get), here)
        node["children"]?.jsonArray?.forEach { visit(it.jsonPrimitive.int, index, depth + 1) }
      }
      val scene = list("scenes").getOrNull(json.number("scene") ?: 0)?.jsonObject
      scene?.get("nodes")?.jsonArray?.forEach { visit(it.jsonPrimitive.int, null, 0) }
      val parts = ArrayList<Part>()
      for (index in places.keys) {
        val node = list("nodes")[index].jsonObject
        val mesh = node.number("mesh") ?: continue
        // With a skeleton, only its bones say where the corners are, not the mesh's own place.
        val bones = node.number("skin")?.let { bones(list("skins")[it].jsonObject, places) }
        for (primitive in list("meshes")[mesh].jsonObject["primitives"]!!.jsonArray) {
          val (part, hangsOn) = part(primitive.jsonObject, own[index].takeIf { bones == null }, bones) ?: continue
          if (hangsOn == null) parts += part
          else {
            val joints = list("skins")[node.number("skin")!!].jsonObject["joints"]!!.jsonArray.map { it.jsonPrimitive.int }
            // A part for each bone, which can then move by itself.
            for ((bone, corners) in part.order.toList().chunked(3).groupBy { hangsOn[it[0]] }) {
              val joint = joints.getOrNull(bone)
              parts += hung(part, corners.flatten(), joint?.let(own::get), joint?.let(places::get))
            }
          }
        }
      }
      presses(nodes, own)
      require(parts.isNotEmpty()) { "Nothing to draw in the model" }
      return ModelFile(parts, list("images").map { picture(it.jsonObject) }, nodes)
    }

    /** The [corners] of [part] alone, as seen from [node], which is at [place] in the model. */
    private fun hung(part: Part, corners: List<Int>, node: Int?, place: Matrix4f?): Part {
      val back = place?.takeIf { abs(it.determinant()) > 1e-12f }?.let { Matrix4f(it).invert() }
      val used = corners.distinct()
      val number = used.withIndex().associate { (i, corner) -> corner to i }
      val vertices = FloatArray(used.size * 8)
      for ((i, corner) in used.withIndex()) {
        part.vertices.copyInto(vertices, i * 8, corner * 8, corner * 8 + 8)
        if (back == null) continue
        val v = Vector3f()
        back.transformPosition(v.set(vertices[i * 8], vertices[i * 8 + 1], vertices[i * 8 + 2]))
        for (axis in 0..2) vertices[i * 8 + axis] = v[axis]
        back.transformDirection(v.set(vertices[i * 8 + 5], vertices[i * 8 + 6], vertices[i * 8 + 7]))
        for (axis in 0..2) vertices[i * 8 + 5 + axis] = v[axis]
      }
      return Part(
          node.takeIf { back != null }, vertices, IntArray(corners.size) { number.getValue(corners[it]) }, part.picture, part.colour,
          part.seeThrough, part.cut)
    }

    /** Finds where the movements in the file take each node furthest from where it stands. */
    private fun presses(nodes: List<Node>, own: Map<Int, Int>) {
      for (animation in list("animations")) {
        val samplers = animation.jsonObject["samplers"]!!.jsonArray
        for (channel in animation.jsonObject["channels"]!!.jsonArray) {
          val target = channel.at("target") ?: continue
          val node = nodes[own[target.number("node")] ?: continue]
          val sampler = samplers[channel.jsonObject.number("sampler")!!].jsonObject
          if ((sampler["interpolation"] as? JsonPrimitive)?.content == "CUBICSPLINE") continue // (Not only places.)
          val output = sampler.number("output")!!
          val rest = node.pressed ?: node.place
          val at = rest.getTranslation(Vector3f())
          val turn = rest.getNormalizedRotation(Quaternionf())
          when ((target["path"] as? JsonPrimitive)?.content) {
            "translation" -> {
              val all = numbers(output, 3)
              val from = Vector3f(at)
              (0 until all.size / 3).map { Vector3f(all[it * 3], all[it * 3 + 1], all[it * 3 + 2]) }
                  .maxByOrNull { it.distanceSquared(from) }?.let(at::set)
            }
            "rotation" -> {
              val all = numbers(output, 4)
              val from = Quaternionf(turn)
              (0 until all.size / 4).map { Quaternionf(all[it * 4], all[it * 4 + 1], all[it * 4 + 2], all[it * 4 + 3]) }
                  .minByOrNull { abs(it.dot(from)) }?.let(turn::set)
            }
            else -> continue
          }
          node.pressed = Matrix4f().translationRotate(at, turn)
        }
      }
    }

    private fun picture(image: JsonObject): ByteArray {
      val (start, length) = view(requireNotNull(image.number("bufferView")) { "A picture in another file" })
      return ByteArray(length) { bytes.get(start + it) }
    }

    /** What each bone of a skeleton, standing as it is in the file, does to the corners that hang on it. */
    private fun bones(skin: JsonObject, places: Map<Int, Matrix4f>): List<Matrix4f> {
      val joints = skin["joints"]!!.jsonArray.map { it.jsonPrimitive.int }
      val back = skin.number("inverseBindMatrices")?.let { numbers(it, 16) }
      return joints.mapIndexed { i, joint ->
        val bone = Matrix4f(requireNotNull(places[joint]) { "A bone that isn't in the model" })
        if (back != null) bone.mul(Matrix4f().set(back.copyOfRange(i * 16, i * 16 + 16)))
        bone
      }
    }

    /** With a skeleton, also the bone that each corner hangs on most (-1: none). */
    private fun part(primitive: JsonObject, node: Int?, bones: List<Matrix4f>?): Pair<Part, IntArray?>? {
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
      val hangsOn = if (bones == null) null else attributes.number("JOINTS_0")?.let { numbers(it, 4) }
      val weights = if (hangsOn == null) null else attributes.number("WEIGHTS_0")?.let { numbers(it, 4) }
      val order = primitive.number("indices")?.let { numbers(it, 1) }?.let { n -> IntArray(n.size) { n[it].toInt() } }
          ?: IntArray(corners) { it }
      require(order.all { it in 0 until corners }) { "A corner the model doesn't have" }
      val faces = attributes.number("NORMAL")?.let { numbers(it, 3) } ?: facing(at, order)
      val point = Vector3f()
      val way = Vector3f()
      val moved = Vector3f()
      val vertices = FloatArray(corners * 8)
      for (i in 0 until corners) {
        val sum = if (weights == null) 0f else (0..3).sumOf { weights[i * 4 + it].toDouble() }.toFloat()
        point.set(at[i * 3], at[i * 3 + 1], at[i * 3 + 2])
        way.set(faces[i * 3], faces[i * 3 + 1], faces[i * 3 + 2])
        if (sum > 0) {
          point.zero()
          way.zero()
          for (j in 0..3) {
            val weight = weights!![i * 4 + j] / sum
            if (weight == 0f) continue
            val bone = bones!![hangsOn!![i * 4 + j].toInt()]
            point.fma(weight, bone.transformPosition(moved.set(at[i * 3], at[i * 3 + 1], at[i * 3 + 2])))
            way.fma(weight, bone.transformDirection(moved.set(faces[i * 3], faces[i * 3 + 1], faces[i * 3 + 2])))
          }
        }
        vertices[i * 8] = point.x
        vertices[i * 8 + 1] = point.y
        vertices[i * 8 + 2] = point.z
        vertices[i * 8 + 3] = (uv?.get(i * 2) ?: 0f) * scale[0] + offset[0]
        vertices[i * 8 + 4] = (uv?.get(i * 2 + 1) ?: 0f) * scale[1] + offset[1]
        vertices[i * 8 + 5] = way.x
        vertices[i * 8 + 6] = way.y
        vertices[i * 8 + 7] = way.z
      }
      val texture = used?.number("index")?.let { list("textures")[it].jsonObject }
      val alpha = (material?.get("alphaMode") as? JsonPrimitive)?.content
      val most = weights?.let { w -> IntArray(corners) { i -> (0..3).maxBy { w[i * 4 + it] }.let { if (w[i * 4 + it] > 0) hangsOn!![i * 4 + it].toInt() else -1 } } }
      val part = Part(
          node,
          vertices,
          order,
          texture?.let { it.at("extensions", "KHR_texture_basisu")?.number("source") ?: it.number("source") },
          paint?.floats("baseColorFactor") ?: floatArrayOf(1f, 1f, 1f, 1f),
          alpha == "BLEND",
          if (alpha == "MASK") (material["alphaCutoff"] as? JsonPrimitive)?.float ?: 0.5f else 0f,
      )
      return part to most
    }

    /** The way each corner faces, for a model that doesn't say. */
    private fun facing(at: FloatArray, order: IntArray): FloatArray {
      val ways = FloatArray(at.size)
      fun corner(i: Int) = Vector3f(at[i * 3], at[i * 3 + 1], at[i * 3 + 2])
      for (t in 0 until order.size / 3) {
        val corners = List(3) { order[t * 3 + it] }
        val (a, b, c) = corners.map(::corner)
        // (As long as its triangle is big, so big ones count for more.)
        val way = b.sub(a).cross(c.sub(a))
        for (i in corners) for (axis in 0..2) ways[i * 3 + axis] += way[axis]
      }
      return ways
    }
  }
}
