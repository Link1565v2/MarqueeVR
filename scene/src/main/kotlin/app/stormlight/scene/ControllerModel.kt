package app.stormlight.scene

import app.stormlight.scene.gl.*
import java.nio.ByteBuffer
import org.joml.Matrix4f

/**
 * A picture read from a file: RGBA rows with no gaps, the top one first. Not premultiplied, as a model may keep
 * something else in the alpha of a part that can't be seen through (the Quest's button letters have none).
 */
class Pixels(val width: Int, val height: Int, val rgba: ByteBuffer)

/** A controller's model as the headset gave it. */
class LoadedModel(val file: ModelFile, val pictures: List<Pixels?>)

/** The headset's own model of one controller, ready to draw. Graphics thread only. */
class ControllerModel {
  class Part(
      val mesh: VertexBuffer,
      val picture: Picture?,
      val colour: FloatArray,
      val from: ModelFile.Part,
      val seeThrough: Boolean,
  )

  var parts: List<Part> = emptyList()
    private set

  var file: ModelFile? = null
    private set

  /** Where it is held, in OpenGL's coordinates, or null while that isn't known. */
  var at: Matrix4f? = null

  /** The buttons and such that the headset moves (see [ModelFile.places]). */
  var moved: Map<String, Matrix4f?> = emptyMap()

  val shown: Boolean
    get() = at != null && parts.isNotEmpty()

  /** Draws [model] from now on. */
  fun use(model: LoadedModel) {
    parts.forEach { it.mesh.delete() }
    parts.mapNotNull { it.picture }.distinct().forEach { it.delete() }
    val ready = model.pictures.map { pixels ->
      pixels?.let { p ->
        Picture(p.width, p.height).apply {
          upload(p.rgba)
          glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
          glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        }
      }
    }
    file = model.file
    moved = emptyMap()
    // What is seen through goes last, over the rest.
    parts = model.file.parts.sortedBy { it.seeThrough }.map { part ->
      val picture = part.picture?.let(ready::getOrNull)
      // A picture the app can't read: plain, so the shape still shows.
      val plain = part.picture != null && picture == null
      Part(
          VertexBuffer(3, 2, 3).apply { upload(part.vertices, part.order) }, picture, if (plain) PLAIN else part.colour,
          part, part.seeThrough && !plain)
    }
  }

  /** Each part that shows, and where it is in OpenGL's coordinates. */
  fun placed(): List<Pair<Part, Matrix4f>> {
    val at = at ?: return emptyList()
    val places = file?.places(moved) ?: return emptyList()
    return parts.mapNotNull { part ->
      val node = part.from.node ?: return@mapNotNull part to at
      places[node]?.let { part to Matrix4f(at).mul(it) }
    }
  }

  private companion object {
    val PLAIN = floatArrayOf(0.13f, 0.13f, 0.14f, 1f)
  }
}
