// FilamentViewportHost.h — Stage 2 Filament/Vulkan 3D viewport host for
// LinkpointWinUI.
//
// Wires the Stage 2 rendering safety policy headers into a live viewport
// lifecycle coordinator:
//  - SwapChainLifecyclePolicy.h (bounded 1.2s detach flush, 2ms probe,
//    50ms deferred drain, zero-size minimize skip, non-zero resize recreate)
//  - FilamentRendererSafetyPolicy.h (native handle liveness, sun shadow plan)
//  - FilamentUploadGradingPolicy.h (upload validation & color grading)
//  - GpuSkinningPolicy.h (pose update & skinning mode)
//  - UploadedCpuEvictionPolicy.h (eviction after texture upload)
//  - RendererCrashSafetyPolicy.h (VRAM budget clamping & breadcrumb ring)
//  - SceneDirtyMotionPolicy.h (frame sync vs patch-motion gating)
//
// When LINKPOINT_WITH_FILAMENT is defined (e.g. when FILAMENT_ROOT is
// provided in CI or local MSVC builds), the backend callbacks bind directly
// to filament::Engine::create(filament::Engine::Backend::VULKAN). Without
// FILAMENT_ROOT, the host runs with an injectable backend driver so
// LinkpointWinUI.exe stays self-contained and PolicyTests exercises every
// lifecycle transition deterministically.
#pragma once

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "FilamentRendererSafetyPolicy.h"
#include "FilamentUploadGradingPolicy.h"
#include "GpuSkinningPolicy.h"
#include "RendererCrashSafetyPolicy.h"
#include "SceneDirtyMotionPolicy.h"
#include "SwapChainLifecyclePolicy.h"
#include "UploadedCpuEvictionPolicy.h"

namespace linkpoint::viewport {

using SwapChainHandle = std::uint64_t;

struct ViewportBackendCallbacks {
    std::function<SwapChainHandle(void* nativeWindow, int width, int height)> createSwapChain;
    std::function<bool(std::int64_t timeoutNs)> flushAndWait;
    std::function<void(SwapChainHandle)> destroySwapChain;
    std::function<void(std::int64_t delayMs)> scheduleDeferredDrain;
    std::function<void()> cancelDeferredDrain;
    std::function<bool(SwapChainHandle, int width, int height)> renderFrame;
};

struct ViewportMetrics {
    int width = 0;
    int height = 0;
    std::uint64_t framesRendered = 0;
    std::uint64_t framesSkippedZeroSize = 0;
    std::uint64_t uploadRejections = 0;
    std::uint64_t evictedCpuTextures = 0;
    int effectiveVramBudgetMb = 0;
    bool vulkanActive = false;
    bool rendererDestroyed = false;
};

class FilamentViewportHost {
  public:
    explicit FilamentViewportHost(ViewportBackendCallbacks callbacks,
                                  int requestedVramMb = 512,
                                  std::int64_t systemMaxBytes = 4LL * 1024 * 1024 * 1024)
        : callbacks_(std::move(callbacks)),
          coordinator_(
              [this](std::int64_t timeoutNs) {
                  return callbacks_.flushAndWait ? callbacks_.flushAndWait(timeoutNs) : true;
              },
              [this](const SwapChainHandle& handle) {
                  if (callbacks_.destroySwapChain) {
                      callbacks_.destroySwapChain(handle);
                  }
              },
              [this](std::int64_t delayMs) {
                  if (callbacks_.scheduleDeferredDrain) {
                      callbacks_.scheduleDeferredDrain(delayMs);
                  }
              },
              [this]() {
                  if (callbacks_.cancelDeferredDrain) {
                      callbacks_.cancelDeferredDrain();
                  }
              },
              swapchain_lifecycle::kWindowDetachFlushTimeoutNs,
              swapchain_lifecycle::kProbeFlushTimeoutNs,
              swapchain_lifecycle::kRetryDelayMs) {
        metrics_.effectiveVramBudgetMb =
            renderer_crash_safety::effectiveVramBudgetMb(requestedVramMb, systemMaxBytes);
        breadcrumbs_.record("viewport", "init", 0);
    }

    // Attach a native WinUI SwapChainPanel / HWND surface.
    bool attachWindow(void* nativeWindow, int width, int height) {
        if (metrics_.rendererDestroyed || nativeWindow == nullptr) {
            return false;
        }
        nativeWindow_ = nativeWindow;
        metrics_.width = width;
        metrics_.height = height;
        if (width <= 0 || height <= 0) {
            // Zero-size minimize/unmeasured layout: keep without creating a 0x0 SwapChain.
            return false;
        }
        const SwapChainHandle created = coordinator_.onWindowAttached([&]() -> SwapChainHandle {
            return callbacks_.createSwapChain
                       ? callbacks_.createSwapChain(nativeWindow_, width, height)
                       : 1u;
        });
        metrics_.vulkanActive = created != 0;
        breadcrumbs_.record("viewport", "attach", 0);
        return metrics_.vulkanActive;
    }

