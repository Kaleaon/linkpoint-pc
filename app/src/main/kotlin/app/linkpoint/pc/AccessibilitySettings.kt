package app.linkpoint.pc

import java.awt.Color
import java.io.File
import kotlin.math.exp

/**
 * U-74 Accessibility pack — the bridge app's shell-side piece (mirror cycle 43).
 *
 * Reference: the WinUI 3 shell spec
 * `goals/linkpoint-viewer-for-windows-continual-development/hidden_files/u74-accessibility-spec.md`
 * (936 lines, SPEC not a claim) + the Apple session 347 survey
 * (`session347-u74-survey.md`, F347.1–F347.11, T1–T7) + design §14 U-74.
 * This file owns only what a shell must own without a base half: the
 * `# linkpoint-accessibility-settings v1` settings model + fail-safe
 * parse (the spec §6.1 RECOMMENDED shape — the U-74 base claim pins the
 * format when it lands, G-U74-4; until then this is the bridge's
 * implementation of the recommended shape, not a core format), the
 * per-account store (the Omnifilter/CmdLine precedent: a file next to
 * the app, NOT the spec's `%LOCALAPPDATA%\Linkpoint\Accessibility\`
 * path — that path is the WinUI shell's pin), the Okabe-Ito cue-swap
 * resolver for the M2 chat cues (spec §3), the text-scale math (spec
 * §2.1, T2/T3), the seven `accessibility_*` capability keys (spec §8),
 * and the Director smoothing-gate rule (spec §5, T10).
 *
 * Honest limits, stated here so a later edit does not silently claim
 * them (the spec's §9 M2/M3 split):
 * - NO base half exists (no U-74 queue item; base-claim pre-stage
 *   only). There is no `lp_accessibility_get_settings` /
 *   `lp_accessibility_set_settings` to call — the C-ABI names are
 *   PROPOSED-ONLY until the claim freezes them. The file is the record
 *   until then; nothing is pushed to a session (spec §6.2's login push
 *   is a follow-up that rides the base claim).
 * - Live captions are NEVER a toggle in v1 (D-U74-S5): the voice
 *   engine has no audio tap (VoiceSession.kt KDoc — "Nothing here runs
 *   on, or allocates in, an audio callback"). `captionsMode` is always
 *   "unavailable"; any other stored value fails safe to it.
 * - High contrast is DISABLED in M2 (G-U74-3): no Ktheme variant is
 *   minted, so the toggle must not write a user-chosen `true`. The
 *   file always serialises the default `false` in v1.
 * - Reduce motion is stored, not yet gated anywhere in this bridge:
 *   the Swing shell has no animated UI to gate (no parallax, no
 *   transitions, no camera bob), and the Director smoothing gate is a
 *   U-66 follow-up (spec §5, O-U74-7) — the gate rule below is the pin
 *   the follow-up consumes. The fresh-install initial value is `false`
 *   on this bridge: the Windows animation-effects system read (D-U74-10,
 *   G-U74-11) belongs to the native layer; this bridge has no Win32
 *   read and does not fake one.
 * - Text size applies to the chat panes in this bridge (local chat +
 *   IM + group transcripts). Whole-shell scaling follows the K19
 *   typography tokenisation in the WinUI shell; the bridge does not
 *   pretend a font walk over the Swing tree is the same thing.
 * - There is no `largeType` key anywhere in pc-seed (zero hits) — the
 *   settings spec's UI & DENSITY checkbox was never built in the
 *   bridge, so the T13 migration has nothing to migrate here. The
 *   migration rule applies at the WinUI layer where the checkbox lived.
 * - The colourblind preset recolours the chat NAME spans only in M2
 *   (spec §3: the M3/M4 cues — radar dots, nameplates, voice meters —
 *   have no host in this bridge yet). The bridge has no accent token:
 *   an other-avatar name renders uncoloured by default (the line's
 *   normal colour); the preset gives it #0072B2.
 * Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** UI text scaling (spec §2.1): the enum replaces the `largeType` boolean. */
