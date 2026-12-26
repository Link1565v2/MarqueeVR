package app.stormlight

import app.stormlight.scene.ControllerModel
import app.stormlight.scene.ModelFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFileTest {
  /** One triangle flat on the floor, with whole numbers for texture positions and a picture of 3 bytes. */
  private fun file(node: String = "", material: String = "", corner: Int = 2): ByteArray {
    val data = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
    floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 1f, 0f, 0f).forEach { data.putFloat(it) }
    intArrayOf(0, 0, 0, 65535, 65535, 0).forEach { data.putShort(it.toShort()) }
    intArrayOf(0, 1, corner).forEach { data.putShort(it.toShort()) }
    data.put(byteArrayOf(7, 8, 9))
    val json =
        """{"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"children":[1]$node},{"mesh":0}],
        "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2,"material":0}]}],
        "materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0}}$material}],
        "textures":[{"extensions":{"KHR_texture_basisu":{"source":0}}}],"images":[{"bufferView":3}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
        {"bufferView":1,"componentType":5123,"normalized":true,"count":3,"type":"VEC2"},
        {"bufferView":2,"componentType":5123,"count":3,"type":"SCALAR"}],
        "bufferViews":[{"buffer":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12},
        {"buffer":0,"byteOffset":48,"byteLength":6},{"buffer":0,"byteOffset":54,"byteLength":3}],
        "buffers":[{"byteLength":60}]}"""
    val text = json.padEnd((json.length + 3) / 4 * 4).toByteArray()
    return ByteBuffer.allocate(28 + text.size + 60).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0x46546C67).putInt(2).putInt(capacity()).putInt(text.size).putInt(0x4E4F534A).put(text)
      putInt(60).putInt(0x004E4942).put(data.array())
    }.array()
  }

  @Test
  fun `a model is read with its parts in place`() {
    val model = ModelFile.read(file(node = ""","translation":[0,2,0],"scale":[3,3,3]"""))
    val part = model.parts.single()
    assertArrayEquals(floatArrayOf(0f, 2f, 0f, 0f, 0f, 0f, 2f, 3f, 0f, 1f, 3f, 2f, 0f, 1f, 0f), part.vertices, 1e-5f)
    assertArrayEquals(intArrayOf(0, 1, 2), part.order)
    assertEquals(0, part.picture)
    assertArrayEquals(byteArrayOf(7, 8, 9), model.pictures.single())
    assertEquals(false, part.seeThrough)
    assertTrue(ModelFile.read(file(material = ""","alphaMode":"BLEND"""")).parts.single().seeThrough)
  }

  @Test
  fun `without a picture, what faces up is lit`() {
    val shaded = ControllerModel.shaded(ModelFile.read(file()).parts.single())
    for (i in 0..2) assertEquals(0f, shaded[i * 5 + 4], 1e-5f)
  }

  @Test
  fun `a broken file is refused`() {
    val good = file()
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(ByteArray(40)) }
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(file(corner = 9)) }
    assertThrows(IllegalArgumentException::class.java) { ModelFile.read(file(node = ""","children":[0]""")) }
    assertThrows(IndexOutOfBoundsException::class.java) { ModelFile.read(good.copyOf(good.size - 30)) }
  }
}
