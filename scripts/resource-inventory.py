#!/usr/bin/env python3
"""Deterministic resource inventory of classpath jars for a Compose Desktop Native Image build.

Reads jars as data only (nothing is extracted to disk or executed) and reports, per jar:
the entries the hosted Feature selects as resources, native libraries with the OS and
architecture their binary header declares, META-INF/services providers, .properties
families with their locales, Compose resource groups and shipped Native Image metadata.
With image evidence (the embedded-resources.json and build-output JSON of a real build)
it also reports what was actually embedded and where each registration came from.

Output never contains absolute paths, so it can be committed and compared across hosts.
Python standard library only.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import struct
import sys
import zipfile

SCHEMA = 1
# Mirrors RegistrationPolicy.includeResource in compose-feature; the test fails when they drift.
FEATURE_SKIKO_PATTERN = r"(.*/)?(?:lib)?skiko-[^/]+\.(dylib|so|dll)(\.sha256)?"
FEATURE_SKIKO = re.compile(FEATURE_SKIKO_PATTERN)
FEATURE_EXACT = "icudtl.dat"
FEATURE_PREFIX = "composeResources/"

NATIVE_SUFFIXES = (".dylib", ".jnilib", ".so", ".dll")
CHECKSUM_SUFFIX = ".sha256"
SKIKO_NAME = re.compile(r"(?:lib)?skiko-(?P<os>[a-z]+)-(?P<arch>[a-z0-9]+)\.(?:dylib|so|dll)")
# A .properties base name may itself contain underscores, so only a well-formed
# language[_Script][_REGION][_variant] tail is treated as a locale.
LOCALE_TAIL = re.compile(
    r"^(?P<base>.+?)_(?P<locale>[a-z]{2,3}(?:_[A-Z][a-z]{3})?(?:_(?:[A-Z]{2}|[0-9]{3}))?(?:_[A-Za-z0-9]+)?)$")
ABSOLUTE_PATH = re.compile(r"^(?:jar:)?(?:file:)?(?P<path>(?:/|[A-Za-z]:[\\/]).*?)(?P<inner>!/.*)?$")
SERVICES_PREFIX = "META-INF/services/"
METADATA_PREFIX = "META-INF/native-image/"
HEADER_BYTES = 4096
CHUNK = 1 << 20
# Jars are untrusted input: a declared entry size is not a reason to read without bound.
MAX_ENTRY_BYTES = 1 << 31
# Class and service files are read whole; nothing legitimate of that kind comes near this size.
MAX_SMALL_BYTES = 1 << 26


def utf8_constant(name):
    """A whole CONSTANT_Utf8 entry, so getResource does not also match getResourceCacheLimit."""
    data = name.encode("ascii")
    return b"\x01" + struct.pack(">H", len(data)) + data


# Constant-pool names that mark a class as a by-name consumer of resources, bundles or services.
API_MARKERS = (
    ("resource", tuple(utf8_constant(name) for name in (
        "getResource", "getResourceAsStream", "getResources",
        "getSystemResource", "getSystemResourceAsStream", "getSystemResources"))),
    ("bundle", (utf8_constant("java/util/ResourceBundle"),)),
    ("service", (utf8_constant("java/util/ServiceLoader"),)),
)

MACHO_CPU = {0x01000007: "x64", 0x0100000C: "arm64", 0x00000007: "x86", 0x0000000C: "arm"}
ELF_MACHINE = {62: "x64", 183: "arm64", 3: "x86", 40: "arm", 243: "riscv"}
PE_MACHINE = {0x8664: "x64", 0xAA64: "arm64", 0x014C: "x86", 0x01C4: "arm"}


class InventoryError(Exception):
    """Input that cannot be inventoried; reported without a traceback."""


def feature_selects(name):
    """True when ComposeNativeImageFeature would embed this jar entry."""
    return not name.endswith("/") and (
        FEATURE_SKIKO.fullmatch(name) is not None
        or name == FEATURE_EXACT
        or name.startswith(FEATURE_PREFIX))


def binary_header(head):
    """Container format and architectures a native library header declares, or None."""
    if len(head) >= 8 and head[:4] in (b"\xcf\xfa\xed\xfe", b"\xce\xfa\xed\xfe"):
        cpu = struct.unpack_from("<I", head, 4)[0]
        return {"format": "mach-o", "archs": [MACHO_CPU.get(cpu, "cpu-0x%08x" % cpu)]}
    if len(head) >= 8 and head[:4] in (b"\xca\xfe\xba\xbe", b"\xca\xfe\xba\xbf"):
        count = struct.unpack_from(">I", head, 4)[0]
        width = 20 if head[3] == 0xBE else 32
        # A Java class file shares this magic; a universal binary lists only a few slices.
        if count == 0 or count > 16 or len(head) < 8 + count * width:
            return None
        cpus = [struct.unpack_from(">I", head, 8 + index * width)[0] for index in range(count)]
        return {"format": "mach-o-universal", "archs": sorted(MACHO_CPU.get(cpu, "cpu-0x%08x" % cpu) for cpu in cpus)}
    if len(head) >= 20 and head[:4] == b"\x7fELF":
        order = "<" if head[5] == 1 else ">"
        machine = struct.unpack_from(order + "H", head, 18)[0]
        return {"format": "elf", "archs": [ELF_MACHINE.get(machine, "machine-%d" % machine)]}
    if len(head) >= 64 and head[:2] == b"MZ":
        offset = struct.unpack_from("<I", head, 0x3C)[0]
        if offset + 6 <= len(head) and head[offset:offset + 4] == b"PE\0\0":
            machine = struct.unpack_from("<H", head, offset + 4)[0]
            return {"format": "pe", "archs": [PE_MACHINE.get(machine, "machine-0x%04x" % machine)]}
    return None


def read_entry(jar, info):
    """SHA-256, size and leading bytes of an entry, streamed so nothing touches the disk."""
    digest = hashlib.sha256()
    head = b""
    size = 0
    with jar.open(info) as stream:
        while True:
            chunk = stream.read(CHUNK)
            if not chunk:
                break
            size += len(chunk)
            if size > MAX_ENTRY_BYTES:
                raise InventoryError("entry larger than %d bytes: %s" % (MAX_ENTRY_BYTES, info.filename))
            if len(head) < HEADER_BYTES:
                head += chunk[:HEADER_BYTES - len(head)]
            digest.update(chunk)
    return digest.hexdigest(), size, head


def read_small(jar, info):
    """A class or service file, read whole; zipfile never returns more than the declared size."""
    if info.file_size > MAX_SMALL_BYTES:
        raise InventoryError("entry larger than %d bytes: %s" % (MAX_SMALL_BYTES, info.filename))
    return jar.read(info)


def kind_of(name):
    base = PurePosixPath(name).name
    if name.startswith(FEATURE_PREFIX):
        return "compose-resource"
    if name == FEATURE_EXACT:
        return "icu-data"
    if base.endswith(CHECKSUM_SUFFIX):
        return "checksum"
    return "native-library"


def name_target(name):
    """OS and architecture a Skiko library name encodes, e.g. libskiko-macos-arm64.dylib."""
    base = PurePosixPath(name).name
    if base.endswith(CHECKSUM_SUFFIX):
        base = base[:-len(CHECKSUM_SUFFIX)]
    match = SKIKO_NAME.fullmatch(base)
    return (match.group("os"), match.group("arch")) if match else (None, None)


def first_line(head):
    """The loader keys its cache on the first line of a .sha256 file; report exactly that."""
    lines = head.decode("ascii", "replace").splitlines()
    return lines[0].strip() if lines else ""


def api_mentions(data):
    """Which lookup APIs a class file names: a constant-pool match, not proof of a call."""
    return [kind for kind, markers in API_MARKERS if any(marker in data for marker in markers)]


def service_providers(text):
    providers = []
    for line in text.splitlines():
        line = line.split("#", 1)[0].strip()
        if line:
            providers.append(line)
    return sorted(set(providers))


def properties_families(names):
    """Group .properties entries into bundle families.

    A tail such as _de or _pt_BR counts as a locale only when the jar holds another member
    of the same family; a lone build_id.properties stays a family of its own.
    """
    stems = [name[:-len(".properties")] for name in names]
    split = {}
    for stem in stems:
        directory, _, leaf = stem.rpartition("/")
        match = LOCALE_TAIL.match(leaf)
        if match:
            split[stem] = ((directory + "/" if directory else "") + match.group("base"), match.group("locale"))
    members = {}
    for stem in stems:
        members.setdefault(split[stem][0] if stem in split else stem, []).append(stem)
    families = {}
    for stem in stems:
        base, locale = split.get(stem, (stem, ""))
        if stem in split and len(members[base]) < 2:
            base, locale = stem, ""
        families.setdefault(base, []).append(locale)
    return {base: sorted(locales) for base, locales in families.items()}


def inventory_jar(path):
    try:
        jar_sha = hashlib.sha256()
        with path.open("rb") as stream:
            for chunk in iter(lambda: stream.read(CHUNK), b""):
                jar_sha.update(chunk)
        jar = zipfile.ZipFile(path)
    except (OSError, zipfile.BadZipFile) as error:
        raise InventoryError("cannot read jar %s: %s" % (path.name, error)) from error
    selected, other_native, services, metadata = [], [], [], []
    properties, compose = {}, {}
    hashes = {}
    api_users = {kind: [] for kind, _ in API_MARKERS}
    with jar:
        infos = sorted((info for info in jar.infolist() if not info.is_dir()), key=lambda info: info.filename)
        names = [info.filename for info in infos]
        if len(set(names)) != len(names):
            raise InventoryError("duplicate entry names in %s" % path.name)
        for info in infos:
            name = info.filename
            base = PurePosixPath(name).name
            if feature_selects(name):
                sha, size, head = read_entry(jar, info)
                hashes[name] = sha
                entry = {"name": name, "bytes": size, "sha256": sha, "kind": kind_of(name)}
                os_name, arch = name_target(name)
                if os_name:
                    entry["name_os"], entry["name_arch"] = os_name, arch
                if entry["kind"] == "native-library":
                    entry["binary"] = binary_header(head)
                if entry["kind"] == "checksum":
                    entry["declared_sha256"] = first_line(head)
                selected.append(entry)
                if name.startswith(FEATURE_PREFIX):
                    parts = name.split("/")
                    package = parts[1] if len(parts) > 2 else ""
                    directory = parts[2] if len(parts) > 3 else ""
                    group = compose.setdefault((package, directory), {"files": 0, "bytes": 0})
                    group["files"] += 1
                    group["bytes"] += size
            elif base.endswith(NATIVE_SUFFIXES) or (
                    base.endswith(CHECKSUM_SUFFIX) and base[:-len(CHECKSUM_SUFFIX)].endswith(NATIVE_SUFFIXES)):
                sha, size, head = read_entry(jar, info)
                hashes[name] = sha
                entry = {"name": name, "bytes": size, "sha256": sha, "kind": kind_of(name)}
                if entry["kind"] == "native-library":
                    entry["binary"] = binary_header(head)
                else:
                    entry["declared_sha256"] = first_line(head)
                other_native.append(entry)
            elif name.endswith(".class"):
                for kind in api_mentions(read_small(jar, info)):
                    api_users[kind].append(name[:-len(".class")].replace("/", "."))
            elif name.startswith(SERVICES_PREFIX) and "/" not in name[len(SERVICES_PREFIX):]:
                text = read_small(jar, info).decode("utf-8", "replace")
                services.append({"service": name[len(SERVICES_PREFIX):], "providers": service_providers(text)})
            elif name.startswith(METADATA_PREFIX):
                sha, size, _ = read_entry(jar, info)
                metadata.append({"name": name, "bytes": size, "sha256": sha})
            elif name.endswith(".properties") and not name.startswith("META-INF/"):
                properties[name] = info.file_size
    for entry in selected + other_native:
        if entry["kind"] == "checksum":
            library = hashes.get(entry["name"][:-len(CHECKSUM_SUFFIX)])
            # None: the library it names is not in this jar, so nothing can be compared.
            entry["matches_library"] = None if library is None else library == entry["declared_sha256"]
    return {
        "name": path.name,
        "bytes": path.stat().st_size,
        "sha256": jar_sha.hexdigest(),
        "entries": len(names),
        "feature_selected": selected,
        "feature_selected_bytes": sum(entry["bytes"] for entry in selected),
        "other_native": other_native,
        "services": services,
        "properties_families": [
            {"family": family, "locales": locales,
             "bytes": sum(properties["%s%s.properties" % (family, "_" + locale if locale else "")] for locale in locales)}
            for family, locales in sorted(properties_families(sorted(properties)).items())],
        "compose_resource_groups": [
            {"package": package, "directory": directory,
             "qualifiers": directory.split("-")[1:], "files": group["files"], "bytes": group["bytes"]}
            for (package, directory), group in sorted(compose.items())],
        "native_image_metadata": metadata,
        "lookup_api_mentions": {kind: sorted(classes) for kind, classes in api_users.items()},
    }


def collect_jars(arguments):
    """Jars named directly, plus the *.jar files directly inside any directory argument."""
    paths = []
    for argument in arguments:
        path = Path(argument)
        if path.is_dir():
            paths.extend(sorted(child for child in path.iterdir() if child.is_file() and child.name.endswith(".jar")))
        elif path.is_file():
            paths.append(path)
        else:
            raise InventoryError("no such jar or directory: %s" % path.name)
    by_name = {}
    for path in paths:
        if path.name in by_name and by_name[path.name].resolve() != path.resolve():
            raise InventoryError("two different jars share the file name %s" % path.name)
        by_name[path.name] = path
    return [by_name[name] for name in sorted(by_name)]


def portable(text):
    """Drop the host-specific directory from a path or jar URL; the path inside a jar is kept."""
    match = ABSOLUTE_PATH.match(text) if isinstance(text, str) else None
    if not match:
        return text
    parts = [part for part in re.split(r"[\\/]", match.group("path")) if part]
    return (parts[-1] if parts else "") + (match.group("inner") or "")


def attribution(source, origin, selected):
    """Who caused the registration, as far as the image builder's own report can tell.

    The builder labels every RuntimeResourceAccess call the same way, so a programmatic
    registration is attributed to the hosted Feature only by inference: the resource comes
    from a classpath jar and its name matches the Feature pattern.
    """
    origin = origin if isinstance(origin, str) else ""
    if ".json" in origin:
        return "metadata"
    if source == "INJECTED":
        return "builder-injected"
    if source.startswith("jrt:"):
        return "builder-jdk"
    if "RuntimeResourceAccess" in origin and selected:
        return "feature-pattern"
    return "other"


def sanitized_embedded(embedded):
    """The builder's embedded-resources records with host directories removed and nothing else changed."""
    if not isinstance(embedded, list):
        raise InventoryError("embedded-resources JSON must be an array")
    records = []
    for record in embedded:
        if not isinstance(record, dict):
            raise InventoryError("embedded-resources record is not an object")
        record = dict(record)
        record["entries"] = [
            {key: portable(value) if key in ("origin", "registration_origin") else value for key, value in source.items()}
            if isinstance(source, dict) else source
            for source in record.get("entries") or []]
        records.append(record)
    return records


