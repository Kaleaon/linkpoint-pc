// WaterMaterialDriverPolicy.h -- Windows mirror of Android
// PR #61 merge cd40b9cb1656423855ad607c738889000666d9db
// (parents 46ea14d6 + 2c319446, 9 files +521/-553): "Share
// WaterMaterialDriver across EnvironmentRenderer and
// WaterPrimRenderer". Android added WaterMaterialDriver.kt
// (+319: WaterSurfaceParams + one shared driver owning the
// water.mat and underwater.mat instances, every sampler bind
// and uniform write, and the above/underwater instance swap),
// slimmed EnvironmentRenderer.kt (+44/-268) and
// WaterPrimRenderer.kt (+54/-220) down to populating
// WaterSurfaceParams, deduped WorldRenderer's paired binds
// behind bindWaterEnvironmentMap/bindWaterRefractionMap
// (+14/-6), and repointed 5 guard tests at the shared driver.
// Zero core/base files, so base is untouched (U-67 in flight).
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no
// UI, no file IO. The WinUI shell has no live Filament
// world-renderer / water surface yet, so this pins the
// contract that surface must implement; no live wiring is
// claimed.
//
// Windows translation (never a literal Android copy): the
// dedup discipline travels, the mechanism is re-expressed for
// a C++/WinRT desktop shell. Where Android's driver calls
// MaterialInstance.setParameter directly, this policy is a
// pure state machine that RETURNS the ordered action list
// (uniform writes, sampler binds, instance swap, destroys)
// for the one future Windows TU (WaterMaterialDriver.h/.cpp,
// over Filament C++ on Vulkan) to execute verbatim. Exactly
// that TU may write water/underwater uniforms -- the source
// guard below mirrors Android's 5 repointed guard tests.
// Region water and prim water differ ONLY in how they fill
// WaterSurfaceParams (regionParams/primParams below); the
// driver itself is shared, per PR #61. Desktop parameters:
// mouse+keyboard multi-window shell, no touch/lifecycle
// surface in this contract; texture identity is an opaque
// handle (0 = none, negative = the white / white-cubemap
// placeholders), never a Filament Texture* in this header.
//
// Values Android resolves in core (resolveWaterNormalBind,
// WaterGlint, WaterFog, WaterPrimRefraction.resolve,
// cutsForLevel, setAtmosphereUniforms) are injected as
// resolved inputs -- this header does not reinvent them; the
// base C ABI / core port supplies them at wiring time.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile, no Filament link.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <string_view>
#include <vector>

namespace linkpoint::water_material_driver {

// ---- Wave tables + init defaults (verbatim from PR #61) ------

// Wave tables from the web renderer (WATER_WAVES in sky.ts).
inline constexpr std::array<float, 4> kFrequency{
    17.951958f, 12.566371f, 8.975979f, 15.707963f};
inline constexpr std::array<float, 4> kPhase{1.73f, 0.64f, 1.27f, 0.9f};
inline constexpr std::array<float, 4> kAmplitude{0.5f, 0.5f, 0.3f, 0.4f};
inline constexpr std::array<float, 4> kDirection01{1.0f, 0.3f, 0.4f, 0.75f};
inline constexpr std::array<float, 4> kDirection23{-0.5f, 0.7f, 0.63f, -0.3f};
inline constexpr float kNormalScale = 0.06f;
inline constexpr float kSunUpInit = 1.0f;
inline constexpr float kRefractionDepthInit = 1.0f;
// Underwater instance seeds: uLightDir (0,0,1), uVolumetric 0.
inline constexpr std::array<float, 3> kUnderwaterLightDirInit{0.0f, 0.0f, 1.0f};

// Texture identity handles. 0 = no texture; placeholders are
// distinct negatives so identity gating can tell them apart.
using TextureHandle = std::int64_t;
inline constexpr TextureHandle kNoTexture = 0;
inline constexpr TextureHandle kWhiteTexture = -1;
inline constexpr TextureHandle kWhiteCubemap = -2;

enum class SamplerKind {
    MaterialsSampler, // materials.sampler (normal/env maps)
    ClampLinear,      // materials.clampLinearSampler (refraction)
};

enum class Target { Water,
                    Underwater };

enum class ActionKind {
    SetFloat,
    SetVec2,
    SetVec3,
    SetVec4,
    BindSampler,
    AtmosphereUniforms, // setAtmosphereUniforms(waterMi, sample)
    ApplyDisplacers,    // materials.applyDisplacers(waterMi, cuts)
    SwapMaterial,       // setMaterialInstanceAt(inst, 0, mi)
    DestroyInstance,    // engine.destroyMaterialInstance(mi)
};

struct Action {
    ActionKind kind = ActionKind::SetFloat;
    Target target = Target::Water;
    std::string_view name; // uniform name, when any
    std::array<float, 4> values{0, 0, 0, 0};
    TextureHandle texture = kNoTexture; // BindSampler only
    SamplerKind sampler = SamplerKind::MaterialsSampler;
    int count = 0; // ApplyDisplacers cut count
};

struct Uuid {
    std::uint64_t hi = 0;
    std::uint64_t lo = 0;
    bool operator==(const Uuid& o) const { return hi == o.hi && lo == o.lo; }
    bool operator!=(const Uuid& o) const { return !(*this == o); }
};

enum class DisplacerTarget { Region,
                             Prims };

// ---- WaterSurfaceParams (field-for-field, defaults exact) ----

struct WaterSurfaceParams {
    float fogColorR = 0;
    float fogColorG = 0;
    float fogColorB = 0;
    float fogDensity = 0;
    double fogModifier = 0;
    float fresnelScale = 0;
    float fresnelOffset = 0;
    float timeSeconds = 0;
    float pixelAngle = 0;
    float waterHeight = 0;
    float waveDir1X = 0;
    float waveDir1Y = 0;
    float waveDir2X = 0;
    float waveDir2Y = 0;
    float normalScaleMapX = 0;
    float normalScaleMapY = 0;
    float normalScaleMapZ = 0;
    Uuid normalMapCurrent{};
    // Android default: normalMapNext = normalMapCurrent.
    std::optional<Uuid> normalMapNext;
    float waterBlend = 0.0f;
    double blurMultiplier = 0;
    float refractionAbove = 0;
    float refractionBelow = 0;
    // Core RefractionMode as an opaque code; absent = null.
    std::optional<int> refractionMode;
    std::optional<float> refractionDepth;
    std::optional<float> dispersion;
    float turbulence = 0.0f;
    bool dynamicWaves = true;
    float caustics = 0.0f;
    bool volumetricLighting = false;
    int displacerCount = 0; // displacers list, geometry stays core-side
    DisplacerTarget displacerTarget = DisplacerTarget::Region;

