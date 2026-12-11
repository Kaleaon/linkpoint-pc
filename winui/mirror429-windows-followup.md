# Mirror cycle 429 — Windows follow-up (PR73 GPU skinning)

Target: Android PR #73 merge
`bc125f746fff99584c5265a09986681705402681` "Enable GPU skinning
for alpha/BoM/fullbright/Bento meshes and eliminate dynamic
vertex buffer churn" (19 files, +1591/-162), pinned via the PAT
route (gh_read/gh_commit, uppercase GET, GH_LIMIT=1000000) plus
`WorldRenderOptimization.kt` read at that commit for
`shouldHideTransparentFace` / `canUseOpaqueGpuSkinning`.

## Android semantics pinned

- New materials `prim_lit_skinned_mask` (lit, masked,
  maskThreshold 0.5, requires uv0/tangents/boneIndices/
  boneWeights; baseColor/metallic/roughness/emissive/glow/UV
  transform/normal/MR/emissive maps) and `prim_unlit_skinned`
  (unlit, transparent, depthWrite false, same requires;
  uColor/uLightDir/uLightColor/uAmbientColor/uGlow/uUseTexture/
  uFullbright/uUvXform/uRotation/uTexture), joining opaque
  `prim_lit_skinned`. Copies land in both
  `app/src/main/assets/materials/` and root `materials/`.
- Eligibility (`faceRequiresCpuSkinning`, exact order): hidden
  (invisible texture, or non-PBR-opaque alpha <= 0.01, or
  non-BoM fully-transparent texture) -> masked variant; BoM
  (translucent non-PBR-opaque alpha < 0.99 -> unlit; alpha
  texture not fully transparent -> masked; else lit, evaluated
  before fullbright); fullbright -> unlit; PBR MASK (glow > 0
  -> unlit, else masked), BLEND -> unlit, OPAQUE (alpha < 0.99
  or alpha texture -> unlit, else lit). CPU skinning only when
  the needed masked/unlit variant failed to compile. Defaults:
  alphaMode null (non-PBR), glow 0, both shaders assumed present.
- Bone cap 255 on the Filament path (boneCount 1..255, maxIdx
  coerced 0..255); `SharedGeometryKey.RiggedMesh` gains
  `maxBonesLimit` (default 255); system-body geometry keyed by
  asset `00000000-0000-4000-8000-0000a0a7a700`, lod "body".
  `MeshSkinner.compactFaceJoints` (core AvatarRig +109,
  base-candidate — U-67 in flight, base untouched here) remaps
  weighted joints (weight > 1e-6, in-range) first-seen into a
  compact local palette; null when unrigged, cap <= 0, or the
  face references > maxBones joints (that face stays CPU);
  zero weighted joints -> single joint 0;
  `flattenCompactedPalette` gathers 16 floats/bone column-major.
  GLES caps (56 ES3 / 24 ES2) are Android-only; intent only.
- Cache keys: `LitSkinnedMaterialKey` gains `masked`/`cutoff`
  (opaque false/0; `ofMasked` cutoff, default 0.5, hidden
  faces 1.0 with INVISIBLE_APPEARANCE); new
  `UnlitSkinnedMaterialKey` (colour/glow/fullbright/texture/UV
  transform/doubleSided); separate LIT_SKINNED_MASKED /
  UNLIT_SKINNED instance caches, light updates and teardown
  cover them; null material = CPU fallback, never opaque swap.
- System avatar body GPU-skins iff gpuSkinningEnabled &&
  prim_lit_skinned && prim_lit_skinned_mask present; initial
  palette uploaded at build; pose updates revision-gated and
  palette-only (no VB rewrite), CPU reskin remains fallback.
  Blend-face detection includes `prim_unlit_skinned`.
- Dynamic VB churn: per-face pair of persistent direct buffers
  alternated (xor 1), realloc only when capacity < byteCount,
  zero steady-state allocations; stride 28 B (pos + tangent
  quat SHORT4 + uv), skin stride 20 B; pure-code tangent-quat
  packing (no JNI SurfaceOrientation), qw strictly positive
  after SNORM16 quantisation; bounds half-extents floored 1e-4;
  update only when vertex count matches and > 0.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/GpuSkinningPolicy.h` — header-only C++
  contract in Windows parameters: eligibility/routing, bone
  cap + gates, joint compaction + palette gather, lit/unlit
  skinned cache keys + rigged-mesh geometry key, material
  descriptors, dynamic buffer pair, tangent-quat packing,
  dynamic vertex packing, pose-update routing, self-test.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

The WinUI shell has no avatar/Filament render surface yet, so
this is contract + vectors only, honestly labelled; no live
wiring is claimed and no .mat files were copied into a tree
that cannot compile them yet.

## Windows translation (not an Android/GLES copy)

Filament Vulkan on desktop: compile the two .mat variants
as-is (same parameters/requires), route every rigged face by
`requiredVariant()`, upload bind-pose geometry once with bone
indices/weights, per-frame upload only bone palettes
(`setBonesAsMatrices` analogue), compact per-face palettes
when a Bento skeleton exceeds the backend limit, and keep the
alternating staging pair for the remaining CPU-skinned/flex
faces. A missing masked/unlit variant degrades that face to
CPU skinning — never to an opaque substitute.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of
the header self-test via the fixed `sweep.py`; `git diff
--check` clean; scratch cleaned. UNVERIFIED-ON-WINDOWS (no
MSVC/WinUI compile).

Catch-up: wire into the WinUI Filament renderer when the
avatar surface lands (compile .mat variants for Vulkan, bone
palette upload, material caches), MSVC compile; Windows push
still gated on Shout-fix re-chain onto `9637acf8` + unsigned
signer gate (Windows loop owns it).
