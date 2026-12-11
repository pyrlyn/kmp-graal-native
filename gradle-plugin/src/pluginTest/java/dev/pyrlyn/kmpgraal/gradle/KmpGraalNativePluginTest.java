package dev.pyrlyn.kmpgraal.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;

/**
 * main()-style functional checks for the Gradle plugin using Gradle TestKit.
 * Each check creates a throwaway build under build/testkit and inspects the configured
 * dependencies, tasks and Native Image build arguments through a small reporting task.
 */
public final class KmpGraalNativePluginTest {
    private static final String PLUGIN_ID = "dev.pyrlyn.kmp-graal-native";
    private static final String REPORT_TASK = "kmpGraalNativeReport";
    private static final String REPORT_PREFIX = "REPORT ";
    private static final String TESTKIT_DIR_PROPERTY = "kmpGraalNative.testKitDir";
    private static final String GRADLE_USER_HOME_PROPERTY = "kmpGraalNative.gradleUserHome";

    /** Prints the effective plugin wiring after project evaluation. */
    private static final String REPORT_TASK_SCRIPT = """

        tasks.register("%s") {
            doLast {
                val declared = project.configurations.getByName("implementation").dependencies
                    .filterIsInstance<org.gradle.api.artifacts.ExternalModuleDependency>()
                    .map { "${it.group}:${it.name}:${it.version}" } +
                    project.configurations.getByName("compileOnly").dependencies
                    .filterIsInstance<org.gradle.api.artifacts.ExternalModuleDependency>()
                    .map { "compileOnly:${it.group}:${it.name}:${it.version}" }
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
        """.formatted(REPORT_TASK, REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX,
            REPORT_PREFIX, REPORT_PREFIX, REPORT_PREFIX);

    private static int checks;
    private static Path root;
    private static File testKitDir;
    private static File gradleUserHome;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    private static void contains(String haystack, String needle) {
        checks++;
        if (!haystack.contains(needle)) {
            throw new AssertionError("missing <" + needle + "> in:\n" + haystack);
        }
    }

    public static void main(String[] args) throws IOException {
        testKitDir = new File(System.getProperty(TESTKIT_DIR_PROPERTY));
        gradleUserHome = new File(System.getProperty(GRADLE_USER_HOME_PROPERTY));
        root = Files.createTempDirectory(Files.createDirectories(testKitDir.toPath()), "plugin-test");
        try {
            defaultsForPlainJvmLauncher();
            composeDisabledSkipsFeatureLibrary();
            optimizationAndCustomFeatureAreForwarded();
            kmpTargetDependencyIsWired();
            invalidConfigurationsFail();
            inventoryIsUpToDateAndRelocatable();
            planModesControlTheImageClasspath();
            planIsCachedAndInvalidatedByItsInputs();
        } finally {
            deleteRecursively(root);
        }
        System.out.println("KmpGraalNativePlugin: " + checks + " checks passed");
    }

