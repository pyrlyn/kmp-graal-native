package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.RegistrationPlan.Inputs
import dev.pyrlyn.kmpgraal.gradle.reachability.RegistrationPlan.Mode
import dev.pyrlyn.kmpgraal.gradle.textBlock
import java.io.IOException
import java.nio.charset.StandardCharsets

/** main()-style checks for contracts, the registration plan and what it generates. */
object RegistrationPlanTest {
    private val HASH = "a".repeat(64)
    private var checks = 0

    private fun eq(expected: Any?, actual: Any?) {
        checks++
        if (expected != actual) {
            throw AssertionError("expected=$expected\n  actual=$actual")
        }
    }

    private val JNI_CONTRACT = textBlock(
        """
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
        """,
    ).format(HASH, HASH)

    private val REFLECTION_CONTRACT = textBlock(
        """
        {"schema": 1, "profile": "app", "access": "reflection", "replaces": ["com.example.app"],
         "types": [
           {"type": "com.example.app.Plugin${'$'}Impl", "callers": ["com.example.app.Host"],
            "methods": [{"name": "<init>", "descriptor": "()V"},
                        {"name": "run", "descriptor": "(Ljava/lang/String;[[I)V"},
                        {"name": "describe", "descriptor": "()Ljava/lang/String;", "access": "query"}],
            "fields": [{"name": "state"}, {"name": "seen", "access": "query"}]},
           {"type": "com.example.app.Optional", "callers": ["com.example.app.Gate", "com.example.app.Host"],
            "methods": [{"name": "<init>", "descriptor": "()V"}]},
           {"type": "com.example.app.Plain"}]}
        """,
    )

    @JvmStatic
    @Throws(IOException::class)
    fun main(args: Array<String>) {
        descriptors()
        contractValidation()
        contractPlatformNames()
        planModes()
        mismatchFallsBack()
        decisions()
        resources()
        bundledProfiles()
        println("RegistrationPlan: $checks checks passed")
    }

    private fun descriptors() {
        eq(listOf<String>(), Descriptors.parameterTypes("()V"))
        eq(listOf("int", "java.lang.String[]", "long[][]", "a.Outer\$Inner"), Descriptors.parameterTypes("(I[Ljava/lang/String;[[JLa/Outer\$Inner;)Z"))
        for (invalid in listOf("", "I", "(", "(I", "(V)V", "(L;)V", "(Ljava/lang/String)V", "()", "()[V", "()VV", "(Q)V")) {
            eq(null, Descriptors.parameterTypes(invalid))
        }
        eq(true, Descriptors.isField("[Ljava/lang/Object;"))
        eq(false, Descriptors.isField("V"))
        eq(false, Descriptors.isField("JJ"))
    }

    private fun contractValidation() {
        val jni = Contract.parse("native.json", JNI_CONTRACT)
        eq(listOf<String>(), jni.problems)
        eq("native-1.0", jni.id)
        eq(Contract.Access.JNI, jni.access)
        eq(3, jni.types.size)
        // Overloads are distinct members.
        eq(listOf("(J)V", "(I[Ljava/lang/String;)I", "()V"), jni.types[0].methods.map { it.descriptor })
        eq(listOf<String>(), Contract.parse("app.json", REFLECTION_CONTRACT).problems)

        // Nothing is half-read: any problem rejects the whole contract.
        eq(listOf("unsupported schema 2, expected 1"), problems("{\"schema\": 2, \"profile\": \"p\"}"))
        eq(listOf("unknown key 'futureRules'"), problems("{\"schema\": 1, \"profile\": \"p\", \"futureRules\": []}"))
        eq(listOf("'profile' must be an identifier without whitespace"), problems("{\"schema\": 1, \"profile\": \"a b\"}"))
        eq(listOf("'access' must be jni, reflection or resources"), problems("{\"schema\": 1, \"profile\": \"p\", \"access\": \"all\"}"))
        eq(listOf("'replaces' entry is not a package: org.example.*"), problems("{\"schema\": 1, \"profile\": \"p\", \"replaces\": [\"org.example.*\"]}"))
        eq(
            listOf("a.B: method run has no valid JVM descriptor: (int)void"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", \"methods\": [{\"name\": \"run\", \"descriptor\": \"(int)void\"}]}]}"),
        )
        eq(
            listOf("a.B: field _ptr has no valid JVM descriptor: null"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", \"fields\": [{\"name\": \"_ptr\"}]}]}"),
        )
        eq(
            listOf("unresolved lookup: {\"site\": \"x.cc:1\", \"reason\": \"computed name\"}"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"unresolved\": [{\"site\": \"x.cc:1\", \"reason\": \"computed name\"}]}"),
        )
        eq(true, problems("{ not json")[0].startsWith("not a JSON document"))
        eq(
            listOf("artifact needs a file name without whitespace and a lowercase sha256: {\"name\": \"x.jar\", \"sha256\": \"ABC\"}"),
            problems("{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", \"sha256\": \"ABC\"}]}"),
        )
    }

