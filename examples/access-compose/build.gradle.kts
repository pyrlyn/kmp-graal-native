// The access-codegen processor in a compilation that also applies the Compose compiler plugin.
// scripts/access-compose-smoke.sh builds it twice: as it is, and with the sources that must be
// refused.
plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.ksp)
    application
}
kotlin {
    jvmToolchain(21)
    if (providers.gradleProperty("refusedComposable").isPresent) {
        sourceSets.named("main") { kotlin.srcDir("src/refused/kotlin") }
    }
}
dependencies {
    // For androidx.compose.runtime, which the catalog only has through the UI artifact.
    implementation(libs.compose.ui)
    implementation(libs.kmp.graal.native.access.api)
    ksp(libs.kmp.graal.native.access.codegen)
}
ksp {
    arg("accessCodegen.registry", "composecheck.access.CheckAccess")
}
application {
    mainClass.set("composecheck.MainKt")
}
