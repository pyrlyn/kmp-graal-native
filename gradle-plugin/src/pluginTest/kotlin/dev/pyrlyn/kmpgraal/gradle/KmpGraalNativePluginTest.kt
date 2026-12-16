package dev.pyrlyn.kmpgraal.gradle

import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * main()-style functional checks for the Gradle plugin using Gradle TestKit.
 * Each check creates a throwaway build under build/testkit and inspects the configured
 * dependencies, tasks and Native Image build arguments through a small reporting task.
 */
object KmpGraalNativePluginTest {
    private const val PLUGIN_ID = "dev.pyrlyn.kmp-graal-native"
    private const val REPORT_TASK = "kmpGraalNativeReport"
    private const val REPORT_PREFIX = "REPORT "
    private const val TESTKIT_DIR_PROPERTY = "kmpGraalNative.testKitDir"
    private const val GRADLE_USER_HOME_PROPERTY = "kmpGraalNative.gradleUserHome"

    /** Prints the effective plugin wiring after project evaluation. */
    private val REPORT_TASK_SCRIPT = textBlock(
        """

        tasks.register("%s") {
            doLast {
                val declared = project.configurations.getByName("implementation").dependencies
                    .filterIsInstance<org.gradle.api.artifacts.ExternalModuleDependency>()
                    .map { "${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}" } +
                    project.configurations.getByName("compileOnly").dependencies
                    .filterIsInstance<org.gradle.api.artifacts.ExternalModuleDependency>()
                    .map { "compileOnly:${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}" }
                val binary = (project.extensions.getByName("graalvmNative") as org.graalvm.buildtools.gradle.dsl.GraalVMExtension)
                    .binaries.getByName("main")
                val settings = project.extensions.getByName("kmpGraalNative") as dev.pyrlyn.kmpgraal.gradle.KmpGraalNativeExtension
                println("%sdependencies=" + declared.sorted())
                println("%sbuildArgs=" + binary.buildArgs.get())
                println("%smainClass=" + binary.mainClass.orNull)
                println("%simageName=" + binary.imageName.orNull)
                println("%scomposeFeature=" + settings.composeFeature.get())
                println("%snativeCompile=" + tasks.names.contains("nativeCompile"))
                println("%srun=" + tasks.names.contains("run"))
            }
        }
        """,
    ).format(
        REPORT_TASK, REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX,
        REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX,
    )

    private var checks = 0
    private lateinit var root: Path
    private lateinit var testKitDir: File
    private lateinit var gradleUserHome: File

    private fun eq(expected: Any?, actual: Any?) {
        checks++
        if (expected != actual) {
            throw AssertionError("expected=$expected actual=$actual")
        }
    }

    private fun contains(haystack: String, needle: String) {
        checks++
        if (!haystack.contains(needle)) {
            throw AssertionError("missing <$needle> in:\n$haystack")
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun main(args: Array<String>) {
        testKitDir = File(System.getProperty(TESTKIT_DIR_PROPERTY))
        gradleUserHome = File(System.getProperty(GRADLE_USER_HOME_PROPERTY))
        root = Files.createTempDirectory(Files.createDirectories(testKitDir.toPath()), "plugin-test")
        try {
            defaultsForPlainJvmLauncher()
            composeDisabledSkipsFeatureLibrary()
            optimizationAndCustomFeatureAreForwarded()
            kmpTargetDependencyIsWired()
            invalidConfigurationsFail()
            inventoryIsUpToDateAndRelocatable()
            planModesControlTheImageClasspath()
            planIsCachedAndInvalidatedByItsInputs()
        } finally {
            deleteRecursively(root)
        }
        println("KmpGraalNativePlugin: $checks checks passed")
    }

    @Throws(IOException::class)
    private fun defaultsForPlainJvmLauncher() {
        val result = build(
            "defaults",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                }
                """,
            ).format(PLUGIN_ID),
            true,
        )
        eq(TaskOutcome.SUCCESS, result.task(":$REPORT_TASK")?.outcome)
        val out = result.output
        // Sorted, so the compileOnly: entry comes first.
        contains(out, "dependencies=[compileOnly:" + KmpGraalNativePlugin.SDK + ", " + KmpGraalNativePlugin.FEATURE_LIBRARY + "]")
        contains(out, "buildArgs=[--features=dev.pyrlyn.kmpgraal.ComposeNativeImageFeature, --no-fallback]")
        contains(out, "mainClass=example.Plain")
        contains(out, "imageName=defaults")
        contains(out, "composeFeature=true")
        contains(out, "nativeCompile=true")
        contains(out, "run=true")
    }

    @Throws(IOException::class)
    private fun composeDisabledSkipsFeatureLibrary() {
        val result = build(
            "plain",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    imageName.set("plain-example")
                    composeFeature.set(false)
                }
                """,
            ).format(PLUGIN_ID),
            true,
        )
        val out = result.output
        contains(out, "dependencies=[]")
        contains(out, "buildArgs=[--no-fallback]")
        contains(out, "imageName=plain-example")
        contains(out, "composeFeature=false")
    }

