package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;
import java.util.Properties;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension;

/**
 * Registers the reachability tasks for one Native Build Tools binary. The convention plugin uses
 * it, and a build that configures Native Build Tools directly can call it too, so both describe
 * their image with the same inventory.
 */
public final class ReachabilityTasks {
    public static final String INVENTORY_TASK = "kmpGraalNativeInventory";
    /** Gradle property: registration report written by the hosted Feature in an image build. */
    public static final String FEATURE_REPORT_PROPERTY = "kmpGraalNative.featureReport";
    /** Gradle property: Native Image build-output JSON of the same image build. */
    public static final String BUILD_OUTPUT_PROPERTY = "kmpGraalNative.buildOutput";
    public static final String PLAN_TASK = "kmpGraalNativePlan";
    /** Gradle property: inventory JSON the plan uses to list the rules it replaces. */
    public static final String INVENTORY_PROPERTY = "kmpGraalNative.inventory";
    /**
     * Gradle property that overrides {@code reachability.mode} of the build script, so any build can
     * be returned to compatibility, or audited, from the command line without editing it.
     */
    public static final String MODE_PROPERTY = "kmpGraalNative.reachability.mode";

    private static final String GROUP = "kmp graal native";
    private static final String UNKNOWN = Inventory.UNKNOWN;

    private ReachabilityTasks() {}

