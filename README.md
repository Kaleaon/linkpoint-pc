# linkpoint-pc

**Linkpoint Viewer for Windows** — the desktop Windows app.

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
layout, portable package built. The native shell has no code yet.

## Licence

MIT — see [LICENSE](LICENSE).
