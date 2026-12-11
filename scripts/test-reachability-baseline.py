#!/usr/bin/env python3
"""Dependency-free tests of the baseline harness; no Gradle, GraalVM or native-image required."""
import argparse
import copy
import csv
import importlib.util
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("reachability_baseline",
                                              Path(__file__).with_name("reachability-baseline.py"))
harness = importlib.util.module_from_spec(spec)
spec.loader.exec_module(harness)

FIXTURES = Path(__file__).with_name("fixtures") / "reachability-baseline"
EVIDENCE = harness.ROOT / "docs/metadata/baseline"
UNKNOWN = harness.UNKNOWN
BUILD_OUTPUT = json.loads((FIXTURES / "build-output.json").read_text(encoding="utf-8"))
ENVIRONMENT = {
    "host": {"os": "TestOS", "os_version": "1", "arch": "test64", "cpu": "Test CPU", "logical_cores": 4,
             "memory_bytes": 8 << 30},
    "toolchain": {"kotlin": "2.4.21", "compose": "1.12.2", "native_build_tools": "1.1.17", "gradle": "9.8.2",
                  "native_image": "native-image 25.0.4.1.1"},
    "source": {"commit": "a" * 40, "dirty": False},
}


def fixture_rows(name):
    with open(FIXTURES / name, newline="", encoding="utf-8") as handle:
        return list(csv.DictReader(handle))


def fixture_lines(name):
    return (FIXTURES / name).read_text(encoding="utf-8").splitlines()


def sample(workload="consumer", mode="cold", index=1, wall=30.0, build_output=BUILD_OUTPUT):
    executable = 13212664
    return {
        "schema": harness.SCHEMA, "workload": workload, "mode": mode, "index": index,
        "environment": copy.deepcopy(ENVIRONMENT), "definition": harness.definition(workload, "--verbose"),
        "build": {"gradle_wall_secs": wall, "build_output": copy.deepcopy(build_output),
                  "classpath": ["examples/consumer/launcher/build/libs/launcher.jar", "kotlin-stdlib-2.4.21.jar"],
                  "user_options": ["-H:Optimize@user+api=1"]},
        "executable": {"name": "kmp-example", "bytes": executable, "format": "Mach-O 64-bit", "sections": [
            {"kind": "segment", "name": "__TEXT", "file_bytes": 5488640, "vm_bytes": 5488640},
            {"kind": "section", "name": "__DATA,__bss", "file_bytes": 0, "vm_bytes": 744}]},
        "distribution": {"bytes": executable + 100, "files": [
            {"name": "kmp-example", "bytes": executable, "kind": "executables"},
            {"name": "libside.dylib", "bytes": 100, "kind": "jdk_libraries"}]},
        "runs": [{"wall_secs": 0.01 * step, "peak_rss_bytes": 1000 * step} for step in (3, 1, 2)],
    }


def series(**overrides):
    return [sample(mode=mode, index=index, wall=wall, **overrides)
            for mode, walls in (("cold", (30.0, 50.0, 40.0)), ("warm", (12.0, 10.0, 11.0)))
            for index, wall in enumerate(walls, 1)]


def macho(order, bits):
    wide = bits == 64
    segment_format = order + ("II16sQQQQiiII" if wide else "II16sIIIIiiII")
    section_format = order + ("16s16sQQIIIIIIII" if wide else "16s16sIIIIIIIII")

    def segment(name, vm_size, file_size, sections):
        reserved = [0] * (3 if wide else 2)
        body = b"".join(struct.pack(section_format, section, name, 0, size, 0, 0, 0, 0, flags, *reserved)
                        for section, size, flags in sections)
        size = struct.calcsize(segment_format) + len(body)
        return struct.pack(segment_format, 0x19 if wide else 0x1, size, name, 0, vm_size, 0, file_size, 7, 5,
                           len(sections), 0) + body
    # LC_UUID stands for any command the parser must step over.
    commands = [segment(b"__TEXT", 4096, 4096, [(b"__text", 100, 0x80000400)]),
                struct.pack(order + "II16s", 0x1B, 24, b"u"),
                segment(b"__DATA", 8192, 4096, [(b"__data", 8, 0), (b"__bss", 64, 1)])]
    header = struct.pack(order + "IiiIIII", 0xFEEDFACF if wide else 0xFEEDFACE, 12, 0, 2, len(commands),
                         sum(map(len, commands)), 0)
    return header + (b"\0" * 4 if wide else b"") + b"".join(commands)


