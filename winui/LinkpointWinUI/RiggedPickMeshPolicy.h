// RiggedPickMeshPolicy.h -- Windows mirror cycle 448, sub-chunk D
// RESIDUAL of Android commit
// 5959400e1f409846bf418f3b11eb1c38b9743f84. Pinned via PAT route
// (gh.py GET, GH_LIMIT=2000000). In scope ONLY: Models.kt residual
// (WornWearable, TeleportHistoryState.recentLocations -- the
// TeleportHistory entry/filter and inventory link-resolution were
// credited in cycle 447 and are NOT re-mirrored here), Hud.kt
// (+36/-22), LlMesh.kt (+38/-3), SceneStore.kt (+17/-4),
// WorldPicker.kt (+23/-15), WorldRenderer.kt (+67/-7) and
// GlesWorldRenderer.kt (+66/-3) twins mirrored ONCE, HudRenderer.kt
// (+13/-3), GlesShaderLibrary.kt (+14/-10) skinning.
// Pure C++ contract: no WinRT/XAML/Filament/GL -- the shell owns
// the WinUI surface, Filament Vulkan scene/material instances and
// the base mingwX64 DLL C ABI calls; decisions, constants and
// exact gate order live here. Contract-only, no live pick/mesh
// surface claimed. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).
// Windows translation: GLSL skinning becomes the Filament material
// skinning contract (same wSum rule); HUD/world picking is mouse
// ray picking in WinUI effective pixels, same geometry constants.

#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::rigged_pick_mesh {

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};
struct Quat {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float w = 1.0f;
};
inline Vec3 add(Vec3 a, Vec3 b) {
    return {a.x + b.x, a.y + b.y, a.z + b.z};
}
inline Vec3 sub(Vec3 a, Vec3 b) {
    return {a.x - b.x, a.y - b.y, a.z - b.z};
}
inline Vec3 scaleVec(Vec3 a, float s) {
    return {a.x * s, a.y * s, a.z * s};
}
inline float dot(Vec3 a, Vec3 b) {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}
inline Vec3 cross(Vec3 a, Vec3 b) {
    return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z,
            a.x * b.y - a.y * b.x};
}
inline Vec3 rotate(Quat q, Vec3 v) {
    const Vec3 u{q.x, q.y, q.z};
    const Vec3 t = scaleVec(cross(u, v), 2.0f);
    return add(add(v, scaleVec(t, q.w)), cross(u, t));
}
inline Quat multiply(Quat a, Quat b) {
    return {a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
            a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
            a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
            a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z};
}
inline float clampFloat(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}
inline float absFloat(float v) {
    return v < 0.0f ? -v : v;
}

// ---- Models.kt residual -------------------------------------------
// data class WornWearable(itemId, assetId, wearableType): one
// classic or BoM wearable currently reported/worn by the simulator.
struct WornWearable {
    std::string itemId;
    std::string assetId;
    int wearableTypeCode = 0;
};
// TeleportHistoryState gains recentLocations (default empty);
// back/forward stacks and canGoBack/canGoForward unchanged (447).
template <typename Entry>
struct TeleportHistoryState {
    std::vector<Entry> backStack;
    std::vector<Entry> forwardStack;
    std::vector<Entry> recentLocations;
    bool canGoBack() const { return !backStack.empty(); }
    bool canGoForward() const { return !forwardStack.empty(); }
};

