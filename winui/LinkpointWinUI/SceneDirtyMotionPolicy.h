// SceneDirtyMotionPolicy.h — Windows mirror of Android PR #66
// merge 43b637ee46a85ad5c50da21acb7c89cdeb6f6890 ("perf(scene):
// gate media/water scans on dirty updates and split structural vs
// motion versions"; core SceneStore/ViewerSession/WaterPrim +
// shell WorldRenderer/GlesWorldRenderer/diagnostics/
// BackgroundFramePrepWorker/OutfitBomDialogs + tests), mirror
// cycle 443.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no UI,
// no sockets. The WinUI shell has no live scene/renderer surface
// yet, so this pins the contract that surface (over the
// linkpoint-base mingwX64 DLL C ABI) must implement; no live
// wiring is claimed. PR66 delta only — the PR77 spatial-index /
// predictive-preload offload delta (cycle 435) is not re-mirrored.
//
// Desktop translation: Android has two render consumers (Filament
// and GLES), each with its own bounded motion queue so neither
// steals the other's drain. Windows has one renderer
// (Filament/Vulkan), so the second independent queue slot is the
// background frame-prep / retained-draw-cache consumer; the
// semantics (independent bounded drain, overflow forces a full
// structural sync) are identical, only the consumer's identity
// differs. Core-resolved values (fetch caps, mesh radius, LOD
// selection, attachment transforms, tracker events) are injected,
// never reinvented here.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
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

namespace linkpoint::scene_dirty_motion {

// --- Exact PR66 constants -------------------------------------------------
inline constexpr std::int64_t kMaxDirtyMotionIds = 2048;
inline constexpr int kWaterDescendantDepth = 8;
inline constexpr std::int64_t kPeriodicResyncIntervalNs = 200000000LL;
inline constexpr float kMinEffectiveLodFactor = 0.25f;
inline constexpr float kAlphaTransparentThreshold = 0.98f;
inline constexpr float kMinMeshRadius = 0.5f;

inline float effectiveLodFactor(float lodFactor, float budgetMultiplier) {
    return (std::max)(lodFactor * budgetMultiplier, kMinEffectiveLodFactor);
}

// --- Bounded motion queues --------------------------------------------------
enum class MotionConsumer : std::size_t {
    FilamentRenderer = 0,
    // Android: GLES renderer. Windows: background frame prep /
    // retained draw cache (see header note).
    BackgroundPrep = 1,
};
inline constexpr std::size_t kMotionConsumerCount = 2;

struct MotionDirtyBatch {
    std::vector<std::int64_t> localIds;
    bool overflowed = false;
};

// Dedup set with a hard cap: the (cap+1)-th distinct id clears the
// set and latches overflow; further adds are no-ops until drained.
// Overflow means "too much moved to patch — do a full sync".
class BoundedMotionQueue {
  public:
    explicit BoundedMotionQueue(std::int64_t maxIds = kMaxDirtyMotionIds)
        : maxIds_(maxIds) {}

    void addAll(const std::vector<std::int64_t>& movedIds) {
        if (movedIds.empty() || overflowed_) return;
        for (std::int64_t id : movedIds) {
            ids_.insert(id);
            if (static_cast<std::int64_t>(ids_.size()) > maxIds_) {
                ids_.clear();
                overflowed_ = true;
                return;
            }
        }
    }

    MotionDirtyBatch drain() {
        if (overflowed_) {
            overflowed_ = false;
            ids_.clear();
            return MotionDirtyBatch{{}, true};
        }
        MotionDirtyBatch out;
        out.localIds.assign(ids_.begin(), ids_.end());
        ids_.clear();
        return out;
    }

    void clear() {
        ids_.clear();
        overflowed_ = false;
    }
    std::size_t size() const { return ids_.size(); }
    bool overflowed() const { return overflowed_; }

