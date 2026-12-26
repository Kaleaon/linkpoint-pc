// GpuSkinningPolicy.h — Windows mirror of Android PR #73
// bc125f746fff99584c5265a09986681705402681 "Enable GPU skinning for
// alpha/BoM/fullbright/Bento meshes and eliminate dynamic vertex
// buffer churn" (19 files, +1591/-162), mirror cycle 429.
//
// Android semantics pinned from the bc125f74 diff via the PAT route:
//  - New Filament materials prim_lit_skinned_mask (lit, masked,
//    maskThreshold 0.5, requires uv0/tangents/boneIndices/
//    boneWeights) and prim_unlit_skinned (unlit, transparent,
//    depthWrite false, same requires, uFullbright/uGlow params),
//    joining the pre-existing opaque prim_lit_skinned. With all
//    three, opaque, hidden, BoM, alpha-cutout, alpha-blended, PBR
//    MASK/BLEND and fullbright rigged faces ALL stay GPU-skinned;
//    a face falls back to CPU skinning only when the specific
//    skinned variant it needs failed to compile / is unavailable
//    (WorldRenderOptimization.faceRequiresCpuSkinning, exact order
//    below: hidden -> BoM -> fullbright -> PBR alpha mode).
//  - Bone cap: Filament path boneCount in 1..255 (ubyte bone
//    indices, maxIdx = boneCount-1 coerced 0..255); rigged
//    geometry cache key gains maxBonesLimit (default 255).
//    AvatarRig.MeshSkinner.compactFaceJoints remaps a face's
//    weighted joints (weight > 1e-6) into a compact 0..N-1 local
//    palette so Bento / system-body faces whose whole skeleton
//    exceeds a backend uniform limit (GLES intent: 56 on ES 3.0,
//    24 on ES 2.0 — Android-only numbers, translated as the
//    maxBones parameter, not copied as Windows limits) still
//    GPU-skin when the face itself references <= maxBones joints;
//    otherwise that face stays CPU-skinned. Zero weighted joints
//    compacts to the single joint 0. flattenCompactedPalette
//    gathers active joints column-major, 16 floats per bone.
//  - Material cache keys: LitSkinnedMaterialKey gains masked +
//    cutoff (opaque form masked=false/cutoff=0; masked form via
//    ofMasked, cutoff default 0.5, hidden/invisible faces 1.0);
//    new UnlitSkinnedMaterialKey (colour, glow, fullbright,
//    texture, UV transform, doubleSided). Separate instance
//    caches per kind (LIT_SKINNED / LIT_SKINNED_MASKED /
//    UNLIT_SKINNED); a null material (compile failure) is the
//    CPU-fallback signal, never a silent opaque substitute.
//  - System avatar body GPU-skins when gpuSkinningEnabled &&
//    prim_lit_skinned && prim_lit_skinned_mask are present; pose
//    updates then upload only the bone palette (revision-gated),
//    never rewrite vertex buffers. CPU path remains the fallback.
//  - Dynamic VB churn eliminated: each dynamic face owns TWO
//    persistent direct buffers alternated per update (xor 1) so
//    async setBufferAt never races the next CPU write; realloc
//    only when capacity < byteCount; steady state zero
//    allocations. Dynamic stride 28 B (pos 12 + tangent-quat
//    SHORT4 8 + uv 8); skin stride 20 B (4 ubyte indices + 4
//    float weights). Tangent quaternions packed in pure code
//    (no JNI SurfaceOrientation), qw forced strictly positive
//    after SNORM16 quantisation (Filament handedness sign).
//  - Core AvatarRig +109 is a base candidate (U-67 in flight);
//    this header mirrors its contract shell-side only and does
//    not touch linkpoint-base. GLES leg translated by intent
//    (compaction + palette), not code.
//
// Windows translation (C++/WinUI + Filament Vulkan parameters):
// the WinUI shell has no avatar/Filament render surface yet, so
// this is contract + vectors only, honestly labelled; no live
// wiring is claimed. When the renderer lands: compile the two
// .mat variants for Vulkan, route faces by requiredVariant(),
// upload bind-pose rigged geometry once, per-frame upload only
// bone palettes, and keep DynamicVertexBufferPair as the staging
// pair for the remaining CPU-skinned/flex faces.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::gpu_skinning {