def elf(order, bits):
    wide = bits == 64
    names = b"\0.text\0.bss\0.shstrtab\0"
    header_size, program_size, section_size = (64, 56, 64) if wide else (52, 32, 40)
    names_offset = header_size + program_size
    sections_offset = names_offset + len(names)
    ident = b"\x7fELF" + bytes([2 if wide else 1, 1 if order == "<" else 2, 1, 0]) + b"\0" * 8
    header = struct.pack(order + ("HHIQQQIHHHHHH" if wide else "HHIIIIIHHHHHH"), 2, 0xB7, 1, 0, header_size,
                         sections_offset, 0, header_size, program_size, 1, section_size, 4, 3)
    program = (struct.pack(order + "IIQQQQQQ", 1, 5, 0, 0, 0, 300, 400, 4096) if wide
               else struct.pack(order + "IIIIIIII", 1, 0, 0, 0, 300, 400, 5, 4096))
    section_format = order + ("IIQQQQIIQQ" if wide else "IIIIIIIIII")
    sections = [struct.pack(section_format, *fields, 0, 0, 1, 0) for fields in (
        (0, 0, 0, 0, 0, 0), (1, 1, 6, 0, 0, 100), (7, 8, 3, 0, 0, 64), (12, 3, 0, 0, names_offset, len(names)))]
    return ident + header + program + names + b"".join(sections)


def pe():
    dos = b"MZ" + b"\0" * 0x3A + struct.pack("<I", 0x80) + b"\0" * 0x40
    coff = struct.pack("<HHIIIHH", 0x8664, 2, 0, 0, 0, 240, 0x22)
    optional = struct.pack("<H", 0x20B) + b"\0" * 238
    sections = b"".join(struct.pack("<8sIIIIIIHHI", name, vm_size, 0x1000, raw_size, 0x400, 0, 0, 0, 0, 0)
                        for name, vm_size, raw_size in ((b".text", 0x1234, 0x1400), (b".svm_hea", 0x5000, 0x5000)))
    return dos + b"PE\0\0" + coff + optional + sections


class ExecutableFormats(unittest.TestCase):
    def test_macho_segments_sections_and_zero_fill(self):
        for order, bits in (("<", 64), (">", 64), ("<", 32), (">", 32)):
            with self.subTest(order=order, bits=bits):
                layout = harness.executable_layout(macho(order, bits))
                self.assertEqual(f"Mach-O {bits}-bit", layout["format"])
                self.assertEqual([
                    {"kind": "segment", "name": "__TEXT", "file_bytes": 4096, "vm_bytes": 4096},
                    {"kind": "section", "name": "__TEXT,__text", "file_bytes": 100, "vm_bytes": 100},
                    {"kind": "segment", "name": "__DATA", "file_bytes": 4096, "vm_bytes": 8192},
                    {"kind": "section", "name": "__DATA,__data", "file_bytes": 8, "vm_bytes": 8},
                    {"kind": "section", "name": "__DATA,__bss", "file_bytes": 0, "vm_bytes": 64},
                ], layout["rows"])

    def test_elf_segments_sections_and_nobits(self):
        for order, bits in (("<", 64), (">", 64), ("<", 32), (">", 32)):
            with self.subTest(order=order, bits=bits):
                layout = harness.executable_layout(elf(order, bits))
                self.assertEqual(f"ELF {bits}-bit", layout["format"])
                self.assertEqual([
                    {"kind": "segment", "name": "LOAD#0", "file_bytes": 300, "vm_bytes": 400},
                    {"kind": "section", "name": ".text", "file_bytes": 100, "vm_bytes": 100},
                    {"kind": "section", "name": ".bss", "file_bytes": 0, "vm_bytes": 64},
                    {"kind": "section", "name": ".shstrtab", "file_bytes": 22, "vm_bytes": 0},
                ], layout["rows"])

    def test_pe_sections(self):
        layout = harness.executable_layout(pe())
        self.assertEqual("PE32+", layout["format"])
        self.assertEqual([{"kind": "section", "name": ".text", "file_bytes": 0x1400, "vm_bytes": 0x1234},
                          {"kind": "section", "name": ".svm_hea", "file_bytes": 0x5000, "vm_bytes": 0x5000}],
                         layout["rows"])

    def test_unrecognised_or_truncated_file_is_unknown(self):
        for data in (b"", b"#!/bin/sh\n", macho("<", 64)[:40], elf("<", 64)[:70], pe()[:0x90], b"MZ" + b"\0" * 80):
            with self.subTest(data=data[:8]):
                self.assertEqual({"format": UNKNOWN, "rows": []}, harness.executable_layout(data))


