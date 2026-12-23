package app.marqueevr.xr

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30 as G
import android.os.Handler
import android.os.Looper
import android.view.Surface
import app.marqueevr.scene.VideoSource
import app.marqueevr.scene.gl.GL_FRAMEBUFFER_SRGB

/**
 * A picture another part of Android draws into (the video decoder, or a panel's display), which
 * becomes an OpenGL ES texture. Made on the graphics thread; [surface] goes to the other part.
 */
class ExternalTexture(width: Int, height: Int) {
  val id = IntArray(1).also { G.glGenTextures(1, it, 0) }[0]
  private val texture: SurfaceTexture
  val surface: Surface

  @Volatile private var fresh = false
  val matrix = FloatArray(16)

  init {
    G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
    G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, G.GL_TEXTURE_MIN_FILTER, G.GL_LINEAR)
    G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
    G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, G.GL_TEXTURE_WRAP_S, G.GL_CLAMP_TO_EDGE)
    G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, G.GL_TEXTURE_WRAP_T, G.GL_CLAMP_TO_EDGE)
    texture = SurfaceTexture(id)
    texture.setDefaultBufferSize(width, height)
    texture.setOnFrameAvailableListener { fresh = true }
    surface = Surface(texture)
  }

  val hasFrame: Boolean
    get() = fresh

  /** Takes the newest picture, if there is one. Returns whether there was. */
  fun latch(): Boolean {
    if (!fresh) return false
    fresh = false
    texture.updateTexImage()
    texture.getTransformMatrix(matrix)
    return true
  }

  fun release() {
    surface.release()
    texture.release()
    G.glDeleteTextures(1, intArrayOf(id), 0)
  }
}

/** Draws an [ExternalTexture] into a framebuffer, stored as it is: the colours are already finished. */
class ExternalCopy(private val srgbSwitch: Boolean) {
  private val program: Int
  private val transform: Int
  private val linear: Int
  private val array = IntArray(1).also { G.glGenVertexArrays(1, it, 0) }[0]

  init {
    fun shader(type: Int, source: String): Int {
      val shader = G.glCreateShader(type)
      G.glShaderSource(shader, source)
      G.glCompileShader(shader)
      val ok = IntArray(1)
      G.glGetShaderiv(shader, G.GL_COMPILE_STATUS, ok, 0)
      check(ok[0] != 0) { G.glGetShaderInfoLog(shader) }
      return shader
    }
    program = G.glCreateProgram()
    G.glAttachShader(program, shader(G.GL_VERTEX_SHADER, VERTEX))
    G.glAttachShader(program, shader(G.GL_FRAGMENT_SHADER, FRAGMENT))
    G.glLinkProgram(program)
    transform = G.glGetUniformLocation(program, "transform")
    linear = G.glGetUniformLocation(program, "linear")
  }

  /** Copies [source] over the whole of [framebuffer], [width] by [height]. */
  fun draw(source: ExternalTexture, framebuffer: Int, width: Int, height: Int) {
    G.glBindFramebuffer(G.GL_FRAMEBUFFER, framebuffer)
    G.glViewport(0, 0, width, height)
    // Without the switch, the chip always encodes for sRGB, so the shader decodes first.
    if (srgbSwitch) G.glDisable(GL_FRAMEBUFFER_SRGB)
    G.glDisable(G.GL_DEPTH_TEST)
    G.glDisable(G.GL_BLEND)
    G.glDisable(G.GL_CULL_FACE)
    G.glDisable(G.GL_SCISSOR_TEST)
    G.glUseProgram(program)
    G.glUniformMatrix4fv(transform, 1, false, source.matrix, 0)
    G.glUniform1f(linear, if (srgbSwitch) 0f else 1f)
    G.glActiveTexture(G.GL_TEXTURE0)
    G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, source.id)
    G.glBindVertexArray(array)
    G.glDrawArrays(G.GL_TRIANGLE_STRIP, 0, 4)
    G.glBindVertexArray(0)
    G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    if (srgbSwitch) G.glEnable(GL_FRAMEBUFFER_SRGB)
    G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0)
  }

  private companion object {
    // The picture's first row is the top, as Picture expects, so the copy flips it.
    const val VERTEX =
        """#version 300 es
        uniform mat4 transform;
        out vec2 vUv;
        void main() {
          vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
          vUv = (transform * vec4(corner.x, 1.0 - corner.y, 0.0, 1.0)).xy;
          gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
        }
        """

    const val FRAGMENT =
        """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;
        uniform samplerExternalOES picture;
        uniform float linear;
        in vec2 vUv;
        out vec4 outColor;
        void main() {
          vec4 c = texture(picture, vUv);
          if (linear > 0.5) {
            vec3 rgb = c.a > 0.0 ? c.rgb / c.a : vec3(0.0);
            rgb = mix(rgb / 12.92, pow((rgb + 0.055) / 1.055, vec3(2.4)), step(0.04045, rgb));
            c.rgb = rgb * c.a;
          }
          outColor = c;
        }
        """
  }
}

/** The film from ExoPlayer, which decodes into an [ExternalTexture]. */
class VideoFeed(private val player: QuestPlayer, private val copy: () -> ExternalCopy) : VideoSource {
  private var texture: ExternalTexture? = null
  private val main = Handler(Looper.getMainLooper())

  /** Called on the graphics thread before the first frame: makes the decoder's picture. */
  fun prepare() {
    if (texture != null) return
    val made = ExternalTexture(1920, 1080)
    texture = made
    main.post { player.setSurface(made.surface) }
  }

  override fun hasNewFrame() = texture?.hasFrame == true

  override fun render(framebuffer: Int, width: Int, height: Int, format: Int) {
    val texture = texture ?: return
    if (texture.latch()) copy().draw(texture, framebuffer, width, height)
  }
}

