// WeatherPrecipMaterialPolicy.h -- Windows mirror of Android
// PR #63 merge e3118eced080e630a28cb6dcabab593f97370035
// (parents facb66d0 + e922b6d7): "fix(materials): fix
// weather_precip.mat GLSL ES 3.00 compilation for
// filamat-android (#47)", mirror cycle 438. Android changed
// app/src/main/assets/materials/weather_precip.mat (+7/-6) and
// added WeatherPrecipMaterialTest.kt (+109).
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no
// UI, no file IO. The WinUI shell has no live Filament
// world-renderer / weather surface and ships no .mat asset yet,
// so this pins the contract that surface must implement; no
// live wiring is claimed.
//
// Windows translation (never a literal Android copy): on
// Windows the same Filament material source is compiled by
// desktop matc for the Vulkan backend (SPIR-V), not by
// filamat-android for GLSL ES 3.00. The three PR #63 fixes are
// nevertheless source-level Filament material-language rules,
// so they travel unchanged in substance and are enforced here
// as a validator the Windows build/wiring can run over the
// .mat text before matc ever sees it:
//   1. flipUV : false -- UV0 carries SIGNED quad corners in
//      [-0.5, +0.5]^2 and UV1 carries per-drop seeds, not
//      texture coordinates. Any UV flip (whatever the backend's
//      texture-origin convention) would mirror the corner/seed
//      data and corrupt the streak geometry, so the material
//      must opt out explicitly; the Android default-flip hazard
//      is pinned shut on Windows too.
//   2. Vertex stage reads material.uv0 / material.uv1 --
//      getUV0()/getUV1() exist only in the fragment stage of
//      Filament's material language on every backend; calling
//      them from materialVertex is a compile error in the
//      Vulkan/SPIR-V path exactly as in GLSL ES.
//   3. No reserved word as an identifier -- the drop-activity
//      factor is dropActive, never the GLSL ES 3.00 reserved
//      keyword the Android source originally used. Desktop
//      GLSL/SPIR-V compilation reserves its own overlapping
//      set, so the validator rejects the shared reserved-word
//      list in BOTH stages rather than only the one word that
//      bit Android.
// The fragment stage keeps getUV0()/getUV1() (legal there) and
// premultiplied-alpha output for transparent blending.
//
// Also pinned, from the full .mat at e3118ece (the header and
// uniform contract WeatherRenderer drives, asserted by the
// Android test): name/shadingModel/blending/vertexDomain,
// depthCulling true, depthWrite false, doubleSided true,
// requires [uv0, uv1], and the exact 11 parameters with types
// (the names/types the Windows shell must pass to
// MaterialInstance::setParameter). The CPU-side numeric helpers
// below mirror the shader's own math (density gating, kind
// bands, alpha/fade curves, discard threshold) so shell-side
// code and tests share one set of vectors with the GPU code;
// they are reference math, not a CPU precipitation renderer.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile and no desktop matc run.
#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <string>
#include <string_view>

