import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// StormLight for any standalone headset with standard OpenXR (Quest, Pico, Android XR and others),
// drawing the same cinemas as the PC version through the shared :scene module. The Meta version
// (:quest) stays as it is: Meta's SDK gives it things this one doesn't have.
plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "app.stormlight"
  compileSdk = 34
  ndkVersion = "27.0.12077973"

  defaultConfig {
    applicationId = "app.stormlight.xr" // Installs beside the Meta version.
    minSdk = 29
    targetSdk = 34
    versionCode = providers.gradleProperty("stormlight.versionCode").get().toInt() // gradle.properties
    versionName = providers.gradleProperty("stormlight.version").get()
    ndk { abiFilters += "arm64-v8a" }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  externalNativeBuild { ndkBuild { path = file("src/main/cpp/Android.mk") } }

  sourceSets["main"].kotlin.srcDir("../android/src") // Installing updates: the same on every Android version.
  sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the other versions.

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
 * The Khronos OpenXR loader, unpacked for ndk-build (src/main/cpp/Android.mk), which packs its
 * library into the APK. Not through Android's prefab: its tool fails on newer Java versions, which
 * print a warning that the build takes for an error.
 */
val openxrLoader by configurations.creating

val unpackOpenxr by
    tasks.registering(Sync::class) {
      from({ openxrLoader.map { zipTree(it) } }) {
        include("prefab/modules/headers/include/**", "jni/arm64-v8a/libopenxr_loader.so")
      }
      into(layout.buildDirectory.dir("openxr"))
    }

tasks.configureEach { if (name.startsWith("configureNdkBuild")) dependsOn(unpackOpenxr) }

dependencies {
  implementation(project(":scene"))
  openxrLoader(libs.openxr.loader)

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
