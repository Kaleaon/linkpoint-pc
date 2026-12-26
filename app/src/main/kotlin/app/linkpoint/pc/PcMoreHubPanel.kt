package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.Rectangle
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.Scrollable
import javax.swing.SwingConstants

/**
 * Pure routing & visibility helpers for [PcMoreHubPanel] so every
 * [PcMoreScreen] and desktop panel resolves consistently across tabbed
 * mode and docked mode, and unwired read-only O4 panels stay hidden
 * behind the developer/preview toggle by default.
 */
object PcMoreHubRouting {
    /** Read-only unwired O4 panels hidden until developer preview is toggled ON. */
    val DEV_PREVIEW_PANEL_IDS: Set<String> = setOf("outfits", "offline_grid", "grid_console")

    /** Canonical docked-panel id for each [PcMoreScreen] destination. */
    fun panelIdFor(screen: PcMoreScreen): String = when (screen) {
        PcMoreScreen.INVENTORY -> "inventory"
        PcMoreScreen.OUTFITS -> "outfits"
        PcMoreScreen.GROUPS -> "groups"
        PcMoreScreen.GRID_SEARCH -> "search"
        PcMoreScreen.GESTURES -> "gestures"
        PcMoreScreen.ASSET_UPLOAD -> "asset_upload"
        PcMoreScreen.CONTROLS -> "settings"
        PcMoreScreen.AREA_SEARCH -> "area_search"
        PcMoreScreen.OBJECTS -> "objects"
        PcMoreScreen.PARCEL -> "parcel"
        PcMoreScreen.SOUND -> "voice"
        PcMoreScreen.CONTACTS -> "friends"
        PcMoreScreen.BLOCKED -> "mute_list"
        PcMoreScreen.CALENDAR -> "calendar"
        PcMoreScreen.SETTINGS -> "settings"
        PcMoreScreen.DIAGNOSTICS -> "diagnostics"
        PcMoreScreen.DEVELOPER_SETTINGS -> "settings"
    }

    /** Canonical tabbed-mode tab title for a docked panel id, or null when hosted as a dialog/info view. */
    fun tabTitleFor(panelId: String): String? = when (panelId) {
        "world_3d" -> "3D view"
        "chat" -> "Local chat"
        "chat.im" -> "Messages"
        "friends" -> "Friends"
        "radar" -> "Nearby"
        "map" -> "Map"
        "offers" -> "Offers"
        "groups" -> "Groups"
        "transactions" -> "Transactions"
        "mute_list" -> "Mute"
        "inventory" -> "Inventory"
        "search" -> "Search"
        "profile" -> "Profile"
        "recent_people" -> "Recent People"
        "calendar" -> "Calendar"
        "area_search" -> "Area search"
        "blacklist" -> "Blacklist"
        "animation_override", "ao_client" -> "Animation Override"
        "body_shape" -> "Body Shape Studio"
        "animation_explorer" -> "Animation Explorer"
        "gestures" -> "Gestures"
        "quick_prefs" -> "Quick-Prefs"
        "poser" -> "Poser"
        "photo_tools" -> "Photo tools"
        "material_editor" -> "Material editor"
        "asset_upload" -> "Asset Upload"
        "settings" -> "Settings"
        "automation" -> "Automation"
        "text_mode" -> "Text mode"
        "camera" -> "Camera"
        "voice" -> "Voice"
        "chat_logs" -> "Chat Logs"
        else -> null
    }

    /** True when [panelId] is an unwired read-only preview panel. */
    fun isDeveloperPreviewPanel(panelId: String): Boolean = panelId in DEV_PREVIEW_PANEL_IDS
}

/** One secondary hub entry rendered inside [PcMoreHubPanel]. */
data class PcMoreHubEntry(
    val panelId: String,
    val title: String,
    val subtitle: String,
    val testTag: String,
    val section: PcMoreSection?,
    val isQuickTile: Boolean = false,
    val developerPreviewOnly: Boolean = false,
)

/**
 * Swing More hub panel backed by [PcMoreSection], [PcMoreScreen], and
 * [PcMoreScreens] (resolves gap G352-1).
 *
 * Mounted both as the `More` tab in tabbed mode and inside the
 * categorized `PANELS` launcher popover in docked mode. Every tile and
 * row is keyboard-focusable with accessible names via
 * [PcAccessibleControls] and carries its [PcMoreScreen.testTag] as its
 * Swing component `name`.
 */
