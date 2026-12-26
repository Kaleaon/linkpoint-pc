#!/usr/bin/env python3
"""Audit Linkpoint PC release zips against the shipped-binary allowlist.

Updater zip mode (default, linkpoint-pc-app-<version>.zip):
  Every entry must belong to one of the 5 shipped binary roots:
    - LinkpointPC.exe
    - LinkpointPC.bat
    - README.txt
    - app/...
    - runtime/...
  `portable.txt` is rejected so older clients pass runtime payload checks
  and keep their existing data directory intact during in-app updates.

Portable zip mode (--portable, linkpoint-pc-portable-<version>.zip):
  Every entry must belong to the 5 shipped binary roots above plus the
  root `portable.txt` marker file, and `portable.txt` must be present at
  the archive root.

Any user-state store (linkpoint-pc.properties, linkpoint-pc.log,
linkpoint-pc.log.1, Cache/, chat_logs/, bug-reports/, etc.), updater
artifact (apply-update.bat, update-rollback/, etc.), or path-traversal
entry causes a non-zero exit so CI/release builds reject the archive.
"""

from __future__ import annotations

import argparse
import sys
import zipfile
from pathlib import Path

ALLOWED_ROOT_FILES = frozenset({"linkpointpc.exe", "linkpointpc.bat", "readme.txt"})
PORTABLE_MARKER_FILE = "portable.txt"
PORTABLE_ALLOWED_ROOT_FILES = ALLOWED_ROOT_FILES | frozenset({PORTABLE_MARKER_FILE})
ALLOWED_ROOT_DIRS = frozenset({"app", "runtime"})


def _normalize_entry(name: str) -> tuple[list[str], bool]:
    normalized = name.replace("\\", "/")
    while normalized.startswith("/"):
        normalized = normalized[1:]
    while normalized.startswith("./"):
        normalized = normalized[2:]
    is_dir_entry = normalized.endswith("/")
    segments = [seg for seg in normalized.split("/") if seg]
    return segments, is_dir_entry


def is_allowed_payload_entry(name: str, *, portable: bool = False) -> bool:
    segments, is_dir_entry = _normalize_entry(name)
    if not segments:
        return False
    if any(seg in (".", "..") for seg in segments):
        return False
    root = segments[0].lower()
    allowed_files = PORTABLE_ALLOWED_ROOT_FILES if portable else ALLOWED_ROOT_FILES
    if len(segments) == 1:
        if is_dir_entry:
            return root in ALLOWED_ROOT_DIRS
        return root in allowed_files
    return root in ALLOWED_ROOT_DIRS


def _is_portable_marker_entry(name: str) -> bool:
    segments, is_dir_entry = _normalize_entry(name)
    if is_dir_entry or len(segments) != 1:
        return False
    return segments[0].lower() == PORTABLE_MARKER_FILE


def audit_zip(zip_path: Path, *, portable: bool = False) -> list[str]:
    if not zip_path.is_file():
        return [f"<missing-zip: {zip_path}>"]
    try:
        with zipfile.ZipFile(zip_path, "r") as zf:
            names = zf.namelist()
    except (OSError, zipfile.BadZipFile) as exc:
        return [f"<unreadable-zip: {exc}>"]
    if not names:
        return ["<empty-zip>"]
    violations = [name for name in names if not is_allowed_payload_entry(name, portable=portable)]
    if portable and not any(_is_portable_marker_entry(name) for name in names):
        violations.append(f"<missing-portable-marker: {PORTABLE_MARKER_FILE}>")
    return violations


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog=argv[0] if argv else "audit-release-zip.py",
        description="Audit a Linkpoint PC release zip against the shipped-binary allowlist.",
    )
    parser.add_argument(
        "--portable",
        action="store_true",
        help="Validate a portable first-install zip (requires root portable.txt in addition to the 5 shipped roots).",
    )
    parser.add_argument("zip_path", type=Path, help="Path to the release zip archive to audit.")
    return parser.parse_args(argv[1:])


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    zip_path: Path = args.zip_path
    portable: bool = args.portable
    kind = "portable zip" if portable else "release zip"
    violations = audit_zip(zip_path, portable=portable)
    if violations:
        print(
            f"FAIL: {kind} {zip_path} contains {len(violations)} disallowed or missing payload entry(s):",
            file=sys.stderr,
        )
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1
    with zipfile.ZipFile(zip_path, "r") as zf:
        count = len(zf.namelist())
    allowlist_desc = "portable allowlist with portable.txt" if portable else "shipped allowlist"
    print(f"OK: {kind} {zip_path} payload audit passed ({count} entries, all in {allowlist_desc})")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