  private:
    std::int64_t maxIds_;
    std::set<std::int64_t> ids_;
    bool overflowed_ = false;
};

// One queue per consumer; a motion update (root + linkset
// descendants) is fanned out to every queue.
struct MotionQueues {
    std::array<BoundedMotionQueue, kMotionConsumerCount> queues;
    void addAll(const std::vector<std::int64_t>& movedIds) {
        for (auto& q : queues) q.addAll(movedIds);
    }
    MotionDirtyBatch drain(MotionConsumer c) {
        return queues[static_cast<std::size_t>(c)].drain();
    }
    void clear(MotionConsumer c) {
        queues[static_cast<std::size_t>(c)].clear();
    }
    void clearAll() {
        for (auto& q : queues) q.clear();
    }
};

// --- Version split ------------------------------------------------------------
// version: any change. structuralVersion: topology / appearance /
// media / override / texture-bearing updates only — NOT texture-free
// motion. Renderer sync, background prep, retained draw cache,
// asset prefetch and the BoM attachments card all key on
// structuralVersion after PR66, so pure motion no longer
// invalidates them.
struct VersionTracker {
    std::int64_t version = 0;
    std::int64_t structuralVersion = 0;

    void bumpStructural() {
        ++structuralVersion;
        ++version;
    }
    void bumpMotionOnly() { ++version; }

    // Direct mutators (each bumps both, with PR66's guards):
    void applyObjectOwner(bool exists, bool ownerChanged) {
        if (exists && ownerChanged) bumpStructural();
    }
    void updateObject(bool present) {
        if (present) bumpStructural();
    }
    void clearScene() { bumpStructural(); }
    void putObject() { bumpStructural(); }
    void applyAppearanceOrMediaOrOverride() { bumpStructural(); }
    void conditionalChange(bool changed) {
        if (changed) bumpStructural();
    }

    enum class ChangeKind { Full,
                            Motion,
                            Killed,
                            NeedsFull };
    struct Change {
        ChangeKind kind;
        bool texturesPresent = false; // Motion only
        bool removedPresent = false;  // Killed only
    };
    // One decoded simulator message: structural bumps coalesce to
    // at most one per message; version bumps once per message
    // regardless (even an all-NeedsFull / empty decode). A message
    // outside the object-message id set bumps neither (caller
    // gates on that before calling).
    bool processMessage(const std::vector<Change>& changes) {
        bool structuralChanged = false;
        for (const Change& c : changes) {
            switch (c.kind) {
            case ChangeKind::Full:
                structuralChanged = true;
                break;
            case ChangeKind::Motion:
                if (c.texturesPresent) structuralChanged = true;
                break;
            case ChangeKind::Killed:
                if (c.removedPresent) structuralChanged = true;
                break;
            case ChangeKind::NeedsFull:
                break;
            }
        }
        if (structuralChanged) ++structuralVersion;
        ++version;
        return structuralChanged;
    }
};

// Consumers key freshness on structuralVersion, never version.
inline std::int64_t freshnessKey(const VersionTracker& v) {
    return v.structuralVersion;
}

// --- Dirty media / water / killed sets ---------------------------------------
struct ObjectSnapshot {
    std::int64_t localId = 0;
    std::optional<std::string> fullId;
    std::optional<std::string> mediaVersion;
    std::optional<std::string> text;
    std::int64_t parentId = 0;
    int attachmentPoint = 0;
    bool isAvatar = false;
};

struct DirtySets {
    std::set<std::int64_t> media;
    std::set<std::int64_t> water;
    std::set<std::string> killedFullIds;

    // PR66 recordMediaAndWaterDirty, exact rules. childrenByParent
    // supplies descendant snapshots for the attachment-link walk.
    void record(const std::optional<ObjectSnapshot>& prev,
                const ObjectSnapshot& next,
                const std::map<std::int64_t,
                               std::vector<ObjectSnapshot>>&
                    childrenByParent) {
        if (prev.has_value() && prev->fullId.has_value() &&
            prev->fullId != next.fullId) {
            killedFullIds.insert(*prev->fullId);
        }
        bool mediaChanged = false;
        if (!prev.has_value()) {
            mediaChanged = next.mediaVersion.has_value();
        } else {
            mediaChanged =
                prev->mediaVersion != next.mediaVersion ||
                (prev->fullId != next.fullId &&
                 next.mediaVersion.has_value());
        }
        if (mediaChanged) media.insert(next.localId);

        const bool attachmentLinkChanged =
            prev.has_value() &&
            (prev->parentId != next.parentId ||
             prev->attachmentPoint != next.attachmentPoint ||
             prev->isAvatar != next.isAvatar);
        bool waterChanged = false;
        if (!prev.has_value()) {
            waterChanged = next.text.has_value();
        } else {
            waterChanged = prev->text != next.text ||
                           attachmentLinkChanged ||
                           prev->fullId != next.fullId;
        }
        if (waterChanged) water.insert(next.localId);

        if (attachmentLinkChanged) {
            // Descendants with text re-evaluate, BFS depth < 8.
            std::vector<ObjectSnapshot> frontier;
            auto it = childrenByParent.find(next.localId);
            if (it != childrenByParent.end()) frontier = it->second;
            int depth = 0;
            while (!frontier.empty() && depth++ < kWaterDescendantDepth) {
                std::vector<ObjectSnapshot> nextFrontier;
                for (const ObjectSnapshot& child : frontier) {
                    if (child.text.has_value()) water.insert(child.localId);
                    auto cit = childrenByParent.find(child.localId);
                    if (cit != childrenByParent.end()) {
                        nextFrontier.insert(nextFrontier.end(),
                                            cit->second.begin(),
                                            cit->second.end());
                    }
                }
                frontier = std::move(nextFrontier);
            }
        }
    }