    /**
     * Platform names that the target never spells (macOS, darwin, aarch64) used to be accepted and
     * then matched nothing: an artifact pin silently stopped checking its jar, and a type silently
     * dropped out of the exact list while its package still lost the blanket registration.
     */
    private fun contractPlatformNames() {
        val spelled = "is not a lower-case platform name as the target spells it"
        eq(listOf<String>(), Contract.parse("native.json", JNI_CONTRACT).problems)
        eq(
            listOf("artifact x.jar: 'os' $spelled: \"macOS\""),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", " +
                    "\"sha256\": \"$HASH\", \"os\": \"macOS\"}]}",
            ),
        )
        eq(
            listOf("artifact x.jar: 'arch' $spelled: \"aarch64\""),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", " +
                    "\"sha256\": \"$HASH\", \"arch\": \"aarch64\"}]}",
            ),
        )
        eq(
            listOf("artifact x.jar: 'os' $spelled: \"all\""),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", " +
                    "\"sha256\": \"$HASH\", \"os\": \"all\"}]}",
            ),
        )
        // A non-string os or arch used to abort the plan task with a ClassCastException.
        eq(
            listOf("artifact x.jar: 'os' $spelled: 1"),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"artifacts\": [{\"name\": \"x.jar\", " +
                    "\"sha256\": \"$HASH\", \"os\": 1}]}",
            ),
        )
        eq(
            listOf("a.B: platform $spelled: \"darwin\"", "a.B: platform $spelled: 3"),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", " +
                    "\"platforms\": [\"darwin\", 3]}]}",
            ),
        )
        eq(
            listOf<String>(),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", " +
                    "\"platforms\": [\"all\", \"macos\", \"linux\", \"windows\"]}]}",
            ),
        )
        // A non-string descriptor used to abort the plan task with a ClassCastException.
        eq(
            listOf("a.B: method run has no valid JVM descriptor: 1"),
            problems(
                "{\"schema\": 1, \"profile\": \"p\", \"types\": [{\"type\": \"a.B\", " +
                    "\"methods\": [{\"name\": \"run\", \"descriptor\": 1}]}]}",
            ),
        )
        eq(
            listOf("resources of x.jar: 'arch' $spelled: \"aarch64\""),
            problems(
                "{\"schema\": 1, \"profile\": \"r\", \"access\": \"resources\", " +
                    "\"artifacts\": [{\"name\": \"x.jar\", \"sha256\": \"$HASH\", \"os\": \"macos\", " +
                    "\"arch\": \"arm64\"}], \"resources\": [{\"artifact\": \"x.jar\", \"os\": \"macos\", " +
                    "\"arch\": \"aarch64\"}]}",
            ),
        )

        // End to end: a rejected contract is not applied, so the blanket registration stays.
        val typo = Contract.parse(
            "typo.json",
            "{\"schema\": 1, \"profile\": \"p\", \"access\": \"reflection\", \"replaces\": [\"org.x\"], " +
                "\"types\": [{\"type\": \"org.x.A\", \"platforms\": [\"macOS\"], " +
                "\"methods\": [{\"name\": \"run\", \"descriptor\": \"()V\"}]}]}",
        )
        val plan = RegistrationPlan.build(
            Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, mapOf("x.jar" to HASH), listOf(typo), null),
        )
        eq("rejected", status(plan, 0))
        eq(emptyMap<String, String>(), plan.generated)

        val unpinned = Contract.parse(
            "unpinned.json",
            "{\"schema\": 1, \"profile\": \"p\", \"replaces\": [\"org.x\"], " +
                "\"artifacts\": [{\"name\": \"x.jar\", \"sha256\": \"$HASH\", \"os\": \"macOS\"}], " +
                "\"types\": [{\"type\": \"org.x.A\", \"methods\": [{\"name\": \"run\", \"descriptor\": \"()V\"}]}]}",
        )
        val other = RegistrationPlan.build(
            Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, mapOf("x.jar" to "b".repeat(64)), listOf(unpinned), null),
        )
        eq("rejected", status(other, 0))
        eq(emptyMap<String, String>(), other.generated)
    }

    private fun problems(json: String): List<String> = Contract.parse("c.json", json).problems

    private fun inputs(mode: Mode, javaRelease: Int?, hashes: Map<String, String>, inventory: Map<String, Any?>?): Inputs =
        Inputs(
            mode, "macos", "arm64", javaRelease, true, false, hashes,
            listOf(Contract.parse("native.json", JNI_CONTRACT), Contract.parse("app.json", REFLECTION_CONTRACT)), inventory,
        )

    private fun planModes() {
        val hashes = mapOf("native-1.0.jar" to HASH)
        // Only optimized mode generates anything; the other two cannot change an image build.
        val compatibility = RegistrationPlan.build(inputs(Mode.COMPATIBILITY, 25, hashes, null))
        eq(mapOf<String, String>(), compatibility.generated)
        eq("ignored", status(compatibility, 0))
        val audit = RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, null))
        eq(mapOf<String, String>(), audit.generated)
        eq("would-apply", status(audit, 0))
        eq("UNKNOWN", audit.document["decisions"])

        val optimized = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, null))
        eq("applied", status(optimized, 0))
        eq("{types=2, methods=3, fields=1, typesOfOtherPlatforms=1}", Json.requireObject(contract(optimized, 0)["exact"]).toString())
        // The Linux runtime jar is not required on macOS; the Windows-only type is not emitted.
        eq(
            textBlock(
                """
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
                expect-class com.example.app.Plugin${'$'}Impl
                expect-method com.example.app.Plugin${'$'}Impl <init> ()V
                expect-method com.example.app.Plugin${'$'}Impl run (Ljava/lang/String;[[I)V
                expect-method com.example.app.Plugin${'$'}Impl describe ()Ljava/lang/String;
                expect-field com.example.app.Plugin${'$'}Impl state
                expect-field com.example.app.Plugin${'$'}Impl seen
                expect-class com.example.app.Optional
                expect-method com.example.app.Optional <init> ()V
                expect-class com.example.app.Plain
                """,
            ).format(HASH),
            optimized.generated[RegistrationPlan.DIRECTIVES_PATH],
        )
        // Queried members need only the type entry; one entry per caller carries it as condition.
        eq(
            textBlock(
                """
                {
                  "reflection": [
                    {
                      "condition": {"typeReached": "com.example.app.Host"},
                      "type": "com.example.app.Plugin${'$'}Impl",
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
                """,
            ),
            optimized.generated[RegistrationPlan.METADATA_PATH],
        )
        eq(true, optimized.generated.getValue(RegistrationPlan.PROVENANCE_PATH).contains("\"owner\": \"generated\""))
        eq(optimized.generated, RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, null)).generated)

        // Before JDK 23 the condition is not understood: the same rules, unconditional, plus a note.
        val old = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 21, hashes, null))
        eq(false, old.generated.getValue(RegistrationPlan.METADATA_PATH).contains("typeReached"))
        eq(true, Json.requireArray(old.document["unknown"]).any { it.toString().startsWith("typeReached conditions omitted") })
        eq(false, RegistrationPlan.build(inputs(Mode.OPTIMIZED, null, hashes, null)).generated.getValue(RegistrationPlan.METADATA_PATH).contains("typeReached"))

        val markdown = RegistrationPlan.markdown(optimized.document)
        eq(true, markdown.contains("| `native-1.0` | jni | applied | org.example.nat | 2 | 3 | 1 |"))
        eq(true, markdown.contains("- `" + RegistrationPlan.DIRECTIVES_PATH + "`"))
    }

    private fun mismatchFallsBack() {
        // A different jar, a missing jar or a disabled Feature: the contract changes nothing.
        val changed = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, mapOf("native-1.0.jar" to "b".repeat(64)), null))
        eq("not-applicable", status(changed, 0))
        eq(listOf("artifact native-1.0.jar has sha256 " + "b".repeat(64) + ", contract expects " + HASH), contract(changed, 0)["problems"])
        eq(false, changed.generated.getValue(RegistrationPlan.DIRECTIVES_PATH).contains("native-1.0"))
        eq("not-applicable", status(RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, mapOf(), null)), 0))
        val noFeature = RegistrationPlan.build(
            Inputs(
                Mode.OPTIMIZED, "macos", "arm64", 25, false, false, mapOf("native-1.0.jar" to HASH),
                listOf(Contract.parse("native.json", JNI_CONTRACT)), null,
            ),
        )
        eq("not-applicable", status(noFeature, 0))
        eq(mapOf<String, String>(), noFeature.generated)
        val rejected = RegistrationPlan.build(
            Inputs(
                Mode.OPTIMIZED, "macos", "arm64", 25, true, true, mapOf(),
                listOf(Contract.parse("bad.json", "{\"schema\": 9}"), Contract.parse("app.json", REFLECTION_CONTRACT), Contract.parse("copy.json", REFLECTION_CONTRACT)), null,
            ),
        )
        eq("rejected", status(rejected, 0))
        eq("applied", status(rejected, 1))
        eq(listOf("another contract with id app was read first"), contract(rejected, 2)["problems"])
        eq(true, rejected.generated.getValue(RegistrationPlan.DIRECTIVES_PATH).contains("contract app fail\n"))
        eq(true, RegistrationPlan.markdown(rejected.document).contains("`bad.json` is rejected, blanket registration stays:"))
    }

    private fun decisions() {
        val rules = listOf(
            rule("jni.type", "org.example.nat.Handle", null, "feature", null),
            rule("jni.invoke", "org.example.nat.Handle", "*declared-executables", "feature", null),
            rule("jni.invoke", "org.example.nat.Unlisted", "*declared-executables", "feature", null),
            // Reflection of the same class is another access kind and stays with the Feature.
            rule("reflection.query", "org.example.nat.Handle", "*declared-executables", "feature", null),
            rule("reflection.invoke", "com.example.app.Plugin\$Impl", "*declared-executables", "feature", null),
            // Same type and kind, but not the Feature's rule: never touched.
            rule("jni.type", "org.example.nat.Handle", null, "trace", null),
            rule("reflection.type", "com.example.app.Plain", null, "application", null),
            rule("jni.invoke", "org.example.nat.Handle", "run()", "feature", "contract native-1.0"),
            rule("unknown", "futureSection", null, "library", null),
        )
        val inventory = LinkedHashMap<String, Any?>()
        inventory["feature"] = mapOf("class" to "example.Feature")
        inventory["rules"] = rules
        val hashes = mapOf("native-1.0.jar" to HASH)
        val plan = RegistrationPlan.build(inputs(Mode.OPTIMIZED, 25, hashes, inventory))
        val decisions = Json.requireObject(plan.document["decisions"])
        eq(
            listOf(
                "replaced feature jni.invoke 2", "replaced feature jni.type 1", "replaced feature reflection.invoke 1",
                "retained application reflection.type 1", "retained feature jni.invoke 1", "retained feature reflection.query 1",
                "retained library unknown 1", "retained trace jni.type 1",
            ),
            Json.requireArray(decisions["summary"]).map { Json.requireObject(it) }
                .map { row -> "${row["status"]} ${row["owner"]} ${row["kind"]} ${row["rules"]}" },
        )
        eq(1, decisions["duplicateRules"])
        eq(4, Json.requireArray(decisions["rules"]).size)
        eq(
            "{kind=jni.invoke, type=org.example.nat.Unlisted, member=*declared-executables, status=replaced, contract=native-1.0}",
            Json.requireArray(decisions["rules"])[2].toString(),
        )

        val audit = Json.requireObject(RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, inventory)).document["decisions"])
        eq("replaceable", Json.requireObject(Json.requireArray(audit["rules"])[0])["status"])
        val compatibility = Json.requireObject(RegistrationPlan.build(inputs(Mode.COMPATIBILITY, 25, hashes, inventory)).document["decisions"])
        eq(listOf<Any?>(), compatibility["rules"])
        eq(true, Json.requireArray(compatibility["summary"]).all { row -> "retained" == Json.requireObject(row)["status"] })

        // An inventory without a Feature report cannot say which Feature rules are affected.
        inventory["feature"] = "UNKNOWN"
        eq(
            true,
            Json.requireArray(RegistrationPlan.build(inputs(Mode.AUDIT, 25, hashes, inventory)).document["unknown"])
                .any { item -> item.toString().startsWith("rules of the hosted Feature") },
        )
    }

    private val RESOURCES_CONTRACT = textBlock(
        """
        {"schema": 1, "profile": "native-resources", "access": "resources",
         "artifacts": [{"name": "native-runtime-macos-arm64-1.0.jar", "sha256": "%s", "os": "macos", "arch": "arm64"},
                       {"name": "native-runtime-linux-x64-1.0.jar", "sha256": "%s", "os": "linux", "arch": "x64"}],
         "resources": [
           {"artifact": "native-runtime-macos-arm64-1.0.jar", "os": "macos", "arch": "arm64",
            "keep": ["libnative-arm64.dylib"],
            "exclude": [{"name": "libnative-x64.dylib", "bytes": 10, "reason": "never requested on arm64", "evidence": ["Loader.kt:6"]}]},
           {"artifact": "native-runtime-linux-x64-1.0.jar", "os": "linux", "arch": "x64", "keep": ["libnative-x64.so"], "exclude": []}],
         "unresolved": []}
        """,
    ).format(HASH, HASH)

    private fun resources() {
        val contract = Contract.parse("resources.json", RESOURCES_CONTRACT)
        eq(listOf<String>(), contract.problems)
        eq(Contract.Access.RESOURCES, contract.access)
        val hashes = mapOf("native-runtime-macos-arm64-1.0.jar" to HASH)
        val rules = listOf(
            resourceRule("libnative-arm64.dylib", "native-runtime-macos-arm64-1.0.jar", "feature"),
            resourceRule("libnative-x64.dylib", "native-runtime-macos-arm64-1.0.jar", "feature"),
            // The same entry name from another jar, or registered by someone else, is not the contract's.
            resourceRule("libnative-x64.dylib", "other.jar", "feature"),
            resourceRule("libnative-x64.dylib", "app-metadata", "application"),
        )
        val inventory = LinkedHashMap<String, Any?>()
        inventory["feature"] = mapOf("class" to "example.Feature")
        inventory["rules"] = rules
        val plan = RegistrationPlan.build(Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, listOf(contract), inventory))
        eq("applied", status(plan, 0))
        eq(
            "[{artifact=native-runtime-macos-arm64-1.0.jar, keep=[libnative-arm64.dylib], exclude=[libnative-x64.dylib]}]",
            contract(plan, 0)["resources"].toString(),
        )
        eq(
            textBlock(
                """
                kmp-graal-native-directives 1
                contract native-resources fallback
                artifact native-runtime-macos-arm64-1.0.jar %s
                platform macos arm64
                resource-keep native-runtime-macos-arm64-1.0.jar libnative-arm64.dylib
                resource-exclude native-runtime-macos-arm64-1.0.jar libnative-x64.dylib
                """,
            ).format(HASH),
            plan.generated[RegistrationPlan.DIRECTIVES_PATH],
        )
        val decisions = Json.requireObject(plan.document["decisions"])
        eq(
            listOf("replaced feature resource.glob 1", "retained application resource.glob 1", "retained feature resource.glob 2"),
            Json.requireArray(decisions["summary"]).map { Json.requireObject(it) }
                .map { row -> "${row["status"]} ${row["owner"]} ${row["kind"]} ${row["rules"]}" },
        )
        eq("a contract shows that this image never requests the entry", Json.requireObject(Json.requireArray(decisions["summary"])[0])["reason"])
        eq(
            true,
            RegistrationPlan.markdown(plan.document).contains(
                "`native-resources`, `native-runtime-macos-arm64-1.0.jar`: keeps `libnative-arm64.dylib`; does not embed `libnative-x64.dylib`.",
            ),
        )

        // A platform the contract says nothing about, or one whose jar is different, keeps every resource.
        val windows = RegistrationPlan.build(Inputs(Mode.OPTIMIZED, "windows", "x64", 25, true, false, hashes, listOf(contract), null))
        eq("not-applicable", status(windows, 0))
        eq(listOf("no resources entry for windows x64"), contract(windows, 0)["problems"])
        eq(
            "not-applicable",
            status(
                RegistrationPlan.build(
                    Inputs(
                        Mode.OPTIMIZED, "macos", "arm64", 25, true, false,
                        mapOf("native-runtime-macos-arm64-1.0.jar" to "b".repeat(64)), listOf(contract), null,
                    ),
                ),
                0,
            ),
        )
        eq(mapOf<String, String>(), RegistrationPlan.build(Inputs(Mode.AUDIT, "macos", "arm64", 25, true, false, hashes, listOf(contract), null)).generated)

        val head = "{\"schema\": 1, \"profile\": \"r\", \"access\": \"resources\", \"artifacts\": " +
            "[{\"name\": \"n.jar\", \"sha256\": \"" + HASH + "\", \"os\": \"macos\", \"arch\": \"arm64\"}], "
        eq(
            listOf("resources of n.jar: the contract does not pin that artifact for macos x64"),
            problems(head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"x64\"}]}"),
        )
        eq(
            listOf("n.jar: a.so is excluded without 'evidence'"),
            problems(head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"arm64\", \"exclude\": [{\"name\": \"a.so\"}]}]}"),
        )
        eq(
            listOf("n.jar: a.so is both kept and excluded"),
            problems(
                head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", " +
                    "\"arch\": \"arm64\", \"keep\": [\"a.so\"], \"exclude\": [{\"name\": \"a.so\", \"evidence\": [\"x\"]}]}]}",
            ),
        )
        // A library and its checksum are one unit, whichever of the two the contract gets wrong.
        fun pair(keep: String, exclude: String) = problems(
            head + "\"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"arm64\", " +
                "\"keep\": [\"$keep\"], \"exclude\": [{\"name\": \"$exclude\", \"evidence\": [\"x\"]}]}]}",
        )
        eq(listOf("n.jar: a.so is kept, but its checksum a.so.sha256 is excluded"), pair("a.so", "a.so.sha256"))
        eq(listOf("n.jar: a.so is excluded, but its checksum a.so.sha256 is kept"), pair("a.so.sha256", "a.so"))
        eq(listOf<String>(), pair("a.so", "b.so.sha256"))
        eq(
            listOf("resources entry needs 'artifact', 'os' and 'arch': {\"artifact\": \"n.jar\"}"),
            problems(head + "\"resources\": [{\"artifact\": \"n.jar\"}]}"),
        )
        eq(
            listOf("a resources contract lists 'resources' only, and no other contract lists them"),
            problems(head + "\"replaces\": [\"a.b\"], \"resources\": []}"),
        )
        eq(
            listOf("a resources contract lists 'resources' only, and no other contract lists them"),
            problems(
                "{\"schema\": 1, \"profile\": \"j\", \"artifacts\": [{\"name\": \"n.jar\", \"sha256\": \"" + HASH + "\", \"os\": \"macos\", " +
                    "\"arch\": \"arm64\"}], \"resources\": [{\"artifact\": \"n.jar\", \"os\": \"macos\", \"arch\": \"arm64\"}]}",
            ),
        )
    }

    private fun resourceRule(name: String, jar: String, owner: String): Map<String, Any?> {
        val json = rule("resource.glob", name, null, owner, null)
        json["entry"] = jar
        return json
    }

    /** Every profile the index ships must be acceptable as it is; a rejected one would silently do nothing. */
    @Throws(IOException::class)
    private fun bundledProfiles() {
        val base = "/dev/pyrlyn/kmpgraal/gradle/profiles/"
        val names = resource(base + "index.txt").lines().map { it.strip() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        eq(listOf("skiko-jni-0.150.2.json", "skiko-resources-0.150.2.json"), names)
        val skiko = Contract.parse("bundled:skiko-jni-0.150.2.json", resource(base + names[0]))
        eq(listOf<String>(), skiko.problems)
        eq(Contract.Access.JNI, skiko.access)
        eq(listOf("org.jetbrains.skiko", "org.jetbrains.skia"), skiko.replaces)
        eq(60, skiko.types.size)
        eq(65, skiko.types.sumOf { type -> type.methods.size })
        eq(33, skiko.types.sumOf { type -> type.fields.size })
        // macOS arm64 needs the common jar and its own runtime jar, not those of other platforms.
        val hashes = LinkedHashMap<String, String>()
        for (artifact in skiko.artifacts) if (artifact.appliesTo("macos", "arm64")) hashes[artifact.name] = artifact.sha256
        eq(listOf("skiko-awt-0.150.2.jar", "skiko-awt-runtime-macos-arm64-0.150.2.jar"), hashes.keys.toList())
        eq(listOf<String>(), skiko.mismatches(hashes, "macos", "arm64"))
        eq(1, skiko.mismatches(hashes, "linux", "x64").size)
        val plan = RegistrationPlan.build(Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, listOf(skiko), null))
        eq("{types=54, methods=55, fields=33, typesOfOtherPlatforms=6}", Json.requireObject(contract(plan, 0)["exact"]).toString())
        val directives = plan.generated.getValue(RegistrationPlan.DIRECTIVES_PATH)
        eq(true, directives.contains("scope jni org.jetbrains.skia\n"))
        eq(false, directives.contains("JumpList"))
        eq(false, plan.generated.containsKey(RegistrationPlan.METADATA_PATH))

        val resources = Contract.parse("bundled:skiko-resources-0.150.2.json", resource(base + names[1]))
        eq(listOf<String>(), resources.problems)
        eq("skiko-resources", resources.id)
        // Only the macOS runtime jars carry the library of the other architecture.
        val excluded = LinkedHashMap<String, List<String>>()
        for (rule in resources.resources) excluded.putIfAbsent("${rule.os} ${rule.arch}", rule.exclude)
        eq(
            "{macos arm64=[libskiko-macos-x64.dylib, libskiko-macos-x64.dylib.sha256], macos x64=[libskiko-macos-arm64.dylib, " +
                "libskiko-macos-arm64.dylib.sha256], linux x64=[], linux arm64=[], windows x64=[], windows arm64=[]}",
            excluded.toString(),
        )
        val both = RegistrationPlan.build(Inputs(Mode.OPTIMIZED, "macos", "arm64", 25, true, false, hashes, listOf(skiko, resources), null))
        eq(listOf("applied", "applied"), listOf(status(both, 0), status(both, 1)))
        eq(
            true,
            both.generated.getValue(RegistrationPlan.DIRECTIVES_PATH).contains(
                "platform macos arm64\nresource-keep skiko-awt-runtime-macos-arm64-0.150.2.jar libskiko-macos-arm64.dylib\n",
            ),
        )
        eq(
            true,
            both.generated.getValue(RegistrationPlan.DIRECTIVES_PATH).contains(
                "resource-exclude skiko-awt-runtime-macos-arm64-0.150.2.jar libskiko-macos-x64.dylib\n",
            ),
        )
    }

    @Throws(IOException::class)
    private fun resource(path: String): String =
        RegistrationPlanTest::class.java.getResourceAsStream(path).use { input ->
            String(input.readAllBytes(), StandardCharsets.UTF_8)
        }

    private fun rule(kind: String, type: String, member: String?, owner: String, reason: String?): MutableMap<String, Any?> {
        val json = LinkedHashMap<String, Any?>()
        json["kind"] = kind
        json["type"] = type
        if (member != null) json["member"] = member
        json["owner"] = owner
        if (reason != null) json["reason"] = reason
        return json
    }

    private fun contract(result: RegistrationPlan.Result, index: Int): Map<String, Any?> =
        Json.requireObject(Json.requireArray(result.document["contracts"])[index])

    private fun status(result: RegistrationPlan.Result, index: Int): String = contract(result, index)["status"].toString()
}
