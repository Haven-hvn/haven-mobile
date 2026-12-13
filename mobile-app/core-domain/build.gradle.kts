import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    id("haven.android.library")
    id("jacoco")
}

android {
    namespace = "haven.mobile.core.domain"
}

// Coverage pilot (requirements §6 names this module for an 80% floor): report-only
// for now, produced in CI where the RAM is. Class dirs cover Kotlin + javac output;
// generated R/BuildConfig classes are excluded so the denominator is our code.
tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    classDirectories.setFrom(
        fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
            exclude("**/R.class", "**/R\$*.class", "**/BuildConfig.class")
        },
        fileTree(layout.buildDirectory.dir("intermediates/javac/debug/classes")) {
            exclude(
                "**/R.class", "**/R\$*.class", "**/BuildConfig.class",
            )
        },
    )
    sourceDirectories.setFrom(files("src/main/kotlin", "src/main/java"))
    executionData.setFrom(fileTree(layout.buildDirectory.dir("jacoco")) { include("**/*.exec") })
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines)
    api("io.github.haven-hvn:foc-cache:0.8.0")
    // `Instant` appears in MediaItem/Attestation signatures, so consumers must be able to see
    // it. As `implementation` this compiled here but broke any module that touched createdAt.
    api(libs.kotlinx.datetime)
}