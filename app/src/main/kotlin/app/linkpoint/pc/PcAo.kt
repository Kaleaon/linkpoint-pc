package app.linkpoint.pc

import java.util.UUID
import kotlin.random.Random

/**
 * Client-side Animation Overrider (AO) — the D261 surface as LANDED
 * on Android in a60b1d1c (v2.0.0.106, remote Linkpoint-Android head
 * d7557524), mirror cycle 339.
 *
 * Android sources, blob-verified against d7557524 via the Git
 * Database API this cycle (s743 blobs; do not trust the brief alone):
 * - `core/.../tools/PresenceAndAo.kt` blob 983ef37b (455 lines):
 *   AoSlot / AoAnimEntry / AoSet / AoProfile / AoLocomotionState /
 *   AoRuntimeState / ClientAoController / AoCodec.
 * - `ui/WorldAoDrawer.kt` blob 23e1cdb2 (507 lines): the drawer this
 *   bridge's PcAoPanel.kt mirrors (PcAoPanel.kt holds the Swing half).
 * - `data/Prefs.kt` blob 10a46f9e: load/saveAoProfile (lines 593–600),
 *   key `ao_profile_<safeKey>`.
 * - `viewer/ViewerHost.kt` blob a5451036: evaluateAoNow (lines
 *   1634–1645) + the profile-mutation fns (1647–1731), load on login
 *   (:438), reset on disconnect (:449).
 * - `core/.../ViewerSession.kt` blob f43ea556: sendAnimations
 *   (lines 3611–3612).
 *
 * This file is the pure half only (no Swing, no AppConfig, no base
 * import — java.util.UUID + kotlin.random only) so it compiles
 * standalone with kotlinc, like PcTouchJoystick.kt. PcAoHost.kt owns
 * the session send; PcAoPanel.kt owns the Swing UI.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The model, the controller and the codec are verbatim — same
 *   13 slots, same defaults, same line-record format, so a profile
 *   written here decodes on Android and vice versa (pinned by the
 *   selftest codec vectors, mirror of PresenceAndAoTest).
 * - FALL + TYPING are deliberately ABSENT, as on Android: the
 *   design's 9 slots are not the landed shape (s743 §4.2 — 7 of the
 *   design's 9 covered; FALL/TYPING have no landed slot). Do not add
 *   them here; they are a follow-up on the Android side first.
 * - Enabled defaults OFF (Android AoProfile.enabled = false), NOT
 *   the design spec's on. Default set "Default AO", empty slots —
 *   no ZHAO defaults exist on the landed surface.
 * - NO ViewerNotice.Info equivalent: Android's Models.kt is
 *   byte-identical (3 notice variants, no Info); play feedback is
 *   inline ("Playing now" in the drawer row / live subtitle), not a
 *   notice. The bridge does the same.
 * - NO attachment / ZHAO HUD tint, NO floatPanel / drag / minimise:
 *   the landed shape is a drawer, not a registry floating panel
 *   (registry still 32 entries; AO has no registry entry), and the
 *   bridge has no registry model to apply. The WinUI 3 shell owns
 *   its own drawer geometry; the bridge panel is the parity
 *   reference.
 * - Live apply goes through the base's EXISTING batched send
 *   (`ViewerSession.sendOwnAnimations`, PcAoHost.kt) — the base has
 *   NO `sendAnimations` (Android's name); the base equivalent takes
 *   `List<AoToggle>`. No new wire protocol, no invented packet.
 * - The base ALSO has a Firestorm-style AO engine (26 states,
 *   AnimationOverridePanel, cycle 52) — a DIFFERENT AO. The two must
 *   never both drive AgentAnimation toggles: enabling this
 *   client-side AO parks the engine for the session (PcAoHost).
 * - WinUI 3 shell position is SPEC-ONLY this cycle: no WinUI code.
 *   Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Avatar locomotion slots supported by the client-side AO (Android AoSlot, verbatim). */
enum class PcAoSlot(val label: String, val shortLabel: String) {
    STAND("Standing", "Stand"),
    WALK("Walking", "Walk"),
    RUN("Running", "Run"),
    FLY("Flying", "Fly"),
    HOVER("Hovering", "Hover"),
    FLY_UP("Flying Up", "Fly Up"),
    FLY_DOWN("Flying Down", "Fly Down"),
    SIT("Sitting", "Sit"),
    GROUND_SIT("Ground Sit", "Ground Sit"),
    JUMP("Jumping", "Jump"),
    CROUCH("Crouching", "Crouch"),
    TURN_LEFT("Turning Left", "Turn L"),
    TURN_RIGHT("Turning Right", "Turn R"),
    ;

