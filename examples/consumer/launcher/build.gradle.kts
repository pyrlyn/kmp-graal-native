plugins { id("dev.pyrlyn.kmp-graal-native") }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

kmpGraalNative {
    targetProject.set(":shared")
    if (!providers.gradleProperty("missingTargetName").isPresent) {
        jvmTarget.set("desktopEngine")
    }
    mainClass.set("example.MainKt")
    imageName.set("kmp-example")
    featureClass.set("example.AppFeature")
    optimization.set("1")
    releaseSmokeArguments.add("example.ReflectiveMessage")
}
if (providers.gradleProperty("conflictingMain").isPresent) {
    application { mainClass.set("example.WrongMain") }
}
if (providers.gradleProperty("strictMetadata").orNull == "true") {
    graalvmNative { binaries.named("main") { buildArgs.add("--exact-reachability-metadata") } }
}
