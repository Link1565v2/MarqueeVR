package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Things to throw, and what holds them. */
enum class Snack(val radius: Float) {
  Tomato(0.036f),
  Popcorn(0.013f),
  /** A squashed tomato, flat against whatever it hit. */
  Splat(0f),
  /** A bowl that hands out tomatoes. */
  Basket(0.12f),
  /** A tub that hands out popcorn. */
  Tub(0.1f),
}

/**
 * Something to draw: model [kind] at [at], turned by [roll] about its own forward axis, then [pitch]
 * degrees up and [yaw] degrees to the right, and scaled by [scale]: a splat shrinks away.
 */
class Shown(
    val kind: Snack,
    val at: V3,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val scale: Float = 1f,
) {
  /** Where a point of the model ends up. */
  fun place(p: V3): V3 {
    val r = roll * DEGREES
    val rolled = V3(p.x * cos(r) - p.y * sin(r), p.x * sin(r) + p.y * cos(r), p.z) * scale
    return at + CinemaLayout.turn(rolled, yaw, pitch)
  }

  fun turn(n: V3): V3 {
    val r = roll * DEGREES
    return CinemaLayout.turn(V3(n.x * cos(r) - n.y * sin(r), n.x * sin(r) + n.y * cos(r), n.z), yaw, pitch)
  }
}

private const val DEGREES = PI.toFloat() / 180
private const val TURN = 2 * PI.toFloat()

/** The models, each around its own origin. A splat faces +Z; the basket and tub stand on y = 0. */
object SnackModels {
  /** Lit as if by a dim room, since they move about; the film lights them as well. */
  private val ambient = V3(0.45f, 0.42f, 0.4f)

  val tomato: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          tomato(V3(0f, 0f, 0f), 1f)
        }
        .build(emptyList(), ambient)
  }

  val popcorn: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          openness = { 1f }
          ball(V3(0f, 0f, 0f), V3(0.009f, 0.008f, 0.009f), Surface.Popcorn, 5)
          ball(V3(0.006f, 0.004f, 0.002f), V3(0.007f, 0.006f, 0.007f), Surface.Popcorn, 4)
          ball(V3(-0.004f, 0.005f, -0.004f), V3(0.0065f, 0.006f, 0.006f), Surface.Popcorn, 4)
          ball(V3(0.001f, -0.005f, 0.005f), V3(0.006f, 0.005f, 0.006f), Surface.Popcorn, 4)
        }
        .build(emptyList(), ambient)
  }

  val splat: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          openness = { 1f }
          // A lumpy blob with a few drips around it, slightly domed so it never sinks into a curve.
          sheet(20, 3, Surface.Tomato, facing = V3(0f, 0f, 9f)) { u, v ->
            val a = u * TURN
            val edge = 0.07f * (1 + 0.22f * sin(5 * a) + 0.12f * sin(9 * a + 1f))
            V3(cos(a) * edge * v, sin(a) * edge * v, 0.006f * (1 - v * v))
          }
          for (i in 0 until 5) {
            val a = i * 1.3f + 0.4f
            val at = V3(cos(a), sin(a), 0f) * (0.09f + 0.015f * (i % 2))
            sheet(8, 1, Surface.Tomato, facing = V3(0f, 0f, 9f)) { u, v ->
              val b = u * TURN
              at + V3(cos(b) * 0.012f * v, sin(b) * 0.012f * v, 0.003f * (1 - v))
            }
          }
        }
        .build(emptyList(), ambient)
  }

  val basket: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          openness = { 0.4f + 0.6f * ease(0f, 0.08f, it.y) }
          lathe(V3(0f, 0f, 0f), listOf(0f to 0f, 0.07f to 0f, 0.11f to 0.06f, 0.115f to 0.065f), Surface.Wood, 20)
          openness = { 1f }
          for (i in 0 until 5) {
            val a = i * TURN / 5
            tomato(V3(cos(a) * 0.055f, 0.06f, sin(a) * 0.055f), 0.95f)
          }
          tomato(V3(0f, 0.09f, 0f), 1f)
        }
        .build(emptyList(), ambient)
  }

  val tub: Mesh3 by lazy {
    MeshBuilder()
        .apply {
          val random = Random(5)
          openness = { 1f }
          lathe(V3(0f, 0f, 0f), listOf(0f to 0f, 0.06f to 0f, 0.085f to 0.18f), Surface.PaintRed, 20)
          lathe(V3(0f, 0.178f, 0f), listOf(0.087f to 0f, 0.089f to 0.008f), Surface.PaintCream, 20)
          ball(V3(0f, 0.182f, 0f), V3(0.079f, 0.03f, 0.079f), Surface.Popcorn, 6)
          repeat(60) {
            val angle = random.nextFloat() * TURN
            val radius = 0.075f * sqrt(random.nextFloat())
            val at =
                V3(cos(angle) * radius, 0.19f + 0.03f * (1 - radius / 0.075f) + 0.01f * random.nextFloat(), sin(angle) * radius)
            ball(at, V3(0.014f, 0.012f, 0.014f), Surface.Popcorn, 4)
          }
        }
        .build(emptyList(), ambient)
  }

  fun of(kind: Snack): Mesh3 =
      when (kind) {
        Snack.Tomato -> tomato
        Snack.Popcorn -> popcorn
        Snack.Splat -> splat
        Snack.Basket -> basket
        Snack.Tub -> tub
      }

  private fun MeshBuilder.tomato(at: V3, size: Float) {
    openness = { 1f }
    val r = Snack.Tomato.radius * size
    // Slightly flattened, with shallow lobes.
    sheet(16, 10, Surface.Tomato, around = at) { u, v ->
      val a = u * TURN
      val b = v * PI.toFloat()
      val lobe = 1 + 0.05f * sin(5 * a) * sin(b)
      at + V3(cos(a) * sin(b) * r * lobe, cos(b) * r * 0.82f, sin(a) * sin(b) * r * lobe)
    }
    // The green star on top.
    for (i in 0 until 5) {
      val a = i * TURN / 5
      val tip = V3(cos(a), 0f, sin(a)) * (r * 0.55f)
      tube(2, r * 0.07f, Surface.Leaf, 4) { at + V3(0f, r * 0.8f, 0f) + tip * it + V3(0f, -r * 0.08f * it, 0f) }
    }
    tube(2, r * 0.07f, Surface.Leaf, 4) { at + V3(0f, r * (0.8f + 0.25f * it), 0f) }
  }

  /** All of [shown] as one mesh, for the PC, which draws them in one go. */
  fun combine(shown: List<Shown>): Mesh3 = Figure.combine(shown.map(Figure::of))
}

