#!/usr/bin/env python3
"""Verify WinUI C++20 policy headers, build manifests, and localization coverage.

Runs three check suites against the WinUI surface:
  1. policy:       Auto-discovers every winui/LinkpointWinUI/*Policy.h header,
                   parses its linkpoint::* namespace and self-test function
                   (returning int failure count or SelfTestResult), compiles
                   each header in its own C++20 translation unit with
                   `g++ -std=c++20 -Wall -Wextra`, and executes it.
  2. manifest:     Audits winui/LinkpointWinUI.sln, LinkpointWinUI.vcxproj,
                   and LinkpointWinUI.vcxproj.filters per mirror cycle 450
                   (GUID uniqueness & .sln agreement, duplicate items,
                   dangling/case-exact paths, vcxproj<->.filters parity,
                   disk<->registered completeness, filter use, DependentUpon,
                   configuration parity, PackageReference uniqueness, fr/ja
                   PRIResource deferral pin, and absence of stray manifests).
  3. localization: Scans WinUI XAML and C++ UI files for hardcoded English
                   literals versus x:Uid / LoadLocalizedString call sites
                   (>= 95% coverage floor) and validates the .resw catalogues
                   and app-shell-catalog-manifest.json per mirror cycle 458.

Follows the exit-code and error-reporting convention of
tools/check-release-consistency.py: prints `FAIL: ...` for every problem
found and exits non-zero, or prints `OK: ...` and exits 0.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parent.parent

MSBUILD_NS = "http://schemas.microsoft.com/developer/msbuild/2003"
XAML_X_NS = "http://schemas.microsoft.com/winfx/2006/xaml"
CPP_PROJECT_TYPE_GUID = "{8BC9CEB8-8B4A-11D0-8D11-00A0C91BC942}"
GUID_RE = re.compile(r"^\{[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}\}$")

FILE_ITEM_KINDS = frozenset(
    {
        "ClInclude",
        "ClCompile",
        "ApplicationDefinition",
        "Page",
        "Midl",
        "Manifest",
        "PRIResource",
        "None",
        "ResourceCompile",
        "Image",
        "Content",
        "Text",
    }
)

# Mirror LocalizationCatalogPolicy.h exemptExactTokens() + Linkpoint brand name.
EXEMPT_EXACT_TOKENS = frozenset(
    {
        "Linkpoint",
        "L$",
        "FPS",
        "HUD",
        "GLES",
        "PBR",
        "UUID",
        "SLURL",
        "MCP",
        "AO",
        "RLVa",
        "EEP",
        "BOM",
        "LSL",
        "LOD",
        "VRAM",
        "RGB",
        "XYZ",
        "X",
        "Y",
        "Z",
        "W",
        "2D",
        "3D",
        "360\u00b0",
        "UI",
        "IM",
        "ID",
        "IP",
        "URL",
        "HTTP",
        "HTTPS",
        "UDP",
        "TCP",
        "DNS",
        "API",
        "JSON",
        "GLSL",
        "GLB",
        "DAE",
        "PNG",
        "JPEG",
        "J2K",
        "WAV",
        "OGG",
        "BVH",
        "ANIM",
        "COLLADA",
        "glTF",
        "MFA",
        "TOTP",
        "1x",
        "2x",
        "4x",
        "MS",
        "KB",
        "MB",
        "GB",
        "Hz",
        "dB",
        "m",
        "km",
        "s",
        "A",
        "B",
        "C",
        "D",
        "L1",
        "L2",
        "R1",
        "R2",
        "LB",
        "RB",
        "LT",
        "RT",
        "D-Pad",
        "L3",
        "R3",
        "Start",
        "Select",
    }
)

XAML_UI_TEXT_ATTRS = frozenset({"Text", "Content", "Header", "Title", "PlaceholderText"})
CPP_UI_CALL_RE = re.compile(r"(?:^|[^\w])(?:Text|Title|Header|Content|PlaceholderText)\s*\(")
LOAD_LOCALIZED_RE = re.compile(r'LoadLocalizedString\s*\([^,]+,\s*L"((?:\\.|[^"\\])*)"\s*\)')
WIDE_LITERAL_RE = re.compile(r'L"((?:\\.|[^"\\])*)"')
ANDROID_FMT_RE = re.compile(r"%\d+\$")

# Policy header parsing regexes (applied after stripping C++ comments).
POLICY_NS_RE = re.compile(r"\bnamespace\s+(linkpoint::[A-Za-z0-9_:]+)\s*\{")
POLICY_SELFTEST_RE = re.compile(
    r"(?:inline\s+)?([A-Za-z_][A-Za-z0-9_:<>]*)\s+"
    r"([A-Za-z_][A-Za-z0-9_]*(?:SelfTest|self_test)[A-Za-z0-9_]*)\s*"
    r"\(([^)]*)\)\s*\{"
)

SLN_PROJECT_RE = re.compile(
    r'^Project\("([^"]+)"\)\s*=\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\s*$',
    re.MULTILINE,
)

EXPECTED_UNREGISTERED_RESW_LOCALES: frozenset[str] = frozenset()
EXPECTED_REGISTERED_RESW_LOCALES = frozenset({"en", "fr", "ja"})
EXPECTED_RESW_COUNT = 1105
EXPECTED_MANIFEST_STRINGS = 738
EXPECTED_MANIFEST_PLURALS = 8
MIN_LOCALIZATION_COVERAGE = 0.95


def strip_cpp_comments(text: str) -> str:
    """Remove // and /* ... */ comments while preserving string literals."""
    out: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == '"' or c == "'":
            quote = c
            out.append(c)
            i += 1
            while i < n:
                ch = text[i]
                out.append(ch)
                if ch == "\\" and i + 1 < n:
                    out.append(text[i + 1])
                    i += 2
                    continue
                i += 1
                if ch == quote:
                    break
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            i += 2
            while i < n and text[i] != "\n":
                i += 1
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                if text[i] == "\n":
                    out.append("\n")
                i += 1
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def _compile_and_run_policy(header: Path, include_dir: Path) -> tuple[str, list[str], str]:
    """Parse, compile, and run a single *Policy.h header in its own TU."""
    name = header.name
    try:
        raw = header.read_text(encoding="utf-8")
    except OSError as exc:
        return name, [f"policy {name}: unable to read header ({exc})"], ""

    code = strip_cpp_comments(raw)
    namespaces = POLICY_NS_RE.findall(code)
    if len(namespaces) != 1:
        return (
            name,
            [
                f"policy {name}: expected exactly 1 'namespace linkpoint::...' declaration, "
                f"found {len(namespaces)} ({namespaces})"
            ],
            "",
        )
    namespace = namespaces[0]

    matches = POLICY_SELFTEST_RE.findall(code)
    if len(matches) != 1:
        return (
            name,
            [f"policy {name}: expected exactly 1 self-test function (*SelfTest*/*self_test*), found {len(matches)}"],
            "",
        )
    ret_type, fn_name, params = matches[0]
    params_clean = params.strip()
    if params_clean and params_clean != "void":
        return (
            name,
            [f"policy {name}: self-test function {namespace}::{fn_name}({params_clean}) must take no parameters"],
            "",
        )
    if ret_type not in ("int", "SelfTestResult"):
        return (
            name,
            [
                f"policy {name}: unsupported self-test return type {ret_type!r} on "
                f"{namespace}::{fn_name}() (expected 'int' or 'SelfTestResult')"
            ],
            "",
        )

    if ret_type == "int":
        driver_src = (
            f'#include "{header.resolve()}"\n'
            "#include <iostream>\n"
            "int main() {\n"
            f"    const int failures = {namespace}::{fn_name}();\n"
            '    std::cout << "failures=" << failures << "\\n";\n'
            "    return failures == 0 ? 0 : 1;\n"
            "}\n"
        )
    else:
        driver_src = (
            f'#include "{header.resolve()}"\n'
            "#include <iostream>\n"
            "int main() {\n"
            f"    const auto result = {namespace}::{fn_name}();\n"
            '    std::cout << "checks=" << result.checks'
            ' << " failures=" << result.failures << "\\n";\n'
            "    return (result.failures == 0 && result.checks > 0) ? 0 : 1;\n"
            "}\n"
        )

    with tempfile.TemporaryDirectory(prefix="winui_policy_") as tmpdir:
        tmp = Path(tmpdir)
        cpp_path = tmp / "driver.cpp"
        exe_path = tmp / "driver"
        cpp_path.write_text(driver_src, encoding="utf-8")

        compile_proc = subprocess.run(
            [
                "g++",
                "-std=c++20",
                "-Wall",
                "-Wextra",
                "-I",
                str(include_dir),
                str(cpp_path),
                "-o",
                str(exe_path),
            ],
            capture_output=True,
            text=True,
        )
        if compile_proc.returncode != 0:
            err = compile_proc.stderr.strip() or compile_proc.stdout.strip()
            return name, [f"policy {name}: g++ compilation failed:\n{err}"], ""

        run_proc = subprocess.run([str(exe_path)], capture_output=True, text=True)
        summary = run_proc.stdout.strip()
        if run_proc.returncode != 0:
            detail = summary or run_proc.stderr.strip() or f"exit code {run_proc.returncode}"
            return (
                name,
                [f"policy {name}: {namespace}::{fn_name}() failed ({detail})"],
                summary,
            )

        return name, [], summary


