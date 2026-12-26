package app.stormlight.xr

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30 as G
import android.os.Handler
import android.os.Looper
import android.view.Surface
import app.stormlight.cinema.ScreenPlacement
import app.stormlight.scene.FilmLayer
import app.stormlight.scene.VideoSource
import app.stormlight.scene.gl.GL_FRAMEBUFFER_SRGB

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

  /** How big the pictures drawn into it from now on are, for those that don't say (a film's do). */
  fun resize(width: Int, height: Int) = texture.setDefaultBufferSize(width, height)

  val hasFrame: Boolean
    get() = fresh

  /** Whether it has ever had a picture, which it keeps until the next. */
  var filled = false
    private set

  /** Takes the newest picture, if there is one. Returns whether there was. */
  fun latch(): Boolean {
    if (!fresh) return false
    fresh = false
    texture.updateTexImage()
    texture.getTransformMatrix(matrix)
    filled = true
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
  private val upright: Int
  private val tap: Int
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
    upright = G.glGetUniformLocation(program, "upright")
    tap = G.glGetUniformLocation(program, "tap")
  }

  /**
   * Copies [source] over the whole of [framebuffer], [width] by [height]. [bottomFirst]: with its bottom
   * row first, as the headset's layers want it. [from]: the source's own width and height, for a copy a
   * quarter as wide and high, each pixel the average of the sixteen it covers.
   */
  fun draw(
      source: ExternalTexture,
      framebuffer: Int,
      width: Int,
      height: Int,
      bottomFirst: Boolean = false,
      from: Pair<Int, Int>? = null,
  ) {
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
    G.glUniform1f(upright, if (bottomFirst) 1f else 0f)
    // One of the source's pixels, in its texture's own measure.
    G.glUniform2f(tap, from?.let { source.matrix[0] / it.first } ?: 0f, from?.let { source.matrix[5] / it.second } ?: 0f)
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
        uniform float upright;
        out vec2 vUv;
        void main() {
          vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
          vUv = (transform * vec4(corner.x, upright > 0.5 ? corner.y : 1.0 - corner.y, 0.0, 1.0)).xy;
          gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
        }
        """

    const val FRAGMENT =
        """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;
        uniform samplerExternalOES picture;
        uniform float linear;
        uniform vec2 tap;
        in vec2 vUv;
        out vec4 outColor;
        vec3 light(vec3 rgb) {
          return mix(rgb / 12.92, pow((rgb + 0.055) / 1.055, vec3(2.4)), step(0.04045, rgb));
        }
        void main() {
          if (tap.x != 0.0) {
            // Averaged as light, as the smaller copies of a picture are. The film has no see-through parts.
            vec3 sum = light(texture(picture, vUv + tap).rgb) + light(texture(picture, vUv - tap).rgb) +
                light(texture(picture, vUv + vec2(tap.x, -tap.y)).rgb) + light(texture(picture, vUv + vec2(-tap.x, tap.y)).rgb);
            sum *= 0.25;
            if (linear < 0.5) sum = mix(sum * 12.92, 1.055 * pow(sum, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, sum));
            outColor = vec4(sum, 1.0);
            return;
          }
          vec4 c = texture(picture, vUv);
          if (linear > 0.5) c.rgb = light(c.a > 0.0 ? c.rgb / c.a : vec3(0.0)) * c.a;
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
    main.post {
      player.onPhotoSize = made::resize
      player.setSurface(made.surface)
    }
  }

  override fun hasNewFrame() = texture?.hasFrame == true

  override fun render(framebuffer: Int, width: Int, height: Int, format: Int) {
    val texture = texture ?: return
    texture.latch()
    if (texture.filled) copy().draw(texture, framebuffer, width, height)
  }

  /** The film on the headset's own layer, drawn there straight from the decoder's picture. [curved]: it can bend. */
  fun layer(curved: Boolean) =
      object : FilmLayer {
        private var size = 1 to 1

        override fun show(place: ScreenPlacement, width: Int, height: Int, fresh: Boolean): Boolean {
          if (place.radius != null && !curved) return false
          if (!fresh && XrNative.filmReady(width, height)) return true
          val texture = texture ?: return false
          val framebuffer = XrNative.filmBegin(width, height)
          if (framebuffer < 0) return false
          size = width to height
          if (framebuffer == 0) return true
          texture.latch()
          copy().draw(texture, framebuffer, width, height, bottomFirst = true)
          return XrNative.filmEnd()
        }

        override fun small(framebuffer: Int, width: Int, height: Int) {
          val texture = texture ?: return
          texture.latch()
          copy().draw(texture, framebuffer, width, height, from = size)
        }
      }
}

