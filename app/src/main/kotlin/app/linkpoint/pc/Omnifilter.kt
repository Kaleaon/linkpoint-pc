package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.cmdline.CmdLine
import app.linkpoint.core.filter.FilterLogEntry
import app.linkpoint.core.filter.MessageRule
import app.linkpoint.core.filter.MessageSourceType
import app.linkpoint.core.filter.OmnifilterNotecard
import app.linkpoint.core.filter.OmnifilterRuleSet
import app.linkpoint.core.filter.OmnifilterSettings
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Bridge-app U-65 piece (mirror cycle 30): Omnifilter + CmdLine —
 * the pure model, the per-account stores, the editor validation,
 * and the WinUI 3 position, per
 * hidden_files/u65-omnifilter-spec.md (Session 189, §§0–12).
 * Design §14 U-65; core half LANDED in linkpoint-base remote
 * main 679aebeb (local aeda00d, tree d71b5b92; suite 1306→1362,
 * +56 @Test; LIVE-LEG-OK vs local OpenSim).
 *
 * What U-65 is (spec §0): Firestorm's client-side message rules
 * (match incoming text, replace / drop / auto-reply to script
 * dialogs) and using the chat bar as a command line. The core owns
 * the matcher (`MessageRuleEngine`), the delivery hooks
 * (`ViewerSession` replace-or-drop on ChatFromSimulator + IM
 * dialogs 0/17/19, D65.3), the auto-answer paths (label→index,
 * textbox reply, delay), and the CmdLine interceptor
 * (`sendChatLine` / `runChatCommand`). This file is the bridge
 * side: the editor model, the file stores, the chat-bar dispatch
 * wiring in Main.kt (`say()` gains the CmdLine step after `/lua`),
 * and the Settings rows.
 *
 * What this file is:
 * - The 13 source types the landed core wires (spec §2.2/§3,
 *   D-U65-8): the survey's 14th name `error` has NO enum entry in
 *   the landed core (`MessageSourceType` has 13; ordinal 7
 *   ScriptError is dropped on import) and is NOT rendered as a
 *   checkbox — the editor never offers a type the core cannot
 *   fire. The display names below are the survey's order.
 * - The editor validation (spec §2.2): bad owner UUID and no
 *   source type are REFUSED on save ("Owner must be a UUID or
 *   empty." / "Pick at least one message type."); the editor
 *   warnings are "This rule matches everything." (both fields
 *   empty), "Empty replacement drops the message.", and "This
 *   rule can teleport you." (Button Reply + TP Lure). The two
 *   spec §9 refusals that do NOT apply at the C-ABI layer
 *   (Session 189 sweep) stay editor-side UX guards only: the
 *   landed model has no actionless state (empty `chat_replace`
 *   DROPS on chat/IM paths) and empty `types` means ANY — the
 *   shell never sends a document the core would reject for
 *   those reasons.
 * - The rule-set manager (spec §2.1): "Default" always exists
 *   and cannot be removed (`OmnifilterSettings.withoutRuleSet`
 *   is a no-op for it); deleting the selected set falls back to
 *   "Default"; a set with zero rules is valid.
 * - The filter-log surface (spec §4): the core stores only
 *   (`timestampMs`, `ruleName`, `action`-sentence) and caps at
 *   200 rows, newest last; the Action column shows the core's
 *   sentence VERBATIM (Session 189 sweep — the spec's 4-way
 *   enum is superseded). The sentences, pinned live from
 *   `ViewerSession.kt:5294-5456` at local base aeda00d:
 *   "Dropped <TYPE> from <sender>", "Replaced <TYPE> from
 *   <sender>", "Auto-answered <TYPE> from <sender>: Accept |
 *   Decline", "Auto-answered dialog from <name> with '<label>'",
 *   "Auto-answered textbox dialog from <name> on channel <n>",
 *   "Suppressed LoadURL offer from <sender>", "Auto-answered
 *   group notice attachment from <name>: Accept | Decline",
 *   "Reply blocked by enforcement: <reason>", "No button
 *   '<label>' on dialog from <name>; dialog shown". A dropped
 *   line appears in the log even though it never reaches chat
 *   (D-U65-10). The log is session-scoped (cleared on logout)
 *   and never persisted; the file holds rules, never the log.
 * - The CmdLine word table (spec §6.2): the 20 v1 words the
 *   core wires (`CmdLine.Command`, `runChatCommand`), in
 *   dispatch order, plus the deferred words (D65.14) that fall
 *   through to chat — `rezplat`, `/media`, `/music`, `/zoffset*`,
 *   `trkpos`, the take/package family, camera bookmarks
 *   (no shipped default word, D65.9). `dd` clamps 16..1024 m
 *   via AgentUpdate (D65.10); `bw` clamps 50..3000 KBPS via
 *   AgentThrottle (D65.11) — the CORE enforces both
 *   (`ViewerSession.setDrawDistance` / `setBandwidthKbps`);
 *   the helpers below mirror the bounds for the selftest and
 *   the editor, they never re-decide them. Consumed reports go
 *   out as `system()` lines (D65.13); channel-0 only (D65.15).
 * - The stores (spec §8, D65.1 split): core owns the FORMAT,
 *   shell owns the FILE. `omnifilter.xml` is the core's
 *   `# linkpoint-omnifilter` v1 LLSD (`OmnifilterSettings`
 *   serialize/parse); `cmdline.txt` is the core's
 *   `# linkpoint-cmdline` v1 (`CmdLineSettings`). Both are
 *   per-account files next to the app (the U-62/U-63 precedent;
 *   the spec's per-machine-vs-per-account question O-U65-6 stays
 *   open — the bridge follows the per-account precedent and
 *   says so). A corrupt file fails safe to OFF via the core's
 *   tolerant parse (`OmnifilterSettings.parse` returns DEFAULT);
 *   the corrupt file is left on disk, never deleted, never
 *   silently repaired (spec §8). The notecard path (§2.3) is
 *   the inventory interchange format: `[Omnifilter] <name>`,
 *   header + version ≤ 4, duplicate names rejected
 *   (`ViewerSession.importOmnifilterRuleSet`); the bridge
 *   editor pastes a notecard BODY (there is no inventory
 *   notecard picker in the bridge — that picker is WinUI-only,
 *   inventory-screen-spec §2) and exports by showing the body
 *   text to copy.
 * - The M2 ship shape (spec §7, D-U65-1/D-U65-4): in M2 nothing
 *   Omnifilter/CmdLine exists in the WinUI shell — no floater,
 *   no filter log, no CmdLine words (typed words are sent as
 *   chat). The two Settings rows are the only M2-visible pieces,
 *   visible-but-disabled with the honest lines below. The bridge
 *   rows are LIVE (the core has landed) — the section carries
 *   both lines so the M2 position and the bridge-live position
 *   are never confused.
 *
 * C-ABI POSITION (recorded, not invented — Session 189
 * pre-stage `u65-cabi-claim-prestage.md`, §§0–7): 5 getters
 * (`lp_omnifilter_json`, `lp_omnifilter_log_json`,
 * `lp_omnifilter_capabilities_json`,
 * `lp_omnifilter_settings_text`, `lp_cmdline_json`) + 3 actions
 * (`lp_omnifilter_set_rules`, `lp_omnifilter_load_text`,
 * `lp_cmdline_set_enabled`), 0 events — 8 names, freeze
 * 152→160 standalone / 166→174 standing order, home
 * STANDALONE, after the U-63 C-ABI claim / before the U-68
 * C-ABI claim. D-U65-C1: the RIDES scan is OVERTURNED — the
 * engine is core-side and the bridge rides the core directly
 * (it builds against base), so no C-ABI call crosses the
 * bridge; the C++ shell still needs the boundary. D-U65-C4:
 * `lp_teleport_to_person` DROPPED (`tp2` is live in-core via
 * nearby + `teleportHere`). D-U65-C6: rule-object schema = the
 * landed three reply fields, no action enum, array order =
 * user order, 13 source strings. D-U65-C7: log entry gains type
 * + detail; the action stays the core sentence. D-U65-C8: file
 * round-trip names. D-U65-C9: CmdLine toggle pair. D-U65-C10:
 * import/export DEFERRED to a follow-up claim. D-U65-C12:
 * refusals narrowed ("actionless" + "no source type" struck).
 *
 * What this file is NOT — the honest gaps, stated plainly:
 * - NOT the WinUI 3 editor floater, filter-log tab, or
 *   Settings rows. Those are spec-only (spec §§2/4/7); the
 *   bridge dialog in `OmnifilterEditor.kt` is the parity
 *   reference the WinUI floater translates at M3. The WinUI 3
 *   native shell stays SPEC-ONLY — no MSVC/WinUI compile
 *   exists in this sandbox. Everything is labelled
 *   UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 * - NOT a matcher re-implementation. Matching lives only in
 *   the core (`MessageRuleEngine`); this file never matches a
 *   message, never reorders rules, never deduplicates on load.
 * - NOT the auto-answer engine. The core answers (label→index,
 *   textbox, delay, RLVa gate `check("omnifilter-reply")` fail
 *   closed); the bridge only renders the log the core writes.
 * - NOT the TP Request hook (D65.4): dialog 26 has no v1 hook —
 *   a TP-request-only rule cannot fire yet. NOT ScriptError
 *   (D65.2/D-U65-8). NOT the deferred take/package, `/media`,
 *   `/music`, `rezplat`, `/zoffset*`, `trkpos` words (D65.14).
 * - NOT the per-minute auto-reply cap (G-U65-12 — the survey
 *   gives no number; the claim pins it from Firestorm source),
 *   NOT the 362395 echo (G-U65-14 — default owed), NOT the
 *   CmdLine word case-sensitivity pin (G-U65-9 — the spec
 *   defaults to exact match; the core matches exactly).
 * No open item from spec §11 is decided here (O-U65-1–O-U65-6).
 */

/** The 13 source types the landed core wires (spec §2.2/§3, D-U65-8), in the survey's order, with their editor labels. */
val OMNIFILTER_SOURCE_TYPES: List<Pair<MessageSourceType, String>> = listOf(
    MessageSourceType.LOCAL_CHAT to "Local Chat",
    MessageSourceType.INSTANT_MESSAGE to "IM",
    MessageSourceType.GROUP_CHAT to "Group Chat",
    MessageSourceType.NOTICE to "Notice",
    MessageSourceType.INVITE to "Invite",
    MessageSourceType.OBJECT_CHAT to "Obj. Chat",
    MessageSourceType.OBJECT_IM to "Object IM",
    MessageSourceType.DIALOG to "Dialog",
    MessageSourceType.OFFER to "Offer",
    MessageSourceType.FRIENDSHIP to "Friendship",
    MessageSourceType.TP_LURE to "TP Lure",
    MessageSourceType.TP_REQUEST to "TP Request",
    MessageSourceType.LOAD_URL to "Load URL",
)

/** The snake_case source strings the landed core uses (spec §9.1, Session 189 sweep) — the 13, never `error`. */
fun omnifilterSourceSnakeCase(type: MessageSourceType): String = when (type) {
    MessageSourceType.LOCAL_CHAT -> "local_chat"
    MessageSourceType.INSTANT_MESSAGE -> "im"
    MessageSourceType.GROUP_CHAT -> "group_chat"
    MessageSourceType.NOTICE -> "notice"
    MessageSourceType.INVITE -> "invite"
    MessageSourceType.OBJECT_CHAT -> "obj_chat"
    MessageSourceType.OBJECT_IM -> "object_im"
    MessageSourceType.DIALOG -> "dialog"
    MessageSourceType.OFFER -> "offer"
    MessageSourceType.FRIENDSHIP -> "friendship"
    MessageSourceType.TP_LURE -> "tp_lure"
    MessageSourceType.TP_REQUEST -> "tp_request"
    MessageSourceType.LOAD_URL -> "load_url"
}

/** The M2 honest lines (spec §7, verbatim) — the only M2-visible pieces, visible-but-disabled. */
const val OMNIFILTER_M2_HONEST_LINE = "Message rules arrive with the U-65 core."
const val CMDLINE_M2_HONEST_LINE = "Chat commands arrive with the U-65 core."

/** The bridge-live line: the core has landed, so these rows are live here — the WinUI M2 position is the line above. */
const val OMNIFILTER_BRIDGE_LIVE_LINE =
    "Live in this bridge build — the WinUI 3 shell shows these rows visible-but-disabled in M2 (spec §7, D-U65-1/D-U65-4)."

/** The FILTER button's disabled line (spec §1.1) — shown when the core has no rule surface yet; the core has landed, so the bridge never shows it. */
const val FILTER_BUTTON_NO_CORE_LINE = "Message rules arrive with the U-65 core."

/** The corrupt-file status line (spec §8, verbatim): the corrupt file is left on disk, never deleted, never silently repaired. */
const val OMNIFILTER_CORRUPT_FILE_LINE = "Message rules could not be read — starting empty."

/** The empty-editor line (spec §2.1). */
const val OMNIFILTER_NO_RULE_SELECTED_LINE = "Pick a rule to edit, or add one."

/** The editor's TP-lure warning (spec §5.2): in the editor, not a confirm — the user wrote the rule, the rule fires. */
const val OMNIFILTER_TELEPORT_WARNING = "This rule can teleport you."

/** The editor's empty-replacement line (spec §2.2): a drop is never a surprise. */
const val OMNIFILTER_EMPTY_REPLACEMENT_LINE = "Empty replacement drops the message."

/** The editor's match-everything warning (spec §2.2). */
const val OMNIFILTER_MATCHES_EVERYTHING_LINE = "This rule matches everything."

/** The editor's empty-textbox-reply hint (spec §2.2): submitted-blank differs from ignored. */
const val OMNIFILTER_EMPTY_TEXT_REPLY_LINE = "Empty submits blank (not Ignore)."

/** The editor's sender-regex hint (spec §2.2, K-U65-4): sender regex is a FULL match. */
const val OMNIFILTER_SENDER_REGEX_HINT = "Regex matches the whole sender name."

/** The editor's content-regex hint (spec §2.2, K-U65-4): content regex is a partial/search match. */
const val OMNIFILTER_CONTENT_REGEX_HINT = "Regex matches anywhere in the message."

/** The editor's button-reply hint (spec §2.2): the match is against a dialog button label. */
const val OMNIFILTER_BUTTON_REPLY_HINT = "Matches a dialog button label."

/** The CmdLine `dd` bounds the core enforces (D65.10): 16..1024 m, via AgentUpdate. */
const val CMDLINE_DD_MIN_METERS: Float = 16f
const val CMDLINE_DD_MAX_METERS: Float = 1024f

/** The CmdLine `bw` bounds the core enforces (D65.11): 50..3000 KBPS, via AgentThrottle. */
const val CMDLINE_BW_MIN_KBPS: Int = 50
const val CMDLINE_BW_MAX_KBPS: Int = 3000

/** Mirrors the core's clamp for the selftest and the editor; the core (`ViewerSession.setDrawDistance`) is the authority. */
fun clampDrawDistanceMeters(meters: Float): Float = meters.coerceIn(CMDLINE_DD_MIN_METERS, CMDLINE_DD_MAX_METERS)

/** Mirrors the core's clamp for the selftest and the editor; the core (`ViewerSession.setBandwidthKbps`) is the authority. */
fun clampBandwidthKbps(kbps: Int): Int = kbps.coerceIn(CMDLINE_BW_MIN_KBPS, CMDLINE_BW_MAX_KBPS)

/**
 * The 20 v1 CmdLine words the core wires (`CmdLine.Command`,
 * spec §6.2 Group A), in dispatch order (first word-match wins
 * on a word collision).
 */
val CMDLINE_V1_WORDS: List<String> = CmdLine.Command.entries.map { it.defaultWord }

/** The deferred words (D65.14) — typed, they fall through to chat (D-U65-4); the composer never blocks them. */
val CMDLINE_DEFERRED_WORDS: List<Pair<String, String>> = listOf(
    "rezplat" to "no object-rez verb exists in core",
    "/media" to "no parcel-media set verb exists in core",
    "/music" to "no parcel-audio set verb exists in core",
    "/zoffset" to "no avatar z-offset verb exists in core",
    "trkpos" to "no map-tracking surface exists in core",
    "ztake" to "bulk inventory work, later if at all",
    "mtake" to "bulk inventory work, later if at all",
    "ktake" to "bulk inventory work, later if at all",
    "zdrop" to "bulk inventory work, later if at all",
    "kcopy" to "bulk inventory work, later if at all",
    "kpackage" to "bulk inventory work, later if at all",
    "cpackage" to "bulk inventory work, later if at all",
    "lpackage" to "bulk inventory work, later if at all",
)

/** The reply-delay slider steps (spec §2.2, T14): 31 values, 0.0–3.0 s in 0.1 s steps; 3.1 is refused by the slider. */
fun omnifilterDelaySteps(): List<Double> = (0..30).map { it / 10.0 }

/** The delay a slider value carries, in ms (the model's unit, clamped 0..3000). */
fun omnifilterDelayMs(seconds: Double): Int = (seconds * 1000).toInt().coerceIn(0, 3000)

/** The "Aa" checkbox means CASE SENSITIVE when checked (K-U65-3) — the stored flag is the inverse. */
fun caseSensitiveFromAaChecked(aaChecked: Boolean): Boolean = aaChecked

/** New rules default to case-insensitive substring on both fields (survey). */
fun newOmnifilterRule(name: String = "", order: Int = 0): MessageRule = MessageRule(
    name = name,
    enabled = true,
    order = order,
    sender = "",
    senderMatch = app.linkpoint.core.filter.FieldMatchKind.SUBSTRING,
    senderCaseInsensitive = true,
    content = "",
    contentMatch = app.linkpoint.core.filter.FieldMatchKind.SUBSTRING,
    contentCaseInsensitive = true,
)

/** Parses an owner-UUID field: empty means any owner; anything else must be a UUID (spec §2.2). */
fun parseOwnerUuid(text: String): Uuid? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    return runCatching { Uuid.fromString(trimmed) }.getOrNull()
}

