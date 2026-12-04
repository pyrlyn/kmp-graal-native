pluginManagement {
    includeBuild("../../gradle-plugin")
    repositories { gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    repositories { mavenCentral() }

    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
        }
    }
}
rootProject.name = "independent-kmp-consumer"
include(":shared", ":launcher", ":plain")
includeBuild("../../compose-feature")
includeBuild("../../runtime")
