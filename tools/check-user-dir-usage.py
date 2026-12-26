#!/usr/bin/env python3
"""Static guardrail blocking direct System.getProperty("user.dir") reads in Kotlin.

Scans all non-test Kotlin source files under `app/src/main/kotlin/` and fails
with exit code 1 if any file other than `AppDataPaths.kt` calls
`System.getProperty("user.dir")`.

Direct `user.dir` reads break non-wrapper launches (shortcuts, terminals,
`javaw`, URI handlers) from arbitrary working directories. Callers must use
`AppDataPaths.dataDir()` for persistent user state or `AppDataPaths.installDir()`
for application binaries, bundled plugins, and updater/rollback paths.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SRC_DIR = ROOT / "app" / "src" / "main" / "kotlin"
ALLOWED_FILES = {"AppDataPaths.kt"}
EXCLUDED_TEST_FILES = {"SelfTest.kt"}

# Match string/char literals and comments so comments are stripped without
# altering string literals or line numbers.
_LEXER_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*',
)

_USER_DIR_CALL_RE = re.compile(
    r'\bSystem\s*\.\s*getProperty\s*\(\s*"user\.dir"',
)


def strip_kotlin_comments(src: str) -> str:
    """Strip line and block comments while preserving string literals and newlines."""

    def _replace(match: re.Match[str]) -> str:
        token = match.group(0)
        if token.startswith(("//", "/*")):
            return "".join("\n" if ch == "\n" else " " for ch in token)
        return token

    return _LEXER_RE.sub(_replace, src)


def is_excluded_test_file(path: Path) -> bool:
    return path.name in EXCLUDED_TEST_FILES or path.name.endswith("Test.kt")


def find_violations(src_dir: Path) -> tuple[int, list[tuple[Path, int, str]]]:
    checked = 0
    violations: list[tuple[Path, int, str]] = []
    for path in sorted(src_dir.rglob("*.kt")):
        if is_excluded_test_file(path):
            continue
        checked += 1
        if path.name in ALLOWED_FILES:
            continue
        raw = path.read_text(encoding="utf-8")
        cleaned = strip_kotlin_comments(raw)
        lines = raw.splitlines()
        for match in _USER_DIR_CALL_RE.finditer(cleaned):
            line_no = cleaned.count("\n", 0, match.start()) + 1
            snippet = lines[line_no - 1].strip() if 0 < line_no <= len(lines) else ""
            violations.append((path, line_no, snippet))
    return checked, violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description='Block direct System.getProperty("user.dir") calls in non-test Kotlin sources.',
    )
    parser.add_argument(
        "--src-dir",
        type=Path,
        default=DEFAULT_SRC_DIR,
        help="Root Kotlin source directory to scan (default: app/src/main/kotlin).",
    )
    args = parser.parse_args(argv)
    src_dir = args.src_dir.resolve()
    if not src_dir.is_dir():
        print(f"ERROR: Kotlin source directory not found: {src_dir}", file=sys.stderr)
        return 2

    checked, violations = find_violations(src_dir)
    if violations:
        print(
            'ERROR: Disallowed direct System.getProperty("user.dir") call(s) found '
            "(use AppDataPaths.dataDir() or AppDataPaths.installDir() instead):",
            file=sys.stderr,
        )
        for path, line_no, snippet in violations:
            try:
                rel = path.relative_to(ROOT)
            except ValueError:
                rel = path
            print(f"  {rel}:{line_no}: {snippet}", file=sys.stderr)
        return 1

    print(
        f'OK: 0 disallowed System.getProperty("user.dir") calls across {checked} '
        f"non-test Kotlin file(s) (allowed: {', '.join(sorted(ALLOWED_FILES))}).",
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
