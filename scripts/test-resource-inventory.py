#!/usr/bin/env python3
"""Dependency-free tests for resource-inventory.py; no JDK, network or GraalVM required.

The fixture jars are built in a temporary directory from fixtures/resource-inventory/jars.json,
byte for byte the same on every host. To regenerate the expected output after an intended
change: RESOURCE_INVENTORY_UPDATE=1 python3 -B scripts/test-resource-inventory.py
"""
import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import tempfile
import unittest
import zipfile

SCRIPTS = Path(__file__).resolve().parent
ROOT = SCRIPTS.parent
FIXTURES = SCRIPTS / "fixtures/resource-inventory"
POLICY = ROOT / "compose-feature/src/main/java/dev/pyrlyn/kmpgraal/RegistrationPolicy.java"
PROFILE = ROOT / "gradle-plugin/src/main/resources/dev/pyrlyn/kmpgraal/gradle/profiles/skiko-resources-0.150.2.json"
EVIDENCE = ROOT / "docs/metadata/resources/evidence"
UPDATE = os.environ.get("RESOURCE_INVENTORY_UPDATE") == "1"

spec = importlib.util.spec_from_file_location("resource_inventory", SCRIPTS / "resource-inventory.py")
inventory = importlib.util.module_from_spec(spec)
spec.loader.exec_module(inventory)


def build_jars(directory):
    """Write the fixture jars with fixed metadata so their SHA-256 never depends on the host."""
    described = json.loads((FIXTURES / "jars.json").read_text(encoding="utf-8"))
    for jar_name, entries in described.items():
        contents = {}
        for name, source in entries.items():
            if "hex" in source:
                contents[name] = bytes.fromhex(source["hex"])
            elif "text" in source:
                contents[name] = source["text"].encode("utf-8")
        for name, source in entries.items():
            if "sha256_of" in source:
                contents[name] = hashlib.sha256(contents[source["sha256_of"]]).hexdigest().encode("ascii")
        with zipfile.ZipFile(directory / jar_name, "w", zipfile.ZIP_STORED) as jar:
            for name in sorted(contents):
                info = zipfile.ZipInfo(name, date_time=(1980, 2, 1, 0, 0, 0))
                info.create_system = 3
                info.external_attr = 0o644 << 16
                jar.writestr(info, contents[name])
    return sorted(directory.glob("*.jar"))


def run(arguments):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = inventory.main([str(argument) for argument in arguments])
    return code, out.getvalue(), err.getvalue()


class SelectionTest(unittest.TestCase):
    def test_pattern_is_the_one_the_feature_compiles(self):
        source = POLICY.read_text(encoding="utf-8")
        literal = '"%s"' % inventory.FEATURE_SKIKO_PATTERN.replace("\\", "\\\\")
        self.assertIn("Pattern.compile(%s)" % literal, source)
        self.assertIn('entryName.equals("%s")' % inventory.FEATURE_EXACT, source)
        self.assertIn('entryName.startsWith("%s")' % inventory.FEATURE_PREFIX, source)
        self.assertIn("SKIKO_RESOURCE.matcher(entryName).matches()", source)

    def test_feature_selects(self):
        selected = ("libskiko-macos-arm64.dylib", "libskiko-macos-x64.dylib.sha256", "skiko-windows-x64.dll",
                    "nested/libskiko-linux-x64.so", "icudtl.dat", "composeResources/pkg/drawable/a.png")
        ignored = ("libEGL.dll", "libGLESv2.dll.sha256", "nested/icudtl.dat", "composeResources/", "skiko.properties",
                   "libskiko-macos-arm64.dylib.sha1", "libskiko-.dylib", "META-INF/MANIFEST.MF")
        for name in selected:
            self.assertTrue(inventory.feature_selects(name), name)
        for name in ignored:
            self.assertFalse(inventory.feature_selects(name), name)

    def test_name_target(self):
        self.assertEqual(("macos", "arm64"), inventory.name_target("libskiko-macos-arm64.dylib"))
        self.assertEqual(("windows", "x64"), inventory.name_target("skiko-windows-x64.dll.sha256"))
        self.assertEqual((None, None), inventory.name_target("libEGL.dll"))