enum class TextScale(val key: String, val label: String, val multiplier: Float) {
    SYSTEM("system", "System", 1.0f),
    LARGE("large", "Large", 1.25f),
    EXTRA_LARGE("extra_large", "Extra Large", 1.50f),
    MAXIMUM("maximum", "200% (Maximum)", 2.0f);

    /** Scaled size in points (spec §10 T2/T3: 16 pt → 20.0 / 24.0 / 32.0; 14 pt → 17.5 / 21.0 / 28.0; 12 pt → 15.0 / 18.0 / 24.0). */
    fun scaled(basePt: Float): Float = basePt * multiplier

    companion object {
        fun fromKey(key: String?): TextScale =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/** Colourblind preset (spec §2.2): one Okabe-Ito mapping for all three presets in v1 (D-U74-3). */
enum class ColourblindPreset(val key: String, val label: String) {
    OFF("off", "Off"),
    PROTAN("protan", "Protanopia"),
    DEUTAN("deutan", "Deuteranopia"),
    TRITAN("tritan", "Tritanopia");

    companion object {
        fun fromKey(key: String?): ColourblindPreset =
            entries.firstOrNull { it.key == key } ?: OFF
    }
}

/** The chat cue a colourblind preset recolours (spec §3, M2 rows only). */
enum class ChatCueKind {
    /** Chat name, other avatar. Default: uncoloured (the bridge has no accent token). Preset: #0072B2 blue. */
    OTHER_AVATAR,

    /** Chat outgoing (self) — the "You" / outgoing role. Default: the bridge's outgoing green. Preset: #009E73. */
    SELF,

    /** Chat object (scripted). Default: the bridge's object blue. Preset: #E69F00 orange. */
    OBJECT,

    /** Chat system — italic type style, never colour (unchanged by any preset). */
    SYSTEM,
}

/**
 * The Okabe-Ito cue mapping (spec §2.2/§3 — Wong 2011, published).
 * One mapping for all three presets in v1 (D-U74-3): the palette stays
 * mutually distinguishable under protanopia, deuteranopia AND
 * tritanopia by construction, so v1 ships one mapping and records the
 * user's type for per-type tuning later (O-U74-4). `null` means the cue
 * keeps its default colour — the cue is never colour-only (spec §3 T5:
 * shape/label carries the meaning with colour removed).
 */
object AccessibilityCues {
    /** Other-avatar name under any preset: #0072B2 blue. */
    val PRESET_OTHER_AVATAR: Color = Color(0x00, 0x72, 0xB2)

    /** Self/outgoing name under any preset: #009E73 bluish green. */
    val PRESET_SELF: Color = Color(0x00, 0x9E, 0x73)

    /** Object name under any preset: #E69F00 orange. */
    val PRESET_OBJECT: Color = Color(0xE6, 0x9F, 0x00)

    /** The bridge's outgoing green (Main.kt outgoingAttrs) — the SELF default. */
    val DEFAULT_SELF: Color = Color(0x1E, 0x6B, 0x2E)

    /** The bridge's object blue (Main.kt objectAttrs) — the OBJECT default. */
    val DEFAULT_OBJECT: Color = Color(0x1F, 0x4E, 0x79)

    /**
     * The colour for a chat name of [kind] under [preset], or `null`
     * when the cue keeps its default colour (other-avatar default is
     * uncoloured; system is italic gray and never recoloured).
     */
    fun chatNameColor(kind: ChatCueKind, preset: ColourblindPreset): Color? = when (kind) {
        ChatCueKind.OTHER_AVATAR -> if (preset == ColourblindPreset.OFF) null else PRESET_OTHER_AVATAR
        ChatCueKind.SELF -> if (preset == ColourblindPreset.OFF) DEFAULT_SELF else PRESET_SELF
        ChatCueKind.OBJECT -> if (preset == ColourblindPreset.OFF) DEFAULT_OBJECT else PRESET_OBJECT
        ChatCueKind.SYSTEM -> null
    }

    /** One split of a local-chat line into (timestamp, name, body), or null when the line has no name span (system lines). */
    data class ChatLineParts(val timestamp: String, val name: String, val body: String)

    /**
     * Splits `"[hh:mm:ss] Name: text"` (and `"[hh:mm:ss] Name (object): text"`)
     * into its three spans. The name span is the cue the preset recolours;
     * the timestamp and body keep the line's own attributes. Returns null
     * for lines with no `": "` after the timestamp (system lines
     * `"[hh:mm:ss] * text"` carry no name to recolour).
     */
    fun splitChatLine(line: String): ChatLineParts? {
        if (!line.startsWith("[")) return null
        val close = line.indexOf("] ")
        if (close < 0) return null
        val colon = line.indexOf(": ", close + 2)
        if (colon < 0) return null
        return ChatLineParts(
            timestamp = line.substring(0, close + 2),
            name = line.substring(close + 2, colon),
            body = line.substring(colon),
        )
    }
}

/**
 * The per-account accessibility settings (spec §6.1, five fields — the
 * remap table is NOT a field here; it lives in the controller mappings
 * file, K-U74-1). The `captionsMode` field exists so a future captions
 * claim has somewhere to put the mode; the shell never writes another
 * value in v1. `highContrast` is always `false` in v1 (no Ktheme
 * variant minted); the field exists so the mint has somewhere to put it.
 */
data class AccessibilitySettings(
    val colourblind: ColourblindPreset = ColourblindPreset.OFF,
    val highContrast: Boolean = false,
    val textScale: TextScale = TextScale.SYSTEM,
    val reduceMotion: Boolean = false,
    val captionsMode: String = CAPTIONS_UNAVAILABLE,
) {
    /** Serialises to the `# linkpoint-accessibility-settings v1` format text (spec §6.1). */
    fun serialize(): String = buildString {
        appendLine(FORMAT_HEADER)
        appendLine("colourblind=${colourblind.key}")
        appendLine("high_contrast=$highContrast")
        appendLine("text_scale=${textScale.key}")
        appendLine("reduce_motion=$reduceMotion")
        appendLine("captions_mode=$captionsMode")
    }

    companion object {
        const val FORMAT_HEADER = "# linkpoint-accessibility-settings v1"
        const val CAPTIONS_UNAVAILABLE = "unavailable"

        val DEFAULT = AccessibilitySettings()

        /**
         * Fail-safe parse (the TextModeSettings pattern): blank lines,
         * `#` comments and unknown keys are ignored; a missing or
         * unparseable value fails safe to its default. A bad file can
         * never silently blind the client or silently enable a preset.
         * `captions_mode` fails safe to "unavailable" for ANY other
         * value — v1 never stores another mode.
         */
        fun parse(text: String): AccessibilitySettings {
            var colourblind = ColourblindPreset.OFF
            var highContrast = false
            var textScale = TextScale.SYSTEM
            var reduceMotion = false
            var captionsMode = CAPTIONS_UNAVAILABLE
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq < 0) continue
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim()
                when (key) {
                    "colourblind" -> colourblind = ColourblindPreset.fromKey(value)
                    "high_contrast" -> highContrast = value.equals("true", ignoreCase = true)
                    "text_scale" -> textScale = TextScale.fromKey(value)
                    "reduce_motion" -> reduceMotion = value.equals("true", ignoreCase = true)
                    "captions_mode" -> captionsMode =
                        if (value == CAPTIONS_UNAVAILABLE) CAPTIONS_UNAVAILABLE else CAPTIONS_UNAVAILABLE
                    // Unknown keys are ignored (a future field must never break an old reader).
                }
            }
            return AccessibilitySettings(colourblind, highContrast, textScale, reduceMotion, captionsMode)
        }
    }
}

