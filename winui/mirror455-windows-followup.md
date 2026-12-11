# Mirror cycle 455 — Windows follow-up (HTTP response byte caps)

Target: Android PR #113, merge
`39c53bfdc4fd095ef1aaadcd881a10877b1933d0` "Enforce
per-request HTTP response byte caps in OkHttp and
UrlConnectionHttp" (31 files, +883/-114), extracted via the
PAT route (`gh.py GET pulls/113` + `pulls/113/files`,
GH_LIMIT large). HEAD form pinned at Android
`052ce1a27b4e9d402898a8c6ff0587bce2f26a85`: `Http.kt`,
`CachingHttp.kt`, `OkHttpViewerHttp.kt`, `SoundFetcher.kt`
read at that ref — includes the 052ce1a2 Http-fake
`maxResponseBytes` parameter shape, never stale PR-branch code.

## What PR #113 actually is

CWE-789 hardening: every `Http` verb gains
`maxResponseBytes` (default 16 MiB, negative rejected);
`effectiveResponseCap` clamps status >= 400 bodies to
64 KiB; `readBoundedBytes` rejects oversized declared
lengths upfront, caps initial allocation at
min(declared, 65536) / min(max, 8192), streams 8 KiB chunks
and throws on overflow (exact-at-cap succeeds).
`UrlConnectionHttp` enforces it on input/error streams with
a HEAD declared-length exemption; `rawSocketRequest` adds
one shared 64 KiB status+header budget, HEAD/204/304 empty
bodies, malformed/negative Content-Length rejection,
bounded fixed-length (short EOF = partial), close-delimited
bounding, and hardened chunked parsing (empty/signed size
lines invalid, hex overflow invalid, chunk-must-fit checked
before reading, EOF mid-chunk throws, trailers under a
fresh 64 KiB budget). `OkHttpViewerHttp` replaces unbounded
`body.bytes()` with the same bounded read (no HEAD
exemption — divergence kept). `CachingHttp` forwards the
cap, throws on an over-cap cached hit instead of serving
or refetching, stores only cacheable ok non-empty bodies
<= 32 MiB. Domain caps: capability/login/grid/voice/
material RPCs 1 MiB, sound `maxBytesPerSound` (default
4 MiB), texture/mesh/sculpt 32 MiB.

## Windows landing

No live WinUI HTTP surface exists yet (no WinHTTP /
HttpClient in `winui/`; HTTP lives in base core behind the
C ABI, U-67), so this is contract + vectors, honestly
labelled: `winui/LinkpointWinUI/HttpResponseCapPolicy.h`
(constants + domain cap table, `effectiveResponseCap`,
`BoundedBodyReader`, declared-length/HEAD rule, raw body
modes, Content-Length + chunk-size parsers, fixed-length
reader, header budget, cache decisions, verb dispatch /
405 / octet-stream defaults, exact Android error strings)
with `httpResponseCapSelfTest()` vectors, registered in
vcxproj + filters and in the fixed `sweep.py`.

UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile in this
sandbox; host g++ sweep only.

## Catch-up

- Live wiring when the WinUI/base-bridge HTTP layer lands:
  per-request cap on every verb, WinHttpReadData streaming
  loop feeding `BoundedBodyReader`, never pre-allocate from
  untrusted Content-Length; domain caps at call sites.
- Base C ABI must carry `maxResponseBytes` (U-67) so shell
  callers can pass the 1/4/32 MiB domain caps.
- MSVC compile on Joe's PC; push still waits on the
  Shout-fix re-chain onto pc head 9637acf8 + signer gate
  (Windows loop owns it) — landed locally only.
