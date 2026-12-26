# AGENTS.md

If an AGENTS.md or CLAUDE.md exists higher in the tree, follow it too; on conflict, ask the creator.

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

Docs and specs are kept in Obsidian format. The repository root is the vault (`.obsidian/`);
notes live in `docs/` and start from `docs/Home.md`.

- Every note starts with YAML frontmatter: `title` and `tags` (the repository name plus the note
  type: `moc`, `overview`, `architecture`, `module`, `guide`, `reference`, `spec`, `research` or
  `adr`).
- Link notes with wiki-links (`[[Note]]`, `[[Note#Heading]]`, `[[Note|text]]`) and embed with
  `![[file]]`. Use Markdown links only for URLs and for source files and folders.
- Every new note is linked from `docs/Home.md` or from a note it links to. No orphan notes and no
  broken wiki-links.
- `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, the changelog and the plan files stay plain GitHub
  Markdown.
- A change that alters behavior a note describes updates that note in the same pull request.

## CI workflows

`.github/workflows/*.yml` are generated from the CUE package in `ci/cue`, which takes the shared
rules from [pyrlyn/ci](https://github.com/pyrlyn/ci). Edit the CUE, never the YAML:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
