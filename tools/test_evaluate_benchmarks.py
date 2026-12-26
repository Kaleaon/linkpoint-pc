#!/usr/bin/env python3
"""Unit tests for tools/evaluate-benchmarks.py."""

from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
EVAL_PATH = ROOT / "tools" / "evaluate-benchmarks.py"
BUDGETS_PATH = ROOT / "benchmarks" / "budgets.json"

spec = importlib.util.spec_from_file_location("evaluate_benchmarks", EVAL_PATH)
assert spec is not None and spec.loader is not None
eval_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(eval_mod)


def _full_native_metrics(**overrides: float) -> dict[str, float]:
    metrics: dict[str, float] = {
        "selftest_total_ms": 7.0,
        "gpu_skinning_compact_palette_ms": 1.3,
        "notecard_codec_roundtrip_ms": 0.7,
        "cinematic_look_resolve_ms": 1.0,
        "xml_xxe_escape_screen_ms": 0.85,
    }
    metrics.update(overrides)
    return metrics


def _full_jvm_metrics(**overrides: float) -> dict[str, float]:
    metrics: dict[str, float] = {
        "jvm_startup_ms": 220.0,
        "peak_heap_mb": 68.0,
        "mat4_multiply_inverse_ms": 1.0,
        "llsd_binary_encode_ms": 7.7,
        "xml_escape_ms": 1.6,
        "world_picker_500_ms": 1.1,
        "app_config_cached_load_ms": 2.0,
        "collada_geometry_parse_ms": 7.5,
        "prim_mesh_cache_churn_ms": 5.0,
        "disk_byte_cache_io_ms": 11.5,
        "rlva_restriction_eval_ms": 5.4,
    }
    metrics.update(overrides)
    return metrics