/** Where a pointer or a flying thing meets a surface. */
class Contact(val point: V3, val normal: V3, val along: Float)

/**
 * The triangles of a place, sorted into cells so that a short path only checks the few nearby.
 * Built once per place, away from the main thread.
 */
class Collider(mesh: Mesh3, private val cell: Float = 0.6f) {
  /** All of a place, with what is there but never drawn. */
  constructor(scene: Scene) : this(with(scene) { unseen?.let(mesh::joined) ?: mesh })

  private val positions = mesh.positions
  private val indices = mesh.indices
  private val cells = HashMap<Long, IntArray>()

  init {
    val lists = HashMap<Long, Ints>()
    for (t in indices.indices step 3) {
      var lowX = Float.MAX_VALUE
      var lowY = Float.MAX_VALUE
      var lowZ = Float.MAX_VALUE
      var highX = -Float.MAX_VALUE
      var highY = -Float.MAX_VALUE
      var highZ = -Float.MAX_VALUE
      for (k in 0..2) {
        val i = indices[t + k] * 3
        lowX = min(lowX, positions[i]); highX = max(highX, positions[i])
        lowY = min(lowY, positions[i + 1]); highY = max(highY, positions[i + 1])
        lowZ = min(lowZ, positions[i + 2]); highZ = max(highZ, positions[i + 2])
      }
      // Far-off scenery is never reached.
      if (lowX > REACH || highX < -REACH || lowZ > REACH || highZ < -REACH || lowY > 30f) continue
      for (x in index(lowX)..index(highX)) for (y in index(lowY)..index(highY)) for (z in index(lowZ)..index(highZ)) {
        lists.getOrPut(key(x, y, z)) { Ints() }.add(t)
      }
    }
    for ((key, list) in lists) cells[key] = list.data.copyOf(list.size)
  }

