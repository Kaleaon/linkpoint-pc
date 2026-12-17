package app.linkpoint.pc

import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Font
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JRadioButton
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.JTree
import javax.swing.UIManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Theming for the Windows bridge app — Android parity (design §7:
 * Geometry \u22a5 colour).
 *
 * Before this file the bridge had NO theme system at all: the default
 * Swing look-and-feel, two hard-coded chat colours, and a disabled
 * "High contrast theme" checkbox whose note said no Ktheme variant
 * was minted. Android (Linkpoint-Android) has had the full system
 * since the layout-pack landing: 56 Ktheme colour packs \u00d7 17 layout packs at 853f4c00, orthogonal,
 * switchable live from the login screen and the viewer header,
 * persisted, with WCAG contrast enforcement. The bridge carries
 * 50 \u00d7 15 of them (43 local + 7 D220 remote-only keys joined
 * on the Dec 11, 2026 re-chain) (see the cycle-370 note above).
 *
 * Mirror cycle 337 (Android a60b1d1c) added the 10 newest packs and
 * the 4 newest layout packs below; cycle 355 adds the 4 featured-combo
 * palettes (lcars_tng, stargate_atlantis, material_design_dark,
 * liquid_glass). All four already exist on remote pc main with identical
 * values (verified via the GitHub API read of head 9637acf8 this cycle),
 * so on re-chain this local add dedupes against the remote copy — no
 * value conflict. Mirror cycle 370 (Android 853f4c00, 2.0.5 landing)
 * adds the 5 classic-app palettes (winamp_classic, aero_aurora,
 * xmb_wave, win95_classic, aqua_pinstripe) and the 5 classic-app
 * layout packs (WINAMP, WIN95, FRUTIGER_AERO, PSP_XMB, MAC_AQUA)
 * below, plus the supportsGlassEffects() predicate and the
 * glassEffectsEnabled toggle (AppConfig, default true). This tree is pre-D220 (24 base palettes); remote pc
 * main carries 35 (24 + 11: cobalt, gold, lcars_tng, metro_cyan,
 * metro_zune, stargate_atlantis, stargate_sg1, material_design,
 * material_design_dark, liquid_glass, liquid_glass_dark — head 9637acf8),
 * so on re-chain this lands as 50 \u00d7 15 (43 local + the 7 remote-only
 * keys). The six A2 packs (celestial, cyberv, frost, obsidian_copper,
 * parchment, phosphor) and layout packs ORBITAL + COMPACT are still
 * unported.
 *
 * This file ports that system to Swing, token for token:
 *  - [PcPalettes.ALL] is the Android `Palettes.ALL` list verbatim —
 *    same 50 keys here (24 base + 11 D220 + the 10 cycle-337 newcomers
 *    + the 5 cycle-370 classic-app palettes below; cycle-355's 4
 *    deduped against D220), names, light flags, notes and token
 *    values; the 7 remote-only D220 keys joined on re-chain. The 6 A2 packs
 *    (celestial, cyberv, frost, obsidian_copper, parchment, phosphor)
 *    are still unported — 56 on Android, 43 here, 50 on re-chain.
 *  - [PcLayoutPacks.ALL] mirrors Android `LayoutPacks.ALL` — same 15
 *    keys (6 base + PIP_BOY / STARGATE / LIQUID_GLASS / M3_EXPRESSIVE
 *    + the 5 cycle-370 classic-app packs WINAMP / WIN95 / FRUTIGER_AERO
 *    / PSP_XMB / MAC_AQUA), names, subtitles, nav-chrome kinds, corner radii, border
 *    widths (Float — PIP_BOY 1.5 and STARGATE 1.25 are fractional),
 *    void-background flag, header case, font families,
 *    spacing units and header letter spacing. ORBITAL + COMPACT are
 *    not yet ported. Swing has no nav
 *    chrome to restructure (the session window is a tabbed pane),
 *    so the pack drives fonts, spacing, header case and the void
 *    rule here; the nav-chrome kind is carried as data so the WinUI 3
 *    shell translates the same contract later, exactly as the other
 *    bridge panels are parity references for WinUI.
 *  - [PcColorContrast] is Android `ColorContrast` ported from
 *    Compose Color to java.awt.Color, same WCAG 2.1 math.
 *  - [PcTheme.resolve] mirrors Android `buildLinkpointColorScheme` +
 *    `buildLinkpointExtraColors`: the LCARS void rule (pure-black
 *    background, near-black surfaces, light-palette ink swap) and
 *    the same contrast floors (4.5 text, 3.0 chrome).
 *
 * Honest limits: Swing paints some controls through the platform
 * look-and-feel, so a live switch recolours containers, labels,
 * buttons, tabs, lists and text fields — the surfaces [PcTheme.applyTo]
 * walks — and sets UIManager defaults so windows opened afterwards
 * inherit the theme in full. The 3D view (OpenGL canvas) and chat
 * name colours (accessibility-owned, U-74) are NOT recoloured.
 */

class PcPaletteDef(val key: String, val name: String, val light: Boolean, val note: String, val c: Map<String, Long>) {
    @Deprecated("Use PcTheme.uiPalette() or typed PcPaletteDef swatch accessors instead")
    internal fun color(token: String): Color = Color(c.getValue(token).toInt(), true)
    fun raw(token: String): Long = c.getValue(token)

    val bgSwatch: Color get() = Color(c.getValue("bg").toInt(), true)
    val surfSwatch: Color get() = Color(c.getValue("surf").toInt(), true)
    val priSwatch: Color get() = Color(c.getValue("pri").toInt(), true)
    val secSwatch: Color get() = Color(c.getValue("sec").toInt(), true)
    val sec2Swatch: Color get() = Color(c.getValue("sec2").toInt(), true)

    fun fiveSwatches(): List<Color> = listOf(bgSwatch, surfSwatch, priSwatch, secSwatch, sec2Swatch)
    fun threeSwatches(): List<Color> = listOf(bgSwatch, priSwatch, secSwatch)
}

object PcPalettes {
    private fun p(key: String, name: String, light: Boolean, note: String, vararg c: Pair<String, Long>) =
        PcPaletteDef(key, name, light, note, c.toMap())