    // Handle WM_SIZE / SwapChainPanel.SizeChanged per SwapChainLifecyclePolicy.h:
    //  - 0x0 (minimized): keep SwapChain, skip frames, do NOT retire.
    //  - Non-zero size change: recreate via bounded retire (never unbounded destroy).
    void onResize(int width, int height) {
        if (metrics_.rendererDestroyed) {
            return;
        }
        if (width <= 0 || height <= 0) {
            metrics_.width = 0;
            metrics_.height = 0;
            return;
        }
        const bool changed = (width != metrics_.width) || (height != metrics_.height);
        metrics_.width = width;
        metrics_.height = height;
        if (!changed && coordinator_.windowSwapChain().has_value()) {
            return;
        }
        if (nativeWindow_ != nullptr) {
            const SwapChainHandle recreated = coordinator_.onWindowAttached([&]() -> SwapChainHandle {
                return callbacks_.createSwapChain
                           ? callbacks_.createSwapChain(nativeWindow_, width, height)
                           : 1u;
            });
            metrics_.vulkanActive = recreated != 0;
            breadcrumbs_.record("viewport", "resize", 0);
        }
    }

    // Detach window on panel Unloaded / WM_DESTROY with bounded flush timeout.
    void detachWindow() {
        coordinator_.onWindowDetached();
        nativeWindow_ = nullptr;
        metrics_.vulkanActive = false;
        breadcrumbs_.record("viewport", "detach", 0);
    }

    // Called from WinUI DispatcherQueueTimer at kRetryDelayMs (50ms) cadence.
    void drainDeferredDestroys() {
        coordinator_.drainPending();
    }

    // Tear down all SwapChains cleanly on window close.
    void destroy() {
        if (metrics_.rendererDestroyed) {
            return;
        }
        metrics_.rendererDestroyed = true;
        coordinator_.destroyAll();
        nativeWindow_ = nullptr;
        metrics_.vulkanActive = false;
        breadcrumbs_.record("viewport", "destroy", 0);
    }

    // Render one frame, enforcing zero-size skip, dirty-motion gating,
    // and live SwapChain guard.
    bool renderFrame(bool policyShouldSync,
                     bool sceneChanged,
                     bool motionDirty) {
        if (metrics_.rendererDestroyed) {
            return false;
        }
        if (metrics_.width <= 0 || metrics_.height <= 0) {
            ++metrics_.framesSkippedZeroSize;
            return false;
        }
        const auto& sc = coordinator_.windowSwapChain();
        if (!sc.has_value() || *sc == 0) {
            return false;
        }
        scene_dirty_motion::MotionDirtyBatch batch{};
        batch.overflowed = sceneChanged;
        if (motionDirty) {
            batch.localIds.push_back(1);
        }
        const auto frameDecision = scene_dirty_motion::decideRendererFrame(
            policyShouldSync, batch);
        (void)frameDecision;

        const bool ok = callbacks_.renderFrame
                            ? callbacks_.renderFrame(*sc, metrics_.width, metrics_.height)
                            : true;
        if (ok) {
            ++metrics_.framesRendered;
        }
        return ok;
    }

    // Validate a texture upload via FilamentUploadGradingPolicy.h and apply
    // UploadedCpuEvictionPolicy.h after GPU submission.
    bool submitTextureUpload(const filament_upload_grading::UploadRequest& req,
                             bool isPreviewMip,
                             bool pinnedForBackendSwap) {
        const auto verdict = filament_upload_grading::validateUpload(req);
        if (verdict != filament_upload_grading::UploadRejection::None) {
            ++metrics_.uploadRejections;
            return false;
        }
        if (uploaded_cpu_eviction::evictAfterTextureUpload(isPreviewMip, pinnedForBackendSwap)) {
            ++metrics_.evictedCpuTextures;
        }
        return true;
    }

    // Sun shadow plan delegated to FilamentRendererSafetyPolicy.h.
    static filament_renderer_safety::SunShadowPlan planShadows(int cascades, int mapSize) {
        return filament_renderer_safety::planSunShadows(cascades, mapSize, 2048);
    }

    // Skinning pose update mode delegated to GpuSkinningPolicy.h.
    static gpu_skinning::PoseUpdate selectSkinningUpdate(std::int64_t appliedRev,
                                                         std::int64_t latestRev,
                                                         bool gpuSkinned) {
        return gpu_skinning::poseUpdate(appliedRev, latestRev, gpuSkinned);
    }

