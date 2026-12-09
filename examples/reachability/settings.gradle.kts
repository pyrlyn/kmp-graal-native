pluginManagement {
    includeBuild("../../gradle-plugin")
    repositories { gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    repositories { mavenCentral() }
}
rootProject.name = "reachability-fixture"
include(":app")
includeBuild("../../compose-feature")
