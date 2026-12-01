package app.linkpoint.pc

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Smooth asset streaming, priority + LOD — the STREAMING/PRIORITY half
 * of U-69 (`u69-asset-streaming-spec.md`, session 180; survey Apple
 * session 342; design §14 U-69 `:2346-2380`). Mirror cycle 28.
 *
 * The LOD half is NOT this file — the resolver, the LOD Settings
 * section and the debug overlay live in `MeshLod.kt` / `LodUi.kt`
 * (mirror cycles 13/14) and are cross-referenced here only through
 * the T15 resolver cross-check. This file is the streaming half only:
 * the priority model as the UI sees it (§2), the Diagnostics
 * STREAMING detail card's snapshot + honesty rules (§3), the
 * on-demand fetch contract (§4), the frame-budget pump arithmetic
 * (§5.1), discard refinement as a fetch decision (§5.2), and the
 * cache/bandwidth follow-ups as labelled non-surfaces (§5.3).
 *
 * Everything here is pure and covered by `--selftest`; the Swing
 * controls live in `Main.kt` (a labels-only Settings section — the
 * spec adds NO Settings rows, §6) and the WinUI 3 surfaces
 * (Diagnostics · 5020 card, Settings NETWORK pointer, Cache rows,
 * M3 streaming pill) stay spec-only for the native shell.
 *
 * Honesty spine (D-U69-4/D-U69-5): the shell displays the base's
 * numbers and never computes a priority, sorts a queue, or simulates
 * a pump in M2; where the base has no numbers yet, the card says so
 * ("—", never a zero that means "measured zero"); no rate, no ETA,
 * no percentage anywhere — bytes this session only. The base half
 * does not exist yet (U-69 core: 0 `updatePriority` / `virtualSize`
 * / `BOOST_` hits in commonMain at base 3062b74; `TextureFetcher`
 * + `SculptFetcher` unwired, K-U69-1; the base claim is pre-staged
 * only, session 169, gated — NO base work in this cycle, NO
 * WORK-QUEUE claim). The §8 C-ABI names (`lp_streaming_json`,
 * `lp_streaming_capabilities_json`, `lp_streaming_fetch_now`,
 * `lp_streaming_tick`) are PROPOSALS ONLY here — recorded, never
 * frozen, never called; the freeze stands at 152.
 *
 * M3 live shape (§7 — SPEC-ONLY in the WinUI shell, recorded here,
 * not built): the streaming pill "STREAMING n pending" over the 3D
 * viewport, tap → Diagnostics · 5020; the renderer calls
 * `lp_streaming_tick()` once per frame beside `lp_motion_tick()`;
 * on-demand drag-drop / double-click under the D-U69-2 cap. This
 * bridge builds no second console for it.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile
 * exists in this sandbox; the WinUI 3 streaming card is the M2
 * follow-up.
 */

/** The Diagnostics STREAMING detail card's LCARS tag (spec §3.1 — spec-assigned, not a canonical screen code). */
const val STREAMING_CARD_TAG = "[NET-03-STRM]"

/** The Diagnostics STREAMING detail card's title (spec §3.1). */
const val STREAMING_CARD_TITLE = "ASSET STREAMING"

/** The Diagnostics staleness rule, applied to the card (spec §3.2, T17): a snapshot older than 10 s shows "—" on every row. */
const val STREAMING_STALENESS_SECONDS = 10

/** The texture gate's slot count (`TextureFetcher` `Semaphore(2)`, base `TextureData.kt:77-79`). */
const val TEXTURE_GATE_SLOTS = 2

/** The on-demand cap (D-U69-2): 1 of the texture gate's 2 slots, so the scene queue always keeps ≥ 1 slot (T6). */
const val ON_DEMAND_CAP = 1

/** The honest-limit sentence, verbatim where shown (spec §4 — do not paraphrase, do not soften). */
const val STREAMING_ON_DEMAND_HONEST_LIMIT =
    "On-demand fetch jumps the queue; it cannot make the grid serve faster."

/** The Settings NETWORK pointer sentence (spec §9 — the bandwidth row's honest line gains this one sentence, no new control). */
const val STREAMING_NETWORK_POINTER_LINE =
    "Maximum Bandwidth stays DISABLED — the streaming card on Diagnostics · 5020 shows the queue until the bandwidth-adaptation claim lands."

