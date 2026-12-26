package app.linkpoint.pc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

/** Output formats supported by the Snapshot floater. */
enum class PcSnapshotFormat(
    val displayName: String,
    val imageIoFormat: String,
    val extension: String,
    val filterDescription: String,
) {
    PNG("PNG (.png)", "png", "png", "PNG Images (*.png)"),
    JPEG("JPEG (.jpg)", "jpg", "jpg", "JPEG Images (*.jpg, *.jpeg)");

    override fun toString(): String = displayName
}

/**
 * Raw frame read back on the OpenGL render thread via `GL11.glReadPixels`
 * (bottom-up RGBA bytes). Converted to an upright [BufferedImage] and encoded
 * off the render thread and off the Swing EDT.
 */
class PcCapturedSnapshot(
    val rgbaBottomUp: ByteArray,
    val width: Int,
    val height: Int,
    val includeHud: Boolean,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Pure pixel-conversion and disk-encoding helpers for 3D viewport snapshots.
 * Headless-safe so unit tests and [SelfTest] verify row flipping, RGB channel
 * ordering, and PNG/JPEG encoding without an OpenGL context.
 */
object PcSnapshotCodec {
    private val filenameTimestamp: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())

    /**
     * Flip OpenGL bottom-up tightly packed RGBA bytes (`GL_PACK_ALIGNMENT = 1`)
     * into an upright top-down [BufferedImage] with exact RGB channel order.
     *
     * Uses [BufferedImage.TYPE_INT_RGB] when [opaqueRgb] is true (required for
     * valid JPEG encoding via `ImageIO.write`, which otherwise fails or shifts
     * channels on alpha images) and [BufferedImage.TYPE_INT_ARGB] when false.
     */
    fun flipRgbaRowsToBufferedImage(
        rgbaBottomUp: ByteArray,
        width: Int,
        height: Int,
        opaqueRgb: Boolean = true,
    ): BufferedImage {
        require(width > 0 && height > 0) { "Snapshot dimensions must be positive, got ${width}x$height" }
        val expected = width * height * 4
        require(rgbaBottomUp.size >= expected) {
            "Snapshot buffer too small: expected at least $expected bytes for ${width}x$height RGBA, got ${rgbaBottomUp.size}"
        }
        val imageType = if (opaqueRgb) BufferedImage.TYPE_INT_RGB else BufferedImage.TYPE_INT_ARGB
        val img = BufferedImage(width, height, imageType)
        val rowPixels = IntArray(width)
        val rowStride = width * 4
        for (y in 0 until height) {
            val srcRow = (height - 1 - y) * rowStride
            for (x in 0 until width) {
                val idx = srcRow + x * 4
                val r = rgbaBottomUp[idx].toInt() and 0xFF
                val g = rgbaBottomUp[idx + 1].toInt() and 0xFF
                val b = rgbaBottomUp[idx + 2].toInt() and 0xFF
                val a = if (opaqueRgb) 0xFF else (rgbaBottomUp[idx + 3].toInt() and 0xFF)
                rowPixels[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            img.setRGB(0, y, width, 1, rowPixels, 0, width)
        }
        return img
    }

    /** Encode an upright [BufferedImage] into PNG or JPEG bytes. */
    fun encode(image: BufferedImage, format: PcSnapshotFormat): ByteArray {
        val rgbReady = if (format == PcSnapshotFormat.JPEG && image.type != BufferedImage.TYPE_INT_RGB) {
            BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { copy ->
                val g = copy.createGraphics()
                try {
                    g.drawImage(image, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        } else {
            image
        }
        val out = ByteArrayOutputStream()
        val written = ImageIO.write(rgbReady, format.imageIoFormat, out)
        require(written) { "No ImageIO writer available for format ${format.imageIoFormat}" }
        return out.toByteArray()
    }

    /** Encode [snapshot] directly to [format] bytes (performs bottom-up flip + ImageIO encode). */
    fun encodeSnapshot(snapshot: PcCapturedSnapshot, format: PcSnapshotFormat): ByteArray {
        val img = flipRgbaRowsToBufferedImage(
            rgbaBottomUp = snapshot.rgbaBottomUp,
            width = snapshot.width,
            height = snapshot.height,
            opaqueRgb = format == PcSnapshotFormat.JPEG,
        )
        return encode(img, format)
    }

    /** Write [snapshot] to [targetFile] in [format] (off-EDT / off-render-thread). */
    fun writeToFile(snapshot: PcCapturedSnapshot, format: PcSnapshotFormat, targetFile: File): File {
        val finalFile = ensureExtension(targetFile, format)
        finalFile.parentFile?.mkdirs()
        val bytes = encodeSnapshot(snapshot, format)
        finalFile.writeBytes(bytes)
        return finalFile
    }

    /** Append the format extension if [file] has no matching suffix. */
    fun ensureExtension(file: File, format: PcSnapshotFormat): File {
        val lower = file.name.lowercase()
        val matches = when (format) {
            PcSnapshotFormat.PNG -> lower.endsWith(".png")
            PcSnapshotFormat.JPEG -> lower.endsWith(".jpg") || lower.endsWith(".jpeg")
        }
        return if (matches) file else File(file.parentFile, "${file.name}.${format.extension}")
    }

    /**
     * Downscale [source] to fit within [maxWidth] x [maxHeight] while preserving aspect ratio,
     * using progressive `Graphics2D` bilinear filtering (no `Image.getScaledInstance` or
     * `MediaTracker`). Returns [source] unchanged when it already fits within the bounds.
     */
    fun scalePreviewImage(
        source: BufferedImage,
        maxWidth: Int,
        maxHeight: Int,
    ): BufferedImage {
        val safeMaxW = maxWidth.coerceAtLeast(1)
        val safeMaxH = maxHeight.coerceAtLeast(1)
        val scale = minOf(safeMaxW.toDouble() / source.width, safeMaxH.toDouble() / source.height, 1.0)
        val targetW = (source.width * scale).toInt().coerceAtLeast(1)
        val targetH = (source.height * scale).toInt().coerceAtLeast(1)
        if (targetW == source.width && targetH == source.height) {
            return source
        }
        var current = source
        var curW = source.width
        var curH = source.height
        while (curW / 2 >= targetW && curH / 2 >= targetH) {
            val nextW = (curW / 2).coerceAtLeast(targetW)
            val nextH = (curH / 2).coerceAtLeast(targetH)
            current = drawBilinearScaled(current, nextW, nextH)
            curW = nextW
            curH = nextH
        }
        return if (curW == targetW && curH == targetH) {
            current
        } else {
            drawBilinearScaled(current, targetW, targetH)
        }
    }

    private fun drawBilinearScaled(src: BufferedImage, width: Int, height: Int): BufferedImage {
        val dst = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = dst.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(src, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return dst
    }

    /** Default suggested snapshot filename with local timestamp. */
    fun defaultFileName(format: PcSnapshotFormat, epochMillis: Long = System.currentTimeMillis()): String =
        "linkpoint-snapshot-${filenameTimestamp.format(Instant.ofEpochMilli(epochMillis))}.${format.extension}"
}

/**
 * Snapshot floater panel (Firestorm / Official SL Viewer `Ctrl+Shift+S` workflow):
 * captures the live 3D viewport frame (respecting the Show HUD toggle), previews it,
 * saves PNG or JPEG to a user-selected disk path off the render and Swing event threads,
 * and exposes an Upload to Inventory action wired to [PcAssetUploadSession].
 *
 * When [uploadSession.hasUploadCapability] is false (current bridge baseline backed by
 * [UnavailablePcAssetUploadSession]), the Upload to Inventory button stays disabled with
 * an explicit status note rather than faking an upload.
 */
class SnapshotPanel(
    private val captureFrame: (includeHud: Boolean, onCaptured: (Result<PcCapturedSnapshot>) -> Unit) -> Unit,
    private val uploadSession: PcAssetUploadSession,
    private val scope: CoroutineScope,
    initialShowHud: Boolean = true,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(8, 8)) {

    val showHudCheckBox = JCheckBox(PcStrings.desktop("Show HUD"), initialShowHud)
    val formatCombo = JComboBox(PcSnapshotFormat.entries.toTypedArray())
    val captureButton = JButton(PcStrings.desktop("Refresh"))
    val saveDiskButton = JButton(PcStrings.desktop("Save to Disk…"))
    val uploadInventoryButton = JButton(PcStrings.desktop("Upload to Inventory"))
    val previewLabel = JLabel(PcStrings.desktop("Click Refresh or press Ctrl+Shift+S in the 3D view to capture a snapshot."), SwingConstants.CENTER)
    val statusLabel = JLabel()
    val uploadNoteLabel = JLabel()

    @Volatile
    private var latestSnapshot: PcCapturedSnapshot? = null

    @Volatile
    private var latestPreviewImage: BufferedImage? = null

    @Volatile
    private var busy: Boolean = false

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        preferredSize = Dimension(520, 420)

        previewLabel.preferredSize = Dimension(480, 270)
        previewLabel.border = BorderFactory.createEtchedBorder()

        val optionsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2))
        optionsRow.add(showHudCheckBox)
        optionsRow.add(JLabel(PcStrings.desktop("Format:")))
        optionsRow.add(formatCombo)
        optionsRow.add(captureButton)

        val actionsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2))
        actionsRow.add(saveDiskButton)
        actionsRow.add(uploadInventoryButton)

        val controlsBox = JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
            add(optionsRow)
            add(actionsRow)
        }

        val statusBox = JPanel(BorderLayout(2, 2)).apply {
            border = BorderFactory.createEmptyBorder(2, 6, 0, 6)
            add(statusLabel, BorderLayout.NORTH)
            add(uploadNoteLabel, BorderLayout.SOUTH)
        }

        val footerPanel = JPanel(BorderLayout(4, 4))
        footerPanel.add(controlsBox, BorderLayout.NORTH)
        footerPanel.add(statusBox, BorderLayout.SOUTH)

        add(previewLabel, BorderLayout.CENTER)
        add(footerPanel, BorderLayout.SOUTH)

        captureButton.addActionListener { requestCapture() }
        saveDiskButton.addActionListener { saveToDiskWithDialog() }
        uploadInventoryButton.addActionListener { uploadToInventory() }
        showHudCheckBox.addActionListener {
            if (latestSnapshot != null && !busy) {
                requestCapture()
            }
        }

        applyUploadCapabilityState()
    }

    /** True when the session currently advertises texture upload capability. */
    fun canUploadToInventory(): Boolean = uploadSession.hasUploadCapability()

    /** Re-evaluate Upload to Inventory enablement and status note from [uploadSession]. */
    fun refreshUploadCapabilityState() {
        val note = buildUploadCapabilityNote()
        val applyUi = {
            uploadNoteLabel.text = note
            uploadInventoryButton.toolTipText = note
            updateActionButtons()
        }
        if (SwingUtilities.isEventDispatchThread()) applyUi() else SwingUtilities.invokeLater(applyUi)
    }

    private fun applyUploadCapabilityState() {
        val note = buildUploadCapabilityNote()
        uploadNoteLabel.text = note
        uploadInventoryButton.toolTipText = note
        updateActionButtons()
    }

    private fun buildUploadCapabilityNote(): String = if (uploadSession.hasUploadCapability()) {
        PcStrings.desktop("Inventory upload ready (L$10 texture upload via NewFileAgentInventory).")
    } else {
        PcStrings.desktop("Inventory upload disabled: session lacks NewFileAgentInventory capability.")
    }

    /** Request a new 3D viewport capture using the current Show HUD setting. */
    fun requestCapture() {
        if (busy) return
        busy = true
        val includeHud = showHudCheckBox.isSelected
        val targetW = previewLabel.width.takeIf { it > 40 } ?: 480
        val targetH = previewLabel.height.takeIf { it > 40 } ?: 270
        setStatus(PcStrings.desktop("Capturing 3D viewport…"))
        updateActionButtons()
        captureFrame(includeHud) { result ->
            result.onSuccess { snapshot ->
                scope.launch(Dispatchers.IO) {
                    val preview = runCatching {
                        val fullImg = PcSnapshotCodec.flipRgbaRowsToBufferedImage(
                            rgbaBottomUp = snapshot.rgbaBottomUp,
                            width = snapshot.width,
                            height = snapshot.height,
                            opaqueRgb = true,
                        )
                        val scaled = PcSnapshotCodec.scalePreviewImage(fullImg, targetW, targetH)
                        scaled to ImageIcon(scaled)
                    }
                    SwingUtilities.invokeLater {
                        busy = false
                        preview.onSuccess { (scaledImg, icon) ->
                            latestSnapshot = snapshot
                            latestPreviewImage = scaledImg
                            applyPreviewIcon(icon)
                            val hudNote = if (snapshot.includeHud) "HUD shown" else "HUD hidden"
                            setStatus(PcStrings.desktop("Captured ${snapshot.width}×${snapshot.height} ($hudNote)."))
                        }.onFailure { err ->
                            setStatus(PcStrings.desktop("Snapshot decode failed: ${err.message ?: err.javaClass.simpleName}"))
                        }
                        updateActionButtons()
                    }
                }
            }.onFailure { err ->
                SwingUtilities.invokeLater {
                    busy = false
                    setStatus(PcStrings.desktop("Snapshot capture failed: ${err.message ?: err.javaClass.simpleName}"))
                    updateActionButtons()
                }
            }
        }
    }

    /**
     * Supply an already-captured snapshot directly (used when capturing before switching
     * tabs, or from unit tests / preview rendering).
     */
    fun acceptCapturedSnapshot(snapshot: PcCapturedSnapshot) {
        val targetW = previewLabel.width.takeIf { it > 40 } ?: 480
        val targetH = previewLabel.height.takeIf { it > 40 } ?: 270
        scope.launch(Dispatchers.IO) {
            val preview = runCatching {
                val fullImg = PcSnapshotCodec.flipRgbaRowsToBufferedImage(
                    rgbaBottomUp = snapshot.rgbaBottomUp,
                    width = snapshot.width,
                    height = snapshot.height,
                    opaqueRgb = true,
                )
                val scaled = PcSnapshotCodec.scalePreviewImage(fullImg, targetW, targetH)
                scaled to ImageIcon(scaled)
            }
            SwingUtilities.invokeLater {
                preview.onSuccess { (scaledImg, icon) ->
                    latestSnapshot = snapshot
                    latestPreviewImage = scaledImg
                    applyPreviewIcon(icon)
                    val hudNote = if (snapshot.includeHud) "HUD shown" else "HUD hidden"
                    setStatus(PcStrings.desktop("Captured ${snapshot.width}×${snapshot.height} ($hudNote)."))
                }.onFailure { err ->
                    setStatus(PcStrings.desktop("Snapshot decode failed: ${err.message ?: err.javaClass.simpleName}"))
                }
                updateActionButtons()
            }
        }
    }

    /** Save the latest captured snapshot to [targetFile] off the Swing EDT. */
    fun saveSnapshotToFile(
        targetFile: File,
        format: PcSnapshotFormat = selectedFormat(),
        onComplete: (Result<File>) -> Unit = {},
    ) {
        val snap = latestSnapshot
        if (snap == null) {
            val err = IllegalStateException("No captured snapshot available to save.")
            setStatus(PcStrings.desktop("No snapshot captured yet — click Refresh first."))
            onComplete(Result.failure(err))
            return
        }
        busy = true
        setStatus(PcStrings.desktop("Saving ${format.extension.uppercase()} snapshot…"))
        updateActionButtons()
        scope.launch(Dispatchers.IO) {
            val res = runCatching { PcSnapshotCodec.writeToFile(snap, format, targetFile) }
            SwingUtilities.invokeLater {
                busy = false
                res.onSuccess { written ->
                    setStatus(PcStrings.desktop("Saved snapshot to ${written.absolutePath}"))
                }.onFailure { err ->
                    setStatus(PcStrings.desktop("Save failed: ${err.message ?: err.javaClass.simpleName}"))
                }
                updateActionButtons()
                onComplete(res)
            }
        }
    }

    /** Upload the latest captured snapshot to inventory via [uploadSession] when supported. */
    fun uploadToInventory(onComplete: (Result<java.util.UUID>) -> Unit = {}) {
        if (!uploadSession.hasUploadCapability()) {
            val err = IllegalStateException(UnavailablePcAssetUploadSession.UNAVAILABLE_REASON)
            setStatus(PcStrings.desktop("Upload to Inventory unavailable: session does not advertise NewFileAgentInventory yet."))
            onComplete(Result.failure(err))
            return
        }
        val snap = latestSnapshot
        if (snap == null) {
            val err = IllegalStateException("No captured snapshot available to upload.")
            setStatus(PcStrings.desktop("No snapshot captured yet — click Refresh first."))
            onComplete(Result.failure(err))
            return
        }
        busy = true
        setStatus(PcStrings.desktop("Uploading snapshot to inventory…"))
        updateActionButtons()
        scope.launch(Dispatchers.IO) {
            val res = runCatching {
                val pngBytes = PcSnapshotCodec.encodeSnapshot(snap, PcSnapshotFormat.PNG)
                val name = PcSnapshotCodec.defaultFileName(PcSnapshotFormat.PNG, snap.capturedAtMs)
                    .removeSuffix(".png")
                uploadSession.uploadTexture(
                    name = name,
                    imageBytes = pngBytes,
                    description = "Snapshot from Linkpoint PC",
                )
            }
            SwingUtilities.invokeLater {
                busy = false
                res.onSuccess { assetId ->
                    setStatus(PcStrings.desktop("Uploaded snapshot to inventory (asset $assetId)."))
                }.onFailure { err ->
                    setStatus(PcStrings.desktop("Inventory upload failed: ${err.message ?: err.javaClass.simpleName}"))
                }
                updateActionButtons()
                onComplete(res)
            }
        }
    }

    fun selectedFormat(): PcSnapshotFormat =
        (formatCombo.selectedItem as? PcSnapshotFormat) ?: PcSnapshotFormat.PNG

    private fun saveToDiskWithDialog() {
        if (latestSnapshot == null) {
            setStatus(PcStrings.desktop("No snapshot captured yet — click Refresh first."))
            return
        }
        val format = selectedFormat()
        val chooser = JFileChooser().apply {
            dialogTitle = PcStrings.desktop("Save Snapshot")
            fileFilter = FileNameExtensionFilter(format.filterDescription, format.extension)
            selectedFile = File(PcSnapshotCodec.defaultFileName(format))
        }
        val choice = chooser.showSaveDialog(this)
        if (choice == JFileChooser.APPROVE_OPTION && chooser.selectedFile != null) {
            saveSnapshotToFile(chooser.selectedFile, format)
        }
    }

    private fun applyPreviewIcon(icon: ImageIcon) {
        previewLabel.icon = icon
        previewLabel.text = ""
    }

    private fun updateActionButtons() {
        val hasSnap = latestSnapshot != null
        captureButton.isEnabled = !busy
        saveDiskButton.isEnabled = !busy && hasSnap
        uploadInventoryButton.isEnabled = !busy && hasSnap && uploadSession.hasUploadCapability()
    }

    private fun setStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }
}