    // Drain: ids no longer in the scene are dropped silently.
    static std::vector<std::int64_t> drainIds(
        std::set<std::int64_t>& ids,
        const std::set<std::int64_t>& liveLocalIds) {
        std::vector<std::int64_t> out;
        for (std::int64_t id : ids) {
            if (liveLocalIds.count(id) != 0) out.push_back(id);
        }
        ids.clear();
        return out;
    }
    std::vector<std::int64_t> drainMedia(
        const std::set<std::int64_t>& live) {
        return drainIds(media, live);
    }
    std::vector<std::int64_t> drainWater(
        const std::set<std::int64_t>& live) {
        return drainIds(water, live);
    }
    // Requeue only if the object still exists.
    void requeueMedia(std::int64_t id,
                      const std::set<std::int64_t>& live) {
        if (live.count(id) != 0) media.insert(id);
    }
    void requeueWater(std::int64_t id,
                      const std::set<std::int64_t>& live) {
        if (live.count(id) != 0) water.insert(id);
    }
    // ObjectMedia cap arriving late: everything with a media
    // version becomes dirty for one catch-up pass.
    void markAllMediaDirty(const std::vector<ObjectSnapshot>& objects) {
        for (const ObjectSnapshot& o : objects) {
            if (o.mediaVersion.has_value()) media.insert(o.localId);
        }
    }
    std::set<std::string> drainKilled() {
        std::set<std::string> out = std::move(killedFullIds);
        killedFullIds.clear();
        return out;
    }
    // KillObject: dirty entries removed, fullId queued for prune.
    void onKilled(const ObjectSnapshot& removed) {
        media.erase(removed.localId);
        water.erase(removed.localId);
        if (removed.fullId.has_value()) {
            killedFullIds.insert(*removed.fullId);
        }
    }
    void clearAll() {
        media.clear();
        water.clear();
        killedFullIds.clear();
    }
};

// --- ViewerSession check planners ---------------------------------------------
enum class MediaAction { Launch,
                         Requeue,
                         Skip };
struct MediaCandidate {
    std::int64_t localId = 0;
    bool hasFullId = false;
    bool versionParseable = false;
    bool isNewer = false;
    bool fetchActive = false;
    std::int64_t cooldownUntilMs = 0;
};
// Killed-impl prune happens first and unconditionally; without
// the ObjectMedia cap the dirty set is NOT drained (it waits for
// the cap-arrival catch-up). Per candidate, in order: cap reached
// -> requeue (checked before any skip); no fullId / unparseable /
// not newer -> skip (dropped); fetch active or cooling down ->
// requeue; else launch. maxPerSync is core-injected.
struct MediaCheckPlan {
    bool pruneKilledFirst = false;
    bool drained = false;
    std::vector<std::pair<std::int64_t, MediaAction>> actions;
};
inline MediaCheckPlan planMediaCheck(
    bool killedNonEmpty, bool capPresent,
    const std::vector<MediaCandidate>& dirty, std::int64_t nowMs,
    int maxPerSync) {
    MediaCheckPlan plan;
    plan.pruneKilledFirst = killedNonEmpty;
    if (!capPresent) return plan;
    plan.drained = true;
    int launched = 0;
    for (const MediaCandidate& c : dirty) {
        MediaAction a;
        if (launched >= maxPerSync) {
            a = MediaAction::Requeue;
        } else if (!c.hasFullId || !c.versionParseable || !c.isNewer) {
            a = MediaAction::Skip;
        } else if (c.fetchActive || nowMs < c.cooldownUntilMs) {
            a = MediaAction::Requeue;
        } else {
            a = MediaAction::Launch;
            ++launched;
        }
        plan.actions.emplace_back(c.localId, a);
    }
    return plan;
}

enum class WaterEvent { Fetch,
                        Clear,
                        None };
enum class WaterAction { Fetch,
                         Requeue,
                         Clear,
                         None,
                         Skip };
struct WaterCandidate {
    std::int64_t localId = 0;
    bool hasFullId = false;
    bool isMarker = false;
    bool isMarked = false;
    int attachmentPoint = 0;
    bool hasAttachmentRoot = false;
    bool isAvatar = false;
    WaterEvent trackerEvent = WaterEvent::None; // core-injected
};
// note() eligibility input: !attached && !isAvatar, where
// attached = attachmentPoint != 0 || attachmentRoot != null.
inline bool waterNoteEligible(const WaterCandidate& c) {
    const bool attached = c.attachmentPoint != 0 || c.hasAttachmentRoot;
    return !attached && !c.isAvatar;
}
struct WaterCheckPlan {
    bool pruneKilledFirst = false; // waterPrims intersect + tracker
    std::vector<std::pair<std::int64_t, WaterAction>> actions;
};
// No fullId, or neither marker nor marked -> skip. Fetch with no
// circuit or cap reached -> requeue (markFetched only on launch).
inline WaterCheckPlan planWaterCheck(
    bool killedNonEmpty, bool circuitPresent,
    const std::vector<WaterCandidate>& dirty, int maxPerSync) {
    WaterCheckPlan plan;
    plan.pruneKilledFirst = killedNonEmpty;
    int launched = 0;
    for (const WaterCandidate& c : dirty) {
        WaterAction a;
        if (!c.hasFullId || (!c.isMarker && !c.isMarked)) {
            a = WaterAction::Skip;
        } else if (c.trackerEvent == WaterEvent::Fetch) {
            if (!circuitPresent || launched >= maxPerSync) {
                a = WaterAction::Requeue;
            } else {
                a = WaterAction::Fetch;
                ++launched;
            }
        } else if (c.trackerEvent == WaterEvent::Clear) {
            a = WaterAction::Clear;
        } else {
            a = WaterAction::None;
        }
        plan.actions.emplace_back(c.localId, a);
    }
    return plan;
}

// WaterPrimTracker.removeAll: drop departed ids directly, no scan.
inline void trackerRemoveAll(std::set<std::string>& marked,
                             const std::set<std::string>& departed) {
    for (const std::string& id : departed) marked.erase(id);
}

// --- Frame sync decision --------------------------------------------------------
enum class FrameSync { FullSync,
                       PatchMotion,
                       Idle };
struct FrameDecision {
    FrameSync sync = FrameSync::Idle;
    bool posesAlreadyUpdated = false; // full sync ran updatePoses(dt)
    bool forceSyncNext = false;
};
// Filament renderer: overflow forces sync; the sync-policy verdict
// (interval / overload / battery, core-injected) decides full
// sync vs O(k) motion patch. Full sync passes the real dt to
// updatePoses and suppresses the duplicate per-frame pose update.
inline FrameDecision decideRendererFrame(bool policyShouldSync,
                                         const MotionDirtyBatch& batch) {
    FrameDecision d;
    if (batch.overflowed) d.forceSyncNext = true;
    if (policyShouldSync || batch.overflowed) {
        d.sync = FrameSync::FullSync;
        d.posesAlreadyUpdated = true;
        d.forceSyncNext = false;
    } else if (!batch.localIds.empty()) {
        d.sync = FrameSync::PatchMotion;
    }
    return d;
}
// Background/retained consumer (Android GLES shape): full sync on
// force, structural change, or the 200 ms periodic resync;
// otherwise patch motion. Pure motion hits neither trigger.
inline FrameDecision decidePeriodicFrame(bool forceSync,
                                         std::int64_t structuralVer,
                                         std::int64_t lastStructuralVer,
                                         std::int64_t nowNs,
                                         std::int64_t lastSyncNs,
                                         const MotionDirtyBatch& batch) {
    FrameDecision d;
    if (forceSync || batch.overflowed ||
        structuralVer != lastStructuralVer ||
        nowNs - lastSyncNs > kPeriodicResyncIntervalNs) {
        d.sync = FrameSync::FullSync;
    } else if (!batch.localIds.empty()) {
        d.sync = FrameSync::PatchMotion;
    }
    return d;
}

// --- Motion patch planning ------------------------------------------------------
enum class PatchKind {
    Skip,            // not drawn / gone / no world transform /
                     // animated attachment (per-frame path owns it)
    AvatarOrAnimesh, // world transform, unit scale
    Attachment,      // attachment world transform + its scale
    Plain,           // world transform, abs(scale)
};
struct PatchCandidate {
    bool drawn = false;
    bool exists = false;
    bool hasWorldTransform = false;
    bool isAvatar = false;
    bool isAnimeshRigged = false;
    bool hasOwnerAvatar = false;
    bool inAnimatedDrawn = false;
    bool attachmentResolvable = false; // owner+root+transforms ok
    bool isMesh = false;
    bool hasMeshLod = false;
    bool lodWouldChange = false; // core MeshLod selection injected
    bool hasTransparentFace = false;
};
struct PatchPlan {
    PatchKind kind = PatchKind::Skip;
    bool forceSyncNext = false;       // mesh LOD changed
    bool invalidateDrawCache = false; // transparent sort / LOD
};
// Branch order is PR66's Filament patch; the transparent-face
// invalidation is the GLES/retained-cache half. LOD is only
// re-checked on the Plain branch (mesh + current LOD present).
inline PatchPlan planPatch(const PatchCandidate& c) {
    PatchPlan p;
    if (!c.drawn || !c.exists) return p;
    if (c.isAvatar || c.isAnimeshRigged) {
        if (!c.hasWorldTransform) return p;
        p.kind = PatchKind::AvatarOrAnimesh;
        return p;
    }
    if (c.hasOwnerAvatar) {
        if (c.inAnimatedDrawn || !c.attachmentResolvable) return p;
        p.kind = PatchKind::Attachment;
        return p;
    }
    if (!c.hasWorldTransform) return p;
    p.kind = PatchKind::Plain;
    if (c.hasTransparentFace) p.invalidateDrawCache = true;
    if (c.isMesh && c.hasMeshLod && c.lodWouldChange) {
        p.forceSyncNext = true;
        p.invalidateDrawCache = true;
    }
    return p;
}

// Mesh LOD radius: Filament uses core meshRadius (injected);
// the retained-cache shape floors at 0.5 m, attachments higher
// (floor injected).
inline float retainedMeshRadius(float sx, float sy, float sz,
                                bool hasOwnerAvatar,
                                float attachmentMinRadius) {
    float r = (std::max)((std::max)(std::fabs(sx), std::fabs(sy)),
                         (std::max)(std::fabs(sz), kMinMeshRadius));
    if (hasOwnerAvatar) r = (std::max)(r, attachmentMinRadius);
    return r;
}

// hasTransparentFace: reset per drawn object each scan, set when
// any face is transparent under PR66's exact predicate.
inline bool faceIsTransparent(bool isBom, bool hasTexture,
                              bool texHasAlpha, bool texFullyTransparent,
                              float alpha) {
    const bool bomClearAlphaSkin = isBom && texFullyTransparent;
    const bool useAlphaMask = isBom && hasTexture && texHasAlpha &&
                              !texFullyTransparent &&
                              alpha >= kAlphaTransparentThreshold;
    return !useAlphaMask &&
           (alpha < kAlphaTransparentThreshold ||
            (!bomClearAlphaSkin && texHasAlpha));
}

// Source guard for the live surface: freshness keys must read
// structuralVersion; a bare scene version read in a renderer /
// prep / cache consumer reintroduces the motion invalidation.
// (Scan app sources, not this header.)
inline bool sourceReadsBareSceneVersion(const std::string& src) {
    const std::string needle = "scene.version";
    std::size_t pos = 0;
    while ((pos = src.find(needle, pos)) != std::string::npos) {
        return true;
    }
    return false;
}

// --- Self-test --------------------------------------------------------------
struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runSceneDirtyMotionPolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    check(kMaxDirtyMotionIds == 2048);
    check(kWaterDescendantDepth == 8);
    check(kPeriodicResyncIntervalNs == 200000000LL);
    check(effectiveLodFactor(1.0f, 1.0f) == 1.0f);
    check(effectiveLodFactor(0.1f, 1.0f) == 0.25f);
    check(effectiveLodFactor(2.0f, 0.5f) == 1.0f);