/** The shell's per-account accessibility settings file, next to the app (the Omnifilter/CmdLine precedent). */
object AccessibilityStore {
    const val FILE_PREFIX = "accessibility-"
    const val FILE_SUFFIX = ".txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()

    /** Missing or unreadable settings fail safe to the defaults. No file is created by a load (T1). */
    fun loadSettings(gridKey: String, username: String, dir: File = appDir()): AccessibilitySettings {
        val text = readText(gridKey, username, dir) ?: return AccessibilitySettings.DEFAULT
        return AccessibilitySettings.parse(text)
    }

    fun saveSettings(settings: AccessibilitySettings, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(gridKey, username, dir), settings.serialize()) }
    }
}

/**
 * The Director lock-smoothing gate rule (spec §5, T10 — the U-66
 * follow-up pin, NOT wired yet: the Director reads the session's
 * `reduce_motion` flag once the U-74 base half lands, O-U74-7).
 * The 0.15 s smoothing at 60 fps is per-frame factor 1 − exp(−dt/τ) =
 * 1 − exp(−(1/60)/0.15) = 0.1052 (computed, matching the Director
 * spec's T9 exactly); with reduce motion ON the factor is 0 — the lock
 * snaps per step, the same behaviour the Director already specifies
 * for a dancing target.
 */
