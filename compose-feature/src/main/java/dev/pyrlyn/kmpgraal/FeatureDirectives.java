package dev.pyrlyn.kmpgraal;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.zip.ZipFile;

/**
 * Exact registration contracts that replace the Feature's blanket registration for a package.
 * A contract is applied only when everything it names is verifiably the code it was written for:
 * pinned jars have the expected SHA-256 and every listed class and member resolves. Otherwise the
 * blanket registration stays (or the build fails, when the contract asks for that), because a
 * member missing from an exact list is a run-time failure, not a build-time one.
 */
final class FeatureDirectives {
    /** Classpath resource, one or more per image; written by the Gradle plugin or by hand. */
    static final String RESOURCE = "META-INF/kmp-graal-native/feature-directives.txt";
    static final String HEADER = "kmp-graal-native-directives 1";
    /** What Skiko's loader appends to a library name; keep in sync with Contract in the Gradle plugin. */
    private static final String CHECKSUM_SUFFIX = ".sha256";
    private static final String AMBIGUOUS = "<several different jars of this name>";

    enum Access { JNI, REFLECTION }

    /** A method or constructor ({@code <init>}) with its JVM descriptor, or a field. */
    record Member(String type, String name, String descriptor) {
        @Override
        public String toString() {
            return type + "#" + name + (descriptor == null ? "" : descriptor.startsWith("(") ? descriptor : ":" + descriptor);
        }
    }

    static final class Contract {
        final String id;
        final String source;
        final boolean failOnMismatch;
        final Map<String, String> artifacts = new LinkedHashMap<>();
        final Map<Access, List<String>> scopes = new LinkedHashMap<>();
        final Set<String> jniClasses = new LinkedHashSet<>();
        final List<Member> jniMethods = new ArrayList<>();
        final List<Member> jniFields = new ArrayList<>();
        final Set<String> expectedClasses = new LinkedHashSet<>();
        final List<Member> expectedMethods = new ArrayList<>();
        final List<Member> expectedFields = new ArrayList<>();
        /** {@code <os> <arch>} the contract was written for; null when it holds on every platform. */
        String platform;
        /** Entry names by pinned jar: together they are every entry the Feature may select there. */
        final Map<String, Set<String>> keptResources = new LinkedHashMap<>();
        final Map<String, Set<String>> excludedResources = new LinkedHashMap<>();
        final List<String> problems = new ArrayList<>();
        final List<Class<?>> resolvedJniClasses = new ArrayList<>();
        final List<Executable> resolvedJniExecutables = new ArrayList<>();
        final List<Field> resolvedJniFields = new ArrayList<>();

        Contract(String id, String source, boolean failOnMismatch) {
            this.id = id;
            this.source = source;
            this.failOnMismatch = failOnMismatch;
            scopes.put(Access.JNI, new ArrayList<>());
            scopes.put(Access.REFLECTION, new ArrayList<>());
        }

        boolean applies() { return problems.isEmpty(); }

        /** Several members of one missing class would otherwise repeat the same line. */
        private void problem(String text) {
            if (!problems.contains(text)) problems.add(text);
        }

        boolean covers(Access access, String className) {
            for (String scope : scopes.get(access)) {
                if (className.startsWith(scope + ".")) return true;
            }
            return false;
        }

