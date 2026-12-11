#!/usr/bin/env python3
"""Actual same-host JVM/native Compose render and self-closing AWT window smoke."""
import argparse
import json
import os
from pathlib import Path
import platform
import queue
import shutil
import subprocess
import tempfile
import threading
import time

from reachability_mode import MODES as REACHABILITY_MODES, applied_contracts

ROOT = Path(__file__).resolve().parents[1]
WINDOWS = os.name == "nt"
SAMPLE = ROOT / "sample"
NATIVE = ROOT / "native-image"
EXPECTED = {
    "button.png", "checkbox.png", "form.png", "textfield.png",
    "sample_ChatAppWithScaffold.png", "sample_ChatMessage_friend.png",
    "sample_ChatMessage_mine.png", "sample_SendMessage.png", "sample_Triangle.png",
    "sample_UserPic.png", "tetris_f00.png", "tetris_f10.png", "tetris_f19.png",
    "tetris_f20.png", "tetris_f40.png", "tetris_f80.png",
}
DYNAMIC = "sample_ChatAppWithScaffold.png"
# Opt-in xfail for the macOS arm64 native window hang (upstream oracle/graal#13994).
NATIVE_WINDOW_XFAIL_ENV = "NATIVE_WINDOW_XFAIL"
NATIVE_WINDOW_XFAIL_UPSTREAM = "oracle-graal-13994"
NATIVE_WINDOW_TIMEOUT_MESSAGE = "native-window: window process timed out"
REACHABILITY_MODE_ENV = "REACHABILITY_MODE"
REACHABILITY_MODES = ("compatibility", "audit", "optimized")


def run(args, *, cwd=ROOT, timeout=1800, capture=False):
    proc = subprocess.run(
        [str(a) for a in args], cwd=cwd, check=True, timeout=timeout,
        text=True, encoding="utf-8", errors="replace",
        stdout=subprocess.PIPE if capture else None,
        stderr=subprocess.STDOUT if capture else None,
    )
    if capture:
        print(proc.stdout, end="", flush=True)
    return proc.stdout


def gradle(*args):
    wrapper = SAMPLE / ("gradlew.bat" if WINDOWS else "gradlew")
    command = [str(wrapper), "--no-daemon", "--max-workers=2", "-Dorg.gradle.jvmargs=-Xmx3g", *args]
    if WINDOWS:
        command = [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", subprocess.list2cmdline(command)]
    return run(command, cwd=SAMPLE)


def sample_timed_out_child(proc, output):
    """Darwin diagnostic only; inspect the exact child this harness launched."""
    if platform.system() != "Darwin" or output is None or proc.poll() is not None:
        return
    sample = Path("/usr/bin/sample")
    if not sample.is_file():
        print("Darwin sample tool unavailable", flush=True)
        return
    try:
        result = subprocess.run([str(sample), str(proc.pid), "3", "1", "-file", str(output)],
                                timeout=12, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, encoding="utf-8", errors="replace")
        print(f"Darwin sample exit={result.returncode}: {result.stdout}", flush=True)
        if output.is_file():
            lines = output.read_text(encoding="utf-8", errors="replace").splitlines()
            # Preserve the report locally; print a bounded portion of the call graph
            # and enough stacks to distinguish main-thread/EDT AppKit waits.
            print("\n".join(lines[:180]), flush=True)
            keys = ("com.apple.main-thread", "AWT-EventQueue", "MTLGraphicsConfig",
                    "CGLGraphicsConfig", "CFRunLoop", "performSelector", "_NSThreadPerformInfo")
            indexes = {i for n, line in enumerate(lines) if any(k in line for k in keys)
                       for i in range(max(180, n - 3), min(len(lines), n + 8))}
            print("\n".join(lines[i] for i in sorted(indexes)[:160]), flush=True)
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"Darwin sample failed: {error}", flush=True)


def window(args, label, timeout=60, diagnostic=None):
    """Measure process start to actual window.isShowing marker, require clean exit."""
    begin = time.perf_counter()
    proc = subprocess.Popen(
        [str(a) for a in args], cwd=ROOT, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
        bufsize=1,
    )
    seen = queue.Queue()
    def reader():
        assert proc.stdout is not None
        for line in proc.stdout:
            print(f"{label}: {line}", end="", flush=True)
            if line.strip() == "WINDOW_SHOWN":
                seen.put(time.perf_counter() - begin)
    thread = threading.Thread(target=reader, daemon=True)
    thread.start()
    try:
        try:
            code = proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            sample_timed_out_child(proc, diagnostic)
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
            raise RuntimeError(f"{label}: window process timed out") from None
    finally:
        thread.join(timeout=5)
        if proc.stdout is not None:
            proc.stdout.close()
    if code != 0 or seen.qsize() != 1:
        raise RuntimeError(f"{label}: expected one WINDOW_SHOWN and clean exit, exit={code}")
    seconds = seen.get_nowait()
    print(f"{label}: WINDOW_SHOWN latency={seconds:.3f}s", flush=True)
    return seconds


