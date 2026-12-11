# Mirror cycle 448 — Windows follow-up (Android 5959400e, sub-chunk D residual)

Target: Android commit `5959400e1f409846bf418f3b11eb1c38b9743f84`,
sub-chunk D RESIDUAL only. TeleportHistory entry/filter and
inventory link-resolution were credited in cycle 447 and are not
re-mirrored. In scope: `Models.kt` residual (WornWearable,
TeleportHistoryState.recentLocations), `Hud.kt` (+36/-22),
`LlMesh.kt` (+38/-3), `SceneStore.kt` (+17/-4), `WorldPicker.kt`
(+23/-15), `WorldRenderer.kt` (+67/-7) + `GlesWorldRenderer.kt`
(+66/-3) twins mirrored once, `HudRenderer.kt` (+13/-3),
`GlesShaderLibrary.kt` (+14/-10).

Landed locally as `winui/LinkpointWinUI/RiggedPickMeshPolicy.h`
(pure C++ contract, no WinRT/XAML/Filament/GL; shell owns the
WinUI surface, Filament Vulkan instances, base C ABI calls).
Registered in vcxproj + filters. Contract-only: no live
pick/mesh/HUD surface on Windows yet, no wiring claimed.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Not pushed:
Shout-fix re-chain onto pc head `9637acf8` + signer gate pending
(Windows loop owns it).

Covered: WornWearable + recentLocations (default empty);
HUD signed 1e-4 scale clamp (both directions), mesh
ray-triangle pick with per-triangle position/UV bounds checks,
barycentric UV with clamped-barycentric fallback, depth =
hudPos.x - origin.x, strictly-smallest-depth best;
LlMesh alt_inverse_bind_matrix kept only when surviving
(mapNotNull) count == joint-names count, whole-triangle u16
validation (bad index drops its triangle, no re-packing,
n<=0 skips face), u16 normals /65535*2-1 normalized with
len<=1e-6 -> (0,0,1), stored-normals >= n*6 gate;
SceneStore visited-set linkset frontier (visited marked before
existence check) and removal cascade depth++ <= 8 (9 levels);
WorldPicker transform/isRigged seams (null provider result
falls back to scene transform — Elvis quirk preserved),
avatar half extents h clamp 0.6..4.0 / (0.32,0.38,h*0.5),
rigged envelope (1.5,1.5,1.8), pad 0.65 vs 0.5 on
shear/radiusOffset > 1e-4, 0.025 floor, rigged triScale
(1,1,1); renderer twins once: isRiggedMeshObject gate order,
pickTransformForObject (HUD null, owner/rigged/bone-anchored),
cpuFaces skinning decision + pose height (owner scale.z else
object scale.z clamp 0.5..3.0), mediaTextureIds by faceIndex
with NULL_ID drop, prim_blend priority after the face loop
(HUD unchanged, blend -> transparent+particles, else opaque
restore), FACE_TO_BAKED_SLOT by faceIndex fallback
UPPER_BAKED, GLES signature hash gpuSkinningEnabled term;
HudRenderer failed-asset incomplete rule (mesh vs sculpt
failure stores) and appearancesFor bounds; shader skinning
joint clamp +0.5 / 0..MAX-1, wSum normalize, wSum <= 1e-5
identity (ES3 and ES2 same rule, translated to the Filament
material skinning contract).

Catch-up: live WinUI/Filament wiring of rigged picking, HUD
pick, mesh decode and skinning over base C ABI (U-67), MSVC
compile, push re-chain/signer.
