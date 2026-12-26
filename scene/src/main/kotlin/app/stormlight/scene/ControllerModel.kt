package app.stormlight.scene

import java.nio.ByteBuffer
import org.joml.Matrix4f
import org.joml.Vector3f

/** A picture read from a file: premultiplied RGBA rows with no gaps, the top one first. */
class Pixels(val width: Int, val height: Int, val rgba: ByteBuffer)

/** The headset's own model of one controller, ready to draw. Graphics thread only. */
class ControllerModel {
  /** Without a [picture], the texture position is into the stage's own shading, as for hands. */
  class Part(val mesh: VertexBuffer, val picture: Picture?, val colour: FloatArray, val seeThrough: Boolean)

  var parts: List<Part> = emptyList()
    private set

  /** Where it is held, in OpenGL's coordinates, or null while that isn't known. */
  var at: Matrix4f? = null

  val shown: Boolean
    get() = at != null && parts.isNotEmpty()

  /** Draws [file] from now on. [pictures] are its pictures, null for one the app can't read. */
  fun use(file: ModelFile, pictures: List<Pixels?>) {
    parts.forEach { it.mesh.delete() }
    parts.mapNotNull { it.picture }.distinct().forEach { it.delete() }
    val ready = pictures.map { pixels -> pixels?.let { p -> Picture(p.width, p.height).apply { upload(p.rgba) } } }
    // What is seen through goes last, over the rest.
    parts = file.parts.sortedBy { it.seeThrough }.map { part ->
      val picture = part.picture?.let(ready::getOrNull)
      Part(
          VertexBuffer(3, 2).apply { upload(if (picture != null) part.vertices else shaded(part), part.order) },
          picture, if (picture != null) part.colour else DARK, picture != null && part.seeThrough)
    }
  }

  companion object {
    private val DARK = floatArrayOf(0.5f, 0.5f, 0.53f, 1f)

    /** The corners of [part] with how far each faces down, for the shading, as texture positions. */
    fun shaded(part: ModelFile.Part): FloatArray {
      val from = part.vertices
      val ways = List(from.size / 5) { Vector3f() }
      fun corner(i: Int) = Vector3f(from[i * 5], from[i * 5 + 1], from[i * 5 + 2])
      for (t in 0 until part.order.size / 3) {
        val (a, b, c) = List(3) { part.order[t * 3 + it] }
        // (As long as its triangle is big, so big ones count for more.)
        val way = corner(b).sub(corner(a)).cross(corner(c).sub(corner(a)))
        ways[a].add(way)
        ways[b].add(way)
        ways[c].add(way)
      }
      return from.copyOf().also {
        ways.forEachIndexed { i, way ->
          it[i * 5 + 3] = 0f
          it[i * 5 + 4] = if (way.length() > 0) 0.5f - 0.5f * way.y / way.length() else 0.5f
        }
      }
    }
  }
}
