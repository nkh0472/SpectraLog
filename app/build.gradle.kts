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

android {
    namespace = "dev.spectralog"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "dev.spectralog"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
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
}
