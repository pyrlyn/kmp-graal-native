plugins { alias(libs.plugins.kotlinMultiplatform) }
kotlin {
    jvm("desktopEngine")
    jvmToolchain(21)
    sourceSets.named("desktopEngineMain") {
        dependencies { implementation(libs.kmp.graal.native.runtime) }
    }
}
