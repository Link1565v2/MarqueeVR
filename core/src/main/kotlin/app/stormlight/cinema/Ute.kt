package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

private const val TURN = 2 * PI.toFloat()

/**
 * A purple Australian sports ute, facing +Z with the middle of the car at the origin. The body is a
 * set of curves along the car, so panels, lights and grilles all sit on the same skin.
 */
internal fun ute(detail: Float = 1f, inside: Boolean = false): MeshBuilder = Ute(detail, inside).build()

/**
 * [inside]: for a viewer in the driver's seat. The cabin gets its interior, and the windows are
 * down: glass here is a dark solid tint, which nobody could see out through.
 */
private class Ute(detail: Float, private val inside: Boolean) {
  private val m = MeshBuilder(detail)
  private val paint = Surface.PaintPurple
  private val centre = V3(0f, 0.6f, 0f)

  fun build(): MeshBuilder {
    m.openness = { 0.25f + 0.75f * ease(0.05f, 0.6f, it.y) }
    panels()
    cabin()
    if (inside) interior()
    tray()
    front()
    rear()
    for (side in floatArrayOf(-1f, 1f)) {
      sideDetails(side)
      for (z in floatArrayOf(REAR_AXLE, FRONT_AXLE)) wheel(side, z)
    }
    return m
  }

  // ---- The skin ----

  /** A smooth line through measured points, given as place along the car, then height. */
  private fun curve(points: List<Pair<Float, Float>>, z: Float): Float {
    if (z <= points.first().first) return points.first().second
    if (z >= points.last().first) return points.last().second
    val i = points.indexOfLast { it.first <= z }.coerceAtMost(points.size - 2)
    fun slope(a: Int, b: Int) = (points[b].second - points[a].second) / (points[b].first - points[a].first)
    fun tangent(k: Int) =
        when (k) {
          0 -> slope(0, 1)
          points.size - 1 -> slope(k - 1, k)
          else -> {
            val before = slope(k - 1, k)
            val after = slope(k, k + 1)
            // Level at peaks and dips, so the line never overshoots.
            if (before * after <= 0) 0f else 2 * before * after / (before + after)
          }
        }
    val (z0, y0) = points[i]
    val (z1, y1) = points[i + 1]
    val gap = z1 - z0
    val t = (z - z0) / gap
    val t2 = t * t
    val t3 = t2 * t
    return (2 * t3 - 3 * t2 + 1) * y0 + (t3 - 2 * t2 + t) * gap * tangent(i) +
        (3 * t2 - 2 * t3) * y1 + (t3 - t2) * gap * tangent(i + 1)
  }

  /** Height of the top of the side panels: tray rail, window line, then front guard. */
  private fun belt(z: Float): Float = curve(BELT, z)

  /** The bumper sweeps up behind the rear wheels. */
  private fun bottom(z: Float) = SILL + (0.08f + 0.07f * ease(-1.75f, -2.36f, z)) * ease(-1.0f, -1.7f, z)

  private fun halfWidth(z: Float): Float {
    val front = ((z - 1.2f) / 0.92f).coerceAtLeast(0f).pow(2.2f)
    val back = ((-1.7f - z) / 0.66f).coerceAtLeast(0f).pow(2f)
    return 0.945f - 0.105f * front - 0.07f * back
  }

  /** Half the body's width at a height: tucked in at the sill, rounded at the shoulder. */
  private fun bodyX(z: Float, y: Float): Float {
    val v = ((y - SILL) / (belt(z) - SILL)).coerceIn(0f, 1.1f)
    val profile =
        if (v < 0.35f) 1 - 0.05f * (1 - v / 0.35f).pow(2) else 1 - 0.055f * ((v - 0.35f) / 0.65f).pow(2.5f)
    var flare = 0f
    for (axle in floatArrayOf(REAR_AXLE, FRONT_AXLE)) {
      val away = sqrt((z - axle).pow(2) + (y - HUB).pow(2))
      flare += 0.022f * exp(-((away - ARCH) / 0.045f).pow(2))
      flare += 0.028f * exp(-((z - axle) / 0.40f).pow(2) - ((y - 0.80f) / 0.11f).pow(2))
    }
    // A shallow scoop along the doors, above the skirt.
    val scoop = 0.026f * exp(-((y - 0.40f) / 0.055f).pow(2)) * ease(1.2f, 0.9f, z) * ease(-0.95f, -0.7f, z)
    return halfWidth(z) * profile + flare - scoop
  }

  /** Lower edge of a panel over the wheel nearest to [z]. */
  private fun archEdge(z: Float): Float {
    val away = z - if (z > 0) FRONT_AXLE else REAR_AXLE
    return HUB + sqrt((ARCH * ARCH - away * away).coerceAtLeast(0f))
  }

  /** Spreads 0-1 across the nose, with more detail where it turns the corners. */
  private fun round(u: Float) = sin((u.coerceIn(0f, 1f) - 0.5f) * PI.toFloat())

  /** Top edge of the nose: the guards stand higher than the middle of the bonnet. */
  private fun noseTop(s: Float) = belt(NOSE) - 0.065f * (1 - abs(s).pow(2.2f))

  private fun noseZ(x: Float, y: Float): Float {
    val h = (y - SILL) / (belt(NOSE) - SILL)
    val lean = 0.10f * ((h - 0.55f) / 0.45f).coerceAtLeast(0f).pow(2)
    val chin = 0.05f * ease(0.34f, 0.0f, h)
    val across = (abs(x) / bodyX(NOSE, y)).coerceAtMost(1f)
    return NOSE + (0.44f - lean - chin) * (1 - across.pow(2.2f)).coerceAtLeast(0f).pow(0.6f)
  }

  private fun tailZ(x: Float, y: Float): Float {
    val bumper = 0.055f * ease(0.62f, 0.55f, y) - 0.05f * ease(0.46f, 0.34f, y)
    val crease = 0.022f * ease(1.03f, 1.10f, y)
    val across = (abs(x) / bodyX(TAIL, y)).coerceAtMost(1f)
    return TAIL - (0.13f + bumper + crease) * (1 - across.pow(4f)).coerceAtLeast(0f).pow(0.5f)
  }

  /**
   * A point on the front ([end] = 1) or back (-1) of the car. [s] runs from the middle (0) to the
   * corner (1) and on along the side, in metres. Negative is the left side.
   */
  private fun skin(end: Float, s: Float, y: Float): V3 {
    val start = if (end > 0) NOSE else TAIL
    val beyond = abs(s) - 1
    if (beyond <= 0) {
      val x = s * bodyX(start, y)
      return V3(x, y, if (end > 0) noseZ(x, y) else tailZ(x, y))
    }
    val z = start - end * beyond
    return V3(sign(s) * bodyX(z, y), y, z)
  }

  private fun lifted(end: Float, s: Float, y: Float, lift: Float): V3 {
    val e = 0.01f
    val p = skin(end, s, y)
    val n = (skin(end, s + e, y) - skin(end, s - e, y))
        .cross(skin(end, s, y + e) - skin(end, s, y - e)).normalized()
    val out = if (n.dot(p - centre) < 0) n * -1f else n
    return p + out * lift
  }

  /** A patch on the front or back. [shape] maps 0-1 to a place on the skin. */
  private fun patch(
      end: Float,
      surface: Surface,
      lift: Float = 0.006f,
      glow: Float = 0f,
      columns: Int = 14,
      rows: Int = 6,
      sunk: Float = 0.35f,
      shape: (Float, Float) -> Pair<Float, Float>,
  ) =
      m.sheet(columns, rows, surface, around = centre, glow = glow) { u, v ->
        val (s, y) = shape(u, v)
        // Edges meet the body, so a patch looks set in instead of stuck on.
        val edge = minOf(u, 1 - u, v, 1 - v).coerceIn(0f, 0.1f) / 0.1f
        lifted(end, s, y, lift * (sunk + (1 - sunk) * edge))
      }

  private fun line(end: Float, radius: Float, surface: Surface, steps: Int = 24, at: (Float) -> Pair<Float, Float>) =
      m.tube(steps, radius, surface, 6) { t ->
        val (s, y) = at(t.coerceIn(0f, 1f))
        lifted(end, s, y, 0.004f)
      }

  private fun seam(side: Float, from: V3, to: V3) =
      m.tube(14, 0.0035f, Surface.Rubber, 4) {
        val p = from + (to - from) * it
        V3(side * (bodyX(p.z, p.y) + 0.0005f), p.y, p.z)
      }