class EvaluateBenchmarksTest(unittest.TestCase):
    def setUp(self) -> None:
        self.budgets: dict[str, Any] = json.loads(BUDGETS_PATH.read_text(encoding="utf-8"))

    def test_valid_reports_pass(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "native_cpp",
                "platform": "linux",
                "metrics": _full_native_metrics(),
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
                "platform": "linux",
                "metrics": _full_native_metrics(gpu_skinning_compact_palette_ms=3.0),
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports, platform="linux")
        self.assertEqual(len(failures), 1)
        self.assertIn("gpu_skinning_compact_palette_ms", failures[0])
        status_by_metric = {row["metric"]: row["status"] for row in rows}
        self.assertEqual(status_by_metric["gpu_skinning_compact_palette_ms"], "FAIL")

    def test_package_size_breach_fails_and_partial_sizes_allowed(self) -> None:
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
                    "--platform",
                    "linux",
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
                "platform": "Linux (amd64)",
                "metrics": _full_jvm_metrics(),
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(failures, [])
        self.assertEqual(len(rows), 11)
        metrics = {row["metric"]: row["status"] for row in rows}
        for key in (
            "world_picker_500_ms",
            "app_config_cached_load_ms",
            "collada_geometry_parse_ms",
            "prim_mesh_cache_churn_ms",
            "disk_byte_cache_io_ms",
            "rlva_restriction_eval_ms",
        ):
            self.assertEqual(metrics[key], "PASS")

    def test_jvm_bridge_regression_fails(self) -> None:
        reports = [
            {
                "schema_version": 1,
                "suite": "jvm_bridge",
                "platform": "Linux (amd64)",
                "metrics": _full_jvm_metrics(
                    collada_geometry_parse_ms=18.5,
                    rlva_restriction_eval_ms=12.5,
                ),
            }
        ]
        rows, failures = eval_mod.evaluate_reports(self.budgets, reports)
        self.assertEqual(len(failures), 2)
        self.assertIn("collada_geometry_parse_ms", failures[0])
        self.assertIn("rlva_restriction_eval_ms", failures[1])
        status_by_metric = {row["metric"]: row["status"] for row in rows}
        self.assertEqual(status_by_metric["collada_geometry_parse_ms"], "FAIL")
        self.assertEqual(status_by_metric["rlva_restriction_eval_ms"], "FAIL")

    def test_additive_jitter_math_ignores_min_budget(self) -> None:
        custom_budgets = {
            "schema_version": 1,
            "suites": {
                "synthetic": {
                    "op_ms": {
                        "unit": "ms",
                        "baseline": 4.0,
                        "tolerance_pct": 50.0,
                        "max_jitter_ms": 0.5,
                        "min_budget": 100.0,
                    }
                }
            },
        }
        # Limit must be 4.0 * 1.5 + 0.5 = 6.5 ms (NOT 100.0 ms).
        _, pass_failures = eval_mod.evaluate_reports(
            custom_budgets,
            [{"suite": "synthetic", "metrics": {"op_ms": 6.5}}],
        )
        self.assertEqual(pass_failures, [])

        rows, fail_failures = eval_mod.evaluate_reports(
            custom_budgets,
            [{"suite": "synthetic", "metrics": {"op_ms": 6.6}}],
        )
        self.assertEqual(len(fail_failures), 1)
        self.assertIn("6.500 ms", fail_failures[0])
        self.assertIn("+0.5 ms jitter", fail_failures[0])
        self.assertEqual(rows[0]["tolerance"], "+50% + 0.5 ms")
        self.assertEqual(rows[0]["status"], "FAIL")

    def test_platform_overrides_explicit_and_autodetected(self) -> None:
        # 25.0 ms exceeds Linux disk_byte_cache_io_ms limit (21.375 ms) but passes Windows (51.200 ms).
        linux_report = {
            "schema_version": 1,
            "suite": "jvm_bridge",
            "platform": "Linux (amd64)",
            "metrics": _full_jvm_metrics(disk_byte_cache_io_ms=25.0),
        }
        _, linux_failures = eval_mod.evaluate_reports(self.budgets, [linux_report])
        self.assertEqual(len(linux_failures), 1)
        self.assertIn("disk_byte_cache_io_ms", linux_failures[0])

        win_report = {
            "schema_version": 1,
            "suite": "jvm_bridge",
            "platform": "Windows Server 2022 (amd64)",
            "metrics": _full_jvm_metrics(disk_byte_cache_io_ms=25.0),
        }
        _, win_auto_failures = eval_mod.evaluate_reports(self.budgets, [win_report])
        self.assertEqual(win_auto_failures, [])

        # Explicit platform='windows' overrides report platform.
        _, win_override_failures = eval_mod.evaluate_reports(
            self.budgets,
            [linux_report],
            platform="windows",
        )
        self.assertEqual(win_override_failures, [])

    def test_missing_required_metric_fails(self) -> None:
        incomplete_jvm = _full_jvm_metrics()
        del incomplete_jvm["collada_geometry_parse_ms"]
        rows, failures = eval_mod.evaluate_reports(
            self.budgets,
            [{"suite": "jvm_bridge", "platform": "linux", "metrics": incomplete_jvm}],
        )
        self.assertEqual(len(failures), 1)
        self.assertIn("jvm_bridge.collada_geometry_parse_ms", failures[0])
        self.assertIn("missing required metric", failures[0])
        missing_rows = [r for r in rows if r["metric"] == "collada_geometry_parse_ms"]
        self.assertEqual(len(missing_rows), 1)
        self.assertEqual(missing_rows[0]["measured"], "MISSING")
        self.assertEqual(missing_rows[0]["status"], "FAIL")

        # Also verify missing boolean metric in winui_smoke fails.
        _, winui_failures = eval_mod.evaluate_reports(
            self.budgets,
            [{"suite": "winui_smoke", "startup_ms": 400.0}],
        )
        self.assertEqual(len(winui_failures), 1)
        self.assertIn("winui_smoke.pri_loaded", winui_failures[0])

    def test_budgets_json_tightened_limits_enforce_under_2x_slowdown(self) -> None:
        suites = self.budgets["suites"]
        for suite_name, suite_rules in suites.items():
            for metric_name, raw_rule in suite_rules.items():
                self.assertNotIn(
                    "min_budget",
                    raw_rule,
                    f"{suite_name}.{metric_name} must not define static min_budget floor",
                )
                if raw_rule.get("type") == "bool" or suite_name == "package_sizes_mb":
                    continue
                if metric_name in {"jvm_startup_ms", "peak_heap_mb", "startup_ms"}:
                    continue
                for platform in ("linux", "windows"):
                    rule = eval_mod._resolve_metric_rule(raw_rule, platform)
                    baseline, tol_pct, _, limit = eval_mod.compute_numeric_limit(rule)
                    self.assertGreaterEqual(
                        tol_pct,
                        35.0,
                        f"{suite_name}.{metric_name} ({platform}) tolerance_pct below 35%",
                    )
                    self.assertLessEqual(
                        tol_pct,
                        75.0,
                        f"{suite_name}.{metric_name} ({platform}) tolerance_pct above 75%",
                    )
                    self.assertLess(
                        limit,
                        baseline * 2.0,
                        f"{suite_name}.{metric_name} ({platform}) limit {limit} >= 2x baseline {baseline}",
                    )


if __name__ == "__main__":
    unittest.main()