fun directorLockSmoothingFactor(reduceMotion: Boolean, frameDtSeconds: Float = 1f / 60f): Float =
    if (reduceMotion) 0f else 1f - exp(-(frameDtSeconds / 0.15f))

/**
 * The seven per-row capability keys (spec §8 — the `lp_settings_capabilities_json`
 * surface; the C-ABI getter does not exist yet, so this map is the
 * bridge-side surface the WinUI shell reads until the claim lands).
 * `true` = the row is live in M2, `false` = disabled or never-live in
 * v1. `large_type` is STRUCK (replaced by `accessibility_text_scale`).
 * `accessibility_comfort_fov` is true-as-editor (the render effect is M3).
 */
val ACCESSIBILITY_CAPABILITIES: Map<String, Boolean> = mapOf(
    "accessibility_text_scale" to true,
    "accessibility_colourblind" to true,
    "accessibility_high_contrast" to false,
    "accessibility_reduce_motion" to true,
    "accessibility_remap" to true,
    "accessibility_comfort_fov" to true,
    "accessibility_captions" to false,
)

/** Comfort field of view (spec §2.5): Standard is the official `CameraAngle`, 60° (CameraPreset.DEFAULT_FOV_RADIANS). */
const val COMFORT_FOV_STANDARD_RADIANS: Float = 1.047197551f

/** The honest line for the comfort-FOV row until the narrow value is pinned (G-U74-6, O-U74-9). */
const val COMFORT_FOV_NARROW_LINE: String =
    "Narrow field of view is not offered until its value is pinned from the official viewer's camera preset range."

/** The honest line for the disabled high-contrast toggle (spec §2.3). */
const val HIGH_CONTRAST_DISABLED_LINE: String =
    "High-contrast theme arrives with the Ktheme mint."

/** The honest line for the live-captions row (spec §2.6 — never a toggle in v1). */
const val LIVE_CAPTIONS_UNAVAILABLE_LINE: String =
    "Live captions unavailable — the voice engine has no audio tap. Windows Live Captions (in Windows Settings) covers calls."

/** The informational line for the screen-reader row (spec §2.7). */
const val SCREEN_READER_INFO_LINE: String =
    "Screen reader: Narrator reads WinUI controls (UIA). For a text-only session, enable Text Mode — the text client is the screen-reader half (U-60)."

// ---- Whole-UI font scaling (modernization pass 2) ----------------------------
//
// Before this chunk, TextScale reached only the three chat panes
// (Main.kt applyTextScaleToChatPanes) — the official viewer's font
// scaling covers the whole UI, and accessibility is Linkpoint's lead
// lane, so the bridge now scales the whole component tree. The walk
// is honest Swing work: every component's font is re-derived from the
// ORIGINAL size captured on first walk (stored in a client property),
// so switching scales repeatedly never compounds. SYSTEM (1.0x) restores
// the originals exactly.

