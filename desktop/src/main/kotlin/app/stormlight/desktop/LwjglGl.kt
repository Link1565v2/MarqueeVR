package app.stormlight.desktop

import app.stormlight.scene.gl.GlApi
import java.nio.ByteBuffer
import org.lwjgl.opengl.GL43C

/** The shared scene's OpenGL calls, on the PC's OpenGL 4.5 through LWJGL. */
object LwjglGl : GlApi {
  override fun glEnable(cap: Int) = GL43C.glEnable(cap)
  override fun glDisable(cap: Int) = GL43C.glDisable(cap)
  override fun glBindTexture(target: Int, texture: Int) = GL43C.glBindTexture(target, texture)
  override fun glBindFramebuffer(target: Int, framebuffer: Int) = GL43C.glBindFramebuffer(target, framebuffer)
  override fun glDepthMask(flag: Boolean) = GL43C.glDepthMask(flag)
  override fun glTexParameteri(target: Int, name: Int, value: Int) = GL43C.glTexParameteri(target, name, value)
  override fun glTexParameterf(target: Int, name: Int, value: Float) = GL43C.glTexParameterf(target, name, value)
  override fun glBindVertexArray(array: Int) = GL43C.glBindVertexArray(array)
  override fun glBindBuffer(target: Int, buffer: Int) = GL43C.glBindBuffer(target, buffer)
  override fun glRenderbufferStorageMultisample(target: Int, samples: Int, format: Int, width: Int, height: Int) =
      GL43C.glRenderbufferStorageMultisample(target, samples, format, width, height)
  override fun glGenFramebuffers() = GL43C.glGenFramebuffers()
  override fun glGenBuffers() = GL43C.glGenBuffers()
  override fun glGenVertexArrays() = GL43C.glGenVertexArrays()
  override fun glGenTextures() = GL43C.glGenTextures()
  override fun glGenRenderbuffers(into: IntArray) = GL43C.glGenRenderbuffers(into)
  override fun glFramebufferRenderbuffer(target: Int, attachment: Int, renderbufferTarget: Int, renderbuffer: Int) =
      GL43C.glFramebufferRenderbuffer(target, attachment, renderbufferTarget, renderbuffer)
  override fun glFramebufferTexture2D(target: Int, attachment: Int, textureTarget: Int, texture: Int, level: Int) =
      GL43C.glFramebufferTexture2D(target, attachment, textureTarget, texture, level)
  override fun glDeleteFramebuffers(framebuffer: Int) = GL43C.glDeleteFramebuffers(framebuffer)
  override fun glDeleteBuffers(buffer: Int) = GL43C.glDeleteBuffers(buffer)
  override fun glDeleteVertexArrays(array: Int) = GL43C.glDeleteVertexArrays(array)
  override fun glDeleteRenderbuffers(renderbuffers: IntArray) = GL43C.glDeleteRenderbuffers(renderbuffers)
  override fun glDeleteTextures(texture: Int) = GL43C.glDeleteTextures(texture)
  override fun glClearColor(r: Float, g: Float, b: Float, a: Float) = GL43C.glClearColor(r, g, b, a)
  override fun glBufferData(target: Int, data: FloatArray, usage: Int) = GL43C.glBufferData(target, data, usage)
  override fun glBufferData(target: Int, data: IntArray, usage: Int) = GL43C.glBufferData(target, data, usage)
  override fun glBindRenderbuffer(target: Int, renderbuffer: Int) = GL43C.glBindRenderbuffer(target, renderbuffer)
  override fun glViewport(x: Int, y: Int, width: Int, height: Int) = GL43C.glViewport(x, y, width, height)
  override fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Long) =
      GL43C.glVertexAttribPointer(index, size, type, normalized, stride, offset)
  override fun glEnableVertexAttribArray(index: Int) = GL43C.glEnableVertexAttribArray(index)
  override fun glUseProgram(program: Int) = GL43C.glUseProgram(program)
  override fun glUniformMatrix4fv(location: Int, transpose: Boolean, matrix: FloatArray) =
      GL43C.glUniformMatrix4fv(location, transpose, matrix)
  override fun glUniform4f(location: Int, x: Float, y: Float, z: Float, w: Float) = GL43C.glUniform4f(location, x, y, z, w)
  override fun glUniform1i(location: Int, value: Int) = GL43C.glUniform1i(location, value)
  override fun glTexStorage2D(target: Int, levels: Int, format: Int, width: Int, height: Int) =
      GL43C.glTexStorage2D(target, levels, format, width, height)
  override fun glTexSubImage2D(target: Int, level: Int, x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, pixels: ByteBuffer) =
      GL43C.glTexSubImage2D(target, level, x, y, width, height, format, type, pixels)
  override fun glCreateShader(type: Int) = GL43C.glCreateShader(type)
  override fun glShaderSource(shader: Int, source: String) = GL43C.glShaderSource(shader, source)
  override fun glCompileShader(shader: Int) = GL43C.glCompileShader(shader)
  override fun glGetShaderi(shader: Int, name: Int) = GL43C.glGetShaderi(shader, name)
  override fun glGetShaderInfoLog(shader: Int): String = GL43C.glGetShaderInfoLog(shader)
  override fun glDeleteShader(shader: Int) = GL43C.glDeleteShader(shader)
  override fun glCreateProgram() = GL43C.glCreateProgram()
  override fun glAttachShader(program: Int, shader: Int) = GL43C.glAttachShader(program, shader)
  override fun glLinkProgram(program: Int) = GL43C.glLinkProgram(program)
  override fun glGetProgrami(program: Int, name: Int) = GL43C.glGetProgrami(program, name)
  override fun glGetProgramInfoLog(program: Int): String = GL43C.glGetProgramInfoLog(program)
  override fun glGetUniformLocation(program: Int, name: String) = GL43C.glGetUniformLocation(program, name)
  override fun glGenerateMipmap(target: Int) = GL43C.glGenerateMipmap(target)
  override fun glDrawElements(mode: Int, count: Int, type: Int, offset: Long) = GL43C.glDrawElements(mode, count, type, offset)
  override fun glDrawArrays(mode: Int, first: Int, count: Int) = GL43C.glDrawArrays(mode, first, count)
  override fun glColorMask(r: Boolean, g: Boolean, b: Boolean, a: Boolean) = GL43C.glColorMask(r, g, b, a)
  override fun glClear(mask: Int) = GL43C.glClear(mask)
  override fun glCheckFramebufferStatus(target: Int) = GL43C.glCheckFramebufferStatus(target)
  override fun glBlitFramebuffer(x0: Int, y0: Int, x1: Int, y1: Int, dx0: Int, dy0: Int, dx1: Int, dy1: Int, mask: Int, filter: Int) =
      GL43C.glBlitFramebuffer(x0, y0, x1, y1, dx0, dy0, dx1, dy1, mask, filter)
  override fun glBlendFunc(source: Int, destination: Int) = GL43C.glBlendFunc(source, destination)
  override fun glBindSampler(unit: Int, sampler: Int) = GL43C.glBindSampler(unit, sampler)
  override fun glActiveTexture(texture: Int) = GL43C.glActiveTexture(texture)

  override fun texSubImageBgra(width: Int, height: Int, address: Long) =
      GL43C.nglTexSubImage2D(
          GL43C.GL_TEXTURE_2D, 0, 0, 0, width, height, GL43C.GL_BGRA, GL43C.GL_UNSIGNED_INT_8_8_8_8_REV, address)
}
