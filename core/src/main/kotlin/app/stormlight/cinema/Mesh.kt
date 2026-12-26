package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class V3(val x: Float, val y: Float, val z: Float) {
  operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)

  operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)

  operator fun times(s: Float) = V3(x * s, y * s, z * s)

  fun dot(o: V3) = x * o.x + y * o.y + z * o.z

  fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

  fun length() = sqrt(dot(this))

  fun normalized(): V3 = length().let { if (it < 1e-12f) V3(0f, 1f, 0f) else this * (1 / it) }
}

/**
 * Triangle mesh. Texture coordinates carry the surface type instead of an image position: u is the
 * palette entry and v is how strongly the surface glows by itself. Colours carry the house lights
 * (see [MeshBuilder.build]) and, in alpha, how open the spot is to light from the screen.
 */
class Mesh3(
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    /** ARGB */
    val colors: IntArray,
    val indices: IntArray,
) {
  val vertexCount
    get() = positions.size / 3

  /** This and [other] as one mesh. */
  fun joined(other: Mesh3) =
      Mesh3(
          positions + other.positions, normals + other.normals, uvs + other.uvs, colors + other.colors,
          indices + IntArray(other.indices.size) { other.indices[it] + vertexCount },
      )

  /**
   * Cuts the mesh into blocks about [size] metres across, so a headset can skip the ones that are
   * out of view. Every triangle ends up in exactly one block.
   *
   * Viewers face +Z, so nearer things come first and large surfaces such as floors and walls last.
   * That way most of what is hidden is never shaded.
   */
  fun blocks(size: Float): List<Mesh3> {
    fun cell(corner: Int, axis: Int) =
        floor(
                (positions[indices[corner] * 3 + axis] +
                    positions[indices[corner + 1] * 3 + axis] +
                    positions[indices[corner + 2] * 3 + axis]) / 3 / size,
            )
            .toInt()
            .coerceIn(-5, 4) // Distant scenery is sparse, so it shares the outermost blocks.
    fun corner(i: Int) = indices[i].let { V3(positions[it * 3], positions[it * 3 + 1], positions[it * 3 + 2]) }
    fun large(i: Int) =
        (corner(i + 1) - corner(i)).cross(corner(i + 2) - corner(i)).length() > 0.04f
    val triangles =
        (indices.indices step 3)
            .groupBy { cell(it, 0) to cell(it, 2) }
            .toSortedMap(compareBy({ it.second }, { it.first }))
            .mapValues { (_, all) ->
              val (big, small) = all.partition(::large)
              small.sortedBy { positions[indices[it] * 3 + 2] } + big
            }
    val moved = IntArray(vertexCount)
    return triangles.values.map { corners ->
      moved.fill(-1)
      val used = Ints()
      val block = IntArray(corners.size * 3)
      corners.forEachIndexed { i, corner ->
        for (k in 0..2) {
          val vertex = indices[corner + k]
          if (moved[vertex] < 0) {
            moved[vertex] = used.size
            used.add(vertex)
          }
          block[i * 3 + k] = moved[vertex]
        }
      }
      fun pick(from: FloatArray, parts: Int) =
          FloatArray(used.size * parts) { from[used.data[it / parts] * parts + it % parts] }
      Mesh3(
          pick(positions, 3),
          pick(normals, 3),
          pick(uvs, 2),
          IntArray(used.size) { colors[used.data[it]] },
          block,
      )
    }
  }
}

/** Palette entries. The order must match PALETTE in theatreLighting.glsl. */
enum class Surface {
  Carpet,
  Wall,
  WallPanel,
  Ceiling,
  Seat,
  SeatFrame,
  Curtain,
  Mask,
  WarmLight,
  Ground,
  Gold,
  Plaster,
  Wood,
  Leather,
  VioletLight,
  Metal,
  PaintRed,
  PaintBlue,
  PaintCream,
  Glass,
  Rubber,
  Grass,
  Leaf,
  RedLight,
  GreenLight,
  PalaceCarpet,
  Popcorn,
  Canvas,
  PaintPurple,
  PlateWhite,
  Headlight,
  SeatBlue,
  Acoustic,
  BlueLight,
  Tomato,
  /** Black leather, as in a car. */
  Trim,
  /** Dark grey suede on a car's dash. */
  Suede,
  /** Gloss black plastic around a car's screens and switches. */
  GlossBlack,
  /** Timber boards running towards the screen. */
  Deck,
  Brick,
  Concrete,
  Linen,
  Teal,
  Rust,
  /** Grey couch cloth. */
  Flannel,
  Oak,
  Rug,
  /** A light wall. */
  Paint,
  /** The sky after sunset. */
  Dusk,
}

