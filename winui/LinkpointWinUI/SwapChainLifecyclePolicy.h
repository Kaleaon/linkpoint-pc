// SwapChainLifecyclePolicy.h -- Windows mirror of Android PR #81
// merge 9737634631e44c7aa0b0292ea4123ee982c18e0c (parents
// ea44e024 + f60f3415): "fix(world): prevent ANR in
// WorldRenderer.surfaceDestroyed via bounded SwapChain teardown
// and beginFrame gating" (issue #36), mirror cycle 437.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no UI.
// The WinUI shell has no live Filament world-renderer surface yet,
// so this pins the contract that surface must implement; no live
// wiring is claimed.
//
// Windows translation (never a copy of the Android mechanics):
// Android's SurfaceHolder surfaceCreated/surfaceDestroyed pair
// maps to the WinUI render host attaching/detaching its native
// window (HWND-backed SwapChainPanel / CoreWindow): attach creates
// the window SwapChain, detach (window close, panel unload, host
// teardown) retires it. The Android failure was destroySwapChain's
// internal UNBOUNDED flushAndWait() blocking the main thread past
// the 5 s input-ANR threshold when the Filament backend thread
// stalled; the Windows analogue is the same unbounded flush
// blocking the UI thread inside a WM_DESTROY / unload handler
// until Windows ghosts the window as "not responding". The fix
// travels unchanged in shape: probe Engine::flushAndWait(timeout)
// first, destroy synchronously only when the backend drained
// inside the budget, otherwise clear the active SwapChain
// immediately (no later frame can target it) and defer the actual
// destroy to a bounded retry loop -- a DispatcherQueue timer at
// the same 50 ms cadence Android's main Handler used -- until a
// short probe confirms the drain. Filament retains the native
// window reference until destroySwapChain runs, so deferral is
// safe against use-after-free on both platforms.
//
// Desktop-only parameters Android does not have:
// - Minimize / zero-size resize: Windows reports a 0x0 client area
//   on minimize instead of destroying the surface. The SwapChain
//   is KEPT, frames are skipped while zero-sized, and no retire
//   is queued; restore resumes on the same SwapChain.
// - Non-zero resize: a Filament SwapChain has no resize verb, so
//   a size change recreates it through the same bounded retire
//   path as detach (never an unbounded destroy inside WM_SIZE).
// - Device-lost (VK_ERROR_DEVICE_LOST on the Vulkan backend) has
//   no Android counterpart in PR #81 and no behaviour is invented
//   here: the wiring must route it through this coordinator's
//   bounded retire / destroyAll paths, never a direct unbounded
//   destroySwapChain on the UI thread. Pinned as catch-up.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <cstdint>
#include <deque>
#include <functional>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::swapchain_lifecycle {

// Bounded flush budget during window detach: generous enough for
// normal/heavy frames to finish synchronously while staying well
// below the OS hang threshold (Android: half the 5.0 s input ANR
// limit; the same ceiling keeps a Windows UI thread responsive).
inline constexpr std::int64_t kWindowDetachFlushTimeoutNs = 1'200'000'000LL;
inline constexpr std::int64_t kDetachFlushCeilingNs = 2'500'000'000LL;
// Short probe timeout for retiring the headless SwapChain or
// draining the deferred queue.
inline constexpr std::int64_t kProbeFlushTimeoutNs = 2'000'000LL;
// Retry cadence for the deferred-drain timer while waiting for a
// stalled backend thread to drain.
inline constexpr std::int64_t kRetryDelayMs = 50;

// Coordinates Filament SwapChain creation, bounded-flush teardown
// and deferred reclamation. T is the shell's SwapChain handle
// type (filament::SwapChain* once wired). All methods must be
// called on the Filament engine thread (the UI thread).
template <typename T>
class SwapChainLifecycleCoordinator {
  public:
    using FlushAndWait = std::function<bool(std::int64_t timeoutNs)>;
    using DestroySwapChain = std::function<void(const T&)>;
    using ScheduleDeferredDrain = std::function<void(std::int64_t delayMs)>;
    using CancelDeferredDrain = std::function<void()>;

