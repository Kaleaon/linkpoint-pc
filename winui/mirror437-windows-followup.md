# Mirror cycle 437 — Windows follow-up

Target: Android PR #81 merge `9737634631e44c7aa0b0292ea4123ee982c18e0c`
(parents `ea44e024` + `f60f3415`, 3 files +638/-179)
"fix(world): prevent ANR in WorldRenderer.surfaceDestroyed via
bounded SwapChain teardown and beginFrame gating" (issue #36;
diff pinned via the PAT route, `gh.py GET`, `GH_LIMIT=1000000`).
Shell-only on Android: new `SwapChainLifecycleCoordinator` (+161),
`WorldRenderer` (+209/-179), `SwapChainLifecycleTest` (+268);
zero core/base files, so base is untouched here too (U-67 in
flight).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/SwapChainLifecyclePolicy.h` — pure C++
  contract, no WinRT/Filament/UI. Windows translation of the
  Android invariants (surface mechanics not copied):
  - Attach/detach of the native window (HWND-backed panel)
    replaces surfaceCreated/surfaceDestroyed. Detach probes
    `flushAndWait(1.2 s)` first (exact Android budget, ceiling
    2.5 s = half the 5 s ANR limit); synchronous destroy only on
    a drained backend with an empty pending queue (FIFO
    fairness), otherwise the active SwapChain clears immediately
    and destruction defers to a 50 ms retry timer (DispatcherQueue
    analogue of Android's main Handler, remove-before-post
    dedupe in the shell) draining with 2 ms probes, FIFO, timer
    cancelled on success, empty drain a no-op.
  - Duplicate attach retires the stale window SwapChain;
    attach retires headless first (2 ms probe), drains pending,
    then creates. Attach guard: not destroyed + valid native
    window handle. Detach never eagerly creates headless.
  - Headless 1x1 warmup SwapChain: lazy, never while a window
    SwapChain is active (creator not called), repeat returns
    existing, failed creation stores nothing, retire is
    probe-bounded; warmup gate = opt-in && !power-saver.
  - `destroyAll` (after the renderer's own unbounded shutdown
    flush — the only unbounded wait allowed): cancel timer,
    destroy headless, window, pending, in that order. Deferred
    drain callback no-ops once destroyed; frame loop returns
    early when not started or destroyed and opportunistically
    drains pending before each frame.
  - beginFrame gating: `update()` runs only inside a successful
    `beginFrame`, `endFrame` balances unconditionally (RAII,
    exception-safe); `beginFrame == false` records GPU
    backpressure and runs neither update nor endFrame. dt
    computed after beginFrame succeeds: windowed default 0.016 s
    clamp 0..0.1 s, headless default 0.05 s clamp 0..0.25 s.
  - Windows-only parameters: minimize/zero-size resize keeps
    the SwapChain and skips frames (no retire queued); a real
    non-zero size change recreates through the bounded retire
    path (Filament SwapChain has no resize verb); same size is a
    no-op. Device-lost (VK_ERROR_DEVICE_LOST) has no PR #81
    counterpart — no behaviour invented; wiring must route it
    through the bounded retire/destroyAll paths, never a direct
    unbounded destroy on the UI thread.

Contract-only: the WinUI shell has no live Filament
world-renderer surface yet, so no wiring is claimed.
UNVERIFIED-ON-WINDOWS (host g++ only, no MSVC/WinUI compile).

Catch-up: live Filament renderer + HWND/SwapChainPanel host
wiring (attach/detach/resize/minimize handlers, DispatcherQueue
retry timer, beginFrame/endFrame frame loop, headless warmup),
device-lost routing, MSVC compile, push re-chain + signer gate.
