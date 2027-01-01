buildscript {
    dependencies {
        constraints {
            // The plugins below resolve on this classpath. gradle/libs.versions.toml says why these are raised.
            libs.bundles.patched.build.tools.get().forEach { classpath(it) }
        }
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
