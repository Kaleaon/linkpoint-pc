# app/ — Milestone 1 bridge app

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
- The password is held only in memory during a login call; the core
  hashes it (`$1$` + MD5 of the first 16 characters) before anything goes
  on the wire. It is never stored or logged. The settings file
  (`linkpoint-pc.properties`, next to the app) holds grid, user name,
  device id and the MFA device hash only.
- `--selftest`: 21 non-network checks (grid selection, name parsing,
  password hashing, login-request construction through the real core,
  MFA failure mapping, config round-trip) printing PASS/FAIL and ending
  in `ALL CHECKS PASSED`.

## Build

`./build.sh` — standalone kotlinc 2.4.21 + JDK 21 against a base-seed
checkout; dependency jars are the exact versions linkpoint-base declares
(kotlinx-coroutines 1.10.2, kotlinx-serialization 1.8.1). Verified in the
build sandbox: compile 0 errors, selftest 21/21.

A live grid login has NOT been verified in the sandbox (its loopback is
restricted and it holds no credentials) — the first real login test is
Joe's run of the portable package on his PC.