/** A house light. Brightness halves at [reach] metres. */
class Lamp(val at: V3, val colour: V3, val reach: Float)

private class Floats(size: Int = 4096) {
  var data = FloatArray(size)
  var size = 0

  fun add(value: Float) {
    if (size == data.size) data = data.copyOf(size * 2)
    data[size++] = value
  }
}

private class Ints(size: Int = 4096) {
  var data = IntArray(size)
  var size = 0

  fun add(value: Int) {
    if (size == data.size) data = data.copyOf(size * 2)
    data[size++] = value
  }
}

/** Builds rounded shapes with smooth normals. Triangles are meant to be drawn from both sides. */
class MeshBuilder(
    /** Below 1, curves get fewer steps. For things that are only seen from far away. */
    private val detail: Float = 1f,
) {
  private val positions = Floats()
  private val normals = Floats()
  private val uvs = Floats()
  private val open = Floats()
  private val indices = Ints()

  val vertexCount
    get() = positions.size / 3

  private fun steps(full: Int, least: Int) =
      if (full <= least) full else (full * detail).roundToInt().coerceIn(least, full)

  /** How open a spot is to its surroundings, 0 to 1. Keeps corners and gaps dark. */
  var openness: (V3) -> Float = { 1f }

  private fun vertex(p: V3, n: V3, surface: Surface, glow: Float, thin: Boolean = false): Int {
    positions.add(p.x)
    positions.add(p.y)
    positions.add(p.z)
    normals.add(n.x)
    normals.add(n.y)
    normals.add(n.z)
    uvs.add(surface.ordinal + if (thin) 0.25f else 0f) // The shader lights thin sheets from both sides.
    uvs.add(glow)
    open.add(openness(p).coerceIn(0f, 1f))
    return vertexCount - 1
  }

  private fun cells(first: Int, columns: Int, rows: Int) {
    for (row in 0 until rows) for (column in 0 until columns) {
      val a = first + row * (columns + 1) + column
      val d = a + columns + 1
      for (i in intArrayOf(a, a + 1, d + 1, a, d + 1, d)) indices.add(i)
    }
  }

  /**
   * A curved sheet. [point] maps u and v (0 to 1) to a position. Normals turn towards [facing], or
   * away from [around] for closed shapes.
   */
  fun sheet(
      columns: Int,
      rows: Int,
      surface: Surface,
      facing: V3? = null,
      around: V3? = null,
      glow: Float = 0f,
      point: (u: Float, v: Float) -> V3,
  ) {
    val columns = steps(columns, 16) // Wheels have to stay round.
    val rows = steps(rows, 5)
    val first = vertexCount
    for (row in 0..rows) for (column in 0..columns) {
      val u = column / columns.toFloat()
      val v = row / rows.toFloat()
      val p = point(u, v)
      var normal = slope(point, u, v)
      if (normal.length() < 1e-9f) {
        // At a pole, such as the top of a sphere, borrow the direction from just beside it.
        normal = slope(point, u, v + if (v < 0.5f) 0.01f else -0.01f)
      }
      normal = normal.normalized()
      val wrong =
          if (facing != null) normal.dot(facing - p) < 0
          else around != null && normal.dot(p - around) < 0
      vertex(p, if (wrong) normal * -1f else normal, surface, glow, thin = true)
    }
    cells(first, columns, rows)
  }

  private fun slope(point: (Float, Float) -> V3, u: Float, v: Float): V3 {
    val e = 0.002f
    return (point(u + e, v) - point(u - e, v)).cross(point(u, v + e) - point(u, v - e))
  }

  /** A flat rectangle, divided so that light can vary across it. */
  fun wall(corner: V3, across: V3, up: V3, surface: Surface, facing: V3, step: Float = 0.4f) =
      sheet(
          max(1, (across.length() / step).toInt()),
          max(1, (up.length() / step).toInt()),
          surface,
          facing,
      ) { u, v ->
        corner + across * u + up * v
      }

  /**
   * A box with rounded edges. [smooth] is the number of steps around each edge, [inner] how often
   * the flat parts are divided along x, y and z. [warp] can bend the result.
   */
  fun pillow(
      centre: V3,
      half: V3,
      radius: Float,
      surface: Surface,
      smooth: Int = 2,
      inner: Triple<Int, Int, Int> = Triple(0, 0, 0),
      glow: Float = 0f,
      warp: ((V3) -> V3)? = null,
  ) {
    val smooth = steps(smooth, 1)
    val halves = floatArrayOf(half.x, half.y, half.z)
    // Without any smoothing this is a plain box, so the edges have to meet.
    val r = if (smooth == 0) 0.0005f else minOf(radius, halves.min() * 0.999f)
    val lines =
        inner.toList().map { steps(it, 2) }.mapIndexed { axis, parts ->
          val flat = halves[axis] - r
          val corner = List(smooth) { r * tan(PI.toFloat() / 4 * (1 - it / smooth.toFloat())) }
          val middle = List(parts + 2) { -flat + 2 * flat * it / (parts + 1) }
          corner.map { -flat - it } + middle + corner.reversed().map { flat + it }
        }
    for (axis in 0..2) for (side in floatArrayOf(-1f, 1f)) {
      val across = lines[(axis + 1) % 3]
      val along = lines[(axis + 2) % 3]
      val first = vertexCount
      for (b in along) for (a in across) {
        val p = FloatArray(3)
        p[axis] = side * halves[axis]
        p[(axis + 1) % 3] = a
        p[(axis + 2) % 3] = b
        val core = FloatArray(3) { p[it].coerceIn(-(halves[it] - r), halves[it] - r) }
        val n = V3(p[0] - core[0], p[1] - core[1], p[2] - core[2]).normalized()
        val at = centre + V3(core[0], core[1], core[2]) + n * r
        if (warp == null) vertex(at, n, surface, glow)
        else vertex(warp(at), bend(warp, at, n), surface, glow)
      }
      cells(first, across.size - 1, along.size - 1)
    }
  }

  /** The normal after bending, from how the bend stretches space around the point. */
  private fun bend(warp: (V3) -> V3, p: V3, n: V3): V3 {
    val e = 0.002f
    val x = warp(p + V3(e, 0f, 0f)) - warp(p - V3(e, 0f, 0f))
    val y = warp(p + V3(0f, e, 0f)) - warp(p - V3(0f, e, 0f))
    val z = warp(p + V3(0f, 0f, e)) - warp(p - V3(0f, 0f, e))
    return (y.cross(z) * n.x + z.cross(x) * n.y + x.cross(y) * n.z).normalized()
  }

  /** Like [lathe], but with a smooth curve through the profile points. */
  fun vase(
      base: V3,
      profile: List<Pair<Float, Float>>,
      surface: Surface,
      sides: Int = 18,
      glow: Float = 0f,
  ) {
    fun at(i: Int) = profile[i.coerceIn(profile.indices)].let { V3(it.first, it.second, 0f) }
    val middle = base + V3(0f, (profile.first().second + profile.last().second) / 2, 0f)
    sheet(sides, (profile.size - 1) * 4, surface, around = middle, glow = glow) { u, v ->
      val along = v.coerceIn(0f, 1f) * (profile.size - 1)
      val i = along.toInt().coerceAtMost(profile.size - 2)
      val t = along - i
      val (a, b, c, d) = listOf(at(i - 1), at(i), at(i + 1), at(i + 2))
      val bend = (a * -1f + c) * t + (a * 2f - b * 5f + c * 4f - d) * (t * t) +
          (a * -1f + b * 3f - c * 3f + d) * (t * t * t)
      val p = b + bend * 0.5f
      val angle = u * 2 * PI.toFloat()
      base + V3(p.x * cos(angle), p.y, p.x * sin(angle))
    }
  }

  /** Spins a profile of (radius, height) points around a vertical axis. */
  fun lathe(
      base: V3,
      profile: List<Pair<Float, Float>>,
      surface: Surface,
      sides: Int = 16,
      glow: Float = 0f,
      ripple: (Float) -> Float = { 1f },
  ) {
    for ((low, high) in profile.zipWithNext()) {
      val middle = base + V3(0f, (low.second + high.second) / 2, 0f)
      sheet(sides, 1, surface, around = middle, glow = glow) { u, v ->
        val angle = u * 2 * PI.toFloat()
        val radius = (low.first + (high.first - low.first) * v) * ripple(angle)
        val y = low.second + (high.second - low.second) * v
        base + V3(radius * cos(angle), y, radius * sin(angle))
      }
    }
  }

  fun ball(centre: V3, radius: V3, surface: Surface, detail: Int = 8, glow: Float = 0f) =
      sheet(detail * 2, detail, surface, around = centre, glow = glow) { u, v ->
        val a = u * 2 * PI.toFloat()
        val b = v * PI.toFloat()
        centre + V3(cos(a) * sin(b) * radius.x, cos(b) * radius.y, sin(a) * sin(b) * radius.z)
      }

  /** A pipe along a curve. */
  fun tube(
      steps: Int,
      radius: Float,
      surface: Surface,
      sides: Int = 8,
      glow: Float = 0f,
      path: (Float) -> V3,
  ) {
    val steps = steps(steps, 4)
    val sides = steps(sides, 4)
    val first = vertexCount
    // Carried along the curve, so the pipe never twists.
    var last: V3? = null
    for (step in 0..steps) {
      val t = step / steps.toFloat()
      val middle = path(t)
      val ahead = (path(t + 0.002f) - path(t - 0.002f)).normalized()
      val helper = if (abs(ahead.y) > 0.9f) V3(1f, 0f, 0f) else V3(0f, 1f, 0f)
      val right = (last?.let { it - ahead * it.dot(ahead) } ?: ahead.cross(helper)).normalized()
      last = right
      val up = right.cross(ahead)
      for (side in 0..sides) {
        val angle = side * 2 * PI.toFloat() / sides
        val out = right * cos(angle) + up * sin(angle)
        vertex(middle + out * radius, out, surface, glow)
      }
    }
    cells(first, sides, steps)
  }

  /** Copies another shape here, turned by [yaw] to the viewer's right. */
  fun add(part: MeshBuilder, at: V3, yaw: Float = 0f) {
    val c = cos(yaw)
    val s = sin(yaw)
    val first = vertexCount
    for (i in 0 until part.vertexCount) {
      for ((from, to, offset) in
          listOf(
              Triple(part.positions, positions, at),
              Triple(part.normals, normals, ORIGIN),
          )) {
        val x = from.data[i * 3]
        val z = from.data[i * 3 + 2]
        to.add(x * c + z * s + offset.x)
        to.add(from.data[i * 3 + 1] + offset.y)
        to.add(z * c - x * s + offset.z)
      }
      uvs.add(part.uvs.data[i * 2])
      uvs.add(part.uvs.data[i * 2 + 1])
      open.add(part.open.data[i])
    }
    for (i in 0 until part.indices.size) indices.add(first + part.indices.data[i])
  }

  /**
   * Finishes the mesh and stores the light that [lamps] and the [ambient] glow of the room throw on
   * each corner. Light is stored as its square root over three, to fit in 8 bits.
   */
  fun build(lamps: List<Lamp>, ambient: V3): Mesh3 {
    val colors = IntArray(vertexCount)
    for (i in 0 until vertexCount) {
      val px = positions.data[i * 3]
      val py = positions.data[i * 3 + 1]
      val pz = positions.data[i * 3 + 2]
      val nx = normals.data[i * 3]
      val ny = normals.data[i * 3 + 1]
      val nz = normals.data[i * 3 + 2]
      val sky = 0.7f + 0.3f * ny + 0.12f * abs(nx) - 0.1f * nz
      var r = ambient.x * sky
      var g = ambient.y * sky
      var b = ambient.z * sky
      for (lamp in lamps) {
        val x = lamp.at.x - px
        val y = lamp.at.y - py
        val z = lamp.at.z - pz
        val squared = x * x + y * y + z * z
        val reach = lamp.reach * lamp.reach
        if (squared > reach * 60) continue
        val angle = (x * nx + y * ny + z * nz) / sqrt(squared + 1e-6f)
        val strength = max(0f, (angle + 0.15f) / 1.15f) * reach / (reach + squared)
        r += lamp.colour.x * strength
        g += lamp.colour.y * strength
        b += lamp.colour.z * strength
      }
      val spot = open.data[i]
      colors[i] =
          (byte(spot) shl 24) or
              (byte(sqrt(r * spot / 3)) shl 16) or
              (byte(sqrt(g * spot / 3)) shl 8) or
              byte(sqrt(b * spot / 3))
    }
    return Mesh3(
        positions.data.copyOf(positions.size),
        normals.data.copyOf(normals.size),
        uvs.data.copyOf(uvs.size),
        colors,
        indices.data.copyOf(indices.size),
    )
  }

  fun scene(lamps: List<Lamp>, ambient: V3) = Scene(build(lamps, ambient), lamps, ambient)

  private fun byte(value: Float) = (value.coerceIn(0f, 1f) * 255 + 0.5f).toInt()

  companion object {
    val ORIGIN = V3(0f, 0f, 0f)
  }
}

/** 0 below [from], 1 above [to], and smooth between. */
internal fun ease(from: Float, to: Float, value: Float): Float {
  val t = ((value - from) / (to - from)).coerceIn(0f, 1f)
  return t * t * (3 - 2 * t)
}
