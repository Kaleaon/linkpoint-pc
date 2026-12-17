#!/usr/bin/env python3
"""Verify that WinUI *Policy.h headers are registered, compiled, triaged, and gated.

Policy enforced (see docs/WINUI-POLICY-TRIAGE.md):
1. Every *Policy.h header under winui/LinkpointWinUI/ must be registered in
   winui/LinkpointWinUI/LinkpointWinUI.vcxproj (with no stale entries), compiled
   by PolicyHeaderCheck.cpp (registered as ClCompile) under /W4 and NOMINMAX,
   and classified in docs/WINUI-POLICY-TRIAGE.md.
2. Every *Policy.h header (and CinematicLook.h) under winui/LinkpointWinUI/
   must be #include'd by at least one live .cpp file in winui/LinkpointWinUI/
   or by the WinUI test target winui/PolicyTests/PolicyTests.cpp.
3. On pull requests (--base-ref <ref>), any newly added
   winui/LinkpointWinUI/*Policy.h header is rejected unless:
   - it is included by a live .cpp or winui/PolicyTests/PolicyTests.cpp, AND
   - the PR also includes a wired Kotlin change under app/src/main/kotlin/
     (or the header is explicitly classified under Bucket 3: WinUI/Filament-only
     in docs/WINUI-POLICY-TRIAGE.md).

Exits 0 on success, non-zero with actionable errors otherwise.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WINUI_DIR = ROOT / "winui" / "LinkpointWinUI"
VCXPROJ = WINUI_DIR / "LinkpointWinUI.vcxproj"
CHECK_CPP = WINUI_DIR / "PolicyHeaderCheck.cpp"
POLICY_TESTS_CPP = ROOT / "winui" / "PolicyTests" / "PolicyTests.cpp"
TRIAGE_DOC = ROOT / "docs" / "WINUI-POLICY-TRIAGE.md"

MSBUILD_NS = {"ms": "http://schemas.microsoft.com/developer/msbuild/2003"}
INCLUDE_RE = re.compile(r'^\s*#\s*include\s*"(?:[^"]*/)?([^"/]+\.h)"', re.MULTILINE)
TRIAGE_HEADER_RE = re.compile(r"`([A-Za-z0-9_]+Policy\.h)`")


def collect_included_headers() -> set[str]:
    included: set[str] = set()
    cpp_files = list(WINUI_DIR.glob("*.cpp"))
    if POLICY_TESTS_CPP.is_file():
        cpp_files.append(POLICY_TESTS_CPP)
    for cpp in cpp_files:
        text = cpp.read_text(encoding="utf-8", errors="replace")
        for match in INCLUDE_RE.finditer(text):
            included.add(match.group(1))
    return included


def parse_triage_buckets() -> tuple[set[str], set[str]]:
    """Return (all_triaged_headers, winui_only_headers) from WINUI-POLICY-TRIAGE.md."""
    if not TRIAGE_DOC.is_file():
        return set(), set()
    all_headers: set[str] = set()
    winui_only: set[str] = set()
    in_winui_only = False
    for line in TRIAGE_DOC.read_text(encoding="utf-8").splitlines():
        if line.startswith("### "):
            in_winui_only = "WinUI/Filament-only" in line
        for m in TRIAGE_HEADER_RE.finditer(line):
            hdr = m.group(1)
            all_headers.add(hdr)
            if in_winui_only:
                winui_only.add(hdr)
    return all_headers, winui_only


def git_diff_name_status(base_ref: str) -> list[tuple[str, str]]:
    cmd = ["git", "-C", str(ROOT), "diff", "--name-status", f"{base_ref}...HEAD"]
    res = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if res.returncode != 0:
        # Fall back to two-dot diff when merge-base is unavailable (e.g. shallow clone).
        cmd2 = ["git", "-C", str(ROOT), "diff", "--name-status", base_ref, "HEAD"]
        res = subprocess.run(cmd2, capture_output=True, text=True, check=False)
        if res.returncode != 0:
            raise RuntimeError(f"git diff failed for {base_ref}: {res.stderr.strip()}")
    entries: list[tuple[str, str]] = []
    for line in res.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) >= 2:
            status = parts[0]
            path = parts[-1]
            entries.append((status, path))
    return entries


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--base-ref",
        default=None,
        help="Optional git base ref/SHA to check newly added *Policy.h files in a PR diff.",
    )
    args = parser.parse_args(argv)

    problems: list[str] = []

    disk_headers = sorted(p.name for p in WINUI_DIR.glob("*Policy.h"))
    if not disk_headers:
        print("FAIL: no *Policy.h files found in winui/LinkpointWinUI/")
        return 1

    required_included = list(disk_headers)
    if (WINUI_DIR / "CinematicLook.h").is_file():
        required_included.append("CinematicLook.h")

    included = collect_included_headers()
    for hdr in required_included:
        if hdr not in included:
            problems.append(
                f"unincluded WinUI header: winui/LinkpointWinUI/{hdr} is not #include'd "
                f"by any .cpp in winui/LinkpointWinUI/ or by winui/PolicyTests/PolicyTests.cpp"
            )

    if not VCXPROJ.is_file():
        problems.append("missing winui/LinkpointWinUI/LinkpointWinUI.vcxproj")
    else:
        tree = ET.parse(VCXPROJ)
        root = tree.getroot()

        vcxproj_includes = sorted(
            el.attrib["Include"]
            for el in root.findall(".//ms:ClInclude", MSBUILD_NS)
            if el.attrib.get("Include", "").endswith("Policy.h")
        )
        vcxproj_compiles = {
            el.attrib.get("Include", "")
            for el in root.findall(".//ms:ClCompile", MSBUILD_NS)
        }

        missing_in_vcxproj = sorted(set(disk_headers) - set(vcxproj_includes))
        extra_in_vcxproj = sorted(set(vcxproj_includes) - set(disk_headers))
        if missing_in_vcxproj:
            problems.append(f"*Policy.h missing from LinkpointWinUI.vcxproj: {missing_in_vcxproj}")
        if extra_in_vcxproj:
            problems.append(f"*Policy.h listed in LinkpointWinUI.vcxproj but missing on disk: {extra_in_vcxproj}")

        if not CHECK_CPP.is_file():
            problems.append(f"missing {CHECK_CPP.relative_to(ROOT)}")
        else:
            cpp_text = CHECK_CPP.read_text(encoding="utf-8")
            cpp_includes = sorted(
                h for h in INCLUDE_RE.findall(cpp_text) if h.endswith("Policy.h")
            )
            missing_in_cpp = sorted(set(disk_headers) - set(cpp_includes))
            extra_in_cpp = sorted(set(cpp_includes) - set(disk_headers))
            if missing_in_cpp:
                problems.append(f"*Policy.h missing from PolicyHeaderCheck.cpp: {missing_in_cpp}")
            if extra_in_cpp:
                problems.append(f"*Policy.h included in PolicyHeaderCheck.cpp but missing on disk: {extra_in_cpp}")

        if "PolicyHeaderCheck.cpp" not in vcxproj_compiles:
            problems.append("PolicyHeaderCheck.cpp is not registered as a ClCompile item in LinkpointWinUI.vcxproj")

        # Verify /W4 (WarningLevel=Level4) and NOMINMAX are configured in LinkpointWinUI.vcxproj.
        warning_levels = [
            (el.text or "").strip()
            for el in root.findall(".//ms:ClCompile/ms:WarningLevel", MSBUILD_NS)
        ]
        if "Level4" not in warning_levels:
            problems.append("LinkpointWinUI.vcxproj does not set <WarningLevel>Level4</WarningLevel>")

        preproc_defs = " ".join(
            (el.text or "")
            for el in root.findall(".//ms:ClCompile/ms:PreprocessorDefinitions", MSBUILD_NS)
        )
        if "NOMINMAX" not in preproc_defs:
            problems.append("LinkpointWinUI.vcxproj does not define NOMINMAX in PreprocessorDefinitions")

    triaged, winui_only = parse_triage_buckets()
    if not TRIAGE_DOC.is_file():
        problems.append("missing docs/WINUI-POLICY-TRIAGE.md triage ledger")
    else:
        for hdr in disk_headers:
            if hdr not in triaged:
                problems.append(
                    f"untriaged header: {hdr} is not classified in docs/WINUI-POLICY-TRIAGE.md"
                )

    if args.base_ref:
        try:
            diff_entries = git_diff_name_status(args.base_ref)
        except RuntimeError as exc:
            problems.append(str(exc))
            diff_entries = []

        added_policies = [
            Path(path).name
            for status, path in diff_entries
            if status.startswith("A")
            and path.startswith("winui/LinkpointWinUI/")
            and path.endswith("Policy.h")
        ]
        has_app_kotlin_change = any(
            path.startswith("app/src/main/kotlin/") and path.endswith(".kt")
            for _, path in diff_entries
        )

        for hdr in added_policies:
            if hdr not in included:
                problems.append(
                    f"PR adds unincluded policy header winui/LinkpointWinUI/{hdr}; "
                    f"include it in a live .cpp or winui/PolicyTests/PolicyTests.cpp"
                )
            if not has_app_kotlin_change and hdr not in winui_only:
                problems.append(
                    f"PR adds winui/LinkpointWinUI/{hdr} without a wired change under "
                    f"app/src/main/kotlin/ (and it is not classified as WinUI/Filament-only "
                    f"in docs/WINUI-POLICY-TRIAGE.md). Route user-facing parity to app/ or "
                    f"linkpoint-base first."
                )

    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    print(
        f"OK: all {len(disk_headers)} *Policy.h headers (+ CinematicLook.h) are registered in "
        f"LinkpointWinUI.vcxproj, compiled by PolicyHeaderCheck.cpp with /W4 and NOMINMAX, "
        f"and triaged in docs/WINUI-POLICY-TRIAGE.md"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
