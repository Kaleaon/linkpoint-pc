# app/ — Milestone 1+2 bridge app

A small Kotlin/Swing front-end over the linkpoint-base core
(`LoginClient` + `ViewerSession` from base-seed's `commonMain`/`jvmMain` —
the same grid-verified core the Android app uses). It exists to prove real
grid login on Windows today, packaged plug-and-play with a bundled JRE on
the base-tester pattern.

**This is a functional bridge, not the destination.** The Windows shell
this repo is pinned to — C++ (MSVC) + WinUI 3 via C++/WinRT, Filament on
Vulkan, calling the base DLL through its C ABI — replaces it milestone by
milestone (see the roadmap in the repo README). Nothing here pretends to
be that shell.

## What it does

- Login window: avatar name, password, grid picker (Second Life Agni,
  OSGrid, local OpenSim at `http://127.0.0.1:9000/`, custom URI).
- MFA prompt-and-retry when the core's `LoginFailure` reports
  `mfaRequired`; the returned device MFA hash is kept in the local
  settings file so the device is not challenged again.
- Session window: agent name, region name and balance from the session's
  StateFlows, a local-chat view fed by `ViewerSession.chat`, a say box
  wired to `ViewerSession.sendChat`, and a clean `logout()`.
- Milestone 2 (chat/social), all wired to the core's real session APIs:
  local chat with timestamps and system lines styled apart; IM
  conversations grouped app-side by partner (list + per-person panes,
  open-by-UUID, IM buttons on the Friends and Nearby tabs); friends list
  with live presence from the session's `OnlineStatus` handling, friend
  requests sent by UUID and incoming offers accepted/declined; nearby
  people with distances; teleport offers accepted/declined; groups list;
  balance display with a refresh button. Honest gaps, not faked: the
  core has no group chat (groups are list-only), no per-conversation
  unread counts or typing indicators, no remove-friend/rights/mute, no
  payments or transaction history, and incoming item offers arrive as
  system text only, not actionable offers.
- The password is held only in memory during a login call; the core
  hashes it (`$1$` + MD5 of the first 16 characters) before anything goes
  on the wire. It is never stored or logged. The settings file
  (`linkpoint-pc.properties`, next to the app) holds grid, user name,
  device id and the MFA device hash only.
- `--selftest`: 47 non-network checks (grid selection, name parsing,
  password hashing, login-request construction through the real core,
  MFA failure mapping, config round-trip, plus the M2 helpers: IM
  grouping, conversation summaries and display names, line formatting,
  presence/friend/nearby/offer labels, UUID parsing) printing PASS/FAIL
  and ending in `ALL CHECKS PASSED`.

## Build

`./build.sh` — standalone kotlinc 2.4.21 + JDK 21 against a base-seed
checkout (pass `BASE_SEED=` if the checkout is not where the script's
default arithmetic looks); dependency jars are the exact versions
linkpoint-base declares (kotlinx-coroutines 1.10.2,
kotlinx-serialization 1.8.1). Verified in the build sandbox: compile
0 errors, selftest 47/47.

The sandbox cannot hold a grid session, but Joe's run of the M1
portable package on his Windows PC completed a live grid login on
Nov 28, 2026 — the core's first live-grid proof. The M2 package's own
Windows run is his next test.