def load_json(path, what):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        # An OSError message carries the path it was given; the reason alone is enough.
        raise InventoryError("cannot read %s: %s" % (what, getattr(error, "strerror", None) or error)) from error


def image_evidence(embedded, build_output, jars):
    by_entry = {}
    for jar in jars:
        for entry in jar["feature_selected"]:
            by_entry.setdefault(entry["name"], []).append((jar["name"], entry["bytes"]))
    result = {}
    if embedded is not None:
        if not isinstance(embedded, list):
            raise InventoryError("embedded-resources JSON must be an array")
        resources = []
        for record in embedded:
            if not isinstance(record, dict) or not isinstance(record.get("name"), str):
                raise InventoryError("embedded-resources record without a name")
            sources = []
            for source in record.get("entries") or []:
                if not isinstance(source, dict) or not isinstance(source.get("size", 0), int):
                    raise InventoryError("malformed entry for resource %s" % record["name"])
                origin = source.get("registration_origin")
                where = source.get("origin", "")
                if not isinstance(where, str):
                    raise InventoryError("malformed origin for resource %s" % record["name"])
                sources.append({
                    "source": portable(where),
                    "registration_origin": portable(origin),
                    "attribution": attribution(where, origin, feature_selects(record["name"])),
                    "bytes": source.get("size", 0),
                })
            name = record["name"]
            resources.append({
                "name": name,
                "module": record.get("module", ""),
                "is_directory": bool(record.get("is_directory", False)),
                "is_missing": bool(record.get("is_missing", False)),
                "bytes": sum(source["bytes"] for source in sources),
                "sources": sources,
                "feature_pattern": feature_selects(name),
                "inventoried_jars": sorted(jar for jar, _ in by_entry.get(name, [])),
            })
        resources.sort(key=lambda resource: (resource["module"], resource["name"]))
        present = [resource for resource in resources if not resource["is_missing"] and not resource["is_directory"]]
        by_attribution = {}
        for resource in present:
            for source in resource["sources"]:
                group = by_attribution.setdefault(source["attribution"], {"files": 0, "bytes": 0})
                group["files"] += 1
                group["bytes"] += source["bytes"]
        result["embedded_resources"] = {
            "records": len(resources),
            "files": len(present),
            "directories": sum(1 for resource in resources if resource["is_directory"]),
            "missing": sum(1 for resource in resources if resource["is_missing"]),
            "bytes": sum(resource["bytes"] for resource in resources),
            "feature_pattern_bytes": sum(resource["bytes"] for resource in resources if resource["feature_pattern"]),
            "by_attribution": by_attribution,
            "resources": resources,
        }
        embedded_names = {resource["name"] for resource in present}
        result["feature_selected_not_embedded"] = sorted(name for name in by_entry if name not in embedded_names)
    if build_output is not None:
        details = build_output.get("image_details") if isinstance(build_output, dict) else None
        if not isinstance(details, dict):
            raise InventoryError("build-output JSON has no image_details object")
        heap = details.get("image_heap") or {}
        resources = heap.get("resources") or {}
        general = build_output.get("general_info") or {}
        result["build_output"] = {
            "graalvm_version": general.get("graalvm_version", ""),
            "java_version": general.get("java_version", ""),
            "image_bytes": details.get("total_bytes"),
            "code_area_bytes": (details.get("code_area") or {}).get("bytes"),
            "image_heap_bytes": heap.get("bytes"),
            "image_heap_resources_count": resources.get("count"),
            "image_heap_resources_bytes": resources.get("bytes"),
        }
    return result


