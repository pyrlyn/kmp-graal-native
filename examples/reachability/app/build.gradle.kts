plugins { id("dev.pyrlyn.kmp-graal-native") }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

// One fixture, three images: the smoke script picks the entry point and the plan mode.
val entryPoint = providers.gradleProperty("fixtureMain").orElse("fixture.Main")
val contract = providers.gradleProperty("fixtureContract").orElse("reachability/fixture-contract.json")

kmpGraalNative {
    mainClass.set(entryPoint)
    imageName.set("reachability-fixture")
    featureClass.set("fixture.AppFeature")
    reachability {
        mode.set(providers.gradleProperty("reachabilityMode").orElse("compatibility"))
        contracts.from(contract)
        failOnMismatch.set(providers.gradleProperty("failOnMismatch").map { it.toBoolean() }.orElse(false))
    }
}

graalvmNative {
    // The fixture must fail loudly on any registration the plan dropped.
    binaries.named("main") { buildArgs.add("--exact-reachability-metadata") }
}
