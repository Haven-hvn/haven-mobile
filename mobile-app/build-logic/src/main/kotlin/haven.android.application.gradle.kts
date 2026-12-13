plugins {
    id("com.android.application")
}

android {
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        // 36 (Android 16): Play's current floor. Verified by CI's startup-smoke
        // job on an API 36 emulator (crash-free launch, deep links resolve).
        // The app holds no orientation lock, starts no exact alarms and starts
        // its media service only from foreground user action — the 35/36
        // behaviour changes (enforced edge-to-edge — already handled, default
        // predictive back — Navigation 2.9 handles it, large-screen orientation
        // rules) have no surface here.
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // UseTomlInstead (68 hits): migrating every inline version to the catalog
        // is its own mechanical pass, not a lint fix. The gate that matters is
        // errors (NewApi etc.) — warnings stay visible in the CI report.
        disable.add("UseTomlInstead")
    }
}
