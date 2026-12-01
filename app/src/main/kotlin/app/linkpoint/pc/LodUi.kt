package app.linkpoint.pc

import java.util.Locale

/**
 * Mesh LOD UI — the Settings LOD section + the 3D-view debug overlay
 * (design §6, `lod-ui-spec.md` session 167, mirror cycle 14). The
 * bridge-app landing of the spec's §3/§4 surfaces on top of the
 * cycle-13 LOD port (`MeshLod.kt` + `MeshLodFetcher.kt` + the
 * `SceneRenderer` LOD wiring). Everything in this file is pure and
 * covered by `--selftest`; the Swing controls live in `Main.kt` (the
 * Settings tab) and `View3DPanel.kt` (the overlay label), and the
 * renderer-side state lives in `SceneRenderer.kt`.
 *
 * O-LOD-UI-3 — ANSWERED HERE, honestly: the cycle-13 port does NOT
 * carry the selected LOD per drawn object. `SceneRenderer.facesFor`
 * resolves the LOD into a local used only as a `meshCache` key; nothing
 * records it per object, and there is no selection surface at all
 * (G-LOD-4). So the per-selected-object card (§4.2) is
 * SPECIFIED-NOT-SHIPPED this cycle: the overlay shows "No selection"
 * and the histogram is the only live overlay piece. This cycle adds the
 * one renderer-side piece the histogram needs — the renderer counts its
 * own resolved details per frame into `SceneRenderer.lastLodHistogram`
 * — which is the renderer reporting what it resolved, not a second
 * resolver in the shell (K-LOD-3). The card ships when a selection
 * surface + per-object LOD carriage exist; it is never faked here.
 *
 * WinUI 3 position (spec-only, M3 — as prior cycles recorded): the
 * Settings LOD section is SETTINGS · 4030 and the overlay toggle lives
 * in the 3D view's GFX strip, one value shared with the Settings
 * toggle. This bridge panel is the parity reference, not a second
 * settings store; the WinUI 3 shell translates this section, never a
 * second console/panel.
 *
 * Traps, carried from the spec: the `lodName` strings are UNPINNED
 * (O-LOD-UI-2 — the s235 capture "lowest/low/medium/high_lod" vs the
 * cycle-13 SelfTest "lowest_lod"/"high_lod"), so the card shows the
 * detail NUMBER only ("LOD 2"), never a guessed name; the histogram
 * strip labels below are the spec §4.3 strip's own labels, not a
 * `lodName` claim. Draw distance is NOT `lodFactor` (K-LOD-2):
 * `lodFactor` degrades objects, draw distance removes them. No Quality
 * Preset, no texture-discards control, no per-object LOD override
 * (§3.4). Telemetry verbosity does NOT toggle the overlay (§4.1).
 * Pref scope (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4) —
 * this file does not decide it. Histogram poll cost is unmeasured
 * (G-LOD-11) — 1 Hz is assumed.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile
 * exists in this sandbox; the WinUI 3 LOD UI is the M3 follow-up.
 */
object LodUi {
    /** `RenderVolumeLODFactor` minimum (`llappviewer.cpp:570`). */
    val LOD_FACTOR_MIN: Float = MeshLod.MIN_LOD_FACTOR

    /**
     * Upper slider cap — a LINKPOINT CHOICE, never viewer parity:
     * `MAX_LOD_FACTOR` is UNPINNED from the official viewer
     * (O-LOD-UI-1). The claim session reads the viewer's clamp site
     * and replaces this cap or confirms 4.0.
     */
    const val LOD_FACTOR_MAX = 4.0f

    /** `RenderVolumeLODFactor` default (`settings.xml:10294`). */
    val LOD_FACTOR_DEFAULT: Float = MeshLod.DEFAULT_LOD_FACTOR

    /**
     * The viewer's `RenderAvatarLODFactor` (design §6) — SHOWN, never
     * wired: no avatar-LOD resolver exists (§3.2), so the control stays
     * disabled, the value is NOT persisted, and it is never fed into the
     * mesh `lodFactor` (avatar LOD and mesh LOD are separate prefs with
     * separate defaults, 0.5 vs 1.0).
     */
    const val AVATAR_LOD_FACTOR_DEFAULT = 0.5f

    /** Draw-distance slider range (a Linkpoint choice until pinned — G-LOD-9). */
    const val DRAW_DISTANCE_MIN = 16
    const val DRAW_DISTANCE_MAX = 512

    /** Draw-distance default: the trunk's `MAX_DISTANCE`. */
    const val DRAW_DISTANCE_DEFAULT = 192

    /** Histogram poll interval (spec §4.3 — the diagnostics spec's D1 rule). */
    const val HISTOGRAM_POLL_MS = 1000L

    /** The slider range, clamped at the `llappviewer.cpp:570` lower bound. */
    fun clampLodFactor(value: Float): Float =
        if (value.isNaN()) LOD_FACTOR_DEFAULT else value.coerceIn(LOD_FACTOR_MIN, LOD_FACTOR_MAX)

