#!/usr/bin/env python3
"""Static reachability gate for bridge Kotlin modules from Main.kt.

Verifies that every Kotlin source file under
`app/src/main/kotlin/app/linkpoint/pc/` (excluding `SelfTest.kt`) is either:
  1. Transitively reachable from `Main.kt` via top-level public/internal
     symbol references, OR
  2. Explicitly recorded in ALLOWLIST below with a documented category
     (`blocked-on-base`, `test-mirror`, or `spec-seam`) and reason.

This prevents mirrored Android modules from silently compiling and passing
`SelfTest.kt` while remaining unwired from the live desktop bridge.

Exits 0 when all unreachable modules are allowlisted and no allowlist entries
are stale or missing; exits non-zero and prints every violation otherwise.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "app" / "src" / "main" / "kotlin" / "app" / "linkpoint" / "pc"
ENTRYPOINT = "Main.kt"
EXCLUDED = {"SelfTest.kt"}

VALID_CATEGORIES = {"blocked-on-base", "test-mirror", "spec-seam"}

# Every unreachable non-SelfTest Kotlin file MUST appear here with a category
# in VALID_CATEGORIES and a concise explanation.
ALLOWLIST: dict[str, tuple[str, str]] = {
    # Blocked on missing linkpoint-base verbs / animation subsystems
    "PcNotecardEncoder.kt": (
        "blocked-on-base",
        "Waiting on linkpoint-base notecard upload verb before wiring into the bridge.",
    ),
    "AnimConstraints.kt": (
        "blocked-on-base",
        "Waiting on linkpoint-base animation rig/skeleton subsystem before live wiring.",
    ),
    "AnimSlerp.kt": (
        "blocked-on-base",
        "Waiting on linkpoint-base animation blending/skeleton subsystem before live wiring.",
    ),
    # Intentional CPU test mirrors for GLSL shaders verified in SelfTest.kt
    "PcWaterCaustics.kt": (
        "test-mirror",
        "CPU test mirror for live uCaustics GLSL shader uniforms in SceneRenderer.kt.",
    ),
    "PcWaterVolumetric.kt": (
        "test-mirror",
        "CPU test mirror for live uVolumetric GLSL shader uniforms in SceneRenderer.kt.",
    ),
    # Intentional spec seams / WinUI 3 parity contract pins
    "LogoAccessibility.kt": (
        "spec-seam",
        "Accessibility description constants pinned for WinUI 3 / branding parity.",
    ),
    "XrSeam.kt": (
        "spec-seam",
        "Pure Kotlin XR seam (NoRuntimeXrProbe); no OpenXR native runtime in bridge.",
    ),
    "ChatHistoryArchive.kt": (
        "spec-seam",
        "Cross-device chat-history CSV archive contract awaiting live archive UI wiring.",
    ),
    "FilamentVersion.kt": (
        "spec-seam",
        "Filament 1.81.0 version pin and material-version contract for future WinUI 3 shell.",
    ),
    "PcAppearancePicker.kt": (
        "spec-seam",
        "Android appearance-picker layout-wireframe parity contract for future WinUI 3 shell.",
    ),
    "PcMoreScreens.kt": (
        "spec-seam",
        "Android More-hub screen/section parity contract for future WinUI 3 shell.",
    ),
    "PcRadarScreen.kt": (
        "spec-seam",
        "Android radar screen parity contract for future WinUI 3 shell.",
    ),
    "PcSettingsThemeStyle.kt": (
        "spec-seam",
        "Android Settings theme-style parity contract for future WinUI 3 shell.",
    ),
    "PcStreamingCache.kt": (
        "spec-seam",
        "Streaming media cache constants pinned for future WinUI 3 media pipeline.",
    ),
}

COMMENT_AND_STRING_RE = re.compile(
    r'/\*.*?\*/|//[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])\'',
    re.DOTALL,
)

TOP_LEVEL_DECL_RE = re.compile(
    r'(?:^|\n)\s*(?:@[A-Za-z_][A-Za-z0-9_]*\s+)*'
    r'(?:(?:public|internal|private|protected|open|abstract|sealed|data|enum|'
    r'annotation|value|inline|expect|actual|external|suspend|const|override|lateinit)\s+)*'
    r'(?:class|interface|object|fun|val|var|typealias)\s+'
    r'(?:<[^>]+>\s+)?(?:[A-Za-z_][A-Za-z0-9_?<>.*,\s]*\.)?([A-Za-z_][A-Za-z0-9_]*)',
)

IDENT_RE = re.compile(r"\b[A-Za-z_][A-Za-z0-9_]*\b")


def strip_comments_and_strings(src: str) -> str:
    return COMMENT_AND_STRING_RE.sub(" ", src)


def extract_top_level_text(cleaned: str) -> str:
    out: list[str] = []
    brace = 0
    paren = 0
    for ch in cleaned:
        if ch == "{":
            brace += 1
            out.append(" ")
        elif ch == "}":
            brace = max(0, brace - 1)
            out.append("\n")
        elif ch == "(":
            paren += 1
            out.append(" ")
        elif ch == ")":
            paren = max(0, paren - 1)
            out.append(" ")
        elif brace == 0 and paren == 0:
            out.append(ch)
    return "".join(out)


def compute_unreachable(src_dir: Path) -> tuple[list[str], set[str]]:
    files = sorted(p for p in src_dir.glob("*.kt") if p.name not in EXCLUDED)
    sym_to_files: dict[str, set[str]] = {}
    file_cleaned: dict[str, str] = {}

    for path in files:
        cleaned = strip_comments_and_strings(path.read_text(encoding="utf-8"))
        file_cleaned[path.name] = cleaned
        tl = extract_top_level_text(cleaned)
        for match in TOP_LEVEL_DECL_RE.finditer(tl):
            if re.search(r"\bprivate\b", match.group(0)):
                continue
            sym_to_files.setdefault(match.group(1), set()).add(path.name)

    adj: dict[str, set[str]] = {path.name: set() for path in files}
    for fname, cleaned in file_cleaned.items():
        for ident in set(IDENT_RE.findall(cleaned)):
            for target in sym_to_files.get(ident, ()):
                if target != fname:
                    adj[fname].add(target)

    visited: set[str] = {ENTRYPOINT} if ENTRYPOINT in adj else set()
    queue = list(visited)
    while queue:
        cur = queue.pop(0)
        for nxt in adj.get(cur, ()):
            if nxt not in visited:
                visited.add(nxt)
                queue.append(nxt)

    all_names = [path.name for path in files]
    unreachable = set(all_names) - visited
    return all_names, unreachable


def main() -> int:
    if not SRC_DIR.is_dir():
        print(f"FAIL: source directory not found: {SRC_DIR}")
        return 1

    all_names, unreachable = compute_unreachable(SRC_DIR)
    all_set = set(all_names)
    problems: list[str] = []

    for fname, (category, reason) in sorted(ALLOWLIST.items()):
        if category not in VALID_CATEGORIES:
            problems.append(f"allowlist entry {fname}: invalid category {category!r}")
        if not reason.strip():
            problems.append(f"allowlist entry {fname}: missing reason")
        if fname not in all_set:
            problems.append(f"allowlist entry {fname}: file does not exist in {SRC_DIR.relative_to(ROOT)}")
        elif fname not in unreachable:
            problems.append(
                f"allowlist entry {fname}: file is now reachable from {ENTRYPOINT} — remove it from ALLOWLIST"
            )

    for fname in sorted(unreachable):
        if fname not in ALLOWLIST:
            problems.append(
                f"unreachable module {fname}: not reachable from {ENTRYPOINT} and not in ALLOWLIST "
                f"(wire it into the bridge or document it under blocked-on-base / test-mirror / spec-seam)"
            )

    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1

    by_cat: dict[str, int] = {}
    for _, (cat, _) in ALLOWLIST.items():
        by_cat[cat] = by_cat.get(cat, 0) + 1
    summary = ", ".join(f"{cat}={count}" for cat, count in sorted(by_cat.items()))
    print(
        f"OK: {len(all_names) - len(unreachable)}/{len(all_names)} non-SelfTest modules reachable from {ENTRYPOINT}; "
        f"{len(ALLOWLIST)} allowlisted ({summary})"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
