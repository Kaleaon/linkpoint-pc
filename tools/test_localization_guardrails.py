#!/usr/bin/env python3
"""Unit tests for localization_guardrail_common.py and cross-language token parity."""

from __future__ import annotations

import importlib.util
import re
import sys
import unittest
from pathlib import Path
from types import ModuleType

REPO_ROOT = Path(__file__).resolve().parent.parent
COMMON_PATH = REPO_ROOT / "tools" / "localization_guardrail_common.py"
CPP_POLICY_PATH = REPO_ROOT / "winui" / "LinkpointWinUI" / "LocalizationCatalogPolicy.h"
KOTLIN_SELFTEST_PATH = REPO_ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc" / "SelfTest.kt"

STRING_LITERAL_RE = re.compile(r'"((?:\\.|[^"\\])*)"')


def _load_common() -> ModuleType:
    spec = importlib.util.spec_from_file_location("localization_guardrail_common", COMMON_PATH)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load {COMMON_PATH}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


COMMON = _load_common()

_SIMPLE_ESCAPES = {
    "n": b"\n",
    "r": b"\r",
    "t": b"\t",
    "\\": b"\\",
    '"': b'"',
    "'": b"'",
    "$": b"$",
}


def decode_c_string_literal(raw: str) -> str:
    """Decode C++/Kotlin string literal escape sequences (including UTF-8 \\xNN bytes)."""
    buf = bytearray()
    i = 0
    n = len(raw)
    while i < n:
        ch = raw[i]
        if ch == "\\" and i + 1 < n:
            nxt = raw[i + 1]
            if nxt == "x" and i + 3 < n:
                buf.append(int(raw[i + 2 : i + 4], 16))
                i += 4
                continue
            if nxt == "u" and i + 5 < n:
                buf.extend(chr(int(raw[i + 2 : i + 6], 16)).encode("utf-8"))
                i += 6
                continue
            if nxt in _SIMPLE_ESCAPES:
                buf.extend(_SIMPLE_ESCAPES[nxt])
                i += 2
                continue
        buf.extend(ch.encode("utf-8"))
        i += 1
    return buf.decode("utf-8")


def extract_cpp_string_set(source: str, function_name: str) -> set[str]:
    """Extract string literals from a C++ std::set<std::string> factory function."""
    pattern = re.compile(
        rf"{re.escape(function_name)}\s*\(\s*\)\s*\{{.*?static\s+const\s+std::set<std::string>\s+\w+\s*=\s*\{{(.*?)\}};",
        re.DOTALL,
    )
    match = pattern.search(source)
    if match is None:
        raise AssertionError(f"Could not locate {function_name}() string set in C++ policy source")
    body = COMMON.strip_c_style_comments(match.group(1), track_single_quotes=True)
    return {decode_c_string_literal(m.group(1)) for m in STRING_LITERAL_RE.finditer(body)}


def extract_kotlin_string_set(source: str, val_name: str) -> set[str]:
    """Extract string literals from a Kotlin `val <name> = setOf(...)` declaration."""
    pattern = re.compile(rf"\bval\s+{re.escape(val_name)}\s*=\s*setOf\s*\((.*?)\)", re.DOTALL)
    match = pattern.search(source)
    if match is None:
        raise AssertionError(f"Could not locate `val {val_name} = setOf(...)` in Kotlin source")
    body = COMMON.strip_c_style_comments(match.group(1), track_single_quotes=False)
    return {decode_c_string_literal(m.group(1)) for m in STRING_LITERAL_RE.finditer(body)}


def format_token_diff(label: str, expected: frozenset[str], actual: set[str]) -> str:
    """Return a clear, sorted diff message when token sets diverge."""
    missing = sorted(expected - actual)
    extra = sorted(actual - expected)
    lines = [f"{label} is out of sync with tools/localization-exempt-tokens.json:"]
    if missing:
        lines.append(f"  missing from {label} ({len(missing)}): {missing}")
    if extra:
        lines.append(f"  unexpected in {label} ({len(extra)}): {extra}")
    return "\n".join(lines)


