#!/usr/bin/env python3
"""Inspect only fresh local Maven staging output and prepare a non-composite consumer."""
import argparse
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.pyrlyn"
VERSION = "0.1.0-SNAPSHOT"
METADATA_VERSION = "0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2"
KOTLIN_VERSION = "2.4.21"
KSP_VERSION = "2.3.15"
PLUGIN_ID = "dev.pyrlyn.kmp-graal-native"
SHARED_VERSION_CATALOG = ROOT / "gradle/libs.versions.toml"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
APACHE_LICENSE = {
    "name": "The Apache License, Version 2.0",
    "url": "https://www.apache.org/licenses/LICENSE-2.0.txt",
    "distribution": "repo",
}


def require(value, message):
    if not value:
        raise RuntimeError(message)


def inspect_coordinate(repo, group, artifact, version, packaging):
    directory = repo.joinpath(*group.split("."), artifact, version)
    poms = list(directory.glob("*.pom"))
    require(len(poms) == 1, f"Expected one fresh staged POM: {directory}")
    root = ET.parse(poms[0]).getroot()
    def field(name):
        return root.findtext(f"m:{name}", namespaces=NS)
    require((field("groupId"), field("artifactId"), field("version")) == (group, artifact, version),
            f"Wrong coordinates in {poms[0]}")
    require((field("packaging") or "jar") == packaging, f"Wrong packaging for {artifact}")
    dependencies = {
        (d.findtext("m:groupId", namespaces=NS), d.findtext("m:artifactId", namespaces=NS),
         d.findtext("m:version", namespaces=NS))
        for d in root.findall("m:dependencies/m:dependency", NS)
    }
    licenses = root.findall("m:licenses/m:license", NS)
    require(len(licenses) == 1, f"Expected one license in POM for {artifact}")
    declared = {
        key: licenses[0].findtext(f"m:{key}", namespaces=NS)
        for key in APACHE_LICENSE
    }
    require(declared == APACHE_LICENSE,
            f"Unexpected license in POM for {artifact}: {declared}")
    if packaging == "pom":
        require(not list(directory.glob("*.jar")), "Plugin marker must be POM-only")
        return dependencies, None
    jars = [p for p in directory.glob("*.jar") if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
    require(len(jars) == 1, f"Expected one staged binary JAR: {directory}")
    with zipfile.ZipFile(jars[0]) as jar:
        entries = set(jar.namelist())
    require(not any(e.startswith("org/graalvm/") for e in entries), f"Bundled SDK in {artifact}")
    print(f"STAGED {group}:{artifact}:{version} -> {jars[0].name}")
    return dependencies, entries


def prepare_consumer(directory):
    shutil.copytree(ROOT / "examples/consumer", directory,
                    ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))
    # The staged plugin marker and implementation must resolve from the file repository,
    # not Gradle composite-build substitution or the user's ~/.m2.
    settings = '''pluginManagement {
    repositories {
        maven {
            url = uri(System.getenv("KMP_GRAAL_STAGING_REPO") ?: error("Missing staging repo"))
            content {
                includeGroup("dev.pyrlyn.kmp-graal-native")
                includeGroup("io.github.pyrlyn")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        maven {
            url = uri(System.getenv("KMP_GRAAL_STAGING_REPO") ?: error("Missing staging repo"))
            content { includeGroup("io.github.pyrlyn") }
        }
        mavenCentral()
    }

    // Same shared version catalog as examples/consumer; the copy lives under out/.
    versionCatalogs {
        create("libs") {
            from(files(SHARED_VERSION_CATALOG))
        }
    }
}
rootProject.name = "staged-kmp-consumer"
include(":shared", ":launcher", ":launcher-static", ":plain")
'''
    catalog = SHARED_VERSION_CATALOG.as_posix().replace("\\", "\\\\").replace('"', '\\"')
    require(settings.count("SHARED_VERSION_CATALOG") == 1, "Unexpected catalog placeholder count")
    (directory / "settings.gradle.kts").write_text(
        settings.replace("SHARED_VERSION_CATALOG", f'"{catalog}"'), encoding="utf-8")
    for module in ("launcher", "launcher-static", "plain"):
        path = directory / module / "build.gradle.kts"
        source = path.read_text(encoding="utf-8")
        old = 'id("dev.pyrlyn.kmp-graal-native")'
        require(source.count(old) == 1, "Unexpected fixture plugin declaration")
        path.write_text(source.replace(old, old + ' version "0.1.0-SNAPSHOT"'), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repository", type=Path)
    parser.add_argument("consumer", type=Path)
    args = parser.parse_args()
    repo = args.repository
    feature_deps, feature = inspect_coordinate(repo, GROUP, "compose-feature", VERSION, "jar")
    runtime_deps, runtime = inspect_coordinate(repo, GROUP, "runtime", VERSION, "jar")
    metadata_deps, metadata = inspect_coordinate(repo, GROUP, "compose-macos-arm64-metadata", METADATA_VERSION, "jar")
    plugin_deps, plugin = inspect_coordinate(repo, GROUP, "kmp-graal-native-gradle-plugin", VERSION, "jar")
    marker_deps, _ = inspect_coordinate(repo, PLUGIN_ID, PLUGIN_ID + ".gradle.plugin", VERSION, "pom")
    access_deps, access = inspect_coordinate(repo, GROUP, "access-api", VERSION, "jar")
    codegen_deps, codegen = inspect_coordinate(repo, GROUP, "access-codegen", VERSION, "jar")
    require(not feature_deps and not runtime_deps and not metadata_deps, "Unexpected library runtime dependency")
    require(("org.graalvm.buildtools", "native-gradle-plugin", "1.1.17") in plugin_deps,
            "Native Build Tools plugin dependency missing")
    require(marker_deps == {(GROUP, "kmp-graal-native-gradle-plugin", VERSION)}, "Wrong plugin marker dependency")
    require("dev/pyrlyn/kmpgraal/ComposeNativeImageFeature.class" in feature, "Feature class missing")
    require(not any(e.startswith(("kmpgraal/", "META-INF/native-image/")) for e in feature),
            "Sample metadata or classes leaked into Feature")
    require("dev/pyrlyn/kmpgraal/runtime/NativeResources.class" in runtime, "Runtime API missing")
    require(not any(e.startswith("META-INF/native-image/") for e in runtime), "App metadata leaked into runtime")
    require("META-INF/native-image/io.github.pyrlyn/compose-macos-arm64-metadata/reachability-metadata.json" in metadata,
            "Metadata candidate missing")
    require(not any(e.endswith(".class") or "original-macos-arm64-trace" in e for e in metadata),
            "Compiled classes or historical evidence leaked into metadata jar")
    require(f"META-INF/gradle-plugins/{PLUGIN_ID}.properties" in plugin, "Plugin descriptor missing")
    # The annotation/contract artifact is what applications ship; Kotlin's stdlib is its only dependency.
    require(access_deps == {("org.jetbrains.kotlin", "kotlin-stdlib", KOTLIN_VERSION)},
            f"Unexpected access-api runtime dependencies: {sorted(access_deps)}")
    require("dev/pyrlyn/kmpgraal/access/AccessRegistry.class" in access, "Access API missing")
    require(not any(e.startswith("META-INF/native-image/") for e in access), "Metadata leaked into access-api")
    # The processor is build-time only: exactly the Kotlin stdlib and the KSP API, nothing bundled.
    require(codegen_deps == {("org.jetbrains.kotlin", "kotlin-stdlib", KOTLIN_VERSION),
                             ("com.google.devtools.ksp", "symbol-processing-api", KSP_VERSION)},
            f"Unexpected access-codegen dependencies: {sorted(codegen_deps)}")
    require("META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider" in codegen,
            "KSP service registration missing")
    require("dev/pyrlyn/kmpgraal/access/codegen/AccessCodegenProvider.class" in codegen, "Processor missing")
    require(not any(e.startswith(("fixture/", "unsupported/", "com/google/", "kotlin/")) for e in codegen),
            "Test fixtures or bundled dependencies leaked into access-codegen")
    prepare_consumer(args.consumer)
    print("PASS: six staged binary coordinates and plugin marker, isolated non-composite consumer prepared")


if __name__ == "__main__":
    main()
