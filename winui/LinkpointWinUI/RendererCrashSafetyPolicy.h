// RendererCrashSafetyPolicy.h — Windows mirror of Android
// e2584fd5bd8072965afb53e2838e0ac2734b96fa sub-chunk B (renderer
// crash-safety), mirror cycle 427.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no UI.
// The WinUI shell has no live Filament world-renderer surface yet,
// so this pins the contract that surface must implement; no live
// wiring is claimed. Desktop translation: the same Filament
// precondition (destroying a MaterialInstance still bound to a
// renderable) is refused, never fatal; the VRAM budget is capped
// against the process memory budget the shell supplies (job-object
// / working-set cap) instead of Android's Java heap; breadcrumb
// dedupe protects the same crash-diagnostics ring.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <deque>
#include <functional>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::renderer_crash_safety {

// --- #71: refused material-instance destroy re-queues ------------------------
// Android MaterialRetirementLogic.reclaimUnused (Materials.kt):
// retired items whose native handle is still active stay retired;
// handle 0 (already destroyed natively) is purged from tracking
// without double-destroy and without counting as reclaimed; an
// inactive item is destroyed via onDestroy, which returns false
// when Filament refuses (still bound somewhere the active-set scan
// missed) — the item then stays retired, its tracking untouched,
// and is retried on a later pass. onRemoveRetired runs only for
// items actually leaving retirement. Returns the count destroyed.

template <typename T>
inline int reclaimUnused(std::vector<T>& retired,
                         const std::set<std::uint64_t>& activeNativeObjects,
                         const std::function<std::uint64_t(const T&)>& nativeObjectOf,
                         const std::function<void(const T&)>& onRemoveRetired,
                         const std::function<bool(const T&)>& onDestroy) {
    if (retired.empty()) return 0;
    int reclaimed = 0;
    auto it = retired.begin();
    while (it != retired.end()) {
        const std::uint64_t handle = nativeObjectOf(*it);
        if (handle == 0) {
            onRemoveRetired(*it);
            it = retired.erase(it);
        } else if (activeNativeObjects.count(handle) == 0) {
            if (onDestroy(*it)) {
                onRemoveRetired(*it);
                it = retired.erase(it);
                ++reclaimed;
            } else {
                ++it; // refused: keep retired, retry next pass
            }
        } else {
            ++it; // still bound to a live renderable: keep retired
        }
    }
    return reclaimed;
}

// The destroy attempt itself: a zero handle needs no native call and
// succeeds; a native refusal (exception from the Filament C++ API,
// the analogue of Android's IllegalArgumentException) is caught and
// reported as false, never propagated into the frame. The refusal
// is logged once, not per pass (Android loggedRetiredDestroyRefusal).
struct DestroyRefusalLog {
    bool logged = false;
    // Returns true exactly once: the first refusal worth logging.
    bool noteRefusal() {
        if (logged) return false;
        logged = true;
        return true;
    }
};

inline bool attemptDestroy(std::uint64_t nativeHandle,
                           const std::function<void()>& destroyNative,
                           DestroyRefusalLog& refusalLog,
                           const std::function<void()>& logRefusal) {
    if (nativeHandle == 0) return true;
    try {
        destroyNative();
        return true;
    } catch (...) {
        if (refusalLog.noteRefusal()) logRefusal();
        return false;
    }
}

// --- #51: camera inside an all-alpha-blend object hides it -------------------
// Android CameraInsideAlphaPolicy.shouldHide (WorldRenderer.kt): an
// object whose every face is prim_blend/hidden (with at least one
// prim_blend) and whose oriented bounds contain the camera eye is
// hidden while the camera is inside (glass sheet = full-screen
// tint); opaque rooms and avatars/attachments are never hidden.
// nearMargin defaults to 0.05 m on every axis.

struct Vec3 {
    float x = 0, y = 0, z = 0;
    Vec3 operator-(const Vec3& o) const { return {x - o.x, y - o.y, z - o.z}; }
    Vec3 operator+(const Vec3& o) const { return {x + o.x, y + o.y, z + o.z}; }
    Vec3 operator*(float s) const { return {x * s, y * s, z * s}; }
    Vec3 cross(const Vec3& o) const {
        return {y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x};
    }
};

struct Quat {
    float x = 0, y = 0, z = 0, w = 1;
    // Same rotation formula as the shared core Quat.rotate.
    Vec3 rotate(const Vec3& v) const {
        const Vec3 u{x, y, z};
        const Vec3 t = u.cross(v) * 2.0f;
        return v + t * w + u.cross(t);
    }
    Quat conjugate() const { return {-x, -y, -z, w}; }
};