    Uuid resolvedNormalMapNext() const {
        return normalMapNext.value_or(normalMapCurrent);
    }
};

// Environment sample slice the driver reads (EnvSample.state).
struct EnvSampleSlice {
    std::array<double, 3> lightDirection{0, 0, 0};
    std::array<double, 3> lightDiffuse{0, 0, 0};
    bool sunUp = true;
    std::array<double, 3> sunAmbient{0, 0, 0};
    std::array<double, 3> moonAmbient{0, 0, 0};
};

// Core-resolved values injected per sync (never reinvented).
struct ResolvedDerived {
    float roughness = 0;                    // WaterGlint.glintRoughness(blur)
    float reflectionLod = 0;                // WaterGlint.probeLod(rough, levels)
    std::array<float, 3> specular{0, 0, 0}; // WaterGlint.waterSpecular
    float refractionOffset = 0;             // WaterPrimRefraction.resolve
    std::optional<float> refractionEta;     // null writes 0
    float refractionDispersion = 0;
    float refractionDepthMeters = 0;
    float underwaterFogDensity = 0; // WaterFog.modified...(..., true)
    float fogKS = 0;                // WaterFog.waterFogKS(lightDirZ)
    int displacerCutCount = 0;      // cutsForLevel(...) result size
};

// resolveWaterNormalBind outcome + gpuTextures readiness.
struct NormalBindInput {
    TextureHandle currentTexture = kNoTexture; // gpuTextures.get(current)
    TextureHandle nextTexture = kNoTexture;    // gpuTextures.get(next)
    bool useNormalMap = false;                 // bind.useNormalMap
    Uuid bindCurrentId{};
    Uuid bindNextId{};
};

// ---- The shared driver state machine --------------------------

class WaterMaterialDriverPolicy {
  public:
    // Seeds both instances exactly as PR #61 init, then binds
    // any mid-session environment/refraction textures.
    WaterMaterialDriverPolicy(TextureHandle initialEnvironmentMap = kNoTexture,
                              TextureHandle initialRefractionMap = kNoTexture) {
        auto& a = initActions_;
        a.push_back(vec4("uFrequency", kFrequency));
        a.push_back(vec4("uPhase", kPhase));
        a.push_back(vec4("uAmplitude", kAmplitude));
        a.push_back(vec4("uDirection01", kDirection01));
        a.push_back(vec4("uDirection23", kDirection23));
        a.push_back(scalar("uNormalScale", kNormalScale));
        a.push_back(scalar("uSunUp", kSunUpInit));
        // Normal-map path bound white until the first fetch lands.
        a.push_back(bind("uNormalMap", kWhiteTexture,
                         SamplerKind::MaterialsSampler));
        a.push_back(bind("uNormalMap2", kWhiteTexture,
                         SamplerKind::MaterialsSampler));
        a.push_back(scalar("uUseNormalMap", 0.0f));
        a.push_back(scalar("uWaterBlend", 0.0f));
        a.push_back(bind("uEnvironmentMap", kWhiteCubemap,
                         SamplerKind::MaterialsSampler));
        a.push_back(scalar("uUseEnvironmentMap", 0.0f));
        // Refraction: white + analytic path until the first bind.
        a.push_back(bind("uRefractionMap", kWhiteTexture,
                         SamplerKind::ClampLinear));
        a.push_back(scalar("uUseRefraction", 0.0f));
        a.push_back(scalar("uRefractionOffset", 0.0f));
        a.push_back(scalar("uRefractionEta", 0.0f));
        a.push_back(scalar("uRefractionDispersion", 0.0f));
        a.push_back(scalar("uRefractionDepth", kRefractionDepthInit));
        // Explicit defaults; never rely on matc reflection defaults.
        a.push_back(scalar("uDynamicWaves", 1.0f));
        a.push_back(scalar("uTurbulence", 0.0f));
        a.push_back(scalar("uCaustics", 0.0f));
        a.push_back(scalar("uDisplacerCount", 0.0f));
        a.push_back(vec3(Target::Underwater, "uLightDir",
                         kUnderwaterLightDirInit));
        a.push_back(scalar(Target::Underwater, "uVolumetric", 0.0f));
        appendAll(a, bindEnvironmentMap(initialEnvironmentMap));
        appendAll(a, bindRefractionMap(initialRefractionMap));
    }

    const std::vector<Action>& initActions() const { return initActions_; }
    bool isUnderwater() const { return underwaterApplied_; }
    bool normalMapEnabled() const { return normalMapEnabled_; }

    // Identity-gated cubemap bind; null restores the white
    // cubemap placeholder and disables the env-map path.
    std::vector<Action> bindEnvironmentMap(TextureHandle texture) {
        std::vector<Action> out;
        if (texture == appliedEnvironmentMap_) return out;
        out.push_back(bind("uEnvironmentMap",
                           texture != kNoTexture ? texture : kWhiteCubemap,
                           SamplerKind::MaterialsSampler));
        out.push_back(scalar("uUseEnvironmentMap",
                             texture != kNoTexture ? 1.0f : 0.0f));
        appliedEnvironmentMap_ = texture;
        return out;
    }

