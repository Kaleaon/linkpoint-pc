#!/usr/bin/env python3
"""Check that update.json matches the version the app actually reports.

The channel that ships a release is two files that are edited in
different places (by a human, or by the release workflow's last step):
`update.json` on main, which every installed copy polls, and
`LINKPOINT_PC_VERSION` in app/src/main/kotlin/app/linkpoint/pc/Update.kt,
which the app reports and compares against. A manifest that names a
version the app already carries makes "Check for Updates" a permanent
no-op; one that points at a different zip name 404s mid-download. Both
are silent on the user's side, so both are checked here.

Exits non-zero and prints every problem it found; exits 0 silently when
the pair is consistent.
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UPDATE_KT = ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc" / "Update.kt"
MANIFEST = ROOT / "update.json"

VERSION_RE = re.compile(r'const val LINKPOINT_PC_VERSION\s*=\s*"([^"]+)"')
SHA_RE = re.compile(r"^[0-9a-f]{64}$")


def app_version() -> str | None:
    match = VERSION_RE.search(UPDATE_KT.read_text(encoding="utf-8"))
    return match.group(1) if match else None


def main() -> int:
    problems: list[str] = []

    version = app_version()
    if version is None:
        problems.append(f"no LINKPOINT_PC_VERSION constant found in {UPDATE_KT.relative_to(ROOT)}")

    try:
        manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"FAIL: update.json is missing or not valid JSON ({exc})")
        return 1

    fields = {k: manifest.get(k) for k in ("version", "downloadUrl", "sha256")}
    for name, value in fields.items():
        if not isinstance(value, str) or not value.strip():
            problems.append(f"update.json: '{name}' is missing or empty")

    if version is not None and fields["version"] != version:
        problems.append(
            f"update.json version is {fields['version']!r} but the app reports {version!r} "
            f"— bump both together (an installed copy only offers a strictly newer version)"
        )

    sha = fields["sha256"] or ""
    if not SHA_RE.match(sha):
        problems.append("update.json: 'sha256' is not 64 lowercase hex characters")

    url = fields["downloadUrl"] or ""
    if version is not None:
        expected_tail = f"/releases/download/v{version}/linkpoint-pc-app-{version}.zip"
        if not url.endswith(expected_tail):
            problems.append(f"update.json: 'downloadUrl' should end with {expected_tail!r}")

    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    print(f"OK: update.json and the app version constant agree on {version}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
