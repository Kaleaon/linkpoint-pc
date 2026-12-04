package app.linkpoint.pc

/**
 * Screen-space refraction texture bind for water — Windows bridge
 * port (mirror cycle 118, Android 11b5e5d2, design §6 water; Phase 5
 * track, step (c)+(d)).
 *
 * Port of Linkpoint-Android `WaterPrimRenderer.bindRefractionMap` +
 * `EnvironmentRenderer.bindRefractionMap` (NEW in 11b5e5d2:
 * identity-gated, same pattern as the cubemap bind) and the bind
 * state in `WorldRenderer.syncEnvironment` (beside the cubemap bind).
 *
 * The RefractionPass texture (the scene behind the water, water
 * entities excluded) feeds every water instance: the resolver decides
 * the bind from the incoming texture and the one currently applied,
 * the holder owns the applied state, and a prim created after the
 * texture landed starts in the bound state — never on the analytic
 * path until a rebind that may never come.
 *
 * Bridge translation (see mirror118-windows-spec.md §3):
 * - D118-2 EQUALITY: the trunk gate is referential identity (`===`)
 *   over Filament `Texture` objects. The bridge handle is a GL texture
 *   id (`Int`), not an object, so the ported gate uses value equality
 *   (`==`): for Filament `Texture` the two coincide (no `equals`
 *   override), while `===` over boxed `Int`s would be wrong above 127.
 *   The resolver stays generic so the decision is testable with
 *   stand-in strings, exactly as the trunk test does.
 * - The trunk has TWO bind shapes and the bridge keeps both: prim
 *   water applies the bind to every live instance on change
 *   ([PcPrimWaterRefractionBind], the `PcPrimWaterEnvBind` shape),
 *   region water carries an `enabled` flag
 *   ([PcRegionWaterRefractionBind], the trunk `EnvironmentRenderer`
 *   shape — `uUseRefraction` is set 1 once on a real bind and
 *   restored to 0 + white placeholder on unbind, never re-set).
 * - The pass has no GL target yet (mirror cycle 117 scaffold:
 *   [PcRefractionPass.hasGlTarget] is false, `textureId` is null),
 *   so the feed is null and every bind resolves no-change — the
 *   `uUseRefraction` guard stays 0 and no pixel changes until the GL
 *   half lands. The decision + the per-prim starting state are live,
 *   the pixels are not yet (same shape as F91-2).
 *
 * WinUI 3 position: the native shell carries the same contract when
 * its renderer has a refraction pass — the pass texture (Filament
 * `Texture`, as on the trunk) bound to the water material's
 * `uRefractionMap` with `uUseRefraction` 1/0, the identity-gated
 * rebind, and the create-after-bind rule. Its handle type is the
 * Filament `Texture`, so the trunk's `===` gate applies there
 * verbatim — D118-2 is bridge-only. UNVERIFIED-ON-WINDOWS until Joe
 * runs it on his PC; no Filament entity exists for a water prim yet,
 * so nothing on screen changes from this file alone.
 */

/**
 * Which refraction texture a water material instance samples
 * (design §6, R/D/P; trunk `bindRefractionMap`, ported
 * field-for-field).
 */
data class PcRefractionMapBind<T>(
    /** The instance's parameters must move this sync; false writes nothing. */
    val changed: Boolean,
    /**
     * Texture to bind to `uRefractionMap` when [changed] is true; null
     * restores the white placeholder (the unbind). Meaningless when
     * [changed] is false.
     */
    val texture: T?,
    /**
     * Set `uUseRefraction` 1 when [changed] is true; false keeps the
     * analytic path. Meaningless when [changed] is false.
     */
    val useRefraction: Boolean,
)

/**
 * Decide the refraction-texture bind for one water material instance
 * from the incoming texture and the one currently applied to it.
 *
 * - same texture (including null-to-null) → no change: the instance
 *   already shows the right thing, and the flag is never re-set;
 * - a real texture → bind it and set `uUseRefraction` 1;
 * - null after a real texture → restore the placeholder and set the
 *   flag 0 (the analytic path resumes).
 *
 * A fresh instance resolves against "nothing applied" (`applied = null`):
 * with a texture already bound it takes the texture at once, with none
 * it stays on its white-placeholder defaults — so a prim that appears
 * after the texture lands never shows the analytic path until a
 * (possibly never-coming) rebind.
 */
