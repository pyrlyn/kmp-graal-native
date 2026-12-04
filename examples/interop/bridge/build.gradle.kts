plugins { java }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
dependencies {
    implementation(project(path = ":shared", configuration = "desktopEngineRuntimeElements"))
    implementation(libs.kmp.graal.native.runtime)
    compileOnly(libs.graal.sdk.nativeimage)
}
tasks.register<Sync>("interopClasspath") {
    from(configurations.runtimeClasspath)
    from(tasks.jar)
    into(layout.buildDirectory.dir("interop-classpath"))
}