/** The Cache screen pointer sentence (spec §9 — pointer only, no row change). */
const val STREAMING_CACHE_POINTER_LINE =
    "Streaming priority for these rows is the U-69 surface; the rows themselves stay NOT CONNECTED until their fetchers are wired."

/** The frame-budget row's honest line while the pump is unlanded (spec §3.1, verbatim). */
const val STREAMING_BUDGET_NOT_CONNECTED_LINE =
    "Frame-budget pump arrives with the priority queue (U-69 base claim)"

/** The U-60 gate line (spec §3.2, T10 — the line follows the landed option name if U-60 names it differently, O-U69-2). */
const val STREAMING_GATE_LINE = "Asset fetching off (text mode — U-60)"

/** The settings-spec §8 capabilities key for the streaming surface (spec §9 — false until the priority queue lands). */
const val STREAMING_CAPABILITIES_KEY = "streaming"

/**
 * Boost classes (D-U69-1): shell-side ordering labels until the
 * landing pins the official `EBoostLevel` enum (G-U69-1 — the enum
 * is unpinned, `llgltexture.h` 404'd in the survey). ON_DEMAND >
 * AVATAR > UI > WORLD. Boost breaks ties; it never overrides
 * virtual size (T3). These are display labels, not wire values.
 */
enum class StreamingBoost(val rank: Int) {
    WORLD(0),
    UI(1),
    AVATAR(2),
    ON_DEMAND(3),
}

/** The kind of a queued asset, as the §8.1 snapshot reports it. */
enum class StreamingAssetKind { TEXTURE, MESH, MATERIAL, SCULPT }

/**
 * Virtual size (spec §2, F342.2): the on-screen pixel area — a
 * texture's drawn width × drawn height. Distance + size are already
 * folded into the one number; the shell never computes a separate
 * "distance priority". Non-positive inputs are not areas: they
 * coerce to 0 (T11 — virtual size 0 is lowest priority, never a drop).
 */
fun virtualSize(drawnWidthPx: Int, drawnHeightPx: Int): Long =
    maxOf(0, drawnWidthPx).toLong() * maxOf(0, drawnHeightPx).toLong()

/**
 * Distance scaling (T2): at twice the distance the projected area
 * quarters (1/d²). [distanceRatio] is the new distance over the old
 * one; a non-positive ratio is not a distance change and returns the
 * base size unchanged.
 */
fun virtualSizeAtDistance(baseVirtualSize: Long, distanceRatio: Double): Long {
    if (distanceRatio <= 0.0 || !distanceRatio.isFinite()) return maxOf(0L, baseVirtualSize)
    return (maxOf(0L, baseVirtualSize) / (distanceRatio * distanceRatio)).toLong()
}

/**
 * Queue order (spec §2, T1/T3/T8): the larger virtual size wins;
 * boost breaks ties only — a world texture at 262,144 px outranks
 * an avatar texture at 65,536 px, and an avatar texture at 65,536 px
 * outranks a world texture at 65,536 px. Returns 1 when `a`
 * outranks `b`, -1 when `b` outranks `a`, 0 when they tie on both.
 * Arrival order never enters the comparison (T1 — queue order beats
 * arrival order and beats asset size).
 */
fun compareStreamingPriority(
    aSize: Long,
    aBoost: StreamingBoost,
    bSize: Long,
    bBoost: StreamingBoost,
): Int = when {
    aSize != bSize -> if (aSize > bSize) 1 else -1
    aBoost.rank != bBoost.rank -> if (aBoost.rank > bBoost.rank) 1 else -1
    else -> 0
}

/**
 * Discard levels (spec §5.2, T4): discard is halving per level —
 * 1024 → 512 is 1 level, → 256 is 2, → 128 is 3; 2048 → 512 is 2.
 * A discard is a level count, never a pixel count. A target at or
 * above the source needs no discard (0); non-positive inputs are 0.
 */
fun discardLevel(fromPx: Int, toPx: Int): Int {
    if (fromPx <= 0 || toPx <= 0 || toPx >= fromPx) return 0
    var levels = 0
    var size = fromPx
    while (size > toPx) {
        size = (size + 1) / 2
        levels++
    }
    return levels
}

