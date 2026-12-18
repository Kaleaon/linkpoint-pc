// O2 Swing adapter — translates LpLayoutState into components
// (desktop-overhaul-scope.md §4 item 2; spec:
// hidden_files/o2-session-window-migration-spec.md).
//
// The model package (app.linkpoint.pc.layout) stays Swing-free; this
// package is the Swing side of the boundary. The adapter never
// constructs panels: Main.kt builds every tab component exactly as
// today and hands the adapter a builders map (id -> () -> JComponent)
// plus display titles. The adapter only decides CONTAINERS: which
// component lives in which dock, which floats, which sits in the
// MORE · LEGACY strip — and it re-parents components between those
// containers as the model state changes (D-O2-3, D-O2-11).
//
// Headless rule: nothing in this file constructs a top-level window
// (JFrame/JDialog) except through the DialogHandle seam. The docked
// root is a JLayeredPane of lightweight components only, so the
// SelfTest vectors (runO2DockedWindowChecks) build it headless. Real
// floating dialogs are created by the production DialogHandle factory
// (a JDialog owned by the session frame); the tests inject a fake
// handle and verify the ownership/count/close-to-hidden behaviour
// through it (spec G-O2-8 fallback, recorded in the V-O2-7 vector).
//
// Density: the bridge runs at 100% scaling, so dp == px here (scale
// 1.0). If a HiDPI scale ever lands, this file gains one scale factor
// at the LpRect -> bounds conversion; the model stays density-agnostic.
package app.linkpoint.pc.layout.swing

import app.linkpoint.core.mode.ViewerMode
import app.linkpoint.pc.AppDataPaths
import app.linkpoint.pc.AppLog
import app.linkpoint.pc.AtomicFiles
import app.linkpoint.pc.PcAccentBarKind
import app.linkpoint.pc.PcDesignPackShells
import app.linkpoint.pc.PcLayoutPack
import app.linkpoint.pc.PcLayoutPacks
import app.linkpoint.pc.PcMoreHubPanel
import app.linkpoint.pc.PcMoreHubRouting
import app.linkpoint.pc.PcNavChrome
import app.linkpoint.pc.PcNavChromeGeometry
import app.linkpoint.pc.PcPalettes
import app.linkpoint.pc.PcStrings
import app.linkpoint.pc.PcTheme
import app.linkpoint.pc.PcThemeColors
import app.linkpoint.pc.PcTitleCase
import app.linkpoint.pc.layout.LpDockSlot
import app.linkpoint.pc.layout.LpLayoutModel
import app.linkpoint.pc.layout.LpLayoutState
import app.linkpoint.pc.layout.LpPackGeometry
import app.linkpoint.pc.layout.LpPanelCategory
import app.linkpoint.pc.layout.LpPanelDef
import app.linkpoint.pc.layout.LpRect
import app.linkpoint.pc.layout.LpViewport
import app.linkpoint.pc.viewerModeHiddenPanelIds
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.JTabbedPane

/** A floating panel's OS window, behind a seam so the adapter stays
 *  testable headless (no JDialog construction in the selftest). The
 *  production factory wraps a real owned JDialog; the tests inject a
 *  recording fake. Close-to-HIDDEN (D-O2-10) is the adapter's rule:
 *  closing hides the handle and moves the panel to HIDDEN in the
 *  model — it never disposes the component, so reopening re-shows
 *  the SAME handle at its saved rect. */
interface DialogHandle {
    val title: String
    var visible: Boolean
    fun setBoundsDp(x: Int, y: Int, width: Int, height: Int)
    fun setTitle(title: String)
    fun setOnUserClose(handler: () -> Unit)
    fun dispose()
}

/** Production [DialogHandle]: an owned, non-modal JDialog. */
class SwingDialogHandle(owner: Window?, title: String) : DialogHandle {
    private var onUserClose: (() -> Unit)? = null

    private val dialog = JDialog(owner as? Frame, title, false).apply {
        defaultCloseOperation = JDialog.DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                onUserClose?.invoke()
            }
        })
    }

    override val title: String get() = dialog.title
    override var visible: Boolean
        get() = dialog.isVisible
        set(value) {
            dialog.isVisible = value
            if (value) dialog.toFront()
        }

    override fun setBoundsDp(x: Int, y: Int, width: Int, height: Int) {
        dialog.setBounds(x, y, width, height)
    }

    override fun setTitle(title: String) {
        dialog.title = title
    }

    override fun setOnUserClose(handler: () -> Unit) {
        onUserClose = handler
    }

    override fun dispose() {
        dialog.dispose()
    }

    /** The wrapped dialog, for the live window to parent content into. */
    fun dialog(): JDialog = dialog
}

/** Physical slot where [PcChromeHost] positions the movable nav strip in [PcDockedSessionWindow]. */
enum class PcChromeSlot { TOP, LEFT, BOTTOM }

/**
 * Docked-window chrome host adapter (O5 §4.2): translates a pack's
 * [PcNavChrome] (from [PcDockedSessionWindow.chromePlacementFor]) into a
 * movable navigation strip placed in the TOP, LEFT, or BOTTOM slot with
 * pack header styling ([PcNavChromeGeometry.panelHeaderColors] /
 * [PcNavChromeGeometry.panelHeaderChrome]) and an optional Pip-Boy CRT
 * overlay ([PcDesignPackShells.overlayVisible]) that stays strictly over
 * chrome and never recolours the 3D OpenGL canvas.
 *
 * 100% lightweight Swing components so [PcDockedSessionWindow] remains
 * headless-testable in SelfTest.
 */
