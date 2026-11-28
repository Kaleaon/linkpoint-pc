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
2. **M2 — Chat, IM and friends presence** built out in full.
3. **M3 — 3D scene + Filament rendering** in the native C++/WinUI shell
   over the base DLL, which then becomes the app.
4. **M4 — Inventory, appearance and voice parity** with a full viewer.

## Status

M1 landed Nov 28, 2026: the bridge app in `app/` compiles clean
(0 errors, standalone kotlinc against linkpoint-base) and its
non-network selftest passes 21/21. The portable Windows package has
been built and handed to Joe. Not yet verified anywhere: the Windows
run itself and a live grid login — the build sandbox cannot hold a
grid session and holds no credentials, so Joe's run on his PC is the
first real login test. The native shell has no code yet; it starts at
M3.

## Licence

MIT — see [LICENSE](LICENSE).
