package app.stormlight.xr

import android.opengl.GLES30 as G
import android.util.Log
import app.stormlight.scene.gl.GL_FRAMEBUFFER_SRGB
import app.stormlight.scene.gl.GL_PROGRAM_POINT_SIZE
import app.stormlight.scene.gl.GL_TEXTURE_MAX_ANISOTROPY
import app.stormlight.scene.gl.GlApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * The shared scene's OpenGL calls, on OpenGL ES 3.2. Made on the graphics thread, once its context
 * is current. The few desktop-only switches are passed on only where the chip has them.
 */
class EsGl : GlApi {
  private val extensions = G.glGetString(G.GL_EXTENSIONS).orEmpty().split(' ').toSet()

  /** Whether sRGB writing can be switched off, to store a picture as it is (EXT_sRGB_write_control). */
  val srgbSwitch = "GL_EXT_sRGB_write_control" in extensions
  private val anisotropy = "GL_EXT_texture_filter_anisotropic" in extensions

  init {
    Log.i("StormLightXr", "sRGB switch: $srgbSwitch, anisotropy: $anisotropy")
  }

  private var floats: FloatBuffer = direct(1 shl 16).asFloatBuffer()
  private var ints: IntBuffer = direct(1 shl 14).asIntBuffer()
  private val one = IntArray(1)