class HeaderTest(unittest.TestCase):
    def test_too_short_or_foreign(self):
        for head in (b"", b"MZ", b"\x7fELF", b"\xcf\xfa\xed\xfe", b"plain text, long enough to be parsed" * 4):
            self.assertIsNone(inventory.binary_header(head), head)

    def test_class_file_is_not_a_universal_binary(self):
        self.assertIsNone(inventory.binary_header(b"\xca\xfe\xba\xbe\x00\x00\x00\x41" + b"\0" * 64))

    def test_unknown_machine_is_reported_not_guessed(self):
        head = b"\x7fELF\x02\x01\x01" + b"\0" * 9 + b"\x03\x00\x08\x00" + b"\0" * 12
        self.assertEqual({"format": "elf", "archs": ["machine-8"]}, inventory.binary_header(head))


class FamilyTest(unittest.TestCase):
    def test_locale_tail_needs_a_sibling(self):
        names = ["a/messages.properties", "a/messages_de.properties", "a/messages_pt_BR.properties",
                 "a/build_id.properties", "b/only_fr.properties", "c/pair_en.properties", "c/pair_ja.properties"]
        self.assertEqual({
            "a/messages": ["", "de", "pt_BR"],
            "a/build_id": [""],
            "b/only_fr": [""],
            "c/pair": ["en", "ja"],
        }, inventory.properties_families(names))

    def test_service_providers(self):
        self.assertEqual(["a.B", "c.D"], inventory.service_providers("# x\nc.D\n\n a.B # y\nc.D\n"))


class PortableTest(unittest.TestCase):
    def test_host_directories_are_dropped(self):
        cases = {
            "file:/home/u/.gradle/caches/x/a-1.0.jar": "a-1.0.jar",
            "jar:file:/home/u/b.jar!/META-INF/native-image/g/a/reachability-metadata.json":
                "b.jar!/META-INF/native-image/g/a/reachability-metadata.json",
            "C:\\Users\\u\\c.jar": "c.jar",
            "file:/C:/Users/u/d.jar": "d.jar",
            "/home/u/work/reachability-metadata.json": "reachability-metadata.json",
            "jrt:/java.base": "jrt:/java.base",
            "INJECTED": "INJECTED",
            "Manually added via RuntimeResourceAccess": "Manually added via RuntimeResourceAccess",
        }
        for text, expected in cases.items():
            self.assertEqual(expected, inventory.portable(text), text)
        self.assertIsNone(inventory.portable(None))


class FixtureTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        (self.directory / "jars").mkdir()
        self.jars = build_jars(self.directory / "jars")
        self.evidence = ["--embedded-resources", FIXTURES / "embedded-resources.json",
                         "--build-output", FIXTURES / "build-output.json"]

    def check(self, expected_name, actual):
        expected = FIXTURES / expected_name
        if UPDATE:
            expected.write_text(actual, encoding="utf-8")
        self.assertEqual(expected.read_text(encoding="utf-8"), actual)

    def test_expected_json_markdown_and_sanitized_evidence(self):
        sanitized = self.directory / "sanitized.json"
        markdown = self.directory / "inventory.md"
        code, out, err = run(self.jars + self.evidence + ["--markdown-out", markdown, "--sanitized-embedded-out", sanitized])
        self.assertEqual((0, ""), (code, err))
        self.check("expected.json", out)
        self.check("expected.md", markdown.read_text(encoding="utf-8"))
        self.check("expected-embedded-sanitized.json", sanitized.read_text(encoding="utf-8"))
        for text in (out, markdown.read_text(encoding="utf-8"), sanitized.read_text(encoding="utf-8")):
            self.assertNotIn(str(self.directory), text)
            self.assertNotIn("/home/builder", text)
            self.assertNotIn("Users", text)

    def test_order_and_directory_arguments_do_not_change_the_output(self):
        _, forward, _ = run(self.jars)
        _, backward, _ = run(list(reversed(self.jars)))
        _, directory, _ = run([self.directory / "jars"])
        _, markdown, _ = run(self.jars + ["--format", "markdown"])
        self.assertEqual(forward, backward)
        self.assertEqual(forward, directory)
        self.assertTrue(markdown.startswith("# Resource inventory\n"))

    def test_fixture_facts(self):
        document = inventory.build_inventory(
            self.jars, json.loads((FIXTURES / "embedded-resources.json").read_text(encoding="utf-8")),
            json.loads((FIXTURES / "build-output.json").read_text(encoding="utf-8")))
        jars = {jar["name"]: jar for jar in document["jars"]}
        mac = {entry["name"]: entry for entry in jars["skiko-awt-runtime-macos-arm64-9.9.9.jar"]["feature_selected"]}
        self.assertEqual(["arm64"], mac["libskiko-macos-arm64.dylib"]["binary"]["archs"])
        self.assertEqual(["x64"], mac["libskiko-macos-x64.dylib"]["binary"]["archs"])
        self.assertTrue(mac["libskiko-macos-arm64.dylib.sha256"]["matches_library"])
        self.assertFalse(mac["libskiko-macos-x64.dylib.sha256"]["matches_library"])
        windows = {entry["name"]: entry for entry in jars["skiko-awt-runtime-windows-x64-9.9.9.jar"]["feature_selected"]}
        self.assertEqual({"format": "pe", "archs": ["x64"]}, windows["skiko-windows-x64.dll"]["binary"])
        self.assertEqual("icu-data", windows["icudtl.dat"]["kind"])
        angle = jars["angle-9.9.9.jar"]
        self.assertEqual([], angle["feature_selected"])
        other = {entry["name"]: entry for entry in angle["other_native"]}
        self.assertEqual({"format": "mach-o-universal", "archs": ["arm64", "x64"]}, other["natives/libuniversal.dylib"]["binary"])
        self.assertIsNone(other["libGLESv2.dll.sha256"]["matches_library"])
        self.assertEqual({"resource": ["example.Loader"], "bundle": [], "service": ["example.Loader"]},
                         angle["lookup_api_mentions"])
        app = jars["app-1.0.jar"]
        self.assertEqual([{"service": "com.example.Spi", "providers": ["com.example.FirstImpl", "com.example.SecondImpl"]}],
                         app["services"])
        self.assertEqual([("drawable", []), ("drawable-dark", ["dark"]), ("font", []), ("values-fr-rCA", ["fr", "rCA"])],
                         [(group["directory"], group["qualifiers"]) for group in app["compose_resource_groups"]])
        self.assertEqual({"config/build_id": [""], "messages": ["", "de", "pt_BR"], "odd/na|me`s": [""]},
                         {family["family"]: family["locales"] for family in app["properties_families"]})
        embedded = document["image"]["embedded_resources"]
        self.assertEqual((9, 7, 1, 1), (embedded["records"], embedded["files"], embedded["directories"], embedded["missing"]))
        attributed = {resource["name"]: [source["attribution"] for source in resource["sources"]]
                      for resource in embedded["resources"]}
        self.assertEqual(["builder-injected"], attributed["META-INF/services/java.nio.file.spi.FileSystemProvider"])
        self.assertEqual(["metadata"], attributed["composeResources/app.generated.resources/drawable/logo.png"])
        self.assertEqual(["feature-pattern"], attributed["libskiko-macos-x64.dylib"])
        self.assertEqual(["metadata"], attributed["messages.properties"])
        self.assertEqual(["other"], attributed["other/tool.dat"])
        self.assertEqual(["builder-jdk"], attributed["java/lang/uniName.dat"])
        self.assertEqual([], attributed["messages_en.properties"])
        self.assertIn("libskiko-linux-arm64.so", document["image"]["feature_selected_not_embedded"])
        self.assertNotIn("libskiko-macos-arm64.dylib", document["image"]["feature_selected_not_embedded"])
        self.assertEqual(175500, document["image"]["build_output"]["image_heap_resources_bytes"])

    def test_markdown_cells_cannot_be_broken_by_entry_names(self):
        _, markdown, _ = run(self.jars + ["--format", "markdown"])
        self.assertIn("`odd/na\\|me's`", markdown)
        for line in markdown.splitlines():
            if line.startswith("| `app-1.0.jar` | `odd/"):
                self.assertEqual(5, len(re.findall(r"(?<!\\)\|", line)))

    def test_bad_input_is_an_error_without_paths(self):
        broken = self.directory / "broken.jar"
        broken.write_bytes(b"not a zip")
        shadow = self.directory / "shadow"
        shadow.mkdir()
        (shadow / self.jars[0].name).write_bytes(self.jars[1].read_bytes())
        malformed = self.directory / "malformed.json"
        malformed.write_text("{}", encoding="utf-8")
        for arguments in ([broken], [self.directory / "absent.jar"], [self.jars[0], shadow / self.jars[0].name],
                          self.jars + ["--embedded-resources", malformed],
                          self.jars + ["--build-output", FIXTURES / "embedded-resources.json"],
                          self.jars + ["--sanitized-embedded-out", self.directory / "x.json"]):
            code, out, err = run(arguments)
            self.assertEqual((2, ""), (code, out), arguments)
            self.assertTrue(err.startswith("resource-inventory: "), err)
            self.assertNotIn(str(self.directory), err)


