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

App-shell catalog (mirror cycle 458, 457B): en additionally
merges winui/app-shell-catalog-manifest.json — the Android
PR #115 HEAD catalog (738 strings + 8 plurals, en only) mapped
to .resw keys (snake_case unchanged, plurals as <key>.one /
<key>.other, %N$s -> {N-1}) — plus the Windows-shell keys
below. The U-63 base catalog (346 dotted keys, en/fr/ja) and
the app-shell catalog stay distinct key spaces; fr/ja do NOT
gain shell entries (PR #115 ships no translations) and fall
back per-key to en. Only en is PRIResource-registered.

Usage:
  python3 winui/generate_resw.py [--base-seed PATH] [--check-only]
"""
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from xml.sax.saxutils import escape as xml_escape

PC_SEED = Path(__file__).resolve().parents[1]
DEFAULT_BASE_SEED = PC_SEED.parents[0] / "base-seed"
OUT_DIR = PC_SEED / "winui" / "Strings"
LANGUAGES = ("en", "fr", "ja")
SHELL_MANIFEST = PC_SEED / "winui" / "app-shell-catalog-manifest.json"
JVM_BUNDLE_OUT = PC_SEED / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc" / "PcShellStringsBundle.kt"
# Windows-shell-only strings (457B call sites in MainWindow).
# MainTitle.Text is the x:Uid form for the title TextBlock.
WINDOWS_SHELL_STRINGS = {
    "en": {
        "MainTitle.Text": "Linkpoint",
        "windows_shell_greeting":
            "Linkpoint \u2014 WinUI 3 shell (unpackaged, self-contained).",
        "windows_shell_catalogue_label": "Catalogue [screen.login]: {0}",
        "windows_shell_source_pri":
            "String source: Strings/en/Resources.resw via PRI (ResourceLoader)",
        "windows_shell_source_fallback":
            "String source: PRI lookup returned nothing",
    },
    "fr": {
        "MainTitle.Text": "Linkpoint",
        "windows_shell_greeting":
            "Linkpoint \u2014 interface WinUI 3 (non empaquet\u00e9e, autonome).",
        "windows_shell_catalogue_label": "Catalogue [screen.login] : {0}",
        "windows_shell_source_pri":
            "Source des cha\u00eenes : Strings/fr/Resources.resw via PRI (ResourceLoader)",
        "windows_shell_source_fallback":
            "Source des cha\u00eenes : la recherche PRI n'a rien retourn\u00e9",
    },
    "ja": {
        "MainTitle.Text": "Linkpoint",
        "windows_shell_greeting":
            "Linkpoint \u2014 WinUI 3 \u30b7\u30a7\u30eb\uff08\u975e\u30d1\u30c3\u30b1\u30fc\u30b8\u3001\u81ea\u5df1\u5b8c\u7d50\u578b\uff09\u3002",
        "windows_shell_catalogue_label": "\u30ab\u30bf\u30ed\u30b0 [screen.login]\uff1a{0}",
        "windows_shell_source_pri":
            "\u6587\u5b57\u5217\u30bd\u30fc\u30b9\uff1aPRI\uff08ResourceLoader\uff09\u7d4c\u7531\u306e Strings/ja/Resources.resw",
        "windows_shell_source_fallback":
            "\u6587\u5b57\u5217\u30bd\u30fc\u30b9\uff1aPRI \u691c\u7d22\u3067\u7d50\u679c\u304c\u8fd4\u3055\u308c\u307e\u305b\u3093\u3067\u3057\u305f",
    },
}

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


def android_to_resw_text(text: str, formatted: bool = True) -> str:
    """Android string text -> .resw text: unescape \\' \\" \\n
    etc., convert numbered %N$s/%N$d to {N-1}, %% to %. A
    formatted=false entry keeps its literal % untouched."""
    out = []
    i = 0
    while i < len(text):
        c = text[i]
        if c == "\\" and i + 1 < len(text):
            nxt = text[i + 1]
            out.append({"n": "\n", "t": "\t"}.get(nxt, nxt))
            i += 2
            continue
        if formatted and c == "%":
            if text[i + 1:i + 2] == "%":
                out.append("%")
                i += 2
                continue
            m = re.match(r"%(\d+)\$[sd]", text[i:])
            if m:
                out.append("{%d}" % (int(m.group(1)) - 1))
                i += m.end()
                continue
            raise SystemExit(f"unnumbered format specifier in shell text: {text!r}")
        out.append(c)
        i += 1
    return "".join(out)


PLACEHOLDER_RE = re.compile(r"\{\d+\}")


def read_shell_catalog() -> dict:
    """{lang: {resw_key: text}} for en/fr/ja from the PR #115 app-shell
    catalog plus WINDOWS_SHELL_STRINGS. Hard-fails on count drift,
    duplicate keys, missing translations, placeholder mismatch, or a
    plural without one+other."""
    manifest = json.loads(SHELL_MANIFEST.read_text(encoding="utf-8"))
    entries = manifest["entries"]
    strings = [e for e in entries if e["kind"] == "string"]
    plurals = [e for e in entries if e["kind"] == "plurals"]
    if (len(strings), len(plurals)) != (738, 8):
        raise SystemExit(
            f"shell manifest counts drifted: {len(strings)} strings, "
            f"{len(plurals)} plurals (expected 738/8)")
    catalogs = {lang: {} for lang in LANGUAGES}
    for e in strings:
        key = e["key"]
        formatted = e.get("formatted", True)
        for lang in LANGUAGES:
            if lang not in e:
                raise SystemExit(f"shell manifest string {key!r} missing {lang!r} translation")
            catalogs[lang][key] = android_to_resw_text(e[lang], formatted=formatted)
    for e in plurals:
        key = e["key"]
        if set(e["variants"]) != {"one", "other"}:
            raise SystemExit(f"plurals {key} lacks one/other")
        for quantity, text in e["variants"].items():
            catalogs["en"][f"{key}.{quantity}"] = android_to_resw_text(text)
        for lang in ("fr", "ja"):
            if lang not in e or set(e[lang]) != {"one", "other"}:
                raise SystemExit(f"plurals {key} lacks {lang} one/other")
            for quantity, text in e[lang].items():
                catalogs[lang][f"{key}.{quantity}"] = android_to_resw_text(text)
    for lang in LANGUAGES:
        if len(catalogs[lang]) != 738 + 16:
            raise SystemExit(f"{lang} shell catalog key collision: {len(catalogs[lang])} keys")
        win_keys = WINDOWS_SHELL_STRINGS[lang]
        overlap = set(catalogs[lang]) & set(win_keys)
        if overlap:
            raise SystemExit(f"{lang} windows shell keys collide with catalog: {overlap}")
        catalogs[lang].update(win_keys)
    en_keys = set(catalogs["en"])
    for lang in ("fr", "ja"):
        if set(catalogs[lang]) != en_keys:
            raise SystemExit(f"{lang} shell catalog keys differ from en")
        for key in sorted(en_keys):
            en_ph = sorted(PLACEHOLDER_RE.findall(catalogs["en"][key]))
            tr_ph = sorted(PLACEHOLDER_RE.findall(catalogs[lang][key]))
            if en_ph != tr_ph:
                raise SystemExit(
                    f"{lang} placeholder mismatch on {key!r}: en={en_ph}, {lang}={tr_ph}")
    return catalogs


def escape_kotlin_string(value: str) -> str:
    out = []
    for ch in value:
        if ch == "\\":
            out.append("\\\\")
        elif ch == '"':
            out.append('\\"')
        elif ch == "$":
            out.append("\\$")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        else:
            out.append(ch)
    return "".join(out)


def render_jvm_bundle(shell_catalogs: dict) -> str:
    """Render PcShellStringsBundle.kt from the translated shell manifest so
    Swing and WinUI share a single catalog source. Entries are populated in
    chunks of 150 to stay well under the JVM 64 KiB method bytecode limit."""
    lines = [
        "// GENERATED by winui/generate_resw.py from winui/app-shell-catalog-manifest.json — DO NOT HAND-EDIT.",
        "// Edit winui/app-shell-catalog-manifest.json or winui/generate_resw.py and regenerate.",
        "package app.linkpoint.pc",
        "",
        "/**",
        " * Generated JVM bundle of the app-shell localization catalog (738 strings +",
        " * 16 plural variants + 5 Windows-shell keys = 759 entries per locale for",
        " * en, fr, and ja). Keeps snake_case app-shell keys separate from the U-63",
        " * dotted base keys in [app.linkpoint.core.i18n.StringsTable].",
        " */",
        "internal object PcShellStringsBundle {",
        "    val LANGUAGES: List<String> = listOf(\"en\", \"fr\", \"ja\")",
        f"    const val ENTRY_COUNT: Int = {len(shell_catalogs['en'])}",
        "",
        "    val EN: Map<String, String> by lazy { buildEn() }",
        "    val FR: Map<String, String> by lazy { buildFr() }",
        "    val JA: Map<String, String> by lazy { buildJa() }",
        "",
        "    fun tableFor(language: String): Map<String, String> = when (language) {",
        "        \"fr\" -> FR",
        "        \"ja\" -> JA",
        "        else -> EN",
        "    }",
        "",
    ]
    chunk_size = 150
    for lang, cap in (("en", "En"), ("fr", "Fr"), ("ja", "Ja")):
        items = sorted(shell_catalogs[lang].items())
        chunks = [items[i:i + chunk_size] for i in range(0, len(items), chunk_size)]
        lines.append(f"    private fun build{cap}(): Map<String, String> {{")
        lines.append(f"        val m = HashMap<String, String>({len(items) * 2})")
        for idx in range(len(chunks)):
            lines.append(f"        put{cap}{idx}(m)")
        lines.append("        return m")
        lines.append("    }")
        lines.append("")
        for idx, chunk in enumerate(chunks):
            lines.append(f"    private fun put{cap}{idx}(m: MutableMap<String, String>) {{")
            for k, v in chunk:
                lines.append(f'        m["{escape_kotlin_string(k)}"] = "{escape_kotlin_string(v)}"')
            lines.append("    }")
            lines.append("")
    lines.append("}")
    return "\n".join(lines) + "\n"


def check_jvm_bundle(shell_catalogs: dict) -> int:
    expected = render_jvm_bundle(shell_catalogs)
    if not JVM_BUNDLE_OUT.exists():
        raise SystemExit(f"missing generated JVM bundle: {JVM_BUNDLE_OUT}")
    actual = JVM_BUNDLE_OUT.read_text(encoding="utf-8")
    if actual != expected:
        raise SystemExit(
            f"{JVM_BUNDLE_OUT} is out of date with winui/app-shell-catalog-manifest.json — "
            "run python3 winui/generate_resw.py to regenerate"
        )
    return len(shell_catalogs["en"])


def render_resw(lang: str, const_to_key, table, source_note: str, extra=None) -> str:
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<root>",
        "  <!--",
        "    GENERATED by winui/generate_resw.py from the U-63 core inventory + app-shell manifest — DO NOT HAND-EDIT.",
        f"    Source: {source_note}",
        "    Regenerate after the core inventory or app-shell-catalog-manifest.json changes; never edit text here.",
        "  -->",
    ]
    merged = {const_to_key[c]: table[c] for c in table}
    if extra:
        overlap = set(merged) & set(extra)
        if overlap:
            raise SystemExit(f"shell keys collide with U-63 base keys: {sorted(overlap)[:5]}")
        merged.update(extra)
    for key in sorted(merged):
        value = merged[key]
        lines.append(
            f'  <data name="{xml_escape(key, {chr(34): "&quot;"})}" xml:space="preserve">'
            f"<value>{xml_escape(value)}</value></data>"
        )
    lines.append("</root>")
    return "\n".join(lines) + "\n"


def check_resw(lang: str, const_to_key, table, extra=None) -> int:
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
    if extra:
        expected.update(extra)
    if set(seen) != set(expected):
        only_resw = sorted(set(seen) - set(expected))[:5]
        only_core = sorted(set(expected) - set(seen))[:5]
        raise SystemExit(f"{lang}: key sets differ — only in .resw {only_resw}, only in core {only_core}")
    mismatched = [k for k in expected if seen[k] != expected[k]]
    if mismatched:
        raise SystemExit(f"{lang}: {len(mismatched)} values differ from the source catalogs (e.g. {mismatched[:5]})")
    # The Android shell catalog legitimately carries one empty
    # string (more_empty_subtitle); U-63 core empties still fail.
    empties = [k for k, v in seen.items()
               if v == "" and not (extra and k in extra)]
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
    shell_catalogs = read_shell_catalog()
    shell_count = len(shell_catalogs["en"])
    if check_only:
        for lang in LANGUAGES:
            n = check_resw(lang, const_to_key, tables[lang], shell_catalogs[lang])
            print(f"{lang}: {n} entries, all values match the source catalogs")
        jvm_n = check_jvm_bundle(shell_catalogs)
        print(f"jvm bundle: {jvm_n} entries x {len(LANGUAGES)} languages verified")
        print(f"CHECK OK: {count} U-63 keys + {shell_count} app-shell keys = "
              f"{count + shell_count} entries x {len(LANGUAGES)} languages")
        return 0
    source_note = (
        f"StringKeys.kt + StringsTable.kt in linkpoint-base "
        f"({base_seed.resolve()}); {count} keys"
    )
    for lang in LANGUAGES:
        out = OUT_DIR / lang / "Resources.resw"
        out.parent.mkdir(parents=True, exist_ok=True)
        note = (
            f"{source_note} + app-shell-catalog-manifest.json "
            f"({shell_count} {lang} shell keys)"
        )
        out.write_text(render_resw(lang, const_to_key, tables[lang], note,
                                   shell_catalogs[lang]), encoding="utf-8")
        print(f"wrote {out} ({count + shell_count} entries)")
    JVM_BUNDLE_OUT.parent.mkdir(parents=True, exist_ok=True)
    JVM_BUNDLE_OUT.write_text(render_jvm_bundle(shell_catalogs), encoding="utf-8")
    print(f"wrote {JVM_BUNDLE_OUT} ({shell_count} entries x {len(LANGUAGES)} languages)")
    for lang in LANGUAGES:
        n = check_resw(lang, const_to_key, tables[lang], shell_catalogs[lang])
        print(f"verified {lang}: {n} entries, all values match the source catalogs")
    check_jvm_bundle(shell_catalogs)
    print(f"OK: {count} U-63 keys + {shell_count} app-shell keys = "
          f"{count + shell_count} entries x {len(LANGUAGES)} languages")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