        /**
         * @param jarHashes     SHA-256 by jar file name for the image classpath, null when it cannot be read
         * @param finder        the image class loader lookup; null for an absent class
         * @param imagePlatform {@code <os> <arch>} this image is built for
         * @param jarEntry      whether the classpath jar of that file name has that entry
         */
        void verify(Map<String, String> jarHashes, Function<String, Class<?>> finder, String imagePlatform,
                    BiPredicate<String, String> jarEntry) {
            for (var artifact : artifacts.entrySet()) {
                String actual = jarHashes == null ? null : jarHashes.get(artifact.getKey());
                if (actual == null) problem("artifact " + artifact.getKey() + " is not on the image classpath");
                else if (!actual.equals(artifact.getValue())) {
                    problem("artifact " + artifact.getKey() + " has sha256 " + actual + ", contract expects " + artifact.getValue());
                }
            }
            // A changed jar already invalidates the contract; resolving members would only add noise.
            if (!problems.isEmpty()) return;
            if (platform != null && !platform.equals(imagePlatform)) {
                problem("contract is for " + platform + ", this image is built for " + imagePlatform);
            }
            // Which library a loader requests depends on the platform, so an exclusion without one proves nothing.
            if (platform == null && !excludedResources.isEmpty()) problem("resource exclusions need a 'platform' statement");
            for (var listed : List.of(keptResources, excludedResources)) {
                for (var jar : listed.entrySet()) {
                    if (!artifacts.containsKey(jar.getKey())) {
                        problem("resources of " + jar.getKey() + " are listed, but the contract does not pin that jar");
                        continue;
                    }
                    for (String entry : jar.getValue()) {
                        if (!jarEntry.test(jar.getKey(), entry)) problem("resource " + entry + " not found in " + jar.getKey());
                    }
                }
            }
            for (var jar : excludedResources.entrySet()) {
                for (String entry : jar.getValue()) {
                    if (keptResources.getOrDefault(jar.getKey(), Set.of()).contains(entry)) {
                        problem("resource " + entry + " of " + jar.getKey() + " is both kept and excluded");
                    }
                }
            }
            requireWholeChecksumPairs(keptResources, excludedResources, "kept", "excluded");
            requireWholeChecksumPairs(excludedResources, keptResources, "excluded", "kept");
            var jniTypes = new LinkedHashSet<Class<?>>();
            for (String name : jniClasses) {
                Class<?> type = find(finder, name);
                if (type != null) jniTypes.add(type);
            }
            for (Member member : jniMethods) {
                Executable executable = executable(finder, member);
                if (executable == null) continue;
                resolvedJniExecutables.add(executable);
                // JNI resolves an inherited member through the class named in the lookup.
                jniTypes.add(find(finder, member.type()));
                jniTypes.add(executable.getDeclaringClass());
            }
            for (Member member : jniFields) {
                Field field = field(finder, member);
                if (field == null) continue;
                resolvedJniFields.add(field);
                jniTypes.add(find(finder, member.type()));
                jniTypes.add(field.getDeclaringClass());
            }
            resolvedJniClasses.addAll(jniTypes);
            for (String name : expectedClasses) find(finder, name);
            // Reflection metadata registers a member only on its declaring class: an inherited
            // member listed on a subclass would be skipped by Native Image without a word.
            for (Member member : expectedMethods) {
                Executable executable = executable(finder, member);
                if (executable != null) requireDeclared(member, executable.getDeclaringClass());
            }
            for (Member member : expectedFields) {
                Field field = field(finder, member);
                if (field != null) requireDeclared(member, field.getDeclaringClass());
            }
        }

        /** A library and its checksum file are requested together: both stay or both go. */
        private void requireWholeChecksumPairs(Map<String, Set<String>> libraries, Map<String, Set<String>> checksums,
                                               String libraryIs, String checksumIs) {
            for (var jar : libraries.entrySet()) {
                for (String entry : jar.getValue()) {
                    if (checksums.getOrDefault(jar.getKey(), Set.of()).contains(entry + CHECKSUM_SUFFIX)) {
                        problem("resource " + entry + " of " + jar.getKey() + " is " + libraryIs + ", but its checksum "
                            + entry + CHECKSUM_SUFFIX + " is " + checksumIs);
                    }
                }
            }
        }

        private void requireDeclared(Member member, Class<?> declaring) {
            if (!declaring.getName().equals(member.type())) {
                problem(member + " is declared by " + declaring.getName() + "; list it on that class");
            }
        }