class CommentStripperTests(unittest.TestCase):
    def test_strips_line_and_block_comments_preserving_newlines(self) -> None:
        source = 'val a = "ok" // line comment\n/* block\ncomment */\nval b = 1\n'
        stripped = COMMON.strip_c_style_comments(source)
        self.assertEqual(stripped, 'val a = "ok" \n\n\nval b = 1\n')

    def test_preserves_comment_markers_inside_double_quoted_strings(self) -> None:
        source = r'const char* url = "https://example.com /* not a comment */ \"// still string\""; // real comment'
        stripped = COMMON.strip_c_style_comments(source, track_single_quotes=True)
        self.assertEqual(
            stripped,
            r'const char* url = "https://example.com /* not a comment */ \"// still string\""; ',
        )

    def test_single_quote_tracking_flag(self) -> None:
        cpp_src = "char q = '\"'; // trailing comment\nchar s = '/'; /* block */\n"
        self.assertEqual(
            COMMON.strip_c_style_comments(cpp_src, track_single_quotes=True),
            "char q = '\"'; \nchar s = '/'; \n",
        )
        # With track_single_quotes=False (Kotlin mode), single quotes are not treated as string delimiters.
        kotlin_src = "val text = a'b // trailing comment\n"
        self.assertEqual(
            COMMON.strip_c_style_comments(kotlin_src, track_single_quotes=False),
            "val text = a'b \n",
        )

    def test_escaped_backslash_before_closing_quote(self) -> None:
        source = r'val p = "C:\\" // comment after escaped backslash'
        self.assertEqual(COMMON.strip_c_style_comments(source), r'val p = "C:\\" ')

    def test_unterminated_block_comment_does_not_crash(self) -> None:
        source = "int x = 1; /* unterminated\ncomment"
        self.assertEqual(COMMON.strip_c_style_comments(source, track_single_quotes=True), "int x = 1; \n")


class CanonicalPolicyTests(unittest.TestCase):
    def test_canonical_json_has_no_duplicates_or_redundant_surface_overlap(self) -> None:
        policy = COMMON.load_localization_token_policy()
        base_tokens = policy["base"]["exact_tokens"]
        base_units = policy["base"]["units"]
        self.assertEqual(len(base_tokens), len(set(base_tokens)), "Duplicate entries in base.exact_tokens")
        self.assertEqual(len(base_units), len(set(base_units)), "Duplicate entries in base.units")

        base_token_set = set(base_tokens)
        base_unit_set = set(base_units)
        for surface_name, surface_cfg in policy["surfaces"].items():
            surf_tokens = surface_cfg["exact_tokens"]
            surf_units = surface_cfg["units"]
            self.assertEqual(
                len(surf_tokens),
                len(set(surf_tokens)),
                f"Duplicate entries in surfaces.{surface_name}.exact_tokens",
            )
            self.assertEqual(
                len(surf_units),
                len(set(surf_units)),
                f"Duplicate entries in surfaces.{surface_name}.units",
            )
            self.assertEqual(
                base_token_set & set(surf_tokens),
                set(),
                f"surfaces.{surface_name}.exact_tokens repeats base tokens",
            )
            self.assertEqual(
                base_unit_set & set(surf_units),
                set(),
                f"surfaces.{surface_name}.units repeats base units",
            )

    def test_surface_token_counts_and_unknown_surface_error(self) -> None:
        self.assertEqual(len(COMMON.load_exempt_tokens("base")), 79)
        self.assertEqual(len(COMMON.load_exempt_units("base")), 16)
        self.assertEqual(len(COMMON.load_exempt_tokens("winui")), 80)
        self.assertEqual(len(COMMON.load_exempt_units("winui")), 16)
        self.assertEqual(len(COMMON.load_exempt_tokens("swing")), 89)
        self.assertEqual(len(COMMON.load_exempt_units("swing")), 17)
        with self.assertRaises(ValueError):
            COMMON.load_exempt_tokens("unknown-surface")


