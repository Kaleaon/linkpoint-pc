package app.linkpoint.pc

/**
 * Per-eye refraction bind state machine — Windows bridge port
 * (mirror cycle 119, Android e5839404, design §6 water; Killer
 * Frost water prims, Phase 5 track, step (c)+(d)).
 *
 * Port of the trunk `WorldRenderer` stereo-branch bind rules in
 * `doFrame` + the new `bindWaterRefractionMap` (NEW in e5839404):
 * each eye of the stereoscopic preview renders its own
 * behind-water scene and the matching texture is bound before that
 * eye's main render, so the water in each half samples the scene
 * from its own eye instead of the last mono-pass texture.
 *
 * Bridge translation (see SceneRenderer's per-eye seams):
 * - D119-1 EYE SPLIT: the trunk resizes the eye passes to the eye
 *   viewports (width/2 and width-width/2) in `surfaceChanged`; the
 *   bridge's `frame()` is the surfaceChanged analogue, and the
 *   resize seams live on the renderer, not here — this class owns
 *   only the bind decision + the stereo/mono state.
 * - D119-2 NULL LEAVES THE BIND ALONE: the trunk's
 *   `refractionPassLeft.texture?.let { bindWaterRefractionMap(it) }`
 *   — a null eye texture (pass not yet resized) never switches
 *   refraction off for that eye. [bindEye] returns false and changes
 *   nothing applied when the texture is null. The *bind* is what the
 *   null spares; the stereo-path flag still records that the stereo
 *   branch ran (the trunk sets `lastStereoApplied = true` at the end
 *   of the stereo branch unconditionally — D119-3).
 * - D119-3 FLAG IS ABOUT THE PATH, NOT THE BIND: [lastStereoApplied]
 *   is true once an eye seam has run and mono has not been restored
 *   — even when the eye texture was null and no bind issued. The
 *   restore then rebinds the mono texture (a no-change through the
 *   identity gate when mono is already bound), exactly as the trunk's
 *   mono branch does.
 * - D119-4 BIND ORDER: the binds land after `update()` and before
 *   each main render, so they win over the ~1/s mono bind the sync
 *   applies for that frame; binding left then right in one frame
 *   applies each in turn ([boundEye] tracks the last eye bound).
 *   In the bridge the mono sync is per-frame, not ~1/s, so the
 *   per-eye bind wins only until the next mono `frame()` — the
 *   ordering rule is the same, the window is one frame.
 * - D119-5 MONO RESTORE: leaving stereo restores the mono texture
 *   now instead of waiting for the next sync — [restoreMono] issues
 *   the restore exactly once per stereo exit; a second call issues
 *   nothing. The caller binds the mono texture, which may itself be
 *   null before the first resize: the holders resolve that as the
 *   white placeholder + `uUseRefraction` 0 (the trunk's policy —
 *   "a null texture binds the white placeholder", e5839404).
 * - D119-6 CUBEMAP STAYS MONO: the 360° cubemap capture has no
 *   per-eye pass and keeps sampling the mono texture. This class
 *   has no cubemap input and no cubemap output — no call here can
 *   move the cubemap bind, which the renderer still feeds only from
 *   the mono path (`reflectionsManager`).
 *
 * This class decides; it applies nothing. The caller ([SceneRenderer])
 * owns the application: it calls [bindEye] per eye and applies the
 * returned decision through `bindWaterRefractionMap` (prim + region
 * holders), and calls [restoreMono] from the mono path. The GL half
 * has not landed, so every pass texture is null today and the binds
 * resolve no-change — the decision + the state machine are live, the
 * pixels are not yet (same shape as F91-2 / cycle 118).
 *
 * WinUI 3 position: the native shell carries the same contract when
 * its stereo path renders — one refraction pass per eye (Filament
 * `Texture`, as on the trunk), resized to the eye viewport, rendered
 * from the eye's pose, bound before that eye's main render, null
 * leaves the bind alone, mono restored on exit. The bridge piece is
 * the parity reference; no second stereo path is built here — the
 * bridge `frame()` stays mono, and the WinUI stereo half
 * (`StereoscopicOptions` + `XrSeam.eyeViews`) is spec-only.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Which eye of the stereoscopic preview a refraction texture belongs to. */
enum class PcRefractionEye {
    LEFT,
    RIGHT,
}

/**
 * The per-eye refraction bind state for the stereoscopic preview —
 * the bridge analogue of the trunk `WorldRenderer` stereo-branch
 * bind state (`lastStereoApplied` + the per-eye `bindWaterRefractionMap`
 * calls in `doFrame`), over GL texture ids (`Int?`; null = no texture
 * yet — the analytic path stays put).
 */
class PcStereoRefractionBind {
    /**
     * True once a stereo eye bind seam has run and the mono texture
     * has not been restored — the trunk's `lastStereoApplied`.
     * Set on every eye seam entry (D119-3), cleared by [restoreMono].
     */
    var lastStereoApplied: Boolean = false
        private set

    /**
     * Which eye's texture is currently bound, or null when the mono
     * texture (or nothing) is bound. Tracks the last eye a bind
     * issued for — left then right in one frame ends at RIGHT
     * (D119-4). Cleared by [restoreMono].
     */
    var boundEye: PcRefractionEye? = null
        private set

    /**
     * Bind one eye's refraction texture (design §6, R/D/P): [textureId]
     * is the eye pass's GL id, or null before the first resize / before
     * the GL half lands. Returns true when a bind was issued (the
     * caller applies it through `bindWaterRefractionMap`); false when
     * the texture is null — the current bind is left alone (D119-2),
     * so the water keeps whatever it already samples. Records the
     * stereo path either way (D119-3).
     */
    fun bindEye(eye: PcRefractionEye, textureId: Int?): Boolean {
        lastStereoApplied = true
        if (textureId == null) return false
        boundEye = eye
        return true
    }

    /**
     * Restore the mono refraction texture on leaving stereo (design
     * §6, R/D/P). Returns true exactly once per stereo exit — the
     * caller then binds the mono texture through
     * `bindWaterRefractionMap` (which may itself be null; the holders
     * resolve that per D119-5) — and false when stereo never ran or
     * mono was already restored, so the mono path never rebinds for
     * a stereo exit that did not happen.
     */
    fun restoreMono(): Boolean {
        if (!lastStereoApplied) return false
        lastStereoApplied = false
        boundEye = null
        return true
    }
}