    // Identity-gated refraction bind; ALWAYS clamp-linear so
    // non-mipmapped offscreen targets never sample mipmaps or
    // wrap across screen edges.
    std::vector<Action> bindRefractionMap(TextureHandle texture) {
        std::vector<Action> out;
        if (texture == appliedRefractionMap_) return out;
        out.push_back(bind("uRefractionMap",
                           texture != kNoTexture ? texture : kWhiteTexture,
                           SamplerKind::ClampLinear));
        out.push_back(scalar("uUseRefraction",
                             texture != kNoTexture ? 1.0f : 0.0f));
        appliedRefractionMap_ = texture;
        return out;
    }

    // Push every water + underwater uniform for this sync, in
    // PR #61 order, then swap the entity instance on crossing.
    std::vector<Action> update(bool entityInstanceValid,
                               const EnvSampleSlice& sample,
                               const std::array<float, 3>& camera,
                               const WaterSurfaceParams& p,
                               const ResolvedDerived& d,
                               const NormalBindInput& normal,
                               bool wantUnderwater) {
        std::vector<Action> out;
        const auto ld = toFloat3(sample.lightDirection);
        const auto lc = toFloat3(sample.lightDiffuse);
        const auto am = toFloat3(sample.sunUp ? sample.sunAmbient
                                              : sample.moonAmbient);
        out.push_back(marker(ActionKind::AtmosphereUniforms));
        out.push_back(vec3("uFogColor", {p.fogColorR, p.fogColorG, p.fogColorB}));
        out.push_back(scalar("uFogDensity", p.fogDensity));
        out.push_back(scalar("uFresnelScale", p.fresnelScale));
        out.push_back(scalar("uFresnelOffset", p.fresnelOffset));
        out.push_back(vec3("uLightDir", ld));
        out.push_back(vec3("uLightColor", lc));
        out.push_back(vec3("uSurfaceAmbient", am));
        out.push_back(vec3("uCameraPos", camera));
        out.push_back(scalar("uTime", p.timeSeconds));
        out.push_back(scalar("uPixelAngle", p.pixelAngle));
        out.push_back(scalar("uWaterHeight", p.waterHeight));
        Action disp = marker(ActionKind::ApplyDisplacers);
        disp.count = d.displacerCutCount;
        out.push_back(disp);
        out.push_back(vec2("uWaveDir1", p.waveDir1X, p.waveDir1Y));
        out.push_back(vec2("uWaveDir2", p.waveDir2X, p.waveDir2Y));
        out.push_back(vec3("uNormalScaleMap",
                           {p.normalScaleMapX, p.normalScaleMapY,
                            p.normalScaleMapZ}));
        out.push_back(scalar("uWaterBlend", p.waterBlend));
        out.push_back(scalar("uTurbulence", p.turbulence));
        out.push_back(scalar("uDynamicWaves", p.dynamicWaves ? 1.0f : 0.0f));
        out.push_back(scalar("uCaustics", p.caustics));
        appendAll(out, bindNormalMaps(normal));
        out.push_back(scalar("uRoughness", d.roughness));
        out.push_back(scalar("uReflectionLod", d.reflectionLod));
        out.push_back(vec3("uSpecular", d.specular));
        out.push_back(scalar("uRefractionOffset", d.refractionOffset));
        out.push_back(scalar("uRefractionEta", d.refractionEta.value_or(0.0f)));
        out.push_back(scalar("uRefractionDispersion", d.refractionDispersion));
        out.push_back(scalar("uRefractionDepth", d.refractionDepthMeters));

        // All 9 underwater uniforms ride every sync so the swap
        // never shows stale values.
        const Target uw = Target::Underwater;
        out.push_back(vec3(uw, "uFogColor",
                           {p.fogColorR, p.fogColorG, p.fogColorB}));
        out.push_back(scalar(uw, "uFogDensity", d.underwaterFogDensity));
        out.push_back(scalar(uw, "uFogKS", d.fogKS));
        out.push_back(scalar(uw, "uWaterHeight", p.waterHeight));
        out.push_back(vec3(uw, "uCameraPos", camera));
        out.push_back(vec3(uw, "uSurfaceAmbient", am));
        out.push_back(vec3(uw, "uLightColor", lc));
        out.push_back(vec3(uw, "uLightDir", ld));
        out.push_back(scalar(uw, "uVolumetric",
                             p.volumetricLighting ? 1.0f : 0.0f));

        if (wantUnderwater != underwaterApplied_) {
            if (entityInstanceValid) {
                Action swap = marker(ActionKind::SwapMaterial);
                swap.target = wantUnderwater ? Target::Underwater
                                             : Target::Water;
                out.push_back(swap);
            }
            // PR #61 as-is: the applied flag flips even when the
            // renderable instance is 0 and no swap was issued.
            underwaterApplied_ = wantUnderwater;
        }
        return out;
    }

    // Rebind/unbind normal samplers referencing oldTexture
    // before Filament destroys it (TextureLifecycleGuard).
    std::vector<Action> onBeforeDestroyTexture(TextureHandle oldTexture,
                                               TextureHandle replacement) {
        std::vector<Action> out;
        if (appliedNormalMapTex_ != oldTexture &&
            appliedNormalMap2Tex_ != oldTexture) {
            return out;
        }
        const TextureHandle target =
            replacement != kNoTexture ? replacement : kWhiteTexture;
        if (appliedNormalMapTex_ == oldTexture) {
            out.push_back(bind("uNormalMap", target,
                               SamplerKind::MaterialsSampler));
            appliedNormalMapTex_ = replacement;
            if (replacement == kNoTexture) appliedNormalMap_.reset();
        }
        if (appliedNormalMap2Tex_ == oldTexture) {
            out.push_back(bind("uNormalMap2", target,
                               SamplerKind::MaterialsSampler));
            appliedNormalMap2Tex_ = replacement;
            if (replacement == kNoTexture) appliedNormalMap2_.reset();
        }
        if (replacement == kNoTexture && normalMapEnabled_) {
            out.push_back(scalar("uUseNormalMap", 0.0f));
            normalMapEnabled_ = false;
        }
        return out;
    }

