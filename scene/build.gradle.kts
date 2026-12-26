import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The cinema drawing shared by the PC version and the Android OpenXR version. OpenGL calls go
// through app.stormlight.scene.gl, which each version fills in with its own OpenGL.
plugins { alias(libs.plugins.kotlin.jvm) }

java {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// The room lighting, shared with the Quest version's shaders.
sourceSets["main"].resources.srcDir("../quest/src/shaders")

dependencies {
  api(project(":core"))
  api(libs.joml)
  testImplementation(libs.junit)
}
