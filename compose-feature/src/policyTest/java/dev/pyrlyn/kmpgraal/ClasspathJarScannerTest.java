package dev.pyrlyn.kmpgraal;

import static dev.pyrlyn.kmpgraal.ClasspathJarScanner.Kind.*;
import static dev.pyrlyn.kmpgraal.RegistrationPolicy.ClassRegistration.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/** main()-style checks for classpath jar scanning, no test framework dependency. */
public final class ClasspathJarScannerTest {
    private static final String SKIKO_CLASS = "org/jetbrains/skiko/SkiaLayer.class";
    private static final String SKIA_CLASS = "org/jetbrains/skia/Canvas.class";
    private static final String COMPOSE_RUNTIME_CLASS = "androidx/compose/runtime/Composer.class";
    private static final String MULTI_RELEASE_CLASS = "META-INF/versions/21/org/jetbrains/skiko/SkiaLayer.class";
    private static final String MODULE_INFO = "module-info.class";
    private static final String APP_CLASS = "com/example/app/Main.class";
    private static final String OTHER_CLASS = "com/example/other/Other.class";
    private static final String SKIKO_LIBRARY = "libskiko-macos-arm64.dylib";
    private static final String ICU_DATA = "icudtl.dat";
    private static final String COMPOSE_RESOURCE = "composeResources/app/drawable/logo.png";
    private static final String UNRELATED_RESOURCE = "app/data.json";
    private static final String DIRECTORY_ENTRY = "composeResources/empty/";

    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws IOException {
        Path work = Files.createTempDirectory("classpath-jar-scanner-test");
        try {
            run(work);
        } finally {
            deleteRecursively(work);
        }
        System.out.println("ClasspathJarScanner: " + checks + " checks passed");
    }

    private static void run(Path work) throws IOException {
        Path skiko = jar(work.resolve("skiko-awt-0.150.2.jar"),
            SKIKO_CLASS, SKIA_CLASS, MULTI_RELEASE_CLASS, MODULE_INFO, SKIKO_LIBRARY, ICU_DATA);
        Path compose = jar(work.resolve("runtime-desktop.jar"), COMPOSE_RUNTIME_CLASS, COMPOSE_RESOURCE);
        Path app = jar(work.resolve("shared-desktop-1.0.jar"), APP_CLASS, OTHER_CLASS, UNRELATED_RESOURCE);
        Path classesDir = Files.createDirectories(work.resolve("classes.jar")); // an empty directory, not a jar file
        Path notJar = Files.writeString(work.resolve("notes.txt"), "not a jar");
        List<Path> classPath = List.of(skiko, classesDir, notJar, compose, app);

        // Defaults, Compose present: Skiko/Skia -> JNI+reflection, Compose runtime -> reflection, Skiko resources.
        var defaults = scan(classPath, RegistrationPolicy.defaults(), true);
        // Jar order inside a jar follows jar-enumeration order (here the write order).
        eq(List.of(
            "CLASS skiko-awt-0.150.2.jar org.jetbrains.skiko.SkiaLayer JNI_AND_REFLECTION",
            "CLASS skiko-awt-0.150.2.jar org.jetbrains.skia.Canvas JNI_AND_REFLECTION",
            "RESOURCE skiko-awt-0.150.2.jar " + SKIKO_LIBRARY,
            "RESOURCE skiko-awt-0.150.2.jar " + ICU_DATA,
            "CLASS runtime-desktop.jar androidx.compose.runtime.Composer REFLECTION",
            "RESOURCE runtime-desktop.jar " + COMPOSE_RESOURCE
        ), defaults);

        // Compose absent: Compose runtime classes are not selected, Skiko rules still apply.
        var withoutCompose = scan(classPath, RegistrationPolicy.defaults(), false);
        eq(false, withoutCompose.contains("CLASS runtime-desktop.jar androidx.compose.runtime.Composer REFLECTION"));
        eq(true, withoutCompose.contains("CLASS skiko-awt-0.150.2.jar org.jetbrains.skia.Canvas JNI_AND_REFLECTION"));

        // Opt-in application package: only classes in that package or subpackages.
        var appPolicy = RegistrationPolicy.defaults().withApplicationPackage("com.example.app");
        var withApp = scan(classPath, appPolicy, true);
        eq(true, withApp.contains("CLASS shared-desktop-1.0.jar com.example.app.Main REFLECTION"));
        eq(false, withApp.stream().anyMatch(e -> e.contains("com.example.other")));

        // Opt-in application jar stem: "shared" matches shared-desktop-1.0.jar.
        var jarPolicy = RegistrationPolicy.defaults().withApplicationJarStem("shared");
        eq(true, scan(classPath, jarPolicy, true).contains("CLASS shared-desktop-1.0.jar com.example.other.Other REFLECTION"));

        // Multi-release and module-info entries are never independent classes.
        eq(false, defaults.stream().anyMatch(e -> e.contains("META-INF") || e.contains("module-info")));

        explodedDirectory(work);
        multiRelease(work);
        namedModules();

        // Opted-in packages without a single class on the classpath are named, resources do not count.
        eq(List.of(), ClasspathJarScanner.unmatchedPackages(
            ClasspathJarScanner.scan(classPath, appPolicy, true), appPolicy));
        var absent = appPolicy.withApplicationPackage("com.example.ap").withApplicationPackage("composeResources");
        eq(List.of("com.example.ap", "composeResources"), ClasspathJarScanner.unmatchedPackages(
            ClasspathJarScanner.scan(classPath, absent, true), absent));

        // Empty classpath.
        eq(List.of(), scan(List.of(), RegistrationPolicy.defaults(), true));

        // Unreadable jar fails with the classpath jar context.
        Path broken = Files.writeString(work.resolve("broken.jar"), "this is not a zip");
        checks++;
        try {
            ClasspathJarScanner.scan(List.of(broken), RegistrationPolicy.defaults(), true);
            throw new AssertionError("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            eq(true, expected.getMessage().startsWith("Cannot read application classpath jar: "));
            eq(true, expected.getCause() instanceof IOException);
        }
    }

    /** A directory is scanned like a jar, sorted by path, and is never mistaken for a jar of its name. */
    private static void explodedDirectory(Path work) throws IOException {
        Path classes = work.resolve("exploded/shared-main.jar");
        for (String name : List.of(SKIKO_CLASS, MULTI_RELEASE_CLASS, MODULE_INFO, SKIKO_LIBRARY, COMPOSE_RUNTIME_CLASS,
            COMPOSE_RESOURCE, APP_CLASS, OTHER_CLASS, UNRELATED_RESOURCE)) {
            Path file = classes.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, name);
        }
        var policy = RegistrationPolicy.defaults().withApplicationPackage("com.example.app").withApplicationJarStem("shared");
        eq(List.of(
            "CLASS shared-main.jar/ androidx.compose.runtime.Composer REFLECTION",
            "CLASS shared-main.jar/ com.example.app.Main REFLECTION",
            "RESOURCE shared-main.jar/ " + COMPOSE_RESOURCE,
            "RESOURCE shared-main.jar/ " + SKIKO_LIBRARY,
            "CLASS shared-main.jar/ org.jetbrains.skiko.SkiaLayer JNI_AND_REFLECTION"
        ), scan(List.of(classes), policy, true));
    }

