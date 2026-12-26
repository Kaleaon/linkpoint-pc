#!/usr/bin/env python3
"""Scan Kotlin Swing UI files for localization coverage (>= 95% threshold).

Mirrors the coverage formula and technical-token exemption rules from
winui/LinkpointWinUI/LocalizationCatalogPolicy.h (Android PR #115 guardrail).

Usage:
  python3 tools/check-swing-localization-coverage.py [--min-coverage 0.95] [--verbose]
"""

import argparse
import importlib.util
import re
import sys
from pathlib import Path
from types import ModuleType

REPO_ROOT = Path(__file__).resolve().parents[1]
PC_SRC_DIR = REPO_ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc"


def _load_guardrail_common() -> ModuleType:
    module_path = REPO_ROOT / "tools" / "localization_guardrail_common.py"
    spec = importlib.util.spec_from_file_location("localization_guardrail_common", module_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load shared localization helper from {module_path}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


_GUARDRAIL_COMMON = _load_guardrail_common()
EXEMPT_EXACT_TOKENS = _GUARDRAIL_COMMON.load_exempt_tokens("swing")
EXEMPT_UNITS = _GUARDRAIL_COMMON.load_exempt_units("swing")
strip_c_style_comments = _GUARDRAIL_COMMON.strip_c_style_comments

LOCALIZED_CALL_RE = re.compile(
    r"\b(?:PcStrings\.(?:base|shell|plural|desktop|desktopFmt|resolve)|StringsTable\.text)\s*\("
)

# Match Swing widget constructors/methods taking a direct Kotlin string literal.
WIDGET_LITERAL_RE = re.compile(
    r"""(?:\b(?:JLabel|JButton|JCheckBox|JRadioButton|JToggleButton|JMenu|JMenuItem|JCheckBoxMenuItem|JRadioButtonMenuItem|TitledBorder|createTitledBorder|addTab|setTitle|setText|setToolTipText)\s*\(\s*"((?:\\.|[^"\\])*)"|\b(?:toolTipText)\s*=\s*"((?:\\.|[^"\\])*)")"""
)

INTERP_RE = re.compile(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*")
WORD_RE = re.compile(r"[A-Za-z]+")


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
        cleaned = strip_c_style_comments(raw, track_single_quotes=False)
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
