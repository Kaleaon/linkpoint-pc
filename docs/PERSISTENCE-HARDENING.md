# Persistence hardening — atomic settings writes and a bounded log

Status: landed in the bridge app and verified on both Linux (`ubuntu-latest`)
and Windows NTFS (`windows-latest`) in `.github/workflows/ci.yml`:
`app/build-windows.ps1` runs the full selftest (including `runPersistenceChecks`)
and `tools/verify-windows-bridge.ps1` exercises repeated NTFS `AtomicFiles`
replacements (`MoveFileEx` / `ATOMIC_MOVE` + `REPLACE_EXISTING`), mid-write
failure recovery, and `AppConfig` `deviceId`/`mfaHash` round-trips on every
pull request and push to `main`.

## The defect

Every store in `app/linkpoint/pc` persisted the same way: write straight
onto the live file.

- `file.writeText(text)` — opens the target with truncation, then writes.
- `file.outputStream().use { properties.store(it, …) }` — same, plus the
  `Properties` write happens after the file is already empty.

Both leave the file empty or half-written if the process dies, the disk
fills, or the write throws between truncate and the last byte. The
readers are deliberately tolerant — `AppConfig.load` returns defaults on
anything unparseable — so nothing surfaced to the user: the settings
simply came back as defaults. For `linkpoint-pc.properties` that costs
the install's device id (the grid challenges the machine again, the MFA
device hash is gone) and every per-account preference. The per-feature
stores (camera presets, minimap waypoints, chat archives, poser presets,
render settings, macros, mute lists, text-mode and accessibility
settings) lose their contents the same silent way.

The app has a field history on exactly this path: 5.1 was a login-time
disappearance on a real PC, 6.0.1 a teardown crash, 6.0.3 a failed
render loop. A kill during a settings write is the same class of event,
and it was the one that left no evidence at all.

## The fix

`AtomicFiles` (`app/src/main/kotlin/app/linkpoint/pc/AtomicFiles.kt`):

1. The bytes go to a temporary file created in the *same directory* as
   the target (so the final step never crosses a filesystem boundary).
2. The stream is flushed and `fsync`ed.
3. The temporary file replaces the target with a single
   `Files.move(…, ATOMIC_MOVE, REPLACE_EXISTING)`, falling back to a
   plain replace where the filesystem refuses an atomic move.

A failure anywhere in that sequence returns `false` and leaves the
previous file byte-for-byte intact. Temporary files are deleted on every
exit path. Nothing throws: a settings write must never become an app
problem (the rule `AppLog` already held).

Every store now writes through it — 30 call sites across 19 files, plus
the two `Properties` stores (`AppConfig.save`, the photo-tools settings).
`AppConfig.save` now returns `Boolean` instead of swallowing the
`runCatching` result; its callers in `Main` ignore the value as before.

Two call sites used to depend on the write throwing (`runCatching { … }
.isSuccess`) to learn whether it worked. Those read the returned `Boolean`
now — otherwise a failed write would have been reported as success:
`AnimationOverride.save`, `Director.Store.save`, `PoserPanel` preset save.

## The log

`AppLog` appended forever: one line per login step, one per failure, on
an app that people leave running. It now rotates at 1 MiB
(`AppLog.maxBytes`), renaming the current file to `linkpoint-pc.log.1`
and replacing any previous backup — one bounded window plus one previous
window. The bug reporter's tail (`BugReports.attachLogFileTail`) reads
the current file, so rotation costs it nothing it needed.

## What the selftest now proves (`runPersistenceChecks`, 11 checks)

- a fresh write creates missing parent directories;
- a replacement does not leave a tail of the longer previous content;
- non-ASCII text round-trips (UTF-8, not the platform charset);
- a write that throws mid-stream returns `false` and leaves the old
  file's bytes untouched;
- no `.tmp` file survives a success or a failure;
- `AppConfig.save` → `AppConfig.load` keeps device id, user name and
  volume;
- an emptied settings file loads as defaults instead of throwing;
- the log rotates into exactly one `.1` backup and the current file
  keeps the newest line;
- no rotation happens below `maxBytes`.

## Not covered

- Automated NTFS verification now runs on `windows-latest` in
  `.github/workflows/ci.yml` (`app/build-windows.ps1` +
  `tools/verify-windows-bridge.ps1`); power-loss testing on physical
  consumer drives remains outside CI.
- The `apply-update.bat` path now backs up shipped files to
  `update-rollback/`, mirrors only `app/` and `runtime/` with
  `robocopy /MIR` (plus explicit copies for `LinkpointPC.exe`,
  `LinkpointPC.bat`, and `README.txt` — never `/MIR` on the install
  root, so user state files stay untouched), restores `update-rollback/`
  automatically on copy failure, and runs a 60-second post-launch
  watchdog to roll back pre-login crashes. Live NTFS execution of that
  path remains Windows-verified (see `docs/SELF-UPDATE.md`).
- `linkpoint-pc.log.1` is not read by the bug reporter — only the
  current file's tail is attached.