  // ---- Panels ----

  private fun panels() {
    for (side in floatArrayOf(-1f, 1f)) {
      fun strip(from: Float, to: Float, columns: Int, arch: Boolean) =
          m.sheet(columns, 16, paint, around = centre) { u, v ->
            // Closer together at the ends, where the arch is steep.
            val t = if (arch) u - 0.13f * sin(u * TURN) else u
            val z = from + (to - from) * t
            val low = if (arch) archEdge(z).coerceAtLeast(bottom(z)) else bottom(z)
            val y = low + (belt(z) - low) * v
            V3(side * bodyX(z, y), y, z)
          }
      strip(TAIL, REAR_AXLE - ARCH, 8, false)
      strip(REAR_AXLE - ARCH, REAR_AXLE + ARCH, 28, true)
      strip(REAR_AXLE + ARCH, FRONT_AXLE - ARCH, 30, false)
      strip(FRONT_AXLE - ARCH, FRONT_AXLE + ARCH, 28, true)
      strip(FRONT_AXLE + ARCH, NOSE, 6, false)
      for (axle in floatArrayOf(REAR_AXLE, FRONT_AXLE)) {
        // Dark wheel arch liners.
        m.sheet(20, 1, Surface.Rubber, facing = V3(side * 0.7f, HUB, axle)) { u, v ->
          val angle = (u * 1.16f - 0.08f) * PI.toFloat()
          val z = axle + ARCH * cos(angle)
          val y = (HUB + ARCH * sin(angle)).coerceAtLeast(bottom(z))
          V3(side * (bodyX(z, y) - 0.004f - 0.4f * v), y, z)
        }
        m.wall(
            V3(side * 0.56f, 0.30f, axle - ARCH), V3(0f, 0f, 2 * ARCH), V3(0f, 0.46f, 0f),
            Surface.Rubber, V3(side * 5f, 0.4f, axle),
        )
      }
    }
    // Bonnet, with a raised middle.
    m.sheet(48, 24, paint, facing = V3(0f, 60f, 1.5f)) { u, v ->
      val s = round(u)
      val along = v.coerceIn(0f, 1f)
      val zs = BONNET + (NOSE - BONNET) * along
      val dip = (belt(NOSE) - noseTop(s)) * along.pow(3)
      val x = s * bodyX(zs, belt(zs) - dip)
      val bulge = noseZ(s * bodyX(NOSE, noseTop(s)), noseTop(s)) - NOSE
      val crown = 0.05f * (1 - abs(s).pow(3)) * (1 - along.pow(4))
      val raised = 0.018f * ease(0.50f, 0.44f, abs(s)) * (1 - along.pow(3))
      V3(x, belt(zs) - dip + crown + raised, zs + bulge * along * along)
    }
    m.sheet(48, 22, paint, around = centre) { u, v ->
      val s = round(u)
      skin(1f, s, SILL + (noseTop(s) - SILL) * v)
    }
    m.sheet(48, 30, paint, around = centre) { u, v -> skin(-1f, round(u), bottom(TAIL) + (belt(TAIL) - bottom(TAIL)) * v) }
    m.wall(V3(-0.76f, SILL, -1.0f), V3(1.52f, 0f, 0f), V3(0f, 0f, 3.1f), Surface.Rubber, V3(0f, -9f, 0f), 1f)
    m.wall(V3(-0.80f, 0.30f, -1.0f), V3(1.60f, 0f, 0f), V3(0f, 0.06f, -1.42f), Surface.Rubber, V3(0f, -9f, -1.6f), 1f)
  }

  // ---- Cabin ----

  /** The edge of the roof: up the windscreen, over the top and down the sails to the tray. */
  private fun roof(z: Float): Float = curve(ROOF, z)

  /** The cabin's sides start flush with the doors and lean in towards the roof. */
  private fun cabinX(z: Float, y: Float): Float {
    val foot = belt(z)
    val wide = bodyX(z, foot)
    return wide - (wide - 0.60f) * ((y - foot) / (1.46f - foot)).coerceIn(0f, 1.1f).pow(1.3f)
  }

  private fun cabin() {
    val inside = V3(0f, 1.1f, 0f)
    val open = this.inside
    for (side in floatArrayOf(-1f, 1f)) {
      /** The cabin's side from [from] to [to] along the car, from the waist to the roof. */
      fun cabinSide(from: Float, to: Float, surface: Surface) =
          m.sheet(maxOf(4, (72 * (to - from) / 1.95f).toInt()), 10, surface, around = inside) { u, v ->
            val z = from + (to - from) * u
            val y = belt(z) + (roof(z) - belt(z)).coerceAtLeast(0f) * v
            V3(side * cabinX(z, y), y, z)
          }
      if (!this.inside) cabinSide(SAIL_END, 1.15f, paint)
      else {
        // Windows down: only the pillars are left between them, trimmed inside.
        cabinSide(SAIL_END, -0.47f, Surface.Trim)
        cabinSide(-0.29f, -0.19f, Surface.Trim)
        cabinSide(0.93f, 1.15f, Surface.Trim)
      }
      /** Side glass. The back edge leans forward by [lean], and the front comes to a point. */
      fun glass(from: Float, lean: Float, to: Float, inset: Float, lift: Float, surface: Surface) =
          m.sheet(30, 8, surface, around = inside) { u, v ->
            val back = from + lean * v.coerceIn(0f, 1f).pow(2f)
            val z = back + (to - back) * u
            val low = belt(z) + 0.004f + inset
            val top = (roof(z) - 0.045f - 0.045f * ease(0.3f, 1.0f, z) - inset).coerceAtLeast(low + 0.002f)
            val y = low + (top - low) * v
            V3(side * (cabinX(z, y) + lift), y, z)
          }
      if (!this.inside) {
        glass(-0.49f, 0.16f, 1.0f, 0f, 0.005f, Surface.Rubber)
        glass(-0.455f, 0.155f, -0.275f, 0.018f, 0.009f, Surface.Glass)
        glass(-0.20f, 0f, 0.90f, 0.014f, 0.009f, Surface.Glass)
      }
      // The sail between the rear window and the tray.
      m.sheet(24, 4, paint, facing = V3(0f, 20f, -9f)) { u, v ->
        val z = ROOF_END + (SAIL_END - ROOF_END) * u
        val y = roof(z)
        V3(side * (cabinX(z, y) - 0.10f * v), y + 0.010f * sin(v * PI.toFloat()), z)
      }
      m.sheet(24, 4, paint, facing = V3(0f, 1.2f, -2f)) { u, v ->
        val z = ROOF_END + (SAIL_END - ROOF_END) * u
        V3(side * (cabinX(z, roof(z)) - 0.10f), roof(z) + (1.08f - roof(z)) * v, z)
      }
    }
    m.sheet(24, 18, paint, facing = V3(0f, 60f, 0f)) { u, v ->
      val s = u * 2 - 1
      val z = SCREEN_TOP + (ROOF_END - SCREEN_TOP) * v
      V3(s * cabinX(z, roof(z)), roof(z) + 0.028f * (1 - s * s), z)
    }
    fun screen(lift: Float, sides: Float, inset: Float, surface: Surface, from: Float = 0f, to: Float = 1f, low: Float = 0f, high: Float = 1f) =
        m.sheet(24, 14, surface, facing = V3(0f, 12f, 20f)) { u0, v0 ->
          val u = from + (to - from) * u0
          val v = low + (high - low) * v0
          val s = (u * 2 - 1) * (1 - sides)
          val up = inset + (1 - 2 * inset) * v
          val z = 1.15f - (1.15f - SCREEN_TOP) * up
          val y = roof(z)
          V3(s * cabinX(z, y), y + (0.028f + lift) * (1 - s * s * 0.9f), z + 0.13f * (1 - s * s) * (1 - up) + lift)
        }
    if (!open) {
      screen(0f, 0f, 0f, paint)
      screen(0.004f, 0.075f, 0.005f, Surface.Rubber)
      screen(0.008f, 0.105f, 0.035f, Surface.Glass)
    } else {
      // No windscreen: its frame, a header along the top and the pillars at the sides.
      screen(0f, 0f, 0f, Surface.Trim, low = 0.9f)
      screen(0f, 0f, 0f, Surface.Trim, to = 0.07f)
      screen(0f, 0f, 0f, Surface.Trim, from = 0.93f)
    }
    for ((x, reach) in listOf(-0.62f to 0.60f, 0.02f to 0.50f)) { // Wipers.
      m.tube(6, 0.008f, Surface.Rubber, 5) {
        val across = x + reach * it
        val up = 0.11f + 0.06f * it
        val z = 1.15f - (1.15f - SCREEN_TOP) * up
        val s = across / cabinX(z, roof(z))
        V3(across, roof(z) + 0.044f * (1 - s * s * 0.9f), z + 0.13f * (1 - s * s) * (1 - up) + 0.016f)
      }
    }
    // Rear window, set between the sails.
    fun back(inset: Float, lift: Float, surface: Surface) =
        m.sheet(16, 6, surface, facing = V3(0f, 2f, -30f)) { u, v ->
          val s = (u * 2 - 1) * (1 - inset)
          val up = inset + (1 - 2 * inset) * v
          val z = -0.72f + (ROOF_END + 0.72f) * up
          val half = cabinX(z, roof(z)) - 0.10f
          V3(s * half, 1.08f + (roof(ROOF_END) - 1.08f) * up + 0.028f * up * (1 - s * s), z - lift - 0.03f * (1 - s * s))
        }
    if (!open) {
      back(0f, 0f, paint)
      back(0.07f, 0.006f, Surface.Glass)
    }
    m.tube(6, 0.004f, Surface.Rubber, 5) { V3(0f, 1.49f + 0.24f * it, -0.27f - 0.10f * it) }
    m.ball(V3(0f, 1.50f, -0.27f), V3(0.02f, 0.018f, 0.045f), Surface.Rubber, 5)
  }

