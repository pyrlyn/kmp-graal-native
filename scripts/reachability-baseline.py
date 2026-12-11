#!/usr/bin/env python3
"""Matched cold/warm Native Image builds: raw samples, deterministic baseline report, paired compare.

Measures what a build retains at the repository's current settings; changes no build file.
Offscreen rendering is the only Compose workload: it is not a GUI check.
"""
import argparse
from collections import Counter
import csv
import getpass
import importlib.util
import json
import os
from pathlib import Path
import platform
import re
import shutil
import socket
import statistics
import struct
import subprocess
import sys
import tempfile
import threading
import time
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = 1
UNKNOWN = "UNKNOWN"
MODES = ("cold", "warm")
TOP = 20

_spec = importlib.util.spec_from_file_location("platform_smoke", Path(__file__).with_name("platform-smoke.py"))
smoke = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(smoke)
EXE = ".exe" if smoke.WINDOWS else ""

CONSUMER_BUILDS = ["examples/consumer", "examples/consumer/shared", "examples/consumer/launcher",
                   "examples/consumer/plain", "gradle-plugin", "compose-feature", "runtime"]
# Gradle flags are the ones scripts/consumer-smoke.sh and scripts/render-smoke.sh (NI_STRICT=1) use.
CONSUMER_GRADLE = ["-p", "examples/consumer", "--no-daemon", "--max-workers=2", "-Dorg.gradle.jvmargs=-Xmx1536m"]
WORKLOADS = {
    "plain": {
        "description": "plain Java application without the Compose Feature (examples/consumer :plain)",
        "cwd": ".", "gradle": CONSUMER_GRADLE, "task": ":plain:nativeCompile",
        "output": "examples/consumer/plain/build/native/nativeCompile", "image": "plain-example",
        "run": [], "expect": "stdout is exactly: Hello, JVM!",
        "stdout": ["Hello, JVM!"], "clean": CONSUMER_BUILDS,
    },
    "consumer": {
        "description": "independent KMP consumer with a custom JVM target (examples/consumer :launcher)",
        "cwd": ".", "gradle": CONSUMER_GRADLE, "task": ":launcher:nativeCompile",
        "output": "examples/consumer/launcher/build/native/nativeCompile", "image": "kmp-example",
        "run": ["example.ReflectiveMessage"],
        "expect": "stdout is exactly: Hello, KMP! desktopEngine / RUNTIME=native-executable / RESOURCE_CLEANUP=ok",
        "stdout": ["Hello, KMP! desktopEngine", "RUNTIME=native-executable", "RESOURCE_CLEANUP=ok"],
        "clean": CONSUMER_BUILDS,
    },
    "compose-offscreen": {
        "description": "Compose chat sample, strict metadata, offscreen render only (sample :nativeImage); "
                       "not a GUI check",
        "cwd": "sample",
        "gradle": ["--no-daemon", "--max-workers=2", "-Dorg.gradle.jvmargs=-Xmx3g", "-PniOpt=default",
                   "-PstrictMetadata=true"],
        "task": ":nativeImage:nativeCompile",
        "output": "native-image/build/native/nativeCompile", "image": "chat-native-Odefault",
        "run": ["-XX:MissingRegistrationReportingMode=Exit", "render", "<render-dir>"],
        "expect": "exit 0 and exactly the 16 expected PNG files in <render-dir>",
        "stdout": None,
        "clean": ["sample", "sample/shared", "sample/desktopApp", "sample/androidApp", "sample/jsApp",
                  "native-image", "compose-feature", "compose-macos-arm64-metadata"],
    },
}
MODE_FLAGS = {"cold": (["--no-build-cache"], []), "warm": ([], ["--rerun"])}
CLEANED = ("build", ".gradle", ".kotlin")
DEFINITIONS = {
    "environment": "host.os is the kernel name Python reports (Darwin is macOS); host.os_version is the macOS "
                   "product version, the Linux distribution and kernel, or the Windows build. toolchain values come "
                   "from the version catalog, the Gradle wrapper, native-image --version, the build output JSON and, "
                   "for Skiko, the jar name on the image class path. source is the commit the builds ran on; dirty "
                   "ignores the evidence directory itself.",
    "cold": "Before the build, the directories " + ", ".join(CLEANED) + " of every Gradle build and project the "
            "workload uses are deleted; Gradle runs with --no-daemon and --no-build-cache. The Gradle user home "
            "(wrapper distribution, dependency and transform caches) and the operating system file cache are kept, "
            "so no download time is included. Wall time covers configuration, compilation of every included build "
            "and the Native Image step.",
    "warm": "Runs directly after its matched cold build with nothing deleted: Gradle runs with --no-daemon and "
            "--rerun on the nativeCompile task only, so bytecode is up to date and only the Native Image step is "
            "re-executed. Wall time still includes Gradle start-up and configuration.",
    "gradle_wall_secs": "Wall-clock seconds of the whole Gradle invocation, measured by this script.",
    "native_image_total_secs": "resource_usage.total_secs of the Native Image build output JSON.",
    "builder_peak_rss_bytes": "resource_usage.memory.peak_rss_bytes of the Native Image build output JSON; the "
                              "builder is not a child of the Gradle client, so it cannot be measured from outside.",
    "executable_bytes": "File size of the executable.",
    "distribution_bytes": "Sum of all file sizes in the nativeCompile output directory (executable plus sidecar "
                          "libraries). build-artifacts.json is written only because this script asks for it and is "
                          "excluded.",
    "sidecar_bytes": "distribution_bytes minus executable_bytes.",
    "size_split": "code_area_bytes, image_heap_bytes and embedded_resources_bytes come from image_details of the "
                  "build output JSON; embedded resources are part of the image heap; other_bytes is "
                  "image_details.total_bytes minus code area minus image heap.",
    "sections": "Section and segment sizes are read from the executable's own Mach-O, ELF or PE headers; "
                "file_bytes is the size occupied in the file, vm_bytes the size when loaded.",
    "counts": "analysis_results and image_details counters of the build output JSON.",
    "run": "The executable runs its fixed workload several times per build; run_wall_secs and "
           "run_peak_rss_bytes are first reduced to the median of those runs, then aggregated across builds. "
           "first_run_wall_secs is the first of them: the first start of a freshly linked executable, which "
           "includes whatever the operating system does once per new binary. Peak RSS is ru_maxrss of the child "
           "(wait4); it is UNKNOWN where the platform has no wait4.",
    "aggregation": "median, min and max over the builds of one workload and mode; UNKNOWN values are left out and "
                   "n says how many values were used.",
    "top_level_package": "First two segments of a class's package name.",
    "origin": "For a class found on the image class path: the first class-path entry that contains it. Otherwise "
              "the module the code breakdown report assigns to its package, else UNKNOWN.",
    "root_kind": "The call tree report states a parsing reason per analysis root. JNI, reflection and entry "
                 "point are assigned only when the reason names JNIAccessFeature, ReflectionDataBuilder or "
                 "CEntryPointCallStubSupport; a bare 'root method' proves no cause and is counted as UNKNOWN; every "
                 "other reason is grouped by its form only and listed as the report words it.",
    "limitations": "Offscreen rendering is not a GUI check: no window, input, focus or accessibility path is "
                   "exercised, and macOS GUI behaviour is not covered (issue #6). Numbers describe one host and "
                   "one dependency tuple and are not a prediction for any other.",
}
METRICS = [
    ("gradle_wall_secs", "Gradle wall time", "s", "build"),
    ("native_image_total_secs", "native-image total time", "s", "build"),
    ("builder_peak_rss_bytes", "native-image builder peak RSS", "bytes", "build"),
    ("first_run_wall_secs", "first run wall time", "s", "build"),
    ("run_wall_secs", "run wall time", "s", "build"),
    ("run_peak_rss_bytes", "run peak RSS", "bytes", "build"),
    ("executable_bytes", "executable", "bytes", "size"),
    ("code_area_bytes", "code area", "bytes", "size"),
    ("image_heap_bytes", "image heap", "bytes", "size"),
    ("embedded_resources_bytes", "embedded resources (inside image heap)", "bytes", "size"),
    ("other_bytes", "other data", "bytes", "size"),
    ("sidecar_bytes", "sidecar files", "bytes", "size"),
    ("distribution_bytes", "distribution", "bytes", "size"),
    ("distribution_files", "distribution files", "count", "size"),
    ("compilation_units", "compilation units", "count", "count"),
    ("image_heap_objects", "image heap objects", "count", "count"),
    ("embedded_resources", "embedded resources", "count", "count"),
] + [(f"{kind}_{what}", f"{kind} {what}", "count", "count")
     for kind in ("types", "methods", "fields") for what in ("total", "reachable", "reflection", "jni")]
