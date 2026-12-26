package app.stormlight.cinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Environment(
    val label: String,
    /** A modelled cinema, where the screen stays put and the viewer picks a seat. */
    val hasSeats: Boolean = false,
    /** Has surfaces for the film to light. */
    val hasScenery: Boolean = hasSeats,
    /** A large place, modelled in the most detail around the chosen seat. */
    val isHall: Boolean = false,
) {
  Theatre("Classic", hasSeats = true, isHall = true),
  Palace("Palace", hasSeats = true, isHall = true),
  Giant("Giant screen", hasSeats = true, isHall = true),
  Lounge("Lounge", hasSeats = true),
  DriveIn("Drive-in", hasSeats = true, isHall = true),
  Starlight("Starlight", hasScenery = true),
  Void("Black void"),
  Room("Passthrough"),
  // Rooms send a place as its number, so new ones go last: an older app must not take one for another.
  Rooftop("City rooftop", hasSeats = true),
  LivingRoom("Living room", hasSeats = true),
  Club("Music club", hasSeats = true);

  /** Outdoors at night. */
  val stars
    get() = this == Starlight || this == DriveIn || this == Rooftop

  /** Nothing but a screen, which the viewer can put anywhere. */
  val isFree
    get() = this == Void || this == Room

  companion object {
    /** Every place in the order the menus list them: the cinemas first. */
    val menu = entries.sortedBy { !it.hasSeats }
  }
}

enum class Seat(val label: String) {
  Front("Front"),
  Middle("Middle"),
  Back("Back"),
}

enum class Stereo(val label: String) {
  Mono("2D"),
  SideBySide("3D side by side"),
  OverUnder("3D over/under"),
}

enum class Projection(val label: String) {
  Flat("Screen"),
  Dome180("180°"),
  Sphere360("360°"),
}

data class VideoFormat(
    val stereo: Stereo = Stereo.Mono,
    val projection: Projection = Projection.Flat,
)

data class CinemaSettings(
    val environment: Environment = Environment.Theatre,
    val seat: Seat = Seat.Middle,
    /** 1 fills the space the environment allows. */
    val screenScale: Float = 1f,
    /** 0 is flat, 1 is the tightest curve. */
    val curve: Float = 0f,
    /** Screen distance in places without seats, in metres. */
    val distance: Float = 5f,
    val screenGlow: Boolean = true,
    val subtitleScale: Float = 1f,
    /** Where the viewer moved the screen in free places, in degrees to the right and up. */
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    /** A chair the viewer jumped to, as an index into [Venue.chairs], or -1 for [seat]. */
    val chair: Int = -1,
    /** Tomatoes and popcorn to throw, in the cinemas. */
    val snacks: Boolean = true,
)

/**
 * Remembers the screen's size, curve, distance and direction for each place, so that changing them
 * in one leaves the others alone. [saved] is an earlier [toString].
 */
class ScreenMemory(saved: String?) {
  private val screens = HashMap<Environment, List<Float>>()

  init {
    for (entry in saved.orEmpty().split(';')) {
      val parts = entry.split(':')
      val place = Environment.entries.find { it.name == parts[0] } ?: continue
      val numbers = parts.drop(1).mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
      // Older saves have no chair.
      if (numbers.size == 5) screens[place] = numbers + -1f
      if (numbers.size == 6) screens[place] = numbers
    }
  }

  /** The settings to use after [old], with the new place's own screen if the place changes. */
  fun change(old: CinemaSettings, new: CinemaSettings): CinemaSettings {
    if (old.environment == new.environment) return new
    screens[old.environment] =
        with(old) { listOf(screenScale, curve, distance, yaw, pitch, chair.toFloat()) }
    val default = CinemaSettings()
    val numbers =
        screens[new.environment]
            ?: with(default) { listOf(screenScale, curve, distance, yaw, pitch, chair.toFloat()) }
    val (scale, curve, distance, yaw, pitch) = numbers
    return new.copy(
        screenScale = scale, curve = curve, distance = distance, yaw = yaw, pitch = pitch,
        chair = numbers[5].toInt(),
    )
  }

