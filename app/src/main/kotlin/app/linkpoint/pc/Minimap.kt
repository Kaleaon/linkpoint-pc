package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.RegionInfo
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.net.URLDecoder
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.DefaultListModel
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * U-79 live minimap + waypoints — bridge-app half (mirror cycle 44).
 *
 * The WinUI 3 shell spec is the Windows goal's hidden_files/u79-shell-spec.md
 * (Session 222, 790 lines, §§0–17). This file is the bridge app's M2 form of
 * it: the minimap strip at the top of a MAP tab (300×300 px, D-U79-1), the
 * one waypoint slot shared by U-75/U-79, the marker kinds with shapes never
 * colour-only (U-74 cue table), zoom CLOSE/MEDIUM/FAR as fixed spans
 * 64/128/256 m, and the text-mode MARKERS section as the Map tab's list.
 *
 * What is NOT built here (spec §13): the M3 corner overlay (256×256 over
 * the 3D view — specified-not-built); ROTATE (M3-gated, no verified heading
 * source — the toggle is shown disabled with the honest line); the self
 * arrow + FOV wedge (M3, with the heading); TELEPORT TO WAYPOINT +
 * double-click teleport (claim-gated on the direct-handle verb — the
 * button is shown disabled and double-click only sets the waypoint, it
 * never synthesises teleport from teleport(regionName, …)); the beacon
 * (M3); party markers (no party snapshot exists in the bridge — U-78
 * not landed here); ping pins (no U-75 ping feed exists in the bridge);
 * minimap object blocks (no feed); multi-region minimap. No base half
 * is landed here and no C-ABI names are invented: the provisional +4
 * shape (0 events + 1 capabilities getter + 3 actions → 177 / 243) stays
 * PROPOSED-ONLY in the spec (§12), and the waypoint itself stays owned
 * by lp_ping_json (audit C10) — the bridge keeps its own per-account
 * waypoint file instead (spec §6.6, proposed shape, claim decides).
 *
 * K-M44-1 (bridge divergence from spec §5.3): the spec cites #D55E00
 * (vermillion) for the stranger dot; the bridge's implemented U-74 cue
 * table (AccessibilityCues) uses #0072B2 (blue) for other avatars. The
 * bridge follows its own implemented table — the shape (hollow diamond)
 * carries the distinction either way, never colour alone.
 *
 * K-M44-2: the spec's §3 consumption of avatarRootPosition
 * (ViewerSession.kt:2654) is private in the core, so the bridge cannot
 * call it. The bridge joins the same source directly — the _nearby
 * snapshot the helper itself reads (ViewerSession.kt:2659) — and never
 * re-derives a position from anything else.
 */

// ---- constants (spec §2/§4/§6/§9/§11) -------------------------------------------

/** The minimap canvas size in the MAP tab (spec §2, D-U79-1). */
const val MINIMAP_SIZE_PX: Int = 300

/** Waypoint arrival radius in metres (spec §6.1 — proposed 4 m, O353.4). */
const val WAYPOINT_ARRIVAL_METRES: Double = 4.0

/** Altitude-mark threshold in metres (spec §4.5 — proposed 10 m, O353.3). */
const val ALTITUDE_MARK_THRESHOLD_METRES: Int = 10

/** Region handle for a waypoint whose region is known by name only — no
 * MapBlockReply lookup has resolved it yet (no lp_map_lookup in the
 * bridge), so no region-to-region distance or bearing exists for it. */
const val WAYPOINT_UNKNOWN_HANDLE: Long = -1L

/** The OpenSim vector background water colour (spec §3, MapTiles.WATER_COLOR). */
val MINIMAP_WATER_COLOR: Color = Color(0x1B, 0x3A, 0x5C)

/** Resolved contrast-checked overlay colors for [MinimapPanel] / `MinimapCanvas`. */
data class MinimapOverlayPalette(
    val rangeRingStroke: Color,
    val rangeRingLabel: Color,
    val fovWedgeFill: Color,
    val fovWedgeBorder: Color,
    val otherAvatarHalo: Color,
    val waypointFlagOutline: Color,
)

/**
 * Resolves minimap overlay colors through [PcOverlayContrast] so range-ring labels
 * hold >= 4.5:1 text contrast and range rings, FOV wedge fill/border, other-avatar
 * halos, and waypoint flag outlines hold >= 3.0:1 non-text contrast over [water].
 */
object MinimapOverlayColors {
    fun resolve(
        ui: PcUiPalette = PcTheme.uiPalette(),
        water: Color = MINIMAP_WATER_COLOR,
    ): MinimapOverlayPalette {
        val labelBase = if (PcColorContrast.contrastRatio(ui.primaryText, water) >= PcColorContrast.WCAG_AA_TEXT) {
            ui.primaryText
        } else {
            Color.WHITE
        }
        return MinimapOverlayPalette(
            rangeRingStroke = PcOverlayContrast.ensureCompositedContrast(
                Color(labelBase.red, labelBase.green, labelBase.blue, 110),
                water,
                PcColorContrast.WCAG_AA_CHROME,
            ),
            rangeRingLabel = PcOverlayContrast.ensureCompositedContrast(
                Color(labelBase.red, labelBase.green, labelBase.blue, 110),
                water,
                PcColorContrast.WCAG_AA_TEXT,
            ),
            fovWedgeFill = PcOverlayContrast.ensureCompositedContrast(
                Color(255, 255, 0, 70),
                water,
                PcColorContrast.WCAG_AA_CHROME,
            ),
            fovWedgeBorder = PcOverlayContrast.ensureCompositedContrast(
                Color(255, 255, 0, 180),
                water,
                PcColorContrast.WCAG_AA_CHROME,
            ),
            otherAvatarHalo = PcOverlayContrast.haloColorFor(
                AccessibilityCues.PRESET_OTHER_AVATAR,
                water,
                PcColorContrast.WCAG_AA_CHROME,
            ),
            waypointFlagOutline = PcOverlayContrast.haloColorFor(
                Color.YELLOW,
                water,
                PcColorContrast.WCAG_AA_CHROME,
            ),
        )
    }
}

/** Honest lines (spec §2/§4.3/§6.5/§9/§11). */
const val MINIMAP_ROTATE_UNAVAILABLE_LINE: String =
    "Rotate arrives with the 3D view — no heading source yet."
const val MINIMAP_TELEPORT_UNAVAILABLE_LINE: String =
    "Teleport to waypoint arrives with the direct-handle verb (U-79 claim)."
const val MINIMAP_MUTED_DOT_LINE: String = "Muted-avatar dots arrive with the U-79 core."
const val MINIMAP_PARTY_UNAVAILABLE_LINE: String =
    "Party markers arrive with the party snapshot (U-78)."
const val MINIMAP_PING_PINS_UNAVAILABLE_LINE: String =
    "Ping pins arrive with the U-75 ping feed."
const val MINIMAP_WAYPOINT_EMPTY_LINE: String =
    "No waypoint — tap the minimap to set one, or paste a secondlife:// link below."
const val MINIMAP_SLURL_BAD_LINE: String =
    "That SLURL did not parse. Try secondlife://Region/128/128/30."
const val MINIMAP_VECTOR_GRID_LINE: String = "vector grid — no map tiles on this grid"
const val MINIMAP_NOT_CONNECTED_LINE: String = "Not connected"

/** Zoom spans in metres (spec §4.2, D-U79-3 — shell stand-in, O353.2). */
enum class MinimapZoom(val spanMetres: Float) {
    CLOSE(64f),
    MEDIUM(128f),
    FAR(256f),
}

/** One waypoint slot, shared by U-75/U-79 (spec §6, D-U79-S5). */
enum class WaypointSource {
    MAP_TAP,
    CHAT_LINK,
    PROMOTED_PING,
}