class PcChromeHost(
    private val onRaisePanel: (String) -> Unit = {},
) {
    /** The movable navigation strip component hosted inside [PcDockedSessionWindow.dockedRoot]. */
    val navStrip: JPanel = JPanel(BorderLayout(6, 0)).apply { isOpaque = true }

    private val headerRow = JPanel(BorderLayout(4, 4)).apply { isOpaque = false }
    private val titleLabel = JLabel()
    private val accentBar = JPanel()
    private val navButtonsRow = JPanel()
    private val navButtons = linkedMapOf<String, JButton>()
    private var crtColors: PcThemeColors = PcTheme.colors

    /** Non-interactive CRT scanline overlay painted over [navStrip] when Pip-Boy CRT is on. */
    val crtOverlay: JComponent = object : JPanel() {
        init {
            isOpaque = false
        }

        override fun contains(x: Int, y: Int): Boolean = false

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!crtOverlayVisible) return
            val g2 = g.create() as Graphics2D
            try {
                g2.color = PcDesignPackShells.crtGlowColor(crtColors)
                g2.fillRect(0, 0, width, height)
                g2.color = PcDesignPackShells.crtLineColor(crtColors)
                g2.stroke = BasicStroke(1f)
                var y = 2
                while (y < height) {
                    g2.drawLine(0, y, width, y)
                    y += 3
                }
            } finally {
                g2.dispose()
            }
        }
    }

    var currentSlot: PcChromeSlot = PcChromeSlot.BOTTOM
        private set

    var currentNavChrome: PcNavChrome = PcNavChrome.BOTTOM_DOCK
        private set

    var crtOverlayVisible: Boolean = false
        private set

    var headerForeground: Color = PcTheme.colors.ink
        private set

    var headerBackground: Color = PcTheme.colors.surf2
        private set

    init {
        navStrip.add(accentBar, BorderLayout.WEST)
        headerRow.add(titleLabel, BorderLayout.WEST)
        headerRow.add(navButtonsRow, BorderLayout.CENTER)
        navStrip.add(headerRow, BorderLayout.CENTER)
        navButtonsRow.isOpaque = false
        for ((id, label) in NAV_DESTINATIONS) {
            val btn = JButton(label).apply {
                isFocusable = false
                margin = java.awt.Insets(2, 6, 2, 6)
                addActionListener { onRaisePanel(id) }
            }
            navButtons[id] = btn
            navButtonsRow.add(btn)
        }
    }

    /** Maps a [PcNavChrome] placement to its physical [PcChromeSlot]. */
    fun slotFor(navChrome: PcNavChrome): PcChromeSlot = when (navChrome) {
        PcNavChrome.TOP_PIVOT,
        PcNavChrome.STARGATE_COMMAND,
        PcNavChrome.PIP_BOY,
        PcNavChrome.ORBITAL_HUD,
        -> PcChromeSlot.TOP

        PcNavChrome.LCARS_SPLIT_FRAME,
        PcNavChrome.LEFT_RAIL,
        PcNavChrome.SWISS_GRID,
        PcNavChrome.CYBERPUNK,
        -> PcChromeSlot.LEFT

        PcNavChrome.BOTTOM_DOCK,
        PcNavChrome.BOTTOM_TERMINAL,
        PcNavChrome.BOTTOM_EDITORIAL,
        PcNavChrome.COMPACT_DOCK,
        PcNavChrome.LIQUID_GLASS,
        PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.WINAMP_CLASSIC,
        PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.FRUTIGER_AERO,
        PcNavChrome.PSP_XMB,
        PcNavChrome.MAC_AQUA,
        PcNavChrome.BRUTALIST,
        PcNavChrome.SKEUOMORPH,
        -> PcChromeSlot.BOTTOM
    }

    /** Reposition and restyle [navStrip] and [crtOverlay] for [pack] within [viewport]. */
    fun update(
        pack: PcLayoutPack,
        navChrome: PcNavChrome,
        paletteKey: String,
        crtEffectsEnabled: Boolean,
        viewport: LpViewport,
        geometry: LpPackGeometry,
    ) {
        val slot = slotFor(navChrome)
        currentSlot = slot
        currentNavChrome = navChrome

        val colors = PcTheme.resolve(PcPalettes.byKey(paletteKey), pack)
        crtColors = colors
        val (hdrFg, hdrBg) = PcNavChromeGeometry.panelHeaderColors(navChrome, colors.pri, colors)
        val hdrChrome = PcNavChromeGeometry.panelHeaderChrome(navChrome)
        headerForeground = hdrFg
        headerBackground = hdrBg

        navStrip.background = hdrBg
        val dividerColor = if (hdrChrome.dividerAccentAlpha != null) {
            PcNavChromeGeometry.withAlpha(colors.pri, hdrChrome.dividerAccentAlpha)
        } else {
            colors.outv
        }
        val dividerPx = (hdrChrome.dividerThicknessPx?.toInt() ?: 1).coerceAtLeast(1)
        navStrip.border = when (slot) {
            PcChromeSlot.TOP -> BorderFactory.createMatteBorder(0, 0, dividerPx, 0, dividerColor)
            PcChromeSlot.LEFT -> BorderFactory.createMatteBorder(0, 0, 0, dividerPx, dividerColor)
            PcChromeSlot.BOTTOM -> BorderFactory.createMatteBorder(dividerPx, 0, 0, 0, dividerColor)
        }

        // Pack accent bar / leading badge
        val bar = hdrChrome.accentBar
        if (bar != null) {
            accentBar.isVisible = true
            accentBar.background = colors.pri
            val w = when (bar.kind) {
                PcAccentBarKind.TOP_FULL_WIDTH, PcAccentBarKind.TOP_STRIP -> 4
                else -> bar.widthPx.coerceIn(3, 14)
            }
            accentBar.preferredSize = Dimension(w, bar.heightPx.coerceAtLeast(6))
        } else {
            accentBar.isVisible = false
        }

        val formattedTitle = when (hdrChrome.titleCase) {
            PcTitleCase.UPPER -> pack.name.uppercase()
            PcTitleCase.LOWER -> pack.name.lowercase()
            PcTitleCase.AS_IS -> pack.name
        }
        titleLabel.text = if (navChrome == PcNavChrome.PIP_BOY) "[ $formattedTitle ]" else formattedTitle
        titleLabel.foreground = hdrFg
        titleLabel.font = titleLabel.font.deriveFont(if (hdrChrome.titleBold) Font.BOLD else Font.PLAIN, 11.5f)
        titleLabel.border = BorderFactory.createEmptyBorder(2, 6, 2, 6)

        // Orientation matches slot: vertical rail on LEFT, horizontal strip on TOP/BOTTOM.
        headerRow.removeAll()
        if (slot == PcChromeSlot.LEFT) {
            titleLabel.font = titleLabel.font.deriveFont(if (hdrChrome.titleBold) Font.BOLD else Font.PLAIN, 10f)
            titleLabel.border = BorderFactory.createEmptyBorder(6, 4, 4, 4)
            headerRow.add(titleLabel, BorderLayout.NORTH)
            headerRow.add(navButtonsRow, BorderLayout.CENTER)
            navButtonsRow.layout = BoxLayout(navButtonsRow, BoxLayout.Y_AXIS)
            navButtonsRow.border = BorderFactory.createEmptyBorder(2, 4, 4, 4)
        } else {
            headerRow.add(titleLabel, BorderLayout.WEST)
            headerRow.add(navButtonsRow, BorderLayout.CENTER)
            navButtonsRow.layout = FlowLayout(FlowLayout.LEFT, 4, 2)
            navButtonsRow.border = BorderFactory.createEmptyBorder(0, 0, 0, 0)
        }
        val (chipFg, chipBg) = PcNavChromeGeometry.hudChipColors(
            active = false,
            accent = colors.pri,
            navChrome = navChrome,
            colors = colors,
        )
        for ((_, btn) in navButtons) {
            btn.background = chipBg
            btn.foreground = chipFg
            btn.font = btn.font.deriveFont(
                if (PcNavChromeGeometry.hudChipLabelBold(false, navChrome)) Font.BOLD else Font.PLAIN,
                11f,
            )
            if (slot == PcChromeSlot.LEFT) {
                btn.alignmentX = java.awt.Component.LEFT_ALIGNMENT
                btn.maximumSize = Dimension(Int.MAX_VALUE, 28)
            } else {
                btn.maximumSize = null
            }
        }

        // Non-clipping bounds clamped inside viewport
        val vpW = viewport.width.coerceAtLeast(0)
        val vpH = viewport.height.coerceAtLeast(0)
        when (slot) {
            PcChromeSlot.TOP -> {
                val h = geometry.toolbarHeightDp.coerceIn(28, vpH.coerceAtLeast(28)).coerceAtMost(vpH)
                navStrip.setBounds(0, 0, vpW, h)
            }
            PcChromeSlot.LEFT -> {
                val w = geometry.dockRailWidthDp.coerceIn(104, 160).coerceAtMost(vpW)
                navStrip.setBounds(0, 0, w, vpH)
            }
            PcChromeSlot.BOTTOM -> {
                val h = geometry.dockBarHeightDp.coerceIn(28, vpH.coerceAtLeast(28)).coerceAtMost(vpH)
                navStrip.setBounds(0, (vpH - h).coerceAtLeast(0), vpW, h)
            }
        }

        crtOverlayVisible = PcDesignPackShells.overlayVisible(navChrome, crtEffectsEnabled)
        crtOverlay.isVisible = crtOverlayVisible
        crtOverlay.bounds = navStrip.bounds
        navStrip.revalidate()
        navStrip.doLayout()
        headerRow.doLayout()
        navButtonsRow.doLayout()
        navStrip.repaint()
    }

    companion object {
        private val NAV_DESTINATIONS: List<Pair<String, String>> = listOf(
            "chat" to "Chat",
            "friends" to "Friends",
            "radar" to "Radar",
            "map" to "Map",
            "inventory" to "Inventory",
            "settings" to "Settings",
        )
    }
}