/**
 * Editor-side save refusal (spec §2.2): bad owner UUID, or no
 * source type checked. Returns the error line, or null when the
 * rule may be saved. The core's own refusals are narrower
 * (Session 189): the landed model has no actionless state and
 * empty `types` means ANY, so those two never refuse here.
 */
fun validateOmnifilterRule(ownerText: String, types: Set<MessageSourceType>): String? {
    val trimmed = ownerText.trim()
    if (trimmed.isNotEmpty() && runCatching { Uuid.fromString(trimmed) }.isFailure) {
        return "Owner must be a UUID or empty."
    }
    if (types.isEmpty()) return "Pick at least one message type."
    return null
}

/** Editor warnings for a rule (spec §2.2/§5.2) — shown, never refusing. */
fun omnifilterRuleWarnings(rule: MessageRule): List<String> {
    val out = mutableListOf<String>()
    if (rule.sender.isEmpty() && rule.content.isEmpty()) out += OMNIFILTER_MATCHES_EVERYTHING_LINE
    if (rule.chatReplace.isEmpty() && rule.buttonReply.isEmpty() && rule.textBoxReply.isEmpty()) {
        // An all-empty rule on a chat/IM path drops the line — the
        // drop is the action, and the editor says so (spec §2.2).
        out += OMNIFILTER_EMPTY_REPLACEMENT_LINE
    }
    if (rule.buttonReply.isNotEmpty() && MessageSourceType.TP_LURE in rule.types) out += OMNIFILTER_TELEPORT_WARNING
    return out
}

