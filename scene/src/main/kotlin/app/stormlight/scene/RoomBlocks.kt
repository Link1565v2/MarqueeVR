package app.stormlight.scene

import app.stormlight.cinema.Mesh3
import org.joml.FrustumIntersection
import org.joml.Matrix4f

/**
 * A place as one mesh in blocks about [SIZE] metres across, nearest the screen's viewers first, so the
 * blocks nobody can see are skipped. [vertices] are packed as [packed] makes them.
 */
class RoomBlocks(mesh: Mesh3) {
  private class Block(val first: Int, val count: Int, val low: FloatArray, val high: FloatArray)

  val vertices: FloatArray
  val indices: IntArray
  private val blocks: List<Block>

  init {
    val parts = mesh.blocks(SIZE)
    vertices = FloatArray(parts.sumOf { it.vertexCount } * 12)
    indices = IntArray(parts.sumOf { it.indices.size })
    var vertex = 0
    var index = 0
    blocks = parts.map { part ->
      packed(part).copyInto(vertices, vertex * 12)
      for (i in part.indices.indices) indices[index + i] = part.indices[i] + vertex
      val low = FloatArray(3) { Float.MAX_VALUE }
      val high = FloatArray(3) { -Float.MAX_VALUE }
      part.positions.forEachIndexed { i, value ->
        if (value < low[i % 3]) low[i % 3] = value
        if (value > high[i % 3]) high[i % 3] = value
      }
      Block(index, part.indices.size, low, high).also {
        vertex += part.vertexCount
        index += part.indices.size
      }
    }
  }

  private val frustums = List(2) { FrustumIntersection() }

  /**
   * Calls [draw] with the first corner and the number of corners of each stretch of blocks that any
   * of the eyes, with these [cameras], may see. Blocks next to each other go in one stretch.
   */
  fun visible(cameras: List<Matrix4f>, draw: (first: Int, count: Int) -> Unit) {
    cameras.forEachIndexed { i, camera -> frustums[i].set(camera) }
    var first = 0
    var count = 0
    for (block in blocks) {
      val (x0, y0, z0) = block.low
      val (x1, y1, z1) = block.high
      if (cameras.indices.any { frustums[it].testAab(x0, y0, z0, x1, y1, z1) }) {
        if (count == 0) first = block.first
        count += block.count
      } else if (count > 0) {
        draw(first, count)
        count = 0
      }
    }
    if (count > 0) draw(first, count)
  }

  companion object {
    /** As in the Quest version. */
    private const val SIZE = 6f

    /** Red, green, blue, alpha in an ARGB colour. */
    private val SHIFTS = intArrayOf(16, 8, 0, 24)

    /** Each corner's position (3), normal (3), surface (2) and baked light (4), as the room's shaders take them. */
    fun packed(mesh: Mesh3): FloatArray {
      val data = FloatArray(mesh.vertexCount * 12)
      for (i in 0 until mesh.vertexCount) {
        mesh.positions.copyInto(data, i * 12, i * 3, i * 3 + 3)
        mesh.normals.copyInto(data, i * 12 + 3, i * 3, i * 3 + 3)
        mesh.uvs.copyInto(data, i * 12 + 6, i * 2, i * 2 + 2)
        val colour = mesh.colors[i]
        for ((at, shift) in SHIFTS.withIndex()) {
          data[i * 12 + 8 + at] = (colour ushr shift and 255) / 255f
        }
      }
      return data
    }
  }
}