    // Bounded queue: dedup, cap, overflow latch, drain resets.
    BoundedMotionQueue q(3);
    q.addAll({});
    check(q.size() == 0 && !q.overflowed());
    q.addAll({1, 2, 2, 3});
    check(q.size() == 3);
    MotionDirtyBatch b = q.drain();
    check(!b.overflowed && b.localIds.size() == 3);
    check(q.drain().localIds.empty());
    q.addAll({1, 2, 3, 4}); // 4th distinct overflows
    check(q.overflowed() && q.size() == 0);
    q.addAll({9}); // latched: no-op
    check(q.overflowed() && q.size() == 0);
    b = q.drain();
    check(b.overflowed && b.localIds.empty());
    check(!q.drain().overflowed); // reset after drain
    q.addAll({5, 6, 7, 8});
    q.clear();
    check(!q.overflowed() && q.size() == 0);
    // Exact cap boundary at the real constant.
    BoundedMotionQueue big;
    std::vector<std::int64_t> ids;
    for (std::int64_t i = 0; i < kMaxDirtyMotionIds; ++i) ids.push_back(i);
    big.addAll(ids);
    check(!big.overflowed() &&
          static_cast<std::int64_t>(big.size()) == kMaxDirtyMotionIds);
    big.addAll({kMaxDirtyMotionIds});
    check(big.overflowed());