    val ALL: List<PcPaletteDef> = listOf(
        p("ink", "Ink Terminal", false, "ink-terminal-modern, phosphor green on near-black", "bg" to 0xFF0A1112, "surf" to 0xFF101A1C, "surf2" to 0xFF1B2A2D, "ink" to 0xFFD7F5E6, "ink2" to 0xFFA7C8BC, "pri" to 0xFF6CFF9A, "onpri" to 0xFF0A1112, "priC" to 0xFF1F6640, "onpriC" to 0xFFD7F5E6, "sec" to 0xFF3E4E5E, "onsec" to 0xFFD7F5E6, "sec2" to 0xFF8AD0B0, "bdg" to 0xFF8AD0B0, "onbdg" to 0xFF0A1112, "info" to 0xFF8AD0B0, "outv" to 0xFF365047, "ok" to 0xFF6CFF9A, "err" to 0xFFCF6679, "warn" to 0xFFFFC98A, "sky1" to 0xFF1C4A5C, "sky2" to 0xFF12333A, "gnd" to 0xFF10241D, "gnd2" to 0xFF0A1112),
        p("lcars", "LCARS Amber", false, "lcars, amber + violet + mauve on aubergine", "bg" to 0xFF120C1C, "surf" to 0xFF1C132A, "surf2" to 0xFF3D1F5C, "ink" to 0xFFF3E9FF, "ink2" to 0xFFD0B3E6, "pri" to 0xFFF2A65A, "onpri" to 0xFF120C1C, "priC" to 0xFFCC7A2B, "onpriC" to 0xFF120C1C, "sec" to 0xFFA485F7, "onsec" to 0xFF120C1C, "sec2" to 0xFFC5678D, "bdg" to 0xFFA485F7, "onbdg" to 0xFF120C1C, "info" to 0xFFC5678D, "outv" to 0xFF4D2F5C, "ok" to 0xFFF2A65A, "err" to 0xFFCF6679, "warn" to 0xFFFFC46B, "sky1" to 0xFF3D1F5C, "sky2" to 0xFF241338, "gnd" to 0xFF1C132A, "gnd2" to 0xFF120C1C),
        p("metro", "Windows Phone Metro", false, "windows-phone-metro, flat cyan on deep blue", "bg" to 0xFF001A33, "surf" to 0xFF002448, "surf2" to 0xFF3D4854, "ink" to 0xFFF0F8FF, "ink2" to 0xFFB8CAD6, "pri" to 0xFF00AEEF, "onpri" to 0xFF001A33, "priC" to 0xFF0070CA, "onpriC" to 0xFFF0F8FF, "sec" to 0xFF2D89EF, "onsec" to 0xFF001A33, "sec2" to 0xFF00AEEF, "bdg" to 0xFF2D89EF, "onbdg" to 0xFF001A33, "info" to 0xFF00AEEF, "outv" to 0xFF4D5A66, "ok" to 0xFF00AEEF, "err" to 0xFFCF6679, "warn" to 0xFFFFC300, "sky1" to 0xFF0A3A63, "sky2" to 0xFF04263F, "gnd" to 0xFF062033, "gnd2" to 0xFF001A33),
        p("aero", "Frutiger Aero", true, "frutiger-aero, sky and nature, light-first", "bg" to 0xFFEAF7FF, "surf" to 0xFFF7FCFF, "surf2" to 0xFFDDF1FF, "ink" to 0xFF173A52, "ink2" to 0xFF34566E, "pri" to 0xFF39B6F0, "onpri" to 0xFF173A52, "priC" to 0xFFA9E6FF, "onpriC" to 0xFF173A52, "sec" to 0xFF79D87E, "onsec" to 0xFF173A52, "sec2" to 0xFF0A6FA0, "bdg" to 0xFF0A6FA0, "onbdg" to 0xFFEAF7FF, "info" to 0xFF0A6FA0, "outv" to 0xFFA9C7DA, "ok" to 0xFF0A6FA0, "err" to 0xFFBA1A1A, "warn" to 0xFF8A5A00, "sky1" to 0xFFBEEBFF, "sky2" to 0xFFDAF0FF, "gnd" to 0xFF79D87E, "gnd2" to 0xFF3F8F57),
        p("navy", "Navy Gold", false, "navy-gold, metallic gold on navy", "bg" to 0xFF0A1630, "surf" to 0xFF1A2645, "surf2" to 0xFF2A3655, "ink" to 0xFFE8E3D8, "ink2" to 0xFFC9C4B9, "pri" to 0xFFD4AF37, "onpri" to 0xFF0A1630, "priC" to 0xFF715F33, "onpriC" to 0xFFE8E3D8, "sec" to 0xFF4A90E2, "onsec" to 0xFF0A1630, "sec2" to 0xFF9C8970, "bdg" to 0xFF4A90E2, "onbdg" to 0xFF0A1630, "info" to 0xFF4A90E2, "outv" to 0xFF44483E, "ok" to 0xFFD4AF37, "err" to 0xFFCF6679, "warn" to 0xFFE0B84C, "sky1" to 0xFF16305C, "sky2" to 0xFF0E1F3F, "gnd" to 0xFF141F38, "gnd2" to 0xFF0A1630),
        p("paper", "Paper & Ink", true, "paper-ink, hueless, maximum legibility", "bg" to 0xFFF0F0EB, "surf" to 0xFFFAF9F6, "surf2" to 0xFFEBEAE4, "ink" to 0xFF2C2C2C, "ink2" to 0xFF454545, "pri" to 0xFF2C2C2C, "onpri" to 0xFFF0F0EB, "priC" to 0xFFEBEAE4, "onpriC" to 0xFF2C2C2C, "sec" to 0xFF595959, "onsec" to 0xFFF0F0EB, "sec2" to 0xFF6B6B6B, "bdg" to 0xFF2C2C2C, "onbdg" to 0xFFF0F0EB, "info" to 0xFF454545, "outv" to 0xFFC9C9C9, "ok" to 0xFF2C6B3F, "err" to 0xFFBA1A1A, "warn" to 0xFF8A5A00, "sky1" to 0xFFD9D9D2, "sky2" to 0xFFECEAE3, "gnd" to 0xFFCFCEC6, "gnd2" to 0xFFBFBEB6),
        p("deco", "Art Deco", false, "art-deco, gold hairlines on ivory-black", "bg" to 0xFF0B0A0A, "surf" to 0xFF141314, "surf2" to 0xFF232124, "ink" to 0xFFF3E8D0, "ink2" to 0xFFC9BDA2, "pri" to 0xFFD4AF37, "onpri" to 0xFF0B0A0A, "priC" to 0xFF977B2F, "onpriC" to 0xFF0B0A0A, "sec" to 0xFFF4E7CF, "onsec" to 0xFF0B0A0A, "sec2" to 0xFFB8A17A, "bdg" to 0xFFB8A17A, "onbdg" to 0xFF0B0A0A, "info" to 0xFFB8A17A, "outv" to 0xFF4B4332, "ok" to 0xFFD4AF37, "err" to 0xFFFFB4AB, "warn" to 0xFFE0B84C, "sky1" to 0xFF1D1A14, "sky2" to 0xFF12100C, "gnd" to 0xFF191712, "gnd2" to 0xFF0B0A0A),
        p("noir", "Neo-Noir Neon", false, "neo-noir-neon, violet and cyan glow", "bg" to 0xFF090A10, "surf" to 0xFF111420, "surf2" to 0xFF1C2130, "ink" to 0xFFE7EAF7, "ink2" to 0xFFB9C0D8, "pri" to 0xFFAA43FF, "onpri" to 0xFF090A10, "priC" to 0xFF4B1D73, "onpriC" to 0xFFE7EAF7, "sec" to 0xFF00D1FF, "onsec" to 0xFF090A10, "sec2" to 0xFFFF3D9E, "bdg" to 0xFF00D1FF, "onbdg" to 0xFF090A10, "info" to 0xFF00D1FF, "outv" to 0xFF363D52, "ok" to 0xFF00D1FF, "err" to 0xFFFF6B6B, "warn" to 0xFFFF3D9E, "sky1" to 0xFF2A1140, "sky2" to 0xFF12132A, "gnd" to 0xFF141827, "gnd2" to 0xFF090A10),
        p("emerald", "Emerald Silver", false, "emerald-silver, silver on deep emerald", "bg" to 0xFF0D3B2E, "surf" to 0xFF1A5544, "surf2" to 0xFF2A6554, "ink" to 0xFFE8F5E8, "ink2" to 0xFFC9E4D9, "pri" to 0xFFC0C0C0, "onpri" to 0xFF0D3B2E, "priC" to 0xFF505050, "onpriC" to 0xFFE8F5E8, "sec" to 0xFF50C878, "onsec" to 0xFF0D3B2E, "sec2" to 0xFF8BA888, "bdg" to 0xFF50C878, "onbdg" to 0xFF0D3B2E, "info" to 0xFF50C878, "outv" to 0xFF3E4E44, "ok" to 0xFF50C878, "err" to 0xFFCF6679, "warn" to 0xFFE0B84C, "sky1" to 0xFF14584A, "sky2" to 0xFF0D3B2E, "gnd" to 0xFF123F33, "gnd2" to 0xFF0A2E24),
        p("amber", "Midnight Amber", false, "midnight-amber, amber on midnight blue", "bg" to 0xFF0C1824, "surf" to 0xFF15202E, "surf2" to 0xFF253447, "ink" to 0xFFE8EEF5, "ink2" to 0xFFB8C5D6, "pri" to 0xFFFFBF00, "onpri" to 0xFF0C1824, "priC" to 0xFFCC9900, "onpriC" to 0xFF0C1824, "sec" to 0xFFD4A76A, "onsec" to 0xFF0C1824, "sec2" to 0xFFD4A76A, "bdg" to 0xFFD4A76A, "onbdg" to 0xFF0C1824, "info" to 0xFFD4A76A, "outv" to 0xFF3D4854, "ok" to 0xFFFFBF00, "err" to 0xFFCF6679, "warn" to 0xFFFFBF00, "sky1" to 0xFF16324A, "sky2" to 0xFF0C1824, "gnd" to 0xFF132234, "gnd2" to 0xFF0C1824),
        p("crimson", "Obsidian Crimson", false, "obsidian-crimson, crimson on obsidian", "bg" to 0xFF0A0A0A, "surf" to 0xFF141414, "surf2" to 0xFF2D2D2D, "ink" to 0xFFF5F5F5, "ink2" to 0xFFD0D0D0, "pri" to 0xFFDC143C, "onpri" to 0xFFF5F5F5, "priC" to 0xFFB00F30, "onpriC" to 0xFFF5F5F5, "sec" to 0xFFA8505A, "onsec" to 0xFFF5F5F5, "sec2" to 0xFFA8505A, "bdg" to 0xFFA8505A, "onbdg" to 0xFFF5F5F5, "info" to 0xFFD0D0D0, "outv" to 0xFF3D3D3D, "ok" to 0xFFDC143C, "err" to 0xFFFF6B6B, "warn" to 0xFFDC143C, "sky1" to 0xFF241014, "sky2" to 0xFF12100F, "gnd" to 0xFF1A1414, "gnd2" to 0xFF0A0A0A),
        p("nouveau", "Art Nouveau", true, "art-nouveau, organic curves, botanical accents, and decorative linework with a warm natural palette", "bg" to 0xFFF6F0E6, "surf" to 0xFFFFF8EE, "surf2" to 0xFFE7D8C7, "ink" to 0xFF2C2218, "ink2" to 0xFF584638, "pri" to 0xFF7B5737, "onpri" to 0xFFF6F0E6, "priC" to 0xFFD9C2A9, "onpriC" to 0xFF2C2218, "sec" to 0xFF769762, "onsec" to 0xFF2C2218, "sec2" to 0xFFC57C52, "bdg" to 0xFF769762, "onbdg" to 0xFF2C2218, "info" to 0xFFC57C52, "outv" to 0xFFCBB8A5, "ok" to 0xFF6B8F57, "err" to 0xFFBA1A1A, "warn" to 0xFFC57C52, "sky1" to 0xFFC4AF99, "sky2" to 0xFFFBF4EA, "gnd" to 0xFFFCF6EC, "gnd2" to 0xFFF6F0E6),
        p("aurora", "Aurora Glass Night", false, "aurora-glass-night, night-first glass aesthetic with aurora accents and disciplined blur", "bg" to 0xFF0A1224, "surf" to 0xFF101C33, "surf2" to 0xFF1D2B4A, "ink" to 0xFFE7F0FF, "ink2" to 0xFFB5C7E9, "pri" to 0xFF6DE8FF, "onpri" to 0xFF0A1224, "priC" to 0xFF2A6F85, "onpriC" to 0xFFE7F0FF, "sec" to 0xFF8C7CFF, "onsec" to 0xFF0A1224, "sec2" to 0xFF7CFFD8, "bdg" to 0xFF8C7CFF, "onbdg" to 0xFF0A1224, "info" to 0xFF7CFFD8, "outv" to 0xFF334364, "ok" to 0xFF8C7CFF, "err" to 0xFFCF6679, "warn" to 0xFF7CFFD8, "sky1" to 0xFF2B4D6B, "sky2" to 0xFF0D172C, "gnd" to 0xFF0E192F, "gnd2" to 0xFF0A1224),
        p("burgundy", "Burgundy Rose Gold", false, "burgundy-rose-gold, rich burgundy with elegant rose gold metallic accents", "bg" to 0xFF2D0F1A, "surf" to 0xFF3D1525, "surf2" to 0xFF5C2A3D, "ink" to 0xFFFFE6ED, "ink2" to 0xFFE6C0CC, "pri" to 0xFFB76E79, "onpri" to 0xFF2D0F1A, "priC" to 0xFF93575F, "onpriC" to 0xFFFFE6ED, "sec" to 0xFF4D1A2A, "onsec" to 0xFFFFE6ED, "sec2" to 0xFFC99BA5, "bdg" to 0xFF4D1A2A, "onbdg" to 0xFFFFE6ED, "info" to 0xFFC99BA5, "outv" to 0xFF6D3F4D, "ok" to 0xFF4D1A2A, "err" to 0xFFFFB4AB, "warn" to 0xFFC99BA5, "sky1" to 0xFF6C3648, "sky2" to 0xFF351220, "gnd" to 0xFF381322, "gnd2" to 0xFF2D0F1A),
        p("calm", "Calm Clinical", true, "calm-clinical, low-stress healthcare/admin palette with clear status readability", "bg" to 0xFFF5FAFD, "surf" to 0xFFFFFFFF, "surf2" to 0xFFE5EEF4, "ink" to 0xFF1F394B, "ink2" to 0xFF445F72, "pri" to 0xFF38779E, "onpri" to 0xFFF5FAFD, "priC" to 0xFFC4DFF2, "onpriC" to 0xFF1F394B, "sec" to 0xFF61B48B, "onsec" to 0xFF1F394B, "sec2" to 0xFF7D9AB2, "bdg" to 0xFF61B48B, "onbdg" to 0xFF1F394B, "info" to 0xFF7D9AB2, "outv" to 0xFFB5C8D5, "ok" to 0xFF4DAA7C, "err" to 0xFFBA1A1A, "warn" to 0xFF7D9AB2, "sky1" to 0xFFAECADB, "sky2" to 0xFFFAFDFE, "gnd" to 0xFFFCFEFE, "gnd2" to 0xFFF5FAFD),
        p("charcoal", "Charcoal Champagne", false, "charcoal-champagne, sophisticated charcoal gray with warm champagne accents", "bg" to 0xFF1F1F1F, "surf" to 0xFF2A2A2A, "surf2" to 0xFF3D3D3D, "ink" to 0xFFF5F5F5, "ink2" to 0xFFD0D0D0, "pri" to 0xFFF7E7CE, "onpri" to 0xFF1F1F1F, "priC" to 0xFFC5B8A5, "onpriC" to 0xFF1F1F1F, "sec" to 0xFF3D3D3D, "onsec" to 0xFFF5F5F5, "sec2" to 0xFFD4C4A8, "bdg" to 0xFF3D3D3D, "onbdg" to 0xFFF5F5F5, "info" to 0xFFD4C4A8, "outv" to 0xFF4D4D4D, "ok" to 0xFF3D3D3D, "err" to 0xFFCF6679, "warn" to 0xFFD4C4A8, "sky1" to 0xFF5E5C57, "sky2" to 0xFF252525, "gnd" to 0xFF272727, "gnd2" to 0xFF1F1F1F),
        p("deep", "Deep Purple Platinum", false, "deep-purple-platinum, deep purple background with luxurious platinum metallic accents", "bg" to 0xFF1A0F2E, "surf" to 0xFF24153D, "surf2" to 0xFF3D2A5C, "ink" to 0xFFF0EBFF, "ink2" to 0xFFD0C0E6, "pri" to 0xFFE5E4E2, "onpri" to 0xFF1A0F2E, "priC" to 0xFFB8B7B5, "onpriC" to 0xFF1A0F2E, "sec" to 0xFF2E1A50, "onsec" to 0xFFF0EBFF, "sec2" to 0xFFC8BFE0, "bdg" to 0xFF2E1A50, "onbdg" to 0xFFF0EBFF, "info" to 0xFFC8BFE0, "outv" to 0xFF4D3F6D, "ok" to 0xFF2E1A50, "err" to 0xFFCF6679, "warn" to 0xFFC8BFE0, "sky1" to 0xFF5B4B74, "sky2" to 0xFF1F1236, "gnd" to 0xFF211339, "gnd2" to 0xFF1A0F2E),
        p("forest", "Forest Copper", false, "forest-copper, deep forest green with warm copper metallic accents", "bg" to 0xFF0D1F0D, "surf" to 0xFF152915, "surf2" to 0xFF2A4D2A, "ink" to 0xFFE8F5E8, "ink2" to 0xFFB8D9B8, "pri" to 0xFFB87333, "onpri" to 0xFF0D1F0D, "priC" to 0xFF935E29, "onpriC" to 0xFFE8F5E8, "sec" to 0xFF1A3D1A, "onsec" to 0xFFE8F5E8, "sec2" to 0xFF8FA886, "bdg" to 0xFF1A3D1A, "onbdg" to 0xFFE8F5E8, "info" to 0xFF8FA886, "outv" to 0xFF3D5A3D, "ok" to 0xFF1A3D1A, "err" to 0xFFCF6679, "warn" to 0xFF8FA886, "sky1" to 0xFF44542C, "sky2" to 0xFF112411, "gnd" to 0xFF132613, "gnd2" to 0xFF0D1F0D),
        p("rose", "Rose Gold", false, "rose-gold, warm and elegant rose gold with burgundy undertones", "bg" to 0xFF3D1F2B, "surf" to 0xFF4D2F3B, "surf2" to 0xFF5D3F4B, "ink" to 0xFFF5E5E8, "ink2" to 0xFFE5D5D8, "pri" to 0xFFC1818B, "onpri" to 0xFF3D1F2B, "priC" to 0xFF7D4A52, "onpriC" to 0xFFF5E5E8, "sec" to 0xFFD4A5A5, "onsec" to 0xFF3D1F2B, "sec2" to 0xFFC9A9A9, "bdg" to 0xFFD4A5A5, "onbdg" to 0xFF3D1F2B, "info" to 0xFFC9A9A9, "outv" to 0xFF4E3A3E, "ok" to 0xFFD4A5A5, "err" to 0xFFFFB4AB, "warn" to 0xFFC9A9A9, "sky1" to 0xFF6D4753, "sky2" to 0xFF452733, "gnd" to 0xFF482A36, "gnd2" to 0xFF3D1F2B),
        p("royalb", "Royal Bronze", false, "royal-bronze, regal deep purple with luxurious bronze metallic accents", "bg" to 0xFF1A0A30, "surf" to 0xFF220D40, "surf2" to 0xFF3D1F5C, "ink" to 0xFFF0E6FF, "ink2" to 0xFFD0B3E6, "pri" to 0xFFCD7F32, "onpri" to 0xFF1A0A30, "priC" to 0xFF975929, "onpriC" to 0xFFF0E6FF, "sec" to 0xFF2D1550, "onsec" to 0xFFF0E6FF, "sec2" to 0xFF9B7A5F, "bdg" to 0xFF2D1550, "onbdg" to 0xFFF0E6FF, "info" to 0xFF9B7A5F, "outv" to 0xFF4D2F5C, "ok" to 0xFF2D1550, "err" to 0xFFCF6679, "warn" to 0xFF9B7A5F, "sky1" to 0xFF573054, "sky2" to 0xFF1E0C38, "gnd" to 0xFF200C3B, "gnd2" to 0xFF1A0A30),
        p("royals", "Royal Silver", false, "royal-silver, royal purple background with elegant silver metallic accents", "bg" to 0xFF1A1535, "surf" to 0xFF211A40, "surf2" to 0xFF3D2F5C, "ink" to 0xFFF0EBFF, "ink2" to 0xFFC8BFE6, "pri" to 0xFFC0C0C0, "onpri" to 0xFF1A1535, "priC" to 0xFF9A9A9A, "onpriC" to 0xFF1A1535, "sec" to 0xFF2A1F50, "onsec" to 0xFFF0EBFF, "sec2" to 0xFFA89BC9, "bdg" to 0xFF2A1F50, "onbdg" to 0xFFF0EBFF, "info" to 0xFFA89BC9, "outv" to 0xFF4D3F66, "ok" to 0xFF2A1F50, "err" to 0xFFCF6679, "warn" to 0xFFA89BC9, "sky1" to 0xFF55496E, "sky2" to 0xFF1E183B, "gnd" to 0xFF1F193D, "gnd2" to 0xFF1A1535),
        p("slatec", "Slate Cyan", false, "slate-cyan, cool modern slate gray with vibrant cyan metallic accents", "bg" to 0xFF1A1F24, "surf" to 0xFF232930, "surf2" to 0xFF3D4854, "ink" to 0xFFE8F0F5, "ink2" to 0xFFB8CAD6, "pri" to 0xFF00D9FF, "onpri" to 0xFF1A1F24, "priC" to 0xFF00A8CC, "onpriC" to 0xFF1A1F24, "sec" to 0xFF2A333D, "onsec" to 0xFFE8F0F5, "sec2" to 0xFF6BA5B8, "bdg" to 0xFF2A333D, "onbdg" to 0xFFE8F0F5, "info" to 0xFF6BA5B8, "outv" to 0xFF4D5A66, "ok" to 0xFF2A333D, "err" to 0xFFCF6679, "warn" to 0xFF6BA5B8, "sky1" to 0xFF326273, "sky2" to 0xFF1F242A, "gnd" to 0xFF20262C, "gnd2" to 0xFF1A1F24),
        p("slateg", "Slate Gunmetal", false, "slate-gunmetal, industrial slate gray with gunmetal metallic accents", "bg" to 0xFF1A2029, "surf" to 0xFF232C38, "surf2" to 0xFF3D4854, "ink" to 0xFFE6ECF2, "ink2" to 0xFFB8C5D6, "pri" to 0xFF8F9CA8, "onpri" to 0xFF1A2029, "priC" to 0xFF7D8A94, "onpriC" to 0xFF1A2029, "sec" to 0xFF2D3844, "onsec" to 0xFFE6ECF2, "sec2" to 0xFF9DAAB6, "bdg" to 0xFF2D3844, "onbdg" to 0xFFE6ECF2, "info" to 0xFF9DAAB6, "outv" to 0xFF4D5A66, "ok" to 0xFF2D3844, "err" to 0xFFCF6679, "warn" to 0xFF9DAAB6, "sky1" to 0xFF4C5763, "sky2" to 0xFF1F2631, "gnd" to 0xFF202834, "gnd2" to 0xFF1A2029),
        p("solarpunk", "Solarpunk Civic", true, "solarpunk-civic, optimistic civic palette with daylight greens and trust-building clarity", "bg" to 0xFFF2FBF4, "surf" to 0xFFFBFFFC, "surf2" to 0xFFE2F2E8, "ink" to 0xFF1E3A27, "ink2" to 0xFF456355, "pri" to 0xFF38B56A, "onpri" to 0xFF1E3A27, "priC" to 0xFFBFEFD0, "onpriC" to 0xFF1E3A27, "sec" to 0xFF4FAEEA, "onsec" to 0xFF1E3A27, "sec2" to 0xFFF2C46C, "bdg" to 0xFF4FAEEA, "onbdg" to 0xFF1E3A27, "info" to 0xFFF2C46C, "outv" to 0xFFB3D0BF, "ok" to 0xFF4FAEEA, "err" to 0xFFBA1A1A, "warn" to 0xFFF2C46C, "sky1" to 0xFFACDEC0, "sky2" to 0xFFF7FDF8, "gnd" to 0xFFF8FEFA, "gnd2" to 0xFFF2FBF4),
p("cobalt", "Linkpoint Cobalt", false, "linkpoint-cobalt, deep cobalt blue metallic on near-black", "bg" to 0xFF030712, "surf" to 0xFF111827, "surf2" to 0xFF1F2937, "ink" to 0xFFF9FAFB, "ink2" to 0xFF9CA3AF, "pri" to 0xFF38BDF8, "onpri" to 0xFF030712, "priC" to 0xFF0369A1, "onpriC" to 0xFFE0F2FE, "sec" to 0xFF818CF8, "onsec" to 0xFF030712, "sec2" to 0xFFF43F5E, "bdg" to 0xFF818CF8, "onbdg" to 0xFF030712, "info" to 0xFFF43F5E, "outv" to 0xFF374961, "ok" to 0xFF38BDF8, "err" to 0xFFF16060, "warn" to 0xFFF59E0B, "sky1" to 0xFF123A6B, "sky2" to 0xFF0A2038, "gnd" to 0xFF0E1626, "gnd2" to 0xFF030712),
        p("gold", "Linkpoint Gold", false, "linkpoint-gold, metallic gold on deep navy obsidian", "bg" to 0xFF0A0D14, "surf" to 0xFF141722, "surf2" to 0xFF1F293D, "ink" to 0xFFF3F4F6, "ink2" to 0xFF9CA3AF, "pri" to 0xFFD4AF37, "onpri" to 0xFF0A0D14, "priC" to 0xFF856D34, "onpriC" to 0xFFFFF8DC, "sec" to 0xFF818CF8, "onsec" to 0xFF0A0D14, "sec2" to 0xFF38BDF8, "bdg" to 0xFF818CF8, "onbdg" to 0xFF0A0D14, "info" to 0xFF38BDF8, "outv" to 0xFF354769, "ok" to 0xFFD4AF37, "err" to 0xFFF16060, "warn" to 0xFFF59E0B, "sky1" to 0xFF16305C, "sky2" to 0xFF0E1F3F, "gnd" to 0xFF121A2E, "gnd2" to 0xFF0A0D14),
        p("lcars_tng", "LCARS — TNG", false, "lcars-tng, canonical TNG Okuda palette on pure black", "bg" to 0xFF000000, "surf" to 0xFF000000, "surf2" to 0xFF1F1F3D, "ink" to 0xFFFFCC99, "ink2" to 0xFFFFCC99, "pri" to 0xFFFF9900, "onpri" to 0xFF000000, "priC" to 0xFFFFCC99, "onpriC" to 0xFF000000, "sec" to 0xFFCC99CC, "onsec" to 0xFF000000, "sec2" to 0xFFCC6699, "bdg" to 0xFFCC99CC, "onbdg" to 0xFF000000, "info" to 0xFFCC6699, "outv" to 0xFFCC99CC, "ok" to 0xFFFF9900, "err" to 0xFFFF4040, "warn" to 0xFFFFC46B, "sky1" to 0xFF333366, "sky2" to 0xFF1F1F3D, "gnd" to 0xFF1A1A33, "gnd2" to 0xFF000000),
        p("metro_cyan", "Metro Cyan", false, "metro-cyan, vivid cyan tiles on black", "bg" to 0xFF000000, "surf" to 0xFF0F0F0F, "surf2" to 0xFF272E35, "ink" to 0xFFF0F8FF, "ink2" to 0xFFB8CAD6, "pri" to 0xFF00AEEF, "onpri" to 0xFF001A33, "priC" to 0xFF0078D7, "onpriC" to 0xFF000508, "sec" to 0xFF2D89EF, "onsec" to 0xFF001A33, "sec2" to 0xFF00CC6A, "bdg" to 0xFF2D89EF, "onbdg" to 0xFF001A33, "info" to 0xFF00CC6A, "outv" to 0xFF4B4B4B, "ok" to 0xFF00AEEF, "err" to 0xFFF46672, "warn" to 0xFFF0A30A, "sky1" to 0xFF0F3A5C, "sky2" to 0xFF081F33, "gnd" to 0xFF0D1A26, "gnd2" to 0xFF000000),
        p("metro_zune", "Metro Zune Orange", false, "metro-zune, published WP7 Metro orange on black with neutral greys", "bg" to 0xFF000000, "surf" to 0xFF000000, "surf2" to 0xFF242424, "ink" to 0xFFFFFFFF, "ink2" to 0xFFCCCCCC, "pri" to 0xFFF09609, "onpri" to 0xFF000000, "priC" to 0xFF9F6306, "onpriC" to 0xFFFFFFFF, "sec" to 0xFFCCCCCC, "onsec" to 0xFF000000, "sec2" to 0xFF999999, "bdg" to 0xFFF09609, "onbdg" to 0xFF000000, "info" to 0xFFCCCCCC, "outv" to 0xFF333333, "ok" to 0xFFF09609, "err" to 0xFFF25360, "warn" to 0xFFF0A30A, "sky1" to 0xFF3A1A10, "sky2" to 0xFF24120B, "gnd" to 0xFF201510, "gnd2" to 0xFF181818),
        p("stargate_atlantis", "Stargate Atlantis", false, "stargate-atlantis, Atlantean blue glass and bronze", "bg" to 0xFF0B1B2E, "surf" to 0xFF133355, "surf2" to 0xFF1A4068, "ink" to 0xFFE8EFF7, "ink2" to 0xFF8FB0CC, "pri" to 0xFFC7A56A, "onpri" to 0xFF0B1B2E, "priC" to 0xFF8A6E3D, "onpriC" to 0xFFFFF9ED, "sec" to 0xFF6FCFE8, "onsec" to 0xFF001E2B, "sec2" to 0xFFE8D7A3, "bdg" to 0xFF6FCFE8, "onbdg" to 0xFF001E2B, "info" to 0xFFE8D7A3, "outv" to 0xFF255E92, "ok" to 0xFFC4A062, "err" to 0xFFD99A98, "warn" to 0xFFF59E0B, "sky1" to 0xFF1A4068, "sky2" to 0xFF0E2A44, "gnd" to 0xFF10283F, "gnd2" to 0xFF0B1B2E),
        p("stargate_sg1", "Stargate SG-1", false, "stargate-sg1, iris-bronze and event-horizon teal", "bg" to 0xFF04141C, "surf" to 0xFF0E2C3E, "surf2" to 0xFF143A52, "ink" to 0xFFE8F4FF, "ink2" to 0xFF94B5C9, "pri" to 0xFFFFC15A, "onpri" to 0xFF1A0E04, "priC" to 0xFFB07820, "onpriC" to 0xFF251800, "sec" to 0xFF4FE0FF, "onsec" to 0xFF001E2B, "sec2" to 0xFFBE68FF, "bdg" to 0xFF4FE0FF, "onbdg" to 0xFF001E2B, "info" to 0xFFBE68FF, "outv" to 0xFF235B79, "ok" to 0xFFFFC15A, "err" to 0xFFFF7575, "warn" to 0xFFF59E0B, "sky1" to 0xFF143A52, "sky2" to 0xFF0A2536, "gnd" to 0xFF0E2C3E, "gnd2" to 0xFF04141C),
        p("material_design", "Material Design 3", true, "material-design, M3 baseline light scheme, seed #6750A4", "bg" to 0xFFFEF7FF, "surf" to 0xFFFEF7FF, "surf2" to 0xFFE7E0EC, "ink" to 0xFF1D1B20, "ink2" to 0xFF49454F, "pri" to 0xFF6750A4, "onpri" to 0xFFFFFFFF, "priC" to 0xFFEADDFF, "onpriC" to 0xFF21005D, "sec" to 0xFF625B71, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF7D5260, "bdg" to 0xFF625B71, "onbdg" to 0xFFFFFFFF, "info" to 0xFF7D5260, "outv" to 0xFFCAC4D0, "ok" to 0xFF6750A4, "err" to 0xFFB3261E, "warn" to 0xFF92400E, "sky1" to 0xFFEADDFF, "sky2" to 0xFFD0BCFF, "gnd" to 0xFFE6E0E9, "gnd2" to 0xFFDED8E1),
        p("material_design_dark", "Material Design 3 Dark", false, "material-design-dark, M3 baseline dark scheme, seed #6750A4", "bg" to 0xFF141218, "surf" to 0xFF141218, "surf2" to 0xFF49454F, "ink" to 0xFFE6E0E9, "ink2" to 0xFFCAC4D0, "pri" to 0xFFD0BCFF, "onpri" to 0xFF381E72, "priC" to 0xFF4F378B, "onpriC" to 0xFFEADDFF, "sec" to 0xFFCCC2DC, "onsec" to 0xFF332D41, "sec2" to 0xFFEFB8C8, "bdg" to 0xFFCCC2DC, "onbdg" to 0xFF332D41, "info" to 0xFFEFB8C8, "outv" to 0xFF676270, "ok" to 0xFFD0BCFF, "err" to 0xFFF2B8B5, "warn" to 0xFFF6A41A, "sky1" to 0xFF4F378B, "sky2" to 0xFF381E72, "gnd" to 0xFF211F26, "gnd2" to 0xFF141218),
        p("liquid_glass", "Liquid Glass", true, "liquid-glass, Apple Liquid Glass light, HIG system colours", "bg" to 0xFFFFFFFF, "surf" to 0xFFFFFFFF, "surf2" to 0xFFF2F2F7, "ink" to 0xFF000000, "ink2" to 0xFF3C3C43, "pri" to 0xFF0E64F3, "onpri" to 0xFFFFFFFF, "priC" to 0xFFE4EEFE, "onpriC" to 0xFF092149, "sec" to 0xFF564ADE, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF008198, "bdg" to 0xFF564ADE, "onbdg" to 0xFFFFFFFF, "info" to 0xFF008198, "outv" to 0xFFC7C7CC, "ok" to 0xFF1E6EF4, "err" to 0xFFD9142A, "warn" to 0xFF92400E, "sky1" to 0xFFE4EEFE, "sky2" to 0xFFC7DBFC, "gnd" to 0xFFF2F2F7, "gnd2" to 0xFFE5E5EA),
        p("liquid_glass_dark", "Liquid Glass Dark", false, "liquid-glass-dark, Apple Liquid Glass dark, HIG system colours", "bg" to 0xFF000000, "surf" to 0xFF000000, "surf2" to 0xFF1C1C1E, "ink" to 0xFFFFFFFF, "ink2" to 0xFFEBEBF5, "pri" to 0xFF0091FF, "onpri" to 0xFF000000, "priC" to 0xFF002C4C, "onpriC" to 0xFF5CB8FF, "sec" to 0xFF6D7CFF, "onsec" to 0xFF000000, "sec2" to 0xFF00D2E0, "bdg" to 0xFF6D7CFF, "onbdg" to 0xFF000000, "info" to 0xFF00D2E0, "outv" to 0xFF2C2C2E, "ok" to 0xFF0091FF, "err" to 0xFFFF4245, "warn" to 0xFFF59E0B, "sky1" to 0xFF002C4C, "sky2" to 0xFF000000, "gnd" to 0xFF2C2C2E, "gnd2" to 0xFF000000),
        p("pipboy_green", "Pip-Boy 3000 Green", false, "pipboy-green, classic P1 green CRT phosphor on dark console screen", "bg" to 0xFF040D06, "surf" to 0xFF08180C, "surf2" to 0xFF112B18, "ink" to 0xFFC8FFD9, "ink2" to 0xFF8CD9A5, "pri" to 0xFF20FF6B, "onpri" to 0xFF040D06, "priC" to 0xFF125429, "onpriC" to 0xFFD8FFE4, "sec" to 0xFF38E89A, "onsec" to 0xFF040D06, "sec2" to 0xFF80FF5C, "bdg" to 0xFF38E89A, "onbdg" to 0xFF040D06, "info" to 0xFF56F0B5, "outv" to 0xFF29663C, "ok" to 0xFF20FF6B, "err" to 0xFFFF6B6B, "warn" to 0xFFFFD166, "sky1" to 0xFF0D2E18, "sky2" to 0xFF071A0D, "gnd" to 0xFF0A2112, "gnd2" to 0xFF040D06),
        p("pipboy_amber", "Pip-Boy Mojave Amber", false, "pipboy-amber, warm P3 Mojave CRT amber phosphor on deep umber", "bg" to 0xFF100A03, "surf" to 0xFF1B1206, "surf2" to 0xFF2E1F0B, "ink" to 0xFFFFECD1, "ink2" to 0xFFD9B684, "pri" to 0xFFFFB642, "onpri" to 0xFF100A03, "priC" to 0xFF70480E, "onpriC" to 0xFFFFF2DB, "sec" to 0xFFFF9642, "onsec" to 0xFF100A03, "sec2" to 0xFFFFE07D, "bdg" to 0xFFFFB642, "onbdg" to 0xFF100A03, "info" to 0xFFFFD07A, "outv" to 0xFF6B4E23, "ok" to 0xFFFFD066, "err" to 0xFFFF7070, "warn" to 0xFFFFB642, "sky1" to 0xFF36230B, "sky2" to 0xFF1F1406, "gnd" to 0xFF241708, "gnd2" to 0xFF100A03),
        p("pipboy_blue", "Pip-Boy Vault Blue", false, "pipboy-blue, cool Vault cyan-blue CRT phosphor on dark slate", "bg" to 0xFF040C14, "surf" to 0xFF081726, "surf2" to 0xFF112A40, "ink" to 0xFFD8F5FF, "ink2" to 0xFF95C9E0, "pri" to 0xFF4CE0FF, "onpri" to 0xFF040C14, "priC" to 0xFF10526B, "onpriC" to 0xFFE3F8FF, "sec" to 0xFF6DA8FF, "onsec" to 0xFF040C14, "sec2" to 0xFF5CFFE0, "bdg" to 0xFF4CE0FF, "onbdg" to 0xFF040C14, "info" to 0xFF5CFFE0, "outv" to 0xFF275878, "ok" to 0xFF5CFFE0, "err" to 0xFFFF7085, "warn" to 0xFFFFD166, "sky1" to 0xFF0F324D, "sky2" to 0xFF071A2B, "gnd" to 0xFF0A2033, "gnd2" to 0xFF040C14),
        p("pipboy_white", "Pip-Boy Monochrome", false, "pipboy-white, crisp P4 white-silver CRT phosphor on pure black", "bg" to 0xFF060807, "surf" to 0xFF0F1412, "surf2" to 0xFF1D2622, "ink" to 0xFFF2FAF5, "ink2" to 0xFFB4C7BE, "pri" to 0xFFE6F2EB, "onpri" to 0xFF060807, "priC" to 0xFF3D4F47, "onpriC" to 0xFFF2FAF5, "sec" to 0xFF9AD9C2, "onsec" to 0xFF060807, "sec2" to 0xFFC2D6CC, "bdg" to 0xFF9AD9C2, "onbdg" to 0xFF060807, "info" to 0xFF9AD9C2, "outv" to 0xFF495E55, "ok" to 0xFF8BE8B5, "err" to 0xFFFF7585, "warn" to 0xFFFFD97D, "sky1" to 0xFF1E2925, "sky2" to 0xFF111714, "gnd" to 0xFF151C19, "gnd2" to 0xFF060807),
        p("synthwave", "Synthwave Arcade", false, "synthwave, electric magenta and laser cyan on midnight outrun", "bg" to 0xFF0B0618, "surf" to 0xFF150D2B, "surf2" to 0xFF251847, "ink" to 0xFFF7EBFF, "ink2" to 0xFFC8B2E6, "pri" to 0xFFFF4FD8, "onpri" to 0xFF0B0618, "priC" to 0xFF751D62, "onpriC" to 0xFFFFEBFA, "sec" to 0xFF38F2FF, "onsec" to 0xFF0B0618, "sec2" to 0xFFFFB84D, "bdg" to 0xFF38F2FF, "onbdg" to 0xFF0B0618, "info" to 0xFF38F2FF, "outv" to 0xFF4B387A, "ok" to 0xFF4DF2C2, "err" to 0xFFFF6B7A, "warn" to 0xFFFFD166, "sky1" to 0xFF36175E, "sky2" to 0xFF190C33, "gnd" to 0xFF1D1038, "gnd2" to 0xFF0B0618),
        p("cyber_ice", "Cyber Ice", false, "cyber-ice, glacial neon cyan and frost mint on arctic obsidian", "bg" to 0xFF050D12, "surf" to 0xFF0B1A24, "surf2" to 0xFF152E3D, "ink" to 0xFFE8FAFF, "ink2" to 0xFFA3CFE0, "pri" to 0xFF5CEEFF, "onpri" to 0xFF050D12, "priC" to 0xFF125466, "onpriC" to 0xFFE8FAFF, "sec" to 0xFF66FFCC, "onsec" to 0xFF050D12, "sec2" to 0xFF8AB8FF, "bdg" to 0xFF66FFCC, "onbdg" to 0xFF050D12, "info" to 0xFF8AB8FF, "outv" to 0xFF2C556B, "ok" to 0xFF66FFCC, "err" to 0xFFFF7088, "warn" to 0xFFFFD478, "sky1" to 0xFF133A4F, "sky2" to 0xFF091E2B, "gnd" to 0xFF0C2230, "gnd2" to 0xFF050D12),
        p("lcars_picard", "LCARS — Picard", false, "lcars-picard, warm Starfleet coral-gold and periwinkle on pure black", "bg" to 0xFF000000, "surf" to 0xFF0D0A14, "surf2" to 0xFF221933, "ink" to 0xFFFFECE0, "ink2" to 0xFFD8B8C8, "pri" to 0xFFFF9C59, "onpri" to 0xFF000000, "priC" to 0xFF8C481B, "onpriC" to 0xFFFFF2E8, "sec" to 0xFF8EA4FF, "onsec" to 0xFF000000, "sec2" to 0xFFE86A8A, "bdg" to 0xFF8EA4FF, "onbdg" to 0xFF000000, "info" to 0xFF8EA4FF, "outv" to 0xFF594270, "ok" to 0xFFFFB86C, "err" to 0xFFFF6675, "warn" to 0xFFFFC966, "sky1" to 0xFF2B1C42, "sky2" to 0xFF140D21, "gnd" to 0xFF171024, "gnd2" to 0xFF000000),
        p("stargate_destiny", "Stargate Destiny", false, "stargate-destiny, weathered Ancient hull bronze and starlight cyan", "bg" to 0xFF0A0E14, "surf" to 0xFF131A24, "surf2" to 0xFF222E3D, "ink" to 0xFFEDF3FA, "ink2" to 0xFFB3C2D4, "pri" to 0xFFE0B46C, "onpri" to 0xFF0A0E14, "priC" to 0xFF6B4F24, "onpriC" to 0xFFFFF5E6, "sec" to 0xFF74D4F0, "onsec" to 0xFF0A0E14, "sec2" to 0xFFD99A6C, "bdg" to 0xFF74D4F0, "onbdg" to 0xFF0A0E14, "info" to 0xFF74D4F0, "outv" to 0xFF42556B, "ok" to 0xFF7BD9A8, "err" to 0xFFFF7575, "warn" to 0xFFF2BE63, "sky1" to 0xFF1F2D40, "sky2" to 0xFF101824, "gnd" to 0xFF141D29, "gnd2" to 0xFF0A0E14),
        p("pipboy_manual", "Pip-Boy Field Manual", true, "pipboy-manual, vintage technical blueprint cream with forest phosphor ink", "bg" to 0xFFF5F2E6, "surf" to 0xFFFCFBF5, "surf2" to 0xFFE6E2CE, "ink" to 0xFF1B2B20, "ink2" to 0xFF44594B, "pri" to 0xFF166B3B, "onpri" to 0xFFFFFFFF, "priC" to 0xFFC5E8D2, "onpriC" to 0xFF102B1B, "sec" to 0xFF1F688A, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF8A5A12, "bdg" to 0xFF1F688A, "onbdg" to 0xFFFFFFFF, "info" to 0xFF1F688A, "outv" to 0xFFB8B39C, "ok" to 0xFF166B3B, "err" to 0xFFB81D24, "warn" to 0xFF8A5600, "sky1" to 0xFFD9D5C0, "sky2" to 0xFFEDEAD9, "gnd" to 0xFFE2DEC9, "gnd2" to 0xFFD1CCB4),
        p("liquid_sky", "Liquid Sky Daylight", true, "liquid-sky, luminous translucent daylight azure on crisp alabaster", "bg" to 0xFFF2F7FC, "surf" to 0xFFFFFFFF, "surf2" to 0xFFE2ECF7, "ink" to 0xFF10243B, "ink2" to 0xFF3E5570, "pri" to 0xFF0E66D4, "onpri" to 0xFFFFFFFF, "priC" to 0xFFD4E7FF, "onpriC" to 0xFF0B2547, "sec" to 0xFF147A74, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF8F4A9E, "bdg" to 0xFF0E66D4, "onbdg" to 0xFFFFFFFF, "info" to 0xFF147A74, "outv" to 0xFFB4C6D9, "ok" to 0xFF147A58, "err" to 0xFFC41E3A, "warn" to 0xFF8C5300, "sky1" to 0xFFC7DEF5, "sky2" to 0xFFE8F2FC, "gnd" to 0xFFDEEBF7, "gnd2" to 0xFFC7DBED),
        p("winamp_classic", "Winamp Classic LED", false, "winamp-classic, brushed gunmetal bevels with iconic neon green LED readout and EQ peaks", "bg" to 0xFF0B0E12, "surf" to 0xFF1A1F29, "surf2" to 0xFF28303E, "ink" to 0xFFE8FFF0, "ink2" to 0xFFA9C7B6, "pri" to 0xFF42FF68, "onpri" to 0xFF07140A, "priC" to 0xFF1A572A, "onpriC" to 0xFFE8FFF0, "sec" to 0xFF6EC6FF, "onsec" to 0xFF07121C, "sec2" to 0xFFFFC857, "bdg" to 0xFF6EC6FF, "onbdg" to 0xFF07121C, "info" to 0xFF6EC6FF, "outv" to 0xFF53637D, "ok" to 0xFF42FF68, "err" to 0xFFFF6B72, "warn" to 0xFFFFC857, "sky1" to 0xFF1E2B3D, "sky2" to 0xFF111822, "gnd" to 0xFF151C26, "gnd2" to 0xFF0B0E12),
        p("aero_aurora", "Aero Aurora Glass", false, "aero-aurora, luminous Vista/7 aurora cyan and spring-leaf highlights over midnight glass", "bg" to 0xFF071522, "surf" to 0xFF0F2438, "surf2" to 0xFF193752, "ink" to 0xFFEAF8FF, "ink2" to 0xFFA7CFE6, "pri" to 0xFF56DCFF, "onpri" to 0xFF041420, "priC" to 0xFF135578, "onpriC" to 0xFFEAF8FF, "sec" to 0xFF6CEB9B, "onsec" to 0xFF051A0F, "sec2" to 0xFFFFD166, "bdg" to 0xFF56DCFF, "onbdg" to 0xFF041420, "info" to 0xFF56DCFF, "outv" to 0xFF3F6E91, "ok" to 0xFF6CEB9B, "err" to 0xFFFF7582, "warn" to 0xFFFFD166, "sky1" to 0xFF134E6F, "sky2" to 0xFF09253B, "gnd" to 0xFF0C2A40, "gnd2" to 0xFF071522),
        p("xmb_wave", "XMB Midnight Wave", false, "xmb-wave, serene PlayStation obsidian-indigo silk waves with ice-cyan and violet luminance", "bg" to 0xFF0B1121, "surf" to 0xFF131D36, "surf2" to 0xFF1F2E52, "ink" to 0xFFF0F5FF, "ink2" to 0xFFB3C3E6, "pri" to 0xFF7FD4FF, "onpri" to 0xFF081426, "priC" to 0xFF1D4D7A, "onpriC" to 0xFFF0F5FF, "sec" to 0xFFC0B0FF, "onsec" to 0xFF110D26, "sec2" to 0xFF6CE6B8, "bdg" to 0xFF7FD4FF, "onbdg" to 0xFF081426, "info" to 0xFF7FD4FF, "outv" to 0xFF49608F, "ok" to 0xFF6CE6B8, "err" to 0xFFFF7A8C, "warn" to 0xFFFFD275, "sky1" to 0xFF1F386E, "sky2" to 0xFF101C3B, "gnd" to 0xFF142140, "gnd2" to 0xFF0B1121),
        p("win95_classic", "Windows 95 Classic", true, "win95-classic, authentic 3D beveled desktop silver, royal navy titlebar, and classic teal", "bg" to 0xFFDCE0E4, "surf" to 0xFFEAECEF, "surf2" to 0xFFC9CFD6, "ink" to 0xFF0B0E12, "ink2" to 0xFF333942, "pri" to 0xFF0B2C8A, "onpri" to 0xFFFFFFFF, "priC" to 0xFFC8D6F5, "onpriC" to 0xFF071A52, "sec" to 0xFF005C61, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF7A4400, "bdg" to 0xFF0B2C8A, "onbdg" to 0xFFFFFFFF, "info" to 0xFF005C61, "outv" to 0xFF68707A, "ok" to 0xFF0F6636, "err" to 0xFFAD1622, "warn" to 0xFF7A4400, "sky1" to 0xFF287D7D, "sky2" to 0xFF195E5E, "gnd" to 0xFFD2D7DC, "gnd2" to 0xFFB8BFC7),
        p("aqua_pinstripe", "Mac OS Aqua Pinstripe", true, "aqua-pinstripe, OS X brushed porcelain pinstripe chrome with sapphire liquid-gel buttons", "bg" to 0xFFEDF1F7, "surf" to 0xFFF8FAFD, "surf2" to 0xFFDEE5F0, "ink" to 0xFF141B26, "ink2" to 0xFF3E4B5E, "pri" to 0xFF095CC2, "onpri" to 0xFFFFFFFF, "priC" to 0xFFD1E5FF, "onpriC" to 0xFF092347, "sec" to 0xFF3E5673, "onsec" to 0xFFFFFFFF, "sec2" to 0xFF13706B, "bdg" to 0xFF095CC2, "onbdg" to 0xFFFFFFFF, "info" to 0xFF13706B, "outv" to 0xFF7D8C9F, "ok" to 0xFF126E44, "err" to 0xFFB81D2B, "warn" to 0xFF8C4E00, "sky1" to 0xFFC4DCF7, "sky2" to 0xFFE3EEF9, "gnd" to 0xFFE2E8F0, "gnd2" to 0xFFCED7E3),
        // Android A2 extension palettes (AndroidExtensionPalettes.kt) — brings PC catalog to 56 palettes at full Android parity.
        p("cyberv", "Cyber Violet", false, "cyber-violet, electric violet and cyan glow on deep obsidian-indigo", "bg" to 0xFF0A0914, "surf" to 0xFF131124, "surf2" to 0xFF211E3A, "ink" to 0xFFEDE8FF, "ink2" to 0xFFC0B8E8, "pri" to 0xFFD278FF, "onpri" to 0xFF0A0914, "priC" to 0xFF53287A, "onpriC" to 0xFFEDE8FF, "sec" to 0xFF5CE1E6, "onsec" to 0xFF0A0914, "sec2" to 0xFFFF6EC7, "bdg" to 0xFF5CE1E6, "onbdg" to 0xFF0A0914, "info" to 0xFF5CE1E6, "outv" to 0xFF3C3660, "ok" to 0xFF5CE1E6, "err" to 0xFFFF6B8B, "warn" to 0xFFFFC86B, "sky1" to 0xFF251646, "sky2" to 0xFF100E24, "gnd" to 0xFF151228, "gnd2" to 0xFF0A0914),
        p("phosphor", "Phosphor Matrix", false, "phosphor-matrix, bright lime CRT phosphor on dark forest-graphite", "bg" to 0xFF061009, "surf" to 0xFF0D1B12, "surf2" to 0xFF182C1F, "ink" to 0xFFE3FCEC, "ink2" to 0xFFA5D1B6, "pri" to 0xFF67FF7D, "onpri" to 0xFF061009, "priC" to 0xFF1B572A, "onpriC" to 0xFFE3FCEC, "sec" to 0xFF72E5D4, "onsec" to 0xFF061009, "sec2" to 0xFFB8FF5C, "bdg" to 0xFF72E5D4, "onbdg" to 0xFF061009, "info" to 0xFF72E5D4, "outv" to 0xFF2B4A35, "ok" to 0xFF67FF7D, "err" to 0xFFFF758F, "warn" to 0xFFFFD166, "sky1" to 0xFF113521, "sky2" to 0xFF091B11, "gnd" to 0xFF0C2014, "gnd2" to 0xFF061009),
        p("obsidian_copper", "Obsidian Copper", false, "obsidian-copper, warm burnished copper and titanium on dark obsidian", "bg" to 0xFF0E0C0C, "surf" to 0xFF1A1616, "surf2" to 0xFF2B2422, "ink" to 0xFFF7ECE6, "ink2" to 0xFFD2C0B8, "pri" to 0xFFE59866, "onpri" to 0xFF0E0C0C, "priC" to 0xFF6F3E22, "onpriC" to 0xFFF7ECE6, "sec" to 0xFFAEC0CC, "onsec" to 0xFF0E0C0C, "sec2" to 0xFFF2C17E, "bdg" to 0xFFE59866, "onbdg" to 0xFF0E0C0C, "info" to 0xFFAEC0CC, "outv" to 0xFF4D3E39, "ok" to 0xFF8CD19D, "err" to 0xFFFF7A85, "warn" to 0xFFF2C17E, "sky1" to 0xFF332119, "sky2" to 0xFF171210, "gnd" to 0xFF1C1614, "gnd2" to 0xFF0E0C0C),
        p("celestial", "Celestial Sapphire", false, "celestial-sapphire, ice-blue and pale amethyst on midnight sapphire", "bg" to 0xFF08111E, "surf" to 0xFF101C30, "surf2" to 0xFF1C2D49, "ink" to 0xFFEAF3FF, "ink2" to 0xFFB6CAE6, "pri" to 0xFF6EC1FF, "onpri" to 0xFF08111E, "priC" to 0xFF1E4F7D, "onpriC" to 0xFFEAF3FF, "sec" to 0xFFB8A4FF, "onsec" to 0xFF08111E, "sec2" to 0xFF7BE8D8, "bdg" to 0xFF6EC1FF, "onbdg" to 0xFF08111E, "info" to 0xFF7BE8D8, "outv" to 0xFF324869, "ok" to 0xFF7BE8D8, "err" to 0xFFFF7A90, "warn" to 0xFFFFC978, "sky1" to 0xFF1B3A63, "sky2" to 0xFF0D1D36, "gnd" to 0xFF101F36, "gnd2" to 0xFF08111E),
        p("frost", "Nordic Frost", true, "nordic-frost, crisp glacial daylight surfaces with fjord cobalt and spruce", "bg" to 0xFFEEF4FA, "surf" to 0xFFFAFCFF, "surf2" to 0xFFDDE8F3, "ink" to 0xFF172A3A, "ink2" to 0xFF3F586E, "pri" to 0xFF1D63B8, "onpri" to 0xFFFAFCFF, "priC" to 0xFFCFE2F7, "onpriC" to 0xFF172A3A, "sec" to 0xFF267A62, "onsec" to 0xFFFAFCFF, "sec2" to 0xFF4C7C9E, "bdg" to 0xFF1D63B8, "onbdg" to 0xFFFAFCFF, "info" to 0xFF25688C, "outv" to 0xFFB0C4D8, "ok" to 0xFF207552, "err" to 0xFFBA1A1A, "warn" to 0xFF945700, "sky1" to 0xFFB7D6F0, "sky2" to 0xFFE3EFF9, "gnd" to 0xFFD5E3EE, "gnd2" to 0xFFC1D2E0),
        p("parchment", "Parchment Warm", true, "parchment-warm, archival linen paper with sepia ink and terracotta accents", "bg" to 0xFFF8F3E8, "surf" to 0xFFFFFBF2, "surf2" to 0xFFEBE1CE, "ink" to 0xFF2A1F18, "ink2" to 0xFF5A483B, "pri" to 0xFF9A4A28, "onpri" to 0xFFFFFBF2, "priC" to 0xFFF0D4C2, "onpriC" to 0xFF2A1F18, "sec" to 0xFF3F6E4A, "onsec" to 0xFFFFFBF2, "sec2" to 0xFF8C6A32, "bdg" to 0xFF9A4A28, "onbdg" to 0xFFFFFBF2, "info" to 0xFF47697E, "outv" to 0xFFCDBFA7, "ok" to 0xFF346B43, "err" to 0xFFBA1A1A, "warn" to 0xFF8C5A00, "sky1" to 0xFFDCD0BA, "sky2" to 0xFFF3ECE0, "gnd" to 0xFFE8DEC9, "gnd2" to 0xFFD5C8AF),
    )

