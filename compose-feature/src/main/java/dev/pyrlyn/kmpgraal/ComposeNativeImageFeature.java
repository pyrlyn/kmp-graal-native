package dev.pyrlyn.kmpgraal;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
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
        boolean compose = access.findClassByName("androidx.compose.runtime.Composable") != null;
        var report = new RegistrationReport(getClass().getName(), compose, policy);
        for (var selected : ClasspathJarScanner.scan(access.getApplicationClassPath(), policy, compose)) {
            String jarName = selected.jarName();
            if (selected.kind() == ClasspathJarScanner.Kind.RESOURCE) {
                // Classpath-only scope: named module-path resources need module-qualified metadata.
                RuntimeResourceAccess.addResource(ComposeNativeImageFeature.class.getModule(), selected.name());
                report.add(new RegistrationReport.ResourceEntry(jarName, selected.name()));
                continue;
            }
            String className = selected.className();
            Class<?> type = null;
            boolean reflected = false, invoke = false, jni = false;
            try {
                type = access.findClassByName(className);
                if (type == null) {
                    report.add(new RegistrationReport.UnresolvedEntry(jarName, className, "not found"));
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
                if (selected.selection() == RegistrationPolicy.ClassRegistration.JNI_AND_REFLECTION) {
                    RuntimeJNIAccess.register(type);
                    for (var constructor : type.getDeclaredConstructors()) RuntimeJNIAccess.register(constructor);
                    for (var method : type.getDeclaredMethods()) RuntimeJNIAccess.register(method);
                    for (var field : type.getDeclaredFields()) RuntimeJNIAccess.register(field);
                    jni = true;
                }
            } catch (LinkageError optionalDependency) {
                // Optional platform classes can reference unavailable dependencies.
                report.add(new RegistrationReport.UnresolvedEntry(jarName, className, optionalDependency.toString()));
                System.err.println("[ComposeNativeImageFeature] unresolved " + className + ": " + optionalDependency);
            }
            // A class whose JNI half failed keeps its reflection half, so it is reported in both lists.
            if (reflected) report.add(classEntry(jarName, type, invoke, jni));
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

    private static RegistrationReport.ClassEntry classEntry(String jarName, Class<?> type, boolean invoke, boolean jni) {
        return new RegistrationReport.ClassEntry(jarName, type.getName(),
            invoke ? RegistrationReport.Reflection.INVOKE : RegistrationReport.Reflection.QUERY, jni,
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
