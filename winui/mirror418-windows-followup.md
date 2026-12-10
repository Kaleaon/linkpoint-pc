# Mirror cycle 418 — Windows follow-up (MFA hardening)

Target: Android PR64 e46dd861 MFA hardening contract.
Landed locally only (NOT pushed — push waits on the Shout-fix re-chain
onto pc remote head 9637acf8; Windows loop owns it).

## Landed

- `winui/LinkpointWinUI/LoginMfaPolicy.h` — pure C++ header/logic
  (no WinRT/UI/storage; UTF-16 strings matching WinRT text):
  1. `sanitizeMfaToken` strips whitespace incl. U+00A0/U+2007/U+202F
     and dashes ('-' + U+2010..U+2015 + U+2212), caps at 32.
  2. `resolveFailureReason` known-reason lookup with `error_code`
     fallback (caller supplies the known set; `mfa_failure` always
     known); `normalizeMfaHash` trims, empty -> null.
  3. `isRejectedMfaCode`: code `mfa_failed` OR reason `mfa_failure`
     OR submitted (sanitised) token non-empty.
  4. `resolveStoredMfaHash`: remember=false clears the stored hash,
     remember=true saves the normalised hash.
  5. UI logic: `showMfaField` (NeedsMfa OR grid agni/aditi OR input
     non-empty), `filterMfaInput` (alnum/space/dash, cap 32),
     `canSubmit` gates (Working, blank name, empty password, no ToS,
     custom start without destination, NeedsMfa with empty
     sanitised token).
  6. `onAccountOrGridChange` clears MFA input + prompt
     (NeedsMfa/Failed -> Idle, Working untouched),
     `mfaError` = rejectedCode && sanitised input empty,
     `submitLabel` = "Verify & Log in" when NeedsMfa.
- `runLoginMfaPolicySelfTest()` in the same header (authored checks;
  not wired into the app).
- Header registered as `ClInclude` in `LinkpointWinUI.vcxproj` +
  `.filters`.

## Verification

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of the
self-test on Linux: failures=0, exit 0. No MSVC/WinUI compile —
UNVERIFIED-ON-WINDOWS.

## Catch-up / not claimed

- Contract-only: the WinUI shell has no live login surface yet
  (MainWindow has no login form), so nothing is wired live. When
  the desktop login screen lands, bind the MFA field/submit/error
  state to this policy and persist/clear the hash via the DPAPI
  credential boundary.
- The known-reason set is caller-supplied here; pin the full set
  from the base login contract at wiring time.
- MSVC compile of the header inside the WinUI project still owed
  (Joe's PC / CI).
