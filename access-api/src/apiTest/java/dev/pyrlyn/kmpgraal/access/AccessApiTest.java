package dev.pyrlyn.kmpgraal.access;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

/** main()-style checks of the hand-written half of the contract generated code relies on. */
public final class AccessApiTest {
    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    private static void fails(Class<? extends RuntimeException> type, String message, Runnable action) {
        checks++;
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (failure.getClass() != type) throw new AssertionError("Wrong failure type", failure);
            if (!message.equals(failure.getMessage())) {
                throw new AssertionError("expected message=" + message + " actual=" + failure.getMessage());
            }
            return;
        }
        throw new AssertionError("Expected " + type.getName() + ": " + message);
    }

    private static final ParameterAccess NAME = new ParameterAccess("name", String.class, false, false);
    private static final ParameterAccess AGE = new ParameterAccess("age", int.class, false, true);
    private static final ParameterAccess NICK = new ParameterAccess("nick", String.class, true, true);
    private static final List<ParameterAccess> USER = List.of(NAME, AGE, NICK);

    private static void parameters() {
        eq("name", NAME.name());
        eq(String.class, NAME.type());
        eq(false, NAME.isNullable());
        eq(false, NAME.isOptional());
        eq(true, NICK.isNullable());
        eq(true, AGE.isOptional());
        eq("ParameterAccess.DEFAULT", ParameterAccess.DEFAULT.toString());
        fails(NullPointerException.class, "name", () -> new ParameterAccess(null, String.class, false, false));
        fails(NullPointerException.class, "type", () -> new ParameterAccess("x", null, false, false));
    }

    private static void exactMatching() {
        eq(true, ParameterAccess.matches(USER, String.class, int.class, String.class));
        eq(true, ParameterAccess.matches(List.of()));
        // No boxing, widening or supertype matching: each would silently pick another overload.
        eq(false, ParameterAccess.matches(USER, String.class, Integer.class, String.class));
        eq(false, ParameterAccess.matches(USER, CharSequence.class, int.class, String.class));
        eq(false, ParameterAccess.matches(USER, String.class, long.class, String.class));
        eq(false, ParameterAccess.matches(USER, String.class, int.class));
        eq(false, ParameterAccess.matches(USER, String.class, int.class, null));
        fails(NullPointerException.class, "types", () -> ParameterAccess.matches(USER, (Class<?>[]) null));
    }

    private static void defaultMasks() {
        Object keep = ParameterAccess.DEFAULT;
        eq(0, ParameterAccess.defaultMask(USER, new Object[] {"a", 1, "n"}));
        eq(0, ParameterAccess.defaultMask(USER, new Object[] {"a", 1, null}));
        eq(1, ParameterAccess.defaultMask(USER, new Object[] {"a", keep, "n"}));
        eq(2, ParameterAccess.defaultMask(USER, new Object[] {"a", 1, keep}));
        eq(3, ParameterAccess.defaultMask(USER, new Object[] {"a", keep, keep}));
        eq(0, ParameterAccess.defaultMask(List.of(), new Object[0]));
        fails(IllegalArgumentException.class, "Expected 3 arguments, got 2",
            () -> ParameterAccess.defaultMask(USER, new Object[] {"a", 1}));
        fails(IllegalArgumentException.class, "Parameter has no default value: name",
            () -> ParameterAccess.defaultMask(USER, new Object[] {keep, 1, "n"}));
        fails(NullPointerException.class, "Parameter is not nullable: name",
            () -> ParameterAccess.defaultMask(USER, new Object[] {null, 1, "n"}));
        fails(NullPointerException.class, "Parameter is not nullable: age",
            () -> ParameterAccess.defaultMask(USER, new Object[] {"a", null, "n"}));
        fails(NullPointerException.class, "arguments", () -> ParameterAccess.defaultMask(USER, null));

        ParameterAccess[] optional = new ParameterAccess[ParameterAccess.MAX_OPTIONAL + 1];
        Object[] defaults = new Object[optional.length];
        for (int index = 0; index < optional.length; index++) {
            optional[index] = new ParameterAccess("p" + index, int.class, false, true);
            defaults[index] = keep;
        }
        eq(63, ParameterAccess.defaultMask(List.of(optional).subList(0, 6), new Object[] {keep, keep, keep, keep, keep, keep}));
        fails(IllegalArgumentException.class, "More optional parameters than a default mask holds",
            () -> ParameterAccess.defaultMask(List.of(optional), defaults));
    }

    private static final class Sample {
        final String name;
        int age;
        Sample(String name, int age) { this.name = name; this.age = age; }
    }

    private static ConstructorAccess<Sample> sampleConstructor(List<ParameterAccess> parameters, int defaultAge) {
        return new ConstructorAccess<>() {
            @Override public List<ParameterAccess> parameters() { return parameters; }
            @Override public Sample newInstance(Object... arguments) {
                int mask = ParameterAccess.defaultMask(parameters, arguments);
                return new Sample((String) arguments[0], mask == 0 && arguments.length == 2 ? (Integer) arguments[1] : defaultAge);
            }
        };
    }

    private static FunctionAccess sampleFunction(String name, List<ParameterAccess> parameters) {
        return new FunctionAccess() {
            @Override public String name() { return name; }
            @Override public List<ParameterAccess> parameters() { return parameters; }
            @Override public Object invoke(Object receiver, Object... arguments) {
                ParameterAccess.defaultMask(parameters, arguments);
                return name + parameters.size() + ((Sample) receiver).name;
            }
        };
    }

    private static final PropertyAccess AGE_PROPERTY = new PropertyAccess() {
        @Override public String name() { return "age"; }
        @Override public Class<?> type() { return int.class; }
        @Override public boolean isNullable() { return false; }
        @Override public boolean isWritable() { return true; }
        @Override public Object get(Object receiver) { return ((Sample) receiver).age; }
        @Override public void set(Object receiver, Object value) { ((Sample) receiver).age = (Integer) value; }
    };

    private static final TypeAccess<Sample> SAMPLE = new TypeAccess<>() {
        private final List<ConstructorAccess<Sample>> constructors = List.of(
            sampleConstructor(List.of(NAME), 7), sampleConstructor(List.of(NAME, AGE), 9));
        private final List<FunctionAccess> functions = List.of(
            sampleFunction("greet", List.of()), sampleFunction("greet", List.of(NAME)), sampleFunction("greet", List.of(AGE)));
        @Override public String key() { return "sample.Sample"; }
        @Override public Class<Sample> type() { return Sample.class; }
        @Override public Sample objectInstance() { return null; }
        @Override public List<ConstructorAccess<Sample>> constructors() { return constructors; }
        @Override public List<PropertyAccess> properties() { return List.of(AGE_PROPERTY); }
        @Override public List<FunctionAccess> functions() { return functions; }
    };

    private static final FactoryAccess FACTORY = new FactoryAccess() {
        @Override public String key() { return "sample.make"; }
        @Override public List<ParameterAccess> parameters() { return List.of(NAME); }
        @Override public Object create(Object... arguments) { return new Sample((String) arguments[0], 1); }
    };

    private static final AccessRegistry REGISTRY = new AccessRegistry() {
        @Override public int schemaVersion() { return 1; }
        @Override public List<TypeAccess<?>> types() { return List.of(SAMPLE); }
        @Override public TypeAccess<?> find(String key) { return key.equals(SAMPLE.key()) ? SAMPLE : null; }
        @Override public List<FactoryAccess> factories() { return List.of(FACTORY); }
    };

    private static void lookups() {
        eq(SAMPLE, REGISTRY.require("sample.Sample"));
        eq(null, REGISTRY.find("sample.Missing"));
        fails(NoSuchElementException.class, "No generated static access for key sample.Missing",
            () -> REGISTRY.require("sample.Missing"));
        fails(NullPointerException.class, "key", () -> REGISTRY.require(null));

        eq(7, SAMPLE.constructor(String.class).newInstance("a").age);
        eq(3, SAMPLE.constructor(String.class, int.class).newInstance("a", 3).age);
        eq(9, SAMPLE.constructor(String.class, int.class).newInstance("a", ParameterAccess.DEFAULT).age);
        fails(NoSuchElementException.class, "No generated constructor sample.Sample()", SAMPLE::constructor);
        fails(NoSuchElementException.class, "No generated constructor sample.Sample(java.lang.Object, int[])",
            () -> SAMPLE.constructor(Object.class, int[].class));

        Sample instance = new Sample("n", 4);
        eq("greet0n", SAMPLE.function("greet").invoke(instance));
        eq("greet1n", SAMPLE.function("greet", String.class).invoke(instance, "x"));
        eq("greet1n", SAMPLE.function("greet", int.class).invoke(instance, 1));
        fails(NoSuchElementException.class, "No generated function sample.Sample.greet(java.lang.Integer)",
            () -> SAMPLE.function("greet", Integer.class));
        fails(NoSuchElementException.class, "No generated function sample.Sample.missing()",
            () -> SAMPLE.function("missing"));

        PropertyAccess age = SAMPLE.property("age");
        eq(4, age.get(instance));
        age.set(instance, 5);
        eq(5, instance.age);
        fails(NoSuchElementException.class, "No generated property sample.Sample.name", () -> SAMPLE.property("name"));

        eq(FACTORY, REGISTRY.factory("sample.make", String.class));
        fails(NoSuchElementException.class, "No generated factory sample.make()", () -> REGISTRY.factory("sample.make"));
        fails(NoSuchElementException.class, "No generated factory sample.other(java.lang.String)",
            () -> REGISTRY.factory("sample.other", String.class));
    }

    /**
     * The artifact promises reflection-free adapters, so its own class files must not link the
     * reflection or method-handle APIs either. Constant-pool text is enough: a call cannot exist
     * without the owner class name in the pool.
     */
    private static void linksNoReflection(Path classes) throws IOException {
        List<String> forbidden = List.of("java/lang/reflect/", "java/lang/invoke/", "kotlin/reflect/", "forName");
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                for (String token : forbidden) {
                    checks++;
                    if (text.contains(token)) throw new AssertionError(file.getFileName() + " links " + token);
                }
            }
        }
        // Guards the scan itself against an empty or wrong directory.
        eq(true, Files.isRegularFile(classes.resolve("dev/pyrlyn/kmpgraal/access/AccessRegistry.class")));
    }

    public static void main(String[] args) throws IOException {
        parameters();
        exactMatching();
        defaultMasks();
        lookups();
        linksNoReflection(Path.of(args[0]));
        System.out.println("PASS: " + checks + " access API checks");
    }
}
