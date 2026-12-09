package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.AoToggle
import java.util.UUID

/**
 * The bridge side of Android's ViewerHost AO wiring (mirror cycle
 * 339 — D261 as landed in a60b1d1c): owns the per-account AO profile
 * + the [PcAoController], loads on login, resets on disconnect, and
 * live-applies evaluate() diffs to the session.
 *
 * LIVE-APPLY SURFACE (base follow-up resolved in favour of the
 * existing verb — NO new base surface was needed): the base has no
 * `sendAnimations` (Android ViewerSession's name), but it has the
 * equivalent public verb `ViewerSession.sendOwnAnimations(toggles:
 * List<AoToggle>)` — one batched AgentAnimation message, no-op when
 * empty or not connected (ViewerSession.kt ~2252, base-seed
 * f251ca87, read-only this cycle). [toBaseToggles] maps the
 * controller's `(java.util.UUID, start)` pairs onto it; the UUID
 * text round-trips through the canonical hyphenated form.
 *
 * LOCOMOTION FEED (mirror cycle 354 — the cycle-339 gap, closed
 * at contract level): forward/strafe/turn + run come from the
 * joystick dispatch (the bridge's ONLY avatar-movement call site;
 * keyboard WASD moves the orbit camera, never the avatar), built
 * through `buildLocomotionSnapshot` (PcLocomotionSnapshot.kt) so
 * `isRunning = (fast || alwaysRun) && moving` holds per Android's
 * movement publish. isSeated NOW has a source: View3DPanel's
 * `PcSeatedTracker`, fed from scene parenting on the 1 s tick
 * (Android's `followOwnAvatar` — the base exposes
 * `session.scene` + `session.selfId`), so SIT can fire. isFlying
 * is still false — TOGGLE_FLY has no bridge movement surface
 * (Main.kt:4972) and the joystick passes fly=false — so
 * FLY/HOVER/FLY_UP/FLY_DOWN can never fire until a fly actuation
 * lands. isGroundSitting is still false — the SIT_ON_GROUND
 * one-pulse lives in GameControl (`sitOnGround()`), not in the
 * joystick dispatch (gap G354-3). BASE FOLLOW-UP (unchanged):
 * publish a locomotion snapshot from the session (as Android's
 * ViewerSession._locomotion does) so the shells share one feed
 * instead of each building it — until then the bridge feed drives
 * STAND/WALK/RUN/TURN_LEFT/TURN_RIGHT/SIT, and sit/fly animations
 * assigned in the panel are stored, not lost.
 *
 * TWO AOs, ONE AVATAR: the base's Firestorm-style AO engine (26
 * states, AnimationOverridePanel, cycle 52) and this client-side AO
 * both send AgentAnimation toggles for the self avatar. Enabling
 * this AO parks the engine for the session
 * (`setAnimationOverrideEnabled(false)`) so the two never fight;
 * disabling this AO does NOT re-enable the engine — the user owns
 * that from its own tab.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Map the controller's `(assetId, start)` diffs onto the base's batched-send toggles (pure, selftest-pinned). */
fun pcAoToBaseToggles(updates: List<Pair<UUID, Boolean>>): List<AoToggle> =
    updates.map { (assetId, start) -> AoToggle(Uuid.fromString(assetId.toString()), start) }