    fun byKey(key: String?): PcPaletteDef = ALL.firstOrNull { it.key == key } ?: ALL.first()
}

enum class PcNavChrome { BOTTOM_DOCK, BOTTOM_TERMINAL, LCARS_SPLIT_FRAME, TOP_PIVOT, LEFT_RAIL, BOTTOM_EDITORIAL, ORBITAL_HUD, COMPACT_DOCK, PIP_BOY, STARGATE_COMMAND, LIQUID_GLASS, M3_EXPRESSIVE, WINAMP_CLASSIC, WIN95_CLASSIC, FRUTIGER_AERO, PSP_XMB, MAC_AQUA }

/**
 * True when this nav chrome uses frosted backdrop blur, refractive glass, or animated glass atmosphere
 * (Android NavChrome.supportsGlassEffects(), 853f4c00). On Windows the toggle gates the WinUI glass
 * treatment (translucent Acrylic/Mica-style chrome); AGSL shaders are Android-only and are never
 * faked here.
 */
fun PcNavChrome.supportsGlassEffects(): Boolean = this in setOf(
    PcNavChrome.LIQUID_GLASS,
    PcNavChrome.FRUTIGER_AERO,
    PcNavChrome.MAC_AQUA,
    PcNavChrome.ORBITAL_HUD,
    PcNavChrome.BOTTOM_DOCK,
    PcNavChrome.PSP_XMB,
)

