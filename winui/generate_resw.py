#!/usr/bin/env python3
r"""Generate the WinUI 3 .resw catalogues from the U-63 core inventory.

Reads linkpoint-base (default: the sibling base-seed checkout):
  - src/commonMain/kotlin/app/linkpoint/core/i18n/StringKeys.kt
    (`const val NAME = "dotted.key"` + `StringKey(NAME, "en text")`)
  - src/commonMain/kotlin/app/linkpoint/core/i18n/StringsTable.kt
    (the FR and JA maps: `StringKeys.NAME to "text"`)

Writes one Resources.resw per catalogue code under
winui/Strings/<lang>/Resources.resw (en/fr/ja in this chunk).

Rules (mirror cycle 24, U-63):
  - GENERATED, never hand-edited. Edit the core inventory and
    regenerate; the header names the source files.
  - fr/ja are consumed VERBATIM from the core StringsTable — this
    script never translates, never "fixes" text. A missing
    translation is a hard failure, not a silent fallback to en
    (the core asserts missing() is empty in this chunk; a gap must
    be visible, not papered over).
  - `{name}` placeholders pass through untouched.
  - Kotlin escapes are decoded (`\"` `\\` `\$` `\n` `\t` `\uXXXX`;
    `\${amount}` decodes to the literal `${amount}`), then values
    are XML-escaped for the .resw.
  - `--check-only` re-parses the written .resw files and verifies
    every value against the core maps (round-trip), the key sets
    are identical across languages, and each file holds exactly
    StringKeys.COUNT entries. It writes nothing.

Usage:
  python3 winui/generate_resw.py [--base-seed PATH] [--check-only]
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from xml.sax.saxutils import escape as xml_escape

PC_SEED = Path(__file__).resolve().parents[1]
DEFAULT_BASE_SEED = PC_SEED.parents[0] / "base-seed"
OUT_DIR = PC_SEED / "winui" / "Strings"
LANGUAGES = ("en", "fr", "ja")

# A Kotlin double-quoted literal, with escapes: "(?:\\.|[^"\\])*"
LITERAL = r'"((?:\\.|[^"\\])*)"'
CONST_RE = re.compile(r'^\s*const val ([A-Z][A-Z0-9_]*) = ' + LITERAL + r'\s*$')
ALL_RE = re.compile(r'^\s*StringKey\(([A-Z][A-Z0-9_]*),\s*' + LITERAL + r'\),?\s*$')
MAP_RE = re.compile(r'^\s*StringKeys\.([A-Z][A-Z0-9_]*) to ' + LITERAL + r',?\s*$')
MAP_START_RE = re.compile(r'^\s*private val (FR|JA): Map<String, String> = mapOf\(')


def decode_kotlin_literal(body: str) -> str:
    r"""Decode a Kotlin double-quoted string body (escapes only; no $ interpolation survives — \$ is the escape)."""
    out = []
    i = 0
    while i < len(body):
        c = body[i]
        if c != "\\":
            out.append(c)
            i += 1
            continue
        nxt = body[i + 1] if i + 1 < len(body) else ""
        if nxt == "n":
            out.append("\n")
            i += 2
        elif nxt == "t":
            out.append("\t")
            i += 2
        elif nxt == "r":
            out.append("\r")
            i += 2
        elif nxt == "\\":
            out.append("\\")
            i += 2
        elif nxt == '"':
            out.append('"')
            i += 2
        elif nxt == "$":
            out.append("$")
            i += 2
        elif nxt == "'":
            out.append("'")
            i += 2
        elif nxt == "u" and i + 5 < len(body) + 1 and len(body) >= i + 6:
            out.append(chr(int(body[i + 2:i + 6], 16)))
            i += 6
        else:
            raise ValueError(f"unsupported Kotlin escape in literal: {body[i:i + 6]!r}")
    return "".join(out)


def read_inventory(base_seed: Path):
    keys_path = base_seed / "src/commonMain/kotlin/app/linkpoint/core/i18n/StringKeys.kt"
    table_path = base_seed / "src/commonMain/kotlin/app/linkpoint/core/i18n/StringsTable.kt"
    const_to_key = {}
    en = {}
    for line in keys_path.read_text(encoding="utf-8").splitlines():
        m = CONST_RE.match(line)
        if m:
            const_to_key[m.group(1)] = decode_kotlin_literal(m.group(2))
            continue
        m = ALL_RE.match(line)
        if m:
            en[m.group(1)] = decode_kotlin_literal(m.group(2))
    fr, ja = {}, {}
    current = None
    for line in table_path.read_text(encoding="utf-8").splitlines():
        m = MAP_START_RE.match(line)
        if m:
            current = m.group(1)
            continue
        if line.strip() == ")" and current is not None:
            current = None
            continue
        if current is None:
            continue
        m = MAP_RE.match(line)
        if m:
            (fr if current == "FR" else ja)[m.group(1)] = decode_kotlin_literal(m.group(2))
    # Every ALL entry must resolve to a dotted key and have all three texts.
    missing = [c for c in en if c not in const_to_key]
    if missing:
        raise SystemExit(f"ALL entries with no const val key: {missing[:5]} ({len(missing)} total)")
    for lang, table in (("fr", fr), ("ja", ja)):
        absent = [c for c in en if c not in table]
        if absent:
            raise SystemExit(
                f"{lang} is missing {len(absent)} translations for keys in the core inventory "
                f"(e.g. {absent[:5]}); refusing to generate a partial catalogue — fix the core table first"
            )
        extra = [c for c in table if c not in en]
        if extra:
            raise SystemExit(f"{lang} has {len(extra)} entries with no inventory key (e.g. {extra[:5]})")
    tables = {"en": en, "fr": fr, "ja": ja}
    return const_to_key, tables


def render_resw(lang: str, const_to_key, table, source_note: str) -> str:
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<root>",
        "  <!--",
        "    GENERATED by winui/generate_resw.py from the U-63 core inventory — DO NOT HAND-EDIT.",
        f"    Source: {source_note}",
        "    French and Japanese are consumed verbatim from the core StringsTable (D63.5 first-pass);",
        "    regenerate after the core inventory changes, never edit text here.",
        "  -->",
    ]
    for const in sorted(table, key=lambda c: const_to_key[c]):
        key = const_to_key[const]
        value = table[const]
        lines.append(
            f'  <data name="{xml_escape(key, {chr(34): "&quot;"})}" xml:space="preserve">'
            f"<value>{xml_escape(value)}</value></data>"
        )
    lines.append("</root>")
    return "\n".join(lines) + "\n"


def check_resw(lang: str, const_to_key, table) -> int:
    path = OUT_DIR / lang / "Resources.resw"
    root = ET.parse(path).getroot()
    seen = {}
    for data in root.findall("data"):
        name = data.get("name")
        value_el = data.find("value")
        value = value_el.text if value_el is not None else None
        if name in seen:
            raise SystemExit(f"{lang}: duplicate .resw entry {name!r}")
        seen[name] = value if value is not None else ""
    expected = {const_to_key[c]: table[c] for c in table}
    if set(seen) != set(expected):
        only_resw = sorted(set(seen) - set(expected))[:5]
        only_core = sorted(set(expected) - set(seen))[:5]
        raise SystemExit(f"{lang}: key sets differ — only in .resw {only_resw}, only in core {only_core}")
    mismatched = [k for k in expected if seen[k] != expected[k]]
    if mismatched:
        raise SystemExit(f"{lang}: {len(mismatched)} values differ from the core (e.g. {mismatched[:5]})")
    empties = [k for k, v in seen.items() if v == ""]
    if empties:
        raise SystemExit(f"{lang}: {len(empties)} empty values (e.g. {empties[:5]})")
    return len(seen)


def main(argv) -> int:
    base_seed = DEFAULT_BASE_SEED
    check_only = False
    i = 0
    while i < len(argv):
        if argv[i] == "--base-seed":
            i += 1
            base_seed = Path(argv[i])
        elif argv[i] == "--check-only":
            check_only = True
        else:
            raise SystemExit(f"unknown argument: {argv[i]}")
        i += 1
    const_to_key, tables = read_inventory(base_seed)
    count = len(tables["en"])
    if check_only:
        for lang in LANGUAGES:
            n = check_resw(lang, const_to_key, tables[lang])
            print(f"{lang}: {n} entries, all values match the core inventory")
        print(f"CHECK OK: {count} keys x {len(LANGUAGES)} languages")
        return 0
    source_note = (
        f"StringKeys.kt + StringsTable.kt in linkpoint-base "
        f"({base_seed.resolve()}); {count} keys"
    )
    for lang in LANGUAGES:
        out = OUT_DIR / lang / "Resources.resw"
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(render_resw(lang, const_to_key, tables[lang], source_note), encoding="utf-8")
        print(f"wrote {out} ({count} entries)")
    for lang in LANGUAGES:
        n = check_resw(lang, const_to_key, tables[lang])
        print(f"verified {lang}: {n} entries, all values match the core inventory")
    print(f"OK: {count} keys x {len(LANGUAGES)} languages")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