  // ---- Interior, for a viewer in the driver's seat ----

  /** A flat place in the cabin: [centre], with [right] and [up] across it and [toward] the driver. */
  private class Plate(val centre: V3, val right: V3, val up: V3) {
    val toward = up.cross(right).normalized()

    fun at(x: Float, y: Float, d: Float = 0f) = centre + right * x + up * y + toward * d

    /** Maps a point given across the plate (x, y, and d towards the driver) to the cabin. */
    val warp: (V3) -> V3 = { at(it.x, it.y, it.z) }
  }

  /** Tilted back by [lean] radians from upright, about a line along x through ([y], [z]). */
  private fun tilted(centre: V3, lean: Float) =
      Plate(centre, V3(1f, 0f, 0f), V3(0f, cos(lean), sin(lean)))

  private fun loop(plate: Plate, x: Float, y: Float, rx: Float, ry: Float, d: Float, radius: Float, surface: Surface, glow: Float = 0f, round: Float = 1f, sweep: Float = 1f, start: Float = 0f) =
      m.tube(40, radius, surface, 6, glow) {
        val a = (start + it * sweep) * TURN
        fun soft(value: Float) = sign(value) * abs(value).pow(round)
        plate.at(x + soft(cos(a)) * rx, y + soft(sin(a)) * ry, d)
      }

  private fun disc(plate: Plate, x: Float, y: Float, r: Float, d: Float, surface: Surface, glow: Float = 0f) =
      m.sheet(24, 2, surface, facing = plate.at(x, y, d + 1f), glow = glow) { u, v ->
        val a = u * TURN
        plate.at(x + cos(a) * r * v, y + sin(a) * r * v, d)
      }

  private fun box(plate: Plate, x: Float, y: Float, d: Float, half: V3, radius: Float, surface: Surface, glow: Float = 0f) =
      m.pillow(V3(x, y, d), half, radius, surface, 2, glow = glow, warp = plate.warp)

  /** Pen strokes on a plate, in a box [size] across centred on ([x], [y]). */
  private fun strokes(plate: Plate, x: Float, y: Float, size: Float, d: Float, lines: List<List<Pair<Float, Float>>>, radius: Float, surface: Surface, glow: Float = 0f) {
    for (line in lines) {
      m.tube((line.size - 1) * 4, radius, surface, 5, glow) { t ->
        val along = t * (line.size - 1)
        val i = along.toInt().coerceAtMost(line.size - 2)
        val f = along - i
        val (ax, ay) = line[i]
        val (bx, by) = line[i + 1]
        plate.at(x + (ax + (bx - ax) * f) * size, y + (ay + (by - ay) * f) * size, d)
      }
    }
  }

  private fun interior() {
    m.openness = { 0.3f + 0.7f * ease(0.3f, 1.25f, it.y) }
    val trim = Surface.Trim
    val inward = V3(0f, 0.8f, 0f)
    // The floor, the wall behind the seats and the lining under the roof.
    m.wall(V3(-0.78f, 0.30f, -0.745f), V3(1.56f, 0f, 0f), V3(0f, 0f, 1.85f), Surface.Acoustic, inward, 0.3f)
    m.wall(V3(-0.78f, 0.30f, -0.745f), V3(1.56f, 0f, 0f), V3(0f, 0.82f, 0f), trim, inward, 0.3f)
    m.sheet(24, 12, Surface.Acoustic, facing = inward) { u, v ->
      val s = u * 2 - 1
      val z = -0.47f + (SCREEN_TOP + 0.04f + 0.47f) * v
      V3(s * (cabinX(z, roof(z)) - 0.02f), roof(z) - 0.03f + 0.022f * (1 - s * s), z)
    }
    doors()
    dash()
    cluster()
    wheel()
    stack()
    console()
    for (side in floatArrayOf(-1f, 1f)) seat(side * 0.37f)
    // The mirror, hung from the top of the windscreen.
    m.tube(3, 0.008f, Surface.GlossBlack, 6) { V3(0f, 1.37f - 0.06f * it, 0.38f - 0.02f * it) }
    m.pillow(V3(0f, 1.28f, 0.355f), V3(0.115f, 0.035f, 0.014f), 0.012f, Surface.GlossBlack, 2)
  }

  private fun doors() {
    for (side in floatArrayOf(-1f, 1f)) {
      m.sheet(40, 10, Surface.Trim, facing = V3(0f, 0.7f, 0.2f)) { u, v ->
        val z = -0.72f + 1.78f * u
        val top = belt(z) - 0.012f
        val y = 0.30f + (top - 0.30f) * v
        V3(side * (bodyX(z, y) - 0.065f), y, z)
      }
      fun wall(z: Float, y: Float) = side * (bodyX(z, y) - 0.08f)
      // The armrest, a bright strip above it, and the handle.
      m.pillow(V3(wall(0.1f, 0.64f) - side * 0.035f, 0.64f, 0.1f), V3(0.045f, 0.028f, 0.30f), 0.022f, Surface.Trim, 2)
      m.tube(20, 0.004f, Surface.Metal, 5) { V3(wall(-0.55f + 1.4f * it, 0.79f) - side * 0.004f, 0.79f + 0.012f * sin(it * PI.toFloat()), -0.55f + 1.4f * it) }
      m.pillow(V3(wall(0.45f, 0.80f) - side * 0.01f, 0.80f, 0.45f), V3(0.012f, 0.016f, 0.05f), 0.01f, Surface.Metal, 2)
      if (side > 0) { // The window switches, by the driver's hand.
        m.pillow(V3(wall(0.2f, 0.67f) - side * 0.05f, 0.672f, 0.2f), V3(0.035f, 0.01f, 0.075f), 0.008f, Surface.GlossBlack, 2)
        for (i in 0 until 4) {
          m.pillow(V3(wall(0.2f, 0.67f) - side * 0.05f + (i % 2) * 0.03f - 0.015f, 0.684f, 0.16f + (i / 2) * 0.06f),
              V3(0.01f, 0.004f, 0.018f), 0.003f, Surface.Metal, 1)
        }
      }
    }
  }

  /** The dash, seen from the side: the windscreen's foot, over the top and down to the floor. */
  private val dashProfile =
      listOf(
          1.13f to 1.02f, 0.95f to 1.005f, 0.78f to 0.995f, 0.66f to 0.985f, 0.615f to 0.97f, 0.592f to 0.93f,
          0.585f to 0.84f, 0.585f to 0.74f, 0.61f to 0.62f, 0.68f to 0.52f, 0.80f to 0.42f, 0.98f to 0.33f)

