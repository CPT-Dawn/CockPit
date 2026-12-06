plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release key lives in 1Password; bun run deploy hands Gradle a private copy through these
// variables and deletes it afterwards. Without them the release APK is unsigned.
val releaseKeystore: String? = System.getenv("COCKPIT_KEYSTORE")

android {
    namespace = "dev.cptdawn.cockpit"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.cptdawn.cockpit"
        minSdk = 27
        targetSdk = 27
        versionCode = 1
        versionName = "0.1.0"
        // Throwaway (CockPit#6): COCKPIT_PROTOTYPES=1 bun run deploy builds the layout prototypes.
        buildConfigField("boolean", "PROTOTYPES", (System.getenv("COCKPIT_PROTOTYPES") == "1").toString())
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("COCKPIT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("COCKPIT_KEY_ALIAS") ?: "cockpit"
                keyPassword = System.getenv("COCKPIT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // The tablet runs Android 8.1, so API 27 is the target on purpose.
        disable += "ExpiredTargetSdkVersion"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("cockpit.contract", rootProject.file("../contract").absolutePath)
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // Throwaway (CockPit#6): lays the prototypes out on the JVM to check every reading fits.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