def native_window_xfail_requested(value, system, machine):
    """Return True when the known macOS arm64 native window hang is expected to fail.

    Only the exact opt-in value enables it, and only on Darwin arm64, so Linux and
    Windows native window checks can never be turned into expected failures.
    """
    if value in (None, ""):
        return False
    if value != NATIVE_WINDOW_XFAIL_UPSTREAM:
        raise RuntimeError(f"{NATIVE_WINDOW_XFAIL_ENV} must be empty or {NATIVE_WINDOW_XFAIL_UPSTREAM!r}")
    if system != "Darwin" or machine != "arm64":
        raise RuntimeError(f"{NATIVE_WINDOW_XFAIL_ENV} is only supported on macOS arm64, got {system} {machine}")
    return True


def native_window_xfail_outcome(error):
    """Classify a failed expected-failing native window check.

    Only the hang (process timeout) is the known upstream failure; any other
    failure, such as a missing marker or nonzero exit, still fails the job.
    """
    if error is None:
        return "unexpected-pass"
    if isinstance(error, RuntimeError) and str(error) == NATIVE_WINDOW_TIMEOUT_MESSAGE:
        return "expected-failure"
    return "unexpected-failure"


def prepare_java_home(directory, system):
    """Lay out only the emitted JAWT sidecar for Skiko's explicit java.home path."""
    if system == "Linux":
        name, subdirectory = "libjawt.so", "lib"
    elif system == "Windows":
        name, subdirectory = "jawt.dll", "bin"
    else:
        return None
    sidecar = directory / name
    if not sidecar.is_file():
        raise RuntimeError(f"Native Image did not emit required JAWT sidecar: {name}")
    target = directory / subdirectory
    target.mkdir(exist_ok=True)
    shutil.copy2(sidecar, target / name)
    return directory


def applied_contracts(report, mode):
    """Contracts the hosted Feature applied; a mode that did not do what it names is an error.

    Without this an optimized run whose profile silently fell back would pass as proof of the profile."""
    contracts = report.get("contracts", [])
    applied = sorted(entry["id"] for entry in contracts if entry["applied"])
    if mode == "optimized" and (not applied or len(applied) != len(contracts)):
        raise RuntimeError(f"optimized mode, but the Feature applied {applied} of {len(contracts)} contracts: "
                           + "; ".join(problem for entry in contracts for problem in entry["problems"]))
    if mode != "optimized" and contracts:
        raise RuntimeError(f"{mode} mode must not hand contracts to the Feature, found {len(contracts)}")
    return applied


