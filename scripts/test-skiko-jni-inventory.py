#!/usr/bin/env python3
"""Dependency-free tests of the Skiko JNI inventory; no JDK, Skiko checkout or network required."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("skiko_jni_inventory", Path(__file__).with_name("skiko-jni-inventory.py"))
inventory = importlib.util.module_from_spec(spec)
spec.loader.exec_module(inventory)

FIXTURES = Path(__file__).with_name("fixtures") / "skiko-jni"
CHECKOUT = FIXTURES / "checkout"
JAVAP = (FIXTURES / "javap.txt").read_text()
INTEROP = "skiko/src/jvmMain/cpp/common/interop.cc"
COMMIT = "0" * 40


def natives_of(classes):
    return {symbol: (cls["name"], name, descriptor, static, cls["final"])
            for cls in classes.values() for name, descriptor, static, native in cls["methods"] if native
            for symbol in inventory.native_symbols(cls["name"], name, descriptor)}


def profile_of(root=CHECKOUT, natives=None):
    return inventory.build_profile(inventory.scan(root, natives), "0.0.1", "v0.0.1", COMMIT, [])


def find(items, **wanted):
    return [item for item in items if all(item[key] == value for key, value in wanted.items())]


class InventoryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.classes = inventory.parse_javap(JAVAP)
        cls.profile = profile_of(natives=natives_of(cls.classes))
        cls.types = {entry["type"]: entry for entry in cls.profile["types"]}

    def test_overloads_keep_their_own_descriptors(self):
        makes = find(self.types["org.jetbrains.skia.Shape"]["methods"], name="make")
        self.assertEqual([m["descriptor"] for m in makes],
                         ["(FF)Lorg/jetbrains/skia/Shape;", "(II)Lorg/jetbrains/skia/Shape;"])
        self.assertEqual([m["evidence"] for m in makes], [[f"{INTEROP}:34"], [f"{INTEROP}:33"]])

    def test_static_and_instance_lookups_are_told_apart(self):
        shape = self.types["org.jetbrains.skia.Shape"]
        self.assertEqual({(m["name"], m["static"]) for m in shape["methods"]},
                         {("make", True), ("area", False), ("<init>", False)})
        self.assertEqual([(f["name"], f["descriptor"], f["static"]) for f in shape["fields"]],
                         [("count", "J", True), ("left", "I", False)])

    def test_field_lookup_carries_its_site(self):
        left = find(self.types["org.jetbrains.skia.Shape"]["fields"], name="left")
        self.assertEqual(left, [{"name": "left", "descriptor": "I", "static": False, "evidence": [f"{INTEROP}:37"]}])

    def test_macros_are_expanded_before_lookups_are_read(self):
        label = self.types["org.jetbrains.skia.Label"]
        self.assertEqual(label["evidence"], [f"{INTEROP}:47"])
        self.assertEqual(label["methods"], [{"name": "getText", "descriptor": "()Ljava/lang/String;",
                                             "static": False, "evidence": [f"{INTEROP}:49"]}])

    def test_helper_function_is_resolved_at_its_call_site(self):
        run = self.types["java.lang.Runnable"]["methods"]
        self.assertEqual(run, [{"name": "run", "descriptor": "()V", "static": False,
                                "evidence": [f"{INTEROP}:61", f"{INTEROP}:65"]}])

    def test_dynamic_lookup_is_unresolved_and_keeps_the_replaced_packages(self):
        dynamic = find(self.profile["unresolved"], site=f"{INTEROP}:79")
        self.assertEqual(sorted(u["conservative"] for u in dynamic),
                         ["keep all declared members of org.jetbrains.skia",
                          "keep all declared members of org.jetbrains.skiko"])
        self.assertTrue(all("not statically known" in u["reason"] for u in dynamic))
        self.assertEqual(len(self.profile["unresolved"]), 2)

    def test_receiver_class_needs_the_native_declaration_as_proof(self):
        layer = self.types["org.jetbrains.skiko.Layer"]
        self.assertEqual(layer["platforms"], ["macos"])
        self.assertEqual([(m["name"], m["descriptor"]) for m in layer["methods"]], [("onAttached", "(Z)V")])
        unproven = profile_of()
        self.assertNotIn("org.jetbrains.skiko.Layer", [entry["type"] for entry in unproven["types"]])
        self.assertEqual(find(unproven["unresolved"], site="skiko/src/awtMain/objectiveC/macos/Layer.mm:6")[0]
                         ["conservative"], "keep all declared members of org.jetbrains.skiko.Layer")

    def test_platform_comes_from_the_source_tree(self):
        self.assertEqual(self.types["org.jetbrains.skiko.WindowErrors"]["platforms"], ["windows"])
        self.assertEqual(self.types["org.jetbrains.skia.Shape"]["platforms"], ["all"])

    def test_throw_new_and_object_arrays_imply_entries(self):
        self.assertEqual(self.types["java.lang.RuntimeException"]["methods"],
                         [{"name": "<init>", "descriptor": "(Ljava/lang/String;)V", "static": False,
                           "evidence": [f"{INTEROP}:71"]}])
        self.assertEqual(self.types["org.jetbrains.skia.Shape[]"]["evidence"], [f"{INTEROP}:74"])

    def test_dead_code_and_excluded_trees_stay_out(self):
        self.assertFalse({"org.jetbrains.skia.Retired", "org.jetbrains.skia.NotJvm"} & set(self.types))
        analyzer = inventory.scan(CHECKOUT)
        self.assertEqual(inventory.dead_lookups(analyzer.sources),
                         [(f"{INTEROP}:86", "FindClass"), (f"{INTEROP}:87", "GetMethodID")])
        self.assertEqual(analyzer.register_natives, [])

    def test_unclassified_native_tree_stops_the_scan(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "checkout"
            shutil.copytree(CHECKOUT, root)
            extra = root / "skiko/src/someNewMain/cpp"
            extra.mkdir(parents=True)
            (extra / "new.cc").write_text('void f(JNIEnv* env) { env->FindClass("org/jetbrains/skia/New"); }\n')
            with self.assertRaisesRegex(inventory.InventoryError, "someNewMain/cpp/new.cc"):
                inventory.scan(root)

    def test_output_is_deterministic(self):
        text = inventory.render(self.profile)
        self.assertEqual(text, inventory.render(profile_of(natives=natives_of(self.classes))))
        self.assertEqual(text, (FIXTURES / "expected-profile.json").read_text())
        self.assertTrue(text.endswith("}\n"))
        names = [entry["type"] for entry in self.profile["types"]]
        self.assertEqual(names, sorted(names))
        for entry in self.profile["types"]:
            for kind in ("methods", "fields"):
                keys = [(member["name"], member["descriptor"]) for member in entry[kind]]
                self.assertEqual(keys, sorted(keys))

    def test_profile_matches_the_class_files(self):
        self.assertEqual(inventory.check_members(self.profile, self.classes, "macos"), ([], []))

    def test_descriptor_mismatch_is_reported_with_what_the_class_declares(self):
        changed = inventory.parse_javap(JAVAP.replace("descriptor: (II)Lorg/jetbrains/skia/Shape;",
                                                      "descriptor: (IJ)Lorg/jetbrains/skia/Shape;"))
        errors, _ = inventory.check_members(self.profile, changed, "macos")
        self.assertEqual(len(errors), 1)
        self.assertIn("org.jetbrains.skia.Shape.make(II)Lorg/jetbrains/skia/Shape;: method not declared", errors[0])
        self.assertIn("(FF)Lorg/jetbrains/skia/Shape;, (IJ)Lorg/jetbrains/skia/Shape;", errors[0])

    def test_static_flag_removed_member_and_removed_class_are_reported(self):
        changed = JAVAP.replace("public static final void report", "public final void report")
        changed = changed.replace("  private final int left;\n    descriptor: I\n", "")
        changed = changed.replace("public class org.jetbrains.skia.Label {", "public class org.jetbrains.skia.Text {")
        errors, _ = inventory.check_members(self.profile, inventory.parse_javap(changed), "macos")
        self.assertEqual(len(errors), 3)
        self.assertTrue(any("WindowErrors.report" in e and "static=True" in e for e in errors))
        self.assertTrue(any("Shape.left:I: field not declared" in e for e in errors))
        self.assertTrue(any(e == "org.jetbrains.skia.Label: class not found" for e in errors))

    def test_jdk_class_of_another_platform_is_not_verified_rather_than_passed(self):
        profile = {"types": [{"type": "sun.awt.windows.WToolkit", "platforms": ["windows"], "methods": [],
                              "fields": []}]}
        errors, skipped = inventory.check_members(profile, {}, "macos")
        self.assertEqual(errors, [])
        self.assertEqual(len(skipped), 1)
        self.assertEqual(inventory.check_members(profile, {}, "windows")[0], ["sun.awt.windows.WToolkit: class not found"])

    def test_jar_of_another_version_or_content_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            def jar(name, payload):
                path = Path(directory) / name
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr("org/jetbrains/skia/Shape.class", payload)
                return path

            released = jar("skiko-awt-0.0.1.jar", b"released")
            profile = dict(self.profile, artifacts=[inventory.artifact_entry(released)])

            def check(path):
                return inventory.check_jar(profile, path, [], runner=lambda arguments: JAVAP)[0]

            self.assertEqual(check(released), [])
            other_version = check(jar("skiko-awt-0.0.2.jar", b"released"))
            self.assertEqual(len(other_version), 1)
            self.assertIn("is not an artifact of the skiko 0.0.1 profile", other_version[0])
            rebuilt = check(jar("skiko-awt-0.0.1.jar", b"rebuilt"))
            self.assertEqual(len(rebuilt), 1)
            self.assertIn("recorded in the profile", rebuilt[0])

    def test_javap_text_is_read_with_flags_and_hierarchy(self):
        layer = self.classes["org.jetbrains.skiko.Layer"]
        self.assertTrue(layer["final"])
        self.assertIn(("attach", "()V", False, True), layer["methods"])
        self.assertEqual(self.classes["java.lang.RuntimeException"]["super"], "java.lang.Exception")
        self.assertIn(("<init>", "(I)V", False, False), self.classes["org.jetbrains.skia.Shape"]["methods"])
        self.assertIn(("count", "J", True), self.classes["org.jetbrains.skia.Shape"]["fields"])

    def test_inherited_member_moves_to_its_declaring_class(self):
        classes = inventory.parse_javap(
            "public class org.jetbrains.skia.Base {\n  public final float left;\n    descriptor: F\n}\n"
            "public final class org.jetbrains.skia.Derived extends org.jetbrains.skia.Base {\n}\n")
        types = {"org.jetbrains.skia.Derived": {"platforms": {"all"}, "evidence": {"a.cc:1"}, "methods": {},
                                                "fields": {("left", "F", False): {"a.cc:2"}}}}
        moved = inventory.attribute_inherited(types, classes.get)
        self.assertEqual(moved, [("org.jetbrains.skia.Derived", "org.jetbrains.skia.Base", "field", "left", "F")])
        self.assertEqual(types["org.jetbrains.skia.Derived"]["fields"], {})
        self.assertEqual(types["org.jetbrains.skia.Base"]["fields"], {("left", "F", False): {"a.cc:2"}})

    def test_native_symbols_follow_the_jni_mangling(self):
        self.assertEqual(inventory.native_symbols("org.jetbrains.skia.ShapeKt", "_nSplit", "(I)[Ljava/lang/Object;"),
                         ("Java_org_jetbrains_skia_ShapeKt__1nSplit",
                          "Java_org_jetbrains_skia_ShapeKt__1nSplit__I"))

    def test_library_strings_are_checked_in_both_directions(self):
        def image(*strings):
            return b"\x7fELF\0" + b"".join(text.encode() + b"\0" for text in strings)

        # What a macOS library would spell: every applicable name and descriptor, except the class
        # that is only ever taken from a receiver.
        spelled = [text for entry in self.profile["types"]
                   if not entry["type"].endswith("[]") and entry["platforms"] != ["windows"]
                   for text in [entry["type"].replace(".", "/")]
                   + [part for kind in ("methods", "fields") for member in entry[kind]
                      for part in (member["name"], member["descriptor"])]
                   if text != "org/jetbrains/skiko/Layer"]
        good = image(*spelled, "_Java_org_jetbrains_skiko_Layer_attach", "image/png")
        errors, notes, summary = inventory.check_library(self.profile, "libskiko-macos-arm64.dylib", good)
        self.assertEqual(errors, [])
        self.assertEqual(summary["irrelevant"], ["image/png"])
        self.assertEqual(summary["unused"], [])
        self.assertTrue(any("Layer: named only through its Java_ symbols" in note for note in notes))

        extra = good + b"org/jetbrains/skia/Missing\0(J)Lorg/jetbrains/skia/Missing;\0org/jetbrains/skiko/WindowErrors\0"
        errors, _, _ = inventory.check_library(self.profile, "libskiko-macos-arm64.dylib", extra)
        self.assertEqual(len(errors), 4)
        self.assertTrue(any(e.startswith("org/jetbrains/skia/Missing: Java class name in the library") for e in errors))
        self.assertTrue(any(e.startswith("(J)Lorg/jetbrains/skia/Missing;: method descriptor") for e in errors))
        self.assertEqual(sum("WindowErrors" in e and "windows only" in e for e in errors), 2)

        code = good + b"\x08(B)I\0"
        errors, notes, _ = inventory.check_library(self.profile, "libskiko-macos-arm64.dylib", code)
        self.assertEqual(errors, [])
        self.assertTrue(any(note.startswith("(B)I at offset") for note in notes))

        errors, _, summary = inventory.check_library(self.profile, "libskiko-macos-arm64.dylib", image("image/png"))
        self.assertEqual(errors, [])
        self.assertIn("org.jetbrains.skia.Shape", summary["unused"])

    def test_trace_records_are_covered_or_missing(self):
        trace = {"reflection": [
            {"type": "org.jetbrains.skia.Shape", "jniAccessible": True,
             "methods": [{"name": "make", "parameterTypes": ["int", "int"]}], "fields": [{"name": "left"}]},
            {"type": "org.jetbrains.skia.Shape", "methods": [{"name": "notJni", "parameterTypes": []}]},
            {"type": "org.jetbrains.skia.Untraced", "jniAccessible": True},
            {"type": "java.lang.Runnable", "jniAccessible": True,
             "methods": [{"name": "other", "parameterTypes": ["java.lang.String[]"]}]},
            {"type": "java.awt.Toolkit", "jniAccessible": True}]}
        result = inventory.compare_trace(self.profile, trace)
        self.assertEqual(result["covered"], ["org.jetbrains.skia.Shape", "org.jetbrains.skia.Shape.make(II)",
                                             "org.jetbrains.skia.Shape.left", "java.lang.Runnable"])
        self.assertEqual(result["missing"], ["org.jetbrains.skia.Untraced"])
        self.assertEqual(result["foreignMembers"], ["java.lang.Runnable.other([Ljava/lang/String;)"])
        self.assertEqual(result["foreignTypes"], ["java.awt.Toolkit"])
        self.assertIn("org.jetbrains.skia.Shape.make(FF)Lorg/jetbrains/skia/Shape;", result["profileOnly"])

    def test_command_line_fails_when_the_profile_is_stale(self):
        with tempfile.TemporaryDirectory() as directory:
            current = Path(directory) / "profile.json"
            arguments = ["--source", str(CHECKOUT), "--skiko", "0.0.1", "--ref", "v0.0.1", "--commit", COMMIT]
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()) as stderr:
                self.assertEqual(inventory.main(arguments + ["--output", str(current)]), 0)
                self.assertEqual(inventory.main(arguments + ["--profile", str(current)]), 0)
                stale = json.loads(current.read_text())
                stale["types"].pop()
                current.write_text(inventory.render(stale))
                self.assertEqual(inventory.main(arguments + ["--profile", str(current)]), 1)
            self.assertIn("is not what", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