data class PcLayoutPack(
    val key: String,
    val name: String,
    val subtitle: String,
    val navChrome: PcNavChrome,
    val cornerSmall: Int,
    val cornerMedium: Int,
    val cornerLarge: Int,
    val borderWidth: Float,
    val useVoidBackground: Boolean,
    val uppercaseHeaders: Boolean,
    val displayFontFamily: String,
    val bodyFontFamily: String,
    val spacingUnit: Int,
    val headerLetterSpacing: Float,
)

object PcLayoutPacks {
    val POLISHED = PcLayoutPack("polished", "Polished / Glass", "Rounded glass dock, soft surfaces, airy spacing",
        PcNavChrome.BOTTOM_DOCK, 10, 16, 22, 1f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 12, 0.25f)
    val TERMINAL = PcLayoutPack("terminal", "Terminal", "Sharp 2dp wireframes, monospace telemetry, command bar",
        PcNavChrome.BOTTOM_TERMINAL, 2, 2, 4, 1f, false, true, Font.MONOSPACED, Font.MONOSPACED, 8, 1.2f)
    val LCARS = PcLayoutPack("lcars", "Sweep Console", "LCARS split-frame elbow rail on pure-black void",
        PcNavChrome.LCARS_SPLIT_FRAME, 12, 20, 28, 0f, true, true, Font.SANS_SERIF, Font.SANS_SERIF, 8, 1.5f)
    val METRO = PcLayoutPack("metro", "Metro", "Flat 0dp tiles, oversized typography, top pivot strip",
        PcNavChrome.TOP_PIVOT, 0, 0, 0, 0f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 12, -0.25f)
    val RULE_RAIL = PcLayoutPack("rule_rail", "Rule & Rail", "Architectural side rail, fine hairline rules, crisp corners",
        PcNavChrome.LEFT_RAIL, 4, 6, 8, 1f, false, true, Font.SANS_SERIF, Font.SANS_SERIF, 10, 1.4f)
    val PRESS = PcLayoutPack("press", "Press", "Editorial serif masthead, ink hairlines, ruled index bar",
        PcNavChrome.BOTTOM_EDITORIAL, 0, 2, 4, 1f, false, false, Font.SERIF, Font.SANS_SERIF, 12, 0.4f)

