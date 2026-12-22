# Linkpoint Diagnostics

Standalone, opt-in support tool for Windows (built for Erin's
Win10 black-viewport / `RegisterClassEx` report, Dec 22, 2026;
usable for any support session).

**Nothing connects until the person at the PC presses "Enable
support access."** Enabling mints a fresh relay room + app token +
client token (the Dec 18 MCP copy-paste pattern), dials out over
`wss` to `linkpoint-mcp-relay`, and shows one copy-paste block to
send to support. The token is valid only while access stays
enabled: Disable, closing the window, or the 2-hour auto-expiry
sends `mcp_revoke`, drops the socket, and wipes the tokens. Every
remote call is written to the on-screen activity log.

Tools while enabled (MCP JSON-RPC 2.0 over the relay):

- `diagnostics_snapshot` — OS, CPU, RAM, GPU(s) + driver
  (Win32_VideoController), displays, Java/LWJGL versions
- `opengl_probe` — creates an LWJGL `AWTGLCanvas` exactly like
  Linkpoint PC and reports GL vendor/renderer/version or the exact
  exception chain
- `list_linkpoint_files` / `read_linkpoint_file` — Linkpoint logs
  and queued bug reports (allow-listed paths only, capped at
  200 KB, secrets redacted)
- `screenshot`, `ui_click`, `ui_type`, `ui_key` — screen/UI access,
  only while enabled, each call logged on screen

Build: GitHub Actions `build-diagnostics` workflow (manual
dispatch, windows-latest) — compiles with the LWJGL jars pinned in
`app/deps.sha256`, runs `--selftest`, and packages a
self-contained installer `.exe` (jpackage, bundled runtime) plus
an app-image zip as workflow artifacts.

Local check:

```bash
javac -cp <lwjgl jars> -d out diagnostics/src/main/java/app/linkpoint/diag/LinkpointDiagnostics.java
java -cp out:<lwjgl jars> app.linkpoint.diag.LinkpointDiagnostics --selftest
```