  private fun index(value: Float) = floor(value.coerceIn(-REACH, REACH) / cell).toInt()

  private fun key(x: Int, y: Int, z: Int): Long =
      ((x + 1024).toLong() shl 42) or ((y + 1024).toLong() shl 21) or (z + 1024).toLong()

  /** The first surface on the way from [from] to [to], with its normal turned towards [from]. */
  fun hit(from: V3, to: V3): Contact? {
    var best: Contact? = null
    val way = to - from
    if (!(way.length() < 5f)) return null // Nothing moves that far in a frame.
    for (x in index(min(from.x, to.x))..index(max(from.x, to.x)))
      for (y in index(min(from.y, to.y))..index(max(from.y, to.y)))
        for (z in index(min(from.z, to.z))..index(max(from.z, to.z))) {
          val triangles = cells[key(x, y, z)] ?: continue
          // A triangle in several cells is checked more than once, which is cheaper than keeping track.
          for (t in triangles) {
            val along = cross(from, way, t) ?: continue
            if (along < (best?.along ?: 1f)) best = Contact(from + way * along, normal(t, way), along)
          }
        }
    return best
  }

  private fun corner(t: Int, k: Int) = indices[t + k] * 3

  private fun normal(t: Int, way: V3): V3 {
    val a = corner(t, 0)
    val b = corner(t, 1)
    val c = corner(t, 2)
    val ab = V3(positions[b] - positions[a], positions[b + 1] - positions[a + 1], positions[b + 2] - positions[a + 2])
    val ac = V3(positions[c] - positions[a], positions[c + 1] - positions[a + 1], positions[c + 2] - positions[a + 2])
    val n = ab.cross(ac).normalized()
    return if (n.dot(way) > 0) n * -1f else n
  }

  /** How far along [way] it meets triangle [t] (from 0 to 1), or null. Both sides count. */
  private fun cross(from: V3, way: V3, t: Int): Float? {
    val a = corner(t, 0)
    val b = corner(t, 1)
    val c = corner(t, 2)
    val e1x = positions[b] - positions[a]
    val e1y = positions[b + 1] - positions[a + 1]
    val e1z = positions[b + 2] - positions[a + 2]
    val e2x = positions[c] - positions[a]
    val e2y = positions[c + 1] - positions[a + 1]
    val e2z = positions[c + 2] - positions[a + 2]
    val px = way.y * e2z - way.z * e2y
    val py = way.z * e2x - way.x * e2z
    val pz = way.x * e2y - way.y * e2x
    val det = e1x * px + e1y * py + e1z * pz
    if (abs(det) < 1e-10f) return null
    val inv = 1 / det
    val tx = from.x - positions[a]
    val ty = from.y - positions[a + 1]
    val tz = from.z - positions[a + 2]
    val u = (tx * px + ty * py + tz * pz) * inv
    if (u < 0 || u > 1) return null
    val qx = ty * e1z - tz * e1y
    val qy = tz * e1x - tx * e1z
    val qz = tx * e1y - ty * e1x
    val v = (way.x * qx + way.y * qy + way.z * qz) * inv
    if (v < 0 || u + v > 1) return null
    val along = (e2x * qx + e2y * qy + e2z * qz) * inv
    return along.takeIf { it in 0f..1f }
  }

  private class Ints {
    var data = IntArray(16)
    var size = 0

    fun add(value: Int) {
      if (size == data.size) data = data.copyOf(size * 2)
      data[size++] = value
    }
  }

  companion object {
    private const val REACH = 60f
  }
}

/** Where the path from [from] to [to] meets the front of the film, or null. */
fun ScreenPlacement.hit(from: V3, to: V3): Contact? {
  val way = to - from
  val radius = radius
  if (radius == null) {
    // Flat, facing the viewer at z.
    if (from.z > z || to.z < z || way.z <= 0f) return null
    val along = (z - from.z) / way.z
    val point = from + way * along
    if (abs(point.x - x) > width / 2 || abs(point.y - y) > height / 2) return null
    return Contact(point, V3(0f, 0f, -1f), along)
  }
  // Curved round a vertical axis behind the viewer, so it is met from the inside on the way out.
  val cx = x
  val cz = z - radius
  val ox = from.x - cx
  val oz = from.z - cz
  val a = way.x * way.x + way.z * way.z
  if (a < 1e-9f) return null
  val b = 2 * (ox * way.x + oz * way.z)
  val c = ox * ox + oz * oz - radius * radius
  if (c > 0f) return null // Already beyond it.
  val along = (-b + sqrt(max(0f, b * b - 4 * a * c))) / (2 * a)
  if (along !in 0f..1f) return null
  val point = from + way * along
  val angle = atan2(point.x - cx, point.z - cz)
  if (abs(angle) * radius > width / 2 || abs(point.y - y) > height / 2) return null
  return Contact(point, V3(cx - point.x, 0f, cz - point.z).normalized(), along)
}

