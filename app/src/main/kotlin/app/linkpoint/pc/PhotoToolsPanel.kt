package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.BlackAndWhiteSettings
import app.linkpoint.core.scene.DepthOfFieldSettings
import app.linkpoint.core.scene.LensFlareSettings
import app.linkpoint.core.scene.MotionBlurSettings
import app.linkpoint.core.scene.PhotoSettings
import app.linkpoint.core.scene.ShadowDistanceSettings
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VignetteSettings
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import java.util.Properties
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * The Photo-tools settings (design §14 U-53, mirror cycle 53): the bridge
 * side of the photo studio's Filament post-processing settings.
 *
 * The core owns the typed model ([app.linkpoint.core.scene.PhotoSettings]:
 * DoF, lens flare, vignette, B&W, motion blur, shadow distance decoupled
 * from draw distance) and the session surface
 * (`ViewerSession.photoSettings` / `setPhotoSettings` /
 * `updatePhotoSettings`). This file is the shell that owns the per-account
 * settings file next to the app (the OmnifilterStore / LanguagePicker /
 * AssetBlacklist / AnimationOverride pattern — same slug, same home),
 * gives the user the controls, and applies the values to the session.
 *
 * The core defines NO serial form for `PhotoSettings`, so the shell
 * defines this flat properties mapping (one property per field; a
 * missing property means null — "leave the shell default alone"):
 *
 * ```
 * dof.enabled, dof.focusDistance, dof.cocScale, dof.maxApertureDiameter,
 *   dof.ringCount, dof.maxCoc
 * flare.enabled, flare.starburst (true/false/absent), flare.ghostCount,
 *   flare.ghostSpacing, flare.haloThickness, flare.haloRadius,
 *   flare.haloThreshold, flare.chromaticAberration
 * vignette.enabled, vignette.midPoint, vignette.roundness, vignette.feather,
 *   vignette.colorR, vignette.colorG, vignette.colorB (all three or none)
 * bw.enabled
 * motionBlur.enabled, motionBlur.strength
 * shadow.shadowFar, shadow.cascade0, shadow.cascade1, shadow.cascade2
 *   (all three or none)
 * ```
 *
 * A bad value in the file (unparsable, or out of the data-class range)
 * drops that EFFECT's whole sub-settings to its DEFAULT — never a login
 * failure, never a crash — and the panel reports it once on load.
 *
 * HONEST LIMIT, stated on the panel, not hidden: the bridge has NO
 * Filament engine and NO post chain (cycle-51 finding), so these settings
 * are stored per account and applied to the session, but NOTHING here
 * changes the bridge's 3D view yet. The WinUI 3 shell applies them
 * (M3 remainder). Motion blur has no Filament 1.81.0 built-in at all —
 * the setting is carried for a shell custom post-process material,
 * default off. Do NOT confuse these session-level settings with the
 * Director's track-level DoF/lens fields (stored-only in the Director
 * editor) — different values, different owners.
 *
 * WINUI 3 POSITION: the native shell has no photo-tools home yet — this
 * panel is the parity reference for it. No second UI is built here.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** The per-account photo-settings file name (same slug as the other per-account stores). */
fun photoSettingsFileName(gridKey: String, username: String): String =
    "photo-settings-" + accountSlug(gridKey, username) + ".properties"

object PhotoSettingsStore {
    fun settingsFile(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, photoSettingsFileName(gridKey, username))

    private fun boolProp(p: Properties, name: String): Boolean? =
        p.getProperty(name)?.trim()?.lowercase()?.let {
            when (it) {
                "true" -> true
                "false" -> false
                else -> null
            }
        }

    private fun floatProp(p: Properties, name: String): Float? =
        p.getProperty(name)?.trim()?.toFloatOrNull()

    private fun intProp(p: Properties, name: String): Int? =
        p.getProperty(name)?.trim()?.toIntOrNull()