class PcMoreHubPanel(
    accountLabel: String = "Resident",
    presenceStatus: PcPresenceStatus = PcPresenceStatus.ONLINE,
    layoutPack: PcLayoutPack = PcTheme.layout,
    themeColors: PcThemeColors = PcTheme.colors,
    initialShowDeveloperPreviewPanels: Boolean = false,
    private val availablePanelIds: Set<String>? = null,
    private val onNavigatePanel: (panelId: String) -> Unit,
    private val onCheckUpdates: (() -> Unit)? = null,
    private val onSendBugReport: (() -> Unit)? = null,
    private val onOpenDiagnostics: (() -> Unit)? = null,
    private val onDeveloperPreviewChanged: ((Boolean) -> Unit)? = null,
    private val onDismissAfterAction: (() -> Unit)? = null,
    initialUpdateStatusText: String = "",
) : JPanel(BorderLayout()) {

    private var currentAccountLabel: String = accountLabel
    private var currentPresenceStatus: PcPresenceStatus = presenceStatus
    private var currentLayout: PcLayoutPack = layoutPack
    private var currentColors: PcThemeColors = themeColors
    private var currentUpdateStatus: String = initialUpdateStatusText

    var showDeveloperPreviewPanels: Boolean = initialShowDeveloperPreviewPanels
        set(value) {
            if (field == value) return
            field = value
            rebuildContent()
        }

    private val contentHost = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }
    private val viewportHost = object : JPanel(BorderLayout()), Scrollable {
        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = 16
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
            (visibleRect.height - 24).coerceAtLeast(32)
        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }.apply {
        add(contentHost, BorderLayout.NORTH)
    }
    private val scrollPane = JScrollPane(
        viewportHost,
        JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
    ).apply {
        verticalScrollBar.unitIncrement = 16
        border = BorderFactory.createEmptyBorder()
    }

    private var updateStatusLabel: JLabel? = null
    private val renderedTags = mutableListOf<String>()
    private val renderedPanelIds = mutableListOf<String>()

    init {
        name = "more_hub"
        add(scrollPane, BorderLayout.CENTER)
        rebuildContent()
    }

    /** Test & inspection helper: the `name` / `testTag` values currently rendered in the hub. */
    fun visibleTestTags(): List<String> = renderedTags.toList()

    /** Test & inspection helper: the target panel ids currently rendered in the hub. */
    fun visiblePanelIds(): List<String> = renderedPanelIds.toList()

    /** Update the inline update-check status shown in `Viewer & System`. */
    fun setUpdateStatusText(text: String) {
        currentUpdateStatus = text
        updateStatusLabel?.text = text.ifBlank { "Check for a newer Linkpoint PC release" }
    }

    /** Refresh the profile card's presence indicator and account label. */
    fun updatePresence(status: PcPresenceStatus, accountLabel: String = currentAccountLabel) {
        currentPresenceStatus = status
        currentAccountLabel = accountLabel
        rebuildContent()
    }

    private fun isPanelAvailable(panelId: String): Boolean =
        availablePanelIds == null || panelId in availablePanelIds

    private fun quickTileEntries(): List<PcMoreHubEntry> {
        val tiles = mutableListOf<PcMoreHubEntry>()
        for (screen in PcMoreScreen.QUICK_TILES) {
            val id = PcMoreHubRouting.panelIdFor(screen)
            if (PcMoreHubRouting.isDeveloperPreviewPanel(id) && !showDeveloperPreviewPanels) {
                continue
            }
            if (!isPanelAvailable(id)) continue
            tiles += PcMoreHubEntry(
                panelId = id,
                title = PcMoreScreens.tileTitle(screen, currentLayout),
                subtitle = screen.subtitle,
                testTag = screen.testTag,
                section = null,
                isQuickTile = true,
                developerPreviewOnly = PcMoreHubRouting.isDeveloperPreviewPanel(id),
            )
        }
        // Keep the 2x2 quick-tile grid balanced at 4 tiles when Outfits is hidden behind preview.
        if (!showDeveloperPreviewPanels && tiles.size < 4 && isPanelAvailable("animation_override")) {
            tiles += PcMoreHubEntry(
                panelId = "animation_override",
                title = PcAppearancePicker.formatTitle("Animation AO", currentLayout),
                subtitle = "Unified AO engine & stand sets",
                testTag = "more_item_animation_override",
                section = null,
                isQuickTile = true,
            )
        }
        return tiles
    }

    private fun extraEntriesFor(section: PcMoreSection): List<PcMoreHubEntry> = when (section) {
        PcMoreSection.AVATAR_CREATION -> listOf(
            PcMoreHubEntry(
                "animation_override", "Animation Override", "Client-side & Firestorm AO engines",
                "more_item_animation_override_row", section,
            ),
            PcMoreHubEntry(
                "quick_prefs", "Quick-Prefs", "Presence, movement, camera & graphics",
                "more_item_quick_prefs", section,
            ),
            PcMoreHubEntry(
                "camera", "Camera presets", "Saved camera angles & LEAP readout",
                "more_item_camera", section,
            ),
            PcMoreHubEntry(
                "poser", "Poser", "Avatar joint posing & presets",
                "more_item_poser", section,
            ),
            PcMoreHubEntry(
                "photo_tools", "Photo tools", "Lighting, depth of field & framing",
                "more_item_photo_tools", section,
            ),
            PcMoreHubEntry(
                "material_editor", "Material editor", "Inspect & edit PBR/Blinn-Phong materials",
                "more_item_material_editor", section,
            ),
        )
        PcMoreSection.WORLD_SOCIAL -> listOf(
            PcMoreHubEntry(
                "teleport", "Teleport", "Jump to a region or teleport home",
                "more_item_teleport", section,
            ),
            PcMoreHubEntry(
                "map", "World map", "Region map & minimap view",
                "more_item_map", section,
            ),
            PcMoreHubEntry(
                "radar", "Nearby radar", "Residents around you in the region",
                "more_item_radar", section,
            ),
            PcMoreHubEntry(
                "recent_people", "Recent people", "Residents from local chat, IM & nearby radar",
                "more_item_recent_people", section,
            ),
            PcMoreHubEntry(
                "notices", "Group notices", "Recent notices across your groups",
                "more_item_notices", section,
            ),
            PcMoreHubEntry(
                "offers", "Offers & requests", "Pending inventory, teleport & friendship offers",
                "more_item_offers", section,
            ),
            PcMoreHubEntry(
                "transactions", "Transactions", "L$ balance & payment history",
                "more_item_transactions", section,
            ),
            PcMoreHubEntry(
                "blacklist", "Asset blacklist", "Permanently hidden objects, textures & sounds",
                "more_item_blacklist", section,
            ),
            PcMoreHubEntry(
                "chat_logs", "Chat logs", "Search & export local, IM and group transcripts",
                "more_item_chat_logs", section,
            ),
        )
        PcMoreSection.VIEWER_SYSTEM -> listOf(
            PcMoreHubEntry(
                "cache", "Disk cache", "Cache limits & per-bucket storage",
                "more_item_cache", section,
            ),
            PcMoreHubEntry(
                "automation", "Automation console", "Run /lua macro commands & scripts",
                "more_item_automation", section,
            ),
            PcMoreHubEntry(
                "text_mode", "Text mode tools", "Touch, grab, landmarks & gestures",
                "more_item_text_mode", section,
            ),
            PcMoreHubEntry(
                "offline_grid", "Offline Grid (preview)", "Read-only offline connection summary",
                "more_item_offline_grid", section, developerPreviewOnly = true,
            ),
            PcMoreHubEntry(
                "grid_console", "Grid Console (preview)", "Read-only capabilities & log tail",
                "more_item_grid_console", section, developerPreviewOnly = true,
            ),
        )
    }

    private fun sectionEntriesFor(section: PcMoreSection): List<PcMoreHubEntry> {
        val entries = mutableListOf<PcMoreHubEntry>()
        for (screen in PcMoreScreen.itemsFor(section)) {
            val id = PcMoreHubRouting.panelIdFor(screen)
            if (PcMoreHubRouting.isDeveloperPreviewPanel(id) && !showDeveloperPreviewPanels) continue
            if (!isPanelAvailable(id)) continue
            entries += PcMoreHubEntry(
                panelId = id,
                title = screen.label,
                subtitle = screen.subtitle,
                testTag = screen.testTag,
                section = section,
                developerPreviewOnly = PcMoreHubRouting.isDeveloperPreviewPanel(id),
            )
        }
        for (extra in extraEntriesFor(section)) {
            if (extra.developerPreviewOnly && !showDeveloperPreviewPanels) continue
            if (!isPanelAvailable(extra.panelId)) continue
            entries += extra
        }
        return entries
    }

    private fun rebuildContent() {
        contentHost.removeAll()
        renderedTags.clear()
        renderedPanelIds.clear()
        updateStatusLabel = null

        val pad = PcMoreScreens.HUB_PADDING_DP
        val spacing = PcMoreScreens.hubSpacingDp(currentLayout)
        contentHost.border = BorderFactory.createEmptyBorder(pad, pad, pad, pad)

        // 1. Profile card
        if (isPanelAvailable("profile")) {
            val residentTitle = PcMoreScreens.residentTitle(currentAccountLabel, currentLayout)
            val presenceText = PcMoreScreens.presenceLabel(currentPresenceStatus, currentLayout)
            val profileButton = buildNavButton(
                title = "$residentTitle  •  $presenceText",
                subtitle = PcMoreScreens.PROFILE_SUBTITLE,
                testTag = PcMoreScreens.PROFILE_TEST_TAG,
                minHeight = PcMoreScreens.PROFILE_AVATAR_SIZE_DP + 16,
            ) {
                onNavigatePanel("profile")
                onDismissAfterAction?.invoke()
            }
            profileButton.alignmentX = Component.LEFT_ALIGNMENT
            contentHost.add(profileButton)
            contentHost.add(Box.createVerticalStrut(spacing))
            renderedTags += PcMoreScreens.PROFILE_TEST_TAG
            renderedPanelIds += "profile"
        }

        // 2. Quick tiles (2-column grid)
        val quickTiles = quickTileEntries()
        if (quickTiles.isNotEmpty()) {
            val grid = JPanel(GridLayout(0, 2, PcMoreScreens.TILE_ROW_GAP_DP, PcMoreScreens.TILE_ROW_GAP_DP)).apply {
                name = PcMoreScreens.QUICK_TILES_TEST_TAG
                alignmentX = Component.LEFT_ALIGNMENT
            }
            for (tile in quickTiles) {
                val btn = buildNavButton(
                    title = tile.title,
                    subtitle = tile.subtitle,
                    testTag = tile.testTag,
                    minHeight = PcMoreScreens.TILE_MIN_HEIGHT_DP,
                ) {
                    onNavigatePanel(tile.panelId)
                    onDismissAfterAction?.invoke()
                }
                grid.add(btn)
                renderedTags += tile.testTag
                renderedPanelIds += tile.panelId
            }
            contentHost.add(grid)
            contentHost.add(Box.createVerticalStrut(spacing))
        }

        // 3. The 3 PcMoreSection groups
        for (section in PcMoreSection.entries) {
            val sectionHeader = buildSectionHeader(section)
            sectionHeader.alignmentX = Component.LEFT_ALIGNMENT
            contentHost.add(sectionHeader)
            contentHost.add(Box.createVerticalStrut(PcMoreScreens.SECTION_LIST_GAP_DP))

            val card = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(PcMoreScreens.sectionDividerColor(currentColors)),
                    BorderFactory.createEmptyBorder(4, 4, 4, 4),
                )
            }

            val entries = sectionEntriesFor(section)
            for (entry in entries) {
                val row = buildNavButton(
                    title = entry.title,
                    subtitle = entry.subtitle,
                    testTag = entry.testTag,
                    minHeight = PcMoreScreens.SECTION_ROW_MIN_HEIGHT_DP,
                ) {
                    if (entry.panelId == "diagnostics" && onOpenDiagnostics != null) {
                        onOpenDiagnostics.invoke()
                    } else {
                        onNavigatePanel(entry.panelId)
                    }
                    onDismissAfterAction?.invoke()
                }
                row.alignmentX = Component.LEFT_ALIGNMENT
                card.add(row)
                card.add(Box.createVerticalStrut(4))
                renderedTags += entry.testTag
                renderedPanelIds += entry.panelId
            }

            if (section == PcMoreSection.VIEWER_SYSTEM) {
                addViewerSystemUtilities(card)
            }

            contentHost.add(card)
            contentHost.add(Box.createVerticalStrut(spacing))
        }

        contentHost.revalidate()
        contentHost.repaint()
    }

    private fun buildSectionHeader(section: PcMoreSection): JComponent {
        val spec = PcMoreScreens.sectionTitle(section, currentColors, currentLayout)
        val prefix = if (spec.markerText != null) "${spec.markerText} " else ""
        return JLabel(prefix + spec.text).apply {
            name = "more_section_${section.name.lowercase()}"
            font = font.deriveFont(Font.BOLD, (font.size2D + 1f))
            foreground = spec.textColor
            accessibleContext.accessibleName = section.title
        }
    }

    private fun buildNavButton(
        title: String,
        subtitle: String,
        testTag: String,
        minHeight: Int,
        onClick: () -> Unit,
    ): JButton {
        val htmlText = if (subtitle.isBlank()) {
            "<html><b>${escapeHtml(title)}</b></html>"
        } else {
            "<html><b>${escapeHtml(title)}</b><br><span style='font-size:90%;'>${escapeHtml(subtitle)}</span></html>"
        }
        val btn = JButton(htmlText).apply {
            name = testTag
            horizontalAlignment = SwingConstants.LEFT
            isFocusable = true
            maximumSize = Dimension(Int.MAX_VALUE, maxOf(minHeight, 64))
            preferredSize = Dimension(160, maxOf(minHeight, PcAccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT_PX))
            addActionListener { onClick() }
        }
        val accessibleName = if (subtitle.isBlank()) title else "$title. $subtitle"
        PcAccessibleControls.styleControlRow(btn, accessibleName, subtitle.ifBlank { null })
        return btn
    }

    private fun addViewerSystemUtilities(card: JPanel) {
        if (onCheckUpdates != null || onSendBugReport != null || onOpenDiagnostics != null) {
            val utilRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                alignmentX = Component.LEFT_ALIGNMENT
            }
            if (onCheckUpdates != null) {
                val btn = JButton(PcStrings.desktop("Check for Updates")).apply {
                    name = "more_action_check_updates"
                    isFocusable = true
                    addActionListener {
                        onCheckUpdates.invoke()
                        onDismissAfterAction?.invoke()
                    }
                }
                PcAccessibleControls.styleControlRow(btn, "Check for Updates", "Check for a newer Linkpoint PC release")
                utilRow.add(btn)
                renderedTags += btn.name
            }
            if (onSendBugReport != null) {
                val btn = JButton(PcStrings.desktop("Send Bug Report")).apply {
                    name = "more_action_send_bug_report"
                    isFocusable = true
                    addActionListener {
                        onSendBugReport.invoke()
                        onDismissAfterAction?.invoke()
                    }
                }
                PcAccessibleControls.styleControlRow(btn, "Send Bug Report", "Capture logs and send a manual bug report")
                utilRow.add(btn)
                renderedTags += btn.name
            }
            if (onOpenDiagnostics != null) {
                val btn = JButton(PcStrings.desktop("Diagnostics")).apply {
                    name = "more_action_diagnostics"
                    isFocusable = true
                    addActionListener {
                        onOpenDiagnostics.invoke()
                        onDismissAfterAction?.invoke()
                    }
                }
                PcAccessibleControls.styleControlRow(btn, "Diagnostics", "Inspect connection health, cache and logs")
                utilRow.add(btn)
                renderedTags += btn.name
            }
            card.add(utilRow)

            if (onCheckUpdates != null) {
                val statusLbl = JLabel(currentUpdateStatus.ifBlank { "Updates: ready to check" }).apply {
                    name = "more_update_status"
                    alignmentX = Component.LEFT_ALIGNMENT
                    border = BorderFactory.createEmptyBorder(0, 8, 4, 8)
                }
                updateStatusLabel = statusLbl
                card.add(statusLbl)
            }
        }

        val devToggle: JCheckBox = PcAccessibleControls.accessibleCheckBox(
            title = "Show developer and preview panels",
            checked = showDeveloperPreviewPanels,
            summary = "Reveal read-only Outfits, Offline Grid, and Grid Console panels in navigation",
        ).apply {
            name = "more_toggle_developer_preview"
            alignmentX = Component.LEFT_ALIGNMENT
            addActionListener {
                val next = isSelected
                showDeveloperPreviewPanels = next
                onDeveloperPreviewChanged?.invoke(next)
            }
        }
        card.add(devToggle)
        renderedTags += devToggle.name
    }

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