data class Waypoint(
    val regionName: String?,
    val regionHandle: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val source: WaypointSource,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/** Marker kinds (spec §5). Shapes, never colour-only (U-74 F347.5). */
enum class MarkerKind {
    SELF,
    FRIEND,
    OTHER,
    PARTY,
}

/** The kind word for a [MarkerKind] in the MARKERS list (spec §10). */
fun markerKindWord(kind: MarkerKind): String = when (kind) {
    MarkerKind.SELF -> "SELF"
    MarkerKind.FRIEND -> "FRIEND"
    MarkerKind.OTHER -> "RESIDENT"
    MarkerKind.PARTY -> "PARTY"
}

// ---- pure geometry (spec §4.1, survey T1–T4) -----------------------------------

/** Bearing in degrees from north, clockwise (spec §4.1, survey T4). */
fun bearingDegrees(dx: Double, dy: Double): Double {
    val deg = Math.toDegrees(atan2(dx, dy))
    return if (deg < 0) deg + 360.0 else deg
}

/** Straight-line distance in metres. */
fun distanceMetres(dx: Double, dy: Double): Double = hypot(dx, dy)

/** The eight-wind direction word for a bearing (spec §10). */
fun directionWord(bearingDeg: Double): String {
    val winds = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val idx = ((bearingDeg + 22.5) / 45.0).toInt() % 8
    return winds[idx]
}

/**
 * The eight-wind direction word, full words, for spoken announcements
 * (mirror cycle 81, PR #7). Same sector math as [directionWord]; the
 * abbreviated form is a row-format contract and is NOT widened — the
 * summary carries its own table instead.
 */
fun directionWordFull(bearingDeg: Double): String {
    val winds = arrayOf(
        "North", "North-East", "East", "South-East",
        "South", "South-West", "West", "North-West",
    )
    val idx = ((bearingDeg + 22.5) / 45.0).toInt() % 8
    return winds[idx]
}

/**
 * The minimap's accessible description (mirror cycle 81, PR #7). The PC
 * surface is ONE region, not Android's 5×5 grid, so the string names the
 * surface honestly — it must never claim "5 by 5". The label is the
 * trimmed region name, or the grid coords when the name is null/blank.
 */
fun formatMinimapDescription(regionName: String?, gridX: Long, gridY: Long): String {
    val label = regionName?.trim()?.takeIf { it.isNotEmpty() } ?: "$gridX, $gridY"
    return "Minimap centered on current region $label"
}

/**
 * The Nearby tab's radar summary (mirror cycle 81, PR #7 — Android
 * RadarAccessibility.summarizeRadar in the bridge's parameters): a
 * spoken-announcement string, count + nearest only. The nearest is the
 * smallest effective distance: the avatar's reported distance when it
 * is finite and ≥ 0, else the 3D distance from positions when the self
 * position is known. A bearing is never invented: self null means no
 * bearing, and a nearest directly overhead (dx = dy = 0) reads "at
 * current position". Distances round to whole metres (singular "meter"
 * at exactly 1).
 */
fun summarizeNearby(nearby: List<NearbyAvatar>, selfPosition: Triple<Float, Float, Float>?): String {
    if (nearby.isEmpty()) return "Region radar: 0 other avatars nearby"
    val countLabel = if (nearby.size == 1) "1 avatar nearby" else "${nearby.size} avatars nearby"
    var nearest: NearbyAvatar? = null
    var nearestDistance = Double.MAX_VALUE
    for (avatar in nearby) {
        val d = radarEffectiveDistance(avatar, selfPosition)
        if (d != null && d < nearestDistance) {
            nearestDistance = d
            nearest = avatar
        }
    }
    val best = nearest ?: return "Region radar: $countLabel"
    val metres = nearestDistance.roundToInt()
    val unit = if (metres == 1) "meter" else "meters"
    val self = selfPosition ?: return "Region radar: $countLabel, nearest $metres $unit"
    val dx = (best.x - self.first).toDouble()
    val dy = (best.y - self.second).toDouble()
    if (dx == 0.0 && dy == 0.0) return "Region radar: $countLabel, nearest $metres $unit at current position"
    return "Region radar: $countLabel, nearest $metres $unit ${directionWordFull(bearingDegrees(dx, dy))}"
}

/** The distance the radar summary's nearest pick uses (PR #7 rule). */
fun radarEffectiveDistance(avatar: NearbyAvatar, self: Triple<Float, Float, Float>?): Double? {
    val reported = avatar.distance
    if (reported != null && reported.isFinite() && reported >= 0) return reported
    if (self == null) return null
    val dx = (avatar.x - self.first).toDouble()
    val dy = (avatar.y - self.second).toDouble()
    val dz = (avatar.z - self.third).toDouble()
    return sqrt(dx * dx + dy * dy + dz * dz)
}

/**
 * Sort nearby avatars by ascending effective distance from [selfPosition].
 * Unknown distances sort last; ties break by display name (case-insensitive,
 * falling back to UUID) and then canonical UUID string.
 */
fun sortNearbyAvatars(
    nearby: List<NearbyAvatar>,
    selfPosition: Triple<Float, Float, Float>?,
): List<NearbyAvatar> = nearby.sortedWith(
    compareBy<NearbyAvatar>(
        { radarEffectiveDistance(it, selfPosition) == null },
        { radarEffectiveDistance(it, selfPosition) ?: Double.POSITIVE_INFINITY },
        { (it.name?.takeIf { n -> n.isNotBlank() } ?: it.id.toString()).lowercase() },
        { it.id.toString() },
    ),
)

/** One resident crossing the 20 m chat-range boundary. */
data class NearbyRangeChange(val id: Uuid, val displayName: String)

/** Enter/leave transitions across [PcRadarScreen.SAY_RANGE_METERS] between snapshots. */
data class NearbyChatRangeDiff(
    val entered: List<NearbyRangeChange>,
    val left: List<NearbyRangeChange>,
    val currentInRange: Map<Uuid, String>,
)

/**
 * Compare the previous set of avatars inside [rangeMeters] (defaulting to
 * [PcRadarScreen.SAY_RANGE_METERS] = 20 m) against [currentNearby].
 * Excludes [selfId] so the local resident never triggers range alerts.
 */
fun diffChatRangeAvatars(
    previousInRange: Map<Uuid, String>,
    currentNearby: List<NearbyAvatar>,
    selfPosition: Triple<Float, Float, Float>?,
    selfId: Uuid? = null,
    rangeMeters: Double = PcRadarScreen.SAY_RANGE_METERS.toDouble(),
): NearbyChatRangeDiff {
    val currentMap = LinkedHashMap<Uuid, String>()
    val entered = mutableListOf<NearbyRangeChange>()
    for (avatar in currentNearby) {
        if (selfId != null && avatar.id == selfId) continue
        val d = radarEffectiveDistance(avatar, selfPosition) ?: continue
        if (d <= rangeMeters) {
            val name = avatar.name?.takeIf { it.isNotBlank() } ?: avatar.id.toString()
            currentMap[avatar.id] = name
            if (avatar.id !in previousInRange) {
                entered += NearbyRangeChange(avatar.id, name)
            }
        }
    }
    val left = previousInRange.entries
        .filter { (id, _) -> id !in currentMap && (selfId == null || id != selfId) }
        .sortedWith(compareBy({ it.value.lowercase() }, { it.key.toString() }))
        .map { (id, name) -> NearbyRangeChange(id, name) }
    return NearbyChatRangeDiff(entered = entered, left = left, currentInRange = currentMap)
}

/** Paint one pure [PcRadarScopeOp] onto a Swing [Graphics2D] canvas. */
fun paintRadarScopeOp(g2: Graphics2D, op: PcRadarScopeOp) {
    g2.color = op.color
    when (op) {
        is PcRadarScopeCircle -> {
            val x = (op.centerX - op.radiusPx).roundToInt()
            val y = (op.centerY - op.radiusPx).roundToInt()
            val d = (op.radiusPx * 2f).roundToInt()
            if (op.strokeWidthPx == null) {
                g2.fillOval(x, y, d, d)
            } else {
                g2.stroke = BasicStroke(op.strokeWidthPx)
                g2.drawOval(x, y, d, d)
            }
        }
        is PcRadarScopeLine -> {
            g2.stroke = BasicStroke(op.strokeWidthPx)
            g2.drawLine(
                op.x1.roundToInt(), op.y1.roundToInt(),
                op.x2.roundToInt(), op.y2.roundToInt(),
            )
        }
    }
}

/** Build the AWT [BasicStroke] matching a [PcRadarRingStyle] (solid or dashed). */
fun radarRingStroke(style: PcRadarRingStyle): BasicStroke {
    val dashOn = style.dashOnPx
    val dashOff = style.dashOffPx
    return if (dashOn != null && dashOff != null) {
        BasicStroke(
            style.strokeWidthPx,
            BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_MITER,
            10f,
            floatArrayOf(dashOn, dashOff),
            0f,
        )
    } else {
        BasicStroke(style.strokeWidthPx)
    }
}

/** Altitude mark for a height difference in metres (spec §4.5). */
fun altitudeMark(dzMetres: Int): String = when {
    dzMetres >= ALTITUDE_MARK_THRESHOLD_METRES -> "^"
    dzMetres <= -ALTITUDE_MARK_THRESHOLD_METRES -> "v"
    else -> ""
}

/** True when the live distance is inside the arrival radius (spec §6.1, T7). */
fun waypointArrived(distanceMetres: Double): Boolean = distanceMetres < WAYPOINT_ARRIVAL_METRES

/** Region handle from grid block coords (spec §4.1, survey T6). */
fun regionHandle(blockX: Long, blockY: Long): Long = ((blockX * 256L) shl 32) or (blockY * 256L)

/** Grid block coords from a region handle (map spec §3). */
fun regionGridCoords(handle: Long): Pair<Long, Long> =
    ((handle ushr 32) / 256L) to ((handle and 0xFFFFFFFFL) / 256L)

/** Region-to-region distance in metres between two region handles. */
fun regionDistanceMetres(fromHandle: Long, toHandle: Long): Double {
    val (fx, fy) = regionGridCoords(fromHandle)
    val (tx, ty) = regionGridCoords(toHandle)
    return distanceMetres(((tx - fx) * 256).toDouble(), ((ty - fy) * 256).toDouble())
}

/** Region-to-region bearing in degrees between two region handles. */
fun regionBearingDegrees(fromHandle: Long, toHandle: Long): Double {
    val (fx, fy) = regionGridCoords(fromHandle)
    val (tx, ty) = regionGridCoords(toHandle)
    return bearingDegrees(((tx - fx) * 256).toDouble(), ((ty - fy) * 256).toDouble())
}

/**
 * Rotate a minimap offset by −heading so facing is up (survey T2 — the
 * M3 ROTATE transform, recorded here so the heading claim does not
 * re-derive it; M2 never calls it).
 */
fun rotateOffset(dx: Double, dy: Double, headingDegrees: Double): Pair<Double, Double> {
    val rad = Math.toRadians(-headingDegrees)
    val c = cos(rad)
    val s = sin(rad)
    return (dx * c - dy * s) to (dx * s + dy * c)
}

/** A marker's screen point on the minimap canvas, north-up (spec §4.1, T1/T3). */
data class MinimapPoint(val px: Double, val py: Double, val clamped: Boolean)

/**
 * North-up mapping: px = centre + dx·scale, py = centre − dy·scale.
 * Markers outside the current span clamp to the edge circle (radius
 * sizePx/2) with [MinimapPoint.clamped] true (spec §5.5, T3).
 */
fun minimapPoint(
    selfX: Double,
    selfY: Double,
    markerX: Double,
    markerY: Double,
    spanMetres: Float,
    sizePx: Int,
): MinimapPoint {
    val centre = sizePx / 2.0
    val scale = sizePx / spanMetres.toDouble()
    val dx = (markerX - selfX) * scale
    val dy = (markerY - selfY) * scale
    val radius = centre
    val dist = sqrt(dx * dx + dy * dy)
    return if (dist <= radius) {
        MinimapPoint(centre + dx, centre - dy, false)
    } else {
        val k = radius / dist
        MinimapPoint(centre + dx * k, centre - dy * k, true)
    }
}


/** One chat-range ring (modernization pass 2, Firestorm minimap parity):
 * the SL voice/chat ranges — whisper 10 m, say 20 m, shout 100 m —
 * drawn as concentric rings around the self marker so range reads at
 * a glance, exactly what Firestorm's minimap rings are for.
 * Shout is 100 m (Firestorm lfsimfeaturehandler.cpp mShoutRange(100)
 * default, cycle 146 D141.1; a sim may advertise another value via
 * SimulatorFeatures "shout-range" — a live-value seam is a follow-up). */
data class MinimapRangeRing(val label: String, val rangeMetres: Double)

val MINIMAP_RANGE_RINGS: List<MinimapRangeRing> = listOf(
    MinimapRangeRing("Whisper", 10.0),
    MinimapRangeRing("Chat", 20.0),
    MinimapRangeRing("Shout", 100.0),
)

/** A ring's radius in canvas pixels at [spanMetres] (same scale as [minimapPoint]). */
fun minimapRingRadiusPx(rangeMetres: Double, spanMetres: Float, sizePx: Int): Double =
    rangeMetres * (sizePx / spanMetres.toDouble())

/** The rings that fit inside the edge circle at this zoom (a ring larger than the span is not drawn, never clipped into a lie). */
fun visibleRangeRings(spanMetres: Float, sizePx: Int): List<MinimapRangeRing> =
    MINIMAP_RANGE_RINGS.filter { minimapRingRadiusPx(it.rangeMetres, spanMetres, sizePx) <= sizePx / 2.0 }

/**
 * The camera's bearing on the north-up minimap, from the orbit
 * camera's yaw: forward2d is (-sin yaw, cos yaw), whose bearing
 * (atan2(dx, dy), clockwise from north) is exactly -yaw.
 */
fun cameraBearingDegrees(yawRadians: Float): Double {
    val deg = -Math.toDegrees(yawRadians.toDouble()) % 360.0
    return if (deg < 0) deg + 360.0 else deg
}

/** A point on the canvas at [bearingDeg] and [radiusPx] from the centre (north-up). */
fun minimapBearingPoint(centre: Double, bearingDeg: Double, radiusPx: Double): Pair<Double, Double> {
    val rad = Math.toRadians(bearingDeg)
    return (centre + radiusPx * kotlin.math.sin(rad)) to (centre - radiusPx * kotlin.math.cos(rad))
}

/** The camera FOV wedge polygon (centre + two edge points at ±[halfAngleDeg] around [bearingDeg]). */
fun cameraWedgePoints(centre: Double, bearingDeg: Double, radiusPx: Double, halfAngleDeg: Double = 30.0): List<Pair<Double, Double>> =
    listOf(
        centre to centre,
        minimapBearingPoint(centre, bearingDeg - halfAngleDeg, radiusPx),
        minimapBearingPoint(centre, bearingDeg + halfAngleDeg, radiusPx),
    )

/**
 * Inverse of [minimapPoint]: a tap's canvas point back to region-local
 * metres, or null when the tap falls outside the edge circle (the
 * corners of the square canvas are dead space — a tap there sets
 * nothing, it never guesses a position).
 */
fun minimapTapToRegion(
    tapPx: Double,
    tapPy: Double,
    selfX: Double,
    selfY: Double,
    spanMetres: Float,
    sizePx: Int,
): Pair<Double, Double>? {
    val centre = sizePx / 2.0
    val scale = sizePx / spanMetres.toDouble()
    val dx = tapPx - centre
    val dy = centre - tapPy
    if (sqrt(dx * dx + dy * dy) > centre) return null
    return (selfX + dx / scale) to (selfY + dy / scale)
}

/** Format a distance for a row: two decimals (spec T4/T9: 101.82 m). */
fun formatDistance(metres: Double): String = "%.2f m".format(metres)

/** Format a distance for an edge-arrow label: whole metres (spec T3/T12: 100 m). */
fun formatEdgeLabel(metres: Double): String = "%.0f m".format(metres)

// ---- marker-kind resolution (spec §5/§8) ----------------------------------------

/**
 * Which marker an avatar gets. One marker per avatar; the party kind
 * wins over the friend kind (spec §5.4). The bridge has no party
 * snapshot (U-78 not landed here), so [partyIds] is empty today and
 * PARTY never resolves — the footnote line says so.
 */
fun markerKindFor(
    avatarId: Uuid,
    selfId: Uuid?,
    friendIds: Set<Uuid>,
    partyIds: Set<Uuid>,
): MarkerKind = when {
    selfId != null && avatarId == selfId -> MarkerKind.SELF
    partyIds.contains(avatarId) -> MarkerKind.PARTY
    friendIds.contains(avatarId) -> MarkerKind.FRIEND
    else -> MarkerKind.OTHER
}

/**
 * Party-map gating (U-78 §9, applied in spec §8): a member is only
 * located when we hold SEE_ON_MAP over them (bit 2) AND the online bit
 * (bit 1) with it — rightsHas 3 → located, 1/2/0 → hidden.
 */
fun partyMemberLocated(rightsHas: Int): Boolean =
    (rightsHas and (FriendRights.SEE_ONLINE or FriendRights.SEE_ON_MAP)) ==
        (FriendRights.SEE_ONLINE or FriendRights.SEE_ON_MAP)

// ---- waypoint rows (spec §2/§6/§10) ----------------------------------------------

/**
 * The WAYPOINT row text (spec §2/§6.3/§10). Same region: region + coords
 * + live distance + bearing. Cross-region with known handles: region +
 * region-to-region distance + bearing, never a dot. Cross-region known
 * by name only: the row says the lookup is pending — no distance is
 * invented (spec §6.3).
 */
fun formatWaypointRow(
    waypoint: Waypoint,
    selfX: Double?,
    selfY: Double?,
    currentRegionHandle: Long?,
): String {
    val region = waypoint.regionName?.takeIf { it.isNotBlank() } ?: "Unknown region"
    val coords = "${waypoint.x.toInt()}, ${waypoint.y.toInt()}, ${waypoint.z.toInt()}"
    if (waypoint.regionHandle == WAYPOINT_UNKNOWN_HANDLE) {
        return "WAYPOINT · $region $coords · region lookup pending"
    }
    if (currentRegionHandle != null && waypoint.regionHandle == currentRegionHandle) {
        if (selfX == null || selfY == null) return "WAYPOINT · $region $coords"
        val dist = distanceMetres((waypoint.x - selfX), (waypoint.y - selfY))
        val brg = bearingDegrees((waypoint.x - selfX), (waypoint.y - selfY))
        return "WAYPOINT · $region $coords · ${formatDistance(dist)} · ${"%.0f".format(brg)}°"
    }
    if (currentRegionHandle != null) {
        val dist = regionDistanceMetres(currentRegionHandle, waypoint.regionHandle)
        val brg = regionBearingDegrees(currentRegionHandle, waypoint.regionHandle)
        return "WAYPOINT · $region · ${formatDistance(dist)} · ${"%.0f".format(brg)}°"
    }
    return "WAYPOINT · $region $coords"
}

/** One MARKERS-list row (spec §10): name — distance · bearing direction · kind. */
fun formatMarkerRow(
    name: String,
    kind: MarkerKind,
    distanceMetres: Double,
    bearingDeg: Double,
    dzMetres: Int,
): String {
    val alt = altitudeMark(dzMetres)
    return "$name$alt — ${formatDistance(distanceMetres)} away · " +
        "${"%.0f".format(bearingDeg)}° ${directionWord(bearingDeg)} · ${markerKindWord(kind)}"
}

// ---- SLURL parsing (teleport spec §4.1, reused — never re-implemented) ----------

/** A parsed SLURL: region + coords (defaults 128/128/30 per teleport §4.1). */
data class SlurlTarget(val regionName: String, val x: Float, val y: Float, val z: Float)

/**
 * Parse a `secondlife://Region/x/y/z` link (or the maps/slurl/locations
 * secondlife.com form) into its region + coords. The region segment is
 * percent-decoded with `+` as space; coordinates must pass the digit
 * test and default to 128/128/30. A pasted SLURL whose region is empty,
 * whose coordinates fail the digit test, or which carries extra path
 * segments is refused (null) — never a silent partial parse, never a
 * teleport (or waypoint) to a guessed region.
 */
fun parseSlurlTarget(text: String): SlurlTarget? {
    val trimmed = text.trim()
    val afterScheme: String = when {
        trimmed.regionMatches(0, "secondlife://", 0, 13, ignoreCase = true) ->
            trimmed.substring(13)
        else -> {
            val lower = trimmed.lowercase()
            val prefixes = listOf(
                "https://maps.secondlife.com/secondlife/",
                "http://maps.secondlife.com/secondlife/",
                "https://slurl.com/secondlife/",
                "http://slurl.com/secondlife/",
                "https://locations.secondlife.com/secondlife/",
                "http://locations.secondlife.com/secondlife/",
                "https://secondlife.com/secondlife/",
                "http://secondlife.com/secondlife/",
            )
            val hit = prefixes.firstOrNull { lower.startsWith(it) } ?: return null
            trimmed.substring(hit.length)
        }
    }
    if (afterScheme.isBlank()) return null
    // Segments are NOT filtered for empties: the region is the first raw
    // segment, so `secondlife:///128/128/30` refuses (empty region)
    // instead of silently reading "128" as the region.
    val parts = afterScheme.split("/")
    if (parts.isEmpty() || parts.size > 4) return null
    val region = runCatching { URLDecoder.decode(parts[0], Charsets.UTF_8) }.getOrNull()
        ?.trim()?.takeIf { it.isNotBlank() } ?: return null
    fun coord(index: Int, default: Float): Float? {
        if (parts.size <= index) return default
        val raw = parts[index]
        if (raw.isEmpty() || !raw.all { it.isDigit() }) return null
        return raw.toFloatOrNull() ?: return null
    }
    val x = coord(1, 128f) ?: return null
    val y = coord(2, 128f) ?: return null
    val z = coord(3, 30f) ?: return null
    return SlurlTarget(region, x, y, z)
}

// ---- waypoint persistence (spec §6.6 — proposed per-account file) --------------

/**
 * Per-account waypoint file, in the `# linkpoint-camera-presets v1`
 * shape (a small versioned text file under the shell's per-account
 * store, one waypoint per account, written on set/clear). The claim
 * decides whether persistence stands (O353.5, G-U79-4); until it does,
 * this file is the bridge's record and the waypoint is session-local
 * only in the WinUI sense — the file survives a relog, which is the
 * proposed behaviour, labelled as such here.
 */
object WaypointStore {
    const val FILE_HEADER: String = "# linkpoint-waypoint v1"
    private const val FILE_PREFIX: String = "waypoint-"
    private const val FILE_SUFFIX: String = ".txt"

    fun waypointFile(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, FILE_PREFIX + accountSlug(gridKey, username) + FILE_SUFFIX)

    fun serialize(waypoint: Waypoint): String = buildString {
        appendLine(FILE_HEADER)
        appendLine("region_name=${waypoint.regionName ?: ""}")
        appendLine("region_handle=${waypoint.regionHandle}")
        appendLine("x=${waypoint.x}")
        appendLine("y=${waypoint.y}")
        appendLine("z=${waypoint.z}")
        appendLine("source=${waypoint.source.name}")
        appendLine("created_at_ms=${waypoint.createdAtMs}")
    }

    /** Fail-safe parse: any missing or bad value → null (no waypoint). */
    fun parse(text: String?): Waypoint? {
        if (text == null) return null
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val first = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        if (first != FILE_HEADER) return null
        val kv = HashMap<String, String>()
        for (line in lines) {
            val eq = line.indexOf('=')
            if (eq <= 0) return null
            kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        val handle = kv["region_handle"]?.toLongOrNull() ?: return null
        val x = kv["x"]?.toFloatOrNull() ?: return null
        val y = kv["y"]?.toFloatOrNull() ?: return null
        val z = kv["z"]?.toFloatOrNull() ?: return null
        val source = kv["source"]?.let { runCatching { WaypointSource.valueOf(it) }.getOrNull() } ?: return null
        val created = kv["created_at_ms"]?.toLongOrNull() ?: 0L
        val name = kv["region_name"]?.takeIf { it.isNotBlank() }
        return Waypoint(name, handle, x, y, z, source, created)
    }

    fun load(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): Waypoint? {
        val text = AtomicFiles.readTextOrNull(waypointFile(gridKey, username, dir)) ?: return null
        return runCatching { parse(text) }.getOrNull()
    }

    /** Save on set; a null waypoint deletes the file (clear). A corrupt
     * file is left on disk, never deleted, never silently repaired —
     * a later set overwrites it deliberately. */
    fun save(waypoint: Waypoint?, gridKey: String, username: String, dir: File = AtomicFiles.appDir()) {
        val file = waypointFile(gridKey, username, dir)
        if (waypoint == null) {
            runCatching { if (file.isFile) file.delete() }
            return
        }
        AtomicFiles.writeText(file, serialize(waypoint))
    }
}

// ---- the Map tab panel (spec §2, bridge form) -----------------------------------

/**
 * Pure enablement rule for `MinimapPanel`'s Teleport to waypoint button:
 * enabled whenever the session is connected and the waypoint carries a
 * non-blank region name.
 */
fun minimapWaypointTeleportEnabled(waypoint: Waypoint?, connected: Boolean): Boolean =
    connected && !waypoint?.regionName.isNullOrBlank()

/**
 * The MAP tab's M2 minimap: a 300×300 live canvas at the top, zoom
 * segmented buttons, the disabled ROTATE toggle with its honest line,
 * the WAYPOINT row (CLEAR and TELEPORT TO WAYPOINT live when connected
 * with a named waypoint), a SLURL field for the chat-link set
 * path, and the MARKERS list (the spec §10 text-mode section, as rows).
 *
 * The bridge has no full-map tile canvas, so the full-map-tap set path
 * (spec §6.2) has no surface here — a tap on another region's tile
 * cannot happen; the minimap tap is the same-region path. The chat-link
 * set path runs through the SLURL field (the bridge's chat pane has no
 * clickable links yet, so there is no link context menu to hang SET
 * WAYPOINT on — that menu arrives with clickable chat links). The
 * promoted-ping path waits on the U-75 ping feed, which does not exist
 * in the bridge yet.
 */
class MinimapPanel(
    private val gridKey: String,
    private val username: String,
    initialWaypoint: Waypoint? = null,
    /** Camera heading provider (modernization pass 2): the orbit
     *  camera's yaw in radians, or null when no 3D view exists — the
     *  wedge is simply not drawn then, never invented. Main.kt wires
     *  this to View3DPanel.camera.yaw. Declared before [onStatus] so
     *  the trailing-lambda call site keeps binding to onStatus. */
    var cameraYawProvider: (() -> Float?)? = null,
    private val onTeleportWaypoint: ((Waypoint) -> Unit)? = null,
    private val onStatus: (String) -> Unit = {},
) : JPanel() {

    private var region: RegionInfo? = null
    private var nearby: List<NearbyAvatar> = emptyList()
    private var friendIds: Set<Uuid> = emptySet()
    private var selfId: Uuid? = null
    private var zoom: MinimapZoom = MinimapZoom.MEDIUM
    private var showRangeRings: Boolean = true
    private var waypoint: Waypoint? = initialWaypoint

    private val canvas = MinimapCanvas()
    private val statusLabel = JLabel(MINIMAP_NOT_CONNECTED_LINE)
    private val waypointRowLabel = JLabel(MINIMAP_WAYPOINT_EMPTY_LINE)
    private val clearWaypointButton = JButton(PcStrings.desktop("Clear waypoint"))
    private val teleportWaypointButton = JButton(PcStrings.desktop("Teleport to waypoint")).apply {
        isEnabled = false
        toolTipText = MINIMAP_TELEPORT_UNAVAILABLE_LINE
    }
    private val slurlField = JTextField("secondlife://Region/128/128/30", 28)
    private val setFromLinkButton = JButton(PcStrings.desktop("Set waypoint from link"))
    private val markersModel = DefaultListModel<String>()
    private val markersList = JList(markersModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val titleLabel = JLabel(PcStrings.desktop("MINIMAP — MAP · 1030"))
        titleLabel.font = titleLabel.font.deriveFont(Font.BOLD, 13f)
        add(titleLabel)

        canvas.preferredSize = Dimension(MINIMAP_SIZE_PX, MINIMAP_SIZE_PX)
        canvas.maximumSize = Dimension(MINIMAP_SIZE_PX, MINIMAP_SIZE_PX)
        canvas.alignmentX = LEFT_ALIGNMENT
        add(canvas)

        val zoomRow = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT))
        zoomRow.alignmentX = LEFT_ALIGNMENT
        val zoomGroup = ButtonGroup()
        for (level in MinimapZoom.entries) {
            val button = JToggleButton(level.name).apply {
                isSelected = level == zoom
                toolTipText = "Span ${level.spanMetres.toInt()} m"
                addActionListener {
                    zoom = level
                    refreshAll()
                }
            }
            zoomGroup.add(button)
            zoomRow.add(button)
        }
        val rotateButton = JToggleButton(PcStrings.desktop("ROTATE")).apply {
            isEnabled = false
            toolTipText = MINIMAP_ROTATE_UNAVAILABLE_LINE
        }
        val ringsButton = JToggleButton(PcStrings.desktop("RINGS")).apply {
            isSelected = showRangeRings
            toolTipText = PcStrings.desktop("Whisper / Chat / Shout range rings")
            addActionListener {
                showRangeRings = isSelected
                refreshAll()
            }
        }
        zoomRow.add(ringsButton)
        zoomRow.add(rotateButton)
        zoomRow.add(JLabel(MINIMAP_ROTATE_UNAVAILABLE_LINE))
        add(zoomRow)
        add(statusLabel)

        val waypointRow = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT))
        waypointRow.alignmentX = LEFT_ALIGNMENT
        waypointRow.add(waypointRowLabel)
        waypointRow.add(clearWaypointButton)
        waypointRow.add(teleportWaypointButton)
        add(waypointRow)

        clearWaypointButton.addActionListener {
            clearWaypoint()
            onStatus("Waypoint cleared.")
        }
        teleportWaypointButton.addActionListener {
            val current = waypoint
            val handler = onTeleportWaypoint
            if (current != null && handler != null && minimapWaypointTeleportEnabled(current, region != null)) {
                handler(current)
            } else {
                onStatus(MINIMAP_TELEPORT_UNAVAILABLE_LINE)
            }
        }

        val slurlRow = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT))
        slurlRow.alignmentX = LEFT_ALIGNMENT
        slurlRow.add(JLabel(PcStrings.desktop("SLURL:")))
        slurlRow.add(slurlField)
        slurlRow.add(setFromLinkButton)
        add(slurlRow)
        setFromLinkButton.addActionListener { setWaypointFromSlurl(slurlField.text) }
        slurlField.addActionListener { setWaypointFromSlurl(slurlField.text) }

        val markersTitle = JLabel(PcStrings.desktop("MARKERS"))
        markersTitle.font = markersTitle.font.deriveFont(Font.BOLD, 12f)
        markersTitle.alignmentX = LEFT_ALIGNMENT
        add(markersTitle)
        val markersScroll = JScrollPane(markersList)
        markersScroll.alignmentX = LEFT_ALIGNMENT
        add(markersScroll)

        val footnote = JLabel(
            "<html>$MINIMAP_MUTED_DOT_LINE<br>$MINIMAP_PARTY_UNAVAILABLE_LINE<br>" +
                "$MINIMAP_PING_PINS_UNAVAILABLE_LINE</html>",
        )
        footnote.alignmentX = LEFT_ALIGNMENT
        add(footnote)

        canvas.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                onCanvasTap(e.x.toDouble(), e.y.toDouble())
            }
        })

        // Mirror cycle 81 (PR #7): the canvas is one accessible stop with
        // a name, and arrow keys move the waypoint (keyboard navigability
        // = the Windows-parameters equivalent of the Compose grid's
        // keyboard support). The markers JList already navigates by
        // keyboard (Swing default).
        canvas.isFocusable = true
        canvas.accessibleContext.accessibleName = "Minimap"
        canvas.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                onCanvasArrowKey(e.keyCode)
            }
        })

        refreshAll()
    }

    /** The live self position in region metres, or null while disconnected. */
    private fun selfPosition(): Triple<Float, Float, Float>? {
        val pos = region?.position ?: return null
        if (pos.size < 3) return null
        return Triple(pos[0], pos[1], pos[2])
    }

    /** Whether this grid serves map tiles (spec §4.6) — SL grids only. */
    private fun hasMapTiles(): Boolean = gridKey == "agni" || gridKey == "aditi"

    fun updateRegion(next: RegionInfo?) {
        region = next
        refreshAll()
    }

    fun updateNearby(next: List<NearbyAvatar>, nextSelfId: Uuid?) {
        nearby = next
        selfId = nextSelfId
        refreshAll()
    }

    fun updateFriends(friends: List<Friend>) {
        friendIds = friends.map { it.id }.toSet()
        refreshAll()
    }

    /** Set the waypoint (persisted) and refresh. */
    fun setWaypoint(next: Waypoint) {
        waypoint = next
        WaypointStore.save(next, gridKey, username)
        refreshAll()
    }

    fun clearWaypoint() {
        waypoint = null
        WaypointStore.save(null, gridKey, username)
        refreshAll()
    }

    /** The chat-link set path (spec §6.2) in bridge form: the SLURL field. */
    fun setWaypointFromSlurl(text: String): Boolean {
        val target = parseSlurlTarget(text)
        if (target == null) {
            onStatus(MINIMAP_SLURL_BAD_LINE)
            return false
        }
        val current = region
        val sameRegion = current?.name?.equals(target.regionName, ignoreCase = true) == true
        val waypoint = if (sameRegion && current != null) {
            Waypoint(target.regionName, current.handle, target.x, target.y, target.z, WaypointSource.CHAT_LINK)
        } else {
            // Cross-region, name only: no handle exists until a
            // MapBlockReply lookup resolves the name (no lp_map_lookup
            // in the bridge) — the row says the lookup is pending and
            // no distance or bearing is invented (spec §6.3).
            Waypoint(target.regionName, WAYPOINT_UNKNOWN_HANDLE, target.x, target.y, target.z, WaypointSource.CHAT_LINK)
        }
        setWaypoint(waypoint)
        onStatus("Waypoint set: ${formatWaypointRow(waypoint, selfPosition()?.first?.toDouble(), selfPosition()?.second?.toDouble(), region?.handle)}")
        return true
    }

    /** Map tap (spec §6.2): same-region only — the minimap shows only
     * the current region, so a tap can never set a cross-region
     * waypoint. Double-click sets the waypoint only (spec §6.4) — the
     * teleport half waits on the direct-handle verb. */
    fun onCanvasTap(tapPx: Double, tapPy: Double) {
        val self = selfPosition()
        if (self == null || region == null) {
            onStatus("Connect first — the minimap needs your position.")
            return
        }
        val point = minimapTapToRegion(tapPx, tapPy, self.first.toDouble(), self.second.toDouble(), zoom.spanMetres, MINIMAP_SIZE_PX)
        if (point == null) {
            onStatus("Tap inside the minimap circle to set a waypoint.")
            return
        }
        val current = region!!
        setWaypoint(
            Waypoint(current.name, current.handle, point.first.toFloat(), point.second.toFloat(), self.third, WaypointSource.MAP_TAP),
        )
        onStatus("Waypoint set: ${formatWaypointRow(waypoint!!, self.first.toDouble(), self.second.toDouble(), current.handle)}")
    }

    /**
     * Arrow-key waypoint move (mirror cycle 81, PR #7). One step per
     * press, the step 1/32 of the current zoom span so the move tracks
     * the visible scale (2 m CLOSE / 4 m MEDIUM / 8 m FAR). Up is north
     * (+Y), Down south, Left west, Right east. With no waypoint yet the
     * keys plant one at the self position and then move it; a
     * cross-region waypoint is left alone — the keys anchor at self
     * instead of dragging a waypoint whose region the minimap does not
     * show. Clamped to the region square.
     */
    fun onCanvasArrowKey(keyCode: Int) {
        val self = selfPosition()
        val currentRegion = region
        if (self == null || currentRegion == null) {
            onStatus("Connect first — the minimap needs your position.")
            return
        }
        val step = zoom.spanMetres / 32.0
        val anchor = if (waypoint != null && waypoint!!.regionHandle == currentRegion.handle) {
            waypoint!!
        } else {
            Waypoint(
                currentRegion.name, currentRegion.handle,
                self.first, self.second, self.third, WaypointSource.MAP_TAP,
            )
        }
        val (nx, ny) = when (keyCode) {
            KeyEvent.VK_UP -> anchor.x to anchor.y + step.toFloat()
            KeyEvent.VK_DOWN -> anchor.x to anchor.y - step.toFloat()
            KeyEvent.VK_LEFT -> anchor.x - step.toFloat() to anchor.y
            KeyEvent.VK_RIGHT -> anchor.x + step.toFloat() to anchor.y
            else -> return
        }
        setWaypoint(anchor.copy(x = nx.coerceIn(0f, 256f), y = ny.coerceIn(0f, 256f)))
        onStatus("Waypoint set: ${formatWaypointRow(waypoint!!, self.first.toDouble(), self.second.toDouble(), currentRegion.handle)}")
    }

    /** The 1 s poll (spec §4.7): waypoint arrival + marker refresh. */
    fun tick() {
        val current = waypoint
        val self = selfPosition()
        if (current != null && self != null && region != null &&
            current.regionHandle != WAYPOINT_UNKNOWN_HANDLE &&
            current.regionHandle == region!!.handle
        ) {
            val dist = distanceMetres(
                (current.x - self.first).toDouble(),
                (current.y - self.second).toDouble(),
            )
            if (waypointArrived(dist)) {
                clearWaypoint()
                onStatus("Arrived at waypoint — cleared.")
                return
            }
        }
        refreshAll()
    }

    /** Rebuild the status line, waypoint row and MARKERS list from live state. */
    fun refreshAll() {
        val self = selfPosition()
        val currentRegion = region
        // Mirror cycle 81 (PR #7): the canvas description tracks the live
        // region — the name, or the grid coords when it has none.
        canvas.accessibleContext.accessibleName = "Minimap"
        canvas.accessibleContext.accessibleDescription = if (currentRegion == null) {
            MINIMAP_NOT_CONNECTED_LINE
        } else {
            val (gx, gy) = regionGridCoords(currentRegion.handle)
            formatMinimapDescription(currentRegion.name, gx, gy)
        }
        statusLabel.text = when {
            currentRegion == null -> MINIMAP_NOT_CONNECTED_LINE
            !hasMapTiles() -> "live minimap · span ${zoom.spanMetres.toInt()} m · north-up · $MINIMAP_VECTOR_GRID_LINE"
            else -> "live minimap · span ${zoom.spanMetres.toInt()} m · north-up"
        }
        val current = waypoint
        waypointRowLabel.text = if (current == null) {
            MINIMAP_WAYPOINT_EMPTY_LINE
        } else {
            formatWaypointRow(current, self?.first?.toDouble(), self?.second?.toDouble(), currentRegion?.handle)
        }
        clearWaypointButton.isEnabled = current != null
        val canTeleportWaypoint =
            onTeleportWaypoint != null && minimapWaypointTeleportEnabled(current, currentRegion != null)
        teleportWaypointButton.isEnabled = canTeleportWaypoint
        teleportWaypointButton.toolTipText = when {
            canTeleportWaypoint && current != null ->
                "Teleport to ${current.regionName} (${current.x.toInt()}, ${current.y.toInt()}, ${current.z.toInt()})"
            currentRegion == null -> MINIMAP_NOT_CONNECTED_LINE
            current == null -> MINIMAP_WAYPOINT_EMPTY_LINE
            else -> MINIMAP_TELEPORT_UNAVAILABLE_LINE
        }

        markersModel.clear()
        if (currentRegion == null || self == null) {
            markersModel.addElement(MINIMAP_NOT_CONNECTED_LINE)
        } else {
            val selfRow = "YOU — here · SELF"
            markersModel.addElement(selfRow)
            val sorted = nearby.filter { it.id != selfId }.sortedBy { it.distance ?: Double.MAX_VALUE }
            for (avatar in sorted) {
                val kind = markerKindFor(avatar.id, selfId, friendIds, emptySet())
                val dx = (avatar.x - self.first).toDouble()
                val dy = (avatar.y - self.second).toDouble()
                val dist = distanceMetres(dx, dy)
                val brg = bearingDegrees(dx, dy)
                val name = avatar.name?.takeIf { it.isNotBlank() } ?: avatar.id.toString()
                markersModel.addElement(
                    formatMarkerRow(name, kind, dist, brg, avatar.z - self.third.toInt()),
                )
            }
            current?.let {
                markersModel.addElement(
                    formatWaypointRow(it, self.first.toDouble(), self.second.toDouble(), currentRegion.handle),
                )
            }
        }
        canvas.repaint()
    }

    /** The 300×300 live canvas: vector background, markers, waypoint + bearing line. */
    private inner class MinimapCanvas : JPanel() {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val g2 = g as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val size = MINIMAP_SIZE_PX
            // Vector background (spec §4.6): water colour + border + name label.
            g2.color = MINIMAP_WATER_COLOR
            g2.fillRect(0, 0, size, size)
            g2.color = Color.WHITE
            g2.drawRect(0, 0, size - 1, size - 1)
            val currentRegion = region
            val self = selfPosition()
            if (currentRegion == null || self == null) {
                g2.color = Color.WHITE
                g2.drawString(MINIMAP_NOT_CONNECTED_LINE, 12, size / 2)
                return
            }
            g2.color = Color.WHITE
            g2.drawString(currentRegion.name ?: "Unknown region", 8, 16)
            val centre = size / 2.0
            val overlay = MinimapOverlayColors.resolve(PcTheme.uiPalette())
            val navChrome = PcTheme.layout.navChrome
            val themeColors = PcTheme.colors
            val crtEnabled = PcRadarScreen.CRT_LOCAL_DEFAULT
            val savedStroke = g2.stroke
            // PcRadarScreen scope frame, quadrant crosshairs, and per-pack reticle ops.
            g2.color = PcRadarScreen.frameColor(navChrome, themeColors)
            g2.stroke = BasicStroke(PcRadarScreen.frameStrokeWidthPx(navChrome))
            g2.drawRect(0, 0, size - 1, size - 1)
            g2.color = PcRadarScreen.crosshairColor(navChrome, themeColors, crtEnabled)
            g2.stroke = BasicStroke(1f)
            g2.drawLine(centre.toInt(), 0, centre.toInt(), size)
            g2.drawLine(0, centre.toInt(), size, centre.toInt())
            for (op in PcRadarScreen.scopeReticleOps(navChrome, size.toFloat(), size.toFloat(), themeColors, crtEnabled)) {
                paintRadarScopeOp(g2, op)
            }
            // Edge circle (spec §5.5).
            g2.color = Color.WHITE
            g2.stroke = BasicStroke(1f)
            g2.drawOval(0, 0, size, size)
            // Range rings (pass 2): whisper/chat/shout around SELF, styled via PcRadarScreen.
            if (showRangeRings) {
                val sayStyle = PcRadarScreen.sayRingStyle(navChrome, themeColors)
                val shoutStyle = PcRadarScreen.shoutRingStyle(navChrome, themeColors)
                for (ring in visibleRangeRings(zoom.spanMetres, size)) {
                    val r = minimapRingRadiusPx(ring.rangeMetres, zoom.spanMetres, size)
                    when (ring.label) {
                        "Chat" -> {
                            for (op in PcRadarScreen.sayRingExtraOps(
                                navChrome, centre.toFloat(), centre.toFloat(), r.toFloat(), themeColors,
                            )) {
                                paintRadarScopeOp(g2, op)
                            }
                            g2.color = PcOverlayContrast.ensureCompositedContrast(
                                sayStyle.color,
                                MINIMAP_WATER_COLOR,
                                PcColorContrast.WCAG_AA_CHROME,
                            )
                            g2.stroke = radarRingStroke(sayStyle)
                        }
                        "Shout" -> {
                            g2.color = PcOverlayContrast.ensureCompositedContrast(
                                shoutStyle.color,
                                MINIMAP_WATER_COLOR,
                                PcColorContrast.WCAG_AA_CHROME,
                            )
                            g2.stroke = radarRingStroke(shoutStyle)
                        }
                        else -> {
                            g2.color = overlay.rangeRingStroke
                            g2.stroke = BasicStroke(1f)
                        }
                    }
                    g2.drawOval((centre - r).toInt(), (centre - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
                    g2.stroke = BasicStroke(1f)
                    g2.color = overlay.rangeRingLabel
                    g2.drawString(ring.label, (centre + 3).toInt(), (centre - r + 11).toInt())
                }
            }
            g2.stroke = savedStroke
            // Camera-direction wedge (pass 2): where the 3D camera
            // looks, from its real yaw — absent provider, no wedge.
            val yawNow = cameraYawProvider?.invoke()
            if (yawNow != null) {
                val wedge = cameraWedgePoints(centre, cameraBearingDegrees(yawNow), centre * 0.55)
                val xs = wedge.map { it.first.toInt() }.toIntArray()
                val ys = wedge.map { it.second.toInt() }.toIntArray()
                g2.color = overlay.fovWedgeFill
                g2.fillPolygon(xs, ys, wedge.size)
                g2.color = overlay.fovWedgeBorder
                g2.stroke = BasicStroke(1f)
                g2.drawPolygon(xs, ys, wedge.size)
            }
            // Waypoint bearing line first (under the markers).
            val current = waypoint
            if (current != null) {
                drawWaypoint(g2, current, self, currentRegion.handle, centre, overlay)
            }
            // Nearby markers.
            for (avatar in nearby) {
                if (avatar.id == selfId) continue
                val kind = markerKindFor(avatar.id, selfId, friendIds, emptySet())
                val point = minimapPoint(
                    self.first.toDouble(), self.second.toDouble(),
                    avatar.x.toDouble(), avatar.y.toDouble(), zoom.spanMetres, size,
                )
                drawMarker(g2, point, kind, avatar.z - self.third.toInt(), overlay)
            }
            // Self marker: filled circle + white ring + YOU (spec §5.1, M2 plain dot).
            val selfColor = AccessibilityCues.PRESET_SELF
            g2.color = selfColor
            g2.fillOval(centre.toInt() - 6, centre.toInt() - 6, 12, 12)
            g2.color = Color.WHITE
            g2.stroke = BasicStroke(1.5f)
            g2.drawOval(centre.toInt() - 6, centre.toInt() - 6, 12, 12)
            g2.drawString("YOU", centre.toInt() + 9, centre.toInt() + 4)
        }

        private fun drawWaypoint(
            g2: Graphics2D,
            waypoint: Waypoint,
            self: Triple<Float, Float, Float>,
            currentHandle: Long,
            centre: Double,
            overlay: MinimapOverlayPalette,
        ) {
            val size = MINIMAP_SIZE_PX
            if (waypoint.regionHandle == WAYPOINT_UNKNOWN_HANDLE) return // name only: no line, no dot (§6.3)
            if (waypoint.regionHandle == currentHandle) {
                val point = minimapPoint(
                    self.first.toDouble(), self.second.toDouble(),
                    waypoint.x.toDouble(), waypoint.y.toDouble(), zoom.spanMetres, size,
                )
                // Bearing line from the self marker to the waypoint.
                g2.color = Color.YELLOW
                g2.stroke = BasicStroke(1.5f)
                g2.drawLine(centre.toInt(), centre.toInt(), point.px.toInt(), point.py.toInt())
                drawFlag(g2, point.px.toInt(), point.py.toInt(), overlay)
                val dist = distanceMetres(
                    (waypoint.x - self.first).toDouble(), (waypoint.y - self.second).toDouble(),
                )
                val brg = bearingDegrees(
                    (waypoint.x - self.first).toDouble(), (waypoint.y - self.second).toDouble(),
                )
                g2.color = Color.WHITE
                g2.drawString("${formatDistance(dist)} · ${"%.0f".format(brg)}°", point.px.toInt() + 8, point.py.toInt())
            } else {
                // Cross-region: region bearing line to the edge circle, never a dot (§6.3).
                val brg = regionBearingDegrees(currentHandle, waypoint.regionHandle)
                val rad = Math.toRadians(brg)
                val ex = centre + sin(rad) * centre
                val ey = centre - cos(rad) * centre
                g2.color = Color.YELLOW
                g2.stroke = BasicStroke(1.5f)
                g2.drawLine(centre.toInt(), centre.toInt(), ex.toInt(), ey.toInt())
                g2.color = Color.WHITE
                g2.drawString(waypoint.regionName ?: "Unknown region", ex.toInt() - 30, ey.toInt() - 6)
            }
        }

        /** Waypoint flag glyph: a pole with a triangular flag and contrasting outline (WCAG G209). */
        private fun drawFlag(g2: Graphics2D, x: Int, y: Int, overlay: MinimapOverlayPalette) {
            val flag = java.awt.Polygon(
                intArrayOf(x, x + 12, x),
                intArrayOf(y - 14, y - 10, y - 6),
                3,
            )
            g2.color = overlay.waypointFlagOutline
            g2.stroke = BasicStroke(4f)
            g2.drawLine(x, y, x, y - 14)
            g2.color = Color.YELLOW
            g2.stroke = BasicStroke(2f)
            g2.drawLine(x, y, x, y - 14)
            g2.fillPolygon(flag)
            g2.color = overlay.waypointFlagOutline
            g2.stroke = BasicStroke(1f)
            g2.drawPolygon(flag)
        }

        /** One marker: shape by kind, never colour-only (spec §5). */
        private fun drawMarker(
            g2: Graphics2D,
            point: MinimapPoint,
            kind: MarkerKind,
            dzMetres: Int,
            overlay: MinimapOverlayPalette,
        ) {
            val x = point.px.toInt()
            val y = point.py.toInt()
            val alt = altitudeMark(dzMetres)
            if (point.clamped) {
                // Edge arrow: triangle pointing outward + distance label (§5.5).
                val cx = MINIMAP_SIZE_PX / 2.0
                val dx = point.px - cx
                val dy = point.py - cx
                val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1.0)
                val ux = dx / len
                val uy = dy / len
                val px = (x - ux * 8).toInt()
                val py = (y - uy * 8).toInt()
                val tri = java.awt.Polygon(
                    intArrayOf(x, (px + (-uy * 6).toInt()), (px + (uy * 6).toInt())),
                    intArrayOf(y, (py + (ux * 6).toInt()), (py - (ux * 6).toInt())),
                    3,
                )
                if (kind == MarkerKind.OTHER) {
                    g2.color = overlay.otherAvatarHalo
                    g2.stroke = BasicStroke(2.5f)
                    g2.drawPolygon(tri)
                }
                g2.color = markerColor(kind)
                g2.fillPolygon(tri)
                g2.color = Color.WHITE
                g2.drawString(alt, x + 8, y)
                return
            }
            when (kind) {
                MarkerKind.FRIEND -> {
                    g2.color = markerColor(kind)
                    g2.fillOval(x - 5, y - 5, 10, 10)
                }
                MarkerKind.OTHER -> {
                    val diamond = java.awt.Polygon(
                        intArrayOf(x, x + 6, x, x - 6),
                        intArrayOf(y - 6, y, y + 6, y),
                        4,
                    )
                    g2.color = overlay.otherAvatarHalo
                    g2.stroke = BasicStroke(3.5f)
                    g2.drawPolygon(diamond)
                    g2.color = markerColor(kind)
                    g2.stroke = BasicStroke(1.5f)
                    g2.drawPolygon(diamond)
                }
                MarkerKind.PARTY -> {
                    // Double ring (spec §5.4). The LEADER word tag is NOT
                    // drawn here: the panel holds no party snapshot, so
                    // it cannot know the leader — the tag arrives with
                    // the party snapshot (U-78).
                    g2.color = markerColor(kind)
                    g2.fillOval(x - 5, y - 5, 10, 10)
                    g2.color = Color.WHITE
                    g2.drawOval(x - 8, y - 8, 16, 16)
                }
                MarkerKind.SELF -> {
                    g2.color = markerColor(kind)
                    g2.fillOval(x - 5, y - 5, 10, 10)
                }
            }
            if (alt.isNotEmpty()) {
                g2.color = Color.WHITE
                g2.drawString(alt, x + 8, y - 6)
            }
        }

        /** The U-74 cue colour for a kind — the shape carries the
         * distinction; the colour only reinforces it (K-M44-1). */
        private fun markerColor(kind: MarkerKind): Color = when (kind) {
            MarkerKind.SELF -> AccessibilityCues.PRESET_SELF
            MarkerKind.FRIEND -> AccessibilityCues.PRESET_SELF
            MarkerKind.OTHER -> AccessibilityCues.PRESET_OTHER_AVATAR
            MarkerKind.PARTY -> AccessibilityCues.PRESET_SELF
        }
    }
}
