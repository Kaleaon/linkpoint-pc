# Mirror cycle 60 — Windows piece follow-up (Phase 4 live material editor)

Bridge piece LANDED (this cycle, Kaleaon/linkpoint-pc): the live material
editor state model + the session commit verb (bridge-side) + the bridge
floater/panel UI + 18 new `--selftest` checks (runMaterialEditorChecks,
a 1:1 port of the trunk's MaterialEditorTest 18/18). UNVERIFIED-ON-WINDOWS
until Joe runs it — no MSVC/WinUI compile here, no live leg is claimed
anywhere in this cycle.

Trunk source (Linkpoint-Android remote main 80e6d7ed, sessions 263/264):
`core/scene/MaterialEditor.kt` (263 lines) + `ViewerSession.commitFaceMaterialEdit`
(+32) + `MaterialEditorTest` 18/18. Capture note:
`~/workspace/goals/linkpoint-viewer-new-version-continual-development/hidden_files/material-editor-s263.md`.
Spec pinned cf58687 (spec-capture browser-task:210ee9da, sessions 263).

## §1 — What the bridge landed

| Piece | Contents |
|---|---|
| `MaterialEditor.kt` (new) | Full port of the trunk state model, same semantics, base types: `BLANK_MATERIAL_ASSET_ID` (`968cbad0-4dad-d64e-71b5-72bf13ad051a`, full value verified against the trunk), `MaterialFaceState`, `EditorField` (D_* dirty bits), `MaterialEdit` sealed interface, `MaterialEditorState` (`editable` / `hasUnsavedChanges` / `transparency`), `alphaFromTransparency` / `transparencyFromAlpha`, `ResolvedPbr.toGltfMaterial()`, `resolveEditorState`, `applyEdit`, `buildOverrideDocument` (dirty gate), `MaterialEditCommitter` (the commit verb + `mOverrideInProgress` guard, bridge-side — see §2) |
| `MaterialEditorPanel.kt` (new) | Swing panel: object UUID + face index typed by hand (no selection model exists yet), Load face, all eleven editor fields as spinners/sliders/combo/checkbox/text fields; EVERY control commit live-commits (queue + immediate flush), no Apply/OK; controls disabled when the face is not editable; the panel states its honest limits on itself |
| `Main.kt` | "Material editor" tab in the session window, after "Photo tools" (`MaterialEditorPanel(session, appScope)`) |
| `SelfTest.kt` | `runMaterialEditorChecks()` — the 18 trunk tests ported 1:1, called from `run()` |
| This file | The WinUI 3 native-shell follow-up spec (§3–§9) |

## §2 — Base adaptations (same semantics, different types)

The bridge compiles against linkpoint-base, not the Android core, so the
port is adapted — recorded here so a later diff against the trunk is not
mistaken for drift:

- `java.util.UUID` → `app.linkpoint.base.Uuid`; `Llsd.NIL_UUID` is the
  base's `Uuid.ZERO`. Same 128-bit values throughout.
- The base's `ResolvedPbr.textures` is `Map<TextureSlot, Uuid?>` (every slot
  present, null = no texture) where the trunk's is a sparse map;
  `toGltfMaterial()` drops the null entries, so the resulting
  `GltfMaterial` matches the trunk shape exactly.
- The base's `TextureSlot` carries an extra OCCLUSION slot the trunk does
  not have; it flows through untouched (the base's own `toGltfJson` owns its
  serialisation) and the editor never edits it. The panel's texture-commit
  switch returns early on OCCLUSION rather than inventing an edit.
- The base's `AlphaMode` order is OPAQUE, MASK, BLEND (the trunk's is
  OPAQUE, BLEND, MASK); nothing in the editor depends on ordinal order.

## §3 — What the base does NOT have (base follow-up, not faked)

Verified this cycle by grep against base-seed local 9ab9dd4 (remote
f251ca87): the base's `ViewerSession` has `queueFaceMaterialModify` /
`queueFaceMaterialClear` / `queueFaceMaterialApply` /
`flushMaterialUpdates` / `resolveFaceMaterial` / `requestFaceMaterial`,
but NO `commitFaceMaterialEdit` and NO in-flight guard. The commit verb
therefore lives bridge-side as `MaterialEditCommitter` — it calls the
base's queue + flush verbs and owns the guard itself. When the base lands
its own commit verb (a base follow-up for the mirror job, gated on the
Session 2 flag clearing + the U-67/U-52 work in flight there), the bridge
committer becomes a thin call-through and the guard moves down with it.
Do NOT duplicate the guard in both places once the base has one.

The base also has no material-editor half of any other kind — no
`MaterialEditor.kt` in `src/commonMain/kotlin/app/linkpoint/core/scene/`.
The state model is bridge-only until a base landing carries it (the
mirror job's call, not this cycle's).

## §4 — Spec rules carried (pinned cf58687, do not re-decide)

- Separate single-instance `live_material_editor` floater
  (`LLMaterialEditor`), NOT a Build-floater tab.
- Live edits send on EVERY control commit (applyToSelection → queueModify
  → flushUpdates, llmaterialeditor.cpp:3354-3406/:3330/:3380); no Apply/OK.
