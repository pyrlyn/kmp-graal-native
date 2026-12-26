package ci

import (
	"github.com/pyrlyn/ci/pipeline"
)

workflows: platform: {
	name: "Platform"
	// Called by ci.yml, which holds the triggers and the order of the jobs.
	on: {
		workflow_call: inputs: stage: {
			description: "Jobs to run, `linux` or `desktop` (macOS and Windows)"
			type:        "string"
			required:    true
		}
	}
	permissions: contents: "read"
	jobs: {
		posix: {
			strategy: {
				"fail-fast": true
				matrix: {
					// Optimized mode runs the same real window smoke with the exact Skiko profiles applied.
					mode:   ["compatibility", "optimized"]
					runner: #"${{ fromJSON(inputs.stage == 'linux' && '["ubuntu-latest", "ubuntu-24.04-arm"]' || '["macos-15"]') }}"#
				}
			}
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "${{ matrix.runner }}"
			"timeout-minutes": 45
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name: "Fetch pinned host GraalVM CE"
				uses: "./.github/actions/setup-graalvm"
			}, {
				name:  "Run real host Compose native render and window smoke"
				shell: "bash"
				env: {
					DISPLAY_KIND:      "${{ matrix.runner == 'macos-15' && 'hosted-desktop' || 'virtual-xvfb' }}"
					REACHABILITY_MODE: "${{ matrix.mode }}"
					// macOS arm64 native window hangs upstream (oracle/graal#13994); record it as xfail.
					NATIVE_WINDOW_XFAIL: "${{ matrix.runner == 'macos-15' && 'oracle-graal-13994' || '' }}"
				}
				run: """
					set -euo pipefail
					if [ "$DISPLAY_KIND" = virtual-xvfb ]; then
					  command -v xvfb-run
					  # Hosted ARM64 image lacked the loader's required EGL SONAME.
					  if ! ldconfig -p | grep -F 'libEGL.so.1' >/dev/null; then
					    sudo apt-get update
					    sudo apt-get install --no-install-recommends -y libegl1
					  fi
					  xvfb-run -a --server-args="-screen 0 1280x1024x24" python3 scripts/platform-smoke.py --display virtual-xvfb
					else
					  python3 scripts/platform-smoke.py --display hosted-desktop
					fi

					"""
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
		windows: {
			if: "inputs.stage == 'desktop'"
			strategy: {
				"fail-fast": true
				matrix: mode: ["compatibility", "optimized"]
			}
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			"runs-on":         "windows-latest"
			"timeout-minutes": 45
			steps: [{
				uses: pins.checkoutV6.ref
			}, {
				uses: "./.github/actions/setup-build"
			}, {
				name:  "Fetch pinned Windows x64 GraalVM CE"
				shell: "pwsh"
				run: """
					if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { throw 'Expected Windows x64' }
					$archive = Join-Path $env:RUNNER_TEMP 'graalvm.zip'
					Invoke-WebRequest -Uri 'https://github.com/graalvm/graalvm-ce-builds/releases/download/graal-25.4.4.1.1/graalvm-community-jdk-25i4-25.0.4.1.1_windows-x64_bin.zip' -OutFile $archive
					if ((Get-FileHash $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne '2733ea1331f1a98b05dd55a768b07347051dad48f030dbbfa191b11a2ccf4144') { throw 'GraalVM SHA mismatch' }
					$dest = Join-Path $env:RUNNER_TEMP 'graalvm'
					Expand-Archive -Path $archive -DestinationPath $dest
					$native = Get-ChildItem $dest -Recurse -File | Where-Object {
					  $_.Name -in @('native-image.cmd', 'native-image.exe') -and (Test-Path (Join-Path $_.Directory.FullName 'java.exe'))
					} | Select-Object -First 1
					if (-not $native) { throw 'Missing GraalVM native-image' }
					"GRAALVM_HOME=$($native.Directory.Parent.FullName)" | Out-File $env:GITHUB_ENV -Encoding utf8 -Append
					& $native.FullName --version
					if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

					"""
			}, {
				name:  "Run real host Compose native render and window smoke"
				shell: "cmd"
				env: REACHABILITY_MODE: "${{ matrix.mode }}"
				run: #"scripts\windows-platform-smoke.cmd"#
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
	}
}