    // Android extension layout packs (AndroidExtensionLayoutPacks.kt) — brings PC catalog to 17 packs.
    val ORBITAL = PcLayoutPack("orbital", "Orbital HUD", "Floating translucent canopy, capsule chips, wide 3D viewport",
        PcNavChrome.ORBITAL_HUD, 14, 20, 26, 1f, false, true, Font.SANS_SERIF, Font.SANS_SERIF, 10, 1.0f)
    val COMPACT = PcLayoutPack("compact", "Compact Dock", "Ultra-slim spatial dock & rail, tight chrome, max world area",
        PcNavChrome.COMPACT_DOCK, 6, 10, 14, 0.75f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 8, 0.2f)

    val PIP_BOY = PcLayoutPack("pipboy", "Pip-Boy", "CRT wrist console, notched tabs, scanlines & telemetry bar",
        PcNavChrome.PIP_BOY, 2, 3, 4, 1.5f, false, true, Font.MONOSPACED, Font.MONOSPACED, 8, 1.3f)
    val STARGATE = PcLayoutPack("stargate", "Stargate Command", "7-chevron telemetry strip, angular frames & tactical dock",
        PcNavChrome.STARGATE_COMMAND, 4, 6, 10, 1.25f, false, true, Font.SANS_SERIF, Font.SANS_SERIF, 10, 1.4f)
    val LIQUID_GLASS = PcLayoutPack("liquid_glass", "Liquid Glass", "Frosted refractive AGSL glass capsules, specular rims & HUD lenses",
        PcNavChrome.LIQUID_GLASS, 16, 22, 28, 1f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 12, 0.15f)
    val M3_EXPRESSIVE = PcLayoutPack("m3_expressive", "Material 3 Expressive", "Bold pill indicators, expressive type & tactile M3 depth",
        PcNavChrome.M3_EXPRESSIVE, 12, 20, 28, 1f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 12, 0.1f)