// ---- Constants pinned from PR73 -------------------------------------------
inline constexpr int kMaxBonesFilament = 255; // ubyte bone indices
inline constexpr float kWeightEpsilon = 1e-6f;
inline constexpr float kAlphaOpaqueThreshold = 0.99f;
inline constexpr float kHiddenAlphaThreshold = 0.01f;
inline constexpr float kDefaultMaskCutoff = 0.5f;
inline constexpr float kHiddenMaskCutoff = 1.0f;
inline constexpr std::size_t kDynamicStride = 12 + 8 + 8; // 28
inline constexpr std::size_t kSkinStride = 4 + 16;        // 20
inline constexpr const char* kMatLitSkinned = "prim_lit_skinned";
inline constexpr const char* kMatLitSkinnedMask = "prim_lit_skinned_mask";
inline constexpr const char* kMatUnlitSkinned = "prim_unlit_skinned";
inline constexpr const char* kAvatarBodyAssetId =
    "00000000-0000-4000-8000-0000a0a7a700";
inline constexpr const char* kAvatarBodyLod = "body";

enum class AlphaMode { Opaque,
                       Mask,
                       Blend };
enum class SkinnedVariant { LitSkinned,
                            LitSkinnedMasked,
                            UnlitSkinned,
                            Cpu };
enum class CacheKind {
    Unlit,
    Lit,
    LitMasked,
    LitSkinned,
    LitSkinnedMasked,
    UnlitSkinned
};

inline const char* variantMaterialName(SkinnedVariant v) {
    switch (v) {
    case SkinnedVariant::LitSkinned:
        return kMatLitSkinned;
    case SkinnedVariant::LitSkinnedMasked:
        return kMatLitSkinnedMask;
    case SkinnedVariant::UnlitSkinned:
        return kMatUnlitSkinned;
    case SkinnedVariant::Cpu:
        return "";
    }
    return "";
}

// Material descriptors for the two new .mat variants (Vulkan compile
// owed when the renderer lands; parameters mirror Android exactly).
struct MaterialDescriptor {
    const char* name;
    const char* shadingModel; // "lit" | "unlit"
    const char* blending;     // "masked" | "transparent"
    float maskThreshold;      // masked only, else 0
    bool depthWrite;
    bool doubleSided;
    bool requiresBoneIndices;
    bool requiresBoneWeights;
};
inline constexpr MaterialDescriptor kLitSkinnedMaskDesc{
    kMatLitSkinnedMask, "lit", "masked", 0.5f, true, false, true, true};
inline constexpr MaterialDescriptor kUnlitSkinnedDesc{
    kMatUnlitSkinned, "unlit", "transparent", 0.0f, false, false, true, true};

// ---- Eligibility (exact Android order) ------------------------------------
struct FaceInputs {
    bool fullbright = false;
    float alpha = 1.0f;
    bool isInvisible = false;
    bool isBom = false;
    bool textureHasAlpha = false;
    bool textureFullyTransparent = false;
    std::optional<AlphaMode> alphaMode; // nullopt = non-PBR face
    float glow = 0.0f;
    bool hasMaskedSkinnedShader = true;
    bool hasUnlitSkinnedShader = true;
};

// shouldHideTransparentFace(hud=false, ...) as used by PR73.
inline bool shouldHideTransparentFace(bool hud, bool isInvisibleTexture,
                                      float alpha, bool isBom,
                                      std::optional<AlphaMode> pbrAlphaMode,
                                      bool textureFullyTransparent) {
    if (hud) return false;
    if (isInvisibleTexture) return true;
    if (pbrAlphaMode == AlphaMode::Opaque) return false;
    if (alpha <= kHiddenAlphaThreshold) return true;
    return !isBom && textureFullyTransparent;
}

// Which skinned variant a face routes to, before shader availability.
inline SkinnedVariant requiredVariant(const FaceInputs& f) {
    const bool hidden = shouldHideTransparentFace(
        false, f.isInvisible, f.alpha, f.isBom, f.alphaMode,
        f.textureFullyTransparent);
    if (hidden) return SkinnedVariant::LitSkinnedMasked;
    if (f.isBom) {
        const bool pbrOpaque = f.alphaMode == AlphaMode::Opaque;
        if (!pbrOpaque && f.alpha < kAlphaOpaqueThreshold)
            return SkinnedVariant::UnlitSkinned;
        if (f.textureHasAlpha && !f.textureFullyTransparent)
            return SkinnedVariant::LitSkinnedMasked;
        return SkinnedVariant::LitSkinned;
    }
    if (f.fullbright) return SkinnedVariant::UnlitSkinned;
    switch (f.alphaMode.value_or(AlphaMode::Opaque)) {
    case AlphaMode::Mask:
        return f.glow > 0.0f ? SkinnedVariant::UnlitSkinned
                             : SkinnedVariant::LitSkinnedMasked;
    case AlphaMode::Blend:
        return SkinnedVariant::UnlitSkinned;
    case AlphaMode::Opaque:
        return (f.alpha < kAlphaOpaqueThreshold || f.textureHasAlpha)
                   ? SkinnedVariant::UnlitSkinned
                   : SkinnedVariant::LitSkinned;
    }
    return SkinnedVariant::LitSkinned;
}