    // Independent consumer queues.
    MotionQueues mq;
    mq.addAll({10, 11});
    check(mq.drain(MotionConsumer::FilamentRenderer).localIds.size() == 2);
    check(mq.drain(MotionConsumer::BackgroundPrep).localIds.size() == 2);
    mq.addAll({12});
    mq.clear(MotionConsumer::FilamentRenderer);
    check(mq.drain(MotionConsumer::FilamentRenderer).localIds.empty());
    check(mq.drain(MotionConsumer::BackgroundPrep).localIds.size() == 1);

    // Version split.
    VersionTracker v;
    using CK = VersionTracker::ChangeKind;
    check(!v.processMessage({{CK::Motion, false, false}}));
    check(v.version == 1 && v.structuralVersion == 0);
    check(v.processMessage({{CK::Motion, true, false}}));
    check(v.version == 2 && v.structuralVersion == 1);
    check(v.processMessage({{CK::Full, false, false},
                            {CK::Full, false, false}}));
    check(v.structuralVersion == 2); // coalesced per message
    check(!v.processMessage({{CK::Killed, false, false}}));
    check(v.processMessage({{CK::Killed, false, true}}));
    check(!v.processMessage({{CK::NeedsFull, false, false}}));
    check(!v.processMessage({}));
    check(v.version == 7 && v.structuralVersion == 3);
    check(freshnessKey(v) == 3);
    v.applyObjectOwner(false, true);
    v.applyObjectOwner(true, false);
    check(v.structuralVersion == 3);
    v.applyObjectOwner(true, true);
    check(v.structuralVersion == 4);
    v.updateObject(false);
    check(v.structuralVersion == 4);
    v.conditionalChange(false);
    check(v.structuralVersion == 4);
    v.conditionalChange(true);
    v.clearScene();
    check(v.structuralVersion == 6 && v.version == 10);

