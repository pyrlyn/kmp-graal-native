package dev.pyrlyn.kmpgraal;

import static dev.pyrlyn.kmpgraal.RegistrationPolicy.ClassRegistration.*;

public final class RegistrationPolicyTest {
    private static int checks;
    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }
    private static void rejects(Runnable action) {
        checks++;
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected IllegalArgumentException");
    }

    public static void main(String[] args) {
        var defaults = RegistrationPolicy.defaults();
        eq(NONE, defaults.classifyClass("app.jar", "MainKt", true));
        eq(JNI_AND_REFLECTION, defaults.classifyClass("skiko.jar", "org.jetbrains.skiko.SkiaLayer", true));
        eq(JNI_AND_REFLECTION, defaults.classifyClass("skia.jar", "org.jetbrains.skia.Canvas", false));
        eq(NONE, defaults.classifyClass("x.jar", "org.jetbrains.skikoish.Foo", true));
        eq(REFLECTION, defaults.classifyClass("runtime.jar", "androidx.compose.runtime.Composer", true));
        eq(NONE, defaults.classifyClass("runtime.jar", "androidx.compose.runtime.Composer", false));
        eq(NONE, defaults.classifyClass("runtime.jar", "androidx.compose.runtime.Foo$$Synthetic", true));
        var policy = defaults.withApplicationPackage("com.example.app").withApplicationJarStem("shared");
        eq(REFLECTION, policy.classifyClass("any.jar", "com.example.app.deep.Foo$Nested", false));
        eq(NONE, policy.classifyClass("any.jar", "com.example.application.Foo", false));
        eq(REFLECTION, policy.classifyClass("shared-desktop-1.0.jar", "MainKt", false));
        eq(REFLECTION, policy.classifyClass("shared.jar", "MainKt", false));
        eq(NONE, policy.classifyClass("sharedish.jar", "MainKt", false));
        eq(NONE, defaults.classifyClass("shared.jar", "MainKt", false));
        eq(JNI_AND_REFLECTION, policy.classifyClass("shared.jar", "org.jetbrains.skia.Canvas", false));
        eq(true, policy.isApplicationClass("shared-desktop-1.0.jar", "MainKt"));
        eq(true, policy.isApplicationClass("any.jar", "com.example.app.Foo"));
        eq(false, policy.isApplicationClass("sharedish.jar", "MainKt"));
        eq(false, defaults.isApplicationClass("runtime.jar", "androidx.compose.runtime.Composer"));
        eq(false, defaults.isApplicationClass("skiko.jar", "org.jetbrains.skiko.SkiaLayer"));
        eq(true, defaults.includeResource("libskiko-macos-arm64.dylib"));
        eq(true, defaults.includeResource("native/libskiko-linux-x64.so.sha256"));
        eq(true, defaults.includeResource("skiko-windows-x64.dll"));
        eq(true, defaults.includeResource("icudtl.dat"));
        eq(true, defaults.includeResource("composeResources/app/drawable/logo.png"));
        eq(false, defaults.includeResource("composeResources/app/"));
        eq(false, defaults.includeResource("unrelated.dll"));
        eq(false, defaults.includeResource("libskiko-x.so.bak"));
        eq("com.example.Foo$Nested", RegistrationPolicy.binaryClassName("com/example/Foo$Nested.class"));
        eq(null, RegistrationPolicy.binaryClassName("META-INF/versions/21/com/example/Foo.class"));
        eq(null, RegistrationPolicy.binaryClassName("module-info.class"));
        eq(null, RegistrationPolicy.binaryClassName("app/data.json"));
        rejects(() -> defaults.withApplicationPackage(""));
        rejects(() -> defaults.withApplicationPackage("com.example."));
        rejects(() -> defaults.withApplicationJarStem("../shared"));
        rejects(() -> defaults.withApplicationJarStem("shared.jar"));
        var awtJni = new java.util.ArrayList<Class<?>>();
        var awtJniMethods = new java.util.ArrayList<java.lang.reflect.Method>();
        eq(1, RegistrationPolicy.registerAwtJni(name -> {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException absent) {
                return null;
            }
        }, awtJni::add, awtJniMethods::add));
        eq(java.util.List.of(Thread.class), awtJni);
        // XToolkit.waitForEvents calls GetStaticMethodID(Thread, "yield", "()V") right after FindClass.
        eq(1, awtJniMethods.size());
        var yieldMethod = awtJniMethods.get(0);
        eq(Thread.class, yieldMethod.getDeclaringClass());
        eq("yield", yieldMethod.getName());
        eq(void.class, yieldMethod.getReturnType());
        eq(0, yieldMethod.getParameterCount());
        eq(true, java.lang.reflect.Modifier.isStatic(yieldMethod.getModifiers()));
        java.util.function.Consumer<java.lang.reflect.Method> noMethod = method -> {
            throw new AssertionError("no method must be registered: " + method);
        };
        eq(1, RegistrationPolicy.registerAwtJni(name -> Object.class, type -> { }, noMethod));
        eq(0, RegistrationPolicy.registerAwtJni(name -> null, type -> {
            throw new AssertionError("absent type must not be registered: " + type);
        }, noMethod));
        eq(0, RegistrationPolicy.registerAwtJni(name -> {
            throw new NoClassDefFoundError(name);
        }, type -> {
            throw new AssertionError("unlinkable type must not be registered: " + type);
        }, noMethod));
        System.out.println("RegistrationPolicy: " + checks + " checks passed");
    }
}
