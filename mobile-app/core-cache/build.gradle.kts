plugins {
    id("haven.android.library")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "haven.mobile.core.cache"
}

dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-wallet"))
    implementation("io.github.haven-hvn:foc-cache:0.8.0")
    implementation(libs.okhttp)
    implementation("com.google.dagger:hilt-android:2.60.1")
    implementation("com.jakewharton.timber:timber:5.0.1")
    ksp("com.google.dagger:hilt-compiler:2.60.1")
}