// ---- Hud.kt --------------------------------------------------------
// Signed 1e-4 scale clamp: |s| < 1e-4 becomes -1e-4 if s < 0 else
// +1e-4 (so zero and tiny positives become +1e-4, tiny negatives
// -1e-4); otherwise s unchanged. Used for BOTH the inverse
// (o = lo/s, d = ld/s) and the forward hudPos reconstruction.
inline float hudClampScale(float s) {
    if (absFloat(s) < 1e-4f) return s < 0.0f ? -1e-4f : 1e-4f;
    return s;
}
struct RayTriangleHit {
    float t = 0.0f;
    float bu = 0.0f;
    float bv = 0.0f;
};
inline std::optional<RayTriangleHit> rayTriangle(Vec3 o, Vec3 d, Vec3 v0,
                                                 Vec3 v1, Vec3 v2) {
    const Vec3 e1 = sub(v1, v0);
    const Vec3 e2 = sub(v2, v0);
    const Vec3 p = cross(d, e2);
    const float det = dot(e1, p);
    if (absFloat(det) < 1e-8f) return std::nullopt;
    const float inv = 1.0f / det;
    const Vec3 tv = sub(o, v0);
    const float bu = dot(tv, p) * inv;
    if (bu < 0.0f || bu > 1.0f) return std::nullopt;
    const Vec3 q = cross(tv, e1);
    const float bv = dot(d, q) * inv;
    if (bv < 0.0f || bu + bv > 1.0f) return std::nullopt;
    const float t = dot(e2, q) * inv;
    if (t < 0.0f) return std::nullopt;
    return RayTriangleHit{t, bu, bv};
}
struct HudFace {
    int faceIndex = 0;
    std::vector<float> positions;
    std::vector<float> uvs;
    std::vector<int> indices;
};
struct HudPrim {
    std::int64_t localId = 0;
    Vec3 scale;
    Vec3 placementPosition;
    Quat placementRotation;
    std::vector<HudFace> faces;
    int appearanceCount = 0;
};
struct HudPick {
    std::int64_t localId = 0;
    int faceIndex = 0;
    Vec3 position;
    float u = 0.0f;
    float v = 0.0f;
    int appearanceIndex = -1; // appearances.getOrNull(faceIndex)
    float depth = 0.0f;
};
// Mesh ray-triangle HUD pick. rel/dir are already in placement-
// local space after the inverse rotation (lo/ld in Hud.kt); origin
// is the HUD-space ray origin. Position/UV index bounds are
// checked per triangle (a bad triangle is skipped, never fatal);
// missing UVs fall back to clamped barycentrics (bu, bv in 0..1);
// depth = hudPos.x - origin.x (ray runs along +x in HUD space);
// best is the strictly smallest depth (first wins ties).
inline std::optional<HudPick> hudPick(const std::vector<HudPrim>& prims,
                                      Vec3 origin, Vec3 rel, Vec3 dir) {
    std::optional<HudPick> best;
    for (const HudPrim& prim : prims) {
        const float sx = hudClampScale(prim.scale.x);
        const float sy = hudClampScale(prim.scale.y);
        const float sz = hudClampScale(prim.scale.z);
        const Vec3 o{rel.x / sx, rel.y / sy, rel.z / sz};
        const Vec3 d{dir.x / sx, dir.y / sy, dir.z / sz};
        for (const HudFace& face : prim.faces) {
            const std::vector<float>& pos = face.positions;
            const std::vector<float>& uv = face.uvs;
            const std::vector<int>& idx = face.indices;
            for (std::size_t i = 0; i + 2 < idx.size(); i += 3) {
                const int i0 = idx[i];
                const int i1 = idx[i + 1];
                const int i2 = idx[i + 2];
                const int a = i0 * 3;
                const int b = i1 * 3;
                const int c = i2 * 3;
                const int posSize = static_cast<int>(pos.size());
                if (!(a >= 0 && b >= 0 && c >= 0 && a + 2 < posSize &&
                      b + 2 < posSize && c + 2 < posSize))
                    continue;
                const std::size_t ua = static_cast<std::size_t>(a);
                const std::size_t ub = static_cast<std::size_t>(b);
                const std::size_t uc = static_cast<std::size_t>(c);
                const Vec3 v0{pos[ua], pos[ua + 1], pos[ua + 2]};
                const Vec3 v1{pos[ub], pos[ub + 1], pos[ub + 2]};
                const Vec3 v2{pos[uc], pos[uc + 1], pos[uc + 2]};
                const std::optional<RayTriangleHit> hit =
                    rayTriangle(o, d, v0, v1, v2);
                if (!hit.has_value()) continue;
                const float w0 = 1.0f - hit->bu - hit->bv;
                const int uv0 = i0 * 2;
                const int uv1 = i1 * 2;
                const int uv2 = i2 * 2;
                const int uvSize = static_cast<int>(uv.size());
                float u = 0.0f;
                float v = 0.0f;
                if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 &&
                    uv0 + 1 < uvSize && uv1 + 1 < uvSize &&
                    uv2 + 1 < uvSize) {
                    u = w0 * uv[static_cast<std::size_t>(uv0)] +
                        hit->bu * uv[static_cast<std::size_t>(uv1)] +
                        hit->bv * uv[static_cast<std::size_t>(uv2)];
                    v = w0 * uv[static_cast<std::size_t>(uv0) + 1] +
                        hit->bu * uv[static_cast<std::size_t>(uv1) + 1] +
                        hit->bv * uv[static_cast<std::size_t>(uv2) + 1];
                } else {
                    u = clampFloat(hit->bu, 0.0f, 1.0f);
                    v = clampFloat(hit->bv, 0.0f, 1.0f);
                }
                const Vec3 local = add(o, scaleVec(d, hit->t));
                const Vec3 hudPos = add(
                    prim.placementPosition,
                    rotate(prim.placementRotation,
                           Vec3{local.x * sx, local.y * sy, local.z * sz}));
                const float depth = hudPos.x - origin.x;
                if (!best.has_value() || depth < best->depth) {
                    HudPick pick;
                    pick.localId = prim.localId;
                    pick.faceIndex = face.faceIndex;
                    pick.position = hudPos;
                    pick.u = u;
                    pick.v = v;
                    pick.appearanceIndex =
                        (face.faceIndex >= 0 &&
                         face.faceIndex < prim.appearanceCount)
                            ? face.faceIndex
                            : -1;
                    pick.depth = depth;
                    best = pick;
                }
            }
        }
    }
    return best;
}

