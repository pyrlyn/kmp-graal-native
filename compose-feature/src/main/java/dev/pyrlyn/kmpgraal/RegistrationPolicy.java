package dev.pyrlyn.kmpgraal;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Explicit, immutable classpath registration rules for Compose Desktop on Native Image.
 * For a consumer with application-specific reflection, prefer precise reachability metadata.
 * Package and jar-wide registration are opt-in conservative fallbacks, not a requirement.
 */
public final class RegistrationPolicy {
    public enum ClassRegistration { NONE, REFLECTION, JNI_AND_REFLECTION }

    private static final Pattern SKIKO_RESOURCE =
        Pattern.compile("(.*/)?(?:lib)?skiko-[^/]+\\.(dylib|so|dll)(\\.sha256)?");
    private final List<String> applicationPackages;
    private final List<String> applicationJars;

    private RegistrationPolicy(List<String> packages, List<String> jars) {
        applicationPackages = List.copyOf(packages);
        applicationJars = List.copyOf(jars);
    }

    /** Compose/Skiko rules only. No application classes selected. */
    public static RegistrationPolicy defaults() {
        return new RegistrationPolicy(List.of(), List.of());
    }

    /** Select classes in an exact Java package or its subpackages. */
    public RegistrationPolicy withApplicationPackage(String packageName) {
        Objects.requireNonNull(packageName, "packageName");
        if (!packageName.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")) {
            throw new IllegalArgumentException("Expected a nonempty Java package: " + packageName);
        }
        var next = new ArrayList<>(applicationPackages);
        next.add(packageName);
        return new RegistrationPolicy(next, applicationJars);
    }

    /** Select an app jar by exact filename, or filename stem followed by '-' (e.g. a version). */
    public RegistrationPolicy withApplicationJarStem(String stem) {
        Objects.requireNonNull(stem, "stem");
        if (!stem.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || stem.endsWith(".jar")) {
            throw new IllegalArgumentException("Expected a jar filename stem: " + stem);
        }
        var next = new ArrayList<>(applicationJars);
        next.add(stem);
        return new RegistrationPolicy(applicationPackages, next);
    }

    List<String> applicationPackages() { return applicationPackages; }

    List<String> applicationJarStems() { return applicationJars; }

    public boolean isApplicationJar(String jarName) {
        Objects.requireNonNull(jarName, "jarName");
        return jarName.endsWith(".jar") && applicationJars.stream().anyMatch(
            stem -> jarName.equals(stem + ".jar") || jarName.startsWith(stem + "-"));
    }

    /**
     * Explicitly opted-in application class. Unlike the default runtime query rules,
     * these classes also permit reflective invocation/access of their declared members.
     */
    public boolean isApplicationClass(String jarName, String className) {
        Objects.requireNonNull(className, "className");
        return isApplicationJar(jarName) || applicationPackages.stream().anyMatch(p -> className.startsWith(p + "."));
    }

    /** Class name is binary (e.g. com.example.Foo$Nested), not a jar entry. */
    public ClassRegistration classifyClass(String jarName, String className, boolean composePresent) {
        Objects.requireNonNull(className, "className");
        if (className.startsWith("org.jetbrains.skiko.") || className.startsWith("org.jetbrains.skia.")) {
            return ClassRegistration.JNI_AND_REFLECTION;
        }
        if (isApplicationClass(jarName, className)) {
            return ClassRegistration.REFLECTION;
        }
        if (composePresent && className.startsWith("androidx.compose.runtime.") && !className.contains("$$")) {
            return ClassRegistration.REFLECTION;
        }
        return ClassRegistration.NONE;
    }

    /**
     * Select known Compose/Skiko resources in classpath jars. Compose resource paths are
     * namespaced by the producing library; consumers can also supply ordinary JSON metadata.
     */
    public boolean includeResource(String entryName) {
        Objects.requireNonNull(entryName, "entryName");
        return !entryName.endsWith("/") && (
            SKIKO_RESOURCE.matcher(entryName).matches()
            || entryName.equals("icudtl.dat")
            || entryName.startsWith("composeResources/"));
    }

    /**
     * JDK types AWT native code looks up with JNI {@code FindClass}, each with the static
     * no-argument methods it then looks up with {@code GetStaticMethodID}. They are not
     * Compose or Skiko classes, so the classpath scan and a Skiko contract never list
     * them. An image built with {@code --exact-reachability-metadata} still needs them
     * for a real window: Linux X11 {@code sun.awt.X11.XToolkit.waitForEvents} calls
     * {@code Thread.yield()} whenever it polls with a zero timeout. That depends on event
     * timing, so an agent trace of the same window can miss it.
     */
    static Map<String, List<String>> awtJniMembers() {
        return Map.of("java.lang.Thread", List.of("yield"));
    }

    /**
     * Looks up {@link #awtJniMembers()} and hands each resolved class to {@code registerClass}
     * and each of its listed methods to {@code registerMethod}. Missing or unlinkable types and
     * missing methods are skipped. Returns how many classes were registered.
     */
    static int registerAwtJni(Function<String, Class<?>> finder, Consumer<Class<?>> registerClass,
                              Consumer<Method> registerMethod) {
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(registerClass, "registerClass");
        Objects.requireNonNull(registerMethod, "registerMethod");
        int count = 0;
        for (var entry : awtJniMembers().entrySet()) {
            Class<?> type;
            try {
                type = finder.apply(entry.getKey());
            } catch (LinkageError unresolved) {
                continue;
            }
            if (type == null) continue;
            registerClass.accept(type);
            count++;
            for (String name : entry.getValue()) {
                Method method;
                try {
                    method = type.getDeclaredMethod(name);
                } catch (NoSuchMethodException | LinkageError unresolved) {
                    continue;
                }
                registerMethod.accept(method);
            }
        }
        return count;
    }

    /** Multi-release entries are not independent binary class names. */
    public static String binaryClassName(String entryName) {
        Objects.requireNonNull(entryName, "entryName");
        if (!entryName.endsWith(".class") || entryName.startsWith("META-INF/")
            || entryName.equals("module-info.class") || entryName.endsWith("/module-info.class")) return null;
        return entryName.substring(0, entryName.length() - 6).replace('/', '.');
    }
}
