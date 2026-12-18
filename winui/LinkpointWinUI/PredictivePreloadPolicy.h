// PredictivePreloadPolicy.h -- Windows mirror of Android PR #77
// merge 74c8420eb8b5c0303100fd5f3fb90d590f748a28 "Offload and
// spatially index PredictiveTexturePreloader off the UI thread"
// (parents c3eb5403156771430e0972328a49c4d74836a933 +
// ff4bd2cfccfa7a303f856d0145346cfecfe11f8a), mirror cycle 435.
//
// Android semantics pinned from the 74c8420 diff via the PAT
// route (gh.py GET, GH_LIMIT=1000000; 11 files, +930/-163):
// core PredictiveTexturePreloader/FrustumCuller/SceneStore/
// SpatialOctree + test, shell BackgroundFramePrepWorker/
// WorldRenderer/GlesWorldRenderer/GpuTextures/GlesTextureCache
// + test. Core part is a base candidate only (U-67 in
// progress); this header is the Windows shell-side contract
// until base exposes it via the C ABI -- retire it then.
// Desktop translation, not a copy: the render/UI thread is the
// WinUI DispatcherQueue thread, the worker is a background
// std::thread executor, GPU warming stays on the render
// thread (Filament Vulkan), mouse/keyboard camera motion feeds
// the same pose stream. No WinRT/UI/sockets/HTTP here.
//
// Contract summary:
//  - Planning never runs on the UI/render thread. The shell
//    schedules at most every 100 ms (100,000,000 ns), only
//    when the frame budget allows predictive preloads and the
//    feature is enabled; scheduling also happens on
//    non-structural-sync frames (motion-only frames), not
//    just inside sync. lastSchedule is stamped before the
//    worker submission, so a dropped submission still
//    consumes the interval (as-is).
//  - Worker: one preload pass at a time (atomic busy CAS);
//    overlapping submissions are dropped, never queued.
//    Closed worker rejects. A submission failure resets the
//    busy flag. The pass runs preloader.tick then
//    pumpAsyncStreams; queued texture ids are buffered only
//    if still open and still enabled after the pass, in a
//    FIFO capped at 128 (drop-first). Drain takes up to N
//    (default 128; N<=0 drains nothing). invalidate() and
//    shutdown() clear the buffered ids; toggling the feature
//    off clears both the worker buffer and the shell warm
//    queue.
//  - Shell warm queue: drained ids append to a FIFO capped
//    at 48 (Filament) / 128 (GLES), drop-first. GPU preview
//    warming stays on the UI/render thread: warmReady(2)
//    first, then at most max(0, 2 - warmed) more from the
//    queue. prepareTopDownSlab is true for Filament, false
//    for GLES.
//  - Preloader state is lock-guarded for off-thread use:
//    enabled setter, throttle/motion update, telemetry and
//    resetMotion all take the state lock; decoded/upgraded
//    counters are sampled outside the lock. Disabled tick
//    still publishes telemetry (enabled=false, queued=0).
//    Significant motion (speed >= 1.5 m/s or turn dot <
//    0.992) halves the minimum pass interval; lastPass is
//    stamped inside the lock before planning, so concurrent
//    ticks throttle against each other. totalMipsQueued is
//    added under the lock after requesting.
//  - Planning is spatially indexed, never a scene snapshot:
//    empty scene or maxRequests <= 0 returns empty. Avatars
//    come from the avatar index, body attachments from the
//    per-owner index (HUD attachments never indexed).
//    World candidates come from three octree queries, all
//    excluding the viewport frustum: near-halo sphere
//    (no culler, so behind-camera octants are not pruned),
//    outer frustum, and optional look-ahead frustum.
//    Dedupe across queries by localId; outer ids are only
//    recorded into the seen set when a look-ahead query
//    exists (otherwise only near-halo ids are checked).
//  - Octree emit: centre beyond maxDist is still emitted if
//    centre distance <= maxDist + radius; the include culler
//    is skipped inside the near-guard distance and counts
//    culled; the exclude culler (viewport) drops silently
//    with no culled count and no near-guard exemption.
//  - Frustum planes are a flat 24-float array (6 planes,
//    nx*x+ny*y+nz*z+d >= 0 inside); sphere test is
//    allocation-free, radius clamped at >= 0; AABB test uses
//    the positive vertex per plane.
//  - World evaluation: no textures and no materials skips;
//    parentId==0 uses the object position directly, else the
//    world transform (missing transform skips). Beyond
//    outerFar skips. Viewport objects are excluded (sync
//    already prioritises them); predictive = guaranteed by
//    outer/look-ahead query, or inside near halo, or in
//    outer/look-ahead frustum. Score = 100 + dist -
//    min(radius*2, 12) - approachBonus; approach bonus is
//    velocity alignment * 18 (speed >= 0.4) plus turn
//    alignment * 22 (turn dot < 0.997), dots clamped >= 0.
//    outerZoneObjects counts predictive objects before the
//    top-K cutoff early-return below.
//  - Top-K cutoff: once maxRequests distinct textures are
//    held, cutoffScore is the worst (largest) held score.
//    A new texture scoring worse than cutoff is rejected;
//    a world object at MIN_PRELOAD_MIP_DIM scoring worse
//    than cutoff returns before collecting textures.
//    Merging an existing texture keeps max dimension, min
//    score, OR of avatar/outer flags, and does NOT update
//    the cutoff (gap, mirrored as-is); no copy is made when
//    nothing changes. Final plan is sorted by score
//    ascending, truncated to maxRequests.
//  - isResidentFull is thread-safe via a concurrent
//    resident-full id set, updated on every upload/upgrade/
//    media-frame path only when the result is not a preview
//    mip (media frames always count). Media prune removes
//    the id only if the regular texture is not full;
//    regular eviction removes it only if no media texture
//    remains; destroy clears the set. Preview-mip uploads
//    never add. (As-is: a full texture later replaced by a
//    preview upload keeps its resident-full mark until
//    eviction/prune/destroy.)
//  - Aspect is clamped >= 0.2, draw distance >= 16 m.
//
// UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile in sandbox;
// host g++ self-test only.

