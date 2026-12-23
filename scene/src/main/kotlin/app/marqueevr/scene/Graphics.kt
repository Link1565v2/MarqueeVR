package app.marqueevr.scene

import app.marqueevr.scene.gl.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.joml.Matrix4f
import org.joml.Vector4f

class Program(vertex: String, fragment: String) {
  private val id = glCreateProgram()
  private val locations = HashMap<String, Int>()

  init {
    val shaders =
        listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment).map { (type, source) ->
          val shader = glCreateShader(type)
          glShaderSource(shader, GL.header + source)
          glCompileShader(shader)
          check(glGetShaderi(shader, GL_COMPILE_STATUS) == GL_TRUE) { glGetShaderInfoLog(shader) }
          glAttachShader(id, shader)
          shader
        }
    glLinkProgram(id)
    check(glGetProgrami(id, GL_LINK_STATUS) == GL_TRUE) { glGetProgramInfoLog(id) }
    shaders.forEach(::glDeleteShader)
  }

  private fun at(name: String) = locations.getOrPut(name) { glGetUniformLocation(id, name) }

  fun use() = glUseProgram(id)

  fun set(name: String, x: Float, y: Float, z: Float, w: Float) = glUniform4f(at(name), x, y, z, w)

  fun set(name: String, value: Vector4f) = set(name, value.x, value.y, value.z, value.w)

  private val matrixValues = FloatArray(16)

  fun set(name: String, matrix: Matrix4f) = glUniformMatrix4fv(at(name), false, matrix.get(matrixValues))

  fun set(name: String, unit: Int) = glUniform1i(at(name), unit)
}

/** Vertices with any number of float attributes, such as position (3) then texture position (2). */
class VertexBuffer(private vararg val sizes: Int) {
  private val array = glGenVertexArrays()
  private val buffer = glGenBuffers()
  private val indices = glGenBuffers()
  private var count = 0
  private var indexed = false

  init {
    glBindVertexArray(array)
    glBindBuffer(GL_ARRAY_BUFFER, buffer)
    var offset = 0L
    sizes.forEachIndexed { i, size ->
      glEnableVertexAttribArray(i)
      glVertexAttribPointer(i, size, GL_FLOAT, false, sizes.sum() * 4, offset)
      offset += size * 4
    }
  }

  fun upload(vertices: FloatArray, order: IntArray? = null) {
    glBindVertexArray(array)
    glBindBuffer(GL_ARRAY_BUFFER, buffer)
    glBufferData(GL_ARRAY_BUFFER, vertices, GL_DYNAMIC_DRAW)
    indexed = order != null
    count = order?.size ?: (vertices.size / sizes.sum())
    if (order != null) {
      glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices)
      glBufferData(GL_ELEMENT_ARRAY_BUFFER, order, GL_STATIC_DRAW)
    }
  }

  fun draw(mode: Int = GL_TRIANGLES) {
    glBindVertexArray(array)
    if (indexed) glDrawElements(mode, count, GL_UNSIGNED_INT, 0L) else glDrawArrays(mode, 0, count)
  }
}

/** An sRGB picture with smaller copies for smooth scaling. Its first row is the top. */
class Picture(val width: Int, val height: Int) {
  val id = glGenTextures()
  private val levels = 32 - Integer.numberOfLeadingZeros(maxOf(width, height))

  init {
    glBindTexture(GL_TEXTURE_2D, id)
    glTexStorage2D(GL_TEXTURE_2D, levels, GL_SRGB8_ALPHA8, width, height)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY, 8f)
  }

  /** [pixels] is the address of premultiplied BGRA rows with no gaps. */
  fun upload(pixels: Long) {
    glBindTexture(GL_TEXTURE_2D, id)
    GL.api.texSubImageBgra(width, height, pixels)
    updateMips()
  }

  /** [pixels] holds premultiplied RGBA rows with no gaps. */
  fun upload(pixels: ByteBuffer) {
    glBindTexture(GL_TEXTURE_2D, id)
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
    updateMips()
  }

  fun updateMips() {
    glBindTexture(GL_TEXTURE_2D, id)
    glGenerateMipmap(GL_TEXTURE_2D)
  }

  fun delete() = glDeleteTextures(id)

  companion object {
    fun solid(argb: Int) =
        Picture(1, 1).apply {
          val pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
          pixel.put((argb shr 16).toByte()).put((argb shr 8).toByte()).put(argb.toByte()).put((argb ushr 24).toByte())
          pixel.flip()
          upload(pixel)
        }
  }
}

/** A smoothed (4x multisampled) picture to draw one eye into. */
class EyeTarget(val width: Int, val height: Int) {
  private val framebuffer = glGenFramebuffers()
  private val buffers = IntArray(2).also(::glGenRenderbuffers)

  init {
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
    glBindRenderbuffer(GL_RENDERBUFFER, buffers[0])
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, 4, GL_SRGB8_ALPHA8, width, height)
    glFramebufferRenderbuffer(
        GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, buffers[0])
    glBindRenderbuffer(GL_RENDERBUFFER, buffers[1])
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, 4, GL_DEPTH_COMPONENT32F, width, height)
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, buffers[1])
    check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
  }

  fun begin() {
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
    glViewport(0, 0, width, height)
  }

  /** Copies the finished picture into another framebuffer of the same size. */
  fun resolveTo(target: Int) {
    glEnable(GL_FRAMEBUFFER_SRGB)
    blit(framebuffer, target, width, height)
  }

  fun delete() {
    glDeleteFramebuffers(framebuffer)
    glDeleteRenderbuffers(buffers)
  }
}

fun blit(from: Int, to: Int, width: Int, height: Int) {
  glBindFramebuffer(GL_READ_FRAMEBUFFER, from)
  glBindFramebuffer(GL_DRAW_FRAMEBUFFER, to)
  glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST)
}

fun framebufferFor(texture: Int): Int {
  val framebuffer = glGenFramebuffers()
  glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
  glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
  return framebuffer
}