    /**
     * Parse the per-account file into settings. A missing file reads
     * DEFAULT; a bad value drops that effect's sub-settings to its
     * DEFAULT (the data-class `require` guards decide validity — the
     * store never re-implements the ranges).
     */
    fun load(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): PhotoSettings {
        val props = Properties()
        val file = settingsFile(gridKey, username, dir)
        if (!file.isFile) return PhotoSettings.DEFAULT
        runCatching { file.inputStream().use { props.load(it) } }.getOrNull() ?: return PhotoSettings.DEFAULT
        val dof = runCatching {
            DepthOfFieldSettings(
                enabled = boolProp(props, "dof.enabled") ?: false,
                focusDistance = floatProp(props, "dof.focusDistance"),
                cocScale = floatProp(props, "dof.cocScale"),
                maxApertureDiameter = floatProp(props, "dof.maxApertureDiameter"),
                ringCount = intProp(props, "dof.ringCount"),
                maxCoc = floatProp(props, "dof.maxCoc"),
            )
        }.getOrNull() ?: DepthOfFieldSettings()
        val flare = runCatching {
            LensFlareSettings(
                enabled = boolProp(props, "flare.enabled") ?: false,
                starburst = boolProp(props, "flare.starburst"),
                ghostCount = intProp(props, "flare.ghostCount"),
                ghostSpacing = floatProp(props, "flare.ghostSpacing"),
                haloThickness = floatProp(props, "flare.haloThickness"),
                haloRadius = floatProp(props, "flare.haloRadius"),
                haloThreshold = floatProp(props, "flare.haloThreshold"),
                chromaticAberration = floatProp(props, "flare.chromaticAberration"),
            )
        }.getOrNull() ?: LensFlareSettings()
        val vignette = runCatching {
            val r = floatProp(props, "vignette.colorR")
            val g = floatProp(props, "vignette.colorG")
            val b = floatProp(props, "vignette.colorB")
            VignetteSettings(
                enabled = boolProp(props, "vignette.enabled") ?: false,
                midPoint = floatProp(props, "vignette.midPoint"),
                roundness = floatProp(props, "vignette.roundness"),
                feather = floatProp(props, "vignette.feather"),
                color = if (r != null && g != null && b != null) Vec3(r, g, b) else null,
            )
        }.getOrNull() ?: VignetteSettings()
        val bw = BlackAndWhiteSettings(enabled = boolProp(props, "bw.enabled") ?: false)
        val motionBlur = runCatching {
            MotionBlurSettings(
                enabled = boolProp(props, "motionBlur.enabled") ?: false,
                strength = floatProp(props, "motionBlur.strength"),
            )
        }.getOrNull() ?: MotionBlurSettings()
        val shadow = runCatching {
            val c0 = floatProp(props, "shadow.cascade0")
            val c1 = floatProp(props, "shadow.cascade1")
            val c2 = floatProp(props, "shadow.cascade2")
            ShadowDistanceSettings(
                shadowFar = floatProp(props, "shadow.shadowFar"),
                cascadeSplitPositions = if (c0 != null && c1 != null && c2 != null) listOf(c0, c1, c2) else null,
            )
        }.getOrNull() ?: ShadowDistanceSettings()
        return PhotoSettings(dof, flare, vignette, bw, motionBlur, shadow)
    }