    companion object {
        fun fromKey(raw: String?): PcAoSlot? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** Single animation assigned to a [PcAoSlot] (Android AoAnimEntry, verbatim). */
data class PcAoAnimEntry(
    val itemId: UUID,
    val assetId: UUID,
    val name: String,
)

/** Named collection of locomotion overrides managed by the client-side AO (Android AoSet, verbatim). */
data class PcAoSet(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Default AO",
    val slots: Map<PcAoSlot, List<PcAoAnimEntry>> = emptyMap(),
    val standCycleSeconds: Int = 30,
    val randomizeStands: Boolean = false,
    val overrideSits: Boolean = false,
) {
    fun animationsFor(slot: PcAoSlot): List<PcAoAnimEntry> = slots[slot].orEmpty()

    fun totalAnimationCount(): Int = slots.values.sumOf { it.size }

    fun withAnimationAdded(slot: PcAoSlot, entry: PcAoAnimEntry): PcAoSet {
        val current = slots[slot].orEmpty()
        if (current.any { it.assetId == entry.assetId }) return this
        return copy(slots = slots + (slot to (current + entry)))
    }

    fun withAnimationRemoved(slot: PcAoSlot, assetId: UUID): PcAoSet {
        val updated = slots[slot].orEmpty().filterNot { it.assetId == assetId }
        return if (updated.isEmpty()) {
            copy(slots = slots - slot)
        } else {
            copy(slots = slots + (slot to updated))
        }
    }
}

/** Persisted client-side AO profile (Android AoProfile, verbatim — multiple named sets per account). */
data class PcAoProfile(
    val enabled: Boolean = false,
    val activeSetId: String = DEFAULT_SET_ID,
    val sets: List<PcAoSet> = listOf(PcAoSet(id = DEFAULT_SET_ID, name = "Default AO")),
) {
    fun activeSet(): PcAoSet =
        sets.firstOrNull { it.id == activeSetId } ?: sets.firstOrNull() ?: PcAoSet(id = DEFAULT_SET_ID, name = "Default AO")

    companion object {
        const val DEFAULT_SET_ID = "default_ao"
    }
}

/** Live avatar locomotion snapshot fed into [PcAoController] (Android AoLocomotionState, verbatim). */
data class PcAoLocomotionState(
    val forward: Int = 0,
    val strafe: Int = 0,
    val up: Int = 0,
    val turn: Int = 0,
    val isFlying: Boolean = false,
    val isRunning: Boolean = false,
    val isSeated: Boolean = false,
    val isGroundSitting: Boolean = false,
) {
    fun detectSlot(): PcAoSlot = when {
        isSeated -> PcAoSlot.SIT
        isGroundSitting -> PcAoSlot.GROUND_SIT
        isFlying -> when {
            up > 0 -> PcAoSlot.FLY_UP
            up < 0 -> PcAoSlot.FLY_DOWN
            forward != 0 || strafe != 0 -> PcAoSlot.FLY
            else -> PcAoSlot.HOVER
        }
        up > 0 -> PcAoSlot.JUMP
        up < 0 -> PcAoSlot.CROUCH
        forward != 0 || strafe != 0 -> if (isRunning) PcAoSlot.RUN else PcAoSlot.WALK
        turn > 0 -> PcAoSlot.TURN_LEFT
        turn < 0 -> PcAoSlot.TURN_RIGHT
        else -> PcAoSlot.STAND
    }
}

/** Live UI telemetry for the AO chip + panel (Android AoRuntimeState, verbatim). */
data class PcAoRuntimeState(
    val enabled: Boolean = false,
    val activeSetId: String = PcAoProfile.DEFAULT_SET_ID,
    val activeSetName: String = "Default AO",
    val detectedSlot: PcAoSlot = PcAoSlot.STAND,
    val playingAssetId: UUID? = null,
    val playingName: String? = null,
)

/**
 * Pure, JVM-testable state machine for the client-side Animation
 * Overrider (Android ClientAoController, verbatim). Translates
 * locomotion state changes and stand-cycle intervals into minimal
 * `(assetId, start)` diffs so we never spam redundant packets or
 * leak stuck animations.
 */
class PcAoController(
    private val random: Random = Random.Default,
) {
    private var playingAssetId: UUID? = null
    private var playingName: String? = null
    private var lastSlot: PcAoSlot = PcAoSlot.STAND
    private var standIndex: Int = 0
    private var lastStandSwitchMs: Long = 0L

    fun currentPlayingAssetId(): UUID? = playingAssetId

    /**
     * Evaluate [profile] against [locomotion] at [nowMs] and return any
     * `(assetId to start)` updates required plus the updated
     * [PcAoRuntimeState].
     */
    fun evaluate(
        profile: PcAoProfile,
        locomotion: PcAoLocomotionState,
        nowMs: Long,
        forceNextStand: Boolean = false,
    ): Pair<List<Pair<UUID, Boolean>>, PcAoRuntimeState> {
        val activeSet = profile.activeSet()
        val slot = locomotion.detectSlot()
        lastSlot = slot

        if (!profile.enabled) {
            val stopList = stopCurrent()
            return stopList to PcAoRuntimeState(
                enabled = false,
                activeSetId = activeSet.id,
                activeSetName = activeSet.name,
                detectedSlot = slot,
                playingAssetId = null,
                playingName = null,
            )
        }

        // Smart Sit Override: when sitting on furniture with overrideSits == false, yield to furniture poses.
        if (slot == PcAoSlot.SIT && !activeSet.overrideSits) {
            val stopList = stopCurrent()
            return stopList to PcAoRuntimeState(
                enabled = true,
                activeSetId = activeSet.id,
                activeSetName = activeSet.name,
                detectedSlot = slot,
                playingAssetId = null,
                playingName = null,
            )
        }

        val desired = selectAnimationForSlot(activeSet, slot, nowMs, forceNextStand)
        val updates = ArrayList<Pair<UUID, Boolean>>(2)
        if (desired == null) {
            updates += stopCurrent()
        } else if (desired.assetId != playingAssetId) {
            playingAssetId?.let { prev -> updates += (prev to false) }
            updates += (desired.assetId to true)
            playingAssetId = desired.assetId
            playingName = desired.name
            if (slot == PcAoSlot.STAND) {
                lastStandSwitchMs = nowMs
            }
        }

        return updates to PcAoRuntimeState(
            enabled = true,
            activeSetId = activeSet.id,
            activeSetName = activeSet.name,
            detectedSlot = slot,
            playingAssetId = playingAssetId,
            playingName = playingName,
        )
    }

    /** Stop any active override cleanly (e.g. on disconnect or logout). */
    fun reset(): List<Pair<UUID, Boolean>> = stopCurrent()

    private fun stopCurrent(): List<Pair<UUID, Boolean>> {
        val prev = playingAssetId ?: return emptyList()
        playingAssetId = null
        playingName = null
        return listOf(prev to false)
    }

    private fun selectAnimationForSlot(
        set: PcAoSet,
        slot: PcAoSlot,
        nowMs: Long,
        forceNextStand: Boolean,
    ): PcAoAnimEntry? {
        val candidates = resolveFallbackCandidates(set, slot)
        if (candidates.isEmpty()) return null
        if (slot != PcAoSlot.STAND || candidates.size == 1) {
            return candidates.first()
        }

        val cycleMs = set.standCycleSeconds.coerceIn(5, 600) * 1_000L
        val curIdx = candidates.indexOfFirst { it.assetId == playingAssetId }
        if (curIdx >= 0 && !forceNextStand && (nowMs - lastStandSwitchMs) < cycleMs) {
            return candidates[curIdx]
        }

        val nextIdx = if (set.randomizeStands && candidates.size > 1) {
            var pick = random.nextInt(candidates.size)
            if (pick == curIdx) pick = (pick + 1) % candidates.size
            pick
        } else {
            standIndex = if (curIdx >= 0) (curIdx + 1) % candidates.size else (standIndex % candidates.size)
            standIndex
        }
        lastStandSwitchMs = nowMs
        return candidates[nextIdx]
    }

    private fun resolveFallbackCandidates(set: PcAoSet, slot: PcAoSlot): List<PcAoAnimEntry> {
        val direct = set.animationsFor(slot)
        if (direct.isNotEmpty()) return direct
        return when (slot) {
            PcAoSlot.RUN -> set.animationsFor(PcAoSlot.WALK)
            PcAoSlot.FLY_UP, PcAoSlot.FLY_DOWN -> set.animationsFor(PcAoSlot.FLY).ifEmpty { set.animationsFor(PcAoSlot.HOVER) }
            PcAoSlot.HOVER -> set.animationsFor(PcAoSlot.FLY)
            PcAoSlot.TURN_LEFT, PcAoSlot.TURN_RIGHT -> set.animationsFor(PcAoSlot.STAND)
            else -> emptyList()
        }
    }
}

/**
 * Compact, dependency-free wire codec for persisting [PcAoProfile]
 * (Android AoCodec, byte-identical). Structured line records
 * (`v=1`, `enabled=...`, `active=...`, `set|...`, `anim|...`) — a
 * profile written here decodes on Android and vice versa. The
 * property key is `ao_profile_<accountSlug>` (Android's
 * `ao_profile_<safeKey>`, AppConfig.kt).
 */
object PcAoCodec {
    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n").replace("\r", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    'n' -> sb.append('\n')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(profile: PcAoProfile): String = buildString {
        appendLine("v=1")
        appendLine("enabled=${profile.enabled}")
        appendLine("active=${esc(profile.activeSetId)}")
        for (set in profile.sets) {
            appendLine(
                "set|${esc(set.id)}|${esc(set.name)}|${set.standCycleSeconds}|${set.randomizeStands}|${set.overrideSits}",
            )
            for ((slot, entries) in set.slots) {
                for (entry in entries) {
                    appendLine("anim|${esc(set.id)}|${slot.name}|${entry.itemId}|${entry.assetId}|${esc(entry.name)}")
                }
            }
        }
    }

    fun decode(raw: String?): PcAoProfile {
        if (raw.isNullOrBlank()) return PcAoProfile()
        var enabled = false
        var activeId = PcAoProfile.DEFAULT_SET_ID
        val setOrder = ArrayList<String>()
        val setsById = LinkedHashMap<String, PcAoSet>()

        for (line in raw.lineSequence()) {
            when {
                line.startsWith("enabled=") -> enabled = line.removePrefix("enabled=").trim().toBooleanStrictOrNull() ?: false
                line.startsWith("active=") -> activeId = unesc(line.removePrefix("active="))
                line.startsWith("set|") -> {
                    val parts = line.split('|')
                    if (parts.size >= 6) {
                        val id = unesc(parts[1]).ifBlank { UUID.randomUUID().toString() }
                        val name = unesc(parts[2]).ifBlank { "AO Set" }
                        val cycle = parts[3].toIntOrNull()?.coerceIn(5, 600) ?: 30
                        val rand = parts[4].toBooleanStrictOrNull() ?: false
                        val sits = parts[5].toBooleanStrictOrNull() ?: false
                        setsById[id] = PcAoSet(id = id, name = name, standCycleSeconds = cycle, randomizeStands = rand, overrideSits = sits)
                        setOrder += id
                    }
                }
                line.startsWith("anim|") -> {
                    val parts = line.split('|')
                    if (parts.size >= 6) {
                        val setId = unesc(parts[1])
                        val slot = PcAoSlot.fromKey(parts[2]) ?: continue
                        val itemId = runCatching { UUID.fromString(parts[3]) }.getOrNull() ?: continue
                        val assetId = runCatching { UUID.fromString(parts[4]) }.getOrNull() ?: continue
                        val name = unesc(parts[5]).ifBlank { "Animation" }
                        val existing = setsById[setId] ?: continue
                        setsById[setId] = existing.withAnimationAdded(slot, PcAoAnimEntry(itemId, assetId, name))
                    }
                }
            }
        }

        val sets = setOrder.mapNotNull { setsById[it] }.ifEmpty {
            listOf(PcAoSet(id = PcAoProfile.DEFAULT_SET_ID, name = "Default AO"))
        }
        val resolvedActive = if (sets.any { it.id == activeId }) activeId else sets.first().id
        return PcAoProfile(enabled = enabled, activeSetId = resolvedActive, sets = sets)
    }
}
