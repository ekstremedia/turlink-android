import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

// Version numbers live in root version.properties so MakeBuild.sh commits only that file.
val versionPropsFile = rootProject.file("version.properties")
val versionProps =
    Properties().apply {
        check(versionPropsFile.isFile) { "Missing version.properties at ${versionPropsFile.absolutePath}" }
        versionPropsFile.inputStream().use(::load)
    }
val appVersionName =
    versionProps
        .getProperty("VERSION_NAME")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: error("VERSION_NAME missing in version.properties")
val appVersionCode =
    versionProps
        .getProperty("VERSION_CODE")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?: error("VERSION_CODE must be a positive integer in version.properties")

// IDE sync and the debug verification tasks never need release credentials. Aggregate tasks
// such as assemble can also package a release, so keep signing available for those.
// Gradle includes the --tests option and its filter in taskNames.
val requestedTasks =
    gradle.startParameter.taskNames.let { args ->
        args.filterIndexed { index, name -> !name.startsWith("-") && args.getOrNull(index - 1) != "--tests" }
    }
val debugOnly =
    requestedTasks.all { path ->
        val task = path.substringAfterLast(':')
        task.contains("debug", ignoreCase = true) || task.startsWith("ktlint") || task == "clean"
    }
val keystorePropsPath =
    System
        .getenv("TURLINK_KEYSTORE_PROPERTIES")
        ?.takeIf { it.isNotBlank() }
        ?: "${System.getProperty("user.home")}/.turlink-keys/keystore.properties"
val keystorePropsFile = file(keystorePropsPath)
val keystoreProps =
    Properties().apply {
        if (!debugOnly && keystorePropsFile.isFile) {
            keystorePropsFile.inputStream().use(::load)
        }
    }
val uploadStorePath = keystoreProps.getProperty("storeFile")?.trim().orEmpty()
val hasUploadKeystore = uploadStorePath.isNotEmpty() && file(uploadStorePath).isFile
val wantsReleaseTask = requestedTasks.any { it.contains("release", ignoreCase = true) }
if (wantsReleaseTask && !hasUploadKeystore) {
    throw GradleException(
        "No TurLink Android upload keystore found.\n" +
            "  Refusing to sign a release build with the debug keystore.\n" +
            "  See docs/dev-environment.md or set TURLINK_KEYSTORE_PROPERTIES.",
    )
}

// API target & cleartext guard:
// - Debug defaults to the host machine from the Android emulator (10.0.2.2:8140).
// - Release defaults to production (https://turlink.no/api) and forbids cleartext HTTP.
// - Opt-in cleartext (-PTURLINK_ALLOW_CLEARTEXT=true) is for LAN testing only and is refused
//   outright if the target is unset or points at turlink.no / *.turlink.no.
val explicitApiUrl =
    (findProperty("TURLINK_API_BASE_URL") as String?)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
// BuildConfig is readable by anyone with the APK. Never embed or echo credentials or query parameters.
val explicitApiHost =
    explicitApiUrl?.let { url ->
        val uri = runCatching { URI(url) }.getOrNull()
        require(
            uri != null &&
                (uri.scheme == "http" || uri.scheme == "https") &&
                uri.host != null &&
                uri.rawUserInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null,
        ) { "TURLINK_API_BASE_URL must be an HTTP(S) URL without credentials, query or fragment." }
        uri.host.lowercase()
    }
val allowCleartextRelease =
    ((findProperty("TURLINK_ALLOW_CLEARTEXT") as String?)?.trim() == "true") ||
        (System.getenv("TURLINK_ALLOW_CLEARTEXT")?.trim() == "1")

if (allowCleartextRelease) {
    if (explicitApiHost == null) {
        throw GradleException(
            "Refusing TURLINK_ALLOW_CLEARTEXT without an explicit -PTURLINK_API_BASE_URL.\n" +
                "Cleartext HTTP is only permitted for an explicit LAN backend, never the production default.",
        )
    }
    if (explicitApiHost.contains("turlink.no")) {
        throw GradleException("Refusing cleartext HTTP against the production host.")
    }
}