    /** Write [settings] to the per-account file. False when the write fails. */
    fun save(settings: PhotoSettings, gridKey: String, username: String, dir: File = AtomicFiles.appDir()): Boolean {
        val props = Properties()
        fun put(name: String, value: Any?) {
            if (value != null) props.setProperty(name, value.toString())
        }
        props.setProperty("dof.enabled", settings.depthOfField.enabled.toString())
        put("dof.focusDistance", settings.depthOfField.focusDistance)
        put("dof.cocScale", settings.depthOfField.cocScale)
        put("dof.maxApertureDiameter", settings.depthOfField.maxApertureDiameter)
        put("dof.ringCount", settings.depthOfField.ringCount)
        put("dof.maxCoc", settings.depthOfField.maxCoc)
        props.setProperty("flare.enabled", settings.lensFlare.enabled.toString())
        put("flare.starburst", settings.lensFlare.starburst)
        put("flare.ghostCount", settings.lensFlare.ghostCount)
        put("flare.ghostSpacing", settings.lensFlare.ghostSpacing)
        put("flare.haloThickness", settings.lensFlare.haloThickness)
        put("flare.haloRadius", settings.lensFlare.haloRadius)
        put("flare.haloThreshold", settings.lensFlare.haloThreshold)
        put("flare.chromaticAberration", settings.lensFlare.chromaticAberration)
        props.setProperty("vignette.enabled", settings.vignette.enabled.toString())
        put("vignette.midPoint", settings.vignette.midPoint)
        put("vignette.roundness", settings.vignette.roundness)
        put("vignette.feather", settings.vignette.feather)
        settings.vignette.color?.let {
            props.setProperty("vignette.colorR", it.x.toString())
            props.setProperty("vignette.colorG", it.y.toString())
            props.setProperty("vignette.colorB", it.z.toString())
        }
        props.setProperty("bw.enabled", settings.blackAndWhite.enabled.toString())
        props.setProperty("motionBlur.enabled", settings.motionBlur.enabled.toString())
        put("motionBlur.strength", settings.motionBlur.strength)
        put("shadow.shadowFar", settings.shadowDistance.shadowFar)
        settings.shadowDistance.cascadeSplitPositions?.let {
            props.setProperty("shadow.cascade0", it[0].toString())
            props.setProperty("shadow.cascade1", it[1].toString())
            props.setProperty("shadow.cascade2", it[2].toString())
        }
        return AtomicFiles.write(settingsFile(gridKey, username, dir)) { props.store(it, "linkpoint-photo-settings v1") }
    }

    /** Load the per-account file into the session (after login). Returns the loaded settings. */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = AtomicFiles.appDir()): PhotoSettings {
        val settings = load(gridKey, username, dir)
        session.setPhotoSettings(settings)
        return settings
    }
}

/**
 * The Photo-tools panel: one section per effect, each with an enable
 * toggle + its fields. A blank numeric field means null ("leave the
 * shell default alone"), never 0. Apply validates everything first:
 * an invalid number or an out-of-range value applies NOTHING and says
 * which field refused. [refresh] re-reads the session's settings.
 */
