pluginManagement {
    val useChinaMirrors = providers.gradleProperty("useChinaMirrors").orNull?.toBoolean() ?: false
    repositories {
        if (useChinaMirrors) {
            maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val useChinaMirrors = providers.gradleProperty("useChinaMirrors").orNull?.toBoolean() ?: false
        if (useChinaMirrors) {
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "SpectraLog"
include(":app", ":core", ":dsp-native")