    // Destroy water instance, then underwater instance.
    std::vector<Action> destroy() const {
        Action w = marker(ActionKind::DestroyInstance);
        w.target = Target::Water;
        Action u = marker(ActionKind::DestroyInstance);
        u.target = Target::Underwater;
        return {w, u};
    }

  private:
    static Action marker(ActionKind kind) {
        Action a;
        a.kind = kind;
        return a;
    }
    static Action scalar(std::string_view name, float v) {
        return scalar(Target::Water, name, v);
    }
    static Action scalar(Target t, std::string_view name, float v) {
        Action a;
        a.kind = ActionKind::SetFloat;
        a.target = t;
        a.name = name;
        a.values = {v, 0, 0, 0};
        return a;
    }
    static Action vec2(std::string_view name, float x, float y) {
        Action a;
        a.kind = ActionKind::SetVec2;
        a.name = name;
        a.values = {x, y, 0, 0};
        return a;
    }
    static Action vec3(std::string_view name,
                       const std::array<float, 3>& v) {
        return vec3(Target::Water, name, v);
    }
    static Action vec3(Target t, std::string_view name,
                       const std::array<float, 3>& v) {
        Action a;
        a.kind = ActionKind::SetVec3;
        a.target = t;
        a.name = name;
        a.values = {v[0], v[1], v[2], 0};
        return a;
    }
    static Action vec4(std::string_view name,
                       const std::array<float, 4>& v) {
        Action a;
        a.kind = ActionKind::SetVec4;
        a.name = name;
        a.values = v;
        return a;
    }
    static Action bind(std::string_view name, TextureHandle tex,
                       SamplerKind sampler) {
        Action a;
        a.kind = ActionKind::BindSampler;
        a.name = name;
        a.texture = tex;
        a.sampler = sampler;
        return a;
    }
    static std::array<float, 3> toFloat3(const std::array<double, 3>& v) {
        return {static_cast<float>(v[0]), static_cast<float>(v[1]),
                static_cast<float>(v[2])};
    }
    static void appendAll(std::vector<Action>& dst,
                          const std::vector<Action>& src) {
        dst.insert(dst.end(), src.begin(), src.end());
    }

    std::vector<Action> bindNormalMaps(const NormalBindInput& n) {
        std::vector<Action> out;
        if (n.useNormalMap && n.currentTexture != kNoTexture) {
            const TextureHandle curTex = n.currentTexture;
            const TextureHandle nxtTex =
                n.nextTexture != kNoTexture ? n.nextTexture : curTex;
            if (!appliedNormalMap_.has_value() ||
                *appliedNormalMap_ != n.bindCurrentId ||
                appliedNormalMapTex_ != curTex) {
                out.push_back(bind("uNormalMap", curTex,
                                   SamplerKind::MaterialsSampler));
                appliedNormalMap_ = n.bindCurrentId;
                appliedNormalMapTex_ = curTex;
            }
            if (!appliedNormalMap2_.has_value() ||
                *appliedNormalMap2_ != n.bindNextId ||
                appliedNormalMap2Tex_ != nxtTex) {
                out.push_back(bind("uNormalMap2", nxtTex,
                                   SamplerKind::MaterialsSampler));
                appliedNormalMap2_ = n.bindNextId;
                appliedNormalMap2Tex_ = nxtTex;
            }
            if (!normalMapEnabled_) {
                out.push_back(scalar("uUseNormalMap", 1.0f));
                normalMapEnabled_ = true;
            }
        } else if (normalMapEnabled_) {
            out.push_back(bind("uNormalMap", kWhiteTexture,
                               SamplerKind::MaterialsSampler));
            out.push_back(bind("uNormalMap2", kWhiteTexture,
                               SamplerKind::MaterialsSampler));
            out.push_back(scalar("uUseNormalMap", 0.0f));
            normalMapEnabled_ = false;
            appliedNormalMap_.reset();
            appliedNormalMapTex_ = kNoTexture;
            appliedNormalMap2_.reset();
            appliedNormalMap2Tex_ = kNoTexture;
        }
        return out;
    }

