#!/usr/bin/env python3
"""Check every release-version surface against the canonical constant.

Mirror cycle 452 extended this from the update.json pair to all
surfaces that carry the shipped version: README current-release line,
the SelfTest shipped-one literal, and the WinUI app.manifest
assemblyIdentity (four-part form). LINKPOINT_PC_VERSION in Update.kt
is the one canonical source; everything else must equal it. There is
deliberately no Package.appxmanifest: the WinUI shell is unpackaged
(WindowsPackageType=None, AppxPackage=false in the .vcxproj), so no
MSIX Identity Version exists to pin.

The channel that ships a release is two files that are edited in
different places (by a human, or by the release workflow's last step):
`update.json` on main, which every installed copy polls, and
`LINKPOINT_PC_VERSION` in app/src/main/kotlin/app/linkpoint/pc/Update.kt,
which the app reports and compares against. A manifest that names a
version the app already carries makes "Check for Updates" a permanent
no-op; one that points at a different zip name 404s mid-download. Both
are silent on the user's side, so both are checked here.

Exits non-zero and prints every problem it found; exits 0 when
consistent. Pass --pre-release to validate the four source surfaces
before update.json is rewritten, and --expected-version <version> to
verify LINKPOINT_PC_VERSION against an expected release tag/version.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UPDATE_KT = ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc" / "Update.kt"
MANIFEST = ROOT / "update.json"
README = ROOT / "README.md"
SELFTEST_KT = ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc" / "SelfTest.kt"
APP_MANIFEST = ROOT / "winui" / "LinkpointWinUI" / "app.manifest"

VERSION_RE = re.compile(r'const val LINKPOINT_PC_VERSION\s*=\s*"([^"]+)"')
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
SUPPORTED_ARCHES = frozenset({"x64", "arm64"})
README_RE = re.compile(
    r"\*\*Current release: \[([^\]]+)\]\(https://github\.com/Kaleaon/linkpoint-pc/releases/tag/v([^)]+)\)\*\*"
)
SELFTEST_RE = re.compile(
    r'"update: the running version is the shipped one", LINKPOINT_PC_VERSION == "([^"]+)"'
)
ASSEMBLY_RE = re.compile(r'<assemblyIdentity version="([^"]+)"')


def app_version() -> str | None:
    match = VERSION_RE.search(UPDATE_KT.read_text(encoding="utf-8"))
    return match.group(1) if match else None


def expected_url_tails(version: str, arch: str) -> tuple[str, ...]:
    if arch == "x64":
        return (
            f"/releases/download/v{version}/linkpoint-pc-app-{version}-x64.zip",
            f"/releases/download/v{version}/linkpoint-pc-app-{version}.zip",
        )
    return (f"/releases/download/v{version}/linkpoint-pc-app-{version}-{arch}.zip",)


def validate_manifest(manifest: object, version: str | None) -> list[str]:
    problems: list[str] = []
    if not isinstance(manifest, dict):
        return ["update.json: root must be a JSON object"]

    fields = {k: manifest.get(k) for k in ("version", "downloadUrl", "sha256")}
    for name, value in fields.items():
        if not isinstance(value, str) or not value.strip():
            problems.append(f"update.json: '{name}' is missing or empty")

    if version is not None and fields["version"] != version:
        problems.append(
            f"update.json version is {fields['version']!r} but the app reports {version!r} "
            f"— bump both together (an installed copy only offers a strictly newer version)"
        )

    sha = fields["sha256"] if isinstance(fields["sha256"], str) else ""
    if not SHA_RE.match(sha):
        problems.append("update.json: 'sha256' is not 64 lowercase hex characters")

    url = fields["downloadUrl"] if isinstance(fields["downloadUrl"], str) else ""
    if url and not url.startswith("https://"):
        problems.append("update.json: 'downloadUrl' must use https://")
    if version is not None:
        allowed_tails = expected_url_tails(version, "x64")
        if not any(url.endswith(tail) for tail in allowed_tails):
            problems.append(
                f"update.json: 'downloadUrl' should end with one of {list(allowed_tails)!r}"
            )

    arches = manifest.get("architectures")
    if not isinstance(arches, dict) or not arches:
        problems.append("update.json: 'architectures' must be a non-empty JSON object")
    else:
        if "x64" not in arches:
            problems.append("update.json: 'architectures' must include an 'x64' entry")
        for arch, entry in sorted(arches.items()):
            if arch not in SUPPORTED_ARCHES:
                problems.append(
                    f"update.json: unsupported architecture key {arch!r} (expected one of {sorted(SUPPORTED_ARCHES)})"
                )
                continue
            if not isinstance(entry, dict):
                problems.append(f"update.json: architectures.{arch} must be a JSON object")
                continue
            arch_url = entry.get("downloadUrl")
            arch_sha = entry.get("sha256")
            if not isinstance(arch_url, str) or not arch_url.strip():
                problems.append(f"update.json: architectures.{arch}.downloadUrl is missing or empty")
            else:
                if not arch_url.startswith("https://"):
                    problems.append(f"update.json: architectures.{arch}.downloadUrl must use https://")
                if version is not None:
                    arch_tails = expected_url_tails(version, arch)
                    if not any(arch_url.endswith(tail) for tail in arch_tails):
                        problems.append(
                            f"update.json: architectures.{arch}.downloadUrl should end with one of {list(arch_tails)!r}"
                        )
            if not isinstance(arch_sha, str) or not SHA_RE.match(arch_sha):
                problems.append(
                    f"update.json: architectures.{arch}.sha256 is not 64 lowercase hex characters"
                )
            if arch == "x64":
                if isinstance(arch_url, str) and url and arch_url != url:
                    problems.append(
                        "update.json: architectures.x64.downloadUrl must match top-level downloadUrl"
                    )
                if isinstance(arch_sha, str) and sha and arch_sha != sha:
                    problems.append(
                        "update.json: architectures.x64.sha256 must match top-level sha256"
                    )

    return problems


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Check release-version surfaces against LINKPOINT_PC_VERSION in Update.kt."
    )
    parser.add_argument(
        "--manifest",
        type=Path,
        default=MANIFEST,
        help="Path to update.json (defaults to repo root update.json)",
    )
    parser.add_argument(
        "--pre-release",
        action="store_true",
        help="Validate Update.kt, SelfTest.kt, README.md, and winui/LinkpointWinUI/app.manifest "
        "while skipping update.json checks (for release-prep commits before update.json is rewritten).",
    )
    parser.add_argument(
        "--expected-version",
        metavar="VERSION",
        default=None,
        help="Require LINKPOINT_PC_VERSION in Update.kt to equal VERSION.",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    problems: list[str] = []

    version = app_version()
    if version is None:
        problems.append(f"no LINKPOINT_PC_VERSION constant found in {UPDATE_KT.relative_to(ROOT)}")

    if args.expected_version is not None:
        if not args.expected_version.strip():
            problems.append("--expected-version must not be empty")
        elif version is not None and version != args.expected_version:
            problems.append(
                f"Update.kt LINKPOINT_PC_VERSION is {version!r}, expected {args.expected_version!r}"
            )

    if not args.pre_release:
        try:
            manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            print(f"FAIL: update.json is missing or not valid JSON ({exc})")
            return 1

        problems.extend(validate_manifest(manifest, version))

    if version is not None:
        readme = README_RE.search(README.read_text(encoding="utf-8"))
        if readme is None:
            problems.append("README.md: no current-release line found")
        elif readme.groups() != (version, version):
            problems.append(
                f"README.md current release is {readme.groups()!r} but the app reports {version!r}"
            )
        shipped = SELFTEST_RE.search(SELFTEST_KT.read_text(encoding="utf-8"))
        if shipped is None:
            problems.append("SelfTest.kt: shipped-one literal not found")
        elif shipped.group(1) != version:
            problems.append(
                f"SelfTest.kt shipped-one literal is {shipped.group(1)!r} but the app reports {version!r}"
            )
        assembly = ASSEMBLY_RE.search(APP_MANIFEST.read_text(encoding="utf-8"))
        if assembly is None:
            problems.append("app.manifest: no assemblyIdentity version found")
        elif assembly.group(1) != f"{version}.0":
            problems.append(
                f"app.manifest assemblyIdentity is {assembly.group(1)!r}, expected {version + '.0'!r}"
            )

    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    if args.pre_release:
        print(
            f"OK (pre-release): README, SelfTest literal and app.manifest agree with the app version constant on {version}"
        )
    else:
        print(
            f"OK: update.json, README, SelfTest literal and app.manifest agree with the app version constant on {version}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
