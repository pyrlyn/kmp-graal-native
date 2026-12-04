plugins { java }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
dependencies {
    implementation(project(path = ":shared", configuration = "desktopEngineRuntimeElements"))
    implementation("dev.pyrlyn.kmpgraal:runtime:0.1.0-SNAPSHOT")
    compileOnly("org.graalvm.sdk:nativeimage:25.4.4.1.1")
}
tasks.register<Sync>("interopClasspath") {
    from(configurations.runtimeClasspath)
    from(tasks.jar)
    into(layout.buildDirectory.dir("interop-classpath"))
}