class NativeImageOutputs(unittest.TestCase):
    def test_real_build_output_json(self):
        metrics = harness.sample_metrics(sample())
        self.assertEqual({
            "native_image_total_secs": BUILD_OUTPUT["resource_usage"]["total_secs"],
            "builder_peak_rss_bytes": 1577009152, "code_area_bytes": 5392736, "image_heap_bytes": 7536640,
            "embedded_resources_bytes": BUILD_OUTPUT["image_details"]["image_heap"]["resources"]["bytes"],
            "other_bytes": 13212664 - 5392736 - 7536640, "executable_bytes": 13212664,
            "distribution_bytes": 13212764, "sidecar_bytes": 100, "distribution_files": 2,
            "compilation_units": 10935, "types_reachable": 4074, "methods_reachable": 18516,
            "fields_reachable": 4661, "types_reflection": 242, "methods_jni": 52, "fields_jni": 58,
            "gradle_wall_secs": 30.0, "first_run_wall_secs": 0.03, "run_wall_secs": 0.02, "run_peak_rss_bytes": 2000,
        }, {key: metrics[key] for key in (
            "native_image_total_secs", "builder_peak_rss_bytes", "code_area_bytes", "image_heap_bytes",
            "embedded_resources_bytes", "other_bytes", "executable_bytes", "distribution_bytes", "sidecar_bytes",
            "distribution_files", "compilation_units", "types_reachable", "methods_reachable", "fields_reachable",
            "types_reflection", "methods_jni", "fields_jni", "gradle_wall_secs", "first_run_wall_secs",
            "run_wall_secs", "run_peak_rss_bytes")})
        self.assertEqual({key for key, *_ in harness.METRICS}, set(metrics))

    def test_missing_build_output_is_unknown_not_guessed(self):
        partial = {"image_details": {"total_bytes": 10, "code_area": {"bytes": 4}}}
        metrics = harness.sample_metrics(sample(build_output=partial))
        self.assertEqual(4, metrics["code_area_bytes"])
        for key in ("image_heap_bytes", "other_bytes", "builder_peak_rss_bytes", "types_reachable"):
            self.assertEqual(UNKNOWN, metrics[key])
        metrics = harness.sample_metrics(sample(build_output=UNKNOWN))
        self.assertEqual(UNKNOWN, metrics["native_image_total_secs"])
        self.assertEqual(13212664, metrics["executable_bytes"])

    def test_option_detection_and_harness_options(self):
        text = ("  -H:BuildOutputJSONFile=<path>*   Print\n  -H:±PrintAnalysisCallTree   Print\n"
                "  -R:±TrackDynamicAccess x\n")
        available = harness.detect_options(text)
        self.assertTrue(available["BuildOutputJSONFile"] and available["PrintAnalysisCallTree"])
        self.assertFalse(available["TrackDynamicAccess"] or available["GenerateBuildArtifactsFile"])
        self.assertEqual(["--verbose", "-H:+UnlockExperimentalVMOptions",
                          "-H:BuildOutputJSONFile=dir/build-output.json", "-H:-UnlockExperimentalVMOptions"],
                         harness.native_image_options(available, "dir"))
        nothing = harness.detect_options("  -H:Other=1\n")
        self.assertEqual(["--verbose"], harness.native_image_options(nothing, "dir"))

    def test_builder_command_echo(self):
        separator = harness.os.pathsep
        log = "\n".join([
            "> Task :launcher:nativeCompile", "Executing [", "HOME=/home/someone \\", "/opt/graal/bin/java \\",
            "-imagecp \\",
            f"/work/repo/app/build/libs/app.jar{separator}/home/someone/.gradle/caches/x/skiko-awt-0.150.2.jar \\",
            "-H:Path@driver=/work/repo/app/build/native/nativeCompile \\", "-H:+UnlockExperimentalVMOptions@user \\",
            "-H:Optimize@user+api=1 \\", "'-H:Class@explicit main-class=example.MainKt' \\",
            "'-H:Features@jar:file:///opt/graal/lib/svm/x.jar!/META-INF/native-image/p+api=a.B' \\",
            "-H:DriverWarningsCount=1", "]", "[1/8] Initializing..."])
        classpath, options = harness.parse_builder_command(log)
        self.assertEqual(["/work/repo/app/build/libs/app.jar", "/home/someone/.gradle/caches/x/skiko-awt-0.150.2.jar"],
                         classpath)
        self.assertEqual(["-H:+UnlockExperimentalVMOptions@user", "-H:Optimize@user+api=1",
                          "-H:Class@explicit main-class=example.MainKt"], options)
        self.assertEqual((UNKNOWN, UNKNOWN), harness.parse_builder_command("BUILD SUCCESSFUL"))

    def test_call_tree_csv_excerpt(self):
        # Generated and nested classes take the origin of the class that declares them.
        rows = fixture_rows("call_tree_methods.csv") + [
            {"Type": "example.MainKt$$Lambda/0x0123456789abcdef", "IsEntryPoint": "false"},
            {"Type": "example.MainKt$Inner", "IsEntryPoint": "false"}]
        self.assertEqual(22, len(rows))
        shared = "examples/consumer/shared/build/libs/shared-desktopengine.jar"
        origins = {"example.MainKt": shared, "kotlin.jvm.internal.Intrinsics": "kotlin-stdlib-2.4.21.jar"}
        modules = {"java.util": "java.base", "java.lang": "java.base", "java.util.stream": "java.base",
                   "dev.pyrlyn.kmpgraal.runtime": UNKNOWN}
        summary = harness.summarize_methods(rows, origins, modules)
        self.assertEqual(len(rows), summary["methods"])
        self.assertEqual(sum(row["IsEntryPoint"] == "true" for row in rows), summary["entry_points"])
        self.assertEqual(len(rows), summary["by_origin"]["total"])
        by_origin = {item["name"]: item["value"] for item in summary["by_origin"]["top"]}
        by_package = {item["name"]: item["value"] for item in summary["by_top_level_package"]["top"]}
        self.assertEqual({UNKNOWN: 11, "java.base": 6, shared: 3, "kotlin-stdlib-2.4.21.jar": 2}, by_origin)
        self.assertEqual({"example": 6, "com.oracle": 5, "java.util": 4, "dev.pyrlyn": 2, "java.lang": 2,
                          "kotlin.jvm": 2, "jdk.internal": 1}, by_package)
        self.assertEqual(12, summary["entry_points"])
        without_evidence = harness.summarize_methods(rows, {}, {})
        self.assertEqual([{"name": UNKNOWN, "value": len(rows)}], without_evidence["by_origin"]["top"])

    def test_call_tree_txt_root_reasons(self):
        summary = harness.summarize_roots(fixture_lines("call_tree.txt"))
        named = {f"named class {name} (as reported)": 1 for name in (
            "MethodPointerInvalidHandlerFeature", "ForeignFunctionsFeature", "ImplicitExceptionsFeature",
            "SafepointTailCallFeature", "StubForeignCallsFeatureBase", "DynamicHubInitializer")}
        self.assertEqual({UNKNOWN: 1, "JNI": 5, "reflection": 1, "entry point": 1, "caller method (as reported)": 1,
                          "bytecode position (as reported)": 1, "other (as reported)": 2, **named}, summary["kinds"])
        self.assertEqual(18, summary["roots"])
        reasons = {item["name"] for item in summary["reasons"]["top"]}
        self.assertIn("root method", reasons)
        self.assertIn("at <bytecode position>", reasons)
        self.assertEqual("JNI", harness.root_kind(
            "JNI call wrapper, registered in class com.oracle.svm.hosted.jni.JNIAccessFeature"))
        self.assertEqual(UNKNOWN, harness.root_kind("root method"))
        self.assertEqual("named class DynamicHubInitializer (as reported)", harness.root_kind(
            "Class initialization, registered in class com.oracle.svm.hosted.analysis.DynamicHubInitializer"))
        self.assertEqual("reflection", harness.root_kind(
            "Manual rescan triggered from class com.oracle.svm.hosted.reflect.ReflectionDataBuilder"))
        self.assertEqual("other (as reported)", harness.root_kind("system method included unconditionally"))

    def test_code_breakdown_scrubs_locations(self):
        scrubber = harness.Scrubber([("/work/repo", "")])
        summary, modules = harness.parse_code_breakdown(fixture_rows("code_breakdown.csv"), scrubber)
        origins = {item["name"]: item["value"] for item in summary["by_origin"]["top"]}
        self.assertEqual({"java.base": 1351220, "org.graalvm.nativeimage.runtime": 255264, "java.logging": 91392,
                          "kotlin-stdlib-2.4.21.jar": 14220, "jdk.proxy3": 9608,
                          "runtime/build/libs/runtime-0.1.0-SNAPSHOT.jar": 5260,
                          "examples/consumer/shared/build/libs/shared-desktopengine.jar": 2764}, origins)
        self.assertEqual(1729728, summary["by_origin"]["total"])
        self.assertEqual({"name": "kotlin-stdlib-2.4.21.jar: kotlin.jvm.internal", "value": 7724},
                         summary["by_package"]["top"][6])
        self.assertEqual("java.base", modules["java.util"])
        self.assertNotIn("kotlin.jvm.internal", modules)
        split = [{"Size": "1", "Module": module, "Package": "p", "Location": ""} for module in ("a", "b")]
        self.assertEqual({"p": UNKNOWN}, harness.parse_code_breakdown(split, scrubber)[1])
        self.assertTrue(harness.leaks((FIXTURES / "code_breakdown.csv").read_text(encoding="utf-8"), names=set()))
        self.assertEqual([], harness.leaks(json.dumps(summary), names=set()))

    def test_heap_histogram_excerpt(self):
        summary = harness.parse_heap_histogram(fixture_lines("histogram.txt"))
        self.assertEqual({"name": "byte[]", "objects": 42193, "bytes": 3774496}, summary["top"][0])
        self.assertEqual(8, summary["classes"])
        self.assertEqual(97769, summary["objects"])
        self.assertEqual(sum(item["bytes"] for item in summary["top"]), summary["bytes"])

    def test_dynamic_access_directories(self):
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            self.assertEqual({"entries": {}, "apis": harness.ranked({})},
                             harness.summarize_dynamic_access(directory / "none"))
            for_name = "java.lang.Class#forName(java.lang.String)"
            get_resource = "java.lang.Class#getResource(java.lang.String)"
            for entry, name, calls in (
                    ("app", "reflection-calls.json", {for_name: ["a.B.c(B.kt:8)", "a.B.d(B.kt:9)"]}),
                    ("app", "resource-calls.json", {get_resource: ["a.B.c(B.kt:1)"]}),
                    ("lib-1.0", "reflection-calls.json", {for_name: ["l.M.n(M.java:3)"]})):
                (directory / entry).mkdir(exist_ok=True)
                (directory / entry / name).write_text(json.dumps(calls), encoding="utf-8")
            summary = harness.summarize_dynamic_access(directory)
            self.assertEqual({"app": {"reflection": 2, "resource": 1}, "lib-1.0": {"reflection": 1}},
                             summary["entries"])
            self.assertEqual({"name": "reflection: java.lang.Class#forName(java.lang.String)", "value": 3},
                             summary["apis"]["top"][0])

    def test_distribution_lists_relative_names_without_the_harness_file(self):
        with tempfile.TemporaryDirectory() as path:
            output = Path(path)
            (output / "lib").mkdir()
            for name, size in (("app", 7), ("lib/side.so", 3), ("stray.txt", 2), (harness.HARNESS_FILE, 50)):
                (output / name).write_bytes(b"x" * size)
            listing = harness.distribution(output, {"executables": ["app"], "jdk_libraries": ["lib/side.so"]})
            self.assertEqual({"bytes": 12, "files": [
                {"name": "app", "bytes": 7, "kind": "executables"},
                {"name": "lib/side.so", "bytes": 3, "kind": "jdk_libraries"},
                {"name": "stray.txt", "bytes": 2, "kind": UNKNOWN}]}, listing)
            self.assertEqual(UNKNOWN, harness.distribution(output, UNKNOWN)["files"][0]["kind"])