// ---- LlMesh.kt -----------------------------------------------------
using Mat4 = std::array<float, 16>;
// alt_inverse_bind_matrix: invalid (non-16) entries are DROPPED
// (mapNotNull), and the result is kept only if the surviving
// count == joint-names count; otherwise absent. (The primary
// inverse_bind_matrix stays strict: any invalid entry or a size
// mismatch rejects the whole skin -- unchanged, not re-mirrored.)
inline std::optional<std::vector<Mat4>> altInverseBindMatrix(
    const std::vector<std::optional<Mat4>>& entries,
    std::size_t namesSize) {
    std::vector<Mat4> kept;
    for (const std::optional<Mat4>& e : entries)
        if (e.has_value()) kept.push_back(*e);
    if (kept.size() != namesSize) return std::nullopt;
    return kept;
}
// u16 triangle validation: whole triangles only -- a triangle is
// kept iff all three indices < n; a bad index drops its whole
// triangle (no re-packing/shifting); trailing incomplete indices
// are ignored. n <= 0 skips the face entirely.
inline bool llMeshFaceSkipped(int vertexCount) {
    return vertexCount <= 0;
}
inline std::vector<int> validateU16Triangles(
    const std::vector<std::uint16_t>& tris, int vertexCount) {
    std::vector<int> out;
    if (vertexCount <= 0) return out;
    for (std::size_t t = 0; t + 2 < tris.size(); t += 3) {
        const int i0 = static_cast<int>(tris[t]);
        const int i1 = static_cast<int>(tris[t + 1]);
        const int i2 = static_cast<int>(tris[t + 2]);
        if (i0 < vertexCount && i1 < vertexCount && i2 < vertexCount) {
            out.push_back(i0);
            out.push_back(i1);
            out.push_back(i2);
        }
    }
    return out;
}
// u16 position domain decode (context for the normal rule):
// min + u16/65535 * (max-min) per axis.
inline float decodeU16Position(std::uint16_t raw, float lo, float hi) {
    return lo + static_cast<float>(raw) / 65535.0f * (hi - lo);
}
// u16 normals: each component raw/65535*2-1, then NORMALIZED;
// length <= 1e-6 falls back to (0,0,1) exactly.
inline Vec3 decodeU16Normal(std::uint16_t rx, std::uint16_t ry,
                            std::uint16_t rz) {
    const float nx = static_cast<float>(rx) / 65535.0f * 2.0f - 1.0f;
    const float ny = static_cast<float>(ry) / 65535.0f * 2.0f - 1.0f;
    const float nz = static_cast<float>(rz) / 65535.0f * 2.0f - 1.0f;
    const float len = std::sqrt(nx * nx + ny * ny + nz * nz);
    if (len > 1e-6f) return {nx / len, ny / len, nz / len};
    return {0.0f, 0.0f, 1.0f};
}
// Normal block used only when present and >= n*6 bytes; otherwise
// computeNormals(pos, idx) fallback (shell/base owns that math).
inline bool useStoredNormals(bool present, std::size_t byteSize,
                             int vertexCount) {
    return present && vertexCount > 0 &&
           byteSize >= static_cast<std::size_t>(vertexCount) * 6U;
}

// ---- SceneStore.kt -------------------------------------------------
using ChildrenMap = std::map<std::int64_t, std::vector<std::int64_t>>;
// collectLinksetSubtree: visited-set frontier -- root first, BFS
// by childrenByParent; a child id is marked visited BEFORE the
// existence check (a missing child is never revisited and never
// emitted); duplicates/cycles emit each object once. maxDepth is
// the pre-existing frontier depth bound, passed by the caller.
inline std::vector<std::int64_t> collectLinksetSubtree(
    std::int64_t root, const ChildrenMap& children,
    const std::set<std::int64_t>& existing, int maxDepth) {
    std::vector<std::int64_t> out;
    std::set<std::int64_t> visited;
    if (!visited.insert(root).second) return out;
    out.push_back(root);
    std::vector<std::int64_t> frontier{root};
    int depth = 0;
    while (!frontier.empty() && depth < maxDepth) {
        std::vector<std::int64_t> next;
        for (std::int64_t pid : frontier) {
            const auto it = children.find(pid);
            if (it == children.end()) continue;
            for (std::int64_t cid : it->second) {
                if (!visited.insert(cid).second) continue;
                if (existing.find(cid) == existing.end()) continue;
                out.push_back(cid);
                next.push_back(cid);
            }
        }
        frontier = next;
        ++depth;
    }
    return out;
}
// Removal cascade: from the removed object's initial children,
// visited-set frontier removal (spatial index + animesh set) for
// depth++ <= 8, i.e. at most 9 frontier levels; empty initial
// children = nothing. Returns ids in removal order, each once.
inline std::vector<std::int64_t> collectRemovalCascade(
    const std::vector<std::int64_t>& initialChildren,
    const ChildrenMap& children) {
    std::vector<std::int64_t> out;
    if (initialChildren.empty()) return out;
    std::set<std::int64_t> visited;
    std::vector<std::int64_t> frontier = initialChildren;
    int depth = 0;
    while (!frontier.empty() && depth++ <= 8) {
        std::vector<std::int64_t> next;
        for (std::int64_t cid : frontier) {
            if (!visited.insert(cid).second) continue;
            out.push_back(cid);
            const auto it = children.find(cid);
            if (it != children.end())
                next.insert(next.end(), it->second.begin(), it->second.end());
        }
        frontier = next;
    }
    return out;
}

// ---- WorldPicker.kt ------------------------------------------------
// transformProvider seam: provider result wins, but a null
// provider result FALLS BACK to scene.worldTransform (Kotlin
// Elvis chain); both null = candidate skipped.
enum class PickTransformSource { Provider,
                                 SceneWorld,
                                 Skipped };