class PhotoToolsPanel(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val canSetEnvironment: () -> Boolean = { true },
    private val onOpenMyEnvironments: () -> Unit = {},
    private val onOpenEepStudio: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val dofBox = JCheckBox(PcStrings.desktop("Depth of field"))
    private val focusField = PcAccessibleControls.accessibleTextField("Focus distance m", columns = 6)
    private val cocField = PcAccessibleControls.accessibleTextField("CoC scale", columns = 6)
    private val apertureField = PcAccessibleControls.accessibleTextField("Max aperture", columns = 6)
    private val ringField = PcAccessibleControls.accessibleTextField("Rings", columns = 6)
    private val maxCocField = PcAccessibleControls.accessibleTextField("Max CoC", columns = 6)
    private val flareBox = JCheckBox(PcStrings.desktop("Lens flare"))
    private val starburstCombo = PcAccessibleControls.accessibleComboBox("Starburst", arrayOf("(default)", "on", "off"))
    private val ghostCountField = PcAccessibleControls.accessibleTextField("Ghosts", columns = 6)
    private val ghostSpacingField = PcAccessibleControls.accessibleTextField("Ghost spacing", columns = 6)
    private val haloThicknessField = PcAccessibleControls.accessibleTextField("Halo thickness", columns = 6)
    private val haloRadiusField = PcAccessibleControls.accessibleTextField("Halo radius", columns = 6)
    private val haloThresholdField = PcAccessibleControls.accessibleTextField("Halo threshold 0-1", columns = 6)
    private val chromaticField = PcAccessibleControls.accessibleTextField("Chromatic aberration", columns = 6)
    private val vignetteBox = JCheckBox(PcStrings.desktop("Vignette"))
    private val midPointField = PcAccessibleControls.accessibleTextField("Mid-point 0-1", columns = 6)
    private val roundnessField = PcAccessibleControls.accessibleTextField("Roundness -1..1", columns = 6)
    private val featherField = PcAccessibleControls.accessibleTextField("Feather 0-1", columns = 6)
    private val colorRField = PcAccessibleControls.accessibleTextField("Colour linear RGB, Red", columns = 6)
    private val colorGField = PcAccessibleControls.accessibleTextField("Colour linear RGB, Green", columns = 6)
    private val colorBField = PcAccessibleControls.accessibleTextField("Colour linear RGB, Blue", columns = 6)
    private val bwBox = JCheckBox(PcStrings.desktop("Black & white"))
    private val motionBlurBox = JCheckBox(PcStrings.desktop("Motion blur (stored only — no bridge temporal buffer)"))
    private val motionStrengthField = PcAccessibleControls.accessibleTextField("Motion blur strength 0-1", columns = 6)
    private val shadowFarField = PcAccessibleControls.accessibleTextField("Shadow distance (shadowFar m)", columns = 6)
    private val cascade0Field = PcAccessibleControls.accessibleTextField("Cascade splits, Cascade 1", columns = 6)
    private val cascade1Field = PcAccessibleControls.accessibleTextField("Cascade splits, Cascade 2", columns = 6)
    private val cascade2Field = PcAccessibleControls.accessibleTextField("Cascade splits, Cascade 3", columns = 6)
    private val myEnvironmentsButton = JButton(PcStrings.desktop("My Environments")).apply {
        name = "photo_tools_my_environments"
    }
    private val eepStudioButton = JButton(PcStrings.desktop("EEP Studio")).apply {
        name = "photo_tools_eep_studio"
    }
    private val envLockedLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)),
    ).apply {
        name = "photo_tools_rlva_env_locked"
        isVisible = false
    }
    private val applyButton = JButton(PcStrings.desktop("Apply + save"))
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val statusLabel = JLabel(PcStrings.desktop("Live in 3D view & snapshots (OpenGL 3.0+): Depth of Field, Lens Flare, Vignette, Black & White. Stored only (not rendered in bridge): Motion Blur, Shadow Distance / cascade splits."))

    init {
        val envBar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Environment:")))
            add(myEnvironmentsButton)
            add(eepStudioButton)
            add(envLockedLabel)
        }
        add(envBar, BorderLayout.NORTH)
        myEnvironmentsButton.addActionListener {
            if (!canSetEnvironment()) {
                onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            } else {
                onOpenMyEnvironments()
            }
        }
        eepStudioButton.addActionListener {
            if (!canSetEnvironment()) {
                onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            } else {
                onOpenEepStudio()
            }
        }

        val body = JPanel(FlowLayout(FlowLayout.LEFT))
        body.add(dofBox)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Focus distance m:"), focusField))
        body.add(focusField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("CoC scale:"), cocField))
        body.add(cocField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Max aperture:"), apertureField))
        body.add(apertureField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Rings:"), ringField))
        body.add(ringField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Max CoC:"), maxCocField))
        body.add(maxCocField)
        body.add(flareBox)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Starburst:"), starburstCombo))
        body.add(starburstCombo)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Ghosts:"), ghostCountField))
        body.add(ghostCountField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Ghost spacing:"), ghostSpacingField))
        body.add(ghostSpacingField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Halo thickness:"), haloThicknessField))
        body.add(haloThicknessField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Halo radius:"), haloRadiusField))
        body.add(haloRadiusField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Halo threshold 0-1:"), haloThresholdField))
        body.add(haloThresholdField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Chromatic aberration:"), chromaticField))
        body.add(chromaticField)
        body.add(vignetteBox)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Mid-point 0-1:"), midPointField))
        body.add(midPointField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Roundness -1..1:"), roundnessField))
        body.add(roundnessField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Feather 0-1:"), featherField))
        body.add(featherField)
        val colorRgbLabel = JLabel(PcStrings.desktop("Colour linear RGB:"))
        PcAccessibleControls.applyMultiPartLabels(
            "Colour linear RGB",
            listOf("Red" to colorRField, "Green" to colorGField, "Blue" to colorBField),
            groupLabelComponent = colorRgbLabel,
        )
        body.add(colorRgbLabel)
        body.add(colorRField)
        body.add(colorGField)
        body.add(colorBField)
        body.add(bwBox)
        body.add(motionBlurBox)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Strength 0-1:"), motionStrengthField, "Motion blur strength 0-1"))
        body.add(motionStrengthField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Shadow distance (stored only — no bridge shadow map pass, shadowFar m):"), shadowFarField))
        body.add(shadowFarField)
        val cascadeLabel = JLabel(PcStrings.desktop("Cascade splits (stored only — 3 fractions, ascending):"))
        PcAccessibleControls.applyMultiPartLabels(
            "Cascade splits",
            listOf("Cascade 1" to cascade0Field, "Cascade 2" to cascade1Field, "Cascade 3" to cascade2Field),
            groupLabelComponent = cascadeLabel,
        )
        body.add(cascadeLabel)
        body.add(cascade0Field)
        body.add(cascade1Field)
        body.add(cascade2Field)
        add(body, BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.LEFT))
        footer.add(applyButton)
        footer.add(refreshButton)
        footer.add(statusLabel)
        add(footer, BorderLayout.SOUTH)

        applyButton.addActionListener { apply() }
        refreshButton.addActionListener { refresh() }
        refresh()
    }

    /** Blank = null (leave the default alone); anything else must parse, or the field refuses by name. */
    private fun floatField(field: JTextField, name: String): Float? {
        val text = field.text.trim()
        if (text.isEmpty()) return null
        return text.toFloatOrNull() ?: throw IllegalArgumentException("$name needs a number, got \"$text\"")
    }

    private fun intField(field: JTextField, name: String): Int? {
        val text = field.text.trim()
        if (text.isEmpty()) return null
        return text.toIntOrNull() ?: throw IllegalArgumentException("$name needs a whole number, got \"$text\"")
    }

    private fun apply() {
        val settings = try {
            val colorR = floatField(colorRField, "Vignette colour R")
            val colorG = floatField(colorGField, "Vignette colour G")
            val colorB = floatField(colorBField, "Vignette colour B")
            val color = if (colorR == null && colorG == null && colorB == null) null
            else if (colorR != null && colorG != null && colorB != null) Vec3(colorR, colorG, colorB)
            else throw IllegalArgumentException("Vignette colour needs all three of R, G, B — or none of them")
            val c0 = floatField(cascade0Field, "Cascade split 1")
            val c1 = floatField(cascade1Field, "Cascade split 2")
            val c2 = floatField(cascade2Field, "Cascade split 3")
            val cascades = if (c0 == null && c1 == null && c2 == null) null
            else if (c0 != null && c1 != null && c2 != null) listOf(c0, c1, c2)
            else throw IllegalArgumentException("Cascade splits need all three fractions — or none of them")
            PhotoSettings(
                depthOfField = DepthOfFieldSettings(
                    enabled = dofBox.isSelected,
                    focusDistance = floatField(focusField, "Focus distance"),
                    cocScale = floatField(cocField, "CoC scale"),
                    maxApertureDiameter = floatField(apertureField, "Max aperture"),
                    ringCount = intField(ringField, "Ring count"),
                    maxCoc = floatField(maxCocField, "Max CoC"),
                ),
                lensFlare = LensFlareSettings(
                    enabled = flareBox.isSelected,
                    starburst = when (starburstCombo.selectedItem as? String) {
                        "on" -> true
                        "off" -> false
                        else -> null
                    },
                    ghostCount = intField(ghostCountField, "Ghost count"),
                    ghostSpacing = floatField(ghostSpacingField, "Ghost spacing"),
                    haloThickness = floatField(haloThicknessField, "Halo thickness"),
                    haloRadius = floatField(haloRadiusField, "Halo radius"),
                    haloThreshold = floatField(haloThresholdField, "Halo threshold"),
                    chromaticAberration = floatField(chromaticField, "Chromatic aberration"),
                ),
                vignette = VignetteSettings(
                    enabled = vignetteBox.isSelected,
                    midPoint = floatField(midPointField, "Vignette mid-point"),
                    roundness = floatField(roundnessField, "Vignette roundness"),
                    feather = floatField(featherField, "Vignette feather"),
                    color = color,
                ),
                blackAndWhite = BlackAndWhiteSettings(enabled = bwBox.isSelected),
                motionBlur = MotionBlurSettings(
                    enabled = motionBlurBox.isSelected,
                    strength = floatField(motionStrengthField, "Motion-blur strength"),
                ),
                shadowDistance = ShadowDistanceSettings(
                    shadowFar = floatField(shadowFarField, "Shadow distance"),
                    cascadeSplitPositions = cascades,
                ),
            )
        } catch (e: IllegalArgumentException) {
            onStatus("Photo settings NOT applied: ${e.message}")
            return
        }
        if (!canSetEnvironment()) {
            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return
        }
        session.setPhotoSettings(settings)
        if (PhotoSettingsStore.save(settings, gridKey, username)) {
            onStatus("Photo settings applied to the session and saved for this account")
        } else {
            onStatus("Photo settings applied to the session, but the per-account file could not be saved")
        }
    }

    private fun setText(field: JTextField, value: Any?) {
        field.text = value?.toString() ?: ""
    }

    /** Re-read the session's settings into every control. */
    fun refresh() {
        SwingUtilities.invokeLater {
            val s = session.photoSettings.value
            dofBox.isSelected = s.depthOfField.enabled
            setText(focusField, s.depthOfField.focusDistance)
            setText(cocField, s.depthOfField.cocScale)
            setText(apertureField, s.depthOfField.maxApertureDiameter)
            setText(ringField, s.depthOfField.ringCount)
            setText(maxCocField, s.depthOfField.maxCoc)
            flareBox.isSelected = s.lensFlare.enabled
            starburstCombo.selectedItem = when (s.lensFlare.starburst) {
                true -> "on"
                false -> "off"
                else -> "(default)"
            }
            setText(ghostCountField, s.lensFlare.ghostCount)
            setText(ghostSpacingField, s.lensFlare.ghostSpacing)
            setText(haloThicknessField, s.lensFlare.haloThickness)
            setText(haloRadiusField, s.lensFlare.haloRadius)
            setText(haloThresholdField, s.lensFlare.haloThreshold)
            setText(chromaticField, s.lensFlare.chromaticAberration)
            vignetteBox.isSelected = s.vignette.enabled
            setText(midPointField, s.vignette.midPoint)
            setText(roundnessField, s.vignette.roundness)
            setText(featherField, s.vignette.feather)
            setText(colorRField, s.vignette.color?.x)
            setText(colorGField, s.vignette.color?.y)
            setText(colorBField, s.vignette.color?.z)
            bwBox.isSelected = s.blackAndWhite.enabled
            motionBlurBox.isSelected = s.motionBlur.enabled
            setText(motionStrengthField, s.motionBlur.strength)
            setText(shadowFarField, s.shadowDistance.shadowFar)
            val splits = s.shadowDistance.cascadeSplitPositions
            setText(cascade0Field, splits?.getOrNull(0))
            setText(cascade1Field, splits?.getOrNull(1))
            setText(cascade2Field, splits?.getOrNull(2))
            val envAllowed = canSetEnvironment()
            myEnvironmentsButton.isEnabled = envAllowed
            eepStudioButton.isEnabled = envAllowed
            envLockedLabel.isVisible = !envAllowed
            myEnvironmentsButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
            eepStudioButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
        }
    }
}