/**
 * A hand, as it is this frame. A tracked hand with no controller in it is [bare]: it shakes more,
 * so it reaches a little further. [tracked]: its fingers are only seen by the headset's cameras,
 * which notice them open late and lose sight of them at times.
 */
class Hand(val id: Int, val at: V3, val grip: Boolean, val bare: Boolean = false, val tracked: Boolean = false)

/** Something let go of: what it is, where, and how fast it went. */
class Thrown(val kind: Snack, val at: V3, val velocity: V3)

/**
 * Tomatoes and popcorn: picked up with the grip button, thrown by letting go. Tomatoes splat on
 * whatever they hit hard, popcorn bounces and settles. Nothing here ever touches the film.
 */
class Snacks(private val random: Random = Random(11)) {
  private class Piece(val kind: Snack, var at: V3) {
    var velocity = V3(0f, 0f, 0f)
    var angles = V3(random(360f), random(360f), random(360f))
    var spin = V3(0f, 0f, 0f)
    /** The hand holding it, and where in that hand. */
    var hand: Int? = null
    var grip = V3(0f, 0f, 0f)
    var still = 0f
    var age = 0f
    var resting = false
    /** For a splat: the way it faces, and how big it is. */
    var facing = V3(0f, 0f, -1f)
    var size = 1f
    /** Where it was let go, which a splat on the far-off film is made bigger for. */
    var thrownFrom = V3(0f, 0f, 0f)
    /** Thrown by someone else in the room: only they can pick it up. */
    var remote = false

    companion object {
      private val angleRandom = Random(3)

      fun random(range: Float) = angleRandom.nextFloat() * range
    }
  }

  private val pieces = ArrayList<Piece>()
  private val gripping = HashMap<Int, Boolean>()
  private val trails = HashMap<Int, ArrayDeque<Pair<Float, V3>>>()
  private var time = 0f
  /** Hands without a controller, which are seen late and lose their way more. */
  private val tracked = HashSet<Int>()
  /** Since when such a hand has been open, or out of sight, while it still holds on. */
  private val opened = HashMap<Int, Float>()
  private val lost = HashMap<Int, Float>()
  /** When each hand last closed on something. */
  private val grabbed = HashMap<Int, Float>()

  /** The way the viewer looks, which throws are helped towards. */
  var look: V3? = null

  /** The basket and the tub, beside the viewer. Null where there are none. */
  var tray: Pair<Shown, Shown>? = null

  /** The surfaces things land on. Null until the place is ready, and while it is, nothing flies. */
  var collider: Collider? = null

  /** The film, which tomatoes splat on. */
  var screen: ScreenPlacement? = null

  /** Told about everything thrown here, so others in the room see it fly. */
  var onThrow: ((List<Thrown>) -> Unit)? = null

  /** Throws what someone else threw. */
  fun launch(thrown: List<Thrown>) {
    if (collider == null) return
    for (t in thrown) {
      if (t.kind != Snack.Tomato && t.kind != Snack.Popcorn) continue
      val piece = add(t.kind, t.at)
      piece.remote = true
      piece.thrownFrom = t.at
      piece.velocity = t.velocity
      piece.spin = V3(spread(500f), spread(500f), spread(500f)) * if (t.velocity.length() > 1f) 1f else 0.2f
    }
  }

  /** What hand [id] holds, if anything. */
  fun holding(id: Int): Snack? =
      pieces.firstOrNull { it.hand == id && it.kind == Snack.Tomato }?.kind
          ?: pieces.firstOrNull { it.hand == id }?.kind

  val isEmpty
    get() = pieces.isEmpty()

  fun clear() {
    pieces.clear()
  }