object PcUiFontScale {
    private const val BASE_SIZE_KEY = "linkpoint.baseFontSize"

    /** Active UI text scale applied to all open and newly opened JFrames and JDialogs. */
    @Volatile
    var currentScale: TextScale = TextScale.SYSTEM
        private set

    /** The scale already baked into `UIManager` `FontUIResource` defaults by [PcTheme.applyFontDefaults]. */
    @Volatile
    internal var uiManagerScale: TextScale = TextScale.SYSTEM

    private val globalListenerInstalled = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Update [currentScale] without walking windows (used before the first window opens). */
    fun setCurrentScale(scale: TextScale) {
        currentScale = scale
    }

    /** The scaled size for [basePt] under [scale] (pure; selftest-pinned). */
    fun scaledSize(basePt: Float, scale: TextScale): Float = scale.scaled(basePt)

    /**
     * Record the component's unscaled 1.0x base font size in `linkpoint.baseFontSize`
     * if not already stored, un-scaling `UIResource` fonts when `UIManager` already
     * carries a scaled default so repeated scale or theme switches never compound.
     */
    fun ensureBaseSizeRecorded(c: java.awt.Component): Float? {
        val font = c.font ?: return null
        val jc = c as? javax.swing.JComponent
        val existing = jc?.getClientProperty(BASE_SIZE_KEY) as? Float
        if (existing != null) return existing
        val base = if (font is javax.swing.plaf.UIResource && uiManagerScale.multiplier > 0f) {
            font.size2D / uiManagerScale.multiplier
        } else {
            font.size2D
        }
        if (jc != null) jc.putClientProperty(BASE_SIZE_KEY, base)
        return base
    }

    /**
     * Apply [scale] to every font in the tree rooted at [root].
     * Returns the number of components whose font was (re)set.
     */
    fun applyToTree(root: java.awt.Component, scale: TextScale): Int {
        var count = 0
        fun walk(c: java.awt.Component) {
            val font = c.font
            if (font != null) {
                val base = ensureBaseSizeRecorded(c) ?: font.size2D
                val target = scaledSize(base, scale)
                if (kotlin.math.abs(target - font.size2D) > 0.01f) {
                    c.font = font.deriveFont(target)
                }
                count++
            }
            if (c is java.awt.Container) c.components.forEach(::walk)
        }
        walk(root)
        return count
    }

    /**
     * Install a process-wide AWT `WINDOW_OPENED` listener (idempotent) so every
     * `JFrame` and `JDialog` opened anywhere in the app automatically applies
     * [currentScale] and records its base font sizes.
     */
    fun installGlobalListener() {
        if (!globalListenerInstalled.compareAndSet(false, true)) return
        runCatching {
            java.awt.Toolkit.getDefaultToolkit().addAWTEventListener({ event ->
                val we = event as? java.awt.event.WindowEvent ?: return@addAWTEventListener
                if (we.id == java.awt.event.WindowEvent.WINDOW_OPENED) {
                    val win = we.window
                    if (win is javax.swing.JFrame || win is javax.swing.JDialog) {
                        applyToTree(win, currentScale)
                    }
                }
            }, java.awt.AWTEvent.WINDOW_EVENT_MASK)
        }
    }

    /**
     * Set [currentScale], update `UIManager` font defaults via [PcTheme.applyFontDefaults],
     * and re-apply [scale] across every top-level `JFrame` and `JDialog` in `Window.getWindows()`.
     * Returns the total number of components scaled.
     */
    fun applyToAllWindows(scale: TextScale): Int {
        currentScale = scale
        PcTheme.applyFontDefaults(scale)
        var total = 0
        for (window in java.awt.Window.getWindows()) {
            if (window is javax.swing.JFrame || window is javax.swing.JDialog) {
                total += applyToTree(window, scale)
                window.revalidate()
                window.repaint()
            }
        }
        return total
    }
}
