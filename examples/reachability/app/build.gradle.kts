import java.security.MessageDigest

plugins { id("dev.pyrlyn.kmp-graal-native") }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

// One fixture, three images: the smoke script picks the entry point and the plan mode.
val entryPoint = providers.gradleProperty("fixtureMain").orElse("fixture.Main")
val contract = providers.gradleProperty("fixtureContract").orElse("reachability/fixture-contract.json")

// Order matters: both jars have files/shared.txt, and a lookup finds the one that comes first.
dependencies {
    implementation(project(":assets"))
    implementation(project(":more-assets"))
}

// A resources contract pins its jar by hash, so the fixture writes it from the jar it describes.
// -PassetsContract picks what the contract claims: the truth, another jar, another platform, or a lie.
val assetsVariant = providers.gradleProperty("assetsContract").orElse("exact")
val hostOs = System.getProperty("os.name").lowercase().let {
    if ("mac" in it || "darwin" in it) "macos" else if ("win" in it) "windows" else "linux"
}
val hostArch = if (System.getProperty("os.arch").lowercase() in setOf("aarch64", "arm64")) "arm64" else "x64"
evaluationDependsOn(":assets")
val assetsContract = tasks.register("assetsContract") {
    val jar = project(":assets").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val variant = assetsVariant
    val os = hostOs
    val arch = hostArch
    val output = layout.buildDirectory.file("fixture/assets-contract.json")
    inputs.file(jar)
    inputs.property("variant", variant)
    outputs.file(output)
    doLast {
        val file = jar.get().asFile
        val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val sha256 = if (variant.get() == "stale") "0".repeat(64) else actual
        val platform = if (variant.get() == "foreign") "plan9" else os
        val (kept, excluded) = if (variant.get() == "wrong") "unused" to "used" else "used" to "unused"
        val root = "composeResources/fixture.assets"
        val entry = "$root/files"
        // values-pl is kept although the fixture never selects that locale: a run that does not ask
        // for a translation is no proof that no user will.
        val keep = listOf("$entry/$kept.txt", "$entry/shared.txt") +
            listOf("values", "values-de", "values-pl").map { "$root/$it/greeting.txt" }
        output.get().asFile.writeText(
            """
            {"schema": 1, "profile": "fixture-assets", "access": "resources",
             "artifacts": [{"name": "${file.name}", "sha256": "$sha256", "os": "$platform", "arch": "$arch"}],
             "resources": [{"artifact": "${file.name}", "os": "$platform", "arch": "$arch",
               "keep": [${keep.joinToString { "\"$it\"" }}],
               "exclude": [{"name": "$entry/$excluded.txt", "evidence": ["fixture/Main.java reads $kept.txt only"]}]}],
             "unresolved": []}
            """.trimIndent() + "\n"
        )
    }
}

kmpGraalNative {
    mainClass.set(entryPoint)
    imageName.set("reachability-fixture")
    featureClass.set("fixture.AppFeature")
    reachability {
        mode.set(providers.gradleProperty("reachabilityMode").orElse("compatibility"))
        contracts.from(contract, assetsContract)
        failOnMismatch.set(providers.gradleProperty("failOnMismatch").map { it.toBoolean() }.orElse(false))
    }
}

graalvmNative {
    // The fixture must fail loudly on any registration the plan dropped.
    binaries.named("main") { buildArgs.add("--exact-reachability-metadata") }
}
