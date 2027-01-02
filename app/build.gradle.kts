import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.StringReader
import java.util.Properties
import org.gradle.api.GradleException
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.time.LocalDate
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * Post-signs the AGP-signed release APK with APK Signature Scheme v3.1 and
 * v3.2 while retaining the existing K0 key for older platforms.
 *
 * The input is the normal `app-release.apk` signed by the release signing
 * config (K0). The output is a separate APK containing:
 *  - K0: v2/v3 block for API 32 and below (the existing upgrade path; minSdk 26)
 *  - C1: v3.1 signer for API 33-36, lineage K0 -> C1
 *  - C2: v3.2 hybrid classical signer, lineage K0 -> C1 -> C2
 *  - PQC1: v3.2 hybrid ML-DSA signer, lineage K0 -> C1 -> PQC1
 */
abstract class SignReleaseV31V32Task : DefaultTask() {
    @get:InputFile
    @get:Optional
    abstract val inputApk: RegularFileProperty

    @get:OutputFile
    abstract val outputApk: RegularFileProperty

    @get:Input
    abstract val apksignerDir: Property<String>

    @get:Input
    abstract val bundleDirPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val bundleFiles: ConfigurableFileCollection

    @get:Input
    abstract val k0Keystore: Property<String>

    @get:Input
    abstract val k0Alias: Property<String>

    @get:Input
    abstract val k0StorePassword: Property<String>

    @get:Input
    abstract val k0KeyPassword: Property<String>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun sign() {
        val input = inputApk.get().asFile
        if (!input.isFile) {
            throw GradleException(
                "Missing signed release APK: ${input.absolutePath}. " +
                    "Run :app:assembleRelease with release signing configured first.",
            )
        }
        val dir = File(bundleDirPath.get())
        if (!dir.isDirectory) {
            throw GradleException(
                "Hybrid signing bundle directory does not exist: ${dir.absolutePath}. " +
                    "Set SPECTRALOG_HYBRID_BUNDLE_DIR or add hybridBundleDir to " +
                    "keystore.properties (see docs/DEVELOPMENT.md section 4.1).",
            )
        }
        val propertiesFile = File(dir, "hybrid-signing.properties")
        if (!propertiesFile.isFile) {
            throw GradleException("Missing hybrid signing properties: ${propertiesFile.absolutePath}")
        }
        val properties = Properties().apply {
            propertiesFile.inputStream().use { load(it) }
        }
        fun required(key: String): String =
            properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw GradleException(
                    "Hybrid signing bundle property '$key' is missing in ${propertiesFile.absolutePath}",
                )
        fun bundleFile(key: String): File {
            val file = File(dir, required(key))
            if (!file.isFile) {
                throw GradleException(
                    "Hybrid signing bundle file for '$key' does not exist: ${file.absolutePath}",
                )
            }
            return file
        }

        val storePassword = required("storePassword")
        val keyPassword = properties.getProperty("keyPassword")
            ?.takeIf { it.isNotBlank() } ?: storePassword
        val c1Store = bundleFile("c1StoreFile")
        val c2Store = bundleFile("c2StoreFile")
        val pqcStore = bundleFile("pqcStoreFile")
        val v31Lineage = bundleFile("v31Lineage")
        val hybridClassicalLineage = bundleFile("hybridClassicalLineage")
        val hybridPqcLineage = bundleFile("hybridPqcLineage")

        val buildTools = File(apksignerDir.get())
        val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val apksigner = File(buildTools, if (isWindows) "apksigner.bat" else "apksigner")
        if (!apksigner.isFile) {
            throw GradleException(
                "apksigner was not found at ${apksigner.absolutePath}. " +
                    "Install Android SDK Build-Tools 37.0.0 and set ANDROID_HOME.",
            )
        }
        val k0Store = File(k0Keystore.get())
        if (!k0Store.isFile) {
            throw GradleException("K0 release keystore does not exist: ${k0Store.absolutePath}")
        }

        val output = outputApk.get().asFile
        output.parentFile.mkdirs()
        val temp = File(output.parentFile, "${output.name}.tmp")
        if (temp.exists()) temp.delete()

        val signArgs = listOf(
            "sign",
            "--in", input.absolutePath,
            "--out", temp.absolutePath,
            "--ks", k0Store.absolutePath,
            "--ks-key-alias", k0Alias.get(),
            "--ks-pass", "env:SPECTRALOG_SIGN_K0_STORE_PASS",
            "--key-pass", "env:SPECTRALOG_SIGN_K0_KEY_PASS",
            "--next-signer",
            "--ks", c1Store.absolutePath,
            "--ks-key-alias", required("c1KeyAlias"),
            "--ks-pass", "env:SPECTRALOG_SIGN_BUNDLE_STORE_PASS",
            "--key-pass", "env:SPECTRALOG_SIGN_BUNDLE_KEY_PASS",
            "--lineage", v31Lineage.absolutePath,
            "--rotation-min-sdk-version", "33",
            "--next-signer",
            "--ks", c2Store.absolutePath,
            "--ks-key-alias", required("c2KeyAlias"),
            "--ks-pass", "env:SPECTRALOG_SIGN_BUNDLE_STORE_PASS",
            "--key-pass", "env:SPECTRALOG_SIGN_BUNDLE_KEY_PASS",
            "--hybrid-signer-role", "classical",
            "--signer-lineage", hybridClassicalLineage.absolutePath,
            "--next-signer",
            "--ks", pqcStore.absolutePath,
            "--ks-key-alias", required("pqcKeyAlias"),
            "--ks-pass", "env:SPECTRALOG_SIGN_BUNDLE_STORE_PASS",
            "--key-pass", "env:SPECTRALOG_SIGN_BUNDLE_KEY_PASS",
            "--hybrid-signer-role", "pqc",
            "--signer-lineage", hybridPqcLineage.absolutePath,
            "--hybrid-min-sdk-version", "37",
            "--min-sdk-version", "26",
            "--v1-signing-enabled", "false",
            "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "true",
            "--v4-signing-enabled", "false",
        )

        execOperations.exec {
            if (isWindows) {
                executable = "cmd"
                args(listOf("/d", "/c", apksigner.absolutePath) + signArgs)
            } else {
                executable = apksigner.absolutePath
                args(signArgs)
            }
            environment("SPECTRALOG_SIGN_K0_STORE_PASS", k0StorePassword.get())
            environment("SPECTRALOG_SIGN_K0_KEY_PASS", k0KeyPassword.get())
            environment("SPECTRALOG_SIGN_BUNDLE_STORE_PASS", storePassword)
            environment("SPECTRALOG_SIGN_BUNDLE_KEY_PASS", keyPassword)
        }

        if (!temp.isFile) {
            throw GradleException("apksigner did not produce the hybrid APK: ${temp.absolutePath}")
        }
        if (output.exists()) output.delete()
        try {
            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            throw GradleException("Could not move the hybrid APK into place: ${output.absolutePath}", e)
        }
    }
}