#pragma once

#include <atomic>
#include <cmath>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <unordered_set>
#include <utility>
#include <vector>

namespace linkpoint::predictive_preload {

inline constexpr std::int64_t kScheduleIntervalNs = 100000000LL;
inline constexpr std::size_t kMaxQueuedPreloadIds = 128;
inline constexpr std::size_t kMaxWarmQueueFilament = 48;
inline constexpr std::size_t kMaxWarmQueueGles = 128;
inline constexpr int kWarmPerFrame = 2;
inline constexpr float kSignificantSpeedMps = 1.5f;
inline constexpr float kSignificantTurnDot = 0.992f;
inline constexpr float kApproachMinSpeedMps = 0.4f;
inline constexpr float kApproachTurnDot = 0.997f;
inline constexpr float kVelocityBonusWeight = 18.0f;
inline constexpr float kTurnBonusWeight = 22.0f;
inline constexpr float kMinAspect = 0.2f;
inline constexpr float kMinDrawDistanceMeters = 16.0f;

inline float clampAspect(float aspect) {
    return aspect < kMinAspect ? kMinAspect : aspect;
}
inline float clampDrawDistance(float meters) {
    return meters < kMinDrawDistanceMeters ? kMinDrawDistanceMeters
                                           : meters;
}
inline bool prepareTopDownSlab(bool filamentBackend) {
    return filamentBackend;
}

// ---- Frustum planes (flat 24 floats) -----------------------
struct FrustumPlanes {
    float data[24] = {};
    bool intersectsSphere(float cx, float cy, float cz,
                          float radius) const {
        const float negR = -(radius < 0.0f ? 0.0f : radius);
        for (int i = 0; i < 24; i += 4) {
            if (data[i] * cx + data[i + 1] * cy + data[i + 2] * cz +
                    data[i + 3] <
                negR) {
                return false;
            }
        }
        return true;
    }
    bool intersectsAabb(float minX, float minY, float minZ, float maxX,
                        float maxY, float maxZ) const {
        for (int i = 0; i < 24; i += 4) {
            const float px = data[i] >= 0.0f ? maxX : minX;
            const float py = data[i + 1] >= 0.0f ? maxY : minY;
            const float pz = data[i + 2] >= 0.0f ? maxZ : minZ;
            if (data[i] * px + data[i + 1] * py + data[i + 2] * pz +
                    data[i + 3] <
                0.0f) {
                return false;
            }
        }
        return true;
    }
};

// ---- Octree emit decision ----------------------------------
enum class EmitDecision { kEmit,
                          kDropDistance,
                          kDropCulled,
                          kDropExcluded };

inline EmitDecision octreeEmit(float cx, float cy, float cz, float radius,
                               float camX, float camY, float camZ,
                               float maxDist, float nearGuardDistSq,
                               const FrustumPlanes* culler,
                               const FrustumPlanes* excludeCuller) {
    const float dx = cx - camX;
    const float dy = cy - camY;
    const float dz = cz - camZ;
    const float d2 = dx * dx + dy * dy + dz * dz;
    const float maxDistSq = maxDist * maxDist;
    if (d2 > maxDistSq) {
        const float maxReach = maxDist + radius;
        if (d2 > maxReach * maxReach) return EmitDecision::kDropDistance;
    }
    if (culler != nullptr && d2 > nearGuardDistSq &&
        !culler->intersectsSphere(cx, cy, cz, radius)) {
        return EmitDecision::kDropCulled;
    }
    if (excludeCuller != nullptr &&
        excludeCuller->intersectsSphere(cx, cy, cz, radius)) {
        return EmitDecision::kDropExcluded;
    }
    return EmitDecision::kEmit;
}

// ---- Top-K cutoff + texture merge --------------------------
struct TextureRequest {
    std::string textureId;
    int targetMaxDimension = 0;
    float priorityScore = 0.0f;
    bool isAvatarAsset = false;
    bool inOuterFrustumZone = false;
};

class TopKCutoff {
  public:
    explicit TopKCutoff(int maxRequests)
        : maxRequests_(maxRequests),
          topScores_(maxRequests > 0 ? static_cast<std::size_t>(maxRequests)
                                     : 0) {}

