package dev.pyrlyn.kmpgraal.runtime;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

public final class RuntimeTest {
    private static int checks;
    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("check " + checks);
    }
    private interface Throwing { void run() throws Exception; }
    private static void rejects(Class<? extends Throwable> type, Throwing operation) throws Exception {
        checks++;
        try {
            operation.run();
        } catch (Throwable error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("expected " + type);
    }
    private static Set<Path> tempFiles() throws IOException {
        try (var paths = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            Set<Path> result = new HashSet<>();
            paths.filter(p -> p.getFileName().toString().startsWith("kmp-graal-resource-")).forEach(result::add);
            return result;
        }
    }
    public static void main(String[] args) throws Exception {
        String code = "org.graalvm.nativeimage.imagecode", kind = "org.graalvm.nativeimage.kind";
        String oldCode = System.getProperty(code), oldKind = System.getProperty(kind);
        try {
            System.clearProperty(code); System.clearProperty(kind);
            check(!RuntimeEnvironment.isNativeImageRuntime());
            check(!RuntimeEnvironment.isNativeImageBuildTime());
            check(!RuntimeEnvironment.isNativeExecutable());
            check(!RuntimeEnvironment.isNativeSharedLibrary());
            System.setProperty(code, "buildtime"); System.setProperty(kind, "executable");
            check(RuntimeEnvironment.isNativeImageBuildTime());
            check(!RuntimeEnvironment.isNativeExecutable());
            System.setProperty(code, "runtime");
            check(RuntimeEnvironment.isNativeImageRuntime());
            check(RuntimeEnvironment.isNativeExecutable());
            check(!RuntimeEnvironment.isNativeSharedLibrary());
            System.setProperty(kind, "shared");
            check(RuntimeEnvironment.isNativeSharedLibrary());
            check(!RuntimeEnvironment.isNativeExecutable());
        } finally {
            if (oldCode == null) System.clearProperty(code); else System.setProperty(code, oldCode);
            if (oldKind == null) System.clearProperty(kind); else System.setProperty(kind, oldKind);
        }
        String name = "/kmp-runtime/payload.txt";
        try (var stream = NativeResources.open(RuntimeTest.class, name)) {
            check(new String(stream.readAllBytes(), StandardCharsets.UTF_8).equals("runtime resource\n"));
        }
        Set<Path> before = tempFiles();
        Path first;
        var resource = NativeResources.materialize(RuntimeTest.class, name, 17);
        try (resource; var other = NativeResources.materialize(RuntimeTest.class, name, 100)) {
            first = resource.path();
            check(!first.equals(other.path()));
            check(Files.readString(first).equals("runtime resource\n"));
            check(Files.size(other.path()) == 17);
        }
        check(!Files.exists(first));
        resource.close();
        rejects(IllegalStateException.class, resource::path);
        rejects(IOException.class, () -> NativeResources.materialize(RuntimeTest.class, name, 16));
        rejects(FileNotFoundException.class, () -> NativeResources.open(RuntimeTest.class, "/missing"));
        rejects(IllegalArgumentException.class, () -> NativeResources.open(RuntimeTest.class, "relative"));
        rejects(IllegalArgumentException.class, () -> NativeResources.open(RuntimeTest.class, "/x/../y"));
        rejects(IllegalArgumentException.class, () -> NativeResources.open(RuntimeTest.class, "/x//y"));
        rejects(IllegalArgumentException.class, () -> NativeResources.materialize(RuntimeTest.class, name, -1));
        try (var empty = NativeResources.materialize(RuntimeTest.class, "/kmp-runtime/empty.txt", 0)) {
            check(Files.size(empty.path()) == 0);
        }
        check(before.equals(tempFiles()));
        System.out.println("Runtime API: " + checks + " checks passed");
    }
}