/**
 * The O2 docked session window (spec §2/§4).
 *
 * Owns the docked root (the CENTER component that replaces the
 * JTabbedPane when the flag is on) and the floating dialogs. The
 * session frame, header, TPV disclosure, sound strip and status line
 * stay Main.kt's — the adapter never touches frame chrome (D-O2-7).
 *
 * @param owner the session frame (owner for floating dialogs; null in
 *  headless tests, where the dialog factory is never invoked).
 * @param initialState the model state to render first (loaded from the
 *  layout file by [loadLayoutState], or the pack default).
 * @param panelBuilders one lazy builder per panel id. Registry ids use
 *  the O1 ids ("chat", "friends", "radar", "map", "world_3d", …);
 *  "chat.im" is the IM-mode content of the Chat panel (the Messages
 *  tab); ids with no registry entry (bridge extras added after O1,
 *  e.g. "asset_upload") land in the legacy strip under their title.
 * @param titles display titles per builder id (the tab titles Main.kt
 *  already uses); the registry title is the fallback.
 * @param onStateChange called with the new state after every gesture
 *  (persist + re-render); Main.kt wires it to [saveLayoutState].
 * @param dialogFactory creates floating-dialog handles; the default is
 *  the real JDialog factory.
 * @param onRaiseGroups called when the Chat panel's GROUP mode asks
 *  for the Groups panel (the one list lives in the Groups panel —
 *  O4-groups D-O4-groups-2 — so GROUP mode carries a chip + a GROUPS
 *  raise button, not a second list).
 */