    std::vector<Action> initActions_;
    bool underwaterApplied_ = false;
    std::optional<Uuid> appliedNormalMap_;
    TextureHandle appliedNormalMapTex_ = kNoTexture;
    std::optional<Uuid> appliedNormalMap2_;
    TextureHandle appliedNormalMap2Tex_ = kNoTexture;
    bool normalMapEnabled_ = false;
    TextureHandle appliedEnvironmentMap_ = kNoTexture;
    TextureHandle appliedRefractionMap_ = kNoTexture;
};

// ---- Region vs prim parameter population (the only delta) -----

struct RegionWaterInputs {
    std::array<float, 3> fogColor{0, 0, 0};
    float fogDensity = 0;
    double fogModifier = 0;
    float fresnelScale = 0;
    float fresnelOffset = 0;
    float timeSeconds = 0;
    float pixelAngle = 0;
    float waterHeight = 0;
    std::array<float, 2> wave1Direction{0, 0};
    std::array<float, 2> wave2Direction{0, 0};
    std::array<float, 3> normalScale{0, 0, 0};
    Uuid normalMap{};
    Uuid normalMapNext{};
    float waterBlend = 0;
    double blurMultiplier = 0;
    float scaleAbove = 0; // refractionAbove
    float scaleBelow = 0; // refractionBelow
    int displacerCount = 0;
};

// Region water: cross-fade next map + blend, REGION displacers,
// every prim-only knob stays at its WaterSurfaceParams default
// (dynamicWaves true, turbulence/caustics 0, volumetric false,
// refraction mode/depth/dispersion absent).
inline WaterSurfaceParams regionParams(const RegionWaterInputs& in) {
    WaterSurfaceParams p;
    p.fogColorR = in.fogColor[0];
    p.fogColorG = in.fogColor[1];
    p.fogColorB = in.fogColor[2];
    p.fogDensity = in.fogDensity;
    p.fogModifier = in.fogModifier;
    p.fresnelScale = in.fresnelScale;
    p.fresnelOffset = in.fresnelOffset;
    p.timeSeconds = in.timeSeconds;
    p.pixelAngle = in.pixelAngle;
    p.waterHeight = in.waterHeight;
    p.waveDir1X = in.wave1Direction[0];
    p.waveDir1Y = in.wave1Direction[1];
    p.waveDir2X = in.wave2Direction[0];
    p.waveDir2Y = in.wave2Direction[1];
    p.normalScaleMapX = in.normalScale[0];
    p.normalScaleMapY = in.normalScale[1];
    p.normalScaleMapZ = in.normalScale[2];
    p.normalMapCurrent = in.normalMap;
    p.normalMapNext = in.normalMapNext;
    p.waterBlend = in.waterBlend;
    p.blurMultiplier = in.blurMultiplier;
    p.refractionAbove = in.scaleAbove;
    p.refractionBelow = in.scaleBelow;
    p.displacerCount = in.displacerCount;
    p.displacerTarget = DisplacerTarget::Region;
    return p;
}

struct PrimWaterInputs {
    std::array<float, 3> fogColor{0, 0, 0};
    float fogDensity = 0;
    float fogModifier = 0;
    float fresnelScale = 0;
    float fresnelOffset = 0;
    float scaledTimeSeconds = 0; // WaterPrimWind.scaledTime(...)
    float pixelAngle = 0;
    float waterLevel = 0;
    std::array<float, 2> largeDirection{0, 0};
    std::array<float, 2> smallDirection{0, 0};
    std::array<float, 3> normalScale{0, 0, 0};
    Uuid normalMapId{};
    float blurMultiplier = 0;
    float refractionAbove = 0;
    float refractionBelow = 0;
    std::optional<int> refractionMode;
    std::optional<float> refractionDepth;
    std::optional<float> dispersion;
    std::optional<float> turbulence;
    std::optional<bool> dynamicWaves;
    std::optional<float> caustics;
    std::optional<bool> volumetricLighting;
    int displacerCount = 0;
};

// Prim water: single normal map (next defaults to current),
// waterBlend 0, PRIMS displacers, description knobs with
// Android's exact absent-value rules: turbulence/caustics
// absent = 0, dynamicWaves absent = true (!= false),
// volumetric absent = false (== true).
inline WaterSurfaceParams primParams(const PrimWaterInputs& in) {
    WaterSurfaceParams p;
    p.fogColorR = in.fogColor[0];
    p.fogColorG = in.fogColor[1];
    p.fogColorB = in.fogColor[2];
    p.fogDensity = in.fogDensity;
    p.fogModifier = static_cast<double>(in.fogModifier);
    p.fresnelScale = in.fresnelScale;
    p.fresnelOffset = in.fresnelOffset;
    p.timeSeconds = in.scaledTimeSeconds;
    p.pixelAngle = in.pixelAngle;
    p.waterHeight = in.waterLevel;
    p.waveDir1X = in.largeDirection[0];
    p.waveDir1Y = in.largeDirection[1];
    p.waveDir2X = in.smallDirection[0];
    p.waveDir2Y = in.smallDirection[1];
    p.normalScaleMapX = in.normalScale[0];
    p.normalScaleMapY = in.normalScale[1];
    p.normalScaleMapZ = in.normalScale[2];
    p.normalMapCurrent = in.normalMapId;
    p.blurMultiplier = static_cast<double>(in.blurMultiplier);
    p.refractionAbove = in.refractionAbove;
    p.refractionBelow = in.refractionBelow;
    p.refractionMode = in.refractionMode;
    p.refractionDepth = in.refractionDepth;
    p.dispersion = in.dispersion;
    p.turbulence = in.turbulence.value_or(0.0f);
    p.dynamicWaves = !in.dynamicWaves.has_value() || *in.dynamicWaves;
    p.caustics = in.caustics.value_or(0.0f);
    p.volumetricLighting =
        in.volumetricLighting.has_value() && *in.volumetricLighting;
    p.displacerCount = in.displacerCount;
    p.displacerTarget = DisplacerTarget::Prims;
    return p;
}

// ---- WorldRenderer paired-bind dispatch -----------------------

enum class WaterBindRecipient { Region,
                                Prims };

// bindWaterEnvironmentMap / bindWaterRefractionMap forward to
// BOTH renderers, region first; each driver identity-gates, so
// re-passing the same texture is a no-op and null restores
// placeholders. Unbind (null) must precede reflections
// uninstall destroying the old cubemap (guard below).
inline constexpr std::array<WaterBindRecipient, 2> kBindDispatchOrder{
    WaterBindRecipient::Region, WaterBindRecipient::Prims};

// ---- Source guard (mirrors the 5 repointed Android tests) -----

struct SourceFile {
    std::string_view name;
    std::string_view text;
};

struct GuardResult {
    bool driverExists = false;
    bool onlyDriverWritesWaterUniforms = false;
    bool regionDelegates = false;
    bool primDelegates = false;
    bool worldForwardsEnvironment = false;
    bool worldForwardsRefraction = false;
    bool unbindBeforeUninstall = false;
    bool refractionClampOnly = false;
    bool driverSetsCaustics = false;
    bool driverSetsDynamicWaves = false;
    bool driverSetsVolumetric = false;
    int failures() const {
        const bool flags[] = {driverExists, onlyDriverWritesWaterUniforms,
                              regionDelegates, primDelegates,
                              worldForwardsEnvironment,
                              worldForwardsRefraction,
                              unbindBeforeUninstall, refractionClampOnly,
                              driverSetsCaustics, driverSetsDynamicWaves,
                              driverSetsVolumetric};
        int n = 0;
        for (bool f : flags) {
            if (!f) ++n;
        }
        return n;
    }
    bool ok() const { return failures() == 0; }
};

namespace detail {

inline bool contains(std::string_view hay, std::string_view needle) {
    return hay.find(needle) != std::string_view::npos;
}

inline bool isDriverFile(std::string_view name) {
    return contains(name, "WaterMaterialDriver");
}

// Water/underwater uniform names only the driver TU may write.
inline constexpr std::array<std::string_view, 12> kGuardedUniforms{
    "uNormalMap",
    "uNormalMap2",
    "uEnvironmentMap",
    "uRefractionMap",
    "uUseNormalMap",
    "uUseEnvironmentMap",
    "uUseRefraction",
    "uCaustics",
    "uDynamicWaves",
    "uVolumetric",
    "uRefractionEta",
    "uDisplacerCount",
};

} // namespace detail

inline GuardResult runWaterDriverGuard(const std::vector<SourceFile>& files) {
    GuardResult g;
    std::string_view driver;
    std::string_view region;
    std::string_view prim;
    std::string_view world;
    bool strayWrite = false;
    for (const SourceFile& f : files) {
        if (detail::isDriverFile(f.name)) {
            g.driverExists = true;
            driver = f.text;
        } else {
            for (std::string_view u : detail::kGuardedUniforms) {
                // A setParameter-style write naming the uniform
                // outside the driver TU breaks the dedup.
                if (detail::contains(f.text, "setParameter") &&
                    detail::contains(f.text, u)) {
                    strayWrite = true;
                }
            }
            if (detail::contains(f.name, "EnvironmentRenderer")) region = f.text;
            if (detail::contains(f.name, "WaterPrimRenderer")) prim = f.text;
            if (detail::contains(f.name, "WorldRenderer")) world = f.text;
        }
    }
    g.onlyDriverWritesWaterUniforms = g.driverExists && !strayWrite;
    g.regionDelegates =
        detail::contains(region, "WaterMaterialDriver") &&
        detail::contains(region, "bindEnvironmentMap(texture)") &&
        detail::contains(region, "bindRefractionMap(texture)");
    g.primDelegates =
        detail::contains(prim, "WaterMaterialDriver") &&
        detail::contains(prim, "bindEnvironmentMap(texture)") &&
        detail::contains(prim, "bindRefractionMap(texture)") &&
        detail::contains(prim, "caustics") &&
        detail::contains(prim, "volumetricLighting");
    g.worldForwardsEnvironment =
        detail::contains(world, "bindWaterEnvironmentMap") &&
        detail::contains(world, "environmentRenderer.bindEnvironmentMap(texture)") &&
        detail::contains(world, "waterPrimRenderer.bindEnvironmentMap(texture)");
    g.worldForwardsRefraction =
        detail::contains(world, "bindWaterRefractionMap") &&
        detail::contains(world, "environmentRenderer.bindRefractionMap(texture)") &&
        detail::contains(world, "waterPrimRenderer.bindRefractionMap(texture)");
    {
        const std::size_t unbind = world.find("bindWaterEnvironmentMap(null)");
        const std::size_t uninstall = world.find("reflections.uninstall");
        g.unbindBeforeUninstall = unbind != std::string_view::npos &&
                                  uninstall != std::string_view::npos &&
                                  unbind < uninstall;
    }
    g.refractionClampOnly =
        detail::contains(driver, "uRefractionMap") &&
        detail::contains(driver, "ClampLinear") &&
        !detail::contains(driver, "uRefractionMap\", bind.texture, sampler");
    g.driverSetsCaustics = detail::contains(driver, "uCaustics");
    g.driverSetsDynamicWaves = detail::contains(driver, "uDynamicWaves");
    g.driverSetsVolumetric = detail::contains(driver, "uVolumetric");
    return g;
}

// ---- Self-test -------------------------------------------------

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runWaterMaterialDriverPolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    auto find = [](const std::vector<Action>& v, std::string_view name,
                   Target t = Target::Water) -> const Action* {
        for (const Action& a : v) {
            if (a.name == name && a.target == t) return &a;
        }
        return nullptr;
    };
    auto countName = [](const std::vector<Action>& v,
                        std::string_view name) {
        int n = 0;
        for (const Action& a : v) {
            if (a.name == name) ++n;
        }
        return n;
    };

