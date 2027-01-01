package dev.pyrlyn.kmpgraal;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Hosted Feature for classpath-based Compose Desktop / Skiko apps. */
public class ComposeNativeImageFeature implements Feature {
    private final RegistrationPolicy policy;

    public ComposeNativeImageFeature() {
        this(RegistrationPolicy.defaults());
    }

    /** Subclass in the application and pass its explicit registration policy. */
    protected ComposeNativeImageFeature(RegistrationPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public String getDescription() {
        return "Compose Desktop and Skiko/Skia reachability registration";
    }

    @Override
    public final void beforeAnalysis(BeforeAnalysisAccess access) {
        ClasspathJarScanner.requireUnnamedModule(ComposeNativeImageFeature.class);
        ClasspathJarScanner.requireClasspath(access::findClassByName);
        boolean compose = access.findClassByName("androidx.compose.runtime.Composable") != null;
        var report = new RegistrationReport(getClass().getName(), compose, policy);
        // JNI lookups of AWT native code that no Skiko contract lists.
        RegistrationPolicy.registerAwtJni(access::findClassByName, type -> RuntimeJNIAccess.register(type),
            method -> RuntimeJNIAccess.register(method));
        var directiveProblems = new ArrayList<String>();
        var directives = FeatureDirectives.load(access.getApplicationClassLoader(), access.getApplicationClassPath(),
            access::findClassByName, imagePlatform(), directiveProblems);
        for (String problem : directiveProblems) System.err.println("[ComposeNativeImageFeature] directives ignored: " + problem);
        report.addDirectiveProblems(directiveProblems);
        var selection = ClasspathJarScanner.scan(access.getApplicationClassPath(), policy, compose);
        for (String name : ClasspathJarScanner.unmatchedPackages(selection, policy)) {
            System.err.println("[ComposeNativeImageFeature] application package " + name
                + " has no class on the classpath; named modules on the module path are not supported");
        }
        for (var selected : selection) {
            if (selected.kind() == ClasspathJarScanner.Kind.RESOURCE) directives.requireListed(selected.jarName(), selected.name());
        }
        requireUsableContracts(directives);
        var replacedJni = new HashMap<FeatureDirectives.Contract, Integer>();
        var replacedReflection = new HashMap<FeatureDirectives.Contract, Integer>();
        var excludedResources = new HashMap<FeatureDirectives.Contract, List<RegistrationReport.ResourceEntry>>();
        for (var selected : selection) {
            String jarName = selected.jarName();
            if (selected.kind() == ClasspathJarScanner.Kind.RESOURCE) {
                var excluding = directives.excluding(jarName, selected.name());
                if (excluding != null) {
                    excludedResources.computeIfAbsent(excluding, ignored -> new ArrayList<>())
                        .add(new RegistrationReport.ResourceEntry(jarName, selected.name()));
                    continue;
                }
                // The Feature is in the unnamed module (checked above), and so is every scanned resource.
                RuntimeResourceAccess.addResource(ComposeNativeImageFeature.class.getModule(), selected.name());
                report.add(new RegistrationReport.ResourceEntry(jarName, selected.name()));
                continue;
            }
            String className = selected.className();
            boolean wantsJni = selected.selection() == RegistrationPolicy.ClassRegistration.JNI_AND_REFLECTION;
            var exactReflection = directives.exact(FeatureDirectives.Access.REFLECTION, className);
            var exactJni = wantsJni ? directives.exact(FeatureDirectives.Access.JNI, className) : null;
            if (exactReflection != null) replacedReflection.merge(exactReflection, 1, Integer::sum);
            if (exactJni != null) replacedJni.merge(exactJni, 1, Integer::sum);
            // An applied contract owns the access kind for its package: the class gets exactly the
            // listed members (registered below, or by the metadata the contract was verified against).
            if (exactReflection != null && (!wantsJni || exactJni != null)) continue;
            Class<?> type = null;
            boolean reflected = false, invoke = false, jni = false;
            try {
                type = access.findClassByName(className);
                if (type == null) {
                    report.add(new RegistrationReport.UnresolvedEntry(jarName, className, "not found"));
                    continue;
                }
                if (exactReflection != null) {
                    registerJni(type);
                    report.add(classEntry(jarName, type, RegistrationReport.Reflection.NONE, true));
                    continue;
                }
                RuntimeReflection.register(type);
                RuntimeReflection.registerAllDeclaredConstructors(type);
                RuntimeReflection.registerAllDeclaredMethods(type);
                RuntimeReflection.registerAllDeclaredFields(type);
                // The bulk RuntimeReflection calls above register member queries, not invocation.
                // Keep defaults query-only. Only explicitly opted-in app classes get declared
                // executable invocation and field access; prefer precise app metadata when possible.
                if (policy.isApplicationClass(jarName, className)) {
                    RuntimeReflection.register(type.getDeclaredConstructors());
                    RuntimeReflection.register(type.getDeclaredMethods());
                    RuntimeReflection.register(type.getDeclaredFields());
                    invoke = true;
                }
                reflected = true;
                if (wantsJni && exactJni == null) {
                    registerJni(type);
                    jni = true;
                }
            } catch (LinkageError optionalDependency) {
                // Optional platform classes can reference unavailable dependencies.
                report.add(new RegistrationReport.UnresolvedEntry(jarName, className, optionalDependency.toString()));
                System.err.println("[ComposeNativeImageFeature] unresolved " + className + ": " + optionalDependency);
            }
            // A class whose JNI half failed keeps its reflection half, so it is reported in both lists.
            if (reflected) {
                report.add(classEntry(jarName, type,
                    invoke ? RegistrationReport.Reflection.INVOKE : RegistrationReport.Reflection.QUERY, jni));
            }
        }
        for (var contract : directives.contracts()) {
            var exact = new ArrayList<RegistrationReport.ExactEntry>();
            if (contract.applies()) {
                for (var type : contract.resolvedJniClasses) {
                    RuntimeJNIAccess.register(type);
                    exact.add(new RegistrationReport.ExactEntry("jni.type", type.getName(), null));
                }
                for (var executable : contract.resolvedJniExecutables) {
                    RuntimeJNIAccess.register(executable);
                    exact.add(new RegistrationReport.ExactEntry("jni.invoke", executable.getDeclaringClass().getName(), signature(executable)));
                }
                for (var field : contract.resolvedJniFields) {
                    RuntimeJNIAccess.register(field);
                    exact.add(new RegistrationReport.ExactEntry("jni.field", field.getDeclaringClass().getName(), field.getName()));
                }
            }
            report.add(new RegistrationReport.ContractEntry(contract.id, contract.applies(),
                contract.scopes.get(FeatureDirectives.Access.JNI), contract.scopes.get(FeatureDirectives.Access.REFLECTION),
                replacedJni.getOrDefault(contract, 0), replacedReflection.getOrDefault(contract, 0), exact,
                excludedResources.getOrDefault(contract, List.of()), contract.problems));
            // Replacing an opted-in blanket registration is never silent: say what took its place.
            System.out.printf("[ComposeNativeImageFeature] contract %s %s: replaced jni=%d reflection=%d classes, "
                    + "exact jni members=%d, excluded resources=%d%n",
                contract.id, contract.applies() ? "applied" : "NOT applied, blanket registration kept",
                replacedJni.getOrDefault(contract, 0), replacedReflection.getOrDefault(contract, 0), exact.size(),
                excludedResources.getOrDefault(contract, List.of()).size());
        }
        System.out.printf("[ComposeNativeImageFeature] compose=%s jni=%d reflection=%d resources=%d unresolved=%d%n",
            compose, report.jniClasses(), report.reflectionClasses(), report.resourceCount(), report.unresolvedCount());
        String reportFile = System.getProperty(RegistrationReport.PROPERTY);
        if (reportFile != null && !reportFile.isBlank()) {
            try {
                report.write(Path.of(reportFile));
            } catch (IOException ex) {
                // An explicitly requested report that silently goes missing would look like "no rules".
                throw new UncheckedIOException("Cannot write registration report: " + reportFile, ex);
            }
        }
    }

    /**
     * The platform the image runs on, as a loader inside it will see it. The builder JVM and the
     * target normally agree; when they do not, the answer is spelled so that no contract matches.
     */
    private static String imagePlatform() {
        String builder = FeatureDirectives.platform(System.getProperty("os.name"), System.getProperty("os.arch"));
        Platform target = ImageSingletons.lookup(Platform.class);
        String image = FeatureDirectives.platform(target.getOS(), target.getArchitecture());
        return builder.equals(image) ? image : image + " (builder: " + builder + ")";
    }

    private static void registerJni(Class<?> type) {
        RuntimeJNIAccess.register(type);
        for (var constructor : type.getDeclaredConstructors()) RuntimeJNIAccess.register(constructor);
        for (var method : type.getDeclaredMethods()) RuntimeJNIAccess.register(method);
        for (var field : type.getDeclaredFields()) RuntimeJNIAccess.register(field);
    }

    /**
     * A contract that cannot be verified falls back to blanket registration, which is always a
     * superset. A contract marked {@code fail} stops the build instead, for builds that must not
     * silently lose the optimization.
     */
    private static void requireUsableContracts(FeatureDirectives directives) {
        for (var contract : directives.contracts()) {
            if (contract.applies()) continue;
            String message = "contract " + contract.id + " does not match this image: " + String.join("; ", contract.problems);
            if (contract.failOnMismatch) throw new IllegalStateException("[ComposeNativeImageFeature] " + message);
            System.err.println("[ComposeNativeImageFeature] " + message + "; keeping blanket registration");
        }
    }

    /** {@code name(parameter types)} in the spelling reachability metadata uses. */
    private static String signature(Executable executable) {
        var out = new StringBuilder(executable instanceof Constructor ? "<init>" : executable.getName()).append('(');
        var parameters = executable.getParameterTypes();
        for (int i = 0; i < parameters.length; i++) out.append(i == 0 ? "" : ",").append(parameters[i].getTypeName());
        return out.append(')').toString();
    }

    private static RegistrationReport.ClassEntry classEntry(
        String jarName, Class<?> type, RegistrationReport.Reflection reflection, boolean jni
    ) {
        return new RegistrationReport.ClassEntry(jarName, type.getName(), reflection, jni,
            count(type::getDeclaredConstructors), count(type::getDeclaredMethods), count(type::getDeclaredFields));
    }

    /** -1 when members cannot be enumerated; counting must never change what gets registered. */
    private static int count(Supplier<Object[]> members) {
        try {
            return members.get().length;
        } catch (LinkageError unresolvedMemberType) {
            return -1;
        }
    }
}
