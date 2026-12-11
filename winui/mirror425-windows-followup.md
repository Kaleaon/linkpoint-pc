# Mirror cycle 425 — Windows follow-up (BC-1 notecard codec)

Target: linkpoint-base `ecf69357d190d94d24cbc16c231bab4e18df9759`
"BC-1: canonical notecard codec in commonMain" —
`src/commonMain/kotlin/app/linkpoint/core/inventory/NotecardParser.kt`
+ `src/commonTest/.../NotecardParserTest.kt`, extracted via the PAT
route (gh.py, uppercase GET). Differential byte-identical to the
Android original per the base commit; CR pinned.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/NotecardCodecPolicy.h` — header-only C++
  contract in Windows parameters. pc-seed had NO local notecard
  encoder (grep clean), so nothing was replaced; this pins the
  contract until the base mingwX64 C ABI exposes `NotecardParser`,
  at which point the header is deleted and the shell consumes base.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

## Contract pinned

1. `AT_NOTECARD = 7`; Linden text version 2 wire shape: header,
   `LLEmbeddedItems version 1`, `count 0`, `Text length <N>`,
   body, `\n}\n` trailer.
2. `Text length` is the UTF-8 **byte** count — on Windows the
   WinUI editor's UTF-16 text is converted to UTF-8 first and the
   count taken after conversion, never from code units.
3. **Encode does NOT normalize CR/CRLF** (live Android behaviour;
   dead CR-normalizing `NotecardEncoder` twin superseded). The
   desktop editor's CRLF presentation is view-only and must never
   feed back into saved bytes.
4. Decode normalizes CRLF → LF; a lone CR survives. BOM skipped,
   trailing NULs stripped, raw no-header UTF-8 returned whole,
   outer `Text length` found at brace depth ≤ 1 (embedded items
   deeper), oversized length clamped, negative → empty.
5. Base test vectors mirrored: multi-byte round-trip, embedded
   items, CRLF wire + empty, BOM plain-text fallback, CR pin —
   plus byte-shape pins (exact empty payload, NUL strip, clamps).

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of the
header self-test plus prior cycle header self-tests (counts in
commit/STATE record); `git diff --check` clean; scratch cleaned.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Invalid-UTF-8
replacement (Kotlin `decodeToString`) not reproduced — byte
strings pass through, identical for valid UTF-8.

Catch-up: consume base codec via C ABI when exposed (delete this
header), wire notecard open/save editor surface without CRLF
feedback, MSVC compile; Windows push still gated on Shout-fix
re-chain onto `9637acf8` + signer gate.