    // Dirty recording rules.
    DirtySets ds;
    ObjectSnapshot o;
    o.localId = 1;
    o.fullId = "a";
    o.mediaVersion = "1";
    o.text = "water";
    ds.record(std::nullopt, o, {});
    check(ds.media.count(1) == 1 && ds.water.count(1) == 1);
    ds.clearAll();
    ds.record(o, o, {}); // unchanged: nothing dirty
    check(ds.media.empty() && ds.water.empty() && ds.killedFullIds.empty());
    ObjectSnapshot o2 = o;
    o2.mediaVersion = "2";
    ds.record(o, o2, {});
    check(ds.media.count(1) == 1 && ds.water.empty());
    ds.clearAll();
    ObjectSnapshot o3 = o;
    o3.fullId = "b"; // replaced identity: old killed, both dirty
    ds.record(o, o3, {});
    check(ds.killedFullIds.count("a") == 1);
    check(ds.media.count(1) == 1 && ds.water.count(1) == 1);
    ds.clearAll();
    ObjectSnapshot bare;
    bare.localId = 2;
    ds.record(std::nullopt, bare, {}); // no media/text: clean
    check(ds.media.empty() && ds.water.empty());
    // Attachment-link change dirties text descendants to depth 8.
    ObjectSnapshot parent = o;
    parent.localId = 10;
    ObjectSnapshot parent2 = parent;
    parent2.parentId = 99;
    std::map<std::int64_t, std::vector<ObjectSnapshot>> kids;
    for (std::int64_t i = 0; i < 12; ++i) {
        ObjectSnapshot child;
        child.localId = 100 + i;
        child.text = "x";
        kids[i == 0 ? 10 : 100 + i - 1] = {child};
    }
    ds.clearAll();
    ds.record(parent, parent2, kids);
    check(ds.water.count(10) == 1);
    check(ds.water.count(107) == 1); // depth 8 reached
    check(ds.water.count(108) == 0); // depth 9 not walked
    // Drain drops dead ids; requeue needs live object.
    ds.clearAll();
    ds.media = {1, 2, 3};
    std::vector<std::int64_t> drained = ds.drainMedia({1, 3});
    check(drained.size() == 2 && ds.media.empty());
    ds.requeueMedia(2, {1, 3});
    check(ds.media.empty());
    ds.requeueMedia(1, {1, 3});
    check(ds.media.count(1) == 1);
    ds.markAllMediaDirty({o, bare});
    check(ds.media.count(1) == 1 && ds.media.count(2) == 0);
    ds.onKilled(o);
    check(ds.media.count(1) == 0 && ds.killedFullIds.count("a") == 1);
    check(ds.drainKilled().count("a") == 1 && ds.killedFullIds.empty());

