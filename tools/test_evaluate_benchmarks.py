#!/usr/bin/env python3
"""Unit tests for tools/evaluate-benchmarks.py."""

from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EVAL_PATH = ROOT / "tools" / "evaluate-benchmarks.py"
BUDGETS_PATH = ROOT / "benchmarks" / "budgets.json"

spec = importlib.util.spec_from_file_location("evaluate_benchmarks", EVAL_PATH)
assert spec is not None and spec.loader is not None
eval_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(eval_mod)


class EvaluateBenchmarksTest(unittest.TestCase):
    def setUp(self) -> None:
        self.budgets = json.loads(BUDGETS_PATH.read_text(encoding="utf-8"))

    def test_valid_reports_pass(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "native_cpp",
                "metrics": {
                    "selftest_total_ms": 4.2,
                    "gpu_skinning_compact_palette_ms": 1.1,
                    "notecard_codec_roundtrip_ms": 0.9,
                    "cinematic_look_resolve_ms": 0.4,
                    "xml_xxe_escape_screen_ms": 0.8,
                },
            },
            {
                "schema_version": 1,
                "suite": "winui-smoke",
                "pri_loaded": True,
                "startup_ms": 450.0,
            },
            {
                "schema_version": 1,
                "suite": "package_sizes_mb",
                "metrics": {
                    "app_jar_mb": 12.5,
                    "jpackage_app_image_mb": 210.0,
                    "release_zip_mb": 85.0,
                    "winui_output_mb": 165.0,
                },
            },
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(failures, [])
        self.assertEqual(len(rows), 11)
        md = eval_mod.render_markdown("Test Summary", rows, failures)
        self.assertIn("## Test Summary", md)
        self.assertIn("PASSED", md)

    def test_latency_regression_fails(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "native_cpp",
                "metrics": {
                    "gpu_skinning_compact_palette_ms": 999.0,
                },
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(len(failures), 1)
        self.assertIn("gpu_skinning_compact_palette_ms", failures[0])
        self.assertEqual(rows[0]["status"], "FAIL")

    def test_package_size_breach_fails(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "package_sizes_mb",
                "metrics": {
                    "release_zip_mb": 500.0,
                },
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(len(failures), 1)
        self.assertIn("release_zip_mb", failures[0])
        self.assertEqual(rows[0]["status"], "FAIL")

    def test_winui_pri_loaded_false_fails(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "winui_smoke",
                "pri_loaded": False,
                "startup_ms": 300.0,
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(len(failures), 1)
        self.assertIn("pri_loaded", failures[0])

    def test_measure_size_cli_roundtrip(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            sample = tmp / "sample.jar"
            sample.write_bytes(b"0" * (1024 * 1024))  # 1 MiB
            size_out = tmp / "sizes.json"
            summary_out = tmp / "summary.md"
            rc = eval_mod.main(
                [
                    "--budgets",
                    str(BUDGETS_PATH),
                    "--measure-size",
                    f"app_jar_mb={sample}",
                    "--size-report-out",
                    str(size_out),
                    "--summary-out",
                    str(summary_out),
                    "--title",
                    "CLI Test",
                ]
            )
            self.assertEqual(rc, 0)
            data = json.loads(size_out.read_text(encoding="utf-8"))
            self.assertAlmostEqual(data["metrics"]["app_jar_mb"], 1.0, places=2)
            self.assertIn("app_jar_mb", summary_out.read_text(encoding="utf-8"))

    def test_jvm_bridge_metrics_pass(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "jvm_bridge",
                "metrics": {
                    "jvm_startup_ms": 620.0,
                    "peak_heap_mb": 96.0,
                    "mat4_multiply_inverse_ms": 1.2,
                    "llsd_binary_encode_ms": 2.5,
                    "xml_escape_ms": 1.8,
                    "world_picker_500_ms": 4.5,
                    "app_config_cached_load_ms": 8.0,
                },
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(failures, [])
        self.assertEqual(len(rows), 7)
        metrics = {row["metric"]: row["status"] for row in rows}
        self.assertEqual(metrics["world_picker_500_ms"], "PASS")
        self.assertEqual(metrics["app_config_cached_load_ms"], "PASS")

    def test_jvm_bridge_regression_fails(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "jvm_bridge",
                "metrics": {
                    "world_picker_500_ms": 250.0,
                    "app_config_cached_load_ms": 500.0,
                },
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(len(failures), 2)
        self.assertIn("world_picker_500_ms", failures[0])
        self.assertIn("app_config_cached_load_ms", failures[1])
        self.assertTrue(all(row["status"] == "FAIL" for row in rows))


if __name__ == "__main__":
    unittest.main()