  override fun toString() =
      screens.entries.joinToString(";") { (place, numbers) -> "$place:" + numbers.joinToString(":") }
}

/** Where the screen goes. Units are metres: +X right, +Y up, +Z from the viewer to the screen. */
data class ScreenPlacement(
    val x: Float,
    val y: Float,
    val z: Float,
    val width: Float,
    val height: Float,
    /** Null for a flat screen. */
    val radius: Float?,
    /** The way to the screen, in degrees to the right and up. It always faces the viewer. */
    val yaw: Float = 0f,
    val pitch: Float = 0f,
)

object VideoFormats {
  private val separator = Regex("[^a-z0-9]+")

  /** Guesses 3D and VR layouts from the naming conventions used for such files. */
  fun detect(fileName: String?): VideoFormat {
    val name = fileName.orEmpty().substringAfterLast('/').substringAfterLast('\\').lowercase()
    val words = name.split(separator).toSet()
    fun has(vararg names: String) = names.any { it in words }
    // "ou", "tab" and "lr" are ordinary words too, so they only count next to a 3D or VR tag.
    val tagged = has("3d", "vr", "vr180", "vr360", "180vr", "360vr", "180x180")
    val stereo =
        when {
          has("hsbs", "sbs", "fsbs", "halfsbs", "fullsbs") || (tagged && has("lr")) ->
              Stereo.SideBySide
          has("hou", "fou", "htab", "halfou", "fullou") || (tagged && has("ou", "tab", "tb")) ->
              Stereo.OverUnder
          else -> Stereo.Mono
        }
    val projection =
        when {
          has("vr180", "180vr", "180x180") || (has("vr") && has("180")) -> Projection.Dome180
          has("vr360", "360vr") || (has("vr") && has("360")) -> Projection.Sphere360
          else -> Projection.Flat
        }
    return VideoFormat(stereo, projection)
  }

  /** Shape of the picture each eye sees. Half-width 3D is stretched back to full width. */
  fun eyeAspect(width: Int, height: Int, stereo: Stereo): Float {
    if (width <= 0 || height <= 0) return 16f / 9f
    val frame = width.toFloat() / height
    return when (stereo) {
      Stereo.Mono -> frame
      Stereo.SideBySide -> if (frame > 2.7f) frame / 2 else frame
      Stereo.OverUnder -> if (frame < 1.3f) frame * 2 else frame
    }
  }
}

object CinemaLayout {
  const val MIN_SCALE = 0.4f
  const val MAX_SCALE = 1.1f
  private const val EYE_HEIGHT = Venue.SEATED_EYES
  private const val MAX_PITCH = 80f

  /** The screen sizes to choose from. */
  fun sizes(environment: Environment): ClosedFloatingPointRange<Float> =
      if (environment.isFree) 0.2f..2f else MIN_SCALE..MAX_SCALE

  /** The viewer's position on the floor. */
  fun seat(settings: CinemaSettings): FloatArray =
      floor(settings).let { floatArrayOf(it.x, it.y, it.z) }

  fun floor(settings: CinemaSettings): V3 =
      Venue.of(settings.environment)?.let { it.chairs[chair(settings)] } ?: V3(0f, 0f, 0f)

  /** How high the viewer's eyes belong above the floor they are on: standing in a club, seated elsewhere. */
  fun eyeHeight(settings: CinemaSettings): Float = Venue.of(settings.environment)?.eyeHeight ?: EYE_HEIGHT

  /**
   * How far to raise a viewer whose real eyes are [head] above their real floor. Where people stand, someone on
   * their sofa is lifted to stand with the rest. Someone who really stands isn't: they keep their own height.
   */
  fun standingLift(settings: CinemaSettings, head: Float): Float =
      if (Venue.of(settings.environment)?.standing == true) max(0f, Venue.STANDING_EYES - head) else 0f

