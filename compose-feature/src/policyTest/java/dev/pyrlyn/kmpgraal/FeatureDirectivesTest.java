package dev.pyrlyn.kmpgraal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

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
        contract.verify(hashes, FINDER);
        return contract;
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
            eq(0, FeatureDirectives.load(FeatureDirectivesTest.class.getClassLoader(), List.of(jar), FINDER, problems).contracts().size());
            eq(List.of(), problems);
        } finally {
            Files.deleteIfExists(work.resolve("lib-1.0.jar"));
            Files.deleteIfExists(work.resolve("classes"));
            Files.deleteIfExists(work);
        }
        System.out.println("FeatureDirectives: " + checks + " checks passed");
    }
}