// faceRequiresCpuSkinning: CPU only when the needed variant is missing.
// (LitSkinned itself is gated by canUseOpaqueGpuSkinning/materialReady.)
inline bool faceRequiresCpuSkinning(const FaceInputs& f) {
    switch (requiredVariant(f)) {
    case SkinnedVariant::LitSkinnedMasked:
        return !f.hasMaskedSkinnedShader;
    case SkinnedVariant::UnlitSkinned:
        return !f.hasUnlitSkinnedShader;
    case SkinnedVariant::LitSkinned:
        return false;
    case SkinnedVariant::Cpu:
        return true;
    }
    return true;
}

inline bool canUseOpaqueGpuSkinning(bool gpuSkinningEnabled,
                                    bool materialReady, bool cpuSkinRequired,
                                    int boneCount, bool allFacesRigged,
                                    bool anyFaceRequiresCpu) {
    return gpuSkinningEnabled && materialReady && !cpuSkinRequired &&
           boneCount >= 1 && boneCount <= kMaxBonesFilament && allFacesRigged &&
           !anyFaceRequiresCpu;
}

// System avatar body gate (unlit variant not required for the body).
inline bool useGpuAvatarBody(bool gpuSkinningEnabled, bool hasLitSkinned,
                             bool hasLitSkinnedMask) {
    return gpuSkinningEnabled && hasLitSkinned && hasLitSkinnedMask;
}

inline int maxBoneIndexFor(int jointCount) {
    return std::clamp(jointCount - 1, 0, 255);
}

// ---- Joint compaction (AvatarRig.compactFaceJoints contract) --------------
struct CompactedFace {
    std::vector<int> remappedJoints; // 4 per vertex, local palette indices
    std::vector<int> activeJointIndices;
    int boneCount() const { return static_cast<int>(activeJointIndices.size()); }
};

// joints/weights are 4-per-vertex. nullopt = not rigged / bad cap /
// face references more than maxBones distinct weighted joints (CPU).
inline std::optional<CompactedFace> compactFaceJoints(
    const std::vector<int>& joints, const std::vector<float>& weights,
    int vertexCount, int skinJointCount, int maxBones) {
    if (skinJointCount <= 0 || maxBones <= 0 || vertexCount <= 0)
        return std::nullopt;
    const std::size_t n = static_cast<std::size_t>(vertexCount);
    if (joints.size() < n * 4 || weights.size() < n * 4) return std::nullopt;
    std::vector<int> oldToNew(static_cast<std::size_t>(skinJointCount), -1);
    std::vector<int> active;
    active.reserve(static_cast<std::size_t>(
        std::min(skinJointCount, maxBones)));
    for (std::size_t v = 0; v < n; ++v) {
        for (int k = 0; k < 4; ++k) {
            const std::size_t i = v * 4 + static_cast<std::size_t>(k);
            if (weights[i] <= kWeightEpsilon) continue;
            const int orig = joints[i];
            if (orig < 0 || orig >= skinJointCount) continue;
            if (oldToNew[static_cast<std::size_t>(orig)] < 0) {
                if (static_cast<int>(active.size()) >= maxBones) return std::nullopt;
                oldToNew[static_cast<std::size_t>(orig)] =
                    static_cast<int>(active.size());
                active.push_back(orig);
            }
        }
    }
    if (active.empty()) {
        oldToNew[0] = 0;
        active.push_back(0);
    }
    CompactedFace out;
    out.activeJointIndices = active;
    out.remappedJoints.assign(joints.size(), 0);
    for (std::size_t v = 0; v < n; ++v) {
        for (int k = 0; k < 4; ++k) {
            const std::size_t i = v * 4 + static_cast<std::size_t>(k);
            if (weights[i] > kWeightEpsilon) {
                const int orig = joints[i];
                out.remappedJoints[i] =
                    (orig >= 0 && orig < skinJointCount &&
                     oldToNew[static_cast<std::size_t>(orig)] >= 0)
                        ? oldToNew[static_cast<std::size_t>(orig)]
                        : 0;
            } else {
                out.remappedJoints[i] = 0;
            }
        }
    }
    return out;
}

