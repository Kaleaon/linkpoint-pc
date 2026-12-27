# Mirror cycle 63 — Phase 5 ObjectMedia producer (per-face media): WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 63); this document is the WinUI 3
shell's build order for the same ObjectMedia surface, in the shell's own
parameters (mouse + keyboard, multi-window resizable desktop UI, menu
bar, Windows entitlements/sandbox and file-access conventions).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pins (Kaleaon/Linkpoint-Android remote main `c36b5ac6`,
sessions 265/266, local `a7c818b`): `ObjectMedia.kt` (new),
`SimObject.mediaVersion` + `mediaTextureIds` (`Objects.kt`),
`ObjectDecoder` full + compressed `x-mv:` capture,
`Caps.WANTED += ObjectMedia`, `SceneStore.applyObjectMedia` +
pending cache, `ViewerSession.fetchObjectMedia` +
`checkObjectMedia` (cap 8/batch, 30 s failure cooldown, cleared on
region change), `ObjectMediaTest` 13/13. Base-seed `9ab9dd4` has NO
ObjectMedia yet — no `ObjectMedia` in `Caps.WANTED`, no
`mediaVersion` / `mediaTextureIds` on `SimObject` / `SceneStore` —
so the bridge carries its own port (`ObjectMedia.kt` in
`app/linkpoint/pc`) and the WinUI shell consumes the core surface
once base lands it; the bridge port is deleted then, not carried
forward. Design truth: NEW-VERSION-DESIGN.md §6 (media-texture
override, resolved Nov 29, session 195) + the §6 Phase 5 producer
treatment written in sessions 265/266.

## §0 — What the bridge landed (the parity reference)

- `app/src/main/kotlin/app/linkpoint/pc/ObjectMedia.kt` (new):
  a byte-faithful port of the trunk decode — `MediaEntry`
  (15 `LLMediaEntry` fields, no MediaType field: that exists only
  in parcel media), `MediaVersion`, `ObjectMedia`
  (`parseMediaVersion` / `isNewerVersion` / `parseEntry` /
  `parseResponse` / `mediaTextureIdsFor` / `requestPayload`) —
  plus `ObjectMediaTracker`, the bridge's per-face media tracking
  (the trunk `SceneStore.applyObjectMedia` + pending-cache half,
  keyed by full id): `noteObject` (Full-update version),
  `applyResponse` (cap response), `planFetches` (cap 8/batch,
  30 s cooldown, in-flight skip), `fetchObjectMedia` (the cap
  POST), `clearOnRegionChange`, and the per-face accessors
  (`entries` / `mediaTextureIds` / `hasMedia` / `mediaUrl` /
  `homeUrl`).
- `SelfTest.kt`: `runObjectMediaChecks` — the 13 trunk vectors
  ported (version parse + garbage rejection, strict-newer rule,
  entry parse + defaults, response face order with nulls, id
  stability across re-fetch, LLSD payload round-trip, tracker
  apply / pending-apply / pending-drop-on-mismatch /
  pending-drop-on-no-version) plus the bridge planner + stub-Http
  cap-fetch checks (cap 8, 30 s cooldown, stale response applies
  nothing and sets no cooldown).
- This document.

## §1 — The media model (same core, same values)

The WinUI 3 shell consumes the same core surface the bridge does
— no second model, no re-derived values:

- The version string is the ONLY trigger: ObjectUpdate `MediaURL`
  carries `x-mv:<10-digit version>/<update uuid>`. There is NO
  ObjectMedia UDP message (pinned `cf58687`) — the viewer pulls
  the `LLObjectMediaDataClient` HTTP cap, POSTing
  `{object_id, media_version}` and receiving
  `{object_media_data: [LLMediaEntry, ...], media_version}`.
- One entry per face, in texture-index order; a null entry means
  that face has no media. The response version applies only when
  strictly newer than the last fetched — an equal version is a
  re-delivery, not an update.
