plugins {
    id("haven.android.library")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "haven.mobile.core.xmtp"
}

dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-wallet"))
    implementation(project(":core-cache-mirror"))
    implementation(libs.xmtp.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines)
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-compiler:2.61")
    // Real org.json on the JVM test classpath (android.jar stubs throw).
    testImplementation("org.json:json:20231013")
}
