package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSNode
import java.io.File
import java.util.Properties
import kotlin.system.exitProcess

/**
 * main()-style generator tests. Each directory under `src/fixtures` is one KSP run over its
 * `input` sources: `expected/` holds the committed golden output, byte for byte, or
 * `diagnostics.txt` the exact compile-time diagnostics of a run that must generate nothing.
 * Refresh both with `-PupdateGolden=true` and review the diff; a new refused fixture starts with an
 * empty `diagnostics.txt`. Sources under `generates/` are not inputs: a second processor emits
 * them in the first round, so the processor under test meets them in the second.
 */
private class Run(val exit: KotlinSymbolProcessing.ExitCode, val diagnostics: List<String>, val outputs: Map<String, ByteArray>)

private val fixtures = File(System.getProperty("accessCodegen.fixtures"))
private val work = File(System.getProperty("accessCodegen.work"))
private val libraries = System.getProperty("accessCodegen.libraries").split(File.pathSeparator).map(::File)
private val update = System.getProperty("accessCodegen.update") == "true"
private var checks = 0

private fun check(condition: Boolean, message: () -> String) {
    checks++
    if (!condition) throw AssertionError(message())
}

private fun File.tree(): Map<String, ByteArray> =
    if (!isDirectory) emptyMap()
    else walkTopDown().filter { it.isFile }.associate { it.relativeTo(this).invariantSeparatorsPath to it.readBytes() }.toSortedMap()

private fun options(fixture: File): Map<String, String> {
    val file = fixture.resolve("options.properties")
    if (!file.isFile) return emptyMap()
    return Properties().apply { file.inputStream().use(::load) }.entries.associate { it.key.toString() to it.value.toString() }
}

/** Stands in for another annotation processor: emits the files of [directory] in the first round. */
private class FixedSources(private val directory: File) : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor = object : SymbolProcessor {
        private var emitted = false

        override fun process(resolver: Resolver): List<KSAnnotated> {
            if (emitted) return emptyList()
            emitted = true
            for (file in directory.walkTopDown().filter { it.isFile }.sortedBy { it.path }) {
                val packageName = file.parentFile.relativeTo(directory).invariantSeparatorsPath.replace('/', '.')
                environment.codeGenerator.createNewFile(Dependencies(false), packageName, file.nameWithoutExtension, file.extension)
                    .use { it.write(file.readBytes()) }
            }
            return emptyList()
        }
    }
}

/**
 * @param sources source root; passing a copy at another path proves outputs carry no path
 * @param modified null for a full run, else the files changed since the previous incremental run
 * @param removed for an incremental run, the files deleted since the previous one
 * @param generates sources a second processor emits in the first round, if the directory exists
 */
private fun ksp(
    sources: File,
    options: Map<String, String>,
    directory: File,
    modified: List<File>? = null,
    removed: List<File> = emptyList(),
    generates: File? = null,
): Run {
    val out = directory.resolve("out")
    // A full run starts clean. An incremental run keeps the caches only: as KSP's Gradle plugin
    // does, the outputs are emptied first, and KSP restores those of unchanged sources from the
    // backups in its caches. Without that, the output of a removed declaration would stay.
    (if (modified == null) directory else out).deleteRecursively()
    val config = KSPJvmConfig.Builder().apply {
        moduleName = "fixture"
        sourceRoots = listOf(sources)
        this.libraries = dev.pyrlyn.kmpgraal.access.codegen.libraries
        jdkHome = File(System.getProperty("java.home"))
        jvmTarget = "21"
        languageVersion = "2.4"
        apiVersion = "2.4"
        processorOptions = options
        projectBaseDir = sources
        outputBaseDir = out
        cachesDir = directory.resolve("caches")
        classOutputDir = out.resolve("classes")
        kotlinOutputDir = out.resolve("kotlin")
        javaOutputDir = out.resolve("java")
        resourceOutputDir = out.resolve("resources")
        incremental = true
        if (modified != null) {
            modifiedSources = modified
            removedSources = removed
        }
    }.build()
    val diagnostics = ArrayList<String>()
    val logger = object : KSPLogger {
        private fun record(level: String, message: String, symbol: KSNode?) {
            val location = symbol?.location as? FileLocation
            val prefix = if (location == null) "" else "${File(location.filePath).name}:${location.lineNumber}: "
            diagnostics += "$level: $prefix$message"
        }
        override fun logging(message: String, symbol: KSNode?) = Unit
        override fun info(message: String, symbol: KSNode?) = Unit
        override fun warn(message: String, symbol: KSNode?) = record("warning", message, symbol)
        override fun error(message: String, symbol: KSNode?) = record("error", message, symbol)
        override fun exception(e: Throwable) = throw e
    }
    val providers = listOfNotNull(AccessCodegenProvider(), generates?.takeIf { it.isDirectory }?.let(::FixedSources))
    val exit = KotlinSymbolProcessing(config, providers, logger).execute()
    val outputs = out.resolve("kotlin").tree().mapKeys { "kotlin/${it.key}" } +
        out.resolve("resources").tree().mapKeys { "resources/${it.key}" }
    check(out.resolve("java").tree().isEmpty() && out.resolve("classes").tree().isEmpty()) { "Unexpected Java or class output" }
    return Run(exit, diagnostics, outputs.toSortedMap())
}

