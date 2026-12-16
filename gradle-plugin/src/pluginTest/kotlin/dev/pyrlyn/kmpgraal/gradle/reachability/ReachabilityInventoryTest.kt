package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.ClasspathScanner.Source
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner
import dev.pyrlyn.kmpgraal.gradle.textBlock
import java.io.IOException
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** main()-style checks for metadata parsing, classpath scanning and the inventory document. */
object ReachabilityInventoryTest {
    private val ORIGIN = Origin(Owner.LIBRARY, "lib.jar", "META-INF/native-image/x/reachability-metadata.json", "00")
    private var checks = 0

    private fun eq(expected: Any?, actual: Any?) {
        checks++
        if (expected != actual) {
            throw AssertionError("expected=$expected\n  actual=$actual")
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun main(args: Array<String>) {
        currentSchema()
        legacyFormats()
        unknownIsKeptNotDropped()
        jsonWriterIsStable()
        val work = Files.createTempDirectory("reachability-inventory-test")
        try {
            classpathAndInventory(work)
        } finally {
            deleteRecursively(work)
        }
        println("ReachabilityInventory: $checks checks passed")
    }

    private fun keys(fileName: String, json: String): List<String> =
        MetadataParser.parse(fileName, json, ORIGIN).map { it.key() }

    /** reachability-metadata.json schema v1.2.0: the format GraalVM for JDK 25 reads and writes. */
    private fun currentSchema() {
        eq(
            listOf(
                // Type registration alone.
                "reflection.type:com.example.Plain",
                // Overloads stay distinct; arrays and nested classes keep their exact spelling.
                "reflection.type:com.example.Outer\$Inner",
                "reflection.invoke:com.example.Outer\$Inner#run()",
                "reflection.invoke:com.example.Outer\$Inner#run(int,java.lang.String[])",
                "reflection.invoke:com.example.Outer\$Inner#<init>(com.example.Outer)",
                "reflection.field:com.example.Outer\$Inner#value",
                "reflection.invoke:com.example.Outer\$Inner#*declared-methods",
                "reflection.field:com.example.Outer\$Inner#*public-fields",
                "reflection.unsafe-allocated:com.example.Outer\$Inner",
                "serialization:com.example.Outer\$Inner",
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
                "foreign.direct-upcall:org.example.Callbacks#onEvent:void(int)",
            ),
            keys(
                "reachability-metadata.json",
                textBlock(
                    """
                    {
                      "comment": "ignored",
                      "reflection": [
                        {"type": "com.example.Plain"},
                        {"type": "com.example.Outer${'$'}Inner",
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
                    """,
                ),
            ),
        )
        val rules = MetadataParser.parse(
            "reachability-metadata.json",
            "{\"reflection\": [{\"type\": \"a.B\", \"reason\": [\"first\", \"second\"]}]}", ORIGIN,
        )
        eq("first second", rules[0].reason)
        eq(ORIGIN, rules[0].origin)
        // A query does not make code reachable; invocation and JNI access do.
        eq(false, Kind.REFLECTION_QUERY.isRoot())
        eq(true, Kind.REFLECTION_INVOKE.isRoot())
        eq(true, Kind.JNI_INVOKE.isRoot())
    }

    /** Third-party artifacts still ship v1.1.0 sections and the split legacy files. */
    private fun legacyFormats() {
        eq(
            listOf(
                "jni.type:org.example.Native",
                "jni.invoke:org.example.Native#callback(long)",
                "serialization:com.example.Dto",
                "resource.bundle:messages#locales=en,de",
            ),
            keys(
                "reachability-metadata.json",
                textBlock(
                    """
                    {"jni": [{"type": "org.example.Native", "methods": [{"name": "callback", "parameterTypes": ["long"]}]}],
                     "serialization": [{"type": "com.example.Dto"}],
                     "bundles": [{"name": "messages", "locales": ["en", "de"]}]}
                    """,
                ),
            ),
        )
        eq(
            listOf(
                "reflection.type:com.example.Old if typeReachable=com.example.Trigger",
                // Without parameterTypes every overload is meant, which differs from the exact "any()".
                "reflection.invoke:com.example.Old#any(*) if typeReachable=com.example.Trigger",
                "reflection.query:com.example.Old#seen() if typeReachable=com.example.Trigger",
                "reflection.query:com.example.Old#*declared-methods if typeReachable=com.example.Trigger",
                "reflection.invoke:com.example.Old#*public-constructors if typeReachable=com.example.Trigger",
            ),
            keys(
                "reflect-config.json",
                textBlock(
                    """
                    [{"name": "com.example.Old", "condition": {"typeReachable": "com.example.Trigger"},
                      "methods": [{"name": "any"}], "queriedMethods": [{"name": "seen", "parameterTypes": []}],
                      "queryAllDeclaredMethods": true, "allPublicConstructors": true}]
                    """,
                ),
            ),
        )
        eq(
            listOf("jni.type:org.example.Native", "jni.field:org.example.Native#*declared-fields"),
            keys("jni-config.json", "[{\"name\": \"org.example.Native\", \"allDeclaredFields\": true}]"),
        )
        eq(
            listOf("resource.glob:regex:.*\\.properties", "unknown:regex:.*secret.*#exclude", "resource.bundle:messages", "resource.glob:static/**"),
            keys(
                "resource-config.json",
                textBlock(
                    """
                    {"resources": {"includes": [{"pattern": ".*\\.properties"}], "excludes": [{"pattern": ".*secret.*"}]},
                     "bundles": [{"name": "messages"}], "globs": [{"glob": "static/**"}]}
                    """,
                ),
            ),
        )
        eq(
            listOf("proxy:java.lang.Runnable", "proxy:java.util.List,java.io.Closeable"),
            keys("proxy-config.json", "[[\"java.lang.Runnable\"], {\"interfaces\": [\"java.util.List\", \"java.io.Closeable\"]}]"),
        )
        eq(
            listOf("serialization:com.example.Dto", "unknown:serialization.lambdaCapturingTypes"),
            keys("serialization-config.json", "{\"types\": [{\"name\": \"com.example.Dto\"}], \"lambdaCapturingTypes\": []}"),
        )
    }

    private fun unknownIsKeptNotDropped() {
        eq(listOf("unknown:document"), keys("reachability-metadata.json", "{ not json"))
        eq(
            listOf("unknown:futureSection", "reflection.type:a.B", "unknown:a.B#futureFlag", "unknown:reflection"),
            keys(
                "reachability-metadata.json",
                "{\"futureSection\": [], \"reflection\": [{\"type\": \"a.B\", \"futureFlag\": true}, {\"methods\": []}]}",
            ),
        )
        eq(
            "unknown attribute in reflection",
            MetadataParser.parse("reachability-metadata.json", "{\"reflection\": [{\"type\": \"a.B\", \"x\": 1}]}", ORIGIN)[1].reason,
        )
        eq(false, MetadataParser.isMetadataFile("native-image.properties"))
        eq(true, MetadataParser.isMetadataFile("jni-config.json"))
    }

    private fun jsonWriterIsStable() {
        val map = LinkedHashMap<String, Any?>()
        map["b"] = listOf(1, "two", true)
        map["a"] = mapOf("nested" to listOf(mapOf("k" to "v\"\n")))
        map["empty"] = listOf<Any?>()
        map["decimal"] = BigDecimal("1E+2")
        map["none"] = null
        eq(
            textBlock(
                """
                {
                  "b": [1, "two", true],
                  "a": {
                    "nested": [
                      {"k": "v\"\n"}
                    ]
                  },
                  "empty": [],
                  "decimal": 100,
                  "none": null
                }
                """,
            ),
            Json.write(map),
        )
        eq(map["b"], Json.requireObject(Json.parse(Json.write(map)))["b"])
    }

    @Throws(IOException::class)
    private fun classpathAndInventory(work: Path) {
        val manifest = Manifest()
        manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        manifest.mainAttributes.putValue("Multi-Release", "true")
        val library = jar(
            work.resolve("library-1.0.jar"), manifest,
            mapOf(
                "com/example/lib/Api.class" to "api",
                "com/example/lib/Shared.class" to "library copy",
                "META-INF/versions/21/com/example/lib/Api.class" to "api 21",
                "META-INF/versions/99/com/example/lib/Api.class" to "api from the future",
                "META-INF/LIB.SF" to "signature",
                "META-INF/services/com.example.Spi" to "# comment\ncom.example.lib.Impl # trailing\n\ncom.example.lib.Other\n",
                "META-INF/native-image/com.example/lib/reachability-metadata.json" to
                    "{\"reflection\": [{\"type\": \"com.example.lib.Api\"}, {\"type\": \"com.example.Dup\"}]}",
                "META-INF/native-image/com.example/lib/native-image.properties" to "Args = --initialize-at-build-time=com.example",
                "assets/logo.png" to "png",
            ),
        )
        val traced = jar(
            work.resolve("traced-metadata.jar"), null,
            mapOf(
                "META-INF/native-image/g/a/reachability-metadata.json" to "{\"reflection\": [{\"type\": \"com.example.Dup\"}]}",
                "META-INF/native-image/g/a/" + ClasspathScanner.PROVENANCE to
                    "{\"schema\": 1, \"owner\": \"trace\", \"generator\": \"native-image-agent\"}",
            ),
        )
        val classes = Files.createDirectories(work.resolve("root/app/build/classes"))
        write(classes.resolve("com/example/lib/Shared.class"), "application copy")
        write(classes.resolve("com/example/app/Main.class"), "main")
        write(classes.resolve("assets/logo.png"), "other png")
        val configuration = Files.createDirectories(work.resolve("root/app/config"))
        write(configuration.resolve("reflect-config.json"), "[{\"name\": \"com.example.app.Main\", \"allDeclaredMethods\": true}]")
        val sources = listOf(
            Source(classes.toFile(), "app/build/classes", "project ':app'", null, true),
            Source(library.toFile(), "library-1.0.jar", "com.example:library:1.0", null, true),
            Source(traced.toFile(), "traced-metadata.jar", null, null, true),
            Source(work.resolve("absent.jar").toFile(), "absent.jar", null, null, true),
            Source(configuration.toFile(), "configuration:app/config", null, Owner.APPLICATION, false),
        )

        val scan = ClasspathScanner.scan(sources, 25)
        val libraryEntry = scan.entries[1]
        eq("jar", libraryEntry["kind"])
        eq(2, libraryEntry["classes"])
        eq(true, libraryEntry["signed"])
        eq(2, libraryEntry["serviceProviders"])
        // Version 99 is above the target JDK and therefore not selected.
        eq("{versions=[21, 99], target=25, overriddenEntries=1}", libraryEntry["multiRelease"].toString())
        eq(ClasspathScanner.sha256(Files.readAllBytes(library)), libraryEntry["sha256"])
        eq("directory", scan.entries[0]["kind"])
        eq("missing", scan.entries[3]["kind"])
        eq(false, scan.entries[4].containsKey("index"))
        eq(
            "{class=com.example.lib.Shared, winner=app/build/classes, entries=[app/build/classes, library-1.0.jar]}",
            scan.duplicateClasses[0].toString(),
        )
        eq("assets/logo.png", scan.duplicateResources[0]["resource"])
        eq(
            "{versions=[21, 99], target=UNKNOWN, overriddenEntries=UNKNOWN}",
            ClasspathScanner.scan(sources, null).entries[1]["multiRelease"].toString(),
        )

        val featureReport = textBlock(
            """
            {"schema": 1, "feature": "example.AppFeature", "composePresent": true,
             "policy": {"applicationPackages": ["com.example.app"], "applicationJarStems": []},
             "summary": {"jni": 1, "reflection": 2, "resources": 1, "unresolved": 1},
             "classes": [
               {"jar": "skiko.jar", "type": "org.jetbrains.skia.Canvas", "reflection": "query", "jni": true, "constructors": 1, "methods": 4, "fields": 2},
               {"jar": "app.jar", "type": "com.example.app.Main", "reflection": "invoke", "jni": false, "constructors": 1, "methods": -1, "fields": 0}],
             "resources": [{"jar": "skiko.jar", "name": "libskiko-macos-arm64.dylib"}],
             "unresolved": [{"jar": "skiko.jar", "type": "org.jetbrains.skiko.Optional", "reason": "not found"}]}
            """,
        )
        val buildOutput = textBlock(
            """
            {"image_details": {"total_bytes": 1000, "code_area": {"bytes": 250}},
             "analysis_results": {"types": {"total": 50, "reachable": 40, "reflection": 9, "jni": 3}},
             "resource_usage": {"total_secs": 47.1}}
            """,
        )
        val target = LinkedHashMap<String, Any?>(mapOf("os" to "macos"))
        val inputs = Inventory.Inputs(sources, 25, target, true, featureReport, buildOutput)
        val document = Inventory.build(inputs)
        val json = Json.write(document)
        // Reports are compared and cached: same inputs, same bytes, and never a machine-specific path.
        eq(json, Json.write(Inventory.build(inputs)))
        eq(false, json.contains(work.toString()))
        eq(false, json.contains("total_secs"))

        val summary = Json.requireObject(document["summary"])
        val owners = Json.requireObject(summary["owners"])
        eq(
            "{reflection.type=2, reflection.query=4, reflection.invoke=1, reflection.field=1, jni.type=1, jni.invoke=1, jni.field=1, resource.glob=1}",
            owners["feature"].toString(),
        )
        eq("{reflection.type=1, reflection.invoke=1}", owners["application"].toString())
        eq("{reflection.type=2, service.provider=2, unknown=1}", owners["library"].toString())
        // The provenance sidecar reclassifies trace-derived metadata that sits in an ordinary jar.
        eq("{reflection.type=1}", owners["trace"].toString())
        // com.example.Dup (library and trace) and com.example.app.Main (Feature and reflect-config.json).
        eq(2, summary["duplicateRules"])
        // One invoke rule has an unknown member count, so the total is unknown rather than too small.
        eq("{exactMembers=0, bulkMembers=UNKNOWN}", summary["roots"].toString())
        eq("{rules=1, distinct=1, bulk=1, bulkMembers=5}", Json.requireObject(summary["rules"])["jni.invoke"].toString())
        val image = Json.requireObject(summary["image"])
        eq("{inImage=3, attributedRules=1, builtInOrUnattributed=2}", Json.requireObject(image["attribution"])["jniTypes"].toString())
        val unknown = Json.requireArray(document["unknown"])
        eq(true, unknown.contains("coordinates of classpath entry traced-metadata.jar"))
        eq(true, unknown.any { item -> item.toString().contains("native-image.properties") })
        eq(summary["unknown"], unknown.size)
        eq(1, Json.requireArray(Json.requireObject(document["feature"])["unresolved"]).size)

        // Without the Feature's own report its registrations are unknown, never assumed empty.
        val withoutReports = Inventory.build(Inventory.Inputs(sources, 25, target, true, null, null))
        eq("UNKNOWN", withoutReports["feature"])
        eq("UNKNOWN", Json.requireObject(withoutReports["summary"])["image"])
        eq("disabled", Inventory.build(Inventory.Inputs(sources, 25, target, false, null, null))["feature"])

        val markdown = Inventory.markdown(document)
        eq(markdown, Inventory.markdown(Inventory.build(inputs)))
        eq(true, markdown.contains("| 1 | `library-1.0.jar` | com.example:library:1.0 | jar |"))
        eq(true, markdown.contains("| trace | reflection.type | 1 |"))
        eq(false, markdown.contains(work.toString()))
    }

    @Throws(IOException::class)
    private fun jar(path: Path, manifest: Manifest?, entries: Map<String, String>): Path {
        Files.newOutputStream(path).use { out ->
            (if (manifest == null) JarOutputStream(out) else JarOutputStream(out, manifest)).use { jar ->
                for (entry in TreeMap(entries).entries) {
                    jar.putNextEntry(JarEntry(entry.key))
                    jar.write(entry.value.toByteArray(StandardCharsets.UTF_8))
                    jar.closeEntry()
                }
            }
        }
        return path
    }

    @Throws(IOException::class)
    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }

    @Throws(IOException::class)
    private fun deleteRecursively(root: Path) {
        Files.walk(root).use { paths ->
            for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path)
        }
    }
}