  private fun dash() {
    m.sheet(48, 44, Surface.Trim, facing = V3(0f, 0.9f, -0.3f)) { u, v ->
      val x = (u * 2 - 1) * 0.80f
      val along = v * (dashProfile.size - 1)
      val i = along.toInt().coerceAtMost(dashProfile.size - 2)
      val f = along - i
      val (z0, y0) = dashProfile[i]
      val (z1, y1) = dashProfile[i + 1]
      // The ends curve back to meet the doors.
      val wrap = 0.05f * ease(0.6f, 0.8f, abs(x))
      V3(x, y0 + (y1 - y0) * f, z0 + (z1 - z0) * f - wrap)
    }
    // The passenger's side: a suede band with a bright strip under it and the badge on it.
    val face = Plate(V3(-0.41f, 0.87f, 0.58f), V3(1f, 0f, 0f), V3(0f, 1f, 0f))
    box(face, 0f, 0f, 0.004f, V3(0.25f, 0.068f, 0.006f), 0.006f, Surface.Suede)
    m.tube(24, 0.0045f, Surface.Metal, 5) {
      val x = -0.70f + 0.62f * it
      V3(x, 0.792f + 0.012f * ease(-0.2f, -0.08f, x), 0.577f)
    }
    strokes(face, -0.1f, 0.03f, 0.03f, 0.012f, SSV, 0.0022f, Surface.Metal)
    // The vents at the ends.
    for (side in floatArrayOf(-1f, 1f)) {
      val vent = Plate(V3(side * 0.66f, 0.895f, 0.60f), V3(1f, 0f, side * 0.35f).normalized(), V3(0f, 1f, 0f))
      box(vent, 0f, 0f, 0f, V3(0.05f, 0.032f, 0.01f), 0.01f, Surface.Rubber)
      loop(vent, 0f, 0f, 0.052f, 0.034f, 0.012f, 0.004f, Surface.Metal, round = 0.35f)
    }
  }

  private fun cluster() {
    // Facing the driver's eyes, under a hood, seen over the wheel.
    // Low enough to be seen through the top of the wheel, the hood above and behind it.
    val face = tilted(V3(0.37f, 0.945f, 0.555f), 0.19f)
    m.pillow(V3(0.37f, 1.062f, 0.60f), V3(0.235f, 0.026f, 0.05f), 0.022f, Surface.Trim, 2)
    // The housing, standing out from the dash.
    m.pillow(V3(0.37f, 0.955f, 0.585f), V3(0.235f, 0.095f, 0.03f), 0.025f, Surface.Trim, 2)
    box(face, 0f, -0.005f, -0.012f, V3(0.22f, 0.07f, 0.012f), 0.01f, Surface.GlossBlack)
    for ((x, needle) in listOf(-0.105f to 0.62f, 0.105f to 0.66f)) {
      disc(face, x, 0f, 0.062f, 0.002f, Surface.GlossBlack)
      loop(face, x, 0f, 0.062f, 0.062f, 0.004f, 0.0045f, Surface.BlueLight, glow = 0.7f)
      // The red scale, round three quarters of the dial, and the needle at rest.
      loop(face, x, 0f, 0.047f, 0.047f, 0.004f, 0.0025f, Surface.RedLight, glow = 0.8f, sweep = 0.75f, start = -0.375f)
      m.tube(4, 0.002f, Surface.RedLight, 4, 0.9f) {
        val a = needle * TURN
        face.at(x + cos(a) * 0.045f * it, sin(a) * 0.045f * it, 0.006f)
      }
      m.ball(face.at(x, 0f, 0.006f), V3(0.006f, 0.006f, 0.006f), Surface.Metal, 4)
    }
    box(face, 0f, 0f, 0.004f, V3(0.022f, 0.03f, 0.002f), 0.002f, Surface.RedLight, glow = 0.45f)
    box(face, 0f, -0.01f, 0.007f, V3(0.007f, 0.009f, 0.001f), 0.001f, Surface.PlateWhite, glow = 0.6f)
  }

  private fun wheel() {
    val w = tilted(V3(0.37f, 0.89f, 0.30f), 0.38f)
    // A flat-bottomed rim.
    m.tube(72, 0.018f, Surface.Trim, 8) {
      val a = it * TURN
      w.at(cos(a) * 0.185f, max(sin(a) * 0.185f, -0.158f), 0f)
    }
    for (side in floatArrayOf(-1f, 1f)) {
      box(w, side * 0.115f, -0.012f, 0.004f, V3(0.065f, 0.026f, 0.014f), 0.012f, Surface.Trim)
      box(w, side * 0.105f, -0.004f, 0.019f, V3(0.032f, 0.017f, 0.004f), 0.004f, Surface.GlossBlack)
      for (i in 0 until 3) m.ball(w.at(side * (0.09f + i * 0.015f), -0.004f, 0.024f), V3(0.0045f, 0.0045f, 0.0045f), Surface.Metal, 3)
      m.tube(6, 0.0035f, Surface.Metal, 5) { w.at(side * (0.06f + 0.115f * it), -0.04f + 0.01f * it, 0.012f) }
    }
    box(w, 0f, -0.11f, 0.004f, V3(0.032f, 0.05f, 0.014f), 0.012f, Surface.Trim)
    box(w, 0f, -0.012f, 0.012f, V3(0.088f, 0.07f, 0.03f), 0.03f, Surface.Trim)
    // The badge: a lion with a stone, in a bright ring.
    disc(w, 0f, 0f, 0.031f, 0.043f, Surface.GlossBlack)
    loop(w, 0f, 0f, 0.031f, 0.031f, 0.044f, 0.0035f, Surface.Metal)
    strokes(w, 0f, 0f, 0.024f, 0.045f, LION, 0.0022f, Surface.Metal)
    m.ball(w.at(0.004f, -0.012f, 0.045f), V3(0.0045f, 0.0045f, 0.0045f), Surface.Metal, 4)
    // The column, back into the dash.
    m.tube(4, 0.035f, Surface.Rubber, 8) { w.at(0f, -0.11f * it, -0.04f - 0.3f * it) }
  }

  private fun stack() {
    // The screen with the vents either side, in a bright frame, leaning back a little.
    val s = tilted(V3(0f, 0.855f, 0.585f), -0.24f)
    box(s, 0f, -0.01f, 0f, V3(0.215f, 0.12f, 0.014f), 0.012f, Surface.GlossBlack)
    loop(s, 0f, -0.01f, 0.222f, 0.126f, 0.012f, 0.007f, Surface.Metal, round = 0.3f)
    box(s, 0f, 0.008f, 0.016f, V3(0.098f, 0.064f, 0.003f), 0.003f, Surface.RedLight, glow = 0.08f)
    box(s, 0f, 0.064f, 0.0195f, V3(0.096f, 0.006f, 0.0008f), 0.0008f, Surface.PlateWhite, glow = 0.3f)
    val icons = listOf(Surface.PlateWhite, Surface.BlueLight, Surface.RedLight, Surface.RedLight)
    for (row in 0 until 2) for (column in 0 until 4) {
      val x = -0.066f + column * 0.044f
      val y = 0.026f - row * 0.042f
      box(s, x, y, 0.0195f, V3(0.016f, 0.015f, 0.001f), 0.002f, Surface.RedLight, glow = 0.55f)
      box(s, x, y + 0.002f, 0.021f, V3(0.009f, 0.008f, 0.0008f), 0.002f, icons[(row + column) % 4], glow = 0.5f)
    }
    for (side in floatArrayOf(-1f, 1f)) {
      box(s, side * 0.158f, 0f, 0.015f, V3(0.036f, 0.07f, 0.004f), 0.006f, Surface.Rubber)
      loop(s, side * 0.158f, 0f, 0.038f, 0.072f, 0.019f, 0.0035f, Surface.Metal, round = 0.35f)
      m.ball(s.at(side * 0.07f, -0.088f, 0.02f), V3(0.012f, 0.012f, 0.012f), Surface.Metal, 5)
    }
    // The climate controls below: two knobs with blue read-outs and a red button between.
    val c = tilted(V3(0f, 0.665f, 0.6f), -0.5f)
    box(c, 0f, 0f, 0f, V3(0.13f, 0.042f, 0.012f), 0.01f, Surface.GlossBlack)
    for (side in floatArrayOf(-1f, 1f)) {
      loop(c, side * 0.085f, 0f, 0.025f, 0.025f, 0.016f, 0.005f, Surface.Metal)
      disc(c, side * 0.085f, 0f, 0.019f, 0.018f, Surface.BlueLight, glow = 0.45f)
      box(c, side * 0.04f, 0f, 0.013f, V3(0.014f, 0.01f, 0.003f), 0.003f, Surface.Metal)
    }
    m.ball(c.at(0f, 0f, 0.016f), V3(0.011f, 0.011f, 0.011f), Surface.RedLight, 5, glow = 0.5f)
  }

