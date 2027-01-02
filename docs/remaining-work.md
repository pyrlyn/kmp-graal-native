---
title: Remaining work
tags:
  - kmp-graal-native
  - reference
---

# Remaining work

As of 2026-12-31 the Feature library, the Gradle plugin, the runtime helpers, the access generator and
the `optimized` reachability mode are in `main` and checked on macOS arm64, Linux x64, Linux arm64 and
Windows x64. Nothing is published. Two things hold a release: the native window on macOS hangs
because of a GraalVM bug, and the release decisions are open. The roadmap is
[#2](https://github.com/pyrlyn/kmp-graal-native/issues/2).

## P1: needed for a first release

- [ ] **Native window on macOS arm64** ([#6](https://github.com/pyrlyn/kmp-graal-native/issues/6)).
  Offscreen rendering passes, the window does not. The cause is
  [oracle/graal#13994](https://github.com/oracle/graal/issues/13994), and its proposed fix
  [#13996](https://github.com/oracle/graal/pull/13996) is not merged. Done when a GraalVM with the fix
  passes the window gate, or the first release is limited to offscreen use on macOS by an explicit
  decision. Source: [[PLATFORM_MATRIX]].
- [ ] **Publish the first version** ([#8](https://github.com/pyrlyn/kmp-graal-native/issues/8)). Staging,
  the API baseline and repeatable archives are ready. Left: the license audit of everything that is
  redistributed, ownership of the Maven group and the plugin id, a version, the verified support
  table and the publishing itself. Done when every box in
  [[RELEASE_PREPARATION#Release checklist]] is checked.
- [ ] **Exact version match in the release verifier.** It accepts the JDK version instead of the
  GraalVM version and compares by substring, so `25.4.4.1.1` also matches `25.4.4.1.10`. Done when the
  GraalVM version is required with a boundary, with tests for both cases. Source:
  [[2026-12-27-review-notes|Review notes]].

## P2: `optimized` mode

The code of these three issues is merged as an opt-in; what is open is the proof.

- [ ] **JNI** ([#27](https://github.com/pyrlyn/kmp-graal-native/issues/27)). Automated checks for
  clipboard, input and fonts beyond the 15 screenshots, on the hosts where a window works.
- [ ] **Resources** ([#29](https://github.com/pyrlyn/kmp-graal-native/issues/29)). The Skiko resource
  profile exists for macOS arm64 only. Done when the other hosts have one or are recorded as having
  nothing to remove.
- [ ] **Rollout** ([#31](https://github.com/pyrlyn/kmp-graal-native/issues/31)). Prove the profiles on
  a second application and a second Skiko version. The default stays `compatibility` until the
  conditions in [[NATIVE_IMAGE_OPTIMIZATION#When the default may change]] hold.

## P3: polish

- [ ] **Classpaths other than jars.** The scanner does not handle named modules, exploded class
  directories or multi-release overrides. Done when each is supported or refused with a clear
  message. Source: [[RESEARCH#Proposed layers]].
- [ ] **Compiled Python files.** Two `.pyc` files are tracked in `scripts/__pycache__` and
  `.gitignore` has no rule for that folder. Source: [[2026-12-27-review-notes|Review notes]].
- [ ] **macOS x64.** Neither built nor tested. Done when the support table says "tested" or "not
  supported". Source: [[Overview#Current state]].

## In progress

- [#51](https://github.com/pyrlyn/kmp-graal-native/pull/51): Gradle 9.9.4. Two of its macOS jobs did not
  get a machine in the last run.

> [!note]
> A manual `/ci` run can post "All jobs passed" although a macOS job was abandoned without a
> machine: this repository still calls the reporter from before
> [pyrlyn/ci#11](https://github.com/pyrlyn/ci/pull/11). Read the run itself until the pinned
> revision moves.