// Gather active joints from a full palette, column-major 16 floats/bone.
// Out-of-range active indices yield a zero matrix (fresh-buffer semantics).
inline std::vector<float> flattenCompactedPalette(
    const std::vector<std::array<float, 16>>& fullPalette,
    const std::vector<int>& activeJointIndices) {
    std::vector<float> out(activeJointIndices.size() * 16, 0.0f);
    for (std::size_t i = 0; i < activeJointIndices.size(); ++i) {
        const int src = activeJointIndices[i];
        if (src >= 0 && src < static_cast<int>(fullPalette.size())) {
            std::copy(fullPalette[static_cast<std::size_t>(src)].begin(),
                      fullPalette[static_cast<std::size_t>(src)].end(),
                      out.begin() + static_cast<std::ptrdiff_t>(i * 16));
        }
    }
    return out;
}

// ---- Cache keys -------------------------------------------------------------
struct LitSkinnedMaterialKey {
    bool masked = false;
    float cutoff = 0.0f;
    float glow = 0.0f;
    std::array<float, 4> color{1, 1, 1, 1};
    std::int64_t textureNative = 0;
    float repeatU = 1, repeatV = 1, offsetU = 0, offsetV = 0, rotation = 0;
    float roughness = 1, metallic = 0;
    std::array<float, 4> baseColor{1, 1, 1, 1};
    std::array<float, 3> emissive{0, 0, 0};
    std::int64_t normalNative = 0, mrNative = 0, emissiveNative = 0;
    bool doubleSided = false;
    bool operator==(const LitSkinnedMaterialKey& o) const {
        return masked == o.masked && cutoff == o.cutoff && glow == o.glow &&
               color == o.color && textureNative == o.textureNative &&
               repeatU == o.repeatU && repeatV == o.repeatV &&
               offsetU == o.offsetU && offsetV == o.offsetV &&
               rotation == o.rotation && roughness == o.roughness &&
               metallic == o.metallic && baseColor == o.baseColor &&
               emissive == o.emissive && normalNative == o.normalNative &&
               mrNative == o.mrNative && emissiveNative == o.emissiveNative &&
               doubleSided == o.doubleSided;
    }
    bool operator!=(const LitSkinnedMaterialKey& o) const { return !(*this == o); }
    static LitSkinnedMaterialKey opaque() { return {}; }
    static LitSkinnedMaterialKey ofMasked(float cutoff) {
        LitSkinnedMaterialKey k;
        k.masked = true;
        k.cutoff = cutoff;
        return k;
    }
};

struct UnlitSkinnedMaterialKey {
    std::array<float, 4> color{1, 1, 1, 1};
    float glow = 0.0f;
    bool fullbright = false;
    std::int64_t textureNative = 0;
    float repeatU = 1, repeatV = 1, offsetU = 0, offsetV = 0, rotation = 0;
    bool doubleSided = false;
    bool operator==(const UnlitSkinnedMaterialKey& o) const {
        return color == o.color && glow == o.glow && fullbright == o.fullbright &&
               textureNative == o.textureNative && repeatU == o.repeatU &&
               repeatV == o.repeatV && offsetU == o.offsetU &&
               offsetV == o.offsetV && rotation == o.rotation &&
               doubleSided == o.doubleSided;
    }
};

struct RiggedMeshGeometryKey {
    std::string assetId;
    std::string lod;
    int maxBoneIndex = 0;
    int maxBonesLimit = kMaxBonesFilament;
    bool operator==(const RiggedMeshGeometryKey& o) const {
        return assetId == o.assetId && lod == o.lod &&
               maxBoneIndex == o.maxBoneIndex && maxBonesLimit == o.maxBonesLimit;
    }
};
struct RiggedMeshGeometryKeyHash {
    std::size_t operator()(const RiggedMeshGeometryKey& k) const {
        std::size_t h = std::hash<std::string>{}(k.assetId);
        h ^= std::hash<std::string>{}(k.lod) + 0x9e3779b9u + (h << 6) + (h >> 2);
        h ^= std::hash<int>{}(k.maxBoneIndex) + 0x9e3779b9u + (h << 6) + (h >> 2);
        h ^= std::hash<int>{}(k.maxBonesLimit) + 0x9e3779b9u + (h << 6) + (h >> 2);
        return h;
    }
};

