# Mirror cycle 1279 (Windows): Cassette/Retro OS sec sync D1393

Design follow-up D1393 (design 273ca868): Cassette
sec #5D5747 / Retro OS sec #1A3450 adopted on
linkpoint-pc main (fresh head 475bdaf3; was Cassette
#5A604C, Retro OS #2B5785 in the schema v4 bundle).
Both sec values darkened in design to clear WCAG AA
4.5 on every surface; hue preserved. Unlike D1392
(mirror-c1277 spec T15699-T15708, muted token absent
from the WinUI contract), sec exists in every token
model here, so this is a plain value adoption.

Updated in one bounded token-value commit:
- app/src/main/design-tokens/canonical-tokens.json
  (schema v4) cassette/retro_os sec only; contentHash
  recomputed over all non-provenance fields (the
  algorithm verified against the prior hash first:
  sha256:8ddacabc15b9... -> sha256:17a262e3d12b...).
- app/src/main/kotlin/app/linkpoint/pc/GeneratedCanonicalPalettes.kt
  generated sec values only; tools/generate-design-tokens.py
  re-run in simulation produced exactly this diff and
  --check-only passed.

sourceCommit provenance left as-is; value adoption,
not a full bundle resync. Android already carries
both D1393 values via its design-token sync.

Verification: simulated regeneration diff scoped to
the two sec values, --check-only OK, JSON parse +
scoped-value assertions. UNVERIFIED-ON-WINDOWS
(no MSVC/WinUI compile here).
Next: D1392 spec T15709+ (muted/err + WinUI contract
23->27 expansion) still queued.