/** What a rule does on a chat/IM path (core `filterInboundChat`): empty replacement DROPS, anything else REPLACES. */
enum class ChatPathAction { DROP, REPLACE }

fun omnifilterChatPathAction(rule: MessageRule): ChatPathAction =
    if (rule.chatReplace.isEmpty()) ChatPathAction.DROP else ChatPathAction.REPLACE

/** The delivered line for a replace (core `filterInboundChat`, T11, verbatim format). */
fun omnifilterReplacementLine(replacement: String): String = "Omnifilter Replacement: [$replacement]"

/**
 * What a textbox dialog submits (core `maybeAutoAnswerScriptDialog`):
 * an empty reply submits boolean `true`, so submitted-blank differs
 * from ignored (T13) — the editor hints it, the core sends it.
 */
fun omnifilterTextboxSubmitValue(rule: MessageRule): String =
    if (rule.textBoxReply.isEmpty()) "true" else rule.textBoxReply

/** The rule-list row (spec §2.1): enable state + needle summary truncated at 48 chars. */
fun omnifilterRuleSummary(rule: MessageRule): String {
    val name = rule.name.ifEmpty { "Untitled rule" }
    val needle = "${rule.sender} / ${rule.content}".take(48)
    // The editor keeps the one-action invariant (choosing an action
    // clears the other two reply fields), so the priority below is
    // exact: button reply, then chat replace, else text-box reply
    // (including a blank one — submitted-blank, T13).
    val action = when {
        rule.buttonReply.isNotEmpty() -> "REPLY"
        rule.chatReplace.isNotEmpty() -> "REPLACE"
        else -> "TEXT REPLY"
    }
    return "$name — $needle [$action]"
}