class Measurement(unittest.TestCase):
    def test_cold_and_warm_differ_only_in_the_documented_flags(self):
        for name, workload in harness.WORKLOADS.items():
            cold, warm = (harness.gradle_arguments(workload, mode) for mode in harness.MODES)
            with self.subTest(name=name):
                self.assertEqual(sorted([*cold, "--rerun"]), sorted([*warm, "--no-build-cache"]))
                self.assertEqual(workload["task"], warm[-2])
                self.assertEqual("--rerun", warm[-1])
                self.assertIn("--no-daemon", cold)
                self.assertTrue(all((harness.ROOT / root).is_dir() for root in workload["clean"]))

    def test_gradle_properties_are_part_of_the_recorded_command(self):
        plain = harness.definition("compose-offscreen", "--verbose")
        optimized = harness.definition("compose-offscreen", "--verbose", ["reachabilityMode=optimized"])
        for mode in harness.MODES:
            self.assertNotIn("reachabilityMode", plain["gradle"][mode])
            self.assertIn(" -PreachabilityMode=optimized ", optimized["gradle"][mode])
        # Two series built with different properties must not pass for a matched pair.
        self.assertNotEqual(plain, optimized)

    def test_compose_workload_stays_strict(self):
        compose = harness.WORKLOADS["compose-offscreen"]
        self.assertIn("-PstrictMetadata=true", compose["gradle"])
        self.assertIn("-PniOpt=default", compose["gradle"])
        self.assertEqual(["-XX:MissingRegistrationReportingMode=Exit", "render", "<render-dir>"], compose["run"])
        self.assertIn("not a GUI check", compose["description"])
        self.assertEqual(16, len(harness.smoke.EXPECTED))

    def test_run_once_measures_a_real_process(self):
        with tempfile.TemporaryDirectory() as path:
            result = harness.run_once([sys.executable, "-c", "print('ok')"], Path(path) / "out")
            self.assertEqual("ok", (Path(path) / "out").read_text(encoding="utf-8").strip())
            self.assertGreater(result["wall_secs"], 0)
            if hasattr(harness.os, "wait4"):
                self.assertGreater(result["peak_rss_bytes"], 1 << 20)
                self.assertLess(result["peak_rss_bytes"], 1 << 34)
            else:
                self.assertEqual(UNKNOWN, result["peak_rss_bytes"])
            with self.assertRaises(SystemExit):
                harness.run_once([sys.executable, "-c", "raise SystemExit(3)"], Path(path) / "fail")