// ---- Dynamic vertex-buffer churn elimination -------------------------------
// Two persistent staging buffers alternated per update; realloc only
// when capacity is insufficient. Mirrors GpuFace.nextDynamicVertexBuffer.
class DynamicVertexBufferPair {
  public:
    struct Slice {
        std::uint8_t* data = nullptr;
        std::size_t size = 0;
        int index = -1;
    };
    Slice next(std::size_t byteCount) {
        if (capacities_[0] < byteCount) {
            for (std::size_t i = 0; i < 2; ++i) {
                buffers_[i] = std::vector<std::uint8_t>(byteCount);
                capacities_[i] = byteCount;
            }
            nextIndex_ = 0;
            ++allocations_;
        }
        const int idx = nextIndex_;
        nextIndex_ ^= 1;
        return Slice{buffers_[static_cast<std::size_t>(idx)].data(),
                     byteCount, idx};
    }
    void destroy() {
        buffers_[0].clear();
        buffers_[1].clear();
        capacities_ = {0, 0};
        nextIndex_ = 0;
    }
    int allocations() const { return allocations_; }

  private:
    std::array<std::vector<std::uint8_t>, 2> buffers_;
    std::array<std::size_t, 2> capacities_{0, 0};
    int nextIndex_ = 0;
    int allocations_ = 0;
};

// Pure-code tangent-frame quaternion as SNORM16 SHORT4 (exact PR73 math).
inline std::array<std::int16_t, 4> packNormalToTangentQuatShort4(
    float nxIn, float nyIn, float nzIn) {
    constexpr float kScale = 32767.0f;
    float nx, ny, nz;
    const float lenSq = nxIn * nxIn + nyIn * nyIn + nzIn * nzIn;
    if (lenSq > 1e-12f) {
        const float inv = 1.0f / std::sqrt(lenSq);
        nx = nxIn * inv;
        ny = nyIn * inv;
        nz = nzIn * inv;
    } else {
        nx = 0;
        ny = 0;
        nz = 1;
    }
    float tx, ty, tz;
    if (std::abs(nz) < 0.999f) {
        tx = -ny;
        ty = nx;
        tz = 0;
    } else {
        tx = 0;
        ty = -nz;
        tz = ny;
    }
    const float tLen = std::sqrt(tx * tx + ty * ty + tz * tz);
    if (tLen > 1e-6f) {
        const float invT = 1.0f / tLen;
        tx *= invT;
        ty *= invT;
        tz *= invT;
    } else {
        tx = 1;
        ty = 0;
        tz = 0;
    }
    const float bx = ny * tz - nz * ty;
    const float by = nz * tx - nx * tz;
    const float bz = nx * ty - ny * tx;
    const float m00 = tx, m01 = bx, m02 = nx;
    const float m10 = ty, m11 = by, m12 = ny;
    const float m20 = tz, m21 = bz, m22 = nz;
    const float trace = m00 + m11 + m22;
    float qx, qy, qz, qw;
    if (trace > 0) {
        const float s = std::sqrt(trace + 1.0f) * 2.0f;
        qw = 0.25f * s;
        qx = (m21 - m12) / s;
        qy = (m02 - m20) / s;
        qz = (m10 - m01) / s;
    } else if (m00 > m11 && m00 > m22) {
        const float s = std::sqrt(1.0f + m00 - m11 - m22) * 2.0f;
        qw = (m21 - m12) / s;
        qx = 0.25f * s;
        qy = (m01 + m10) / s;
        qz = (m02 + m20) / s;
    } else if (m11 > m22) {
        const float s = std::sqrt(1.0f + m11 - m00 - m22) * 2.0f;
        qw = (m02 - m20) / s;
        qx = (m01 + m10) / s;
        qy = 0.25f * s;
        qz = (m12 + m21) / s;
    } else {
        const float s = std::sqrt(1.0f + m22 - m00 - m11) * 2.0f;
        qw = (m10 - m01) / s;
        qx = (m02 + m20) / s;
        qy = (m12 + m21) / s;
        qz = 0.25f * s;
    }
    const float qLen = std::sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
    if (qLen > 1e-6f) {
        const float invQ = 1.0f / qLen;
        qx *= invQ;
        qy *= invQ;
        qz *= invQ;
        qw *= invQ;
    } else {
        qx = 0;
        qy = 0;
        qz = 0;
        qw = 1;
    }
    if (qw < 0) {
        qx = -qx;
        qy = -qy;
        qz = -qz;
        qw = -qw;
    }
    const float minBias = 1.0f / kScale;
    if (qw < minBias) {
        qw = minBias;
        const float scale = std::sqrt(std::max(0.0f, 1.0f - minBias * minBias));
        const float xyzLen = std::sqrt(qx * qx + qy * qy + qz * qz);
        if (xyzLen > 1e-6f) {
            const float k = scale / xyzLen;
            qx *= k;
            qy *= k;
            qz *= k;
        }
    }
    auto q = [](float v, int lo) {
        return static_cast<std::int16_t>(
            std::clamp(static_cast<int>(std::lround(v * 32767.0f)), lo, 32767));
    };
    return {q(qx, -32767), q(qy, -32767), q(qz, -32767), q(qw, 1)};
}

