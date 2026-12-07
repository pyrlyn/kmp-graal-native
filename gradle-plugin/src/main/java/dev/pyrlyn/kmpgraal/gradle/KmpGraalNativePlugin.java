package dev.pyrlyn.kmpgraal.gradle;

import java.util.List;
import java.util.Map;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.ExtensionAware;
import org.gradle.api.plugins.JavaApplication;
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension;

import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityExtension;
import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks;

/** Wires a separate JVM launcher (or Java application) to Native Build Tools. */
public final class KmpGraalNativePlugin implements Plugin<Project> {
    private static final String FEATURE = "dev.pyrlyn.kmpgraal.ComposeNativeImageFeature";
    public static final String FEATURE_LIBRARY = LibraryCoordinates.FEATURE_LIBRARY;
    public static final String SDK = LibraryCoordinates.SDK;

    @Override
    public void apply(Project project) {
        // Applying Java/application in a KMP module conflicts with KMP's own JVM compilation model.
        if (project.getPluginManager().hasPlugin("org.jetbrains.kotlin.multiplatform")) failKmp();
        project.getPluginManager().withPlugin("org.jetbrains.kotlin.multiplatform", ignored -> failKmp());
        project.getPluginManager().apply("application");
        project.getPluginManager().apply("org.graalvm.buildtools.native");

        var settings = project.getExtensions().create("kmpGraalNative", KmpGraalNativeExtension.class);
        settings.getImageName().convention(project.getName());
        settings.getOptimization().convention("default");
        settings.getComposeFeature().convention(true);
        settings.getFeatureClass().convention(FEATURE);
        settings.getProfile().convention(NativeImageReleaseProfile.PROFILE_DEFAULT);
        settings.getReleaseSmokeTimeoutSeconds().convention(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS);
        settings.getExpectedGraalVmVersion().convention(NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION);

        var application = project.getExtensions().getByType(JavaApplication.class);
        application.getMainClass().convention(settings.getMainClass());

        var graal = project.getExtensions().getByType(GraalVMExtension.class);
        // Require an installed/pinned GraalVM; the plugin does not provision a toolchain.
        graal.getToolchainDetection().set(false);
        graal.getTestSupport().convention(false);
        var binary = graal.getBinaries().named("main");
        binary.configure(options -> {
            options.getMainClass().convention(settings.getMainClass());
            options.getImageName().convention(settings.getImageName());
            options.getFallback().set(false);
            options.getSharedLibrary().set(false);
        });

        ReachabilityTasks.registerInventory(project, "main", settings.getComposeFeature());
        // A nested extension keeps the reachability settings out of the stable top-level API surface.
        var reachability = ((ExtensionAware) settings).getExtensions().create(ReachabilityExtension.NAME, ReachabilityExtension.class);
        ReachabilityTasks.registerPlan(project, "main", settings.getComposeFeature(), reachability);

        project.afterEvaluate(ignored -> {
            var main = settings.getMainClass().getOrNull();
            if (main == null || !main.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")) {
                throw new GradleException("kmpGraalNative.mainClass must be a JVM binary class name.");
            }
            var image = settings.getImageName().get();
            if (!image.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
                throw new GradleException("kmpGraalNative.imageName must be a single filename.");
            }
            var opt = settings.getOptimization().get();
            if (!List.of("default", "0", "1", "2", "3").contains(opt)) {
                throw new GradleException("kmpGraalNative.optimization must be default or 0–3.");
            }
            var profile = project.getProviders()
                .gradleProperty(NativeImageReleaseProfile.PROFILE_PROPERTY)
                .orElse(settings.getProfile())
                .get();
            if (!NativeImageReleaseProfile.isKnownProfile(profile)) {
                throw new GradleException("kmpGraalNative.profile must be default or release.");
            }
            boolean release = NativeImageReleaseProfile.isRelease(profile);
            var targetProject = settings.getTargetProject().getOrNull();
            var target = settings.getJvmTarget().getOrNull();
            if ((targetProject == null) != (target == null)) {
                throw new GradleException("Set both kmpGraalNative.targetProject and jvmTarget, or neither.");
            }
            if (target != null) {
                if (!targetProject.startsWith(":") || targetProject.equals(project.getPath()) ||
                    !target.matches("[A-Za-z][A-Za-z0-9_]*")) {
                    throw new GradleException("Select a distinct KMP project path and exact JVM target name.");
                }
                // Explicit existing consumable JVM runtime variant, not the KMP metadata/root variant.
                var dependency = project.getDependencies().project(Map.of(
                    "path", targetProject, "configuration", target + "RuntimeElements"));
                project.getDependencies().add("implementation", dependency);
            }

            boolean compose = settings.getComposeFeature().get();
            String feature = settings.getFeatureClass().get();
            if (compose && !feature.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")) {
                throw new GradleException("kmpGraalNative.featureClass must be a JVM binary class name.");
            }
            if (!compose && !FEATURE.equals(feature)) {
                throw new GradleException("A custom kmpGraalNative.featureClass requires composeFeature=true.");
            }
            if (compose) {
                project.getDependencies().add("implementation", FEATURE_LIBRARY);
                project.getDependencies().add("compileOnly", SDK);
            }

            // Validate rather than silently choosing one of two separately configured entry points.
            if (!main.equals(application.getMainClass().get())) {
                throw new GradleException("application.mainClass conflicts with kmpGraalNative.mainClass.");
            }
            if (graal.getToolchainDetection().get()) {
                throw new GradleException("Use a preinstalled GraalVM (GRAALVM_HOME); automatic toolchain detection is disabled.");
            }
            binary.configure(options -> {
                if (options.getFallback().get() || options.getSharedLibrary().get()) {
                    throw new GradleException("The kmpGraalNative integration builds a no-fallback executable only.");
                }
                if (!main.equals(options.getMainClass().get()) || !image.equals(options.getImageName().get())) {
                    throw new GradleException("graalvmNative mainClass/imageName conflict with kmpGraalNative.");
                }
                for (String arg : options.getBuildArgs().get()) {
                    if (arg.startsWith("--features=") || arg.equals("--features") ||
                        arg.matches("-O.*") || arg.equals("--fallback") || arg.equals("--shared")) {
                        throw new GradleException("Configure Feature/optimization/executable settings through kmpGraalNative, not conflicting buildArgs: " + arg);
                    }
                }
                if (compose) options.getBuildArgs().add("--features=" + feature);
                if (release) {
                    // Release uses -Os and the safe size flags, and ignores optimization.
                    var json = project.getLayout().getBuildDirectory()
                        .file("native/nativeCompile/" + NativeImageReleaseProfile.BUILD_OUTPUT_JSON_FILE_NAME)
                        .get().getAsFile().getAbsolutePath();
                    options.getBuildArgs().addAll(NativeImageReleaseProfile.sizeBuildArguments(json));
                } else if (!"default".equals(opt)) {
                    options.getBuildArgs().add("-O" + opt);
                }
                options.getBuildArgs().add("--no-fallback");
            });

            if (release) {
                var imageFileName = imageFileNameForHost(image);
                var verify = project.getTasks().register(
                    NativeImageReleaseProfile.VERIFY_TASK_NAME, VerifyNativeReleaseImage.class, task -> {
                        task.getImageFile().set(
                            project.getLayout().getBuildDirectory().file("native/nativeCompile/" + imageFileName));
                        task.getExpectedFormat().set(
                            NativeImageBinaryFormats.expectedFormatForHost(System.getProperty("os.name")));
                        task.getPinnedGraalVmCeVersion().set(settings.getExpectedGraalVmVersion());
                        task.getSmokeArguments().set(settings.getReleaseSmokeArguments());
                        task.getSmokeTimeoutSeconds().set(settings.getReleaseSmokeTimeoutSeconds());
                        task.getGraalVmHome().set(project.getProviders().environmentVariable("GRAALVM_HOME"));
                        task.dependsOn("nativeCompile");
                    });
                project.getTasks().named("nativeCompile").configure(task -> task.finalizedBy(verify));
            }
        });
    }

    private static void failKmp() {
        throw new GradleException("Apply dev.pyrlyn.kmp-graal-native in a separate JVM launcher module, then select the KMP JVM target explicitly.");
    }

    static String imageFileNameForHost(String imageName) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        return os.contains("windows") ? imageName + ".exe" : imageName;
    }
}
