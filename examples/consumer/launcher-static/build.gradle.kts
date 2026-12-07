plugins { id("dev.pyrlyn.kmp-graal-native") }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

// The "with adapter" variant of :launcher. Same KMP target, same output; the type is reached
// through the generated registry, so no featureClass is set: the default Feature registers
// Compose/Skiko rules only and no application package for reflection.
kmpGraalNative {
    targetProject.set(":shared")
    jvmTarget.set("desktopEngine")
    mainClass.set("example.launcher.StaticMain")
    imageName.set("kmp-example-static")
    optimization.set("1")
    releaseSmokeArguments.add("example.ReflectiveMessage")
}
if (providers.gradleProperty("strictMetadata").orNull == "true") {
    graalvmNative { binaries.named("main") { buildArgs.add("--exact-reachability-metadata") } }
}