    /** Entries for the running JDK or older appear once, under their base name; newer ones do not. */
    private static void multiRelease(Path work) throws IOException {
        int running = Runtime.version().feature();
        String[] entries = {
            SKIKO_CLASS,
            "META-INF/versions/9/" + SKIKO_CLASS,
            "META-INF/versions/9/" + SKIA_CLASS,
            "META-INF/versions/" + running + "/" + COMPOSE_RESOURCE,
            "META-INF/versions/" + (running + 1) + "/" + COMPOSE_RUNTIME_CLASS,
        };
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MULTI_RELEASE, "true");
        eq(List.of(
            "CLASS mr.jar org.jetbrains.skiko.SkiaLayer JNI_AND_REFLECTION",
            "CLASS mr.jar org.jetbrains.skia.Canvas JNI_AND_REFLECTION",
            "RESOURCE mr.jar " + COMPOSE_RESOURCE
        ), scan(List.of(jar(work.resolve("mr.jar"), manifest, entries)), RegistrationPolicy.defaults(), true));
        // Without the manifest attribute the versioned entries are inert.
        eq(List.of("CLASS plain.jar org.jetbrains.skiko.SkiaLayer JNI_AND_REFLECTION"),
            scan(List.of(jar(work.resolve("plain.jar"), entries)), RegistrationPolicy.defaults(), true));
    }

    /** Library classes from a named module stop the build; absent, unlinkable or classpath ones do not. */
    private static void namedModules() {
        ClasspathJarScanner.requireClasspath(name -> null);
        ClasspathJarScanner.requireClasspath(name -> ClasspathJarScannerTest.class);
        ClasspathJarScanner.requireClasspath(name -> { throw new NoClassDefFoundError(name); });
        for (String library : List.of("androidx.compose.runtime.Composable", "org.jetbrains.skiko.SkiaLayer", "org.jetbrains.skia.Canvas")) {
            checks++;
            try {
                // Any class of a named module will do; java.lang.String is in java.base.
                ClasspathJarScanner.requireClasspath(name -> name.equals(library) ? String.class : null);
                throw new AssertionError("expected IllegalStateException for " + library);
            } catch (IllegalStateException expected) {
                eq(true, expected.getMessage().contains("java.lang.String is in the named module java.base."));
                eq(true, expected.getMessage().contains("on the classpath (-cp)"));
            }
        }
    }

    private static List<String> scan(List<Path> classPath, RegistrationPolicy policy, boolean compose) {
        var result = new ArrayList<String>();
        for (var entry : ClasspathJarScanner.scan(classPath, policy, compose)) {
            if (entry.kind() == RESOURCE) {
                result.add("RESOURCE " + entry.jarName() + " " + entry.name());
            } else {
                result.add("CLASS " + entry.jarName() + " " + entry.className() + " " + entry.selection());
            }
        }
        return result;
    }

    private static Path jar(Path path, String... entries) throws IOException {
        return jar(path, null, entries);
    }

    private static Path jar(Path path, Manifest manifest, String... entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(path);
             var jar = manifest == null ? new JarOutputStream(out) : new JarOutputStream(out, manifest)) {
            for (String name : entries) {
                jar.putNextEntry(new JarEntry(name));
                jar.write(name.getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
            // Directory entries must be ignored by the scanner.
            jar.putNextEntry(new JarEntry(DIRECTORY_ENTRY));
            jar.closeEntry();
        }
        return path;
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
