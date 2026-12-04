package dev.pyrlyn.kmpgraal;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import java.util.Objects;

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
        int jni = 0, reflection = 0, resources = 0, unresolved = 0;
        for (var selected : ClasspathJarScanner.scan(access.getApplicationClassPath(), policy, compose)) {
            if (selected.kind() == ClasspathJarScanner.Kind.RESOURCE) {
                // Classpath-only scope: named module-path resources need module-qualified metadata.
                RuntimeResourceAccess.addResource(ComposeNativeImageFeature.class.getModule(), selected.name());
                resources++;
                continue;
            }
            String jarName = selected.jarName();
            String className = selected.className();
            try {
                var type = access.findClassByName(className);
                if (type == null) {
                    unresolved++;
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
                }
                reflection++;
                if (selected.selection() == RegistrationPolicy.ClassRegistration.JNI_AND_REFLECTION) {
                    RuntimeJNIAccess.register(type);
                    for (var constructor : type.getDeclaredConstructors()) RuntimeJNIAccess.register(constructor);
                    for (var method : type.getDeclaredMethods()) RuntimeJNIAccess.register(method);
                    for (var field : type.getDeclaredFields()) RuntimeJNIAccess.register(field);
                    jni++;
                }
            } catch (LinkageError optionalDependency) {
                // Optional platform classes can reference unavailable dependencies.
                unresolved++;
                System.err.println("[ComposeNativeImageFeature] unresolved " + className + ": " + optionalDependency);
            }
        }
        System.out.printf("[ComposeNativeImageFeature] compose=%s jni=%d reflection=%d resources=%d unresolved=%d%n",
            compose, jni, reflection, resources, unresolved);
    }
}