    // Media planner order.
    MediaCandidate mc;
    mc.localId = 1;
    mc.hasFullId = true;
    mc.versionParseable = true;
    mc.isNewer = true;
    MediaCheckPlan mp = planMediaCheck(true, false, {mc}, 0, 4);
    check(mp.pruneKilledFirst && !mp.drained && mp.actions.empty());
    MediaCandidate active = mc;
    active.localId = 2;
    active.fetchActive = true;
    MediaCandidate stale = mc;
    stale.localId = 3;
    stale.isNewer = false;
    MediaCandidate cooling = mc;
    cooling.localId = 4;
    cooling.cooldownUntilMs = 100;
    mp = planMediaCheck(false, true, {mc, active, stale, cooling}, 50, 4);
    check(mp.drained && mp.actions.size() == 4);
    check(mp.actions[0].second == MediaAction::Launch);
    check(mp.actions[1].second == MediaAction::Requeue);
    check(mp.actions[2].second == MediaAction::Skip);
    check(mp.actions[3].second == MediaAction::Requeue);
    mp = planMediaCheck(false, true, {mc, stale}, 50, 1);
    check(mp.actions[1].second == MediaAction::Requeue); // cap first

    // Water planner.
    WaterCandidate wc;
    wc.localId = 1;
    wc.hasFullId = true;
    wc.isMarker = true;
    wc.trackerEvent = WaterEvent::Fetch;
    check(waterNoteEligible(wc));
    WaterCandidate attached = wc;
    attached.attachmentPoint = 3;
    check(!waterNoteEligible(attached));
    WaterCandidate rootAttached = wc;
    rootAttached.hasAttachmentRoot = true;
    check(!waterNoteEligible(rootAttached));
    WaterCheckPlan wp = planWaterCheck(true, false, {wc}, 4);
    check(wp.pruneKilledFirst &&
          wp.actions[0].second == WaterAction::Requeue);
    wp = planWaterCheck(false, true, {wc, wc}, 1);
    check(wp.actions[0].second == WaterAction::Fetch);
    check(wp.actions[1].second == WaterAction::Requeue);
    WaterCandidate plain;
    plain.localId = 9;
    plain.hasFullId = true;
    wp = planWaterCheck(false, true, {plain}, 4);
    check(wp.actions[0].second == WaterAction::Skip);
    std::set<std::string> marked = {"a", "b", "c"};
    trackerRemoveAll(marked, {"b"});
    check(marked.size() == 2 && marked.count("b") == 0);