  /** The chair the viewer sits in, as an index into [Venue.chairs], or -1 without chairs. */
  fun chair(settings: CinemaSettings): Int {
    val venue = Venue.of(settings.environment) ?: return -1
    return settings.chair.takeIf { it in venue.chairs.indices } ?: venue.chairOf(settings.seat)
  }

  /** The way the viewer faces, in degrees to the right: at the screen from wherever they sit. */
  fun facing(settings: CinemaSettings): Float =
      Venue.of(settings.environment)?.facing(floor(settings)) ?: 0f

  /**
   * The chair a pointer from [origin] along [direction] points at, other than the viewer's own.
   * The chair marked now, [keep], stays marked until the pointer is clearly on another, so a far
   * row doesn't flicker between neighbours as the hand or mouse wobbles.
   */
  fun chairAt(settings: CinemaSettings, origin: V3, direction: V3, keep: Int? = null): Int? {
    val venue = Venue.of(settings.environment) ?: return null
    val own = chair(settings)
    val reach = chairHalf(venue)
    val low = venue.pointLow
    val high = venue.chairHeight * 1.75f
    // Where people stand, pointing at the floor means the spot there, whoever could stand in between.
    if (venue.standing && direction.y < -0.02f) {
      val near = venue.chairs.indices.filter { it != own }.map { i ->
        val spot = venue.chairs[i]
        i to (origin + direction * ((spot.y - origin.y) / direction.y) - spot).length()
      }
      near.minByOrNull { it.second }?.takeIf { it.second < SPOT_REACH }?.let { return it.first }
    }
    // The chair whose upright line, from its seat to the top of its back, the pointer passes
    // closest to, by angle, so a far chair is as easy to aim at as its size on screen allows.
    // Aiming at any part of a chair picks it, even one mostly hidden behind another.
    var best: Int? = null
    var score = Float.MAX_VALUE
    var kept = Float.MAX_VALUE
    for ((i, chair) in venue.chairs.withIndex()) {
      if (i == own) continue
      val (miss, along) = missUpright(origin - chair, direction, low, high) ?: continue
      // Near, within the gap to the next chair; far, within a couple of degrees.
      if (miss >= max(reach, along * FAR_AIM)) continue
      // Of two the pointer passes about as close to, the nearer is in front.
      val value = miss / along + along * 0.0004f
      if (i == keep) kept = value
      if (value < score) {
        best = i
        score = value
      }
    }
    return if (kept <= score * 2f + 0.006f) keep else best
  }

  /** How far off a far chair a pointer may be, as a slope: about 2.6 degrees. */
  private const val FAR_AIM = 0.045f

  /** How far from a spot on the floor still means it, in metres. */
  private const val SPOT_REACH = 0.5f

  private val halves = HashMap<Venue, Float>()

  /** How far a pointer may miss a chair: a little under half the gap to its nearest neighbour. */
  private fun chairHalf(venue: Venue): Float =
      synchronized(halves) {
        halves.getOrPut(venue) {
          val chairs = venue.chairs
          var gap = Float.MAX_VALUE
          for (i in chairs.indices) for (j in i + 1 until chairs.size) {
            gap = min(gap, (chairs[i] - chairs[j]).length())
          }
          if (gap == Float.MAX_VALUE) venue.chairReach else min(venue.chairReach, gap * 0.48f)
        }
      }