def check_policy_headers(root: Path) -> tuple[list[str], str]:
    """Discover, compile, and run all winui/LinkpointWinUI/*Policy.h self-tests."""
    problems: list[str] = []
    project_dir = root / "winui" / "LinkpointWinUI"
    if not project_dir.is_dir():
        return [f"policy: missing directory {project_dir}"], ""

    if shutil.which("g++") is None:
        return ["policy: g++ compiler not found in PATH"], ""

    headers = sorted(project_dir.glob("*Policy.h"))
    if not headers:
        return [f"policy: no *Policy.h headers found in {project_dir}"], ""

    with ThreadPoolExecutor() as executor:
        results = list(executor.map(lambda h: _compile_and_run_policy(h, project_dir), headers))

    passed = 0
    for _name, errs, _summary in results:
        if errs:
            problems.extend(errs)
        else:
            passed += 1

    return problems, f"{passed}/{len(headers)} policy headers passed"


def _local_tag(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1]
    return tag


def _path_exists_exact_case(base_dir: Path, rel_win_path: str) -> tuple[bool, str]:
    """Verify a Windows-style relative path exists on disk with exact filename case."""
    parts = [p for p in rel_win_path.replace("\\", "/").split("/") if p and p != "."]
    current = base_dir
    for part in parts:
        if part == "..":
            current = current.parent
            if not current.is_dir():
                return False, f"parent directory does not exist for {rel_win_path!r}"
            continue
        if not current.is_dir():
            return False, f"directory {current} does not exist for {rel_win_path!r}"
        try:
            entries = os.listdir(current)
        except OSError as exc:
            return False, f"cannot list {current}: {exc}"
        if part not in entries:
            lower_matches = [e for e in entries if e.lower() == part.lower()]
            if lower_matches:
                return (
                    False,
                    f"case mismatch for {rel_win_path!r}: disk has {lower_matches[0]!r}, manifest has {part!r}",
                )
            return False, f"missing file on disk: {rel_win_path!r}"
        current = current / part
    if not current.is_file():
        return False, f"path is not a regular file: {rel_win_path!r}"
    return True, ""