inline PickTransformSource pickTransformSource(bool hasProvider,
                                               bool providerReturned,
                                               bool sceneReturned) {
    if (hasProvider && providerReturned) return PickTransformSource::Provider;
    if (sceneReturned) return PickTransformSource::SceneWorld;
    return PickTransformSource::Skipped;
}
// isRigged seam for the OBB: never for avatars.
inline bool pickerIsRigged(bool isAvatar, bool hasProvider,
                           bool providerReturned) {
    return !isAvatar && hasProvider && providerReturned;
}
// Half extents: avatar h = scale.z clamped 0.6..4.0,
// (0.32, 0.38, h*0.5); rigged fixed envelope (1.5, 1.5, 1.8);
// else pad 0.65 when |shearX|>1e-4 or |shearY|>1e-4 or
// |radiusOffset|>1e-4 else 0.5, per-axis |scale|*pad floored 0.025.
inline Vec3 pickHalfExtents(bool isAvatar, bool isRigged, Vec3 scale,
                            float shearX, float shearY,
                            float radiusOffset) {
    if (isAvatar) {
        const float h = clampFloat(scale.z, 0.6f, 4.0f);
        return {0.32f, 0.38f, h * 0.5f};
    }
    if (isRigged) return {1.5f, 1.5f, 1.8f};
    const float pad = (absFloat(shearX) > 1e-4f ||
                       absFloat(shearY) > 1e-4f ||
                       absFloat(radiusOffset) > 1e-4f)
                          ? 0.65f
                          : 0.5f;
    const float ex = absFloat(scale.x) * pad;
    const float ey = absFloat(scale.y) * pad;
    const float ez = absFloat(scale.z) * pad;
    return {ex < 0.025f ? 0.025f : ex, ey < 0.025f ? 0.025f : ey,
            ez < 0.025f ? 0.025f : ez};
}
// Triangle-intersection scale: rigged (provider true, re-invoked
// WITHOUT the avatar gate) uses (1,1,1) -- faces arrive pre-skinned
// in avatar space; otherwise the object scale.
inline Vec3 pickTriScale(bool providerRigged, Vec3 scale) {
    return providerRigged ? Vec3{1.0f, 1.0f, 1.0f} : scale;
}

// ---- WorldRenderer / GlesWorldRenderer twins (once) ----------------
// isRiggedMeshObject gate order: avatar or pcode != PRIM -> false;
// no sculpt -> false; sculpt kind != MESH -> false; neither body
// attachment (attach root present, point not HUD) nor Animesh ->
// false; mesh not decoded -> false; else skin present AND some
// face isRigged.
struct RiggedGateInputs {
    bool isAvatar = false;
    bool isPrim = false;
    bool hasSculpt = false;
    bool sculptIsMesh = false;
    bool hasAttachRoot = false;
    bool attachPointIsHud = false;
    bool isAnimesh = false;
    bool meshDecoded = false;
    bool hasSkin = false;
    bool anyFaceRigged = false;
};
inline bool isRiggedMeshObject(const RiggedGateInputs& in) {
    if (in.isAvatar || !in.isPrim) return false;
    if (!in.hasSculpt) return false;
    if (!in.sculptIsMesh) return false;
    const bool isBodyAttach = in.hasAttachRoot && !in.attachPointIsHud;
    if (!isBodyAttach && !in.isAnimesh) return false;
    if (!in.meshDecoded) return false;
    return in.hasSkin && in.anyFaceRigged;
}
// pickTransformForObject: no attach root -> scene world transform;
// HUD attach point -> null (then WorldPicker falls back, above);
// owner missing/not avatar -> scene world transform; owner world
// transform missing -> null; rigged -> owner avatar transform;
// else bone-anchored: finalLocalPos = bonePos + boneRot*relPos,
// finalLocalRot = boneRot*relRot, world = avPos + avRot*local,
// avRot*finalLocalRot. rel is the root's own pos/rot when the
// object IS the root, else relativeTransform (null -> null).
enum class PickTransformKind {
    SceneWorld,
    NullHud,
    NullNoOwnerTransform,
    NullNoRelative,
    AvatarTransform,
    BoneAnchored
};
struct PickTransformInputs {
    bool hasAttachRoot = false;
    bool attachPointIsHud = false;
    bool ownerIsAvatar = false;
    bool ownerTransformPresent = false;
    bool isRigged = false;
    bool isAttachRootItself = false;
    bool relativePresent = false;
};
inline PickTransformKind pickTransformKind(const PickTransformInputs& in) {
    if (!in.hasAttachRoot) return PickTransformKind::SceneWorld;
    if (in.attachPointIsHud) return PickTransformKind::NullHud;
    if (!in.ownerIsAvatar) return PickTransformKind::SceneWorld;
    if (!in.ownerTransformPresent)
        return PickTransformKind::NullNoOwnerTransform;
    if (in.isRigged) return PickTransformKind::AvatarTransform;
    if (!in.isAttachRootItself && !in.relativePresent)
        return PickTransformKind::NullNoRelative;
    return PickTransformKind::BoneAnchored;
}
inline std::pair<Vec3, Quat> boneAnchoredTransform(Vec3 avPos, Quat avRot,
                                                   Vec3 bonePos,
                                                   Quat boneRot, Vec3 relPos,
                                                   Quat relRot) {
    const Vec3 finalLocalPos = add(bonePos, rotate(boneRot, relPos));
    const Quat finalLocalRot = multiply(boneRot, relRot);
    return {add(avPos, rotate(avRot, finalLocalPos)),
            multiply(avRot, finalLocalRot)};
}
// cpuFacesForPick skinning: decoded skin + any rigged face, and
// (body-attach owner avatar OR Animesh) -> skin every face with
// palette(skin, pose(h)); h = owner scale.z, else object scale.z
// clamped 0.5..3.0. Otherwise raw faces. Avatar/non-PRIM/no-mesh
// gates and LOD selection are pre-existing, unchanged.
struct SkinPickDecision {
    bool skinFaces = false;
    float poseHeight = 0.0f;
};
inline SkinPickDecision skinPickDecision(bool hasSkin, bool anyFaceRigged,
                                         bool ownerAvatarPresent,
                                         float ownerScaleZ, bool isAnimesh,
                                         float objectScaleZ) {
    SkinPickDecision d;
    if (!hasSkin || !anyFaceRigged) return d;
    if (!ownerAvatarPresent && !isAnimesh) return d;
    d.skinFaces = true;
    d.poseHeight = ownerAvatarPresent
                       ? ownerScaleZ
                       : clampFloat(objectScaleZ, 0.5f, 3.0f);
    return d;
}
// mediaTextureIds indexed by face.faceIndex (not loop index i),
// out-of-range -> none, NULL_ID sentinel -> none.
inline std::optional<std::string> mediaTextureId(
    const std::vector<std::string>& ids, int faceIndex,
    const std::string& nullId) {
    if (faceIndex < 0 ||
        static_cast<std::size_t>(faceIndex) >= ids.size())
        return std::nullopt;
    const std::string& id = ids[static_cast<std::size_t>(faceIndex)];
    if (id == nullId) return std::nullopt;
    return id;
}
// prim_blend priority, evaluated AFTER the face loop over all
// applied shader paths: HUD never sets priority; else any
// "prim_blend" -> transparent+particles, else opaque world
// (so losing blend restores opaque -- the old per-face set never
// restored it).
enum class RenderPriority { UnchangedHud,
                            TransparentAndParticles,
                            OpaqueWorld };
