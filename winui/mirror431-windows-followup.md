# Mirror cycle 431 — Windows follow-up (consumed seed / fail-fast 4xx / rebind escalation)

Target: Android PR #87
`d51a1c1951203e99bb7db9a1a4cc79b89e9739df` "fix(net): avoid
re-POSTing consumed seed capabilities, fail fast on 4xx, and
escalate failed UDP rebind cleanly" (9 files, +737/-101),
pinned from the actual diff via the PAT route (gh.py GET,
GH_LIMIT=1000000).

## Android semantics pinned

- `seed_capability` is single-use (re-POST = HTTP 404).
  `seedCapabilityConsumed` is set only after a successful seed
  fetch and reset on fresh circuit attach, new-region caps
  start, and teardown. Rebind keeps resolved caps and only
  restarts the EventQueue supervisor (reuseExistingCaps) when
  it is stopped and EventQueueGet exists; a seed fetch happens
  only with empty caps, non-blank unconsumed seed, no caps job.
  Reused caps republish nothing (no caps/ObjectMedia/voice/env).
- Caps WANTED gains SimulatorFeatures; `fetchWithFeatures`
  returns SeedResult(caps, inline simulatorFeatures) so voice
  never re-POSTs the seed. Voice precedence: prefetched inline
  features, GET of the resolved SimulatorFeatures cap URL
  (30 s; non-OK/unparseable = none), seedAlreadyFetched = none,
  seed POST only when unfetched.
- `HttpStatusException.isPermanentClientError` = 400..499
  except 408/429. `isNonRetryable` walks the cause chain for
  PermanentFailureException or permanent 4xx: one attempt,
  `<code>_GONE` telemetry, no active error / bug report.
- Retry tasks gain `reportErrorOnFailure` (default true);
  exhaustion always logs `<code>_EXHAUSTED`, active error only
  when opted in. Silent: ENV_FETCH, EVENT_QUEUE_RECOVERY,
  CIRCUIT_TIMEOUT (maxRetries 3 -> 2).
- EventQueue 404: terminal when refresh budget exhausted or
  seed blank ("The event queue is gone (HTTP 404)"); recovery
  reuses caps when seed consumed + EventQueueGet known, else
  fetches seed once (marking consumed), CapabilityGone hands
  back to the supervisor. Seed gone after >=1 EQ refresh with
  consumed seed = evicted caps: drop caps/env base,
  CAPS_FETCH_GONE, Disconnected "The region's capabilities
  expired and could not be restored" + teardown for
  auto-relogin (EQ error notice without a recovery manager).
- Generic caps failure: non-retryable fails fast
  (CAPS_FETCH_GONE; error notice only without recovery
  manager); transient retries enqueue only while unconsumed,
  re-checked inside the task.
- ExtEnvironment permanent 4xx is gone-like: base cleared only
  on match, ENV_FETCH_GONE "ExtEnvironment unavailable (HTTP
  <status>); keeping the current environment", no retry, never
  disconnects. Transient env failures retry silently and
  rethrow gone/permanent after clearing a matching base.
- Handover probe is single-flight, CONNECTED-only: rebind UDP,
  poll 50 ms up to reconnectProbeMs for a newer packet; silence
  enters RECONNECTING for one follow-up rebind + probe; answer
  restores CONNECTED + clears active error; continued silence
  logs session/HANDOVER_RECONNECT_ESCALATED, Disconnected "The
  simulator stopped responding", teardown for full relogin.
- Circuit-lost error suppressed while RECONNECTING, after any
  rebind started, or during teleport retries; shell suppresses
  that exact notice as breadcrumb noise while RECONNECTING and
  treats active errors as expected recovery (breadcrumb only)
  when offline or CIRCUIT_TIMEOUT / TRANSPORT_REBIND.
- Shell handover fires only while CONNECTED, breadcrumbs
  "Network handover (gen=<gen>); probing active transport",
  launches the probe directly (no TRANSPORT_REBIND retry).
  Auto-reconnect (10 attempts) waits for connectivity and
  re-checks intent/preference/state after the wait.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/SeedCapsHandoverPolicy.h` — header-only
  C++ contract in Windows parameters: permanent-4xx
  classification, cause-chain non-retryable walk, retry
  reporting policy + silent-task pins, consumed-seed lifecycle,
  rebind/startCaps/EventQueue/seed-gone/caps-failure/env
  decisions, voice features sourcing, handover probe/escalation,
  circuit-notice suppression, shell handover/auto-reconnect
  gates, self-test.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

Desktop translation: handover signal is a NetworkInformation
status/adapter change (wired/Wi-Fi, VPN, sleep/resume), rebind
is a WinSock rebind beside the WinUI session surface,
suppressed transients become diagnostics breadcrumbs instead
of InfoBar alerts, escalation routes to the login surface for
auto-relogin (BackgroundSessionPolicy). The WinUI shell has no
live session/caps surface yet, so this is contract + vectors
only, honestly labelled; no live wiring is claimed.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of
the header self-test via the fixed `sweep.py` (registration +
hygiene audit retained); `git diff --check` clean; scratch
cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: wire into the WinUI session/caps surface when it
lands (seed fetch + consumed tracking, recovery manager,
EventQueue supervisor, voice features, NetworkInformation
handover probe, shell notice suppression), MSVC compile;
Windows push still gated on Shout-fix re-chain onto `9637acf8`
+ unsigned signer gate (Windows loop owns it).
