# linkpoint-pc

**Linkpoint Viewer for Windows** — the desktop Windows app.

**Current release: [6.0.6](https://github.com/Kaleaon/linkpoint-pc/releases/tag/v6.0.6)** — crash-safe settings writes, a bounded log, and continuous integration, on top of the voice engine boundary (U-32) and the XR seam — shipped as a real `LinkpointPC.exe` built on GitHub. [Download the latest release](https://github.com/Kaleaon/linkpoint-pc/releases/latest) · [All releases](https://github.com/Kaleaon/linkpoint-pc/releases)

A native Windows shell over
[linkpoint-base](https://github.com/Kaleaon/linkpoint-base), the shared
Kotlin Multiplatform core. The base compiles to a native Windows DLL
(`mingwX64`) with a generated C header; this repo holds everything that
is Windows itself: the window, the interface, and Windows system
integration, calling the base through its C ABI.

## Family

| Repo | Platform |
|---|---|
| [linkpoint-base](https://github.com/Kaleaon/linkpoint-base) | Shared core (all platforms) |
| [Linkpoint-Android](https://github.com/Kaleaon/Linkpoint-Android) | Android |
| [Linkpoint-Apple](https://github.com/Kaleaon/Linkpoint-Apple) | iOS |
| [linkpoint-mac](https://github.com/Kaleaon/linkpoint-mac) | macOS |
| [linkpoint-linux](https://github.com/Kaleaon/linkpoint-linux) | Linux |

Design authority for everything shown:
[linkpoint-design](https://github.com/Kaleaon/linkpoint-design) — all
design lands there first.

## Stack — the fastest native tools Windows has

- **Language/UI:** C++ with MSVC, WinUI 3 via C++/WinRT — fully native
  compiled code, no JIT and no managed runtime in the shell.
- **3D rendering:** Filament on Vulkan.
- **Core:** the linkpoint-base DLL (`mingwX64`) through its C ABI,
  called at network rate, never per frame — see linkpoint-base
  `docs/PERFORMANCE.md`.

## Milestones

1. **M1 — Login/session bridge app** (`app/`): a portable, plug-and-play
   Windows package that logs in to a real grid — a small Swing front-end
   over the base core's JVM side (`LoginClient` + `ViewerSession`),
   bundled with its own JRE on the base-tester pattern. This is a
   **functional bridge**: it proves login, session and local chat on
   Windows now. It is not the native shell, and it does not pretend to
   be.
2. **M2 — Chat, IM and friends presence** built out in the bridge app:
   timestamped local chat with system lines styled apart, IM
   conversations (list + per-person panes), friends with live presence,
   friend requests sent and answered, nearby people, teleport offers
   accepted/declined, groups list, and the L$ balance with refresh.
   What the core does not have stays honestly absent: no group chat,
   no per-conversation unread counts, no remove-friend/rights/mute,
   no payments, and item offers are not actionable yet.
3. **M3 — 3D scene.** First slice landed in the bridge app: an LWJGL
   OpenGL view (terrain from the real heightfield with viewer-style
   detail-texture composition, prims/meshes/sculpts with per-face
   colours and fetched textures, avatar and tree markers, region
   environment lighting, orbit/pan/WASD camera). The full M3 is the
   textured Filament scene in the native C++/WinUI shell over the
   base DLL, which then becomes the app.
4. **M4 — Sound and voice.** Sound landed in the bridge app (the
   core's SoundScene mixer over a Java Sound + JOrbis backend,
   spatialized, with volume/mute controls). Voice is at its honest
   first slice: the core requests the provisioning caps but has no
   WebRTC signaling consumer yet, so the app's Voice tab reports the
   region's voice state, provides real device pickers and a local mic
   check, and names the missing layer instead of faking a channel.
   Full parity (inventory, appearance, voice channels) remains the
   native shell's later work.
5. **M5 — Voice channels.** The core's WebRTC signaling (linkpoint-base:
   SimulatorFeatures gate, provisioning, SDP/ICE trickle, SLData —
   landed Nov 28, 2026) meets its first platform engine: the bridge
   app implements the core's `VoiceEngine` boundary over
   `dev.onvoid.webrtc:webrtc-java` (native WebRTC, Windows binaries) —
   peer connection, the ordered "SLData" data channel, microphone
   capture, and playback through the engine's device module with the
   panel's mic/speaker choices applied by name. The Voice tab is a
   real voice panel: join/leave for the region channel (a non-WebRTC
   region refuses cleanly — never a fake connection), participants
   with live speaking levels, per-peer mute/volume, microphone mute
   and push-to-talk, and a group/P2P join row (channel + credentials
   from the call's invite). The first live call is Joe's on-grid test.
6. **M6 — Base refresh + self-update (version 6.0.0).** The bridge app
   rebuilt on the current base core (the standard-feature pass and
   the native CME fix): every tab re-wired to the core's current
   APIs, and the surfaces M2 had to leave absent are wired — all
   seven offer kinds, conversation unread counts and typing, group
   chat, remove-friend, a session Transactions tab, and a Mute tab.
   A "Check for Updates" button (login window + session header)
   checks the GitHub releases API first (falling back to
   `update.json` on this repo's main), downloads the newest
   GitHub Release with progress, verifies its size and SHA-256, and
   applies it via a generated `apply-update.bat` that swaps the
   files once the app exits and relaunches it. The app also checks
   automatically at launch, at most once every six hours, and offers
   Update now / Skip this version / Later — a skipped version never
   hides a newer one. 6.0.0 is the first release.

## Status

M1 landed Nov 28, 2026, and Joe verified it the same day: the portable
package ran on his Windows PC and completed a **live grid login** —
the first live-grid proof of the linkpoint-base core. M2 landed right
behind it: the bridge app in `app/` compiles clean (0 errors,
standalone kotlinc against linkpoint-base) and its non-network
selftest passes 47/47 (21 M1 checks + 26 M2 checks). The M2 portable
package has been built and handed to Joe; its Windows run is his next
test. The M3 first slice (3D view) landed in the bridge app on
Nov 28, 2026: compile 0 errors, selftest 67/67 including from the
packaged layout, portable package built; its first Windows run is
Joe's next test. M4 followed the same day: sound (the core's mixer
over the app's Java Sound backend) and the voice tab's honest first
slice; compile 0 errors, selftest 82/82 including from the packaged
layout, portable package built. M5 followed the same day: the voice
media engine (webrtc-java) wired into the bridge app over the core's
new signaling, with the Voice tab rebuilt as a real voice panel;
compile 0 errors, selftest 110/110 including from the packaged
layout, portable package built; its first live voice call is Joe's
on-grid test. M6 (6.0.0) followed on Nov 30, 2026: the base-refresh
rebuild described above — compile 0 errors, selftest 144/144
including from the packaged layout, the sign-in path exercised
headlessly through the app's own classes against the local OpenSim
(login succeeded; the sandbox cannot hold a full session), portable
package published as this repo's first GitHub Release with the
update manifest on main. 6.0.3 followed the same day, a 3D-view fix
release: the jar now carries the base's bundled Windlight presets
(without them every 3D frame threw before glClear and the view never
drew), the renderer falls back to a hard-coded sky if environment
sampling fails, the first render error per session is written to
AppLog, and the GL canvas's native dispose belongs to AWT's
removeNotify alone — stop() no longer disposes it (6.0.1's guarded
explicit dispose crashed the JVM natively on logout). The native
shell has no code yet.

6.0.4 followed on Dec 1, 2026 (sound decode + voice join). Beyond the
release notes: the bridge app's persistence layer was hardened — every
settings store writes through `AtomicFiles` (temporary file, fsync,
atomic replace) so a crash mid-save can no longer leave an empty
settings file that silently reloads as defaults, and `AppLog` rotates
at 1 MiB instead of growing without bound. Details and the honest
limits: [docs/PERSISTENCE-HARDENING.md](docs/PERSISTENCE-HARDENING.md).

6.0.5 followed on Dec 2, 2026. It is the first release cut through the
CI gate rather than by the release runner alone, and it carries:

- the persistence hardening described above (atomic settings writes,
  1 MiB log rotation) — the only change here that touches every store
  in the app;
- mirror cycle 70 (U-32 voice engine boundary): the mic-source
  `AudioOptions` pinned from the APM plan and the factory/ADM/APM
  behaviour verified against webrtc-java 1.0.2;
- mirror cycles 71 and 72 (the XR seam, design §9): `XrCameraRig`,
  `fovToProjection`/`symmetricProjection`, `XrSessionController` and an
  honest `NoRuntimeXrProbe` that reports Absent. The seam is pure Kotlin
  — there is no OpenXR SDK, no native bridge, and no XR path in the
  running app; the WinUI shell has a spec note only. UNVERIFIED-ON-WINDOWS;
- `ci.yml`: every push to `main` and every pull request builds the app
  and runs the full selftest (1616 checks at this tag), plus the resw
  catalogue and `update.json` consistency checks.

**Theming (design §7, Android parity)** followed on Dec 2, 2026: the
bridge app's first theme system — the same 24 Ktheme colour packs ×
6 layout packs as Linkpoint-Android, token for token, with WCAG
contrast enforcement and the LCARS void rule, switchable live from
the login window's APPEARANCE button and from Settings · APPEARANCE,
persisted under the same `palette` / `layout` keys Android uses.
Before this the bridge ran on the default Swing look-and-feel with
no packs at all. Details and honest limits:
[docs/THEMING-PARITY.md](docs/THEMING-PARITY.md).
UNVERIFIED-ON-WINDOWS until Joe's next PC run.

## Continuous integration

`.github/workflows/ci.yml` compiles the app and runs the full selftest
on every push to `main` and every pull request — previously only a `v*`
tag ran a build. The same job re-checks the generated `.resw` catalogue
against the core inventory, `update.json` against the version the app
reports, and `tools/check-winui-policy-headers.py` so no unwired WinUI
`*Policy.h` header can drift without compilation and triage. Releases
remain the tag-triggered
[`build-release.yml`](.github/workflows/build-release.yml) pipeline.

To catch version drift, malformed JSON, and `.resw` mismatches before
pushing, enable the tracked pre-commit hook with
`git config core.hooksPath .githooks`. See [`AGENTS.md`](AGENTS.md) for
the full local verification and CI-parity commands.

### Parity delivery policy (`app/` first)

Because `LinkpointPC.exe` ships from `app/` while `winui/` remains an
unshipped hello-world shell, **`app/` (and shared `linkpoint-base`
`commonMain`) is the required Windows delivery target for all Android
mirror cycles until the WinUI 3 shell reaches feature parity.** See
[docs/WINUI-POLICY-TRIAGE.md](docs/WINUI-POLICY-TRIAGE.md) for the
prioritized triage of all 36 `*Policy.h` headers and the CI gates.

## Trademark notice

Second Life is a trademark of Linden Lab; this project is not affiliated with or endorsed by Linden Lab.

## Licence

MIT — see [LICENSE](LICENSE).
