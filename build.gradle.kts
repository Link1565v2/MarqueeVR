// The Spatial SDK plugin brings an older Kotlin compiler that clashes with the Kotlin plugin below.
buildscript {
  configurations.classpath { exclude("org.jetbrains.kotlin", "kotlin-compiler-embeddable") }
}

plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.android) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.compose.desktop) apply false
  alias(libs.plugins.meta.spatial) apply false
}
