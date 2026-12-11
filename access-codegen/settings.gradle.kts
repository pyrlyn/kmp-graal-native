dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }

    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "access-codegen"

// Only the tests need the annotation artifact. A consumer that includes this build supplies
// access-api itself, and one build must not be included from two places.
if (gradle.parent == null) includeBuild("../access-api")