inline constexpr float kCameraInsideNearMargin = 0.05f;

inline bool cameraInsideAlphaShouldHide(const std::vector<std::string>& shaderPaths,
                                        bool isAvatarOrAttachment,
                                        const Vec3& eye,
                                        const Vec3& center,
                                        const Vec3& halfExtents,
                                        const Quat& worldRot,
                                        float nearMargin = kCameraInsideNearMargin) {
    if (isAvatarOrAttachment) return false;
    if (shaderPaths.empty()) return false;
    bool anyBlend = false;
    for (const auto& p : shaderPaths) {
        if (p != "prim_blend" && p != "hidden") return false;
        if (p == "prim_blend") anyBlend = true;
    }
    if (!anyBlend) return false;
    const Vec3 local = worldRot.conjugate().rotate(eye - center);
    return std::fabs(local.x) <= halfExtents.x + nearMargin &&
           std::fabs(local.y) <= halfExtents.y + nearMargin &&
           std::fabs(local.z) <= halfExtents.z + nearMargin;
}

// Per-object transition (Android hiddenByCameraInsideAlpha flag):
// hide removes the entity from its scene, restore re-adds it; no
// scene churn while the state is unchanged.
enum class AlphaVisibilityAction { None,
                                   Hide,
                                   Restore };

inline AlphaVisibilityAction alphaVisibilityTransition(bool currentlyHidden, bool shouldHide) {
    if (shouldHide == currentlyHidden) return AlphaVisibilityAction::None;
    return shouldHide ? AlphaVisibilityAction::Hide : AlphaVisibilityAction::Restore;
}

// --- #37/#44/#50: VRAM budget capped at 40% of the memory budget ------------
// Android effectiveVramBudgetMb (SharedRenderResourcePool.kt): the
// user's setting clamped to 64..1024 MB and to at most 40% of the
// heap (floor 64 MB), with the exact integer arithmetic
// heapCapMb = (maxHeapBytes / 1048576 * 2 / 5). Windows supplies
// its process memory budget in place of the Java heap. Pool caps
// derived from it (same updateVramBudgetMb): texture pool
// (mb/2 clamped 32..256) MB, geometry pool (mb/3 clamped 32..192) MB.

inline constexpr int kVramBudgetMinMb = 64;
inline constexpr int kVramBudgetMaxMb = 1024;

inline int effectiveVramBudgetMb(int requestedMb, std::int64_t maxHeapBytes) {
    const std::int64_t heapCapMb = (maxHeapBytes / (1024LL * 1024LL) * 2LL / 5LL);
    const int clamped = std::clamp(requestedMb, kVramBudgetMinMb, kVramBudgetMaxMb);
    const std::int64_t cap = std::max<std::int64_t>(heapCapMb, kVramBudgetMinMb);
    return static_cast<int>(std::min<std::int64_t>(clamped, cap));
}

struct PoolCapsBytes {
    std::int64_t texturePoolBytes;
    std::int64_t geometryPoolBytes;
};

inline PoolCapsBytes poolCapsForBudgetMb(int effectiveMb) {
    const std::int64_t mb = effectiveMb;
    const std::int64_t texMb = std::clamp<std::int64_t>(mb / 2, 32, 256);
    const std::int64_t geomMb = std::clamp<std::int64_t>(mb / 3, 32, 192);
    return {texMb * 1024LL * 1024LL, geomMb * 1024LL * 1024LL};
}

// --- #50: crash breadcrumb dedupe --------------------------------------------
// Android AutoBugReporter.recordBreadcrumb: message truncated to
// 240 chars (after sanitising, which stays the caller's job), a
// consecutive duplicate (same category and message) is suppressed
// so a repeating state emission cannot flood the ring and evict
// the diagnostics that explain a crash; the ring holds
// MAX_BREADCRUMBS = 60, evicting the oldest.

inline constexpr std::size_t kMaxBreadcrumbs = 60;
inline constexpr std::size_t kBreadcrumbMessageMaxChars = 240;

struct Breadcrumb {
    std::int64_t timestampMs;
    std::string category;
    std::string message;
};

