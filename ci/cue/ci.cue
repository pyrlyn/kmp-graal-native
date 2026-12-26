package ci

import (
	"github.com/pyrlyn/ci/pipeline"
)

// The called workflows end their jobs with stop-run, which needs actions: write.
_stop: pipeline.#StopPermissions

// All checks, in order: the library and policy checks, then the Linux jobs, then macOS and Windows.
// The jobs themselves live in the workflows called here. A failed job stops the rest.
//
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later
// pushes start nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit
// (ci-command.yml). GitHub does not count such a run on the pull request, so `manual-result` copies
// its result to the commit.
workflows: ci: {
	name: "CI"
	on: {
		push: branches: ["main"]
		pull_request: {
			branches: ["main"]
			types:    pipeline.#PullRequestTypes
		}
		workflow_dispatch: null
	}
	permissions: contents: "read"
	// Every push to main runs to its end. A pull request and the manual runs on its branch share a
	// group, so a new run replaces the old one.
	concurrency: pipeline.#Concurrency & {#push: "sha", "cancel-in-progress": "${{ github.event_name != 'push' }}"}
	jobs: {
		workflows: pipeline.#Generated
		checks: {
			if:          pipeline.#NotDraft
			permissions: _stop
			uses:        "./.github/workflows/library.yml"
			with: stage: "checks"
		}
		"consumer-linux": {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/consumer.yml"
			with: stage: "linux"
		}
		"sample-linux": {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/library.yml"
			with: stage: "linux"
		}
		"platform-linux": {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/platform.yml"
			with: stage: "linux"
		}
		interop: {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/interop.yml"
		}
		reachability: {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/reachability.yml"
		}
		"release-audit": {
			needs:       ["workflows", "checks"]
			permissions: _stop
			uses:        "./.github/workflows/release-audit.yml"
		}
		"consumer-macos": {
			needs:       ["consumer-linux", "sample-linux", "platform-linux", "interop", "reachability", "release-audit"]
			permissions: _stop
			uses:        "./.github/workflows/consumer.yml"
			with: stage: "macos"
		}
		"sample-macos": {
			needs:       ["consumer-linux", "sample-linux", "platform-linux", "interop", "reachability", "release-audit"]
			permissions: _stop
			uses:        "./.github/workflows/library.yml"
			with: stage: "macos"
		}
		"platform-desktop": {
			needs:       ["consumer-linux", "sample-linux", "platform-linux", "interop", "reachability", "release-audit"]
			permissions: _stop
			uses:        "./.github/workflows/platform.yml"
			with: stage: "desktop"
		}
		"manual-result": pipeline.#ManualResult & {needs: ["workflows", "checks", "consumer-linux", "sample-linux", "platform-linux", "interop", "reachability", "release-audit", "consumer-macos", "sample-macos", "platform-desktop"]}
	}
}