/**
 * Frame-budget arithmetic (spec §5.1, T5): how many requests one
 * pump serves at [budgetMs] with [msPerRequest] per request — 8 ms
 * at 2 ms/request serves 4. The 8 ms budget is the base claim's
 * number, not this file's; the shell displays `budget_ms` from the
 * snapshot, never a hardcoded 8 (G-U69-10). Non-positive inputs
 * serve nothing (0).
 */
fun frameBudgetRequests(budgetMs: Double, msPerRequest: Double): Int {
    if (budgetMs <= 0.0 || msPerRequest <= 0.0 || !budgetMs.isFinite() || !msPerRequest.isFinite()) return 0
    return floor(budgetMs / msPerRequest).toInt()
}

/**
 * Frames to drain a burst (T5): a 200-texture region-entry burst at
 * 4 requests per frame needs ≥ 50 frames. A pump that serves nothing
 * per frame never drains ([Int.MAX_VALUE]) — that is a base bug the
 * card makes visible, never a number the shell clamps to zero.
 */
fun framesToDrain(totalRequests: Int, perFrame: Int): Int {
    if (totalRequests <= 0) return 0
    if (perFrame <= 0) return Int.MAX_VALUE
    return ceil(totalRequests.toDouble() / perFrame.toDouble()).toInt()
}

/**
 * The on-demand cap rule (D-U69-2, T6): the cap is the gate size
 * minus one, so the scene queue always keeps ≥ 1 slot. The rule is
 * not revisable; the number re-derives if the base claim changes the
 * gate size (G-U69-11).
 */
fun onDemandCap(textureGateSlots: Int): Int = (textureGateSlots - 1).coerceAtLeast(0)

/**
 * Mesh LOD fetch bytes (T7, illustrative): header + lowest LOD only
 * — a distant object never pays the whole asset. The byte sizes are
 * illustrative; the rule (header + one LOD) is the pin (F342.4).
 */
fun meshLodFetchBytes(headerBytes: Int, lowestLodBytes: Int): Long =
    maxOf(0, headerBytes).toLong() + maxOf(0, lowestLodBytes).toLong()

/** The fetched bytes as a percentage of the whole asset, to 2 decimals (T7: 4,352 B of a 512 KiB asset = 0.83%). */
fun meshLodFetchPercent(fetchedBytes: Long, totalBytes: Long): Double {
    if (totalBytes <= 0 || fetchedBytes <= 0) return 0.0
    return floor(fetchedBytes.toDouble() / totalBytes.toDouble() * 10000.0) / 100.0
}

/** Region-entry burst bytes (T18, illustrative): 200 textures × avg 256 KiB = 50.0 MiB. */
fun burstBytes(assetCount: Int, avgBytes: Long): Long = maxOf(0, assetCount).toLong() * maxOf(0L, avgBytes)

/**
 * The top-waiting asset (spec §3.1/§8.1): the single asset the card
 * shows — asset id (short UUID) + kind + virtual size. The discard
 * fields are null until refinement lands (§5.2); they are never
 * merged into one "quality" figure (T19).
 */
data class StreamingTopWaiting(
    val id: String,
    val kind: StreamingAssetKind,
    val virtualSize: Long,
    val requestedDiscard: Int?,
    val decodedDiscard: Int?,
)

/** Refinement state (T19): decoded coarser than requested is mid-refinement, not broken; equal is arrived. */
enum class RefinementState { UNKNOWN, ARRIVED, MID_REFINEMENT }

