import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.spectralog.dspnative"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.pro")
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    // AGP compiles the release variant with the CMake RelWithDebInfo
                    // build type, whose default flags end in -O2. Keep the explicit
                    // -O3 for both build types regardless of argument ordering.
                    "-DCMAKE_C_FLAGS_RELWITHDEBINFO=-O3 -g -DNDEBUG",
                    "-DCMAKE_CXX_FLAGS_RELWITHDEBINFO=-O3 -g -DNDEBUG",
                )
                // Applies to every C source in this module (PFFFT, JNI glue and the
                // native band kernels). -ffast-math is intentionally not enabled:
                // FFT and power-to-dB values feed measurement readouts, so
                // reassociation/NaN assumptions could drift from the JVM reference.
                // -fno-math-errno keeps sqrt/log fast without changing finite results.
                // No -mfpu=neon for armeabi-v7a: the 32-bit ABI stays at the VFPv3-D16
                // baseline; NEON kernels compile only where the ABI guarantees it
                // (arm64-v8a) and scalar fallback covers the other ABIs.
                cFlags += listOf("-O3", "-fno-math-errno", "-fno-trapping-math")
                cppFlags += listOf("-O3", "-fno-math-errno", "-fno-trapping-math")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
    api(project(":core"))
    testImplementation(libs.junit)
}