  /**
   * How close a pointer from [from] (relative to a chair's floor) along [direction] passes the
   * upright from [low] to [high] above the floor, and how far along it that is; null behind.
   */
  private fun missUpright(from: V3, direction: V3, low: Float, high: Float): Pair<Float, Float>? {
    // Closest points between the pointer and the vertical line through the chair.
    val flat = V3(direction.x, 0f, direction.z)
    val flatLength = flat.dot(flat)
    var along =
        if (flatLength < 1e-6f) (low - from.y) / direction.y
        else -(from.x * direction.x + from.z * direction.z) / flatLength
    var height = from.y + direction.y * along
    if (height < low || height > high) {
      // Past an end of the upright: the closest point to that end instead.
      height = height.coerceIn(low, high)
      along = (V3(0f, height, 0f) - from).dot(direction)
    }
    if (along <= 0f) return null
    val miss = (from + direction * along - V3(0f, height, 0f)).length()
    return miss to along
  }


  /** Where the pointer from [origin] along [direction] meets a chair's mark, or null. */
  fun chairDistance(settings: CinemaSettings, index: Int, origin: V3, direction: V3): Float? {
    val venue = Venue.of(settings.environment) ?: return null
    val centre = (venue.chairs.getOrNull(index) ?: return null) + V3(0f, venue.chairHeight, 0f)
    return (centre - origin).dot(direction).takeIf { it > 0f }
  }

  /**
   * The halo over chair [index] while it is pointed at: its middle, just over the top of the
   * chair's back (over a car's roof for a car), and its radius: small up close, but never so
   * small, seen from [viewer], that a far one is hard to see. Null without that chair.
   */
  fun halo(settings: CinemaSettings, index: Int, viewer: V3? = null): Pair<V3, Float>? {
    val venue = Venue.of(settings.environment) ?: return null
    val floor = venue.chairs.getOrNull(index) ?: return null
    val car = venue.chairReach > 1f
    val middle = floor + V3(0f, venue.chairHeight + venue.haloLift, 0f)
    val far = viewer?.let { (middle - it).length() * 0.012f } ?: 0f
    return middle to max(if (car) 0.28f else 0.1f, far)
  }

  /** How far a halo leans towards the viewer, in degrees, so it reads as a ring from a seat. */
  const val HALO_TILT = 32f

  /** The middle of the ring that shows where a jump to chair [index] lands, or null. */
  fun landing(settings: CinemaSettings, index: Int): V3? {
    val venue = Venue.of(settings.environment) ?: return null
    val floor = venue.chairs.getOrNull(index) ?: return null
    return floor + V3(0f, venue.landingHeight, 0f)
  }

  /** How big the ring is, in metres across the middle. */
  fun landingRadius(settings: CinemaSettings): Float = Venue.of(settings.environment)?.landingRadius ?: 0.3f

  /**
   * The curve a jump follows, from a pointer at [from] that points along [direction], down to [to]:
   * it leaves the way the pointer points, as in most VR games, and drops onto the landing.
   */
  fun jumpArc(from: V3, direction: V3, to: V3, steps: Int = 28): List<V3> {
    val distance = (to - from).length()
    // A quadratic curve; its middle point sits along the pointer, so it leaves in that direction.
    var middle = from + direction * (distance * 0.5f)
    val top = max(from.y, to.y) + distance * 0.12f
    if (middle.y < top) middle = V3(middle.x, top, middle.z)
    return (0..steps).map { i ->
      val t = i.toFloat() / steps
      from * ((1 - t) * (1 - t)) + middle * (2 * t * (1 - t)) + to * (t * t)
    }
  }

  /** Sits the viewer in chair [index]. */
  fun jumped(settings: CinemaSettings, index: Int): CinemaSettings = settings.copy(chair = index)

  /** Where the menu and the player bar float, as seen from the viewer's chair. */
  fun panels(settings: CinemaSettings): PanelPlace =
      Venue.of(settings.environment)?.panelsAt(chair(settings))
          ?: PanelPlace(V3(0f, menuHeight(settings), 1.75f), 1f, V3(0f, -0.36f, 0.66f), 1f)

  /**
   * The chair a place is modelled around, or -1 for one model from every chair. The halls look
   * different from each chair; elsewhere only a chair with its own model, like the ute's cab.
   */
  fun modelSeat(settings: CinemaSettings): Int {
    val venue = Venue.of(settings.environment) ?: return -1
    val chair = chair(settings)
    return if (settings.environment.isHall || venue.modelledFor(chair)) chair else -1
  }

