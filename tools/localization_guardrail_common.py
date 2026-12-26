"""Shared helpers for localization coverage guardrails.

Provides canonical exempt-token loading from tools/localization-exempt-tokens.json
and C-style comment stripping shared by tools/check-swing-localization-coverage.py
and winui/verify_winui.py.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_TOKENS_PATH = REPO_ROOT / "tools" / "localization-exempt-tokens.json"


def load_localization_token_policy(config_path: Path | None = None) -> dict[str, Any]:
    """Load and return the raw canonical localization exemption policy JSON."""
    path = config_path if config_path is not None else DEFAULT_TOKENS_PATH
    data: dict[str, Any] = json.loads(path.read_text(encoding="utf-8"))
    return data


def _load_token_group(
    group_key: str,
    surface: str | None = None,
    *,
    config_path: Path | None = None,
) -> frozenset[str]:
    policy = load_localization_token_policy(config_path=config_path)
    base_items = policy["base"][group_key]
    tokens = set(base_items)
    if surface is None or surface == "base":
        return frozenset(tokens)

    surfaces = policy.get("surfaces", {})
    if surface not in surfaces:
        known = ", ".join(sorted(surfaces))
        raise ValueError(f"Unknown localization surface {surface!r} (expected 'base' or one of: {known})")
    tokens.update(surfaces[surface].get(group_key, ()))
    return frozenset(tokens)


def load_exempt_tokens(
    surface: str | None = None,
    *,
    config_path: Path | None = None,
) -> frozenset[str]:
    """Return exact exempt localization tokens for the requested surface."""
    return _load_token_group("exact_tokens", surface=surface, config_path=config_path)


def load_exempt_units(
    surface: str | None = None,
    *,
    config_path: Path | None = None,
) -> frozenset[str]:
    """Return exempt interpolation unit tokens for the requested surface."""
    return _load_token_group("units", surface=surface, config_path=config_path)


def strip_c_style_comments(source: str, *, track_single_quotes: bool = False) -> str:
    """Remove // line comments and /* ... */ block comments while preserving literals.

    Preserves newlines inside block comments so downstream line numbers remain intact.
    When ``track_single_quotes`` is True, single-quoted character literals are skipped
    just like double-quoted string literals (needed for C++ sources).
    """
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        c = source[i]
        if c == '"' or (track_single_quotes and c == "'"):
            quote = c
            out.append(c)
            i += 1
            while i < n:
                ch = source[i]
                out.append(ch)
                if ch == "\\" and i + 1 < n:
                    out.append(source[i + 1])
                    i += 2
                    continue
                i += 1
                if ch == quote:
                    break
            continue
        if c == "/" and i + 1 < n and source[i + 1] == "/":
            i += 2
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
