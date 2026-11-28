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

## Status

Founding (Nov 28, 2026). No app code yet. First work: link the base DLL
and bring up the login screen from the design. Nothing in this repo has
been compiled yet, and it will say so until it has.

## Licence

MIT — see [LICENSE](LICENSE).
