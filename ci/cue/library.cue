package ci

import (
	"github.com/pyrlyn/ci/pipeline"
)

workflows: library: {
	name: "Library"
	// Called by ci.yml, which holds the triggers and the order of the jobs.
	on: {
		workflow_call: inputs: stage: {
			description: "Jobs to run, `checks`, `linux` or `macos`"
			type:        "string"
			required:    true
		}
	}
	permissions: contents: "read"
	jobs: {
		library: {
			if:                "inputs.stage == 'checks'"
			"runs-on":         "ubuntu-latest"
			"timeout-minutes": 15
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Build standalone library and run policy checks"
				run:  "./sample/gradlew -p compose-feature --no-daemon --max-workers=2 check jar"
			}, {
				name: "Check access API and generator golden tests"
				run: """
					./sample/gradlew -p access-api --no-daemon --max-workers=2 check jar
					./sample/gradlew -p access-codegen --no-daemon --max-workers=2 check jar

					"""
			}, {
				name: "Check the access generator next to the Compose compiler plugin"
				run:  "scripts/access-compose-smoke.sh"
			}, {
				name: "Check platform harness without GUI"
				run:  "python3 -B scripts/test-platform-smoke.py"
			}, {
				name: "Check baseline harness parsers and committed evidence"
				run:  "python3 -B scripts/test-reachability-baseline.py"
			}, {
				name: "Check Skiko JNI scanner and the bundled profile"
				run:  "python3 -B scripts/test-skiko-jni-inventory.py"
			}, {
				name: "Check the resource inventory and the Skiko resource profile"
				run:  "python3 -B scripts/test-resource-inventory.py"
			}, {
				name: "Check the GraalVM setup picks the JDK's native-image"
				run:  "python3 -B scripts/test-setup-graalvm.py"
			}, {
				name:  "Audit historical metadata partition and build platform jar"
				shell: "bash"
				run: """
					set -euo pipefail
					python3 scripts/metadata-audit.py
					./sample/gradlew -p compose-macos-arm64-metadata --no-daemon --max-workers=2 jar
					artifact=compose-macos-arm64-metadata/build/libs/compose-macos-arm64-metadata-0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2.jar
					jar tf "$artifact" > /tmp/platform-metadata-entries.txt
					grep -Fx 'META-INF/native-image/io.github.pyrlyn/compose-macos-arm64-metadata/reachability-metadata.json' /tmp/platform-metadata-entries.txt
					if grep -E '\\.class$|original-macos-arm64-trace' /tmp/platform-metadata-entries.txt; then
					  echo "Unexpected code or historical evidence in platform metadata jar" >&2
					  exit 1
					fi

					"""
			}, {
				name:  "Inspect library artifact"
				shell: "bash"
				run: """
					set -euo pipefail
					jar tf compose-feature/build/libs/compose-feature-0.1.0-SNAPSHOT.jar > /tmp/compose-feature-entries.txt
					grep -Fx 'dev/pyrlyn/kmpgraal/ComposeNativeImageFeature.class' /tmp/compose-feature-entries.txt
					grep -Fx 'dev/pyrlyn/kmpgraal/RegistrationPolicy.class' /tmp/compose-feature-entries.txt
					if grep -E '^kmpgraal/|^org/graalvm/|^META-INF/native-image/' /tmp/compose-feature-entries.txt; then
					  echo "Unexpected sample, SDK or sample metadata in library artifact" >&2
					  exit 1
					fi

					"""
			}]
		}
		"sample-render": {
			if: "inputs.stage == 'macos'"
			// Real Native Image / Compose rendering, not an interactive GUI test.
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "macos-15"
			"timeout-minutes": 40
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch exact baseline GraalVM CE on ephemeral runner"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name: "Trace JVM and render exact reachability Native Image"
				env: NI_STRICT: "1"
				run: "scripts/render-smoke.sh"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}

		// The same strict render with both shipped profiles applied, for the default and the release
		// image profile. The script fails if a profile fell back instead of being applied.
		"sample-render-optimized": {
			if:   "inputs.stage == 'macos'"
			name: "sample-render (optimized, ${{ matrix.profile }})"
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "macos-15"
			"timeout-minutes": 40
			strategy: {
				"fail-fast": true
				matrix: profile: ["default", "release"]
			}
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch exact baseline GraalVM CE on ephemeral runner"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name: "Trace JVM and render exact reachability Native Image in optimized mode"
				env: {
					NI_STRICT:         "1"
					NI_PROFILE:        "${{ matrix.profile }}"
					REACHABILITY_MODE: "optimized"
				}
				run: "scripts/render-smoke.sh"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}

		// Additional profile/OS coverage for size measurement. The existing sample-render
		// job (macOS, default profile, strict metadata) is unchanged.
		"sample-native-profile": {
			if:   "inputs.stage == 'linux' || inputs.stage == 'macos'"
			name: "sample-native (${{ matrix.os }}, ${{ matrix.profile }})"
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "${{ matrix.os }}"
			"timeout-minutes": 40
			strategy: {
				"fail-fast": true
				matrix: {
					os:      ["${{ inputs.stage == 'linux' && 'ubuntu-latest' || 'macos-15' }}"]
					profile: ["default", "release"]
					exclude: [{
						os:      "macos-15"
						profile: "default"
					}]
				}
			}
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch exact baseline GraalVM CE on ephemeral runner"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name: "Build the selected Native Image profile"
				env: {
					NI_PROFILE: "${{ matrix.profile }}"
					NI_OPT:     "default"
					// Pre-existing on Linux: the chat sample's offscreen render fails with
					// NoClassDefFoundError: java/awt/GraphicsEnvironment (also on the default profile).
					NI_SKIP_RENDER: "${{ runner.os == 'Linux' && '1' || '0' }}"
				}
				run: "scripts/render-smoke.sh"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
	}
}