def inventory(directory):
    return {p.name for p in directory.iterdir() if p.is_file() and p.suffix == ".png"}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--display", choices=("hosted-desktop", "virtual-xvfb"), required=True)
    parser.add_argument("--reachability-mode", choices=REACHABILITY_MODES,
                        default=os.environ.get(REACHABILITY_MODE_ENV) or "compatibility")
    args = parser.parse_args()
    graal = Path(os.environ["GRAALVM_HOME"])
    java = graal / "bin" / ("java.exe" if WINDOWS else "java")
    native_image = graal / "bin" / ("native-image.cmd" if WINDOWS else "native-image")
    if WINDOWS and not native_image.is_file():
        native_image = graal / "bin" / "native-image.exe"
    if not java.is_file() or not native_image.is_file():
        raise RuntimeError("GRAALVM_HOME must point to an installed GraalVM with Native Image")
    render_api = "SOFTWARE_COMPAT" if args.display == "virtual-xvfb" else "host-default"
    if render_api != "host-default":
        # A virtual Xvfb screen is not a hardware GPU test.
        os.environ["SKIKO_RENDER_API"] = render_api
    print(f"HOST {platform.system()} {platform.machine()} DISPLAY {args.display} RENDER_API {render_api}", flush=True)
    # Reject a misconfigured xfail opt-in before any build work.
    xfail = native_window_xfail_requested(os.environ.get(NATIVE_WINDOW_XFAIL_ENV),
                                          platform.system(), platform.machine())
    (ROOT / "out").mkdir(exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="platform-smoke.", dir=ROOT / "out"))
    trace = directory / "trace"
    trace.mkdir()
    jvm = directory / "jvm"
    native = directory / "native"
    gradle(":nativeImage:installDist")
    launcher = [java, "-Djava.awt.headless=false", "-cp",
                str(NATIVE / "build/install/nativeImage/lib/*"), "kmpgraal.LauncherKt"]
    # Agent is explicitly bound to this test app and host; never copied into source.
    agent = launcher[:1] + [f"-agentlib:native-image-agent=config-merge-dir={trace}"] + launcher[1:]
    run([*agent, "render", jvm], timeout=180)
    window([*agent, "window-smoke"], "trace-window")
    trace_file = trace / "reachability-metadata.json"
    metadata = json.loads(trace_file.read_text(encoding="utf-8"))
    if not metadata.get("reflection") or not metadata.get("resources"):
        raise RuntimeError("Fresh per-host agent trace incomplete")
    print("TRACE counts:", {key: len(value) for key, value in metadata.items()}, flush=True)
    jvm_start = window([*launcher, "window-smoke"], "jvm-window")

    feature_report = directory / "feature-report.json"
    inherited = os.environ.get("NATIVE_IMAGE_OPTIONS", "")
    os.environ["NATIVE_IMAGE_OPTIONS"] = f"{inherited} -Ddev.pyrlyn.kmpgraal.report={feature_report}".strip()
    begin = time.perf_counter()
    gradle(":nativeImage:nativeCompile", "-PniOpt=default", "-PstrictMetadata=true",
           f"-PexperimentMetadataDir={trace}", f"-PreachabilityMode={args.reachability_mode}")
    build_seconds = time.perf_counter() - begin
    contracts = applied_contracts(json.loads(feature_report.read_text(encoding="utf-8")), args.reachability_mode)
    print(f"REACHABILITY {args.reachability_mode} contracts applied: {contracts}", flush=True)
    relocated = directory / "relocated"
    shutil.copytree(NATIVE / "build/native/nativeCompile", relocated)
    binary = relocated / ("chat-native-Odefault.exe" if WINDOWS else "chat-native-Odefault")
    if not binary.is_file():
        raise RuntimeError("Missing relocated executable")
    strict = [binary, "-XX:MissingRegistrationReportingMode=Exit"]
    run([*strict, "render", native], timeout=180)
    if inventory(jvm) != EXPECTED or inventory(native) != EXPECTED:
        raise RuntimeError("Expected exact 16-file JVM and native inventories")
    comparison = run([*launcher, "compare", jvm, native], timeout=120, capture=True)
    matches = {line[6:] for line in comparison.splitlines() if line.startswith("MATCH ")}
    if not EXPECTED - {DYNAMIC} <= matches:
        raise RuntimeError("Expected all 15 deterministic screenshots to match")

    java_home = prepare_java_home(relocated, platform.system())
    # Never point to the builder JDK or silently copy its libraries. The generated
    # sidecar layout is inside the distribution, and this property is local to the process.
    window_args = [*strict]
    if java_home is not None:
        window_args.append(f"-Djava.home={java_home}")
    files = [p for p in relocated.rglob("*") if p.is_file()]
    metrics = {
        "host": platform.system(), "machine": platform.machine(), "display": args.display,
        "render_api": render_api, "reachability_mode": args.reachability_mode, "contracts_applied": contracts,
        "native_compile_wall_s": round(build_seconds, 3), "executable_bytes": binary.stat().st_size,
        "distribution_bytes": sum(p.stat().st_size for p in files),
        "distribution_file_count": len(files),
        "distribution_files": sorted(str(p.relative_to(relocated)) for p in files),
        "jvm_window_shown_s": round(jvm_start, 3),
        "deterministic_matches": 15, "inventory": 16,
        "metadata": "fresh host-specific app trace; strict build/runtime",
    }
    # Record offscreen evidence even if the subsequent GUI gate times out.
    print("OFFSCREEN_METRICS " + json.dumps(metrics, sort_keys=True), flush=True)
    (directory / "offscreen-metrics.json").write_text(json.dumps(metrics, indent=2) + "\n", encoding="utf-8")
    native_error = None
    try:
        native_start = window([*window_args, "window-smoke"], "native-window",
                              diagnostic=directory / "native-window-sample.txt")
    except RuntimeError as error:
        if not xfail:
            raise
        native_error = error
    if xfail:
        outcome = native_window_xfail_outcome(native_error)
        metrics["native_window"] = f"xfail {NATIVE_WINDOW_XFAIL_UPSTREAM}: {outcome}"
        (directory / "metrics.json").write_text(json.dumps(metrics, indent=2) + "\n", encoding="utf-8")
        print("PLATFORM_METRICS " + json.dumps(metrics, sort_keys=True), flush=True)
        if outcome == "expected-failure":
            print(f"::warning title=Expected failure::{NATIVE_WINDOW_TIMEOUT_MESSAGE}; known upstream "
                  "bug oracle/graal#13994, fix proposal oracle/graal#13996 unmerged. Recorded as xfail; "
                  "JVM window smoke and native offscreen render above passed.", flush=True)
            print("XFAIL: macOS arm64 native window hung (known upstream oracle/graal#13994); "
                  "all earlier gates passed")
            return
        if outcome == "unexpected-pass":
            raise RuntimeError("XPASS: macOS arm64 native window passed; remove "
                               f"{NATIVE_WINDOW_XFAIL_ENV} to make it gate again")
        raise native_error
    metrics["native_window_shown_s"] = round(native_start, 3)
    (directory / "metrics.json").write_text(json.dumps(metrics, indent=2) + "\n", encoding="utf-8")
    print("PLATFORM_METRICS " + json.dumps(metrics, sort_keys=True), flush=True)
    print("PASS: relocated native render and real self-closing AWT window; not interactive user-desktop coverage")


if __name__ == "__main__":
    main()
