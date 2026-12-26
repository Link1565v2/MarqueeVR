import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// StormLight for Android phones and tablets, for people with no headset and no PC: the same Plex menus
// and player, with the film filling the screen. No cinema and no OpenXR.
plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "app.stormlight"
  compileSdk = 34

  defaultConfig {
    applicationId = "app.stormlight.phone" // Installs beside the headset versions.
    minSdk = 29
    targetSdk = 34
    versionCode = providers.gradleProperty("stormlight.versionCode").get().toInt() // gradle.properties
    versionName = providers.gradleProperty("stormlight.version").get()
    ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64") }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  sourceSets["main"].kotlin.srcDir("../android/src") // Installing updates: the same on every Android version.
  sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the other versions.
  sourceSets["main"].kotlin.srcDir(layout.buildDirectory.dir("shared-player"))

  buildFeatures {
    buildConfig = true
    compose = true
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  packaging {
    resources.excludes += setOf("META-INF/LICENSE*", "LICENSE*")
    jniLibs.pickFirsts += "**/libc++_shared.so" // mpv brings one too.
    jniLibs.useLegacyPackaging = true // mpv for each kind of processor: packed, or the app would be huge.
  }

  lint {
    abortOnError = false
    checkReleaseBuilds = false
  }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// The mpv library asks for a newer Android SDK to build with than this app does, but nothing of that SDK is used here.
tasks.configureEach { if (name.startsWith("check") && name.endsWith("AarMetadata")) enabled = false }

/**
 * The player, its sound mixer, the settings store and the room's voices are the OpenXR version's own files, used as
 * they are (they have nothing of a headset in them), so there is no third copy to keep in step.
 */
val sharedPlayer by
    tasks.registering(Sync::class) {
      from("../xr/src/main/java") {
        include(
            "app/stormlight/xr/MpvVideo.kt",
            "app/stormlight/xr/PhotoPainter.kt",
            "app/stormlight/xr/QuestPlayer.kt",
            "app/stormlight/xr/StereoMixer.kt",
            "app/stormlight/xr/QuestPlatform.kt",
            "app/stormlight/xr/VoiceIo.kt",
        )
      }
      into(layout.buildDirectory.dir("shared-player"))
    }

tasks.configureEach {
  if (name.startsWith("compile") && name.endsWith("Kotlin")) dependsOn(sharedPlayer)
}

dependencies {
  implementation(project(":core"))

  implementation(libs.androidx.core)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle)
  implementation(platform(libs.compose.bom))
  implementation(libs.compose.ui)
  implementation(libs.compose.material3)
  implementation(libs.compose.icons)

  implementation(libs.media3.exoplayer)
  implementation(libs.media3.hls)
  implementation(libs.media3.okhttp)
  implementation(libs.media3.ui) // Draws subtitles, also those that are pictures.
  implementation(libs.libmpv.android) // Plays WMV and older AVI files, which Android can't. GPL-3.0-or-later.

  implementation(libs.coil)
  implementation(libs.coroutines)
}

apply(from = "../android/builds.gradle") // The release key, and StormLight Test.
