package dev.pyrlyn.kmpgraal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import dev.pyrlyn.kmpgraal.FeatureDirectives.Access;

/** main()-style checks for exact registration contracts, no test framework dependency. */
public final class FeatureDirectivesTest {
    private static int checks;

    /** Overloads, a constructor, an array parameter, a field and an inherited method to resolve. */
    public static class Base {
        public void inherited() {}
    }

    public interface Callback {
        default void fromInterface(long value) {}
    }

    public static class Target extends Base implements Callback {
        long _ptr;

        public Target(long ptr) { _ptr = ptr; }

        public void run() {}

        public int run(int a, String[] b) { return a; }
    }

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + "\n  actual=" + actual);
        }
    }

    private static final String TARGET = Target.class.getName();
    private static final String HASH = "a".repeat(64);
    private static final Function<String, Class<?>> FINDER = name -> {
        try {
            return Class.forName(name, false, FeatureDirectivesTest.class.getClassLoader());
        } catch (ClassNotFoundException absent) {
            return null;
        }
    };

    private static FeatureDirectives.Contract verified(String statements, Map<String, String> hashes) {
        var parsed = FeatureDirectives.parse("test", FeatureDirectives.HEADER + "\ncontract c fallback\n" + statements);
        eq(List.of(), parsed.problems());
        var contract = parsed.contracts().get(0);
        contract.verify(hashes, FINDER, "macos arm64", (jar, entry) -> JAR_ENTRIES.contains(jar + "!" + entry));
        return contract;
    }

    private static final Set<String> JAR_ENTRIES = Set.of("native-1.0.jar!lib-arm64.dylib", "native-1.0.jar!lib-x64.dylib",
        "native-1.0.jar!lib-arm64.dylib.sha256", "native-1.0.jar!lib-x64.dylib.sha256");
    private static final String NATIVE_JAR = "artifact native-1.0.jar " + HASH + "\n";

    private static void resources() {
        var hashes = Map.of("native-1.0.jar", HASH);
        var contract = verified(NATIVE_JAR + """
            platform macos arm64
            resource-keep native-1.0.jar lib-arm64.dylib
            resource-exclude native-1.0.jar lib-x64.dylib
            """, hashes);
        eq(List.of(), contract.problems);
        var directives = new FeatureDirectives(List.of(contract));
        directives.requireListed("native-1.0.jar", "lib-arm64.dylib");
        directives.requireListed("native-1.0.jar", "lib-x64.dylib");
        directives.requireListed("other.jar", "lib-x64.dylib");
        eq(contract, directives.excluding("native-1.0.jar", "lib-x64.dylib"));
        eq(null, directives.excluding("native-1.0.jar", "lib-arm64.dylib"));
        // The same entry name in a jar the contract does not describe stays embedded.
        eq(null, directives.excluding("other.jar", "lib-x64.dylib"));
        // An entry the Feature selects but the contract does not mention: the list is not the whole jar.
        directives.requireListed("native-1.0.jar", "lib-riscv.so");
        eq(List.of("resource lib-riscv.so of native-1.0.jar is selected by the Feature but not listed"), contract.problems);
        eq(null, directives.excluding("native-1.0.jar", "lib-x64.dylib"));

        // Which library a loader asks for depends on the platform the image runs on.
        eq(List.of("contract is for macos x64, this image is built for macos arm64"),
            verified(NATIVE_JAR + "platform macos x64\nresource-exclude native-1.0.jar lib-arm64.dylib\n", hashes).problems);
        eq(List.of("resource exclusions need a 'platform' statement"),
            verified(NATIVE_JAR + "resource-exclude native-1.0.jar lib-x64.dylib\n", hashes).problems);
        eq(List.of("resources of unpinned.jar are listed, but the contract does not pin that jar"),
            verified(NATIVE_JAR + "platform macos arm64\nresource-exclude unpinned.jar lib-x64.dylib\n", hashes).problems);
        eq(List.of("resource lib-ppc.dylib not found in native-1.0.jar", "resource lib-old.dylib not found in native-1.0.jar"),
            verified(NATIVE_JAR + "platform macos arm64\nresource-keep native-1.0.jar lib-ppc.dylib\n"
                + "resource-exclude native-1.0.jar lib-old.dylib\n", hashes).problems);
        eq(List.of("resource lib-x64.dylib of native-1.0.jar is both kept and excluded"),
            verified(NATIVE_JAR + "platform macos arm64\nresource-keep native-1.0.jar lib-x64.dylib\n"
                + "resource-exclude native-1.0.jar lib-x64.dylib\n", hashes).problems);
        // A library and its checksum are one unit: a loader that asks for one asks for the other.
        String pair = NATIVE_JAR + "platform macos arm64\nresource-keep native-1.0.jar lib-arm64.dylib\n"
            + "resource-exclude native-1.0.jar lib-x64.dylib\n";
        eq(List.of(), verified(pair + "resource-keep native-1.0.jar lib-arm64.dylib.sha256\n"
            + "resource-exclude native-1.0.jar lib-x64.dylib.sha256\n", hashes).problems);
        var split = verified(pair + "resource-exclude native-1.0.jar lib-arm64.dylib.sha256\n"
            + "resource-keep native-1.0.jar lib-x64.dylib.sha256\n", hashes);
        eq(List.of("resource lib-arm64.dylib of native-1.0.jar is kept, but its checksum lib-arm64.dylib.sha256 is excluded",
            "resource lib-x64.dylib of native-1.0.jar is excluded, but its checksum lib-x64.dylib.sha256 is kept"), split.problems);
        eq(null, new FeatureDirectives(List.of(split)).excluding("native-1.0.jar", "lib-x64.dylib"));
        eq(List.of("f:4: expected one 'platform <os> <arch>': platform linux x64"), FeatureDirectives.parse("f",
            FeatureDirectives.HEADER + "\ncontract c fallback\nplatform macos arm64\nplatform linux x64\n").problems());

        eq("macos arm64", FeatureDirectives.platform("Mac OS X", "aarch64"));
        eq("macos x64", FeatureDirectives.platform("darwin", "amd64"));
        eq("linux x64", FeatureDirectives.platform("Linux", "x86_64"));
        eq("windows arm64", FeatureDirectives.platform("Windows 11", "arm64"));
        eq("sunos sparc", FeatureDirectives.platform("SunOS", "sparc"));
    }

    public static void main(String[] args) throws IOException {
        var contract = verified("""
            # comment and blank lines are ignored

            artifact lib-1.0.jar %s
            scope jni dev.pyrlyn.kmpgraal
            scope reflection com.example.app
            jni-class java.lang.String
            jni-class java.lang.String[][]
            jni-method %s <init> (J)V
            jni-method %s run ()V
            jni-method %s run (I[Ljava/lang/String;)I
            jni-method %s inherited ()V
            jni-method %s fromInterface (J)V
            jni-field %s _ptr J
            expect-class java.lang.Runnable
            expect-method java.lang.Runnable run ()V
            expect-field %s _ptr
            """.formatted(HASH, TARGET, TARGET, TARGET, TARGET, TARGET, TARGET, TARGET), Map.of("lib-1.0.jar", HASH));
        eq(List.of(), contract.problems);
        eq(true, contract.applies());
        // Overloads resolve to distinct members; inherited ones to their declaring class.
        eq(List.of("<init>[long]", "run[]", "run[int, class [Ljava.lang.String;]", "inherited[]", "fromInterface[long]"),
            contract.resolvedJniExecutables.stream().map(e ->
                (e instanceof java.lang.reflect.Constructor ? "<init>" : e.getName()) + List.of(e.getParameterTypes())).toList());
        eq(Base.class, contract.resolvedJniExecutables.get(3).getDeclaringClass());
        eq(Callback.class, contract.resolvedJniExecutables.get(4).getDeclaringClass());
        eq(List.of(String.class, String[][].class, Target.class, Base.class, Callback.class), contract.resolvedJniClasses);
        eq("_ptr", contract.resolvedJniFields.get(0).getName());

        var directives = new FeatureDirectives(List.of(contract));
        eq(contract, directives.exact(Access.JNI, "dev.pyrlyn.kmpgraal.Anything"));
        eq(contract, directives.exact(Access.REFLECTION, "com.example.app.sub.Type"));
        // A scope is a package: neither a sibling with the same prefix nor another access kind matches.
        eq(null, directives.exact(Access.JNI, "dev.pyrlyn.kmpgraalx.Other"));
        eq(null, directives.exact(Access.REFLECTION, "dev.pyrlyn.kmpgraal.Anything"));

        // Anything that does not match the image disables the whole contract.
        eq(List.of("artifact lib-1.0.jar has sha256 " + "b".repeat(64) + ", contract expects " + HASH),
            verified("artifact lib-1.0.jar " + HASH + "\njni-class missing.Type\n", Map.of("lib-1.0.jar", "b".repeat(64))).problems);
        eq(List.of("artifact lib-1.0.jar is not on the image classpath"),
            verified("artifact lib-1.0.jar " + HASH + "\n", Map.of()).problems);
        var broken = verified("""
            scope jni dev.pyrlyn.kmpgraal
            jni-class missing.Type
            jni-method missing.Type a ()V
            jni-method %s run (J)V
            jni-method %s <init> ()V
            jni-field %s _ptr I
            expect-field %s absent
            """.formatted(TARGET, TARGET, TARGET, TARGET), null);
        eq(List.of("class missing.Type not found",
            "method " + TARGET + "#run(J)V not found",
            "method " + TARGET + "#<init>()V not found",
            "field " + TARGET + "#_ptr:I not found",
            "field " + TARGET + "#absent not found"), broken.problems);
        eq(null, new FeatureDirectives(List.of(broken)).exact(Access.JNI, "dev.pyrlyn.kmpgraal.Anything"));
        // JNI may name the class used in the lookup; reflection metadata must name the declaring class.
        eq(List.of(TARGET + "#inherited()V is declared by " + Base.class.getName() + "; list it on that class"),
            verified("expect-method " + TARGET + " inherited ()V\n", null).problems);
        eq(List.of(), verified("expect-method " + Base.class.getName() + " inherited ()V\n", null).problems);

        // An unreadable file yields no contract at all: a partial list would silently drop members.
        eq(0, FeatureDirectives.parse("f", "kmp-graal-native-directives 2\ncontract c fallback\n").contracts().size());
        eq(List.of("f: unsupported directives format 'kmp-graal-native-directives 2', expected 'kmp-graal-native-directives 1'"),
            FeatureDirectives.parse("f", "kmp-graal-native-directives 2\n").problems());
        var partial = FeatureDirectives.parse("f", FeatureDirectives.HEADER + "\ncontract c fail\nscope jni a.b\nfuture-statement x\n");
        eq(0, partial.contracts().size());
        eq(List.of("f:4: unknown statement: future-statement x"), partial.problems());
        eq(List.of("f:2: statement before the first contract: scope jni a.b"),
            FeatureDirectives.parse("f", FeatureDirectives.HEADER + "\nscope jni a.b\n").problems());
        eq(List.of("f:3: expected 'artifact <jar> <sha256>': artifact x.jar ABC"),
            FeatureDirectives.parse("f", FeatureDirectives.HEADER + "\ncontract c fail\nartifact x.jar ABC\n").problems());
        eq(List.of("f: empty directives file"), FeatureDirectives.parse("f", "\n# nothing\n").problems());
        eq(true, FeatureDirectives.parse("f", FeatureDirectives.HEADER + "\ncontract c fail\n").contracts().get(0).failOnMismatch);

        Path work = Files.createTempDirectory("feature-directives-test");
        try {
            Path jar = Files.write(work.resolve("lib-1.0.jar"), new byte[] {1, 2, 3});
            Files.createDirectories(work.resolve("classes"));
            eq(Map.of("lib-1.0.jar", "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"),
                FeatureDirectives.jarHashes(List.of(jar, work.resolve("classes"), work.resolve("absent.jar"))));
            // No directives resource on the classpath: nothing to apply and nothing to complain about.
            var problems = new ArrayList<String>();
            eq(0, FeatureDirectives.load(FeatureDirectivesTest.class.getClassLoader(), List.of(jar), FINDER, "macos arm64", problems)
                .contracts().size());
            eq(List.of(), problems);

            // Two different jars of one name: a pin by name cannot say which one it means.
            Files.createDirectories(work.resolve("other"));
            Path twin = Files.write(work.resolve("other/lib-1.0.jar"), new byte[] {4});
            var twins = FeatureDirectives.jarHashes(List.of(jar, twin));
            eq(List.of("artifact lib-1.0.jar has sha256 <several different jars of this name>, contract expects " + HASH),
                verified("artifact lib-1.0.jar " + HASH + "\n", twins).problems);
            eq(FeatureDirectives.jarHashes(List.of(jar)), FeatureDirectives.jarHashes(List.of(jar, jar)));
            Files.delete(twin);
            Files.delete(work.resolve("other"));

            // End to end: directives and the jar they describe are read from a real classpath.
            Path nativeJar = work.resolve("native-1.0.jar");
            try (var out = new JarOutputStream(Files.newOutputStream(nativeJar))) {
                for (String name : List.of("lib-arm64.dylib", "lib-x64.dylib")) {
                    out.putNextEntry(new JarEntry(name));
                    out.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.closeEntry();
                }
            }
            Path generated = Files.createDirectories(work.resolve("generated/META-INF/kmp-graal-native"));
            String text = FeatureDirectives.HEADER + "\ncontract native fallback\nartifact native-1.0.jar "
                + FeatureDirectives.sha256(Files.readAllBytes(nativeJar)) + "\nplatform macos arm64\n"
                + "resource-keep native-1.0.jar lib-arm64.dylib\nresource-exclude native-1.0.jar %s\n";
            for (String excluded : List.of("lib-x64.dylib", "lib-gone.dylib")) {
                Files.writeString(generated.resolve("feature-directives.txt"), text.formatted(excluded));
                try (var loader = new java.net.URLClassLoader(new java.net.URL[] {work.resolve("generated").toUri().toURL()}, null)) {
                    var loaded = FeatureDirectives.load(loader, List.of(nativeJar, work.resolve("generated")), FINDER, "macos arm64", problems);
                    eq(excluded.equals("lib-x64.dylib") ? List.of() : List.of("resource lib-gone.dylib not found in native-1.0.jar"),
                        loaded.contracts().get(0).problems);
                    eq(excluded.equals("lib-x64.dylib"), loaded.excluding("native-1.0.jar", excluded) != null);
                }
            }
            eq(List.of(), problems);
            Files.delete(generated.resolve("feature-directives.txt"));
            Files.delete(generated);
            Files.delete(work.resolve("generated/META-INF"));
            Files.delete(work.resolve("generated"));
            Files.delete(nativeJar);
        } finally {
            Files.deleteIfExists(work.resolve("lib-1.0.jar"));
            Files.deleteIfExists(work.resolve("classes"));
            Files.deleteIfExists(work);
        }
        resources();
        System.out.println("FeatureDirectives: " + checks + " checks passed");
    }
}