/** The §8.1 `lp_streaming_json` snapshot shape, as the shell reads it. Counts are queue lengths, never estimates. */
data class StreamingSnapshot(
    val texturesPending: Int,
    val meshesPending: Int,
    val materialsPending: Int,
    val sculptsPending: Int,
    val bytesDownloadedSession: Long,
    val topWaiting: StreamingTopWaiting?,
    /** Null until the pump lands (§5.1); the shell displays `budget_ms`, never a hardcoded value. */
    val budgetMs: Int?,
    val budgetOverrunsSession: Int,
    val onDemandInFlight: Int,
    val onDemandCap: Int,
    val noAssetFetch: Boolean,
    /** False before the first real arrival — the card shows "—", never a zero that means "measured zero" (§3.2). */
    val hasArrived: Boolean = false,
) {
    /** The pill count (T20): pending 12 textures + 5 meshes + 3 materials + 0 sculpts = 20. */
    fun pendingTotal(): Int = texturesPending + meshesPending + materialsPending + sculptsPending

    /** The M3 pill text (§7): "STREAMING n pending" — null when the queue is empty; an empty queue is not news. */
    fun pillText(): String? =
        if (pendingTotal() == 0) null else "STREAMING ${pendingTotal()} pending"

    /** The pill shows only when n > 0 and the session is connected (§7). */
    fun isPillVisible(connected: Boolean): Boolean = connected && pendingTotal() > 0

    /** A count of 0 after a successful poll is a real zero; before the first poll it is "—" (§3.2). */
    fun displayCount(count: Int): String = if (!hasArrived) "—" else maxOf(0, count).toString()

    /** Session bytes, same rule — this-session bytes only, never a rate (§3.2, D-U69-5). */
    fun displayBytes(): String = if (!hasArrived) "—" else maxOf(0L, bytesDownloadedSession).toString()

    /** The budget value: "—" until the pump lands (§3.1). */
    fun displayBudgetMs(): String = budgetMs?.toString() ?: "—"

    /** The top-waiting line: "—" when the queue is empty (§3.1). */
    fun displayTopWaiting(): String {
        val top = topWaiting ?: return "—"
        return "${shortUuid(top.id)} · ${top.kind.name.lowercase()} · ${maxOf(0L, top.virtualSize)} px"
    }

    /** The U-60 gate line (§3.2, T10): when fetching is off, the pending rows show "—", not 0 — the queue is suppressed, not empty. */
    fun gateLine(): String? = if (noAssetFetch) STREAMING_GATE_LINE else null
}

/** The bridge's short-UUID shape (VoicePanel precedent): first 8 hex chars + "…". */
fun shortUuid(id: String): String = if (id.length > 8) id.substring(0, 8) + "…" else id

/** Stale when the snapshot is older than the 10 s rule (T17). */
fun isStreamingSnapshotStale(ageSeconds: Double): Boolean = ageSeconds > STREAMING_STALENESS_SECONDS

/** The card-level stale line (spec §3.2). */
fun streamingStaleLine(ageSeconds: Int): String =
    "streaming data stale — last update ${maxOf(0, ageSeconds)}s ago"

/** Requested vs decoded discard, separately (T19, §5.2). */
fun refinementState(top: StreamingTopWaiting?): RefinementState {
    val requested = top?.requestedDiscard ?: return RefinementState.UNKNOWN
    val decoded = top.decodedDiscard ?: return RefinementState.UNKNOWN
    return when {
        decoded > requested -> RefinementState.MID_REFINEMENT
        else -> RefinementState.ARRIVED
    }
}

/**
 * The §8.1 capabilities map — the honesty mechanism. Every key is
 * false until its base half lands; the milestone-true rule (session
 * 172 pattern): a key is true only when the capability is live in
 * the running build, never when it is specced. `mesh_lod_fetch`
 * flips with the session-169 base claim, not with this spec.
 */
data class StreamingCapabilities(
    val priorityQueue: Boolean,
    val liveReprioritization: Boolean,
    val onDemand: Boolean,
    val discardRefinement: Boolean,
    val frameBudgetPump: Boolean,
    val persistentCache: Boolean,
    val bandwidthAdaptation: Boolean,
    val meshLodFetch: Boolean,
) {
    fun allFalse(): Boolean =
        !priorityQueue && !liveReprioritization && !onDemand && !discardRefinement &&
            !frameBudgetPump && !persistentCache && !bandwidthAdaptation && !meshLodFetch

    companion object {
        /** M2: all eight keys false — no base half has landed. */
        fun m2(): StreamingCapabilities = StreamingCapabilities(
            priorityQueue = false,
            liveReprioritization = false,
            onDemand = false,
            discardRefinement = false,
            frameBudgetPump = false,
            persistentCache = false,
            bandwidthAdaptation = false,
            meshLodFetch = false,
        )
    }
}