- The media texture id is NOT server-supplied:
  `LLMediaEntry::getMediaID` lazily generates a viewer-local
  random UUID, used as the key for the media texture the plugin
  writes frames into. A face with media keeps its id across
  re-fetches; a face gaining media gets a fresh one; a face with
  no media gets the null id. No asset fetch ever runs for these
  ids.
- The pending rule: a cap response for an object not yet known is
  cached and applied only when the Full update arrives carrying
  the SAME version string — a newer version, or no version at
  all, drops it.
- Media replaces ONLY base colour and emissive
  (`LLFetchedGLTFMaterial::bind`: `baseColorTex` / `emissiveTex`
  take the media texture when present; normal and
  metallic-roughness have no media branch). The media texture
  reaches `bind` through the draw pools; the face renders via the
  legacy path where the media texture already is the diffuse
  texture. The trunk mapping is `SimObject.mediaTextureIds` — a
  per-face list parallel to `materialIds`, null UUID = no media.
- Playback (video frame updates into the texture) is NOT in this
  chunk — it is session 267's in-flight Android chunk, and the
  WinUI shell does not mirror it until the trunk lands it.

## §2 — Object inspector · media panel (WinUI 3)

The media surface lives in the object inspector, not in Settings
— media belongs to the prim, and the inspector is where a face's
state is read:

- A `MEDIA` section under the face list, one row per face that
  has media (faces without media show no row — the null entry is
  not a row). Each row: face number, the current URL (or the home
  URL when the media has not navigated), the `controls` value
  rendered as STANDARD / MINI, and the auto-play / auto-loop /
  auto-scale / auto-zoom flags as read-only badges.
- The row's URL is text, never a navigation: clicking it does
  NOT open a browser and does NOT start playback (playback is
  not in this chunk). A `COPY URL` button copies the current URL
  to the clipboard; that is the only action in this chunk.
- The inspector reads the tracker's per-face accessors
  (`hasMedia` / `mediaUrl` / `homeUrl`) through the same snapshot
  getters the C-ABI surface will expose (O-M63-2); it never
  reads the cap response directly.
- Empty state: an object with no media faces shows `NO MEDIA`
  in the section header — never a fabricated placeholder URL,
  never a mock entry.

## §3 — The media texture in the Filament view (WinUI 3)

- The renderer resolves the face texture through
  `effectiveBaseColorTexture(pbr, faceTextureId, mediaTextureId)`
  and `effectiveSlotTexture(pbr, slot, mediaTextureId)` — the
  trunk's rule: media wins over material base colour AND over the
  face texture, for base colour and emissive only. The WinUI
  shell's Filament path implements the same two calls against the
  same per-face id list; it does not re-derive the rule.
