plugins {
    id("haven.android.compose")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "haven.mobile.feature.community"
}

dependencies {
    ksp("com.google.dagger:hilt-compiler:2.61")
    implementation(project(":core-domain"))
    implementation(project(":core-design"))
    implementation(project(":core-wallet"))
    implementation(project(":core-cache-mirror"))
    implementation(project(":core-cache"))
    implementation(project(":core-crypto"))
    implementation(project(":core-arkiv"))
    implementation(project(":core-attestation"))
    implementation(project(":core-haven-aol"))
    implementation(project(":core-xmtp"))
    implementation(libs.androidx.compose.navigation)
    implementation(libs.hilt.navigation)
}