    // Frame decisions.
    MotionDirtyBatch motion{{1, 2}, false};
    MotionDirtyBatch over{{}, true};
    MotionDirtyBatch empty{{}, false};
    FrameDecision fd = decideRendererFrame(false, motion);
    check(fd.sync == FrameSync::PatchMotion && !fd.posesAlreadyUpdated);
    fd = decideRendererFrame(true, motion);
    check(fd.sync == FrameSync::FullSync && fd.posesAlreadyUpdated);
    fd = decideRendererFrame(false, over);
    check(fd.sync == FrameSync::FullSync);
    fd = decideRendererFrame(false, empty);
    check(fd.sync == FrameSync::Idle);
    fd = decidePeriodicFrame(false, 5, 5, 100, 0, motion);
    check(fd.sync == FrameSync::PatchMotion);
    fd = decidePeriodicFrame(false, 6, 5, 100, 0, empty);
    check(fd.sync == FrameSync::FullSync);
    fd = decidePeriodicFrame(false, 5, 5, kPeriodicResyncIntervalNs + 1,
                             0, empty);
    check(fd.sync == FrameSync::FullSync);
    fd = decidePeriodicFrame(false, 5, 5, kPeriodicResyncIntervalNs, 0,
                             empty);
    check(fd.sync == FrameSync::Idle); // strictly greater
    fd = decidePeriodicFrame(false, 5, 5, 0, 0, over);
    check(fd.sync == FrameSync::FullSync);

    // Patch planning branch order.
    PatchCandidate pc;
    pc.drawn = true;
    pc.exists = true;
    pc.hasWorldTransform = true;
    check(planPatch(pc).kind == PatchKind::Plain);
    PatchCandidate av = pc;
    av.isAvatar = true;
    av.hasTransparentFace = true;
    PatchPlan pp = planPatch(av);
    check(pp.kind == PatchKind::AvatarOrAnimesh && !pp.invalidateDrawCache);
    PatchCandidate att = pc;
    att.hasOwnerAvatar = true;
    att.attachmentResolvable = true;
    check(planPatch(att).kind == PatchKind::Attachment);
    att.inAnimatedDrawn = true;
    check(planPatch(att).kind == PatchKind::Skip);
    PatchCandidate mesh = pc;
    mesh.isMesh = true;
    mesh.hasMeshLod = true;
    mesh.lodWouldChange = true;
    pp = planPatch(mesh);
    check(pp.forceSyncNext && pp.invalidateDrawCache);
    mesh.hasTransparentFace = false;
    mesh.lodWouldChange = false;
    pp = planPatch(mesh);
    check(!pp.forceSyncNext && !pp.invalidateDrawCache);
    PatchCandidate gone = pc;
    gone.drawn = false;
    check(planPatch(gone).kind == PatchKind::Skip);
    check(retainedMeshRadius(0.1f, 0.2f, 0.3f, false, 2.0f) == 0.5f);
    check(retainedMeshRadius(3.0f, 0.0f, 0.0f, false, 2.0f) == 3.0f);
    check(retainedMeshRadius(0.1f, 0.0f, 0.0f, true, 2.0f) == 2.0f);

    // Transparency predicate.
    check(faceIsTransparent(false, false, false, false, 0.5f));
    check(!faceIsTransparent(false, false, false, false, 1.0f));
    check(faceIsTransparent(false, true, true, false, 1.0f));
    check(!faceIsTransparent(true, true, true, false, 1.0f)); // mask
    check(faceIsTransparent(true, true, true, false, 0.5f));
    check(!faceIsTransparent(true, true, true, true, 1.0f)); // BoM clear

    check(sourceReadsBareSceneVersion("val v = scene.version"));
    check(!sourceReadsBareSceneVersion("val v = scene.structuralVersion"));
    return r;
}

} // namespace linkpoint::scene_dirty_motion