class CrossLanguageParityTests(unittest.TestCase):
    def _assert_token_parity(self, label: str, expected: frozenset[str], actual: set[str]) -> None:
        if expected != actual:
            self.fail(format_token_diff(label, expected, actual))

    def test_cpp_localization_catalog_policy_matches_canonical_base(self) -> None:
        cpp_source = CPP_POLICY_PATH.read_text(encoding="utf-8")
        cpp_tokens = extract_cpp_string_set(cpp_source, "exemptExactTokens")
        cpp_units = extract_cpp_string_set(cpp_source, "exemptUnits")
        self._assert_token_parity(
            "LocalizationCatalogPolicy.h::exemptExactTokens()",
            COMMON.load_exempt_tokens("base"),
            cpp_tokens,
        )
        self._assert_token_parity(
            "LocalizationCatalogPolicy.h::exemptUnits()",
            COMMON.load_exempt_units("base"),
            cpp_units,
        )

    def test_kotlin_selftest_matches_canonical_swing_surface(self) -> None:
        kt_source = KOTLIN_SELFTEST_PATH.read_text(encoding="utf-8")
        kt_tokens = extract_kotlin_string_set(kt_source, "exemptTokens")
        kt_units = extract_kotlin_string_set(kt_source, "exemptUnits")
        self._assert_token_parity(
            "SelfTest.kt::exemptTokens",
            COMMON.load_exempt_tokens("swing"),
            kt_tokens,
        )
        self._assert_token_parity(
            "SelfTest.kt::exemptUnits",
            COMMON.load_exempt_units("swing"),
            kt_units,
        )

    def test_parity_failure_reports_clear_diff_for_cpp_drift(self) -> None:
        cpp_source = CPP_POLICY_PATH.read_text(encoding="utf-8")
        mutated = cpp_source.replace('"Select",', '"Select",\n        "DriftedCppToken",', 1)
        mutated = mutated.replace('"FPS",\n', "", 1)
        cpp_tokens = extract_cpp_string_set(mutated, "exemptExactTokens")
        with self.assertRaises(AssertionError) as ctx:
            self._assert_token_parity(
                "LocalizationCatalogPolicy.h::exemptExactTokens()",
                COMMON.load_exempt_tokens("base"),
                cpp_tokens,
            )
        msg = str(ctx.exception)
        self.assertIn("missing from LocalizationCatalogPolicy.h::exemptExactTokens()", msg)
        self.assertIn("FPS", msg)
        self.assertIn("unexpected in LocalizationCatalogPolicy.h::exemptExactTokens()", msg)
        self.assertIn("DriftedCppToken", msg)

    def test_parity_failure_reports_clear_diff_for_kotlin_drift(self) -> None:
        kt_source = KOTLIN_SELFTEST_PATH.read_text(encoding="utf-8")
        mutated = kt_source.replace('"HSV",', '"HSV", "DriftedKotlinToken",', 1)
        mutated = mutated.replace('"deg")', ")", 1)
        kt_tokens = extract_kotlin_string_set(mutated, "exemptTokens")
        kt_units = extract_kotlin_string_set(mutated, "exemptUnits")
        with self.assertRaises(AssertionError) as tok_ctx:
            self._assert_token_parity(
                "SelfTest.kt::exemptTokens",
                COMMON.load_exempt_tokens("swing"),
                kt_tokens,
            )
        self.assertIn("DriftedKotlinToken", str(tok_ctx.exception))
        with self.assertRaises(AssertionError) as unit_ctx:
            self._assert_token_parity(
                "SelfTest.kt::exemptUnits",
                COMMON.load_exempt_units("swing"),
                kt_units,
            )
        self.assertIn("deg", str(unit_ctx.exception))


if __name__ == "__main__":
    unittest.main()