class PcAoHost(
    private val session: ViewerSession,
    private val accountKey: String,
    private val onRuntime: (PcAoRuntimeState) -> Unit = {},
) {
    private val controller = PcAoController()
    private var lastLocomotion: PcAoLocomotionState = PcAoLocomotionState()

    /** The live profile (loaded from AppConfig at construction / on login). */
    var profile: PcAoProfile = loadProfile()
        private set

    /** The live runtime (what the chip + panel read). */
    var runtime: PcAoRuntimeState = PcAoRuntimeState()
        private set

    private fun loadProfile(): PcAoProfile {
        val text = AppConfig.load().aoProfileText(accountKey)
        return PcAoCodec.decode(text.ifBlank { null })
    }

    private fun saveProfile() {
        val account = AppConfig.load()
        account.withAoProfile(accountKey, PcAoCodec.encode(profile)).save()
    }

    /**
     * Load the stored profile after login (Android ViewerHost :438 —
     * `prefs.loadAoProfile` + evaluate). Also resets the controller,
     * so a reconnect never inherits a stale "playing" belief from a
     * dropped session (the sim stopped those animations).
     */
    fun onLogin() {
        controller.reset()
        profile = loadProfile()
        runtime = PcAoRuntimeState(
            enabled = profile.enabled,
            activeSetId = profile.activeSet().id,
            activeSetName = profile.activeSet().name,
        )
        onRuntime(runtime)
        evaluate(lastLocomotion, System.currentTimeMillis())
    }

    /** Stop any active override cleanly on disconnect (Android ViewerHost :449 + reset()). */
    fun onDisconnected() {
        val stops = controller.reset()
        runtime = PcAoRuntimeState(
            enabled = profile.enabled,
            activeSetId = profile.activeSet().id,
            activeSetName = profile.activeSet().name,
        )
        onRuntime(runtime)
        if (stops.isNotEmpty() && session.state.value == ConnectionState.CONNECTED) {
            session.sendOwnAnimations(pcAoToBaseToggles(stops))
        }
    }

    /** Drive the controller from the latest locomotion (Android ViewerHost.evaluateAoNow, :1634–1645). */
    fun evaluate(locomotion: PcAoLocomotionState, nowMs: Long, forceNextStand: Boolean = false) {
        lastLocomotion = locomotion
        val (updates, newRuntime) = controller.evaluate(profile, locomotion, nowMs, forceNextStand)
        runtime = newRuntime
        onRuntime(newRuntime)
        if (updates.isNotEmpty() && session.state.value == ConnectionState.CONNECTED) {
            session.sendOwnAnimations(pcAoToBaseToggles(updates))
        }
    }

    private fun updateProfile(transform: (PcAoProfile) -> PcAoProfile) {
        val updated = transform(profile)
        profile = updated
        saveProfile()
        if (session.state.value == ConnectionState.CONNECTED) {
            evaluate(lastLocomotion, System.currentTimeMillis())
        } else {
            runtime = PcAoRuntimeState(
                enabled = updated.enabled,
                activeSetId = updated.activeSet().id,
                activeSetName = updated.activeSet().name,
            )
            onRuntime(runtime)
        }
    }

    fun setAoEnabled(enabled: Boolean) {
        if (enabled) {
            // Two AOs, one avatar: park the Firestorm-style engine so
            // it never fights this AO over AgentAnimation toggles.
            runCatching { session.setAnimationOverrideEnabled(false) }
        }
        updateProfile { it.copy(enabled = enabled) }
    }

    fun selectAoSet(setId: String) = updateProfile { profile ->
        if (profile.sets.any { it.id == setId }) profile.copy(activeSetId = setId) else profile
    }

    fun createAoSet(name: String) {
        val clean = name.trim().ifBlank { "AO Set ${profile.sets.size + 1}" }.take(40)
        val newSet = PcAoSet(name = clean)
        updateProfile { it.copy(activeSetId = newSet.id, sets = it.sets + newSet) }
    }

    fun renameAoSet(setId: String, newName: String) {
        val clean = newName.trim().take(40)
        if (clean.isEmpty()) return
        updateProfile { profile ->
            profile.copy(sets = profile.sets.map { if (it.id == setId) it.copy(name = clean) else it })
        }
    }

    fun deleteAoSet(setId: String) = updateProfile { profile ->
        if (profile.sets.size <= 1) return@updateProfile profile
        val remaining = profile.sets.filterNot { it.id == setId }
        val nextActive = if (profile.activeSetId == setId) remaining.first().id else profile.activeSetId
        profile.copy(activeSetId = nextActive, sets = remaining)
    }

    fun updateAoSetOptions(
        setId: String,
        standCycleSeconds: Int? = null,
        randomizeStands: Boolean? = null,
        overrideSits: Boolean? = null,
    ) = updateProfile { profile ->
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id != setId) set
                else set.copy(
                    standCycleSeconds = standCycleSeconds?.coerceIn(5, 600) ?: set.standCycleSeconds,
                    randomizeStands = randomizeStands ?: set.randomizeStands,
                    overrideSits = overrideSits ?: set.overrideSits,
                )
            },
        )
    }

    fun addAnimationToAo(slot: PcAoSlot, item: InventoryItem) {
        val assetId = item.assetId?.let { UUID.fromString(it.toString()) } ?: UUID.fromString(item.id.toString())
        val entry = PcAoAnimEntry(
            itemId = UUID.fromString(item.id.toString()),
            assetId = assetId,
            name = item.name.ifBlank { "Animation" },
        )
        updateProfile { profile ->
            val activeId = profile.activeSet().id
            profile.copy(
                sets = profile.sets.map { set ->
                    if (set.id == activeId) set.withAnimationAdded(slot, entry) else set
                },
            )
        }
    }

    fun removeAnimationFromAo(slot: PcAoSlot, assetId: UUID) = updateProfile { profile ->
        val activeId = profile.activeSet().id
        profile.copy(
            sets = profile.sets.map { set ->
                if (set.id == activeId) set.withAnimationRemoved(slot, assetId) else set
            },
        )
    }

    fun cycleAoStandNow() {
        if (session.state.value == ConnectionState.CONNECTED && profile.enabled) {
            evaluate(lastLocomotion, System.currentTimeMillis(), forceNextStand = true)
        }
    }
}