@unittest.skipUnless(PROFILE.is_file() and (EVIDENCE / "skiko-runtime-jars.inventory.json").is_file(),
                     "profile or its evidence inventory is not in this checkout")
class ProfileTest(unittest.TestCase):
    """The shipped profile must say exactly what the committed inventory of the Maven Central jars shows."""

    def setUp(self):
        self.profile = json.loads(PROFILE.read_text(encoding="utf-8"))
        evidence = json.loads((EVIDENCE / "skiko-runtime-jars.inventory.json").read_text(encoding="utf-8"))
        self.jars = {jar["name"]: jar for jar in evidence["jars"]}

    def test_shape(self):
        self.assertEqual(["access", "artifacts", "profile", "resources", "schema", "skiko", "source", "unresolved"],
                         sorted(self.profile))
        self.assertEqual((1, "skiko-resources-0.150.2", "resources", "0.150.2"),
                         tuple(self.profile[key] for key in ("schema", "profile", "access", "skiko")))
        self.assertEqual({"repository": "https://github.com/JetBrains/skiko", "ref": "v0.150.2",
                          "commit": "caed3841b8725429bb9b9805ff162a40eb7bce47"}, self.profile["source"])
        self.assertEqual([], self.profile["unresolved"])

    def test_artifacts_match_the_inventoried_jars(self):
        names = [artifact["name"] for artifact in self.profile["artifacts"]]
        self.assertEqual(len(names), len(set(names)))
        for artifact in self.profile["artifacts"]:
            self.assertEqual(self.jars[artifact["name"]]["sha256"], artifact["sha256"], artifact["name"])
        runtime = sorted(artifact["name"] for artifact in self.profile["artifacts"] if "os" in artifact)
        self.assertEqual(runtime, sorted(entry["artifact"] for entry in self.profile["resources"]))

    def test_every_selected_entry_is_classified_and_only_foreign_architectures_are_excluded(self):
        targets = {artifact["name"]: (artifact.get("os"), artifact.get("arch")) for artifact in self.profile["artifacts"]}
        for entry in self.profile["resources"]:
            jar = self.jars[entry["artifact"]]
            target = (entry["os"], entry["arch"])
            self.assertEqual(targets[entry["artifact"]], target)
            selected = {item["name"]: item for item in jar["feature_selected"]}
            excluded = {item["name"]: item for item in entry["exclude"]}
            self.assertEqual(sorted(selected), sorted(entry["keep"] + list(excluded)), entry["artifact"])
            self.assertFalse(set(entry["keep"]) & set(excluded))
            for name in entry["keep"]:
                item = selected[name]
                if item["kind"] == "icu-data":
                    self.assertEqual("windows", entry["os"])
                    continue
                self.assertEqual(target, (item["name_os"], item["name_arch"]), name)
                if item["kind"] == "native-library":
                    self.assertEqual([entry["arch"]], item["binary"]["archs"], name)
                else:
                    self.assertTrue(item["matches_library"], name)
            for name, item in excluded.items():
                self.assertEqual(selected[name]["bytes"], item["bytes"], name)
                self.assertEqual(entry["os"], selected[name]["name_os"], name)
                self.assertNotEqual(entry["arch"], selected[name]["name_arch"], name)
                if selected[name]["kind"] == "native-library":
                    self.assertNotIn(entry["arch"], selected[name]["binary"]["archs"], name)
                self.assertTrue(item["reason"].strip())
                self.assertTrue(item["evidence"])
                for reference in item["evidence"]:
                    self.assertRegex(reference, r"^skiko/src/[A-Za-z0-9_./-]+\.kt:\d+(-\d+)?$")


if __name__ == "__main__":
    unittest.main()
