import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.meta.spatial)
}

android {
  testOptions { unitTests.isReturnDefaultValues = true }
  namespace = "app.stormlight"
  compileSdk = 34
  ndkVersion = "27.0.12077973" // used by the Spatial SDK plugin to compile shaders

  defaultConfig {
    applicationId = "app.stormlight"
    minSdk = 34
    targetSdk = 34 // Horizon OS is Android 14
    versionCode = providers.gradleProperty("stormlight.versionCode").get().toInt() // gradle.properties
    versionName = providers.gradleProperty("stormlight.version").get()
    ndk { abiFilters += "arm64-v8a" }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  sourceSets["main"].kotlin.srcDir("../android/src") // Installing updates: the same on every Android version.
  sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the PC version.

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

dependencies {
  implementation(project(":core"))

  implementation(libs.spatial.base)
  implementation(libs.spatial.vr)
  implementation(libs.spatial.toolkit)
  implementation(libs.spatial.compose)
  implementation(libs.spatial.isdk)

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
  implementation(libs.media3.ui)
  implementation(libs.libmpv.android) // Plays WMV and older AVI files, which Android can't. GPL-3.0-or-later.

  implementation(libs.coil)
  implementation(libs.coroutines)

  testImplementation(libs.junit)
}

spatial { shaders { sources.add(project.layout.projectDirectory.dir("src/shaders")) } }

apply(from = "../android/builds.gradle") // The release key, and StormLight Test.