inline RenderPriority primBlendPriority(
    bool hud, const std::vector<std::string>& appliedShaderPaths) {
    if (hud) return RenderPriority::UnchangedHud;
    for (const std::string& p : appliedShaderPaths)
        if (p == "prim_blend") return RenderPriority::TransparentAndParticles;
    return RenderPriority::OpaqueWorld;
}
// FACE_TO_BAKED_SLOT indexed by face.faceIndex, fallback
// UPPER_BAKED for out-of-range/negative.
inline std::string bakedSlotForFace(
    const std::vector<std::string>& faceToBakedSlot, int faceIndex) {
    if (faceIndex < 0 ||
        static_cast<std::size_t>(faceIndex) >= faceToBakedSlot.size())
        return "UPPER_BAKED";
    return faceToBakedSlot[static_cast<std::size_t>(faceIndex)];
}
// GlesWorldRenderer signature hash gains gpuSkinningEnabled:
// h = h*31 + (enabled ? 1 : 0), after the isAnimesh term.
inline std::int32_t signatureHashSkinningTerm(std::int32_t h,
                                              bool gpuSkinningEnabled) {
    return h * 31 + (gpuSkinningEnabled ? 1 : 0);
}

// ---- HudRenderer.kt ------------------------------------------------
// Faces not ready: incomplete (retry next sync) UNLESS the sculpt
// asset load FAILED (mesh kind -> meshes.failure, else
// sculpts.failure); a failed asset is skipped without marking
// incomplete. No sculpt -> incomplete.
inline bool hudSyncIncomplete(bool facesReady, bool hasSculpt,
                              bool sculptIsMesh, bool meshFailure,
                              bool sculptFailure) {
    if (facesReady) return false;
    const bool failed =
        hasSculpt && (sculptIsMesh ? meshFailure : sculptFailure);
    return !failed;
}
// appearancesFor: empty faces -> empty; size = max(faceIndex,0)+1;
// only in-range face indices assign (negatives skipped).
inline std::vector<int> hudAppearanceFaceIndices(
    const std::vector<int>& faceIndices) {
    if (faceIndices.empty()) return {};
    int maxIdx = faceIndices[0];
    for (int f : faceIndices)
        if (f > maxIdx) maxIdx = f;
    if (maxIdx < 0) maxIdx = 0;
    std::vector<int> apps(static_cast<std::size_t>(maxIdx) + 1U, -1);
    for (int f : faceIndices)
        if (f >= 0 && static_cast<std::size_t>(f) < apps.size())
            apps[static_cast<std::size_t>(f)] = f;
    return apps;
}

