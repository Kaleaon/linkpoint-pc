# Mirror cycle 427 — Windows follow-up (sub-chunk B: renderer crash-safety)

Target: Android `e2584fd5bd8072965afb53e2838e0ac2734b96fa`
"fix(viewer): issue sweep crash fixes + Lumiya-style background
session, auto-relogin, message notifications", sub-chunk B only
(renderer crash-safety), extracted via the PAT route (gh.py,
uppercase GET, GH_LIMIT=1000000). Sub-chunk A landed cycle 426;
sub-chunk C (SafeListItem, #55) is cycle 428, out of scope here.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/RendererCrashSafetyPolicy.h` — header-only
  C++ contract in Windows parameters. The WinUI shell has no live
  Filament world-renderer surface yet, so no live wiring is
  claimed; this pins the contract that surface must implement.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

## Contract pinned (exact Android values)

1. **#71 refused material destroy** (`Materials.kt`
   MaterialRetirementLogic): retired instances still bound to a
   live renderable stay retired; handle 0 purges tracking without
   double-destroy and without counting as reclaimed; a refused
   native destroy keeps the instance retired with tracking intact
   for the next reclaim pass — never a frame crash. Tracking purge
   (incl. texture-binding removal) runs only for items actually
   leaving retirement. The refusal is logged once.
2. **#51 camera-inside alpha** (`WorldRenderer.kt`
   CameraInsideAlphaPolicy): hide only when every face is
   `prim_blend`/`hidden` with at least one `prim_blend`, never for
   avatars/attachments, eye inside oriented bounds expanded by
   nearMargin 0.05 m (conjugate-quaternion local transform);
   hide removes the entity from its scene, restore re-adds it,
   no churn while unchanged.
3. **#37/#44/#50 VRAM budget** (`SharedRenderResourcePool.kt`
   effectiveVramBudgetMb): setting clamped 64..1024 MB and to at
   most 40% of the memory budget, exact integer arithmetic
   `heapCapMb = maxHeapBytes / 1048576 * 2 / 5`, cap floored at
   64 MB. Pool caps: texture (mb/2 clamp 32..256) MB, geometry
   (mb/3 clamp 32..192) MB. Android vectors: 256 MB on a 256 MB
   heap → 102; on 1024 MB → 256; 64 on 128 → 64; 4096 on 8192 →
   1024.
4. **#50 breadcrumb dedupe** (`AutoBugReporter.kt` +
   `ViewerHost.kt`): consecutive duplicates (same category and
   message, message truncated to 240 chars) suppressed; ring
   holds 60, oldest evicted. Region breadcrumbs key on
   (handle, name) distinct-until-changed, not on the ~1 s
   position sync; blank/absent names record nothing but advance
   the distinct key.

## Windows translation (not an Android copy)

Same Filament precondition, expressed as a caught native refusal
(exception) instead of Android's IllegalArgumentException. The
40% cap is taken against the process memory budget the shell
supplies (job-object / working-set cap) in place of the Java
heap; the clamp numbers are unchanged. Breadcrumb sanitising
stays the caller's job, as on Android.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of the
header self-test: 60 checks, 0 failures; `git diff --check`
clean; scratch cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
compile).

Catch-up: wire reclaim/camera-inside/VRAM/breadcrumb policy into
the WinUI Filament renderer + diagnostics when that surface
exists, MSVC compile; Windows push still gated on Shout-fix
re-chain onto `9637acf8` + unsigned signer gate.