def _parse_sln_section(sln_text: str, section_name: str) -> list[tuple[str, str]]:
    """Parse key = value lines inside a GlobalSection(<section_name>)."""
    pattern = re.compile(
        rf"GlobalSection\({re.escape(section_name)}\)\s*=\s*\w+\r?\n(.*?)EndGlobalSection",
        re.DOTALL,
    )
    match = pattern.search(sln_text)
    if not match:
        return []
    pairs: list[tuple[str, str]] = []
    for raw_line in match.group(1).splitlines():
        line = raw_line.strip()
        if "=" in line:
            left, right = line.split("=", 1)
            pairs.append((left.strip(), right.strip()))
    return pairs


def check_manifests(root: Path) -> tuple[list[str], str]:
    """Audit .sln, .vcxproj, and .vcxproj.filters integrity (mirror cycle 450)."""
    problems: list[str] = []
    winui_dir = root / "winui"
    project_dir = winui_dir / "LinkpointWinUI"
    sln_path = winui_dir / "LinkpointWinUI.sln"
    vcxproj_path = project_dir / "LinkpointWinUI.vcxproj"
    filters_path = project_dir / "LinkpointWinUI.vcxproj.filters"
    nuget_props_path = winui_dir / "NuGetPackages.props"

    for path in (sln_path, vcxproj_path, filters_path, nuget_props_path):
        if not path.is_file():
            problems.append(f"manifest: missing required file {path.relative_to(root)}")
    if problems:
        return problems, ""

    sln_text = sln_path.read_text(encoding="utf-8")
    try:
        vcxproj_root = ET.parse(vcxproj_path).getroot()
    except ET.ParseError as exc:
        return [f"manifest: failed to parse LinkpointWinUI.vcxproj ({exc})"], ""
    try:
        filters_root = ET.parse(filters_path).getroot()
    except ET.ParseError as exc:
        return [f"manifest: failed to parse LinkpointWinUI.vcxproj.filters ({exc})"], ""
    try:
        nuget_props_root = ET.parse(nuget_props_path).getroot()
    except ET.ParseError as exc:
        return [f"manifest: failed to parse NuGetPackages.props ({exc})"], ""

    # 1. GUIDs and .sln agreement.
    proj_guids = [(elem.text or "").strip() for elem in vcxproj_root.iter() if _local_tag(elem.tag) == "ProjectGuid"]
    if len(proj_guids) != 1 or not GUID_RE.match(proj_guids[0]):
        problems.append(f"manifest: expected exactly 1 valid ProjectGuid in .vcxproj, found {proj_guids!r}")
        project_guid = ""
    else:
        project_guid = proj_guids[0]

    sln_projects = SLN_PROJECT_RE.findall(sln_text)
    if len(sln_projects) != 1:
        problems.append(f"manifest: expected exactly 1 Project entry in .sln, found {len(sln_projects)}")
    else:
        sln_type_guid, sln_name, sln_rel_path, sln_proj_guid = sln_projects[0]
        if sln_type_guid.upper() != CPP_PROJECT_TYPE_GUID.upper():
            problems.append(
                f"manifest: .sln project type GUID is {sln_type_guid!r}, expected {CPP_PROJECT_TYPE_GUID!r}"
            )
        if sln_name != "LinkpointWinUI" or sln_rel_path != r"LinkpointWinUI\LinkpointWinUI.vcxproj":
            problems.append(f"manifest: unexpected .sln project entry ({sln_name!r}, {sln_rel_path!r})")
        if project_guid and sln_proj_guid.upper() != project_guid.upper():
            problems.append(f"manifest: .sln project GUID {sln_proj_guid!r} != .vcxproj ProjectGuid {project_guid!r}")
        if project_guid and project_guid.upper() == CPP_PROJECT_TYPE_GUID.upper():
            problems.append("manifest: ProjectGuid must differ from the C++ project-type GUID")

    # 2. Parse .vcxproj items, configurations, PackageReferences, DependentUpon.
    vcxproj_items: list[tuple[str, str]] = []
    vcxproj_seen_pairs: set[tuple[str, str]] = set()
    vcxproj_include_kinds: dict[str, set[str]] = {}
    dependent_upons: list[tuple[str, str]] = []
    vcxproj_configs: set[str] = set()
    package_refs: list[str] = []
    imports_nuget_props = False

    for elem in vcxproj_root.iter():
        tag = _local_tag(elem.tag)
        inc = elem.attrib.get("Include")
        if tag in FILE_ITEM_KINDS and inc is not None:
            pair = (tag, inc)
            if pair in vcxproj_seen_pairs:
                problems.append(f"manifest: duplicate ({tag}, {inc!r}) in .vcxproj")
            vcxproj_seen_pairs.add(pair)
            vcxproj_items.append(pair)
            vcxproj_include_kinds.setdefault(inc, set()).add(tag)
            for child in elem:
                if _local_tag(child.tag) == "DependentUpon" and child.text:
                    dependent_upons.append((inc, child.text.strip()))
        elif tag == "ProjectConfiguration" and inc is not None:
            vcxproj_configs.add(inc)
        elif tag == "PackageReference" and inc is not None:
            package_refs.append(inc)
        elif tag == "Import" and elem.attrib.get("Project") == r"..\NuGetPackages.props":
            imports_nuget_props = True

    if not imports_nuget_props:
        problems.append(r"manifest: LinkpointWinUI.vcxproj does not import ..\NuGetPackages.props")

    for elem in nuget_props_root.iter():
        if _local_tag(elem.tag) == "PackageReference":
            inc = elem.attrib.get("Include")
            if inc is not None:
                package_refs.append(inc)

    for inc, kinds in sorted(vcxproj_include_kinds.items()):
        if len(kinds) > 1:
            problems.append(f"manifest: {inc!r} registered under multiple item kinds in .vcxproj: {sorted(kinds)}")

    if not package_refs:
        problems.append("manifest: no PackageReference entries found in .vcxproj or NuGetPackages.props")
    elif len(package_refs) != len(set(package_refs)):
        problems.append(
            f"manifest: duplicate PackageReference entries in .vcxproj / NuGetPackages.props: {package_refs}"
        )

    # 3. Parse .vcxproj.filters items and filter definitions.
    defined_filters: dict[str, str] = {}
    used_filters: set[str] = set()
    filter_items: list[tuple[str, str]] = []
    filter_seen_pairs: set[tuple[str, str]] = set()
    filter_include_kinds: dict[str, set[str]] = {}
    all_guids_seen: dict[str, str] = {}
    if project_guid:
        all_guids_seen[project_guid.upper()] = "ProjectGuid"
    all_guids_seen[CPP_PROJECT_TYPE_GUID.upper()] = "C++ ProjectTypeGuid"

    for elem in filters_root.iter():
        tag = _local_tag(elem.tag)
        inc = elem.attrib.get("Include")
        if tag == "Filter" and inc is not None:
            uid = ""
            for child in elem:
                if _local_tag(child.tag) == "UniqueIdentifier" and child.text:
                    uid = child.text.strip()
            if inc in defined_filters:
                problems.append(f"manifest: duplicate Filter definition {inc!r} in .vcxproj.filters")
            defined_filters[inc] = uid
            if not GUID_RE.match(uid):
                problems.append(f"manifest: filter {inc!r} has invalid UniqueIdentifier {uid!r}")
            else:
                norm = uid.upper()
                if norm in all_guids_seen:
                    problems.append(f"manifest: filter {inc!r} reuses GUID {uid!r} from {all_guids_seen[norm]}")
                else:
                    all_guids_seen[norm] = f"Filter({inc})"
        elif tag in FILE_ITEM_KINDS and inc is not None:
            pair = (tag, inc)
            if pair in filter_seen_pairs:
                problems.append(f"manifest: duplicate ({tag}, {inc!r}) in .vcxproj.filters")
            filter_seen_pairs.add(pair)
            filter_items.append(pair)
            filter_include_kinds.setdefault(inc, set()).add(tag)
            item_filter = None
            for child in elem:
                if _local_tag(child.tag) == "Filter" and child.text:
                    item_filter = child.text.strip()
            if item_filter is None:
                problems.append(f"manifest: ({tag}, {inc!r}) in .vcxproj.filters has no <Filter> element")
            else:
                used_filters.add(item_filter)

    for inc, kinds in sorted(filter_include_kinds.items()):
        if len(kinds) > 1:
            problems.append(
                f"manifest: {inc!r} registered under multiple item kinds in .vcxproj.filters: {sorted(kinds)}"
            )

    # 4. Filter definition/use equality.
    undefined_filters = used_filters - set(defined_filters)
    unused_filters = set(defined_filters) - used_filters
    for f in sorted(undefined_filters):
        problems.append(f"manifest: .vcxproj.filters references undefined filter {f!r}")
    for f in sorted(unused_filters):
        problems.append(f"manifest: .vcxproj.filters defines unused filter {f!r}")

    # 5. vcxproj <-> .vcxproj.filters set equality (modulo $(...) generated items).
    vcxproj_non_macro = {(k, inc) for (k, inc) in vcxproj_items if not inc.startswith("$(")}
    filters_set = set(filter_items)
    for k, inc in sorted(vcxproj_non_macro - filters_set):
        problems.append(f"manifest: ({k}, {inc!r}) is in .vcxproj but missing from .vcxproj.filters")
    for k, inc in sorted(filters_set - vcxproj_non_macro):
        problems.append(f"manifest: ({k}, {inc!r}) is in .vcxproj.filters but missing from .vcxproj")

    # 6. Dangling / case-exact checks on disk.
    for _k, inc in sorted(vcxproj_non_macro):
        ok, err = _path_exists_exact_case(project_dir, inc)
        if not ok:
            problems.append(f"manifest: {err}")

    # 7. Disk <-> registered completeness for files in winui/LinkpointWinUI/.
    registered_in_dir = {inc for (_k, inc) in vcxproj_non_macro if "\\" not in inc and "/" not in inc}
    manifest_self_names = {"LinkpointWinUI.vcxproj", "LinkpointWinUI.vcxproj.filters"}
    disk_files = {
        entry.name for entry in project_dir.iterdir() if entry.is_file() and entry.name not in manifest_self_names
    }
    for fname in sorted(disk_files - registered_in_dir):
        problems.append(f"manifest: file {fname!r} exists in winui/LinkpointWinUI/ but is not registered in .vcxproj")

    # 8. DependentUpon validity.
    all_registered_includes = {inc for (_k, inc) in vcxproj_items}
    for inc, dep in dependent_upons:
        if dep not in all_registered_includes:
            problems.append(f"manifest: {inc!r} has DependentUpon {dep!r} which is not a registered item")

    # 9. Configuration parity between .vcxproj and .sln.
    sln_solution_cfgs = {k for (k, _v) in _parse_sln_section(sln_text, "SolutionConfigurationPlatforms")}
    if sln_solution_cfgs != vcxproj_configs:
        problems.append(
            f"manifest: .sln SolutionConfigurationPlatforms {sorted(sln_solution_cfgs)} != "
            f".vcxproj ProjectConfigurations {sorted(vcxproj_configs)}"
        )
    if project_guid:
        proj_cfg_pairs = _parse_sln_section(sln_text, "ProjectConfigurationPlatforms")
        active_cfgs: set[str] = set()
        build_cfgs: set[str] = set()
        guid_prefix = project_guid.upper() + "."
        for left, right in proj_cfg_pairs:
            if not left.upper().startswith(guid_prefix):
                continue
            rest = left[len(guid_prefix) :]
            if rest.endswith(".ActiveCfg"):
                cfg = rest[: -len(".ActiveCfg")]
                active_cfgs.add(cfg)
                if right != cfg:
                    problems.append(f"manifest: .sln ActiveCfg mismatch {left} = {right}")
            elif rest.endswith(".Build.0"):
                cfg = rest[: -len(".Build.0")]
                build_cfgs.add(cfg)
                if right != cfg:
                    problems.append(f"manifest: .sln Build.0 mismatch {left} = {right}")
        if active_cfgs != vcxproj_configs:
            problems.append(
                f"manifest: .sln ProjectConfigurationPlatforms ActiveCfg {sorted(active_cfgs)} != "
                f".vcxproj {sorted(vcxproj_configs)}"
            )
        if build_cfgs != vcxproj_configs:
            problems.append(
                f"manifest: .sln ProjectConfigurationPlatforms Build.0 {sorted(build_cfgs)} != "
                f".vcxproj {sorted(vcxproj_configs)}"
            )

    # 10. All en/fr/ja Strings/*/Resources.resw locales must be registered as PRIResource.
    strings_dir = winui_dir / "Strings"
    if not strings_dir.is_dir():
        problems.append("manifest: missing winui/Strings directory")
    else:
        disk_locales = {p.parent.name for p in strings_dir.glob("*/Resources.resw") if p.is_file()}
        registered_resw_paths = {
            (project_dir / inc.replace("\\", "/")).resolve() for (k, inc) in vcxproj_non_macro if k == "PRIResource"
        }
        registered_locales = {
            loc for loc in disk_locales if (strings_dir / loc / "Resources.resw").resolve() in registered_resw_paths
        }
        unregistered_locales = disk_locales - registered_locales
        if unregistered_locales != EXPECTED_UNREGISTERED_RESW_LOCALES:
            problems.append(
                f"manifest: unregistered Strings/*/Resources.resw locales are "
                f"{sorted(unregistered_locales)}, expected {sorted(EXPECTED_UNREGISTERED_RESW_LOCALES)}"
            )
        missing_locales = EXPECTED_REGISTERED_RESW_LOCALES - registered_locales
        if missing_locales:
            problems.append(f"manifest: expected PRIResource locales missing: {sorted(missing_locales)}")

    # 11. Absence of stray CMake / props / targets / nuget manifests under winui/.
    stray_names = {"cmakelists.txt", "directory.build.props", "directory.build.targets", "nuget.config"}
    for path in winui_dir.rglob("*"):
        if not path.is_file() or path == nuget_props_path:
            continue
        lname = path.name.lower()
        if lname in stray_names or lname.endswith((".props", ".targets")):
            problems.append(f"manifest: stray build manifest found under winui/: {path.relative_to(root)}")

    return problems, f"manifests clean ({len(vcxproj_non_macro)} items, {len(defined_filters)} filters)"


