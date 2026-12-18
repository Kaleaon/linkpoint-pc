package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectPermissionsField
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimPreset
import app.linkpoint.core.scene.SimObject
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Docked desktop Build Studio panel replacing the read-only Objects text list.
 *
 * Left pane: searchable, multi-selectable scene tree synced with [selectionModel].
 * Right pane: 7-tab inspector (`Create`, `Object`, `Perms`, `Shape`, `Texture`, `Contents`, `Features`)
 * with keyboard shortcuts (`Ctrl+D` Duplicate, `Ctrl+L` Link, `Ctrl+Shift+L` Delink, `Delete` Delete).
 */
class BuildStudioPanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val selectionModel: PcObjectSelectionModel,
    private val onStatus: (String) -> Unit,
    private val onOpenMaterialEditor: () -> Unit = {},
    private val onOpenScriptEditor: (title: String, itemId: Uuid, objectId: Uuid?, assetId: Uuid?) -> Unit = { _, _, _, _ -> },
    private val onBuyObject: (localId: Long, fullId: Uuid?) -> Unit = { _, _ -> },
) : JPanel(BorderLayout(6, 6)) {

    // Scene tree list
    private val searchField = JTextField(14)
    private val sceneListModel = DefaultListModel<PcSceneTreeEntry>()
    private val sceneList = JList(sceneListModel).apply {
        selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
    }
    private val selectionSummaryLabel = JLabel(PcStrings.desktop("No object selected"))
    private val inspectorTabs = JTabbedPane()

    // Toolbar buttons
    private val duplicateBtn = JButton(PcStrings.desktop("Duplicate"))
    private val linkBtn = JButton(PcStrings.desktop("Link"))
    private val delinkBtn = JButton(PcStrings.desktop("Delink"))
    private val deleteBtn = JButton(PcStrings.desktop("Delete"))
    private val buyBtn = JButton(PcStrings.desktop("Buy…"))

    // Object tab controls
    private val nameField = JTextField(20)
    private val descField = JTextField(20)
    private val posX = JSpinner(SpinnerNumberModel(128.0, 0.0, 256.0, 0.1))
    private val posY = JSpinner(SpinnerNumberModel(128.0, 0.0, 256.0, 0.1))
    private val posZ = JSpinner(SpinnerNumberModel(30.0, 0.0, 4096.0, 0.1))
    private val rotX = JSpinner(SpinnerNumberModel(0.0, -180.0, 180.0, 1.0))
    private val rotY = JSpinner(SpinnerNumberModel(0.0, -180.0, 180.0, 1.0))
    private val rotZ = JSpinner(SpinnerNumberModel(0.0, -180.0, 180.0, 1.0))
    private val sizeX = JSpinner(SpinnerNumberModel(0.5, 0.01, 64.0, 0.05))
    private val sizeY = JSpinner(SpinnerNumberModel(0.5, 0.01, 64.0, 0.05))
    private val sizeZ = JSpinner(SpinnerNumberModel(0.5, 0.01, 64.0, 0.05))
    private val clickActionBox = JComboBox(BuildStudioLogic.CLICK_ACTIONS.map { it.second }.toTypedArray())
    private val physicalBox = JCheckBox(PcStrings.desktop("Physical"))
    private val temporaryBox = JCheckBox(PcStrings.desktop("Temporary"))
    private val phantomBox = JCheckBox(PcStrings.desktop("Phantom"))
    private val shadowsBox = JCheckBox(PcStrings.desktop("Cast Shadows"))

    // Perms tab controls
    private val ownerPermsLabel = JLabel(PcStrings.desktop("Owner: —"))
    private val nextModBox = JCheckBox(PcStrings.desktop("Next Owner: Modify"))
    private val nextCopyBox = JCheckBox(PcStrings.desktop("Next Owner: Copy"))
    private val nextTransBox = JCheckBox(PcStrings.desktop("Next Owner: Transfer"))
    private val groupShareBox = JCheckBox(PcStrings.desktop("Share with Group"))
    private val everyoneCopyBox = JCheckBox(PcStrings.desktop("Anyone Can Copy"))
    private val saleTypeBox = JComboBox(arrayOf("Not for sale", "Original", "Copy", "Contents"))
    private val salePriceSpinner = JSpinner(SpinnerNumberModel(0, 0, 1000000, 1))

    // Shape tab controls
    private val pathCurveBox = JComboBox(BuildStudioLogic.PATH_CURVES.map { it.second }.toTypedArray())
    private val profileCurveBox = JComboBox(BuildStudioLogic.PROFILE_CURVES.map { it.second }.toTypedArray())
    private val pathBeginSpin = JSpinner(SpinnerNumberModel(0.0, 0.0, 0.95, 0.05))
    private val pathEndSpin = JSpinner(SpinnerNumberModel(1.0, 0.05, 1.0, 0.05))
    private val hollowSpin = JSpinner(SpinnerNumberModel(0.0, 0.0, 0.95, 0.05))
    private val twistBeginSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val twistEndSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val taperXSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val taperYSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val shearXSpin = JSpinner(SpinnerNumberModel(0.0, -0.5, 0.5, 0.05))
    private val shearYSpin = JSpinner(SpinnerNumberModel(0.0, -0.5, 0.5, 0.05))

    // Texture tab controls
    private val faceCombo = JComboBox(arrayOf("All Faces", "Face 0", "Face 1", "Face 2", "Face 3", "Face 4", "Face 5", "Face 6", "Face 7"))
    private val textureUuidField = JTextField(32)
    private val colorRSpin = JSpinner(SpinnerNumberModel(100, 0, 100, 1))
    private val colorGSpin = JSpinner(SpinnerNumberModel(100, 0, 100, 1))
    private val colorBSpin = JSpinner(SpinnerNumberModel(100, 0, 100, 1))
    private val transparencySpin = JSpinner(SpinnerNumberModel(0, 0, 100, 1))
    private val glowSpin = JSpinner(SpinnerNumberModel(0, 0, 100, 1))
    private val repeatUSpin = JSpinner(SpinnerNumberModel(1.0, 0.01, 100.0, 0.1))
    private val repeatVSpin = JSpinner(SpinnerNumberModel(1.0, 0.01, 100.0, 0.1))
    private val offsetUSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val offsetVSpin = JSpinner(SpinnerNumberModel(0.0, -1.0, 1.0, 0.05))
    private val rotTexSpin = JSpinner(SpinnerNumberModel(0.0, -180.0, 180.0, 1.0))
    private val fullbrightBox = JCheckBox(PcStrings.desktop("Fullbright"))
    private val shinyBox = JComboBox(arrayOf("None", "Low", "Medium", "High"))

    // Contents tab controls
    private val contentsModel = DefaultListModel<TaskInventoryItem>()
    private val contentsList = JList(contentsModel).apply {
        cellRenderer = javax.swing.DefaultListCellRenderer().apply {
            // Custom formatting via wrapper below
        }
    }

    // Features tab controls
    private val lightEnabledBox = JCheckBox(PcStrings.desktop("Point Light"))
    private val lightIntensitySpin = JSpinner(SpinnerNumberModel(1.0, 0.0, 1.0, 0.05))
    private val lightRadiusSpin = JSpinner(SpinnerNumberModel(10.0, 0.0, 20.0, 0.5))
    private val lightFalloffSpin = JSpinner(SpinnerNumberModel(0.75, 0.0, 2.0, 0.05))
    private val flexEnabledBox = JCheckBox(PcStrings.desktop("Flexible Path"))
    private val flexSoftnessSpin = JSpinner(SpinnerNumberModel(2, 0, 3, 1))
    private val flexGravitySpin = JSpinner(SpinnerNumberModel(0.3, -10.0, 10.0, 0.1))
    private val flexDragSpin = JSpinner(SpinnerNumberModel(2.0, 0.0, 10.0, 0.1))
    private val flexWindSpin = JSpinner(SpinnerNumberModel(0.0, 0.0, 10.0, 0.1))
    private val flexTensionSpin = JSpinner(SpinnerNumberModel(1.0, 0.0, 10.0, 0.1))
    private val physShapeBox = JComboBox(arrayOf("Prim", "None", "Convex Hull"))
    private val physDensitySpin = JSpinner(SpinnerNumberModel(1000.0, 1.0, 22587.0, 10.0))
    private val physFrictionSpin = JSpinner(SpinnerNumberModel(0.6, 0.0, 255.0, 0.05))
    private val physRestitutionSpin = JSpinner(SpinnerNumberModel(0.5, 0.0, 1.0, 0.05))
    private val physGravitySpin = JSpinner(SpinnerNumberModel(1.0, -1.0, 28.0, 0.1))

    private var syncingSelection = false
    private var lastSceneVersion = -1L
    private val refreshTimer = Timer(1000) {
        if (isShowing && session.scene.version != lastSceneVersion) {
            refreshSceneTree()
        }
    }

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        // Left: searchable selectable scene tree
        val leftPane = JPanel(BorderLayout(4, 4)).apply {
            preferredSize = Dimension(250, 480)
            val topSearch = JPanel(BorderLayout(4, 4)).apply {
                add(JLabel(PcStrings.desktop("Objects:")), BorderLayout.WEST)
                add(searchField, BorderLayout.CENTER)
                val refreshBtn = JButton(PcStrings.desktop("Refresh"))
                refreshBtn.addActionListener { refreshSceneTree() }
                add(refreshBtn, BorderLayout.EAST)
            }
            add(topSearch, BorderLayout.NORTH)
            add(JScrollPane(sceneList), BorderLayout.CENTER)
        }
        searchField.addActionListener { refreshSceneTree() }

        sceneList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || syncingSelection) return@addListSelectionListener
            val picked = sceneList.selectedValuesList.map { it.localId }
            syncingSelection = true
            try {
                if (picked.isEmpty()) selectionModel.clear() else selectionModel.selectAll(picked)
            } finally {
                syncingSelection = false
            }
            populateFromSelection()
        }

        // Right: action bar + 7-tab inspector
        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(selectionSummaryLabel)
            add(duplicateBtn)
            add(linkBtn)
            add(delinkBtn)
            add(deleteBtn)
            add(buyBtn)
        }
        duplicateBtn.addActionListener { duplicateSelected() }
        linkBtn.addActionListener { linkSelected() }
        delinkBtn.addActionListener { delinkSelected() }
        deleteBtn.addActionListener { deleteSelected() }
        buyBtn.addActionListener {
            val lid = selectionModel.primaryLocalId ?: return@addActionListener
            onBuyObject(lid, session.scene.get(lid)?.fullId)
        }

        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.CREATE.title), buildCreateTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.OBJECT.title), buildObjectTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.PERMS.title), buildPermsTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.SHAPE.title), buildShapeTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.TEXTURE.title), buildTextureTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.CONTENTS.title), buildContentsTab())
        inspectorTabs.addTab(PcStrings.desktop(BuildStudioTab.FEATURES.title), buildFeaturesTab())

        val rightPane = JPanel(BorderLayout(4, 4)).apply {
            add(actionBar, BorderLayout.NORTH)
            add(inspectorTabs, BorderLayout.CENTER)
        }

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane).apply {
            dividerLocation = 260
            resizeWeight = 0.30
        }
        add(split, BorderLayout.CENTER)

        // Keyboard shortcuts: Ctrl+D Duplicate, Ctrl+L Link, Ctrl+Shift+L Delink, Delete Delete
        registerKeyboardAction(
            { duplicateSelected() },
            KeyStroke.getKeyStroke(KeyEvent.VK_D, KeyEvent.CTRL_DOWN_MASK),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )
        registerKeyboardAction(
            { linkSelected() },
            KeyStroke.getKeyStroke(KeyEvent.VK_L, KeyEvent.CTRL_DOWN_MASK),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )
        registerKeyboardAction(
            { delinkSelected() },
            KeyStroke.getKeyStroke(KeyEvent.VK_L, KeyEvent.CTRL_DOWN_MASK or KeyEvent.SHIFT_DOWN_MASK),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )
        registerKeyboardAction(
            { deleteSelected() },
            KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )

        selectionModel.addListener { snap ->
            SwingUtilities.invokeLater {
                if (!syncingSelection) {
                    syncListSelectionFromModel(snap)
                    populateFromSelection()
                }
            }
        }

        refreshSceneTree()
        populateFromSelection()
        refreshTimer.start()
    }

    fun selectTab(tab: BuildStudioTab) {
        val idx = tab.ordinal
        if (idx in 0 until inspectorTabs.tabCount) {
            inspectorTabs.selectedIndex = idx
        }
    }

    private fun buildCreateTab(): JPanel {
        val panel = JPanel(BorderLayout(6, 6)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        val grid = JPanel(GridLayout(0, 2, 6, 6))
        for (preset in PrimPreset.entries) {
            val btn = JButton(PcStrings.desktop("Rez ${preset.label}"))
            btn.addActionListener {
                runCatching { session.rezPrim(preset) }
                    .onSuccess { onStatus("Rezzed ${preset.label} in front of avatar.") }
                    .onFailure { onStatus("Could not rez ${preset.label}: ${it.message}") }
            }
            grid.add(btn)
        }
        panel.add(JLabel(PcStrings.desktop("Create a new primitive 2 m in front of your avatar:")), BorderLayout.NORTH)
        panel.add(grid, BorderLayout.CENTER)
        return panel
    }

    private fun buildObjectTab(): JPanel {
        val form = JPanel(GridLayout(0, 2, 4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        form.add(JLabel(PcStrings.desktop("Name:"))); form.add(nameField)
        form.add(JLabel(PcStrings.desktop("Description:"))); form.add(descField)
        form.add(JLabel(PcStrings.desktop("Position X / Y / Z:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(posX); add(posY); add(posZ) })
        form.add(JLabel(PcStrings.desktop("Rotation X / Y / Z (deg):")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(rotX); add(rotY); add(rotZ) })
        form.add(JLabel(PcStrings.desktop("Size X / Y / Z (m):")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(sizeX); add(sizeY); add(sizeZ) })
        form.add(JLabel(PcStrings.desktop("Click Action:"))); form.add(clickActionBox)
        form.add(physicalBox); form.add(temporaryBox)
        form.add(phantomBox); form.add(shadowsBox)

        val applyBtn = JButton(PcStrings.desktop("Apply Object Changes"))
        applyBtn.addActionListener { applyObjectTab() }
        return JPanel(BorderLayout()).apply {
            add(JScrollPane(form), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(applyBtn) }, BorderLayout.SOUTH)
        }
    }

    private fun buildPermsTab(): JPanel {
        val form = JPanel(GridLayout(0, 2, 4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        form.add(JLabel(PcStrings.desktop("Current Permissions:"))); form.add(ownerPermsLabel)
        form.add(nextModBox); form.add(nextCopyBox)
        form.add(nextTransBox); form.add(groupShareBox)
        form.add(everyoneCopyBox); form.add(JLabel(""))
        form.add(JLabel(PcStrings.desktop("For Sale:"))); form.add(saleTypeBox)
        form.add(JLabel(PcStrings.desktop("Sale Price (L$):"))); form.add(salePriceSpinner)

        val applyBtn = JButton(PcStrings.desktop("Apply Permissions & Sale"))
        applyBtn.addActionListener { applyPermsTab() }
        return JPanel(BorderLayout()).apply {
            add(JScrollPane(form), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(applyBtn) }, BorderLayout.SOUTH)
        }
    }

    private fun buildShapeTab(): JPanel {
        val form = JPanel(GridLayout(0, 2, 4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        form.add(JLabel(PcStrings.desktop("Path Curve:"))); form.add(pathCurveBox)
        form.add(JLabel(PcStrings.desktop("Profile Curve:"))); form.add(profileCurveBox)
        form.add(JLabel(PcStrings.desktop("Path Cut Begin / End:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(pathBeginSpin); add(pathEndSpin) })
        form.add(JLabel(PcStrings.desktop("Hollow:"))); form.add(hollowSpin)
        form.add(JLabel(PcStrings.desktop("Twist Begin / End:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(twistBeginSpin); add(twistEndSpin) })
        form.add(JLabel(PcStrings.desktop("Taper X / Y:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(taperXSpin); add(taperYSpin) })
        form.add(JLabel(PcStrings.desktop("Top Shear X / Y:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(shearXSpin); add(shearYSpin) })

        val applyBtn = JButton(PcStrings.desktop("Apply Shape"))
        applyBtn.addActionListener { applyShapeTab() }
        return JPanel(BorderLayout()).apply {
            add(JScrollPane(form), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(applyBtn) }, BorderLayout.SOUTH)
        }
    }

    private fun buildTextureTab(): JPanel {
        val form = JPanel(GridLayout(0, 2, 4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        form.add(JLabel(PcStrings.desktop("Target Face:"))); form.add(faceCombo)
        form.add(JLabel(PcStrings.desktop("Texture UUID:"))); form.add(textureUuidField)
        form.add(JLabel(PcStrings.desktop("Color R / G / B (%):")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(colorRSpin); add(colorGSpin); add(colorBSpin) })
        form.add(JLabel(PcStrings.desktop("Transparency (%):"))); form.add(transparencySpin)
        form.add(JLabel(PcStrings.desktop("Glow (%):"))); form.add(glowSpin)
        form.add(JLabel(PcStrings.desktop("Repeats U / V:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(repeatUSpin); add(repeatVSpin) })
        form.add(JLabel(PcStrings.desktop("Offset U / V:")))
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply { add(offsetUSpin); add(offsetVSpin) })
        form.add(JLabel(PcStrings.desktop("Rotation (deg):"))); form.add(rotTexSpin)
        form.add(fullbrightBox); form.add(shinyBox)

        faceCombo.addActionListener {
            val idx = faceCombo.selectedIndex
            selectionModel.setSelectedFace(if (idx <= 0) null else idx - 1)
            populateTextureFields()
        }

        val applyBtn = JButton(PcStrings.desktop("Apply Texture"))
        applyBtn.addActionListener { applyTextureTab() }
        val pbrBtn = JButton(PcStrings.desktop("Open PBR Material Editor"))
        pbrBtn.addActionListener { onOpenMaterialEditor() }
        return JPanel(BorderLayout()).apply {
            add(JScrollPane(form), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(pbrBtn); add(applyBtn) }, BorderLayout.SOUTH)
        }
    }

    private fun buildContentsTab(): JPanel {
        val panel = JPanel(BorderLayout(4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        contentsList.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val item = value as? TaskInventoryItem
                if (item != null) {
                    val kind = inventoryAssetTypeLabel(item.assetType)
                    text = "${item.name} [$kind]"
                }
                return c
            }
        }
        contentsList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) openSelectedTaskScript()
            }
        })

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            val refreshBtn = JButton(PcStrings.desktop("Refresh"))
            val newScriptBtn = JButton(PcStrings.desktop("New Script"))
            val openScriptBtn = JButton(PcStrings.desktop("Open Script"))
            val copyInvBtn = JButton(PcStrings.desktop("Copy to Inventory"))
            val removeBtn = JButton(PcStrings.desktop("Remove"))
            refreshBtn.addActionListener { requestSelectedTaskInventory() }
            newScriptBtn.addActionListener {
                val lid = selectionModel.primaryLocalId ?: return@addActionListener
                runCatching { session.createTaskScript(lid) }
                onStatus("Created new script in object #$lid.")
            }
            openScriptBtn.addActionListener { openSelectedTaskScript() }
            copyInvBtn.addActionListener {
                val lid = selectionModel.primaryLocalId ?: return@addActionListener
                val item = contentsList.selectedValue ?: return@addActionListener
                val rootId = session.inventory.value.rootId ?: Uuid.ZERO
                runCatching { session.copyTaskInventoryToFolder(lid, item.itemId, rootId) }
                onStatus("Copied ${item.name} to inventory.")
            }
            removeBtn.addActionListener {
                val lid = selectionModel.primaryLocalId ?: return@addActionListener
                val oid = session.scene.get(lid)?.fullId ?: return@addActionListener
                val item = contentsList.selectedValue ?: return@addActionListener
                runCatching { session.removeTaskInventoryItem(lid, oid, item.itemId) }
                refreshContentsList()
                onStatus("Removed ${item.name} from object #$lid.")
            }
            add(refreshBtn); add(newScriptBtn); add(openScriptBtn); add(copyInvBtn); add(removeBtn)
        }

        val scriptBulkBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            val resetAllBtn = JButton(PcStrings.desktop("Reset Scripts"))
            val runAllBtn = JButton(PcStrings.desktop("Set Scripts Running"))
            val stopAllBtn = JButton(PcStrings.desktop("Stop Scripts"))
            resetAllBtn.addActionListener { bulkControlScripts(reset = true, running = null) }
            runAllBtn.addActionListener { bulkControlScripts(reset = false, running = true) }
            stopAllBtn.addActionListener { bulkControlScripts(reset = false, running = false) }
            add(resetAllBtn); add(runAllBtn); add(stopAllBtn)
        }

        panel.add(topBar, BorderLayout.NORTH)
        panel.add(JScrollPane(contentsList), BorderLayout.CENTER)
        panel.add(scriptBulkBar, BorderLayout.SOUTH)
        return panel
    }

    private fun buildFeaturesTab(): JPanel {
        val form = JPanel(GridLayout(0, 2, 4, 4)).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8) }
        form.add(lightEnabledBox); form.add(JLabel(""))
        form.add(JLabel(PcStrings.desktop("Light Intensity:"))); form.add(lightIntensitySpin)
        form.add(JLabel(PcStrings.desktop("Light Radius (m):"))); form.add(lightRadiusSpin)
        form.add(JLabel(PcStrings.desktop("Light Falloff:"))); form.add(lightFalloffSpin)
        form.add(flexEnabledBox); form.add(JLabel(""))
        form.add(JLabel(PcStrings.desktop("Flex Softness (0-3):"))); form.add(flexSoftnessSpin)
        form.add(JLabel(PcStrings.desktop("Flex Gravity:"))); form.add(flexGravitySpin)
        form.add(JLabel(PcStrings.desktop("Flex Drag:"))); form.add(flexDragSpin)
        form.add(JLabel(PcStrings.desktop("Flex Wind:"))); form.add(flexWindSpin)
        form.add(JLabel(PcStrings.desktop("Flex Tension:"))); form.add(flexTensionSpin)
        form.add(JLabel(PcStrings.desktop("Physics Shape:"))); form.add(physShapeBox)
        form.add(JLabel(PcStrings.desktop("Density:"))); form.add(physDensitySpin)
        form.add(JLabel(PcStrings.desktop("Friction:"))); form.add(physFrictionSpin)
        form.add(JLabel(PcStrings.desktop("Restitution:"))); form.add(physRestitutionSpin)
        form.add(JLabel(PcStrings.desktop("Gravity Multiplier:"))); form.add(physGravitySpin)

        val applyBtn = JButton(PcStrings.desktop("Apply Features"))
        applyBtn.addActionListener { applyFeaturesTab() }
        return JPanel(BorderLayout()).apply {
            add(JScrollPane(form), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(applyBtn) }, BorderLayout.SOUTH)
        }
    }

    fun refreshSceneTree() {
        lastSceneVersion = session.scene.version
        val entries = BuildStudioLogic.buildSceneTree(
            objects = session.scene.snapshot(),
            properties = session.objectProperties.value,
            query = searchField.text,
        )
        syncingSelection = true
        try {
            sceneListModel.clear()
            for (e in entries) sceneListModel.addElement(e)
            syncListSelectionFromModel(selectionModel.snapshot)
        } finally {
            syncingSelection = false
        }
    }

    private fun syncListSelectionFromModel(snap: PcObjectSelectionModel.Snapshot) {
        val wanted = snap.selectedLocalIds.toSet()
        val indices = ArrayList<Int>()
        for (i in 0 until sceneListModel.size()) {
            if (sceneListModel[i].localId in wanted) indices += i
        }
        syncingSelection = true
        try {
            if (indices.isEmpty()) sceneList.clearSelection()
            else sceneList.selectedIndices = indices.toIntArray()
        } finally {
            syncingSelection = false
        }
    }

    private fun selectedObject(): SimObject? = selectionModel.primaryLocalId?.let { session.scene.get(it) }

    private fun populateFromSelection() {
        val snap = selectionModel.snapshot
        val obj = selectedObject()
        val hasSelection = obj != null
        duplicateBtn.isEnabled = hasSelection
        linkBtn.isEnabled = snap.canLink
        delinkBtn.isEnabled = hasSelection
        deleteBtn.isEnabled = hasSelection
        buyBtn.isEnabled = hasSelection

        if (obj == null) {
            selectionSummaryLabel.text = PcStrings.desktop("No object selected")
            contentsModel.clear()
            return
        }
        val props = obj.fullId?.let { session.propertiesStore[it] }
        val title = props?.name?.takeIf { it.isNotBlank() } ?: "Object #${obj.localId}"
        selectionSummaryLabel.text = if (snap.count > 1) "$title (+${snap.count - 1} more)" else "$title (#${obj.localId})"

        nameField.text = props?.name.orEmpty()
        descField.text = props?.description.orEmpty()
        posX.value = obj.position.x.toDouble()
        posY.value = obj.position.y.toDouble()
        posZ.value = obj.position.z.toDouble()
        val euler = BuildStudioLogic.quatToEulerDegrees(obj.rotation)
        rotX.value = euler.x.toDouble().coerceIn(-180.0, 180.0)
        rotY.value = euler.y.toDouble().coerceIn(-180.0, 180.0)
        rotZ.value = euler.z.toDouble().coerceIn(-180.0, 180.0)
        sizeX.value = obj.scale.x.toDouble().coerceIn(0.01, 64.0)
        sizeY.value = obj.scale.y.toDouble().coerceIn(0.01, 64.0)
        sizeZ.value = obj.scale.z.toDouble().coerceIn(0.01, 64.0)
        clickActionBox.selectedIndex = BuildStudioLogic.CLICK_ACTIONS.indexOfFirst { it.first == obj.clickAction }.coerceAtLeast(0)
        physicalBox.isSelected = (obj.updateFlags and 0x00000001L) != 0L
        temporaryBox.isSelected = (obj.updateFlags and 0x00000010L) != 0L
        phantomBox.isSelected = (obj.updateFlags and 0x00000400L) != 0L
        shadowsBox.isSelected = (obj.updateFlags and 0x00800000L) != 0L

        if (props != null) {
            ownerPermsLabel.text = BuildStudioLogic.formatPermissionSummary(props.ownerMask)
            nextModBox.isSelected = (props.nextOwnerMask and ObjectPermissionsField.PERM_MODIFY) != 0L
            nextCopyBox.isSelected = (props.nextOwnerMask and ObjectPermissionsField.PERM_COPY) != 0L
            nextTransBox.isSelected = (props.nextOwnerMask and ObjectPermissionsField.PERM_TRANSFER) != 0L
            groupShareBox.isSelected = (props.groupMask and ObjectPermissionsField.PERM_MOVE) != 0L
            everyoneCopyBox.isSelected = (props.everyoneMask and ObjectPermissionsField.PERM_COPY) != 0L
            saleTypeBox.selectedIndex = props.saleType.coerceIn(0, 3)
            salePriceSpinner.value = props.salePrice.coerceAtLeast(0)
        } else {
            ownerPermsLabel.text = "—"
            runCatching { session.inspectObject(obj.localId) }
        }

        val p = obj.params
        pathCurveBox.selectedIndex = BuildStudioLogic.PATH_CURVES.indexOfFirst { it.first == p.pathCurve }.coerceAtLeast(0)
        profileCurveBox.selectedIndex = BuildStudioLogic.PROFILE_CURVES.indexOfFirst { it.first == (p.profileCurve and 0x0F) }.coerceAtLeast(0)
        pathBeginSpin.value = p.pathBegin.toDouble().coerceIn(0.0, 0.95)
        pathEndSpin.value = p.pathEnd.toDouble().coerceIn(0.05, 1.0)
        hollowSpin.value = p.profileHollow.toDouble().coerceIn(0.0, 0.95)
        twistBeginSpin.value = p.twistBegin.toDouble().coerceIn(-1.0, 1.0)
        twistEndSpin.value = p.twist.toDouble().coerceIn(-1.0, 1.0)
        taperXSpin.value = p.taperX.toDouble().coerceIn(-1.0, 1.0)
        taperYSpin.value = p.taperY.toDouble().coerceIn(-1.0, 1.0)
        shearXSpin.value = p.shearX.toDouble().coerceIn(-0.5, 0.5)
        shearYSpin.value = p.shearY.toDouble().coerceIn(-0.5, 0.5)

        populateTextureFields()
        refreshContentsList()

        lightEnabledBox.isSelected = obj.hasLight || obj.light != null
        obj.light?.let { l ->
            lightIntensitySpin.value = l.intensity.toDouble().coerceIn(0.0, 1.0)
            lightRadiusSpin.value = l.radius.toDouble().coerceIn(0.0, 20.0)
            lightFalloffSpin.value = l.falloff.toDouble().coerceIn(0.0, 2.0)
        }
        flexEnabledBox.isSelected = obj.hasFlexible || obj.flexible != null
        obj.flexible?.let { f ->
            flexSoftnessSpin.value = f.softness.coerceIn(0, 3)
            flexGravitySpin.value = f.gravity.toDouble().coerceIn(-10.0, 10.0)
            flexDragSpin.value = f.drag.toDouble().coerceIn(0.0, 10.0)
            flexWindSpin.value = f.wind.toDouble().coerceIn(0.0, 10.0)
            flexTensionSpin.value = f.tension.toDouble().coerceIn(0.0, 10.0)
        }
        obj.physicsData?.let { ph ->
            physShapeBox.selectedIndex = ph.physicsShapeType.coerceIn(0, 2)
            physDensitySpin.value = ph.density.toDouble().coerceIn(1.0, 22587.0)
            physFrictionSpin.value = ph.friction.toDouble().coerceIn(0.0, 255.0)
            physRestitutionSpin.value = ph.restitution.toDouble().coerceIn(0.0, 1.0)
            physGravitySpin.value = ph.gravityMultiplier.toDouble().coerceIn(-1.0, 28.0)
        }
    }

    private fun populateTextureFields() {
        val obj = selectedObject() ?: return
        val te = obj.textures
        val faceIdx = (faceCombo.selectedIndex - 1).takeIf { it >= 0 }
        val face = if (te == null) null else if (faceIdx == null) te.default else te.face(faceIdx)
        textureUuidField.text = (face?.textureId ?: FaceAppearance.BLANK_ID).toString()
        val col = face?.color ?: floatArrayOf(1f, 1f, 1f, 1f)
        colorRSpin.value = (col[0] * 100f).toInt().coerceIn(0, 100)
        colorGSpin.value = (col[1] * 100f).toInt().coerceIn(0, 100)
        colorBSpin.value = (col[2] * 100f).toInt().coerceIn(0, 100)
        transparencySpin.value = ((1f - col[3]) * 100f).toInt().coerceIn(0, 100)
        glowSpin.value = ((face?.glow ?: 0f) * 100f).toInt().coerceIn(0, 100)
        repeatUSpin.value = (face?.repeatU ?: 1f).toDouble().coerceIn(0.01, 100.0)
        repeatVSpin.value = (face?.repeatV ?: 1f).toDouble().coerceIn(0.01, 100.0)
        offsetUSpin.value = (face?.offsetU ?: 0f).toDouble().coerceIn(-1.0, 1.0)
        offsetVSpin.value = (face?.offsetV ?: 0f).toDouble().coerceIn(-1.0, 1.0)
        rotTexSpin.value = ((face?.rotation ?: 0f) * (180f / kotlin.math.PI.toFloat())).toDouble().coerceIn(-180.0, 180.0)
        fullbrightBox.isSelected = face?.fullbright == true
        shinyBox.selectedIndex = (face?.shiny ?: 0).coerceIn(0, 3)
    }

    private fun applyObjectTab() {
        val obj = selectedObject() ?: return
        val pos = BuildStudioLogic.clampPosition(
            (posX.value as Number).toFloat(),
            (posY.value as Number).toFloat(),
            (posZ.value as Number).toFloat(),
        )
        val rot = BuildStudioLogic.eulerDegreesToPackedQuat(
            (rotX.value as Number).toFloat(),
            (rotY.value as Number).toFloat(),
            (rotZ.value as Number).toFloat(),
        )
        val scale = BuildStudioLogic.clampScale(
            (sizeX.value as Number).toFloat(),
            (sizeY.value as Number).toFloat(),
            (sizeZ.value as Number).toFloat(),
        )
        runCatching {
            if (nameField.text.isNotBlank()) session.updateObjectName(obj.localId, nameField.text.trim())
            session.updateObjectDescription(obj.localId, descField.text)
            session.editObjectTransform(obj.localId, pos, rot, scale)
            val clickCode = BuildStudioLogic.CLICK_ACTIONS.getOrNull(clickActionBox.selectedIndex)?.first ?: 0
            session.updateObjectClickAction(obj.localId, clickCode)
            session.updateObjectFlags(
                obj.localId,
                usePhysics = physicalBox.isSelected,
                isTemporary = temporaryBox.isSelected,
                isPhantom = phantomBox.isSelected,
                castShadows = shadowsBox.isSelected,
            )
        }.onSuccess { onStatus("Updated object #${obj.localId}.") }
            .onFailure { onStatus("Object update failed: ${it.message}") }
    }

    private fun applyPermsTab() {
        val obj = selectedObject() ?: return
        runCatching {
            val nextSet = (if (nextModBox.isSelected) ObjectPermissionsField.PERM_MODIFY else 0L) or
                (if (nextCopyBox.isSelected) ObjectPermissionsField.PERM_COPY else 0L) or
                (if (nextTransBox.isSelected) ObjectPermissionsField.PERM_TRANSFER else 0L)
            val nextClear = (ObjectPermissionsField.PERM_MODIFY or ObjectPermissionsField.PERM_COPY or ObjectPermissionsField.PERM_TRANSFER) and nextSet.inv()
            if (nextSet != 0L) session.updateObjectPermissions(obj.localId, ObjectPermissionsField.FIELD_NEXT_OWNER, true, nextSet)
            if (nextClear != 0L) session.updateObjectPermissions(obj.localId, ObjectPermissionsField.FIELD_NEXT_OWNER, false, nextClear)
            session.updateObjectPermissions(obj.localId, ObjectPermissionsField.FIELD_GROUP, groupShareBox.isSelected, ObjectPermissionsField.PERM_MOVE)
            session.updateObjectPermissions(obj.localId, ObjectPermissionsField.FIELD_EVERYONE, everyoneCopyBox.isSelected, ObjectPermissionsField.PERM_COPY)
            session.updateObjectSale(obj.localId, saleTypeBox.selectedIndex, (salePriceSpinner.value as Number).toInt())
        }.onSuccess { onStatus("Updated permissions & sale for #${obj.localId}.") }
            .onFailure { onStatus("Permissions update failed: ${it.message}") }
    }

    private fun applyShapeTab() {
        val obj = selectedObject() ?: return
        val pathCurve = BuildStudioLogic.PATH_CURVES.getOrNull(pathCurveBox.selectedIndex)?.first ?: 0x10
        val profileCurve = BuildStudioLogic.PROFILE_CURVES.getOrNull(profileCurveBox.selectedIndex)?.first ?: 1
        val next = BuildStudioLogic.clampShape(
            obj.params.copy(
                pathCurve = pathCurve,
                profileCurve = (obj.params.profileCurve and 0xF0) or (profileCurve and 0x0F),
                pathBegin = (pathBeginSpin.value as Number).toFloat(),
                pathEnd = (pathEndSpin.value as Number).toFloat(),
                profileHollow = (hollowSpin.value as Number).toFloat(),
                twistBegin = (twistBeginSpin.value as Number).toFloat(),
                twist = (twistEndSpin.value as Number).toFloat(),
                taperX = (taperXSpin.value as Number).toFloat(),
                taperY = (taperYSpin.value as Number).toFloat(),
                shearX = (shearXSpin.value as Number).toFloat(),
                shearY = (shearYSpin.value as Number).toFloat(),
            ),
        )
        runCatching { session.updateObjectShape(obj.localId, next) }
            .onSuccess { onStatus("Updated shape for #${obj.localId}.") }
            .onFailure { onStatus("Shape update failed: ${it.message}") }
    }

    private fun applyTextureTab() {
        val obj = selectedObject() ?: return
        val faceIdx = (faceCombo.selectedIndex - 1).takeIf { it >= 0 }
        val texId = runCatching { Uuid.fromString(textureUuidField.text.trim()) }.getOrNull()
        val alpha = 1f - ((transparencySpin.value as Number).toFloat() / 100f)
        val rgba = floatArrayOf(
            (colorRSpin.value as Number).toFloat() / 100f,
            (colorGSpin.value as Number).toFloat() / 100f,
            (colorBSpin.value as Number).toFloat() / 100f,
            alpha,
        )
        val updated = BuildStudioLogic.applyTextureEdit(
            current = obj.textures,
            faceIndex = faceIdx,
            textureId = texId,
            colorRgba = rgba,
            repeatU = (repeatUSpin.value as Number).toFloat(),
            repeatV = (repeatVSpin.value as Number).toFloat(),
            offsetU = (offsetUSpin.value as Number).toFloat(),
            offsetV = (offsetVSpin.value as Number).toFloat(),
            rotationDeg = (rotTexSpin.value as Number).toFloat(),
            glow = (glowSpin.value as Number).toFloat() / 100f,
            fullbright = fullbrightBox.isSelected,
            shiny = shinyBox.selectedIndex,
        )
        runCatching { session.updateObjectTextureEntry(obj.localId, updated) }
            .onSuccess { onStatus("Updated texture on #${obj.localId}.") }
            .onFailure { onStatus("Texture update failed: ${it.message}") }
    }

    private fun applyFeaturesTab() {
        val obj = selectedObject() ?: return
        runCatching {
            val light = if (lightEnabledBox.isSelected) {
                LightParams(
                    intensity = (lightIntensitySpin.value as Number).toFloat(),
                    radius = (lightRadiusSpin.value as Number).toFloat(),
                    falloff = (lightFalloffSpin.value as Number).toFloat(),
                )
            } else {
                null
            }
            session.updateObjectLight(obj.localId, light)

            val flex = if (flexEnabledBox.isSelected) {
                FlexibleParams(
                    softness = (flexSoftnessSpin.value as Number).toInt(),
                    gravity = (flexGravitySpin.value as Number).toFloat(),
                    drag = (flexDragSpin.value as Number).toFloat(),
                    wind = (flexWindSpin.value as Number).toFloat(),
                    tension = (flexTensionSpin.value as Number).toFloat(),
                )
            } else {
                null
            }
            session.updateObjectFlexible(obj.localId, flex)

            session.updateObjectPhysics(
                obj.localId,
                ObjectPhysicsData(
                    physicsShapeType = physShapeBox.selectedIndex,
                    density = (physDensitySpin.value as Number).toFloat(),
                    friction = (physFrictionSpin.value as Number).toFloat(),
                    restitution = (physRestitutionSpin.value as Number).toFloat(),
                    gravityMultiplier = (physGravitySpin.value as Number).toFloat(),
                ),
            )
        }.onSuccess { onStatus("Updated features for #${obj.localId}.") }
            .onFailure { onStatus("Features update failed: ${it.message}") }
    }

    private fun requestSelectedTaskInventory() {
        val obj = selectedObject() ?: return
        runCatching { session.requestTaskInventory(obj.localId) }
        scope.launch {
            kotlinx.coroutines.delay(400L)
            SwingUtilities.invokeLater { refreshContentsList() }
        }
    }

    private fun refreshContentsList() {
        contentsModel.clear()
        val fullId = selectedObject()?.fullId ?: return
        val items = session.taskInventoryFor(fullId).orEmpty()
        for (item in items) contentsModel.addElement(item)
    }

    private fun openSelectedTaskScript() {
        val obj = selectedObject() ?: return
        val oid = obj.fullId ?: return
        val item = contentsList.selectedValue ?: return
        if (!item.isScript) {
            onStatus("${item.name} is not a script.")
            return
        }
        onOpenScriptEditor(item.name, item.itemId, oid, null)
    }

    private fun bulkControlScripts(reset: Boolean, running: Boolean?) {
        val oid = selectedObject()?.fullId ?: return
        val scripts = session.taskInventoryFor(oid).orEmpty().filter { it.isScript }
        if (scripts.isEmpty()) {
            onStatus("No scripts found in object contents.")
            return
        }
        for (s in scripts) {
            if (reset) runCatching { session.resetScript(oid, s.itemId) }
            if (running != null) runCatching { session.setScriptRunning(oid, s.itemId, running) }
        }
        onStatus(
            when {
                reset -> "Reset ${scripts.size} script(s)."
                running == true -> "Started ${scripts.size} script(s)."
                else -> "Stopped ${scripts.size} script(s)."
            },
        )
    }

    private fun duplicateSelected() {
        val lid = selectionModel.primaryLocalId ?: return
        runCatching { session.duplicateObject(lid) }
            .onSuccess { onStatus("Duplicated object #$lid.") }
            .onFailure { onStatus("Duplicate failed: ${it.message}") }
    }

    private fun linkSelected() {
        val ids = selectionModel.selectedLocalIds
        if (ids.size < 2) {
            onStatus("Select at least two objects to link.")
            return
        }
        runCatching { session.linkObjects(ids) }
            .onSuccess { onStatus("Linked ${ids.size} objects (root #${ids.first()}).") }
            .onFailure { onStatus("Link failed: ${it.message}") }
    }

    private fun delinkSelected() {
        val ids = selectionModel.selectedLocalIds
        if (ids.isEmpty()) return
        runCatching { session.delinkObjects(ids) }
            .onSuccess { onStatus("Delinked ${ids.size} object(s).") }
            .onFailure { onStatus("Delink failed: ${it.message}") }
    }

    private fun deleteSelected() {
        val ids = selectionModel.selectedLocalIds
        if (ids.isEmpty()) return
        val confirm = JOptionPane.showConfirmDialog(
            this,
            PcStrings.desktop("Delete selected object(s) from the region?"),
            PcStrings.desktop("Delete Object"),
            JOptionPane.YES_NO_OPTION,
        )
        if (confirm != JOptionPane.YES_OPTION) return
        for (id in ids) runCatching { session.deleteObject(id) }
        selectionModel.clear()
        onStatus("Deleted ${ids.size} object(s).")
    }
}
