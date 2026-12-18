// PoseRiggedUnifyPolicy.h — Windows mirror of Android PR #112
// merge ea17f1bc7adc0f76b8274e2ca9ba13510a8869eb, head
// 5649be4414929d15eaa4b9b8e1b74b704997b046 "Unify pose
// coordination and rigged skinning across Filament and GLES
// renderers" (5 files +412/-630), mirror cycle 454.
//
// PR #112 semantics pinned from the diff via the PAT route
// (gh.py GET pulls/112 + pulls/112/files, GH_LIMIT large):
//  - ONE SharedAvatarPoseCoordinator owns pose state for both
//    renderers. AvatarRenderer delegates (state, joint
//    overrides, updatePoses, hidden slots, attachment
//    transform, flattenBonePalette, clear) and deletes its
//    duplicate coordinator; uploadBonePalette reuses
//    coordinator.flattenBonePalette.
//  - Poser parity (GLES gap closed): coordinator gains
//    selfPoserOverrides; the setter is change-detecting and
//    marks EVERY tracked avatar state overridesDirty on
//    change (same map re-assigned = no dirty). Both
//    computePose calls in processAvatar (new + existing
//    state) pass poserOverrides = self ? overrides : empty
//    — self only, never other avatars. GlesWorldRenderer
//    avatarPoseState setter forwards only on change:
//    avatarTracker.selfPoserOverrides =
//    AvatarPoser.toQuaternionMap(value).
//  - Indexed Animesh filter: updatePoses(scene) tracks an
//    animeshObject only when sculpt?.kind == SculptKind.MESH
//    (seen-set + processAnimesh both inside the guard),
//    matching updatePoses(list) / AvatarRenderer.
//  - Unified rigged path: buildRiggedFaces(owner,isAnimesh)
//    replaces buildRiggedAttachmentFaces/buildAnimeshFaces;
//    resolveRiggedPose: animesh tracked pose, else fallback
//    scaleZ coerced 0.5..3; avatar tracked pose, else
//    fallback scaleZ uncoerced; no owner uncoerced.
//    reskinRiggedIfNeeded(owner,isAnimesh) replaces the
//    attachment/animesh pair, guard order: skin -> state ->
//    jellyDolled (avatar attachments ONLY; Animesh never
//    jelly-skipped) -> appliedPoseRevision == poseRevision
//    -> GPU bone palette -> CPU face-count equality.
//    GLES stepDynamicGeometry gets the same unified helper
//    plus the previously missing jellyDolled guard; its
//    update sets appliedPoseRevision + drawCacheInvalidated.
//  - WorldRenderer: buildRiggedOrStaticMeshDrawn unifies
//    attachment/Animesh setup (isAnimesh = owner == null;
//    progressive-streaming priority + non-blocking peek;
//    rigged = skin && any rigged face; static fallback
//    otherwise), reskinRiggedIfWithinDistance unifies the
//    per-frame gate (limit = GPU ? maxGpuSkinD2 : maxSkinD2,
//    dist2 <= limit).
//
// Windows audit (cycle 454): no live WinUI/Filament renderer
// surface exists yet (contract headers only; bridge PoserPanel
// is core-owned model, no second pose coordinator to delete).
// Cycle-429 GpuSkinningPolicy.h (PR #73 GPU variants, bone
// caps, palette strides) and cycle-448 RiggedPickMeshPolicy.h
// are credited and NOT re-mirrored. This header is the
// CONTRACT the WinUI renderer must consume when it lands, in
// Windows parameters (single Filament/Vulkan path, desktop
// multi-window; no GLES twin — the parity rule becomes: one
// coordinator, poser + jelly guards present from day one).
// UNVERIFIED-ON-WINDOWS: no MSVC compile here.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::pose_rigged_unify {

struct Quat {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float w = 1.0f;
    bool operator==(const Quat& o) const {
        return x == o.x && y == o.y && z == o.z && w == o.w;
    }
    bool operator!=(const Quat& o) const { return !(*this == o); }
};

using PoserOverrides = std::map<std::string, Quat>;