    // Wave tables verbatim.
    check(kFrequency[0] == 17.951958f && kFrequency[3] == 15.707963f);
    check(kPhase[0] == 1.73f && kPhase[3] == 0.9f);
    check(kAmplitude[2] == 0.3f && kDirection01[1] == 0.3f);
    check(kDirection23[0] == -0.5f && kDirection23[3] == -0.3f);
    check(kNormalScale == 0.06f && kRefractionDepthInit == 1.0f);

    // Params defaults exact.
    {
        WaterSurfaceParams p;
        p.normalMapCurrent = Uuid{7, 8};
        check(p.resolvedNormalMapNext() == Uuid({7, 8}));
        check(p.waterBlend == 0.0f && p.turbulence == 0.0f);
        check(p.dynamicWaves && p.caustics == 0.0f && !p.volumetricLighting);
        check(!p.refractionMode && !p.refractionDepth && !p.dispersion);
        check(p.displacerCount == 0);
    }

    // Init: 25 seed actions, exact order head/tail, placeholders.
    {
        WaterMaterialDriverPolicy d;
        const auto& init = d.initActions();
        check(init.size() == 25);
        check(init[0].name == "uFrequency" &&
              init[0].kind == ActionKind::SetVec4);
        check(init[5].name == "uNormalScale" && init[5].values[0] == 0.06f);
        check(init[7].name == "uNormalMap" &&
              init[7].texture == kWhiteTexture);
        check(init[9].name == "uUseNormalMap" && init[9].values[0] == 0.0f);
        check(init[11].name == "uEnvironmentMap" &&
              init[11].texture == kWhiteCubemap);
        check(init[13].name == "uRefractionMap" &&
              init[13].sampler == SamplerKind::ClampLinear);
        check(init[18].name == "uRefractionDepth" &&
              init[18].values[0] == 1.0f);
        check(init[19].name == "uDynamicWaves" && init[19].values[0] == 1.0f);
        check(init[22].name == "uDisplacerCount" && init[22].values[0] == 0.0f);
        check(init[23].target == Target::Underwater &&
              init[23].name == "uLightDir" && init[23].values[2] == 1.0f);
        check(init[24].target == Target::Underwater &&
              init[24].name == "uVolumetric" && init[24].values[0] == 0.0f);
        check(!d.isUnderwater() && !d.normalMapEnabled());
    }
    // Mid-session seed binds append after the 25 seeds.
    {
        WaterMaterialDriverPolicy d(42, 43);
        check(d.initActions().size() == 29);
        check(d.initActions()[25].name == "uEnvironmentMap" &&
              d.initActions()[25].texture == 42);
        check(d.initActions()[26].name == "uUseEnvironmentMap" &&
              d.initActions()[26].values[0] == 1.0f);
        check(d.initActions()[27].name == "uRefractionMap" &&
              d.initActions()[27].texture == 43 &&
              d.initActions()[27].sampler == SamplerKind::ClampLinear);
        check(d.bindEnvironmentMap(42).empty()); // identity gate
        check(d.bindRefractionMap(43).empty());
        const auto unbind = d.bindEnvironmentMap(kNoTexture);
        check(unbind.size() == 2 && unbind[0].texture == kWhiteCubemap &&
              unbind[1].values[0] == 0.0f);
        check(d.bindEnvironmentMap(kNoTexture).empty());
        const auto unbindR = d.bindRefractionMap(kNoTexture);
        check(unbindR.size() == 2 && unbindR[0].texture == kWhiteTexture &&
              unbindR[0].sampler == SamplerKind::ClampLinear &&
              unbindR[1].values[0] == 0.0f);
    }