class PcDockedSessionWindow(
    private val owner: Window?,
    initialState: LpLayoutState,
    private val panelBuilders: Map<String, () -> JComponent>,
    private val titles: Map<String, String> = emptyMap(),
    private val onStateChange: (LpLayoutState) -> Unit = {},
    private val dialogFactory: (owner: Window?, title: String) -> DialogHandle =
        { w, t -> SwingDialogHandle(w, t) },
    private val onRaiseGroups: () -> Unit = {},
    private val moreHubFactory: ((onSelectPanel: (String) -> Unit, onClosePopover: () -> Unit) -> JComponent)? = null,
    initialShowDeveloperPreviewPanels: Boolean = false,
    initialViewerMode: ViewerMode = ViewerMode.Extended,
    private val onRequestExtendedMode: (() -> Unit)? = null,
) {
    var state: LpLayoutState = initialState
        private set

    /** Whether unwired read-only O4 panels (Outfits, Offline Grid, Grid Console) appear in default navigation. */
    var showDeveloperPreviewPanels: Boolean = initialShowDeveloperPreviewPanels

    /** Active viewer mode controlling which power-user panels are offered
     *  in the launcher and allowed to remain open. */
    var viewerMode: ViewerMode = initialViewerMode
        private set

    /** The docked root: the CENTER component for the session frame. */
    val dockedRoot: JLayeredPane = JLayeredPane()

    /** Built panel components, cached by id (builders run once, lazily,
     *  guarded — D-O2-9). */
    private val built: MutableMap<String, JComponent> = mutableMapOf()

    /** Live floating dialogs, one handle per floating panel id.
     *  A closed dialog stays in this map (hidden, undisposed) so
     *  reopening re-shows the SAME handle (D-O2-10); the map is
     *  cleared only by [disposeFloatingDialogs] at frame close. */
    private val floating: MutableMap<String, DialogHandle> = mutableMapOf()

    /** The live legacy strip (rebuilt on every [render]). */
    private var legacyStrip: JTabbedPane? = null

    /** The BASE component (the 3D view): kept across renders, never
     *  removed and re-added — re-parenting a heavyweight canvas would
     *  churn its peer (the M5.1 lesson, applied to the container). */
    private var baseComponent: JComponent? = null

    /** The minimap corner host (empty when the Map panel is open — the
     *  full map is visible in the RIGHT dock then, and the corner
     *  would duplicate it). */
    private val minimapCorner: JPanel = JPanel(BorderLayout())

    /** The Chat panel's mode cards (LOCAL / IM / GROUP). */
    private var chatCards: CardLayout? = null
    private var chatCardsPanel: JPanel? = null
    private var chatPanel: JPanel? = null
    private var chatImButton: JButton? = null
    private var chatGroupButton: JButton? = null
    private var chatImUnreadCount: Int = 0
    private var chatGroupUnreadCount: Int = 0

    /** Live display titles per panel id (seeded from [titles], updated for unread/offer badges). */
    private val dynamicTitles: MutableMap<String, String> = titles.toMutableMap()

    /** Optional lightweight toast stack overlay hosted in POPUP_LAYER across renders. */
    private var toastOverlay: JComponent? = null

    /** Movable nav-chrome host adapter (O5 §4.2). */
    val chromeHost: PcChromeHost = PcChromeHost(onRaisePanel = { id -> raisePanel(id) })

    /** Whether the Pip-Boy CRT scanline overlay is enabled for [chromeHost]. */
    private var crtEffectsEnabled: Boolean = true

    init {
        val hidden = viewerModeHiddenPanelIds(viewerMode)
        if (hidden.isNotEmpty()) {
            var s = state
            for (id in hidden) {
                if (s.panels[id]?.open == true) {
                    s = LpLayoutModel.closePanel(s, id)
                }
            }
            state = s
        }
        dockedRoot.layout = null
        render()
    }

    // ---- Panel construction (lazy + guarded, D-O2-9) ----

    private fun resolvePanelId(id: String): String =
        if (id == "ao_client" && !panelBuilders.containsKey("ao_client") && panelBuilders.containsKey("animation_override")) {
            "animation_override"
        } else {
            id
        }

    /** Build (once) or return the cached component for [id]; a
     *  throwing builder yields the honest placeholder in its slot and
     *  a log line, and the window still opens (the M5.1 lesson). */
    fun panelComponent(id: String): JComponent {
        val resolvedId = resolvePanelId(id)
        built[resolvedId]?.let { return it }
        val def = LpLayoutModel.def(resolvedId)
        val title = dynamicTitles[resolvedId] ?: def?.title ?: resolvedId
        val component = try {
            panelBuilders[resolvedId]?.invoke()
                ?: JLabel("The $title panel is not available in this build.")
        } catch (t: Throwable) {
            AppLog.error("docked layout: panel $resolvedId failed to build; showing a placeholder", t)
            JLabel(
                "<html>The $title panel could not start — see linkpoint-pc.log next to the app. " +
                    "Everything else works.</html>",
            )
        }
        built[resolvedId] = component
        return component
    }

    // ---- Rendering (D-O2-11: the model is the only source of truth) ----

    /** Rebuild the docked root's children from the current state.
     *  Components are re-parented, never rebuilt. The BASE component
     *  is kept across renders (see [baseComponent]) — everything else
     *  is removed and re-laid-out. */
    fun render() {
        val s = state
        val vp = s.viewport
        val geometry = LpLayoutModel.geometryFor(s.packKey)

        // BASE layer: the 3D view fills the root (D-O2-6 — the same
        // guarded construction Main.kt already uses; the fallback
        // JLabel is the BASE when the builder fails). Added once and
        // kept: never removed on re-render.
        val base = panelComponent("world_3d")
        baseComponent = base
        base.setBounds(0, 0, vp.width, vp.height)
        if (base.parent != dockedRoot) dockedRoot.add(base, JLayeredPane.DEFAULT_LAYER)
        // Remove every non-BASE child except a mounted toast overlay; the docks are rebuilt below.
        val overlay = toastOverlay
        dockedRoot.components.filter { it !== base && it !== overlay }.forEach { dockedRoot.remove(it) }

        if (!s.zen) {
            // Side docks: one vertical stack per side. The stack is a
            // plain JPanel with BoxLayout (G-O2-6 invoked at
            // implementation time): the model's panelRect math already
            // splits a stack's height equally among its open panels,
            // and a JSplitPane's user-draggable dividers would fight
            // that math — divider positions are not model state. If
            // Joe wants draggable dividers, the model gains divider
            // state first; the adapter follows the model, not the
            // other way round.
            renderSideDock(LpDockSlot.LEFT, vp)
            renderSideDock(LpDockSlot.RIGHT, vp)
            renderBottomDock()
            renderMinimapCorner(vp, geometry.minimapSizeDp, geometry.chatBarHeightDp)
            renderPanelsLauncher(vp)
            renderChromeHost(vp, geometry)
        }
        if (overlay != null) {
            overlay.setBounds(0, 0, vp.width, vp.height)
            if (overlay.parent != dockedRoot) {
                dockedRoot.add(overlay, JLayeredPane.POPUP_LAYER)
            } else {
                dockedRoot.setLayer(overlay, JLayeredPane.POPUP_LAYER)
                dockedRoot.moveToFront(overlay)
            }
        }
        dockedRoot.revalidate()
        dockedRoot.repaint()
    }

    private fun renderChromeHost(vp: LpViewport, geometry: LpPackGeometry) {
        val pack = PcLayoutPacks.byKey(state.packKey)
        val placement = chromePlacementFor(pack)
        chromeHost.update(
            pack = pack,
            navChrome = placement,
            paletteKey = state.paletteKey,
            crtEffectsEnabled = crtEffectsEnabled,
            viewport = vp,
            geometry = geometry,
        )
        dockedRoot.setLayer(chromeHost.navStrip, JLayeredPane.MODAL_LAYER)
        dockedRoot.add(chromeHost.navStrip)
        if (chromeHost.crtOverlayVisible) {
            dockedRoot.setLayer(chromeHost.crtOverlay, JLayeredPane.DRAG_LAYER)
            dockedRoot.add(chromeHost.crtOverlay)
        }
    }

    private fun renderSideDock(slot: LpDockSlot, vp: LpViewport) {
        val s = state
        val geometry = LpLayoutModel.geometryFor(s.packKey)
        val open = LpLayoutModel.ALL_PANEL_DEFS.filter { def ->
            val ps = s.panels[def.id]
            ps != null && ps.open && ps.slot == slot
        }.sortedBy { s.panels[it.id]?.stackIndex ?: 0 }
        // The legacy strip rides the RIGHT stack below Radar (spec §2);
        // it is not a registry panel, so it joins the stack here.
        val stack = JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
        }
        val stackH = (vp.height - geometry.toolbarHeightDp - geometry.chatBarHeightDp)
            .coerceAtLeast(0)
        var anyChild = false
        val strip = if (slot == LpDockSlot.RIGHT) buildLegacyStrip() else null
        // The strip has no model rect, so it takes a fixed 240-dp band
        // and the open RIGHT panels scale into what is left (an O2
        // adapter choice, recorded here: the model gains a strip rect
        // if Joe wants exact geometry — the panels stay visible and
        // nothing clips, at the cost of the model's equal-split heights
        // shrinking while the strip is present).
        val stripH = if (strip != null && strip.tabCount > 0) STRIP_HEIGHT_DP else 0
        val panelSpaceH = (stackH - stripH).coerceAtLeast(0)
        val totalModelH = open.sumOf { LpLayoutModel.panelRect(s, it)?.heightDp ?: 0 }
            .coerceAtLeast(1)
        for (def in open) {
            val rect = LpLayoutModel.panelRect(s, def) ?: continue
            val child = panelComponent(def.id)
            val h = if (slot == LpDockSlot.RIGHT && stripH > 0) {
                (rect.heightDp * panelSpaceH / totalModelH).coerceAtLeast(HEADER_STRIP_DP)
            } else {
                rect.heightDp
            }
            child.preferredSize = java.awt.Dimension(rect.widthDp, h)
            stack.add(child)
            anyChild = true
        }
        if (strip != null && strip.tabCount > 0) {
            strip.preferredSize = java.awt.Dimension(LpLayoutModel.dockWidth(s), stripH)
            stack.add(strip)
            legacyStrip = strip
            anyChild = true
        }
        if (!anyChild) return
        val width = LpLayoutModel.dockWidth(s)
        val x = if (slot == LpDockSlot.LEFT) 0 else vp.width - width
        val y = geometry.toolbarHeightDp
        stack.setBounds(x, y, width, stackH)
        dockedRoot.add(stack, JLayeredPane.PALETTE_LAYER)
    }

    private fun renderBottomDock() {
        val s = state
        val chatState = s.panels["chat"] ?: return
        if (!chatState.open) return
        val rect = LpLayoutModel.panelRect(s, LpLayoutModel.def("chat")!!) ?: return
        val panel = buildChatPanel()
        panel.setBounds(rect.xDp, rect.yDp, rect.widthDp, rect.heightDp)
        dockedRoot.add(panel, JLayeredPane.PALETTE_LAYER)
    }

    /** The Chat panel: LOCAL / IM / GROUP modes in one panel (spec
     *  §2). LOCAL is the local-chat tab content, IM is the Messages
     *  tab content, GROUP is a chip + a GROUPS raise button (the one
     *  groups list lives in the Groups panel). */
    fun buildChatPanel(): JPanel {
        chatPanel?.let { return it }
        val cards = CardLayout()
        val panel = JPanel(BorderLayout())
        val local = panelComponent("chat")
        val im = try {
            panelBuilders["chat.im"]?.invoke() ?: JLabel(PcStrings.desktop("Messages are not available in this build."))
        } catch (t: Throwable) {
            AppLog.error("docked layout: IM panel failed to build; showing a placeholder", t)
            JLabel(PcStrings.desktop("The Messages panel could not start — see linkpoint-pc.log next to the app."))
        }
        val group = JPanel(BorderLayout()).apply {
            add(JLabel(PcStrings.desktop("Group chat lives in the Groups panel — pick a group there.")), BorderLayout.CENTER)
            val raise = JButton(PcStrings.desktop("GROUPS"))
            raise.addActionListener { onRaiseGroups() }
            add(raise, BorderLayout.EAST)
        }
        val cardsPanel = JPanel(cards).apply {
            add(local, "LOCAL")
            add(im, "IM")
            add(group, "GROUP")
        }
        val switcher = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT)).apply {
            val localBtn = JButton(PcStrings.desktop("LOCAL"))
            localBtn.addActionListener { cards.show(cardsPanel, "LOCAL") }
            val imBtn = JButton(if (chatImUnreadCount > 0) "IM ($chatImUnreadCount)" else "IM")
            imBtn.addActionListener { cards.show(cardsPanel, "IM") }
            val groupBase = PcStrings.desktop("GROUP")
            val groupBtn = JButton(if (chatGroupUnreadCount > 0) "$groupBase ($chatGroupUnreadCount)" else groupBase)
            groupBtn.addActionListener { cards.show(cardsPanel, "GROUP") }
            chatImButton = imBtn
            chatGroupButton = groupBtn
            add(localBtn)
            add(imBtn)
            add(groupBtn)
        }
        panel.add(switcher, BorderLayout.NORTH)
        panel.add(cardsPanel, BorderLayout.CENTER)
        chatCards = cards
        chatCardsPanel = cardsPanel
        chatPanel = panel
        return panel
    }

    /** Show a Chat panel mode ("chat", "chat.im", or "chat.group") —
     *  used by Main.kt's Messages selection when the docked window is
     *  live (the tabbed path selects the Messages tab instead). Opens
     *  the Chat panel first when it is closed. */
    fun showChatMode(modeId: String) {
        openPanel("chat")
        val cards = chatCards ?: return
        val cardsPanel = chatCardsPanel ?: return
        cards.show(cardsPanel, when (modeId) {
            "chat.im" -> "IM"
            "chat.group" -> "GROUP"
            else -> "LOCAL"
        })
    }

    private fun renderMinimapCorner(vp: LpViewport, minimapSizeDp: Int, chatBarHeightDp: Int) {
        // The corner renders the Map panel's compact form — it IS the
        // map component, re-parented (spec §2: a view of the Map
        // panel, not a second Map). While the Map panel is open the
        // corner stays empty: the full map is visible in the dock.
        val mapState = state.panels["map"]
        if (mapState?.open == true) return
        if (!panelBuilders.containsKey("map")) return
        minimapCorner.removeAll()
        minimapCorner.add(panelComponent("map"), BorderLayout.CENTER)
        minimapCorner.setBounds(
            (vp.width - minimapSizeDp).coerceAtLeast(0),
            (vp.height - chatBarHeightDp - minimapSizeDp).coerceAtLeast(0),
            minimapSizeDp, minimapSizeDp,
        )
        dockedRoot.add(minimapCorner, JLayeredPane.POPUP_LAYER)
    }

    /** The migrated panel ids (O2 set + the O4 pass-2 set). One
     *  source for [buildLegacyStrip] and [panelLauncherEntries]. */
    private fun migratedPanelIds(): Set<String> = setOf(
        "world_3d", "chat", "chat.im", "friends", "radar", "map",
        "offers", "settings", "camera", "voice",
        "profile", "groups", "transactions", "search", "inventory",
        "mute_list", "area_search", "blacklist", "animation_override",
        "poser", "photo_tools", "material_editor", "automation",
        "text_mode",
        // Pass 3 (O4 new-code panels): every remaining registry panel
        // now has a builder, so the legacy strip is empty in docked
        // mode. asset_upload joins via its new registry entry;
        // quick_prefs and ao_client route cleanly without claiming the
        // 240-dp legacy strip.
        "notices", "teleport", "objects", "parcel", "outfits",
        "cache", "diagnostics", "offline_grid", "grid_console",
        "asset_upload", "chat_logs", "ao_client", "quick_prefs", "snapshot",
        "body_shape", "animation_explorer", "gestures",
    )

    /** Build the PANELS popup menu for the current state and viewer mode.
     *  In Simplified mode, appends a footer item that switches live to
     *  Extended mode so power-user tools are always one click away. */
    fun buildPanelsLauncherMenu(): javax.swing.JPopupMenu {
        val menu = javax.swing.JPopupMenu()
        val groups = panelLauncherGroups()
        for ((category, ids) in groups) {
            if (ids.isEmpty()) continue
            val subMenu = javax.swing.JMenu(category.displayName)
            for (id in ids) {
                val def = LpLayoutModel.def(id)
                val catalogTitle = LpLayoutModel.catalogEntry(id)?.title
                val title = dynamicTitles[id] ?: catalogTitle ?: def?.title ?: id
                val open = state.panels[id]?.open == true
                val item = javax.swing.JMenuItem(if (open) "Close $title" else title)
                item.addActionListener { togglePanelFromLauncher(id) }
                subMenu.add(item)
            }
            menu.add(subMenu)
        }
        if (viewerMode == ViewerMode.Simplified) {
            menu.addSeparator()
            val moreItem = javax.swing.JMenuItem(PcStrings.desktop("Switch to Extended mode (show all tools)"))
            moreItem.addActionListener {
                val callback = onRequestExtendedMode
                if (callback != null) callback()
                else setViewerMode(ViewerMode.Extended)
            }
            menu.add(moreItem)
        }
        return menu
    }

    /** The PANELS launcher button, rebuilt on every render. Opens the
     *  categorized [PcMoreHubPanel] popover (4 quick tiles + 3 sections)
     *  instead of a flat 33-item menu. */
    private fun renderPanelsLauncher(vp: LpViewport) {
        val button = JButton(PcStrings.desktop("PANELS ▾"))
        button.name = "docked_panels_launcher"
        button.toolTipText = PcStrings.desktop("Open or close panels")
        button.addActionListener {
            val menu = javax.swing.JPopupMenu()
            menu.name = "docked_panels_popover"
            val hub: JComponent = moreHubFactory?.invoke(
                { id -> raisePanel(id) },
                { menu.isVisible = false },
            ) ?: PcMoreHubPanel(
                initialShowDeveloperPreviewPanels = showDeveloperPreviewPanels,
                availablePanelIds = panelBuilders.keys - viewerModeHiddenPanelIds(viewerMode),
                onNavigatePanel = { id -> raisePanel(id) },
                onDeveloperPreviewChanged = { enabled -> showDeveloperPreviewPanels = enabled },
                onDismissAfterAction = { menu.isVisible = false },
            )
            hub.preferredSize = java.awt.Dimension(440, (vp.height - 80).coerceIn(320, 520))
            menu.add(hub)
            menu.show(button, 0, button.height)
        }
        button.setBounds(6, 6, 110, 26)
        dockedRoot.add(button, JLayeredPane.POPUP_LAYER)
    }

    fun buildLegacyStrip(): JTabbedPane {
        val strip = JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT)
        val state = this.state
        val migrated = migratedPanelIds()
        val hidden = viewerModeHiddenPanelIds(viewerMode)
        val legacyIds = LpLayoutModel.REGISTRY
            .filter { it.id !in migrated && it.id !in hidden }
            .map { it.id } +
            panelBuilders.keys.filter { id ->
                id !in migrated && id !in hidden && LpLayoutModel.def(id) == null
            }
        for (id in legacyIds) {
            if (id !in panelBuilders) continue
            val def = LpLayoutModel.def(id)
            // Extended-gated panels are HIDDEN, not absent (spec §3):
            // the strip still carries them; the gate hides them at
            // render time via the panel state, never by dropping the
            // tab. The gate itself lives in Main.kt (viewerMode), and
            // the builder is only invoked when the tab first shows.
            val title = titles[id] ?: def?.title ?: id
            strip.addTab(title, panelComponent(id))
        }
        strip.name = "MORE · LEGACY"
        return strip
    }

    // ---- Gestures (D-O2-11: every gesture is a model transition) ----

    private fun transition(next: LpLayoutState) {
        if (next == state) return
        state = next
        onStateChange(next)
        syncDialogVisibility()
        render()
    }

    /** Dialog visibility follows the model: a floating dialog is
     *  visible exactly when its panel is open, floating, and Zen is
     *  off. Docked/closed/hidden panels never show a dialog. */
    private fun syncDialogVisibility() {
        floating.forEach { (id, handle) ->
            val ps = state.panels[id]
            if (ps != null) {
                handle.visible = !state.zen && ps.open && ps.slot == LpDockSlot.FLOATING
            } else if (state.zen) {
                handle.visible = false
            }
        }
    }

    /**
     * The panels the PANELS launcher offers: every migrated panel
     * (the [buildLegacyStrip] set) that has a builder in this window
     * and is allowed by the active [viewerMode], in registry order,
     * bridge extras last. Unwired read-only O4 panels (`outfits`,
     * `offline_grid`, `grid_console`) are hidden unless
     * [showDeveloperPreviewPanels] is enabled.
     */
    fun panelLauncherEntries(): List<String> {
        val migrated = migratedPanelIds()
        val hidden = viewerModeHiddenPanelIds(viewerMode)
        val registryOrder = LpLayoutModel.ALL_PANEL_DEFS.map { it.id }.filter { it in migrated && it !in hidden }
        val extras = panelBuilders.keys.filter { it in migrated && it !in hidden && LpLayoutModel.def(it) == null }
        return (registryOrder + extras)
            .filter { it in panelBuilders }
            .filter { showDeveloperPreviewPanels || !PcMoreHubRouting.isDeveloperPreviewPanel(it) }
    }

    /**
     * The PANELS launcher entries grouped by [LpPanelCategory] in canonical
     * category order, respecting Simplified/Extended viewer-mode visibility.
     */
    fun panelLauncherGroups(): Map<LpPanelCategory, List<String>> {
        val entries = panelLauncherEntries().toSet()
        val isExtended = viewerMode == ViewerMode.Extended
        val out = LinkedHashMap<LpPanelCategory, MutableList<String>>()
        for (cat in LpPanelCategory.entries) {
            out[cat] = mutableListOf()
        }
        for (entry in LpLayoutModel.catalogForMode(isExtended)) {
            if (entry.id in entries) {
                out[entry.category]?.add(entry.id)
            }
        }
        val categorized = out.values.flatten().toSet()
        for (id in panelLauncherEntries()) {
            if (id !in categorized) {
                out[LpPanelCategory.SYSTEM]?.add(id)
            }
        }
        return out
    }

    /**
     * Switch the active [viewerMode] live without rebuilding the window
     * or re-parenting the `world_3d` BASE component. When switching to
     * Simplified mode, any open hidden panels are closed and their
     * floating dialogs are hidden (never disposed), so in-progress panel
     * state in [built] stays intact if the user switches back to Extended.
     */
    fun setViewerMode(mode: ViewerMode) {
        if (viewerMode == mode) return
        viewerMode = mode
        val hidden = viewerModeHiddenPanelIds(mode)
        var next = state
        if (hidden.isNotEmpty()) {
            for (id in hidden) {
                floating[id]?.let { it.visible = false }
                if (next.panels[id]?.open == true) {
                    next = LpLayoutModel.closePanel(next, id)
                }
            }
        }
        if (next != state) {
            transition(next)
        } else {
            syncDialogVisibility()
            render()
        }
    }

    /** Toggle a launcher panel: open panels close, closed panels raise. */
    fun togglePanelFromLauncher(id: String) {
        if (id == "chat.im") {
            showChatMode("chat.im")
            return
        }
        val resolvedId = resolvePanelId(id)
        val ps = state.panels[resolvedId]
        if (ps != null) {
            if (ps.open) closePanel(resolvedId) else raisePanel(resolvedId)
        } else {
            val handle = floating[resolvedId]
            if (handle?.visible == true) closeFloating(resolvedId) else raisePanel(resolvedId)
        }
    }

    /** Open a panel (restores its previous slot — O1 V-O1-3). */
    fun openPanel(id: String) = transition(LpLayoutModel.openPanel(state, resolvePanelId(id)))

    /** Close a panel (moves it to HIDDEN, keeps placement — O1 V-O1-3).
     *  A floating panel closes through its dialog (hide, keep the
     *  handle for reopening); a docked panel closes in the model. */
    fun closePanel(id: String) {
        val resolvedId = resolvePanelId(id)
        if (floating.containsKey(resolvedId)) closeFloating(resolvedId)
        else transition(LpLayoutModel.closePanel(state, resolvedId))
    }

    /** Float a panel at a rect (clamped to the viewport — O1 V-O1-13). */
    fun floatPanel(id: String, rect: LpRect) {
        transition(LpLayoutModel.floatPanel(state, id, rect))
        openFloating(id)
    }

    /** Dock a panel into a slot (float rect discarded — O1 V-O1-4).
     *  Docking disposes the floating dialog (the panel is leaving the
     *  floating world; closing-to-HIDDEN is for closes, not docks —
     *  the component itself is re-parented by [render]). */
    fun dockPanel(id: String, slot: LpDockSlot) {
        floating.remove(id)?.dispose()
        transition(LpLayoutModel.dockPanel(state, id, slot))
    }

    /** Zen toggle (O1 §6): Zen never mutates panels, so toggling
     *  twice round-trips to the identical state by construction. */
    fun toggleZen() = transition(LpLayoutModel.setZen(state, !state.zen))

    /** Live resize (modernization 2026-12-04, O7-a slice-2 half):
     *  the frame now opens maximised by default in docked mode, so
     *  the model's viewport must follow the docked root's real size
     *  instead of staying at the 880×560 load-time guess. A resize
     *  is a model transition like every other gesture (D-O2-11):
     *  panels keep their slots/sizes, float rects are re-clamped by
     *  the render path, and the new viewport persists through
     *  onStateChange. Non-positive sizes are ignored (a minimising
     *  frame reports 0×0 on some platforms — never a real viewport).
     *  Returns true when the viewport actually changed. */
    fun resizeViewport(widthDp: Int, heightDp: Int): Boolean {
        if (widthDp <= 0 || heightDp <= 0) return false
        if (state.viewport.width == widthDp && state.viewport.height == heightDp) return false
        transition(state.copy(viewport = LpViewport(widthDp, heightDp)))
        return true
    }

    /** O5 pack switch (spec §3.1 — the user-facing switcher; the
     *  model half lives here, the theme half lives in Main.kt, which
     *  calls this before PcTheme.apply so geometry lands before theme
     *  — D-O5-10). Steps: resolve (unknown -> polished, no throw);
     *  no-op when already on the pack; load the TARGET pack's stored
     *  state from the layout file (per-pack memory, D-O5-3) or its
     *  defaults on first use (D-O5-4); repair pass via [LpLayoutModel.applyPack];
     *  transition (persists via onStateChange, syncs floating-dialog
     *  visibility, re-renders). Zen and the palette are session-level,
     *  not per-pack, so the current values are carried into the loaded
     *  state (D-O5-7, D-O5-9) — a switch in Zen stays in Zen, and the
     *  stored palette never clobbers the live one. Returns the new
     *  state. AppConfig's layoutKey persist is Main.kt's step (the
     *  adapter never touches AppConfig). */
    fun switchPack(
        requestedKey: String,
        paletteKey: String = state.paletteKey,
        file: File = LAYOUT_FILE,
    ): LpLayoutState {
        val key = LpLayoutModel.resolvedPackKey(requestedKey)
        if (key == state.packKey) return state
        val loaded = loadLayoutState(key, state.viewport, file)
        // Step-4 repair pass (spec §3.1): applyPack is a no-op here by
        // construction — the forced loader already returns the
        // requested pack's state with clamped rects, and render() reads
        // live geometryFor() — but the call pins the sequence, so a
        // future geometry-record change that needs a repair pass has
        // its hook (C-O5-8 in the O5 spec).
        val next = LpLayoutModel.applyPack(
            loaded.copy(zen = state.zen, paletteKey = paletteKey), key,
        )
        transition(next)
        return state
    }

    /** The nav-chrome placement for a pack (spec §4.2): the adapter
     *  switches on the pack's [PcNavChrome] value, never the pack key,
     *  so a future pack lands in the table by construction. Consumed by
     *  [chromeHost] on every [render] and [switchPack]. */
    fun chromePlacementFor(pack: PcLayoutPack): PcNavChrome = pack.navChrome

    /** Physical chrome slot (TOP / LEFT / BOTTOM) resolved from [chromePlacementFor]. */
    fun chromeSlotFor(pack: PcLayoutPack): PcChromeSlot =
        chromeHost.slotFor(chromePlacementFor(pack))

    /** Toggle the Pip-Boy CRT scanline overlay on [chromeHost] and re-render. */
    fun setCrtEffectsEnabled(enabled: Boolean) {
        if (crtEffectsEnabled == enabled) return
        crtEffectsEnabled = enabled
        render()
    }

    fun isCrtEffectsEnabled(): Boolean = crtEffectsEnabled

    /** Apply Zen visibility to the live frame (spec §2): Zen ON hides
     *  every dock, floating dialog and the minimap corner; the frame
     *  header, status line and BASE stay. Zen OFF restores the exact
     *  pre-Zen state (the model was never mutated). This is the named
     *  entry Main.kt's Zen button calls after [toggleZen]; it is
     *  idempotent with the transition path (dialog visibility is
     *  synced on every transition too). */
    fun applyZenToFrame() {
        syncDialogVisibility()
        render()
    }

    // ---- Floating dialogs (D-O2-10) ----

    /** Open (or re-show) the floating dialog for [id] at the model's
     *  rect. Closing hides the handle and moves the panel to HIDDEN;
     *  reopening re-shows the SAME handle at its saved rect, with the
     *  component re-attached (it was re-parented into its dock while
     *  the dialog was hidden — D-O2-10). */
    fun openFloating(id: String): DialogHandle? {
        val resolvedId = resolvePanelId(id)
        val def = LpLayoutModel.def(resolvedId)
        val isExtraDrawer = def == null && resolvedId in panelBuilders && resolvedId in migratedPanelIds()
        if (def != null && !def.canFloat) return null
        if (def == null && !isExtraDrawer) return null
        val component = panelComponent(resolvedId)
        floating[resolvedId]?.let { handle ->
            if (handle is SwingDialogHandle) {
                handle.dialog().contentPane.removeAll()
                handle.dialog().contentPane.add(wrapFloatingContent(component), BorderLayout.CENTER)
            }
            handle.visible = true
            return handle
        }
        val rect = state.panels[resolvedId]?.floatRectDp
            ?: def?.let { d -> LpLayoutModel.panelRect(state, d)?.let { LpRect(it.xDp, it.yDp, it.widthDp, it.heightDp) } }
            ?: def?.let { d -> LpLayoutModel.defaultFloatingRectFor(d, LpLayoutModel.geometryFor(state.packKey), state.viewport) }
            ?: LpRect(100, 100, 480, 360)
        val title = dynamicTitles[resolvedId] ?: def?.title ?: resolvedId
        val handle = dialogFactory(owner, title)
        handle.setOnUserClose { closeFloating(id) }
        handle.setBoundsDp(rect.xDp, rect.yDp, rect.widthDp, rect.heightDp)
        if (handle is SwingDialogHandle) {
            handle.dialog().contentPane.add(wrapFloatingContent(component), BorderLayout.CENTER)
        }
        handle.visible = true
        floating[resolvedId] = handle
        return handle
    }

    private fun wrapFloatingContent(component: JComponent): JComponent =
        if (component is javax.swing.JScrollPane || component is app.linkpoint.pc.PcPreferencesPanel) component
        else javax.swing.JScrollPane(component).apply {
            border = javax.swing.BorderFactory.createEmptyBorder()
            verticalScrollBarPolicy = javax.swing.JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = javax.swing.JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
            verticalScrollBar.unitIncrement = 16
        }

    /** Close a floating dialog to HIDDEN (never disposes the panel —
     *  the handle stays in the map, hidden, for reopening). */
    fun closeFloating(id: String) {
        val resolvedId = resolvePanelId(id)
        floating[resolvedId]?.visible = false
        if (state.panels.containsKey(resolvedId)) {
            transition(LpLayoutModel.closePanel(state, resolvedId))
        }
    }

    /** Dispose every floating dialog with the frame (D-O2-8/D-O2-10). */
    fun disposeFloatingDialogs() {
        floating.values.forEach { it.dispose() }
        floating.clear()
    }

    /** Raise a panel: floating panels show their dialog, docked
     *  panels are already visible, legacy-strip panels are selected
     *  in the strip by Main.kt through [legacyStripTabIndex]. */
    fun raisePanel(id: String) {
        val resolvedId = resolvePanelId(id)
        if (id in viewerModeHiddenPanelIds(viewerMode) || resolvedId in viewerModeHiddenPanelIds(viewerMode)) return
        if (resolvedId == "chat.im") {
            showChatMode("chat.im")
            return
        }
        val panelState = state.panels[resolvedId]
        if (panelState == null) {
            if (resolvedId in panelBuilders && resolvedId in migratedPanelIds()) {
                openFloating(resolvedId)
            }
            return
        }
        if (!panelState.open) openPanel(resolvedId)
        // Re-read the state: openPanel() replaced it, so the captured
        // panelState still reads HIDDEN for a freshly opened floating
        // panel — without this, the first raise of a closed floating
        // panel opens it in the model but shows no dialog (V-O2-12).
        if (state.panels[resolvedId]?.slot == LpDockSlot.FLOATING) openFloating(resolvedId)
    }

    /** The legacy strip's tab index for [id], or -1 when the panel is
     *  not in the strip (Main.kt selects it there). Uses the live
     *  strip built by the last [render]. */
    fun legacyStripTabIndex(id: String): Int {
        val strip = legacyStrip ?: buildLegacyStrip()
        val wanted = titles[id] ?: LpLayoutModel.def(id)?.title ?: id
        for (i in 0 until strip.tabCount) {
            if (strip.getTitleAt(i) == wanted) return i
        }
        return -1
    }

    /** How many floating dialogs are live (test seam: exactly one
     *  handle per floating panel). */
    fun floatingCount(): Int = floating.size

    /** The live floating handle for [id], if any. */
    fun floatingHandle(id: String): DialogHandle? = floating[id]

    /** Update the display title for [id] across the PANELS launcher and any live floating dialog. */
    fun setPanelTitle(id: String, newTitle: String) {
        dynamicTitles[id] = newTitle
        floating[id]?.setTitle(newTitle)
    }

    /** Current display title for [id] (including any live badge count). */
    fun panelTitle(id: String): String =
        dynamicTitles[id] ?: LpLayoutModel.catalogEntry(id)?.title ?: LpLayoutModel.def(id)?.title ?: id

    /** Update unread badge labels on the docked Chat panel's `IM` and `GROUP` switcher buttons. */
    fun setChatModeBadges(imUnread: Int, groupUnread: Int) {
        chatImUnreadCount = imUnread.coerceAtLeast(0)
        chatGroupUnreadCount = groupUnread.coerceAtLeast(0)
        chatImButton?.text = if (chatImUnreadCount > 0) "IM ($chatImUnreadCount)" else "IM"
        val groupBase = PcStrings.desktop("GROUP")
        chatGroupButton?.text = if (chatGroupUnreadCount > 0) "$groupBase ($chatGroupUnreadCount)" else groupBase
    }

    /** Current `IM` switcher button text (test seam). */
    fun chatImButtonText(): String? = chatImButton?.text

    /** Current `GROUP` switcher button text (test seam). */
    fun chatGroupButtonText(): String? = chatGroupButton?.text

    /**
     * Mount (or remove when null) a lightweight toast overlay in [JLayeredPane.POPUP_LAYER]
     * of [dockedRoot]. Preserved across [render] without re-parenting `world_3d`.
     */
    fun setToastOverlay(overlay: JComponent?) {
        val prev = toastOverlay
        if (prev != null && prev !== overlay && prev.parent == dockedRoot) {
            dockedRoot.remove(prev)
        }
        toastOverlay = overlay
        if (overlay != null) {
            val vp = state.viewport
            overlay.setBounds(0, 0, vp.width, vp.height)
            if (overlay.parent != dockedRoot) {
                dockedRoot.add(overlay, JLayeredPane.POPUP_LAYER)
            } else {
                dockedRoot.setLayer(overlay, JLayeredPane.POPUP_LAYER)
                dockedRoot.moveToFront(overlay)
            }
        }
        dockedRoot.revalidate()
        dockedRoot.repaint()
    }

    companion object {
        /** The header-strip height the model reserves (48 dp, O1). */
        const val HEADER_STRIP_DP: Int = LpLayoutModel.HEADER_STRIP_DP

        /** The legacy strip's fixed band in the RIGHT stack (an O2
         *  adapter choice — the model holds no strip rect; see
         *  [renderSideDock]). */
        const val STRIP_HEIGHT_DP: Int = 240

        /** Default floating dialog dimensions for the categorized Settings panel (matches LpLayoutModel). */
        const val SETTINGS_FLOAT_DEFAULT_WIDTH_DP: Int = 720
        const val SETTINGS_FLOAT_DEFAULT_HEIGHT_DP: Int = 540

        /** The layout state's file, next to the app (the bridge's
         *  store; O-5 stays open — the schema is store-agnostic). Kept
         *  separate from linkpoint-pc.properties on purpose:
         *  AppConfig.save() writes only its known keys and would drop
         *  the layout keys on every save. */
        val LAYOUT_FILE: File
            get() = AppDataPaths.file("linkpoint-layout.properties")

        /** Load the persisted layout state FOR THE NAMED PACK, or
         *  that pack's defaults when no file (or a corrupt one) exists
         *  — fail-open, O1 D-O1-9. O5: this loads the named pack's
         *  namespaced keys (see [LpLayoutModel.fromPropertiesForPack]);
         *  the pre-O5 form read the file's top-level packKey instead,
         *  so a switch into lcars loaded polished's stored panels. */
        fun loadLayoutState(
            packKey: String,
            viewport: LpViewport,
            file: File = LAYOUT_FILE,
        ): LpLayoutState {
            if (!file.isFile) return LpLayoutModel.defaultState(packKey, viewport)
            val props = Properties()
            return try {
                file.inputStream().use { props.load(it) }
                val map = props.entries.associate { (k, v) -> k.toString() to v.toString() }
                // O7 D-O7-8: the file records the viewport it was saved
                // at — load against it, so a wide-monitor layout is
                // never crushed by the 880x560 placeholder. The live
                // resize feed (D-O7-6) corrects to the real frame size
                // once the window is built. Files written before O7
                // carry no saved viewport and load exactly as today
                // (fail-open: absent or non-positive keys fall back to
                // the live viewport).
                val savedW = map["layout.viewportWidthDp"]?.toIntOrNull()
                val savedH = map["layout.viewportHeightDp"]?.toIntOrNull()
                val loadViewport = if (savedW != null && savedH != null && savedW > 0 && savedH > 0) {
                    LpViewport(savedW, savedH)
                } else {
                    viewport
                }
                LpLayoutModel.fromPropertiesForPack(map, packKey, loadViewport)
            } catch (_: Exception) {
                LpLayoutModel.defaultState(packKey, viewport)
            }
        }

        /** Persist the layout state (per-pack namespaced keys, O1 §7).
         *  O5: MERGE, never overwrite — the file holds one namespaced
         *  state per pack, and a plain overwrite would destroy every
         *  other pack's stored state on the first switch (D-O5-3 needs
         *  per-pack memory). This pack's stale keys are dropped first
         *  (a panel that stopped floating leaves floatXdp behind
         *  otherwise); every other pack's keys survive untouched. The
         *  top-level layout.packKey/paletteKey/zen are the last-saved
         *  session values, as before. */
        fun saveLayoutState(state: LpLayoutState, file: File = LAYOUT_FILE): Boolean {
            val props = Properties()
            if (file.isFile) {
                runCatching { file.inputStream().use { props.load(it) } }
            }
            val prefix = "layout.pack.${state.packKey}."
            props.keys.map { it.toString() }.filter { it.startsWith(prefix) }
                .forEach { props.remove(it) }
            LpLayoutModel.toProperties(state).forEach { (k, v) -> props.setProperty(k, v) }
            // O7 D-O7-9: atomic replace (temp file + ATOMIC_MOVE, plain
            // replace fallback) so a crash mid-write can never truncate
            // the only copy of all six packs' state; AtomicFiles also
            // removes the temp file on the failure path. On failure log
            // via AppLog and return false (today the return value is
            // ignored in silence). The merge-save semantics (O5/C-O5-7)
            // are unchanged.
            val ok = AtomicFiles.write(file) { out ->
                props.store(out, "Linkpoint PC docked-layout state — O1 §7 schema")
            }
            if (!ok) AppLog.info("layout save failed: ${file.absolutePath}")
            return ok
        }
    }
}