    SwapChainLifecycleCoordinator(
        FlushAndWait flushAndWait, DestroySwapChain destroySwapChain,
        ScheduleDeferredDrain scheduleDeferredDrain = {},
        CancelDeferredDrain cancelDeferredDrain = {},
        std::int64_t windowDetachFlushTimeoutNs = kWindowDetachFlushTimeoutNs,
        std::int64_t probeFlushTimeoutNs = kProbeFlushTimeoutNs,
        std::int64_t retryDelayMs = kRetryDelayMs)
        : flushAndWait_(std::move(flushAndWait)),
          destroySwapChain_(std::move(destroySwapChain)),
          scheduleDeferredDrain_(std::move(scheduleDeferredDrain)),
          cancelDeferredDrain_(std::move(cancelDeferredDrain)),
          windowDetachFlushTimeoutNs_(windowDetachFlushTimeoutNs),
          probeFlushTimeoutNs_(probeFlushTimeoutNs),
          retryDelayMs_(retryDelayMs) {}

    const std::optional<T>& windowSwapChain() const { return windowSwapChain_; }
    const std::optional<T>& headlessSwapChain() const { return headlessSwapChain_; }
    std::size_t pendingDestroyCount() const { return pendingDestroy_.size(); }
    bool hasPendingDestroy() const { return !pendingDestroy_.empty(); }

    // Window attach (Android surfaceCreated). Retires any active
    // headless (short probe) or stale window SwapChain (detach
    // budget) with bounded flush waits, opportunistically drains
    // pending destructions, then creates and stores the new
    // window SwapChain. Caller guards: skip entirely when the
    // renderer is destroyed or the native window handle is
    // invalid (see shouldAttachWindow).
    T onWindowAttached(const std::function<T()>& createWindowSwapChain) {
        retireHeadlessSwapChain();
        if (windowSwapChain_.has_value()) {
            T previous = *windowSwapChain_;
            windowSwapChain_.reset();
            retireSwapChain(previous, windowDetachFlushTimeoutNs_);
        }
        if (!pendingDestroy_.empty()) {
            drainPending(probeFlushTimeoutNs_);
        }
        T created = createWindowSwapChain();
        windowSwapChain_ = created;
        return created;
    }

    // Window detach (Android surfaceDestroyed). Clears the window
    // SwapChain immediately so no future frame can target it.
    // Returns true if destroyed synchronously (or none was
    // active), false if destruction was deferred because the
    // backend did not drain within the detach budget. Detach
    // never eagerly creates a headless SwapChain; background
    // warmup creates it lazily in the frame loop.
    bool onWindowDetached() {
        if (!windowSwapChain_.has_value()) return true;
        T current = *windowSwapChain_;
        windowSwapChain_.reset();
        return retireSwapChain(current, windowDetachFlushTimeoutNs_);
    }

    // Lazily ensures a 1x1 headless SwapChain for background
    // warmup when no window SwapChain is attached. Returns nullopt
    // (creator not called) if a window SwapChain is active; an
    // existing headless SwapChain is returned as-is; a failed
    // creation (nullopt from the creator) stores nothing.
    std::optional<T> ensureHeadlessSwapChain(
        const std::function<std::optional<T>()>& createHeadlessSwapChain) {
        if (windowSwapChain_.has_value()) return std::nullopt;
        if (headlessSwapChain_.has_value()) return headlessSwapChain_;
        headlessSwapChain_ = createHeadlessSwapChain();
        return headlessSwapChain_;
    }

    // Retires the headless SwapChain (if any) using the short
    // probe flush so toggling background warmup or returning to
    // the 3D surface never stalls the UI thread.
    bool retireHeadlessSwapChain() {
        if (!headlessSwapChain_.has_value()) return true;
        T current = *headlessSwapChain_;
        headlessSwapChain_.reset();
        return retireSwapChain(current, probeFlushTimeoutNs_);
    }

