# AGENTS.md

If an AGENTS.md or CLAUDE.md exists higher in the tree, follow it too; on conflict, ask the creator.

Before changing this repository, read the [organization-wide policy](https://github.com/pyrlyn/.github/blob/main/docs/Home.md),
including Markdown filenames, toolchains, verification and accepted pull request rules.
Follow the applicable [Kotlin/Gradle profile](https://github.com/pyrlyn/.github/blob/main/docs/profiles/kotlin.md)
and [CUE-generated CI profile](https://github.com/pyrlyn/.github/blob/main/docs/profiles/ci-cue.md).
Follow more-specific local and nested agent instructions as well. Do not silently override mandatory
organization safety or owner rules; ask the maintainer if instructions conflict.

## What this repo is

Experimental tooling for building Compose Multiplatform desktop applications (the Kotlin JVM
target, AWT and Skiko) as GraalVM Native Image executables, using only the Native Image Feature
API and reachability metadata. It holds a hosted Feature library, a Gradle convention plugin, an
optional runtime library, an optional KSP generator of static access adapters, and the fixtures,
scripts and recorded evidence that check them. Nothing is published yet; every module is its own
Gradle build, run through the wrapper in `sample/`.

| Path | Role |
| --- | --- |
| `compose-feature/` | Hosted Native Image Feature and registration policy (Java 21) |
| `gradle-plugin/` | `dev.pyrlyn.kmp-graal-native` plugin: launcher wiring, inventory, plan |
| `runtime/` | Optional dependency-free runtime helpers |
| `access-api/`, `access-codegen/` | Annotations and contracts; KSP processor generating adapters |
| `compose-macos-arm64-metadata/` | Opt-in metadata artifact for one macOS arm64 version tuple |
| `sample/`, `native-image/` | JetBrains chat sample and its Native Image wiring module |
| `examples/` | Consumer, interop, reachability and access fixtures |
| `scripts/` | Smoke tests, audits and evidence generators |
| `docs/` | Documentation vault and recorded evidence (`docs/metadata/`) |

## Documentation

The repository root is the Obsidian vault (`.obsidian/`); notes live in `docs/` and start from
`docs/Home.md`. Follow the [organization Markdown vault rules](https://github.com/pyrlyn/.github/blob/main/docs/markdown-vault.md).
Use wiki-links and embeds for internal vault notes; use Markdown links only for external URLs and
source files and folders. Preserve these repository-specific paths and conventions.

## CI workflows

`.github/workflows/*.yml` are generated from the CUE package in `ci/cue`, using
[pyrlyn/ci](https://github.com/pyrlyn/ci). Follow the [organization CI rules](https://github.com/pyrlyn/.github/blob/main/docs/ci-and-infra.md)
and use these exact repository commands:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
