package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.BakedTexture
import app.linkpoint.core.scene.VisualParam
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics2D
import java.awt.Image
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.table.AbstractTableModel

/**
 * Tabbed desktop Outfits, Appearance Studio, and Bakes on Mesh (BoM) panel
 * replacing the read-only [PcInfoPanel] for `outfitsPanel` (3020):
 * 1. `Outfits & Lookbook`: thumbnail cards with local viewport snapshot cache,
 *    pin & search filters, Wear / Add, inline saved-outfit contents table
 *    with Wear / Add / Take Off / Detach, batched link removal, and right-click
 *    Remove from outfit & Find Original.
 * 2. `Appearance Studio`: wearable-load-gated sliders over [VisualParams.TRANSMITTED]
 *    + hover height, category & search filters, and unsaved-draft confirmation
 *    before tab switches or resets.
 * 3. `BoM Layers`: 11-channel diagnostics over [BakedTexture.entries],
 *    Move Up / Move Down / Remove layer actions, and a filterable wardrobe picker.
 */
class PcOutfitsPanel(
    private val outfitsSession: PcOutfitsSession,
    private val appearanceSession: PcAppearanceSession,
    private val bomSession: PcBomSession,
    private val thumbnailCache: PcOutfitThumbnailCache = PcOutfitThumbnailCache(),
    private val viewportSnapshotProvider: () -> BufferedImage? = { null },
    private val onFindOriginal: (InventoryItem) -> Unit = {},
    private val onStatus: (String) -> Unit = {},
    private val selfComplexitySummaryProvider: () -> String? = { null },
    private val onOpenAvatarHealth: () -> Unit = {},
    private val aisSession: PcInventoryAisSession? = null,
    private val uploadSession: PcAssetUploadSession = UnavailablePcAssetUploadSession,
    private val textureFetcher: TextureFetcher? = null,
) : JPanel(BorderLayout()) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tabs = JTabbedPane()
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel("Outfits ready.")
    val selfComplexityBadgeLabel = JLabel(PcStrings.desktop("Self Complexity: ARC 0"))
    val avatarHealthShortcutButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop("Avatar Health…"),
        accessibleDescription = PcStrings.desktop("Open Avatar Health panel to inspect attachment complexity and recover avatar"),
    ) {
        onOpenAvatarHealth()
    }

    // ---- Tab 1: Outfits & Lookbook ----
    private var pinnedIds: Set<Uuid> = PcPinnedOutfitsStore.load()
    private val lookbookSearchField = JTextField(18)
    private val pinnedOnlyCheck = JCheckBox(PcStrings.desktop("Pinned only"), false)
    private val cardModel = DefaultListModel<PcOutfitCard>()
    private val cardList = JList(cardModel)
    private val wearOutfitButton = JButton(PcStrings.desktop("Wear Outfit"))
    private val addOutfitButton = JButton(PcStrings.desktop("Add Outfit"))
    private val pinOutfitButton = JButton(PcStrings.desktop("Pin / Unpin"))
    private val captureThumbButton = JButton(PcStrings.desktop("Capture Thumbnail"))
    private val changeThumbButton = JButton(PcStrings.desktop("Change Thumbnail…"))
    private val linkManagerButton = JButton(PcStrings.desktop("Link Manager…"))
    private val refreshLookbookButton = JButton(PcStrings.desktop("Refresh"))
    private val pendingThumbnailIds = LinkedHashSet<Uuid>()
    private val thumbnailPollTimer = Timer(250) { pollPendingThumbnails() }

    private val contentsTableModel = OutfitContentsTableModel()
    private val contentsTable = JTable(contentsTableModel)
    private val itemWearButton = JButton(PcStrings.desktop("Wear"))
    private val itemAddButton = JButton(PcStrings.desktop("Add"))
    private val itemTakeOffButton = JButton(PcStrings.desktop("Take Off"))
    private val itemDetachButton = JButton(PcStrings.desktop("Detach"))
    private val batchRemoveButton = JButton(PcStrings.desktop("Remove Selected Links"))

    // ---- Tab 2: Appearance Studio ----
    private val appearanceState = PcAppearanceStudioState(
        initialWeights = appearanceSession.visualParamWeights,
        initialHoverHeight = appearanceSession.hoverHeight,
        wearablesLoaded = appearanceSession.wearablesLoaded,
    )
    private val appearanceGateBanner = JLabel()
    private val appearanceCategoryCombo = JComboBox(PcAppearanceStudioState.availableCategories().toTypedArray())
    private val appearanceSearchField = JTextField(18)
    private val slidersContainer = JPanel()
    private val hoverSlider = JSlider(-200, 200, (appearanceState.draftHoverHeight * 100f).toInt())
    private val hoverValueLabel = JLabel(PcStrings.desktop("0.00 m"))
    private val saveAppearanceButton = JButton(PcStrings.desktop("Save Appearance"))
    private val resetAppearanceButton = JButton(PcStrings.desktop("Reset Draft"))

    // ---- Tab 3: BoM Layers ----
    private val bomChannelModel = DefaultListModel<PcBomChannelDiagnostic>()
    private val bomChannelList = JList(bomChannelModel)
    private val bomLayerModel = DefaultListModel<PcBomLayerEntry>()
    private val bomLayerList = JList(bomLayerModel)
    private val bomMoveUpButton = JButton(PcStrings.desktop("Move Up"))
    private val bomMoveDownButton = JButton(PcStrings.desktop("Move Down"))
    private val bomRemoveButton = JButton(PcStrings.desktop("Remove Layer"))
    private val bomAddWardrobeButton = JButton(PcStrings.desktop("Add from Wardrobe…"))
    private val bomDiagLabel = JLabel(PcStrings.desktop("Select a BoM channel to inspect its layer stack."))

    private var lastTabIndex = 0
    private var revertingTab = false

    init {
        tabs.addTab(PcStrings.desktop("Outfits & Lookbook"), buildLookbookTab())
        tabs.addTab(PcStrings.desktop("Appearance Studio"), buildAppearanceTab())
        tabs.addTab(PcStrings.desktop("BoM Layers"), buildBomTab())

        tabs.addChangeListener {
            if (revertingTab) return@addChangeListener
            val nextIdx = tabs.selectedIndex
            if (lastTabIndex == 1 && nextIdx != 1 && appearanceState.hasUnsavedChanges) {
                val choice = JOptionPane.showConfirmDialog(
                    this,
                    "You have unsaved Appearance Studio edits. Discard changes and switch tabs?",
                    "Unsaved Appearance Changes",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (choice != JOptionPane.YES_OPTION) {
                    revertingTab = true
                    tabs.selectedIndex = 1
                    revertingTab = false
                    return@addChangeListener
                }
                appearanceState.resetDraft()
                rebuildAppearanceSliders()
            }
            lastTabIndex = nextIdx
        }

        val healthShortcutBar = JPanel(BorderLayout(8, 2)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY),
                BorderFactory.createEmptyBorder(4, 8, 4, 8),
            )
            add(selfComplexityBadgeLabel, BorderLayout.CENTER)
            add(avatarHealthShortcutButton, BorderLayout.EAST)
        }
        add(healthShortcutBar, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)
        refreshAll()
    }

    /** Update the compact self-complexity badge in the Outfits header strip. */
    fun refreshSelfComplexitySummary() {
        val summary = selfComplexitySummaryProvider()
        selfComplexityBadgeLabel.text = if (!summary.isNullOrBlank()) {
            PcStrings.desktopFmt("Self Complexity: {0}", summary)
        } else {
            PcStrings.desktop("Self Complexity: unavailable")
        }
    }

    /** Public refresh hook called when inventory/wearables update or panel opens. */
    fun refreshAll() {
        refreshSelfComplexitySummary()
        refreshLookbook()
        appearanceState.syncFromSession(
            weights = appearanceSession.visualParamWeights,
            hoverHeight = appearanceSession.hoverHeight,
            loaded = appearanceSession.wearablesLoaded,
        )
        rebuildAppearanceSliders()
        refreshBomChannels()
    }

    /** Expose selected tab for selftest and screenshot verification. */
    fun selectTab(index: Int) {
        if (index in 0 until tabs.tabCount) {
            tabs.selectedIndex = index
        }
    }

    fun isAppearanceSlidersEnabled(): Boolean = appearanceState.slidersEnabled

    fun stop() {
        thumbnailPollTimer.stop()
        panelScope.cancel()
    }

    // -----------------------------------------------------------------------
    // Tab 1: Outfits & Lookbook
    // -----------------------------------------------------------------------

    private fun buildLookbookTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        topBar.add(JLabel(PcStrings.desktop("Search:")))
        topBar.add(lookbookSearchField)
        topBar.add(pinnedOnlyCheck)
        topBar.add(refreshLookbookButton)
        root.add(topBar, BorderLayout.NORTH)

        cardList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        cardList.layoutOrientation = JList.HORIZONTAL_WRAP
        cardList.visibleRowCount = -1
        cardList.fixedCellWidth = 172
        cardList.fixedCellHeight = 112
        cardList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val label = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus) as JLabel
                val card = value as? PcOutfitCard ?: return label
                val pinPrefix = if (card.pinned) "★ " else ""
                val countText = if (card.loaded) "${card.itemCount} items" else "not loaded"
                label.text = "$pinPrefix${card.folder.name} ($countText)"
                label.icon = ImageIcon(thumbnailForCard(card))
                label.horizontalTextPosition = JLabel.CENTER
                label.verticalTextPosition = JLabel.BOTTOM
                label.horizontalAlignment = JLabel.CENTER
                label.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
                return label
            }
        }

        val leftActions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        leftActions.add(wearOutfitButton)
        leftActions.add(addOutfitButton)
        leftActions.add(pinOutfitButton)
        leftActions.add(captureThumbButton)
        leftActions.add(changeThumbButton)
        leftActions.add(linkManagerButton)
        val leftPane = JPanel(BorderLayout(4, 4))
        leftPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Saved Outfits"))
        leftPane.add(JScrollPane(cardList), BorderLayout.CENTER)
        leftPane.add(leftActions, BorderLayout.SOUTH)

        contentsTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        val rightActions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightActions.add(itemWearButton)
        rightActions.add(itemAddButton)
        rightActions.add(itemTakeOffButton)
        rightActions.add(itemDetachButton)
        rightActions.add(batchRemoveButton)
        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Outfit Contents"))
        rightPane.add(JScrollPane(contentsTable), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 370
        split.resizeWeight = 0.5
        root.add(split, BorderLayout.CENTER)

        lookbookSearchField.onDocumentChange { refreshLookbook() }
        pinnedOnlyCheck.addActionListener { refreshLookbook() }
        refreshLookbookButton.addActionListener { refreshAll() }

        cardList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val card = cardList.selectedValue
                refreshOutfitContents(card)
                if (card != null && !card.loaded) {
                    panelScope.launch {
                        runCatching { outfitsSession.fetchFolder(card.folder.id) }
                        SwingUtilities.invokeLater { refreshLookbook() }
                    }
                }
            }
        }

        wearOutfitButton.addActionListener { runOutfitWear(replace = true) }
        addOutfitButton.addActionListener { runOutfitWear(replace = false) }
        pinOutfitButton.addActionListener {
            val card = cardList.selectedValue ?: return@addActionListener
            pinnedIds = PcPinnedOutfitsStore.toggle(pinnedIds, card.folder.id)
            PcPinnedOutfitsStore.save(pinnedIds)
            reportStatus(if (card.folder.id in pinnedIds) "Pinned \"${card.folder.name}\"." else "Unpinned \"${card.folder.name}\".")
            refreshLookbook()
        }
        captureThumbButton.addActionListener {
            val card = cardList.selectedValue ?: return@addActionListener
            val snap = viewportSnapshotProvider()
            if (snap != null) {
                thumbnailCache.put(card.folder.id, scaleThumbnail(snap))
                cardList.repaint()
                reportStatus("Captured lookbook thumbnail for \"${card.folder.name}\".")
            } else {
                reportStatus("3D viewport snapshot unavailable — using placeholder card.")
            }
        }
        changeThumbButton.addActionListener {
            val card = cardList.selectedValue ?: return@addActionListener
            val session = aisSession
            if (session == null) {
                reportStatus("AISv3 thumbnail session is unavailable.")
                return@addActionListener
            }
            PcChangeThumbnailDialog(
                owner = SwingUtilities.getWindowAncestor(this),
                target = PcThumbnailTarget.Folder(card.folder.id, card.folder.name),
                aisSession = session,
                uploadSession = uploadSession,
                thumbnailCache = thumbnailCache,
                textureFetcher = textureFetcher,
                viewportSnapshotProvider = viewportSnapshotProvider,
                onThumbnailChanged = { _, _ -> cardList.repaint() },
                onStatus = { reportStatus(it) },
            ).isVisible = true
        }
        linkManagerButton.addActionListener {
            val session = aisSession
            if (session == null) {
                reportStatus("AISv3 link manager session is unavailable.")
                return@addActionListener
            }
            val selectedItem = selectedContentRow()?.let { it.resolvedTarget ?: it.entryItem }
            PcLinkManagerDialog(
                owner = SwingUtilities.getWindowAncestor(this),
                aisSession = session,
                initialTargetItem = selectedItem?.takeIf { !PcFindOriginalLogic.isLink(it) },
                initialTabIndex = if (selectedItem != null && !PcFindOriginalLogic.isLink(selectedItem)) 0 else 2,
                onStatus = { reportStatus(it) },
            ).isVisible = true
            refreshLookbook()
        }

        itemWearButton.addActionListener { selectedContentRow()?.let { runItemWear(it, replace = true) } }
        itemAddButton.addActionListener { selectedContentRow()?.let { runItemWear(it, replace = false) } }
        itemTakeOffButton.addActionListener { selectedContentRow()?.let { runItemTakeOff(it) } }
        itemDetachButton.addActionListener { selectedContentRow()?.let { runItemDetach(it) } }
        batchRemoveButton.addActionListener { runBatchRemoveSelectedLinks() }

        val popup = JPopupMenu()
        val miWear = JMenuItem(PcStrings.desktop("Wear"))
        val miAdd = JMenuItem(PcStrings.desktop("Add"))
        val miTakeOff = JMenuItem(PcStrings.desktop("Take Off"))
        val miDetach = JMenuItem(PcStrings.desktop("Detach"))
        val miFindOrig = JMenuItem(PcStrings.desktop("Find Original"))
        val miRemove = JMenuItem(PcStrings.desktop("Remove from Outfit"))
        miWear.addActionListener { selectedContentRow()?.let { runItemWear(it, replace = true) } }
        miAdd.addActionListener { selectedContentRow()?.let { runItemWear(it, replace = false) } }
        miTakeOff.addActionListener { selectedContentRow()?.let { runItemTakeOff(it) } }
        miDetach.addActionListener { selectedContentRow()?.let { runItemDetach(it) } }
        miFindOrig.addActionListener { selectedContentRow()?.let { onFindOriginal(it.entryItem) } }
        miRemove.addActionListener { runBatchRemoveSelectedLinks() }
        popup.add(miWear)
        popup.add(miAdd)
        popup.add(miTakeOff)
        popup.add(miDetach)
        popup.addSeparator()
        popup.add(miFindOrig)
        popup.add(miRemove)

        contentsTable.addMouseListener(object : MouseAdapter() {
            private fun maybeShowPopup(e: MouseEvent) {
                if (!e.isPopupTrigger) return
                val row = contentsTable.rowAtPoint(e.point)
                if (row >= 0 && !contentsTable.isRowSelected(row)) {
                    contentsTable.setRowSelectionInterval(row, row)
                }
                val selected = selectedContentRow() ?: return
                miFindOrig.isEnabled = selected.isLink
                miRemove.isEnabled = selected.isLink
                popup.show(e.component, e.x, e.y)
            }

            override fun mousePressed(e: MouseEvent) = maybeShowPopup(e)
            override fun mouseReleased(e: MouseEvent) = maybeShowPopup(e)
        })

        return root
    }

    private fun thumbnailForCard(card: PcOutfitCard): BufferedImage {
        thumbnailCache.get(card.folder.id)?.let { return it }
        val syncedAssetId = thumbnailCache.getAssetId(card.folder.id)
        val fetcher = textureFetcher
        if (syncedAssetId != null && fetcher != null) {
            val decoded = PcChangeThumbnailDialog.decodeFetcherTexture(fetcher, syncedAssetId)
            if (decoded != null) {
                val scaled = scaleThumbnail(decoded)
                thumbnailCache.put(card.folder.id, scaled)
                return scaled
            }
            if (fetcher.failure(syncedAssetId) == null) {
                fetcher.request(syncedAssetId)
                pendingThumbnailIds += card.folder.id
                if (!thumbnailPollTimer.isRunning) thumbnailPollTimer.start()
            }
        }
        val img = BufferedImage(120, 68, BufferedImage.TYPE_INT_ARGB)
        val g: Graphics2D = img.createGraphics()
        g.color = if (card.pinned) Color(0x3B, 0x4E, 0x6B) else Color(0x2F, 0x35, 0x42)
        g.fillRect(0, 0, img.width, img.height)
        g.color = Color(0x90, 0xA4, 0xAE)
        g.drawRect(0, 0, img.width - 1, img.height - 1)
        g.color = Color.WHITE
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 11)
        val initials = card.folder.name.take(14)
        g.drawString(initials, 8, 38)
        g.dispose()
        return img
    }

    private fun pollPendingThumbnails() {
        val fetcher = textureFetcher ?: run {
            pendingThumbnailIds.clear()
            thumbnailPollTimer.stop()
            return
        }
        var updated = false
        val iter = pendingThumbnailIds.iterator()
        while (iter.hasNext()) {
            val folderId = iter.next()
            val assetId = thumbnailCache.getAssetId(folderId)
            if (assetId == null) {
                iter.remove()
                continue
            }
            val decoded = PcChangeThumbnailDialog.decodeFetcherTexture(fetcher, assetId)
            if (decoded != null) {
                thumbnailCache.put(folderId, scaleThumbnail(decoded))
                iter.remove()
                updated = true
            } else if (fetcher.failure(assetId) != null) {
                iter.remove()
            }
        }
        if (pendingThumbnailIds.isEmpty()) thumbnailPollTimer.stop()
        if (updated) cardList.repaint()
    }

    private fun scaleThumbnail(src: BufferedImage): BufferedImage {
        val scaled = src.getScaledInstance(120, 68, Image.SCALE_SMOOTH)
        val out = BufferedImage(120, 68, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(scaled, 0, 0, null)
        g.dispose()
        return out
    }

    private fun refreshLookbook() {
        val prevId = cardList.selectedValue?.folder?.id
        val cards = PcOutfitLookbookModel.savedOutfitCards(
            state = outfitsSession.inventory,
            pinnedIds = pinnedIds,
            query = lookbookSearchField.text,
            pinnedOnly = pinnedOnlyCheck.isSelected,
        )
        cardModel.clear()
        cards.forEach { cardModel.addElement(it) }
        val matchIdx = if (prevId != null) cards.indexOfFirst { it.folder.id == prevId } else -1
        if (matchIdx >= 0) {
            cardList.selectedIndex = matchIdx
        } else if (cards.isNotEmpty()) {
            cardList.selectedIndex = 0
        }
        refreshOutfitContents(cardList.selectedValue)
    }

    private fun refreshOutfitContents(card: PcOutfitCard?) {
        val rows = if (card == null) {
            emptyList()
        } else {
            PcOutfitLookbookModel.outfitContents(
                state = outfitsSession.inventory,
                folderId = card.folder.id,
                wornWearableIds = outfitsSession.wearables.map { it.itemId }.toSet(),
                attachedItemIds = outfitsSession.reconciler.snapshot().attachments.keys,
            )
        }
        contentsTableModel.setRows(rows)
        val hasCard = card != null
        wearOutfitButton.isEnabled = hasCard
        addOutfitButton.isEnabled = hasCard
        pinOutfitButton.isEnabled = hasCard
        captureThumbButton.isEnabled = hasCard
        changeThumbButton.isEnabled = hasCard && aisSession != null
        linkManagerButton.isEnabled = aisSession != null
    }

    private fun selectedContentRow(): PcOutfitContentRow? =
        contentsTableModel.rowAt(contentsTable.selectedRow)

    private fun runOutfitWear(replace: Boolean) {
        val card = cardList.selectedValue ?: return
        panelScope.launch {
            val res = outfitsSession.wearOutfit(card.folder.id, replace = replace)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus(it); refreshAll() }
                    .onFailure { e -> reportStatus("Outfit action failed: ${e.message}") }
            }
        }
    }

    private fun runItemWear(row: PcOutfitContentRow, replace: Boolean) {
        panelScope.launch {
            val res = outfitsSession.wearItem(row.resolvedTarget ?: row.entryItem, replace = replace)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus(it); refreshAll() }
                    .onFailure { e -> reportStatus("Wear failed: ${e.message}") }
            }
        }
    }

    private fun runItemTakeOff(row: PcOutfitContentRow) {
        val targetId = row.resolvedTarget?.id ?: row.entryItem.assetId ?: row.entryItem.id
        panelScope.launch {
            val res = outfitsSession.takeOffWearable(targetId)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Took off \"${row.displayName}\"."); refreshAll() }
                    .onFailure { e -> reportStatus("Take off failed: ${e.message}") }
            }
        }
    }

    private fun runItemDetach(row: PcOutfitContentRow) {
        val targetId = row.resolvedTarget?.id ?: row.entryItem.assetId ?: row.entryItem.id
        panelScope.launch {
            val res = outfitsSession.detachItem(targetId)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Detached \"${row.displayName}\"."); refreshAll() }
                    .onFailure { e -> reportStatus("Detach failed: ${e.message}") }
            }
        }
    }

    private fun runBatchRemoveSelectedLinks() {
        val card = cardList.selectedValue ?: return
        val selectedRows = contentsTable.selectedRows.asList().mapNotNull { contentsTableModel.rowAt(it) }
        if (selectedRows.isEmpty()) {
            reportStatus("Select one or more outfit links to remove.")
            return
        }
        val selectedIds = selectedRows.map { it.entryItem.id }
        panelScope.launch {
            val res = outfitsSession.removeFromOutfit(card.folder.id, selectedIds)
            SwingUtilities.invokeLater {
                res.onSuccess { count ->
                    reportStatus(
                        if (count > 0) "Removed $count link(s) from \"${card.folder.name}\"."
                        else "No removable links selected (original items are protected).",
                    )
                    refreshAll()
                }.onFailure { e ->
                    reportStatus("Remove failed: ${e.message}")
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Tab 2: Appearance Studio
    // -----------------------------------------------------------------------

    private fun buildAppearanceTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val top = JPanel()
        top.layout = BoxLayout(top, BoxLayout.Y_AXIS)
        appearanceGateBanner.font = appearanceGateBanner.font.deriveFont(Font.BOLD)
        top.add(appearanceGateBanner)

        val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        filterRow.add(JLabel(PcStrings.desktop("Category:")))
        filterRow.add(appearanceCategoryCombo)
        filterRow.add(JLabel(PcStrings.desktop("Filter:")))
        filterRow.add(appearanceSearchField)
        top.add(filterRow)

        val hoverRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        hoverRow.add(JLabel(PcStrings.desktop("Hover Height:")))
        hoverRow.add(hoverSlider)
        hoverRow.add(hoverValueLabel)
        top.add(hoverRow)
        root.add(top, BorderLayout.NORTH)

        slidersContainer.layout = BoxLayout(slidersContainer, BoxLayout.Y_AXIS)
        val scroll = JScrollPane(slidersContainer).apply {
            verticalScrollBar.unitIncrement = 16
        }
        root.add(scroll, BorderLayout.CENTER)

        val south = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 2))
        south.add(resetAppearanceButton)
        south.add(saveAppearanceButton)
        root.add(south, BorderLayout.SOUTH)

        appearanceCategoryCombo.addActionListener { rebuildAppearanceSliders() }
        appearanceSearchField.onDocumentChange { rebuildAppearanceSliders() }
        hoverSlider.addChangeListener {
            val v = hoverSlider.value / 100f
            if (appearanceState.setHoverHeight(v)) {
                hoverValueLabel.text = "${"%.2f".format(v)} m"
                updateAppearanceButtons()
            }
        }
        resetAppearanceButton.addActionListener {
            if (appearanceState.hasUnsavedChanges) {
                val go = JOptionPane.showConfirmDialog(
                    this,
                    "Discard unsaved Appearance Studio slider edits?",
                    "Reset Appearance Draft",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (go != JOptionPane.YES_OPTION) return@addActionListener
            }
            appearanceState.resetDraft()
            rebuildAppearanceSliders()
            reportStatus("Appearance draft reset.")
        }
        saveAppearanceButton.addActionListener {
            val weights = appearanceState.draftWeightsSnapshot()
            val hover = appearanceState.draftHoverHeight
            panelScope.launch {
                val res = appearanceSession.saveVisualParams(weights, hover)
                SwingUtilities.invokeLater {
                    res.onSuccess {
                        appearanceState.markSaved()
                        updateAppearanceButtons()
                        reportStatus("Saved appearance (${weights.size} params, hover ${"%.2f".format(hover)} m).")
                    }.onFailure { e ->
                        reportStatus("Could not save appearance: ${e.message}")
                    }
                }
            }
        }
        return root
    }

    private fun rebuildAppearanceSliders() {
        val enabled = appearanceState.slidersEnabled
        appearanceGateBanner.text = if (enabled) {
            "Wearables loaded — sliders ready."
        } else {
            "Waiting for active wearables to finish loading — sliders are disabled to prevent partial writes."
        }
        hoverSlider.isEnabled = enabled
        hoverSlider.value = (appearanceState.draftHoverHeight * 100f).toInt()
        hoverValueLabel.text = "${"%.2f".format(appearanceState.draftHoverHeight)} m"

        slidersContainer.removeAll()
        val category = appearanceCategoryCombo.selectedItem as? String ?: PcAppearanceStudioState.CATEGORY_ALL
        val params = PcAppearanceStudioState.filterParams(category, appearanceSearchField.text).take(60)
        for (param in params) {
            slidersContainer.add(buildSliderRow(param, enabled))
        }
        slidersContainer.revalidate()
        slidersContainer.repaint()
        updateAppearanceButtons()
    }

    private fun buildSliderRow(param: VisualParam, enabled: Boolean): JPanel {
        val row = JPanel(BorderLayout(6, 0))
        row.border = BorderFactory.createEmptyBorder(2, 4, 2, 4)
        row.maximumSize = Dimension(Int.MAX_VALUE, 32)
        val label = JLabel("${param.name.replace('_', ' ')} (${param.wearable ?: "avatar"})").apply {
            preferredSize = Dimension(200, 24)
        }
        val current = appearanceState.currentWeight(param)
        val span = (param.maxWeight - param.minWeight).takeIf { it > 0.0001f } ?: 1f
        val initPct = (((current - param.minWeight) / span) * 100f).toInt().coerceIn(0, 100)
        val valueLbl = JLabel("${"%.2f".format(current)}").apply { preferredSize = Dimension(48, 24) }
        val slider = JSlider(0, 100, initPct).apply {
            isEnabled = enabled
            addChangeListener {
                val weight = param.minWeight + (value / 100f) * span
                if (appearanceState.setParamWeight(param, weight)) {
                    valueLbl.text = "${"%.2f".format(weight)}"
                    updateAppearanceButtons()
                }
            }
        }
        row.add(label, BorderLayout.WEST)
        row.add(slider, BorderLayout.CENTER)
        row.add(valueLbl, BorderLayout.EAST)
        return row
    }

    private fun updateAppearanceButtons() {
        val enabled = appearanceState.slidersEnabled
        saveAppearanceButton.isEnabled = enabled && appearanceState.hasUnsavedChanges
        resetAppearanceButton.isEnabled = enabled && appearanceState.hasUnsavedChanges
    }

    // -----------------------------------------------------------------------
    // Tab 3: BoM Layers (11 channels)
    // -----------------------------------------------------------------------

    private fun buildBomTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        bomChannelList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        bomChannelList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PcBomChannelDiagnostic)?.let { d ->
                    val status = if (d.bakedTextureId != null) "baked" else "unbaked"
                    text = "${d.displayName} — ${d.layerCount} layer(s) [$status]"
                }
                return c
            }
        }
        val leftPane = JPanel(BorderLayout(4, 4))
        leftPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("11 BoM Channels"))
        leftPane.add(JScrollPane(bomChannelList), BorderLayout.CENTER)

        bomLayerList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        bomLayerList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PcBomLayerEntry)?.let { e ->
                    text = "#${e.orderIndex + 1} ${e.name} [${e.wearableType.name}]"
                }
                return c
            }
        }
        val rightActions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightActions.add(bomMoveUpButton)
        rightActions.add(bomMoveDownButton)
        rightActions.add(bomRemoveButton)
        rightActions.add(bomAddWardrobeButton)

        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Channel Layer Stack"))
        rightPane.add(bomDiagLabel, BorderLayout.NORTH)
        rightPane.add(JScrollPane(bomLayerList), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 260
        root.add(split, BorderLayout.CENTER)

        bomChannelList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) refreshBomLayers()
        }
        bomMoveUpButton.addActionListener { moveSelectedBomLayer(-1) }
        bomMoveDownButton.addActionListener { moveSelectedBomLayer(1) }
        bomRemoveButton.addActionListener { removeSelectedBomLayer() }
        bomAddWardrobeButton.addActionListener { openWardrobePicker() }

        return root
    }

    private fun refreshBomChannels() {
        val prevChannel = bomChannelList.selectedValue?.channel
        val diags = bomSession.channelDiagnostics()
        bomChannelModel.clear()
        diags.forEach { bomChannelModel.addElement(it) }
        val idx = if (prevChannel != null) diags.indexOfFirst { it.channel == prevChannel } else 0
        if (idx in diags.indices) bomChannelList.selectedIndex = idx
        refreshBomLayers()
    }

    private fun refreshBomLayers() {
        val diag = bomChannelList.selectedValue
        bomLayerModel.clear()
        if (diag == null) {
            bomDiagLabel.text = "Select a BoM channel to inspect its layer stack."
            return
        }
        val texStr = diag.bakedTextureId?.toString() ?: "none"
        bomDiagLabel.text = "${diag.displayName} · Baked UUID: $texStr"
        val layers = bomSession.layersForChannel(diag.channel)
        layers.forEach { bomLayerModel.addElement(it) }
    }

    private fun moveSelectedBomLayer(delta: Int) {
        val diag = bomChannelList.selectedValue ?: return
        val layer = bomLayerList.selectedValue ?: return
        panelScope.launch {
            val res = bomSession.moveLayer(diag.channel, layer.itemId, delta)
            SwingUtilities.invokeLater {
                res.onSuccess {
                    reportStatus("Reordered \"${layer.name}\" on ${diag.displayName}.")
                    refreshBomChannels()
                }.onFailure { e ->
                    reportStatus("Reorder failed: ${e.message}")
                }
            }
        }
    }

    private fun removeSelectedBomLayer() {
        val layer = bomLayerList.selectedValue ?: return
        panelScope.launch {
            val res = bomSession.removeLayer(layer.itemId)
            SwingUtilities.invokeLater {
                res.onSuccess {
                    reportStatus("Removed BoM layer \"${layer.name}\".")
                    refreshBomChannels()
                }.onFailure { e ->
                    reportStatus("Remove layer failed: ${e.message}")
                }
            }
        }
    }

    private fun openWardrobePicker() {
        val diag = bomChannelList.selectedValue ?: return
        val dialog = JDialog(SwingUtilities.getWindowAncestor(this), "Add BoM Layer — ${diag.displayName}", java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        dialog.layout = BorderLayout(6, 6)
        dialog.preferredSize = Dimension(420, 340)

        val filterField = JTextField(20)
        val top = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        top.add(JLabel(PcStrings.desktop("Filter wardrobe:")))
        top.add(filterField)
        dialog.add(top, BorderLayout.NORTH)

        val model = DefaultListModel<InventoryItem>()
        val list = JList(model).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(
                    l: JList<*>, v: Any?, i: Int, s: Boolean, f: Boolean,
                ): Component {
                    val c = super.getListCellRendererComponent(l, v, i, s, f)
                    (v as? InventoryItem)?.let { text = inventoryItemLine(it) }
                    return c
                }
            }
        }
        fun rebuild() {
            model.clear()
            PcBomLayerModel.wardrobeCandidates(bomSession.inventory, diag.channel, filterField.text)
                .forEach { model.addElement(it) }
        }
        filterField.onDocumentChange { rebuild() }
        rebuild()
        dialog.add(JScrollPane(list), BorderLayout.CENTER)

        val addBtn = JButton(PcStrings.desktop("Add Layer"))
        val cancelBtn = JButton(PcStrings.base("common.cancel"))
        val south = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4))
        south.add(addBtn)
        south.add(cancelBtn)
        dialog.add(south, BorderLayout.SOUTH)

        addBtn.addActionListener {
            val chosen = list.selectedValue ?: return@addActionListener
            dialog.dispose()
            panelScope.launch {
                val res = bomSession.addWardrobeLayer(chosen)
                SwingUtilities.invokeLater {
                    res.onSuccess {
                        reportStatus("Added \"${chosen.name}\" to ${diag.displayName}.")
                        refreshBomChannels()
                    }.onFailure { e ->
                        reportStatus("Could not add layer: ${e.message}")
                    }
                }
            }
        }
        cancelBtn.addActionListener { dialog.dispose() }
        dialog.pack()
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
    }

    private fun reportStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    private class OutfitContentsTableModel : AbstractTableModel() {
        private var rows: List<PcOutfitContentRow> = emptyList()
        private val columns = arrayOf("Item", "Type", "Worn")

        fun setRows(next: List<PcOutfitContentRow>) {
            rows = next
            fireTableDataChanged()
        }

        fun rowAt(index: Int): PcOutfitContentRow? = rows.getOrNull(index)

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any = when (columnIndex) {
            0 -> rows[rowIndex].displayName
            1 -> rows[rowIndex].typeLabel
            2 -> if (rows[rowIndex].isWorn) "Yes" else ""
            else -> ""
        }
    }
}