    // Mirror cycle 370 (Android 853f4c00, LayoutPacks.kt blob at fe51689d):
    // the 5 classic-app packs, geometry verbatim from Android, in Android
    // list order (WINAMP 13, WIN95 14, FRUTIGER_AERO 15, PSP_XMB 16,
    // MAC_AQUA 17). Corners are Ints (all whole numbers here); the
    // fractional borders ride PcLayoutPack.borderWidth (Float — WINAMP
    // and WIN95 1.5, PSP_XMB 0.75).
    val WINAMP = PcLayoutPack("winamp", "Winamp Classic", "3D beveled gunmetal chassis, LED spectrum EQ & transport dock",
        PcNavChrome.WINAMP_CLASSIC, 0, 1, 2, 1.5f, false, true, Font.MONOSPACED, Font.MONOSPACED, 8, 1.1f)
    val WIN95 = PcLayoutPack("win95", "Windows 95", "Chiseled 3D beveled frames, classic titlebars & Start taskbar",
        PcNavChrome.WIN95_CLASSIC, 0, 0, 0, 1.5f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 8, 0.0f)
    val FRUTIGER_AERO = PcLayoutPack("frutiger_aero", "Frutiger Aero", "Glossy wet-glass sheen, aurora glow & Vista/7 luminous dock",
        PcNavChrome.FRUTIGER_AERO, 10, 14, 18, 1f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 10, 0.2f)
    val PSP_XMB = PcLayoutPack("psp_xmb", "PSP XMB", "Cross-Media icon bar floating over animated silk wave ribbons",
        PcNavChrome.PSP_XMB, 8, 12, 16, 0.75f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 10, 0.45f)
    val MAC_AQUA = PcLayoutPack("mac_aqua", "Mac OS Aqua", "Brushed pinstripe chrome, traffic-light gels & floating glass dock",
        PcNavChrome.MAC_AQUA, 8, 12, 16, 1f, false, false, Font.SANS_SERIF, Font.SANS_SERIF, 10, 0.15f)

    val ALL: List<PcLayoutPack> = listOf(POLISHED, TERMINAL, LCARS, METRO, RULE_RAIL, PRESS, ORBITAL, COMPACT, PIP_BOY, STARGATE, LIQUID_GLASS, M3_EXPRESSIVE, WINAMP, WIN95, FRUTIGER_AERO, PSP_XMB, MAC_AQUA)
    val DEFAULT: PcLayoutPack = POLISHED
    fun byKey(key: String?): PcLayoutPack = ALL.firstOrNull { it.key == key } ?: DEFAULT
}

enum class PcPaletteFamily(val label: String) {
    ALL("All"), TERMINAL_NEON("Terminal & Neon"), CONSOLE_AMBER("Console & Amber"),
    METAL_JEWEL("Metal & Jewel"), DAYLIGHT("Daylight"),
}

// Families follow the design palettes.js FAMILIES table (s500 correction),
// NOT the old computed default: metro_cyan / metro_zune /
// material_design_dark / liquid_glass_dark are TERMINAL & NEON,
// lcars_tng / stargate_atlantis / stargate_sg1 are CONSOLE & AMBER.
// Three pre-existing keys are corrected to the table in the same
// touch (s500 finding): forest + royalb move CONSOLE & AMBER,
// slateg leaves the CONSOLE set and falls to METAL & JEWEL.
// cobalt + gold + celestial stay METAL & JEWEL via the else branch;
// all light palettes (including frost + parchment) reach DAYLIGHT via the light rule.
fun PcPaletteDef.family(): PcPaletteFamily = when {
    light -> PcPaletteFamily.DAYLIGHT
    key in setOf("ink", "metro", "noir", "aurora", "slatec", "cyberv", "phosphor", "cyber_ice", "pipboy_green", "pipboy_blue", "pipboy_white", "synthwave", "metro_cyan", "metro_zune", "material_design_dark", "liquid_glass_dark", "winamp_classic") -> PcPaletteFamily.TERMINAL_NEON
    key in setOf("lcars", "amber", "crimson", "obsidian_copper", "lcars_picard", "pipboy_amber", "stargate_destiny", "lcars_tng", "stargate_atlantis", "stargate_sg1", "forest", "royalb", "aero_aurora") -> PcPaletteFamily.CONSOLE_AMBER
    else -> PcPaletteFamily.METAL_JEWEL
}

/**
 * Collapsible preset-group styling — the bridge translation of Android's
 * [SettingsThemeStyle] preset-group half as extended by trunk c3c5a6e0
 * (mirror cycle 115): the four [PcPaletteFamily] preset groups render as
 * expandable sections in the appearance picker, in the trunk's fixed
 * [GROUP_ORDER], each with a descriptive tagline, a per-group accent and
 * colour-preview swatches while minimized.
 *
 * Taglines are the trunk's [SettingsThemeStyle.presetGroupTagline] verbatim.
 * Accents follow the trunk's [SettingsThemeStyle.presetGroupAccent] rule
 * (ALL -> primary, TERMINAL_NEON -> info, CONSOLE_AMBER -> primary,
 * METAL_JEWEL -> tertiary, DAYLIGHT -> secondary) with ONE documented
 * substitution: the bridge has no tertiary token, so METAL_JEWEL takes
 * [PcThemeColors.sec2], the nearest distinct accent token. The four
 * non-ALL groups map to four different token slots (info / pri / sec2 /
 * sec); whether they resolve to distinct colours is palette-dependent —
 * e.g. ink's info, sec2 and bdg tokens are all 0xFF8AD0B0, so
 * TERMINAL_NEON and METAL_JEWEL share an accent colour there, exactly as
 * the trunk's tertiary and info can coincide. No distinctness is claimed.
 */
object PcPresetGroupStyle {
    /** The trunk's PRESET_GROUP_ORDER, verbatim — never alphabetical. */
    val GROUP_ORDER: List<PcPaletteFamily> = listOf(
        PcPaletteFamily.TERMINAL_NEON,
        PcPaletteFamily.CONSOLE_AMBER,
        PcPaletteFamily.METAL_JEWEL,
        PcPaletteFamily.DAYLIGHT,
    )

    fun tagline(family: PcPaletteFamily): String = when (family) {
        PcPaletteFamily.ALL -> "All curated colour packs across every preset group"
        PcPaletteFamily.TERMINAL_NEON -> "High-contrast telemetry, phosphor & neon dark themes"
        PcPaletteFamily.CONSOLE_AMBER -> "LCARS, warm amber, crimson & tactical command palettes"
        PcPaletteFamily.METAL_JEWEL -> "Deep jewel tones paired with gold, silver, bronze & platinum"
        PcPaletteFamily.DAYLIGHT -> "High-legibility paper, aero, civic & glacial light themes"
    }

    fun accent(family: PcPaletteFamily, colors: PcThemeColors): Color = when (family) {
        PcPaletteFamily.ALL -> colors.pri
        PcPaletteFamily.TERMINAL_NEON -> colors.info
        PcPaletteFamily.CONSOLE_AMBER -> colors.pri
        PcPaletteFamily.METAL_JEWEL -> colors.sec2
        PcPaletteFamily.DAYLIGHT -> colors.sec
    }

    /** Palettes in a group, in [PcPalettes.ALL] order — the trunk renders them in list order too. */
    fun palettesIn(family: PcPaletteFamily): List<PcPaletteDef> =
        PcPalettes.ALL.filter { it.family() == family }

    /**
     * Preview swatches for a group's header while it is minimized — the trunk rule
     * (AppearanceColourPackSection previewSwatches): when the group contains the
     * active palette, the active palette's five tokens (bg, surf, pri, sec, sec2);
     * otherwise the first six palettes' primary colours.
     */
    fun previewSwatches(family: PcPaletteFamily, activePalette: PcPaletteDef): List<Color> =
        if (activePalette.family() == family) {
            activePalette.fiveSwatches()
        } else {
            palettesIn(family).take(6).map { it.priSwatch }
        }
}