def build_inventory(jar_paths, embedded=None, build_output=None):
    jars = [inventory_jar(path) for path in jar_paths]
    document = {
        "schema": SCHEMA,
        "feature_pattern": {"regex": FEATURE_SKIKO_PATTERN, "exact": [FEATURE_EXACT], "prefix": [FEATURE_PREFIX]},
        "jars": jars,
        "totals": {
            "jars": len(jars),
            "feature_selected_entries": sum(len(jar["feature_selected"]) for jar in jars),
            "feature_selected_bytes": sum(jar["feature_selected_bytes"] for jar in jars),
            "service_files": sum(len(jar["services"]) for jar in jars),
            "properties_families": sum(len(jar["properties_families"]) for jar in jars),
        },
    }
    if embedded is not None or build_output is not None:
        document["image"] = image_evidence(embedded, build_output, jars)
    return document


def cell(value):
    """Entry names are untrusted: keep them from breaking out of a Markdown table cell."""
    text = "" if value is None else str(value)
    return text.replace("\\", "\\\\").replace("|", "\\|").replace("`", "'").replace("\r", " ").replace("\n", " ")


def code(value):
    return "`%s`" % cell(value) if value not in (None, "") else ""


def table(header, rows):
    lines = ["| " + " | ".join(header) + " |", "|" + "|".join("---" for _ in header) + "|"]
    lines.extend("| " + " | ".join(row) + " |" for row in rows)
    return lines