  /** Height of the middle of the menu, compared with the viewer's eyes. */
  fun menuHeight(settings: CinemaSettings): Float =
      // Turned to the screen from the side, it reaches over the chairs in the row ahead.
      -0.05f + (Venue.of(settings.environment)?.menuLift ?: 0f) +
          kotlin.math.abs(facing(settings)) * 0.004f

  fun screen(settings: CinemaSettings, aspect: Float): ScreenPlacement {
    val distance = settings.distance
    val venue = Venue.of(settings.environment)
    val (maxWidth, maxHeight) =
        when {
          venue != null -> venue.maxWidth to venue.maxHeight
          // Constant angular size, so changing the distance only changes the depth.
          settings.environment == Environment.Room -> distance * 0.9f to distance * 0.55f
          else -> distance * 1.5f to distance * 0.85f
        }
    val scale = settings.screenScale.coerceIn(sizes(settings.environment))
    val width = min(maxWidth, maxHeight * aspect) * scale
    val height = width / aspect
    val radius =
        listOfNotNull(radius(width, settings.curve), venue?.maxRadius).minOrNull()
    return if (venue != null) {
      ScreenPlacement(0f, venue.screenY, venue.screenZ, width, height, radius)
    } else if (settings.environment.isFree) {
      // A little above eye level when large, but never so high that it strains the neck.
      val lift = (0.2f + height / 2 - EYE_HEIGHT).coerceIn(0f, distance / 4)
      val at = turn(settings, V3(0f, lift, distance))
      val y = EYE_HEIGHT + at.y
      ScreenPlacement(at.x, y, at.z, width, height, radius, settings.yaw, settings.pitch)
    } else {
      ScreenPlacement(0f, max(EYE_HEIGHT, 0.2f + height / 2), distance, width, height, radius)
    }
  }

  /**
   * Where a web page (StormAmp's) goes: the screen's place at 16:10, and flat whatever the screen's curve, as the
   * page's panel is. The screen's frame and curtains are built round this while the page shows ([surround]); round
   * a curved screen, its canvas would stand in front of the page's sides and the page would reach past its frame.
   */
  fun page(settings: CinemaSettings): ScreenPlacement = screen(settings, 16f / 10f).copy(radius = null)

  // ---- Moving the screen in free places ----

  /** How far a nudge of a controller's stick turns the view, in degrees. */
  const val NUDGE = 10f

  /** How far a nudge up or down tilts a floating screen, in degrees. */
  const val NUDGE_TILT = 5f

  /** How far a nudge up or down raises the viewer in a cinema, in metres, and the most it can. */
  const val NUDGE_LIFT = 0.08f
  const val MAX_LIFT = 0.6f

  /** A floating screen tilted [degrees] further up. */
  fun tilted(settings: CinemaSettings, degrees: Float): CinemaSettings =
      settings.copy(pitch = (settings.pitch + degrees).coerceIn(-MAX_PITCH, MAX_PITCH))

  /**
   * The bar under a floating screen that a grip takes hold of, to move and resize the screen:
   * where its middle is, its size, and the way it faces (the screen's).
   */
  class Handle(val centre: V3, val width: Float, val height: Float, val yaw: Float, val pitch: Float)

  /** The bar under the screen at [place], where it floats freely; null elsewhere. */
  fun handle(settings: CinemaSettings, place: ScreenPlacement): Handle? {
    if (!settings.environment.isFree) return null
    val centre = V3(place.x, place.y, place.z)
    val distance = (centre - V3(0f, EYE_HEIGHT, 0f)).length()
    val below = turn(V3(0f, -(place.height / 2 + distance * 0.045f), 0f), place.yaw, place.pitch)
    return Handle(centre + below, distance * 0.11f, distance * 0.11f / HANDLE_ASPECT, place.yaw, place.pitch)
  }