    bool filled() const { return filled_; }
    float cutoffScore() const { return cutoff_; }
    // New texture gate: rejected only once filled and worse.
    bool rejectsNew(float score) const {
        return filled_ && score > cutoff_;
    }
    // World-object early return at minimum mip dimension.
    bool rejectsMinDim(float score, bool atMinPreloadDim) const {
        return filled_ && score > cutoff_ && atMinPreloadDim;
    }
    void update(float score) {
        if (maxRequests_ <= 0) return;
        if (size_ < maxRequests_) {
            topScores_[static_cast<std::size_t>(size_++)] = score;
            if (size_ == maxRequests_) {
                float maxVal = topScores_[0];
                for (int i = 1; i < maxRequests_; ++i) {
                    const float v = topScores_[static_cast<std::size_t>(i)];
                    if (v > maxVal) maxVal = v;
                }
                cutoff_ = maxVal;
                filled_ = true;
            }
        } else if (score < cutoff_) {
            bool replaced = false;
            float maxVal = -1.0e30f;
            for (int i = 0; i < maxRequests_; ++i) {
                float& slot = topScores_[static_cast<std::size_t>(i)];
                if (!replaced && slot == cutoff_) {
                    slot = score;
                    replaced = true;
                }
                if (slot > maxVal) maxVal = slot;
            }
            cutoff_ = maxVal;
        }
    }