  private fun console() {
    m.pillow(V3(0f, 0.47f, 0.60f), V3(0.13f, 0.17f, 0.06f), 0.04f, Surface.Trim, 2)
    m.pillow(V3(0f, 0.44f, 0.10f), V3(0.115f, 0.14f, 0.47f), 0.05f, Surface.Trim, 2)
    // Bright rails down each side, round the gear lever and up to the climate controls.
    for (side in floatArrayOf(-1f, 1f)) {
      m.tube(24, 0.005f, Surface.Metal, 5) {
        val z = -0.05f + 0.68f * it
        V3(side * 0.105f, 0.585f + 0.13f * ease(0.5f, 0.63f, z), z - 0.03f * ease(0.55f, 0.63f, z))
      }
    }
    m.pillow(V3(0f, 0.583f, 0.30f), V3(0.075f, 0.004f, 0.12f), 0.004f, Surface.GlossBlack, 1)
    m.vase(V3(0f, 0.585f, 0.30f), listOf(0.05f to 0f, 0.042f to 0.03f, 0.03f to 0.07f, 0.018f to 0.1f, 0.012f to 0.12f), Surface.Rubber, 12)
    m.ball(V3(0f, 0.735f, 0.30f), V3(0.021f, 0.032f, 0.021f), Surface.Metal, 7)
    // Two cup holders in a bright figure of eight.
    val top = Plate(V3(0f, 0.585f, -0.02f), V3(1f, 0f, 0f), V3(0f, 0f, 1f))
    for (side in floatArrayOf(-1f, 1f)) {
      disc(top, side * 0.048f, 0f, 0.04f, -0.002f, Surface.GlossBlack)
      loop(top, side * 0.048f, 0f, 0.043f, 0.043f, 0.002f, 0.004f, Surface.Metal)
    }
    m.pillow(V3(0f, 0.64f, -0.32f), V3(0.11f, 0.05f, 0.17f), 0.04f, Surface.Trim, 2)
  }

  /** A sports seat with bolsters and a suede middle, for a person sitting at [x]. */
  private fun seat(x: Float) {
    val lean: (V3) -> V3 = { V3(it.x, it.y, it.z - (it.y - 0.58f) * 0.26f) }
    m.pillow(V3(x, 0.38f, -0.12f), V3(0.2f, 0.06f, 0.22f), 0.03f, Surface.Rubber, 1)
    m.pillow(V3(x, 0.50f, -0.12f), V3(0.25f, 0.06f, 0.27f), 0.05f, Surface.Trim, 2)
    m.pillow(V3(x, 0.564f, -0.12f), V3(0.13f, 0.008f, 0.22f), 0.006f, Surface.Suede, 2)
    m.pillow(V3(x, 0.88f, -0.44f), V3(0.24f, 0.30f, 0.07f), 0.05f, Surface.Trim, 2, warp = lean)
    m.pillow(V3(x, 0.88f, -0.368f), V3(0.12f, 0.26f, 0.006f), 0.005f, Surface.Suede, 2, warp = lean)
    m.pillow(V3(x, 1.30f, -0.40f), V3(0.13f, 0.085f, 0.055f), 0.04f, Surface.Trim, 2, warp = lean)
    for (side in floatArrayOf(-1f, 1f)) {
      m.pillow(V3(x + side * 0.21f, 0.55f, -0.12f), V3(0.05f, 0.06f, 0.25f), 0.04f, Surface.Trim, 2)
      m.pillow(V3(x + side * 0.205f, 0.86f, -0.41f), V3(0.05f, 0.26f, 0.08f), 0.04f, Surface.Trim, 2, warp = lean)
      m.tube(3, 0.006f, Surface.Metal, 5) { lean(V3(x + side * 0.06f, 1.17f + 0.06f * it, -0.42f)) }
    }
  }

  // ---- Tray ----

  private fun tray() {
    val liner = Surface.Rubber
    val inside = V3(0f, 0.9f, -1.6f)
    m.wall(V3(-0.68f, 0.58f, -2.40f), V3(1.36f, 0f, 0f), V3(0f, 0f, 1.62f), liner, V3(0f, 9f, -1.6f), 0.2f)
    m.wall(V3(-0.70f, 0.58f, -0.78f), V3(1.40f, 0f, 0f), V3(0f, 0.52f, 0f), liner, inside, 0.2f)
    m.wall(V3(-0.70f, 0.58f, -2.41f), V3(1.40f, 0f, 0f), V3(0f, 0.545f, 0f), liner, inside, 0.2f)
    for (i in -5..5) { // Ribs in the floor.
      m.pillow(V3(i * 0.115f, 0.583f, -1.58f), V3(0.028f, 0.012f, 0.76f), 0.01f, liner, 2)
    }
    for (side in floatArrayOf(-1f, 1f)) {
      m.wall(V3(side * 0.69f, 0.58f, -2.42f), V3(0f, 0f, 1.66f), V3(0f, 0.545f, 0f), liner, inside, 0.2f)
      m.sheet(24, 4, paint, facing = V3(0f, 60f, -1.6f)) { u, v ->
        val z = TAIL + (-0.78f - TAIL) * u
        val outer = bodyX(z, belt(z))
        V3(side * (outer + (0.68f - outer) * v), belt(z) + 0.012f * sin(v * PI.toFloat()), z)
      }
      m.tube(8, 0.012f, liner, 6) { V3(side * 0.69f, 1.140f, -2.40f + 1.5f * it) }
      for (z in floatArrayOf(-2.1f, -1.55f, -1.0f)) { // Tie-down points.
        m.pillow(V3(side * 0.685f, 1.04f, z), V3(0.008f, 0.03f, 0.035f), 0.007f, Surface.Metal, 1)
      }
    }
    m.sheet(48, 3, paint, facing = V3(0f, 60f, TAIL)) { u, v ->
      val outer = skin(-1f, round(u), belt(TAIL))
      V3(outer.x * (1 - 0.1f * v), belt(TAIL) + 0.01f * sin(v * PI.toFloat()), outer.z + (-2.40f - outer.z) * v)
    }
  }

  // ---- Front ----

  private fun front() {
    val dark = Surface.Rubber
    /** A grille with slanted ends. [point] is how far its lower edge dips in the middle. */
    fun grille(low: Float, high: Float, half: (Float) -> Float, point: Float, bars: Int) {
      fun place(u: Float, v: Float): Pair<Float, Float> {
        val s = (u * 2 - 1) * half(v)
        return s to low + (high - low) * v - point * (1 - abs(u * 2 - 1)) * (1 - v)
      }
      patch(1f, dark, 0.004f, columns = 24, rows = 14) { u, v -> place(u, v) }
      for (i in 1..bars) line(1f, 0.006f, Surface.SeatFrame, 20) { place(0.02f + 0.96f * it, i / (bars + 1f)) }
      line(1f, 0.011f, Surface.Metal, 88) { t ->
        when {
          t < 0.4f -> place(t / 0.4f, 0f)
          t < 0.5f -> place(1f, (t - 0.4f) * 10)
          t < 0.9f -> place(1 - (t - 0.5f) / 0.4f, 1f)
          else -> place(0f, 1 - (t - 0.9f) * 10)
        }
      }
    }
    /** Widest at [waist], narrowing above and below it. */
    fun sides(low: Float, wide: Float, high: Float, waist: Float): (Float) -> Float = { v ->
      if (v < waist) low + (wide - low) * (v / waist) else wide + (high - wide) * ((v - waist) / (1 - waist))
    }
    grille(0.655f, 0.772f, sides(0.40f, 0.535f, 0.505f, 0.72f), 0.022f, 4)
    val mouth = sides(0.43f, 0.605f, 0.53f, 0.70f)
    grille(0.265f, 0.575f, mouth, 0.02f, 0)
    // The lower one is split by a gloss black bar that holds the plate.
    patch(1f, Surface.Glass, 0.013f) { u, v -> (u * 2 - 1) * (mouth(0.34f + 0.37f * v) - 0.02f) to 0.37f + 0.115f * v }
    for (y in floatArrayOf(0.30f, 0.335f, 0.515f, 0.545f)) {
      line(1f, 0.005f, Surface.SeatFrame) { (it * 2 - 1) * (mouth((y - 0.265f) / 0.31f) - 0.025f) to y }
    }
    plate(V3(0f, 0.425f, noseZ(0f, 0.425f) + 0.022f), end = 1f)

    // The round badge.
    val badge = lifted(1f, 0f, 0.715f, 0.016f)
    m.ball(badge, V3(0.056f, 0.056f, 0.010f), Surface.SeatFrame, 8)
    m.tube(28, 0.007f, Surface.Metal, 6) { badge + V3(0.058f * cos(it * TURN), 0.058f * sin(it * TURN), 0.006f) }
    m.ball(badge + V3(0.004f, 0.006f, 0.008f), V3(0.026f, 0.034f, 0.010f), Surface.Metal, 6)
    m.ball(badge + V3(-0.016f, -0.022f, 0.008f), V3(0.018f, 0.016f, 0.010f), Surface.Metal, 5)

    for (side in floatArrayOf(-1f, 1f)) {
      headlight(side)
      // Vents below them, with a bright blade.
      patch(1f, dark, 0.005f) { u, v ->
        side * (0.68f + 0.31f * u) to 0.30f + 0.02f * u + (0.10f + 0.10f * u) * v
      }
      line(1f, 0.008f, Surface.Metal) { side * (0.71f + 0.26f * it) to 0.335f + 0.035f * it }
      line(1f, 0.010f, paint) { side * (0.66f + 0.40f * it) to 0.285f + 0.02f * it }
    }
    line(1f, 0.013f, paint, 40) { (it * 2 - 1) * 1.05f to 0.235f } // Chin spoiler.
  }