    // Attempts to reclaim deferred SwapChains in FIFO order.
    // Returns the number destroyed on this call. A failed probe
    // destroys nothing and re-arms the retry timer; success
    // destroys the whole queue and cancels the timer. An empty
    // queue is a no-op (no flush probe, no cancel).
    int drainPending(std::int64_t timeoutNs = kProbeFlushTimeoutNs) {
        drainScheduled_ = false;
        if (pendingDestroy_.empty()) return 0;
        if (!flushAndWait_(timeoutNs)) {
            scheduleDrainIfNeeded();
            return 0;
        }
        int destroyedCount = 0;
        while (!pendingDestroy_.empty()) {
            T stale = pendingDestroy_.front();
            pendingDestroy_.pop_front();
            destroySwapChain_(stale);
            ++destroyedCount;
        }
        if (cancelDeferredDrain_) cancelDeferredDrain_();
        return destroyedCount;
    }

    // Final teardown, called from the renderer's destroy() after
    // its own unbounded engine flushAndWait() (the one place an
    // unbounded wait is allowed: process/renderer shutdown, not a
    // window-message handler). Cancels the retry timer, then
    // destroys headless, window and pending SwapChains
    // synchronously, in that order, before engine destroy.
    void destroyAll() {
        if (cancelDeferredDrain_) cancelDeferredDrain_();
        drainScheduled_ = false;
        if (headlessSwapChain_.has_value()) destroySwapChain_(*headlessSwapChain_);
        headlessSwapChain_.reset();
        if (windowSwapChain_.has_value()) destroySwapChain_(*windowSwapChain_);
        windowSwapChain_.reset();
        while (!pendingDestroy_.empty()) {
            destroySwapChain_(pendingDestroy_.front());
            pendingDestroy_.pop_front();
        }
    }

  private:
    // Synchronous destroy only when nothing is already queued
    // (FIFO fairness: a newer SwapChain never jumps ahead of an
    // older deferred one) AND the bounded flush drained.
    bool retireSwapChain(const T& sc, std::int64_t flushTimeoutNs) {
        if (pendingDestroy_.empty() && flushAndWait_(flushTimeoutNs)) {
            destroySwapChain_(sc);
            return true;
        }
        pendingDestroy_.push_back(sc);
        scheduleDrainIfNeeded();
        return false;
    }

    void scheduleDrainIfNeeded() {
        if (!drainScheduled_ && !pendingDestroy_.empty()) {
            drainScheduled_ = true;
            if (scheduleDeferredDrain_) scheduleDeferredDrain_(retryDelayMs_);
        }
    }

    FlushAndWait flushAndWait_;
    DestroySwapChain destroySwapChain_;
    ScheduleDeferredDrain scheduleDeferredDrain_;
    CancelDeferredDrain cancelDeferredDrain_;
    std::int64_t windowDetachFlushTimeoutNs_;
    std::int64_t probeFlushTimeoutNs_;
    std::int64_t retryDelayMs_;
    std::optional<T> windowSwapChain_;
    std::optional<T> headlessSwapChain_;
    std::deque<T> pendingDestroy_;
    bool drainScheduled_ = false;
};

// Attach guard (Android surfaceCreated: !destroyed &&
// holder.surface.isValid). An invalid native window handle never
// reaches createSwapChain.
inline bool shouldAttachWindow(bool rendererDestroyed, bool nativeWindowValid) {
    return !rendererDestroyed && nativeWindowValid;
}

// Frame-loop entry guard (Android doFrame: !started || destroyed
// returns before reposting the frame callback).
inline bool shouldRunFrame(bool started, bool rendererDestroyed) {
    return started && !rendererDestroyed;
}

// The deferred-drain timer callback is a no-op once the renderer
// is destroyed (Android pendingSwapChainDrainRunnable). Scheduling
// itself dedupes in the shell: remove any pending callback before
// posting the delayed one, so at most one drain is ever queued.
inline bool shouldRunDeferredDrain(bool rendererDestroyed) {
    return !rendererDestroyed;
}

// Background-warmup gate (Android: backgroundWarmupEnabled &&
// !batterySaverEnabled; Windows: the same warmup opt-in and the
// OS power-saver state). When the gate closes while a headless
// SwapChain exists, the frame loop retires it (probe-bounded).
inline bool backgroundWarmupActive(bool warmupEnabled, bool powerSaverEnabled) {
    return warmupEnabled && !powerSaverEnabled;
}

// --- Windows resize / minimize parameters ---------------------------