    // Region vs prim population.
    {
        RegionWaterInputs in;
        in.normalMap = Uuid{1, 1};
        in.normalMapNext = Uuid{2, 2};
        in.waterBlend = 0.25f;
        in.scaleAbove = 0.5f;
        in.scaleBelow = 0.75f;
        const auto p = regionParams(in);
        check(p.resolvedNormalMapNext() == Uuid({2, 2}));
        check(p.waterBlend == 0.25f && p.refractionAbove == 0.5f &&
              p.refractionBelow == 0.75f);
        check(p.displacerTarget == DisplacerTarget::Region);
        check(p.dynamicWaves && p.turbulence == 0.0f && p.caustics == 0.0f &&
              !p.volumetricLighting && !p.refractionMode);
    }
    {
        PrimWaterInputs in;
        in.normalMapId = Uuid{3, 3};
        const auto p = primParams(in);
        check(p.resolvedNormalMapNext() == Uuid({3, 3})); // single map
        check(p.waterBlend == 0.0f);
        check(p.displacerTarget == DisplacerTarget::Prims);
        check(p.dynamicWaves && !p.volumetricLighting);
        check(p.turbulence == 0.0f && p.caustics == 0.0f);
        in.dynamicWaves = false;
        in.volumetricLighting = true;
        in.turbulence = 0.4f;
        in.caustics = 0.6f;
        const auto q = primParams(in);
        check(!q.dynamicWaves && q.volumetricLighting);
        check(q.turbulence == 0.4f && q.caustics == 0.6f);
    }

    // Update: full order, underwater 9, swap transitions.
    {
        WaterMaterialDriverPolicy d;
        EnvSampleSlice s;
        s.lightDirection = {0.1, 0.2, 0.3};
        s.lightDiffuse = {1.0, 0.9, 0.8};
        s.sunUp = false;
        s.sunAmbient = {0.5, 0.5, 0.5};
        s.moonAmbient = {0.1, 0.1, 0.2};
        WaterSurfaceParams p;
        p.fogColorR = 0.2f;
        p.waterHeight = 20.0f;
        p.dynamicWaves = false;
        p.caustics = 0.7f;
        p.volumetricLighting = true;
        ResolvedDerived der;
        der.roughness = 0.33f;
        der.refractionEta.reset(); // null eta writes 0
        der.underwaterFogDensity = 0.44f;
        der.displacerCutCount = 2;
        NormalBindInput n; // not ready, not used
        const auto out = d.update(true, s, {1, 2, 3}, p, der, n, false);
        check(out[0].kind == ActionKind::AtmosphereUniforms);
        check(out[1].name == "uFogColor");
        check(find(out, "uSurfaceAmbient") != nullptr &&
              find(out, "uSurfaceAmbient")->values[0] == 0.1f); // moon
        check(find(out, "uDynamicWaves")->values[0] == 0.0f);
        check(find(out, "uCaustics")->values[0] == 0.7f);
        check(find(out, "uRoughness")->values[0] == 0.33f);
        check(find(out, "uRefractionEta")->values[0] == 0.0f);
        check(countName(out, "uUseNormalMap") == 0); // never enabled
        int uw = 0;
        for (const Action& a : out) {
            if (a.target == Target::Underwater) ++uw;
        }
        check(uw == 9);
        check(find(out, "uFogDensity", Target::Underwater)->values[0] ==
              0.44f);
        check(find(out, "uVolumetric", Target::Underwater)->values[0] ==
              1.0f);
        check(countName(out, "uFogColor") == 2); // both instances
        bool swapped = false;
        for (const Action& a : out) {
            if (a.kind == ActionKind::SwapMaterial) swapped = true;
        }
        check(!swapped && !d.isUnderwater());

        // Crossing underwater swaps once; staying does not.
        const auto cross = d.update(true, s, {1, 2, 3}, p, der, n, true);
        check(cross.back().kind == ActionKind::SwapMaterial &&
              cross.back().target == Target::Underwater);
        check(d.isUnderwater());
        const auto stay = d.update(true, s, {1, 2, 3}, p, der, n, true);
        check(stay.back().kind != ActionKind::SwapMaterial);
        const auto back = d.update(true, s, {1, 2, 3}, p, der, n, false);
        check(back.back().kind == ActionKind::SwapMaterial &&
              back.back().target == Target::Water);
        // Instance 0: no swap issued, flag still flips (as-is).
        const auto zero = d.update(false, s, {1, 2, 3}, p, der, n, true);
        check(zero.back().kind != ActionKind::SwapMaterial);
        check(d.isUnderwater());
    }

