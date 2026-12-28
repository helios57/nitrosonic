plugins {
  id("nitrosonic.android.library")
  id("nitrosonic.kotlin.serialization")
  id("nitrosonic.android.hilt")
}

android {
  namespace = "io.github.helios57.nitrosonic.companion"
}

dependencies {
  api(project(":core:database"))

  implementation(project(":core:media"))
  implementation(project(":core:network"))
  implementation(libs.coroutines.core)
  implementation(libs.okhttp)
  implementation(libs.room.runtime)
  implementation(libs.serialization.json)

  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver3)

  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.assertj)
  androidTestImplementation(libs.coroutines.test)
  androidTestImplementation(libs.datastore.preferences)
  androidTestImplementation(libs.media3.exoplayer)
  androidTestImplementation(libs.mockwebserver3)
}