    /**
     * @param binaryName     Native Build Tools binary, normally {@code main}
     * @param featureEnabled whether the hosted Compose Feature is part of that image build
     */
    public static TaskProvider<ReachabilityInventoryTask> registerInventory(
        Project project, String binaryName, Provider<Boolean> featureEnabled
    ) {
        var graal = project.getExtensions().getByType(GraalVMExtension.class);
        var binary = graal.getBinaries().named(binaryName);
        var providers = project.getProviders();
        var layout = project.getLayout();
        // Absent means UNKNOWN, never the JDK that happens to run Gradle.
        Provider<Properties> release = release(project);
        return project.getTasks().register(INVENTORY_TASK, ReachabilityInventoryTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Reports classpath entries and every Native Image registration rule with its origin.");
            task.getImageClasspath().from(binary.map(options -> options.getClasspath()));
            task.getClasspathOrder().set(providers.provider(() ->
                binary.get().getClasspath().getFiles().stream().map(File::getName).toList()));
            var configuration = project.getConfigurations().findByName("nativeImageClasspath") != null
                ? project.getConfigurations().getByName("nativeImageClasspath")
                : project.getConfigurations().getByName("runtimeClasspath");
            task.getCoordinates().addAll(configuration.getIncoming().getArtifacts().getResolvedArtifacts().map(artifacts ->
                artifacts.stream().map(artifact -> artifact.getFile().getName() + "="
                    + artifact.getId().getComponentIdentifier().getDisplayName()).toList()));
            if (project.getTasks().getNames().contains("jar")) {
                task.getCoordinates().add(project.getTasks().named("jar", Jar.class)
                    .flatMap(Jar::getArchiveFileName).map(name -> name + "=project '" + project.getPath() + "'"));
            }
            task.getConfigurationDirectories().from(binary.map(options -> options.getConfigurationFileDirectories()));
            task.getJavaRelease().set(release.map(properties -> javaFeatureVersion(properties.getProperty("JAVA_VERSION"))));
            task.getTarget().put("os", operatingSystem(System.getProperty("os.name")));
            task.getTarget().put("arch", architecture(System.getProperty("os.arch")));
            task.getTarget().put("binary", binaryName);
            task.getTarget().put("graalvm", release.map(properties -> unquote(properties.getProperty("GRAALVM_VERSION"))).orElse(UNKNOWN));
            task.getTarget().put("java", release.map(properties -> unquote(properties.getProperty("JAVA_VERSION"))).orElse(UNKNOWN));
            task.getFeatureEnabled().set(featureEnabled);
            task.getFeatureReport().set(providers.gradleProperty(FEATURE_REPORT_PROPERTY).map(path -> layout.getProjectDirectory().file(path)));
            task.getBuildOutput().set(providers.gradleProperty(BUILD_OUTPUT_PROPERTY).map(path -> layout.getProjectDirectory().file(path)));
            task.getRootDirectory().set(project.getRootDir());
            task.getGradleUserHome().set(project.getGradle().getGradleUserHomeDir());
            task.getJsonFile().set(layout.getBuildDirectory().file("kmpGraalNative/inventory/inventory.json"));
            task.getMarkdownFile().set(layout.getBuildDirectory().file("kmpGraalNative/inventory/inventory.md"));
        });
    }

    /**
     * Registers the plan task. In optimized mode its generated directory joins the image classpath,
     * which is decided once the build script has been evaluated; in the other modes the binary is
     * left untouched.
     */
    public static TaskProvider<ReachabilityPlanTask> registerPlan(
        Project project, String binaryName, Provider<Boolean> featureEnabled, ReachabilityExtension settings
    ) {
        settings.getMode().convention(RegistrationPlan.Mode.COMPATIBILITY.id);
        settings.getBundledProfiles().convention(true);
        settings.getFailOnMismatch().convention(false);
        var graal = project.getExtensions().getByType(GraalVMExtension.class);
        var binary = graal.getBinaries().named(binaryName);
        var providers = project.getProviders();
        var layout = project.getLayout();
        Provider<Properties> release = release(project);
        Provider<String> mode = providers.gradleProperty(MODE_PROPERTY).orElse(settings.getMode());
        var plan = project.getTasks().register(PLAN_TASK, ReachabilityPlanTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Plans which Native Image registrations exact contracts replace, and generates them in optimized mode.");
            // Declared dependencies, not the binary's classpath: that one contains this task's own output.
            var configuration = project.getConfigurations().findByName("nativeImageClasspath") != null
                ? project.getConfigurations().getByName("nativeImageClasspath")
                : project.getConfigurations().getByName("runtimeClasspath");
            task.getImageClasspath().from(configuration);
            if (project.getTasks().getNames().contains("jar")) task.getImageClasspath().from(project.getTasks().named("jar"));
            task.getContracts().from(settings.getContracts());
            task.getBundledProfiles().set(settings.getBundledProfiles());
            task.getMode().set(mode);
            task.getFailOnMismatch().set(settings.getFailOnMismatch());
            task.getFeatureEnabled().set(featureEnabled);
            task.getOperatingSystem().set(operatingSystem(System.getProperty("os.name")));
            task.getArchitecture().set(architecture(System.getProperty("os.arch")));
            task.getJavaRelease().set(release.map(properties -> javaFeatureVersion(properties.getProperty("JAVA_VERSION"))));
            task.getInventory().set(providers.gradleProperty(INVENTORY_PROPERTY).map(path -> layout.getProjectDirectory().file(path)));
            task.getJsonFile().set(layout.getBuildDirectory().file("kmpGraalNative/plan/plan.json"));
            task.getMarkdownFile().set(layout.getBuildDirectory().file("kmpGraalNative/plan/plan.md"));
            task.getGeneratedDirectory().set(layout.getBuildDirectory().dir("kmpGraalNative/plan/generated"));
        });
        project.afterEvaluate(ignored -> {
            var selected = RegistrationPlan.Mode.parse(mode.get());
            if (selected == null) {
                throw new GradleException("kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not '" + mode.get() + "'.");
            }
            if (selected == RegistrationPlan.Mode.OPTIMIZED) {
                binary.configure(options -> options.classpath(plan.flatMap(ReachabilityPlanTask::getGeneratedDirectory)));
            }
        });
        return plan;
    }

    /** GRAALVM_HOME/release names the toolchain without running it; absent means unknown. */
    private static Provider<Properties> release(Project project) {
        var providers = project.getProviders();
        return providers.environmentVariable("GRAALVM_HOME")
            .flatMap(home -> providers.fileContents(project.getLayout().file(providers.provider(() -> new File(home, "release")))).getAsText())
            .map(ReachabilityTasks::properties);
    }

    private static Properties properties(String text) {
        var properties = new Properties();
        try {
            properties.load(new StringReader(text));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return properties;
    }

    private static String unquote(String value) {
        if (value == null) return UNKNOWN;
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }

    /** "25.0.4.1.1" → 25. Null (unknown) rather than a guess when the release file is unusual. */
    static Integer javaFeatureVersion(String javaVersion) {
        String version = unquote(javaVersion);
        int end = 0;
        while (end < version.length() && Character.isDigit(version.charAt(end))) end++;
        return end == 0 ? null : Integer.valueOf(version.substring(0, end));
    }

    static String operatingSystem(String name) {
        String os = name.toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "macos";
        if (os.contains("win")) return "windows";
        if (os.contains("linux")) return "linux";
        return os;
    }

    static String architecture(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "aarch64", "arm64" -> "arm64";
            case "x86_64", "amd64" -> "x64";
            default -> name.toLowerCase(Locale.ROOT);
        };
    }
}
