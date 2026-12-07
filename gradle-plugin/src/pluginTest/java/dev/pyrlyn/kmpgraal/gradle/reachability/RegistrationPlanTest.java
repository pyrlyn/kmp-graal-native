package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.pyrlyn.kmpgraal.gradle.reachability.RegistrationPlan.Inputs;
import dev.pyrlyn.kmpgraal.gradle.reachability.RegistrationPlan.Mode;

/** main()-style checks for contracts, the registration plan and what it generates. */
public final class RegistrationPlanTest {
    private static final String HASH = "a".repeat(64);
    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + "\n  actual=" + actual);
        }
    }

    private static final String JNI_CONTRACT = """
        {"schema": 1, "profile": "native-1.0", "version": "1.0",
         "source": {"repository": "https://example.org/native", "commit": "abc"},
         "artifacts": [{"name": "native-1.0.jar", "sha256": "%s"},
                       {"name": "native-runtime-linux-x64-1.0.jar", "sha256": "%s", "os": "linux", "arch": "x64"}],
         "replaces": ["org.example.nat"],
         "types": [
           {"type": "org.example.nat.Handle", "platforms": ["all"], "evidence": ["src/handle.cc:10"],
            "methods": [{"name": "<init>", "descriptor": "(J)V", "static": false, "evidence": ["src/handle.cc:11"]},
                        {"name": "run", "descriptor": "(I[Ljava/lang/String;)I"},
                        {"name": "run", "descriptor": "()V"}],
            "fields": [{"name": "_ptr", "descriptor": "J"}]},
           {"type": "java.lang.String[]", "methods": [], "fields": []},
           {"type": "org.example.nat.WindowsOnly", "platforms": ["windows"], "methods": [{"name": "show", "descriptor": "()V"}]}],
         "unresolved": []}
        """.formatted(HASH, HASH);

    private static final String REFLECTION_CONTRACT = """
        {"schema": 1, "profile": "app", "access": "reflection", "replaces": ["com.example.app"],
         "types": [
           {"type": "com.example.app.Plugin$Impl", "callers": ["com.example.app.Host"],
            "methods": [{"name": "<init>", "descriptor": "()V"},
                        {"name": "run", "descriptor": "(Ljava/lang/String;[[I)V"},
                        {"name": "describe", "descriptor": "()Ljava/lang/String;", "access": "query"}],
            "fields": [{"name": "state"}, {"name": "seen", "access": "query"}]},
           {"type": "com.example.app.Optional", "callers": ["com.example.app.Gate", "com.example.app.Host"],
            "methods": [{"name": "<init>", "descriptor": "()V"}]},
           {"type": "com.example.app.Plain"}]}
        """;

    public static void main(String[] args) throws java.io.IOException {
        descriptors();
        contractValidation();
        planModes();
        mismatchFallsBack();
        decisions();
        resources();
        bundledProfiles();
        System.out.println("RegistrationPlan: " + checks + " checks passed");
    }

    private static void descriptors() {
        eq(List.of(), Descriptors.parameterTypes("()V"));
        eq(List.of("int", "java.lang.String[]", "long[][]", "a.Outer$Inner"), Descriptors.parameterTypes("(I[Ljava/lang/String;[[JLa/Outer$Inner;)Z"));
        for (String invalid : List.of("", "I", "(", "(I", "(V)V", "(L;)V", "(Ljava/lang/String)V", "()", "()[V", "()VV", "(Q)V")) {
            eq(null, Descriptors.parameterTypes(invalid));
        }
        eq(true, Descriptors.isField("[Ljava/lang/Object;"));
        eq(false, Descriptors.isField("V"));
        eq(false, Descriptors.isField("JJ"));
    }

    private static void contractValidation() {
        var jni = Contract.parse("native.json", JNI_CONTRACT);
        eq(List.of(), jni.problems());
        eq("native-1.0", jni.id());
        eq(Contract.Access.JNI, jni.access());
        eq(3, jni.types().size());
        // Overloads are distinct members.
        eq(List.of("(J)V", "(I[Ljava/lang/String;)I", "()V"), jni.types().get(0).methods().stream().map(Contract.Member::descriptor).toList());
        eq(List.of(), Contract.parse("app.json", REFLECTION_CONTRACT).problems());

        // Nothing is half-read: any problem rejects the whole contract.
        eq(List.of("unsupported schema 2, expected 1"), problems("{\"schema\": 2, \"profile\": \"p\"}"));
        eq(List.of("unknown key 'futureRules'"), problems("{\"schema\": 1, \"profile\": \"p\", \"futureRules\": []}"));
        eq(List.of("'profile' must be an identifier without whitespace"), problems("{\"schema\": 1, \"profile\": \"a b\"}"));
        eq(List.of("'access' must be jni, reflection or resources"), problems("{\"schema\": 1, \"profile\": \"p\", \"access\": \"all\"}"));
        eq(List.of("'replaces' entry is not a package: org.example.*"), problems("{\"schema\": 1, \"profile\": \"p\", \"replaces\": [\"org.example.*\"]}"));
        eq(List.of("a.B: method run has no valid JVM descriptor: (int)void"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", \"methods\": [{\"name\": \"run\", \"descriptor\": \"(int)void\"}]}]}"));
        eq(List.of("a.B: field _ptr has no valid JVM descriptor: null"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", \"fields\": [{\"name\": \"_ptr\"}]}]}"));
        eq(List.of("unresolved lookup: {\"site\": \"x.cc:1\", \"reason\": \"computed name\"}"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"unresolved\": [{\"site\": \"x.cc:1\", \"reason\": \"computed name\"}]}"));
        eq(true, problems("{ not json").get(0).startsWith("not a JSON document"));
        eq(List.of("artifact needs a file name without whitespace and a lowercase sha256: {\"name\": \"x.jar\", \"sha256\": \"ABC\"}"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", \"sha256\": \"ABC\"}]}"));
    }

    private static List<String> problems(String json) {
        return Contract.parse("c.json", json).problems();
    }

    private static Inputs inputs(Mode mode, Integer javaRelease, Map<String, String> hashes, Map<String, Object> inventory) {
        return new Inputs(mode, "macos", "arm64", javaRelease, true, false, hashes,
            List.of(Contract.parse("native.json", JNI_CONTRACT), Contract.parse("app.json", REFLECTION_CONTRACT)), inventory);
    }

    private static void planModes() {
        var hashes = Map.of("native-1.0.jar", HASH);
        // Only optimized mode generates anything; the other two cannot change an image build.
        var compatibility = RegistrationPlan.build(inputs(Mode.COMPATIBILITY, 25, hashes, null));
        eq(Map.of(), compatibility.generated());
        eq("ignored", status(compatibility, 0));
        var audit = RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, null));
        eq(Map.of(), audit.generated());
        eq("would-apply", status(audit, 0));
        eq("UNKNOWN", audit.document().get("decisions"));

        var optimized = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, null));
        eq("applied", status(optimized, 0));
        eq("{types=2, methods=3, fields=1, typesOfOtherPlatforms=1}", Json.object(contract(optimized, 0).get("exact")).toString());
        // The Linux runtime jar is not required on macOS; the Windows-only type is not emitted.
        eq("""
            kmp-graal-native-directives 1
            contract native-1.0 fallback
            artifact native-1.0.jar %s
            scope jni org.example.nat
            jni-class org.example.nat.Handle
            jni-method org.example.nat.Handle <init> (J)V
            jni-method org.example.nat.Handle run (I[Ljava/lang/String;)I
            jni-method org.example.nat.Handle run ()V
            jni-field org.example.nat.Handle _ptr J
            jni-class java.lang.String[]
            contract app fallback
            scope reflection com.example.app
            expect-class com.example.app.Plugin$Impl
            expect-method com.example.app.Plugin$Impl <init> ()V
            expect-method com.example.app.Plugin$Impl run (Ljava/lang/String;[[I)V
            expect-method com.example.app.Plugin$Impl describe ()Ljava/lang/String;
            expect-field com.example.app.Plugin$Impl state
            expect-field com.example.app.Plugin$Impl seen
            expect-class com.example.app.Optional
            expect-method com.example.app.Optional <init> ()V
            expect-class com.example.app.Plain
            """.formatted(HASH), optimized.generated().get(RegistrationPlan.DIRECTIVES_PATH));
        // Queried members need only the type entry; one entry per caller carries it as condition.
        eq("""
            {
              "reflection": [
                {
                  "condition": {"typeReached": "com.example.app.Host"},
                  "type": "com.example.app.Plugin$Impl",
                  "methods": [
                    {"name": "<init>", "parameterTypes": []},
                    {"name": "run", "parameterTypes": ["java.lang.String", "int[][]"]}
                  ],
                  "fields": [
                    {"name": "state"}
                  ]
                },
                {
                  "condition": {"typeReached": "com.example.app.Gate"},
                  "type": "com.example.app.Optional",
                  "methods": [
                    {"name": "<init>", "parameterTypes": []}
                  ]
                },
                {
                  "condition": {"typeReached": "com.example.app.Host"},
                  "type": "com.example.app.Optional",
                  "methods": [
                    {"name": "<init>", "parameterTypes": []}
                  ]
                },
                {"type": "com.example.app.Plain"}
              ]
            }
            """, optimized.generated().get(RegistrationPlan.METADATA_PATH));
        eq(true, optimized.generated().get(RegistrationPlan.PROVENANCE_PATH).contains("\"owner\": \"generated\""));
        eq(optimized.generated(), RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, null)).generated());

        // Before JDK 23 the condition is not understood: the same rules, unconditional, plus a note.
        var old = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 21, hashes, null));
        eq(false, old.generated().get(RegistrationPlan.METADATA_PATH).contains("typeReached"));
        eq(true, Json.array(old.document().get("unknown")).stream().anyMatch(item -> item.toString().startsWith("typeReached conditions omitted")));
        eq(false, RegistrationPlan.build(inputs(Mode.OPTIMIZED, null, hashes, null)).generated().get(RegistrationPlan.METADATA_PATH).contains("typeReached"));

        String markdown = RegistrationPlan.markdown(optimized.document());
        eq(true, markdown.contains("| `native-1.0` | jni | applied | org.example.nat | 2 | 3 | 1 |"));
        eq(true, markdown.contains("- `" + RegistrationPlan.DIRECTIVES_PATH + "`"));
    }

    private static void mismatchFallsBack() {
        // A different jar, a missing jar or a disabled Feature: the contract changes nothing.
        var changed = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, Map.of("native-1.0.jar", "b".repeat(64)), null));
        eq("not-applicable", status(changed, 0));
        eq(List.of("artifact native-1.0.jar has sha256 " + "b".repeat(64) + ", contract expects " + HASH), contract(changed, 0).get("problems"));
        eq(false, changed.generated().get(RegistrationPlan.DIRECTIVES_PATH).contains("native-1.0"));
        eq("not-applicable", status(RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, Map.of(), null)), 0));
        var noFeature = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, false, false, Map.of("native-1.0.jar", HASH),
            List.of(Contract.parse("native.json", JNI_CONTRACT)), null));
        eq("not-applicable", status(noFeature, 0));
        eq(Map.of(), noFeature.generated());
        var rejected = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, true, Map.of(),
            List.of(Contract.parse("bad.json", "{\"schema\": 9}"), Contract.parse("app.json", REFLECTION_CONTRACT), Contract.parse("copy.json", REFLECTION_CONTRACT)), null));
        eq("rejected", status(rejected, 0));
        eq("applied", status(rejected, 1));
        eq(List.of("another contract with id app was read first"), contract(rejected, 2).get("problems"));
        eq(true, rejected.generated().get(RegistrationPlan.DIRECTIVES_PATH).contains("contract app fail\n"));
        eq(true, RegistrationPlan.markdown(rejected.document()).contains("`bad.json` is rejected, blanket registration stays:"));
    }

    private static void decisions() {
        var rules = List.of(
            rule("jni.type", "org.example.nat.Handle", null, "feature", null),
            rule("jni.invoke", "org.example.nat.Handle", "*declared-executables", "feature", null),
            rule("jni.invoke", "org.example.nat.Unlisted", "*declared-executables", "feature", null),
            // Reflection of the same class is another access kind and stays with the Feature.
            rule("reflection.query", "org.example.nat.Handle", "*declared-executables", "feature", null),
            rule("reflection.invoke", "com.example.app.Plugin$Impl", "*declared-executables", "feature", null),
            // Same type and kind, but not the Feature's rule: never touched.
            rule("jni.type", "org.example.nat.Handle", null, "trace", null),
            rule("reflection.type", "com.example.app.Plain", null, "application", null),
            rule("jni.invoke", "org.example.nat.Handle", "run()", "feature", "contract native-1.0"),
            rule("unknown", "futureSection", null, "library", null));
        var inventory = new LinkedHashMap<String, Object>();
        inventory.put("feature", Map.of("class", "example.Feature"));
        inventory.put("rules", rules);
        var hashes = Map.of("native-1.0.jar", HASH);
        var plan = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, inventory));
        var decisions = Json.object(plan.document().get("decisions"));
        eq(List.of(
            "replaced feature jni.invoke 2", "replaced feature jni.type 1", "replaced feature reflection.invoke 1",
            "retained application reflection.type 1", "retained feature jni.invoke 1", "retained feature reflection.query 1",
            "retained library unknown 1", "retained trace jni.type 1"),
            Json.array(decisions.get("summary")).stream().map(Json::object)
                .map(row -> row.get("status") + " " + row.get("owner") + " " + row.get("kind") + " " + row.get("rules")).toList());
        eq(1, decisions.get("duplicateRules"));
        eq(4, Json.array(decisions.get("rules")).size());
        eq("{kind=jni.invoke, type=org.example.nat.Unlisted, member=*declared-executables, status=replaced, contract=native-1.0}",
            Json.array(decisions.get("rules")).get(2).toString());

        var audit = Json.object(RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, inventory)).document().get("decisions"));
        eq("replaceable", Json.object(Json.array(audit.get("rules")).get(0)).get("status"));
        var compatibility = Json.object(RegistrationPlan.build(inputs(Mode.COMPATIBILITY, 25, hashes, inventory)).document().get("decisions"));
        eq(List.of(), compatibility.get("rules"));
        eq(true, Json.array(compatibility.get("summary")).stream().allMatch(row -> "retained".equals(Json.object(row).get("status"))));

        // An inventory without a Feature report cannot say which Feature rules are affected.
        inventory.put("feature", "UNKNOWN");
        eq(true, Json.array(RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, inventory)).document().get("unknown")).stream()
            .anyMatch(item -> item.toString().startsWith("rules of the hosted Feature")));
    }

    private static final String RESOURCES_CONTRACT = """
        {"schema": 1, "profile": "native-resources", "access": "resources",
         "artifacts": [{"name": "native-runtime-macos-arm64-1.0.jar", "sha256": "%s", "os": "macos", "arch": "arm64"},
                       {"name": "native-runtime-linux-x64-1.0.jar", "sha256": "%s", "os": "linux", "arch": "x64"}],
         "resources": [
           {"artifact": "native-runtime-macos-arm64-1.0.jar", "os": "macos", "arch": "arm64",
            "keep": ["libnative-arm64.dylib"],
            "exclude": [{"name": "libnative-x64.dylib", "bytes": 10, "reason": "never requested on arm64", "evidence": ["Loader.kt:6"]}]},
           {"artifact": "native-runtime-linux-x64-1.0.jar", "os": "linux", "arch": "x64", "keep": ["libnative-x64.so"], "exclude": []}],
         "unresolved": []}
        """.formatted(HASH, HASH);

    private static void resources() {
        var contract = Contract.parse("resources.json", RESOURCES_CONTRACT);
        eq(List.of(), contract.problems());
        eq(Contract.Access.RESOURCES, contract.access());
        var hashes = Map.of("native-runtime-macos-arm64-1.0.jar", HASH);
        var rules = List.of(
            resourceRule("libnative-arm64.dylib", "native-runtime-macos-arm64-1.0.jar", "feature"),
            resourceRule("libnative-x64.dylib", "native-runtime-macos-arm64-1.0.jar", "feature"),
            // The same entry name from another jar, or registered by someone else, is not the contract's.
            resourceRule("libnative-x64.dylib", "other.jar", "feature"),
            resourceRule("libnative-x64.dylib", "app-metadata", "application"));
        var inventory = new LinkedHashMap<String, Object>();
        inventory.put("feature", Map.of("class", "example.Feature"));
        inventory.put("rules", rules);
        var plan = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, List.of(contract), inventory));
        eq("applied", status(plan, 0));
        eq("[{artifact=native-runtime-macos-arm64-1.0.jar, keep=[libnative-arm64.dylib], exclude=[libnative-x64.dylib]}]",
            contract(plan, 0).get("resources").toString());
        eq("""
            kmp-graal-native-directives 1
            contract native-resources fallback
            artifact native-runtime-macos-arm64-1.0.jar %s
            platform macos arm64
            resource-keep native-runtime-macos-arm64-1.0.jar libnative-arm64.dylib
            resource-exclude native-runtime-macos-arm64-1.0.jar libnative-x64.dylib
            """.formatted(HASH), plan.generated().get(RegistrationPlan.DIRECTIVES_PATH));
        var decisions = Json.object(plan.document().get("decisions"));
        eq(List.of("replaced feature resource.glob 1", "retained application resource.glob 1", "retained feature resource.glob 2"),
            Json.array(decisions.get("summary")).stream().map(Json::object)
                .map(row -> row.get("status") + " " + row.get("owner") + " " + row.get("kind") + " " + row.get("rules")).toList());
        eq("a contract shows that this image never requests the entry", Json.object(Json.array(decisions.get("summary")).get(0)).get("reason"));
        eq(true, RegistrationPlan.markdown(plan.document()).contains(
            "`native-resources`, `native-runtime-macos-arm64-1.0.jar`: keeps `libnative-arm64.dylib`; does not embed `libnative-x64.dylib`."));

        // A platform the contract says nothing about, or one whose jar is different, keeps every resource.
        var windows = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "windows", "x64", 25, true, false, hashes, List.of(contract), null));
        eq("not-applicable", status(windows, 0));
        eq(List.of("no resources entry for windows x64"), contract(windows, 0).get("problems"));
        eq("not-applicable", status(RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false,
            Map.of("native-runtime-macos-arm64-1.0.jar", "b".repeat(64)), List.of(contract), null)), 0));
        eq(Map.of(), RegistrationPlan.build(new Inputs(Mode.AUDIT, "macos", "arm64", 25, true, false, hashes, List.of(contract), null)).generated());

        String head = "{\"schema\": 1, \"profile\": \"r\", \"access\": \"resources\", \"artifacts\": "
            + "[{\"name\": \"n.jar\", \"sha256\": \"" + HASH + "\", \"os\": \"macos\", \"arch\": \"arm64\"}], ";
        eq(List.of("resources of n.jar: the contract does not pin that artifact for macos x64"),
            problems(head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"x64\"}]}"));
        eq(List.of("n.jar: a.so is excluded without 'evidence'"), problems(head
            + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"arm64\", \"exclude\": [{\"name\": \"a.so\"}]}]}"));
        eq(List.of("n.jar: a.so is both kept and excluded"), problems(head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", "
            + "\"arch\": \"arm64\", \"keep\": [\"a.so\"], \"exclude\": [{\"name\": \"a.so\", \"evidence\": [\"x\"]}]}]}"));
        eq(List.of("resources entry needs 'artifact', 'os' and 'arch': {\"artifact\": \"n.jar\"}"),
            problems(head + "\"resources\": [{\"artifact\": \"n.jar\"}]}"));
        eq(List.of("a resources contract lists 'resources' only, and no other contract lists them"),
            problems(head + "\"replaces\": [\"a.b\"], \"resources\": []}"));
        eq(List.of("a resources contract lists 'resources' only, and no other contract lists them"), problems(
            "{\"schema\": 1, \"profile\": \"j\", \"artifacts\": [{\"name\": \"n.jar\", \"sha256\": \"" + HASH + "\", \"os\": \"macos\", "
            + "\"arch\": \"arm64\"}], \"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"arm64\"}]}"));
    }

    private static Map<String, Object> resourceRule(String name, String jar, String owner) {
        var json = rule("resource.glob", name, null, owner, null);
        json.put("entry", jar);
        return json;
    }

    /** Every profile the index ships must be acceptable as it is; a rejected one would silently do nothing. */
    private static void bundledProfiles() throws java.io.IOException {
        String base = "/dev/pyrlyn/kmpgraal/gradle/profiles/";
        var names = resource(base + "index.txt").lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        eq(List.of("skiko-jni-0.150.2.json", "skiko-resources-0.150.2.json"), names);
        var skiko = Contract.parse("bundled:skiko-jni-0.150.2.json", resource(base + names.get(0)));
        eq(List.of(), skiko.problems());
        eq(Contract.Access.JNI, skiko.access());
        eq(List.of("org.jetbrains.skiko", "org.jetbrains.skia"), skiko.replaces());
        eq(60, skiko.types().size());
        eq(65, skiko.types().stream().mapToInt(type -> type.methods().size()).sum());
        eq(33, skiko.types().stream().mapToInt(type -> type.fields().size()).sum());
        // macOS arm64 needs the common jar and its own runtime jar, not those of other platforms.
        var hashes = new LinkedHashMap<String, String>();
        for (var artifact : skiko.artifacts()) if (artifact.appliesTo("macos", "arm64")) hashes.put(artifact.name(), artifact.sha256());
        eq(List.of("skiko-awt-0.150.2.jar", "skiko-awt-runtime-macos-arm64-0.150.2.jar"), List.copyOf(hashes.keySet()));
        eq(List.of(), skiko.mismatches(hashes, "macos", "arm64"));
        eq(1, skiko.mismatches(hashes, "linux", "x64").size());
        var plan = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, List.of(skiko), null));
        eq("{types=54, methods=55, fields=33, typesOfOtherPlatforms=6}", Json.object(contract(plan, 0).get("exact")).toString());
        String directives = plan.generated().get(RegistrationPlan.DIRECTIVES_PATH);
        eq(true, directives.contains("scope jni org.jetbrains.skia\n"));
        eq(false, directives.contains("JumpList"));
        eq(false, plan.generated().containsKey(RegistrationPlan.METADATA_PATH));

        var resources = Contract.parse("bundled:skiko-resources-0.150.2.json", resource(base + names.get(1)));
        eq(List.of(), resources.problems());
        eq("skiko-resources", resources.id());
        // Only the macOS runtime jars carry the library of the other architecture.
        eq("{macos arm64=[libskiko-macos-x64.dylib, libskiko-macos-x64.dylib.sha256], macos x64=[libskiko-macos-arm64.dylib, "
            + "libskiko-macos-arm64.dylib.sha256], linux x64=[], linux arm64=[], windows x64=[], windows arm64=[]}",
            resources.resources().stream().collect(java.util.stream.Collectors.toMap(rule -> rule.os() + " " + rule.arch(),
                Contract.Resources::exclude, (first, second) -> first, LinkedHashMap::new)).toString());
        var both = RegistrationPlan.build(new Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, List.of(skiko, resources), null));
        eq(List.of("applied", "applied"), List.of(status(both, 0), status(both, 1)));
        eq(true, both.generated().get(RegistrationPlan.DIRECTIVES_PATH).contains(
            "platform macos arm64\nresource-keep skiko-awt-runtime-macos-arm64-0.150.2.jar libskiko-macos-arm64.dylib\n"));
        eq(true, both.generated().get(RegistrationPlan.DIRECTIVES_PATH).contains(
            "resource-exclude skiko-awt-runtime-macos-arm64-0.150.2.jar libskiko-macos-x64.dylib\n"));
    }

    private static String resource(String path) throws java.io.IOException {
        try (var in = RegistrationPlanTest.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Object> rule(String kind, String type, String member, String owner, String reason) {
        var json = new LinkedHashMap<String, Object>();
        json.put("kind", kind);
        json.put("type", type);
        if (member != null) json.put("member", member);
        json.put("owner", owner);
        if (reason != null) json.put("reason", reason);
        return json;
    }

    private static Map<String, Object> contract(RegistrationPlan.Result result, int index) {
        return Json.object(Json.array(result.document().get("contracts")).get(index));
    }

    private static String status(RegistrationPlan.Result result, int index) {
        return String.valueOf(contract(result, index).get("status"));
    }
}
