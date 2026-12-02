# U-54 Cross-device chat history — Windows bridge (mirror cycle 55)

**Target:** design §14 U-54, CORE LANDED 2026-11-30 (base main `e014f7cc`,
suite 1004). **This leg:** the shell-side remainder — the per-resident CSV
archive + the history UI. Base remote main at cycle start `f251ca87`;
local base-seed `9ab9dd4` **already contains the U-54 core**
(`ChatHistory.kt` blob `37b881dc`, `ChatHistoryClient.kt` blob `5744d2df`,
`ChatHistoryTest.kt` blob `0fa1e04c` — all identical to remote `f251ca87`),
so the bridge compiles against the live local checkout; no snapshot was
needed and none was taken. (The cycle brief's "stale clone lacks U-54"
premise is wrong on this point — the local clone is behind remote main
only in later landings, not in U-54.)

## Core surface pinned (official viewer 26.5.1, `llchatservicehistory` +
`llchatservicehistorycore` @ `cf58687`)

| Core piece | Shell use |
|---|---|
| `ChatHistoryProtocol.LIST_CAP` / `HISTORY_CAP` | Caps-absent empty state reads the live capability map for these two names; the session's sync already consumes them. The shell never touches the caps' HTTP itself. |
| `directConversationId` / `parseTimeUuid` / `formatTimeUuid` / `TimeUuidKey` | Conversation ids, UUIDv1 sort keys, deletion-cutoff ticks. |
| `ChatHistoryCsv` (`HEADER`, `INDEX_HEADER`, `rowToCsv`, `parseCsvRecords`, `rowFromFields`, `quoteCsv`) | The whole archive format — the shell owns the files, the core the format. |
| `sameOccurrence` / `filterDuplicates` / `mergeHistoryRows` / `interleaveHistory` | Dedup + merge + interleave, via `ViewerSession.chatHistoryEntries`. |
| `ChatHistoryStore` (`histories`, `transcriptConsent`, `historySuppressed`, `deletedBeforeTicks`, `applyPage`, `latestServiceKey`, `needsSync`) | The per-login store; the shell sets the three gates and loads archives through `applyPage`. |
| `ViewerSession.chatHistoryEntries(residentId, limit = 200)` | The stitched view: service rows the live flow does not cover, interleaved with this login's live 1:1 messages, oldest-first, `ChatEntry.history = true` on service rows. |
| `ViewerSession.requestChatHistory(residentId)` | Prioritized sync when a conversation is opened (no-op when caps are absent or history is gated off). |
| `ChatEntry.history` | History lines never count as unread and never notify (core-owned). |