namespace linkpoint::weather_precip_material {

// ---- Pinned material header contract -------------------------

inline constexpr std::string_view kMaterialName = "weather_precip";
inline constexpr std::string_view kShadingModel = "unlit";
inline constexpr std::string_view kBlending = "transparent";
inline constexpr std::string_view kVertexDomain = "world";
inline constexpr bool kDepthCulling = true;
inline constexpr bool kDepthWrite = false;
inline constexpr bool kDoubleSided = true;
// PR #63 fix 1: signed UV0 corners / UV1 seeds must not flip.
inline constexpr bool kFlipUv = false;

struct MaterialParameter {
    std::string_view name;
    std::string_view type;
};

// The exact 11 WeatherRenderer uniforms, in declaration order.
inline constexpr std::array<MaterialParameter, 11> kParameters{{
    {"uCameraPos", "float3"},
    {"uVolumeSize", "float3"},
    {"uTime", "float"},
    {"uDensity", "float"},
    {"uKind", "float"},
    {"uFallSpeed", "float"},
    {"uWindDrift", "float2"},
    {"uDropSize", "float2"},
    {"uSwayAmp", "float"},
    {"uTint", "float3"},
    {"uLightningBoost", "float"},
}};

// Reserved words that must never appear as identifiers in
// either shader stage. The first entry is the exact GLSL ES
// 3.00 keyword PR #63 renamed away from; the rest are the
// overlapping GLSL ES 3.00 / desktop GLSL reserved set a
// Vulkan-bound material must equally avoid. Matching is by
// whole identifier token, so dropActive is fine.
inline constexpr std::array<std::string_view, 32> kReservedWords{{
    "active",   "asm",      "class",    "union",
    "enum",     "typedef",  "template", "this",
    "resource", "goto",     "inline",   "noinline",
    "volatile", "public",   "static",   "extern",
    "external", "interface", "long",    "short",
    "half",     "fixed",    "unsigned", "superp",
    "input",    "output",   "common",   "partition",
    "filter",   "sizeof",   "cast",     "namespace",
}};

// ---- Shader-math constants (verbatim from the .mat) ----------

inline constexpr float kMinVolumeAxis = 4.0f;      // max(uVolumeSize, 4)
inline constexpr float kSpeedVarBase = 0.80f;      // 0.80 + 0.40*seed.y
inline constexpr float kSpeedVarSpan = 0.40f;
inline constexpr float kSizeScaleBase = 0.75f;     // 0.75 + 0.55*seed.y
inline constexpr float kSizeScaleSpan = 0.55f;
inline constexpr float kNearKeepLo = 0.65f;        // smoothstep(0.65,1.45)
inline constexpr float kNearKeepHi = 1.45f;
inline constexpr float kNearFadeLo = 0.85f;        // smoothstep(0.85,2.1)
inline constexpr float kNearFadeHi = 2.1f;
inline constexpr float kFarFadeLo = 10.0f;         // 1-smoothstep(10,16.5)
inline constexpr float kFarFadeHi = 16.5f;
inline constexpr float kAlphaCeiling = 0.85f;
inline constexpr float kDiscardBelow = 0.004f;
inline constexpr float kDensityAlphaBase = 0.45f;  // 0.45 + 0.55*uDensity
inline constexpr float kDensityAlphaSpan = 0.55f;
inline constexpr float kLightningGain = 0.65f;
inline constexpr float kMinFallSpeedForAxis = 1.5f;
inline constexpr float kWindSlantFactor = 0.16f;

enum class PrecipKind { Rain, Snow, Sleet };

// uKind bands exactly as the fragment shader branches.
inline PrecipKind precipKind(float uKind) {
    if (uKind < 1.5f) return PrecipKind::Rain;
    if (uKind < 2.5f) return PrecipKind::Snow;
    return PrecipKind::Sleet;
}

inline float clampFloat(float v, float lo, float hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

// GLSL smoothstep(edge0, edge1, x).
inline float smoothstep(float edge0, float edge1, float x) {
    const float t = clampFloat((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

// float dropActive = step(seed.x, clamp(uDensity, 0, 1));
// GLSL step(edge, x) is 0 when x < edge, else 1 -- note the
// argument order in the shader: a drop is on while its phase
// seed is at or below the clamped density.
inline float dropActive(float seedX, float uDensity) {
    return (clampFloat(uDensity, 0.0f, 1.0f) < seedX) ? 0.0f : 1.0f;
}

inline float speedVariance(float seedY) {
    return kSpeedVarBase + kSpeedVarSpan * seedY;
}

inline float sizeScale(float seedY, float dropActiveFactor) {
    return (kSizeScaleBase + kSizeScaleSpan * seedY) * dropActiveFactor;
}

inline float volumeAxis(float uVolumeSizeAxis) {
    return uVolumeSizeAxis < kMinVolumeAxis ? kMinVolumeAxis
                                            : uVolumeSizeAxis;
}

// Softly collapse drops inside ~0.75 m of the lens (vertex).
inline float nearKeep(float dist) {
    return smoothstep(kNearKeepLo, kNearKeepHi, dist);
}

inline float nearFade(float dist) {
    return smoothstep(kNearFadeLo, kNearFadeHi, dist);
}

inline float farFade(float dist) {
    return 1.0f - smoothstep(kFarFadeLo, kFarFadeHi, dist);
}

// Fragment alpha shape per kind, before activity/fade/density.
// c is getUV0()*2, i.e. [-1, 1] across the quad.
inline float kindAlpha(PrecipKind kind, float cx, float cy) {
    switch (kind) {
        case PrecipKind::Rain: {
            const float core = 1.0f - smoothstep(0.15f, 0.95f, std::fabs(cx));
            const float tail = 1.0f - smoothstep(0.25f, 1.0f, std::fabs(cy));
            return core * tail * 0.42f;
        }
        case PrecipKind::Snow: {
            const float r = std::sqrt(cx * cx + cy * cy);
            return (1.0f - smoothstep(0.15f, 0.95f, r)) * 0.76f;
        }
        case PrecipKind::Sleet: {
            const float ex = cx * 1.25f;
            const float ey = cy * 0.85f;
            const float r = std::sqrt(ex * ex + ey * ey);
            return (1.0f - smoothstep(0.15f, 0.95f, r)) * 0.52f;
        }
    }
    return 0.0f;
}

// clamp(alpha * dropActive * nearFade * farFade *
//       (0.45 + 0.55*uDensity), 0, 0.85) -- note uDensity is
// NOT clamped inside this factor in the shader (only the
// dropActive step clamps it); mirrored as-is.
inline float finalAlpha(float alpha, float dropActiveFactor, float dist,
                        float uDensity) {
    const float v = alpha * dropActiveFactor * nearFade(dist) *
                    farFade(dist) *
                    (kDensityAlphaBase + kDensityAlphaSpan * uDensity);
    return clampFloat(v, 0.0f, kAlphaCeiling);
}

inline bool discards(float finalAlphaValue) {
    return finalAlphaValue < kDiscardBelow;
}

// litTint = uTint * (1 + uLightningBoost * 0.65), per channel.
inline float litTintChannel(float tint, float uLightningBoost) {
    return tint * (1.0f + uLightningBoost * kLightningGain);
}

// Premultiplied output channel: litTint * finalAlpha.
inline float premultipliedChannel(float litTint, float finalAlphaValue) {
    return litTint * finalAlphaValue;
}

// ---- .mat source validator -----------------------------------
//
// Whitespace-insensitive structural checks over the material
// source text, mirroring WeatherPrecipMaterialTest's contract
// (header fields, parameter set, stage hazards, premultiplied
// output) plus the reserved-word scan. Deliberately not a
// Filament material parser: matc remains the real compiler;
// this catches the PR #63 regression class before it.

struct MaterialValidation {
    bool nameOk = false;
    bool shadingModelOk = false;
    bool blendingOk = false;
    bool vertexDomainOk = false;
    bool depthCullingOk = false;
    bool depthWriteOk = false;
    bool doubleSidedOk = false;
    bool flipUvOk = false;  // PR #63 fix 1
    bool requiresOk = false;
    bool parametersOk = false;
    bool vertexStagePresent = false;
    bool fragmentStagePresent = false;
    // PR #63 fix 2: vertex reads material.uv0/uv1, never the
    // fragment-only getUV0()/getUV1().
    bool vertexUvAccessOk = false;
    // PR #63 fix 3: no reserved word as an identifier, either
    // stage; the renamed dropActive factor is present in both.
    bool noReservedWords = false;
    bool dropActivePresent = false;
    bool premultipliedOutputOk = false;

    int failures() const {
        int n = 0;
        const bool flags[] = {nameOk,           shadingModelOk,
                              blendingOk,       vertexDomainOk,
                              depthCullingOk,   depthWriteOk,
                              doubleSidedOk,    flipUvOk,
                              requiresOk,       parametersOk,
                              vertexStagePresent, fragmentStagePresent,
                              vertexUvAccessOk, noReservedWords,
                              dropActivePresent, premultipliedOutputOk};
        for (bool f : flags) {
            if (!f) ++n;
        }
        return n;
    }
    bool ok() const { return failures() == 0; }
};

namespace detail {

inline std::string stripWhitespace(std::string_view src) {
    std::string out;
    out.reserve(src.size());
    for (char c : src) {
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r') out += c;
    }
    return out;
}

inline bool contains(std::string_view haystack, std::string_view needle) {
    return haystack.find(needle) != std::string_view::npos;
}

// Whole-identifier token scan (comments included, matching the
// Android test's regex strictness: a reserved word in a comment
// still fails, which keeps the source unambiguous to grep).
inline bool hasReservedWord(std::string_view src) {
    std::size_t i = 0;
    while (i < src.size()) {
        const char c = src[i];
        const bool identStart =
            (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
        if (!identStart) {
            ++i;
            continue;
        }
        std::size_t j = i + 1;
        while (j < src.size()) {
            const char d = src[j];
            const bool identChar = (d >= 'A' && d <= 'Z') ||
                                   (d >= 'a' && d <= 'z') ||
                                   (d >= '0' && d <= '9') || d == '_';
            if (!identChar) break;
            ++j;
        }
        const std::string_view token = src.substr(i, j - i);
        for (std::string_view word : kReservedWords) {
            if (token == word) return true;
        }
        i = j;
    }
    return false;
}

}  // namespace detail

inline MaterialValidation validateWeatherPrecipMat(std::string_view source) {
    MaterialValidation v;
    const std::string flat = detail::stripWhitespace(source);
    const std::string_view f = flat;

    v.nameOk = detail::contains(f, "name:weather_precip,");
    v.shadingModelOk = detail::contains(f, "shadingModel:unlit,");
    v.blendingOk = detail::contains(f, "blending:transparent,");
    v.vertexDomainOk = detail::contains(f, "vertexDomain:world,");
    v.depthCullingOk = detail::contains(f, "depthCulling:true,");
    v.depthWriteOk = detail::contains(f, "depthWrite:false,");
    v.doubleSidedOk = detail::contains(f, "doubleSided:true,");
    v.flipUvOk = detail::contains(f, "flipUV:false,") &&
                 !detail::contains(f, "flipUV:true");
    v.requiresOk = detail::contains(f, "requires:[uv0,uv1],");

    v.parametersOk = true;
    for (const MaterialParameter& p : kParameters) {
        std::string needle = "{type:";
        needle += p.type;
        needle += ",name:";
        needle += p.name;
        needle += "}";
        if (!detail::contains(f, needle)) v.parametersOk = false;
    }

    // Stage slices on the flattened text. "vertex{" cannot
    // match "vertexDomain:world,"; the fragment block follows
    // the vertex block in this material.
    const std::size_t vPos = f.find("vertex{");
    const std::size_t fPos = f.find("fragment{");
    v.vertexStagePresent = vPos != std::string_view::npos;
    v.fragmentStagePresent = fPos != std::string_view::npos &&
                             v.vertexStagePresent && fPos > vPos;
    std::string_view vertex;
    std::string_view fragment;
    if (v.fragmentStagePresent) {
        vertex = f.substr(vPos, fPos - vPos);
        fragment = f.substr(fPos);
    }

    v.vertexUvAccessOk =
        v.fragmentStagePresent &&
        !detail::contains(vertex, "getUV0(") &&
        !detail::contains(vertex, "getUV1(") &&
        detail::contains(vertex, "material.uv0") &&
        detail::contains(vertex, "material.uv1");
    // Reserved-word scan runs on the ORIGINAL stage text, not
    // the flattened form: stripping whitespace would merge
    // "float active" into one token and hide the keyword.
    std::string_view vertexOrig;
    std::string_view fragmentOrig;
    {
        std::size_t vo = source.find("vertex {");
        if (vo == std::string_view::npos) vo = source.find("vertex{");
        std::size_t fo = source.find("fragment {");
        if (fo == std::string_view::npos) fo = source.find("fragment{");
        if (vo != std::string_view::npos &&
            fo != std::string_view::npos && fo > vo) {
            vertexOrig = source.substr(vo, fo - vo);
            fragmentOrig = source.substr(fo);
        }
    }
    v.noReservedWords = v.fragmentStagePresent &&
                        !vertexOrig.empty() &&
                        !detail::hasReservedWord(vertexOrig) &&
                        !detail::hasReservedWord(fragmentOrig);
    v.dropActivePresent =
        v.fragmentStagePresent &&
        detail::contains(vertex, "floatdropActive=step(seed.x,") &&
        detail::contains(fragment, "floatdropActive=step(seed.x,");
    v.premultipliedOutputOk =
        v.fragmentStagePresent &&
        detail::contains(
            fragment,
            "material.baseColor=vec4(litTint*finalAlpha,finalAlpha);");
    return v;
}

// ---- Self-test ------------------------------------------------

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runWeatherPrecipMaterialPolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    auto near = [](float a, float b) { return std::fabs(a - b) < 1e-5f; };

    // Pinned header contract.
    check(kMaterialName == "weather_precip");
    check(kShadingModel == "unlit");
    check(kBlending == "transparent");
    check(kVertexDomain == "world");
    check(kDepthCulling);
    check(!kDepthWrite);
    check(kDoubleSided);
    check(!kFlipUv);
    check(kParameters.size() == 11);
    check(kParameters[0].name == "uCameraPos" &&
          kParameters[0].type == "float3");
    check(kParameters[5].name == "uFallSpeed" &&
          kParameters[5].type == "float");
    check(kParameters[6].name == "uWindDrift" &&
          kParameters[6].type == "float2");
    check(kParameters[10].name == "uLightningBoost" &&
          kParameters[10].type == "float");
    check(kReservedWords[0] == "active");

    // Kind bands: boundaries exactly as the shader branches.
    check(precipKind(0.0f) == PrecipKind::Rain);
    check(precipKind(1.49f) == PrecipKind::Rain);
    check(precipKind(1.5f) == PrecipKind::Snow);
    check(precipKind(2.49f) == PrecipKind::Snow);
    check(precipKind(2.5f) == PrecipKind::Sleet);
    check(precipKind(3.0f) == PrecipKind::Sleet);

    // dropActive step semantics incl. density clamping.
    check(dropActive(0.0f, 0.0f) == 1.0f);   // step edge inclusive
    check(dropActive(0.5f, 0.5f) == 1.0f);
    check(dropActive(0.51f, 0.5f) == 0.0f);
    check(dropActive(1.0f, 1.0f) == 1.0f);
    check(dropActive(0.9f, 2.0f) == 1.0f);   // density clamped to 1
    check(dropActive(0.1f, -1.0f) == 0.0f);  // density clamped to 0
    check(dropActive(0.0f, -1.0f) == 1.0f);

    // Variance / size / volume helpers.
    check(near(speedVariance(0.0f), 0.80f));
    check(near(speedVariance(1.0f), 1.20f));
    check(near(speedVariance(0.5f), 1.00f));
    check(near(sizeScale(0.0f, 1.0f), 0.75f));
    check(near(sizeScale(1.0f, 1.0f), 1.30f));
    check(sizeScale(1.0f, 0.0f) == 0.0f);  // inactive drop collapses
    check(volumeAxis(2.0f) == 4.0f);
    check(volumeAxis(4.0f) == 4.0f);
    check(volumeAxis(30.0f) == 30.0f);

    // Fade curves at edges and midpoints.
    check(nearKeep(0.65f) == 0.0f);
    check(nearKeep(1.45f) == 1.0f);
    check(near(nearKeep(1.05f), 0.5f));
    check(nearFade(0.85f) == 0.0f);
    check(nearFade(2.1f) == 1.0f);
    check(near(nearFade(1.475f), 0.5f));
    check(farFade(10.0f) == 1.0f);
    check(farFade(16.5f) == 0.0f);
    check(near(farFade(13.25f), 0.5f));
    check(farFade(100.0f) == 0.0f);

    // Kind alpha shapes: centre, edge, outside.
    check(near(kindAlpha(PrecipKind::Rain, 0.0f, 0.0f), 0.42f));
    check(kindAlpha(PrecipKind::Rain, 1.0f, 0.0f) == 0.0f);
    check(kindAlpha(PrecipKind::Rain, 0.0f, 1.0f) == 0.0f);
    check(near(kindAlpha(PrecipKind::Snow, 0.0f, 0.0f), 0.76f));
    check(kindAlpha(PrecipKind::Snow, 1.0f, 0.0f) == 0.0f);
    check(near(kindAlpha(PrecipKind::Sleet, 0.0f, 0.0f), 0.52f));
    check(kindAlpha(PrecipKind::Sleet, 0.0f, 2.0f) == 0.0f);
    check(kindAlpha(PrecipKind::Snow, 0.3f, 0.0f) <
          kindAlpha(PrecipKind::Snow, 0.0f, 0.0f));

    // finalAlpha composition, ceiling, discard threshold.
    check(near(finalAlpha(0.42f, 1.0f, 5.0f, 1.0f), 0.42f));
    check(near(finalAlpha(0.42f, 1.0f, 5.0f, 0.0f), 0.42f * 0.45f));
    check(finalAlpha(0.42f, 0.0f, 5.0f, 1.0f) == 0.0f);
    check(finalAlpha(0.76f, 1.0f, 20.0f, 1.0f) == 0.0f);  // far fade
    check(finalAlpha(0.76f, 1.0f, 0.5f, 1.0f) == 0.0f);   // near fade
    check(finalAlpha(2.0f, 1.0f, 5.0f, 1.0f) == kAlphaCeiling);
    check(discards(0.0039f));
    check(!discards(0.004f));
    check(!discards(0.5f));

    // Lightning tint + premultiplication.
    check(near(litTintChannel(0.8f, 0.0f), 0.8f));
    check(near(litTintChannel(0.8f, 1.0f), 0.8f * 1.65f));
    check(near(premultipliedChannel(1.32f, 0.5f), 0.66f));
    check(premultipliedChannel(1.32f, 0.0f) == 0.0f);

    // Canonical material source (the e3118ece contract, in
    // miniature): must validate clean.
    const std::string canonical =
        "material { name : weather_precip, shadingModel : unlit, "
        "blending : transparent, vertexDomain : world, "
        "depthCulling : true, depthWrite : false, "
        "doubleSided : true, flipUV : false, "
        "requires : [ uv0, uv1 ], parameters : [ "
        "{ type : float3, name : uCameraPos }, "
        "{ type : float3, name : uVolumeSize }, "
        "{ type : float, name : uTime }, "
        "{ type : float, name : uDensity }, "
        "{ type : float, name : uKind }, "
        "{ type : float, name : uFallSpeed }, "
        "{ type : float2, name : uWindDrift }, "
        "{ type : float2, name : uDropSize }, "
        "{ type : float, name : uSwayAmp }, "
        "{ type : float3, name : uTint }, "
        "{ type : float, name : uLightningBoost } ] } "
        "vertex { void materialVertex(inout MaterialVertexInputs "
        "material) { vec2 corner = material.uv0; "
        "vec2 seed = material.uv1; "
        "float dropActive = step(seed.x, "
        "clamp(materialParams.uDensity, 0.0, 1.0)); } } "
        "fragment { void material(inout MaterialInputs material) { "
        "prepareMaterial(material); vec2 c = getUV0() * 2.0; "
        "vec2 seed = getUV1(); "
        "float dropActive = step(seed.x, "
        "clamp(materialParams.uDensity, 0.0, 1.0)); "
        "material.baseColor = vec4(litTint * finalAlpha, "
        "finalAlpha); } }";
    const MaterialValidation good = validateWeatherPrecipMat(canonical);
    check(good.ok());
    check(good.failures() == 0);
    check(good.flipUvOk);
    check(good.vertexUvAccessOk);
    check(good.noReservedWords);
    check(good.parametersOk);

    auto mutated = [&canonical](std::string_view from,
                                std::string_view to) {
        std::string s = canonical;
        const std::size_t pos = s.find(from);
        if (pos != std::string::npos) s.replace(pos, from.size(), to);
        return s;
    };

    // PR #63 regression 1: flipUV true (or dropped) must fail.
    check(!validateWeatherPrecipMat(
               mutated("flipUV : false", "flipUV : true"))
               .flipUvOk);
    check(!validateWeatherPrecipMat(mutated("flipUV : false, ", ""))
               .flipUvOk);

    // PR #63 regression 2: fragment-only UV getters in vertex.
    check(!validateWeatherPrecipMat(
               mutated("vec2 corner = material.uv0;",
                       "vec2 corner = getUV0();"))
               .vertexUvAccessOk);
    check(!validateWeatherPrecipMat(
               mutated("vec2 seed = material.uv1;",
                       "vec2 seed = getUV1();"))
               .vertexUvAccessOk);

    // PR #63 regression 3: the reserved keyword returns.
    check(!validateWeatherPrecipMat(
               mutated("float dropActive = step(seed.x, "
                       "clamp(materialParams.uDensity, 0.0, 1.0)); } }",
                       "float active = step(seed.x, "
                       "clamp(materialParams.uDensity, 0.0, 1.0)); } }"))
               .noReservedWords);
    // ...but dropActive itself never trips the token scan, and
    // another reserved word in the fragment also fails.
    check(validateWeatherPrecipMat(canonical).noReservedWords);
    check(!validateWeatherPrecipMat(
               mutated("prepareMaterial(material);",
                       "prepareMaterial(material); float filter = 0.0;"))
               .noReservedWords);

    // Header / parameter drift must fail.
    check(!validateWeatherPrecipMat(
               mutated("depthWrite : false", "depthWrite : true"))
               .depthWriteOk);
    check(!validateWeatherPrecipMat(
               mutated("depthCulling : true", "depthCulling : false"))
               .depthCullingOk);
    check(!validateWeatherPrecipMat(
               mutated("vertexDomain : world", "vertexDomain : object"))
               .vertexDomainOk);
    check(!validateWeatherPrecipMat(
               mutated("{ type : float2, name : uWindDrift }",
                       "{ type : float3, name : uWindDrift }"))
               .parametersOk);
    check(!validateWeatherPrecipMat(
               mutated("{ type : float, name : uLightningBoost }", ""))
               .parametersOk);
    check(!validateWeatherPrecipMat(
               mutated("requires : [ uv0, uv1 ]", "requires : [ uv0 ]"))
               .requiresOk);

    // Premultiplied output removed / straight alpha must fail.
    check(!validateWeatherPrecipMat(
               mutated("material.baseColor = vec4(litTint * "
                       "finalAlpha, finalAlpha);",
                       "material.baseColor = vec4(litTint, "
                       "finalAlpha);"))
               .premultipliedOutputOk);

    // Empty / garbage source fails closed, never crashes.
    check(!validateWeatherPrecipMat("").ok());
    check(validateWeatherPrecipMat("").failures() == 16);
    check(!validateWeatherPrecipMat("material { }").ok());

    return r;
}

}  // namespace linkpoint::weather_precip_material
