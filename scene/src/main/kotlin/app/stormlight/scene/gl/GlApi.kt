package app.stormlight.scene.gl

import java.nio.ByteBuffer

/**
 * The OpenGL calls the scene uses, which desktop OpenGL 4.3 and OpenGL ES 3.2 both have. Each
 * version of the app gives its own [GlApi] to [GL.api] before drawing, and the scene code calls the
 * plain functions below, so it reads like ordinary OpenGL.
 */
interface GlApi {
  fun glEnable(cap: Int)
  fun glDisable(cap: Int)
  fun glBindTexture(target: Int, texture: Int)
  fun glBindFramebuffer(target: Int, framebuffer: Int)
  fun glDepthMask(flag: Boolean)
  fun glTexParameteri(target: Int, name: Int, value: Int)
  fun glTexParameterf(target: Int, name: Int, value: Float)
  fun glBindVertexArray(array: Int)
  fun glBindBuffer(target: Int, buffer: Int)
  fun glRenderbufferStorageMultisample(target: Int, samples: Int, format: Int, width: Int, height: Int)
  fun glGenFramebuffers(): Int
  fun glGenBuffers(): Int
  fun glGenVertexArrays(): Int
  fun glGenTextures(): Int
  fun glGenRenderbuffers(into: IntArray)
  fun glFramebufferRenderbuffer(target: Int, attachment: Int, renderbufferTarget: Int, renderbuffer: Int)
  fun glFramebufferTexture2D(target: Int, attachment: Int, textureTarget: Int, texture: Int, level: Int)
  fun glDeleteFramebuffers(framebuffer: Int)
  fun glDeleteBuffers(buffer: Int)
  fun glDeleteVertexArrays(array: Int)
  fun glDeleteRenderbuffers(renderbuffers: IntArray)
  fun glDeleteTextures(texture: Int)
  fun glClearColor(r: Float, g: Float, b: Float, a: Float)
  fun glBufferData(target: Int, data: FloatArray, usage: Int)
  fun glBufferData(target: Int, data: IntArray, usage: Int)
  fun glBindRenderbuffer(target: Int, renderbuffer: Int)
  fun glViewport(x: Int, y: Int, width: Int, height: Int)
  fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Long)
  fun glEnableVertexAttribArray(index: Int)
  fun glUseProgram(program: Int)
  fun glUniformMatrix4fv(location: Int, transpose: Boolean, matrix: FloatArray)
  fun glUniform4f(location: Int, x: Float, y: Float, z: Float, w: Float)
  fun glUniform1i(location: Int, value: Int)
  fun glTexStorage2D(target: Int, levels: Int, format: Int, width: Int, height: Int)
  fun glTexSubImage2D(target: Int, level: Int, x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, pixels: ByteBuffer)
  fun glCreateShader(type: Int): Int
  fun glShaderSource(shader: Int, source: String)
  fun glCompileShader(shader: Int)
  fun glGetShaderi(shader: Int, name: Int): Int
  fun glGetShaderInfoLog(shader: Int): String
  fun glDeleteShader(shader: Int)
  fun glCreateProgram(): Int
  fun glAttachShader(program: Int, shader: Int)
  fun glLinkProgram(program: Int)
  fun glGetProgrami(program: Int, name: Int): Int
  fun glGetProgramInfoLog(program: Int): String
  fun glGetUniformLocation(program: Int, name: String): Int
  fun glGenerateMipmap(target: Int)
  fun glDrawElements(mode: Int, count: Int, type: Int, offset: Long)
  fun glDrawArrays(mode: Int, first: Int, count: Int)
  fun glColorMask(r: Boolean, g: Boolean, b: Boolean, a: Boolean)
  fun glClear(mask: Int)
  fun glCheckFramebufferStatus(target: Int): Int
  fun glBlitFramebuffer(x0: Int, y0: Int, x1: Int, y1: Int, dx0: Int, dy0: Int, dx1: Int, dy1: Int, mask: Int, filter: Int)
  fun glBlendFunc(source: Int, destination: Int)
  fun glBindSampler(unit: Int, sampler: Int)
  fun glActiveTexture(texture: Int)

  /** Desktop only: premultiplied BGRA rows with no gaps, at a native [address]. */
  fun texSubImageBgra(width: Int, height: Int, address: Long) {
    throw UnsupportedOperationException("BGRA uploads are desktop only")
  }
}

object GL {
  lateinit var api: GlApi

  /** Goes before every shader: its version line, and on OpenGL ES its precision. */
  var header = "#version 430 core\n"
}