enum class WindowResizeAction {
    KeepSwapChainSkipFrames, // zero-size (minimized): keep, skip
    RecreateSwapChain,       // non-zero size changed: bounded retire + create
    NoChange,                // same non-zero size: nothing to do
};

inline WindowResizeAction windowResizeAction(std::uint32_t oldWidth,
                                             std::uint32_t oldHeight,
                                             std::uint32_t newWidth,
                                             std::uint32_t newHeight) {
    if (newWidth == 0 || newHeight == 0) {
        return WindowResizeAction::KeepSwapChainSkipFrames;
    }
    if (newWidth == oldWidth && newHeight == oldHeight) {
        return WindowResizeAction::NoChange;
    }
    return WindowResizeAction::RecreateSwapChain;
}

// Frames render only into a non-zero client area with a live
// window SwapChain; a minimized window keeps its SwapChain but
// submits nothing.
inline bool shouldSubmitWindowFrame(bool hasWindowSwapChain, std::uint32_t width,
                                    std::uint32_t height) {
    return hasWindowSwapChain && width > 0 && height > 0;
}

// --- beginFrame gating ------------------------------------------------
// Android PR #81 moved update() INSIDE renderer.beginFrame(...)
// for both the windowed and headless paths, balanced by endFrame()
// in a finally, so no scene update or upload work is submitted
// when Filament reports GPU backpressure (beginFrame == false);
// that false is recorded as frame-health backpressure instead.
// The Windows frame loop pins the same shape: beginFrame false ->
// record backpressure, no update, no endFrame; beginFrame true ->
// update, then endFrame unconditionally (RAII scope below).

enum class FrameGateOutcome { Updated,
                              Backpressure,
                              NoSwapChain };

struct FrameGateResult {
    FrameGateOutcome outcome;
    bool recordBackpressure = false;
};

// Runs one gated frame. beginFrame/endFrame/update are the
// shell's Filament calls; hasSwapChain is false when neither a
// window nor a headless SwapChain is available this tick.
inline FrameGateResult runGatedFrame(bool hasSwapChain,
                                     const std::function<bool()>& beginFrame,
                                     const std::function<void()>& update,
                                     const std::function<void()>& endFrame) {
    if (!hasSwapChain) return {FrameGateOutcome::NoSwapChain, false};
    if (!beginFrame()) return {FrameGateOutcome::Backpressure, true};
    struct EndFrameScope {
        const std::function<void()>& end;
        ~EndFrameScope() { end(); }
    } scope{endFrame};
    update();
    return {FrameGateOutcome::Updated, false};
}

// Frame dt clamps (Android doFrame): windowed dt defaults to
// 0.016 s on the first frame and clamps to 0..0.1 s; headless
// warmup dt defaults to 0.05 s and clamps to 0..0.25 s. PR #81
// computes both only after beginFrame succeeds, so a
// backpressured frame does not consume the dt.
inline float windowFrameDtSeconds(std::int64_t lastFrameNs, std::int64_t frameNs) {
    if (lastFrameNs == 0) return 0.016f;
    float dt = static_cast<float>(frameNs - lastFrameNs) / 1e9f;
    if (dt < 0.0f) dt = 0.0f;
    if (dt > 0.1f) dt = 0.1f;
    return dt;
}

inline float headlessWarmupDtSeconds(std::int64_t lastWarmupNs, std::int64_t frameNs) {
    if (lastWarmupNs == 0) return 0.05f;
    float dt = static_cast<float>(frameNs - lastWarmupNs) / 1e9f;
    if (dt < 0.0f) dt = 0.0f;
    if (dt > 0.25f) dt = 0.25f;
    return dt;
}