def binary_text(entry):
    binary = entry.get("binary")
    return "%s %s" % (binary["format"], "+".join(binary["archs"])) if binary else ""


def checksum_note(entry):
    if entry["kind"] != "checksum":
        return ""
    return {True: "matches library", False: "DOES NOT match library", None: "library not in jar"}[entry["matches_library"]]


def to_markdown(document):
    lines = ["# Resource inventory", ""]
    totals = document["totals"]
    lines.append("%d jars; the Feature pattern selects %d entries, %d bytes." % (
        totals["jars"], totals["feature_selected_entries"], totals["feature_selected_bytes"]))
    lines += ["", "## Jars", ""]
    lines += table(["Jar", "Bytes", "SHA-256", "Entries", "Feature-selected", "Feature-selected bytes"], [
        [code(jar["name"]), str(jar["bytes"]), code(jar["sha256"]), str(jar["entries"]),
         str(len(jar["feature_selected"])), str(jar["feature_selected_bytes"])]
        for jar in document["jars"]])
    rows = []
    for jar in document["jars"]:
        for entry in jar["feature_selected"]:
            if entry["kind"] == "compose-resource":
                continue
            target = "%s/%s" % (entry["name_os"], entry["name_arch"]) if entry.get("name_os") else ""
            rows.append([code(jar["name"]), code(entry["name"]), entry["kind"], str(entry["bytes"]),
                         code(entry["sha256"]), target, binary_text(entry), checksum_note(entry)])
    if rows:
        lines += ["", "## Feature-selected native libraries, checksums and data", ""]
        lines += table(["Jar", "Entry", "Kind", "Bytes", "SHA-256", "Name target", "Binary header", "Note"], rows)
    rows = [[code(jar["name"]), code(group["package"]), code(group["directory"]),
             ", ".join(group["qualifiers"]), str(group["files"]), str(group["bytes"])]
            for jar in document["jars"] for group in jar["compose_resource_groups"]]
    if rows:
        lines += ["", "## Compose resource groups", ""]
        lines += table(["Jar", "Package", "Directory", "Qualifiers", "Files", "Bytes"], rows)
    rows = [[code(jar["name"]), code(entry["name"]), entry["kind"], str(entry["bytes"]), code(entry["sha256"]),
             binary_text(entry), checksum_note(entry)]
            for jar in document["jars"] for entry in jar["other_native"]]
    if rows:
        lines += ["", "## Native libraries the Feature pattern does not select", ""]
        lines += table(["Jar", "Entry", "Kind", "Bytes", "SHA-256", "Binary header", "Note"], rows)
    rows = [[code(jar["name"]), code(service["service"]), "<br>".join(code(p) for p in service["providers"])]
            for jar in document["jars"] for service in jar["services"]]
    if rows:
        lines += ["", "## META-INF/services", ""]
        lines += table(["Jar", "Service", "Providers"], rows)
    rows = [[code(jar["name"]), code(family["family"]),
             ", ".join(locale or "(root)" for locale in family["locales"]), str(family["bytes"])]
            for jar in document["jars"] for family in jar["properties_families"]]
    if rows:
        lines += ["", "## .properties families", ""]
        lines += table(["Jar", "Family", "Locales", "Bytes"], rows)
    rows = [[code(jar["name"]), code(entry["name"]), str(entry["bytes"]), code(entry["sha256"])]
            for jar in document["jars"] for entry in jar["native_image_metadata"]]
    if rows:
        lines += ["", "## Native Image metadata shipped in jars", ""]
        lines += table(["Jar", "Entry", "Bytes", "SHA-256"], rows)
    rows = [[code(jar["name"]), kind, str(len(jar["lookup_api_mentions"][kind])),
             "<br>".join(code(name) for name in jar["lookup_api_mentions"][kind])]
            for jar in document["jars"] for kind, _ in API_MARKERS if jar["lookup_api_mentions"][kind]]
    if rows:
        lines += ["", "## Classes that name a lookup API", ""]
        lines.append("A class is listed when its constant pool holds the API name as a whole constant; "
                     "that shows a reference, not that the call is reached.")
        lines.append("")
        lines += table(["Jar", "API", "Classes", "Class names"], rows)
    image = document.get("image", {})
    if "build_output" in image:
        build = image["build_output"]
        lines += ["", "## Image", ""]
        lines += table(["Measure", "Value"], [[key, cell(build[key])] for key in sorted(build)])
    if "embedded_resources" in image:
        embedded = image["embedded_resources"]
        lines += ["", "## Embedded resources", ""]
        lines.append("%d records: %d files, %d directories, %d missing (negative) lookups; %d bytes, "
                     "of which %d bytes match the Feature pattern." % (
                         embedded["records"], embedded["files"], embedded["directories"], embedded["missing"],
                         embedded["bytes"], embedded["feature_pattern_bytes"]))
        lines.append("")
        lines += table(["Attribution", "Files", "Bytes"], [
            [name, str(group["files"]), str(group["bytes"])] for name, group in sorted(embedded["by_attribution"].items())])
        lines.append("")
        rows = []
        for resource in embedded["resources"]:
            state = "missing" if resource["is_missing"] else "directory" if resource["is_directory"] else "file"
            rows.append([
                code(resource["name"]), code(resource["module"]), state, str(resource["bytes"]),
                "<br>".join(code(source["source"]) for source in resource["sources"]),
                "<br>".join("%s: %s" % (source["attribution"], code(source["registration_origin"]))
                            for source in resource["sources"]),
                "yes" if resource["feature_pattern"] else "no"])
        lines += table(["Resource", "Module", "State", "Bytes", "Source", "Attribution: registration origin", "Feature pattern"], rows)
        missing = image.get("feature_selected_not_embedded", [])
        if missing:
            lines += ["", "Feature-selected jar entries with no embedded file record:", ""]
            lines += ["- " + code(name) for name in missing]
    return "\n".join(lines) + "\n"


