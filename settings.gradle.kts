pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "app-library"
include(":app")
if (providers.gradleProperty("shelfRoute3Preview").orNull == "true") {
    include(":route3-preview")
}
if (providers.gradleProperty("shelfRoute3HostLab").orNull == "true") {
    include(":route3-host-lab")
}
