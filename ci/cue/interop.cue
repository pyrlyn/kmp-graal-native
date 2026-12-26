package ci

import (
	"github.com/pyrlyn/ci/pipeline"
)

workflows: interop: {
	name: "Interop"
	// Called by ci.yml, which holds the triggers and the order of the jobs.
	on: {
		workflow_call: null
	}
	permissions: contents: "read"
	jobs: interop: {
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
			name: "Native shared library C host and independent FFM downcall/upcall"
			run:  "scripts/interop-smoke.sh"
		}, {
			if:   "failure()"
			uses: pipeline.#Uses.stopRun
		}]
	}
}