        private Class<?> find(Function<String, Class<?>> finder, String name) {
            // Array classes are spelled as in reachability metadata ("java.lang.String[]"); a class
            // loader lookup only knows the element type.
            if (name.endsWith("[]")) {
                Class<?> component = find(finder, name.substring(0, name.length() - 2));
                return component == null ? null : component.arrayType();
            }
            Class<?> type;
            try {
                type = finder.apply(name);
            } catch (LinkageError unresolved) {
                problem("class " + name + " cannot be linked: " + unresolved);
                return null;
            }
            if (type == null) problem("class " + name + " not found");
            return type;
        }

        private Executable executable(Function<String, Class<?>> finder, Member member) {
            Class<?> type = find(finder, member.type());
            if (type == null) return null;
            try {
                if (member.name().equals("<init>")) {
                    for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                        if (descriptor(void.class, constructor.getParameterTypes()).equals(member.descriptor())) return constructor;
                    }
                } else {
                    // Declared first, then inherited: a lookup may name a subclass of the declaring class.
                    for (Class<?> current : hierarchy(type)) {
                        for (Method method : current.getDeclaredMethods()) {
                            if (method.getName().equals(member.name())
                                && descriptor(method.getReturnType(), method.getParameterTypes()).equals(member.descriptor())) return method;
                        }
                    }
                }
            } catch (LinkageError unresolved) {
                problem("members of " + member.type() + " cannot be enumerated: " + unresolved);
                return null;
            }
            problem("method " + member + " not found");
            return null;
        }