BUILD_OUTPUT_PATHS = {
    "native_image_total_secs": "resource_usage.total_secs",
    "builder_peak_rss_bytes": "resource_usage.memory.peak_rss_bytes",
    "code_area_bytes": "image_details.code_area.bytes",
    "image_heap_bytes": "image_details.image_heap.bytes",
    "embedded_resources_bytes": "image_details.image_heap.resources.bytes",
    "compilation_units": "image_details.code_area.compilation_units",
    "image_heap_objects": "image_details.image_heap.objects.count",
    "embedded_resources": "image_details.image_heap.resources.count",
}
OPTIONAL_OPTIONS = ("BuildOutputJSONFile", "GenerateBuildArtifactsFile", "PrintAnalysisCallTree",
                    "PrintAnalysisCallTreeType", "TrackDynamicAccess", "BuildOutputCodeBreakdownFile",
                    "PrintHeapHistogram")
HARNESS_FILE = "build-artifacts.json"
ROOT_REGISTRARS = {"JNIAccessFeature": "JNI", "ReflectionDataBuilder": "reflection",
                   "CEntryPointCallStubSupport": "entry point"}
ABSOLUTE = re.compile(r"""(?<![\w.<>/\\-])(?:[A-Za-z]:[\\/]|/)[^\s,;'"!=:/\\][^\s,;'"!=:]*""")
LEAK = re.compile(r"""(?<![\w.<>/\\-])/[\w.-]+/[\w.-]+|\b[A-Za-z]:\\""")
# Account names too generic to tell a leak from ordinary report text such as "root method".
GENERIC_NAMES = {"root", "runner", "runneradmin", "user", "admin", "localhost"}


def die(message):
    raise SystemExit(f"reachability-baseline: {message}")


def is_number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def number(value):
    return int(value) if float(value).is_integer() else round(float(value), 6)


def pick(data, path):
    for key in path.split("."):
        if not isinstance(data, dict) or key not in data:
            return UNKNOWN
        data = data[key]
    return data


def dump(data):
    return json.dumps(data, indent=1, sort_keys=True, ensure_ascii=False) + "\n"


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


# --- scrubbing -------------------------------------------------------------------------------

class Scrubber:
    """Rewrites absolute paths so evidence never names the user, host or checkout location."""

    def __init__(self, roots):
        known = [(os.path.normcase(str(path)).rstrip("\\/"), label) for path, label in roots if path]
        self.roots = sorted(known, key=lambda item: -len(item[0]))

    def path(self, value):
        text = str(value).rstrip("\\/")
        probe = os.path.normcase(text)
        for root, label in self.roots:
            if probe == root or probe.startswith((root + "/", root + "\\")):
                rest = text[len(root):].strip("\\/").replace("\\", "/")
                return "/".join(part for part in (label, rest) if part) or "."
        return re.split(r"[\\/]", text)[-1]

    def entry(self, value):
        """Class-path entries: repository-relative, or just the file name when outside the repository."""
        path = self.path(value)
        return path.rsplit("/", 1)[-1] if path.startswith("<") else path

    def text(self, value):
        return ABSOLUTE.sub(lambda match: self.path(match.group(0)), value)


def leaks(text, names=None):
    """Absolute paths and host-identifying names that must never reach a committed file."""
    if names is None:
        host = socket.gethostname()
        names = {getpass.getuser(), host, host.split(".")[0], str(Path.home())}
    found = sorted(set(match.group(0) for match in LEAK.finditer(text)))
    for name in sorted(names):
        if len(name) >= 3 and name.lower() not in GENERIC_NAMES and re.search(rf"(?<!\w){re.escape(name)}(?!\w)", text):
            found.append(name)
    return found


# --- executable formats ----------------------------------------------------------------------

def _name(raw):
    return raw.split(b"\0", 1)[0].decode("utf-8", "replace")


def _row(kind, name, file_bytes, vm_bytes):
    return {"kind": kind, "name": name, "file_bytes": file_bytes, "vm_bytes": vm_bytes}


def parse_macho(data):
    magic = data[:4]
    table = {b"\xcf\xfa\xed\xfe": ("<", 64), b"\xfe\xed\xfa\xcf": (">", 64),
             b"\xce\xfa\xed\xfe": ("<", 32), b"\xfe\xed\xfa\xce": (">", 32)}
    if magic not in table:
        return None
    order, bits = table[magic]
    count = struct.unpack_from(order + "I", data, 16)[0]
    offset = 32 if bits == 64 else 28
    segment = struct.Struct(order + ("16sQQQQiiII" if bits == 64 else "16sIIIIiiII"))
    section = struct.Struct(order + ("16s16sQQIIIIIIII" if bits == 64 else "16s16sIIIIIIIII"))
    rows = []
    for _ in range(count):
        command, size = struct.unpack_from(order + "II", data, offset)
        if size < 8:
            # A zero-sized command would never advance; treat the file as malformed.
            raise struct.error("load command too small")
        if command == (0x19 if bits == 64 else 0x1):
            name, _, vm_size, _, file_size, _, _, sections, _ = segment.unpack_from(data, offset + 8)
            rows.append(_row("segment", _name(name), file_size, vm_size))
            for index in range(sections):
                fields = section.unpack_from(data, offset + 8 + segment.size + index * section.size)
                # Zero-fill sections (S_ZEROFILL, S_GB_ZEROFILL, S_THREAD_LOCAL_ZEROFILL) occupy no file bytes.
                zero_fill = fields[8] & 0xFF in (0x1, 0xC, 0x12)
                rows.append(_row("section", f"{_name(fields[1])},{_name(fields[0])}",
                                 0 if zero_fill else fields[3], fields[3]))
        offset += size
    return {"format": f"Mach-O {bits}-bit", "rows": rows}


ELF_SEGMENTS = {0: "NULL", 1: "LOAD", 2: "DYNAMIC", 3: "INTERP", 4: "NOTE", 6: "PHDR", 7: "TLS",
                0x6474E550: "GNU_EH_FRAME", 0x6474E551: "GNU_STACK", 0x6474E552: "GNU_RELRO",
                0x6474E553: "GNU_PROPERTY"}


def parse_elf(data):
    if data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] not in (1, 2):
        return None
    bits, order = (32, 64)[data[4] - 1], "<>"[data[5] - 1]
    header = struct.unpack_from(order + ("HHIQQQIHHHHHH" if bits == 64 else "HHIIIIIHHHHHH"), data, 16)
    _, _, _, _, ph_offset, sh_offset, _, _, ph_size, ph_count, sh_size, sh_count, names_index = header
    section = struct.Struct(order + ("IIQQQQIIQQ" if bits == 64 else "IIIIIIIIII"))
    program = struct.Struct(order + ("IIQQQQQQ" if bits == 64 else "IIIIIIII"))
    rows = []
    for index in range(ph_count):
        fields = program.unpack_from(data, ph_offset + index * ph_size)
        file_size, vm_size = (fields[5], fields[6]) if bits == 64 else (fields[4], fields[5])
        rows.append(_row("segment", f"{ELF_SEGMENTS.get(fields[0], hex(fields[0]))}#{index}", file_size, vm_size))
    sections = [section.unpack_from(data, sh_offset + index * sh_size) for index in range(sh_count)]
    names = sections[names_index] if names_index < len(sections) else None
    for fields in sections[1:]:
        name = _name(data[names[4] + fields[0]:names[4] + names[5]]) if names else str(fields[0])
        # SHT_NOBITS occupies no file bytes; only SHF_ALLOC sections are loaded.
        rows.append(_row("section", name, 0 if fields[1] == 8 else fields[5], fields[5] if fields[2] & 2 else 0))
    return {"format": f"ELF {bits}-bit", "rows": rows}


