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
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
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
        Path classesDir = Files.createDirectories(work.resolve("classes.jar")); // directory, not a jar file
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
        try (OutputStream out = Files.newOutputStream(path); var jar = new JarOutputStream(out)) {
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
