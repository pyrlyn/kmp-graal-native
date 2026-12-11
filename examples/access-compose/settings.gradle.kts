pluginManagement {
    repositories { gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    // google(): Compose Multiplatform depends on androidx artifacts that are published only there.
    repositories { mavenCentral(); google() }

    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
        }
    }
}
rootProject.name = "access-compose-check"
includeBuild("../../access-api")
includeBuild("../../access-codegen")
