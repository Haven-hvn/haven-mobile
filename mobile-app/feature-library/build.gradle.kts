plugins {
    id("haven.android.compose")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "haven.mobile.feature.library"
}

dependencies {
    ksp("com.google.dagger:hilt-compiler:2.61")
    implementation(project(":core-domain"))
    implementation(project(":core-design"))
    implementation(project(":core-cache-mirror"))
    implementation(project(":core-arkiv"))
    implementation(project(":core-haven-aol"))
    implementation(project(":core-crypto"))
    implementation(project(":core-cache"))
    implementation(project(":core-wallet"))
    implementation(project(":feature-identity"))
    // The full-screen feed pages (staging, streaming, players, details sheet) live with
    // the viewer pipeline they reuse; the library owns the catalogue and chrome around them.
    implementation(project(":feature-watch"))
    implementation(libs.androidx.compose.navigation)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.hilt.navigation)
    testImplementation(libs.kotlinx.coroutines.test)
}