  private:
    int maxRequests_;
    std::vector<float> topScores_;
    int size_ = 0;
    bool filled_ = false;
    float cutoff_ = 1.0e30f;
};

// Merge into an existing request; returns true if anything
// changed (Android only copies then). Cutoff is not updated.
inline bool mergeRequest(TextureRequest& existing, int targetDim,
                         float score, bool isAvatar, bool inOuterZone) {
    const float nextScore =
        existing.priorityScore < score ? existing.priorityScore : score;
    const int nextDim = existing.targetMaxDimension > targetDim
                            ? existing.targetMaxDimension
                            : targetDim;
    const bool nextAv = existing.isAvatarAsset || isAvatar;
    const bool nextOuter = existing.inOuterFrustumZone || inOuterZone;
    if (nextScore == existing.priorityScore &&
        nextDim == existing.targetMaxDimension &&
        nextAv == existing.isAvatarAsset &&
        nextOuter == existing.inOuterFrustumZone) {
        return false;
    }
    existing.targetMaxDimension = nextDim;
    existing.priorityScore = nextScore;
    existing.isAvatarAsset = nextAv;
    existing.inOuterFrustumZone = nextOuter;
    return true;
}

// ---- Scoring ------------------------------------------------
inline float approachBonus(float dirX, float dirY, float dirZ, float invDist,
                           float speedMps, float velNormX, float velNormY,
                           float velNormZ, float angularTurnDot,
                           float turnX, float turnY, float turnZ) {
    const bool hasVel = speedMps >= kApproachMinSpeedMps;
    const bool hasTurn = angularTurnDot < kApproachTurnDot;
    if (!hasVel && !hasTurn) return 0.0f;
    const float nx = dirX * invDist;
    const float ny = dirY * invDist;
    const float nz = dirZ * invDist;
    float bonus = 0.0f;
    if (hasVel) {
        float dot = nx * velNormX + ny * velNormY + nz * velNormZ;
        if (dot < 0.0f) dot = 0.0f;
        bonus += dot * kVelocityBonusWeight;
    }
    if (hasTurn) {
        float dot = nx * turnX + ny * turnY + nz * turnZ;
        if (dot < 0.0f) dot = 0.0f;
        bonus += dot * kTurnBonusWeight;
    }
    return bonus;
}

inline float worldScore(float dist, float radius, float bonus) {
    float sizeBonus = radius * 2.0f;
    if (sizeBonus > 12.0f) sizeBonus = 12.0f;
    return 100.0f + dist - sizeBonus - bonus;
}

// Predictive classification for a world object.
inline bool isPredictive(bool inViewport, bool guaranteedOuterOrLookAhead,
                         bool inNearHalo, bool inOuter, bool inLookAhead) {
    if (inViewport) return false;
    return guaranteedOuterOrLookAhead || inNearHalo || inOuter ||
           inLookAhead;
}

// Dedupe the three spatial queries. Outer ids are recorded
// only when a look-ahead list exists.
inline std::vector<std::int64_t> dedupeWorldIds(
    const std::vector<std::int64_t>& nearHalo,
    const std::vector<std::int64_t>& outer,
    const std::vector<std::int64_t>* lookAhead) {
    std::unordered_set<std::int64_t> seen;
    std::vector<std::int64_t> out;
    for (std::int64_t id : nearHalo) {
        if (seen.insert(id).second) out.push_back(id);
    }
    const bool recordOuter = lookAhead != nullptr;
    for (std::int64_t id : outer) {
        if (recordOuter) {
            if (!seen.insert(id).second) continue;
        } else if (!seen.empty() && seen.count(id) != 0) {
            continue;
        }
        out.push_back(id);
    }
    if (lookAhead != nullptr) {
        for (std::int64_t id : *lookAhead) {
            if (seen.insert(id).second) out.push_back(id);
        }
    }
    return out;
}

// ---- Lock-guarded preloader state ---------------------------
struct Telemetry {
    bool enabled = true;
    int outerZoneObjects = 0;
    int queuedThisPass = 0;
    std::int64_t totalMipsQueued = 0;
    std::int64_t totalMipsDecoded = 0;
    std::int64_t totalMipsUpgraded = 0;
    std::int64_t lastPassTimestampMs = 0;
};

class PreloaderState {
  public:
    void setEnabled(bool value) {
        enabled_.store(value);
        std::lock_guard<std::mutex> lock(mutex_);
        telemetry_.enabled = value;
    }
    bool enabled() const { return enabled_.load(); }
    Telemetry telemetry() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return telemetry_;
    }
    // Disabled tick: publish telemetry, queue nothing.
    void publishDisabled(std::int64_t decoded, std::int64_t upgraded) {
        std::lock_guard<std::mutex> lock(mutex_);
        telemetry_.enabled = false;
        telemetry_.queuedThisPass = 0;
        telemetry_.totalMipsDecoded = decoded;
        telemetry_.totalMipsUpgraded = upgraded;
    }
    // Throttle gate; stamps lastPass when the pass may run.
    bool tryBeginPass(std::int64_t nowMs, std::int64_t minIntervalMs,
                      float speedMps, float angularTurnDot) {
        std::lock_guard<std::mutex> lock(mutex_);
        const bool significant = speedMps >= kSignificantSpeedMps ||
                                 angularTurnDot < kSignificantTurnDot;
        const std::int64_t effective =
            significant ? minIntervalMs / 2 : minIntervalMs;
        if (lastPassMs_ != 0 && nowMs - lastPassMs_ < effective) {
            return false;
        }
        lastPassMs_ = nowMs;
        return true;
    }
    void publishPass(int outerZoneObjects, int queuedThisPass,
                     std::int64_t decoded, std::int64_t upgraded,
                     std::int64_t nowMs) {
        std::lock_guard<std::mutex> lock(mutex_);
        totalMipsQueued_ += queuedThisPass;
        telemetry_.enabled = enabled_.load();
        telemetry_.outerZoneObjects = outerZoneObjects;
        telemetry_.queuedThisPass = queuedThisPass;
        telemetry_.totalMipsQueued = totalMipsQueued_;
        telemetry_.totalMipsDecoded = decoded;
        telemetry_.totalMipsUpgraded = upgraded;
        telemetry_.lastPassTimestampMs = nowMs;
    }
    void resetMotion() {
        std::lock_guard<std::mutex> lock(mutex_);
        lastPassMs_ = 0;
    }