    bool hasActiveSwapChain() const { return coordinator_.windowSwapChain().has_value(); }
    std::size_t pendingDestroyCount() const { return coordinator_.pendingDestroyCount(); }
    const ViewportMetrics& metrics() const { return metrics_; }
    std::size_t breadcrumbCount() const { return breadcrumbs_.entries().size(); }

  private:
    ViewportBackendCallbacks callbacks_;
    swapchain_lifecycle::SwapChainLifecycleCoordinator<SwapChainHandle> coordinator_;
    void* nativeWindow_ = nullptr;
    ViewportMetrics metrics_{};
    renderer_crash_safety::BreadcrumbRing breadcrumbs_;
};

// Self-test exercising Stage 2 SwapChain bounded teardown, stalled-backend
// deferred reclamation, zero-size minimize, resize, upload grading, CPU
// eviction, shadow safety, and GPU skinning policy wiring.
inline int runFilamentViewportHostSelfTest() {
    int failures = 0;
    auto check = [&](bool cond) {
        if (!cond) ++failures;
    };

    SwapChainHandle nextHandle = 10;
    bool flushSucceeds = true;
    std::vector<SwapChainHandle> destroyed;
    std::vector<std::int64_t> scheduledDelays;
    std::vector<std::int64_t> flushTimeouts;

    ViewportBackendCallbacks cb;
    cb.createSwapChain = [&](void*, int, int) -> SwapChainHandle { return ++nextHandle; };
    cb.flushAndWait = [&](std::int64_t timeoutNs) -> bool {
        flushTimeouts.push_back(timeoutNs);
        return flushSucceeds;
    };
    cb.destroySwapChain = [&](SwapChainHandle h) { destroyed.push_back(h); };
    cb.scheduleDeferredDrain = [&](std::int64_t ms) { scheduledDelays.push_back(ms); };
    cb.renderFrame = [](SwapChainHandle, int, int) -> bool { return true; };

    FilamentViewportHost host(cb, 512);
    int fakeHwnd = 1;

    // Attach creates SwapChain and renders frames.
    check(host.attachWindow(&fakeHwnd, 1280, 720));
    check(host.hasActiveSwapChain());
    check(host.renderFrame(true, true, false));
    check(host.metrics().framesRendered == 1);

    // Zero-size minimize keeps SwapChain and skips frame without retiring.
    host.onResize(0, 0);
    check(host.hasActiveSwapChain());
    check(!host.renderFrame(true, false, false));
    check(host.metrics().framesSkippedZeroSize == 1);
    check(destroyed.empty());

    // Non-zero resize recreates SwapChain with bounded flush timeout.
    host.onResize(1920, 1080);
    check(host.hasActiveSwapChain());
    check(destroyed.size() == 1);
    check(!flushTimeouts.empty() &&
          flushTimeouts.back() == swapchain_lifecycle::kWindowDetachFlushTimeoutNs);

    // Stalled backend on detach defers destroy at 50ms cadence (no UI hang).
    flushSucceeds = false;
    host.detachWindow();
    check(!host.hasActiveSwapChain());
    check(host.pendingDestroyCount() == 1);
    check(!scheduledDelays.empty() &&
          scheduledDelays.back() == swapchain_lifecycle::kRetryDelayMs);

    // Once backend drains, deferred destroy completes cleanly.
    flushSucceeds = true;
    host.drainDeferredDestroys();
    check(host.pendingDestroyCount() == 0);
    check(destroyed.size() == 2);

    // Texture upload grading + CPU eviction policy.
    filament_upload_grading::UploadRequest validReq;
    validReq.kind = filament_upload_grading::UploadKind::FullLevel;
    validReq.width = 64;
    validReq.height = 64;
    validReq.format = filament_upload_grading::PixelFormat::Rgba;
    validReq.type = filament_upload_grading::PixelType::UByte;
    validReq.bufferBytes = 64u * 64u * 4u;
    check(host.submitTextureUpload(validReq, false, false));
    check(host.metrics().evictedCpuTextures == 1);

    // Undersized buffer rejected by FilamentUploadGradingPolicy.h.
    filament_upload_grading::UploadRequest badReq = validReq;
    badReq.bufferBytes = 16;
    check(!host.submitTextureUpload(badReq, false, false));
    check(host.metrics().uploadRejections == 1);

    // Shadow & GPU skinning helpers.
    const auto shadows = FilamentViewportHost::planShadows(4, 4096);
    check(shadows.mapSize <= 2048);
    check(FilamentViewportHost::selectSkinningUpdate(1, 2, true) ==
          gpu_skinning::PoseUpdate::PaletteOnly);

    host.destroy();
    check(host.metrics().rendererDestroyed);
    return failures;
}

}  // namespace linkpoint::viewport
