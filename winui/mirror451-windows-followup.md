# Mirror cycle 451 — Windows follow-up (password-redaction canonical form)

Target: align the cycle-449 contract (`TestVectorsEPolicy.h`,
landed locally `e89b4b5`, stack unpushed — Shout re-chain +
signer gated, not pushed) and the cycle-445 audit contract
(`McpRelayPolicy.h`) to the canonical password-redaction form.

Supersession (this cycle, after an initial star-mask pin):
the apparent Android source/test split flagged in cycles
445/449 was a display-redaction artifact — at
`5959400e1f409846bf418f3b11eb1c38b9743f84` both
`McpPolicyController.summarizeArguments` and the E test
(`McpServerAndPolicyTest`) carried the star-mask. Android
then landed `ffc5db73fb9de2f0436be61c6483b0cb0ddedc07`
(verified via PAT route this cycle; files
`core/src/main/kotlin/app/linkpoint/core/mcp/McpPolicyController.kt`
+ `core/src/test/kotlin/app/linkpoint/core/McpServerAndPolicyTest.kt`)
harmonizing BOTH sides to the house form
`password=[REDACTED]` / `token=[REDACTED]`, as used by the
BugReportModels sanitizer and ErrorRecoveryManager. Secret
values never enter the audit summary either way.

Decision: canonical form is `[REDACTED]` — not the
star-mask, not `<redacted>`.

Change (Windows):

- `McpRelayPolicy.h`: `summarizeArguments` now redacts
  password/token values (case-insensitive substring) to
  `[REDACTED]`; header and self-test updated
  (`password=[REDACTED]`, `bearerToken=[REDACTED]`,
  `PASSWORD=[REDACTED]`).
- `TestVectorsEPolicy.h`: header records the supersession;
  audit self-test pins exact-equality vectors
  (`action=login_credentials, password=[REDACTED]`,
  `bearerToken=[REDACTED]`, `PASSWORD=[REDACTED]`) plus
  negative checks that neither the star-mask nor
  `<redacted>` appears.

Contract-only, no live WinUI surface claimed.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Not pushed:
Shout-fix re-chain onto pc head `9637acf8` + signer gate
pending (Windows loop owns it).

Catch-up: live WinUI/Filament wiring over base C ABI
(U-67), MSVC compile, push re-chain/signer.