class BreadcrumbRing {
  public:
    // Returns true when the breadcrumb was recorded.
    bool record(const std::string& category, const std::string& sanitizedMessage,
                std::int64_t timestampMs) {
        const std::string message = sanitizedMessage.substr(0, kBreadcrumbMessageMaxChars);
        if (!ring_.empty() && ring_.back().category == category &&
            ring_.back().message == message) {
            return false; // consecutive duplicate: suppressed
        }
        if (ring_.size() >= kMaxBreadcrumbs) ring_.pop_front();
        ring_.push_back({timestampMs, category, message});
        return true;
    }
    const std::deque<Breadcrumb>& entries() const { return ring_; }

  private:
    std::deque<Breadcrumb> ring_;
};

// Region breadcrumbs fire on actual region changes only: Android
// maps the region flow to (handle, name) and distinctUntilChanged,
// because RegionInfo.position is a FloatArray whose reference
// equality re-emitted on every ~1 s position sync. A blank/absent
// name records nothing (and does not update last-known), but the
// distinct key still advances.
class RegionBreadcrumbGate {
  public:
    // Returns the region name to breadcrumb, or nullopt to stay quiet.
    std::optional<std::string> onRegion(std::uint64_t handle,
                                        const std::optional<std::string>& name) {
        auto key = std::make_pair(handle, name);
        if (lastKey_.has_value() && *lastKey_ == key) return std::nullopt;
        lastKey_ = key;
        if (!name.has_value() || name->find_first_not_of(" \t\r\n") == std::string::npos) {
            return std::nullopt;
        }
        return name;
    }

  private:
    std::optional<std::pair<std::uint64_t, std::optional<std::string>>> lastKey_;
};

// --- Self-test vectors (host-compiled; counts recorded in STATE) -------------