/** "Default" always exists and cannot be removed (spec §2.1; `OmnifilterSettings.withoutRuleSet` is a no-op for it). */
fun canDeleteRuleSet(name: String): Boolean = name != OmnifilterSettings.DEFAULT_SET_NAME

/** Adds a rule set (replaces one of the same name); "Default" is never lost. Pure; covered by --selftest. */
fun addOmnifilterRuleSet(settings: OmnifilterSettings, set: OmnifilterRuleSet): OmnifilterSettings =
    settings.withRuleSet(set)

/** Renames a rule set; "Default" cannot be renamed away (the name is the set's identity — renaming it creates a new set). */
fun renameOmnifilterRuleSet(settings: OmnifilterSettings, oldName: String, newName: String): OmnifilterSettings {
    if (oldName == OmnifilterSettings.DEFAULT_SET_NAME) return settings
    val set = settings.ruleSets.firstOrNull { it.name == oldName } ?: return settings
    val renamed = OmnifilterRuleSet(newName, set.rules)
    val without = settings.withoutRuleSet(oldName)
    val selected = if (settings.selectedRuleSet == oldName) newName else settings.selectedRuleSet
    return without.withRuleSet(renamed).copy(selectedRuleSet = selected)
}

/** Deletes a rule set; deleting the selected set falls back to "Default" (spec §2.1). Pure; covered by --selftest. */
fun deleteOmnifilterRuleSet(settings: OmnifilterSettings, name: String): OmnifilterSettings {
    val without = settings.withoutRuleSet(name)
    if (without.ruleSets.size == settings.ruleSets.size) return settings
    val selected = if (settings.selectedRuleSet == name) OmnifilterSettings.DEFAULT_SET_NAME else settings.selectedRuleSet
    return without.copy(selectedRuleSet = selected)
}