/** The §8.1 capabilities JSON shape, flat snake_case booleans (C7). */
fun streamingCapabilitiesJson(capabilities: StreamingCapabilities): String =
    "{ \"priority_queue\": ${capabilities.priorityQueue}, " +
        "\"live_reprioritization\": ${capabilities.liveReprioritization}, " +
        "\"on_demand\": ${capabilities.onDemand}, " +
        "\"discard_refinement\": ${capabilities.discardRefinement}, " +
        "\"frame_budget_pump\": ${capabilities.frameBudgetPump}, " +
        "\"persistent_cache\": ${capabilities.persistentCache}, " +
        "\"bandwidth_adaptation\": ${capabilities.bandwidthAdaptation}, " +
        "\"mesh_lod_fetch\": ${capabilities.meshLodFetch} }"

/**
 * Cancellation rule (D-U69-8, T9/T16): demotion is delay, never a
 * drop; region-leave is the only cancellation the design allows.
 * The shell offers no "cancel download" control — there is nothing
 * honest for it to cancel.
 */
enum class StreamingCancelReason { REGION_LEAVE, DEMOTION, OFF_SCREEN, USER }

fun isStreamingCancellationAllowed(reason: StreamingCancelReason): Boolean =
    reason == StreamingCancelReason.REGION_LEAVE

/**
 * The visible queue (T12/T13): a texture already in the cache makes
 * no HTTP request, and a failed texture is not re-requested — the
 * pending count excludes cached and failed ids. The pending set is
 * the model's input; the base's `failure(id)` / cache are the source
 * of the other two sets.
 */
fun visiblePending(pending: Set<String>, failed: Set<String>, cached: Set<String>): Set<String> =
    pending - failed - cached

/** Release after upload (T14): `release(id)` drops decoded pixels; a later request re-fetches. */
fun afterRelease(cache: Set<String>, id: String): Set<String> = cache - id

/**
 * On-demand fetch outcome (spec §4/§8.3). The action takes a texture
 * id only in this spec (D-U69-7 — mesh/material on-demand is the
 * O-U69-3 follow-up); the Firestorm mechanism is unpinned (K-U69-7),
 * so this is the shell contract, not a copy of Firestorm's code.
 * Check order: malformed id → U-60 gate → M2 contract-only →
 * non-texture id → already in flight → cap full → queued.
 */
enum class OnDemandOutcome {
    QUEUED,
    ALREADY_IN_FLIGHT,
    UNSUPPORTED_M2,
    UNSUPPORTED_NON_TEXTURE,
    BUSY_CAP_FULL,
    INVALID_ID,
    GATE_OFF,
}

private val UUID_SHAPE =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** One-shot and idempotent (§4): a second call for an id already on-demand in flight returns success with no second request. */
fun onDemandOutcome(
    id: String,
    kind: StreamingAssetKind,
    inFlightIds: Set<String>,
    cap: Int,
    noAssetFetch: Boolean,
    isM2: Boolean,
): OnDemandOutcome = when {
    !UUID_SHAPE.matches(id) -> OnDemandOutcome.INVALID_ID
    noAssetFetch -> OnDemandOutcome.GATE_OFF
    isM2 -> OnDemandOutcome.UNSUPPORTED_M2
    kind != StreamingAssetKind.TEXTURE -> OnDemandOutcome.UNSUPPORTED_NON_TEXTURE
    inFlightIds.contains(id) -> OnDemandOutcome.ALREADY_IN_FLIGHT
    inFlightIds.size >= cap.coerceAtLeast(0) -> OnDemandOutcome.BUSY_CAP_FULL
    else -> OnDemandOutcome.QUEUED
}

/**
 * The per-frame pump contract (§5.1/§7, `StreamingFrameContract`):
 * one `lp_streaming_tick()` per rendered frame, sharing the tick
 * with `lp_motion_tick()` (U-68 §5) — no `now` argument, the core
 * owns the clock; no `maxTimeMs` argument from the shell, the
 * budget lives in the base claim. M3 only; the bridge has no live
 * tick — no renderer exists here yet.
 */
object StreamingFrameContract {
    const val TICK_NAME = "lp_streaming_tick"
    fun hasLiveTick(): Boolean = false
    fun contractLine(): String =
        "One lp_streaming_tick() per rendered frame, sharing the tick with lp_motion_tick() — no now argument, the core owns the clock. The bridge has no live tick."
}