  private:
    mutable std::mutex mutex_;
    std::atomic<bool> enabled_{true};
    Telemetry telemetry_;
    std::int64_t lastPassMs_ = 0;
    std::int64_t totalMipsQueued_ = 0;
};

// ---- Worker gate + buffered ids ------------------------------
class PreloadWorkerGate {
  public:
    // True when this submission owns the pass; overlapping or
    // closed submissions are dropped.
    bool tryAcquire() {
        if (closed_.load()) return false;
        bool expected = false;
        return busy_.compare_exchange_strong(expected, true);
    }
    void release() { busy_.store(false); }
    void submissionFailed() { busy_.store(false); }
    bool closed() const { return closed_.load(); }
    // Buffer ids only if still open and enabled; FIFO cap
    // 128 drop-first. Returns ids actually buffered.
    std::size_t bufferIds(const std::vector<std::string>& ids,
                          bool preloaderEnabled) {
        if (ids.empty() || closed_.load() || !preloaderEnabled) return 0;
        std::lock_guard<std::mutex> lock(mutex_);
        if (closed_.load() || !preloaderEnabled) return 0;
        for (const std::string& id : ids) {
            if (queue_.size() >= kMaxQueuedPreloadIds) queue_.pop_front();
            queue_.push_back(id);
        }
        return ids.size();
    }
    std::vector<std::string> drain(int maxCount) {
        std::vector<std::string> out;
        if (maxCount <= 0) return out;
        std::lock_guard<std::mutex> lock(mutex_);
        const std::size_t count =
            queue_.size() < static_cast<std::size_t>(maxCount)
                ? queue_.size()
                : static_cast<std::size_t>(maxCount);
        for (std::size_t i = 0; i < count; ++i) {
            out.push_back(queue_.front());
            queue_.pop_front();
        }
        return out;
    }
    void clear() {
        std::lock_guard<std::mutex> lock(mutex_);
        queue_.clear();
    }
    void invalidate() { clear(); }
    void shutdown() {
        closed_.store(true);
        clear();
    }
    std::size_t buffered() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return queue_.size();
    }

  private:
    std::atomic<bool> busy_{false};
    std::atomic<bool> closed_{false};
    mutable std::mutex mutex_;
    std::deque<std::string> queue_;
};