def parse_pe(data):
    if data[:2] != b"MZ" or len(data) < 0x40:
        return None
    start = struct.unpack_from("<I", data, 0x3C)[0]
    if data[start:start + 4] != b"PE\0\0":
        return None
    _, count, _, _, _, optional_size, _ = struct.unpack_from("<HHIIIHH", data, start + 4)
    optional_magic = struct.unpack_from("<H", data, start + 24)[0] if optional_size else 0
    rows = []
    for index in range(count):
        name, vm_size, _, raw_size = struct.unpack_from("<8sIII", data, start + 24 + optional_size + index * 40)
        rows.append(_row("section", _name(name), raw_size, vm_size))
    return {"format": "PE32+" if optional_magic == 0x20B else "PE32", "rows": rows}


def executable_layout(data):
    """Section table from the file's own headers: stdlib only, so no binutils on any CI host."""
    for parser in (parse_macho, parse_elf, parse_pe):
        try:
            parsed = parser(data)
        except (struct.error, IndexError):
            # A truncated or malformed header proves nothing about the layout.
            parsed = None
        if parsed:
            return parsed
    return {"format": UNKNOWN, "rows": []}


# --- Native Image outputs --------------------------------------------------------------------

def detect_options(expert_text):
    names = set(re.findall(r"^\s*-H:[±+-]?(\w+)", expert_text, re.M))
    return {name: name in names for name in OPTIONAL_OPTIONS}


def parse_builder_command(log_text):
    """Class path and user-origin options from the driver's --verbose echo of the builder command."""
    block = re.search(r"^Executing \[\r?\n(.*?)^\]", log_text, re.S | re.M)
    if not block:
        return UNKNOWN, UNKNOWN
    lines = [line.rstrip().removesuffix("\\").strip().strip("'") for line in block.group(1).splitlines()]
    classpath = lines[lines.index("-imagecp") + 1].split(os.pathsep) if "-imagecp" in lines[:-1] else UNKNOWN
    options = [line for line in lines if re.match(r"-H:[^=@]+@(?:user|explicit)", line)]
    return classpath, options


def ranked(counter, limit=TOP):
    order = sorted(counter.items(), key=lambda item: (-item[1], item[0]))
    return {"groups": len(order), "total": sum(counter.values()),
            "top": [{"name": name, "value": value} for name, value in order[:limit]],
            "other": sum(value for _, value in order[limit:])}


def top_level_package(type_name):
    package = type_name.rsplit(".", 1)[0] if "." in type_name else ""
    return ".".join(package.split(".")[:2]) or "<default>"


def class_origins(classpath, scrubber):
    """First class-path entry containing each class, as the class loader resolves it."""
    origins = {}
    for entry in classpath:
        path, label = Path(entry), scrubber.entry(entry)
        if path.is_dir():
            names = (str(item.relative_to(path)).replace(os.sep, "/") for item in path.rglob("*.class"))
        elif zipfile.is_zipfile(path):
            with zipfile.ZipFile(path) as archive:
                names = [name for name in archive.namelist() if name.endswith(".class")]
        else:
            continue
        for name in names:
            name = re.sub(r"^META-INF/versions/\d+/", "", name)
            origins.setdefault(name[:-6].replace("/", "."), label)
    return origins


def summarize_methods(rows, origins, modules):
    """rows: call_tree_methods CSV records. origins/modules may be empty: then the origin is UNKNOWN."""
    packages, by_origin, entry_points, total = Counter(), Counter(), 0, 0
    for row in rows:
        total += 1
        entry_points += row["IsEntryPoint"] == "true"
        name = row["Type"]
        packages[top_level_package(name)] += 1
        # Lambdas and proxies are generated classes; they belong to the class that declares them.
        outer = re.split(r"\$\$Lambda|\$\$", name)[0]
        package = name.rsplit(".", 1)[0] if "." in name else ""
        by_origin[origins.get(name) or origins.get(outer) or origins.get(outer.split("$")[0])
                  or modules.get(package) or UNKNOWN] += 1
    return {"methods": total, "entry_points": entry_points, "by_top_level_package": ranked(packages),
            "by_origin": ranked(by_origin)}


def parse_code_breakdown(rows, scrubber):
    """rows: <image>.code_breakdown.csv records (Size, Module, Package, Location)."""
    by_origin, by_package, modules = Counter(), Counter(), {}
    for row in rows:
        size, module = int(row["Size"]), row["Module"]
        origin = module or (scrubber.entry(row["Location"]) if row["Location"] else UNKNOWN)
        by_origin[origin] += size
        by_package[f"{origin}: {row['Package']}"] += size
        if module:
            # A package split over two modules gives no single origin.
            modules[row["Package"]] = module if modules.get(row["Package"], module) == module else UNKNOWN
    return {"by_origin": ranked(by_origin), "by_package": ranked(by_package)}, modules


def root_kind(reason):
    if reason in ("", "root method"):
        return UNKNOWN
    registrar = re.search(r"\bclass [\w.$]*?(\w+)\s*$", reason)
    if registrar:
        return ROOT_REGISTRARS.get(registrar.group(1), f"named class {registrar.group(1)} (as reported)")
    if reason.startswith("at "):
        return "bytecode position (as reported)"
    if reason.startswith("AnalysisMethod<"):
        return "caller method (as reported)"
    return "other (as reported)"


def summarize_roots(lines):
    """lines: TXT call tree; only top-level 'entry' lines carry a parsing reason."""
    kinds, reasons = Counter(), Counter()
    for line in lines:
        match = re.match(r"[├└]── entry .*? id=\d+, parsing reason:\s*(.*?)\s*$", line)
        if match:
            reason = match.group(1)
            kinds[root_kind(reason)] += 1
            reasons[re.sub(r"^at .*", "at <bytecode position>",
                           re.sub(r"^AnalysisMethod<.*", "AnalysisMethod<...>", reason)) or UNKNOWN] += 1
    return {"roots": sum(kinds.values()), "kinds": dict(kinds), "reasons": ranked(reasons)}


def parse_heap_histogram(lines):
    """Rows of the '=== Total ===' table: count, size, class."""
    classes, in_total = [], False
    for line in lines:
        if line.startswith("==="):
            in_total = line.strip() == "=== Total ==="
            continue
        match = re.match(r"\s*(\d+)\s+(\d+)\s+[\d.]+%\s+[\d.]+%\s+(\S.*?)\s*$", line) if in_total else None
        if match:
            classes.append({"name": match.group(3), "objects": int(match.group(1)), "bytes": int(match.group(2))})
    classes.sort(key=lambda item: (-item["bytes"], item["name"]))
    return {"classes": len(classes), "objects": sum(item["objects"] for item in classes),
            "bytes": sum(item["bytes"] for item in classes), "top": classes[:TOP]}


def summarize_dynamic_access(directory):
    """dynamic-access/<class-path entry>/<kind>-calls.json: API -> call sites."""
    entries, apis = {}, Counter()
    if directory.is_dir():
        for path in sorted(directory.glob("*/*-calls.json")):
            calls = load(path)
            kind = path.name.removesuffix("-calls.json")
            entries.setdefault(path.parent.name, {})[kind] = sum(len(sites) for sites in calls.values())
            for api, sites in calls.items():
                apis[f"{kind}: {api}"] += len(sites)
    return {"entries": entries, "apis": ranked(apis)}


