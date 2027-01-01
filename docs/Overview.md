---
title: Overview
tags:
  - kmp-graal-native
  - overview
---

# Overview

kmp-graal-native builds the JVM target of a Kotlin Multiplatform application, including Compose
Multiplatform desktop applications (AWT plus Skiko/Skia), as a GraalVM Native Image executable.
It uses only what Native Image offers to any application: a hosted `Feature`, reachability
metadata and Native Build Tools. The Kotlin compiler is not changed.

It is not a new Kotlin backend. Kotlin/Native, Android, iOS, JS and Wasm targets are out of scope:
Native Image compiles JVM bytecode, so only the JVM target of a project takes this path
(see [[RESEARCH#What GraalVM actually compiles]]).

## Who it is for

Developers of a JVM or Compose Desktop application who want a native executable and are prepared
to pin an exact version tuple and to test their own image. The project is experimental and makes
no general platform support claim.

## What is in the repository

- A hosted Feature library that registers Compose, Skiko and Skia classes and resources found on
  the image classpath.
- A Gradle convention plugin that wires a separate JVM launcher module to Native Build Tools,
  reports what an image registers, and can replace blanket registrations with exact contracts.
- An optional runtime library for resource handling and Native Image context checks.
- An optional KSP processor that generates static access adapters, so application code can stop
  using reflection for the types it opts in.
- An opt-in metadata artifact for one macOS arm64 version tuple.
- The JetBrains chat sample with a Native Image wiring module, fixtures, smoke scripts and
  recorded evidence.

[[Modules]] describes each of them; [[Architecture]] shows how they fit together.

## Current state

> [!warning]
> Nothing is published. The Maven coordinates (`io.github.pyrlyn:*:0.1.0-SNAPSHOT`) and the
> plugin id `dev.pyrlyn.kmp-graal-native` resolve only through Gradle included builds of a
> checkout, or through the local staging repository of the release audit
> ([[RELEASE_PREPARATION]]).

What the repository checks today:

- The chat sample renders 15 deterministic screenshots in a native image that are pixel-identical
  to the JVM, on macOS arm64, from an image built with exact reachability metadata
  (`scripts/render-smoke.sh`, the `Library` workflow).
- A render and a self-closing AWT window smoke run on macOS arm64, Linux x64, Linux arm64 and
  Windows x64 runners (`scripts/platform-smoke.py`, the `Platform` workflow). On macOS arm64 the
  native window is recorded as an expected failure because of
  [oracle/graal#13994](https://github.com/oracle/graal/issues/13994). Results and their limits are
  in [[PLATFORM_MATRIX]].
- An independent KMP consumer without Compose builds and runs as a JVM application and as a
  native executable, with and without generated access adapters (`scripts/consumer-smoke.sh`).
- The `optimized` reachability mode applies two bundled profiles for Skiko 0.150.2: `skiko-jni`
  and, on macOS arm64 only, `skiko-resources`. The default mode is `compatibility`, which changes
  nothing ([[NATIVE_IMAGE_OPTIMIZATION]]).
- A C host calling a Native Image shared library and an FFM example run on Linux x64
  ([[RUNTIME_INTEROP]]).

Known gaps, as stated in the existing documents:

- macOS x64 is neither built nor tested.
- Reflection on Compose and Skiko classes is still registered package-wide; no contract is
  shipped for it.
- Named modules are not supported: the Feature stops the build when Compose, Skiko or the Feature
  itself is on the module path ([[Architecture#Hosted Feature]]).
- Public publication, a release version and the support matrix are open release gates
  ([[RELEASE_PREPARATION#Release checklist]]).

## Pinned versions

The version tuple the repository is tested with comes from
[gradle/libs.versions.toml](../gradle/libs.versions.toml) and [mise.toml](../mise.toml):
GraalVM CE 25.4.4.1.1, Kotlin 2.4.21, Compose Multiplatform 1.12.2, Native Build Tools 1.1.17,
KSP 2.3.15, Gradle 9.8.2 and Temurin 21 as the Gradle toolchain. See [[Build#Toolchain]].

## Relation to other projects

The sample under `sample/` is the `examples/chat` project of JetBrains/compose-multiplatform,
copied at a fixed commit named in the root [README.md](../README.md). The repository depends on no
other pyrlyn project at build or run time; `renovate.json` extends the shared Renovate
configuration of `pyrlyn/.github`.