- Payload is a FULL merged override document per face (asJSON), dirty-flag
  merged — NOT the compact getOverrideLLSD encoding.
- No-material / blank sentinel → defaults shown + controls disabled.
- Writes fan out to every selected face (the viewer); the bridge writes
  the ONE face named (no selection exists yet — see §6).
- Object tab is MultipleObjectUpdate UDP — a later chunk, NOT built here.
- Recorded deviation, carried from the trunk (design §6): the editor emits
  the full merged display document, so an edit freezes the displayed base
  values for untouched fields into the override; whether the viewer's asJSON
  omits non-overridden fields was NOT pinned by the spec-capture, so a
  presence-aware serializer is a queued follow-up, not guessed here.

## §5 — The WinUI 3 shell translation (spec note, not a build)

The bridge panel is the parity reference; the native shell translates it
to Windows parameters, never copies the Swing code:

- Window: a single-instance WinUI 3 window (the `live_material_editor`
  floater), opened from the Build window's Texture tab PBR mode; desktop
  multi-window rules apply (resizable, taskbar entry, Alt-Tab visible).
- Input: keyboard-first — Tab order follows the field order in §1; Enter
  in the object field loads the face; sliders commit on release, spinners
  on change, text fields on Enter; every control is reachable without a
  pointer (the shell's keyboard-operability rule from the scene-hotspot
  fix applies here too).
- Controls: the same eleven fields, in the same order, with the same
  clamps (factors / alpha / transparency 0–100, cutoff 0–1); texture slots
  take UUID text with a Clear action; the state line shows the face state
  (NO_MATERIAL / BLANK / BASE_ONLY / OVERRIDE) and the dirty state.
- Live behaviour: identical — every control commit queues the merged
  override document and flushes immediately; while a commit is in flight
  the panel refuses a second commit and drops re-resolves (the
  `mOverrideInProgress` rule); a failed commit keeps the edit locally and
  reports it, never silently drops it.
- Disabled state: no-material / blank faces show defaults with every
  control disabled, exactly as the bridge panel does.
- Theming: LCARS labelling per the study (panel title
  `MATERIAL EDITOR · <code>` — the code is Joe's call, not assigned here;
  do NOT invent a screen code), Ktheme tokens, no flavour text.

## §6 — Honest limits (carried, not hidden)

- No object-selection model / no build UI exists yet — the editor takes
  objectId+side as input; selection/picking is a separate prerequisite
  chunk. The bridge panel takes a typed UUID + face; the WinUI shell
  does the same until picking lands. Do NOT invent a selection.
- Live OpenSim proof unattempted (ModifyMaterialParams support unknown;
  the 0x80 echo verdict is still blocked by the sandbox sim-side UDP-send
  rule, s190); on-screen look unverified (no device).
- Server echo not consumed as confirmation.
- The bridge panel resolves the face from the session's scene store
  (`findByFullId` → 0x80 `materialIds` → `materialFetcher.peek` →
  `scene.overridesFor`); if the base asset has not arrived it starts the
  fetch and asks the user to re-load — it never shows a half-resolved
  material as final.

## §7 — C-ABI surface

0 new C-ABI names this cycle. Verified: no `lp_material*` name exists in
pc-seed `app/src/main/native/` or `docs/` — the commit rides the bridge's
own session object, not the C boundary. When the WinUI shell needs the
editor through the C-ABI (it will — the native shell cannot call the
bridge's Kotlin panel), the C-ABI chunk adds the verbs then: a resolve
snapshot getter (`lp_material_editor_json`, mirroring the state shape) +
a commit action (`lp_commit_material_edit`) + the in-flight event, on the
session-window-spec pattern (events + JSON snapshots, caller-buffer
pattern). That chunk is a follow-up, not this cycle's — do NOT invent the
names or numbers here.

## §8 — Verification (this cycle)

Isolated scratch build (see `hidden_files/mirror60-verify-build.log`):
point-in-time base snapshot + working tree, own output dir, all `.deps`
jars already present, ZERO downloads. Full-tree kotlinc compile + `--selftest`
run; exact pass/fail counts in the log. No MSVC/WinUI compile here — label
UNVERIFIED-ON-WINDOWS. No live-socket tests. Local OpenSim probe: HTTP 404
on GET `/` (grid listening, expected).

## §9 — Open items

- O-M60-1: base `commitFaceMaterialEdit` + in-flight guard (base
  follow-up; bridge committer becomes a call-through when it lands).
- O-M60-2: presence-aware override serializer (trunk deviation, §4) —
  the trunk owns the call; the bridge follows it, does not originate it.
- O-M60-3: object selection / picking prerequisite chunk (the editor's
  input is typed UUID + face until it lands).
- O-M60-4: C-ABI material-editor verbs (`lp_material_editor_json` /
  `lp_commit_material_edit` + in-flight event — names PROPOSED-ONLY,
  §7) for the WinUI shell.
- O-M60-5: live leg on Joe's PC (ModifyMaterialParams support, on-screen
  look, server-echo behaviour).
- O-M60-6: WinUI 3 window build per §5 (this file is the spec; the shell
  half is not built here).
