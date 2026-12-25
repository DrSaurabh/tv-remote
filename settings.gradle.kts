// Maven Central is the normal source. Where it cannot be reached, build with
//   gradle -PcentralMirror=https://maven-central.storage-download.googleapis.com/maven2/

pluginManagement {
    val mirror = providers.gradleProperty("centralMirror").orNull
    repositories {
        google()
        if (mirror != null) maven(mirror) else mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    val mirror = providers.gradleProperty("centralMirror").orNull
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        if (mirror != null) maven(mirror) else mavenCentral()
    }
}
rootProject.name = "tv-remote"
include(":tv", ":faketv", ":app")