/** WCAG 2.1 contrast helpers — Android ColorContrast ported to java.awt.Color. */
object PcColorContrast {
    const val WCAG_AA_TEXT = 4.5
    const val WCAG_AA_CHROME = 3.0

    private fun linearize(channel: Float): Double {
        val c = channel.coerceIn(0f, 1f).toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red / 255f) + 0.7152 * linearize(color.green / 255f) + 0.0722 * linearize(color.blue / 255f)

    fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a); val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun blend(a: Color, b: Color, fraction: Float): Color {
        val f = fraction.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * f).roundToIntSafe()
        return Color(ch(a.red, b.red), ch(a.green, b.green), ch(a.blue, b.blue))
    }

    private fun Int.roundToIntSafe(): Int = coerceIn(0, 255)
    private fun Float.roundToIntSafe(): Int = kotlin.math.round(this).toInt().coerceIn(0, 255)

    private fun lerp(a: Color, b: Color, f: Float): Color = blend(a, b, f)

    fun ensureMinContrast(fg: Color, bg: Color, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(fg, bg) >= minRatio) return fg
        val preferLight = relativeLuminance(bg) < 0.35
        val towardWhite = searchToward(fg, Color.WHITE, bg, minRatio)
        val towardBlack = searchToward(fg, Color.BLACK, bg, minRatio)
        val primary = if (preferLight) towardWhite else towardBlack
        val fallback = if (preferLight) towardBlack else towardWhite
        if (primary != null) return primary
        if (fallback != null) return fallback
        return if (contrastRatio(Color.WHITE, bg) >= contrastRatio(Color.BLACK, bg)) Color.WHITE else Color.BLACK
    }

    fun ensureMinContrastAgainstBoth(fg: Color, bg1: Color, bg2: Color, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(fg, bg1) >= minRatio && contrastRatio(fg, bg2) >= minRatio) return fg
        val avgLum = (relativeLuminance(bg1) + relativeLuminance(bg2)) / 2.0
        val towardWhite = searchTowardBoth(fg, Color.WHITE, bg1, bg2, minRatio)
        val towardBlack = searchTowardBoth(fg, Color.BLACK, bg1, bg2, minRatio)
        val preferLight = avgLum < 0.35
        val primary = if (preferLight) towardWhite else towardBlack
        val fallback = if (preferLight) towardBlack else towardWhite
        if (primary != null) return primary
        if (fallback != null) return fallback
        val whiteMin = min(contrastRatio(Color.WHITE, bg1), contrastRatio(Color.WHITE, bg2))
        val blackMin = min(contrastRatio(Color.BLACK, bg1), contrastRatio(Color.BLACK, bg2))
        return if (whiteMin >= blackMin) Color.WHITE else Color.BLACK
    }

    fun bestOnColor(container: Color, preferred: Color, alternate: Color? = null, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(preferred, container) >= minRatio) return preferred
        if (alternate != null && contrastRatio(alternate, container) >= minRatio) return alternate
        return ensureMinContrast(preferred, container, minRatio)
    }

    private fun searchToward(fg: Color, target: Color, bg: Color, minRatio: Double): Color? {
        if (contrastRatio(target, bg) < minRatio) return null
        var lo = 0f; var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            if (contrastRatio(lerp(fg, target, mid), bg) >= minRatio) hi = mid else lo = mid
        }
        return lerp(fg, target, hi)
    }

    private fun searchTowardBoth(fg: Color, target: Color, bg1: Color, bg2: Color, minRatio: Double): Color? {
        if (contrastRatio(target, bg1) < minRatio || contrastRatio(target, bg2) < minRatio) return null
        var lo = 0f; var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val c = lerp(fg, target, mid)
            if (contrastRatio(c, bg1) >= minRatio && contrastRatio(c, bg2) >= minRatio) hi = mid else lo = mid
        }
        return lerp(fg, target, hi)
    }
}

/**
 * Alpha-compositing and halo-stroke contrast helpers for custom-painted Swing
 * overlays (WCAG 2.2 Techniques G18, G207, and G209). Pure JVM / `java.awt.Color`
 * so headless `SelfTest` sweeps run without a display server.
 */
object PcOverlayContrast {
    /** Porter-Duff SRC_OVER composite of [fg] (using its alpha) over an opaque [bg]. */
    fun compositeOver(fg: Color, bg: Color): Color {
        val alpha = fg.alpha.coerceIn(0, 255)
        if (alpha >= 255) return Color(fg.red, fg.green, fg.blue)
        if (alpha <= 0) return Color(bg.red, bg.green, bg.blue)
        return PcColorContrast.blend(bg, Color(fg.red, fg.green, fg.blue), alpha / 255f)
    }

    /** Contrast ratio of [fg] composited over [bg] against [bg]. */
    fun compositedContrastRatio(fg: Color, bg: Color): Double =
        PcColorContrast.contrastRatio(compositeOver(fg, bg), bg)

    /**
     * Returns [fg] unchanged when its composited contrast over [bg] already meets
     * [minRatio]; otherwise enforces opaque contrast first and raises alpha just
     * enough (binary search in `[fg.alpha, 255]`) to meet [minRatio].
     */
    fun ensureCompositedContrast(
        fg: Color,
        bg: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        if (compositedContrastRatio(fg, bg) >= minRatio) return fg
        val opaque = Color(fg.red, fg.green, fg.blue)
        val safeOpaque = if (PcColorContrast.contrastRatio(opaque, bg) >= minRatio) {
            opaque
        } else {
            PcColorContrast.ensureMinContrast(opaque, bg, minRatio)
        }
        val startAlpha = fg.alpha.coerceIn(0, 255)
        if (startAlpha >= 255) return safeOpaque
        val atStart = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, startAlpha)
        if (compositedContrastRatio(atStart, bg) >= minRatio) return atStart
        var lo = startAlpha
        var hi = 255
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val candidate = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, mid)
            if (compositedContrastRatio(candidate, bg) >= minRatio) hi = mid else lo = mid + 1
        }
        return Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, hi)
    }

    /**
     * Same as [ensureCompositedContrast], but guarantees the composited color meets
     * [minRatio] against both [bg1] and [bg2].
     */
    fun ensureCompositedContrastAgainstBoth(
        fg: Color,
        bg1: Color,
        bg2: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        if (compositedContrastRatio(fg, bg1) >= minRatio && compositedContrastRatio(fg, bg2) >= minRatio) return fg
        val opaque = Color(fg.red, fg.green, fg.blue)
        val safeOpaque = if (
            PcColorContrast.contrastRatio(opaque, bg1) >= minRatio &&
            PcColorContrast.contrastRatio(opaque, bg2) >= minRatio
        ) {
            opaque
        } else {
            PcColorContrast.ensureMinContrastAgainstBoth(opaque, bg1, bg2, minRatio)
        }
        val startAlpha = fg.alpha.coerceIn(0, 255)
        if (startAlpha >= 255) return safeOpaque
        val atStart = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, startAlpha)
        if (compositedContrastRatio(atStart, bg1) >= minRatio && compositedContrastRatio(atStart, bg2) >= minRatio) {
            return atStart
        }
        var lo = startAlpha
        var hi = 255
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val candidate = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, mid)
            if (
                compositedContrastRatio(candidate, bg1) >= minRatio &&
                compositedContrastRatio(candidate, bg2) >= minRatio
            ) {
                hi = mid
            } else {
                lo = mid + 1
            }
        }
        return Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, hi)
    }

    /**
     * Resolves a high-contrast halo/outline color (`Color.WHITE` or `Color.BLACK`)
     * for a graphical overlay of color [fg] painted over [bg] (WCAG G209 / G18).
     * Prefers whichever candidate meets [minRatio] against both [fg] and [bg];
     * otherwise selects the candidate with stronger contrast against [fg] so the
     * boundary separates [fg] cleanly.
     */
    fun haloColorFor(
        fg: Color,
        bg: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        val whiteFg = PcColorContrast.contrastRatio(Color.WHITE, fg)
        val whiteBg = PcColorContrast.contrastRatio(Color.WHITE, bg)
        val blackFg = PcColorContrast.contrastRatio(Color.BLACK, fg)
        val blackBg = PcColorContrast.contrastRatio(Color.BLACK, bg)
        val whiteBoth = whiteFg >= minRatio && whiteBg >= minRatio
        val blackBoth = blackFg >= minRatio && blackBg >= minRatio
        return when {
            whiteBoth && blackBoth -> if (min(whiteFg, whiteBg) >= min(blackFg, blackBg)) Color.WHITE else Color.BLACK
            whiteBoth -> Color.WHITE
            blackBoth -> Color.BLACK
            whiteFg >= blackFg -> Color.WHITE
            else -> Color.BLACK
        }
    }
}

/**
 * Typed, contrast-checked UI palette facade exposing every resolved [PcThemeColors]
 * slot plus a contrast-enforced [outvChrome] (>= 3.0:1 against both `bg` and `surf`)
 * and semantic aliases for Swing UI callers.
 */
data class PcUiPalette(
    val colors: PcThemeColors,
    val outvChrome: Color,
) {
    val bg: Color get() = colors.bg
    val surf: Color get() = colors.surf
    val surf2: Color get() = colors.surf2
    val ink: Color get() = colors.ink
    val ink2: Color get() = colors.ink2
    val pri: Color get() = colors.pri
    val onPri: Color get() = colors.onPri
    val priC: Color get() = colors.priC
    val onPriC: Color get() = colors.onPriC
    val sec: Color get() = colors.sec
    val onSec: Color get() = colors.onSec
    val sec2: Color get() = colors.sec2
    val onSec2: Color get() = colors.onSec2
    val ok: Color get() = colors.ok
    val onOk: Color get() = colors.onOk
    val warn: Color get() = colors.warn
    val onWarn: Color get() = colors.onWarn
    val info: Color get() = colors.info
    val onInfo: Color get() = colors.onInfo
    val err: Color get() = colors.err
    val onErr: Color get() = colors.onErr
    val outv: Color get() = colors.outv
    val bdg: Color get() = colors.bdg
    val onBdg: Color get() = colors.onBdg
    val sky1: Color get() = colors.sky1
    val sky2: Color get() = colors.sky2
    val gnd: Color get() = colors.gnd
    val gnd2: Color get() = colors.gnd2
    val isLight: Boolean get() = colors.isLight

    // Semantic aliases
    val primaryText: Color get() = colors.ink
    val secondaryText: Color get() = colors.ink2
    val background: Color get() = colors.bg
    val surface: Color get() = colors.surf
    val surfaceElevated: Color get() = colors.surf2
    val primary: Color get() = colors.pri
    val secondary: Color get() = colors.sec
    val accent: Color get() = colors.sec2
    val outline: Color get() = outvChrome
}

/** A palette \u00d7 layout resolved to concrete colours — Android's scheme + extra tokens. */
data class PcThemeColors(
    val bg: Color, val surf: Color, val surf2: Color,
    val ink: Color, val ink2: Color,
    val pri: Color, val onPri: Color, val priC: Color, val onPriC: Color,
    val sec: Color, val onSec: Color, val sec2: Color, val onSec2: Color,
    val ok: Color, val onOk: Color, val warn: Color, val onWarn: Color,
    val info: Color, val onInfo: Color, val err: Color, val onErr: Color,
    val outv: Color, val bdg: Color, val onBdg: Color,
    val sky1: Color, val sky2: Color, val gnd: Color, val gnd2: Color,
    val isLight: Boolean,
)

object PcTheme {
    const val SECONDARY_TEXT_PROPERTY = "linkpoint.secondaryText"

    @Volatile var palette: PcPaletteDef = PcPalettes.byKey("ink")
        private set
    @Volatile var layout: PcLayoutPack = PcLayoutPacks.DEFAULT
        private set
    @Volatile var colors: PcThemeColors = resolve(palette, layout)
        private set
    @Volatile private var cachedUiPalette: PcUiPalette = resolveUiPalette(colors)

    /** Cached typed UI palette for the active palette × layout (zero per-frame allocation or disk I/O). */
    fun uiPalette(): PcUiPalette = cachedUiPalette

    /** Resolve a typed [PcUiPalette] for an explicit palette × layout pair. */
    fun uiPalette(palette: PcPaletteDef, layout: PcLayoutPack = this.layout): PcUiPalette =
        resolveUiPalette(resolve(palette, layout))

    /** Build a [PcUiPalette] from already-resolved [PcThemeColors]. */
    fun resolveUiPalette(colors: PcThemeColors): PcUiPalette = PcUiPalette(
        colors = colors,
        outvChrome = PcColorContrast.ensureMinContrastAgainstBoth(
            colors.outv,
            colors.bg,
            colors.surf,
            PcColorContrast.WCAG_AA_CHROME,
        ),
    )

    /** Mark and style a [JLabel] as secondary text so [applyTo] preserves `secondaryText` (`ink2`) on live theme switches. */
    fun styleSecondaryLabel(label: JLabel): JLabel = label.apply {
        putClientProperty(SECONDARY_TEXT_PROPERTY, true)
        foreground = cachedUiPalette.secondaryText
    }