    // Normal-map bind lifecycle.
    {
        WaterMaterialDriverPolicy d;
        EnvSampleSlice s;
        WaterSurfaceParams p;
        ResolvedDerived der;
        NormalBindInput n;
        n.currentTexture = 10;
        n.nextTexture = 11;
        n.useNormalMap = true;
        n.bindCurrentId = Uuid{1, 0};
        n.bindNextId = Uuid{2, 0};
        const auto out = d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(find(out, "uNormalMap") != nullptr &&
              find(out, "uNormalMap")->texture == 10);
        check(find(out, "uNormalMap2") != nullptr &&
              find(out, "uNormalMap2")->texture == 11);
        check(find(out, "uUseNormalMap")->values[0] == 1.0f);
        check(d.normalMapEnabled());
        // Same ids/textures again: no rebind, no re-enable.
        const auto again = d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(countName(again, "uNormalMap") == 0);
        check(countName(again, "uUseNormalMap") == 0);
        // Next texture falls back to current when not uploaded.
        n.bindNextId = Uuid{3, 0};
        n.nextTexture = kNoTexture;
        const auto fb = d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(find(fb, "uNormalMap2") != nullptr &&
              find(fb, "uNormalMap2")->texture == 10);
        // Losing readiness restores white + disables, once.
        n.useNormalMap = false;
        const auto off = d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(find(off, "uNormalMap")->texture == kWhiteTexture);
        check(find(off, "uUseNormalMap")->values[0] == 0.0f);
        check(!d.normalMapEnabled());
        const auto off2 = d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(countName(off2, "uUseNormalMap") == 0);
    }

    // onBeforeDestroyTexture: replacement, null, unrelated.
    {
        WaterMaterialDriverPolicy d;
        EnvSampleSlice s;
        WaterSurfaceParams p;
        ResolvedDerived der;
        NormalBindInput n;
        n.currentTexture = 10;
        n.nextTexture = 10;
        n.useNormalMap = true;
        n.bindCurrentId = Uuid{1, 0};
        n.bindNextId = Uuid{1, 0};
        (void)d.update(true, s, {0, 0, 0}, p, der, n, false);
        check(d.onBeforeDestroyTexture(99, kNoTexture).empty());
        const auto repl = d.onBeforeDestroyTexture(10, 12);
        check(repl.size() == 2); // both samplers rebind
        check(repl[0].texture == 12 && repl[1].texture == 12);
        check(d.normalMapEnabled()); // replacement keeps path on
        const auto gone = d.onBeforeDestroyTexture(12, kNoTexture);
        check(gone.size() == 3); // white, white, use=0
        check(gone[0].texture == kWhiteTexture);
        check(gone[2].name == "uUseNormalMap" && gone[2].values[0] == 0.0f);
        check(!d.normalMapEnabled());
    }

    // Destroy order: water, then underwater.
    {
        WaterMaterialDriverPolicy d;
        const auto out = d.destroy();
        check(out.size() == 2);
        check(out[0].kind == ActionKind::DestroyInstance &&
              out[0].target == Target::Water);
        check(out[1].target == Target::Underwater);
    }

    // Dispatch order region-then-prims.
    check(kBindDispatchOrder[0] == WaterBindRecipient::Region &&
          kBindDispatchOrder[1] == WaterBindRecipient::Prims);

    // Source guard: clean set passes, stray write fails.
    {
        const std::vector<SourceFile> clean{
            {"WaterMaterialDriver.cpp",
             "setParameter(\"uNormalMap\"); setParameter(\"uRefractionMap\", "
             "tex, ClampLinear); uCaustics uDynamicWaves uVolumetric"},
            {"EnvironmentRenderer.cpp",
             "WaterMaterialDriver d; d.bindEnvironmentMap(texture); "
             "d.bindRefractionMap(texture);"},
            {"WaterPrimRenderer.cpp",
             "WaterMaterialDriver d; d.bindEnvironmentMap(texture); "
             "d.bindRefractionMap(texture); caustics volumetricLighting"},
            {"WorldRenderer.cpp",
             "bindWaterEnvironmentMap(null); reflections.uninstall(); "
             "environmentRenderer.bindEnvironmentMap(texture); "
             "waterPrimRenderer.bindEnvironmentMap(texture); "
             "bindWaterRefractionMap(t); "
             "environmentRenderer.bindRefractionMap(texture); "
             "waterPrimRenderer.bindRefractionMap(texture);"},
        };
        check(runWaterDriverGuard(clean).ok());
        auto stray = clean;
        stray[1].text = "WaterMaterialDriver d; "
                        "bindEnvironmentMap(texture); "
                        "bindRefractionMap(texture); "
                        "setParameter(\"uRefractionMap\", t, s);";
        check(!runWaterDriverGuard(stray).onlyDriverWritesWaterUniforms);
        check(runWaterDriverGuard({}).failures() == 11);
    }

    return r;
}

} // namespace linkpoint::water_material_driver
