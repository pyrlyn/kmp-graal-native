plugins { kotlin("multiplatform") version "2.4.21" }
kotlin {
    jvm("desktopEngine")
    jvmToolchain(21)
    sourceSets.named("desktopEngineMain") {
        dependencies { implementation("dev.pyrlyn.kmpgraal:runtime:0.1.0-SNAPSHOT") }
    }
}