  /**
   * Traced from photos: a blunt, leaning edge beside the grille, a nearly flat bottom that curls up
   * at the corner, and a top that climbs with the bonnet to a rounded end just past the corner.
   */
  private fun headlight(side: Float) {
    fun trace(points: List<Pair<Float, Float>>, t: Float): Pair<Float, Float> {
      val at = t.coerceIn(0f, 1f) * (points.size - 1)
      val i = at.toInt().coerceAtMost(points.size - 2)
      val f = at - i
      fun mix(pick: (Pair<Float, Float>) -> Float): Float {
        val p1 = pick(points[i])
        val p2 = pick(points[i + 1])
        val p0 = if (i > 0) pick(points[i - 1]) else 2 * p1 - p2
        val p3 = if (i < points.size - 2) pick(points[i + 2]) else 2 * p2 - p1
        return p1 + 0.5f * f * (p2 - p0 + f * (2 * p0 - 5 * p1 + 4 * p2 - p3 + f * (3 * (p1 - p2) + p3 - p0)))
      }
      return mix { it.first } to mix { it.second }
    }
    /** [u] runs from the grille to the side, [v] from the bottom to the top. */
    fun shape(u: Float, v: Float): Pair<Float, Float> {
      val (bs, by) = trace(LAMP_BOTTOM, u)
      val (ts, ty) = trace(LAMP_TOP, u)
      return side * (bs + (ts - bs) * v) to by + (ty - by) * v
    }
    fun part(
        surface: Surface, lift: Float, from: Float, to: Float, low: (Float) -> Float, high: (Float) -> Float,
        glow: Float = 0f, rows: Int = 6,
    ) =
        patch(1f, surface, lift, glow, 40, rows, sunk = 0.9f) { a, b ->
          val u = from + (to - from) * a
          shape(u, low(u) + (high(u) - low(u)) * b)
        }

    fun wire(radius: Float, lift: Float, steps: Int, at: (Float) -> Pair<Float, Float>) =
        m.tube(steps, radius, Surface.Metal, 6) { t ->
          val (s, y) = at(t.coerceIn(0f, 1f))
          lifted(1f, s, y, lift)
        }

    // Black gap, then the clear lens over a silver housing.
    patch(1f, Surface.Rubber, 0.003f, columns = 48, rows = 10) { u, v ->
      val (s, y) = shape(u, v)
      side * 0.87f + (s - side * 0.87f) * 1.03f to 0.755f + (y - 0.755f) * 1.07f
    }
    part(Surface.Headlight, 0.006f, 0f, 1f, { 0f }, { 1f }, 0.03f, 10)
    // Dark inside, from the grille to just behind the projector.
    part(Surface.Mask, 0.009f, 0.03f, 0.50f, { 0.09f }, { 0.80f - 0.12f * it })
    // The pale light band under the bonnet line, and the bright lower lip.
    part(Surface.PlateWhite, 0.010f, 0.02f, 0.93f, { 0.85f - 0.12f * it }, { 0.96f }, 0.12f, 3)
    wire(0.003f, 0.008f, 40) { shape(0.02f + 0.92f * it, 0.05f) }

    fun disc(s: Float, y: Float, radius: Float, dome: Float, surface: Surface, lift: Float, glow: Float = 0f) =
        m.sheet(28, 5, surface, around = centre, glow = glow) { u, v ->
          val r = radius * (1 - v)
          lifted(1f, side * (s + r * cos(u * TURN) / 1.1f), y + r * sin(u * TURN), lift + dome * (1 - (1 - v) * (1 - v)))
        }
    // Projector: a silver bowl, chrome ring, dark well and clear round lens.
    disc(0.920f, 0.727f, 0.061f, -0.001f, Surface.SeatFrame, 0.0105f)
    disc(0.920f, 0.727f, 0.040f, 0.002f, Surface.Metal, 0.012f)
    disc(0.920f, 0.727f, 0.032f, 0.002f, Surface.Mask, 0.014f)
    disc(0.920f, 0.727f, 0.026f, 0.005f, Surface.Glass, 0.015f, 0.01f)
    disc(0.914f, 0.737f, 0.005f, 0.001f, Surface.Headlight, 0.0205f, 0.08f)
    // High beam: upright facets of a reflector, catching the light differently.
    for (i in 0..4) {
      val facet = if (i % 2 == 0) Surface.SeatFrame else Surface.Metal
      val drop = 0.05f * abs(i - 2)
      part(facet, 0.011f, 0.15f + 0.034f * i, 0.182f + 0.034f * i, { 0.26f + drop }, { 0.70f - drop }, rows = 3)
    }
    // The chrome eyebrow, from the light band down between the two.
    wire(0.0035f, 0.013f, 24) { t ->
      val angle = (0.45f + 0.60f * t) * PI.toFloat()
      side * (0.920f + 0.092f * cos(angle)) to 0.716f + 0.074f * sin(angle)
    }
    // Ribbed clear corner with a hint of the amber bulb behind it.
    for (i in 0..4) wire(0.0016f, 0.007f, 10) { shape(0.74f + 0.035f * i, 0.16f + 0.56f * it) }
    part(Surface.Gold, 0.0085f, 0.685f, 0.715f, { 0.20f }, { 0.42f }, 0.02f, 4)
  }

  // ---- Back ----

  private fun rear() {
    val dark = Surface.Rubber
    for (side in floatArrayOf(-1f, 1f)) {
      fun lamp(u: Float, low: Float, high: Float): (Float) -> Pair<Float, Float> = { v ->
        side * (0.81f + 0.36f * u - 0.03f * v * u) to low + (high - low) * v
      }
      patch(-1f, dark, 0.004f, columns = 16) { u, v -> lamp(u * 1.03f - 0.015f, 0.742f, 1.026f)(v) }
      patch(-1f, Surface.PaintRed, 0.010f, 0.30f, 16, sunk = 0.9f) { u, v -> lamp(u, 0.872f, 1.015f)(v) }
      patch(-1f, Surface.PaintCream, 0.010f, 0.02f, 16, sunk = 0.9f) { u, v -> lamp(u, 0.800f, 0.868f)(v) }
      patch(-1f, Surface.PaintRed, 0.010f, 0.18f, 16, sunk = 0.9f) { u, v -> lamp(u, 0.752f, 0.796f)(v) }
      for (i in 1..4) line(-1f, 0.0025f, Surface.Metal, 12) { lamp(it, 0.800f, 0.868f)(i / 5f) }
      // Tailgate and bumper gaps.
      line(-1f, 0.004f, dark, 16) { side * 0.785f to 0.57f + 0.55f * it }
      // Twin exhausts in a cut-out.
      patch(-1f, dark, 0.004f) { u, v ->
        side * (0.50f + 0.30f * u) to 0.362f + (0.004f + 0.050f * sin(u.coerceIn(0f, 1f) * PI.toFloat()).coerceAtLeast(0f).pow(0.4f)) * v
      }
      for (x in floatArrayOf(0.495f, 0.605f)) pipe(V3(side * x, 0.345f, tailZ(x, 0.37f)))
    }
    line(-1f, 0.005f, dark, 40) { (it * 2 - 1) * 0.785f to 0.570f }
    // The bar above the plate, and the recess below it.
    for (side in floatArrayOf(-1f, 1f)) {
      line(-1f, 0.005f, paint, 10) { side * (0.40f - 0.03f * it) to 0.900f - 0.215f * it }
    }
    line(-1f, 0.005f, paint, 20) { (it * 2 - 1) * 0.37f to 0.685f }
    m.pillow(
        V3(0f, 0.918f, 0f), V3(0.40f, 0.022f, 0.022f), 0.02f, paint, 4, Triple(14, 0, 0)) {
          V3(it.x, it.y - 0.05f * it.x * it.x, it.z + tailZ(it.x, 0.918f) - 0.012f)
        }
    plate(V3(0f, 0.822f, tailZ(0f, 0.822f) - 0.010f), end = -1f)
  }

