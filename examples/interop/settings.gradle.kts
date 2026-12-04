pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "kmp-native-interop-example"
include(":shared", ":bridge")
includeBuild("../../runtime")