/**
 * Mirrors the selected repository documents into the generated app assets
 * used by the offline Learning center. Nothing is copied by hand: every build
 * re-runs this task when the Markdown files change, so future doc edits show
 * up in the app automatically. The output layout mirrors the repository root
 * under the `learning/` asset directory (for example `learning/docs/USAGE.md`).
 */
abstract class SyncLearningDocsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputFiles: ConfigurableFileCollection

    @get:Internal
    abstract val repositoryRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun sync() {
        val root = repositoryRoot.get().asFile
        val out = outputDirectory.get().asFile
        if (out.exists() && !out.deleteRecursively()) {
            throw GradleException("Unable to clear generated learning assets: $out")
        }
        if (!out.mkdirs() && !out.isDirectory) {
            throw GradleException("Unable to create generated learning assets: $out")
        }
        for (file in inputFiles.files) {
            if (!file.isFile) continue
            val relative = file.relativeTo(root).invariantSeparatorsPath
            val target = File(out, "learning/$relative")
            target.parentFile?.mkdirs()
            file.copyTo(target, overwrite = true)
        }
    }
}

/**
 * Validates that the packaged debug APK ships the repository license texts only
 * as generated Learning center assets: no top-level `assets/LICENSE` or
 * `assets/NOTICE` duplicates, and exactly one `assets/learning/LICENSE` and
 * `assets/learning/NOTICE` each whose bytes match the repository root files.
 * Wired into `assembleDebug`/`check` so packaging regressions fail the build.
 */
abstract class VerifyLearningAssetsTask : DefaultTask() {
    @get:InputFile
    abstract val apk: RegularFileProperty

    @get:InputFile
    abstract val rootLicense: RegularFileProperty

    @get:InputFile
    abstract val rootNotice: RegularFileProperty

    @TaskAction
    fun verify() {
        val apkFile = apk.get().asFile
        if (!apkFile.isFile) {
            throw GradleException("Missing APK for learning asset validation: ${apkFile.absolutePath}")
        }
        ZipFile(apkFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            for (forbidden in listOf("assets/LICENSE", "assets/NOTICE")) {
                if (names.contains(forbidden)) {
                    throw GradleException(
                        "APK must not bundle $forbidden; the Learning center reads license texts " +
                            "from generated assets under assets/learning/.",
                    )
                }
            }
            val expected = mapOf(
                "assets/learning/LICENSE" to rootLicense.get().asFile,
                "assets/learning/NOTICE" to rootNotice.get().asFile,
            )
            for ((entryName, source) in expected) {
                val matches = names.count { it == entryName }
                if (matches != 1) {
                    throw GradleException("APK must contain exactly one $entryName (found $matches).")
                }
                val packaged = zip.getInputStream(zip.getEntry(entryName)).use { it.readBytes() }
                val repository = source.readBytes()
                if (!packaged.contentEquals(repository)) {
                    throw GradleException(
                        "$entryName in ${apkFile.name} does not match ${source.absolutePath}.",
                    )
                }
            }
        }
        logger.lifecycle(
            "Learning assets verified in ${apkFile.name}: LICENSE/NOTICE only under assets/learning/ and " +
                "byte-identical to the repository root files.",
        )
    }
}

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
val appGitHash = gitOutput("rev-parse", "--short=7", "HEAD") ?: "unknown"
val appBuildDate = gitOutput("show", "-s", "--format=%cs", "HEAD")
    ?: LocalDate.now().toString()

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
        buildConfigField("String", "GIT_HASH", "\"$appGitHash\"")
        buildConfigField("String", "BUILD_DATE", "\"$appBuildDate\"")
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

    lint {
        // insights-lint 0.1.5's LoginCredentials detector calls
        // Context.getMainProject() during module analysis, which AGP 9.5.3
        // reports as a LintError. The app has no account/login feature, so
        // keep the remaining policy checks and disable this detector until a
        // compatible release is available.
        disable += "LoginCredentials"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    lintChecks(libs.play.policy.insights.lint)
    testImplementation(libs.junit)
    debugImplementation(libs.leakcanary.android)
}

