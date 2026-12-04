pluginManagement {
    includeBuild("../../gradle-plugin")
    repositories { gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    repositories { mavenCentral() }
}
rootProject.name = "independent-kmp-consumer"
include(":shared", ":launcher", ":plain")
includeBuild("../../compose-feature")
includeBuild("../../runtime")