    @Throws(IOException::class)
    private fun optimizationAndCustomFeatureAreForwarded() {
        val result = build(
            "optimized",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.App")
                    optimization.set("1")
                    featureClass.set("example.AppFeature")
                }
                """,
            ).format(PLUGIN_ID),
            true,
        )
        contains(result.output, "buildArgs=[--features=example.AppFeature, -O1, --no-fallback]")
    }

    @Throws(IOException::class)
    private fun kmpTargetDependencyIsWired() {
        val dir = Files.createDirectories(root.resolve("kmp"))
        Files.writeString(
            dir.resolve("settings.gradle.kts"),
            textBlock(
                """
                pluginManagement { includeBuild("%s") }
                rootProject.name = "kmp"
                include(":shared", ":launcher")
                """,
            ).format(pluginBuildDir()),
        )
        Files.createDirectories(dir.resolve("shared"))
        // Stand-in for a KMP module: only the consumable "<target>RuntimeElements" variant matters here,
        // so the fixture needs no Kotlin plugin download.
        Files.writeString(
            dir.resolve("shared/build.gradle.kts"),
            textBlock(
                """
                configurations.consumable("desktopEngineRuntimeElements")
                """,
            ),
        )
        Files.createDirectories(dir.resolve("launcher"))
        Files.writeString(
            dir.resolve("launcher/build.gradle.kts"),
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.MainKt")
                    targetProject.set(":shared")
                    jvmTarget.set("desktopEngine")
                }
                """,
            ).format(PLUGIN_ID) + textBlock(
                """

                tasks.register("%s") {
                    doLast {
                        val projects = project.configurations.getByName("implementation").dependencies
                            .filterIsInstance<org.gradle.api.artifacts.ProjectDependency>()
                            .map { it.path + "@" + it.targetConfiguration }
                        println("%stargetProjects=" + projects)
                    }
                }
                """,
            ).format(REPORT_TASK, REPORT_PREFIX),
        )
        val result = runner(dir, ":launcher:$REPORT_TASK").build()
        contains(result.output, "targetProjects=[:shared@desktopEngineRuntimeElements]")
    }

    @Throws(IOException::class)
    private fun invalidConfigurationsFail() {
        fails(
            "missing-main",
            textBlock(
                """
                plugins { id("%s") }
                """,
            ).format(PLUGIN_ID),
            "kmpGraalNative.mainClass must be a JVM binary class name.",
        )
        fails(
            "bad-optimization",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    optimization.set("9")
                }
                """,
            ).format(PLUGIN_ID),
            "kmpGraalNative.optimization must be default or 0",
        )
        fails(
            "half-target",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    jvmTarget.set("desktopEngine")
                }
                """,
            ).format(PLUGIN_ID),
            "Set both kmpGraalNative.targetProject and jvmTarget, or neither.",
        )
        fails(
            "custom-feature-without-compose",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    composeFeature.set(false)
                    featureClass.set("example.AppFeature")
                }
                """,
            ).format(PLUGIN_ID),
            "A custom kmpGraalNative.featureClass requires composeFeature=true.",
        )
        fails(
            "conflicting-main",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                }
                application { mainClass.set("example.WrongMain") }
                """,
            ).format(PLUGIN_ID),
            "application.mainClass conflicts with kmpGraalNative.mainClass.",
        )
        fails(
            "conflicting-build-args",
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                }
                graalvmNative {
                    binaries.named("main") { buildArgs.add("-O2") }
                }
                """,
            ).format(PLUGIN_ID),
            "Configure Feature/optimization/executable settings through kmpGraalNative",
        )
    }

    /**
     * The inventory is a build-cache entry shared between checkouts, so the same project in another
     * directory must hit the cache and the report must not contain either location.
     */
    @Throws(IOException::class)
    private fun inventoryIsUpToDateAndRelocatable() {
        val cache = root.resolve("inventory-cache")
        val first = inventoryProject("inventory-a/app", cache)
        val second = inventoryProject("inventory-b/app", cache)
        val task = ":" + ReachabilityTasks.INVENTORY_TASK
        val report = Path.of("build/kmpGraalNative/inventory/inventory.json")

        eq(TaskOutcome.SUCCESS, runner(first, task, "--build-cache").build().task(task)?.outcome)
        val json = Files.readString(first.resolve(report))
        contains(json, "\"kind\": \"reflection.type\", \"type\": \"example.Plain\"")
        contains(json, "\"owner\": \"application\"")
        contains(json, "\"feature\": \"disabled\"")
        eq(false, json.contains(root.toString()))
        eq(TaskOutcome.UP_TO_DATE, runner(first, task, "--build-cache").build().task(task)?.outcome)

        eq(TaskOutcome.FROM_CACHE, runner(second, task, "--build-cache").build().task(task)?.outcome)
        eq(json, Files.readString(second.resolve(report)))

        // A Feature report is an input: supplying one must rebuild the inventory, not reuse the old one.
        Files.writeString(first.resolve("feature-report.json"), "{\"schema\": 1, \"classes\": [], \"resources\": [], \"unresolved\": []}")
        eq(
            TaskOutcome.SUCCESS,
            runner(
                first, task, "--build-cache",
                "-P" + ReachabilityTasks.FEATURE_REPORT_PROPERTY + "=feature-report.json",
            ).build().task(task)?.outcome,
        )
    }

    /**
     * Only optimized mode may touch the image build: the other modes must leave the binary's
     * classpath alone and generate nothing.
     */
    @Throws(IOException::class)
    private fun planModesControlTheImageClasspath() {
        val dir = Files.createDirectories(root.resolve("plan"))
        Files.writeString(
            dir.resolve("settings.gradle.kts"),
            textBlock(
                """
                pluginManagement { includeBuild("%s") }
                dependencyResolutionManagement { repositories { mavenCentral() } }
                rootProject.name = "plan"
                includeBuild("%s/../compose-feature")
                """,
            ).format(pluginBuildDir(), pluginBuildDir()),
        )
        Files.writeString(
            dir.resolve("build.gradle.kts"),
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    reachability {
                        mode.set(providers.gradleProperty("reachabilityMode").orElse("compatibility"))
                        contracts.from("contract.json")
                    }
                }
                """,
            ).format(PLUGIN_ID) + REPORT_TASK_CLASSPATH.format(REPORT_TASK, REPORT_PREFIX),
        )
        Files.writeString(
            dir.resolve("contract.json"),
            textBlock(
                """
                {"schema": 1, "profile": "plan-test", "access": "reflection", "replaces": ["example.plugins"],
                 "types": [{"type": "example.plugins.Greeter", "methods": [{"name": "run", "descriptor": "()V"}]}]}
                """,
            ),
        )
        val sources = Files.createDirectories(dir.resolve("src/main/java/example"))
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n")
        val task = ":" + ReachabilityTasks.PLAN_TASK
        val plan = dir.resolve("build/kmpGraalNative/plan")

        // Without a setting the mode is compatibility.
        val compatibility = runner(dir, task, REPORT_TASK).build()
        eq(TaskOutcome.SUCCESS, compatibility.task(task)?.outcome)
        contains(compatibility.output, "generatedOnClasspath=false")
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"ignored\"")
        eq(listOf<String>(), generated(plan))

        val audit = runner(dir, task, REPORT_TASK, "-PreachabilityMode=audit").build()
        contains(audit.output, "generatedOnClasspath=false")
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"would-apply\"")
        eq(listOf<String>(), generated(plan))

        val optimized = runner(dir, task, REPORT_TASK, "-PreachabilityMode=optimized").build()
        contains(optimized.output, "generatedOnClasspath=true")
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"applied\"")
        eq(
            listOf(
                "META-INF/kmp-graal-native/feature-directives.txt",
                "META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json",
                "META-INF/native-image/kmp-graal-native/generated/reachability-provenance.json",
            ),
            generated(plan),
        )
        contains(
            Files.readString(plan.resolve("generated/META-INF/kmp-graal-native/feature-directives.txt")),
            "expect-method example.plugins.Greeter run ()V",
        )
        eq(TaskOutcome.UP_TO_DATE, runner(dir, task, "-PreachabilityMode=optimized").build().task(task)?.outcome)

        // Switching back must not leave the optimized files behind.
        runner(dir, task).build()
        eq(listOf<String>(), generated(plan))
        contains(
            runner(dir, "help", "-PreachabilityMode=fastest").buildAndFail().output,
            "kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not 'fastest'.",
        )
    }

    /**
     * The plan is what an optimized image is built from, so it must be reused exactly when nothing
     * it reads changed, and never when a contract, a jar of the image or the target JDK did.
     */
    @Throws(IOException::class)
    private fun planIsCachedAndInvalidatedByItsInputs() {
        val cache = root.resolve("plan-cache")
        val first = planProject("plan-a/app", cache)
        val second = planProject("plan-b/app", cache)
        val task = ":" + ReachabilityTasks.PLAN_TASK
        val report = Path.of("build/kmpGraalNative/plan/plan.json")
        val optimized = arrayOf(task, "--build-cache")

        eq(TaskOutcome.SUCCESS, runner(first, *optimized).build().task(task)?.outcome)
        val json = Files.readString(first.resolve(report))
        contains(json, "\"mode\": \"optimized\"")
        contains(json, "\"status\": \"applied\"")
        eq(false, json.contains(root.toString()))
        eq(TaskOutcome.UP_TO_DATE, runner(first, *optimized).build().task(task)?.outcome)
        // Another checkout of the same project: same plan, same generated files, nothing recomputed.
        eq(TaskOutcome.FROM_CACHE, runner(second, *optimized).build().task(task)?.outcome)
        eq(json, Files.readString(second.resolve(report)))
        eq(generated(first.resolve("build/kmpGraalNative/plan")), generated(second.resolve("build/kmpGraalNative/plan")))

        // The command line wins over the build script: back to compatibility without editing it.
        val compatibility = runner(first, task, REPORT_TASK, "--build-cache", "-P" + ReachabilityTasks.MODE_PROPERTY + "=compatibility").build()
        eq(TaskOutcome.SUCCESS, compatibility.task(task)?.outcome)
        contains(compatibility.output, "generatedOnClasspath=false")
        contains(Files.readString(first.resolve(report)), "\"status\": \"ignored\"")
        eq(listOf<String>(), generated(first.resolve("build/kmpGraalNative/plan")))
        eq(TaskOutcome.FROM_CACHE, runner(first, *optimized).build().task(task)?.outcome)

        // A changed contract and a changed jar of the image are different plans.
        val contract = first.resolve("contract.json")
        Files.writeString(contract, Files.readString(contract).replace("\"run\"", "\"stop\""))
        eq(TaskOutcome.SUCCESS, runner(first, *optimized).build().task(task)?.outcome)
        contains(
            Files.readString(first.resolve("build/kmpGraalNative/plan/generated/META-INF/kmp-graal-native/feature-directives.txt")),
            "expect-method example.plugins.Greeter stop ()V",
        )
        Files.writeString(
            first.resolve("src/main/java/example/Plain.java"),
            "package example; public class Plain { public static void main(String[] args) { System.out.println(1); } }\n",
        )
        eq(TaskOutcome.SUCCESS, runner(first, *optimized).build().task(task)?.outcome)
        // So is the target platform: the plan of one OS is never reused for another.
        val buildScript = first.resolve("build.gradle.kts")
        Files.writeString(
            buildScript,
            Files.readString(buildScript) + textBlock(
                """
                tasks.named<dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityPlanTask>("%s") { operatingSystem.set("plan9") }
                """,
            ).format(ReachabilityTasks.PLAN_TASK),
        )
        eq(TaskOutcome.SUCCESS, runner(first, *optimized).build().task(task)?.outcome)
        contains(Files.readString(first.resolve(report)), "\"os\": \"plan9\"")

        // The target JDK decides whether conditions can be emitted. Its feature version, read from
        // GRAALVM_HOME/release, is the input: not the location, and not the JDK that runs Gradle.
        val environment = HashMap<String, String>(System.getenv())
        val metadata = second.resolve("build/kmpGraalNative/plan/generated/META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json")
        environment["GRAALVM_HOME"] = fakeGraalVm("21.0.9").toString()
        runner(second, *optimized).withEnvironment(environment).build()
        contains(Files.readString(second.resolve(report)), "\"java\": 21")
        contains(Files.readString(second.resolve(report)), "typeReached conditions omitted: the target JDK is older than 23")
        eq(false, Files.readString(metadata).contains("typeReached"))
        environment["GRAALVM_HOME"] = fakeGraalVm("24.0.1").toString()
        eq(TaskOutcome.SUCCESS, runner(second, *optimized).withEnvironment(environment).build().task(task)?.outcome)
        contains(Files.readString(second.resolve(report)), "\"java\": 24")
        contains(Files.readString(metadata), "\"typeReached\": \"example.Plain\"")
        eq(TaskOutcome.UP_TO_DATE, runner(second, *optimized).withEnvironment(environment).build().task(task)?.outcome)

        // Without the hosted Feature there is no blanket registration, so nothing may be generated.
        val build = second.resolve("build.gradle.kts")
        Files.writeString(build, Files.readString(build).replace("mainClass.set(\"example.Plain\")", "mainClass.set(\"example.Plain\")\n    composeFeature.set(false)"))
        eq(TaskOutcome.SUCCESS, runner(second, *optimized).build().task(task)?.outcome)
        contains(Files.readString(second.resolve(report)), "the hosted Feature is disabled, so there is no blanket registration to replace")
        eq(listOf<String>(), generated(second.resolve("build/kmpGraalNative/plan")))
    }

    @Throws(IOException::class)
    private fun fakeGraalVm(javaVersion: String): Path {
        val home = Files.createDirectories(root.resolve("graalvm-$javaVersion"))
        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"$javaVersion\"\nGRAALVM_VERSION=\"test\"\n")
        return home
    }

    @Throws(IOException::class)
    private fun planProject(name: String, cache: Path): Path {
        val dir = Files.createDirectories(root.resolve(name))
        Files.writeString(
            dir.resolve("settings.gradle.kts"),
            textBlock(
                """
                pluginManagement { includeBuild("%s") }
                dependencyResolutionManagement { repositories { mavenCentral() } }
                rootProject.name = "app"
                includeBuild("%s/../compose-feature")
                buildCache { local { directory = file("%s") } }
                """,
            ).format(pluginBuildDir(), pluginBuildDir(), cache.toString().replace("\\", "\\\\")),
        )
        Files.writeString(
            dir.resolve("build.gradle.kts"),
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    reachability {
                        mode.set("optimized")
                        bundledProfiles.set(false)
                        contracts.from("contract.json")
                    }
                }
                """,
            ).format(PLUGIN_ID) + REPORT_TASK_CLASSPATH.format(REPORT_TASK, REPORT_PREFIX),
        )
        Files.writeString(
            dir.resolve("contract.json"),
            textBlock(
                """
                {"schema": 1, "profile": "plan-test", "access": "reflection", "replaces": ["example.plugins"],
                 "types": [{"type": "example.plugins.Greeter", "callers": ["example.Plain"], "methods": [{"name": "run", "descriptor": "()V"}]}]}
                """,
            ),
        )
        val sources = Files.createDirectories(dir.resolve("src/main/java/example"))
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n")
        return dir
    }

    private val REPORT_TASK_CLASSPATH = textBlock(
        """
        tasks.register("%s") {
            doLast {
                val binary = (project.extensions.getByName("graalvmNative") as org.graalvm.buildtools.gradle.dsl.GraalVMExtension)
                    .binaries.getByName("main")
                println("%sgeneratedOnClasspath=" + binary.classpath.files.any { it.path.replace('\\', '/').endsWith("kmpGraalNative/plan/generated") })
            }
        }
        """,
    )

    @Throws(IOException::class)
    private fun generated(plan: Path): List<String> {
        val directory = plan.resolve("generated")
        return Files.walk(directory).use { paths ->
            paths.filter { Files.isRegularFile(it) }.map { path -> directory.relativize(path).toString().replace('\\', '/') }.sorted().toList()
        }
    }

    @Throws(IOException::class)
    private fun inventoryProject(name: String, cache: Path): Path {
        val dir = Files.createDirectories(root.resolve(name))
        Files.writeString(
            dir.resolve("settings.gradle.kts"),
            textBlock(
                """
                pluginManagement { includeBuild("%s") }
                dependencyResolutionManagement { repositories { mavenCentral() } }
                rootProject.name = "app"
                buildCache { local { directory = file("%s") } }
                """,
            ).format(pluginBuildDir(), cache.toString().replace("\\", "\\\\")),
        )
        Files.writeString(
            dir.resolve("build.gradle.kts"),
            textBlock(
                """
                plugins { id("%s") }
                kmpGraalNative {
                    mainClass.set("example.Plain")
                    composeFeature.set(false)
                }
                """,
            ).format(PLUGIN_ID),
        )
        val sources = Files.createDirectories(dir.resolve("src/main/java/example"))
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n")
        val metadata = Files.createDirectories(dir.resolve("src/main/resources/META-INF/native-image/example/app"))
        Files.writeString(metadata.resolve("reachability-metadata.json"), "{\"reflection\": [{\"type\": \"example.Plain\"}]}\n")
        return dir
    }

    @Throws(IOException::class)
    private fun fails(name: String, buildScript: String, expectedMessage: String) {
        val dir = project(name, buildScript, false)
        val result = runner(dir, "help").buildAndFail()
        contains(result.output, expectedMessage)
    }

    @Throws(IOException::class)
    private fun build(name: String, buildScript: String, withReport: Boolean): BuildResult {
        val dir = project(name, buildScript, withReport)
        return runner(dir, REPORT_TASK).build()
    }

    @Throws(IOException::class)
    private fun project(name: String, buildScript: String, withReport: Boolean): Path {
        val dir = Files.createDirectories(root.resolve(name))
        Files.writeString(
            dir.resolve("settings.gradle.kts"),
            textBlock(
                """
                pluginManagement { includeBuild("%s") }
                dependencyResolutionManagement { repositories { mavenCentral() } }
                rootProject.name = "%s"
                """,
            ).format(pluginBuildDir(), name),
        )
        Files.writeString(dir.resolve("build.gradle.kts"), buildScript + (if (withReport) REPORT_TASK_SCRIPT else ""))
        return dir
    }

    private fun runner(dir: Path, vararg arguments: String): GradleRunner =
        GradleRunner.create()
            .withProjectDir(dir.toFile())
            .withTestKitDir(testKitDir)
            // The Tooling API rejects --no-daemon; the daemon flag is a system property instead.
            .withArguments(
                listOf(
                    "-Dorg.gradle.daemon=false", "--console=plain",
                    "--gradle-user-home", gradleUserHome.absolutePath,
                ) + arguments,
            )

    /** The plugin build itself, passed by the pluginTest task, so fixtures can includeBuild it without publishing. */
    private fun pluginBuildDir(): String {
        val dir = System.getProperty("kmpGraalNative.pluginBuildDir") ?: throw IllegalStateException("kmpGraalNative.pluginBuildDir is not set")
        return dir.replace("\\", "\\\\")
    }

    @Throws(IOException::class)
    private fun deleteRecursively(path: Path) {
        Files.walk(path).use { paths ->
            for (p in paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p)
            }
        }
    }
}