    @Suppress("DEPRECATION")
    private fun PcPaletteDef.resolveToken(token: String): Color = color(token)

    fun resolve(palette: PcPaletteDef, layout: PcLayoutPack): PcThemeColors {
        val forceVoid = layout.useVoidBackground
        val effectiveLight = palette.light && !forceVoid
        val bg = if (forceVoid) Color(0x00, 0x00, 0x00) else palette.resolveToken("bg")
        val surf = if (forceVoid) Color(0x0E, 0x0E, 0x14) else palette.resolveToken("surf")
        val surf2 = if (forceVoid) Color(0x1A, 0x1A, 0x24) else palette.resolveToken("surf2")
        val rawInk = if (forceVoid && palette.light) Color(0xF4, 0xF6, 0xFA) else palette.resolveToken("ink")
        val rawInk2 = if (forceVoid && palette.light) Color(0xC2, 0xC9, 0xD6) else palette.resolveToken("ink2")
        val ink = PcColorContrast.ensureMinContrastAgainstBoth(rawInk, bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val ink2 = PcColorContrast.ensureMinContrastAgainstBoth(rawInk2, bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val pri = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("pri"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onPri = PcColorContrast.bestOnColor(pri, palette.resolveToken("onpri"), ink)
        val priC = if (forceVoid && palette.light) PcColorContrast.blend(pri, bg, 0.72f) else palette.resolveToken("priC")
        val onPriC = PcColorContrast.bestOnColor(priC, palette.resolveToken("onpriC"), ink)
        val sec = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("sec"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onSec = PcColorContrast.bestOnColor(sec, palette.resolveToken("onsec"), ink)
        val sec2 = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("sec2"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onSec2 = PcColorContrast.bestOnColor(sec2, bg, ink)
        val err = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("err"), bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val onErr = PcColorContrast.bestOnColor(err, if (effectiveLight) Color.WHITE else bg, ink)
        // C1 (Android 1440e2c4 parity): status tokens are drawn as text and
        // accents on elevated panel containers (surf2), not only on bg/surf,
        // so they must hold chrome contrast against this third surface too.
        // Worst case before the fix was 1.97:1 (ok, forest × polished).
        fun statusToken(raw: Color): Color = PcColorContrast.ensureMinContrast(
            PcColorContrast.ensureMinContrastAgainstBoth(raw, bg, surf, PcColorContrast.WCAG_AA_CHROME),
            surf2,
            PcColorContrast.WCAG_AA_CHROME,
        )
        val ok = statusToken(palette.resolveToken("ok"))
        val warn = statusToken(palette.resolveToken("warn"))
        val info = statusToken(palette.resolveToken("info"))
        val bdg = statusToken(palette.resolveToken("bdg"))
        val onBdg = PcColorContrast.bestOnColor(bdg, palette.resolveToken("onbdg"), ink)
        val onOk = PcColorContrast.bestOnColor(ok, bg, ink)
        val onWarn = PcColorContrast.bestOnColor(warn, bg, ink)
        val onInfo = PcColorContrast.bestOnColor(info, bg, ink)
        val outv = if (forceVoid) PcColorContrast.blend(pri, surf2, 0.55f) else palette.resolveToken("outv")
        return PcThemeColors(
            bg = bg, surf = surf, surf2 = surf2, ink = ink, ink2 = ink2,
            pri = pri, onPri = onPri, priC = priC, onPriC = onPriC,
            sec = sec, onSec = onSec, sec2 = sec2, onSec2 = onSec2,
            ok = ok, onOk = onOk, warn = warn, onWarn = onWarn,
            info = info, onInfo = onInfo, err = err, onErr = onErr,
            outv = outv, bdg = bdg, onBdg = onBdg,
            sky1 = palette.resolveToken("sky1"), sky2 = palette.resolveToken("sky2"),
            gnd = palette.resolveToken("gnd"), gnd2 = palette.resolveToken("gnd2"),
            isLight = effectiveLight,
        )
    }

    /**
     * The foreground token the theme pairs with [accent] when it is one of
     * the scheme's accent slots (secondary / secondary-2 / error / ok /
     * warn / info / badge). Falls back to onPrimary for the primary slot
     * and any custom accent colour. Android 1440e2c4 parity
     * (ColorScheme.onColorFor): using the matched on-colour keeps panel
     * titles and active HUD-chip labels legible for every palette ×
     * layout combination (onPrimary alone drops below 2.4:1 on some
     * accents). Matched by token value, as in Android — two slots sharing
     * a value share the result, and the primary slot is the else branch.
     */
    fun onColorFor(accent: Color, colors: PcThemeColors = this.colors): Color = when (accent) {
        colors.sec -> colors.onSec
        colors.sec2 -> colors.onSec2
        colors.err -> colors.onErr
        colors.ok -> colors.onOk
        colors.warn -> colors.onWarn
        colors.info -> colors.onInfo
        colors.bdg -> colors.onBdg
        else -> colors.onPri
    }

    /**
     * Text-floor version of a chrome token for message-body text (the
     * bridge's chat styles). The token itself is chrome-enforced at 3.0
     * in [resolve]; body text needs the 4.5 text floor, so the style
     * colour is adjusted against both surfaces the chat pane can sit on.
     * Used by Main.kt's chat AttributeSets (G-T2); the rule is pinned by
     * the Dec-feature pairings check in SelfTest.runThemeChecks.
     */
    fun chatTextColor(token: Color, colors: PcThemeColors = this.colors): Color =
        PcColorContrast.ensureMinContrastAgainstBoth(token, colors.bg, colors.surf, PcColorContrast.WCAG_AA_TEXT)

    fun displayFont(size: Int = 13, bold: Boolean = false): Font =
        Font(layout.displayFontFamily, if (bold) Font.BOLD else Font.PLAIN, size)
            .deriveFont(PcUiFontScale.scaledSize(size.toFloat()))

    fun bodyFont(size: Int = 13, bold: Boolean = false): Font =
        Font(layout.bodyFontFamily, if (bold) Font.BOLD else Font.PLAIN, size)
            .deriveFont(PcUiFontScale.scaledSize(size.toFloat()))

    /** Header text in the pack's case (Android: uppercaseHeaders). */
    fun headerText(text: String): String = if (layout.uppercaseHeaders) text.uppercase() else text

    /**
     * Whether the Windows glass treatment is active for [layout] under the
     * persisted [AppConfig.glassEffectsEnabled] toggle. Mirrors Android's
     * `NavChrome.supportsGlassEffects()` gate on `LocalGlassEffectsEnabled`:
     * the toggle gates the treatment, and only glass-capable packs get it.
     * AGSL shaders are Android-only — this never fakes one; the WinUI 3
     * shell renders the treatment with its own translucent chrome.
     */
    fun glassEffectsActive(layout: PcLayoutPack, glassEffectsEnabled: Boolean): Boolean =
        glassEffectsEnabled && layout.navChrome.supportsGlassEffects()

    /**
     * Select a palette \u00d7 layout, set UIManager defaults for windows
     * opened afterwards, and return the resolved colours.
     */
    fun apply(paletteKey: String?, layoutKey: String?): PcThemeColors {
        palette = PcPalettes.byKey(paletteKey)
        layout = PcLayoutPacks.byKey(layoutKey)
        val c = resolve(palette, layout)
        colors = c
        cachedUiPalette = resolveUiPalette(c)
        val display = displayFont()
        val body = bodyFont()
        UIManager.put("Panel.background", c.surf)
        UIManager.put("Panel.foreground", c.ink)
        UIManager.put("Label.background", c.surf)
        UIManager.put("Label.foreground", c.ink)
        UIManager.put("Label.font", body)
        UIManager.put("Button.background", c.surf2)
        UIManager.put("Button.foreground", c.ink)
        UIManager.put("Button.font", display)
        UIManager.put("ToggleButton.font", display)
        UIManager.put("CheckBox.background", c.surf)
        UIManager.put("CheckBox.foreground", c.ink)
        UIManager.put("CheckBox.font", body)
        UIManager.put("RadioButton.background", c.surf)
        UIManager.put("RadioButton.foreground", c.ink)
        UIManager.put("RadioButton.font", body)
        UIManager.put("ComboBox.background", c.surf2)
        UIManager.put("ComboBox.foreground", c.ink)
        UIManager.put("ComboBox.font", body)
        UIManager.put("Spinner.font", body)
        UIManager.put("TextField.background", c.bg)
        UIManager.put("TextField.foreground", c.ink)
        UIManager.put("TextField.caretForeground", c.ink)
        UIManager.put("TextField.font", body)
        UIManager.put("FormattedTextField.font", body)
        UIManager.put("PasswordField.background", c.bg)
        UIManager.put("PasswordField.foreground", c.ink)
        UIManager.put("PasswordField.caretForeground", c.ink)
        UIManager.put("PasswordField.font", body)
        UIManager.put("TextArea.background", c.bg)
        UIManager.put("TextArea.foreground", c.ink)
        UIManager.put("TextArea.caretForeground", c.ink)
        UIManager.put("TextArea.font", body)
        UIManager.put("TextPane.background", c.bg)
        UIManager.put("TextPane.foreground", c.ink)
        UIManager.put("TextPane.font", body)
        UIManager.put("EditorPane.font", body)
        UIManager.put("List.background", c.bg)
        UIManager.put("List.foreground", c.ink)
        UIManager.put("List.selectionBackground", c.priC)
        UIManager.put("List.selectionForeground", c.onPriC)
        UIManager.put("List.font", body)
        UIManager.put("Table.background", c.bg)
        UIManager.put("Table.foreground", c.ink)
        UIManager.put("Table.gridColor", c.outv)
        UIManager.put("Table.font", body)
        UIManager.put("TableHeader.font", display)
        UIManager.put("Tree.background", c.bg)
        UIManager.put("Tree.foreground", c.ink)
        UIManager.put("Tree.font", body)
        UIManager.put("TabbedPane.background", c.surf2)
        UIManager.put("TabbedPane.foreground", c.ink)
        UIManager.put("TabbedPane.selected", c.surf)
        UIManager.put("TabbedPane.font", display)
        UIManager.put("ScrollPane.background", c.surf)
        UIManager.put("Viewport.background", c.surf)
        UIManager.put("OptionPane.background", c.surf)
        UIManager.put("OptionPane.foreground", c.ink)
        UIManager.put("OptionPane.messageForeground", c.ink)
        UIManager.put("OptionPane.messageFont", body)
        UIManager.put("OptionPane.buttonFont", display)
        UIManager.put("Menu.background", c.surf)
        UIManager.put("Menu.foreground", c.ink)
        UIManager.put("Menu.font", display)
        UIManager.put("MenuItem.background", c.surf)
        UIManager.put("MenuItem.foreground", c.ink)
        UIManager.put("MenuItem.font", body)
        UIManager.put("ToolTip.background", c.surf2)
        UIManager.put("ToolTip.foreground", c.ink)
        UIManager.put("ToolTip.font", body)
        UIManager.put("Separator.foreground", c.outv)
        UIManager.put("TitledBorder.titleColor", c.pri)
        UIManager.put("TitledBorder.font", display)
        return c
    }

    /** Recolour an already-open window tree in place (live switch) while preserving active text scale. */
    fun applyTo(root: Component) {
        val c = colors
        fun scaledThemeFont(comp: Component, family: String): Font {
            val basePt = PcUiFontScale.baseSizeOf(comp)
            val style = comp.font?.style ?: Font.PLAIN
            val targetPt = PcUiFontScale.scaledSize(basePt)
            return Font(family, style, 13).deriveFont(targetPt)
        }
        fun walk(comp: Component) {
            when (comp) {
                is JTabbedPane -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.displayFontFamily) }
                is JButton -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.displayFontFamily) }
                is JCheckBox -> { comp.background = c.surf; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JRadioButton -> { comp.background = c.surf; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JComboBox<*> -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JTextField, is JPasswordField, is JTextArea, is JTextPane -> {
                    comp.background = c.bg; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JList<*> -> {
                    comp.background = c.bg; comp.foreground = c.ink
                    comp.selectionBackground = c.priC; comp.selectionForeground = c.onPriC
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JTable -> {
                    comp.background = c.bg; comp.foreground = c.ink; comp.gridColor = c.outv
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JTree -> {
                    comp.background = c.bg; comp.foreground = c.ink
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JLabel -> {
                    val isSecondary = comp.getClientProperty(SECONDARY_TEXT_PROPERTY) == true
                    comp.foreground = if (isSecondary) cachedUiPalette.secondaryText else c.ink
                    if (comp.font != null) comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JPanel -> { comp.background = c.surf; comp.foreground = c.ink }
                else -> { runCatching { comp.background = c.surf; comp.foreground = c.ink } }
            }
            if (comp is Container) comp.components.forEach(::walk)
        }
        walk(root)
        if (root is Container) {
            root.revalidate()
            root.repaint()
        }
    }
}