class Scrubbing(unittest.TestCase):
    def test_paths_become_relative_placeholders_or_names(self):
        scrubber = harness.Scrubber([("/work/repo/out/run/sample", "<sample-dir>"), ("/work/repo", ""),
                                     ("/home/someone/.gradle", "<gradle-user-home>")])
        self.assertEqual("app/build/libs/app.jar", scrubber.path("/work/repo/app/build/libs/app.jar"))
        self.assertEqual("<sample-dir>/build-output.json", scrubber.path("/work/repo/out/run/sample/build-output.json"))
        self.assertEqual("<gradle-user-home>/caches/a.jar", scrubber.path("/home/someone/.gradle/caches/a.jar"))
        self.assertEqual("a.jar", scrubber.entry("/home/someone/.gradle/caches/a.jar"))
        self.assertEqual("secret.jar", scrubber.path("/home/someone/private/secret.jar"))
        self.assertEqual("x.dll", harness.Scrubber([]).path("C:\\Users\\someone\\x.dll"))
        self.assertEqual("-H:ConfigurationFileDirectories@user=app/build/generated,<gradle-user-home>/repo/1.0",
                         scrubber.text("-H:ConfigurationFileDirectories@user=/work/repo/app/build/generated,"
                                       "/home/someone/.gradle/repo/1.0"))
        self.assertEqual("-H:Name@user+api=kmp-example java.base/java.util",
                         scrubber.text("-H:Name@user+api=kmp-example java.base/java.util"))

    def test_leak_detection(self):
        names = {"someone", "build-host-7"}
        for text in ("/home/someone/x", '"path": "/Users/a/b"', "C:\\Users\\a", "built by someone today",
                     "on build-host-7"):
            with self.subTest(text=text):
                self.assertTrue(harness.leaks(text, names))
        for text in ("java.base/java.util", "sample/gradlew -p examples/consumer", "<sample-dir>/build-output.json",
                     "https://github.com/pyrlyn/kmp-graal-native/issues/6", "12 / 34 n/a", "someoneelse",
                     "root method"):
            with self.subTest(text=text):
                self.assertEqual([], harness.leaks(text, names | {"root"}))

    def test_report_refuses_to_write_an_absolute_path(self):
        samples = series()
        for item in samples:
            item["build"]["classpath"] = ["/home/someone/.gradle/caches/kotlin-stdlib-2.4.21.jar"]
        with self.assertRaises(SystemExit) as error:
            harness.build_report(samples)
        self.assertIn("host-identifying", str(error.exception))

    def test_committed_evidence_and_fixtures_are_scrubbed(self):
        files = [path for root in (EVIDENCE, FIXTURES) for path in sorted(root.rglob("*")) if path.is_file()]
        self.assertTrue(files)
        for path in files:
            # The scrubbing fixture carries invented absolute paths on purpose.
            if path.name != "code_breakdown.csv":
                with self.subTest(path=path.name):
                    self.assertEqual([], harness.leaks(path.read_text(encoding="utf-8")))