fun glEnable(cap: Int) = GL.api.glEnable(cap)
fun glDisable(cap: Int) = GL.api.glDisable(cap)
fun glBindTexture(target: Int, texture: Int) = GL.api.glBindTexture(target, texture)
fun glBindFramebuffer(target: Int, framebuffer: Int) = GL.api.glBindFramebuffer(target, framebuffer)
fun glDepthMask(flag: Boolean) = GL.api.glDepthMask(flag)
fun glTexParameteri(target: Int, name: Int, value: Int) = GL.api.glTexParameteri(target, name, value)
fun glTexParameterf(target: Int, name: Int, value: Float) = GL.api.glTexParameterf(target, name, value)
fun glBindVertexArray(array: Int) = GL.api.glBindVertexArray(array)
fun glBindBuffer(target: Int, buffer: Int) = GL.api.glBindBuffer(target, buffer)
fun glRenderbufferStorageMultisample(target: Int, samples: Int, format: Int, width: Int, height: Int) =
    GL.api.glRenderbufferStorageMultisample(target, samples, format, width, height)
fun glGenFramebuffers() = GL.api.glGenFramebuffers()
fun glGenBuffers() = GL.api.glGenBuffers()
fun glGenVertexArrays() = GL.api.glGenVertexArrays()
fun glGenTextures() = GL.api.glGenTextures()
fun glGenRenderbuffers(into: IntArray) = GL.api.glGenRenderbuffers(into)
fun glFramebufferRenderbuffer(target: Int, attachment: Int, renderbufferTarget: Int, renderbuffer: Int) =
    GL.api.glFramebufferRenderbuffer(target, attachment, renderbufferTarget, renderbuffer)
fun glFramebufferTexture2D(target: Int, attachment: Int, textureTarget: Int, texture: Int, level: Int) =
    GL.api.glFramebufferTexture2D(target, attachment, textureTarget, texture, level)
fun glDeleteFramebuffers(framebuffer: Int) = GL.api.glDeleteFramebuffers(framebuffer)
fun glDeleteBuffers(buffer: Int) = GL.api.glDeleteBuffers(buffer)
fun glDeleteVertexArrays(array: Int) = GL.api.glDeleteVertexArrays(array)
fun glDeleteRenderbuffers(renderbuffers: IntArray) = GL.api.glDeleteRenderbuffers(renderbuffers)
fun glDeleteTextures(texture: Int) = GL.api.glDeleteTextures(texture)
fun glClearColor(r: Float, g: Float, b: Float, a: Float) = GL.api.glClearColor(r, g, b, a)
fun glBufferData(target: Int, data: FloatArray, usage: Int) = GL.api.glBufferData(target, data, usage)
fun glBufferData(target: Int, data: IntArray, usage: Int) = GL.api.glBufferData(target, data, usage)
fun glBindRenderbuffer(target: Int, renderbuffer: Int) = GL.api.glBindRenderbuffer(target, renderbuffer)
fun glViewport(x: Int, y: Int, width: Int, height: Int) = GL.api.glViewport(x, y, width, height)
fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Long) =
    GL.api.glVertexAttribPointer(index, size, type, normalized, stride, offset)
fun glEnableVertexAttribArray(index: Int) = GL.api.glEnableVertexAttribArray(index)
fun glUseProgram(program: Int) = GL.api.glUseProgram(program)
fun glUniformMatrix4fv(location: Int, transpose: Boolean, matrix: FloatArray) =
    GL.api.glUniformMatrix4fv(location, transpose, matrix)
fun glUniform4f(location: Int, x: Float, y: Float, z: Float, w: Float) = GL.api.glUniform4f(location, x, y, z, w)
fun glUniform1i(location: Int, value: Int) = GL.api.glUniform1i(location, value)
fun glTexStorage2D(target: Int, levels: Int, format: Int, width: Int, height: Int) =
    GL.api.glTexStorage2D(target, levels, format, width, height)
fun glTexSubImage2D(target: Int, level: Int, x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, pixels: ByteBuffer) =
    GL.api.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels)