val debugApiBaseUrl = explicitApiUrl ?: "http://10.0.2.2:8140/api"
val releaseApiBaseUrl = explicitApiUrl ?: "https://turlink.no/api"

// Default to arm64-v8a (Apple Silicon emulator + physical Android phones) so native packaging stays fast.
// Pass -PturlinkAbis=all (or a comma-separated ABI list) when x86_64 Linux emulator support is needed.
val requestedAbis =
    ((findProperty("turlinkAbis") as String?)?.trim() ?: "arm64-v8a").let { raw ->
        if (raw == "all") {
            listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        } else {
            raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

fun quoteForBuildConfig(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "no.turlink.app"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }
    buildToolsVersion = "36.0.0"
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "no.turlink.app"
        minSdk = 28
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(requestedAbis)
        }
    }

    androidResources {
        // The four languages the app speaks (D46). With a library's words in the others, Android would take a phone in French for one it
        // has the language of, and put French words among Bokmål ones; and the APK would carry them all.
        localeFilters += listOf("nb", "nn", "en", "es")
    }

    signingConfigs {
        create("release") {
            if (hasUploadKeystore) {
                storeFile = file(uploadStorePath)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "API_BASE_URL", quoteForBuildConfig(debugApiBaseUrl))
            manifestPlaceholders["usesCleartextTraffic"] = "true"
            manifestPlaceholders["networkSecurityConfig"] = "@xml/network_security_config_debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("String", "API_BASE_URL", quoteForBuildConfig(releaseApiBaseUrl))
            manifestPlaceholders["usesCleartextTraffic"] = if (allowCleartextRelease) "true" else "false"
            manifestPlaceholders["networkSecurityConfig"] =
                if (allowCleartextRelease) {
                    "@xml/network_security_config_lan"
                } else {
                    "@xml/network_security_config_release"
                }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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

    testOptions {
        unitTests {
            // Robolectric reads the merged manifest and resources.
            isIncludeAndroidResources = true
        }
    }

    sourceSets {
        // The core's own cases, copied by `scripts/sync-core-cases.sh` (D18): tests read them as plain resources.
        getByName("test").resources.directories.add("$projectDir/src/test/core-cases")
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        error.add("MissingTranslation")
        error.add("ExtraTranslation")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    add("testDebugImplementation", composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)

    // Vector maps and offline PMTiles.
    implementation(libs.maplibre.android)

    // The foreground recording service uses fused location with the screen off.
    implementation(libs.play.services.location)
    // The height above the sea from the satellites' height above the ellipsoid, from tables in the library: no network (D45).
    implementation(libs.androidx.core.location.altitude)

    // Raw tracks and queued uploads share a local transaction.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Reserved for UniFFI bindings to the shared Rust core (D18).
    implementation("${libs.jna.get()}@aar")

    // Passkeys (docs/decisions.md D9): Credential Manager, and its Play Services bridge for Android 9-13,
    // where the system has no passkey service of its own.
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)

    // Read only metadata the system picker supplied. Decode AVIF on phones without a platform decoder.
    implementation(libs.androidx.exif)
    implementation(libs.avif)

    // The account API's HTTP client (docs/decisions.md D10): HttpURLConnection cannot send PATCH.
    implementation(libs.okhttp)
    // Android supplies org.json. The JVM tests declare their own copy below.
    implementation(libs.altcha) { exclude(group = "org.json", module = "json") }

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // The upload's drain after a kill, a restart or a lost network (docs/decisions.md D17).
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    add("testDebugImplementation", libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    // Room, WorkManager and the preferences need an Android framework: Robolectric gives the JVM one (D16).
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
    // android.jar's org.json is stubs that throw in unit tests; this is the same API with a body.
    testImplementation(libs.org.json)
}

// RecordingManifestTest pins the manifest the phone really gets (ours merged with the libraries'), so it must have been made.
tasks.configureEach {
    if (name == "testDebugUnitTest") dependsOn("processDebugManifest")
}

// Seed a disposable account for Maestro through the same client used by the app. No test suite runs here.
tasks.register<JavaExec>("registerLocalFixture") {
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    classpath = unitTests.classpath
    mainClass.set("no.turlink.app.account.RegisterLocalFixture")
    standardInput = System.`in`
}