        private Field field(Function<String, Class<?>> finder, Member member) {
            Class<?> type = find(finder, member.type());
            if (type == null) return null;
            try {
                for (Class<?> current : hierarchy(type)) {
                    for (Field field : current.getDeclaredFields()) {
                        if (field.getName().equals(member.name())
                            && (member.descriptor() == null || field.getType().descriptorString().equals(member.descriptor()))) return field;
                    }
                }
            } catch (LinkageError unresolved) {
                problem("fields of " + member.type() + " cannot be enumerated: " + unresolved);
                return null;
            }
            problem("field " + member + " not found");
            return null;
        }
    }

    record Parsed(List<Contract> contracts, List<String> problems) {}

    private final List<Contract> contracts;

    FeatureDirectives(List<Contract> contracts) {
        this.contracts = List.copyOf(contracts);
    }

    List<Contract> contracts() { return contracts; }

    /** The applied contract that replaces blanket registration of this class, or null. */
    Contract exact(Access access, String className) {
        for (Contract contract : contracts) {
            if (contract.applies() && contract.covers(access, className)) return contract;
        }
        return null;
    }

    /** The applied contract that proves this jar entry is never requested in this image, or null. */
    Contract excluding(String jarName, String entryName) {
        for (Contract contract : contracts) {
            if (contract.applies() && contract.excludedResources.getOrDefault(jarName, Set.of()).contains(entryName)) return contract;
        }
        return null;
    }

    /**
     * Call for every resource the Feature selects, before the first {@link #excluding}. A selected
     * entry that a contract for the same jar does not mention means its list is not the whole jar,
     * so that contract excludes nothing.
     */
    void requireListed(String jarName, String entryName) {
        for (Contract contract : contracts) {
            if (!contract.applies() || !contract.excludedResources.containsKey(jarName)) continue;
            if (!contract.excludedResources.get(jarName).contains(entryName)
                && !contract.keptResources.getOrDefault(jarName, Set.of()).contains(entryName)) {
                contract.problem("resource " + entryName + " of " + jarName + " is selected by the Feature but not listed");
            }
        }
    }

    /**
     * {@code <os> <arch>} in the spelling contracts use; keep in sync with ReachabilityTasks in the
     * Gradle plugin. Unknown names pass through, so they match no contract.
     */
    static String platform(String osName, String archName) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) os = "macos";
        else if (os.contains("win")) os = "windows";
        else if (os.contains("linux")) os = "linux";
        String arch = switch (archName.toLowerCase(Locale.ROOT)) {
            case "aarch64", "arm64" -> "arm64";
            case "x86_64", "amd64" -> "x64";
            default -> archName.toLowerCase(Locale.ROOT);
        };
        return os + " " + arch;
    }

    /**
     * Line format, one statement per line, {@code #} comments:
     * <pre>
     * kmp-graal-native-directives 1
     * contract &lt;id&gt; fallback|fail
     * artifact &lt;jar file name&gt; &lt;sha256&gt;
     * scope jni|reflection &lt;package&gt;
     * jni-class &lt;class&gt;
     * jni-method &lt;class&gt; &lt;name&gt; &lt;descriptor&gt;
     * jni-field &lt;class&gt; &lt;name&gt; &lt;descriptor&gt;
     * expect-class &lt;class&gt;
     * expect-method &lt;class&gt; &lt;name&gt; &lt;descriptor&gt;
     * expect-field &lt;class&gt; &lt;name&gt;
     * platform &lt;os&gt; &lt;arch&gt;
     * resource-keep &lt;jar file name&gt; &lt;entry&gt;
     * resource-exclude &lt;jar file name&gt; &lt;entry&gt;
     * </pre>
     * {@code jni-*} members are registered by the Feature. {@code expect-*} members are registered
     * by metadata elsewhere and only verified here, since Native Image silently skips metadata
     * for a member that does not exist. {@code resource-exclude} entries of a pinned jar are not
     * embedded by the Feature; {@code resource-keep} names the entries of that jar it still embeds.
     * An unreadable file yields no contract at all.
     */
    static Parsed parse(String source, String text) {
        var contracts = new ArrayList<Contract>();
        var problems = new ArrayList<String>();
        Contract current = null;
        boolean header = false;
        int number = 0;
        for (String raw : text.split("\n", -1)) {
            number++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (!header) {
                if (!line.equals(HEADER)) {
                    problems.add(source + ": unsupported directives format '" + line + "', expected '" + HEADER + "'");
                    return new Parsed(List.of(), problems);
                }
                header = true;
                continue;
            }
            String[] words = line.split(" ");
            String problem = null;
            if (words[0].equals("contract")) {
                if (words.length == 3 && (words[2].equals("fallback") || words[2].equals("fail"))) {
                    current = new Contract(words[1], source, words[2].equals("fail"));
                    contracts.add(current);
                } else problem = "expected 'contract <id> fallback|fail'";
            } else if (current == null) {
                problem = "statement before the first contract";
            } else {
                problem = statement(current, words);
            }
            if (problem != null) {
                // One unreadable line means the list may be incomplete, so nothing from this file is trusted.
                problems.add(source + ":" + number + ": " + problem + ": " + line);
                return new Parsed(List.of(), problems);
            }
        }
        if (!header) problems.add(source + ": empty directives file");
        return new Parsed(contracts, problems);
    }

    private static String statement(Contract contract, String[] words) {
        switch (words[0]) {
            case "artifact" -> {
                if (words.length != 3 || !words[2].matches("[0-9a-f]{64}")) return "expected 'artifact <jar> <sha256>'";
                contract.artifacts.put(words[1], words[2]);
            }
            case "scope" -> {
                if (words.length != 3 || !(words[1].equals("jni") || words[1].equals("reflection"))) return "expected 'scope jni|reflection <package>'";
                contract.scopes.get(words[1].equals("jni") ? Access.JNI : Access.REFLECTION).add(words[2]);
            }
            case "jni-class", "expect-class" -> {
                if (words.length != 2) return "expected '" + words[0] + " <class>'";
                (words[0].equals("jni-class") ? contract.jniClasses : contract.expectedClasses).add(words[1]);
            }
            case "jni-method", "expect-method" -> {
                if (words.length != 4 || !words[3].startsWith("(")) return "expected '" + words[0] + " <class> <name> <descriptor>'";
                (words[0].equals("jni-method") ? contract.jniMethods : contract.expectedMethods).add(new Member(words[1], words[2], words[3]));
            }
            case "jni-field" -> {
                if (words.length != 4) return "expected 'jni-field <class> <name> <descriptor>'";
                contract.jniFields.add(new Member(words[1], words[2], words[3]));
            }
            case "expect-field" -> {
                if (words.length != 3) return "expected 'expect-field <class> <name>'";
                contract.expectedFields.add(new Member(words[1], words[2], null));
            }
            case "platform" -> {
                if (words.length != 3 || contract.platform != null) return "expected one 'platform <os> <arch>'";
                contract.platform = words[1] + " " + words[2];
            }
            case "resource-keep", "resource-exclude" -> {
                if (words.length != 3) return "expected '" + words[0] + " <jar> <entry>'";
                (words[0].equals("resource-keep") ? contract.keptResources : contract.excludedResources)
                    .computeIfAbsent(words[1], ignored -> new LinkedHashSet<>()).add(words[2]);
            }
            default -> {
                return "unknown statement";
            }
        }
        return null;
    }

    /** Reads and verifies every directives resource of the image. Problems are returned, not thrown. */
    static FeatureDirectives load(ClassLoader loader, List<Path> classPath, Function<String, Class<?>> finder,
                                  String imagePlatform, List<String> problems) {
        var contracts = new ArrayList<Contract>();
        try {
            var resources = loader.getResources(RESOURCE);
            int index = 0;
            while (resources.hasMoreElements()) {
                var url = resources.nextElement();
                String text;
                try (InputStream in = url.openStream()) {
                    text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                // The URL is machine-specific; the position among the resources is not.
                var parsed = parse(RESOURCE + "[" + index++ + "]", text);
                problems.addAll(parsed.problems());
                contracts.addAll(parsed.contracts());
            }
        } catch (IOException unreadable) {
            problems.add("cannot read " + RESOURCE + ": " + unreadable);
            return new FeatureDirectives(List.of());
        }
        Map<String, String> hashes = null;
        if (contracts.stream().anyMatch(contract -> !contract.artifacts.isEmpty())) {
            try {
                hashes = jarHashes(classPath);
            } catch (IOException unreadable) {
                problems.add("cannot hash the image classpath: " + unreadable);
            }
        }
        for (Contract contract : contracts) contract.verify(hashes, finder, imagePlatform, (jar, entry) -> jarEntry(classPath, jar, entry));
        return new FeatureDirectives(contracts);
    }

    private static boolean jarEntry(List<Path> classPath, String jarName, String entryName) {
        for (Path path : classPath) {
            if (!Files.isRegularFile(path) || !path.getFileName().toString().equals(jarName)) continue;
            try (var zip = new ZipFile(path.toFile())) {
                return zip.getEntry(entryName) != null;
            } catch (IOException unreadable) {
                return false;
            }
        }
        return false;
    }

    static Map<String, String> jarHashes(List<Path> classPath) throws IOException {
        var hashes = new LinkedHashMap<String, String>();
        for (Path path : classPath) {
            if (!Files.isRegularFile(path) || !path.getFileName().toString().endsWith(".jar")) continue;
            // Two different jars of one name cannot be told apart by a contract, so neither matches a pin.
            hashes.merge(path.getFileName().toString(), sha256(Files.readAllBytes(path)),
                (first, second) -> first.equals(second) ? first : AMBIGUOUS);
        }
        return hashes;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String descriptor(Class<?> returnType, Class<?>[] parameterTypes) {
        return MethodType.methodType(returnType, parameterTypes).toMethodDescriptorString();
    }

    /** The class, its superclasses, then every interface: the order member lookup falls back in. */
    private static List<Class<?>> hierarchy(Class<?> type) {
        var result = new LinkedHashSet<Class<?>>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) result.add(current);
        for (Class<?> current : List.copyOf(result)) interfaces(current, result);
        return List.copyOf(result);
    }

    private static void interfaces(Class<?> type, Set<Class<?>> result) {
        for (Class<?> parent : type.getInterfaces()) {
            if (result.add(parent)) interfaces(parent, result);
        }
    }
}
