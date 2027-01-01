import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Robolectric fetches its android-all jars from Maven Central at test time, outside Gradle's cache,
// and CI's PR runs kept failing on that download (docs/flakes.md). Gradle resolves them here instead,
// so they ride in the Gradle cache, and the tests run Robolectric offline against the copy. A new
// Robolectric or a test on another SDK needs its jar listed: offline, a missing one fails the class
// with "Unable to locate dependency". The versions are in Robolectric's DefaultSdkProvider.
val robolectricAndroidAll =
    mapOf(
        27 to "8.1.0-robolectric-4611349-i7", // the default: the app's targetSdk
        35 to "15-robolectric-14663667-2-i7", // the @Config of the layout tests
    )
// One configuration per SDK: in one, Gradle would keep only the newest version of the module.
val robolectricJars =
    robolectricAndroidAll.map { (sdk, version) ->
        configurations.create("robolectricSdk$sdk") {
            isTransitive = false
            dependencies.add(project.dependencies.create("org.robolectric:android-all-instrumented:$version"))
        }
    }
val robolectricDir = layout.buildDirectory.dir("robolectric-jars")
val syncRobolectricJars =
    tasks.register<Sync>("syncRobolectricJars") {
        from(robolectricJars)
        into(robolectricDir)
    }

/** Builds the sky's gas, the Rust crate in android/gas, for the tablet, and leaves the library where the APK takes it from. */
abstract class BuildGas : DefaultTask() {
    /** The crate, its build folder left out: Gradle builds it again only when one of these files changes. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val crate: DirectoryProperty

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndk: DirectoryProperty

    /** Where cargo keeps what it built, so a change to one file is quick. */
    @get:Internal
    abstract val target: DirectoryProperty

    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun build() {
        val host = if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        val clang = ndk.get().file("toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android27-clang").asFile
        exec.exec {
            workingDir(crate)
            environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", clang.path)
            // The tablet's cores: they run instructions strictly in turn, so the order they come in counts.
            // And the home folder of whoever builds it stays out of the library's panic messages.
            val flags = listOf("-Ctarget-cpu=cortex-a53", "--remap-path-prefix=${System.getProperty("user.home")}=~")
            environment("CARGO_ENCODED_RUSTFLAGS", flags.joinToString("\u001f"))
            commandLine("cargo", "build", "--locked", "--release", "--lib", "--target", "aarch64-linux-android", "--target-dir", target.get().asFile.path)
        }
        files.sync {
            from(target.file("aarch64-linux-android/release/libcockpit_gas.so"))
            into(libraries.dir("arm64-v8a"))
        }
    }
}

// The release key lives in 1Password; bun run deploy hands Gradle a private copy through these
// variables and deletes it afterwards. Without them the release APK is unsigned.
val releaseKeystore: String? = System.getenv("COCKPIT_KEYSTORE")

android {
    namespace = "dev.cptdawn.cockpit"
    // Compose 1.13 wants the 37.1 minor release of the SDK or a later one.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // Its clang links the gas.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "dev.cptdawn.cockpit"
        minSdk = 27
        targetSdk = 27
        versionCode = 1001002
        versionName = "1.1.2"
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
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        // The tablet runs Android 8.1, so API 27 is the target on purpose.
        disable += "ExpiredTargetSdkVersion"
    }

    testOptions {
        // The layout audit lays the full view out on the JVM, with its bundled fonts.
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("cockpit.contract", rootProject.file("../contract").absolutePath)
            it.inputs.files(syncRobolectricJars).withPropertyName("robolectricJars")
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.absolutePath)
        }
    }
}

// Only a build of the APK asks for it: the JVM tests need neither Rust's Android target nor the NDK.
val buildGas =
    tasks.register<BuildGas>("buildGas") {
        val gas = rootProject.layout.projectDirectory.dir("gas")
        crate = gas
        sources.from(gas.file("Cargo.toml"), gas.file("Cargo.lock"), gas.dir("src"))
        ndkVersion = android.ndkVersion
        ndk = androidComponents.sdkComponents.ndkDirectory
        target = layout.buildDirectory.dir("gas")
    }

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(buildGas, BuildGas::libraries) }
}

dependencies {
    constraints {
        // Lint runs on its own classpath, apart from the plugin's. gradle/libs.versions.toml says why these are raised.
        libs.bundles.patched.build.tools.get().forEach { add("androidLintTool", it) }
    }

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