    private static void defaultsForPlainJvmLauncher() throws IOException {
        var result = build("defaults", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
            }
            """.formatted(PLUGIN_ID), true);
        eq(TaskOutcome.SUCCESS, result.task(":" + REPORT_TASK).getOutcome());
        String out = result.getOutput();
        // Sorted, so the compileOnly: entry comes first.
        contains(out, "dependencies=[compileOnly:" + KmpGraalNativePlugin.SDK + ", " + KmpGraalNativePlugin.FEATURE_LIBRARY + "]");
        contains(out, "buildArgs=[--features=dev.pyrlyn.kmpgraal.ComposeNativeImageFeature, --no-fallback]");
        contains(out, "mainClass=example.Plain");
        contains(out, "imageName=defaults");
        contains(out, "composeFeature=true");
        contains(out, "nativeCompile=true");
        contains(out, "run=true");
    }

    private static void composeDisabledSkipsFeatureLibrary() throws IOException {
        var result = build("plain", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                imageName.set("plain-example")
                composeFeature.set(false)
            }
            """.formatted(PLUGIN_ID), true);
        String out = result.getOutput();
        contains(out, "dependencies=[]");
        contains(out, "buildArgs=[--no-fallback]");
        contains(out, "imageName=plain-example");
        contains(out, "composeFeature=false");
    }

    private static void optimizationAndCustomFeatureAreForwarded() throws IOException {
        var result = build("optimized", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.App")
                optimization.set("1")
                featureClass.set("example.AppFeature")
            }
            """.formatted(PLUGIN_ID), true);
        contains(result.getOutput(), "buildArgs=[--features=example.AppFeature, -O1, --no-fallback]");
    }

    private static void kmpTargetDependencyIsWired() throws IOException {
        Path dir = Files.createDirectories(root.resolve("kmp"));
        Files.writeString(dir.resolve("settings.gradle.kts"), """
            pluginManagement { includeBuild("%s") }
            rootProject.name = "kmp"
            include(":shared", ":launcher")
            """.formatted(pluginBuildDir()));
        Files.createDirectories(dir.resolve("shared"));
        // Stand-in for a KMP module: only the consumable "<target>RuntimeElements" variant matters here,
        // so the fixture needs no Kotlin plugin download.
        Files.writeString(dir.resolve("shared/build.gradle.kts"), """
            configurations.consumable("desktopEngineRuntimeElements")
            """);
        Files.createDirectories(dir.resolve("launcher"));
        Files.writeString(dir.resolve("launcher/build.gradle.kts"), """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.MainKt")
                targetProject.set(":shared")
                jvmTarget.set("desktopEngine")
            }
            """.formatted(PLUGIN_ID) + """

            tasks.register("%s") {
                doLast {
                    val projects = project.configurations.getByName("implementation").dependencies
                        .filterIsInstance<org.gradle.api.artifacts.ProjectDependency>()
                        .map { it.path + "@" + it.targetConfiguration }
                    println("%stargetProjects=" + projects)
                }
            }
            """.formatted(REPORT_TASK, REPORT_PREFIX));
        var result = runner(dir, ":launcher:" + REPORT_TASK).build();
        contains(result.getOutput(), "targetProjects=[:shared@desktopEngineRuntimeElements]");
    }

    private static void invalidConfigurationsFail() throws IOException {
        fails("missing-main", """
            plugins { id("%s") }
            """.formatted(PLUGIN_ID), "kmpGraalNative.mainClass must be a JVM binary class name.");
        fails("bad-optimization", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                optimization.set("9")
            }
            """.formatted(PLUGIN_ID), "kmpGraalNative.optimization must be default or 0");
        fails("half-target", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                jvmTarget.set("desktopEngine")
            }
            """.formatted(PLUGIN_ID), "Set both kmpGraalNative.targetProject and jvmTarget, or neither.");
        fails("custom-feature-without-compose", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                composeFeature.set(false)
                featureClass.set("example.AppFeature")
            }
            """.formatted(PLUGIN_ID), "A custom kmpGraalNative.featureClass requires composeFeature=true.");
        fails("conflicting-main", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
            }
            application { mainClass.set("example.WrongMain") }
            """.formatted(PLUGIN_ID), "application.mainClass conflicts with kmpGraalNative.mainClass.");
        fails("conflicting-build-args", """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
            }
            graalvmNative {
                binaries.named("main") { buildArgs.add("-O2") }
            }
            """.formatted(PLUGIN_ID), "Configure Feature/optimization/executable settings through kmpGraalNative");
    }

    /**
     * The inventory is a build-cache entry shared between checkouts, so the same project in another
     * directory must hit the cache and the report must not contain either location.
     */
    private static void inventoryIsUpToDateAndRelocatable() throws IOException {
        Path cache = root.resolve("inventory-cache");
        Path first = inventoryProject("inventory-a/app", cache);
        Path second = inventoryProject("inventory-b/app", cache);
        String task = ":" + ReachabilityTasks.INVENTORY_TASK;
        Path report = Path.of("build/kmpGraalNative/inventory/inventory.json");

        eq(TaskOutcome.SUCCESS, runner(first, task, "--build-cache").build().task(task).getOutcome());
        String json = Files.readString(first.resolve(report));
        contains(json, "\"kind\": \"reflection.type\", \"type\": \"example.Plain\"");
        contains(json, "\"owner\": \"application\"");
        contains(json, "\"feature\": \"disabled\"");
        eq(false, json.contains(root.toString()));
        eq(TaskOutcome.UP_TO_DATE, runner(first, task, "--build-cache").build().task(task).getOutcome());

        eq(TaskOutcome.FROM_CACHE, runner(second, task, "--build-cache").build().task(task).getOutcome());
        eq(json, Files.readString(second.resolve(report)));

        // A Feature report is an input: supplying one must rebuild the inventory, not reuse the old one.
        Files.writeString(first.resolve("feature-report.json"), "{\"schema\": 1, \"classes\": [], \"resources\": [], \"unresolved\": []}");
        eq(TaskOutcome.SUCCESS, runner(first, task, "--build-cache",
            "-P" + ReachabilityTasks.FEATURE_REPORT_PROPERTY + "=feature-report.json").build().task(task).getOutcome());
    }

    /**
     * Only optimized mode may touch the image build: the other modes must leave the binary's
     * classpath alone and generate nothing.
     */
    private static void planModesControlTheImageClasspath() throws IOException {
        Path dir = Files.createDirectories(root.resolve("plan"));
        Files.writeString(dir.resolve("settings.gradle.kts"), """
            pluginManagement { includeBuild("%s") }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = "plan"
            includeBuild("%s/../compose-feature")
            """.formatted(pluginBuildDir(), pluginBuildDir()));
        Files.writeString(dir.resolve("build.gradle.kts"), """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                reachability {
                    mode.set(providers.gradleProperty("reachabilityMode").orElse("compatibility"))
                    contracts.from("contract.json")
                }
            }
            """.formatted(PLUGIN_ID) + REPORT_TASK_CLASSPATH.formatted(REPORT_TASK, REPORT_PREFIX));
        Files.writeString(dir.resolve("contract.json"), """
            {"schema": 1, "profile": "plan-test", "access": "reflection", "replaces": ["example.plugins"],
             "types": [{"type": "example.plugins.Greeter", "methods": [{"name": "run", "descriptor": "()V"}]}]}
            """);
        Path sources = Files.createDirectories(dir.resolve("src/main/java/example"));
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n");
        String task = ":" + ReachabilityTasks.PLAN_TASK;
        Path plan = dir.resolve("build/kmpGraalNative/plan");

        // Without a setting the mode is compatibility.
        var compatibility = runner(dir, task, REPORT_TASK).build();
        eq(TaskOutcome.SUCCESS, compatibility.task(task).getOutcome());
        contains(compatibility.getOutput(), "generatedOnClasspath=false");
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"ignored\"");
        eq(List.of(), generated(plan));

        var audit = runner(dir, task, REPORT_TASK, "-PreachabilityMode=audit").build();
        contains(audit.getOutput(), "generatedOnClasspath=false");
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"would-apply\"");
        eq(List.of(), generated(plan));

        var optimized = runner(dir, task, REPORT_TASK, "-PreachabilityMode=optimized").build();
        contains(optimized.getOutput(), "generatedOnClasspath=true");
        contains(Files.readString(plan.resolve("plan.json")), "\"status\": \"applied\"");
        eq(List.of("META-INF/kmp-graal-native/feature-directives.txt",
            "META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json",
            "META-INF/native-image/kmp-graal-native/generated/reachability-provenance.json"), generated(plan));
        contains(Files.readString(plan.resolve("generated/META-INF/kmp-graal-native/feature-directives.txt")),
            "expect-method example.plugins.Greeter run ()V");
        eq(TaskOutcome.UP_TO_DATE, runner(dir, task, "-PreachabilityMode=optimized").build().task(task).getOutcome());

        // Switching back must not leave the optimized files behind.
        runner(dir, task).build();
        eq(List.of(), generated(plan));
        contains(runner(dir, "help", "-PreachabilityMode=fastest").buildAndFail().getOutput(),
            "kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not 'fastest'.");
    }

    /**
     * The plan is what an optimized image is built from, so it must be reused exactly when nothing
     * it reads changed, and never when a contract, a jar of the image or the target JDK did.
     */
    private static void planIsCachedAndInvalidatedByItsInputs() throws IOException {
        Path cache = root.resolve("plan-cache");
        Path first = planProject("plan-a/app", cache);
        Path second = planProject("plan-b/app", cache);
        String task = ":" + ReachabilityTasks.PLAN_TASK;
        Path report = Path.of("build/kmpGraalNative/plan/plan.json");
        String[] optimized = {task, "--build-cache"};

        eq(TaskOutcome.SUCCESS, runner(first, optimized).build().task(task).getOutcome());
        String json = Files.readString(first.resolve(report));
        contains(json, "\"mode\": \"optimized\"");
        contains(json, "\"status\": \"applied\"");
        eq(false, json.contains(root.toString()));
        eq(TaskOutcome.UP_TO_DATE, runner(first, optimized).build().task(task).getOutcome());
        // Another checkout of the same project: same plan, same generated files, nothing recomputed.
        eq(TaskOutcome.FROM_CACHE, runner(second, optimized).build().task(task).getOutcome());
        eq(json, Files.readString(second.resolve(report)));
        eq(generated(first.resolve("build/kmpGraalNative/plan")), generated(second.resolve("build/kmpGraalNative/plan")));

        // The command line wins over the build script: back to compatibility without editing it.
        var compatibility = runner(first, task, REPORT_TASK, "--build-cache", "-P" + ReachabilityTasks.MODE_PROPERTY + "=compatibility").build();
        eq(TaskOutcome.SUCCESS, compatibility.task(task).getOutcome());
        contains(compatibility.getOutput(), "generatedOnClasspath=false");
        contains(Files.readString(first.resolve(report)), "\"status\": \"ignored\"");
        eq(List.of(), generated(first.resolve("build/kmpGraalNative/plan")));
        eq(TaskOutcome.FROM_CACHE, runner(first, optimized).build().task(task).getOutcome());

        // A changed contract and a changed jar of the image are different plans.
        Path contract = first.resolve("contract.json");
        Files.writeString(contract, Files.readString(contract).replace("\"run\"", "\"stop\""));
        eq(TaskOutcome.SUCCESS, runner(first, optimized).build().task(task).getOutcome());
        contains(Files.readString(first.resolve("build/kmpGraalNative/plan/generated/META-INF/kmp-graal-native/feature-directives.txt")),
            "expect-method example.plugins.Greeter stop ()V");
        Files.writeString(first.resolve("src/main/java/example/Plain.java"),
            "package example; public class Plain { public static void main(String[] args) { System.out.println(1); } }\n");
        eq(TaskOutcome.SUCCESS, runner(first, optimized).build().task(task).getOutcome());
        // So is the target platform: the plan of one OS is never reused for another.
        Path buildScript = first.resolve("build.gradle.kts");
        Files.writeString(buildScript, Files.readString(buildScript) + """
            tasks.named<dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityPlanTask>("%s") { operatingSystem.set("plan9") }
            """.formatted(ReachabilityTasks.PLAN_TASK));
        eq(TaskOutcome.SUCCESS, runner(first, optimized).build().task(task).getOutcome());
        contains(Files.readString(first.resolve(report)), "\"os\": \"plan9\"");

        // The target JDK decides whether conditions can be emitted. Its feature version, read from
        // GRAALVM_HOME/release, is the input: not the location, and not the JDK that runs Gradle.
        var environment = new java.util.HashMap<>(System.getenv());
        Path metadata = second.resolve("build/kmpGraalNative/plan/generated/META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json");
        environment.put("GRAALVM_HOME", fakeGraalVm("21.0.9").toString());
        runner(second, optimized).withEnvironment(environment).build();
        contains(Files.readString(second.resolve(report)), "\"java\": 21");
        contains(Files.readString(second.resolve(report)), "typeReached conditions omitted: the target JDK is older than 23");
        eq(false, Files.readString(metadata).contains("typeReached"));
        environment.put("GRAALVM_HOME", fakeGraalVm("24.0.1").toString());
        eq(TaskOutcome.SUCCESS, runner(second, optimized).withEnvironment(environment).build().task(task).getOutcome());
        contains(Files.readString(second.resolve(report)), "\"java\": 24");
        contains(Files.readString(metadata), "\"typeReached\": \"example.Plain\"");
        eq(TaskOutcome.UP_TO_DATE, runner(second, optimized).withEnvironment(environment).build().task(task).getOutcome());

        // Without the hosted Feature there is no blanket registration, so nothing may be generated.
        Path build = second.resolve("build.gradle.kts");
        Files.writeString(build, Files.readString(build).replace("mainClass.set(\"example.Plain\")", "mainClass.set(\"example.Plain\")\n    composeFeature.set(false)"));
        eq(TaskOutcome.SUCCESS, runner(second, optimized).build().task(task).getOutcome());
        contains(Files.readString(second.resolve(report)), "the hosted Feature is disabled, so there is no blanket registration to replace");
        eq(List.of(), generated(second.resolve("build/kmpGraalNative/plan")));
    }

    private static Path fakeGraalVm(String javaVersion) throws IOException {
        Path home = Files.createDirectories(root.resolve("graalvm-" + javaVersion));
        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"" + javaVersion + "\"\nGRAALVM_VERSION=\"test\"\n");
        return home;
    }

    private static Path planProject(String name, Path cache) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name));
        Files.writeString(dir.resolve("settings.gradle.kts"), """
            pluginManagement { includeBuild("%s") }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = "app"
            includeBuild("%s/../compose-feature")
            buildCache { local { directory = file("%s") } }
            """.formatted(pluginBuildDir(), pluginBuildDir(), cache.toString().replace("\\", "\\\\")));
        Files.writeString(dir.resolve("build.gradle.kts"), """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                reachability {
                    mode.set("optimized")
                    bundledProfiles.set(false)
                    contracts.from("contract.json")
                }
            }
            """.formatted(PLUGIN_ID) + REPORT_TASK_CLASSPATH.formatted(REPORT_TASK, REPORT_PREFIX));
        Files.writeString(dir.resolve("contract.json"), """
            {"schema": 1, "profile": "plan-test", "access": "reflection", "replaces": ["example.plugins"],
             "types": [{"type": "example.plugins.Greeter", "callers": ["example.Plain"], "methods": [{"name": "run", "descriptor": "()V"}]}]}
            """);
        Path sources = Files.createDirectories(dir.resolve("src/main/java/example"));
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n");
        return dir;
    }

    private static final String REPORT_TASK_CLASSPATH = """
        tasks.register("%s") {
            doLast {
                val binary = (project.extensions.getByName("graalvmNative") as org.graalvm.buildtools.gradle.dsl.GraalVMExtension)
                    .binaries.getByName("main")
                println("%sgeneratedOnClasspath=" + binary.classpath.files.any { it.path.replace('\\\\', '/').endsWith("kmpGraalNative/plan/generated") })
            }
        }
        """;

    private static List<String> generated(Path plan) throws IOException {
        Path directory = plan.resolve("generated");
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile).map(path -> directory.relativize(path).toString().replace('\\', '/')).sorted().toList();
        }
    }

    private static Path inventoryProject(String name, Path cache) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name));
        Files.writeString(dir.resolve("settings.gradle.kts"), """
            pluginManagement { includeBuild("%s") }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = "app"
            buildCache { local { directory = file("%s") } }
            """.formatted(pluginBuildDir(), cache.toString().replace("\\", "\\\\")));
        Files.writeString(dir.resolve("build.gradle.kts"), """
            plugins { id("%s") }
            kmpGraalNative {
                mainClass.set("example.Plain")
                composeFeature.set(false)
            }
            """.formatted(PLUGIN_ID));
        Path sources = Files.createDirectories(dir.resolve("src/main/java/example"));
        Files.writeString(sources.resolve("Plain.java"), "package example; public class Plain { public static void main(String[] args) {} }\n");
        Path metadata = Files.createDirectories(dir.resolve("src/main/resources/META-INF/native-image/example/app"));
        Files.writeString(metadata.resolve("reachability-metadata.json"), "{\"reflection\": [{\"type\": \"example.Plain\"}]}\n");
        return dir;
    }

    private static void fails(String name, String buildScript, String expectedMessage) throws IOException {
        Path dir = project(name, buildScript, false);
        var result = runner(dir, "help").buildAndFail();
        contains(result.getOutput(), expectedMessage);
    }

    private static BuildResult build(String name, String buildScript, boolean withReport) throws IOException {
        Path dir = project(name, buildScript, withReport);
        return runner(dir, REPORT_TASK).build();
    }

    private static Path project(String name, String buildScript, boolean withReport) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name));
        Files.writeString(dir.resolve("settings.gradle.kts"), """
            pluginManagement { includeBuild("%s") }
            dependencyResolutionManagement { repositories { mavenCentral() } }
            rootProject.name = "%s"
            """.formatted(pluginBuildDir(), name));
        Files.writeString(dir.resolve("build.gradle.kts"), buildScript + (withReport ? REPORT_TASK_SCRIPT : ""));
        return dir;
    }

    private static GradleRunner runner(Path dir, String... arguments) {
        return GradleRunner.create()
            .withProjectDir(dir.toFile())
            .withTestKitDir(testKitDir)
            // The Tooling API rejects --no-daemon; the daemon flag is a system property instead.
            .withArguments(Stream.concat(Stream.of("-Dorg.gradle.daemon=false", "--console=plain",
                "--gradle-user-home", gradleUserHome.getAbsolutePath()), Stream.of(arguments)).toList());
    }

    /** The plugin build itself, passed by the pluginTest task, so fixtures can includeBuild it without publishing. */
    private static String pluginBuildDir() {
        String dir = System.getProperty("kmpGraalNative.pluginBuildDir");
        if (dir == null) throw new IllegalStateException("kmpGraalNative.pluginBuildDir is not set");
        return dir.replace("\\", "\\\\");
    }

    private static void deleteRecursively(Path path) throws IOException {
        try (Stream<Path> paths = Files.walk(path)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
