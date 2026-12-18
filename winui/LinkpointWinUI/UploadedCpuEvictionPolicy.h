// UploadedCpuEvictionPolicy.h — Windows mirror of Android PR #60
// merge 0cb897023a3392d11f330dcbca6a900cabd64475 ("perf(world):
// evict uploaded CPU copies and stage top-down flips via
// textureStagingPool"; SharedTextureStreamer, SharedRenderResourcePool,
// GlesGeometryCache, GpuTextures, GlesTextureCache, GlesWorldRenderer,
// GlesEnvironmentPasses, AvatarRenderer, WorldRenderer,
// PriorityTextureLoadQueue + tests), mirror cycle 442.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no UI.
// The WinUI shell has no live Filament world-renderer surface yet,
// so this pins the contract that surface must implement; no live
// wiring is claimed. PR60 delta only — the e258-B pool clamp
// (cycle 427), PR77 predictive preload (435) and PR58 upload seam /
// ToneMapper (439) are not re-mirrored.
//
// Desktop translation: Android evicts decoded CPU copies after GPU
// upload because the pooled copy only existed for a GLES<->Filament
// backend swap. Windows has one backend (Filament/Vulkan), so the
// swap pin translates to an explicit device-loss / renderer-recreate
// pin: while pinned, decoded textures and packed geometry stay
// resident for re-upload; unpinned, upload consumes the CPU copy.
// Top-down flips borrow a staging slab and return it strictly in
// Filament's PixelBufferDescriptor completion callback, never
// synchronously after setImage (the render thread may still read).
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <iterator>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::uploaded_cpu_eviction {

// --- Exact PR60 constants -------------------------------------------------
inline constexpr std::int64_t kMinPoolBytes = 1024;
inline constexpr std::int64_t kDefaultMaxTexturePoolBytes =
    128LL * 1024 * 1024;
inline constexpr std::int64_t kDefaultMaxGeometryPoolBytes =
    96LL * 1024 * 1024;
inline constexpr std::int64_t kDefaultMaxRiggedGeometryPoolBytes =
    24LL * 1024 * 1024;
inline constexpr std::int64_t kDefaultMaxReadyForGpuBytes =
    32LL * 1024 * 1024;
// Fallback staging pool when no shared pool exists (GpuTextures).
inline constexpr std::int64_t kFallbackStagingMinSlabBytes = 4 * 1024;
inline constexpr std::int64_t kFallbackStagingMaxRetainedSlabBytes =
    4LL * 1024 * 1024;
inline constexpr std::int64_t kFallbackStagingMaxTotalRetainedBytes =
    12LL * 1024 * 1024;
// GLES geometry packing strides (bytes per vertex).
inline constexpr int kStaticStride = 32; // 3f pos + 3f normal + 2f uv
inline constexpr int kRiggedStride = 64; // + 4f joints + 4f weights
inline constexpr int kUintIndexVertexThreshold = 65535;

inline std::int64_t coercePoolCap(std::int64_t cap) {
    return (std::max)(cap, kMinPoolBytes);
}

// --- Backend-swap pin (SharedRenderResourcePool) --------------------------
// Reference-counted; end floors at 0, never negative.
struct BackendSwapPin {
    int depth = 0;
    void begin() { ++depth; }
    void end() { depth = (std::max)(depth - 1, 0); }
    bool pinned() const { return depth > 0; }
};

// --- Texture entry: no retained top-down slab -----------------------------
// PR60 deletes filamentTopDownLevel0 from the pooled entry: totalBytes
// is the decoded data alone, and no attach/duplicate slab API exists.
struct TextureEntry {
    std::int64_t dataBytes = 0;
    std::int64_t totalBytes() const { return dataBytes; }
};

// Decoded data is pooled only while pinned (for swap re-upload);
// unpinned uploads go straight to GPU without a CPU copy in the pool.
inline bool shouldPoolDecodedTexture(bool pinned) {
    return pinned;
}

// Full-resolution entries are never downgraded by a preview mip.
inline bool keepExistingOverPreview(bool existingIsPreview,
                                    bool incomingIsPreview) {
    return !existingIsPreview && incomingIsPreview;
}

enum class ConsumeResult { kKeptPinned,
                           kRemoved,
                           kAbsent };

// consumeAfterGpuUpload / evictUnpinnedTexture: pinned keeps the
// entry and reports false; otherwise the entry is removed and the
// pool byte total drops by its totalBytes, floored at 0.
inline ConsumeResult consumeTexture(bool pinned, bool present) {
    if (pinned) return ConsumeResult::kKeptPinned;
    return present ? ConsumeResult::kRemoved : ConsumeResult::kAbsent;
}

// Upload sites consume only full-resolution textures; preview mips
// stay pooled so the full-res upgrade can replace them in place.
inline bool evictAfterTextureUpload(bool isPreviewMip, bool pinned) {
    return !isPreviewMip && !pinned;
}

inline std::int64_t poolBytesAfterRemoval(std::int64_t poolBytes,
                                          std::int64_t entryBytes) {
    return (std::max)(poolBytes - entryBytes, std::int64_t{0});
}

// --- Geometry consume (consumeGeometryAfterGpuUpload) ---------------------
struct GeometryEntry {
    std::int64_t cpuFaceBytes = 0;
    std::int64_t glesPackedBytes = 0;
    std::int64_t filamentPackedBytes = 0;
    std::int64_t totalBytes() const {
        return cpuFaceBytes + glesPackedBytes + filamentPackedBytes;
    }
};

enum class GeometryConsume {
    kKeptPinned,          // pin active: nothing released, returns false
    kAbsent,              // no entry, returns false
    kRemovedWhole,        // static: entry dropped entirely
    kPackedDroppedKept,   // rigged: packed slabs dropped, CPU faces kept
    kPackedDroppedRemoved // rigged CPU faces alone exceed rigged cap
};

struct GeometryConsumePlan {
    GeometryConsume action = GeometryConsume::kAbsent;
    bool reported = false;              // Android return value
    std::int64_t bytesReleased = 0;     // pool total reduction
    std::int64_t evictOthersToCap = -1; // >=0: LRU-evict others to cap
};

inline GeometryConsumePlan planGeometryConsume(
    bool pinned, const std::optional<GeometryEntry>& entry,
    bool keepCpuFacesForSkinning,
    std::int64_t maxGeometryPoolBytes = kDefaultMaxGeometryPoolBytes,
    std::int64_t maxRiggedGeometryPoolBytes =
        kDefaultMaxRiggedGeometryPoolBytes) {
    GeometryConsumePlan plan;
    if (pinned) {
        plan.action = GeometryConsume::kKeptPinned;
        return plan;
    }
    if (!entry) return plan;
    plan.reported = true;
    if (!keepCpuFacesForSkinning) {
        plan.action = GeometryConsume::kRemovedWhole;
        plan.bytesReleased = entry->totalBytes();
        return plan;
    }
    // Rigged: packed slabs always released; CPU faces retained only
    // under min(geometry cap, rigged cap) — 24 MiB by default.
    const std::int64_t packed =
        entry->glesPackedBytes + entry->filamentPackedBytes;
    const std::int64_t riggedCap =
        (std::min)(coercePoolCap(maxGeometryPoolBytes),
                   coercePoolCap(maxRiggedGeometryPoolBytes));
    if (entry->cpuFaceBytes > riggedCap) {
        plan.action = GeometryConsume::kPackedDroppedRemoved;
        plan.bytesReleased = entry->totalBytes();
    } else {
        plan.action = GeometryConsume::kPackedDroppedKept;
        plan.bytesReleased = packed;
        plan.evictOthersToCap = riggedCap; // protect this key
    }
    return plan;
}

// Packed geometry is attached/pooled only while pinned; unpinned
// paths upload from scratch and consume the entry afterwards.
// A packed hit still consumes after upload (no second reuse).
inline bool shouldAttachPacked(bool pinned) {
    return pinned;
}

// --- Ready-for-GPU byte bound (SharedTextureStreamer) ---------------------
struct ReadyRequest {
    std::string id;
    int priorityTier = 0;
    float distanceSq = 0.0f;
    std::int64_t generation = 0; // enqueue order; older = smaller
    std::int64_t entryBytes = 0;
};

// Worst queued request: highest tier, then farthest, then oldest.
inline bool isLowerPriority(const ReadyRequest& a, const ReadyRequest& b) {
    if (a.priorityTier != b.priorityTier)
        return a.priorityTier > b.priorityTier;
    if (a.distanceSq != b.distanceSq) return a.distanceSq > b.distanceSq;
    return a.generation < b.generation;
}

struct ReadyQueue {
    std::vector<ReadyRequest> entries; // latest per id
    std::int64_t readyBytes = 0;
    std::int64_t maxReadyBytes = kDefaultMaxReadyForGpuBytes;

    // Enqueue (replacing any prior entry for the id, whose bytes are
    // subtracted first), then evict lowest-priority unread entries —
    // never the just-enqueued id — until within
    // max(maxReadyBytes, MIN_POOL_BYTES). Returns evicted ids in
    // eviction order; caller evicts each from the pool
    // (evictUnpinnedTexture) and drops its track unless still active.
    std::vector<std::string> enqueueBounded(ReadyRequest req) {
        req.entryBytes = (std::max)(req.entryBytes, std::int64_t{0});
        for (auto& e : entries) {
            if (e.id == req.id) {
                readyBytes = poolBytesAfterRemoval(readyBytes, e.entryBytes);
                e = req;
                readyBytes += req.entryBytes;
                return trim(req.id);
            }
        }
        entries.push_back(req);
        readyBytes += req.entryBytes;
        return trim(req.id);
    }

    std::vector<std::string> trim(const std::string& excludeId) {
        std::vector<std::string> evicted;
        const std::int64_t cap = coercePoolCap(maxReadyBytes);
        while (readyBytes > cap) {
            std::size_t victim = entries.size();
            for (std::size_t i = 0; i < entries.size(); ++i) {
                if (entries[i].id == excludeId) continue;
                if (victim == entries.size() ||
                    isLowerPriority(entries[i], entries[victim]))
                    victim = i;
            }
            if (victim == entries.size()) break; // only protected remains
            readyBytes =
                poolBytesAfterRemoval(readyBytes, entries[victim].entryBytes);
            evicted.push_back(entries[victim].id);
            entries.erase(std::next(
                entries.begin(),
                static_cast<std::ptrdiff_t>(victim)));
        }
        return evicted;
    }

    // pollNextReadyForGpu untracks the polled entry's bytes.
    std::optional<ReadyRequest> pollNext(int maxPriorityTier) {
        std::size_t best = entries.size();
        for (std::size_t i = 0; i < entries.size(); ++i) {
            if (entries[i].priorityTier > maxPriorityTier) continue;
            if (best == entries.size() ||
                isLowerPriority(entries[best], entries[i]))
                best = i;
        }
        if (best == entries.size()) return std::nullopt;
        ReadyRequest out = entries[best];
        readyBytes = poolBytesAfterRemoval(readyBytes, out.entryBytes);
        entries.erase(std::next(
            entries.begin(), static_cast<std::ptrdiff_t>(best)));
        return out;
    }

    bool remove(const std::string& id) { // onTextureConsumed queue part
        for (std::size_t i = 0; i < entries.size(); ++i) {
            if (entries[i].id == id) {
                readyBytes =
                    poolBytesAfterRemoval(readyBytes, entries[i].entryBytes);
                entries.erase(std::next(
                    entries.begin(),
                    static_cast<std::ptrdiff_t>(i)));
                return true;
            }
        }
        return false;
    }

    void clear() {
        entries.clear();
        readyBytes = 0;
    }
};

// Dispatch gate: no new stream dispatches while ready bytes are at
// or over the (un-coerced) cap — checked before the loop and each
// iteration.
inline bool dispatchBlocked(std::int64_t readyBytes,
                            std::int64_t maxReadyBytes) {
    return readyBytes >= maxReadyBytes;
}

// onTextureConsumed: drop queue entry + tracked bytes; drop the
// stream track only when the id is not still actively streaming.
inline bool dropTrackOnConsumed(bool stillActive) {
    return !stillActive;
}
inline bool dropTrackOnReadyEvict(bool stillActive) {
    return !stillActive;
}

// --- Top-down staging flip -------------------------------------------------
// Borrow slab of base.size from the staging pool; flip rows only for
// an exact RGBA8 image (height > 1 and size == width*4*height),
// otherwise copy through. Release ONLY in the completion callback;
// on setImage failure release immediately and rethrow.
inline bool shouldFlipRows(int width, int height, std::int64_t baseSize) {
    return height > 1 &&
           baseSize == static_cast<std::int64_t>(width) * 4 * height;
}

inline std::vector<std::uint8_t> stageTopDown(
    const std::vector<std::uint8_t>& base, int width, int height) {
    if (!shouldFlipRows(width, height,
                        static_cast<std::int64_t>(base.size())))
        return base;
    const std::size_t rowBytes = static_cast<std::size_t>(width) * 4;
    std::vector<std::uint8_t> out(base.size());
    for (int y = 0; y < height; ++y) {
        const std::size_t src =
            static_cast<std::size_t>(height - 1 - y) * rowBytes;
        const std::size_t dst = static_cast<std::size_t>(y) * rowBytes;
        std::copy_n(base.begin() + static_cast<std::ptrdiff_t>(src),
                    rowBytes,
                    out.begin() + static_cast<std::ptrdiff_t>(dst));
    }
    return out;
}

enum class StagingRelease {
    kInCompletionCallback, // normal path, never synchronous
    kOnSetImageFailure,    // release + rethrow
    kNeverSynchronously    // forbidden after a successful setImage
};
inline StagingRelease stagingReleaseRule(bool setImageThrew) {
    return setImageThrew ? StagingRelease::kOnSetImageFailure
                         : StagingRelease::kInCompletionCallback;
}
// Owned fallback pool is cleared with the texture cache; a shared
// pool outlives it and is not cleared here.
inline bool clearStagingOnCacheClear(bool hasSharedPool) {
    return !hasSharedPool;
}

// --- Geometry scratch staging (GlesGeometryCache) --------------------------
// With a scratch pool: acquire vertex+index slabs, fill in place,
// upload, release index then vertex in a finally (also on failure).
// Without: legacy pack-then-upload. Empty geometry uploads nothing.
struct ScratchUploadPlan {
    bool upload = false;
    bool useUintIndices = false;
    std::int64_t vertexBytes = 0;
    std::int64_t indexBytes = 0;
    bool vertexDynamicUsage = false; // index buffer always static
    bool createVao = false;          // ES3 only (Vulkan: pipeline state)
};

inline ScratchUploadPlan planScratchUpload(int vertexCount,
                                           std::int64_t indexCount,
                                           bool rigged, bool dynamicUsage,
                                           bool isEs3) {
    ScratchUploadPlan plan;
    if (vertexCount <= 0 || indexCount <= 0) return plan;
    plan.upload = true;
    plan.useUintIndices = isEs3 && vertexCount > kUintIndexVertexThreshold;
    plan.vertexBytes = static_cast<std::int64_t>(vertexCount) *
                       (rigged ? kRiggedStride : kStaticStride);
    plan.indexBytes = indexCount * (plan.useUintIndices ? 4 : 2);
    plan.vertexDynamicUsage = dynamicUsage && !rigged;
    plan.createVao = isEs3;
    return plan;
}

// Failure cleanup: vertex buffer creation fails -> nothing to delete;
// index creation fails -> delete the vertex buffer. Scratch slabs
// are released either way, index first.
enum class ScratchFailureCleanup { kNone,
                                   kDeleteVertexBuffer };
inline ScratchFailureCleanup scratchFailureCleanup(bool vertexCreated,
                                                   bool indexCreated) {
    return (vertexCreated && !indexCreated)
               ? ScratchFailureCleanup::kDeleteVertexBuffer
               : ScratchFailureCleanup::kNone;
}

// In-place static vertex update: rigged buffers, vertex-count
// mismatch and empty faces are refused.
inline bool canUpdateStaticVertices(bool isRigged, int faceVertexCount,
                                    int bufferVertexCount) {
    return !isRigged && faceVertexCount == bufferVertexCount &&
           faceVertexCount > 0;
}

// Rigged fill: joints clamped to [0, max(0, maxBoneIndex)] as floats;
// weights floored at 0, normalized when sum > 1e-5, else (1,0,0,0).
inline float clampJoint(int joint, int maxBoneIndex) {
    return static_cast<float>(
        std::clamp(joint, 0, (std::max)(maxBoneIndex, 0)));
}
inline std::array<float, 4> normalizeWeights(std::array<float, 4> w) {
    for (float& x : w) x = (std::max)(x, 0.0f);
    const float sum = w[0] + w[1] + w[2] + w[3];
    if (sum > 1e-5f) {
        const float inv = 1.0f / sum;
        for (float& x : w) x *= inv;
    } else {
        w = {1.0f, 0.0f, 0.0f, 0.0f};
    }
    return w;
}
// Short indices clamp into [0, 65535].
inline int clampShortIndex(int index) {
    return std::clamp(index, 0, kUintIndexVertexThreshold);
}
// Rigged bounds half-extents: pad 0.5/0.5/1.2, floors 1.0/1.0/1.2.
inline std::array<float, 3> riggedHalfExtents(float spanX, float spanY,
                                              float spanZ) {
    return {(std::max)(spanX * 0.5f + 0.5f, 1.0f),
            (std::max)(spanY * 0.5f + 0.5f, 1.0f),
            (std::max)(spanZ * 0.5f + 1.2f, 1.2f)};
}

// --- Self-test --------------------------------------------------------------
struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runUploadedCpuEvictionPolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    // Constants.
    check(kMinPoolBytes == 1024);
    check(kDefaultMaxTexturePoolBytes == 128LL * 1024 * 1024);
    check(kDefaultMaxGeometryPoolBytes == 96LL * 1024 * 1024);
    check(kDefaultMaxRiggedGeometryPoolBytes == 24LL * 1024 * 1024);
    check(kDefaultMaxReadyForGpuBytes == 32LL * 1024 * 1024);
    check(kFallbackStagingMinSlabBytes == 4096);
    check(kFallbackStagingMaxRetainedSlabBytes == 4LL * 1024 * 1024);
    check(kFallbackStagingMaxTotalRetainedBytes == 12LL * 1024 * 1024);
    check(kStaticStride == 32 && kRiggedStride == 64);
    check(coercePoolCap(10) == 1024 && coercePoolCap(4096) == 4096);
    // Pin.
    BackendSwapPin pin;
    check(!pin.pinned());
    pin.begin();
    pin.begin();
    pin.end();
    check(pin.pinned());
    pin.end();
    pin.end(); // floors at 0
    check(!pin.pinned() && pin.depth == 0);
    // Texture entry / consume.
    check(TextureEntry{500}.totalBytes() == 500);
    check(shouldPoolDecodedTexture(true));
    check(!shouldPoolDecodedTexture(false));
    check(keepExistingOverPreview(false, true));
    check(!keepExistingOverPreview(true, false));
    check(consumeTexture(true, true) == ConsumeResult::kKeptPinned);
    check(consumeTexture(false, true) == ConsumeResult::kRemoved);
    check(consumeTexture(false, false) == ConsumeResult::kAbsent);
    check(evictAfterTextureUpload(false, false));
    check(!evictAfterTextureUpload(true, false)); // preview stays
    check(!evictAfterTextureUpload(false, true)); // pinned stays
    check(poolBytesAfterRemoval(100, 30) == 70);
    check(poolBytesAfterRemoval(100, 300) == 0);
    // Geometry consume.
    GeometryEntry geo{1000, 200, 300};
    auto p1 = planGeometryConsume(true, geo, false);
    check(p1.action == GeometryConsume::kKeptPinned && !p1.reported);
    auto p2 = planGeometryConsume(false, std::nullopt, false);
    check(p2.action == GeometryConsume::kAbsent && !p2.reported);
    auto p3 = planGeometryConsume(false, geo, false);
    check(p3.action == GeometryConsume::kRemovedWhole && p3.reported &&
          p3.bytesReleased == 1500);
    auto p4 = planGeometryConsume(false, geo, true);
    check(p4.action == GeometryConsume::kPackedDroppedKept &&
          p4.bytesReleased == 500 &&
          p4.evictOthersToCap == kDefaultMaxRiggedGeometryPoolBytes);
    GeometryEntry huge{kDefaultMaxRiggedGeometryPoolBytes + 1, 10, 10};
    auto p5 = planGeometryConsume(false, huge, true);
    check(p5.action == GeometryConsume::kPackedDroppedRemoved &&
          p5.bytesReleased == huge.totalBytes());
    // Rigged cap is min(geometry, rigged).
    auto p6 = planGeometryConsume(false, geo, true, 2048, 24LL << 20);
    check(p6.evictOthersToCap == 2048);
    check(shouldAttachPacked(true) && !shouldAttachPacked(false));
    // Ready queue bound: cap 4096, evict lowest priority first,
    // never the just-enqueued entry (Android test shape).
    ReadyQueue q;
    q.maxReadyBytes = 4096;
    check(q.enqueueBounded({"lowA", 5, 100.0f, 1, 2432}).empty());
    check(q.readyBytes == 2432);
    auto ev1 = q.enqueueBounded({"lowB", 5, 50.0f, 2, 2432});
    check(ev1.size() == 1 && ev1[0] == "lowA"); // farthest evicted
    check(q.readyBytes == 2432 && q.readyBytes <= 4096);
    auto ev2 = q.enqueueBounded({"self", 0, 0.0f, 3, 2432});
    check(ev2.size() == 1 && ev2[0] == "lowB");
    auto polled = q.pollNext(5);
    check(polled && polled->id == "self");
    check(q.readyBytes == 0 && q.entries.empty());
    // Re-enqueue replaces bytes, does not double-count.
    q.enqueueBounded({"a", 1, 1.0f, 4, 1000});
    q.enqueueBounded({"a", 1, 1.0f, 5, 1500});
    check(q.readyBytes == 1500 && q.entries.size() == 1);
    // Protected entry alone over cap stays (no victim available).
    ReadyQueue q2;
    q2.maxReadyBytes = 1024;
    check(q2.enqueueBounded({"big", 0, 0.0f, 1, 99999}).empty());
    check(q2.readyBytes == 99999);
    // Negative entry bytes coerce to 0; remove untracks.
    q.enqueueBounded({"neg", 1, 1.0f, 6, -50});
    check(q.readyBytes == 1500);
    check(q.remove("a") && q.readyBytes == 0);
    check(!q.remove("missing"));
    q.clear();
    check(q.readyBytes == 0 && q.entries.empty());
    // Tier then distance then generation ordering.
    check(isLowerPriority({"x", 6, 0.0f, 9, 0}, {"y", 5, 99.0f, 1, 0}));
    check(isLowerPriority({"x", 5, 10.0f, 9, 0}, {"y", 5, 1.0f, 1, 0}));
    check(isLowerPriority({"x", 5, 1.0f, 1, 0}, {"y", 5, 1.0f, 2, 0}));
    // Dispatch gate at/over cap.
    check(dispatchBlocked(4096, 4096));
    check(!dispatchBlocked(4095, 4096));
    check(dropTrackOnConsumed(false) && !dropTrackOnConsumed(true));
    check(dropTrackOnReadyEvict(false) && !dropTrackOnReadyEvict(true));
    // Top-down flip: 2x2, bottom row 0x22 becomes top (Android vector).
    std::vector<std::uint8_t> img(16, 0x11);
    std::fill(img.begin() + 8, img.end(), std::uint8_t{0x22});
    auto flipped = stageTopDown(img, 2, 2);
    check(flipped.size() == 16 && flipped[0] == 0x22 && flipped[7] == 0x22 &&
          flipped[8] == 0x11 && flipped[15] == 0x11);
    check(shouldFlipRows(2, 2, 16));
    check(!shouldFlipRows(2, 1, 8));  // single row: no flip
    check(!shouldFlipRows(2, 2, 15)); // inexact size: copy through
    check(stageTopDown(img, 2, 1) == img);
    check(stagingReleaseRule(false) ==
          StagingRelease::kInCompletionCallback);
    check(stagingReleaseRule(true) == StagingRelease::kOnSetImageFailure);
    check(clearStagingOnCacheClear(false));
    check(!clearStagingOnCacheClear(true));
    // Scratch upload plans.
    auto s1 = planScratchUpload(100, 300, false, true, true);
    check(s1.upload && !s1.useUintIndices && s1.vertexBytes == 3200 &&
          s1.indexBytes == 600 && s1.vertexDynamicUsage && s1.createVao);
    auto s2 = planScratchUpload(70000, 10, true, true, true);
    check(s2.useUintIndices && s2.vertexBytes == 70000LL * 64 &&
          s2.indexBytes == 40 && !s2.vertexDynamicUsage);
    check(!planScratchUpload(70000, 10, false, false, false)
               .useUintIndices); // ES2: no uint indices
    check(!planScratchUpload(0, 10, false, false, true).upload);
    check(!planScratchUpload(10, 0, false, false, true).upload);
    check(scratchFailureCleanup(false, false) ==
          ScratchFailureCleanup::kNone);
    check(scratchFailureCleanup(true, false) ==
          ScratchFailureCleanup::kDeleteVertexBuffer);
    check(scratchFailureCleanup(true, true) ==
          ScratchFailureCleanup::kNone);
    check(canUpdateStaticVertices(false, 10, 10));
    check(!canUpdateStaticVertices(true, 10, 10));
    check(!canUpdateStaticVertices(false, 9, 10));
    check(!canUpdateStaticVertices(false, 0, 0));
    // Rigged fill helpers.
    check(clampJoint(99, 10) == 10.0f && clampJoint(-3, 10) == 0.0f);
    check(clampJoint(5, -1) == 0.0f);
    auto w1 = normalizeWeights({2.0f, 2.0f, 0.0f, 0.0f});
    check(std::fabs(w1[0] - 0.5f) < 1e-6f && std::fabs(w1[1] - 0.5f) < 1e-6f);
    auto w2 = normalizeWeights({0.0f, 0.0f, 0.0f, 0.0f});
    check(w2[0] == 1.0f && w2[1] == 0.0f && w2[3] == 0.0f);
    auto w3 = normalizeWeights({-1.0f, 1.0f, 0.0f, 0.0f});
    check(w3[0] == 0.0f && std::fabs(w3[1] - 1.0f) < 1e-6f);
    check(clampShortIndex(70000) == 65535 && clampShortIndex(-1) == 0);
    auto half = riggedHalfExtents(0.0f, 10.0f, 0.0f);
    check(half[0] == 1.0f && half[1] == 5.5f && half[2] == 1.2f);
    return r;
}

} // namespace linkpoint::uploaded_cpu_eviction