  /** Lets go of everything held, without throwing it. */
  fun drop() {
    for (piece in pieces) piece.hand = null
  }

  /** Moves everything on by [seconds], with the hands as they are now. */
  fun step(hands: List<Hand>, seconds: Float) {
    val dt = seconds.coerceIn(0f, 0.05f)
    time += dt
    for (hand in hands) handle(hand)
    // A hand that goes out of sight mid-throw, as tracked hands do, throws at the speed it last had.
    // It gets a moment to come back first: hands are often lost behind the head as they wind up.
    for (id in gripping.keys.toList()) {
      if (hands.any { it.id == id }) continue
      if (id in tracked && holding(id) != null && time - lost.getOrPut(id) { time } < LOST) continue
      lost.remove(id)
      opened.remove(id)
      var v = trails[id]?.let { throwing(id, it) } ?: V3(0f, 0f, 0f)
      // Never seen again after winding up, so not on its way down: it was thrown where the viewer looks.
      val ahead = ahead()
      if (id in tracked && ahead != null && v.length() > 1.2f && v.dot(ahead) < 0f && v.y > -0.3f * v.length()) {
        v = ahead * max(v.length(), REAL_THROW + 1f)
      }
      release(id, v, aims = true)
    }
    // One step a frame on the headset: paths are checked from end to end, so nothing slips through.
    val steps = max(1, (dt / 0.015f).toInt())
    repeat(steps) { move(dt / steps) }
    age(dt)
  }

  private fun handle(hand: Hand) {
    lost.remove(hand.id)
    if (hand.tracked) tracked += hand.id else tracked -= hand.id
    val trail = trails.getOrPut(hand.id) { ArrayDeque() }
    trail.addLast(time to hand.at)
    while (trail.size > 2 && time - trail.first().first > MEMORY) trail.removeFirst()
    val was = gripping[hand.id] ?: false
    if (hand.grip) {
      opened.remove(hand.id)
      gripping[hand.id] = true
      if (!was) {
        grabbed[hand.id] = time
        grab(hand)
      } else if (hand.tracked && swung(hand.id, trail) && holding(hand.id) != null) {
        // Fingers are seen to open well after they do, so a swing that is over has thrown.
        release(hand.id, throwing(hand.id, trail), aims = true)
        gripping[hand.id] = true // Nothing new is picked up until it opens.
      }
    } else if (was) {
      // A moving hand can seem to open for a frame: only one that stays open lets go.
      val since = opened.getOrPut(hand.id) { time }
      if (!hand.tracked || time - since >= OPEN) {
        release(hand.id, throwing(hand.id, trail), aims = true)
        gripping[hand.id] = false
      }
    }
    for (piece in pieces) if (piece.hand == hand.id) {
      piece.at = hand.at + piece.grip
      piece.resting = false
      piece.still = 0f
    }
  }

  /** The way the viewer looks along the ground, or null when that isn't known. */
  private fun ahead(): V3? = look?.let { V3(it.x, 0f, it.z) }?.takeIf { it.length() > 0.05f }?.normalized()

  /** How fast the hand went over the [span] seconds up to sample [end] of its [trail]. */
  private fun velocity(trail: ArrayDeque<Pair<Float, V3>>, end: Int = trail.size - 1, span: Float = 0.09f): V3 {
    if (end < 1) return V3(0f, 0f, 0f)
    val (t1, p1) = trail[end]
    var start = end - 1
    while (start > 0 && t1 - trail[start - 1].first <= span) start--
    val (t0, p0) = trail[start]
    val dt = t1 - t0
    if (dt < 0.02f) return V3(0f, 0f, 0f)
    // Faster than anyone throws is a jump in tracking, not a throw.
    val v = (p1 - p0) * (1 / dt)
    return if (v.length() > MAX_THROW) v * (MAX_THROW / v.length()) else v
  }

  /** The fastest the hand went towards where the viewer looks, in the moments just past. */
  private fun peak(id: Int, trail: ArrayDeque<Pair<Float, V3>>, ahead: V3): V3 {
    // Reaching for something isn't part of the throw that follows.
    val since = (grabbed[id] ?: 0f) + 0.07f
    return (1 until trail.size)
        .filter { trail[it].first > since }
        .map { velocity(trail, it, 0.07f) }
        .maxByOrNull { it.dot(ahead) } ?: V3(0f, 0f, 0f)
  }