    /** The slider range, a Linkpoint choice until pinned (G-LOD-9). */
    fun clampDrawDistance(value: Int): Int = value.coerceIn(DRAW_DISTANCE_MIN, DRAW_DISTANCE_MAX)

    /**
     * The three persisted LOD prefs (spec §7): `renderVolumeLodFactor`,
     * `drawDistance`, `showLodDebug`. The avatar LOD factor is
     * deliberately NOT a field — it is not persisted (§3.2/§7).
     */
    data class LodSettings(
        val lodFactor: Float,
        val drawDistance: Int,
        val showLodDebug: Boolean,
    ) {
        /** The same values with both ranges clamped. */
        fun clamped(): LodSettings =
            LodSettings(clampLodFactor(lodFactor), clampDrawDistance(drawDistance), showLodDebug)

        /** RESET restores the viewer's 1.0 default, keeping the rest. */
        fun withResetFactor(): LodSettings = copy(lodFactor = LOD_FACTOR_DEFAULT)

        companion object {
            /** Factory defaults: factor 1.0, 192 m, overlay off. */
            fun defaults(): LodSettings = LodSettings(LOD_FACTOR_DEFAULT, DRAW_DISTANCE_DEFAULT, false)
        }
    }

    /**
     * Counts of DRAWN mesh objects by resolved detail (0 = lowest …
     * 3 = highest), as the renderer counted them this frame. Prim /
     * sculpt / avatar / tree objects carry no LOD and are not counted:
     * the histogram is mesh LOD only (§4.4, title "MESH LOD").
     */
    data class LodHistogram(val lowest: Int, val low: Int, val medium: Int, val highLod: Int) {
        /** The count at one detail (0–3, clamped). */
        fun detailCount(detail: Int): Int = when (detail.coerceIn(0, 3)) {
            0 -> lowest
            1 -> low
            2 -> medium
            else -> highLod
        }

        /** The total number of drawn mesh objects this frame. */
        fun total(): Int = lowest + low + medium + highLod
    }

    /**
     * The selected object's resolved LOD + the inputs that produced it,
     * as the renderer reported them — every input is nullable, and a
     * null input renders as "—", never a shell-side recomputation
     * (K-LOD-3). Null [LodSelected] (no selection) is the normal state
     * until a selection surface exists (G-LOD-4).
     */
    data class LodSelected(
        val detail: Int,
        val distance: Float?,
        val radius: Float?,
        val tan: Float?,
        val lodFactor: Float?,
    )

    /** Distance, 1 decimal (§4.2); null renders as "—". */
    fun formatDistance(distance: Float?): String =
        distance?.let { String.format(Locale.US, "%.1f m", it) } ?: "—"

    /** Radius, 2 decimals (§4.2); null renders as "—". */
    fun formatRadius(radius: Float?): String =
        radius?.let { String.format(Locale.US, "%.2f m", it) } ?: "—"

    /** tan, 4 decimals (§4.2); null renders as "—". */
    fun formatTan(tan: Float?): String =
        tan?.let { String.format(Locale.US, "%.4f", it) } ?: "—"

    /** `lodFactor`, 2 decimals (§4.2); null renders as "—". */
    fun formatLodFactor(lodFactor: Float?): String =
        lodFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "—"

    /**
     * The histogram strip (§4.3): "lowest N · low N · medium N ·
     * high_lod N". Zero objects at a detail show `0`, never "—". A
     * null histogram — no frame yet since the overlay was enabled —
     * shows "—", not zeros: zeros would claim a measurement that has
     * not happened.
     */
    fun formatLodHistogram(histogram: LodHistogram?): String =
        histogram?.let {
            "lowest ${it.lowest} · low ${it.low} · medium ${it.medium} · high_lod ${it.highLod}"
        } ?: "—"

    /**
     * The per-selected-object card (§4.2). The detail is shown as a
     * NUMBER only ("LOD 2") until the canonical `lodName` strings are
     * pinned (O-LOD-UI-2) — never a guessed name. Null selection is
     * "No selection" and nothing else.
     */
    fun formatLodCard(selected: LodSelected?): String {
        if (selected == null) return "No selection"
        return "LOD ${selected.detail.coerceIn(0, 3)}\n" +
            "Distance: ${formatDistance(selected.distance)}\n" +
            "Radius: ${formatRadius(selected.radius)}\n" +
            "tan: ${formatTan(selected.tan)}\n" +
            "LOD factor: ${formatLodFactor(selected.lodFactor)}"
    }

    /**
     * The distance cull: an object is drawn when its distance from the
     * camera eye is at or inside [drawDistance]; beyond it, it is not
     * drawn. The boundary is inclusive (at exactly the distance the
     * object is still drawn — "beyond this distance are not drawn").
     * A NaN distance is never inside: the comparison is false.
     */
    fun withinDrawDistance(distance: Float, drawDistance: Int): Boolean =
        distance <= drawDistance.toFloat()
}