// ---- Shell dispatch + warm queue -----------------------------
struct DispatchGate {
    std::int64_t lastScheduleNs = 0;
    // Stamp-then-submit: a dropped submission still consumes
    // the interval. Returns true when the shell may submit.
    bool trySchedule(std::int64_t nowNs, bool budgetAllows,
                     bool featureEnabled) {
        if (!budgetAllows || !featureEnabled) return false;
        if (nowNs - lastScheduleNs < kScheduleIntervalNs &&
            lastScheduleNs != 0) {
            return false;
        }
        lastScheduleNs = nowNs;
        return true;
    }
    // Non-sync-frame path uses the same interval check.
    bool dueOnMotionFrame(std::int64_t nowNs, bool budgetAllows) const {
        return budgetAllows &&
               nowNs - lastScheduleNs >= kScheduleIntervalNs;
    }
};

inline void appendWarmQueue(std::deque<std::string>& queue,
                            const std::vector<std::string>& ids,
                            std::size_t cap) {
    for (const std::string& id : ids) {
        if (queue.size() >= cap) queue.pop_front();
        queue.push_back(id);
    }
}
inline int maxWarmFromQueue(int warmedByStreamer) {
    const int left = kWarmPerFrame - warmedByStreamer;
    return left < 0 ? 0 : left;
}

// ---- Thread-safe resident-full set ---------------------------
class ResidentFullSet {
  public:
    void onUpload(const std::string& id, bool isPreviewMip) {
        if (isPreviewMip) return;
        std::lock_guard<std::mutex> lock(mutex_);
        ids_.insert(id);
    }
    void onMediaFrame(const std::string& id) {
        std::lock_guard<std::mutex> lock(mutex_);
        ids_.insert(id);
    }
    bool isResidentFull(const std::string& id) const {
        std::lock_guard<std::mutex> lock(mutex_);
        return ids_.count(id) != 0;
    }
    // Media prune: drop only if regular texture is not full.
    void onMediaPrune(const std::string& id, bool regularIsFull) {
        if (regularIsFull) return;
        std::lock_guard<std::mutex> lock(mutex_);
        ids_.erase(id);
    }
    // Regular eviction: drop only if no media remains.
    void onEvict(const std::string& id, bool mediaRemains) {
        if (mediaRemains) return;
        std::lock_guard<std::mutex> lock(mutex_);
        ids_.erase(id);
    }
    void destroy() {
        std::lock_guard<std::mutex> lock(mutex_);
        ids_.clear();
    }

  private:
    mutable std::mutex mutex_;
    std::unordered_set<std::string> ids_;
};

