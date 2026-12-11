plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.ksp)
}
kotlin {
    jvm("desktopEngine")
    jvmToolchain(21)
    sourceSets.named("desktopEngineMain") {
        dependencies {
            implementation(libs.kmp.graal.native.runtime)
            implementation(libs.kmp.graal.native.access.api)
        }
    }
}
dependencies {
    // The processor runs for this one JVM target only; commonMain and any other target never see KSP.
    add("kspDesktopEngine", libs.kmp.graal.native.access.codegen)
}
ksp {
    // Outside `example.` on purpose: the legacy launcher's AppFeature registers that whole package
    // for reflection, and generated adapters must not leak into the "without adapter" image.
    arg("accessCodegen.registry", "consumer.access.ConsumerAccess")
}