Transport discipline (core-owned, not re-implemented here): 2.1 s pacing,
30 s timeout, one retry after 5 s for retryable statuses, 429 → 120 s
gate, hourly list refresh. (The WORK-QUEUE U-54 record says "no HTTP
retries" — the shipped client retries once; the code is authoritative.)

## Bridge mapping

| Shell piece | File / site |
|---|---|
| Per-account archive dir `chat-history-<slug>/` with the viewer's own file names `chat_service_<uuid>.csv`, `chat_service_index.csv`, `chat_service_state.xml` | `ChatHistoryArchive.kt` — `ChatHistoryArchiveStore` |
| Archive read (newest-first; header skipped; bad records dropped; torn tail dropped; rows at/below the cutoff suppressed) / write (oldest-first on disk) | `readArchive` / `writeArchive` / `archiveText` |
| Index write (`filename,agent_id,agent_name,display_name`, CSV-quoted) | `saveAll` + `indexText` / `indexLine` |
| Deletion cutoff (shell-local one-attribute XML; the viewer's exact schema is unverified — only the cutoff value is carried) | `parseStateCutoff` / `stateXml` / `readStateCutoff` / `writeStateCutoff` / `loadStateInto` |
| Transcript consent (`transcript-consent-<slug>.txt`, default TRUE — a missing/corrupt file never silently opts the user out) | `ChatHistoryConsentStore` |
| Post-login load: consent → state → archives (state before archives so the cutoff applies at load) | `Main.kt`, post-login block after the U-53 load |
| Save on logout + window close (synchronous, before `session.logout()` — a collector save could race the process exit) | `Main.kt`, logout handler + `windowClosing` |
| Stitched view in the Messages transcript; history lines dimmed + `[history]` marker | `Main.kt` `renderImTranscript`, `Social.kt` `formatHistoryLine` |
| Honest empty state (consent → muted → caps-absent → no-messages) | `Social.kt` `historyEmptyState` |
| Prioritized sync on conversation open | `Main.kt` `openConversation` + conversation-list selection listener |
| Consent toggle above the conversation list | `Main.kt` `transcriptConsentCheck` |

## Rules the shell honours (core-owned, shell-enforced at the UI)

- **Scope 1:1 direct only.** Group/adhoc rows are validated and ignored
  by the core; the stitched view is only ever opened for a 1:1 partner.
- **Muted residents never sync.** The session's pass fails closed on an
  unloaded mute list and skips muted residents; the UI names the muted
  gate in the empty state instead of claiming no history.
- **Transcript consent gates presentation.** `historyAllowed()` is consent
  && !suppressed; the toggle persists per account and applies live.
- **Caps-absent = nothing fetched.** The local OpenSim grid offers
  neither cap, so the store stays empty, the stitched view is empty,
  an explicit `requestChatHistory` is a no-op, and 0 `PersistentChat`
  URLs are requested (the core's live leg; the shell shows the
  caps-absent line rather than "no messages yet").
- **The archive is a cache, not the source of truth.** A dropped
  connection (no logout) loses the in-memory rows; the service re-serves
  them on the next pass. A missing / torn / unparsable archive never
  fails a login.
- **Archive loads never claim coverage.** Loads apply as non-terminal
  pages; the next live pass still proves coverage.

## Known join assumption (defensive fallback)

`chatHistoryEntries` joins live entries by IM session id, while the old
transcript grouped by partner id. For 1:1 IMs these agree. If the
stitched view ever came back empty while live entries exist,
`stitchedEntriesForRender` falls back to the live list — a stitched
view that knows nothing must never hide a live message. A partial
session-id mismatch (some live entries dropped while others match) is
not guarded; it has no observed trigger.

## Verification

Isolated scratch build (live local base-seed `9ab9dd4` + working tree, own
output dir, all 14 `.deps` jars present, ZERO downloads,
`JAVA_OPTS=-Xmx3g`): compiles clean; selftest **1228/1228 PASS, 0 FAIL**
(1199 + 29 new U-54 checks, all 29 pass). No live-socket tests; the local
OpenSim answers HTTP 404 on `http://127.0.0.1:9000/` (grid listening).
`loadInto` / `saveAll` are compile-verified and their primitives
(read/write/state/index/consent) are selftested; no live login leg exists
in this sandbox. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

## Remainder

- **WinUI 3 position:** the native shell has no history home yet — this
  store + the Messages-tab stitched view are its parity reference. No
  second UI is built here.
- **Delete-history UI:** the cutoff read/write + load suppression land
  here, but no user-facing delete action exists yet — the cutoff stays 0
  until one lands. The state file's schema is shell-local until the
  viewer's is verified.
- **Plaintext-log reconciliation:** out of scope by design (the core has
  no plaintext log; the viewer's legacy minute-window match has nothing
  to plug into here).
- **Live fetch against a grid that offers the caps:** unproven anywhere
  (the server half rests on the protocol tests + the scripted-socket
  session test). The OpenSim leg proves only the caps-absent behaviour.
- **WORK-QUEUE wording:** "no HTTP retries" vs the shipped one-retry rule
  — the code is authoritative; the queue line is stale, not the client.
