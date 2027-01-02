plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

// Keep large build outputs off small/source volumes when requested, e.g.
//   -PbuildRoot=X:/BuildTools/spectralog-build
// Gradle's user home, Android SDK and JDK are already configurable independently.
val externalBuildRoot = providers.gradleProperty("buildRoot").orNull
if (!externalBuildRoot.isNullOrBlank()) {
    val base = file(externalBuildRoot)
    allprojects {
        layout.buildDirectory.set(base.resolve(name))
    }
}
