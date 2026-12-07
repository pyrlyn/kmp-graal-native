package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import dev.pyrlyn.kmpgraal.gradle.reachability.ClasspathScanner.Source;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner;

/** main()-style checks for metadata parsing, classpath scanning and the inventory document. */
public final class ReachabilityInventoryTest {
    private static final Origin ORIGIN = new Origin(Owner.LIBRARY, "lib.jar", "META-INF/native-image/x/reachability-metadata.json", "00");
    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + "\n  actual=" + actual);
        }
    }

    public static void main(String[] args) throws IOException {
        currentSchema();
        legacyFormats();
        unknownIsKeptNotDropped();
        jsonWriterIsStable();
        Path work = Files.createTempDirectory("reachability-inventory-test");
        try {
            classpathAndInventory(work);
        } finally {
            deleteRecursively(work);
        }
        System.out.println("ReachabilityInventory: " + checks + " checks passed");
    }

    private static List<String> keys(String fileName, String json) {
        return MetadataParser.parse(fileName, json, ORIGIN).stream().map(Rule::key).toList();
    }

    /** reachability-metadata.json schema v1.2.0: the format GraalVM for JDK 25 reads and writes. */
    private static void currentSchema() {
        eq(List.of(
            // Type registration alone.
            "reflection.type:com.example.Plain",
            // Overloads stay distinct; arrays and nested classes keep their exact spelling.
            "reflection.type:com.example.Outer$Inner",
            "reflection.invoke:com.example.Outer$Inner#run()",
            "reflection.invoke:com.example.Outer$Inner#run(int,java.lang.String[])",
            "reflection.invoke:com.example.Outer$Inner#<init>(com.example.Outer)",
            "reflection.field:com.example.Outer$Inner#value",
            "reflection.invoke:com.example.Outer$Inner#*declared-methods",
            "reflection.field:com.example.Outer$Inner#*public-fields",
            "reflection.unsafe-allocated:com.example.Outer$Inner",
            "serialization:com.example.Outer$Inner",
            // A JNI-accessible entry yields independent reflection and JNI rules, with its condition.
            "reflection.type:org.example.Native if typeReached=org.example.Loader",
            "jni.type:org.example.Native if typeReached=org.example.Loader",
            "reflection.invoke:org.example.Native#callback(long) if typeReached=org.example.Loader",
            "jni.invoke:org.example.Native#callback(long) if typeReached=org.example.Loader",
            "reflection.field:org.example.Native#_ptr if typeReached=org.example.Loader",
            "jni.field:org.example.Native#_ptr if typeReached=org.example.Loader",
            "reflection.type:org.example.Native[]",
            "proxy:java.lang.Runnable,java.io.Closeable",
            "resource.glob:assets/**/*.png",
            "resource.glob:java.base/jdk/internal/icu/impl/data/icudt76b/nfc.nrm",
            "resource.bundle:java.desktop/sun.awt.resources.awt",
            "foreign.downcall:int(long,int) {\"captureCallState\": true}",
            "foreign.upcall:void()",
            "foreign.direct-upcall:org.example.Callbacks#onEvent:void(int)"
        ), keys("reachability-metadata.json", """
            {
              "comment": "ignored",
              "reflection": [
                {"type": "com.example.Plain"},
                {"type": "com.example.Outer$Inner",
                 "methods": [{"name": "run", "parameterTypes": []},
                             {"name": "run", "parameterTypes": ["int", "java.lang.String[]"]},
                             {"name": "<init>", "parameterTypes": ["com.example.Outer"]}],
                 "fields": [{"name": "value"}],
                 "allDeclaredMethods": true, "allPublicFields": true, "allDeclaredFields": false,
                 "unsafeAllocated": true, "serializable": true},
                {"type": "org.example.Native", "jniAccessible": true,
                 "condition": {"typeReached": "org.example.Loader"}, "reason": ["native", "callback"],
                 "methods": [{"name": "callback", "parameterTypes": ["long"]}], "fields": [{"name": "_ptr"}]},
                {"type": "org.example.Native[]"},
                {"type": {"proxy": ["java.lang.Runnable", "java.io.Closeable"]}}
              ],
              "resources": [
                {"glob": "assets/**/*.png"},
                {"module": "java.base", "glob": "jdk/internal/icu/impl/data/icudt76b/nfc.nrm"},
                {"module": "java.desktop", "bundle": "sun.awt.resources.awt"}
              ],
              "foreign": {
                "downcalls": [{"returnType": "int", "parameterTypes": ["long", "int"], "options": {"captureCallState": true}}],
                "upcalls": [{"returnType": "void", "parameterTypes": []}],
                "directUpcalls": [{"class": "org.example.Callbacks", "method": "onEvent", "returnType": "void", "parameterTypes": ["int"]}]
              }
            }
            """));
        var rules = MetadataParser.parse("reachability-metadata.json",
            "{\"reflection\": [{\"type\": \"a.B\", \"reason\": [\"first\", \"second\"]}]}", ORIGIN);
        eq("first second", rules.get(0).reason());
        eq(ORIGIN, rules.get(0).origin());
        // A query does not make code reachable; invocation and JNI access do.
        eq(false, Kind.REFLECTION_QUERY.isRoot());
        eq(true, Kind.REFLECTION_INVOKE.isRoot());
        eq(true, Kind.JNI_INVOKE.isRoot());
    }

    /** Third-party artifacts still ship v1.1.0 sections and the split legacy files. */
    private static void legacyFormats() {
        eq(List.of(
            "jni.type:org.example.Native",
            "jni.invoke:org.example.Native#callback(long)",
            "serialization:com.example.Dto",
            "resource.bundle:messages#locales=en,de"
        ), keys("reachability-metadata.json", """
            {"jni": [{"type": "org.example.Native", "methods": [{"name": "callback", "parameterTypes": ["long"]}]}],
             "serialization": [{"type": "com.example.Dto"}],
             "bundles": [{"name": "messages", "locales": ["en", "de"]}]}
            """));
        eq(List.of(
            "reflection.type:com.example.Old if typeReachable=com.example.Trigger",
            // Without parameterTypes every overload is meant, which differs from the exact "any()".
            "reflection.invoke:com.example.Old#any(*) if typeReachable=com.example.Trigger",
            "reflection.query:com.example.Old#seen() if typeReachable=com.example.Trigger",
            "reflection.query:com.example.Old#*declared-methods if typeReachable=com.example.Trigger",
            "reflection.invoke:com.example.Old#*public-constructors if typeReachable=com.example.Trigger"
        ), keys("reflect-config.json", """
            [{"name": "com.example.Old", "condition": {"typeReachable": "com.example.Trigger"},
              "methods": [{"name": "any"}], "queriedMethods": [{"name": "seen", "parameterTypes": []}],
              "queryAllDeclaredMethods": true, "allPublicConstructors": true}]
            """));
        eq(List.of("jni.type:org.example.Native", "jni.field:org.example.Native#*declared-fields"),
            keys("jni-config.json", "[{\"name\": \"org.example.Native\", \"allDeclaredFields\": true}]"));
        eq(List.of("resource.glob:regex:.*\\.properties", "unknown:regex:.*secret.*#exclude", "resource.bundle:messages", "resource.glob:static/**"),
            keys("resource-config.json", """
                {"resources": {"includes": [{"pattern": ".*\\\\.properties"}], "excludes": [{"pattern": ".*secret.*"}]},
                 "bundles": [{"name": "messages"}], "globs": [{"glob": "static/**"}]}
                """));
        eq(List.of("proxy:java.lang.Runnable", "proxy:java.util.List,java.io.Closeable"),
            keys("proxy-config.json", "[[\"java.lang.Runnable\"], {\"interfaces\": [\"java.util.List\", \"java.io.Closeable\"]}]"));
        eq(List.of("serialization:com.example.Dto", "unknown:serialization.lambdaCapturingTypes"),
            keys("serialization-config.json", "{\"types\": [{\"name\": \"com.example.Dto\"}], \"lambdaCapturingTypes\": []}"));
    }

    private static void unknownIsKeptNotDropped() {
        eq(List.of("unknown:document"), keys("reachability-metadata.json", "{ not json"));
        eq(List.of("unknown:futureSection", "reflection.type:a.B", "unknown:a.B#futureFlag", "unknown:reflection"),
            keys("reachability-metadata.json",
                "{\"futureSection\": [], \"reflection\": [{\"type\": \"a.B\", \"futureFlag\": true}, {\"methods\": []}]}"));
        eq("unknown attribute in reflection",
            MetadataParser.parse("reachability-metadata.json", "{\"reflection\": [{\"type\": \"a.B\", \"x\": 1}]}", ORIGIN).get(1).reason());
        eq(false, MetadataParser.isMetadataFile("native-image.properties"));
        eq(true, MetadataParser.isMetadataFile("jni-config.json"));
    }

    private static void jsonWriterIsStable() {
        var map = new LinkedHashMap<String, Object>();
        map.put("b", List.of(1, "two", true));
        map.put("a", Map.of("nested", List.of(Map.of("k", "v\"\n"))));
        map.put("empty", List.of());
        map.put("decimal", new java.math.BigDecimal("1E+2"));
        map.put("none", null);
        eq("""
            {
              "b": [1, "two", true],
              "a": {
                "nested": [
                  {"k": "v\\"\\n"}
                ]
              },
              "empty": [],
              "decimal": 100,
              "none": null
            }
            """, Json.write(map));
        eq(map.get("b"), Json.object(Json.parse(Json.write(map))).get("b"));
    }

    private static void classpathAndInventory(Path work) throws IOException {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Multi-Release", "true");
        Path library = jar(work.resolve("library-1.0.jar"), manifest, Map.of(
            "com/example/lib/Api.class", "api",
            "com/example/lib/Shared.class", "library copy",
            "META-INF/versions/21/com/example/lib/Api.class", "api 21",
            "META-INF/versions/99/com/example/lib/Api.class", "api from the future",
            "META-INF/LIB.SF", "signature",
            "META-INF/services/com.example.Spi", "# comment\ncom.example.lib.Impl # trailing\n\ncom.example.lib.Other\n",
            "META-INF/native-image/com.example/lib/reachability-metadata.json",
            "{\"reflection\": [{\"type\": \"com.example.lib.Api\"}, {\"type\": \"com.example.Dup\"}]}",
            "META-INF/native-image/com.example/lib/native-image.properties", "Args = --initialize-at-build-time=com.example",
            "assets/logo.png", "png"));
        Path traced = jar(work.resolve("traced-metadata.jar"), null, Map.of(
            "META-INF/native-image/g/a/reachability-metadata.json", "{\"reflection\": [{\"type\": \"com.example.Dup\"}]}",
            "META-INF/native-image/g/a/" + ClasspathScanner.PROVENANCE,
            "{\"schema\": 1, \"owner\": \"trace\", \"generator\": \"native-image-agent\"}"));
        Path classes = Files.createDirectories(work.resolve("root/app/build/classes"));
        write(classes.resolve("com/example/lib/Shared.class"), "application copy");
        write(classes.resolve("com/example/app/Main.class"), "main");
        write(classes.resolve("assets/logo.png"), "other png");
        Path configuration = Files.createDirectories(work.resolve("root/app/config"));
        write(configuration.resolve("reflect-config.json"), "[{\"name\": \"com.example.app.Main\", \"allDeclaredMethods\": true}]");
        var sources = List.of(
            new Source(classes.toFile(), "app/build/classes", "project ':app'", null, true),
            new Source(library.toFile(), "library-1.0.jar", "com.example:library:1.0", null, true),
            new Source(traced.toFile(), "traced-metadata.jar", null, null, true),
            new Source(work.resolve("absent.jar").toFile(), "absent.jar", null, null, true),
            new Source(configuration.toFile(), "configuration:app/config", null, Owner.APPLICATION, false));

        var scan = ClasspathScanner.scan(sources, 25);
        var libraryEntry = scan.entries().get(1);
        eq("jar", libraryEntry.get("kind"));
        eq(2, libraryEntry.get("classes"));
        eq(true, libraryEntry.get("signed"));
        eq(2, libraryEntry.get("serviceProviders"));
        // Version 99 is above the target JDK and therefore not selected.
        eq("{versions=[21, 99], target=25, overriddenEntries=1}", libraryEntry.get("multiRelease").toString());
        eq(ClasspathScanner.sha256(Files.readAllBytes(library)), libraryEntry.get("sha256"));
        eq("directory", scan.entries().get(0).get("kind"));
        eq("missing", scan.entries().get(3).get("kind"));
        eq(false, scan.entries().get(4).containsKey("index"));
        eq("{class=com.example.lib.Shared, winner=app/build/classes, entries=[app/build/classes, library-1.0.jar]}",
            scan.duplicateClasses().get(0).toString());
        eq("assets/logo.png", scan.duplicateResources().get(0).get("resource"));
        eq("{versions=[21, 99], target=UNKNOWN, overriddenEntries=UNKNOWN}",
            ClasspathScanner.scan(sources, null).entries().get(1).get("multiRelease").toString());

        String featureReport = """
            {"schema": 1, "feature": "example.AppFeature", "composePresent": true,
             "policy": {"applicationPackages": ["com.example.app"], "applicationJarStems": []},
             "summary": {"jni": 1, "reflection": 2, "resources": 1, "unresolved": 1},
             "classes": [
               {"jar": "skiko.jar", "type": "org.jetbrains.skia.Canvas", "reflection": "query", "jni": true, "constructors": 1, "methods": 4, "fields": 2},
               {"jar": "app.jar", "type": "com.example.app.Main", "reflection": "invoke", "jni": false, "constructors": 1, "methods": -1, "fields": 0}],
             "resources": [{"jar": "skiko.jar", "name": "libskiko-macos-arm64.dylib"}],
             "unresolved": [{"jar": "skiko.jar", "type": "org.jetbrains.skiko.Optional", "reason": "not found"}]}
            """;
        String buildOutput = """
            {"image_details": {"total_bytes": 1000, "code_area": {"bytes": 250}},
             "analysis_results": {"types": {"total": 50, "reachable": 40, "reflection": 9, "jni": 3}},
             "resource_usage": {"total_secs": 47.1}}
            """;
        var target = new LinkedHashMap<String, Object>(Map.of("os", "macos"));
        var inputs = new Inventory.Inputs(sources, 25, target, true, featureReport, buildOutput);
        var document = Inventory.build(inputs);
        String json = Json.write(document);
        // Reports are compared and cached: same inputs, same bytes, and never a machine-specific path.
        eq(json, Json.write(Inventory.build(inputs)));
        eq(false, json.contains(work.toString()));
        eq(false, json.contains("total_secs"));

        var summary = Json.object(document.get("summary"));
        var owners = Json.object(summary.get("owners"));
        eq("{reflection.type=2, reflection.query=4, reflection.invoke=1, reflection.field=1, jni.type=1, jni.invoke=1, jni.field=1, resource.glob=1}",
            owners.get("feature").toString());
        eq("{reflection.type=1, reflection.invoke=1}", owners.get("application").toString());
        eq("{reflection.type=2, service.provider=2, unknown=1}", owners.get("library").toString());
        // The provenance sidecar reclassifies trace-derived metadata that sits in an ordinary jar.
        eq("{reflection.type=1}", owners.get("trace").toString());
        // com.example.Dup (library and trace) and com.example.app.Main (Feature and reflect-config.json).
        eq(2, summary.get("duplicateRules"));
        // One invoke rule has an unknown member count, so the total is unknown rather than too small.
        eq("{exactMembers=0, bulkMembers=UNKNOWN}", summary.get("roots").toString());
        eq("{rules=1, distinct=1, bulk=1, bulkMembers=5}", Json.object(summary.get("rules")).get("jni.invoke").toString());
        var image = Json.object(summary.get("image"));
        eq("{inImage=3, attributedRules=1, builtInOrUnattributed=2}", Json.object(image.get("attribution")).get("jniTypes").toString());
        var unknown = Json.array(document.get("unknown"));
        eq(true, unknown.contains("coordinates of classpath entry traced-metadata.jar"));
        eq(true, unknown.stream().anyMatch(item -> item.toString().contains("native-image.properties")));
        eq(summary.get("unknown"), unknown.size());
        eq(1, Json.array(Json.object(document.get("feature")).get("unresolved")).size());

        // Without the Feature's own report its registrations are unknown, never assumed empty.
        var withoutReports = Inventory.build(new Inventory.Inputs(sources, 25, target, true, null, null));
        eq("UNKNOWN", withoutReports.get("feature"));
        eq("UNKNOWN", Json.object(withoutReports.get("summary")).get("image"));
        eq("disabled", Inventory.build(new Inventory.Inputs(sources, 25, target, false, null, null)).get("feature"));

        String markdown = Inventory.markdown(document);
        eq(markdown, Inventory.markdown(Inventory.build(inputs)));
        eq(true, markdown.contains("| 1 | `library-1.0.jar` | com.example:library:1.0 | jar |"));
        eq(true, markdown.contains("| trace | reflection.type | 1 |"));
        eq(false, markdown.contains(work.toString()));
    }

    private static Path jar(Path path, Manifest manifest, Map<String, String> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(path);
             var jar = manifest == null ? new JarOutputStream(out) : new JarOutputStream(out, manifest)) {
            for (var entry : new java.util.TreeMap<>(entries).entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        return path;
    }

    private static void write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