private fun sameOutputs(expected: Map<String, ByteArray>, actual: Map<String, ByteArray>, what: String) {
    check(expected.keys == actual.keys) { "$what: files differ\n expected=${expected.keys}\n actual=${actual.keys}" }
    for ((path, bytes) in expected) {
        check(bytes.contentEquals(actual.getValue(path))) {
            "$what: $path differs\n--- expected\n${bytes.decodeToString()}\n--- actual\n${actual.getValue(path).decodeToString()}"
        }
    }
}

private val forbiddenInGeneratedSource = listOf(
    "Class.forName", "java.lang.reflect", "kotlin.reflect", "MethodHandle", "javaClass", "getDeclared", "getMethod", "::class.members",
)

private fun golden(fixture: File) {
    val expectedDirectory = fixture.resolve("expected")
    val first = ksp(fixture.resolve("input"), options(fixture), work.resolve("${fixture.name}-first"))
    check(first.exit == KotlinSymbolProcessing.ExitCode.OK && first.diagnostics.isEmpty()) {
        "${fixture.name}: expected a clean run, got ${first.exit}\n${first.diagnostics.joinToString("\n")}"
    }
    check(first.outputs.isNotEmpty()) { "${fixture.name}: nothing generated" }
    if (update) {
        expectedDirectory.deleteRecursively()
        for ((path, bytes) in first.outputs) expectedDirectory.resolve(path).apply { parentFile.mkdirs() }.writeBytes(bytes)
    }
    sameOutputs(expectedDirectory.tree(), first.outputs, "${fixture.name} golden")

    // Determinism: the same sources at another absolute path, in another output directory.
    val relocated = work.resolve("${fixture.name}-relocated-input")
    relocated.deleteRecursively()
    fixture.resolve("input").copyRecursively(relocated)
    val second = ksp(relocated, options(fixture), work.resolve("${fixture.name}-second"))
    sameOutputs(first.outputs, second.outputs, "${fixture.name} second run")

    for ((path, bytes) in first.outputs) {
        val text = bytes.decodeToString()
        check(!text.contains('\r') && text.endsWith("\n")) { "$path: unstable line endings" }
        check(!text.contains(work.path) && !text.contains(fixtures.path)) { "$path: absolute path leaked" }
        if (path.endsWith(".kt")) {
            for (token in forbiddenInGeneratedSource) check(!text.contains(token)) { "$path: generated source uses $token" }
            // Spelled out: bumping the generator schema must be a visible edit here too.
            check(text.startsWith("// Generated by access-codegen, generator schema 1. Do not edit.\n")) { "$path: no versioned header" }
        }
    }
}

private fun refused(fixture: File) {
    val expectedFile = fixture.resolve("diagnostics.txt")
    val generates = fixture.resolve("generates")
    val run = ksp(fixture.resolve("input"), options(fixture), work.resolve(fixture.name), generates = generates)
    // These sources are invalid Kotlin on purpose, and KSP also relays errors of its compiler
    // frontend; their wording belongs to Kotlin, the expectation covers the processor's own.
    val actual = run.diagnostics.filter { "access-codegen" in it }.joinToString("") { "$it\n" }
    if (update) expectedFile.writeText(actual)
    check(run.exit == KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR) { "${fixture.name}: expected a processing error, got ${run.exit}" }
    check(expectedFile.readText() == actual) { "${fixture.name}: diagnostics differ\n--- expected\n${expectedFile.readText()}\n--- actual\n$actual" }
    // A refusal is all or nothing: the reflection path the sources already use stays untouched.
    // A declaration another processor generates is only seen after round one wrote its outputs;
    // there the error alone has to stop the build.
    if (!generates.isDirectory) check(run.outputs.isEmpty()) { "${fixture.name}: generated ${run.outputs.keys} despite diagnostics" }
    check(run.diagnostics.all { it.startsWith("error: ") }) { "${fixture.name}: a refusal must be an error" }
}

/**
 * Incremental inputs: after each edit, a KSP incremental run told only which files changed must
 * leave exactly the outputs a clean run over the edited sources produces.
 */
