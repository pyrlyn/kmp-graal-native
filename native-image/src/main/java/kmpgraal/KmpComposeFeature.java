package kmpgraal;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * GraalVM Native Image Feature that makes a Kotlin Multiplatform / Compose Desktop app
 * (Skiko + Skia) survive closed-world analysis without touching the Kotlin compiler.
 *
 * <ul>
 *   <li>Skiko: every org.jetbrains.skiko / org.jetbrains.skia class is registered for JNI
 *       (native code calls back into Java) and reflection.</li>
 *   <li>Skiko native library: libskiko-*.dylib/.so/.dll and its .sha256 are registered as
 *       resources so Library.load() can extract and System.load() them at run time.</li>
 *   <li>KMP shared module: classes from the sample's own jars are registered for reflection;
 *       composeResources/** are registered as resources.</li>
 *   <li>Compose: if androidx.compose.runtime.Composable is on the class path, compose runtime
 *       classes are registered for reflection. Note: @Composable has BINARY retention, so it is
 *       not visible to reflection and cannot be used to select methods.</li>
 * </ul>
 * Static metadata generated with the tracing agent lives in
 * META-INF/native-image/kmpgraal/kmp-compose/reachability-metadata.json.
 */
public final class KmpComposeFeature implements Feature {

    private int jni, refl, res;

    @Override
    public String getDescription() {
        return "Registers Kotlin Multiplatform, Compose and Skiko/Skia classes and native libraries";
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        boolean compose = access.findClassByName("androidx.compose.runtime.Composable") != null;
        for (Path p : access.getApplicationClassPath()) {
            File f = p.toFile();
            if (!f.isFile() || !f.getName().endsWith(".jar")) continue;
            String jarName = f.getName();
            boolean ownJar = f.getAbsolutePath().contains("/kmp-graal-native/sample/");
            try (JarFile jar = new JarFile(f)) {
                Enumeration<JarEntry> en = jar.entries();
                while (en.hasMoreElements()) {
                    String n = en.nextElement().getName();
                    if (n.matches("(.*/)?libskiko-.*\\.(dylib|so|dll)(\\.sha256)?") || n.equals("icudtl.dat")) {
                        addResource(access, n);
                    } else if (ownJar && n.startsWith("composeResources/") && !n.endsWith("/")) {
                        addResource(access, n);
                    } else if (n.endsWith(".class") && !n.contains("module-info")) {
                        String cn = n.substring(0, n.length() - 6).replace('/', '.');
                        if (cn.startsWith("org.jetbrains.skiko.") || cn.startsWith("org.jetbrains.skia.")) {
                            registerAll(access, cn, true);
                        } else if (ownJar || (compose && cn.startsWith("androidx.compose.runtime.") && !cn.contains("$$"))) {
                            registerAll(access, cn, false);
                        }
                    }
                }
            } catch (Exception e) {
                System.err.println("[KmpComposeFeature] skip " + jarName + ": " + e);
            }
        }
        System.out.println("[KmpComposeFeature] compose=" + compose + " jni=" + jni + " reflection=" + refl + " resources=" + res);
    }

    private void addResource(BeforeAnalysisAccess access, String name) {
        RuntimeResourceAccess.addResource(KmpComposeFeature.class.getModule(), name);
        res++;
    }

    private void registerAll(BeforeAnalysisAccess access, String cn, boolean forJni) {
        Class<?> c = access.findClassByName(cn);
        if (c == null) return;
        try {
            RuntimeReflection.register(c);
            RuntimeReflection.registerAllDeclaredConstructors(c);
            RuntimeReflection.registerAllDeclaredMethods(c);
            RuntimeReflection.registerAllDeclaredFields(c);
            refl++;
            if (forJni) {
                RuntimeJNIAccess.register(c);
                List<Object> members = new ArrayList<>();
                for (var k : c.getDeclaredConstructors()) RuntimeJNIAccess.register(k);
                for (Method m : c.getDeclaredMethods()) RuntimeJNIAccess.register(m);
                for (var fl : c.getDeclaredFields()) RuntimeJNIAccess.register(fl);
                jni++;
            }
        } catch (Throwable t) {
            // NoClassDefFoundError for optional deps (e.g. Android-only types) is expected; skip the class.
        }
    }
}
// Note on AWT: AWT native library loading on macOS (libawt*, shims, AWT JNI registration) is done by
// native-image itself since GraalVM 25.4 (oracle/graal#13282). It cannot be done from a user Feature on
// older releases because NativeLibrarySupport / NativeLibraries are internal, non-exported builder APIs.
