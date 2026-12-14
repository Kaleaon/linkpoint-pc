#!/usr/bin/env python3
"""Audit a Linkpoint PC release zip against the shipped-binary allowlist.

Every entry in linkpoint-pc-app-<version>.zip must belong to one of the
shipped binary roots:
  - LinkpointPC.exe
  - LinkpointPC.bat
  - README.txt
  - app/...
  - runtime/...

Any user-state store (linkpoint-pc.properties, linkpoint-pc.log,
linkpoint-pc.log.1, Cache/, chat_logs/, bug-reports/, etc.), updater
artifact (apply-update.bat, update-rollback/, etc.), or path-traversal
entry causes a non-zero exit so CI/release builds reject the archive.
"""

from __future__ import annotations

import sys
import zipfile
from pathlib import Path

ALLOWED_ROOT_FILES = frozenset({"linkpointpc.exe", "linkpointpc.bat", "readme.txt"})
ALLOWED_ROOT_DIRS = frozenset({"app", "runtime"})


def is_allowed_payload_entry(name: str) -> bool:
    normalized = name.replace("\\", "/")
    while normalized.startswith("/"):
        normalized = normalized[1:]
    while normalized.startswith("./"):
        normalized = normalized[2:]
    is_dir_entry = normalized.endswith("/")
    segments = [seg for seg in normalized.split("/") if seg]
    if not segments:
        return False
    if any(seg in (".", "..") for seg in segments):
        return False
    root = segments[0].lower()
    if len(segments) == 1:
        if is_dir_entry:
            return root in ALLOWED_ROOT_DIRS
        return root in ALLOWED_ROOT_FILES
    return root in ALLOWED_ROOT_DIRS


def audit_zip(zip_path: Path) -> list[str]:
    if not zip_path.is_file():
        return [f"<missing-zip: {zip_path}>"]
    try:
        with zipfile.ZipFile(zip_path, "r") as zf:
            names = zf.namelist()
    except (OSError, zipfile.BadZipFile) as exc:
        return [f"<unreadable-zip: {exc}>"]
    if not names:
        return ["<empty-zip>"]
    return [name for name in names if not is_allowed_payload_entry(name)]


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(f"Usage: {argv[0]} <path-to-release-zip>", file=sys.stderr)
        return 2
    zip_path = Path(argv[1])
    violations = audit_zip(zip_path)
    if violations:
        print(
            f"FAIL: release zip {zip_path} contains {len(violations)} disallowed payload entry(s):",
            file=sys.stderr,
        )
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1
    with zipfile.ZipFile(zip_path, "r") as zf:
        count = len(zf.namelist())
    print(f"OK: release zip {zip_path} payload audit passed ({count} entries, all in shipped allowlist)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