  /** The bar's width over its height. */
  const val HANDLE_ASPECT = 7f

  /** What a pointer from [origin] along [direction] is on: 0 neither, 1 the screen (the bar shows), 2 the bar. */
  fun handleAim(handle: Handle, place: ScreenPlacement, origin: V3, direction: V3): Int {
    val normal = turn(V3(0f, 0f, 1f), handle.yaw, handle.pitch)
    val facing = direction.dot(normal)
    if (facing < 0.05f) return 0
    val right = turn(V3(1f, 0f, 0f), handle.yaw, handle.pitch)
    val up = turn(V3(0f, 1f, 0f), handle.yaw, handle.pitch)
    fun at(point: V3): Pair<Float, Float>? {
      val t = (point - origin).dot(normal) / facing
      if (t <= 0f) return null
      val hit = origin + direction * t - point
      return hit.dot(right) to hit.dot(up)
    }
    // Generous, so the bar is easy to take hold of from across the room.
    val (across, high) = at(handle.centre) ?: return 0
    val reach = max(handle.height * 2.5f, handle.width * 0.18f)
    if (abs(across) < handle.width * 0.75f && abs(high) < reach) return 2
    val (x, y) = at(V3(place.x, place.y, place.z)) ?: return 0
    val bottom = -(place.height / 2) - (handle.centre - V3(place.x, place.y, place.z)).length() - reach
    return if (abs(x) < place.width / 2 && y < place.height / 2 && y > bottom) 1 else 0
  }

  /**
   * Turns an offset from the viewer's eyes along with the screen: where it floats freely, or the
   * way the viewer faces in a cinema.
   */
  fun turn(settings: CinemaSettings, offset: V3): V3 =
      if (settings.environment.isFree) turn(offset, settings.yaw, settings.pitch)
      else turn(offset, facing(settings), 0f)

  /** The way the panels in front of the viewer face, in degrees to the right and up. */
  fun heading(settings: CinemaSettings): Pair<Float, Float> =
      if (settings.environment.isFree) settings.yaw to settings.pitch else facing(settings) to 0f

  fun turn(offset: V3, yaw: Float, pitch: Float): V3 {
    val up = pitch * DEGREES
    val side = yaw * DEGREES
    val y = offset.y * cos(up) + offset.z * sin(up)
    val z = offset.z * cos(up) - offset.y * sin(up)
    return V3(offset.x * cos(side) + z * sin(side), y, z * cos(side) - offset.x * sin(side))
  }

  /** The way from the viewer to the screen. */
  fun direction(settings: CinemaSettings): V3 = turn(settings, V3(0f, 0f, 1f))

  /** Moves the screen to [direction], which has a length of 1. */
  fun aimed(settings: CinemaSettings, direction: V3): CinemaSettings =
      settings.copy(
          yaw = atan2(direction.x, direction.z) / DEGREES,
          pitch = (asin(direction.y.coerceIn(-1f, 1f)) / DEGREES).coerceIn(-MAX_PITCH, MAX_PITCH),
      )

  /** Grows the screen for a positive [amount], at the same pace for every size. */
  fun resized(settings: CinemaSettings, amount: Float): CinemaSettings {
    val sizes = sizes(settings.environment)
    val scale = settings.screenScale.coerceIn(sizes) * exp(amount)
    return settings.copy(screenScale = scale.coerceIn(sizes))
  }

  /** The screen at its usual size, straight in front of the viewer. */
  fun reset(settings: CinemaSettings): CinemaSettings =
      settings.copy(screenScale = CinemaSettings().screenScale, yaw = 0f, pitch = 0f)

  private const val DEGREES = PI.toFloat() / 180

  /** From flat up to a 90 degree arc. */
  private fun radius(width: Float, curve: Float): Float? =
      if (curve < 0.05f) null else width / (curve.coerceAtMost(1f) * PI.toFloat() / 2)
}