def is_non_exempt_english_literal(text: str) -> bool:
    """Return True if a UI string literal is non-exempt English prose."""
    trimmed = text.strip()
    if not trimmed:
        return False
    if trimmed in EXEMPT_EXACT_TOKENS:
        return False
    # Non-alphabetic literals (numbers, punctuation, emoji, etc.) are exempt.
    return any("A" <= ch <= "Z" or "a" <= ch <= "z" for ch in trimmed)


def _extract_balanced_call_args(code: str, open_paren_idx: int) -> str:
    """Return the substring inside (...) starting at open_paren_idx."""
    depth = 0
    i = open_paren_idx
    n = len(code)
    while i < n:
        c = code[i]
        if c == '"' or c == "'":
            quote = c
            i += 1
            while i < n:
                ch = code[i]
                if ch == "\\" and i + 1 < n:
                    i += 2
                    continue
                i += 1
                if ch == quote:
                    break
            continue
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return code[open_paren_idx + 1 : i]
        i += 1
    return code[open_paren_idx + 1 :]


def _parse_resw(path: Path) -> tuple[dict[str, str], list[str]]:
    """Parse a .resw XML file into {name: value} and return any duplicate/parse problems."""
    problems: list[str] = []
    entries: dict[str, str] = {}
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError) as exc:
        return entries, [f"localization: cannot parse {path}: {exc}"]

    for elem in root.findall("data"):
        key = elem.attrib.get("name", "")
        val_elem = elem.find("value")
        val = val_elem.text if (val_elem is not None and val_elem.text is not None) else ""
        if key in entries:
            problems.append(f"localization: duplicate key {key!r} in {path.name}")
        entries[key] = val
    return entries, problems