fun <T> resolvePcRefractionMapBind(texture: T?, applied: T?): PcRefractionMapBind<T> {
    if (texture == applied) return PcRefractionMapBind(false, null, false)
    return if (texture != null) PcRefractionMapBind(true, texture, true)
    else PcRefractionMapBind(true, null, false)
}

/**
 * The refraction-texture bind state for prim water — the bridge
 * analogue of the trunk `WaterPrimRenderer`'s `appliedRefractionMap`
 * + `bindRefractionMap()`, over GL texture ids (`Int?`; null = the
 * analytic fog-tint path).
 *
 * The caller owns the application: [bind] returns the resolved bind
 * and the caller applies it to every live prim-water instance only
 * when [PcRefractionMapBind.changed] is true (the trunk's
 * `for (pw in prims.values) applyRefractionMapBind(pw.mi, bind)` is
 * `SceneRenderer.syncWaterPrimRefractionMap`). [bindForNewPrim] is
 * the create-time resolve — a prim uploaded after the texture landed
 * starts in the bound state.
 */
class PcPrimWaterRefractionBind {
    /** GL texture id currently bound to prim water, or null (analytic). */
    var appliedTextureId: Int? = null
        private set

    /** True once a refraction texture is bound (flag 1 on the instances). */
    val isBound: Boolean get() = appliedTextureId != null

    /**
     * Bind the refraction texture into prim water (design §6, R/D/P):
     * [textureId] is the RefractionPass target's GL id, or null before
     * the first resize / after teardown. Resolves against the applied
     * state, stores the passed id, and returns the bind — the caller
     * applies it only when `changed` is true. A null bind after a null
     * bind is a no-change, never a re-set.
     */
    fun bind(textureId: Int?): PcRefractionMapBind<Int> {
        val bind = resolvePcRefractionMapBind(textureId, appliedTextureId)
        appliedTextureId = textureId
        return bind
    }

    /**
     * The bind for a prim created right now: resolve the currently
     * applied texture against "nothing applied" — changed with the
     * texture when one is bound, unchanged when none is (the white
     * placeholder + flag-0 defaults stand).
     */
    fun bindForNewPrim(): PcRefractionMapBind<Int> =
        resolvePcRefractionMapBind(appliedTextureId, null)
}

/**
 * The refraction-texture bind state for region water — the bridge
 * analogue of the trunk `EnvironmentRenderer`'s `appliedRefractionMap`
 * + `refractionMapEnabled` + `bindRefractionMap()`, over GL texture
 * ids (`Int?`; null = the analytic fog-tint path).
 *
 * Region water is one surface, so there is no per-prim map — the
 * single recorded id IS the state, and [isEnabled] is the trunk's
 * `refractionMapEnabled` flag: set 1 once on a real bind, restored
 * to 0 on unbind, never re-set while the same texture stays bound.
 * The caller applies the bind only when [PcRefractionMapBind.changed]
 * is true (`SceneRenderer.syncRegionWaterRefractionMap`).
 */
class PcRegionWaterRefractionBind {
    /** GL texture id currently bound to region water, or null (analytic). */
    var appliedTextureId: Int? = null
        private set

    /** True once a refraction texture is bound (flag 1 on the instance). */
    var isEnabled: Boolean = false
        private set

    /**
     * Bind the refraction texture into region water (design §6,
     * R/D/P): [textureId] is the RefractionPass target's GL id, or
     * null before the first resize / after teardown. A real texture
     * binds it and enables the flag (once — a rebind of the same id
     * is a no-change and never re-sets the flag); null after a real
     * texture restores the placeholder and disables the flag; null
     * while never enabled is a no-change.
     */
    fun bind(textureId: Int?): PcRefractionMapBind<Int> {
        if (textureId == appliedTextureId) return PcRefractionMapBind(false, null, false)
        return if (textureId != null) {
            appliedTextureId = textureId
            isEnabled = true
            PcRefractionMapBind(true, textureId, true)
        } else if (isEnabled) {
            appliedTextureId = null
            isEnabled = false
            PcRefractionMapBind(true, null, false)
        } else {
            appliedTextureId = null
            PcRefractionMapBind(false, null, false)
        }
    }
}