// ---- GlesShaderLibrary skinning (ES3 + ES2, same rule) -------------
// Joint index: int(clamp(aJoints + 0.5, 0, MAX_GPU_BONES-1)).
inline int skinJointIndex(float joint, int maxBones) {
    const float c = clampFloat(joint + 0.5f, 0.0f,
                               static_cast<float>(maxBones - 1));
    return static_cast<int>(c);
}
// wSum = sum of weights; wSum > 1e-5 -> weighted bone blend
// DIVIDED by wSum; wSum <= 1e-5 (incl. zero/negative) -> identity.
inline float skinWeightSum(const std::array<float, 4>& w) {
    return w[0] + w[1] + w[2] + w[3];
}
inline Mat4 skinMatrix(const std::array<Mat4, 4>& bones,
                       const std::array<float, 4>& w) {
    const float wSum = skinWeightSum(w);
    Mat4 out{};
    out.fill(0.0f);
    if (wSum <= 1e-5f) {
        out[0] = 1.0f;
        out[5] = 1.0f;
        out[10] = 1.0f;
        out[15] = 1.0f;
        return out;
    }
    for (std::size_t i = 0; i < 16U; ++i) {
        out[i] = (bones[0][i] * w[0] + bones[1][i] * w[1] +
                  bones[2][i] * w[2] + bones[3][i] * w[3]) /
                 wSum;
    }
    return out;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};