- A media texture that is still downloading holds the face
  exactly like a base-colour texture still downloading (the
  trunk's `WorldRenderer.refreshTextures` behaviour) — the face
  is not drawn with a wrong texture while the media texture is
  absent.
- The `rebuildGeom` media-preservation rule applies: a face's
  media survives a geometry rebuild only when the face has media
  AND the face texture is a `MEDIA_TEXTURE` (attached by
  `LLViewerMediaTexture::addMediaToFace`).
- Until playback lands (session 267), a face with media shows
  its alt image when `altImageEnable` is set, or the face's
  base-colour texture otherwise — the shell never renders a black
  or test-pattern frame and calls it media.

## §4 — The fetch loop (WinUI 3)

The shell drives the same loop the trunk's `ViewerSession`
drives, through the core once base lands it (until then the
bridge tracker is the reference implementation):

- After an object batch lands, fetch the cap for every object
  whose media version is newer than the last one fetched.
  Bounded to 8 fetches per sync; the next sync picks up the rest.
- One object is never fetched twice at once (in-flight set).
- A failed fetch cools that object down for 30 s; a soft
  failure (unparseable body, response version not newer) sets no
  cooldown.
- Region change clears the tracked state, the pending cache, the
  cooldowns and the last-fetched versions.
- The cap URL comes from the live capability map
  (`capabilities["ObjectMedia"]`); a region without the cap plans
  nothing and the inspector says so instead of claiming no media.

## §5 — File location on Windows

No files on disk in this chunk. The media state is session state
only (tracked objects, pending cache, cooldowns, last-fetched
versions) and dies with the session — same as the trunk, which
persists none of it. If a later chunk persists per-object media preferences, the home
follows the resolved cycle-62 decision (O-M62-2 closed:
executable-relative storage beside `LinkpointWinUI.exe` per
`docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`).

## §6 — What is NOT in this chunk

- Playback: no video frame updates into the texture, no media
  plugin, no CEF/Chromium embed, no audio from media. Session
  267 owns the trunk playback chunk; the WinUI shell mirrors it
  after it lands.
- No media controls: no play / pause / seek / navigate / volume
  UI — the `controls` value is displayed read-only (§2) and the
  `permsInteract` / `permsControl` values are parsed and stored
  but not enforced in any UI yet.
- No whitelist enforcement UI: `whitelistEnable` / `whitelist`
  are parsed and stored; the shell does not block or allow URLs
  on their basis in this chunk.
- No parcel media: `LLParcelMedia` / parcel audio-video is a
  different cap and a different chunk.
- No C-ABI surface yet (O-M63-2, proposed-only): the
  `lp_object_media_*` names, the per-face JSON snapshot getter,
  and the media event kinds are proposed in §8, not claimed.

## §7 — Open items

- O-M63-1 (base landing, the live trigger): base `SimObject`
  carries no `mediaVersion` and `Caps.WANTED` has no
  `ObjectMedia`, so nothing in the live session feeds the
  tracker yet. The base landing (shared-first, per the mirror
  rule) unblocks the live trigger, the session fetch loop, and
  the inspector's live rows. Until then the bridge tracker +
  selftest are the parity reference and the live leg is owed.
- O-M63-2 (C-ABI `lp_object_media_*` names, proposed-only):
  `lp_object_media_json` (per-object face list: face index,
  home/current URL, controls, flags, media texture id),
  `LP_EVENT_OBJECT_MEDIA` (fired when a cap response applies),
  `LP_EVENT_OBJECT_MEDIA_FAILED` (fired when a fetch cools
  down). Names are proposed, not claimed — the claim follows
  the base landing.
- O-M63-3 (playback, session 267): video frame updates into
  the texture, the media plugin boundary, and the
  play/pause/seek surface. Do not start the WinUI playback
  design until the trunk playback chunk lands.
- O-M63-4 (alt image): the `altImageEnable` path shows the
  face's base-colour texture when playback is absent; whether
  the alt image is a distinct texture id or the face texture
  itself is unverified at the trunk — confirm against the
  trunk's playback chunk before building the WinUI alt-image
  path.
- O-M63-5 (live leg on Joe's PC): no live leg — no MSVC/WinUI
  compile here, no live login leg. UNVERIFIED-ON-WINDOWS until
  Joe runs it, against the local OpenSim MoapModule (which
  serves the same cap) first.

## §8 — Verification owed (WinUI shell, Joe-gated)

1. The inspector's `MEDIA` section against a region with a
   media prim (local OpenSim MoapModule first): rows appear per
   media face, URLs match the script's `llSetPrimMediaParams`,
   `COPY URL` copies the current URL.
2. The Filament view: a media face renders its alt image /
   base-colour texture until playback lands, and the media
   texture wins for base colour + emissive once playback lands.
3. The fetch loop: 8-per-sync bound, 30 s cooldown after a
   failed fetch, no duplicate in-flight fetch, region change
   clears the state.
4. The pending rule: a cap response arriving before its object
   applies on Full arrival with a matching version and drops on
   mismatch — observable in the inspector, never faked.