inline int rendererCrashSafetySelfTest() {
    int failures = 0;
    auto check = [&failures](bool ok) { if (!ok) ++failures; };

    // #71 refused destroy: kept retired, tracking intact, retry wins.
    struct Fake {
        std::string name;
        std::uint64_t handle;
    };
    {
        std::vector<Fake> retired{{"prim_lit#in-use", 0xABCD0001ULL},
                                  {"prim_lit#free", 0xABCD0002ULL}};
        std::vector<std::string> removed;
        int reclaimed = reclaimUnused<Fake>(
            retired, {},
            [](const Fake& f) { return f.handle; },
            [&removed](const Fake& f) { removed.push_back(f.name); },
            [](const Fake& f) { return f.name != "prim_lit#in-use"; });
        check(reclaimed == 1);
        check(retired.size() == 1 && retired[0].name == "prim_lit#in-use");
        check(removed.size() == 1 && removed[0] == "prim_lit#free");
        int second = reclaimUnused<Fake>(
            retired, {},
            [](const Fake& f) { return f.handle; },
            [](const Fake&) {},
            [](const Fake&) { return true; });
        check(second == 1 && retired.empty());
    }
    // Active handle stays; zero handle purges uncounted; empty is 0.
    {
        std::vector<Fake> retired{{"bound", 0x1234ULL}, {"stale", 0}};
        std::vector<std::string> removed;
        int reclaimed = reclaimUnused<Fake>(
            retired, {0x1234ULL},
            [](const Fake& f) { return f.handle; },
            [&removed](const Fake& f) { removed.push_back(f.name); },
            [](const Fake&) { return true; });
        check(reclaimed == 0);
        check(retired.size() == 1 && retired[0].name == "bound");
        check(removed.size() == 1 && removed[0] == "stale");
        std::vector<Fake> none;
        check(reclaimUnused<Fake>(none, {}, [](const Fake& f) { return f.handle; }, [](const Fake&) {}, [](const Fake&) { return true; }) == 0);
    }
    // Destroy attempt: zero handle skips native; refusal caught, logged once.
    {
        DestroyRefusalLog log;
        int nativeCalls = 0, logCalls = 0;
        check(attemptDestroy(0, [&] { ++nativeCalls; }, log, [&] { ++logCalls; }));
        check(nativeCalls == 0);
        check(attemptDestroy(7, [&] { ++nativeCalls; }, log, [&] { ++logCalls; }));
        check(nativeCalls == 1 && logCalls == 0);
        auto refuse = [] { throw 1; };
        check(!attemptDestroy(7, refuse, log, [&] { ++logCalls; }));
        check(!attemptDestroy(7, refuse, log, [&] { ++logCalls; }));
        check(logCalls == 1);
    }

    // #51 camera-inside alpha (Android test vectors verbatim).
    {
        const Vec3 eye{128, 128, 30}, center{128, 128, 30}, half{0.05f, 11, 17.5f};
        const Quat identity{};
        check(cameraInsideAlphaShouldHide({"prim_blend", "prim_blend"}, false, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"prim_lit"}, false, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"prim_blend", "prim_lit"}, false, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"prim_blend"}, true, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"prim_blend"}, false, {100, 128, 30}, center, half, identity));
        check(cameraInsideAlphaShouldHide({"prim_blend", "hidden"}, false, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"hidden"}, false, eye, center, half, identity));
        check(!cameraInsideAlphaShouldHide({}, false, eye, center, half, identity));
        // Near margin: 0.04 m past the thin face still hides, 0.06 m does not.
        check(cameraInsideAlphaShouldHide({"prim_blend"}, false, {128.09f, 128, 30}, center, half, identity));
        check(!cameraInsideAlphaShouldHide({"prim_blend"}, false, {128.11f, 128, 30}, center, half, identity));
        // Rotated bounds: 90 degrees about Z swaps the thin axis to Y.
        const float s = 0.70710678f;
        const Quat rotZ90{0, 0, s, s};
        check(!cameraInsideAlphaShouldHide({"prim_blend"}, false, {128, 128.11f, 30}, center, half, rotZ90));
        check(cameraInsideAlphaShouldHide({"prim_blend"}, false, {128.11f, 128, 30}, center, half, rotZ90));
        check(alphaVisibilityTransition(false, true) == AlphaVisibilityAction::Hide);
        check(alphaVisibilityTransition(true, false) == AlphaVisibilityAction::Restore);
        check(alphaVisibilityTransition(true, true) == AlphaVisibilityAction::None);
        check(alphaVisibilityTransition(false, false) == AlphaVisibilityAction::None);
    }

    // #37/#44/#50 VRAM budget (Android test vectors verbatim).
    {
        const std::int64_t mb = 1024LL * 1024LL;
        check(effectiveVramBudgetMb(256, 256 * mb) == 102);
        check(effectiveVramBudgetMb(256, 1024 * mb) == 256);
        check(effectiveVramBudgetMb(64, 128 * mb) == 64);
        check(effectiveVramBudgetMb(4096, 8192 * mb) == 1024);
        check(effectiveVramBudgetMb(16, 8192 * mb) == 64);  // floor clamp
        check(effectiveVramBudgetMb(1024, 100 * mb) == 64); // cap floored at 64
        auto caps = poolCapsForBudgetMb(102);
        check(caps.texturePoolBytes == 51 * mb);
        check(caps.geometryPoolBytes == 34 * mb);
        auto capsMax = poolCapsForBudgetMb(1024);
        check(capsMax.texturePoolBytes == 256 * mb);
        check(capsMax.geometryPoolBytes == 192 * mb);
        auto capsMin = poolCapsForBudgetMb(64);
        check(capsMin.texturePoolBytes == 32 * mb);
        check(capsMin.geometryPoolBytes == 32 * mb);
    }

    // #50 breadcrumb dedupe + ring + region gate.
    {
        BreadcrumbRing ring;
        check(ring.record("region", "Entered region A", 1));
        check(!ring.record("region", "Entered region A", 2)); // consecutive dup
        check(ring.record("session", "Entered region A", 3)); // other category
        check(ring.record("region", "Entered region A", 4));  // no longer consecutive
        check(ring.entries().size() == 3);
        check(ring.record("x", std::string(300, 'y'), 5));
        check(ring.entries().back().message.size() == 240);
        BreadcrumbRing full;
        for (int i = 0; i < 65; ++i) full.record("c", "m" + std::to_string(i), i);
        check(full.entries().size() == 60);
        check(full.entries().front().message == "m5");
        check(full.entries().back().message == "m64");

        RegionBreadcrumbGate gate;
        check(gate.onRegion(1, std::string("A")) == std::optional<std::string>("A"));
        check(!gate.onRegion(1, std::string("A")).has_value()); // position sync
        check(gate.onRegion(2, std::string("A")) == std::optional<std::string>("A"));
        check(!gate.onRegion(3, std::string("  ")).has_value());
        check(!gate.onRegion(3, std::string("  ")).has_value());
        check(!gate.onRegion(4, std::nullopt).has_value());
        check(gate.onRegion(4, std::string("B")) == std::optional<std::string>("B"));
    }

    return failures;
}

} // namespace linkpoint::renderer_crash_safety