def check_localization(root: Path) -> tuple[list[str], str]:
    """Run WinUI localization coverage scan (>= 95%) and .resw catalog checks (mirror cycle 458)."""
    problems: list[str] = []
    winui_dir = root / "winui"
    project_dir = winui_dir / "LinkpointWinUI"
    strings_dir = winui_dir / "Strings"
    manifest_path = winui_dir / "app-shell-catalog-manifest.json"

    # 1. Validate app-shell-catalog-manifest.json counts and plural pairs.
    plural_keys: list[str] = []
    if not manifest_path.is_file():
        problems.append(f"localization: missing {manifest_path.relative_to(root)}")
    else:
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            problems.append(f"localization: invalid JSON in app-shell-catalog-manifest.json ({exc})")
            manifest = None
        if isinstance(manifest, dict):
            entries = manifest.get("entries", [])
            strings_entries = [e for e in entries if e.get("kind") == "string"]
            plurals_entries = [e for e in entries if e.get("kind") == "plurals"]
            if len(strings_entries) != EXPECTED_MANIFEST_STRINGS:
                problems.append(
                    f"localization: app-shell-catalog-manifest.json has {len(strings_entries)} strings, "
                    f"expected {EXPECTED_MANIFEST_STRINGS}"
                )
            if len(plurals_entries) != EXPECTED_MANIFEST_PLURALS:
                problems.append(
                    f"localization: app-shell-catalog-manifest.json has {len(plurals_entries)} plurals, "
                    f"expected {EXPECTED_MANIFEST_PLURALS}"
                )
            for p in plurals_entries:
                key = p.get("key", "")
                variants = p.get("variants", {})
                if set(variants.keys()) != {"one", "other"}:
                    problems.append(
                        f"localization: plural {key!r} in manifest has variants {sorted(variants)}, "
                        f"expected ['one', 'other']"
                    )
                if key:
                    plural_keys.append(key)

    # 2. Validate .resw counts, plural pairs, and absence of unconverted %N$ specifiers.
    resw_by_lang: dict[str, dict[str, str]] = {}
    for lang in ("en", "fr", "ja"):
        expected_count = EXPECTED_RESW_COUNT
        resw_path = strings_dir / lang / "Resources.resw"
        if not resw_path.is_file():
            problems.append(f"localization: missing {resw_path.relative_to(root)}")
            continue
        data, parse_errs = _parse_resw(resw_path)
        problems.extend(parse_errs)
        resw_by_lang[lang] = data
        if len(data) != expected_count:
            problems.append(
                f"localization: Strings/{lang}/Resources.resw has {len(data)} entries, expected {expected_count}"
            )
        for key, value in sorted(data.items()):
            if ANDROID_FMT_RE.search(value):
                problems.append(
                    f"localization: Strings/{lang}/Resources.resw key {key!r} contains "
                    f"unconverted Android format specifier (%N$): {value!r}"
                )

    en_catalog = resw_by_lang.get("en", {})
    if "fr" in resw_by_lang and "ja" in resw_by_lang:
        if set(resw_by_lang["fr"]) != set(resw_by_lang["ja"]):
            problems.append("localization: fr and ja Resources.resw key sets diverge")
        if en_catalog and set(resw_by_lang["fr"]) != set(en_catalog):
            missing_in_fr = set(en_catalog) - set(resw_by_lang["fr"])
            extra_in_fr = set(resw_by_lang["fr"]) - set(en_catalog)
            problems.append(
                f"localization: fr/ja Resources.resw key sets diverge from en "
                f"(missing={len(missing_in_fr)}, extra={len(extra_in_fr)})"
            )

    for pkey in plural_keys:
        for suffix in ("one", "other"):
            full_key = f"{pkey}.{suffix}"
            for lang in ("en", "fr", "ja"):
                lang_catalog = resw_by_lang.get(lang, {})
                if lang_catalog and full_key not in lang_catalog:
                    problems.append(
                        f"localization: missing plural variant {full_key!r} in Strings/{lang}/Resources.resw"
                    )

    # 3. Scan WinUI XAML and C++ UI files for localized call sites vs hardcoded literals.
    localized_calls = 0
    hardcoded_literals: list[tuple[str, str]] = []

    xaml_files = sorted(project_dir.glob("*.xaml")) if project_dir.is_dir() else []
    cpp_ui_files = sorted(project_dir.glob("*.xaml.cpp")) if project_dir.is_dir() else []

    for xaml_path in xaml_files:
        try:
            xaml_root = ET.parse(xaml_path).getroot()
        except (OSError, ET.ParseError) as exc:
            problems.append(f"localization: cannot parse {xaml_path.name}: {exc}")
            continue
        for elem in xaml_root.iter():
            uid = elem.attrib.get(f"{{{XAML_X_NS}}}Uid")
            if uid:
                localized_calls += 1
                if en_catalog and not any(k.startswith(f"{uid}.") for k in en_catalog):
                    problems.append(
                        f"localization: {xaml_path.name} x:Uid={uid!r} has no '{uid}.*' key "
                        f"in Strings/en/Resources.resw"
                    )
            for attr_name, attr_val in elem.attrib.items():
                local_attr = _local_tag(attr_name)
                if local_attr not in XAML_UI_TEXT_ATTRS:
                    continue
                val = attr_val.strip()
                if not val or (val.startswith("{") and val.endswith("}")):
                    continue
                if is_non_exempt_english_literal(val):
                    hardcoded_literals.append((f"{xaml_path.name}:{local_attr}", val))

    for cpp_path in cpp_ui_files:
        try:
            code = strip_cpp_comments(cpp_path.read_text(encoding="utf-8"))
        except OSError as exc:
            problems.append(f"localization: cannot read {cpp_path.name}: {exc}")
            continue
        for match in LOAD_LOCALIZED_RE.finditer(code):
            key = match.group(1)
            localized_calls += 1
            if en_catalog and key not in en_catalog:
                problems.append(
                    f"localization: {cpp_path.name} LoadLocalizedString key {key!r} "
                    f"not found in Strings/en/Resources.resw"
                )
        for match in CPP_UI_CALL_RE.finditer(code):
            open_idx = match.end() - 1
            arg_expr = _extract_balanced_call_args(code, open_idx)
            # Strip LoadLocalizedString(...) calls inside the UI setter so resource keys aren't
            # mistaken for hardcoded UI text.
            stripped_expr = LOAD_LOCALIZED_RE.sub("", arg_expr)
            for lit_match in WIDE_LITERAL_RE.finditer(stripped_expr):
                lit = lit_match.group(1)
                if is_non_exempt_english_literal(lit):
                    hardcoded_literals.append((cpp_path.name, lit))

    total_sites = localized_calls + len(hardcoded_literals)
    if total_sites == 0:
        problems.append("localization: no localized call sites or UI literals found in WinUI shell")
        coverage = 0.0
    else:
        coverage = localized_calls / total_sites
        if coverage < MIN_LOCALIZATION_COVERAGE:
            problems.append(
                f"localization: WinUI coverage is {coverage * 100:.1f}% "
                f"({localized_calls}/{total_sites}), below {MIN_LOCALIZATION_COVERAGE * 100:.0f}% floor"
            )
            for loc, literal in hardcoded_literals:
                problems.append(f"localization: unlocalized UI literal in {loc}: {literal!r}")

    return (
        problems,
        f"localization {coverage * 100:.1f}% ({localized_calls}/{total_sites}, en={len(en_catalog)})",
    )