// --- Self-test vectors (host-compiled; counts recorded in STATE) ------

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runSwapChainLifecyclePolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    using Coord = SwapChainLifecycleCoordinator<std::string>;

    // Constants: exact Android budgets, detach under the ceiling.
    check(kWindowDetachFlushTimeoutNs == 1'200'000'000LL);
    check(kWindowDetachFlushTimeoutNs > 0);
    check(kWindowDetachFlushTimeoutNs <= kDetachFlushCeilingNs);
    check(kDetachFlushCeilingNs == 2'500'000'000LL);
    check(kProbeFlushTimeoutNs == 2'000'000LL);
    check(kRetryDelayMs == 50);

    // Detach destroys synchronously when the flush drains in budget.
    {
        std::vector<std::string> destroyed;
        std::vector<std::int64_t> flushTimeouts;
        std::vector<std::int64_t> scheduled;
        Coord c(
            [&flushTimeouts](std::int64_t t) {
                flushTimeouts.push_back(t);
                return true;
            },
            [&destroyed](const std::string& sc) { destroyed.push_back(sc); },
            [&scheduled](std::int64_t d) { scheduled.push_back(d); });
        std::string sc = c.onWindowAttached([] { return std::string("win-1"); });
        check(c.windowSwapChain().has_value() && *c.windowSwapChain() == sc);
        check(c.onWindowDetached());
        check(!c.windowSwapChain().has_value());
        check(destroyed == std::vector<std::string>{"win-1"});
        check(flushTimeouts == std::vector<std::int64_t>{kWindowDetachFlushTimeoutNs});
        check(c.pendingDestroyCount() == 0);
        check(!c.hasPendingDestroy());
        check(scheduled.empty());
        // Detach with nothing active: true, no flush, no destroy.
        check(c.onWindowDetached());
        check(flushTimeouts.size() == 1);
        check(destroyed.size() == 1);
    }

    // Stalled backend: detach defers instead of blocking; the
    // active SwapChain clears immediately; retry timer armed once
    // per drain cycle; drain reclaims once the backend recovers.
    {
        bool drained = false;
        std::vector<std::string> destroyed;
        std::vector<std::int64_t> scheduled;
        int cancelCalls = 0;
        Coord c(
            [&drained](std::int64_t) { return drained; },
            [&destroyed](const std::string& sc) { destroyed.push_back(sc); },
            [&scheduled](std::int64_t d) { scheduled.push_back(d); },
            [&cancelCalls] { ++cancelCalls; });
        c.onWindowAttached([] { return std::string("win-stalled"); });
        check(!c.onWindowDetached());
        check(!c.windowSwapChain().has_value());
        check(destroyed.empty());
        check(c.pendingDestroyCount() == 1);
        check(c.hasPendingDestroy());
        check(scheduled == std::vector<std::int64_t>{kRetryDelayMs});
        check(c.drainPending() == 0);
        check(destroyed.empty());
        check(c.pendingDestroyCount() == 1);
        check(scheduled.size() == 2);
        check(scheduled[1] == kRetryDelayMs);
        drained = true;
        check(c.drainPending() == 1);
        check(destroyed == std::vector<std::string>{"win-stalled"});
        check(c.pendingDestroyCount() == 0);
        check(!c.hasPendingDestroy());
        check(cancelCalls == 1);
        // Empty drain: no-op, no extra cancel.
        check(c.drainPending() == 0);
        check(cancelCalls == 1);
    }

    // Rapid detach/attach while stalled: FIFO order, no leak, and
    // a queued older SwapChain blocks synchronous destroy of a
    // newer one even after the backend recovers (FIFO fairness).
    {
        bool drained = false;
        std::vector<std::string> destroyed;
        Coord c([&drained](std::int64_t) { return drained; },
                [&destroyed](const std::string& sc) { destroyed.push_back(sc); });
        c.onWindowAttached([] { return std::string("win-1"); });
        check(!c.onWindowDetached());
        check(c.pendingDestroyCount() == 1);
        std::string sc2 = c.onWindowAttached([] { return std::string("win-2"); });
        check(c.windowSwapChain().has_value() && *c.windowSwapChain() == sc2);
        check(c.pendingDestroyCount() == 1);
        drained = true;
        check(!c.onWindowDetached()); // win-1 still queued: no jump
        check(!c.windowSwapChain().has_value());
        check(c.pendingDestroyCount() == 2);
        check(destroyed.empty());
        check(c.drainPending() == 2);
        check(destroyed == (std::vector<std::string>{"win-1", "win-2"}));
        check(c.pendingDestroyCount() == 0);
    }

    // Duplicate attach without detach retires the previous window
    // SwapChain (bounded), then stores the new one.
    {
        std::vector<std::string> destroyed;
        std::vector<std::int64_t> flushTimeouts;
        Coord c(
            [&flushTimeouts](std::int64_t t) {
                flushTimeouts.push_back(t);
                return true;
            },
            [&destroyed](const std::string& sc) { destroyed.push_back(sc); });
        c.onWindowAttached([] { return std::string("win-1"); });
        std::string sc2 = c.onWindowAttached([] { return std::string("win-2"); });
        check(c.windowSwapChain().has_value() && *c.windowSwapChain() == sc2);
        check(destroyed == std::vector<std::string>{"win-1"});
        check(flushTimeouts == std::vector<std::int64_t>{kWindowDetachFlushTimeoutNs});
    }

    // Headless: never created while a window SwapChain is active
    // (creator not called), lazily created otherwise, returned
    // as-is on repeat, failed creation stores nothing, retire is
    // probe-bounded, and attach retires it before creating.
    {
        std::vector<std::string> destroyed;
        std::vector<std::int64_t> flushTimeouts;
        int createCalls = 0;
        Coord c(
            [&flushTimeouts](std::int64_t t) {
                flushTimeouts.push_back(t);
                return true;
            },
            [&destroyed](const std::string& sc) { destroyed.push_back(sc); });
        c.onWindowAttached([] { return std::string("win-1"); });
        auto blocked = c.ensureHeadlessSwapChain([&createCalls] {
            ++createCalls;
            return std::optional<std::string>("headless-nope");
        });
        check(!blocked.has_value());
        check(createCalls == 0);
        check(c.onWindowDetached());
        auto headless = c.ensureHeadlessSwapChain([&createCalls] {
            ++createCalls;
            return std::optional<std::string>("headless-1");
        });
        check(headless.has_value() && *headless == "headless-1");
        check(createCalls == 1);
        auto again = c.ensureHeadlessSwapChain([&createCalls] {
            ++createCalls;
            return std::optional<std::string>("headless-2");
        });
        check(again.has_value() && *again == "headless-1");
        check(createCalls == 1);
        check(c.retireHeadlessSwapChain());
        check(!c.headlessSwapChain().has_value());
        check(destroyed.back() == "headless-1");
        check(flushTimeouts.back() == kProbeFlushTimeoutNs);
        check(c.retireHeadlessSwapChain()); // none: true, no flush
        std::size_t flushCount = flushTimeouts.size();
        auto failed = c.ensureHeadlessSwapChain(
            [] { return std::optional<std::string>{}; });
        check(!failed.has_value());
        check(!c.headlessSwapChain().has_value());
        check(flushTimeouts.size() == flushCount);
        // Attach retires a live headless SwapChain first.
        c.ensureHeadlessSwapChain(
            [] { return std::optional<std::string>("headless-3"); });
        c.onWindowAttached([] { return std::string("win-2"); });
        check(!c.headlessSwapChain().has_value());
        check(destroyed.back() == "headless-3");
        check(flushTimeouts.back() == kProbeFlushTimeoutNs);
    }

    // destroyAll cancels the timer and destroys headless, window
    // and pending SwapChains synchronously, in that order.
    {
        int cancelCalls = 0;
        std::vector<std::string> destroyed;
        Coord c([](std::int64_t) { return false; },
                [&destroyed](const std::string& sc) { destroyed.push_back(sc); },
                [](std::int64_t) {}, [&cancelCalls] { ++cancelCalls; });
        c.onWindowAttached([] { return std::string("win-pending"); });
        check(!c.onWindowDetached());
        auto headless = c.ensureHeadlessSwapChain(
            [] { return std::optional<std::string>("headless-live"); });
        check(headless.has_value());
        c.onWindowAttached([] { return std::string("win-live"); });
        // headless moved to pending when win-live attached stalled.
        check(c.pendingDestroyCount() == 2);
        c.destroyAll();
        check(cancelCalls == 1);
        check(!c.windowSwapChain().has_value());
        check(!c.headlessSwapChain().has_value());
        check(c.pendingDestroyCount() == 0);
        check(destroyed == (std::vector<std::string>{"win-live", "win-pending",
                                                     "headless-live"}));
    }

    // Guards: attach / frame / deferred-drain / warmup gates.
    check(shouldAttachWindow(false, true));
    check(!shouldAttachWindow(true, true));
    check(!shouldAttachWindow(false, false));
    check(shouldRunFrame(true, false));
    check(!shouldRunFrame(false, false));
    check(!shouldRunFrame(true, true));
    check(shouldRunDeferredDrain(false));
    check(!shouldRunDeferredDrain(true));
    check(backgroundWarmupActive(true, false));
    check(!backgroundWarmupActive(true, true));
    check(!backgroundWarmupActive(false, false));

    // Windows resize/minimize: zero-size keeps the SwapChain and
    // skips frames; a real size change recreates; same size is a
    // no-op; frames submit only into a non-zero client area.
    check(windowResizeAction(1280, 720, 0, 0) ==
          WindowResizeAction::KeepSwapChainSkipFrames);
    check(windowResizeAction(1280, 720, 1280, 0) ==
          WindowResizeAction::KeepSwapChainSkipFrames);
    check(windowResizeAction(0, 0, 1280, 720) ==
          WindowResizeAction::RecreateSwapChain);
    check(windowResizeAction(1280, 720, 1920, 1080) ==
          WindowResizeAction::RecreateSwapChain);
    check(windowResizeAction(1280, 720, 1280, 720) ==
          WindowResizeAction::NoChange);
    check(shouldSubmitWindowFrame(true, 1280, 720));
    check(!shouldSubmitWindowFrame(true, 0, 0));
    check(!shouldSubmitWindowFrame(false, 1280, 720));

    // beginFrame gating: update runs only inside a successful
    // beginFrame, endFrame balances even when update throws,
    // backpressure records health and runs neither, and no
    // SwapChain runs nothing.
    {
        std::vector<std::string> calls;
        auto ok = runGatedFrame(
            true,
            [&calls] {
                calls.push_back("begin");
                return true;
            },
            [&calls] { calls.push_back("update"); },
            [&calls] { calls.push_back("end"); });
        check(ok.outcome == FrameGateOutcome::Updated);
        check(!ok.recordBackpressure);
        check(calls == (std::vector<std::string>{"begin", "update", "end"}));

        calls.clear();
        auto bp = runGatedFrame(
            true,
            [&calls] {
                calls.push_back("begin");
                return false;
            },
            [&calls] { calls.push_back("update"); },
            [&calls] { calls.push_back("end"); });
        check(bp.outcome == FrameGateOutcome::Backpressure);
        check(bp.recordBackpressure);
        check(calls == std::vector<std::string>{"begin"});

        calls.clear();
        auto none = runGatedFrame(
            false,
            [&calls] {
                calls.push_back("begin");
                return true;
            },
            [&calls] { calls.push_back("update"); },
            [&calls] { calls.push_back("end"); });
        check(none.outcome == FrameGateOutcome::NoSwapChain);
        check(!none.recordBackpressure);
        check(calls.empty());

        calls.clear();
        bool threw = false;
        try {
            runGatedFrame(
                true, [] { return true; },
                [] { throw 1; },
                [&calls] { calls.push_back("end"); });
        } catch (...) {
            threw = true;
        }
        check(threw);
        check(calls == std::vector<std::string>{"end"});
    }

    // dt clamps: first-frame defaults, exact mid values, ceilings.
    check(windowFrameDtSeconds(0, 5'000'000'000LL) == 0.016f);
    check(windowFrameDtSeconds(1'000'000'000LL, 1'016'000'000LL) == 0.016f);
    check(windowFrameDtSeconds(1'000'000'000LL, 2'000'000'000LL) == 0.1f);
    check(windowFrameDtSeconds(2'000'000'000LL, 1'000'000'000LL) == 0.0f);
    check(headlessWarmupDtSeconds(0, 5'000'000'000LL) == 0.05f);
    check(headlessWarmupDtSeconds(1'000'000'000LL, 1'050'000'000LL) == 0.05f);
    check(headlessWarmupDtSeconds(1'000'000'000LL, 2'000'000'000LL) == 0.25f);
    check(headlessWarmupDtSeconds(2'000'000'000LL, 1'000'000'000LL) == 0.0f);

    return r;
}

} // namespace linkpoint::swapchain_lifecycle
