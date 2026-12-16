#!/usr/bin/env python3
"""Verify that every WinUI *Policy.h header is registered in LinkpointWinUI.vcxproj
and compiled by PolicyHeaderCheck.cpp under /W4 and NOMINMAX.

Exits 0 on success, non-zero with diagnostics on any mismatch.
"""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WINUI_DIR = ROOT / "winui" / "LinkpointWinUI"
VCXPROJ = WINUI_DIR / "LinkpointWinUI.vcxproj"
CHECK_CPP = WINUI_DIR / "PolicyHeaderCheck.cpp"

MSBUILD_NS = {"ms": "http://schemas.microsoft.com/developer/msbuild/2003"}
INCLUDE_RE = re.compile(r'^\s*#include\s+"([^"]+)"', re.MULTILINE)


def main() -> int:
    problems: list[str] = []

    disk_headers = sorted(p.name for p in WINUI_DIR.glob("*Policy.h"))
    if not disk_headers:
        print("FAIL: no *Policy.h files found in winui/LinkpointWinUI/")
        return 1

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

    if not CHECK_CPP.is_file():
        problems.append(f"missing {CHECK_CPP.relative_to(ROOT)}")
        cpp_includes: list[str] = []
    else:
        cpp_text = CHECK_CPP.read_text(encoding="utf-8")
        cpp_includes = sorted(
            h for h in INCLUDE_RE.findall(cpp_text) if h.endswith("Policy.h")
        )

    missing_in_vcxproj = sorted(set(disk_headers) - set(vcxproj_includes))
    extra_in_vcxproj = sorted(set(vcxproj_includes) - set(disk_headers))
    missing_in_cpp = sorted(set(disk_headers) - set(cpp_includes))
    extra_in_cpp = sorted(set(cpp_includes) - set(disk_headers))

    if missing_in_vcxproj:
        problems.append(f"*Policy.h missing from LinkpointWinUI.vcxproj: {missing_in_vcxproj}")
    if extra_in_vcxproj:
        problems.append(f"*Policy.h listed in LinkpointWinUI.vcxproj but missing on disk: {extra_in_vcxproj}")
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

    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    print(
        f"OK: all {len(disk_headers)} *Policy.h headers are registered in "
        f"LinkpointWinUI.vcxproj and compiled by PolicyHeaderCheck.cpp with /W4 and NOMINMAX"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