# --- environment -----------------------------------------------------------------------------

def _try(function):
    try:
        value = function()
    except Exception:  # noqa: BLE001 - a missing host fact is reported as UNKNOWN, never guessed
        return UNKNOWN
    return UNKNOWN if value in (None, "") else value


def _cpu():
    system = platform.system()
    if system == "Darwin":
        return subprocess.run(["sysctl", "-n", "machdep.cpu.brand_string"], capture_output=True, text=True,
                              check=True).stdout.strip()
    if system == "Linux":
        text = Path("/proc/cpuinfo").read_text(encoding="utf-8", errors="replace")
        return re.search(r"^(?:model name|Model|Hardware)\s*:\s*(.+)$", text, re.M).group(1).strip()
    if system == "Windows":
        import winreg
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0") as key:
            return winreg.QueryValueEx(key, "ProcessorNameString")[0].strip()
    return None


def _memory():
    if hasattr(os, "sysconf"):
        return os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES")
    import ctypes

    class Status(ctypes.Structure):
        _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [
            (name, ctypes.c_ulonglong) for name in ("total", "free", "page_total", "page_free", "virtual_total",
                                                    "virtual_free", "extended")]
    status = Status(length=ctypes.sizeof(Status))
    ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
    return status.total


def _os_version():
    system = platform.system()
    if system == "Darwin":
        return platform.mac_ver()[0]
    if system == "Linux":
        return f"{platform.freedesktop_os_release().get('PRETTY_NAME', 'Linux')}, kernel {platform.release()}"
    return platform.version()


