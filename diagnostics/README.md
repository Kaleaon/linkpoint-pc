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
dispatch, windows-latest) — dynamically resolves and caches the
LWJGL jars pinned in `app/deps.sha256`, compiles with
`javac -Xlint:all -Werror`, runs `--selftest`, and packages a
self-contained installer `.exe` (jpackage, bundled runtime) plus
an app-image zip as workflow artifacts. Every pull request and
`main` push also compiles `LinkpointDiagnostics.java` with
`-Xlint:all -Werror` and runs headless `--selftest` on Linux in
`.github/workflows/ci.yml`.

Local check (run from the repository root; reuses `app/.deps`
populated by `app/build.sh` or fetches and verifies missing JARs
from `app/deps.sha256`):

```bash
set -euo pipefail
mkdir -p app/.deps /tmp/diagnostics-out
cp_entries=()
while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line="${raw_line%$'\r'}"
  line="${line#"${line%%[![:space:]]*}"}"
  case "$line" in ""|\#*) continue ;; esac
  read -r expected_sha name maven_path <<< "$line"
  if [[ "$name" =~ ^(lwjgl|lwjgl-opengl|lwjgl-jawt|lwjgl3-awt)-[0-9].*\.jar$ ]] && [[ "$name" != *-natives-* ]]; then
    jar_path="app/.deps/${name}"
    if [ ! -f "$jar_path" ]; then
      curl -fsSL -o "$jar_path" "https://repo1.maven.org/maven2/${maven_path}"
    fi
    actual_sha="$(sha256sum "$jar_path" | awk '{print tolower($1)}')"
    expected_sha="$(printf '%s' "$expected_sha" | tr '[:upper:]' '[:lower:]')"
    if [ "$actual_sha" != "$expected_sha" ]; then
      rm -f "$jar_path"
      echo "ERROR: SHA-256 mismatch for $name" >&2
      exit 1
    fi
    cp_entries+=("$jar_path")
  fi
done < app/deps.sha256
[ "${#cp_entries[@]}" -eq 4 ]
diag_cp="$(IFS=:; printf '%s' "${cp_entries[*]}")"
javac -Xlint:all -Werror -cp "$diag_cp" -d /tmp/diagnostics-out \
  diagnostics/src/main/java/app/linkpoint/diag/LinkpointDiagnostics.java
java -cp "/tmp/diagnostics-out:${diag_cp}" app.linkpoint.diag.LinkpointDiagnostics --selftest
```
