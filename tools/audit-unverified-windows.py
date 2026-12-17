#!/usr/bin/env python3
"""Audit UNVERIFIED-ON-WINDOWS marker counts against the tracked baseline.

Prevents regressions where new unverified Windows code lands without a
corresponding Windows CI verification test, while allowing and celebrating
burn-down as existing markers are verified and removed.

Usage:
  python3 tools/audit-unverified-windows.py
      Compare current repository counts against tools/unverified-windows-baseline.json.
      Exits non-zero if total count increases or any file exceeds its baseline count.

  python3 tools/audit-unverified-windows.py --update-baseline
      Rewrite tools/unverified-windows-baseline.json with the current counts.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BASELINE_PATH = ROOT / "tools" / "unverified-windows-baseline.json"
MARKER = "UNVERIFIED-ON-WINDOWS"

# Files that describe or store the audit itself are excluded from scanning.
EXCLUDED_PATHS = {
    "tools/audit-unverified-windows.py",
    "tools/unverified-windows-baseline.json",
    "docs/WINUI-TRANSITION-CONTRACT.md",
}


def tracked_files() -> list[str]:
    result = subprocess.run(
        ["git", "ls-files"],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=True,
    )
    return [line.strip() for line in result.stdout.splitlines() if line.strip()]


def scan_markers() -> dict[str, int]:
    counts: dict[str, int] = {}
    for rel in tracked_files():
        if rel in EXCLUDED_PATHS:
            continue
        path = ROOT / rel
        if not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            continue
        n = text.count(MARKER)
        if n > 0:
            counts[rel] = n
    return dict(sorted(counts.items()))


def write_baseline(counts: dict[str, int]) -> None:
    payload = {
        "marker": MARKER,
        "total": sum(counts.values()),
        "files": counts,
    }
    BASELINE_PATH.write_text(
        json.dumps(payload, indent=2, sort_keys=False) + "\n",
        encoding="utf-8",
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Audit UNVERIFIED-ON-WINDOWS markers")
    parser.add_argument(
        "--update-baseline",
        action="store_true",
        help="Update tools/unverified-windows-baseline.json with current counts",
    )
    args = parser.parse_args()

    current = scan_markers()
    current_total = sum(current.values())

    if args.update_baseline:
        write_baseline(current)
        print(
            f"Updated {BASELINE_PATH.relative_to(ROOT)}: "
            f"{current_total} markers across {len(current)} files."
        )
        return 0

    if not BASELINE_PATH.is_file():
        print(
            f"FAIL: missing baseline file {BASELINE_PATH.relative_to(ROOT)} "
            f"(run with --update-baseline to initialize)"
        )
        return 1

    baseline_data = json.loads(BASELINE_PATH.read_text(encoding="utf-8"))
    baseline_total = int(baseline_data.get("total", 0))
    baseline_files: dict[str, int] = {
        str(k): int(v) for k, v in baseline_data.get("files", {}).items()
    }

    regressions: list[str] = []
    for rel, count in current.items():
        allowed = baseline_files.get(rel, 0)
        if count > allowed:
            if allowed == 0:
                regressions.append(
                    f"NEW unverified Windows marker(s) in {rel}: {count} "
                    f"(add Windows CI verification instead of introducing new {MARKER} markers)"
                )
            else:
                regressions.append(
                    f"INCREASED {MARKER} count in {rel}: {allowed} -> {count}"
                )

    if current_total > baseline_total:
        regressions.append(
            f"TOTAL {MARKER} count increased: {baseline_total} -> {current_total}"
        )

    if regressions:
        print(f"FAIL: {MARKER} audit detected unverified Windows regressions:")
        for msg in regressions:
            print(f"  - {msg}")
        return 1

    burned_down = baseline_total - current_total
    if burned_down > 0:
        print(
            f"OK: {MARKER} count burned down from {baseline_total} to {current_total} "
            f"(-{burned_down}). Consider running --update-baseline to lock in the lower ceiling."
        )
    else:
        print(
            f"OK: {MARKER} audit passed ({current_total} markers across {len(current)} files, "
            f"baseline ceiling {baseline_total})."
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
