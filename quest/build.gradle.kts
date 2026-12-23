import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.meta.spatial)
}

android {
  testOptions { unitTests.isReturnDefaultValues = true }
  namespace = "app.marqueevr"
  compileSdk = 34
  ndkVersion = "27.0.12077973" // used by the Spatial SDK plugin to compile shaders

  defaultConfig {
    applicationId = "app.marqueevr"
    minSdk = 34
    targetSdk = 34 // Horizon OS is Android 14
    versionCode = 1
    versionName = "0.1.0"
  }

  buildTypes {
    debug {
      // Its own id, so a debug build (with its test screen) installs beside the real app, not over it.
      applicationIdSuffix = ".debug"
    }
    release {
      isMinifyEnabled = false
      // Signed with the local debug key so the APK can be sideloaded straight away.
      // Use your own key before distributing it to other people.
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the PC version.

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

  implementation(libs.coil)
  implementation(libs.coroutines)

  testImplementation(libs.junit)
}

spatial { shaders { sources.add(project.layout.projectDirectory.dir("src/shaders")) } }
