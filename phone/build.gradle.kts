import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Marquee for Android phones and tablets, for people with no headset and no PC: the same Plex menus
// and player, with the film filling the screen. No cinema, no OpenXR and no native code.
plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "app.marqueevr"
  compileSdk = 34

  defaultConfig {
    applicationId = "app.marqueevr.phone" // Installs beside the headset versions.
    minSdk = 29
    targetSdk = 34
    versionCode = 2
    versionName = "0.2.0"
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      // Signed with the local debug key so the APK can be sideloaded straight away.
      // Use your own key before distributing it to other people.
      signingConfig = signingConfigs.getByName("debug")
    }
  }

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

  packaging { resources.excludes += setOf("META-INF/LICENSE*", "LICENSE*") }

  lint {
    abortOnError = false
    checkReleaseBuilds = false
  }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

/**
 * The player, its sound mixer, the settings store and the room's voices are the OpenXR version's own files, used as
 * they are (they have nothing of a headset in them), so there is no third copy to keep in step.
 */
val sharedPlayer by
    tasks.registering(Sync::class) {
      from("../xr/src/main/java") {
        include(
            "app/marqueevr/xr/QuestPlayer.kt",
            "app/marqueevr/xr/StereoMixer.kt",
            "app/marqueevr/xr/QuestPlatform.kt",
            "app/marqueevr/xr/VoiceIo.kt",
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

  implementation(libs.coil)
  implementation(libs.coroutines)
}