  private fun pipe(at: V3) {
    val steel = Surface.SeatFrame
    m.sheet(20, 1, steel, around = at) { u, v ->
      at + V3(0.047f * cos(u * TURN), 0.047f * sin(u * TURN), 0.16f - 0.21f * v)
    }
    m.tube(20, 0.005f, steel, 6) { at + V3(0.045f * cos(it * TURN), 0.045f * sin(it * TURN), -0.05f) }
    m.sheet(20, 3, Surface.Mask, facing = at + V3(0f, 0f, -5f)) { u, v ->
      at + V3(0.041f * cos(u * TURN), 0.041f * sin(u * TURN), 0f) * (1 - v) + V3(0f, 0f, -0.048f + 0.1f * v)
    }
  }

  // ---- Plates ----

  /** Black with white characters. The number is made up. */
  private fun plate(at: V3, end: Float) {
    val face = at + V3(0f, 0f, end * 0.002f)
    m.pillow(face, V3(0.183f, 0.065f, 0.005f), 0.0045f, Surface.Mask, 1)
    // A white rim around the black, not behind it, where it could show through.
    for (side in floatArrayOf(-1f, 1f)) {
      m.pillow(face + V3(0f, side * 0.067f, 0f), V3(0.188f, 0.003f, 0.005f), 0.002f, Surface.PlateWhite, 1, glow = 0.02f)
      m.pillow(face + V3(side * 0.185f, 0f, 0f), V3(0.003f, 0.065f, 0.005f), 0.002f, Surface.PlateWhite, 1, glow = 0.02f)
    }
    // Right is +x when you look at the back of the car, and -x at the front.
    val right = -end
    fun write(text: String, middle: Float, base: Float, width: Float, height: Float, gap: Float, thick: Float) {
      val step = width + gap
      text.forEachIndexed { i, letter ->
        val left = middle + (i - (text.length - 1) / 2f) * step - width / 2
        for (stroke in GLYPHS.getValue(letter)) {
          m.tube((stroke.size - 1) * 3, thick, Surface.PlateWhite, 5, glow = 0.05f) { t ->
            val place = t.coerceIn(0f, 1f) * (stroke.size - 1)
            val n = place.toInt().coerceAtMost(stroke.size - 2)
            val (ax, ay) = stroke[n]
            val (bx, by) = stroke[n + 1]
            val x = left + width * (ax + (bx - ax) * (place - n))
            val y = base + height * (ay + (by - ay) * (place - n))
            // Half a stroke stands out from the plate.
            at + V3(right * x, y, end * 0.0075f)
          }
        }
      }
    }
    val stacked = end > 0
    val shift = if (stacked) 0.013f else 0f
    val size = if (stacked) 0.033f else 0.036f
    write("000", -0.092f * size / 0.036f + shift, -0.050f + shift, size, 0.076f, 0.018f, 0.0052f)
    write("PLX", 0.092f * size / 0.036f + shift, -0.050f + shift, size, 0.076f, 0.018f, 0.0052f)
    if (stacked) "QLD".forEachIndexed { i, letter -> write("$letter", -0.165f, 0.018f - 0.030f * i, 0.015f, 0.022f, 0f, 0.002f) }
    else write("QLD", 0f, 0.037f, 0.010f, 0.016f, 0.006f, 0.0016f)
    m.ball(at + V3(right * shift, shift - 0.012f, end * 0.007f), V3(0.005f, 0.005f, 0.003f), Surface.PlateWhite, 4, 0.05f)
  }

  // ---- Sides ----

  private fun sideDetails(side: Float) {
    // Chrome fender vent, leaning back, with a dark mesh centre.
    fun vent(surface: Surface, half: Float, inset: Float, lift: Float) =
        m.sheet(4, 14, surface, around = centre) { u, v ->
          val t = inset + (1 - 2 * inset) * v
          val y = 0.385f + 0.325f * t
          val z = 1.035f + 0.115f * t + (u * 2 - 1) * half * (0.55f + 0.45f * t)
          V3(side * (bodyX(z, y) + lift), y, z)
        }
    vent(Surface.Metal, 0.050f, 0f, 0.008f)
    vent(Surface.Rubber, 0.030f, 0.07f, 0.011f)
    m.tube(4, 0.006f, Surface.Metal, 5) {
      val y = 0.600f + 0.004f * it
      val z = 1.085f + 0.055f * it
      V3(side * (bodyX(z, y) + 0.012f), y, z)
    }

    // Door and fuel flap gaps.
    seam(side, V3(0f, 0.31f, 0.96f), V3(0f, belt(0.94f), 0.94f))
    seam(side, V3(0f, 0.31f, -0.17f), V3(0f, belt(-0.23f), -0.23f))
    seam(side, V3(0f, 0.31f, -0.17f), V3(0f, 0.31f, 0.96f))
    seam(side, V3(0f, 0.690f, TAIL), V3(0f, 0.665f, REAR_AXLE - ARCH + 0.16f))
    if (side > 0) {
      m.tube(28, 0.003f, Surface.Rubber, 4) {
        val y = 0.925f + 0.085f * sin(it * TURN)
        val z = -1.69f + 0.085f * cos(it * TURN)
        V3(side * bodyX(z, y), y, z)
      }
    }
    val grip = V3(0f, 0.890f, -0.04f)
    m.ball(V3(side * (bodyX(grip.z, grip.y) - 0.012f), grip.y, grip.z), V3(0.016f, 0.035f, 0.075f), Surface.Rubber, 6)
    m.tube(10, 0.013f, paint, 8) {
      val z = grip.z - 0.11f + 0.22f * it
      V3(side * (bodyX(z, grip.y) + 0.004f + 0.022f * sin(it * PI.toFloat()).coerceAtLeast(0f).pow(0.5f)), grip.y, z)
    }

    // Side skirt: flares out of the body, then tucks under.
    val skirt = listOf(0.325f to 0.001f, 0.312f to 0.014f, 0.270f to 0.024f, 0.215f to 0.028f, 0.195f to 0.018f, 0.190f to -0.06f)
    m.sheet(40, 10, paint, facing = V3(side * 30f, -8f, 0.15f)) { u, v ->
      val z = REAR_AXLE + ARCH + (FRONT_AXLE - REAR_AXLE - 2 * ARCH) * u
      val place = v.coerceIn(0f, 1f) * (skirt.size - 1)
      val i = place.toInt().coerceAtMost(skirt.size - 2)
      val (y0, x0) = skirt[i]
      val (y1, x1) = skirt[i + 1]
      val y = y0 + (y1 - y0) * (place - i)
      // Clear of the wheel arches, whose flare would kink the ends.
      val level = z.coerceIn(REAR_AXLE + ARCH + 0.13f, FRONT_AXLE - ARCH - 0.13f)
      V3(side * (bodyX(level, 0.325f) + x0 + (x1 - x0) * (place - i)), y - 0.02f * u * v, z)
    }

    // Mirror.
    val mirror = V3(side * 1.02f, 1.050f, 0.70f)
    m.pillow(mirror, V3(0.105f, 0.072f, 0.070f), 0.06f, paint, 4, Triple(2, 1, 0)) {
      it + V3(0f, 0f, -0.35f * (abs(it.x) - 0.92f).coerceAtLeast(0f))
    }
    m.pillow(mirror + V3(0f, 0f, -0.066f), V3(0.088f, 0.052f, 0.012f), 0.01f, Surface.Glass, 2)
    m.tube(3, 0.02f, Surface.Rubber, 6) { V3(side * (0.84f + 0.11f * it), 1.015f + 0.02f * it, 0.74f) }
  }