  /**
   * The speed a throw leaves at. People let go late, when the hand already swings down or comes
   * back, so a swing forwards just before counts rather than that.
   */
  private fun throwing(id: Int, trail: ArrayDeque<Pair<Float, V3>>): V3 {
    val now = velocity(trail)
    val ahead = ahead() ?: return now
    val best = peak(id, trail, ahead)
    val forward = best.dot(ahead)
    return if (forward > 1f && now.dot(ahead) < forward * 0.8f) best else now
  }

  /** Whether the hand has swung forwards as if to throw, and is slowing down again. */
  private fun swung(id: Int, trail: ArrayDeque<Pair<Float, V3>>): Boolean {
    val ahead = ahead() ?: return false
    val best = peak(id, trail, ahead).dot(ahead)
    return best > SWING && velocity(trail, span = 0.05f).dot(ahead) < best * 0.6f
  }

  /** Turns a throw that is roughly forwards some of the way to where the viewer looks, and helps it get there. */
  private fun aimed(v: V3, kind: Snack, from: V3): V3 {
    val look = look?.normalized() ?: return v
    val ahead = ahead() ?: return v
    val speed = v.length()
    val along = V3(v.x, 0f, v.z)
    if (speed < 1.2f || along.dot(ahead) < along.length() * 0.3f) return v
    val way = (along.normalized() + ahead).normalized()
    val aim = asin(look.y.coerceIn(-1f, 1f)) + 8 * DEGREES // Things fall on the way.
    var rise = max((atan2(v.y, along.length()) + aim) / 2, aim - 12 * DEGREES)
    var fast = speed * if (kind == Snack.Popcorn) 1.15f else 1.3f
    // Arms are weaker than cinemas are long: a real throw at the film gets the speed to reach it.
    val spot = if (kind == Snack.Tomato && speed > REAL_THROW) screen?.hit(from, from + look * 60f)?.point else null
    if (spot != null) {
      val far = V3(spot.x - from.x, 0f, spot.z - from.z).length()
      val high = spot.y - from.y
      rise = rise.coerceIn(atan2(high, far) + 6 * DEGREES, atan2(high, far) + 25 * DEGREES)
      val climb = far * sin(rise) / cos(rise) - high
      val needed = far / cos(rise) * sqrt(-GRAVITY.y / (2 * climb)) * (1 + far * 0.012f) // (The air slows it.)
      fast = max(fast, min(needed, speed * 4f))
    }
    return way * (cos(rise) * fast) + V3(0f, sin(rise) * fast, 0f)
  }

  /** Whether a hand at [at] would pick something up if it closed now. */
  fun canGrab(at: V3, bare: Boolean): Boolean {
    val (basket, tub) = tray ?: return false
    if (collider == null) return false
    val more = if (bare) BARE else 1f
    return pieces.any { loose(it) && (it.at - at).length() < REACH * more } ||
        (at - top(basket)).length() < TRAY_REACH * more ||
        (at - top(tub)).length() < TRAY_REACH * more
  }

  /** Whether [id] is holding on, even with nothing in it. */
  fun gripping(id: Int) = gripping[id] == true

  private fun loose(piece: Piece) = piece.hand == null && !piece.remote && piece.kind != Snack.Splat

  private fun grab(hand: Hand) {
    val (basket, tub) = tray ?: return
    if (collider == null) return
    val more = if (hand.bare) BARE else 1f
    // Something already lying there comes first, then the tray.
    val near = pieces.filter { loose(it) && (it.at - hand.at).length() < REACH * more }
    val tomato = near.filter { it.kind == Snack.Tomato }.minByOrNull { (it.at - hand.at).length() }
    when {
      tomato != null -> hold(tomato, hand, V3(0f, 0f, 0f))
      near.isNotEmpty() -> near.take(HANDFUL).forEach { hold(it, hand, it.at - hand.at) }
      (hand.at - top(basket)).length() < TRAY_REACH * more -> {
        hold(add(Snack.Tomato, hand.at), hand, V3(0f, 0f, 0f))
      }
      (hand.at - top(tub)).length() < TRAY_REACH * more -> {
        repeat(HANDFUL) {
          val offset = V3(spread(0.03f), spread(0.02f), spread(0.03f))
          hold(add(Snack.Popcorn, hand.at + offset), hand, offset)
        }
      }
    }
  }

