package app.stormlight

import app.stormlight.scene.ModelFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.joml.Matrix4f
import org.joml.Vector3f
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFileTest {
  /** One triangle flat on the floor, with whole numbers for texture positions and a picture of 3 bytes. */
  private fun file(node: String = "", material: String = "", corner: Int = 2, skinned: Boolean = false, bone: String = "", more: String = ""): ByteArray {
    val data = ByteBuffer.allocate(124).order(ByteOrder.LITTLE_ENDIAN)
    floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 1f, 0f, 0f).forEach { data.putFloat(it) }
    intArrayOf(0, 0, 0, 65535, 65535, 0).forEach { data.putShort(it.toShort()) }
    intArrayOf(0, 1, corner).forEach { data.putShort(it.toShort()) }
    data.put(byteArrayOf(7, 8, 9))
    // Every corner hangs on the first of two bones, or none (the last).
    data.position(60)
    data.put(ByteArray(12))
    repeat(3) { corner -> repeat(4) { data.putFloat(if (it == 0 && corner < 2) 1f else 0f) } }
    val skin = if (skinned) ""","skin":0""" else ""
    val json =
        """{"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"children":[1,2]$node},{"mesh":0$skin},
        {"translation":[0,5,0]$bone}],$more"skins":[{"joints":[2]}],
        "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1,"JOINTS_0":3,"WEIGHTS_0":4},"indices":2,"material":0}]}],
        "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0}}$material}],
        "textures":[{"extensions":{"KHR_texture_basisu":{"source":0}}}],"images":[{"bufferView":3}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
        {"bufferView":1,"componentType":5123,"normalized":true,"count":3,"type":"VEC2"},
        {"bufferView":2,"componentType":5123,"count":3,"type":"SCALAR"},
        {"bufferView":4,"componentType":5121,"count":3,"type":"VEC4"},
        {"bufferView":5,"componentType":5126,"count":3,"type":"VEC4"}],
        "bufferViews":[{"buffer":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12},
        {"buffer":0,"byteOffset":48,"byteLength":6},{"buffer":0,"byteOffset":54,"byteLength":3},
        {"buffer":0,"byteOffset":60,"byteLength":12},{"buffer":0,"byteOffset":72,"byteLength":48}],
        "buffers":[{"byteLength":124}]}"""
    val text = json.padEnd((json.length + 3) / 4 * 4).toByteArray()
    return ByteBuffer.allocate(28 + text.size + 124).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0x46546C67).putInt(2).putInt(capacity()).putInt(text.size).putInt(0x4E4F534A).put(text)
      putInt(124).putInt(0x004E4942).put(data.array())
    }.array()
  }

  /** Where [part]'s corners are in the whole model. */
  private fun corners(model: ModelFile, part: ModelFile.Part, moved: Map<String, Matrix4f?> = emptyMap()) =
      part.vertices.toList().chunked(8).flatMap { v ->
        val at = Vector3f(v[0], v[1], v[2])
        part.node?.let { model.places(moved)[it]!!.transformPosition(at) }
        listOf(at.x, at.y, at.z)
      }.toFloatArray()

  @Test
  fun `a model is read with its parts in place`() {
    val model = ModelFile.read(file(node = ""","translation":[0,2,0],"scale":[3,3,3]"""))
    val part = model.parts.single()
    assertArrayEquals(floatArrayOf(0f, 2f, 0f, 0f, 2f, 3f, 3f, 2f, 0f), corners(model, part), 1e-5f)
    assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f, 1f, 0f), part.vertices.toList().chunked(8).flatMap { it.subList(3, 5) }.toFloatArray(), 1e-5f)
    assertArrayEquals(intArrayOf(0, 1, 2), part.order)
    assertEquals(0, part.picture)
    assertArrayEquals(byteArrayOf(7, 8, 9), model.pictures.single())
    assertEquals(false, part.seeThrough)
    assertTrue(ModelFile.read(file(material = ""","alphaMode":"BLEND"""")).parts.single().seeThrough)
  }

  @Test
  fun `the headset moves and hides a part, with what is on it`() {
    val model = ModelFile.read(file(node = ""","name":"trigger","translation":[0,2,0]"""))
    val part = model.parts.single()
    // Its place replaces the one in the file.
    assertArrayEquals(
        floatArrayOf(0f, 0f, 5f, 0f, 0f, 6f, 1f, 0f, 5f), corners(model, part, mapOf("trigger" to Matrix4f().translation(0f, 0f, 5f))), 1e-5f)
    assertNull(model.places(mapOf("trigger" to null))[part.node!!])
    assertNotNull(model.places(mapOf("another" to null))[part.node!!])
  }

  @Test
  fun `a skeleton moves what hangs on it`() {
    // As in a Quest's controllers: the turn that the bone and the mesh share isn't added twice.
    val model = ModelFile.read(file(node = ""","rotation":[0,1,0,0]""", skinned = true))
    val part = model.parts.single()
    assertNotNull(part.node)
    val at = corners(model, part)
    assertArrayEquals(floatArrayOf(0f, 5f, 0f, 0f, 5f, -1f), at.copyOf(6), 1e-5f)
  }

  @Test
  fun `a model that doesn't say which way it faces is worked out`() {
    val part = ModelFile.read(file()).parts.single()
    for (i in 0..2) assertTrue(part.vertices[i * 8 + 6] > 0) // Up.
  }

  @Test
  fun `a button goes in as far as it is pressed`() {
    // The file's own movement of it goes from (0, 0, 0) by (0, 0, 1) to (1, 0, 0).
    val moves = """"animations":[{"samplers":[{"input":0,"output":0}],"channels":[{"sampler":0,"target":{"node":2,"path":"translation"}}]}],"""
    fun at(name: String, trigger: Float = 0f, main: Float = 0f, x: Float = 0f, y: Float = 0f): Matrix4f {
      val model = ModelFile.read(file(skinned = true, bone = ""","name":"$name"""", more = moves))
      val moved = model.pressed(trigger, 0f, main, 0f, 0f, x, y)
      return model.places(moved)[model.nodes.indexOfFirst { it.name == name }]!!
    }
    val rest = at("b_button_a").getTranslation(Vector3f())
    assertEquals(5f, rest.y, 1e-5f)
    // The furthest of the three from there.
    assertEquals(0f, at("b_button_a", main = 1f).getTranslation(Vector3f()).y, 1e-5f)
    assertEquals(2.5f, at("b_trigger_front", trigger = 0.5f).getTranslation(Vector3f()).y, 1e-5f)
    // Another button does nothing to it.
    assertEquals(5f, at("b_trigger_front", main = 1f).getTranslation(Vector3f()).y, 1e-5f)
    // A stick's top (-y) leans to the front (-z) and to the right (-x, as it is upside down).
    assertTrue(at("b_thumbstick", y = 1f).transformDirection(Vector3f(0f, -1f, 0f)).z < -0.3f)
    assertTrue(at("b_thumbstick", x = 1f).transformDirection(Vector3f(0f, -1f, 0f)).x < -0.3f)
  }

  @Test
  fun `a broken file is refused`() {
    val good = file()
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(ByteArray(40)) }
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(file(corner = 9)) }
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(file(node = ""","children":[0]""")) }
    assertThrows(IndexOutOfBoundsException::class.java) { ModelFile.read(good.copyOf(good.size - 90)) }
  }
}
