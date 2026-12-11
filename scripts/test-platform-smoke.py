#!/usr/bin/env python3
"""Dependency-free harness tests; no GUI, Gradle or native-image required."""
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("platform_smoke", Path(__file__).with_name("platform-smoke.py"))
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)


class HarnessTest(unittest.TestCase):
    def test_inventory(self):
        self.assertEqual(16, len(smoke.EXPECTED))
        self.assertEqual(15, len(smoke.EXPECTED - {smoke.DYNAMIC}))
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            (directory / "a.png").write_bytes(b"x")
            (directory / "not.png").mkdir()
            (directory / "b.txt").write_bytes(b"x")
            self.assertEqual({"a.png"}, smoke.inventory(directory))

    def test_window_marker(self):
        self.assertGreaterEqual(smoke.window([sys.executable, "-c", 'print("WINDOW_SHOWN")'], "selftest", timeout=5), 0)

    def test_window_requires_exactly_one_marker_and_success(self):
        for code in ('print("wrong")', 'print("WINDOW_SHOWN"); print("WINDOW_SHOWN")',
                     'print("WINDOW_SHOWN"); raise SystemExit(3)'):
            with self.subTest(code=code), self.assertRaises(RuntimeError):
                smoke.window([sys.executable, "-c", code], "negative", timeout=5)

    def test_packaged_jawt(self):
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            with self.assertRaises(RuntimeError):
                smoke.prepare_java_home(directory, "Linux")
            (directory / "libjawt.so").write_bytes(b"emitted-linux")
            self.assertEqual(directory, smoke.prepare_java_home(directory, "Linux"))
            self.assertEqual(b"emitted-linux", (directory / "lib/libjawt.so").read_bytes())
            (directory / "jawt.dll").write_bytes(b"emitted-windows")
            self.assertEqual(directory, smoke.prepare_java_home(directory, "Windows"))
            self.assertEqual(b"emitted-windows", (directory / "bin/jawt.dll").read_bytes())
            self.assertIsNone(smoke.prepare_java_home(directory, "Darwin"))

    def test_timeout(self):
        with self.assertRaises(RuntimeError):
            smoke.window([sys.executable, "-c", "import time; time.sleep(10)"], "timeout", timeout=0.1)

    def test_reachability_mode_must_do_what_it_names(self):
        applied = {"id": "skiko-jni", "applied": True, "problems": []}
        stale = {"id": "skiko-jni", "applied": False, "problems": ["artifact skiko-awt-0.150.2.jar has sha256 x"]}
        self.assertEqual([], smoke.applied_contracts({}, "compatibility"))
        self.assertEqual(["skiko-jni"], smoke.applied_contracts({"contracts": [applied]}, "optimized"))
        # A profile that fell back to blanket registration proves nothing about the profile.
        with self.assertRaisesRegex(RuntimeError, "applied \\[\\] of 1 contracts: artifact skiko-awt"):
            smoke.applied_contracts({"contracts": [stale]}, "optimized")
        with self.assertRaisesRegex(RuntimeError, "applied \\[\\] of 0"):
            smoke.applied_contracts({}, "optimized")
        for mode in ("compatibility", "audit"):
            with self.assertRaisesRegex(RuntimeError, "must not hand contracts"):
                smoke.applied_contracts({"contracts": [applied]}, mode)

    def test_native_window_xfail_only_opt_in_on_macos_arm64(self):
        self.assertFalse(smoke.native_window_xfail_requested(None, "Darwin", "arm64"))
        self.assertFalse(smoke.native_window_xfail_requested("", "Linux", "x86_64"))
        self.assertTrue(smoke.native_window_xfail_requested("oracle-graal-13994", "Darwin", "arm64"))
        for system, machine in (("Linux", "x86_64"), ("Linux", "aarch64"), ("Windows", "AMD64")):
            with self.subTest(system=system), self.assertRaises(RuntimeError):
                smoke.native_window_xfail_requested("oracle-graal-13994", system, machine)
        with self.assertRaises(RuntimeError):
            smoke.native_window_xfail_requested("yes", "Darwin", "arm64")

    def test_native_window_xfail_outcome_accepts_only_the_known_hang(self):
        self.assertEqual("expected-failure", smoke.native_window_xfail_outcome(
            RuntimeError("native-window: window process timed out")))
        self.assertEqual("unexpected-failure", smoke.native_window_xfail_outcome(
            RuntimeError("native-window: expected one WINDOW_SHOWN and clean exit, exit=1")))
        self.assertEqual("unexpected-failure", smoke.native_window_xfail_outcome(
            RuntimeError("jvm-window: window process timed out")))
        self.assertEqual("unexpected-pass", smoke.native_window_xfail_outcome(None))


if __name__ == "__main__":
    unittest.main()
