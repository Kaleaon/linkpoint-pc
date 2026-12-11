# Mirror cycle 430 — Windows follow-up (caps-gone)

Target: Android `4fb59a32d6fb8802cef253ec697e024f4da0313d`
"fix(caps): seed/ExtEnvironment 404 is capability-gone, not a
retryable crash" (5 files, +187/-4), pinned via the PAT route
(gh.py GET, GH_LIMIT=1000000).

## Android semantics pinned

- Seed/ExtEnvironment answering 404/410 = the simulator deleted
  that cap set server-side (region restart, agent re-established
  elsewhere, duplicate login) while the UDP circuit stays up.
  `Caps.fetch` and the ExtEnvironment fetch throw typed
  `CapabilityGoneException` (a `PermanentFailureException`,
  message "<what> answered HTTP <status> (capability gone)");
  other non-OK keeps "<what> answered HTTP <status>".
- ErrorRecoveryManager: permanent failure = one attempt, task
  removed, `<code>_GONE` telemetry, no active-error/bug-report
  path.
- Caps supervisor on gone seed: ignore if seed stale or session
  DISCONNECTED/LOGGING_OUT; else drop stale caps + environment
  base, log caps/CAPS_FETCH_GONE "Seed capability is gone
  (probe N/6)", one restoring notice on probe 1, re-probe with
  doubling backoff base*2^probe for probes 1..6
  (MAX_SEED_GONE_PROBES=6, no delay if base <= 0), probe count
  resets on a successful fetch. Still gone after that (7 seed
  fetches total) = Disconnected notice "The region's
  capabilities expired and could not be restored" + teardown,
  so auto-relogin fetches a fresh seed.
- Recovery-retry refetches hitting gone swallow it and restart
  caps preserving environment, handing back to the supervisor.
- Gone ExtEnvironment: fetched once, forgotten (base cleared
  only on match), environment/ENV_FETCH_GONE telemetry, no
  retry enqueued, fallback/fixed environment kept, never
  disconnects the session.
- Teardown clears capability map + environment base URL.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/CapsGonePolicy.h` — header-only C++
  contract in Windows parameters: typed exceptions, fetch
  classification, recovery decision, seed-gone supervisor state
  machine, recovery hand-back, ExtEnvironment-gone decision,
  teardown decision, self-test.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

The WinUI shell has no live session/caps surface yet, so this
is contract + vectors only, honestly labelled; no live wiring
is claimed.

## Windows translation (not an Android copy)

Supervisor beside the WinUI session surface; first-probe
notice as a desktop InfoBar-style strip; final Disconnected
notice routes to the login surface where auto-relogin
(BackgroundSessionPolicy) takes over; telemetry to the shell
diagnostics sink. Backoff base is the session's event-queue
base backoff, as on Android.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of
the header self-test via the fixed `sweep.py` (registration +
include audit retained); `git diff --check` clean; scratch
cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: wire into the WinUI session/caps surface when it
lands (seed fetch, supervisor loop, recovery manager,
ExtEnvironment fetch, teardown), MSVC compile; Windows push
still gated on Shout-fix re-chain onto `9637acf8` + unsigned
signer gate (Windows loop owns it).
