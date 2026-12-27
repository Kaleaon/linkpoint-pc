# Mirror cycle 67 — Phase 5 ObjectMedia playback: WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 67); this document is the WinUI 3
shell's build order for the same ObjectMedia playback surface, in the
shell's own parameters (mouse + keyboard, multi-window resizable
desktop UI, menu bar, Windows entitlements/sandbox and file-access
conventions). UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pins (Kaleaon/Linkpoint-Android remote main `5c7f4e60`,
sessions 267/268/269, local `36ff396`): `scene/MediaPlayback.kt`
(new — `ObjectMediaPlayback` pure resolver + `MediaImplState`
machine + `MediaFrame`/`MediaFrameEvent`; `MediaPlaybackTest`
27/27), `SimObject.mediaEntries` parallel to `mediaTextureIds`
(`SceneStore` stores them), `Caps.WANTED += ObjectMediaNavigate`,
`ViewerSession` impl registry + frame queue + play/pause/stop/seek/
navigate + `onMediaLocationChanged` (bounce-back / Allowed / Failed)
+ `postMediaNavigate` + `startObjectMedia` on fetch + prune on batch
+ clear on connect/region-switch, `GpuTextures` media registry
(register on first frame filled with background colour, dirty-rect
`setImage`, 30 s prune, `get()` checks media first),
`WorldRenderer` drains frames per frame after `beginFrame`,
`Prefs.mediaAutoPlayEnable` + `mediaTentativeAutoPlay` (both default
true) wired in `ViewerHost`. Spec-capture (browser-task:6349cc67,
pinned cf58687): PERM_NONE 0x0 / OWNER 0x1 / GROUP 0x2 / ANYONE 0x4 /
ALL 0x7 (`llmediaentry.h:326-336`); `ParcelMediaAutoPlayEnable` S32
default 1, `MediaTentativeAutoPlay` Boolean default 1; width/height
max 2048 is a REJECTION bound, not a clamp; `alt_image_enable` has no
playback fallback (face keeps its diffuse texture until `setPlaying`);
plugin idle is per-frame with priority throttling; the viewer
recreates the texture per update (Windows/Nvidia quirk — the trunk
does NOT copy that); navigate reuses the impl and keeps the old frame;
one plugin API (CEF for text/html, libvlc for video/*). Base-seed
`9ab9dd4` / remote `f251ca87` has NO ObjectMedia producer yet — no
`mediaVersion` / `applyObjectMedia` / fetch verbs, no `ObjectMedia`
in `Caps.WANTED` — so the bridge carries its own playback port
(`MediaPlayback.kt` in `app/linkpoint/pc`) and the WinUI shell
consumes the core surface once base lands it; the bridge port is
deleted then, not carried forward. Design truth:
NEW-VERSION-DESIGN.md §6 (media-texture override + the §6 Phase 5
playback treatment written in sessions 267/268/269).

## §0 — What the bridge landed (the parity reference)

- `app/src/main/kotlin/app/linkpoint/pc/MediaPlayback.kt` (new):
  a byte-faithful port of the trunk resolver — `MediaPlayback`
  (`MAX_TEXTURE_SIZE` 2048, `LOW_PRIORITY_MAX_SIZE` 256,
  `MAX_INACTIVE_MS` 30_000, `DEFAULT_TEXTURE_SIZE` 1024, PERM_* bits,
  `MediaPlugin`, `MediaPlaybackState`, `nextPowerOfTwo`,
  `isValidEntrySize`, `resolveTextureSize`, `isAutoPlayable`,
  `shouldNavigateOnEntry`, `effectiveUrl`, `resolvePlugin`,
  `navigatePayload`, `permitsInteract`, `passesWhitelist`,
  `isNavigationAllowed`, `firstClickShouldInteract`,
  `MediaImplState`, `newImpl`, `onEntryArrived`, play/pause/start/
  stop/seek/`navigateTo`/`onFrameArrived`/`onTextureCreated`/unload/
  `onPluginExited`/`bounceBack`, `MediaFrame`/`MediaFrameEvent`) —
  plus `MediaPlaybackSession` (the trunk `ViewerSession` media block:
  impl registry + frame queue bounded at 256 drop-oldest, submit/
  drain, `markMediaTextureCreated`, play/pause/stop/seek/navigate,
  `onMediaLocationChanged` → `MediaNavigateResult`,
  `postMediaNavigate`, `startObjectMedia`, `fetchObjectMedia`,
  prune, clear) and `MediaTextureRegistry` (the trunk `GpuTextures`
  media half, GL-independent: register on first frame filled with the
  background colour, dirty-rect write, 30 s prune).
- `app/src/main/kotlin/app/linkpoint/pc/ObjectMedia.kt` (+PERM_ALL):
  `MediaEntry.permsInteract`/`permsControl` now default to PERM_ALL
  (0x07) — the viewer's `LLMediaEntry` ctor default (trunk session
  267) — and `parseEntry` defaults an absent key to PERM_ALL; the
  tracker gains `trackedIds()` (the session prunes against it) and
  `applyVersionedResponse()` (the navigate POST's strictly-newer
  apply, same rule as a fetch).
- `app/src/main/kotlin/app/linkpoint/pc/AppConfig.kt` (+4):
  `mediaAutoPlayEnable` + `mediaTentativeAutoPlay`, both default
  true, persisted per account.
- `app/src/main/kotlin/app/linkpoint/pc/SceneRenderer.kt`:
  `mediaPlayback` constructor param (default null), the per-frame
  `drainMediaFrames()` after `beginFrame()` (prune + upload each
  dirty rect — full upload on (re)create, `glTexSubImage2D`
  otherwise), the face seam in `drawObjectFaces` (a registered media
  texture wins over the diffuse texture; the face keeps its diffuse
  texture until the first frame lands — the viewer's `setPlaying`
  gate; a media face renders in the transparent pass, the trunk's
  `hasAlpha=true`), media GL handles deleted in `init()`,
  `mediaTextureCount` diagnostics.
- `app/src/main/kotlin/app/linkpoint/pc/View3DPanel.kt` (+2):
  optional `mediaPlayback` constructor param, passed to the
  renderer.
- `app/src/main/kotlin/app/linkpoint/pc/Main.kt`: the session
  window owns an `ObjectMediaTracker` + `MediaPlaybackSession`
  (auto-play prefs from AppConfig, navigate cap from the live
  capability map); region change clears both (the trunk's clear on
  connect / region-switch); the 3D panel receives the playback
  session; Settings rows 134–138 are the media section (two
  checkboxes + Apply + the honest no-decoder line).
- `SelfTest.kt`: `runMediaPlaybackChecks` — the 27 trunk vectors
  ported 1:1 plus the bridge session/registry/prefs/cap checks
  (start/prune/clear, submit/drain/bound, verbs, Allowed with no cap
  posting nothing, bounce-back, navigate POST + apply, fetch wrapper,
  registry fill/dirty-rect/recreate/prune/bytes, prefs round-trip,
  PERM_ALL defaults).
- This document.

## §1 — The playback model (same core, same values)

The WinUI 3 shell consumes the same core surface the bridge does
— no second model, no re-derived values:

- One impl per (object, face). A navigate reuses the existing impl
  and keeps the old frame; the old frame is cleared to the
  background colour on the next update only when the plugin changes.
- Frames arrive on the idle tick and upload DIRTY-RECT only. The
  texture is created empty, then cleared to the background colour
  (default white) on the first valid update. The face is only
  switched to the media texture by `setPlaying(true)` — before the
  first frame it shows its own diffuse texture; `alt_image_enable`
  has NO playback fallback.
- Auto-play is a three-way AND: the entry's `auto_play` AND
  `ParcelMediaAutoPlayEnable != 0` AND `MediaTentativeAutoPlay != 0`
  (settings.xml defaults: both 1). The entry's flag alone never
  starts playback.
- Texture size: entry w/h are U16, MAX 2048 enforced by REJECTION,
  not clamping; the GL texture is always power-of-two; LOW/SLIDESHOW
  priority halves until ≤ 256; the texture is re-created only when
  `mNeedsNewTexture` is set or the plugin's used size changed.
  The bridge does NOT recreate the GL texture on every update (the
  viewer does so only to dodge a Windows/Nvidia GL blocking quirk)
  — the WinUI shell follows the bridge, not the quirk.
- Navigation posts to the ObjectMediaNavigate cap with exactly
  `{object_id, current_url, texture_index}` — NO verb field. It is
  blocked when the URL fails the whitelist or the actor lacks
  MEDIA_PERM_INTERACT, and a blocked navigation bounces back to the
  current URL, else the home URL, else fails + unloads.
- One plugin API for everything: `LLPluginClassMedia`; text/html →
  media_plugin_cef, video/audio (glob) → media_plugin_libvlc
  (`mime_types.xml`); there is NO separate video-only path.
- First-click: a focused face gets the mouseDown straight through;
  an unfocused face's first click only focuses it, and delivers the
  mouseDown only when the entry's first-click flag AND the shell's
  setting/relationship verdict both allow it.
- `play` inits the source if null, loads the URI and starts; `stop`
  stops the plugin only (the source is kept); `pause`/`start`/`seek`
  save the previous state/time when there is no source yet, and
  `loadURI` resumes it.
- The dirty rect's V orientation is passed through unchanged —
  whether dirtyY counts from the top is NOT pinned at cf58687 and a
  device run must confirm which edge is up.

## §2 — Media controls (WinUI 3)

The media surface lives in the object inspector (§2 of the cycle-63
doc), extended with controls — media belongs to the prim, and the
inspector is where a face's state is read:

- Each media-face row gains PLAY / PAUSE / STOP buttons and a seek
  slider (0–duration when the plugin reports one, else 0–100 with
  the time in seconds as the label — never a fabricated duration).
  The buttons call the session verbs on that (object, face); a verb
  on a face with no impl does nothing (the trunk's no-op, never an
  error dialog).
- A URL field + NAVIGATE button on the row: navigating loads the
  URL through the impl (plugin resolved from the Content-Type when
  the HEAD probe has run, else UNKNOWN until probed). The
  ObjectMediaNavigate cap POST happens on the plugin's location
  change, not on the button — the button only drives the impl.
- The row shows the impl state (IDLE / LOADING / PLAYING / PAUSED /
  STOPPED) and the current URL; a FAILED impl shows `FAILED — no
  URL to bounce to` and offers the home URL as a one-click
  re-navigate, never a silent retry.
- First-click: the 3D view's first click on an unfocused media face
  only focuses it (per §1); the second click delivers the mouseDown.
  The inspector's controls bypass first-click (they are chrome, not
  world clicks).

## §3 — The media texture in the Filament view (WinUI 3)

- The renderer resolves the face texture through
  `effectiveBaseColorTexture(pbr, faceTextureId, mediaTextureId)`
  and `effectiveSlotTexture(pbr, slot, mediaTextureId)` — the
  trunk's rule: media wins over material base colour AND over the
  face texture, for base colour and emissive only (cycle-63 §3).
  The media texture wins only once a frame has landed — until then
  the face renders its diffuse texture (the `setPlaying` gate), never
  a black frame and never a test pattern.
- Frame uploads are dirty-rect only, through Filament's sub-rect
  `setImage`; the texture is created (levels = 1, no mip chain)
  filled with the background colour on the first frame. Textures
  idle past 30 s are dropped (the viewer's `MAX_INACTIVE_TIME`).
  The shell does NOT recreate the texture per update (see §1).
- The frame queue is bounded at 256, drop-oldest, drained once per
  frame after `beginFrame` — the bridge's `drainMediaFrames()` is
  the reference implementation; the Filament drain is the same
  order (prune, then drain, then mark created).

## §4 — Settings · media (WinUI 3)

- Settings · 4030 PRIVACY (or the media section's home if the
  shell puts it elsewhere — decide once, then keep it): two
  checkboxes, `Auto-play object media (parcel setting)` and
  `Tentative auto-play (media on first view)`, both default ON.
  Apply writes the per-account store; the session reads the new
  values on the next entry arrival — an impl already loading is
  not re-driven by the flip.
- The honest line under the section: `No video decoder yet —
  frames arrive through the playback queue.` The shell never claims
  a live video leg it has not run.

## §5 — File location on Windows

No files on disk in this chunk beyond the two auto-play prefs in
the per-account settings store (cycle-67 §0). The media state is
session state only (impls, frame queue, registry, cooldowns,
last-fetched versions) and dies with the session — same as the
trunk, which persists none of it. The O-M62-2 home question is closed in favor of executable-relative
storage beside `LinkpointWinUI.exe` per
`docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`;
any future per-object media preferences live inside the executable
directory.

## §6 — What is NOT in this chunk

- No video decoding: no CEF/Chromium embed, no libvlc, no audio
  from media. The resolver + registry + controls are the seam a
  decoder plugs into; the decoder itself is the next chunk.
- No live trigger (O-M63-1): base `SimObject` carries no
  `mediaVersion`, so nothing in the live session feeds the tracker
  yet. The fetch loop, the batch hook, and the inspector's live rows
  all wait on the base landing.
- No ObjectMediaNavigate cap yet (O-M67-1): base `Caps.WANTED`
  does not fetch it, so the navigate POST is skipped by the trunk's
  own guard. The shell must not duplicate the seed-cap fetch to
  work around it.
- No parcel media: `LLParcelMedia` / parcel audio-video is a
  different cap and a different chunk.
- No C-ABI surface yet (O-M63-2, proposed-only): the
  `lp_object_media_*` names, the per-face JSON snapshot getter,
  and the media event kinds are proposed in the cycle-63 doc §8,
  not claimed. Playback adds no new names in this chunk — the
  controls ride the same getters, and the play/pause/stop/seek/
  navigate verbs are proposed-only until the base half lands.

## §7 — Open items

- O-M67-1 (base landing, the live trigger + the navigate cap):
  base has no ObjectMedia producer — no `mediaVersion` /
  `applyObjectMedia` / fetch verbs, no `ObjectMedia` or
  `ObjectMediaNavigate` in `Caps.WANTED`. The base landing
  unblocks the live trigger, the session fetch loop, the
  inspector's live rows, and the navigate POST. Until then the
  bridge tracker + session + selftest are the parity reference
  and the live leg is owed.
- O-M67-2 (decoder): CEF for text/html, libvlc for video/* — one
  plugin API, the `mime_types.xml` mapping. The decoder plugs into
  `submitMediaFrame`; nothing in this chunk picks the embed, the
  build, or the sandboxing. Joe's call when the trunk lands it.
- O-M67-3 (V orientation): whether the dirty rect's dirtyY counts
  from the top is NOT pinned at cf58687 — the bridge passes the
  rect through unchanged, and a device run must confirm which edge
  is up before the WinUI shell hard-codes it.
- O-M67-4 (failed-map retry): the failed-map retry has no
  back-off anywhere (trunk honest limit, carried). The retry
  policy is the decoder chunk's, not this one's.
- O-M67-5 (live leg on Joe's PC): no live leg — no MSVC/WinUI
  compile here, no live login leg, no video decoding yet.
  UNVERIFIED-ON-WINDOWS until Joe runs it, against the local
  OpenSim MoapModule (which serves the same cap) first.
- O-M63-2 / O-M63-4 / O-M63-5 carried from the cycle-63 doc
  (C-ABI names proposed-only; alt-image question; live leg).

## §8 — Verification owed (WinUI shell, Joe-gated)

1. The inspector's media rows against a region with a media prim
   (local OpenSim MoapModule first): PLAY / PAUSE / STOP change
   the impl state, the seek slider moves the time, NAVIGATE loads
   the URL, a blocked navigation bounces back to the current URL.
2. The Filament view: a media face renders its diffuse texture
   until the first frame lands, then the media texture; dirty-rect
   updates change only the rect; a texture idle past 30 s is
   dropped and the face falls back to diffuse.
3. Settings: both auto-play toggles persist per account and fail
   safe to ON; flipping them mid-session does not re-drive an
   impl already loading.
4. The navigate POST: with the cap offered, the exact
   `{object_id, current_url, texture_index}` payload (no verb)
   reaches the sim and the returned entry applies; without the
   cap, nothing is posted and nothing is claimed.
