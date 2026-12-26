package app.stormlight

import app.stormlight.cinema.Environment
import app.stormlight.cinema.scenery
import app.stormlight.scene.RoomBlocks
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomBlocksTest {
  private val mesh = checkNotNull(scenery(Environment.Palace, 20)).mesh
  private val blocks = RoomBlocks(mesh)

  /** Seen from a chair, looking [turn] radians to the right. The app's z points the other way from OpenGL's. */
  private fun camera(turn: Float) =
      Matrix4f().setPerspective(1.6f, 1f, 0.05f, 1200f).rotateY(turn).translate(0f, -1.2f, 0f).scale(1f, 1f, -1f)

  private fun drawn(vararg cameras: Matrix4f): BooleanArray {
    val corners = BooleanArray(blocks.indices.size)
    blocks.visible(cameras.toList()) { first, count ->
      for (i in first until first + count) {
        assertTrue("drawn twice", !corners[i])
        corners[i] = true
      }
    }
    return corners
  }

  @Test
  fun everyTriangleIsKept() = assertEquals(mesh.indices.size, blocks.indices.size)

  @Test
  fun nothingInViewIsSkippedForEitherEye() {
    val eyes = listOf(camera(0.3f), camera(0.9f))
    val corners = drawn(*eyes.toTypedArray())
    for (i in blocks.indices.indices) {
      val at = blocks.indices[i] * 12
      val point = Vector3f(blocks.vertices[at], blocks.vertices[at + 1], blocks.vertices[at + 2])
      val inView = eyes.any { eye ->
        val p = eye.transform(Vector4f(point, 1f))
        p.w > 0 && p.x > -p.w && p.x < p.w && p.y > -p.w && p.y < p.w && p.z > -p.w && p.z < p.w
      }
      if (inView) assertTrue("corner $i is in view but skipped", corners[i])
    }
  }

  @Test
  fun muchOfTheRoomIsSkipped() = assertTrue(drawn(camera(0f)).count { it } < blocks.indices.size * 0.9)
}