// --- Poser overrides (SharedAvatarPoseCoordinator) ---------
// Change-detecting setter: on change, replace and mark every
// tracked avatar state overridesDirty; identical map is a
// no-op (dirty flags untouched). Returns whether it changed.
inline bool setSelfPoserOverrides(PoserOverrides& field,
                                  const PoserOverrides& value,
                                  std::vector<bool>& overridesDirty) {
    if (field == value) return false;
    field = value;
    for (std::size_t i = 0; i < overridesDirty.size(); ++i)
        overridesDirty[i] = true;
    return true;
}

// poserOverrides passed to computePose: self only.
inline PoserOverrides poserOverridesFor(bool isSelf,
                                        const PoserOverrides& self) {
    return isSelf ? self : PoserOverrides{};
}

// Renderer avatarPoseState setter: forward only on change.
// (value identity stands in for AvatarPoseState equality;
// the forwarded payload is AvatarPoser.toQuaternionMap(value),
// computed by the caller only when this returns true.)
template <typename T>
inline bool shouldForwardPoseState(const T& field, const T& value) {
    return field != value;
}

// --- Indexed Animesh filter --------------------------------
enum class SculptKind { None,
                        Mesh,
                        Other };

// updatePoses(scene): seen + process only for MESH sculpt.
inline bool trackAnimeshObject(SculptKind kind) {
    return kind == SculptKind::Mesh;
}

// --- resolveRiggedPose -------------------------------------
enum class PoseSource { TrackedAnimesh,
                        TrackedAvatar,
                        Fallback };

struct ResolvedPose {
    PoseSource source;
    float fallbackScaleZ; // meaningful only for Fallback
};

inline ResolvedPose resolveRiggedPose(bool isAnimesh,
                                      bool hasOwner,
                                      bool hasTrackedPose,
                                      float fallbackScaleZ) {
    if (isAnimesh && hasOwner) {
        if (hasTrackedPose) return {PoseSource::TrackedAnimesh, 0.0f};
        return {PoseSource::Fallback,
                std::clamp(fallbackScaleZ, 0.5f, 3.0f)};
    }
    if (hasOwner && hasTrackedPose)
        return {PoseSource::TrackedAvatar, 0.0f};
    return {PoseSource::Fallback, fallbackScaleZ};
}

// --- Unified reskin decision -------------------------------
enum class ReskinAction {
    SkipNoSkin,
    SkipNoState,
    SkipJellyDoll, // avatar attachments only
    SkipRevisionCurrent,
    UploadBonePalette, // GPU path (Filament)
    CpuReskin,
    SkipFaceCountMismatch,
    UpdateAndInvalidate, // GLES path
};

struct ReskinInputs {
    bool hasSkin = true;
    bool isAnimesh = false;
    bool hasState = true;
    bool jellyDolled = false;
    std::int64_t appliedPoseRevision = -1;
    std::int64_t poseRevision = 0;
    bool isGpuSkinned = false;
    std::size_t decodedFaceCount = 0;
    std::size_t drawnFaceCount = 0;
};

// Filament AvatarRenderer.reskinRiggedIfNeeded guard order.
inline ReskinAction reskinRiggedDecision(const ReskinInputs& in) {
    if (!in.hasSkin) return ReskinAction::SkipNoSkin;
    if (!in.hasState) return ReskinAction::SkipNoState;
    if (!in.isAnimesh && in.jellyDolled)
        return ReskinAction::SkipJellyDoll;
    if (in.appliedPoseRevision == in.poseRevision)
        return ReskinAction::SkipRevisionCurrent;
    if (in.isGpuSkinned) return ReskinAction::UploadBonePalette;
    if (in.decodedFaceCount != in.drawnFaceCount)
        return ReskinAction::SkipFaceCountMismatch;
    return ReskinAction::CpuReskin;
}

// GLES stepDynamicGeometry helper: no GPU/face-count branch;
// an actual update also invalidates the draw cache.
inline ReskinAction reskinRiggedDecisionGles(const ReskinInputs& in) {
    if (!in.hasSkin) return ReskinAction::SkipNoSkin;
    if (!in.hasState) return ReskinAction::SkipNoState;
    if (!in.isAnimesh && in.jellyDolled)
        return ReskinAction::SkipJellyDoll;
    if (in.appliedPoseRevision == in.poseRevision)
        return ReskinAction::SkipRevisionCurrent;
    return ReskinAction::UpdateAndInvalidate;
}