class Report(unittest.TestCase):
    def test_statistics(self):
        self.assertEqual({"n": 3, "median": 40, "min": 30.0, "max": 50.0}, harness.stats([30.0, 50.0, 40.0]))
        self.assertEqual({"n": 4, "median": 2.5, "min": 1, "max": 4}, harness.stats([4, 1, 3, 2]))
        self.assertEqual({"n": 2, "median": 15, "min": 10, "max": 20}, harness.stats([10, UNKNOWN, 20]))
        self.assertEqual({"n": 0, "median": UNKNOWN, "min": UNKNOWN, "max": UNKNOWN},
                         harness.stats([UNKNOWN, None, True]))

    def test_aggregation(self):
        baseline = json.loads(harness.build_report(series())[0])
        consumer = baseline["workloads"]["consumer"]
        wall = {mode: consumer[mode]["metrics"]["gradle_wall_secs"] for mode in harness.MODES}
        self.assertEqual({"n": 3, "median": 40, "min": 30.0, "max": 50.0}, wall["cold"])
        self.assertEqual({"n": 3, "median": 11, "min": 10.0, "max": 12.0}, wall["warm"])
        self.assertEqual(5392736, consumer["cold"]["metrics"]["code_area_bytes"]["median"])
        self.assertEqual(0.02, consumer["cold"]["metrics"]["run_wall_secs"]["median"])
        self.assertEqual({"kind": "section", "name": "__DATA,__bss",
                          "file_bytes": {"n": 3, "median": 0, "min": 0, "max": 0},
                          "vm_bytes": {"n": 3, "median": 744, "min": 744, "max": 744}}, consumer["cold"]["sections"][1])
        self.assertEqual(100, consumer["warm"]["distribution_files"][1]["bytes"]["median"])
        self.assertEqual(6, len(baseline["samples"]))
        self.assertEqual(BUILD_OUTPUT["general_info"]["graalvm_version"],
                         baseline["environment"]["toolchain"]["graalvm_version"])
        self.assertEqual(UNKNOWN, baseline["environment"]["toolchain"]["skiko"])
        self.assertNotIn("name", consumer["build_configuration"]["general_info"])

    def test_report_is_deterministic(self):
        first = harness.build_report(series())
        second = harness.build_report(list(reversed(series())))
        self.assertEqual(first, second)
        for text in first:
            self.assertTrue(text.endswith("\n") and not text.endswith("\n\n"))
            text.encode("utf-8")
        self.assertEqual(first[0], harness.dump(json.loads(first[0])))
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            for item in series():
                harness.write(directory / "samples" / f"{item['workload']}-{item['mode']}-{item['index']}.json",
                              harness.dump(item))
            outputs = []
            for _ in range(2):
                harness.report(argparse.Namespace(directory=directory, inventory=None))
                outputs.append(((directory / "baseline.json").read_bytes(), (directory / "baseline.md").read_bytes()))
            self.assertEqual(outputs[0], outputs[1])
            self.assertEqual(first[0].encode("utf-8"), outputs[0][0])
            self.assertNotIn(b"\r", outputs[0][1])

    def test_unknown_values_are_reported_as_unknown(self):
        samples = series(build_output=UNKNOWN)
        for item in samples:
            item["build"].update(classpath=UNKNOWN, user_options=UNKNOWN)
            item["executable"].update(format=UNKNOWN, sections=[])
            for run in item["runs"]:
                run["peak_rss_bytes"] = UNKNOWN
        document, markdown = harness.build_report(samples)
        baseline = json.loads(document)
        metrics = baseline["workloads"]["consumer"]["cold"]["metrics"]
        self.assertEqual({"n": 0, "median": UNKNOWN, "min": UNKNOWN, "max": UNKNOWN}, metrics["builder_peak_rss_bytes"])
        self.assertEqual(UNKNOWN, metrics["run_peak_rss_bytes"]["median"])
        self.assertEqual(40, metrics["gradle_wall_secs"]["median"])
        self.assertEqual(UNKNOWN, baseline["inventory"])
        self.assertEqual(UNKNOWN, baseline["workloads"]["consumer"]["reports"])
        self.assertEqual(UNKNOWN, baseline["environment"]["toolchain"]["graalvm_version"])
        for expected in ("consumer / cold / builder_peak_rss_bytes: 3 of 3 samples UNKNOWN",
                         "consumer / warm / run_peak_rss_bytes: 3 of 3 samples UNKNOWN",
                         "consumer / cold: executable format UNKNOWN, no section table", "consumer: classpath UNKNOWN",
                         "consumer: analysis reports UNKNOWN (measure was run without --reports)",
                         "inventory: UNKNOWN (no --inventory file given)",
                         "environment / toolchain / skiko: UNKNOWN"):
            self.assertIn(expected, baseline["unknown"])
        self.assertIn("| native-image builder peak RSS (bytes) | UNKNOWN | UNKNOWN |", markdown)
        self.assertTrue(any("not a GUI check" in item for item in baseline["unknown"]))

    def test_skiko_version_comes_from_the_class_path(self):
        samples = series()
        for item in samples:
            item["build"]["classpath"] = ["skiko-awt-0.150.2.jar", "skiko-awt-runtime-macos-arm64-0.150.2.jar"]
        self.assertEqual("0.150.2", json.loads(harness.build_report(samples)[0])["environment"]["toolchain"]["skiko"])

    def test_mismatched_series_are_refused(self):
        for change in (lambda item: item["environment"]["host"].update(cpu="Other CPU"),
                       lambda item: item["build"].update(user_options=["-H:Optimize@user+api=3"]),
                       lambda item: item["definition"].update(run="other"),
                       lambda item: item["build"]["build_output"]["general_info"].update(garbage_collector="Other GC")):
            samples = series()
            change(samples[-1])
            with self.subTest(change=change), self.assertRaises(SystemExit):
                harness.build_report(samples)
        with self.assertRaises(SystemExit):
            harness.build_report([])

    def test_reports_and_inventory_are_rendered(self):
        reports = {"consumer": {
            "schema": 1, "workload": "consumer", "source": ENVIRONMENT["source"], "native_image_options": ["--verbose"],
            "call_tree": harness.summarize_methods(fixture_rows("call_tree_methods.csv"), {}, {}),
            "roots": harness.summarize_roots(fixture_lines("call_tree.txt")),
            "code_area": UNKNOWN, "image_heap": harness.parse_heap_histogram(fixture_lines("histogram.txt")),
            "dynamic_access": {"entries": {}, "apis": harness.ranked({})}}}
        inventory = {"jars": 6, "duplicates": [], "note": "opaque"}
        document, markdown = harness.build_report(series(), reports, inventory)
        baseline = json.loads(document)
        self.assertEqual(inventory, baseline["inventory"])
        self.assertEqual(reports["consumer"], baseline["workloads"]["consumer"]["reports"])
        self.assertIn("| duplicates | [] |", markdown)
        self.assertIn("| jars | 6 |", markdown)
        self.assertIn("Analysis roots by kind", markdown)
        self.assertIn("The report lists no dynamic-access call site", markdown)
        self.assertIn("consumer / reports / code_area: UNKNOWN", baseline["unknown"])
        self.assertTrue(any("analysis roots have no stated cause" in item for item in baseline["unknown"]))
        self.assertTrue(any("methods have an UNKNOWN origin" in item for item in baseline["unknown"]))

    def test_inventory_file_summary_is_copied_verbatim(self):
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            for item in series():
                harness.write(directory / "samples" / f"{item['workload']}-{item['mode']}-{item['index']}.json",
                              harness.dump(item))
            summary = {"entries": 6, "nested": {"z": [3, 1], "a": None}}
            (directory / "inventory.json").write_text(json.dumps({"summary": summary, "entries": [{"ignored": True}]}),
                                                      encoding="utf-8")
            arguments = argparse.Namespace(directory=directory, inventory=directory / "inventory.json")
            harness.report(arguments)
            self.assertEqual(summary, harness.load(directory / "baseline.json")["inventory"])
            (directory / "inventory.json").write_text("{}", encoding="utf-8")
            harness.report(arguments)
            self.assertEqual(UNKNOWN, harness.load(directory / "baseline.json")["inventory"])

    def test_committed_baseline_is_exactly_what_the_samples_give(self):
        directories = [path for path in sorted(EVIDENCE.iterdir()) if (path / "baseline.json").is_file()]
        self.assertTrue(directories)
        for directory in directories:
            with self.subTest(directory=directory.name):
                samples = [harness.load(path) for path in sorted((directory / "samples").glob("*.json"))]
                reports = {path.stem: harness.load(path) for path in sorted((directory / "reports").glob("*.json"))}
                committed = (directory / "baseline.json").read_text(encoding="utf-8")
                document, markdown = harness.build_report(samples, reports, json.loads(committed)["inventory"])
                self.assertEqual(committed, document)
                self.assertEqual((directory / "baseline.md").read_text(encoding="utf-8"), markdown)
                baseline = json.loads(committed)
                self.assertEqual(set(harness.WORKLOADS), set(baseline["workloads"]))
                for entry in baseline["workloads"].values():
                    self.assertGreaterEqual(min(entry[mode]["samples"] for mode in harness.MODES), 3)


