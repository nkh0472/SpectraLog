import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.StringReader
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
}

// Release signing comes from environment variables (used by GitHub Actions)
// or from an ignored keystore.properties in the repository root (local builds).
// The properties file uses storeFile/storePassword/keyAlias/keyPassword.
val signingProperties = providers.fileContents(
    rootProject.layout.projectDirectory.file("keystore.properties"),
).asText.orNull?.takeIf { it.isNotBlank() }?.let { text ->
    Properties().apply { load(StringReader(text)) }
}

fun signingValue(envName: String, propertyName: String): String? =
    providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
        ?: signingProperties?.getProperty(propertyName)?.takeIf { it.isNotBlank() }

val releaseKeystorePath = signingValue("SPECTRALOG_KEYSTORE", "storeFile")
val releaseKeystorePassword = signingValue("SPECTRALOG_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("SPECTRALOG_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("SPECTRALOG_KEY_PASSWORD", "keyPassword")
val releaseKeystoreFile = releaseKeystorePath?.let { rootProject.file(it) }
val hasReleaseSigning = releaseKeystoreFile?.isFile == true &&
    releaseKeystorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null
val releaseSigningRequested = releaseKeystorePath != null ||
    releaseKeystorePassword != null ||
    releaseKeyAlias != null ||
    releaseKeyPassword != null

if (releaseSigningRequested && !hasReleaseSigning) {
    throw GradleException(
        "Incomplete release signing configuration: provide all four SPECTRALOG_* " +
            "environment variables or a keystore.properties file with storeFile, " +
            "storePassword, keyAlias and keyPassword, and make sure storeFile exists.",
    )
}

// Derive the app version from the nearest vX.Y.Z git tag. A checkout exactly on
// a tag is a release build; commits after a tag are named <tag>-dev.<n>+g<hash>
// and use a versionCode between the tag and the next patch release. The local CI
// builds an exported tree without .git, so it may pass
// -PspectralogVersionName=... and -PspectralogVersionCode=... explicitly.
fun gitOutput(vararg args: String): String? {
    return try {
        // providers.exec keeps the version lookup compatible with Gradle's
        // configuration cache (a raw ProcessBuilder at configuration time does not).
        val git = providers.exec {
            workingDir(rootProject.projectDir)
            commandLine(listOf("git") + args)
            isIgnoreExitValue = true
        }
        val output = git.standardOutput.asText.get().trim()
        if (git.result.get().exitValue == 0 && output.isNotEmpty()) output else null
    } catch (_: Exception) {
        null
    }
}

fun versionNumbers(tag: String): Triple<Int, Int, Int>? {
    val match = Regex("""^v(\d+)\.(\d+)\.(\d+)(?:-.*)?$""").matchEntire(tag) ?: return null
    return Triple(
        match.groupValues[1].toInt(),
        match.groupValues[2].toInt(),
        match.groupValues[3].toInt(),
    )
}

fun deriveAppVersion(): Pair<String, Int> {
    val overrideName = providers.gradleProperty("spectralogVersionName").orNull
    val overrideCode = providers.gradleProperty("spectralogVersionCode").orNull
    if (!overrideName.isNullOrBlank() && !overrideCode.isNullOrBlank()) {
        val code = overrideCode.toIntOrNull()
        if (code != null) return overrideName to code
    }

    val exact = gitOutput("describe", "--tags", "--exact-match", "--match", "v[0-9]*")
    if (exact != null) {
        val numbers = versionNumbers(exact)
        if (numbers != null) {
            val (major, minor, patch) = numbers
            return exact.removePrefix("v") to (major * 100_000 + minor * 1_000 + patch * 10)
        }
    }

    val described = gitOutput("describe", "--tags", "--long", "--match", "v[0-9]*")
    if (described != null) {
        val match = Regex("""^(v\d+\.\d+\.\d+(?:-.*)?)-(\d+)-g([0-9a-f]+)$""")
            .matchEntire(described)
        val tag = match?.groupValues?.get(1)
        val numbers = tag?.let { versionNumbers(it) }
        if (match != null && numbers != null) {
            val (major, minor, patch) = numbers
            val distance = match.groupValues[2].toInt()
            val base = major * 100_000 + minor * 1_000 + patch * 10
            // Reserve 1..9 for untagged builds; the next patch tag is base + 10.
            return "${tag.removePrefix("v")}-dev.$distance+g${match.groupValues[3].take(7)}" to
                (base + distance.coerceIn(1, 9))
        }
    }

    return "0.0.0-dev" to 1
}

val appVersion = deriveAppVersion()

android {
    namespace = "dev.spectralog"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "dev.spectralog"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersion.second
        versionName = appVersion.first
        resourceConfigurations += listOf(
            "en",
            "zh-rCN",
            "zh-rTW",
            "ja",
            "ko",
            "es",
            "fr",
            "de",
            "ru",
            "pt-rBR",
        )
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += listOf("-O3", "-ffast-math")
            }
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // The app targets Android 8.0+ (API 26), so JAR signing is not
                // needed. Publish APK Signature Scheme v2 + v3; v3 adds key
                // rotation support and is required by the release checklist.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Never fall back to the debug key for a release build. Without a
            // release keystore this produces an unsigned APK, which CI refuses
            // to publish; local release builds use keystore.properties.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        aidl = false
        shaders = false
    }

    androidResources {
        // Let the platform's per-app language picker list every locale
        // shipped with the app (Android 13+).
        generateLocaleConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.4.5"
            // Keep CMake's staging/configuration files with the rest of the build
            // output when the user redirects it with -PbuildRoot=...
            buildStagingDirectory = providers.gradleProperty("buildRoot").orNull
                ?.let { file("$it/native-staging") }
                ?: layout.buildDirectory.dir("native").get().asFile
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    testImplementation(libs.junit)
    debugImplementation(libs.leakcanary.android)
}
