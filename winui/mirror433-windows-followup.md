# Mirror cycle 433 — Windows follow-up

Target: Android PR74 merge `d7d605503b313930b84bd6210ff3d46512be83dc`
"Interactive grid-aware world map, search inspector teleports, and
safe slash teleports" (13 files, +2656/-273; diff pinned via the PAT
route, `gh.py GET`, `GH_LIMIT=1000000`).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned by
the Windows loop):

- `winui/LinkpointWinUI/MapSearchTeleportPolicy.h` — pure C++
  contract, no WinRT/UI/sockets/HTTP: ParcelInfo (Low 54/55),
  EventInfo (179/180), JoinGroup (343/344) and MapBlockRequest
  (407) wire ids and field layouts; directory coordinate/maturity
  derivation; SimAccess rating + block-online rule; grid-aware
  tile URL from the login `map-server-url` only (never a Second
  Life Agni fallback); map-block request gating/normalization,
  reply merge and name-lookup waiter completion; current-region
  block seeding; 8 s inspector waits with replace-cancels-previous;
  join-group outcome lines; map viewport/tap resolution
  (OfflineWater vs online region); safe slash-teleport dispatch
  and failure lines.
- Registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: the WinUI shell has no live map/search/session
surface yet, so nothing here is wired into App/MainWindow.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox;
host g++ self-test only).

Not in this bounded chunk (catch-up): the interactive map and
grid-search screens themselves (desktop translation: mouse
pan/zoom, keyboard search, inspector panels), the procedural
terrain tile renderer + PNG encoder, tile LRU cache, debounced
(>=150 ms) MapBlockRequest on pan/zoom, and live wiring of the
inspector waits/join-group/slash-teleport into the session layer
when it lands. Android's `sanitizeOptionalHttpUrl` body was not
in the PR74 diff; the header applies the MapTiles sanitizer to
the login value as the Windows translation — reconcile when the
login surface is wired.
