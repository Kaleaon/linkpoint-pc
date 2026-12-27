package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.InventoryItem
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
import java.awt.Image
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants
import javax.swing.filechooser.FileNameExtensionFilter

/** Target for [PcChangeThumbnailDialog]: either an inventory item or an inventory/outfit folder. */
sealed class PcThumbnailTarget {
    abstract val id: Uuid
    abstract val displayName: String

    data class Item(val item: InventoryItem) : PcThumbnailTarget() {
        override val id: Uuid get() = item.id
        override val displayName: String get() = item.name.ifBlank { item.id.toString() }
    }

    data class Folder(override val id: Uuid, override val displayName: String) : PcThumbnailTarget()
}

/**
 * Modal Swing dialog for viewing, picking, uploading (with explicit L$ fee quote
 * confirmation), and clearing server-synced AISv3 thumbnails on inventory items,
 * folders, and outfit cards.
 */
class PcChangeThumbnailDialog(
    owner: Window?,
    private val target: PcThumbnailTarget,
    private val aisSession: PcInventoryAisSession,
    private val uploadSession: PcAssetUploadSession = UnavailablePcAssetUploadSession,
    private val thumbnailCache: PcOutfitThumbnailCache = PcOutfitThumbnailCache(),
    private val textureFetcher: TextureFetcher? = null,
    private val viewportSnapshotProvider: () -> BufferedImage? = { null },
    private val confirmUploadFee: (feeLinden: Int, sourceLabel: String) -> Boolean = { fee, source ->
        val choice = JOptionPane.showConfirmDialog(
            owner,
            "Uploading $source as a synced thumbnail costs L$$fee via NewFileAgentInventory.\nProceed and charge L$$fee?",
            PcStrings.desktop("Confirm Thumbnail Upload Fee"),
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        choice == JOptionPane.YES_OPTION
    },
    private val onThumbnailChanged: (targetId: Uuid, assetId: Uuid?) -> Unit = { _, _ -> },
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, "${PcStrings.desktop("Change Thumbnail")} — ${target.displayName}", ModalityType.APPLICATION_MODAL) {

    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val previewLabel = JLabel("", SwingConstants.CENTER).apply {
        preferredSize = Dimension(220, 148)
        border = BorderFactory.createTitledBorder(PcStrings.desktop("Current Thumbnail"))
    }
    private val assetIdLabel = JLabel(PcStrings.desktop("No thumbnail set"))
    private val textureFilterField = JTextField(18)
    private val textureModel = DefaultListModel<InventoryItem>()
    private val textureList = JList(textureModel)

    private val applyTextureButton = JButton(PcStrings.desktop("Use Selected Texture"))
    private val captureSnapshotButton = JButton(PcStrings.desktop("Capture Viewport Snapshot…"))
    private val uploadImageButton = JButton(PcStrings.desktop("Upload Image File…"))
    private val clearThumbnailButton = JButton(PcStrings.desktop("Clear Thumbnail"))
    private val closeButton = JButton(PcStrings.base("common.close"))
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel(PcStrings.desktop("Select a texture or upload an image."))

    private var pollTimer: Timer? = null
    private var currentAssetId: Uuid? = thumbnailCache.getAssetId(target.id)

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(680, 440)

        val leftPane = JPanel(BorderLayout(6, 6))
        leftPane.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
        leftPane.add(previewLabel, BorderLayout.CENTER)
        val leftMeta = JPanel(BorderLayout(4, 4))
        leftMeta.add(assetIdLabel, BorderLayout.NORTH)
        val uploadButtons = JPanel(java.awt.GridLayout(3, 1, 0, 4))
        uploadButtons.add(captureSnapshotButton)
        uploadButtons.add(uploadImageButton)
        uploadButtons.add(clearThumbnailButton)
        leftMeta.add(uploadButtons, BorderLayout.SOUTH)
        leftPane.add(leftMeta, BorderLayout.SOUTH)

        textureList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        textureList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryItem)?.let { text = inventoryItemLine(it) }
                return c
            }
        }
        val rightTop = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightTop.add(JLabel(PcStrings.desktop("Texture:")))
        rightTop.add(textureFilterField)
        val rightActions = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 2))
        rightActions.add(applyTextureButton)
        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Inventory Textures"))
        rightPane.add(rightTop, BorderLayout.NORTH)
        rightPane.add(JScrollPane(textureList), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 310
        add(split, BorderLayout.CENTER)

        val south = JPanel(BorderLayout(6, 0))
        south.border = BorderFactory.createEmptyBorder(0, 8, 8, 8)
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(closeButton, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        textureFilterField.onDocumentChange { populateTextures() }
        applyTextureButton.addActionListener { applySelectedInventoryTexture() }
        captureSnapshotButton.addActionListener { uploadViewportSnapshot() }
        uploadImageButton.addActionListener { uploadLocalImageFile() }
        clearThumbnailButton.addActionListener { persistThumbnailAssetId(null, localPreview = null) }
        closeButton.addActionListener { dispose() }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                pollTimer?.stop()
                dialogScope.cancel()
            }
        })

        populateTextures()
        refreshPreview()
        pack()
        setLocationRelativeTo(owner)
    }

    /** Testable hook verifying fee-confirmation guardrail without blocking on a file chooser. */
    fun uploadImageForTest(image: BufferedImage, sourceLabel: String) {
        uploadBufferedImageWithFeeConfirm(image, sourceLabel)
    }

    fun clearThumbnailForTest() {
        persistThumbnailAssetId(null, localPreview = null)
    }

    private fun populateTextures() {
        val needle = textureFilterField.text.trim()
        val textures = aisSession.inventory.items.values.asSequence()
            .flatten()
            .filter {
                it.assetType == PcInventoryActionLogic.ASSET_TEXTURE &&
                    it.assetId != null &&
                    PcAisProtocol.normalizeThumbnailAssetId(it.assetId) != null
            }
            .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
            .toList()
        textureModel.clear()
        textures.forEach { textureModel.addElement(it) }
    }

    private fun applySelectedInventoryTexture() {
        val chosen = textureList.selectedValue
        val assetId = chosen?.assetId
        if (chosen == null || assetId == null) {
            reportStatus("Select an inventory texture first.")
            return
        }
        persistThumbnailAssetId(assetId, localPreview = null)
    }

    private fun uploadViewportSnapshot() {
        val snap = viewportSnapshotProvider()
        if (snap == null) {
            reportStatus("3D viewport snapshot is unavailable.")
            return
        }
        uploadBufferedImageWithFeeConfirm(snap, "viewport snapshot")
    }

    private fun uploadLocalImageFile() {
        val chooser = JFileChooser()
        chooser.dialogTitle = PcStrings.desktop("Upload Image File…")
        chooser.fileFilter = FileNameExtensionFilter("Images (PNG, JPG, BMP)", "png", "jpg", "jpeg", "bmp")
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile ?: return
        val image = runCatching { ImageIO.read(file) }.getOrNull()
        if (image == null) {
            reportStatus("Could not decode image file \"${file.name}\".")
            return
        }
        uploadBufferedImageWithFeeConfirm(image, "\"${file.name}\"")
    }

    private fun uploadBufferedImageWithFeeConfirm(image: BufferedImage, sourceLabel: String) {
        if (!uploadSession.hasUploadCapability()) {
            reportStatus("Upload unavailable: region does not advertise NewFileAgentInventory.")
            return
        }
        val fee = PcNewFileAgentInventoryProtocol.VERB_TEXTURE.expectedUploadCostLinden
        if (!confirmUploadFee(fee, sourceLabel)) {
            reportStatus("Thumbnail upload cancelled.")
            return
        }
        val bounded = scaleBoundedThumbnail(image, MAX_UPLOAD_DIM, MAX_UPLOAD_DIM)
        val bytes = encodePngBytes(bounded)
        setControlsEnabled(false)
        reportStatus("Uploading thumbnail (L$$fee)…")
        dialogScope.launch {
            val uploadRes = runCatching {
                val uploadedJavaId = uploadSession.uploadTexture(
                    name = "${target.displayName.take(48)} Thumbnail",
                    imageBytes = bytes,
                    description = "Linkpoint synced thumbnail",
                )
                Uuid.parse(uploadedJavaId.toString())
                    ?: throw IllegalStateException("Invalid uploaded texture UUID: $uploadedJavaId")
            }
            SwingUtilities.invokeLater {
                uploadRes.onSuccess { assetId ->
                    persistThumbnailAssetId(assetId, localPreview = scaleBoundedThumbnail(bounded, 120, 68))
                }.onFailure { err ->
                    setControlsEnabled(true)
                    reportStatus("Thumbnail upload failed: ${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
    }

    private fun persistThumbnailAssetId(assetId: Uuid?, localPreview: BufferedImage?) {
        setControlsEnabled(false)
        reportStatus(if (assetId == null) "Clearing synced thumbnail…" else "Saving synced thumbnail via AISv3…")
        dialogScope.launch {
            val res = when (target) {
                is PcThumbnailTarget.Item -> aisSession.updateItemThumbnail(target.id, assetId)
                is PcThumbnailTarget.Folder -> aisSession.updateFolderThumbnail(target.id, assetId)
            }
            SwingUtilities.invokeLater {
                setControlsEnabled(true)
                res.onSuccess { synced ->
                    currentAssetId = synced
                    thumbnailCache.putAssetId(target.id, synced)
                    if (synced != null && localPreview != null) {
                        thumbnailCache.put(target.id, localPreview)
                    }
                    thumbnailCache.save()
                    refreshPreview()
                    onThumbnailChanged(target.id, synced)
                    reportStatus(
                        if (synced == null) {
                            "Cleared thumbnail for \"${target.displayName}\"."
                        } else {
                            "Updated thumbnail for \"${target.displayName}\" ($synced)."
                        },
                    )
                }.onFailure { err ->
                    reportStatus("Thumbnail update failed: ${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
    }

    private fun refreshPreview() {
        pollTimer?.stop()
        val id = currentAssetId
        assetIdLabel.text = if (id != null) "UUID: $id" else PcStrings.desktop("No thumbnail set")
        val cachedImg = thumbnailCache.get(target.id)
        if (cachedImg != null) {
            previewLabel.icon = ImageIcon(scaleBoundedThumbnail(cachedImg, 200, 124))
            previewLabel.text = ""
            return
        }
        if (id != null && textureFetcher != null) {
            val decoded = decodeFetcherTexture(textureFetcher, id)
            if (decoded != null) {
                thumbnailCache.put(target.id, scaleBoundedThumbnail(decoded, 120, 68))
                previewLabel.icon = ImageIcon(scaleBoundedThumbnail(decoded, 200, 124))
                previewLabel.text = ""
                return
            }
            textureFetcher.request(id)
            previewLabel.icon = ImageIcon(placeholderPreview(target.displayName, "Loading texture…"))
            previewLabel.text = ""
            pollTimer = Timer(200) {
                val ready = decodeFetcherTexture(textureFetcher, id)
                if (ready != null) {
                    pollTimer?.stop()
                    thumbnailCache.put(target.id, scaleBoundedThumbnail(ready, 120, 68))
                    previewLabel.icon = ImageIcon(scaleBoundedThumbnail(ready, 200, 124))
                    previewLabel.repaint()
                } else if (textureFetcher.failure(id) != null) {
                    pollTimer?.stop()
                    previewLabel.icon = ImageIcon(placeholderPreview(target.displayName, "Preview unavailable"))
                    previewLabel.repaint()
                }
            }.apply { start() }
            return
        }
        previewLabel.icon = ImageIcon(placeholderPreview(target.displayName, if (id != null) "Synced UUID" else "No thumbnail"))
        previewLabel.text = ""
    }

    private fun setControlsEnabled(enabled: Boolean) {
        applyTextureButton.isEnabled = enabled
        captureSnapshotButton.isEnabled = enabled
        uploadImageButton.isEnabled = enabled
        clearThumbnailButton.isEnabled = enabled
    }

    private fun reportStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    companion object {
        private const val MAX_UPLOAD_DIM = 256

        fun decodeFetcherTexture(fetcher: TextureFetcher, assetId: Uuid): BufferedImage? {
            val data = fetcher.peek(assetId) ?: return null
            val pixels = textureDataToArgbPixels(data) ?: return null
            val img = BufferedImage(data.width, data.height, BufferedImage.TYPE_INT_ARGB)
            img.setRGB(0, 0, data.width, data.height, pixels, 0, data.width)
            return img
        }

        fun scaleBoundedThumbnail(src: BufferedImage, maxW: Int, maxH: Int): BufferedImage {
            val scale = minOf(maxW.toDouble() / src.width.coerceAtLeast(1), maxH.toDouble() / src.height.coerceAtLeast(1), 1.0)
            val w = (src.width * scale).toInt().coerceAtLeast(1)
            val h = (src.height * scale).toInt().coerceAtLeast(1)
            val scaled = src.getScaledInstance(w, h, Image.SCALE_SMOOTH)
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = out.createGraphics()
            g.drawImage(scaled, 0, 0, null)
            g.dispose()
            return out
        }

        private fun encodePngBytes(image: BufferedImage): ByteArray {
            val baos = ByteArrayOutputStream()
            ImageIO.write(image, "png", baos)
            return baos.toByteArray()
        }

        private fun placeholderPreview(title: String, subtitle: String): BufferedImage {
            val img = BufferedImage(200, 124, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.color = Color(0x2B, 0x31, 0x3D)
            g.fillRect(0, 0, img.width, img.height)
            g.color = Color(0x78, 0x90, 0x9C)
            g.drawRect(0, 0, img.width - 1, img.height - 1)
            g.color = Color.WHITE
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
            g.drawString(title.take(24), 12, 54)
            g.color = Color(0xB0, 0xBE, 0xC5)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
            g.drawString(subtitle.take(28), 12, 76)
            g.dispose()
            return img
        }
    }
}
