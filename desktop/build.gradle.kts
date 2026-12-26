import javax.inject.Inject
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.compose.desktop)
  application
}

java {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

/** VERSION, from the one version number in gradle.properties. */
abstract class WriteVersion : DefaultTask() {
  @get:Input abstract val version: Property<String>

  @get:OutputDirectory abstract val into: DirectoryProperty

  @TaskAction
  fun write() {
    into.file("Version.kt").get().asFile.writeText("package app.stormlight.desktop\n\nconst val VERSION = \"${version.get()}\"\n")
  }
}

val writeVersion by
    tasks.registering(WriteVersion::class) {
      version.set(providers.gradleProperty("stormlight.version"))
      into.set(layout.buildDirectory.dir("version"))
    }

sourceSets["main"].kotlin.srcDir(writeVersion)
sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the Quest version.

sourceSets["main"].resources.srcDir("../quest/src/shaders")

/** jcefmaven's version, and the Chromium build it was made with (its pom's jcef-api version). */
val JCEF_MAVEN = "152.0.6"
val JCEF_BUILD = "jcef-17e805a+cef-152.0.6+g708dc14+chromium-152.0.7977.83"
val jcefNatives by configurations.creating
val linuxNatives by configurations.creating { isTransitive = true }
val linuxJcef by configurations.creating { isTransitive = false }

dependencies {
  implementation(project(":core"))
  implementation(project(":scene"))
  implementation(libs.compose.desktop.windows)
  implementation(libs.compose.desktop.material3)
  implementation(libs.compose.desktop.icons)

  implementation(platform(libs.lwjgl.bom))
  for (module in listOf("lwjgl", "lwjgl-glfw", "lwjgl-opengl", "lwjgl-openxr")) {
    implementation("org.lwjgl:$module")
    runtimeOnly("org.lwjgl:$module::natives-windows")
  }
  implementation(libs.joml)
  implementation(libs.jna)

  // Chromium, for web pages on a panel (StormAmp). Pages are drawn to memory by our own browser class
  // (PixelBrowser), so JCEF's OpenGL window, and the OpenGL library it needs, aren't used.
  implementation("me.friwi:jcefmaven:$JCEF_MAVEN") {
    exclude(group = "me.friwi", module = "jogl-all")
    exclude(group = "me.friwi", module = "gluegen-rt")
  }
  jcefNatives("me.friwi:jcef-natives-windows-amd64:$JCEF_BUILD")

  // The same for Linux, in place of the Windows parts (see stageLinux).
  linuxNatives(platform(libs.lwjgl.bom))
  for (module in listOf("lwjgl", "lwjgl-glfw", "lwjgl-opengl", "lwjgl-openxr")) linuxNatives("org.lwjgl:$module::natives-linux")
  linuxNatives(libs.compose.desktop.linux)
  linuxJcef("me.friwi:jcef-natives-linux-amd64:$JCEF_BUILD")
}

/** Chromium's own files, unpacked once here rather than on the viewer's PC the first time (see JCEF_BUILD). */
abstract class UnpackJcef : DefaultTask() {
  @get:InputFiles abstract val natives: ConfigurableFileCollection
  @get:OutputDirectory abstract val into: DirectoryProperty
  @get:Inject abstract val files: FileSystemOperations
  @get:Inject abstract val archives: ArchiveOperations

  @TaskAction
  fun unpack() {
    val temp = temporaryDir
    files.sync {
      from(archives.zipTree(natives.singleFile))
      include("*.tar.gz")
      into(temp)
    }
    val bundle = temp.listFiles()!!.single { it.name.endsWith(".tar.gz") }
    files.sync {
      from(archives.tarTree(archives.gzip(bundle)))
      into(into)
    }
    // jcefmaven's sign that these files are complete: it uses them as they are.
    into.file("install.lock").get().asFile.createNewFile()
  }
}

val unpackJcef by
    tasks.registering(UnpackJcef::class) {
      natives.from(jcefNatives)
      into.set(layout.buildDirectory.dir("jcef"))
    }

application {
  mainClass.set("app.stormlight.desktop.MainKt")
  applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
  systemProperty("stormlight.native", layout.projectDirectory.dir("native").asFile.path)
  systemProperty("stormlight.jcef", layout.buildDirectory.dir("jcef").get().asFile.path)
  dependsOn(unpackJcef)
}

/** Everything needed to run on a PC without Java: jars, libmpv, a Java runtime and a launcher. */
val packageApp by
    tasks.registering(Sync::class) {
      into(layout.buildDirectory.dir("StormLight"))
      from(tasks.jar) { into("lib") }
      from(configurations.runtimeClasspath) { into("lib") }
      from("native") { into("native") }
      from(unpackJcef) {
        into("jcef")
        // Chromium's own words (menus and the like, which these pages don't show) in English only: 50 MB less.
        exclude { it.path.startsWith("locales/") && it.name !in setOf("en-US.pak", "en-GB.pak") }
      }
      from("package")
      val java = providers.systemProperty("java.home")
      from(java) {
        into("runtime")
        // Debug files and the like that this app never uses (Chromium is in jcef, not the runtime).
        exclude("**/*cef*", "**/*.pak", "**/locales/**", "**/*.pdb", "**/src.zip", "include/**")
      }
      duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }

/**
 * The parts of the Linux version that Gradle knows: its jars and Chromium, still packed. The Java runtime comes from
 * tools/get-linux-java.ps1, and desktop/installer/make-linux.py makes the packages of it all.
 */
val stageLinux by
    tasks.registering(Sync::class) {
      into(layout.buildDirectory.dir("linux"))
      from(tasks.jar) { into("lib") }
      from(configurations.runtimeClasspath) {
        into("lib")
        exclude("*-natives-windows.jar", "skiko-awt-runtime-windows-*", "desktop-jvm-windows-*")
      }
      from(linuxNatives) {
        into("lib")
        include("*-natives-linux.jar", "skiko-awt-runtime-linux-*")
      }
      from({ zipTree(linuxJcef.singleFile) }) {
        include("*.tar.gz")
        rename { "jcef.tar.gz" }
      }
      duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
