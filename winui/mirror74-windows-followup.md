# Mirror cycle 74 — Windows follow-up: SLurl links + coordinates in login and teleport

Mirror of Linkpoint-Android remote main `9fc18230` (Merge PR #4, 2026-12-02): SLurl
link + coordinate parsing in login and teleport flows. The bridge half landed in
this cycle (`Slurl.kt`, login start-location control in `Main.kt`, `AppConfig`
persistence, `TeleportPanel` target surface, `--selftest` vectors); this file is
the WinUI 3 native-shell translation, spec-only — no MSVC/WinUI compile exists
in this sandbox. UNVERIFIED-ON-WINDOWS until Joe runs it.

## What the bridge landed (for the WinUI translator)

- `Slurl.kt` — `PcSlurlParser` / `PcSlurlDestination`, a bridge-local port of the
  Android trunk's `core/tools/SlurlParser.kt` (same rules, same vectors, ported
  1:1). Forms accepted, all pinned by `--selftest`: `secondlife://`,
  `sl://`, `hop://` (grid host + port), `https://maps.secondlife.com/secondlife/`
  and `(www.)slurl.com/secondlife/`, `secondlife:///app/teleport/…` and
  `…/app/worldmap/…`, grid-qualified `secondlife://<host>/secondlife/…`,
  `uri:Region&x&y&z` login starts, `Region/x/y/z`, plain region names.
  Coordinates clamp (x/y 0–255, z 0–4095, defaults 128/128/30); fractional
  coords round; `%20` / `%27` percent-decoding with strict UTF-8; query and
  fragment stripped. Rejected, all pinned: non-location `app/` paths
  (`/app/agent/…`, `/app/chat/…`), non-SLurl web hosts, `javascript:`,
  malformed hop URLs, bad coordinates, >4 segments, `<script>`.
- Login form — the cycle-1 defect is FIXED: the login form now offers start
  location (Last / Home / Custom region or SLurl), persisted as
  `startLocation` in `linkpoint-pc.properties` (`last` / `home` /
  `uri:Region&x&y&z`, invalid stored values fall back to `last`). Custom
  input is validated through the parser before any login is attempted; an
  invalid value shows "Enter a valid region name, Region/x/y/z, or SLurl."
  and attempts nothing. The `LoginRequest.start` that used to always be the
  `"last"` default now carries the resolved choice.
- External SLurl — `LoginWindow.applyExternalSlurl` + `--slurl <url>` CLI
  arg: strict `parseUrl` (plain region names are NOT deep links), grid
  switches only to a picker key the bridge offers (agni / osgrid / local —
  a Kitely/Aditi SLurl keeps the picked grid), start mode becomes Custom
  with the SLurl's coordinates, breadcrumb recorded. The user still presses
  Log in.
- Teleport — `TeleportPanel.slurlTeleportTarget` resolves a SLurl / region /
  `Region/x/y/z` to a target (region + clamped coords); the live call is
  `session.teleport(region, x, y, z)` (base `ViewerSession.kt:5058`) and the
  bridge session window does not call it yet — the call site is the wiring
  point, recorded not faked. Retry restart strings are coordinate paths,
  re-parsed before any teleport call.
- Map/GridSplash — `TeleportPanel.slurlDestinationLabel` is the destination
  line ("Region (x, y, z)"). The bridge has no GridSplash web panel (no
  WebView); the live minimap shows the region once arrived
  (`LP_EVENT_REGION`), not a pre-teleport SLurl pin.

## WinUI 3 translation

### 1. Deep-link registration (URI activation)

Register the protocols the Android manifest registers as intent filters
(`secondlife`, `sl`, `hop` + `maps.secondlife.com/secondlife/` web
association — AndroidManifest blob `0003090599e6`, do NOT copy it; it is
Android-only):

- **MSIX-packaged shell:** `windows.protocol` extension declarations for
  `secondlife`, `sl`, `hop`, plus a `windows.appUriHandler` for
  `maps.secondlife.com` with the `/secondlife` path. Activation arrives as
  `ProtocolActivatedEventArgs` (`App.OnActivated`); the `Uri` goes to the
  same `applyExternalSlurl` rule as the bridge's `--slurl` arg.
- **Portable (no-install) shell:** register `HKEY_CLASSES_ROOT\secondlife`
  (and `sl`, `hop`) with `URL Protocol` + `shell\open\command` pointing at
  the exe with a `--slurl "%1"` argument, written at first run and removed
  on the user's request — never silently. Web `maps.secondlife.com` links
  cannot be claimed by a portable exe; they stay browser links, and the
  browser hands the user a `secondlife://` link (the standard SLurl page
  behaviour) — no invented association.