/** A notecard import would be rejected: a set of that name already exists (core `importOmnifilterRuleSet`, spec §2.3). */
fun omnifilterImportWouldDuplicate(settings: OmnifilterSettings, name: String): Boolean =
    settings.ruleSets.any { it.name == name }

/** The notecard name for a rule set (spec §2.3): `[Omnifilter] <name>`. The shell does NOT reproduce the "Omnifiler" typo (K-U65-5). */
fun omnifilterNotecardName(setName: String): String = OmnifilterNotecard.notecardName(setName)

/** One filter-log row (spec §4): local HH:mm:ss, the rule's name, the core's action sentence verbatim. */
private val FILTER_LOG_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

fun formatFilterLogEntry(entry: FilterLogEntry): String {
    val time = LocalTime.ofInstant(Instant.ofEpochMilli(entry.timestampMs), ZoneId.systemDefault()).format(FILTER_LOG_TIME_FORMAT)
    return "$time  ${entry.ruleName}  ${entry.action}"
}

/** The filter log shows at most 200 rows (spec §4, core cap) — newest last. */
fun filterLogView(entries: List<FilterLogEntry>): List<FilterLogEntry> = entries.takeLast(200)

/**
 * The capabilities JSON (spec §7/§8, proposed-only getters
 * `lp_omnifilter_capabilities_json` + the settings keys
 * `omnifilter` / `cmdline` in `lp_settings_capabilities_json`):
 * one key per toggle, false in M2, true at the U-65 milestone
 * with a live session. Pure; covered by --selftest.
 */
