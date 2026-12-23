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
  namespace = "app.marqueevr"
  compileSdk = 34
  ndkVersion = "27.0.12077973"

  defaultConfig {
    applicationId = "app.marqueevr.xr" // Installs beside the Meta version.
    minSdk = 29
    targetSdk = 34
    versionCode = 1
    versionName = "0.1.0"
    ndk { abiFilters += "arm64-v8a" }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      // Signed with the local debug key so the APK can be sideloaded straight away.
      // Use your own key before distributing it to other people.
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  externalNativeBuild { ndkBuild { path = file("src/main/cpp/Android.mk") } }

  sourceSets["main"].kotlin.srcDir("../ui/src") // Screens shared with the other versions.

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

  implementation(libs.coil)
  implementation(libs.coroutines)
}