  /** Where a hand reaches into the basket and the tub, or nothing where there are none. */
  fun reachSpots(): List<V3> = tray?.toList()?.map(::top) ?: emptyList()

  private fun top(item: Shown) = item.at + V3(0f, 0.08f, 0f)

  private fun spread(by: Float) = (random.nextFloat() * 2 - 1) * by

  private fun hold(piece: Piece, hand: Hand, offset: V3) {
    piece.hand = hand.id
    piece.grip = offset
    piece.resting = false
    piece.age = 0f
  }

  private fun add(kind: Snack, at: V3): Piece {
    val piece = Piece(kind, at)
    pieces += piece
    trim(kind)
    return piece
  }

  /** Too many slow the headset down, so the oldest go first. */
  private fun trim(kind: Snack) {
    val limit = if (kind == Snack.Popcorn) MAX_POPCORN else if (kind == Snack.Tomato) MAX_TOMATOES else MAX_SPLATS
    val same = pieces.filter { it.kind == kind && it.hand == null }
    if (same.size > limit) pieces.removeAll(same.sortedByDescending { it.age }.take(same.size - limit).toSet())
  }

  /**
   * Lets go of what hand [id] holds at [velocity], for a mouse, which aims rather than swings. The
   * flick a hand would add is taken off, so things leave at [velocity].
   */
  fun fling(id: Int, velocity: V3) {
    val boost = if (holding(id) == Snack.Popcorn) 1.1f else 1.25f
    release(id, velocity * (1 / boost))
  }

  /** [aims]: a hand threw it, which gets some help. */
  private fun release(id: Int, velocity: V3, aims: Boolean = false) {
    gripping.remove(id)
    val thrown = ArrayList<Thrown>()
    for (piece in pieces) if (piece.hand == id) {
      piece.hand = null
      piece.thrownFrom = piece.at
      // A flick sends things further than the hand alone would.
      val boost = if (piece.kind == Snack.Popcorn) 1.1f else 1.25f
      val scatter = if (piece.kind == Snack.Popcorn) velocity.length() * 0.12f else 0f
      val v = if (aims) aimed(velocity * boost, piece.kind, piece.at) else velocity * boost
      piece.velocity = v + V3(spread(scatter), spread(scatter), spread(scatter))
      piece.spin = V3(spread(500f), spread(500f), spread(500f)) * if (velocity.length() > 1f) 1f else 0.2f
      thrown += Thrown(piece.kind, piece.at, piece.velocity)
    }
    if (thrown.isNotEmpty()) onThrow?.invoke(thrown)
    trim(Snack.Popcorn)
    trim(Snack.Tomato)
  }

  private fun move(dt: Float) {
    val collider = collider ?: return
    val splats = ArrayList<Piece>()
    for (piece in pieces) {
      if (piece.hand != null || piece.resting || piece.kind == Snack.Splat) continue
      val v = piece.velocity
      // Popcorn is light, so the air slows it a lot.
      val drag = if (piece.kind == Snack.Popcorn) 0.9f else 0.02f
      val speed = v.length()
      // Worked out so that it slows things down however fast they go, and never flips them round.
      var next = (v + GRAVITY * dt) * (1 / (1 + drag * speed * dt))
      val from = piece.at
      var to = from + next * dt
      val hitScreen = screen?.hit(from, to)
      val hitRoom = collider.hit(from, to + next.normalized() * piece.kind.radius)
      val contact = listOfNotNull(hitScreen, hitRoom).minByOrNull { it.along }
      if (contact != null) {
        val n = contact.normal
        val into = -next.dot(n)
        if (piece.kind == Snack.Tomato && into > SPLAT_SPEED) {
          splats += piece
          // Clear of the surface, so the two never fight over which is in front.
          piece.at = contact.point + n * if (contact === hitScreen) SCREEN_GAP else 0.012f
          piece.facing = n
          // Bigger on the film the further it went, or it would be a dot from the seats.
          piece.size = if (contact === hitScreen) (1f + (piece.at - piece.thrownFrom).length() / 5f).coerceAtMost(4f) else 1.5f
          continue
        }
        val bounce = if (piece.kind == Snack.Popcorn) 0.35f else 0.25f
        val normal = n * next.dot(n)
        val along = next - normal
        next = along * 0.7f - normal * bounce
        to = contact.point + n * piece.kind.radius
        piece.spin = piece.spin * 0.6f
      }
      piece.velocity = next
      piece.at = to
      piece.angles = piece.angles + piece.spin * dt
      // At rest once it has hardly moved for a moment.
      if (next.length() < 0.12f) piece.still += dt else piece.still = 0f
      if (piece.still > 0.4f) {
        piece.resting = true
        piece.velocity = V3(0f, 0f, 0f)
      }
      if (piece.at.y < -20f) piece.age = Float.MAX_VALUE
    }
    for (piece in splats) {
      pieces.remove(piece)
      val splat = add(Snack.Splat, piece.at)
      splat.facing = piece.facing
      splat.size = piece.size
      splat.angles = V3(0f, 0f, random.nextFloat() * 360f)
    }
  }