fun u65CapabilitiesJson(omnifilter: Boolean = false, cmdline: Boolean = false): String =
    "{ \"omnifilter\": $omnifilter, \"cmdline\": $cmdline }"

/**
 * The C-ABI surface this bridge piece rides (Session 189
 * pre-stage §5): 5 getters + 3 actions, 0 events — 8 names,
 * freeze 152→160 standalone / 166→174 standing order, home
 * STANDALONE, after U-63 C-ABI / before U-68 C-ABI. The bridge
 * calls the core directly (D-U65-C1: RIDES overturned), so these
 * names are the WinUI shell's boundary, not a bridge call —
 * listed here so the bridge and the shell agree on the count.
 */
val U65_CABI_GETTERS: List<String> = listOf(
    "lp_omnifilter_json",
    "lp_omnifilter_log_json",
    "lp_omnifilter_capabilities_json",
    "lp_omnifilter_settings_text",
    "lp_cmdline_json",
)
val U65_CABI_ACTIONS: List<String> = listOf(
    "lp_omnifilter_set_rules",
    "lp_omnifilter_load_text",
    "lp_cmdline_set_enabled",
)
const val U65_CABI_FREEZE_STANDALONE_FROM: Int = 152
const val U65_CABI_FREEZE_STANDALONE_TO: Int = 160
const val U65_CABI_FREEZE_STANDING_FROM: Int = 166
const val U65_CABI_FREEZE_STANDING_TO: Int = 174