inline SelfTestResult runRiggedPickMeshPolicySelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    const auto near = [](float a, float b) {
        return absFloat(a - b) < 1e-5f;
    };
    // Models residual
    const WornWearable worn{"item-1", "asset-1", 4};
    check(worn.itemId == "item-1" && worn.assetId == "asset-1" &&
          worn.wearableTypeCode == 4);
    TeleportHistoryState<std::string> hist;
    check(!hist.canGoBack() && !hist.canGoForward() &&
          hist.recentLocations.empty());
    hist.recentLocations = {"A", "B"};
    hist.backStack = {"X"};
    check(hist.canGoBack() && hist.recentLocations.size() == 2U &&
          hist.recentLocations[1] == "B");
    // Hud scale clamp
    check(near(hudClampScale(0.0f), 1e-4f));
    check(near(hudClampScale(5e-5f), 1e-4f));
    check(near(hudClampScale(-5e-5f), -1e-4f));
    check(near(hudClampScale(1e-4f), 1e-4f));
    check(near(hudClampScale(-0.5f), -0.5f));
    check(near(hudClampScale(2.0f), 2.0f));
    // Hud pick: unit triangle in z=0 plane, ray +x? Use dir -z
    // toward triangle; depth still hudPos.x-origin.x.
    HudPrim prim;
    prim.localId = 7;
    prim.scale = {1.0f, 1.0f, 1.0f};
    prim.placementPosition = {10.0f, 0.0f, 0.0f};
    prim.appearanceCount = 2;
    HudFace face;
    face.faceIndex = 1;
    face.positions = {0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f,
                      0.0f, 1.0f, 0.0f};
    face.uvs = {0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f};
    face.indices = {0, 1, 2, 0, 1, 99}; // bad tri skipped
    prim.faces = {face};
    const auto pick = hudPick({prim}, Vec3{0.0f, 0.0f, 0.0f},
                              Vec3{0.25f, 0.25f, 1.0f},
                              Vec3{0.0f, 0.0f, -1.0f});
    check(pick.has_value() && pick->localId == 7 && pick->faceIndex == 1);
    check(pick.has_value() && near(pick->u, 0.25f) && near(pick->v, 0.25f));
    check(pick.has_value() && near(pick->depth, 10.25f) &&
          pick->appearanceIndex == 1);
    // UV fallback: no uvs -> clamped barycentrics
    HudPrim prim2 = prim;
    prim2.faces[0].uvs.clear();
    prim2.faces[0].indices = {0, 1, 2};
    const auto pick2 = hudPick({prim2}, Vec3{0.0f, 0.0f, 0.0f},
                               Vec3{0.25f, 0.25f, 1.0f},
                               Vec3{0.0f, 0.0f, -1.0f});
    check(pick2.has_value() && near(pick2->u, 0.25f) &&
          near(pick2->v, 0.25f));
    // Miss + appearance out of range
    check(!hudPick({prim}, Vec3{}, Vec3{2.0f, 2.0f, 1.0f},
                   Vec3{0.0f, 0.0f, -1.0f})
               .has_value());
    HudPrim prim3 = prim;
    prim3.appearanceCount = 1;
    prim3.faces[0].indices = {0, 1, 2};
    const auto pick3 = hudPick({prim3}, Vec3{}, Vec3{0.25f, 0.25f, 1.0f},
                               Vec3{0.0f, 0.0f, -1.0f});
    check(pick3.has_value() && pick3->appearanceIndex == -1);
    // LlMesh alt bind matrix
    Mat4 m{};
    m.fill(1.0f);
    const std::vector<std::optional<Mat4>> altOk = {m, std::nullopt, m};
    check(altInverseBindMatrix(altOk, 2U).has_value());
    check(!altInverseBindMatrix(altOk, 3U).has_value());
    check(!altInverseBindMatrix({}, 1U).has_value());
    check(altInverseBindMatrix({}, 0U).has_value());
    // Triangles
    check(llMeshFaceSkipped(0) && llMeshFaceSkipped(-1) &&
          !llMeshFaceSkipped(3));
    const std::vector<int> tris =
        validateU16Triangles({0, 1, 2, 0, 1, 5, 2, 1, 0, 1}, 3);
    check(tris.size() == 6U && tris[3] == 2 && tris[5] == 0);
    check(validateU16Triangles({0, 1, 2}, 0).empty());
    check(near(decodeU16Position(0, -0.5f, 0.5f), -0.5f));
    check(near(decodeU16Position(65535, -0.5f, 0.5f), 0.5f));
    // Normals: max x -> (1,0,0) after normalize of (1,-1,-1)? raw
    // (65535,32768,32768) ~ (1,0,0)
    const Vec3 n1 = decodeU16Normal(65535, 32768, 32768);
    check(n1.x > 0.999f && absFloat(n1.y) < 0.001f);
    const Vec3 n2 = decodeU16Normal(32768, 32768, 32768);
    // Each component ~3.05e-5, length > 1e-6, so it normalizes to
    // (1,1,1)/sqrt(3), NOT the (0,0,1) fallback.
    check(near(n2.x, 0.57735f) && near(n2.y, 0.57735f) &&
          near(n2.z, 0.57735f));
    const Vec3 n3 = decodeU16Normal(0, 0, 65535); // (-1,-1,1)/sqrt3
    check(near(n3.x, -0.57735f) && near(n3.z, 0.57735f));
    check(useStoredNormals(true, 18U, 3) &&
          !useStoredNormals(true, 17U, 3) &&
          !useStoredNormals(false, 100U, 3));
    // SceneStore subtree + removal
    ChildrenMap children;
    children[1] = {2, 3, 2};
    children[2] = {4, 1};
    children[3] = {99};
    const std::set<std::int64_t> existing = {1, 2, 3, 4};
    const std::vector<std::int64_t> sub =
        collectLinksetSubtree(1, children, existing, 8);
    check(sub.size() == 4U && sub[0] == 1 && sub[3] == 4);
    ChildrenMap chain;
    for (std::int64_t i = 1; i < 20; ++i) chain[i] = {i + 1};
    const std::vector<std::int64_t> rem =
        collectRemovalCascade({1}, chain);
    check(rem.size() == 9U && rem[0] == 1 && rem[8] == 9);
    check(collectRemovalCascade({}, chain).empty());
    ChildrenMap cycle;
    cycle[1] = {2};
    cycle[2] = {1, 2};
    check(collectRemovalCascade({1}, cycle).size() == 2U);
    // WorldPicker
    check(pickTransformSource(true, true, false) ==
          PickTransformSource::Provider);
    check(pickTransformSource(true, false, true) ==
          PickTransformSource::SceneWorld);
    check(pickTransformSource(false, false, false) ==
          PickTransformSource::Skipped);
    check(pickerIsRigged(false, true, true) &&
          !pickerIsRigged(true, true, true) &&
          !pickerIsRigged(false, false, true));
    const Vec3 av = pickHalfExtents(true, false, Vec3{0.0f, 0.0f, 10.0f},
                                    0.0f, 0.0f, 0.0f);
    check(near(av.x, 0.32f) && near(av.y, 0.38f) && near(av.z, 2.0f));
    const Vec3 avLo = pickHalfExtents(true, false, Vec3{0.0f, 0.0f, 0.1f},
                                      0.0f, 0.0f, 0.0f);
    check(near(avLo.z, 0.3f));
    const Vec3 rig = pickHalfExtents(false, true, Vec3{9.0f, 9.0f, 9.0f},
                                     0.0f, 0.0f, 0.0f);
    check(near(rig.x, 1.5f) && near(rig.z, 1.8f));
    const Vec3 plain = pickHalfExtents(false, false, Vec3{2.0f, 0.01f, 4.0f},
                                       0.0f, 0.0f, 0.0f);
    check(near(plain.x, 1.0f) && near(plain.y, 0.025f) &&
          near(plain.z, 2.0f));
    const Vec3 sheared =
        pickHalfExtents(false, false, Vec3{2.0f, 2.0f, 2.0f}, 0.001f,
                        0.0f, 0.0f);
    check(near(sheared.x, 1.3f));
    const Vec3 edge = pickHalfExtents(false, false, Vec3{2.0f, 2.0f, 2.0f},
                                      1e-4f, 0.0f, 0.0f);
    check(near(edge.x, 1.0f)); // strictly greater than 1e-4
    const Vec3 ts = pickTriScale(true, Vec3{2.0f, 3.0f, 4.0f});
    check(near(ts.x, 1.0f) && near(ts.z, 1.0f));
    check(near(pickTriScale(false, Vec3{2.0f, 3.0f, 4.0f}).y, 3.0f));
    // Renderer twins
    RiggedGateInputs gate;
    gate.isPrim = true;
    gate.hasSculpt = true;
    gate.sculptIsMesh = true;
    gate.hasAttachRoot = true;
    gate.meshDecoded = true;
    gate.hasSkin = true;
    gate.anyFaceRigged = true;
    check(isRiggedMeshObject(gate));
    RiggedGateInputs g2 = gate;
    g2.attachPointIsHud = true;
    check(!isRiggedMeshObject(g2));
    g2.isAnimesh = true;
    check(isRiggedMeshObject(g2));
    RiggedGateInputs g3 = gate;
    g3.isAvatar = true;
    check(!isRiggedMeshObject(g3));
    RiggedGateInputs g4 = gate;
    g4.hasSkin = false;
    check(!isRiggedMeshObject(g4));
    PickTransformInputs pt;
    check(pickTransformKind(pt) == PickTransformKind::SceneWorld);
    pt.hasAttachRoot = true;
    pt.attachPointIsHud = true;
    check(pickTransformKind(pt) == PickTransformKind::NullHud);
    pt.attachPointIsHud = false;
    check(pickTransformKind(pt) == PickTransformKind::SceneWorld);
    pt.ownerIsAvatar = true;
    check(pickTransformKind(pt) ==
          PickTransformKind::NullNoOwnerTransform);
    pt.ownerTransformPresent = true;
    pt.isRigged = true;
    check(pickTransformKind(pt) == PickTransformKind::AvatarTransform);
    pt.isRigged = false;
    check(pickTransformKind(pt) == PickTransformKind::NullNoRelative);
    pt.relativePresent = true;
    check(pickTransformKind(pt) == PickTransformKind::BoneAnchored);
    const auto anchored = boneAnchoredTransform(
        Vec3{10.0f, 0.0f, 0.0f}, Quat{}, Vec3{0.0f, 0.0f, 1.0f}, Quat{},
        Vec3{0.5f, 0.0f, 0.0f}, Quat{});
    check(near(anchored.first.x, 10.5f) && near(anchored.first.z, 1.0f));
    check(skinPickDecision(true, true, true, 1.9f, false, 9.0f).skinFaces);
    check(near(skinPickDecision(true, true, true, 1.9f, false, 9.0f)
                   .poseHeight,
               1.9f));
    check(near(skinPickDecision(true, true, false, 0.0f, true, 9.0f)
                   .poseHeight,
               3.0f));
    check(near(skinPickDecision(true, true, false, 0.0f, true, 0.1f)
                   .poseHeight,
               0.5f));
    check(!skinPickDecision(true, true, false, 0.0f, false, 1.0f)
               .skinFaces);
    check(!skinPickDecision(false, true, true, 1.0f, false, 1.0f)
               .skinFaces);
    const std::vector<std::string> media = {"a", "NULL", "c"};
    check(mediaTextureId(media, 2, "NULL").value_or("") == "c");
    check(!mediaTextureId(media, 1, "NULL").has_value());
    check(!mediaTextureId(media, 5, "NULL").has_value());
    check(!mediaTextureId(media, -1, "NULL").has_value());
    check(primBlendPriority(true, {"prim_blend"}) ==
          RenderPriority::UnchangedHud);
    check(primBlendPriority(false, {"prim", "prim_blend"}) ==
          RenderPriority::TransparentAndParticles);
    check(primBlendPriority(false, {"prim"}) ==
          RenderPriority::OpaqueWorld);
    check(primBlendPriority(false, {}) == RenderPriority::OpaqueWorld);
    const std::vector<std::string> slots = {"HEAD", "UPPER"};
    check(bakedSlotForFace(slots, 0) == "HEAD");
    check(bakedSlotForFace(slots, 9) == "UPPER_BAKED");
    check(bakedSlotForFace(slots, -1) == "UPPER_BAKED");
    check(signatureHashSkinningTerm(10, true) == 311);
    check(signatureHashSkinningTerm(10, false) == 310);
    // HudRenderer
    check(!hudSyncIncomplete(true, false, false, false, false));
    check(hudSyncIncomplete(false, false, false, false, false));
    check(!hudSyncIncomplete(false, true, true, true, false));
    check(hudSyncIncomplete(false, true, true, false, true));
    check(!hudSyncIncomplete(false, true, false, false, true));
    check(hudAppearanceFaceIndices({}).empty());
    const std::vector<int> apps = hudAppearanceFaceIndices({2, 0, -1});
    check(apps.size() == 3U && apps[0] == 0 && apps[1] == -1 &&
          apps[2] == 2);
    const std::vector<int> appsNeg = hudAppearanceFaceIndices({-2});
    check(appsNeg.size() == 1U && appsNeg[0] == -1);
    // Shader skinning
    check(skinJointIndex(2.4f, 64) == 2);
    check(skinJointIndex(2.6f, 64) == 3);
    check(skinJointIndex(999.0f, 64) == 63);
    check(skinJointIndex(-5.0f, 64) == 0);
    std::array<Mat4, 4> bones{};
    for (Mat4& b : bones) b.fill(0.0f);
    bones[0][0] = 2.0f;
    bones[1][0] = 4.0f;
    const Mat4 blended =
        skinMatrix(bones, std::array<float, 4>{1.0f, 1.0f, 0.0f, 0.0f});
    check(near(blended[0], 3.0f)); // (2+4)/2 normalized
    const Mat4 ident =
        skinMatrix(bones, std::array<float, 4>{0.0f, 0.0f, 0.0f, 0.0f});
    check(near(ident[0], 1.0f) && near(ident[5], 1.0f) &&
          near(ident[1], 0.0f));
    const Mat4 tiny = skinMatrix(
        bones, std::array<float, 4>{1e-5f, 0.0f, 0.0f, 0.0f});
    check(near(tiny[0], 1.0f) && near(tiny[10], 1.0f));
    const Mat4 neg = skinMatrix(
        bones, std::array<float, 4>{-1.0f, 0.0f, 0.0f, 0.0f});
    check(near(neg[15], 1.0f));
    check(near(skinWeightSum(std::array<float, 4>{0.25f, 0.25f, 0.25f,
                                                  0.25f}),
               1.0f));
    return r;
}

} // namespace linkpoint::rigged_pick_mesh