// --- Distance gate (reskinRiggedIfWithinDistance) ----------
inline bool withinReskinDistance(float dx, float dy, float dz,
                                 bool isGpuSkinned, float maxSkinD2,
                                 float maxGpuSkinD2) {
    const float limitD2 = isGpuSkinned ? maxGpuSkinD2 : maxSkinD2;
    return dx * dx + dy * dy + dz * dz <= limitD2;
}

// --- buildRiggedOrStaticMeshDrawn setup decisions ----------
struct RiggedSetupInputs {
    bool hasOwnerAvatar = false;
    bool ownerIsSelf = false;
    bool progressiveStreaming = false;
    float dist = 0.0f;
    float avatarSkinDistance = 0.0f; // AVATAR_SKIN_DISTANCE, core-injected
    bool decodedPresent = true;
    bool hasSkin = false;
    bool anyFaceRigged = false;
    bool useGpu = false;
    std::size_t jointCount = 0;
    bool isSelfAttachment = false;
    bool hasAttachmentPoint = false;
    std::int64_t animeshPoseRevision = -1;
    std::optional<std::int64_t> avatarPoseRevision;
};

enum class RiggedSetupKind { MissingAsset,
                             Rigged,
                             StaticMesh };

struct RiggedSetup {
    RiggedSetupKind kind;
    bool isAnimesh;
    bool prioritizeRequest;
    bool nonBlockingPeek;
    std::size_t boneCount;   // GPU rigged only, else 0
    bool isRiggedAttachment; // !isAnimesh (rigged only)
    bool isBodyAttachment;   // !isAnimesh (rigged only)
    bool isSelfAttachment;   // forced false for Animesh
    bool hasAttachmentPoint; // forced false for Animesh
    std::int64_t appliedPoseRevision;
};

inline RiggedSetup planRiggedOrStaticSetup(
    const RiggedSetupInputs& in) {
    const bool isAnimesh = !in.hasOwnerAvatar;
    RiggedSetup s{};
    s.isAnimesh = isAnimesh;
    s.prioritizeRequest = in.progressiveStreaming &&
                          (in.ownerIsSelf ||
                           in.dist < in.avatarSkinDistance);
    s.nonBlockingPeek = in.progressiveStreaming;
    s.boneCount = 0;
    s.isRiggedAttachment = false;
    s.isBodyAttachment = false;
    s.isSelfAttachment = false;
    s.hasAttachmentPoint = false;
    s.appliedPoseRevision = -1;
    if (!in.decodedPresent) {
        s.kind = RiggedSetupKind::MissingAsset;
        return s;
    }
    const bool isRigged = in.hasSkin && in.anyFaceRigged;
    if (!isRigged) {
        s.kind = RiggedSetupKind::StaticMesh;
        s.isSelfAttachment = in.isSelfAttachment;
        s.hasAttachmentPoint = in.hasAttachmentPoint;
        return s;
    }
    s.kind = RiggedSetupKind::Rigged;
    s.boneCount = in.useGpu ? in.jointCount : 0;
    s.isRiggedAttachment = !isAnimesh;
    s.isBodyAttachment = !isAnimesh;
    s.isSelfAttachment = isAnimesh ? false : in.isSelfAttachment;
    s.hasAttachmentPoint = isAnimesh ? false : in.hasAttachmentPoint;
    s.appliedPoseRevision =
        isAnimesh ? in.animeshPoseRevision
                  : in.avatarPoseRevision.value_or(-1);
    return s;
}