// APK Signature Scheme v3.1 + v3.2 post-signing. The ordinary release build
// above stays unchanged (K0 via AGP); this task consumes its app-release.apk
// and writes a separate app-release-v31-v32.apk. Run it through
// `:app:signReleaseV31V32` (the tag workflow and local-ci -Release do this).
val localPropertiesText = providers.fileContents(
    rootProject.layout.projectDirectory.file("local.properties"),
).asText.orNull?.takeIf { it.isNotBlank() }
val localSdkDir = localPropertiesText?.let { text ->
    Properties().apply { load(StringReader(text)) }.getProperty("sdk.dir")
}
val androidSdkDir = providers.environmentVariable("ANDROID_HOME").orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("ANDROID_SDK_ROOT").orNull?.takeIf { it.isNotBlank() }
    ?: localSdkDir
val hybridBundleDir = signingValue("SPECTRALOG_HYBRID_BUNDLE_DIR", "hybridBundleDir")
    ?.let { rootProject.file(it) }

tasks.register<SignReleaseV31V32Task>("signReleaseV31V32") {
    group = "build"
    description =
        "Post-sign the release APK with APK Signature Scheme v3.1 and v3.2 " +
            "(K0 + v3.1 C1 + hybrid classical C2 + hybrid PQC)."
    dependsOn("assembleRelease")
    inputApk.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    outputApk.set(layout.buildDirectory.file("outputs/apk/release/app-release-v31-v32.apk"))
    apksignerDir.set(
        androidSdkDir?.let { rootProject.file("$it/build-tools/37.0.0").absolutePath } ?: "",
    )
    bundleDirPath.set(hybridBundleDir?.absolutePath ?: "")
    if (hybridBundleDir != null) {
        bundleFiles.from(hybridBundleDir)
    }
    k0Keystore.set(releaseKeystoreFile?.absolutePath.orEmpty())
    k0Alias.set(releaseKeyAlias.orEmpty())
    k0StorePassword.set(releaseKeystorePassword.orEmpty())
    k0KeyPassword.set(releaseKeyPassword.orEmpty())
    // Plain boolean, not onlyIf { ... }: closures in build scripts are not
    // configuration-cache serializable.
    enabled = hasReleaseSigning
}

// Offline Learning center documents: bundle the project's Markdown docs,
// READMEs, license texts and doc images as generated assets on every build.
val learningDocsSourceTree = rootProject.fileTree(rootProject.layout.projectDirectory.asFile) {
    include("README.md", "README.zh-CN.md", "LICENSE", "NOTICE", "docs/**/*.md", "docs/images/**")
    // Validation, development and work-plan docs stay in the repository but
    // are linked online from the Learning center instead of bundled offline.
    exclude(
        "docs/VALIDATION.md",
        "docs/DEVELOPMENT.md",
        "docs/TODO.md",
        "docs/zh-CN/VALIDATION.md",
        "docs/zh-CN/DEVELOPMENT.md",
        "docs/zh-CN/TODO.md",
    )
}
val syncLearningDocs = tasks.register<SyncLearningDocsTask>("syncLearningDocs") {
    group = "build"
    description =
        "Copies the project's Markdown documentation into generated app assets " +
            "for the offline Learning center."
    repositoryRoot.set(rootProject.layout.projectDirectory)
    inputFiles.from(learningDocsSourceTree)
    outputDirectory.set(layout.buildDirectory.dir("generated/learningAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            syncLearningDocs,
            SyncLearningDocsTask::outputDirectory,
        )
    }
}

val verifyLearningAssets = tasks.register<VerifyLearningAssetsTask>("verifyLearningAssets") {
    group = "verification"
    description =
        "Validates that the debug APK bundles LICENSE/NOTICE only under assets/learning/ " +
            "and byte-identical to the repository root copies."
    dependsOn("packageDebug")
    apk.set(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    rootLicense.set(rootProject.file("LICENSE"))
    rootNotice.set(rootProject.file("NOTICE"))
}
tasks.matching { it.name == "assembleDebug" || it.name == "check" }.configureEach {
    dependsOn(verifyLearningAssets)
}