// ---- Self-test ------------------------------------------------
struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult predictivePreloadSelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    auto near = [](float a, float b) { return std::fabs(a - b) < 0.001f; };

    check(clampAspect(0.1f) == 0.2f);
    check(clampAspect(1.7f) == 1.7f);
    check(clampDrawDistance(4.0f) == 16.0f);
    check(clampDrawDistance(128.0f) == 128.0f);
    check(prepareTopDownSlab(true));
    check(!prepareTopDownSlab(false));

    // Frustum: single plane x >= 0, rest permissive.
    FrustumPlanes f;
    for (int i = 0; i < 24; i += 4) {
        f.data[i + 3] = 1000.0f;
    }
    f.data[0] = 1.0f;
    f.data[3] = 0.0f;
    check(f.intersectsSphere(1.0f, 0.0f, 0.0f, 0.5f));
    check(f.intersectsSphere(-0.4f, 0.0f, 0.0f, 0.5f));
    check(!f.intersectsSphere(-1.0f, 0.0f, 0.0f, 0.5f));
    check(!f.intersectsSphere(-0.1f, 0.0f, 0.0f, -5.0f));
    check(f.intersectsAabb(-1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f));
    check(!f.intersectsAabb(-3.0f, -1.0f, -1.0f, -1.0f, 1.0f, 1.0f));

    // Octree emit.
    check(octreeEmit(10, 0, 0, 1, 0, 0, 0, 100, 4, nullptr, nullptr) ==
          EmitDecision::kEmit);
    check(octreeEmit(101, 0, 0, 2, 0, 0, 0, 100, 4, nullptr, nullptr) ==
          EmitDecision::kEmit);
    check(octreeEmit(103, 0, 0, 2, 0, 0, 0, 100, 4, nullptr, nullptr) ==
          EmitDecision::kDropDistance);
    check(octreeEmit(-10, 0, 0, 1, 0, 0, 0, 100, 4, &f, nullptr) ==
          EmitDecision::kDropCulled);
    check(octreeEmit(-1, 0, 0, 0.5f, 0, 0, 0, 100, 4, &f, nullptr) ==
          EmitDecision::kEmit);
    check(octreeEmit(10, 0, 0, 1, 0, 0, 0, 100, 4, nullptr, &f) ==
          EmitDecision::kDropExcluded);
    check(octreeEmit(-1, 0, 0, 0.5f, 0, 0, 0, 100, 10000, nullptr, &f) ==
          EmitDecision::kEmit);

    // Top-K cutoff.
    TopKCutoff topk(3);
    check(!topk.filled());
    check(!topk.rejectsNew(999.0f));
    topk.update(10.0f);
    topk.update(30.0f);
    check(!topk.filled());
    topk.update(20.0f);
    check(topk.filled());
    check(near(topk.cutoffScore(), 30.0f));
    check(topk.rejectsNew(31.0f));
    check(!topk.rejectsNew(30.0f));
    check(!topk.rejectsNew(5.0f));
    topk.update(5.0f);
    check(near(topk.cutoffScore(), 20.0f));
    topk.update(25.0f);
    check(near(topk.cutoffScore(), 20.0f));
    check(topk.rejectsMinDim(21.0f, true));
    check(!topk.rejectsMinDim(21.0f, false));
    check(!topk.rejectsMinDim(19.0f, true));
    TopKCutoff zero(0);
    zero.update(1.0f);
    check(!zero.filled());

    // Merge.
    TextureRequest req{"t", 128, 50.0f, false, false};
    check(!mergeRequest(req, 64, 60.0f, false, false));
    check(mergeRequest(req, 256, 60.0f, false, false));
    check(req.targetMaxDimension == 256);
    check(mergeRequest(req, 256, 40.0f, true, false));
    check(near(req.priorityScore, 40.0f) && req.isAvatarAsset);
    check(!mergeRequest(req, 128, 45.0f, true, false));
    check(mergeRequest(req, 128, 45.0f, false, true));
    check(req.inOuterFrustumZone);

    // Scoring.
    check(near(approachBonus(1, 0, 0, 1, 0.0f, 1, 0, 0, 1.0f, 1, 0, 0),
               0.0f));
    check(near(approachBonus(1, 0, 0, 1, 1.0f, 1, 0, 0, 1.0f, 0, 0, 0),
               18.0f));
    check(near(approachBonus(-1, 0, 0, 1, 1.0f, 1, 0, 0, 1.0f, 0, 0, 0),
               0.0f));
    check(near(approachBonus(0, 1, 0, 1, 0.0f, 0, 0, 0, 0.99f, 0, 1, 0),
               22.0f));
    check(near(approachBonus(1, 0, 0, 1, 2.0f, 1, 0, 0, 0.99f, 1, 0, 0),
               40.0f));
    check(near(worldScore(50.0f, 3.0f, 10.0f), 134.0f));
    check(near(worldScore(50.0f, 100.0f, 0.0f), 138.0f));

    check(isPredictive(false, true, false, false, false));
    check(isPredictive(false, false, true, false, false));
    check(!isPredictive(true, true, true, true, true));
    check(!isPredictive(false, false, false, false, false));

    // Dedupe, with and without look-ahead.
    const std::vector<std::int64_t> nearIds{1, 2, 2};
    const std::vector<std::int64_t> outerIds{2, 3, 3};
    const std::vector<std::int64_t> lookIds{3, 4};
    check(dedupeWorldIds(nearIds, outerIds, nullptr) ==
          std::vector<std::int64_t>({1, 2, 3, 3}));
    check(dedupeWorldIds(nearIds, outerIds, &lookIds) ==
          std::vector<std::int64_t>({1, 2, 3, 4}));
    check(dedupeWorldIds({}, {}, nullptr).empty());

    // Preloader state / throttle.
    PreloaderState state;
    check(state.enabled());
    check(state.tryBeginPass(1000, 200, 0.0f, 1.0f));
    check(!state.tryBeginPass(1100, 200, 0.0f, 1.0f));
    check(state.tryBeginPass(1100, 200, 2.0f, 1.0f));
    check(!state.tryBeginPass(1150, 200, 0.0f, 0.99f));
    check(state.tryBeginPass(1200, 200, 0.0f, 0.99f));
    state.publishPass(7, 3, 10, 2, 1200);
    Telemetry t = state.telemetry();
    check(t.enabled && t.outerZoneObjects == 7 && t.queuedThisPass == 3);
    check(t.totalMipsQueued == 3 && t.totalMipsDecoded == 10);
    check(t.totalMipsUpgraded == 2 && t.lastPassTimestampMs == 1200);
    state.publishPass(1, 2, 11, 2, 1400);
    check(state.telemetry().totalMipsQueued == 5);
    state.setEnabled(false);
    check(!state.enabled());
    check(!state.telemetry().enabled);
    state.publishDisabled(12, 3);
    t = state.telemetry();
    check(!t.enabled && t.queuedThisPass == 0 && t.totalMipsDecoded == 12);
    state.resetMotion();
    state.setEnabled(true);
    check(state.tryBeginPass(1250, 200, 0.0f, 1.0f));

    // Worker gate.
    PreloadWorkerGate worker;
    check(worker.tryAcquire());
    check(!worker.tryAcquire());
    worker.release();
    check(worker.tryAcquire());
    worker.submissionFailed();
    check(worker.tryAcquire());
    worker.release();
    check(worker.bufferIds({"a", "b"}, true) == 2);
    check(worker.bufferIds({"c"}, false) == 0);
    check(worker.buffered() == 2);
    check(worker.drain(0).empty());
    check(worker.drain(-1).empty());
    check(worker.drain(1) == std::vector<std::string>({"a"}));
    check(worker.drain(99) == std::vector<std::string>({"b"}));
    std::vector<std::string> many;
    for (int i = 0; i < 130; ++i) many.push_back("id" + std::to_string(i));
    worker.bufferIds(many, true);
    check(worker.buffered() == kMaxQueuedPreloadIds);
    check(worker.drain(1) == std::vector<std::string>({"id2"}));
    worker.invalidate();
    check(worker.buffered() == 0);
    worker.bufferIds({"x"}, true);
    worker.shutdown();
    check(worker.closed());
    check(worker.buffered() == 0);
    check(!worker.tryAcquire());
    check(worker.bufferIds({"y"}, true) == 0);

    // Dispatch gate + warm queue.
    DispatchGate gate;
    check(!gate.trySchedule(1000000000LL, false, true));
    check(!gate.trySchedule(1000000000LL, true, false));
    check(gate.trySchedule(1000000000LL, true, true));
    check(!gate.trySchedule(1050000000LL, true, true));
    check(gate.trySchedule(1100000000LL, true, true));
    check(!gate.dueOnMotionFrame(1150000000LL, true));
    check(gate.dueOnMotionFrame(1200000000LL, true));
    check(!gate.dueOnMotionFrame(1300000000LL, false));
    std::deque<std::string> warm;
    appendWarmQueue(warm, {"a", "b", "c"}, 2);
    check(warm.size() == 2 && warm.front() == "b");
    check(maxWarmFromQueue(0) == 2);
    check(maxWarmFromQueue(1) == 1);
    check(maxWarmFromQueue(2) == 0);
    check(maxWarmFromQueue(5) == 0);

    // Resident-full set.
    ResidentFullSet resident;
    check(!resident.isResidentFull("a"));
    resident.onUpload("a", true);
    check(!resident.isResidentFull("a"));
    resident.onUpload("a", false);
    check(resident.isResidentFull("a"));
    resident.onMediaFrame("m");
    check(resident.isResidentFull("m"));
    resident.onMediaPrune("m", true);
    check(resident.isResidentFull("m"));
    resident.onMediaPrune("m", false);
    check(!resident.isResidentFull("m"));
    resident.onEvict("a", true);
    check(resident.isResidentFull("a"));
    resident.onEvict("a", false);
    check(!resident.isResidentFull("a"));
    resident.onUpload("b", false);
    resident.destroy();
    check(!resident.isResidentFull("b"));

    return r;
}

} // namespace linkpoint::predictive_preload