// --- flattenBonePalette scratch reuse (uploadBonePalette) --
// Reuse scratch when size >= boneCount*16 floats, else a
// fresh boneCount*16 allocation; bone buffer likewise at
// boneCount*64 bytes. Returns the size to use.
inline std::size_t boneScratchSize(std::size_t existing,
                                   std::size_t boneCount) {
    return existing >= boneCount * 16 ? existing : boneCount * 16;
}
inline std::size_t boneBufferCapacity(std::size_t existing,
                                      std::size_t boneCount) {
    return existing >= boneCount * 64 ? existing : boneCount * 64;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult poseRiggedUnifySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool cond) {
        ++r.checks;
        if (!cond) ++r.failures;
    };

    // Poser setter: change dirties all, same map does not.
    PoserOverrides field;
    std::vector<bool> dirty{false, false, true};
    const PoserOverrides head{{"mHead", Quat{0.0f, 0.5f, 0.0f, 0.5f}}};
    check(setSelfPoserOverrides(field, head, dirty));
    check(field == head);
    check(dirty[0] && dirty[1] && dirty[2]);
    dirty = {false, false, false};
    check(!setSelfPoserOverrides(field, head, dirty));
    check(!dirty[0] && !dirty[1] && !dirty[2]);
    check(setSelfPoserOverrides(field, PoserOverrides{}, dirty));
    check(field.empty() && dirty[0]);
    // Self-only propagation.
    check(poserOverridesFor(true, head) == head);
    check(poserOverridesFor(false, head).empty());
    // avatarPoseState forwarding is change-only.
    check(shouldForwardPoseState(1, 2));
    check(!shouldForwardPoseState(2, 2));

    // Indexed Animesh: MESH only.
    check(trackAnimeshObject(SculptKind::Mesh));
    check(!trackAnimeshObject(SculptKind::None));
    check(!trackAnimeshObject(SculptKind::Other));

    // resolveRiggedPose incl. animesh clamp 0.5..3.
    check(resolveRiggedPose(true, true, true, 9.0f).source ==
          PoseSource::TrackedAnimesh);
    check(resolveRiggedPose(true, true, false, 9.0f).fallbackScaleZ ==
          3.0f);
    check(resolveRiggedPose(true, true, false, 0.1f).fallbackScaleZ ==
          0.5f);
    check(resolveRiggedPose(true, true, false, 1.8f).fallbackScaleZ ==
          1.8f);
    check(resolveRiggedPose(false, true, true, 9.0f).source ==
          PoseSource::TrackedAvatar);
    check(resolveRiggedPose(false, true, false, 9.0f).fallbackScaleZ ==
          9.0f);
    check(resolveRiggedPose(false, false, false, 9.0f).source ==
          PoseSource::Fallback);
    check(resolveRiggedPose(true, false, false, 9.0f).fallbackScaleZ ==
          9.0f);

    // Reskin guard order (Filament).
    ReskinInputs in;
    in.decodedFaceCount = 2;
    in.drawnFaceCount = 2;
    check(reskinRiggedDecision(in) == ReskinAction::CpuReskin);
    in.hasSkin = false;
    check(reskinRiggedDecision(in) == ReskinAction::SkipNoSkin);
    in.hasSkin = true;
    in.hasState = false;
    check(reskinRiggedDecision(in) == ReskinAction::SkipNoState);
    in.hasState = true;
    in.jellyDolled = true;
    check(reskinRiggedDecision(in) == ReskinAction::SkipJellyDoll);
    in.isAnimesh = true; // Animesh never jelly-skipped
    check(reskinRiggedDecision(in) == ReskinAction::CpuReskin);
    in.isAnimesh = false;
    in.jellyDolled = false;
    in.appliedPoseRevision = in.poseRevision;
    check(reskinRiggedDecision(in) ==
          ReskinAction::SkipRevisionCurrent);
    in.appliedPoseRevision = -1;
    in.isGpuSkinned = true;
    in.drawnFaceCount = 3; // GPU path precedes face-count check
    check(reskinRiggedDecision(in) ==
          ReskinAction::UploadBonePalette);
    in.isGpuSkinned = false;
    check(reskinRiggedDecision(in) ==
          ReskinAction::SkipFaceCountMismatch);
    // Jelly guard precedes revision check.
    in.jellyDolled = true;
    in.appliedPoseRevision = in.poseRevision;
    check(reskinRiggedDecision(in) == ReskinAction::SkipJellyDoll);

    // GLES variant: update + invalidate, same early guards.
    ReskinInputs g;
    check(reskinRiggedDecisionGles(g) ==
          ReskinAction::UpdateAndInvalidate);
    g.jellyDolled = true;
    check(reskinRiggedDecisionGles(g) ==
          ReskinAction::SkipJellyDoll);
    g.isAnimesh = true;
    check(reskinRiggedDecisionGles(g) ==
          ReskinAction::UpdateAndInvalidate);
    g.appliedPoseRevision = g.poseRevision;
    check(reskinRiggedDecisionGles(g) ==
          ReskinAction::SkipRevisionCurrent);

    // Distance gate: GPU limit vs CPU limit, <= inclusive.
    check(withinReskinDistance(3.0f, 4.0f, 0.0f, false, 25.0f, 9.0f));
    check(!withinReskinDistance(3.0f, 4.0f, 0.0f, true, 25.0f, 9.0f));
    check(withinReskinDistance(0.0f, 0.0f, 0.0f, true, 0.0f, 0.0f));

    // Setup: attachment rigged GPU.
    RiggedSetupInputs s;
    s.hasOwnerAvatar = true;
    s.progressiveStreaming = true;
    s.dist = 100.0f;
    s.avatarSkinDistance = 10.0f;
    s.hasSkin = true;
    s.anyFaceRigged = true;
    s.useGpu = true;
    s.jointCount = 24;
    s.isSelfAttachment = true;
    s.hasAttachmentPoint = true;
    s.avatarPoseRevision = 7;
    RiggedSetup p = planRiggedOrStaticSetup(s);
    check(p.kind == RiggedSetupKind::Rigged && !p.isAnimesh);
    check(!p.prioritizeRequest && p.nonBlockingPeek);
    check(p.boneCount == 24 && p.isRiggedAttachment &&
          p.isBodyAttachment);
    check(p.isSelfAttachment && p.hasAttachmentPoint);
    check(p.appliedPoseRevision == 7);
    s.ownerIsSelf = true;
    check(planRiggedOrStaticSetup(s).prioritizeRequest);
    s.ownerIsSelf = false;
    s.dist = 5.0f;
    check(planRiggedOrStaticSetup(s).prioritizeRequest);
    s.progressiveStreaming = false;
    p = planRiggedOrStaticSetup(s);
    check(!p.prioritizeRequest && !p.nonBlockingPeek);
    // Setup: Animesh CPU rigged forces attachment fields off.
    s.hasOwnerAvatar = false;
    s.useGpu = false;
    s.animeshPoseRevision = 3;
    p = planRiggedOrStaticSetup(s);
    check(p.isAnimesh && p.boneCount == 0);
    check(!p.isRiggedAttachment && !p.isBodyAttachment);
    check(!p.isSelfAttachment && !p.hasAttachmentPoint);
    check(p.appliedPoseRevision == 3);
    // Missing asset + static fallback (no skin / no rigged face).
    s.decodedPresent = false;
    check(planRiggedOrStaticSetup(s).kind ==
          RiggedSetupKind::MissingAsset);
    s.decodedPresent = true;
    s.anyFaceRigged = false;
    check(planRiggedOrStaticSetup(s).kind ==
          RiggedSetupKind::StaticMesh);
    s.anyFaceRigged = true;
    s.hasSkin = false;
    check(planRiggedOrStaticSetup(s).kind ==
          RiggedSetupKind::StaticMesh);
    // Avatar revision absent -> -1.
    s.hasOwnerAvatar = true;
    s.hasSkin = true;
    s.avatarPoseRevision.reset();
    check(planRiggedOrStaticSetup(s).appliedPoseRevision == -1);

    // Bone scratch / buffer reuse thresholds.
    check(boneScratchSize(0, 4) == 64);
    check(boneScratchSize(64, 4) == 64);
    check(boneScratchSize(128, 4) == 128);
    check(boneBufferCapacity(0, 4) == 256);
    check(boneBufferCapacity(256, 4) == 256);
    check(boneBufferCapacity(512, 4) == 512);
    return r;
}

} // namespace linkpoint::pose_rigged_unify