  private fun wheel(side: Float, z: Float) {
    val at = V3(side * 0.80f, HUB, z)
    fun ring(u: Float, radius: Float, x: Float) =
        at + V3(side * x, radius * cos(u * TURN), radius * sin(u * TURN))
    // Low-profile tyre with a square shoulder.
    m.sheet(44, 12, Surface.Rubber, around = at) { u, v ->
      val angle = v * PI.toFloat()
      val x = -cos(angle).let { sign(it) * abs(it).pow(0.45f) } * 0.118f
      ring(u, 0.238f + 0.099f * sin(angle).coerceAtLeast(0f).pow(0.45f), x)
    }
    m.sheet(36, 2, Surface.SeatFrame, facing = at) { u, v -> ring(u, 0.238f, 0.112f - 0.16f * v) }
    m.sheet(36, 2, Surface.Mask, facing = at + V3(side * 9f, 0f, 0f)) { u, v -> ring(u, 0.24f * (1 - v), -0.02f) }
    m.sheet(30, 2, Surface.Metal, facing = at + V3(side * 9f, 0f, 0f)) { u, v -> // Brake disc.
      ring(u, 0.15f - 0.09f * v, 0.0f)
    }
    m.tube(44, 0.008f, Surface.Metal, 6) { ring(it, 0.238f, 0.112f) }
    // Five pairs of spokes: machined faces on dark sides.
    for (i in 0 until 5) for (twin in floatArrayOf(-1f, 1f)) {
      val turn = i * TURN / 5
      fun blade(radius: Float) = 0.010f + 0.011f * ease(0.05f, 0.17f, radius) - 0.003f * ease(0.19f, 0.23f, radius)
      fun spoke(radius: Float, across: Float, x: Float): V3 {
        val off = twin * (0.016f + 0.115f * (radius - 0.045f)) + across * blade(radius)
        return at +
            V3(side * x, radius * cos(turn) - off * sin(turn), radius * sin(turn) + off * cos(turn))
      }
      fun face(radius: Float) = 0.088f + 0.022f * ease(0.06f, 0.22f, radius)
      for (edge in floatArrayOf(-1f, 1f)) {
        m.sheet(6, 1, Surface.SeatFrame, around = spoke(0.15f, 0f, 0.07f)) { u, v ->
          val radius = 0.045f + 0.185f * u
          spoke(radius, edge, face(radius) - 0.05f * v)
        }
      }
      m.sheet(6, 3, Surface.Metal, facing = at + V3(side * 9f, 0f, 0f)) { u, v ->
        val radius = 0.045f + 0.185f * u
        val across = v * 2 - 1
        spoke(radius, across, face(radius) + 0.003f * (1 - across * across))
      }
    }
    m.ball(at + V3(side * 0.085f, 0f, 0f), V3(0.016f, 0.045f, 0.045f), Surface.SeatFrame, 7)
    m.ball(at + V3(side * 0.094f, 0f, 0f), V3(0.012f, 0.026f, 0.026f), Surface.Metal, 6)
    for (i in 0 until 5) {
      val angle = (i + 0.5f) / 5
      m.ball(ring(angle, 0.058f, 0.083f), V3(0.012f, 0.009f, 0.009f), Surface.Metal, 4)
    }
  }

  private companion object {
    const val SILL = 0.21f
    const val HUB = 0.337f
    const val ARCH = 0.385f
    const val FRONT_AXLE = 1.64f
    const val REAR_AXLE = -1.37f
    const val NOSE = 2.17f
    const val TAIL = -2.36f
    const val BONNET = 1.08f
    const val SCREEN_TOP = 0.36f
    const val ROOF_END = -0.42f
    const val SAIL_END = -0.80f

    /** Measured from side-on photos: place along the car, then height, in metres. */
    val BELT =
        listOf(
            -2.36f to 1.125f, -1.6f to 1.135f, -0.80f to 1.135f, -0.50f to 1.065f, -0.20f to 1.035f,
            0.40f to 0.995f, 0.92f to 0.975f, 1.18f to 1.030f, 1.55f to 1.000f, 1.80f to 0.945f,
            2.05f to 0.888f, 2.17f to 0.855f)
    val ROOF =
        listOf(
            -0.80f to 1.135f, -0.74f to 1.170f, -0.66f to 1.270f, -0.57f to 1.370f, -0.47f to 1.430f,
            -0.35f to 1.459f, -0.18f to 1.468f, 0.02f to 1.460f, 0.20f to 1.427f, 0.38f to 1.370f,
            0.67f to 1.252f, 0.96f to 1.115f, 1.15f to 1.028f)

    /** Headlight edges from the grille outwards: place along the nose, then height. */
    val LAMP_BOTTOM =
        listOf(
            0.605f to 0.660f, 0.690f to 0.660f, 0.775f to 0.657f, 0.855f to 0.652f, 0.930f to 0.658f,
            0.995f to 0.680f, 1.050f to 0.712f, 1.095f to 0.752f, 1.130f to 0.805f)
    val LAMP_TOP =
        listOf(
            0.655f to 0.758f, 0.725f to 0.776f, 0.795f to 0.792f, 0.865f to 0.807f, 0.930f to 0.820f,
            0.990f to 0.831f, 1.045f to 0.840f, 1.095f to 0.845f, 1.130f to 0.830f)

    /** The badge on the dash: three slanted letters, as strokes from the middle. */
    val SSV: List<List<Pair<Float, Float>>> = run {
      fun s(at: Float) =
          List(17) {
            // An S: round the top from the right, across the middle, round the bottom to the left.
            val t = it / 16f
            val a = t * 2 * PI.toFloat()
            val top = t < 0.5f
            val angle = if (top) 0.15f * PI.toFloat() + a * 1.7f else PI.toFloat() * 1.85f - (a - PI.toFloat()) * 1.7f
            val cy = if (top) 0.25f else -0.25f
            val x = 0.45f * cos(angle) * (if (top) 1f else -1f)
            val y = cy + 0.25f * sin(angle)
            at + x + (y + 0.5f) * 0.25f to y
          }
      listOf(s(-1.6f), s(-0.4f), listOf(0.35f to 0.5f, 0.75f to -0.5f, 1.35f to 0.5f))
    }

    /** A lion holding a stone, in a box from -1 to 1. */
    val LION: List<List<Pair<Float, Float>>> =
        listOf(
            listOf(-0.6f to -0.05f, -0.3f to 0.18f, 0.1f to 0.22f, 0.45f to 0.12f), // Back.
            listOf(0.35f to 0.2f, 0.42f to 0.52f, 0.68f to 0.6f, 0.82f to 0.38f, 0.7f to 0.15f, 0.48f to 0.08f), // Mane.
            listOf(0.5f to 0.1f, 0.35f to -0.15f, 0.12f to -0.32f), // A paw reaching for the stone.
            listOf(-0.42f to 0.05f, -0.5f to -0.3f, -0.62f to -0.55f), // Back legs.
            listOf(-0.2f to 0.1f, -0.15f to -0.25f, -0.2f to -0.55f),
            listOf(-0.6f to -0.05f, -0.82f to 0.22f, -0.7f to 0.5f, -0.55f to 0.42f), // Tail.
            listOf(0.05f to -0.4f, 0.0f to -0.55f, -0.08f to -0.48f, -0.04f to -0.36f, 0.05f to -0.4f), // Stone.
        )

    /** Letters as pen strokes in a 1 by 1 box, with y up. */
    val GLYPHS: Map<Char, List<List<Pair<Float, Float>>>> = run {
      val round =
          List(21) {
            val a = it * TURN / 20
            fun soft(value: Float) = sign(value) * abs(value).pow(0.55f)
            0.5f + 0.5f * soft(cos(a)) to 0.5f + 0.5f * soft(sin(a))
          }
      mapOf(
          '0' to listOf(round),
          'Q' to listOf(round, listOf(0.6f to 0.3f, 1.05f to -0.08f)),
          'P' to
              listOf(
                  listOf(0f to 0f, 0f to 1f),
                  listOf(0f to 1f, 0.6f to 1f, 0.9f to 0.92f, 1f to 0.75f, 0.9f to 0.56f, 0.6f to 0.48f, 0f to 0.48f),
              ),
          'L' to listOf(listOf(0f to 1f, 0f to 0f), listOf(0f to 0f, 0.95f to 0f)),
          'X' to listOf(listOf(0f to 0f, 1f to 1f), listOf(0f to 1f, 1f to 0f)),
          'D' to
              listOf(
                  listOf(0f to 0f, 0f to 1f),
                  listOf(0f to 1f, 0.5f to 1f, 0.9f to 0.85f, 1f to 0.5f, 0.9f to 0.15f, 0.5f to 0f, 0f to 0f),
              ),
      )
    }
  }
}