struct Bounds {
    std::array<float, 3> center{0, 0, 0};
    std::array<float, 3> halfExtents{0, 0, 0};
};

// Pack dynamic vertices (pos + quat SHORT4 + uv, stride 28) into out;
// missing normals default (0,0,1), missing uvs 0. Returns bounds with
// half extents floored at 1e-4 (exact PR73).
inline Bounds packDynamicVertices(const std::vector<float>& positions,
                                  const std::vector<float>& normals,
                                  const std::vector<float>& uvs,
                                  std::uint8_t* out) {
    const std::size_t n = positions.size() / 3;
    std::array<float, 3> mn{3.4028235e38f, 3.4028235e38f, 3.4028235e38f};
    std::array<float, 3> mx{-3.4028235e38f, -3.4028235e38f, -3.4028235e38f};
    for (std::size_t i = 0; i < n; ++i) {
        std::uint8_t* dst = out + i * kDynamicStride;
        float p[3];
        for (int a = 0; a < 3; ++a) {
            p[a] = positions[i * 3 + static_cast<std::size_t>(a)];
            std::copy(reinterpret_cast<const std::uint8_t*>(&p[a]),
                      reinterpret_cast<const std::uint8_t*>(&p[a]) + 4,
                      dst + a * 4);
            mn[static_cast<std::size_t>(a)] = std::min(mn[static_cast<std::size_t>(a)], p[a]);
            mx[static_cast<std::size_t>(a)] = std::max(mx[static_cast<std::size_t>(a)], p[a]);
        }
        const float nx = i * 3 + 2 < normals.size() ? normals[i * 3] : 0.0f;
        const float ny = i * 3 + 2 < normals.size() ? normals[i * 3 + 1] : 0.0f;
        const float nz = i * 3 + 2 < normals.size() ? normals[i * 3 + 2] : 1.0f;
        const auto quat = packNormalToTangentQuatShort4(nx, ny, nz);
        std::copy(reinterpret_cast<const std::uint8_t*>(quat.data()),
                  reinterpret_cast<const std::uint8_t*>(quat.data()) + 8, dst + 12);
        const float u = i * 2 + 1 < uvs.size() ? uvs[i * 2] : 0.0f;
        const float v = i * 2 + 1 < uvs.size() ? uvs[i * 2 + 1] : 0.0f;
        std::copy(reinterpret_cast<const std::uint8_t*>(&u),
                  reinterpret_cast<const std::uint8_t*>(&u) + 4, dst + 20);
        std::copy(reinterpret_cast<const std::uint8_t*>(&v),
                  reinterpret_cast<const std::uint8_t*>(&v) + 4, dst + 24);
    }
    Bounds b;
    for (int a = 0; a < 3; ++a) {
        const auto ai = static_cast<std::size_t>(a);
        b.center[ai] = (mn[ai] + mx[ai]) / 2.0f;
        b.halfExtents[ai] = std::max((mx[ai] - mn[ai]) / 2.0f, 1e-4f);
    }
    return b;
}

// Pose-update routing: revision unchanged -> nothing; GPU-skinned ->
// palette upload only (no VB rewrite); else CPU reskin + VB re-upload.
enum class PoseUpdate { None,
                        PaletteOnly,
                        CpuReskin };
inline PoseUpdate poseUpdate(std::int64_t appliedRevision,
                             std::int64_t poseRevision, bool isGpuSkinned) {
    if (appliedRevision == poseRevision) return PoseUpdate::None;
    return isGpuSkinned ? PoseUpdate::PaletteOnly : PoseUpdate::CpuReskin;
}

