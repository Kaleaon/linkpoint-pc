// FilamentRendererSafetyPolicy.h — Windows mirror of Android PR #70
// merge 3e699e623f843035ee60ad4f77f5d713dfa8388f ("fix(world):
// prevent Filament MaterialInstance, texture, and shadow cascade
// crashes"; Materials.kt, WorldRenderer.kt, HudRenderer.kt,
// FilamentRendererSafetyTest.kt), mirror cycle 441.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no UI.
// The WinUI shell has no live Filament world-renderer surface yet,
// so this pins the contract that surface must implement; no live
// wiring is claimed. This is the PR70 delta only — the earlier
// e2584fd5 sub-chunk B contract (per-item refused-destroy retry,
// camera-inside-alpha, VRAM budget, breadcrumbs) already lives in
// RendererCrashSafetyPolicy.h (cycle 427) and is not re-mirrored.
//
// Desktop translation: Android matches active MaterialInstances by
// native pointer because getMaterialInstanceAt allocates a fresh
// Java wrapper per call; on Windows the Filament C++ API hands out
// raw pointers, so the same rule is expressed as matching by the
// native handle value, never by wrapper/object identity, and
// scanning every primitive slot (getPrimitiveCount), never the
// face list. A destroyed handle reads as 0 and is treated as
// absent everywhere (keys, binds, use-flags, tracking, destroys).
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <functional>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::filament_renderer_safety {

using NativeHandle = std::uint64_t;
inline constexpr NativeHandle kNoHandle = 0;

// --- Safe native handles (Materials.kt safeMaterial/TextureNativeObject) ---
// Null or already-destroyed reads as 0; the accessor throwing (the
// C++ analogue of Android's IllegalStateException) also reads as 0,
// never propagates into the frame.

struct NativeRef {
    bool present = false;    // false == null reference
    NativeHandle handle = kNoHandle;
    bool destroyed = false;  // native object already destroyed
};

inline NativeHandle safeNativeObject(const NativeRef& ref) {
    if (!ref.present || ref.destroyed) return kNoHandle;
    return ref.handle;
}

template <typename Getter>
inline NativeHandle safeNativeObjectFrom(Getter&& getter) {
    try {
        return getter();
    } catch (...) {
        return kNoHandle;
    }
}

inline bool isAlive(const NativeRef& ref) {
    return safeNativeObject(ref) != kNoHandle;
}

// --- Batch retirement (Materials.kt MaterialRetirementLogic, PR70) ---------
// Scan retired in order: handle 0 (already destroyed) and handles
// absent from the active set are removed from retirement at once
// (onRemoveRetired per item, in scan order); handles still bound
// to a live primitive stay retired. After the scan, onBatchDestroy
// runs exactly once with the destroy list — including when only
// stale entries were purged (empty list), so the caller can purge
// texture bindings for every removed instance — and not at all
// when nothing was removed. Returns the destroy-list size (stale
// purges are not counted). The caller destroys each listed item
// only if its safe handle is still non-zero at destroy time.

template <typename T>
inline int reclaimUnusedBatch(
    std::vector<T>& retired,
    const std::set<NativeHandle>& activeNativeObjects,
    const std::function<NativeHandle(const T&)>& nativeObjectOf,
    const std::function<void(const T&)>& onRemoveRetired,
    const std::function<void(const std::vector<T>&)>& onBatchDestroy) {
    if (retired.empty()) return 0;
    std::vector<T> toDestroy;
    bool anyStale = false;
    auto it = retired.begin();
    while (it != retired.end()) {
        const NativeHandle handle = nativeObjectOf(*it);
        if (handle == kNoHandle) {
            onRemoveRetired(*it);
            anyStale = true;
            it = retired.erase(it);
        } else if (activeNativeObjects.count(handle) == 0) {
            onRemoveRetired(*it);
            toDestroy.push_back(*it);
            it = retired.erase(it);
        } else {
            ++it;  // still bound to a live primitive: keep retired
        }
    }
    if (!toDestroy.empty() || anyStale) onBatchDestroy(toDestroy);
    return static_cast<int>(toDestroy.size());
}

// --- Active-handle collection (WorldRenderer/HudRenderer, PR70) ------------
// Every primitive slot of every drawn renderable is scanned
// (primitive count from the renderable manager, never the face
// list, which can be shorter); zero handles are skipped. HUD
// members contribute the same way unless the HUD is destroyed.
// The beacon contributes its renderable's primitives when it has
// an entity, plus its material handle when it does not use a
// custom filamat.

struct RenderablePrimitives {
    bool hasInstance = false;  // renderable-manager instance != 0
    std::vector<NativeRef> primitives;
};

inline void collectActiveHandles(
    std::set<NativeHandle>& out,
    const std::vector<RenderablePrimitives>& renderables) {
    for (const auto& r : renderables) {
        if (!r.hasInstance) continue;
        for (const auto& prim : r.primitives) {
            const NativeHandle handle = safeNativeObject(prim);
            if (handle != kNoHandle) out.insert(handle);
        }
    }
}

inline void collectHudActiveHandles(
    std::set<NativeHandle>& out, bool hudDestroyed,
    const std::vector<RenderablePrimitives>& members) {
    if (hudDestroyed) return;
    collectActiveHandles(out, members);
}

inline void collectBeaconActiveHandles(
    std::set<NativeHandle>& out,
    const std::optional<RenderablePrimitives>& beaconRenderable,
    const NativeRef& beaconMaterial, bool beaconUsesCustomFilamat) {
    if (beaconRenderable.has_value()) {
        collectActiveHandles(out, {*beaconRenderable});
    }
    if (!beaconUsesCustomFilamat) {
        const NativeHandle handle = safeNativeObject(beaconMaterial);
        if (handle != kNoHandle) out.insert(handle);
    }
}

// --- Texture rebind before destroy (Materials.kt TextureRebindLogic) -------
// Before a texture is destroyed, every tracked slot (live and
// retired instances alike) is rebound to the replacement or the
// white placeholder so no sampler retains a destroyed handle at
// commit time. Dead instances are skipped untouched; tracking the
// replacement happens only when there is one; retiring the stale
// cache key (ABA guard on address reuse) always runs for rebound
// slots. Null/empty slot list is a no-op returning 0.

template <typename Slot, typename Instance>
inline int rebindSlots(
    const std::vector<Slot>* slots, bool hasReplacement,
    const std::function<Instance(const Slot&)>& instanceOf,
    const std::function<bool(const Instance&)>& isInstanceAlive,
    const std::function<void(const Slot&)>& rebindSlot,
    const std::function<void(const Slot&)>& trackReplacement,
    const std::function<void(const Slot&)>& retireSlot) {
    if (slots == nullptr || slots->empty()) return 0;
    int rebound = 0;
    for (const auto& slot : *slots) {
        if (!isInstanceAlive(instanceOf(slot))) continue;
        rebindSlot(slot);
        if (hasReplacement) trackReplacement(slot);
        retireSlot(slot);
        ++rebound;
    }
    return rebound;
}

// onBeforeDestroyTexture plan: a destroyed replacement counts as
// no replacement; the bind target is the valid replacement or the
// white placeholder; use-flags clear only with no valid
// replacement; the replacement is tracked unless it is the white
// or white-cubemap placeholder itself. When the dying texture is
// the current projector texture, live lit/masked instances rebind
// uProjMap to the target (uUseProjector clears with no valid
// replacement), current projector becomes the valid replacement
// (or none), and the last-applied projector record clears when
// there is no valid replacement.
struct TextureDestroyPlan {
    bool hasValidReplacement = false;
    NativeHandle targetHandle = kNoHandle;
    bool trackReplacement = false;
    bool clearUseFlags = false;
    bool projectorRebind = false;
    bool clearProjectorUseFlag = false;
    std::optional<NativeHandle> newCurrentProjector;
    bool clearLastAppliedProjector = false;
};

inline TextureDestroyPlan planOnBeforeDestroyTexture(
    const NativeRef& replacement, NativeHandle whiteHandle,
    NativeHandle whiteCubemapHandle, bool dyingIsCurrentProjector) {
    TextureDestroyPlan plan;
    const NativeHandle valid = safeNativeObject(replacement);
    plan.hasValidReplacement = valid != kNoHandle;
    plan.targetHandle = plan.hasValidReplacement ? valid : whiteHandle;
    plan.trackReplacement = plan.hasValidReplacement &&
                            valid != whiteHandle &&
                            valid != whiteCubemapHandle;
    plan.clearUseFlags = !plan.hasValidReplacement;
    if (dyingIsCurrentProjector) {
        plan.projectorRebind = true;
        plan.clearProjectorUseFlag = !plan.hasValidReplacement;
        if (plan.hasValidReplacement) plan.newCurrentProjector = valid;
        plan.clearLastAppliedProjector = !plan.hasValidReplacement;
    }
    return plan;
}

// Projector rebind touches live instances only.
template <typename T>
inline int forEachAliveInstance(
    const std::vector<T>& instances,
    const std::function<NativeHandle(const T&)>& nativeObjectOf,
    const std::function<void(const T&)>& apply) {
    int applied = 0;
    for (const auto& mi : instances) {
        if (nativeObjectOf(mi) != kNoHandle) {
            apply(mi);
            ++applied;
        }
    }
    return applied;
}

// --- Texture-slot validation at instance creation (PR70) -------------------
// face / lit / lit-masked / lit-skinned creation validates every
// texture slot first: a destroyed texture is treated as absent —
// cache-key native 0, white placeholder bound, use-flag 0, and no
// texture-binding tracking. A live texture keys/binds/tracks by
// its handle with use-flag 1.
struct ValidatedTextureSlot {
    bool valid = false;
    NativeHandle keyNative = kNoHandle;
    NativeHandle bindHandle = kNoHandle;
    float useFlag = 0.0f;
    bool trackBinding = false;
};

inline ValidatedTextureSlot validateTextureSlot(const NativeRef& texture,
                                                NativeHandle whiteHandle) {
    const NativeHandle handle = safeNativeObject(texture);
    if (handle == kNoHandle) {
        return {false, kNoHandle, whiteHandle, 0.0f, false};
    }
    return {true, handle, handle, 1.0f, true};
}

// PBR slot order everywhere: base, normal, metallic-roughness,
// emissive.
inline std::array<ValidatedTextureSlot, 4> validatePbrSlots(
    const NativeRef& base, const NativeRef& normal, const NativeRef& mr,
    const NativeRef& emissive, NativeHandle whiteHandle) {
    return {validateTextureSlot(base, whiteHandle),
            validateTextureSlot(normal, whiteHandle),
            validateTextureSlot(mr, whiteHandle),
            validateTextureSlot(emissive, whiteHandle)};
}

// Sampler/use-flag parameter names pinned by the PR70 diff.
struct SamplerParams {
    const char* textureParam;
    const char* useFlagParam;
};
inline constexpr SamplerParams kUnlitSampler{"uTexture", "uUseTexture"};
inline constexpr std::array<SamplerParams, 4> kSkinnedSamplers{{
    {"baseColorMap", "useBaseColorMap"},
    {"normalMap", "useNormalMap"},
    {"mrMap", "useMrMap"},
    {"emissiveMap", "useEmissiveMap"},
}};

// Spot-projector activation (Materials.reproject): active only
// with both a projector and a live texture; otherwise both
// effective values are none.
inline bool projectorActive(bool hasProjector, const NativeRef& texture) {
    return hasProjector && isAlive(texture);
}

// Destroy-all guard: only live instances are handed to the engine
// destroy call.
inline bool shouldDestroyInstance(const NativeRef& ref) {
    return safeNativeObject(ref) != kNoHandle;
}

// --- Resident re-resolution (WorldRenderer.refreshTextures, PR70) ----------
// After all four PBR slots are fetched, each is re-resolved
// against the resident cache by id so an intra-frame preview-mip
// promotion on a shared texture id cannot leave a destroyed
// handle: with an id and a resident hit, the resident texture
// wins; with no id or no resident hit, the originally fetched
// texture stands (creation-time validation still applies).
inline NativeRef resolveResident(bool hasId,
                                 const std::optional<NativeRef>& resident,
                                 const NativeRef& fetched) {
    if (hasId && resident.has_value()) return *resident;
    return fetched;
}

struct PbrTextureRefs {
    NativeRef base, normal, mr, emissive;
};
struct PbrTextureIds {
    bool hasBase = false, hasNormal = false, hasMr = false,
         hasEmissive = false;
};
struct PbrResidentRefs {
    std::optional<NativeRef> base, normal, mr, emissive;
};

inline PbrTextureRefs resolveResidentPbr(const PbrTextureIds& ids,
                                         const PbrResidentRefs& resident,
                                         const PbrTextureRefs& fetched) {
    return {resolveResident(ids.hasBase, resident.base, fetched.base),
            resolveResident(ids.hasNormal, resident.normal, fetched.normal),
            resolveResident(ids.hasMr, resident.mr, fetched.mr),
            resolveResident(ids.hasEmissive, resident.emissive,
                            fetched.emissive)};
}

// --- Shadow cascades (WorldRenderer.syncSunShadows, PR70) ------------------
// Cascade count clamps to 1..4 before it reaches ShadowOptions;
// split positions are set only when the clamped count exceeds 1,
// from the core selectCascadeSplitPositions (pre-existing shared
// contract, not reimplemented here), whose result is always the
// 3-element strictly-increasing array in (0,1) Filament reads at
// indices 0..2. Map size clamps to 512..maxMapSize; stable is on.
inline int clampCascades(int cascades) {
    return std::clamp(cascades, 1, 4);
}
inline int clampShadowMapSize(int mapSize, int maxMapSize) {
    return std::clamp(mapSize, 512, maxMapSize);
}

struct SunShadowPlan {
    int cascades = 1;
    int mapSize = 512;
    bool applySplitPositions = false;
    bool stable = true;
};

inline SunShadowPlan planSunShadows(int cascades, int mapSize,
                                    int maxMapSize) {
    SunShadowPlan plan;
    plan.cascades = clampCascades(cascades);
    plan.mapSize = clampShadowMapSize(mapSize, maxMapSize);
    plan.applySplitPositions = plan.cascades > 1;
    plan.stable = true;
    return plan;
}

inline constexpr std::size_t kCascadeSplitArrayLength = 3;

inline bool cascadeSplitsValid(const std::array<float, 3>& splits) {
    return splits[0] > 0.0f && splits[0] < 1.0f &&
           splits[1] > splits[0] && splits[1] < 1.0f &&
           splits[2] > splits[1] && splits[2] < 1.0f;
}

// --- Source guard (Windows translation of the Android source tests) --------
// The future renderer TU must route through these entry points;
// identity-based active sets are banned.
struct SourceGuardResult {
    int checks = 0;
    int failures = 0;
};

inline SourceGuardResult runFilamentSafetySourceGuard(
    const std::string& worldSource, const std::string& hudSource,
    const std::string& materialsSource) {
    SourceGuardResult result;
    auto require = [&result](bool ok) {
        ++result.checks;
        if (!ok) ++result.failures;
    };
    auto has = [](const std::string& src, const char* token) {
        return src.find(token) != std::string::npos;
    };
    require(has(worldSource, "getPrimitiveCount"));
    require(has(worldSource, "safeNativeObject"));
    require(has(worldSource, "collectHudActiveHandles"));
    require(has(worldSource, "resolveResidentPbr"));
    require(has(worldSource, "clampCascades"));
    require(has(hudSource, "getPrimitiveCount"));
    require(has(hudSource, "collectHudActiveHandles"));
    require(has(materialsSource, "reclaimUnusedBatch"));
    require(has(materialsSource, "rebindSlots"));
    require(!has(worldSource, "IdentityHashMap"));
    return result;
}

// --- Self-test vectors (host-compiled; counts recorded in STATE) -----------

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runFilamentRendererSafetyPolicySelfTest() {
    SelfTestResult result;
    auto check = [&result](bool ok) {
        ++result.checks;
        if (!ok) ++result.failures;
    };
    auto ref = [](NativeHandle h) { return NativeRef{true, h, false}; };
    auto dead = [](NativeHandle h) { return NativeRef{true, h, true}; };

    // Safe handles: null, destroyed, throwing accessor all read 0.
    check(safeNativeObject(NativeRef{}) == 0);
    check(safeNativeObject(dead(42)) == 0);
    check(safeNativeObject(ref(42)) == 42);
    check(safeNativeObjectFrom([]() -> NativeHandle { throw 1; }) == 0);
    check(safeNativeObjectFrom([]() -> NativeHandle { return 7; }) == 7);
    check(!isAlive(dead(1)) && isAlive(ref(1)) && !isAlive(NativeRef{}));

    // Batch reclaim: bound at primitive indices 0 and 7 survives
    // (fresh wrappers, same handles); unreferenced destroyed once.
    struct Fake {
        std::string label;
        NativeHandle handle;
    };
    {
        std::vector<Fake> retired{{"prim_blend#7", 0xBEEF0007ULL},
                                  {"prim_blend#0", 0xBEEF0000ULL},
                                  {"prim_blend#unused", 0xDEAD0001ULL}};
        std::vector<std::string> removed, destroyed;
        int batchCalls = 0;
        const std::set<NativeHandle> active{0xBEEF0000ULL, 0xAAAA0001ULL,
                                            0xAAAA0002ULL, 0xAAAA0003ULL,
                                            0xAAAA0004ULL, 0xAAAA0005ULL,
                                            0xAAAA0006ULL, 0xBEEF0007ULL};
        int reclaimed = reclaimUnusedBatch<Fake>(
            retired, active, [](const Fake& f) { return f.handle; },
            [&removed](const Fake& f) { removed.push_back(f.label); },
            [&](const std::vector<Fake>& batch) {
                ++batchCalls;
                for (const auto& f : batch) destroyed.push_back(f.label);
            });
        check(reclaimed == 1);
        check(batchCalls == 1);
        check(destroyed.size() == 1 && destroyed[0] == "prim_blend#unused");
        check(removed.size() == 1 && removed[0] == "prim_blend#unused");
        check(retired.size() == 2 && retired[0].label == "prim_blend#7" &&
              retired[1].label == "prim_blend#0");
    }
    // Zero-handle stale purge: uncounted, batch still fires (empty)
    // so bindings purge; bound item stays.
    {
        std::vector<Fake> retired{{"stale", 0}, {"active", 0x1234ULL}};
        std::vector<std::string> removed;
        int batchCalls = 0;
        std::size_t batchSize = 99;
        int reclaimed = reclaimUnusedBatch<Fake>(
            retired, {0x1234ULL}, [](const Fake& f) { return f.handle; },
            [&removed](const Fake& f) { removed.push_back(f.label); },
            [&](const std::vector<Fake>& batch) {
                ++batchCalls;
                batchSize = batch.size();
            });
        check(reclaimed == 0);
        check(removed.size() == 1 && removed[0] == "stale");
        check(batchCalls == 1 && batchSize == 0);
        check(retired.size() == 1 && retired[0].label == "active");
    }
    // Nothing removed: no batch call. Empty retired: 0, no call.
    {
        std::vector<Fake> retired{{"bound", 5}};
        int batchCalls = 0;
        auto batch = [&batchCalls](const std::vector<Fake>&) { ++batchCalls; };
        check(reclaimUnusedBatch<Fake>(retired, {5},
                                       [](const Fake& f) { return f.handle; },
                                       [](const Fake&) {}, batch) == 0);
        std::vector<Fake> none;
        check(reclaimUnusedBatch<Fake>(none, {},
                                       [](const Fake& f) { return f.handle; },
                                       [](const Fake&) {}, batch) == 0);
        check(batchCalls == 0);
    }
    // Scan order: removals and destroy list follow retired order.
    {
        std::vector<Fake> retired{{"a", 1}, {"b", 2}, {"c", 0}, {"d", 3}};
        std::vector<std::string> removed, destroyed;
        int reclaimed = reclaimUnusedBatch<Fake>(
            retired, {2}, [](const Fake& f) { return f.handle; },
            [&removed](const Fake& f) { removed.push_back(f.label); },
            [&destroyed](const std::vector<Fake>& batch) {
                for (const auto& f : batch) destroyed.push_back(f.label);
            });
        check(reclaimed == 2);
        check(removed == std::vector<std::string>({"a", "c", "d"}));
        check(destroyed == std::vector<std::string>({"a", "d"}));
        check(retired.size() == 1 && retired[0].label == "b");
    }

    // Active collection: all primitive slots, no-instance skipped,
    // zero/destroyed skipped; HUD destroyed contributes nothing;
    // beacon primitives + material unless custom filamat.
    {
        std::set<NativeHandle> active;
        collectActiveHandles(active,
                             {{true, {ref(10), dead(11), NativeRef{}, ref(12)}},
                              {false, {ref(13)}}});
        check(active == std::set<NativeHandle>({10, 12}));
        collectHudActiveHandles(active, true, {{true, {ref(20)}}});
        check(active.count(20) == 0);
        collectHudActiveHandles(active, false, {{true, {ref(20)}}});
        check(active.count(20) == 1);
        collectBeaconActiveHandles(active, RenderablePrimitives{true, {ref(30)}},
                                   ref(31), false);
        check(active.count(30) == 1 && active.count(31) == 1);
        collectBeaconActiveHandles(active, std::nullopt, ref(32), true);
        check(active.count(32) == 0);
        collectBeaconActiveHandles(active, std::nullopt, dead(33), false);
        check(active.count(33) == 0);
    }

    // Texture rebind: eviction clears use-flags, promotion tracks
    // replacement, dead instances skipped, null/empty no-op.
    struct Slot {
        int instance;
        std::string cacheKey;
    };
    {
        std::vector<Slot> slots{{100, "k1"}, {100, "k2"}};
        std::vector<std::string> events;
        int rebound = rebindSlots<Slot, int>(
            &slots, false, [](const Slot& s) { return s.instance; },
            [](int id) { return id != 0; },
            [&events](const Slot& s) { events.push_back("rebind:" + s.cacheKey); },
            [&events](const Slot& s) { events.push_back("track:" + s.cacheKey); },
            [&events](const Slot& s) { events.push_back("retire:" + s.cacheKey); });
        check(rebound == 2);
        check(events == std::vector<std::string>(
                            {"rebind:k1", "retire:k1", "rebind:k2", "retire:k2"}));
        events.clear();
        rebound = rebindSlots<Slot, int>(
            &slots, true, [](const Slot& s) { return s.instance; },
            [](int) { return true; },
            [&events](const Slot& s) { events.push_back("rebind:" + s.cacheKey); },
            [&events](const Slot& s) { events.push_back("track:" + s.cacheKey); },
            [&events](const Slot& s) { events.push_back("retire:" + s.cacheKey); });
        check(rebound == 2);
        check(events == std::vector<std::string>({"rebind:k1", "track:k1",
                                                  "retire:k1", "rebind:k2",
                                                  "track:k2", "retire:k2"}));
        std::vector<Slot> mixed{{0, "dead"}, {300, "live"}};
        rebound = rebindSlots<Slot, int>(
            &mixed, false, [](const Slot& s) { return s.instance; },
            [](int id) { return id != 0; }, [](const Slot&) {},
            [](const Slot&) {}, [](const Slot&) {});
        check(rebound == 1);
        std::vector<Slot> empty;
        check(rebindSlots<Slot, int>(nullptr, false,
                                     [](const Slot& s) { return s.instance; },
                                     [](int) { return true; },
                                     [](const Slot&) {}, [](const Slot&) {},
                                     [](const Slot&) {}) == 0);
        check(rebindSlots<Slot, int>(&empty, false,
                                     [](const Slot& s) { return s.instance; },
                                     [](int) { return true; },
                                     [](const Slot&) {}, [](const Slot&) {},
                                     [](const Slot&) {}) == 0);
    }

    // Destroy plan variants (white=1, whiteCubemap=2).
    {
        auto plan = planOnBeforeDestroyTexture(ref(50), 1, 2, false);
        check(plan.hasValidReplacement && plan.targetHandle == 50 &&
              plan.trackReplacement && !plan.clearUseFlags &&
              !plan.projectorRebind);
        plan = planOnBeforeDestroyTexture(NativeRef{}, 1, 2, false);
        check(!plan.hasValidReplacement && plan.targetHandle == 1 &&
              !plan.trackReplacement && plan.clearUseFlags);
        plan = planOnBeforeDestroyTexture(dead(50), 1, 2, false);
        check(!plan.hasValidReplacement && plan.targetHandle == 1 &&
              plan.clearUseFlags);
        plan = planOnBeforeDestroyTexture(ref(1), 1, 2, false);
        check(plan.hasValidReplacement && !plan.trackReplacement &&
              !plan.clearUseFlags);
        plan = planOnBeforeDestroyTexture(ref(2), 1, 2, false);
        check(plan.hasValidReplacement && !plan.trackReplacement);
        plan = planOnBeforeDestroyTexture(ref(50), 1, 2, true);
        check(plan.projectorRebind && !plan.clearProjectorUseFlag &&
              plan.newCurrentProjector == std::optional<NativeHandle>(50) &&
              !plan.clearLastAppliedProjector);
        plan = planOnBeforeDestroyTexture(NativeRef{}, 1, 2, true);
        check(plan.projectorRebind && plan.clearProjectorUseFlag &&
              !plan.newCurrentProjector.has_value() &&
              plan.clearLastAppliedProjector && plan.targetHandle == 1);
    }
    // Projector rebind touches live only.
    {
        std::vector<Fake> instances{{"live", 9}, {"dead", 0}};
        int applied = forEachAliveInstance<Fake>(
            instances, [](const Fake& f) { return f.handle; },
            [](const Fake&) {});
        check(applied == 1);
    }

    // Slot validation: live keys/binds/tracks; destroyed/null is
    // absent (key 0, white bound, flag 0, untracked), per PBR slot.
    {
        auto slot = validateTextureSlot(ref(42), 1);
        check(slot.valid && slot.keyNative == 42 && slot.bindHandle == 42 &&
              slot.useFlag == 1.0f && slot.trackBinding);
        slot = validateTextureSlot(dead(42), 1);
        check(!slot.valid && slot.keyNative == 0 && slot.bindHandle == 1 &&
              slot.useFlag == 0.0f && !slot.trackBinding);
        slot = validateTextureSlot(NativeRef{}, 1);
        check(!slot.valid && slot.bindHandle == 1 && slot.useFlag == 0.0f);
        auto pbr = validatePbrSlots(ref(10), dead(11), NativeRef{}, ref(13), 1);
        check(pbr[0].valid && !pbr[1].valid && !pbr[2].valid && pbr[3].valid);
        check(pbr[1].keyNative == 0 && pbr[3].keyNative == 13);
        check(std::string(kUnlitSampler.textureParam) == "uTexture" &&
              std::string(kUnlitSampler.useFlagParam) == "uUseTexture");
        check(std::string(kSkinnedSamplers[0].textureParam) == "baseColorMap" &&
              std::string(kSkinnedSamplers[3].useFlagParam) ==
                  "useEmissiveMap");
        check(projectorActive(true, ref(5)));
        check(!projectorActive(true, dead(5)));
        check(!projectorActive(false, ref(5)));
        check(shouldDestroyInstance(ref(5)) && !shouldDestroyInstance(dead(5)) &&
              !shouldDestroyInstance(NativeRef{}));
    }

    // Resident re-resolution: id+hit wins, else fetched stands.
    {
        check(safeNativeObject(resolveResident(true, ref(20), ref(10))) == 20);
        check(safeNativeObject(resolveResident(true, std::nullopt, ref(10))) == 10);
        check(safeNativeObject(resolveResident(false, ref(20), ref(10))) == 10);
        PbrTextureIds ids{true, true, false, true};
        PbrResidentRefs resident{ref(20), std::nullopt, ref(22), dead(23)};
        PbrTextureRefs fetched{ref(10), ref(11), ref(12), ref(13)};
        auto live = resolveResidentPbr(ids, resident, fetched);
        check(safeNativeObject(live.base) == 20);
        check(safeNativeObject(live.normal) == 11);
        check(safeNativeObject(live.mr) == 12);
        check(safeNativeObject(live.emissive) == 0);  // resident hit, destroyed
    }

    // Shadow plan: cascades clamp 1..4, splits only above 1, map
    // size clamp, stable; split-array validity (core contract).
    {
        check(clampCascades(-1) == 1 && clampCascades(0) == 1 &&
              clampCascades(1) == 1 && clampCascades(4) == 4 &&
              clampCascades(5) == 4);
        check(clampShadowMapSize(256, 4096) == 512 &&
              clampShadowMapSize(8192, 4096) == 4096 &&
              clampShadowMapSize(2048, 4096) == 2048);
        auto plan = planSunShadows(0, 256, 4096);
        check(plan.cascades == 1 && !plan.applySplitPositions &&
              plan.mapSize == 512 && plan.stable);
        plan = planSunShadows(9, 2048, 4096);
        check(plan.cascades == 4 && plan.applySplitPositions);
        plan = planSunShadows(2, 2048, 4096);
        check(plan.cascades == 2 && plan.applySplitPositions);
        check(kCascadeSplitArrayLength == 3);
        check(cascadeSplitsValid({0.06f, 0.22f, 0.54f}));
        check(!cascadeSplitsValid({0.0f, 0.22f, 0.54f}));
        check(!cascadeSplitsValid({0.22f, 0.22f, 0.54f}));
        check(!cascadeSplitsValid({0.06f, 0.54f, 0.22f}));
        check(!cascadeSplitsValid({0.06f, 0.22f, 1.0f}));
    }

    // Source guard accepts the pinned call sites, rejects absence.
    {
        auto guard = runFilamentSafetySourceGuard(
            "getPrimitiveCount safeNativeObject collectHudActiveHandles "
            "resolveResidentPbr clampCascades",
            "getPrimitiveCount collectHudActiveHandles",
            "reclaimUnusedBatch rebindSlots");
        check(guard.failures == 0 && guard.checks == 10);
        guard = runFilamentSafetySourceGuard("", "", "");
        check(guard.failures == 9);  // only the identity ban passes
        guard = runFilamentSafetySourceGuard(
            "getPrimitiveCount safeNativeObject collectHudActiveHandles "
            "resolveResidentPbr clampCascades IdentityHashMap",
            "getPrimitiveCount collectHudActiveHandles",
            "reclaimUnusedBatch rebindSlots");
        check(guard.failures == 1);
    }

    return result;
}

}  // namespace linkpoint::filament_renderer_safety