/**
 * Debounced single-thread background writer for docked layout state.
 *
 * Keeps live layout rendering immediate on the Swing EDT while coalescing
 * rapid gestures (such as window resize bursts) into a single disk write on
 * a dedicated daemon thread after [debounceMs] of quiet. Call [flush] before
 * reading persisted pack state (e.g. [PcDockedSessionWindow.switchPack]) and
 * [flushAndShutdown] during session teardown (window close / logout) so no
 * pending layout change is lost.
 */
class PcDockedLayoutSaver(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val save: (LpLayoutState) -> Boolean = { PcDockedSessionWindow.saveLayoutState(it) },
) {
    private val writer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "pc-docked-layout-saver").apply { isDaemon = true }
    }
    private val pending = AtomicReference<LpLayoutState?>(null)
    private val lock = Any()
    private var scheduledTask: ScheduledFuture<*>? = null
    private var closed = false

    /** Store [state] as the latest pending layout and reset the debounce timer. */
    fun schedule(state: LpLayoutState) {
        synchronized(lock) {
            if (closed) return
            pending.set(state)
            scheduledTask?.cancel(false)
            scheduledTask = try {
                writer.schedule(
                    { persistPending() },
                    debounceMs.coerceAtLeast(0L),
                    TimeUnit.MILLISECONDS,
                )
            } catch (_: RejectedExecutionException) {
                null
            }
        }
    }

    /** Cancel any pending timer, drain active writes, and synchronously persist remaining state. */
    fun flush() {
        val drainFuture: Future<*>? = synchronized(lock) {
            if (closed) return
            scheduledTask?.cancel(false)
            scheduledTask = null
            try {
                writer.submit { persistPending() }
            } catch (_: RejectedExecutionException) {
                null
            }
        }
        if (drainFuture != null) {
            try {
                drainFuture.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                persistPending()
            } catch (_: Exception) {
                // persistPending handles and logs save failures.
            }
        } else {
            persistPending()
        }
    }

    /** Flush any pending/active writes and shut down the background writer thread. */
    fun flushAndShutdown() {
        val drainFuture: Future<*>? = synchronized(lock) {
            if (closed) return
            closed = true
            scheduledTask?.cancel(false)
            scheduledTask = null
            try {
                writer.submit { persistPending() }
            } catch (_: RejectedExecutionException) {
                null
            }
        }
        if (drainFuture != null) {
            try {
                drainFuture.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                // persistPending handles and logs save failures.
            }
        }
        writer.shutdown()
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        persistPending()
    }

    private fun persistPending() {
        val state = pending.getAndSet(null) ?: return
        try {
            save(state)
        } catch (t: Throwable) {
            AppLog.info("layout save failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 250L
    }
}