fun glCreateShader(type: Int) = GL.api.glCreateShader(type)
fun glShaderSource(shader: Int, source: String) = GL.api.glShaderSource(shader, source)
fun glCompileShader(shader: Int) = GL.api.glCompileShader(shader)
fun glGetShaderi(shader: Int, name: Int) = GL.api.glGetShaderi(shader, name)
fun glGetShaderInfoLog(shader: Int) = GL.api.glGetShaderInfoLog(shader)
fun glDeleteShader(shader: Int) = GL.api.glDeleteShader(shader)
fun glCreateProgram() = GL.api.glCreateProgram()
fun glAttachShader(program: Int, shader: Int) = GL.api.glAttachShader(program, shader)
fun glLinkProgram(program: Int) = GL.api.glLinkProgram(program)
fun glGetProgrami(program: Int, name: Int) = GL.api.glGetProgrami(program, name)
fun glGetProgramInfoLog(program: Int) = GL.api.glGetProgramInfoLog(program)
fun glGetUniformLocation(program: Int, name: String) = GL.api.glGetUniformLocation(program, name)
fun glGenerateMipmap(target: Int) = GL.api.glGenerateMipmap(target)
fun glDrawElements(mode: Int, count: Int, type: Int, offset: Long) = GL.api.glDrawElements(mode, count, type, offset)
fun glDrawArrays(mode: Int, first: Int, count: Int) = GL.api.glDrawArrays(mode, first, count)
fun glColorMask(r: Boolean, g: Boolean, b: Boolean, a: Boolean) = GL.api.glColorMask(r, g, b, a)
fun glClear(mask: Int) = GL.api.glClear(mask)
fun glCheckFramebufferStatus(target: Int) = GL.api.glCheckFramebufferStatus(target)
fun glBlitFramebuffer(x0: Int, y0: Int, x1: Int, y1: Int, dx0: Int, dy0: Int, dx1: Int, dy1: Int, mask: Int, filter: Int) =
    GL.api.glBlitFramebuffer(x0, y0, x1, y1, dx0, dy0, dx1, dy1, mask, filter)
fun glBlendFunc(source: Int, destination: Int) = GL.api.glBlendFunc(source, destination)
fun glBindSampler(unit: Int, sampler: Int) = GL.api.glBindSampler(unit, sampler)
fun glActiveTexture(texture: Int) = GL.api.glActiveTexture(texture)

// The same numbers in OpenGL and OpenGL ES.
const val GL_FALSE = 0
const val GL_TRUE = 1
const val GL_POINTS = 0x0000
const val GL_TRIANGLES = 0x0004
const val GL_ONE = 1
const val GL_ONE_MINUS_SRC_ALPHA = 0x0303
const val GL_DEPTH_BUFFER_BIT = 0x0100
const val GL_COLOR_BUFFER_BIT = 0x4000
const val GL_CULL_FACE = 0x0B44
const val GL_DEPTH_TEST = 0x0B71
const val GL_STENCIL_TEST = 0x0B90
const val GL_BLEND = 0x0BE2
const val GL_SCISSOR_TEST = 0x0C11
const val GL_TEXTURE_2D = 0x0DE1
const val GL_UNSIGNED_BYTE = 0x1401
const val GL_UNSIGNED_INT = 0x1405
const val GL_FLOAT = 0x1406
const val GL_RGBA = 0x1908
const val GL_NEAREST = 0x2600
const val GL_LINEAR = 0x2601
const val GL_LINEAR_MIPMAP_LINEAR = 0x2703
const val GL_TEXTURE_MAG_FILTER = 0x2800
const val GL_TEXTURE_MIN_FILTER = 0x2801
const val GL_TEXTURE_WRAP_S = 0x2802
const val GL_TEXTURE_WRAP_T = 0x2803
const val GL_BGRA = 0x80E1
const val GL_CLAMP_TO_EDGE = 0x812F
const val GL_REPEAT = 0x2901
const val GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367
const val GL_TEXTURE0 = 0x84C0
const val GL_TEXTURE1 = 0x84C1
const val GL_TEXTURE_MAX_ANISOTROPY = 0x84FE
const val GL_PROGRAM_POINT_SIZE = 0x8642
const val GL_ARRAY_BUFFER = 0x8892
const val GL_ELEMENT_ARRAY_BUFFER = 0x8893
const val GL_STATIC_DRAW = 0x88E4
const val GL_DYNAMIC_DRAW = 0x88E8
const val GL_FRAGMENT_SHADER = 0x8B30
const val GL_VERTEX_SHADER = 0x8B31
const val GL_COMPILE_STATUS = 0x8B81
const val GL_LINK_STATUS = 0x8B82
const val GL_SRGB8_ALPHA8 = 0x8C43
const val GL_READ_FRAMEBUFFER = 0x8CA8
const val GL_DRAW_FRAMEBUFFER = 0x8CA9
const val GL_DEPTH_COMPONENT32F = 0x8CAC
const val GL_FRAMEBUFFER_COMPLETE = 0x8CD5
const val GL_COLOR_ATTACHMENT0 = 0x8CE0
const val GL_DEPTH_ATTACHMENT = 0x8D00
const val GL_FRAMEBUFFER = 0x8D40
const val GL_RENDERBUFFER = 0x8D41
const val GL_FRAMEBUFFER_SRGB = 0x8DB9