def to_json(document):
    return json.dumps(document, indent=2, sort_keys=True, ensure_ascii=True) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("jars", nargs="+", help="jar files, or directories whose *.jar files are inventoried")
    parser.add_argument("--embedded-resources", help="embedded-resources.json written by -H:+GenerateEmbeddedResourcesFile")
    parser.add_argument("--build-output", help="JSON written by -H:BuildOutputJSONFile=<path>")
    parser.add_argument("--format", choices=("json", "markdown"), default="json", help="what to print (default: json)")
    parser.add_argument("--json-out", help="also write the JSON inventory to this file")
    parser.add_argument("--markdown-out", help="also write the Markdown inventory to this file")
    parser.add_argument("--sanitized-embedded-out",
                        help="also write the embedded-resources JSON with host directories removed, for committing")
    arguments = parser.parse_args(argv)
    try:
        embedded = load_json(arguments.embedded_resources, "embedded-resources JSON") if arguments.embedded_resources else None
        build_output = load_json(arguments.build_output, "build-output JSON") if arguments.build_output else None
        if arguments.sanitized_embedded_out and embedded is None:
            raise InventoryError("--sanitized-embedded-out needs --embedded-resources")
        document = build_inventory(collect_jars(arguments.jars), embedded, build_output)
        sanitized = sanitized_embedded(embedded) if arguments.sanitized_embedded_out else None
    except InventoryError as error:
        print("resource-inventory: %s" % error, file=sys.stderr)
        return 2
    rendered = {"json": to_json(document), "markdown": to_markdown(document)}
    outputs = [(arguments.json_out, rendered["json"]), (arguments.markdown_out, rendered["markdown"])]
    if sanitized is not None:
        outputs.append((arguments.sanitized_embedded_out, json.dumps(sanitized, indent=2, ensure_ascii=True) + "\n"))
    for target, text in outputs:
        if target:
            Path(target).write_text(text, encoding="utf-8")
    sys.stdout.write(rendered[arguments.format])
    return 0


if __name__ == "__main__":
    sys.exit(main())