/**
 * The WinUI 3 position for U-65 (spec-only — no MSVC/WinUI
 * compile in this sandbox; UNVERIFIED-ON-WINDOWS until Joe runs
 * it on his PC): the editor floater (MESSAGE RULES · OMNIFILTER,
 * 720×560 reference, spec §2), the FILTER LOG tab (spec §4,
 * polled `lp_omnifilter_log_json` on a 1 s timer while open),
 * the Settings · 4030 rows (spec §7, visible-but-disabled in
 * M2), the composer pipeline (§6.1: trim → `/lua` → chat-type
 * triggers → gesture expansion → CmdLine → chat), and the
 * `omnifilter.xml` store (spec §8, 5 s dirty timer + on-close
 * save). The bridge dialog (`OmnifilterEditor.kt`) is the parity
 * reference the WinUI floater translates at M3.
 */
const val WINUI_U65_POSITION: String =
    "WinUI 3 spec-only (spec §§2/4/6/7/8): editor floater MESSAGE RULES · OMNIFILTER + FILTER LOG tab + Settings · 4030 rows + composer pipeline + omnifilter.xml — UNVERIFIED-ON-WINDOWS until Joe runs it on his PC."

/** The shell's per-account Omnifilter file, next to the app (the U-62/U-63 precedent; O-U65-6 stays open). */
object OmnifilterStore {
    const val FILE_PREFIX = "omnifilter-"
    const val FILE_SUFFIX = ".xml"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    /** The raw file text for `session.loadOmnifilterSettings` (null when missing/unreadable — the core then loads defaults, OFF). */
    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()

    /** Missing or unreadable settings fail safe to the core default (OFF, "Default", zero rules). No file is created by a load. */
    fun loadSettings(gridKey: String, username: String, dir: File = appDir()): OmnifilterSettings {
        val text = readText(gridKey, username, dir) ?: return OmnifilterSettings.DEFAULT
        return OmnifilterSettings.parse(text)
    }

    fun saveSettings(settings: OmnifilterSettings, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(gridKey, username, dir), settings.serialize()) }
    }
}

/** The shell's per-account CmdLine file, next to the app (the U-62/U-63 precedent). */
object CmdLineStore {
    const val FILE_PREFIX = "cmdline-"
    const val FILE_SUFFIX = ".txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    /** The raw file text for `session.loadCmdLineSettings` (null when missing/unreadable — the core then loads defaults, ON). */
    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()

    /** Missing or unreadable settings fail safe to the core default (ON, the 20 shipped words). No file is created by a load. */
    fun loadSettings(gridKey: String, username: String, dir: File = appDir()): app.linkpoint.core.cmdline.CmdLineSettings {
        val text = readText(gridKey, username, dir) ?: return app.linkpoint.core.cmdline.CmdLineSettings.DEFAULT
        return app.linkpoint.core.cmdline.CmdLineSettings.parse(text)
    }

    fun saveSettings(settings: app.linkpoint.core.cmdline.CmdLineSettings, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(gridKey, username, dir), settings.serialize()) }
    }
}
