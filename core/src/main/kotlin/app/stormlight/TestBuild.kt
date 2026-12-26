package app.stormlight

/**
 * Whether this is StormLight Test: the same code, built to be installed beside the real app with settings of its own,
 * for trying a change before it's released. It never offers releases, since one would be the real app and not this.
 */
object TestBuild {
  /** On PC the launcher says so. The Android apps say so as they start, from how they were built. */
  @Volatile var on = System.getProperty("stormlight.test") == "true"

  val appName
    get() = if (on) "StormLight Test" else "StormLight"
}
