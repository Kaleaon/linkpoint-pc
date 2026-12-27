#!/usr/bin/env python3
"""Evaluate native C++, JVM bridge, WinUI smoke, and package-size JSON reports
against versioned budgets in benchmarks/budgets.json and publish a Markdown
summary table.

Usage:
  python3 tools/evaluate-benchmarks.py \
      --budgets benchmarks/budgets.json \
      --report native-benchmark.json \
      --report jvm-benchmark.json \
      --measure-size app_jar_mb=app/build/linkpoint-pc.jar \
      --size-report-out package-sizes.json \
      --github-summary \
      --title "Linux CI Benchmarks"

Exits 0 if all evaluated metrics are within budget, non-zero otherwise.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path
from typing import Any

BYTES_PER_MIB = 1024.0 * 1024.0


def measure_path_mb(target: Path) -> float:
    """Measure a file or directory tree size in MiB."""
    if not target.exists():
        raise FileNotFoundError(f"Path does not exist: {target}")
    if target.is_file():
        return round(target.stat().st_size / BYTES_PER_MIB, 3)
    total_bytes = 0
    for item in target.rglob("*"):
        if item.is_file():
            total_bytes += item.stat().st_size
    return round(total_bytes / BYTES_PER_MIB, 3)


def build_size_report(measurements: list[str]) -> dict[str, Any]:
    """Build a package_sizes_mb report from metric=path CLI specs."""
    metrics: dict[str, float] = {}
    paths: dict[str, str] = {}
    for spec in measurements:
        if "=" not in spec:
            raise ValueError(f"Invalid --measure-size spec {spec!r}; expected metric=path")
        metric, raw_path = spec.split("=", 1)
        metric = metric.strip()
        path = Path(raw_path.strip())
        metrics[metric] = measure_path_mb(path)
        paths[metric] = str(path)
    return {
        "schema_version": 1,
        "suite": "package_sizes_mb",
        "metrics": metrics,
        "paths": paths,
    }


def _normalize_suite_name(suite: str) -> str:
    return suite.strip().replace("-", "_")


def _normalize_platform(raw: Any) -> str | None:
    if not isinstance(raw, str):
        return None
    lower = raw.strip().lower()
    if not lower:
        return None
    if "win" in lower:
        return "windows"
    if "linux" in lower:
        return "linux"
    return lower


def _resolve_metric_rule(rule: dict[str, Any], platform: str | None) -> dict[str, Any]:
    """Merge optional platform-specific overrides onto a base metric rule."""
    resolved = {k: v for k, v in rule.items() if k != "platforms"}
    platforms_cfg = rule.get("platforms")
    if platform and isinstance(platforms_cfg, dict):
        override = platforms_cfg.get(platform)
        if isinstance(override, dict):
            resolved.update(override)
    return resolved


def compute_numeric_limit(rule: dict[str, Any]) -> tuple[float, float, float, float]:
    """Compute (baseline, tolerance_pct, max_jitter_ms, limit) for a numeric rule."""
    baseline = float(rule["baseline"])
    tolerance_pct = float(rule.get("tolerance_pct", 0.0))
    max_jitter_ms = float(rule.get("max_jitter_ms", 0.0))
    limit = baseline * (1.0 + tolerance_pct / 100.0) + max_jitter_ms
    return baseline, tolerance_pct, max_jitter_ms, limit


def _format_tolerance(tolerance_pct: float, max_jitter_ms: float, suffix: str) -> str:
    if max_jitter_ms > 0.0:
        return f"+{tolerance_pct:.0f}% + {max_jitter_ms:g}{suffix}"
    return f"+{tolerance_pct:.0f}%"


def _extract_metrics(report: dict[str, Any]) -> dict[str, Any]:
    """Extract metric key-values from a structured benchmark report."""
    if isinstance(report.get("metrics"), dict):
        return dict(report["metrics"])
    # Support flat winui-smoke JSON shape as well.
    ignored = {"schema_version", "suite", "platform", "compiler", "java_version", "benchmarks", "paths"}
    return {k: v for k, v in report.items() if k not in ignored}


def evaluate_reports(
    budgets_doc: dict[str, Any],
    reports: list[dict[str, Any]],
    platform: str | None = None,
) -> tuple[list[dict[str, Any]], list[str]]:
    """Evaluate all reports against budgets_doc. Returns (rows, failures)."""
    suites_cfg: dict[str, Any] = budgets_doc.get("suites", {})
    rows: list[dict[str, Any]] = []
    failures: list[str] = []
    explicit_platform = _normalize_platform(platform)

    if not reports:
        failures.append("No benchmark or size reports were supplied for evaluation.")
        return rows, failures

    for report in reports:
        raw_suite = str(report.get("suite", "")).strip()
        suite = _normalize_suite_name(raw_suite)
        if not suite:
            failures.append("Report is missing required 'suite' field.")
            continue
        suite_budget = suites_cfg.get(suite)
        if not isinstance(suite_budget, dict):
            failures.append(f"Unknown suite {suite!r} (not defined in budgets.json).")
            continue

        metrics = _extract_metrics(report)
        if not metrics:
            failures.append(f"Suite {suite!r} report contains no metrics.")
            continue

        effective_platform = explicit_platform or _normalize_platform(report.get("platform"))

        # Ensure every required gated metric defined for this suite is present.
        for req_key, raw_rule in suite_budget.items():
            if not isinstance(raw_rule, dict):
                continue
            rule = _resolve_metric_rule(raw_rule, effective_platform)
            if not bool(rule.get("required", True)):
                continue
            if req_key not in metrics:
                if rule.get("type") == "bool":
                    expected = str(bool(rule.get("expected", True))).lower()
                    rows.append(
                        {
                            "suite": suite,
                            "metric": req_key,
                            "measured": "MISSING",
                            "baseline": expected,
                            "tolerance": "exact",
                            "limit": expected,
                            "status": "FAIL",
                        }
                    )
                    failures.append(f"{suite}.{req_key}: missing required boolean metric from report")
                else:
                    unit = str(rule.get("unit", "")).strip()
                    suffix = f" {unit}" if unit else ""
                    baseline, tolerance_pct, max_jitter_ms, limit = compute_numeric_limit(rule)
                    rows.append(
                        {
                            "suite": suite,
                            "metric": req_key,
                            "measured": "MISSING",
                            "baseline": f"{baseline:.3f}{suffix}",
                            "tolerance": _format_tolerance(tolerance_pct, max_jitter_ms, suffix),
                            "limit": f"{limit:.3f}{suffix}",
                            "status": "FAIL",
                        }
                    )
                    failures.append(f"{suite}.{req_key}: missing required metric from report")

        for metric_name, measured in metrics.items():
            raw_rule = suite_budget.get(metric_name)
            if not isinstance(raw_rule, dict):
                # Informational metric without an explicit gate.
                rows.append(
                    {
                        "suite": suite,
                        "metric": metric_name,
                        "measured": str(measured),
                        "baseline": "—",
                        "tolerance": "—",
                        "limit": "—",
                        "status": "INFO",
                    }
                )
                continue

            rule = _resolve_metric_rule(raw_rule, effective_platform)
            if rule.get("type") == "bool":
                expected = bool(rule.get("expected", True))
                ok = bool(measured) is expected
                rows.append(
                    {
                        "suite": suite,
                        "metric": metric_name,
                        "measured": str(bool(measured)).lower(),
                        "baseline": str(expected).lower(),
                        "tolerance": "exact",
                        "limit": str(expected).lower(),
                        "status": "PASS" if ok else "FAIL",
                    }
                )
                if not ok:
                    failures.append(f"{suite}.{metric_name}: measured {measured!r}, expected {expected!r}")
                continue

            try:
                val = float(measured)
            except (TypeError, ValueError):
                failures.append(f"{suite}.{metric_name}: non-numeric value {measured!r}")
                continue

            unit = str(rule.get("unit", "")).strip()
            baseline, tolerance_pct, max_jitter_ms, limit = compute_numeric_limit(rule)
            ok = val <= limit

            suffix = f" {unit}" if unit else ""
            rows.append(
                {
                    "suite": suite,
                    "metric": metric_name,
                    "measured": f"{val:.3f}{suffix}",
                    "baseline": f"{baseline:.3f}{suffix}",
                    "tolerance": _format_tolerance(tolerance_pct, max_jitter_ms, suffix),
                    "limit": f"{limit:.3f}{suffix}",
                    "status": "PASS" if ok else "FAIL",
                }
            )
            if not ok:
                jitter_note = f", +{max_jitter_ms:g}{suffix} jitter" if max_jitter_ms > 0.0 else ""
                failures.append(
                    f"{suite}.{metric_name}: measured {val:.3f}{suffix} exceeds budget "
                    f"{limit:.3f}{suffix} (baseline {baseline:.3f}{suffix}, +{tolerance_pct:.0f}%{jitter_note})"
                )

    return rows, failures


def render_markdown(title: str, rows: list[dict[str, Any]], failures: list[str]) -> str:
    """Render a GitHub-flavored Markdown comparison table."""
    lines: list[str] = [
        f"## {title}",
        "",
        "| Suite | Metric | Measured | Baseline | Tolerance | Limit | Status |",
        "| --- | --- | ---: | ---: | ---: | ---: | :---: |",
    ]
    for row in rows:
        badge = "PASS" if row["status"] == "PASS" else ("INFO" if row["status"] == "INFO" else "**FAIL**")
        lines.append(
            f"| `{row['suite']}` | `{row['metric']}` | {row['measured']} | "
            f"{row['baseline']} | {row['tolerance']} | {row['limit']} | {badge} |"
        )
    lines.append("")
    if failures:
        lines.append(f"**Result:** FAILED ({len(failures)} budget violation(s))")
        lines.append("")
        for msg in failures:
            lines.append(f"- {msg}")
    else:
        lines.append(f"**Result:** PASSED ({len(rows)} metric(s) evaluated within budget)")
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--budgets",
        type=Path,
        default=Path(__file__).resolve().parent.parent / "benchmarks" / "budgets.json",
        help="Path to budgets.json",
    )
    parser.add_argument(
        "--report",
        type=Path,
        action="append",
        default=[],
        help="Path to a JSON benchmark/metrics report (repeatable)",
    )
    parser.add_argument(
        "--measure-size",
        action="append",
        default=[],
        help="Measure a file or directory size in MiB as metric=path (repeatable)",
    )
    parser.add_argument(
        "--size-report-out",
        type=Path,
        default=None,
        help="Optional output path to save measured package_sizes_mb JSON report",
    )
    parser.add_argument(
        "--summary-out",
        type=Path,
        default=None,
        help="Optional output path to write the Markdown summary table",
    )
    parser.add_argument(
        "--github-summary",
        action="store_true",
        help="Append the Markdown summary table to $GITHUB_STEP_SUMMARY if set",
    )
    parser.add_argument(
        "--platform",
        choices=("linux", "windows"),
        default=None,
        help="Optional target platform for platform-specific budget overrides (linux or windows)",
    )
    parser.add_argument(
        "--title",
        default="Linkpoint PC Benchmark & Budget Gate Summary",
        help="Heading for the Markdown summary table",
    )
    args = parser.parse_args(argv)

    if not args.budgets.is_file():
        print(f"FAIL: budgets file not found: {args.budgets}", file=sys.stderr)
        return 1

    try:
        budgets_doc = json.loads(args.budgets.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"FAIL: unable to parse budgets file {args.budgets}: {exc}", file=sys.stderr)
        return 1

    reports: list[dict[str, Any]] = []
    for report_path in args.report:
        if not report_path.is_file():
            print(f"FAIL: report file not found: {report_path}", file=sys.stderr)
            return 1
        try:
            reports.append(json.loads(report_path.read_text(encoding="utf-8")))
        except (OSError, json.JSONDecodeError) as exc:
            print(f"FAIL: unable to parse report {report_path}: {exc}", file=sys.stderr)
            return 1

    if args.measure_size:
        try:
            size_report = build_size_report(args.measure_size)
        except (OSError, ValueError) as exc:
            print(f"FAIL: size measurement failed: {exc}", file=sys.stderr)
            return 1
        if args.size_report_out is not None:
            args.size_report_out.parent.mkdir(parents=True, exist_ok=True)
            args.size_report_out.write_text(json.dumps(size_report, indent=2) + "\n", encoding="utf-8")
        reports.append(size_report)

    rows, failures = evaluate_reports(budgets_doc, reports, platform=args.platform)
    markdown = render_markdown(args.title, rows, failures)
    print(markdown)

    if args.summary_out is not None:
        args.summary_out.parent.mkdir(parents=True, exist_ok=True)
        args.summary_out.write_text(markdown, encoding="utf-8")

    if args.github_summary:
        step_summary = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
        if step_summary:
            with Path(step_summary).open("a", encoding="utf-8") as fh:
                fh.write("\n" + markdown)

    if failures:
        for msg in failures:
            print(f"FAIL: {msg}", file=sys.stderr)
        return 1

    print(f"OK: all {len(rows)} benchmark/size metrics within budget.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