def catalog_versions():
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    wrapper = (ROOT / "sample/gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    gradle = re.search(r"gradle-(.+?)-(?:bin|all)\.zip", wrapper)
    return {"kotlin": versions.get("kotlin", UNKNOWN), "compose": versions.get("compose", UNKNOWN),
            "native_build_tools": versions.get("nativeBuildTools", UNKNOWN),
            "gradle": gradle.group(1) if gradle else UNKNOWN}


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()


def environment(native_image, out):
    exclude = _try(lambda: f":(exclude){out.resolve().relative_to(ROOT).as_posix()}")
    return {
        "host": {"os": platform.system(), "os_version": _try(_os_version), "arch": platform.machine(),
                 "cpu": _try(_cpu), "logical_cores": os.cpu_count() or UNKNOWN, "memory_bytes": _try(_memory)},
        "toolchain": {**catalog_versions(),
                      "native_image": _try(lambda: launch([native_image, "--version"]).splitlines()[0].strip())},
        # The evidence directory itself is excluded: writing samples must not make the tree look dirty.
        "source": {"commit": _try(lambda: git("rev-parse", "HEAD")),
                   "dirty": _try(lambda: bool(git("status", "--porcelain", "--", ".",
                                                  *([exclude] if exclude != UNKNOWN else []))))},
    }


# --- measurement -----------------------------------------------------------------------------

def shell(command):
    if smoke.WINDOWS:
        return [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", subprocess.list2cmdline(command)]
    return command


def launch(command):
    return subprocess.run(shell([str(part) for part in command]), capture_output=True, text=True,
                          encoding="utf-8", errors="replace", check=True, timeout=300).stdout


def gradle_arguments(spec, mode, properties=()):
    build_flags, task_flags = MODE_FLAGS[mode]
    return [*spec["gradle"], *(f"-P{item}" for item in properties), *build_flags, spec["task"], *task_flags]


def definition(name, options_template, properties=()):
    spec = WORKLOADS[name]
    return {"description": spec["description"], "gradle_working_directory": spec["cwd"],
            "gradle": {mode: " ".join(["sample/gradlew", *gradle_arguments(spec, mode, properties)]) for mode in MODES},
            "cleaned_before_cold": [f"{root}/{{{','.join(CLEANED)}}}" for root in spec["clean"]],
            "native_image_options": options_template,
            "output_directory": spec["output"], "executable": spec["image"],
            "run": " ".join([spec["image"], *spec["run"]]), "run_check": spec["expect"]}


def native_image_options(available, directory, extra=()):
    """Value for NATIVE_IMAGE_OPTIONS; --verbose only echoes the builder command into the log."""
    options = ["--verbose"]
    experimental = [f"-H:BuildOutputJSONFile={directory}/build-output.json"] * available["BuildOutputJSONFile"]
    experimental += ["-H:+GenerateBuildArtifactsFile"] * available["GenerateBuildArtifactsFile"]
    experimental += extra
    if experimental:
        # Re-locked afterwards so the project's own arguments are judged exactly as without the harness.
        options += ["-H:+UnlockExperimentalVMOptions", *experimental, "-H:-UnlockExperimentalVMOptions"]
    return options


def run_gradle(spec, mode, options, log, properties=()):
    wrapper = ROOT / "sample" / ("gradlew.bat" if smoke.WINDOWS else "gradlew")
    env = dict(os.environ, NATIVE_IMAGE_OPTIONS=" ".join(options))
    begin = time.perf_counter()
    with open(log, "wb") as stream:
        code = subprocess.run(shell([str(wrapper), *gradle_arguments(spec, mode, properties)]), cwd=ROOT / spec["cwd"], env=env,
                              stdout=stream, stderr=subprocess.STDOUT, timeout=3600).returncode
    seconds = time.perf_counter() - begin
    text = log.read_text(encoding="utf-8", errors="replace")
    if code != 0:
        print("\n".join(text.splitlines()[-60:]), file=sys.stderr)
        die(f"Gradle failed with exit {code}; full log: {log.name}")
    return round(seconds, 3), text


def run_once(command, stdout, timeout=300):
    """Wall time and peak RSS of one process; wait4 is the only stdlib source of the child's own peak RSS."""
    with open(stdout, "wb") as out, open(f"{stdout}.err", "wb") as err:
        begin = time.perf_counter()
        process = subprocess.Popen([str(part) for part in command], cwd=ROOT, stdout=out, stderr=err)
        watchdog = threading.Timer(timeout, process.kill)
        watchdog.start()
        try:
            if hasattr(os, "wait4"):
                _, status, usage = os.wait4(process.pid, 0)
                seconds = time.perf_counter() - begin
                process.returncode = os.waitstatus_to_exitcode(status)
                # ru_maxrss is bytes on macOS and KiB on Linux and the BSDs.
                rss = usage.ru_maxrss * (1 if sys.platform == "darwin" else 1024)
            else:
                process.wait()
                seconds, rss = time.perf_counter() - begin, UNKNOWN
        finally:
            watchdog.cancel()
    if process.returncode != 0:
        die(f"{Path(str(command[0])).name} exited with {process.returncode}; see {stdout}")
    return {"wall_secs": round(seconds, 4), "peak_rss_bytes": rss}


def run_workload(name, binary, work, label, runs):
    spec, results = WORKLOADS[name], []
    for index in range(1, runs + 1):
        stdout = work / f"{label}-run{index}.out"
        render = work / f"{label}-render{index}"
        results.append(run_once([binary, *(str(render) if arg == "<render-dir>" else arg for arg in spec["run"])],
                                stdout))
        if spec["stdout"] is None:
            if smoke.inventory(render) != smoke.EXPECTED:
                die(f"{name}: render did not produce exactly the {len(smoke.EXPECTED)} expected PNG files")
            shutil.rmtree(render)
        elif stdout.read_text(encoding="utf-8").splitlines() != spec["stdout"]:
            die(f"{name}: unexpected output, see {stdout}")
    return results


def distribution(output, artifacts):
    kinds = {name: kind for kind, names in artifacts.items() for name in names} if isinstance(artifacts, dict) else {}
    files = [{"name": path.relative_to(output).as_posix(), "bytes": path.stat().st_size,
              "kind": kinds.get(path.relative_to(output).as_posix(), UNKNOWN)}
             for path in sorted(output.rglob("*")) if path.is_file() and not path.is_symlink()
             and path.name != HARNESS_FILE]
    return {"bytes": sum(item["bytes"] for item in files), "files": files}


def clean(spec):
    for root in spec["clean"]:
        for name in CLEANED:
            shutil.rmtree(ROOT / root / name, ignore_errors=True)


def measure_sample(name, mode, index, context):
    spec, label = WORKLOADS[name], f"{name}-{mode}-{index}"
    directory = context["work"] / label
    directory.mkdir(parents=True)
    scrubber = context["scrubber"](directory)
    if mode == "cold":
        clean(spec)
    print(f"{label}: building", flush=True)
    options = native_image_options(context["available"], directory)
    seconds, log = run_gradle(spec, mode, options, directory / "gradle.log", context["properties"])
    output = ROOT / spec["output"]
    binary = output / (spec["image"] + EXE)
    build_output = load(directory / "build-output.json") if (directory / "build-output.json").is_file() else UNKNOWN
    artifacts = load(output / HARNESS_FILE) if (output / HARNESS_FILE).is_file() else UNKNOWN
    classpath, options = parse_builder_command(log)
    layout = executable_layout(binary.read_bytes())
    sample = {
        "schema": SCHEMA, "workload": name, "mode": mode, "index": index,
        "environment": context["environment"], "definition": context["definitions"][name],
        "build": {"gradle_wall_secs": seconds, "build_output": build_output,
                  "classpath": UNKNOWN if classpath == UNKNOWN else [scrubber.entry(entry) for entry in classpath],
                  "user_options": UNKNOWN if options == UNKNOWN else [scrubber.text(option) for option in options]},
        "executable": {"name": binary.name, "bytes": binary.stat().st_size, "format": layout["format"],
                       "sections": layout["rows"]},
        "distribution": distribution(output, artifacts),
        "runs": run_workload(name, binary, directory, label, context["runs"]),
    }
    write(context["out"] / "samples" / f"{label}.json", dump(sample))
    print(f"{label}: gradle {seconds}s, executable {sample['executable']['bytes']} bytes", flush=True)


def newest(directory, pattern):
    matches = sorted(path for path in directory.glob(pattern) if not path.is_symlink())
    return matches[-1] if matches else None


def read_csv(path):
    with open(path, newline="", encoding="utf-8", errors="replace") as handle:
        return list(csv.DictReader(handle))


def keep_raw(output, target):
    """Raw reports are large and name absolute paths: they stay beside the logs in the ignored out/ directory."""
    target.mkdir()
    for name in ("reports", "dynamic-access"):
        if (output / name).is_dir():
            shutil.copytree(output / name, target / name, symlinks=True)
    for path in output.glob("*.code_breakdown.csv"):
        shutil.copy2(path, target)


def measure_reports(name, context):
    """Two untimed builds: only the TXT call tree states parsing reasons, only the CSV one is tabular."""
    spec, available = WORKLOADS[name], context["available"]
    directory = context["work"] / f"{name}-reports"
    directory.mkdir(parents=True)
    scrubber, output = context["scrubber"](directory), ROOT / spec["output"]
    summary = {"schema": SCHEMA, "workload": name, "source": context["environment"]["source"],
               "call_tree": UNKNOWN, "code_area": UNKNOWN, "image_heap": UNKNOWN, "dynamic_access": UNKNOWN,
               "roots": UNKNOWN, "native_image_options": []}

    def build(kind, extra=()):
        options = native_image_options(available, directory, [
            "-H:+PrintAnalysisCallTree", f"-H:PrintAnalysisCallTreeType={kind}", *extra])
        print(f"{name}-reports: building ({kind} call tree, untimed)", flush=True)
        _, log = run_gradle(spec, "warm", options, directory / f"{kind.lower()}.log", context["properties"])
        summary["native_image_options"].append(scrubber.text(" ".join(options)))
        keep_raw(output, directory / kind.lower())
        return log

    if not (available["PrintAnalysisCallTree"] and available["PrintAnalysisCallTreeType"]):
        print(f"{name}: call tree options unavailable in this GraalVM; reports stay UNKNOWN", flush=True)
    else:
        optional = {"TrackDynamicAccess": "-H:TrackDynamicAccess=all",
                    "BuildOutputCodeBreakdownFile": "-H:+BuildOutputCodeBreakdownFile",
                    "PrintHeapHistogram": "-H:+PrintHeapHistogram"}
        log = build("CSV", [flag for option, flag in optional.items() if available[option]])
        classpath, _ = parse_builder_command(log)
        modules = {}
        breakdown = output / f"{spec['image']}.code_breakdown.csv"
        if breakdown.is_file():
            summary["code_area"], modules = parse_code_breakdown(read_csv(breakdown), scrubber)
        methods = newest(output / "reports", "call_tree_methods_*.csv")
        if methods:
            origins = class_origins(classpath, scrubber) if classpath != UNKNOWN else {}
            summary["call_tree"] = summarize_methods(read_csv(methods), origins, modules)
        histogram = newest(output / "reports", "histogram_*.txt")
        if histogram:
            lines = histogram.read_text(encoding="utf-8", errors="replace").splitlines()
            summary["image_heap"] = parse_heap_histogram(lines)
        if available["TrackDynamicAccess"]:
            summary["dynamic_access"] = summarize_dynamic_access(output / "dynamic-access")
        build("TXT")
        tree = newest(output / "reports", "call_tree_*.txt")
        if tree:
            with open(tree, encoding="utf-8", errors="replace") as handle:
                summary["roots"] = summarize_roots(handle)
    write(context["out"] / "reports" / f"{name}.json", dump(summary))


def measure(args):
    graal = os.environ.get("GRAALVM_HOME") or die("GRAALVM_HOME must point to the pinned GraalVM")
    args.out = args.out.resolve()
    if os.environ.get("NATIVE_IMAGE_OPTIONS"):
        die("unset NATIVE_IMAGE_OPTIONS: the harness sets it so the recorded build arguments are exact")
    if re.search(r"\s", str(ROOT)):
        die("the checkout path contains whitespace, which NATIVE_IMAGE_OPTIONS cannot carry")
    properties = args.gradle_property or []
    # The value ends up in the recorded command line, which is how a series states what it built.
    for item in properties:
        if not re.fullmatch(r"[A-Za-z][\w.]*=[\w.+-]+", item):
            die(f"--gradle-property takes name=value without spaces or paths, not: {item}")
    native_image = next((path for path in (Path(graal) / "bin" / name for name in
                                           (("native-image.cmd", "native-image.exe") if smoke.WINDOWS
                                            else ("native-image",))) if path.is_file()), None)
    if native_image is None:
        die("GRAALVM_HOME has no native-image launcher")
    available = detect_options(launch([native_image, "--expert-options-all"]))
    missing = sorted(name for name, present in available.items() if not present)
    print("optional native-image options missing:", ", ".join(missing) or "none", flush=True)
    names = list(WORKLOADS) if "all" in args.workload else [name for name in WORKLOADS if name in args.workload]
    (ROOT / "out").mkdir(exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="reachability-baseline.", dir=ROOT / "out"))
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
    template_scrubber = Scrubber([(work, "<sample-dir>")])
    context = {
        "available": available, "out": args.out, "work": work, "runs": args.runs, "properties": properties,
        "environment": environment(native_image, args.out),
        # Longest root wins, so the per-sample directory is named before the repository that contains it.
        "scrubber": lambda directory: Scrubber([(directory, "<sample-dir>"), (ROOT, ""), (graal, "<graalvm-home>"),
                                                (gradle_home, "<gradle-user-home>")]),
        "definitions": {name: definition(name, template_scrubber.text(" ".join(native_image_options(available, work))), properties)
                        for name in names},
    }
    for name in names:
        # A report summary from an earlier series would describe other builds than the new samples.
        for stale in [*(args.out / "samples").glob(f"{name}-*.json"), args.out / "reports" / f"{name}.json"]:
            stale.unlink(missing_ok=True)
        for index in range(1, args.builds + 1):
            for mode in MODES:
                measure_sample(name, mode, index, context)
        if args.reports:
            measure_reports(name, context)
    print(f"samples written to {args.out}; logs kept in {work.relative_to(ROOT)}", flush=True)


# --- report ----------------------------------------------------------------------------------

def sample_metrics(sample):
    build_output = sample["build"]["build_output"]
    values = {key: pick(build_output, path) for key, path in BUILD_OUTPUT_PATHS.items()}
    for kind in ("types", "methods", "fields"):
        for what in ("total", "reachable", "reflection", "jni"):
            values[f"{kind}_{what}"] = pick(build_output, f"analysis_results.{kind}.{what}")
    total = pick(build_output, "image_details.total_bytes")
    parts = (total, values["code_area_bytes"], values["image_heap_bytes"])
    values["other_bytes"] = parts[0] - parts[1] - parts[2] if all(map(is_number, parts)) else UNKNOWN
    values["gradle_wall_secs"] = sample["build"]["gradle_wall_secs"]
    values["executable_bytes"] = sample["executable"]["bytes"]
    values["distribution_bytes"] = sample["distribution"]["bytes"]
    values["distribution_files"] = len(sample["distribution"]["files"])
    values["sidecar_bytes"] = values["distribution_bytes"] - values["executable_bytes"]
    values["first_run_wall_secs"] = sample["runs"][0]["wall_secs"] if sample["runs"] else UNKNOWN
    for key, field in (("run_wall_secs", "wall_secs"), ("run_peak_rss_bytes", "peak_rss_bytes")):
        known = [run[field] for run in sample["runs"] if is_number(run[field])]
        values[key] = number(statistics.median(known)) if known else UNKNOWN
    return values


def stats(values):
    known = [value for value in values if is_number(value)]
    if not known:
        return {"n": 0, "median": UNKNOWN, "min": UNKNOWN, "max": UNKNOWN}
    return {"n": len(known), "median": number(statistics.median(known)), "min": min(known), "max": max(known)}


def aggregate_rows(samples, rows_of, fields):
    """Per-name statistics for row lists that repeat across samples; first-seen order is kept."""
    order, values = [], {}
    for sample in samples:
        for row in rows_of(sample):
            key = (row.get("kind", ""), row["name"])
            if key not in values:
                order.append(key)
                values[key] = {field: [] for field in fields}
            for field in fields:
                values[key][field].append(row[field])
    return [{"kind": kind, "name": name, **{field: stats(values[(kind, name)][field]) for field in fields}}
            for kind, name in order]


def same(items, what):
    canonical = sorted({json.dumps(item, sort_keys=True) for item in items})
    if len(canonical) > 1:
        die(f"samples disagree on {what}; measure the whole series again:\n" + "\n".join(canonical))
    return json.loads(canonical[0])


def skiko_version(samples):
    versions = sorted({match.group(1) for sample in samples if sample["build"]["classpath"] != UNKNOWN
                       for entry in sample["build"]["classpath"]
                       for match in [re.fullmatch(r"skiko-awt-(\d[\w.+-]*)\.jar", entry.rsplit("/", 1)[-1])] if match})
    if len(versions) > 1:
        die(f"several Skiko versions on the class path: {versions}")
    return versions[0] if versions else UNKNOWN


def build_configuration(sample):
    general = pick(sample["build"]["build_output"], "general_info")
    if isinstance(general, dict):
        # The image name repeats the executable name and is not a setting.
        general = {key: value for key, value in general.items() if key != "name"}
    return {"general_info": general, "user_options": sample["build"]["user_options"],
            "classpath": sample["build"]["classpath"]}


def build_report(samples, reports=None, inventory=UNKNOWN):
    """Pure function of its inputs: the same samples always give byte-identical documents."""
    reports = reports or {}
    samples = sorted(samples, key=lambda item: (list(WORKLOADS).index(item["workload"]),
                                                MODES.index(item["mode"]), item["index"]))
    if not samples:
        die("no samples")
    environment_tuple = same([sample["environment"] for sample in samples], "the environment tuple")
    graalvm = same([{key: pick(sample["build"]["build_output"], f"general_info.{key}")
                     for key in ("graalvm_version", "java_version", "vendor_version")} for sample in samples],
                   "the GraalVM version")
    environment_tuple["toolchain"].update(graalvm, skiko=skiko_version(samples))
    workloads, unknown = {}, []
    for name in [name for name in WORKLOADS if any(sample["workload"] == name for sample in samples)]:
        own = [sample for sample in samples if sample["workload"] == name]
        configuration = same([build_configuration(sample) for sample in own], f"the build configuration of {name}")
        entry = {"definition": same([sample["definition"] for sample in own], f"the definition of {name}"),
                 "build_configuration": configuration, "reports": reports.get(name, UNKNOWN)}
        for mode in MODES:
            series = [sample for sample in own if sample["mode"] == mode]
            metrics = [sample_metrics(sample) for sample in series]
            entry[mode] = {
                "samples": len(series),
                "metrics": {key: stats([values[key] for values in metrics]) for key, *_ in METRICS},
                "executable_format": same([sample["executable"]["format"] for sample in series] or [UNKNOWN],
                                          f"the executable format of {name}"),
                "sections": aggregate_rows(series, lambda sample: sample["executable"]["sections"],
                                           ("file_bytes", "vm_bytes")),
                "distribution_files": aggregate_rows(series, lambda sample: sample["distribution"]["files"],
                                                     ("bytes",)),
            }
            if not series:
                unknown.append(f"{name} / {mode}: no samples")
            unknown += [f"{name} / {mode} / {key}: {len(series) - value['n']} of {len(series)} samples UNKNOWN"
                        for key, value in entry[mode]["metrics"].items() if value["n"] < len(series)]
            unknown += [f"{name} / {mode} / distribution file {row['name']}: kind UNKNOWN"
                        for sample in series[:1] for row in sample["distribution"]["files"] if row["kind"] == UNKNOWN]
            if series and entry[mode]["executable_format"] == UNKNOWN:
                unknown.append(f"{name} / {mode}: executable format UNKNOWN, no section table")
        if entry["reports"] == UNKNOWN:
            unknown.append(f"{name}: analysis reports UNKNOWN (measure was run without --reports)")
        else:
            report = entry["reports"]
            unknown += [f"{name} / reports / {key}: UNKNOWN" for key in ("call_tree", "code_area", "image_heap",
                                                                        "dynamic_access", "roots")
                        if report.get(key, UNKNOWN) == UNKNOWN]
            roots = pick(report, f"roots.kinds.{UNKNOWN}")
            if is_number(roots):
                unknown.append(f"{name} / reports: {roots} of {report['roots']['roots']} analysis roots have no "
                               "stated cause (the report says only 'root method')")
            for label, path in (("methods", "call_tree.by_origin"), ("code area bytes", "code_area.by_origin")):
                top = pick(report, path + ".top")
                missing = sum(item["value"] for item in top if item["name"] == UNKNOWN) if top != UNKNOWN else 0
                if missing:
                    unknown.append(f"{name} / reports: {missing} {label} have an UNKNOWN origin")
        for key in ("classpath", "user_options", "general_info"):
            if configuration[key] == UNKNOWN:
                unknown.append(f"{name}: {key} UNKNOWN")
        workloads[name] = entry
    unknown += [f"environment / {group} / {key}: UNKNOWN" for group, values in sorted(environment_tuple.items())
                for key, value in sorted(values.items()) if value == UNKNOWN]
    if inventory == UNKNOWN:
        unknown.append("inventory: UNKNOWN (no --inventory file given)")
    unknown.append("GUI behaviour (window, input, focus, accessibility): not measured; offscreen render is not a "
                   "GUI check, see issue #6")
    baseline = {"schema": SCHEMA, "definitions": DEFINITIONS, "environment": environment_tuple,
                "workloads": workloads, "inventory": inventory, "unknown": unknown, "samples": samples}
    documents = dump(baseline), render_markdown(baseline)
    for text in documents:
        found = leaks(text)
        if found:
            die("refusing to write host-identifying text: " + ", ".join(found[:10]))
    return documents


def cell(value, unit="count"):
    if isinstance(value, bool):
        return json.dumps(value)
    if not is_number(value):
        return str(value)
    return f"{value:,.3f}" if unit == "s" or isinstance(value, float) else f"{value:,}"


def table(headers, rows, text=1):
    def line(cells):
        return "| " + " | ".join(str(item).replace("|", "\\|") for item in cells) + " |"
    rule = ["---"] * text + ["---:"] * (len(headers) - text)
    return "\n".join([line(headers), "|" + "|".join(rule) + "|", *map(line, rows)]) + "\n"


def series_columns(baseline):
    return [(name, mode) for name in baseline["workloads"] for mode in MODES]


def metric_table(baseline, group, render):
    columns = series_columns(baseline)
    rows = [[f"{label} ({unit})", *(render(baseline["workloads"][name][mode]["metrics"][key], unit)
                                   for name, mode in columns)]
            for key, label, unit, metric_group in METRICS if metric_group == group]
    return table(["Metric", *(f"{name} {mode}" for name, mode in columns)], rows)


def ranked_table(title, data, value):
    if data == UNKNOWN:
        return ""
    rows = [[item["name"], cell(item["value"])] for item in data["top"]]
    if data["groups"] > len(data["top"]):
        rows.append([f"other ({cell(data['groups'] - len(data['top']))} more)", cell(data["other"])])
    rows.append(["total", cell(data["total"])])
    return f"{title}\n\n" + table(["Name", value], rows) + "\n"


def median(entry, unit):
    return cell(entry["median"], unit)


def span(entry, unit):
    return UNKNOWN if entry["n"] == 0 else f"{cell(entry['min'], unit)} – {cell(entry['max'], unit)} (n={entry['n']})"


def render_markdown(baseline):
    out = ["# Reachability and size baseline (GNI07)\n",
           "Generated by `scripts/reachability-baseline.py report`; do not edit by hand. Numbers are exactly as "
           "measured on the host below and are not a prediction for any other host, version or application.\n",
           "## Environment\n",
           table(["Key", "Value"], [[f"{group}.{key}", cell(value)] for group, values in
                                    sorted(baseline["environment"].items()) for key, value in sorted(values.items())],
                 text=2),
           "## Definitions\n",
           "".join(f"- **{key}**: {value}\n" for key, value in baseline["definitions"].items()),
           "## Workloads\n"]
    for name, entry in baseline["workloads"].items():
        definition_, configuration = entry["definition"], entry["build_configuration"]
        general = configuration["general_info"]
        out.append(f"### {name}\n")
        out.append(table(["Key", "Value"], [
            ["description", definition_["description"]],
            ["cold build", f"`{definition_['gradle']['cold']}` in `{definition_['gradle_working_directory']}`"],
            ["warm build", f"`{definition_['gradle']['warm']}` in `{definition_['gradle_working_directory']}`"],
            ["NATIVE_IMAGE_OPTIONS set by the harness", f"`{definition_['native_image_options']}`"],
            ["run", f"`{definition_['run']}`"], ["run check", definition_["run_check"]],
            ["samples", ", ".join(f"{mode} {entry[mode]['samples']}" for mode in MODES)],
            *([[f"builder {key}", json.dumps(value, sort_keys=True) if isinstance(value, dict) else value]
               for key, value in sorted(general.items())] if general != UNKNOWN else [["builder", UNKNOWN]]),
            ["user-origin native-image options", UNKNOWN if configuration["user_options"] == UNKNOWN else
             " ".join(f"`{option}`" for option in configuration["user_options"])],
            ["image class path", UNKNOWN if configuration["classpath"] == UNKNOWN else
             ", ".join(configuration["classpath"])],
        ], text=2))
    out += ["## Build and run: medians\n", metric_table(baseline, "build", median),
            "## Build and run: min – max\n", metric_table(baseline, "build", span),
            "## Sizes: medians\n", metric_table(baseline, "size", median),
            "## Sizes: min – max\n", metric_table(baseline, "size", span),
            "## Size split of the executable (medians)\n"]
    rows = []
    for name, mode in series_columns(baseline):
        metrics = baseline["workloads"][name][mode]["metrics"]
        code, heap, resources, other, total = (metrics[key]["median"] for key in (
            "code_area_bytes", "image_heap_bytes", "embedded_resources_bytes", "other_bytes", "executable_bytes"))
        parts = [code, heap - resources if is_number(heap) and is_number(resources) else UNKNOWN, resources, other]
        rows.append([f"{name} {mode}", cell(total), *(
            f"{cell(part)} ({part / total:.1%})" if is_number(part) and is_number(total) and total else cell(part)
            for part in parts)])
    out += [table(["Series", "Executable (bytes)", "Code area", "Image heap without resources",
                   "Embedded resources", "Other data"], rows),
            "## Counts: medians\n", metric_table(baseline, "count", median),
            "## Counts: min – max\n", metric_table(baseline, "count", span),
            "## Executable sections and segments (median bytes)\n"]
    for name, entry in baseline["workloads"].items():
        formats = ", ".join(mode + ": " + entry[mode]["executable_format"] for mode in MODES)
        out.append(f"### {name} ({formats})\n")
        rows = {}
        for index, mode in enumerate(MODES):
            for row in entry[mode]["sections"]:
                rows.setdefault((row["kind"], row["name"]), [UNKNOWN] * 4)[index * 2:index * 2 + 2] = [
                    cell(row["file_bytes"]["median"]), cell(row["vm_bytes"]["median"])]
        out.append(table(["Kind", "Name", "cold file", "cold vm", "warm file", "warm vm"],
                         [[kind, name, *values] for (kind, name), values in rows.items()], text=2))
    out.append("## Executable versus distribution (median bytes per file)\n")
    for name, entry in baseline["workloads"].items():
        out.append(f"### {name}\n")
        rows, kinds = {}, {}
        for index, mode in enumerate(MODES):
            for row in entry[mode]["distribution_files"]:
                rows.setdefault(row["name"], [UNKNOWN] * 2)[index] = cell(row["bytes"]["median"])
        for sample in baseline["samples"]:
            if sample["workload"] == name:
                kinds.update({item["name"]: item["kind"] for item in sample["distribution"]["files"]})
        out.append(table(["File", "Kind", "cold", "warm"],
                         [[file, kinds.get(file, UNKNOWN), *values] for file, values in rows.items()], text=2))
    out.append("## Top contributors and analysis reports\n")
    for name, entry in baseline["workloads"].items():
        report = entry["reports"]
        out.append(f"### {name}\n")
        if report == UNKNOWN:
            out.append("UNKNOWN: `measure` was run without `--reports`.\n")
            continue
        options = "; ".join(f"`{item}`" for item in report["native_image_options"])
        out.append(f"From extra untimed builds with: {options}.\n")
        out.append(ranked_table("Code area by origin (bytes)", pick(report, "code_area.by_origin"), "Bytes"))
        out.append(ranked_table("Code area by origin and package (bytes)", pick(report, "code_area.by_package"),
                                "Bytes"))
        out.append(ranked_table("Call tree methods by origin", pick(report, "call_tree.by_origin"), "Methods"))
        out.append(ranked_table("Call tree methods by top-level package",
                                pick(report, "call_tree.by_top_level_package"), "Methods"))
        heap = report.get("image_heap", UNKNOWN)
        if heap != UNKNOWN:
            out.append("Image heap by class (heap histogram)\n\n" + table(
                ["Class", "Objects", "Bytes"],
                [[item["name"], cell(item["objects"]), cell(item["bytes"])] for item in heap["top"]]
                + [[f"all {cell(heap['classes'])} classes", cell(heap["objects"]), cell(heap["bytes"])]]) + "\n")
        roots = report.get("roots", UNKNOWN)
        if roots != UNKNOWN:
            entry_points = pick(report, "call_tree.entry_points")
            out.append(f"Analysis roots by kind ({cell(roots['roots'])} roots in the TXT call tree; "
                       f"{cell(entry_points)} entry points in the CSV call tree)\n\n"
                       + table(["Kind", "Roots"], [[item["name"], cell(item["value"])]
                                                   for item in ranked(roots["kinds"], len(roots["kinds"]))["top"]])
                       + "\n")
            out.append(ranked_table("Parsing reasons as reported", roots["reasons"], "Roots"))
        access = report.get("dynamic_access", UNKNOWN)
        if access != UNKNOWN:
            kinds = sorted({kind for counts in access["entries"].values() for kind in counts})
            out.append("Dynamic-access call sites per class-path entry\n\n" + (table(
                ["Class-path entry", *kinds],
                [[entry_name, *(cell(counts.get(kind, 0)) for kind in kinds)]
                 for entry_name, counts in sorted(access["entries"].items())]) if access["entries"]
                else "The report lists no dynamic-access call site in any class-path entry.\n") + "\n")
            out.append(ranked_table("Dynamic-access call sites per API", access["apis"], "Call sites"))
        missing = [key for key in ("call_tree", "code_area", "image_heap", "dynamic_access", "roots")
                   if report.get(key, UNKNOWN) == UNKNOWN]
        if missing:
            out.append("UNKNOWN: " + ", ".join(missing) + ".\n")
    out.append("## Inventory\n")
    inventory = baseline["inventory"]
    out.append(table(["Key", "Value"], [[key, value if isinstance(value, str) else json.dumps(value, sort_keys=True)]
                                        for key, value in sorted(inventory.items())], text=2)
               if isinstance(inventory, dict) else f"{UNKNOWN}\n")
    out += ["## Unresolved and UNKNOWN items\n", "".join(f"- {item}\n" for item in baseline["unknown"])]
    return "\n".join(part.rstrip("\n") + "\n" for part in out if part)


def report(args):
    samples = [load(path) for path in sorted((args.directory / "samples").glob("*.json"))]
    reports = {path.stem: load(path) for path in sorted((args.directory / "reports").glob("*.json"))}
    inventory = UNKNOWN
    if args.inventory:
        inventory = load(args.inventory).get("summary", UNKNOWN)
    baseline, markdown = build_report(samples, reports, inventory)
    write(args.directory / "baseline.json", baseline)
    write(args.directory / "baseline.md", markdown)
    print(f"wrote baseline.json and baseline.md from {len(samples)} samples")


# --- compare ---------------------------------------------------------------------------------

def differences(before, after, path=""):
    if isinstance(before, dict) and isinstance(after, dict):
        return [item for key in sorted(set(before) | set(after))
                for item in differences(before.get(key, "<absent>"), after.get(key, "<absent>"), f"{path}.{key}")]
    if before == after:
        return []
    if isinstance(before, list) and isinstance(after, list):
        removed, added = ([item for item in one if item not in other] for one, other in ((before, after), (after, before)))
        # A class path of fifty entries that gained one is unreadable when printed twice in full.
        if removed or added:
            return [f"{path.lstrip('.')}: removed {json.dumps(removed)}, added {json.dumps(added)}"]
    return [f"{path.lstrip('.')}: {json.dumps(before)} -> {json.dumps(after)}"]


def comparable(baseline):
    """What must match for a paired comparison; the source commit is expected to differ."""
    return {"definitions": baseline["definitions"],
            "environment": {key: baseline["environment"][key] for key in ("host", "toolchain")},
            "workloads": {name: {"definition": entry["definition"], "build_configuration": entry["build_configuration"]}
                          for name, entry in baseline["workloads"].items()}}


def build_comparison(before, after, allow_mismatch=False):
    shared = [name for name in WORKLOADS if name in before["workloads"] and name in after["workloads"]]
    left, right = comparable(before), comparable(after)
    for side in (left, right):
        side["workloads"] = {name: side["workloads"][name] for name in shared}
    mismatch = differences(left, right)
    if mismatch and not allow_mismatch:
        die("environment or workload definitions differ; pass --allow-mismatch to compare anyway:\n"
            + "\n".join(mismatch))
    out = ["# Baseline comparison (A = before, B = after)\n",
           table(["Side", "Commit", "Dirty"], [[side, baseline["environment"]["source"]["commit"],
                                               baseline["environment"]["source"]["dirty"]]
                                              for side, baseline in (("A", before), ("B", after))]),
           "Deltas are B minus A of the medians; a relative delta is given only when A is a non-zero number.\n"]
    if mismatch:
        out += ["## Mismatch (comparison forced with --allow-mismatch)\n", "".join(f"- {item}\n" for item in mismatch)]
    skipped = sorted(set(before["workloads"]) ^ set(after["workloads"]))
    if skipped:
        out.append("Workloads present on one side only, not compared: " + ", ".join(skipped) + "\n")
    for name in shared:
        for mode in MODES:
            rows = []
            for key, label, unit, _ in METRICS:
                a, b = (side["workloads"][name][mode]["metrics"][key] for side in (before, after))
                both = is_number(a["median"]) and is_number(b["median"])
                delta = number(b["median"] - a["median"]) if both else UNKNOWN
                relative = f"{delta / a['median']:+.2%}" if both and a["median"] else "n/a"
                rows.append([f"{label} ({unit})", cell(a["median"], unit), cell(b["median"], unit),
                             (f"{delta:+,.3f}" if unit == "s" or isinstance(delta, float) else f"{delta:+,}")
                             if both else UNKNOWN, relative, f"{a['n']} / {b['n']}"])
            out += [f"## {name} {mode}\n",
                    table(["Metric", "A median", "B median", "Delta", "Relative", "n (A / B)"], rows)]
    return "\n".join(part.rstrip("\n") + "\n" for part in out)


def compare(args):
    text = build_comparison(load(args.before), load(args.after), args.allow_mismatch)
    if args.out:
        write(args.out, text)
    else:
        sys.stdout.write(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    measuring = commands.add_parser("measure", help="build and run workloads, store one raw JSON sample per build")
    measuring.add_argument("--workload", action="append", required=True, choices=[*WORKLOADS, "all"])
    measuring.add_argument("--builds", type=int, default=3, help="matched cold/warm build pairs (default 3)")
    measuring.add_argument("--runs", type=int, default=5, help="runs of the executable per build (default 5)")
    measuring.add_argument("--reports", action="store_true", help="add untimed builds with analysis reports")
    measuring.add_argument("--gradle-property", action="append", metavar="NAME=VALUE",
                           help="extra -P for every build of the series; recorded in the workload definition")
    measuring.add_argument("--out", type=Path, required=True, help="evidence directory (samples/, reports/)")
    measuring.set_defaults(function=measure)
    reporting = commands.add_parser("report", help="aggregate samples into baseline.json and baseline.md")
    reporting.add_argument("directory", type=Path)
    reporting.add_argument("--inventory", type=Path, help="classpath inventory JSON; its summary is copied verbatim")
    reporting.set_defaults(function=report)
    comparing = commands.add_parser("compare", help="paired before/after table of two baseline.json files")
    comparing.add_argument("before", type=Path)
    comparing.add_argument("after", type=Path)
    comparing.add_argument("--allow-mismatch", action="store_true")
    comparing.add_argument("--out", type=Path)
    comparing.set_defaults(function=compare)
    args = parser.parse_args()
    args.function(args)


if __name__ == "__main__":
    main()