def run_verification(root: Path, checks: set[str]) -> tuple[list[str], list[str]]:
    """Run selected verification suites and return (problems, summaries)."""
    problems: list[str] = []
    summaries: list[str] = []

    if "policy" in checks:
        p_errs, p_summary = check_policy_headers(root)
        problems.extend(p_errs)
        if p_summary:
            summaries.append(p_summary)

    if "manifest" in checks:
        m_errs, m_summary = check_manifests(root)
        problems.extend(m_errs)
        if m_summary:
            summaries.append(m_summary)

    if "localization" in checks:
        l_errs, l_summary = check_localization(root)
        problems.extend(l_errs)
        if l_summary:
            summaries.append(l_summary)

    return problems, summaries


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify WinUI C++20 policy self-tests, manifests, and localization coverage."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=DEFAULT_ROOT,
        help="Path to the linkpoint-pc repository root (default: auto-detected).",
    )
    parser.add_argument(
        "--checks",
        default="policy,manifest,localization",
        help="Comma-separated subset of checks to run: policy,manifest,localization",
    )
    args = parser.parse_args(argv)

    valid_checks = {"policy", "manifest", "localization"}
    requested = {c.strip() for c in args.checks.split(",") if c.strip()}
    unknown = requested - valid_checks
    if unknown or not requested:
        print(f"FAIL: invalid --checks value {args.checks!r} (valid: {sorted(valid_checks)})")
        return 1

    problems, summaries = run_verification(args.root.resolve(), requested)
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    print(f"OK: {'; '.join(summaries)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