- **O-SLURL-4 (Joe's packaging call):** MSIX vs portable registration is
  decided by the packaging decision (build-order D0.1), not here. Until
  then the bridge `--slurl` arg is the only live entry point.

### 2. Login screen (LOGIN · 4010)

- Start-location control: `ComboBox` (Last location / Home / Custom region
  or SLurl) + `TextBox` ("Region, Region/x/y/z, or SLurl") enabled only in
  Custom mode — the same shape as the bridge form, in the login-shell-spec
  position (under the grid picker; the spec's §7 handoff already reserves
  `start` in the C-ABI call sequence).
- Validation is the bridge parser's rule, not a second implementation: the
  native shell calls the C-ABI surface, and the parser lives in the bridge
  until the base port lands (O-SLURL-1). Invalid custom input shows the
  same honest line and attempts nothing.
- Persisted start location: DPAPI store alongside the saved profiles
  (login-shell-spec §6) — name + grid + start, no password, same as the
  bridge properties file.
- External SLurl while logged out: prefill only (grid switch by the same
  picker-keys-only rule; start mode Custom with the SLurl's coordinates);
  the user still presses Log in.

### 3. In-session external SLurl — confirm first, always

- An external SLurl received while logged in shows the confirm dialog the
  Android `Root.kt` shows (`ExternalTeleportConfirmDialog`, title
  "Teleport to SLurl?") — destination label, Confirm / Cancel. It NEVER
  teleports on an external link unasked: a link is not consent, and a
  malicious page can fire protocol links without a click.
- On confirm, the teleport goes through the session's teleport flow with
  the resolved target (region + coords) and the normal teleport-progress
  overlay (session-window-spec §5.7); on cancel, nothing happens and no
  state changes.
- C-ABI: no new names in this cycle — the dialog is shell-side; the
  teleport itself rides the existing `lp_teleport_*` surface once the
  bridge wiring lands (O-SLURL-3).

### 4. Map screen (MAP · 1030) and GridSplash (GRID SPLASH · 1040)

- Map: a destination field accepting a region name, `Region/x/y/z`, or a
  SLurl (the Android `MapScreen.kt` shape: parse, show the destination,
  offer teleport) — the parsed destination label is the
  `slurlDestinationLabel` line; the teleport button starts the
  confirmed teleport flow above.
- GridSplash: the WebView2 panel intercepts `secondlife://`,
  `maps.secondlife.com/secondlife/`, and `hop://` navigation (the Android
  `GridSplashPanel.kt` `SlurlWebView` shape: `parseUrl`, never a plain
  region match) and routes a tap to the login start location — the same
  prefill rule as §2. The splash never navigates away to a SLurl target
  on its own.

## Open items

- **O-SLURL-1 — base commonMain port.** The parser belongs in
  linkpoint-base commonMain (`app.linkpoint.core.tools.SlurlParser`,
  the Android shape). When the base loop lands it, delete the bridge's
  `Slurl.kt` and switch every use to the core type — the selftest vectors
  port 1:1, so the swap is mechanical. Until then the bridge copy is the
  only parser the Windows shell may use. No base-seed touch this cycle
  (Session 2 flag; U-67 in flight there).
- **O-SLURL-2 — Kitely/Aditi picker entries.** A Kitely/Aditi SLurl
  matches a real grid key the bridge cannot select, so the login stays on
  the picked grid. Adding Kitely/Aditi to the picker (with their login
  URLs, verified against the grids) is a follow-up, not this cycle.
- **O-SLURL-3 — live teleport wiring.** `session.teleport(region, x, y, z)`
  exists in base (`ViewerSession.kt:5058`) but the bridge session window
  never calls it; the teleport panel is the parity reference. The wiring
  chunk (Map-screen teleport button + session-window hook + progress
  overlay) is owed.
- **O-SLURL-4 — protocol registration vs packaging.** MSIX declarations
  vs portable registry writes — Joe's packaging call (build-order D0.1).
- **O-SLURL-5 — WinUI confirm dialog.** The in-session external-SLurl
  confirm dialog (§3) is specified here; the WinUI `ContentDialog` itself
  is unbuilt until the shell's dialog surface exists.
- **O-SLURL-6 — chat SLurl links.** Chat text containing a SLurl should
  offer the same confirm-then-teleport flow; the bridge chat pane has no
  link interception yet (the Android WebView interceptor is the reference).
  Not this cycle.
