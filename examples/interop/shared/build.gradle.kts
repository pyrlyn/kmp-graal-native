plugins { alias(libs.plugins.kotlinMultiplatform) }
kotlin {
    jvm("desktopEngine")
    jvmToolchain(21)
}
