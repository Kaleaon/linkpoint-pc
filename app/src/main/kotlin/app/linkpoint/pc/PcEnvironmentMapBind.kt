package app.linkpoint.pc

/**
 * Reflections-cubemap bind for prim water — Windows bridge port
 * (mirror cycle 91, Android 0985e441, design §6 W-3).
 *
 * Port of Linkpoint-Android `core/env/EnvironmentMapBind.kt` (NEW in
 * 0985e441: `EnvironmentMapBind<T>` + `resolveEnvironmentMapBind`) and
 * the bind state in `WaterPrimRenderer` (`appliedEnvironmentMap` +
 * `bindEnvironmentMap()` + the create-time initial resolve).
 *
 * The region water already reflects the reflections cubemap (design §6
 * W-3); prim water fell back to the analytic atmosphereColor. Now the
 * same cubemap feeds every prim-water instance: the resolver decides
 * the bind from the incoming texture and the one currently applied,
 * the holder owns the applied state, and a prim created after the
 * cubemap landed starts in the bound state — never on the analytic
 * path until a rebind that may never come.
 *
 * Bridge translation (see mirror91-windows-spec.md §2):
 * - D91-1 EQUALITY: the trunk gate is referential identity (`===`)
 *   over Filament `Texture` objects. The bridge handle is a GL texture
 *   id (`Int`), not an object, so the ported gate uses value equality
 *   (`==`): for Filament `Texture` the two coincide (no `equals`
 *   override), while `===` over boxed `Int`s would be wrong above 127.
 *   The resolver stays generic so the decision is testable with
 *   stand-in strings, exactly as the trunk test does.
 * - The bridge has NO reflections cubemap source yet (no
 *   DynamicCubemap / ReflectionsManager port — F91-1) and its lit
 *   program has NO cubemap sampler (`uEnvironmentMap` /
 *   `uUseEnvironmentMap` do not exist; the only texture units are 2D)
 *   — so there is no GL texture to bind and no region-water bind to
 *   sit beside either (the bridge region water is analytic too).
 *   What lands here is the decision + the per-prim starting state
 *   (`SceneRenderer.waterPrimEnvMap`), which the sampler bind
 *   (F91-2, gated on F91-1) will read. Until then
 *   `SceneRenderer.syncWaterPrimEnvironmentMap(null)` is the standing
 *   call site and the analytic path stands, exactly as before.
 * - The underwater variant is NOT in the trunk commit ("the remaining
 *   follow-up") and is not mirrored here either (C91-3).
 *
 * WinUI 3 position: the native shell carries the same contract when
 * its renderer has a reflections cubemap — the cubemap texture
 * (Filament `Texture`, as on the trunk) bound to the prim-water
 * material's `uEnvironmentMap` with `uUseEnvironmentMap` 1/0, the
 * identity-gated rebind, and the create-after-bind rule. Its handle
 * type is the Filament `Texture`, so the trunk's `===` gate applies
 * there verbatim — D91-1 is bridge-only. UNVERIFIED-ON-WINDOWS until
 * Joe runs it on his PC; no Filament entity exists for a water prim
 * yet, so nothing on screen changes from this file alone.
 */

/**
 * Which reflections-cubemap texture a water material instance samples
 * (design §6, W-3; trunk `EnvironmentMapBind`, ported field-for-field).
 */
data class PcEnvironmentMapBind<T>(
    /** The instance's parameters must move this sync; false writes nothing. */
    val changed: Boolean,
    /**
     * Texture to bind to `uEnvironmentMap` when [changed] is true; null
     * restores the white placeholder (the unbind). Meaningless when
     * [changed] is false.
     */
    val texture: T?,
    /**
     * Set `uUseEnvironmentMap` 1 when [changed] is true; false keeps the
     * analytic path. Meaningless when [changed] is false.
     */
    val useEnvironmentMap: Boolean,
)

/**
 * Decide the reflections-cubemap bind for one water material instance
 * from the incoming texture and the one currently applied to it.
 *
 * - same texture (including null-to-null) → no change: the instance
 *   already shows the right thing, and the flag is never re-set;
 * - a real texture → bind it and set `uUseEnvironmentMap` 1;
 * - null after a real texture → restore the placeholder and set the
 *   flag 0 (the analytic path resumes).
 *
 * A fresh instance resolves against "nothing applied" (`applied = null`):
 * with a cubemap already bound it takes the cubemap at once, with none
 * it stays on its white-placeholder defaults — so a prim that appears
 * after the cubemap lands never shows the analytic path until a
 * (possibly never-coming) rebind.
 */
fun <T> resolvePcEnvironmentMapBind(texture: T?, applied: T?): PcEnvironmentMapBind<T> {
    if (texture == applied) return PcEnvironmentMapBind(false, null, false)
    return if (texture != null) PcEnvironmentMapBind(true, texture, true)
    else PcEnvironmentMapBind(true, null, false)
}

/**
 * The reflections-cubemap bind state for prim water — the bridge
 * analogue of the trunk `WaterPrimRenderer`'s `appliedEnvironmentMap`
 * + `bindEnvironmentMap()`, over GL texture ids (`Int?`; null = the
 * analytic atmosphereColor path).
 *
 * The caller owns the application: [bind] returns the resolved bind
 * and the caller applies it to every live prim-water instance only
 * when [PcEnvironmentMapBind.changed] is true (the trunk's
 * `for (pw in prims.values) applyEnvironmentMapBind(pw.mi, bind)` is
 * `SceneRenderer.syncWaterPrimEnvironmentMap`). [bindForNewPrim] is
 * the create-time resolve — a prim uploaded after the cubemap landed
 * starts in the bound state.
 */
class PcPrimWaterEnvBind {
    /** GL texture id currently bound to prim water, or null (analytic). */
    var appliedTextureId: Int? = null
        private set

    /** True once a cubemap is bound (flag 1 on the instances). */
    val isBound: Boolean get() = appliedTextureId != null

    /**
     * Bind the reflections cubemap into prim water (design §6, W-3):
     * [textureId] is the reflections cubemap's GL id, or null when the
     * cubemap was torn down or never built. Resolves against the
     * applied state, stores the passed id, and returns the bind — the
     * caller applies it only when `changed` is true. A null bind after
     * a null bind is a no-change, never a re-set.
     */
    fun bind(textureId: Int?): PcEnvironmentMapBind<Int> {
        val bind = resolvePcEnvironmentMapBind(textureId, appliedTextureId)
        appliedTextureId = textureId
        return bind
    }

    /**
     * The bind for a prim created right now: resolve the currently
     * applied cubemap against "nothing applied" — changed with the
     * cubemap when one is bound, unchanged when none is (the white
     * placeholder + flag-0 defaults stand).
     */
    fun bindForNewPrim(): PcEnvironmentMapBind<Int> =
        resolvePcEnvironmentMapBind(appliedTextureId, null)
}
