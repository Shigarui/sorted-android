pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
// AGP 8.10's bundled R8 predates Kotlin 2.3 metadata. Allow a local compatible R8 for release builds.
buildscript {
    providers.gradleProperty("sortedR8Jar").orNull?.let { jar ->
        dependencies { classpath(files(jar)) }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}
rootProject.name = "Sorted"
include(":app")
