package ci

import (
	"github.com/pyrlyn/ci/pipeline"
)

workflows: consumer: {
	name: "Consumer"
	// Called by ci.yml, which holds the triggers and the order of the jobs.
	on: {
		workflow_call: inputs: stage: {
			description: "Jobs to run, `linux` or `macos`"
			type:        "string"
			required:    true
		}
	}
	permissions: contents: "read"
	jobs: {
		consumer: {
			if: "inputs.stage == 'linux'"
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "ubuntu-latest"
			"timeout-minutes": 30
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch exact GraalVM CE on ephemeral runner"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name: "Compile Gradle plugin, run JVM and strict Native Image consumers with and without access adapter"
				run:  "scripts/consumer-smoke.sh native"
			}, {
				name: "Same consumers with the registration plan forced to optimized (no profile applies to them)"
				env: REACHABILITY_MODE: "optimized"
				run: "scripts/consumer-smoke.sh native"
			}, {
				name: "Run the access fixture as a strict Native Image and compare it with the JVM"
				run:  "scripts/access-native-smoke.sh"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}

		// Additional profile/OS coverage. The existing consumer job (ubuntu, default profile) is unchanged.
		"consumer-native-profile": {
			name: "consumer-native (${{ matrix.os }}, ${{ matrix.profile }})"
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "${{ matrix.os }}"
			"timeout-minutes": 30
			strategy: {
				"fail-fast": true
				matrix: {
					os:      ["${{ inputs.stage == 'linux' && 'ubuntu-latest' || 'macos-15' }}"]
					profile: ["default", "release"]
					exclude: [{
						os:      "ubuntu-latest"
						profile: "default"
					}]
				}
			}
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch exact GraalVM CE on ephemeral runner"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name: "Compile Native Image consumers for the selected profile"
				env: NI_PROFILE: "${{ matrix.profile }}"
				run: "scripts/consumer-smoke.sh native"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
	}
}