class PairedSeries(unittest.TestCase):
    """Before/after series kept next to the change they measure, outside the baseline directory."""

    def test_committed_series_and_comparisons_are_reproducible_and_scrubbed(self):
        metadata = harness.ROOT / "docs/metadata"
        directories = [path.parent for path in sorted(metadata.rglob("baseline.json")) if EVIDENCE not in path.parents]
        self.assertTrue(directories)
        for directory in directories:
            with self.subTest(directory=str(directory.relative_to(metadata))):
                samples = [harness.load(path) for path in sorted((directory / "samples").glob("*.json"))]
                document, markdown = harness.build_report(samples)
                self.assertEqual((directory / "baseline.json").read_text(encoding="utf-8"), document)
                self.assertEqual((directory / "baseline.md").read_text(encoding="utf-8"), markdown)
                for path in sorted(directory.rglob("*")):
                    if path.is_file():
                        self.assertEqual([], harness.leaks(path.read_text(encoding="utf-8")), path.name)
        for comparison in sorted(metadata.rglob("compare.md")):
            with self.subTest(comparison=str(comparison.relative_to(metadata))):
                before, after = (harness.load(comparison.parent / side / "baseline.json") for side in ("compatibility", "optimized"))
                self.assertEqual(comparison.read_text(encoding="utf-8"), harness.build_comparison(before, after, allow_mismatch=True))


