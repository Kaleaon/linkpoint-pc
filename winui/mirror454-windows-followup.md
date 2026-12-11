# Mirror cycle 454 — Windows follow-up (pose/rigged-skinning unify)

Target: Android PR #112, merge
`ea17f1bc7adc0f76b8274e2ca9ba13510a8869eb`, head
`5649be4414929d15eaa4b9b8e1b74b704997b046` "Unify pose
coordination and rigged skinning across Filament and GLES
renderers" (5 files, +412/-630), extracted via the PAT route
(`gh.py GET pulls/112` + `pulls/112/files`, GH_LIMIT large).

## What PR #112 actually is

A deduplication plus two GLES parity fixes, not new skinning
math:

- One `SharedAvatarPoseCoordinator` owns pose state;
  `AvatarRenderer` delegates and deletes its duplicate
  coordinator (-506 lines there). `uploadBonePalette` reuses
  `coordinator.flattenBonePalette`.
- Poser parity: coordinator `selfPoserOverrides` with a
  change-detecting setter marking every tracked avatar state
  `overridesDirty` (same map = no dirty); both `computePose`
  calls pass poser overrides for the self avatar only.
  `GlesWorldRenderer.avatarPoseState` forwards on change via
  `AvatarPoser.toQuaternionMap(value)`.
- Indexed `updatePoses(scene)` tracks Animesh only when
  `sculpt?.kind == SculptKind.MESH`.
- Unified `buildRiggedFaces` / `reskinRiggedIfNeeded`
  (owner + isAnimesh), `resolveRiggedPose` (Animesh fallback
  scaleZ coerced 0.5..3, avatar/no-owner uncoerced), reskin
  guard order skin -> state -> jellyDolled (avatar
  attachments only) -> revision -> GPU palette -> CPU
  face-count equality. GLES gains the missing jellyDolled
  guard; its update invalidates the draw cache.
- `WorldRenderer.buildRiggedOrStaticMeshDrawn` +
  `reskinRiggedIfWithinDistance` unify attachment/Animesh
  setup and the distance gate (GPU vs CPU limit, `<=`).

## Windows audit

Credited, not re-mirrored: cycle-429 `GpuSkinningPolicy.h`
(PR #73 GPU variants/caps/strides), cycle-448
`RiggedPickMeshPolicy.h`, bridge `PoserPanel.kt` (core-owned
poser model; no second pose coordinator exists to delete).
The WinUI shell has no live Filament renderer surface yet, so
there is no live wiring to unify — claiming any would be
fake parity.

Landed this cycle:

- `winui/LinkpointWinUI/PoseRiggedUnifyPolicy.h` (new,
  registered in vcxproj + filters): contract encoding the
  exact PR #112 decisions above — poser setter/self-only/
  change-only forwarding, MESH-only Animesh tracking,
  pose resolution + clamp, Filament and GLES reskin guard
  orders, distance gate, rigged-or-static setup plan
  (priority/peek/boneCount/attachment-field forcing/applied
  revision), bone scratch/buffer reuse thresholds — with
  self-test vectors. Windows parameters: one Filament/Vulkan
  path, so the parity rule is one coordinator with poser +
  jelly guards present from day one; no GLES twin to copy.

## Catch-up

- Push: local stack only (Shout-fix re-chain onto pc remote
  `9637acf8` + signer gate, Joe-gated) — not pushed.
- MSVC/WinUI compile: none here — UNVERIFIED-ON-WINDOWS.
- When the WinUI renderer lands over the base C ABI (U-67),
  it must consume this contract (single coordinator, guards
  in the pinned order) and add live poser/jelly vectors.
