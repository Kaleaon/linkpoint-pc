#!/usr/bin/env python3
"""Scan Kotlin Swing UI files for localization coverage (>= 95% threshold).

Mirrors the coverage formula and technical-token exemption rules from
winui/LinkpointWinUI/LocalizationCatalogPolicy.h (Android PR #115 guardrail).

Usage:
  python3 tools/check-swing-localization-coverage.py [--min-coverage 0.95] [--verbose]
"""

import argparse
import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
PC_SRC_DIR = REPO_ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc"

EXEMPT_EXACT_TOKENS = {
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
    "360°",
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
    "Linkpoint",
    "OpenGL",
    "WebRTC",
    "SL",
    "OK",
    "UTC",
    "FOV",
    "DOF",
    "HDR",
    "HSV",
}

EXEMPT_UNITS = {
    "m",
    "s",
    "ms",
    "px",
    "dp",
    "KB",
    "MB",
    "GB",
    "FPS",
    "Hz",
    "dB",
    "x",
    "X",
    "Y",
    "Z",
    "L",
    "deg",
}

LOCALIZED_CALL_RE = re.compile(
    r"\b(?:PcStrings\.(?:base|shell|plural|desktop|desktopFmt|resolve)|StringsTable\.text)\s*\("
)

# Match Swing widget constructors/methods taking a direct Kotlin string literal.
WIDGET_LITERAL_RE = re.compile(
    r"""(?:\b(?:JLabel|JButton|JCheckBox|JRadioButton|JToggleButton|JMenu|JMenuItem|JCheckBoxMenuItem|JRadioButtonMenuItem|TitledBorder|createTitledBorder|addTab|setTitle|setText|setToolTipText)\s*\(\s*"((?:\\.|[^"\\])*)"|\b(?:toolTipText)\s*=\s*"((?:\\.|[^"\\])*)")"""
)

INTERP_RE = re.compile(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*")
WORD_RE = re.compile(r"[A-Za-z]+")


def strip_comments(source: str) -> str:
    # Remove /* ... */ block comments and // line comments (outside strings).
    out = []
    i = 0
    n = len(source)
    in_str = False
    while i < n:
        c = source[i]
        if in_str:
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(source[i + 1])
                i += 2
                continue
            if c == '"':
                in_str = False
            i += 1
            continue
        if c == '"':
            in_str = True
            out.append(c)
            i += 1
            continue
        if c == "/" and i + 1 < n and source[i + 1] == "/":
            while i < n and source[i] != "\n":
                i += 1
            continue
        if c == "/" and i + 1 < n and source[i + 1] == "*":
            i += 2
            while i + 1 < n and not (source[i] == "*" and source[i + 1] == "/"):
                if source[i] == "\n":
                    out.append("\n")
                i += 1
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def is_non_exempt_english_literal(raw_literal: str) -> bool:
    has_interp = bool(INTERP_RE.search(raw_literal))
    literal_only = INTERP_RE.sub(" ", raw_literal).strip()
    if not literal_only:
        return False
    if literal_only in EXEMPT_EXACT_TOKENS:
        return False
    words = WORD_RE.findall(literal_only)
    if not words:
        return False
    return not (has_interp and all(w in EXEMPT_UNITS for w in words))


def scan_directory(src_dir: Path, verbose: bool = False):
    swing_files = 0
    total_localized = 0
    total_hardcoded = 0
    per_file = []
    for path in sorted(src_dir.rglob("*.kt")):
        if path.name in ("SelfTest.kt", "PcStrings.kt", "PcShellStringsBundle.kt", "PcDesktopStrings.kt"):
            continue
        raw = path.read_text(encoding="utf-8")
        if "javax.swing" not in raw:
            continue
        swing_files += 1
        cleaned = strip_comments(raw)
        loc_count = len(LOCALIZED_CALL_RE.findall(cleaned))
        hardcoded = []
        for m in WIDGET_LITERAL_RE.finditer(cleaned):
            lit = m.group(1) if m.group(1) is not None else m.group(2)
            if is_non_exempt_english_literal(lit):
                hardcoded.append(lit)
        total_localized += loc_count
        total_hardcoded += len(hardcoded)
        if hardcoded or verbose:
            per_file.append((len(hardcoded), loc_count, path.relative_to(REPO_ROOT), hardcoded))
    total = total_localized + total_hardcoded
    coverage = (total_localized / total) if total > 0 else 0.0
    return swing_files, total_localized, total_hardcoded, coverage, per_file


def main(argv) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--min-coverage", type=float, default=0.95)
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args(argv)

    swing_files, loc, hard, cov, per_file = scan_directory(PC_SRC_DIR, verbose=args.verbose)
    print(
        f"Swing localization coverage: {cov * 100:.2f}% "
        f"({loc} localized / {loc + hard} total across {swing_files} Swing files; "
        f"{hard} hardcoded non-exempt)"
    )
    if args.verbose or cov < args.min_coverage:
        for h_cnt, l_cnt, rel, samples in sorted(per_file, reverse=True):
            if h_cnt > 0 or args.verbose:
                print(f"  {rel}: localized={l_cnt}, hardcoded={h_cnt}" + (f" (e.g. {samples[:3]})" if samples else ""))
    if swing_files < 20:
        print(f"FAIL: expected at least 20 Swing UI files, found {swing_files}", file=sys.stderr)
        return 1
    if cov < args.min_coverage:
        print(
            f"FAIL: Swing localization coverage {cov * 100:.2f}% is below required {args.min_coverage * 100:.1f}%",
            file=sys.stderr,
        )
        return 1
    print(f"COVERAGE CHECK OK (>= {args.min_coverage * 100:.1f}%)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