private fun incremental(fixture: File) {
    val sources = work.resolve("incremental-input")
    sources.deleteRecursively()
    fixture.resolve("input").copyRecursively(sources)
    val directory = work.resolve("incremental")
    val baseline = ksp(sources, options(fixture), directory).outputs
    sameOutputs(fixture.resolve("expected").tree(), baseline, "incremental baseline")

    fun edit(what: String, modified: List<File> = emptyList(), removed: List<File> = emptyList()): Map<String, ByteArray> {
        val after = ksp(sources, options(fixture), directory, modified, removed)
        check(after.exit == KotlinSymbolProcessing.ExitCode.OK && after.diagnostics.isEmpty()) { "incremental run after $what failed: ${after.diagnostics}" }
        val clean = ksp(sources, options(fixture), work.resolve("incremental-clean"))
        sameOutputs(clean.outputs, after.outputs, "incremental run after $what against a clean run")
        return after.outputs
    }
    fun source(name: String): File = sources.walkTopDown().first { it.name == name }
    fun Map<String, ByteArray>.adapter(type: String): String? =
        entries.singleOrNull { it.key.endsWith("_fixture_$type.kt") }?.value?.decodeToString()
    fun Map<String, ByteArray>.registry(): String = entries.single { it.key.endsWith("/FixtureAccess.kt") }.value.decodeToString()

    val defaults = source("Defaults.kt")
    val original = defaults.readText()
    defaults.appendText("\n@dev.pyrlyn.kmpgraal.access.StaticAccess\nclass AddedLater(val value: Int = 1)\n")
    val withClass = edit("adding a class to a file", modified = listOf(defaults))
    check(withClass.adapter("AddedLater") != null) { "the new class has no adapter" }
    check(withClass.registry() != baseline.registry()) { "aggregating registry was not regenerated" }

    val added = defaults.resolveSibling("AddedFile.kt")
    added.writeText("package fixture\n\n@dev.pyrlyn.kmpgraal.access.StaticAccess\nclass AddedFile(val id: Int)\n")
    val withFile = edit("adding a file", modified = listOf(added))
    check(withFile.adapter("AddedFile") != null && withFile.adapter("AddedLater") != null) { "the new file has no adapter" }

    defaults.writeText(original)
    val withoutClass = edit("removing a class from a file", modified = listOf(defaults))
    check(withoutClass.adapter("AddedLater") == null && withoutClass.adapter("Defaults") != null) { "the adapter of a removed class stayed" }
    check("AddedLater" !in withoutClass.registry() && "AddedFile" in withoutClass.registry()) { "the registry still lists a removed class" }

    check(added.delete()) { "could not delete $added" }
    val withoutFile = edit("removing a file", removed = listOf(added))
    sameOutputs(baseline, withoutFile, "after undoing every edit")

    // No annotated file changes here: only what the adapter of Dial was derived from.
    val shared = source("Shared.kt")
    shared.writeText(shared.readText().replace("typealias Label = String", "typealias Label = CharSequence").replace("val level: Int", "val level: Number"))
    val dial = edit("editing an unannotated supertype and type alias", modified = listOf(shared)).adapter("Dial")
    check(dial != null && dial != baseline.adapter("Dial") && "kotlin.CharSequence::class.java" in dial && "kotlin.Int::class.javaObjectType" in dial) {
        "the adapter did not follow its unannotated dependencies:\n$dial"
    }
}

/** A refusal reason without a refused fixture would be a diagnostic nobody has ever seen fire. */
private fun everyReasonIsExercised() {
    val expected = fixtures.walkTopDown().filter { it.name == "diagnostics.txt" }.joinToString("") { it.readText() }
    val reasons = Reason::class.java.declaredFields.filter { it.type == String::class.java }.map { it.get(null) as String }
    check(reasons.isNotEmpty()) { "Reason constants were not found" }
    for (reason in reasons) check("[$reason]" in expected) { "No refused fixture exercises [$reason]" }
}

private fun runAll() {
    val directories = fixtures.listFiles { file -> file.isDirectory }!!.sortedBy { it.name }
    var goldenFixtures = 0
    var refusedFixtures = 0
    for (fixture in directories) {
        // The committed file, even an empty one, is what makes a fixture a refusal.
        if (fixture.resolve("diagnostics.txt").isFile) {
            refused(fixture)
            refusedFixtures++
        } else {
            golden(fixture)
            goldenFixtures++
        }
    }
    check(goldenFixtures >= 2 && refusedFixtures >= 4) { "Fixture set is incomplete: $goldenFixtures golden, $refusedFixtures refused" }
    incremental(fixtures.resolve("static"))
    everyReasonIsExercised()
    println("PASS: $checks generator checks, $goldenFixtures golden and $refusedFixtures refused fixtures")
}

fun main() {
    // KSP's embedded compiler frontend leaves non-daemon threads behind; without an explicit exit
    // on every path the test JVM, and the Gradle task waiting for it, would never finish.
    val status = try {
        runAll()
        0
    } catch (failure: Throwable) {
        failure.printStackTrace()
        1
    }
    exitProcess(status)
}