  private fun age(dt: Float) {
    for (piece in pieces) if (piece.hand == null) piece.age += dt
    pieces.removeAll {
      it.hand == null &&
          it.age >
              when (it.kind) {
                Snack.Splat -> SPLAT_LIFE
                Snack.Tomato -> 90f
                else -> 120f
              }
    }
  }

  /** Everything to draw this frame. */
  fun shown(): List<Shown> {
    val list = ArrayList<Shown>(pieces.size + 2)
    tray?.let {
      list += it.first
      list += it.second
    }
    for (piece in pieces) {
      list +=
          if (piece.kind == Snack.Splat) {
            val n = piece.facing
            val fade = ((SPLAT_LIFE - piece.age) / 2f).coerceIn(0.05f, 1f)
            Shown(
                Snack.Splat, piece.at,
                atan2(n.x, n.z) / DEGREES, asin(n.y.coerceIn(-1f, 1f)) / DEGREES, piece.angles.z,
                fade * piece.size,
            )
          } else {
            Shown(piece.kind, piece.at, piece.angles.y, piece.angles.x, piece.angles.z)
          }
    }
    return list
  }

  companion object {
    private val GRAVITY = V3(0f, -9.8f, 0f)
    private const val MAX_THROW = 25f
    /** How long a hand's way is remembered, how long it must stay open, and may be out of sight, in seconds. */
    private const val MEMORY = 0.35f
    private const val OPEN = 0.05f
    private const val LOST = 0.3f
    /** A hand that goes this fast forwards, in metres a second, and slows down again has thrown. */
    private const val SWING = 1.8f
    /** A throw at least this fast, in metres a second, is meant to go far. */
    private const val REAL_THROW = 3f
    private const val REACH = 0.13f
    private const val TRAY_REACH = 0.17f
    /** How much further a bare hand reaches. Only a little: a pinch beside the armrest is for pointing. */
    private const val BARE = 1.1f
    private const val HANDFUL = 7
    /** Faster than a fall from the armrest, slower than any real throw. */
    private const val SPLAT_SPEED = 4.2f
    private const val SPLAT_LIFE = 12f
    /** In front of the film, so the splat is never behind it or touching it. */
    const val SCREEN_GAP = 0.06f
    const val MAX_TOMATOES = 14
    const val MAX_POPCORN = 150
    const val MAX_SPLATS = 24

    /** The basket and tub on the armrests of chair [index], or null where there are none. */
    fun tray(settings: CinemaSettings): Pair<Shown, Shown>? {
      val venue = Venue.of(settings.environment) ?: return null
      val chair = CinemaLayout.chair(settings)
      val floor = venue.chairs.getOrNull(chair) ?: return null
      val yaw = venue.chairYaw(chair)
      val rest = venue.armrestAt(chair)
      fun at(side: Float): V3 {
        val x = rest.x * side
        val c = cos(yaw)
        val s = sin(yaw)
        return floor + V3(x * c + rest.z * s, rest.y, rest.z * c - x * s)
      }
      val facing = CinemaLayout.facing(settings)
      return Shown(Snack.Basket, at(-1f), facing, 0f, 0f) to Shown(Snack.Tub, at(1f), facing, 0f, 0f)
    }
  }
}