// ---- Self-test --------------------------------------------------------------
inline int runGpuSkinningPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) { if (!ok) ++failures; };
    FaceInputs f;
    // Opaque / BoM opaque / cutout / hidden / fullbright / translucent: GPU.
    check(!faceRequiresCpuSkinning(f));
    f = {};
    f.isBom = true;
    f.textureHasAlpha = true;
    f.textureFullyTransparent = true;
    check(!faceRequiresCpuSkinning(f)); // BoM fully transparent stays GPU (lit)
    f = {};
    f.textureHasAlpha = true;
    check(requiredVariant(f) == SkinnedVariant::UnlitSkinned);
    check(!faceRequiresCpuSkinning(f));
    f = {};
    f.isBom = true;
    f.textureHasAlpha = true;
    check(requiredVariant(f) == SkinnedVariant::LitSkinnedMasked);
    f.hasMaskedSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.isInvisible = true;
    f.isBom = true;
    check(requiredVariant(f) == SkinnedVariant::LitSkinnedMasked);
    check(!faceRequiresCpuSkinning(f));
    f = {};
    f.fullbright = true;
    check(requiredVariant(f) == SkinnedVariant::UnlitSkinned);
    f.hasUnlitSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.alpha = 0.5f;
    check(!faceRequiresCpuSkinning(f));
    f.hasUnlitSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    // Hidden non-PBR needs masked, not unlit.
    f = {};
    f.alpha = 0.0f;
    f.hasUnlitSkinnedShader = false;
    check(requiredVariant(f) == SkinnedVariant::LitSkinnedMasked);
    check(!faceRequiresCpuSkinning(f));
    f.hasMaskedSkinnedShader = false;
    f.hasUnlitSkinnedShader = true;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.textureHasAlpha = true;
    f.textureFullyTransparent = true;
    f.hasMaskedSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    // Translucent BoM needs unlit; BoM evaluated before fullbright.
    f = {};
    f.alpha = 0.5f;
    f.isBom = true;
    f.hasMaskedSkinnedShader = false;
    check(!faceRequiresCpuSkinning(f));
    f.hasMaskedSkinnedShader = true;
    f.hasUnlitSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.fullbright = true;
    f.isBom = true;
    f.textureHasAlpha = true;
    f.hasMaskedSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    // PBR modes; MASK+glow routes unlit.
    f = {};
    f.alphaMode = AlphaMode::Opaque;
    check(!faceRequiresCpuSkinning(f));
    f = {};
    f.alphaMode = AlphaMode::Mask;
    check(requiredVariant(f) == SkinnedVariant::LitSkinnedMasked);
    f.hasMaskedSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.alphaMode = AlphaMode::Mask;
    f.glow = 0.25f;
    f.hasMaskedSkinnedShader = false;
    check(!faceRequiresCpuSkinning(f));
    f.hasMaskedSkinnedShader = true;
    f.hasUnlitSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    f = {};
    f.alphaMode = AlphaMode::Blend;
    check(requiredVariant(f) == SkinnedVariant::UnlitSkinned);
    f.hasUnlitSkinnedShader = false;
    check(faceRequiresCpuSkinning(f));
    // PBR opaque never hidden even at alpha 0.
    check(!shouldHideTransparentFace(false, false, 0.0f, false,
                                     AlphaMode::Opaque, true));
    check(shouldHideTransparentFace(false, true, 1.0f, true, std::nullopt, false));
    check(!shouldHideTransparentFace(true, true, 0.0f, false, std::nullopt, true));
    // Bone cap / gates.
    check(canUseOpaqueGpuSkinning(true, true, false, 255, true, false));
    check(!canUseOpaqueGpuSkinning(true, true, false, 256, true, false));
    check(!canUseOpaqueGpuSkinning(true, true, false, 0, true, false));
    check(!canUseOpaqueGpuSkinning(true, false, false, 26, true, false));
    check(!canUseOpaqueGpuSkinning(true, true, false, 26, true, true));
    check(useGpuAvatarBody(true, true, true));
    check(!useGpuAvatarBody(true, true, false));
    check(maxBoneIndexFor(300) == 255 && maxBoneIndexFor(1) == 0 &&
          maxBoneIndexFor(0) == 0);
    // Compaction: weighted joints only, first-seen order, cap, zero case.
    auto c = compactFaceJoints({5, 9, 5, 0, 9, 2, 0, 0},
                               {0.5f, 0.5f, 0, 0, 1, 0, 0, 0}, 2, 16, 56);
    check(c && c->boneCount() == 2 && c->activeJointIndices[0] == 5 &&
          c->activeJointIndices[1] == 9 && c->remappedJoints[0] == 0 &&
          c->remappedJoints[1] == 1 && c->remappedJoints[4] == 1);
    check(!compactFaceJoints({1, 2, 3, 0}, {1, 1, 1, 0}, 1, 16, 2));
    auto z = compactFaceJoints({7, 0, 0, 0}, {0, 0, 0, 0}, 1, 16, 56);
    check(z && z->boneCount() == 1 && z->activeJointIndices[0] == 0);
    check(!compactFaceJoints({0, 0, 0, 0}, {1, 0, 0, 0}, 1, 0, 56));
    check(!compactFaceJoints({0, 0, 0, 0}, {1, 0, 0, 0}, 1, 16, 0));
    // Palette gather.
    std::vector<std::array<float, 16>> pal(3);
    for (int i = 0; i < 3; ++i) pal[static_cast<std::size_t>(i)].fill(
        static_cast<float>(i + 1));
    auto flat = flattenCompactedPalette(pal, {2, 0, 99});
    check(flat.size() == 48 && flat[0] == 3 && flat[16] == 1 && flat[32] == 0);
    // Cache keys distinguish masked/cutoff/fullbright/maxBonesLimit.
    check(LitSkinnedMaterialKey::opaque() !=
          LitSkinnedMaterialKey::ofMasked(kDefaultMaskCutoff));
    check(LitSkinnedMaterialKey::ofMasked(0.5f) !=
          LitSkinnedMaterialKey::ofMasked(kHiddenMaskCutoff));
    UnlitSkinnedMaterialKey u1, u2;
    u2.fullbright = true;
    check(!(u1 == u2));
    RiggedMeshGeometryKey g1{kAvatarBodyAssetId, kAvatarBodyLod, 25, 255};
    RiggedMeshGeometryKey g2 = g1;
    g2.maxBonesLimit = 56;
    check(!(g1 == g2) && g1.maxBonesLimit == 255);
    check(std::string(variantMaterialName(SkinnedVariant::LitSkinnedMasked)) ==
          "prim_lit_skinned_mask");
    check(kLitSkinnedMaskDesc.maskThreshold == 0.5f &&
          !kUnlitSkinnedDesc.depthWrite &&
          kUnlitSkinnedDesc.requiresBoneWeights);
    // Dynamic pair: alternates, zero steady-state allocations, grows once.
    DynamicVertexBufferPair pair;
    auto s0 = pair.next(84);
    auto s1 = pair.next(84);
    auto s2 = pair.next(84);
    check(s0.index == 0 && s1.index == 1 && s2.index == 0);
    check(pair.allocations() == 1);
    auto s3 = pair.next(168);
    check(s3.index == 0 && pair.allocations() == 2);
    pair.destroy();
    check(pair.next(28).index == 0);
    // Quaternion packing: unit norm, qw strictly positive, zero normal safe.
    const float normals[][3] = {{0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {0, 1, 0}, {0.57735f, 0.57735f, 0.57735f}, {0, 0, 0}};
    for (const auto& nrm : normals) {
        const auto q = packNormalToTangentQuatShort4(nrm[0], nrm[1], nrm[2]);
        float norm = 0;
        for (auto v : q) norm += (v / 32767.0f) * (v / 32767.0f);
        check(std::abs(std::sqrt(norm) - 1.0f) < 0.01f && q[3] >= 1);
    }
    // Dynamic pack: stride, bounds floor.
    std::vector<std::uint8_t> buf(3 * kDynamicStride);
    Bounds b = packDynamicVertices({0, 0, 0, 1, 0, 0, 0, 1, 0},
                                   {0, 0, 1, 0, 0, 1, 0, 0, 1},
                                   {0, 0, 1, 0, 0, 1}, buf.data());
    check(b.center[0] == 0.5f && b.halfExtents[0] == 0.5f &&
          b.halfExtents[2] == 1e-4f);
    check(kDynamicStride == 28 && kSkinStride == 20);
    // Pose routing.
    check(poseUpdate(7, 7, true) == PoseUpdate::None);
    check(poseUpdate(7, 8, true) == PoseUpdate::PaletteOnly);
    check(poseUpdate(7, 8, false) == PoseUpdate::CpuReskin);
    return failures;
}

} // namespace linkpoint::gpu_skinning