class Compare(unittest.TestCase):
    def baselines(self, change=None):
        before = json.loads(harness.build_report(series())[0])
        samples = series()
        for item in samples:
            item["environment"]["source"]["commit"] = "b" * 40
            item["executable"]["bytes"] -= 1000000
            item["build"]["gradle_wall_secs"] *= 2
            if change:
                change(item)
        return before, json.loads(harness.build_report(samples)[0])

    def test_paired_deltas(self):
        before, after = self.baselines()
        text = harness.build_comparison(before, after)
        self.assertIn("| executable (bytes) | 13,212,664 | 12,212,664 | -1,000,000 | -7.57% | 3 / 3 |", text)
        self.assertIn("| Gradle wall time (s) | 40.000 | 80.000 | +40.000 | +100.00% | 3 / 3 |", text)
        self.assertIn("| code area (bytes) | 5,392,736 | 5,392,736 | +0 | +0.00% | 3 / 3 |", text)
        self.assertIn("a" * 40, text)
        self.assertIn("b" * 40, text)
        self.assertNotIn("Mismatch", text)
        self.assertEqual(text, harness.build_comparison(before, after))

    def test_mismatch_is_refused_unless_allowed_and_then_printed(self):
        for change, expected in (
                (lambda item: item["environment"]["host"].update(cpu="Other CPU"),
                 'environment.host.cpu: "Test CPU" -> "Other CPU"'),
                (lambda item: item["build"].update(user_options=["-Os"]),
                 "workloads.consumer.build_configuration.user_options"),
                (lambda item: item["definition"].update(run="other"), "workloads.consumer.definition.run")):
            before, after = self.baselines(change)
            with self.subTest(expected=expected):
                with self.assertRaises(SystemExit) as error:
                    harness.build_comparison(before, after)
                self.assertIn(expected, str(error.exception))
                text = harness.build_comparison(before, after, allow_mismatch=True)
                self.assertIn("## Mismatch (comparison forced with --allow-mismatch)", text)
                self.assertIn(expected, text)

    def test_list_mismatch_names_only_the_changed_entries(self):
        self.assertEqual(['classpath: removed [], added ["generated"]'],
                         harness.differences({"classpath": ["a.jar", "b.jar"]}, {"classpath": ["a.jar", "b.jar", "generated"]}))
        self.assertEqual(['order: ["a", "b"] -> ["b", "a"]'], harness.differences({"order": ["a", "b"]}, {"order": ["b", "a"]}))

    def test_unknown_medians_give_unknown_deltas(self):
        before, after = self.baselines(lambda item: item["build"].update(build_output=UNKNOWN))
        text = harness.build_comparison(before, after, allow_mismatch=True)
        self.assertIn("| code area (bytes) | 5,392,736 | UNKNOWN | UNKNOWN | n/a | 3 / 0 |", text)


if __name__ == "__main__":
    unittest.main()