  private fun direct(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

  private fun switchable(cap: Int) =
      when (cap) {
        GL_FRAMEBUFFER_SRGB -> srgbSwitch
        GL_PROGRAM_POINT_SIZE -> false // Always on in OpenGL ES.
        else -> true
      }

  override fun glEnable(cap: Int) {
    if (switchable(cap)) G.glEnable(cap)
  }

  override fun glDisable(cap: Int) {
    if (switchable(cap)) G.glDisable(cap)
  }

  override fun glBindTexture(target: Int, texture: Int) = G.glBindTexture(target, texture)
  override fun glBindFramebuffer(target: Int, framebuffer: Int) = G.glBindFramebuffer(target, framebuffer)
  override fun glDepthMask(flag: Boolean) = G.glDepthMask(flag)
  override fun glTexParameteri(target: Int, name: Int, value: Int) = G.glTexParameteri(target, name, value)

  override fun glTexParameterf(target: Int, name: Int, value: Float) {
    if (name != GL_TEXTURE_MAX_ANISOTROPY || anisotropy) G.glTexParameterf(target, name, value)
  }

  override fun glBindVertexArray(array: Int) = G.glBindVertexArray(array)
  override fun glBindBuffer(target: Int, buffer: Int) = G.glBindBuffer(target, buffer)
  override fun glRenderbufferStorageMultisample(target: Int, samples: Int, format: Int, width: Int, height: Int) =
      G.glRenderbufferStorageMultisample(target, samples, format, width, height)

  private inline fun gen(make: (IntArray) -> Unit): Int {
    make(one)
    return one[0]
  }

  override fun glGenFramebuffers() = gen { G.glGenFramebuffers(1, it, 0) }
  override fun glGenBuffers() = gen { G.glGenBuffers(1, it, 0) }
  override fun glGenVertexArrays() = gen { G.glGenVertexArrays(1, it, 0) }
  override fun glGenTextures() = gen { G.glGenTextures(1, it, 0) }
  override fun glGenRenderbuffers(into: IntArray) = G.glGenRenderbuffers(into.size, into, 0)
  override fun glFramebufferRenderbuffer(target: Int, attachment: Int, renderbufferTarget: Int, renderbuffer: Int) =
      G.glFramebufferRenderbuffer(target, attachment, renderbufferTarget, renderbuffer)
  override fun glFramebufferTexture2D(target: Int, attachment: Int, textureTarget: Int, texture: Int, level: Int) =
      G.glFramebufferTexture2D(target, attachment, textureTarget, texture, level)
  override fun glDeleteFramebuffers(framebuffer: Int) = G.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
  override fun glDeleteBuffers(buffer: Int) = G.glDeleteBuffers(1, intArrayOf(buffer), 0)
  override fun glDeleteVertexArrays(array: Int) = G.glDeleteVertexArrays(1, intArrayOf(array), 0)
  override fun glDeleteRenderbuffers(renderbuffers: IntArray) = G.glDeleteRenderbuffers(renderbuffers.size, renderbuffers, 0)
  override fun glDeleteTextures(texture: Int) = G.glDeleteTextures(1, intArrayOf(texture), 0)
  override fun glClearColor(r: Float, g: Float, b: Float, a: Float) = G.glClearColor(r, g, b, a)

  override fun glBufferData(target: Int, data: FloatArray, usage: Int) {
    if (floats.capacity() < data.size) floats = direct(Integer.highestOneBit(data.size) * 8).asFloatBuffer()
    floats.clear()
    floats.put(data).flip()
    G.glBufferData(target, data.size * 4, floats, usage)
  }

  override fun glBufferData(target: Int, data: IntArray, usage: Int) {
    if (ints.capacity() < data.size) ints = direct(Integer.highestOneBit(data.size) * 8).asIntBuffer()
    ints.clear()
    ints.put(data).flip()
    G.glBufferData(target, data.size * 4, ints, usage)
  }

  override fun glBindRenderbuffer(target: Int, renderbuffer: Int) = G.glBindRenderbuffer(target, renderbuffer)
  override fun glViewport(x: Int, y: Int, width: Int, height: Int) = G.glViewport(x, y, width, height)
  override fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Long) =
      G.glVertexAttribPointer(index, size, type, normalized, stride, offset.toInt())
  override fun glEnableVertexAttribArray(index: Int) = G.glEnableVertexAttribArray(index)
  override fun glUseProgram(program: Int) = G.glUseProgram(program)
  override fun glUniformMatrix4fv(location: Int, transpose: Boolean, matrix: FloatArray) =
      G.glUniformMatrix4fv(location, 1, transpose, matrix, 0)
  override fun glUniform4f(location: Int, x: Float, y: Float, z: Float, w: Float) = G.glUniform4f(location, x, y, z, w)
  override fun glUniform1i(location: Int, value: Int) = G.glUniform1i(location, value)
  override fun glTexStorage2D(target: Int, levels: Int, format: Int, width: Int, height: Int) =
      G.glTexStorage2D(target, levels, format, width, height)
  override fun glTexSubImage2D(target: Int, level: Int, x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, pixels: ByteBuffer) =
      G.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels)
  override fun glCreateShader(type: Int) = G.glCreateShader(type)
  override fun glShaderSource(shader: Int, source: String) = G.glShaderSource(shader, source)
  override fun glCompileShader(shader: Int) = G.glCompileShader(shader)
  override fun glGetShaderi(shader: Int, name: Int) = gen { G.glGetShaderiv(shader, name, it, 0) }
  override fun glGetShaderInfoLog(shader: Int): String = G.glGetShaderInfoLog(shader)
  override fun glDeleteShader(shader: Int) = G.glDeleteShader(shader)
  override fun glCreateProgram() = G.glCreateProgram()
  override fun glAttachShader(program: Int, shader: Int) = G.glAttachShader(program, shader)
  override fun glLinkProgram(program: Int) = G.glLinkProgram(program)
  override fun glGetProgrami(program: Int, name: Int) = gen { G.glGetProgramiv(program, name, it, 0) }
  override fun glGetProgramInfoLog(program: Int): String = G.glGetProgramInfoLog(program)
  override fun glGetUniformLocation(program: Int, name: String) = G.glGetUniformLocation(program, name)
  override fun glGenerateMipmap(target: Int) = G.glGenerateMipmap(target)
  override fun glDrawElements(mode: Int, count: Int, type: Int, offset: Long) = G.glDrawElements(mode, count, type, offset.toInt())
  override fun glDrawArrays(mode: Int, first: Int, count: Int) = G.glDrawArrays(mode, first, count)
  override fun glColorMask(r: Boolean, g: Boolean, b: Boolean, a: Boolean) = G.glColorMask(r, g, b, a)
  override fun glClear(mask: Int) = G.glClear(mask)
  override fun glCheckFramebufferStatus(target: Int) = G.glCheckFramebufferStatus(target)
  override fun glBlitFramebuffer(x0: Int, y0: Int, x1: Int, y1: Int, dx0: Int, dy0: Int, dx1: Int, dy1: Int, mask: Int, filter: Int) =
      G.glBlitFramebuffer(x0, y0, x1, y1, dx0, dy0, dx1, dy1, mask, filter)
  override fun glBlendFunc(source: Int, destination: Int) = G.glBlendFunc(source, destination)
  override fun glBindSampler(unit: Int, sampler: Int) = G.glBindSampler(unit, sampler)
  override fun glActiveTexture(texture: Int) = G.glActiveTexture(texture)

  companion object {
    /** OpenGL ES 3.2's shader language, with full precision as on the PC. */
    const val HEADER = "#version 320 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n"
  }
}
