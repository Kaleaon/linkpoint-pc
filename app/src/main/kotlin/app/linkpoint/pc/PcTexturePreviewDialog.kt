package app.linkpoint.pc

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.InventoryItem
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.Timer
import javax.swing.WindowConstants

/**
 * Zoomable J2K texture preview dialog (mirror cycle 342 — Android's
 * InventoryTexturePreviewDialog, InventoryShoppingToolsUi.kt blob
 * e9572564, 608 lines).
 *
 * WINDOWS TRANSLATION: a Swing JDialog instead of a Compose
 * AlertDialog. Same behaviour: 1x/2x/4x zoom presets, drag-to-pan and
 * mouse-wheel zoom (Android's pinch/pan), checkerboard alpha toggle,
 * dimension + format line, asset-UUID line with a Copy button, Retry
 * on failure, Close to dismiss. The pixels come from
 * [textureDataToArgbPixels]; the fetch goes through the bridge's
 * [TextureFetcher] (GetTexture cap) — polled via `peek()`/`failure()`
 * on a 200 ms Swing timer, since the bridge has no `awaitTexture`
 * equivalent — with a 60 s timeout that Android's fire-and-wait load
 * does not need (its coroutine is cancelled by the dialog's disposal).
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
class PcTexturePreviewDialog(
    owner: java.awt.Window?,
    private val fetcher: TextureFetcher?,
    private val item: InventoryItem,
) : JDialog(owner, "Texture: ${item.name}", ModalityType.APPLICATION_MODAL) {

    private val zoom = PcTextureZoom()
    private val canvas = TexturePreviewCanvas()
    private val canvasLiveRegion = PcLiveRegion(canvas, preserveName = true)
    private val statusLabel = JLabel(PcStrings.desktop("Decoding J2K texture…"))
    private val infoLabel = JLabel(" ")
    private val uuidLabel = JLabel(item.assetId?.toString() ?: "No asset UUID.")
    private val copyButton = JButton(PcStrings.shell("social_profile_extras_copy_uuid"))
    private val retryButton = JButton(PcStrings.base("common.retry")).apply { isVisible = false }
    private val closeButton = JButton(PcStrings.base("common.close"))
    private val zoom1Button = JButton("1x")
    private val zoom2Button = JButton("2x")
    private val zoom4Button = JButton("4x")
    private val alphaButton = JToggleButton(PcStrings.desktop("Alpha"), true)

    private var pollTimer: Timer? = null
    private var waitedMs = 0

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(560, 560)

        canvas.preferredSize = Dimension(480, 300)
        canvas.accessibleContext.accessibleName = "Texture preview canvas"
        canvas.accessibleContext.accessibleDescription =
            "Zoomed texture preview. Use arrow keys or the pan buttons to pan, Home or Center to recenter, or drag with the mouse."
        PcAccessibleControls.bindDirectionalPan(
            component = canvas,
            actionPrefix = "texture-preview-pan",
            onStep = { dx, dy -> panBy(dx * PAN_STEP_PX, dy * PAN_STEP_PX) },
            onHome = { centerPan() },
        )
        add(canvas, BorderLayout.CENTER)

        val panControls = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        panControls.add(
            PcAccessibleControls.accessibleActionButton(
                text = "Up",
                accessibleName = "Pan up",
                accessibleDescription = "Pan the zoomed texture up",
            ) { panBy(0f, -PAN_STEP_PX) },
        )
        panControls.add(
            PcAccessibleControls.accessibleActionButton(
                text = "Down",
                accessibleName = "Pan down",
                accessibleDescription = "Pan the zoomed texture down",
            ) { panBy(0f, PAN_STEP_PX) },
        )
        panControls.add(
            PcAccessibleControls.accessibleActionButton(
                text = "Left",
                accessibleName = "Pan left",
                accessibleDescription = "Pan the zoomed texture left",
            ) { panBy(-PAN_STEP_PX, 0f) },
        )
        panControls.add(
            PcAccessibleControls.accessibleActionButton(
                text = "Right",
                accessibleName = "Pan right",
                accessibleDescription = "Pan the zoomed texture right",
            ) { panBy(PAN_STEP_PX, 0f) },
        )
        panControls.add(
            PcAccessibleControls.accessibleActionButton(
                text = "Center",
                accessibleName = "Center texture",
                accessibleDescription = "Reset texture pan to center",
            ) { centerPan() },
        )

        val controls = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        controls.add(zoom1Button)
        controls.add(zoom2Button)
        controls.add(zoom4Button)
        controls.add(alphaButton)
        controls.add(copyButton)
        controls.add(retryButton)
        controls.add(closeButton)

        val south = JPanel(BorderLayout(4, 2))
        south.add(statusLabel, BorderLayout.NORTH)
        south.add(infoLabel, BorderLayout.CENTER)
        val uuidRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        uuidRow.add(uuidLabel)
        south.add(uuidRow, BorderLayout.SOUTH)
        val buttonRows = JPanel(BorderLayout())
        buttonRows.add(panControls, BorderLayout.NORTH)
        buttonRows.add(controls, BorderLayout.SOUTH)
        val bottom = JPanel(BorderLayout())
        bottom.add(south, BorderLayout.CENTER)
        bottom.add(buttonRows, BorderLayout.SOUTH)
        add(bottom, BorderLayout.SOUTH)

        zoom1Button.addActionListener { applyPreset(1f) }
        zoom2Button.addActionListener { applyPreset(2f) }
        zoom4Button.addActionListener { applyPreset(4f) }
        alphaButton.addActionListener {
            canvas.showCheckerboard = alphaButton.isSelected
            canvas.repaint()
        }
        copyButton.addActionListener {
            val id = item.assetId?.toString() ?: return@addActionListener
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(id), null)
            copyButton.text = "Copied"
        }
        retryButton.addActionListener { startLoad() }
        closeButton.addActionListener { dispose() }

        var dragX = 0
        var dragY = 0
        canvas.isFocusable = true
        canvas.accessibleContext.accessibleName = "Texture preview canvas"
        canvas.toolTipText = "Drag or use arrow keys to pan; mouse wheel or +/- to zoom"
        canvas.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = canvas.repaint()
            override fun focusLost(e: FocusEvent) = canvas.repaint()
        })
        canvas.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                canvas.requestFocusInWindow()
                dragX = e.x
                dragY = e.y
            }
        })
        canvas.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val dx = (e.x - dragX).toFloat()
                val dy = (e.y - dragY).toFloat()
                dragX = e.x
                dragY = e.y
                zoom.applyGesture(1f, dx, dy)
                canvas.repaint()
            }
        })
        canvas.addMouseWheelListener { e: MouseWheelEvent ->
            val factor = if (e.wheelRotation < 0) 1.15f else 1f / 1.15f
            zoom.applyGesture(factor, 0f, 0f)
            canvas.repaint()
        }
        val panStep = 24f
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "tex-pan-left")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "tex-pan-right")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "tex-pan-up")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "tex-pan-down")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_PLUS, 0), "tex-zoom-in")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ADD, 0), "tex-zoom-in")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_EQUALS, 0), "tex-zoom-in")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_EQUALS, InputEvent.SHIFT_DOWN_MASK), "tex-zoom-in")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_MINUS, 0), "tex-zoom-out")
        canvas.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_SUBTRACT, 0), "tex-zoom-out")
        canvas.actionMap.put("tex-pan-left", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1f, panStep, 0f); canvas.repaint() }
        })
        canvas.actionMap.put("tex-pan-right", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1f, -panStep, 0f); canvas.repaint() }
        })
        canvas.actionMap.put("tex-pan-up", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1f, 0f, panStep); canvas.repaint() }
        })
        canvas.actionMap.put("tex-pan-down", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1f, 0f, -panStep); canvas.repaint() }
        })
        canvas.actionMap.put("tex-zoom-in", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1.15f, 0f, 0f); canvas.repaint() }
        })
        canvas.actionMap.put("tex-zoom-out", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) { zoom.applyGesture(1f / 1.15f, 0f, 0f); canvas.repaint() }
        })

        pack()
        setLocationRelativeTo(owner)
        startLoad()
    }

    private fun applyPreset(preset: Float) {
        zoom.applyPreset(preset)
        canvas.repaint()
        canvasLiveRegion.announce(
            "Zoom %.1fx, pan X=%d, Y=%d".format(zoom.zoom, zoom.panX.toInt(), zoom.panY.toInt()),
            assertive = false,
        )
    }

    private fun panBy(dx: Float, dy: Float) {
        if (zoom.zoom <= 1.01f) {
            canvasLiveRegion.announce("Zoom in (2x or 4x) to pan the texture", assertive = false)
            return
        }
        zoom.applyGesture(1f, dx, dy)
        canvas.repaint()
        canvasLiveRegion.announce(
            "Pan X=%d, Y=%d at %.1fx".format(zoom.panX.toInt(), zoom.panY.toInt(), zoom.zoom),
            assertive = false,
        )
    }

    private fun centerPan() {
        zoom.applyGesture(1f, -zoom.panX, -zoom.panY)
        canvas.repaint()
        canvasLiveRegion.announce(
            "Centered texture at %.1fx".format(zoom.zoom),
            assertive = false,
        )
    }

    companion object {
        private const val PAN_STEP_PX: Float = 24f
    }

    private fun startLoad() {
        val assetId = item.assetId
        if (assetId == null) {
            statusLabel.text = "This texture item has no asset UUID."
            retryButton.isVisible = false
            return
        }
        if (fetcher == null) {
            statusLabel.text = "No texture fetcher is wired in this build."
            retryButton.isVisible = false
            return
        }
        statusLabel.text = "Decoding J2K texture…"
        infoLabel.text = " "
        canvas.setImage(null)
        retryButton.isVisible = false
        waitedMs = 0
        fetcher.request(assetId)
        pollTimer?.stop()
        pollTimer = Timer(200) {
            waitedMs += 200
            val data = fetcher.peek(assetId)
            if (data != null) {
                pollTimer?.stop()
                showTexture(data)
                return@Timer
            }
            val failure = fetcher.failure(assetId)
            if (failure != null) {
                pollTimer?.stop()
                showError(failure.message ?: "Failed to load texture preview.")
                return@Timer
            }
            if (waitedMs >= 60_000) {
                pollTimer?.stop()
                showError("Texture download timed out.")
            }
        }.apply { isRepeats = true; start() }
    }

    private fun showTexture(data: TextureData) {
        val pixels = textureDataToArgbPixels(data)
        if (pixels == null) {
            showError("Texture image buffer was empty.")
            return
        }
        val image = BufferedImage(data.width, data.height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, data.width, data.height, pixels, 0, data.width)
        canvas.setImage(image)
        statusLabel.text = " "
        infoLabel.text = textureInfoLine(data.width, data.height, data.hasAlpha)
    }

    private fun showError(message: String) {
        statusLabel.text = message
        retryButton.isVisible = true
    }

    override fun dispose() {
        pollTimer?.stop()
        super.dispose()
    }

    /** Canvas that paints the checkerboard (when enabled) and the image with zoom + pan. */
    private inner class TexturePreviewCanvas : JPanel() {
        var showCheckerboard: Boolean = true
        private var image: BufferedImage? = null

        fun setImage(next: BufferedImage?) {
            image = next
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val img = image ?: return
            if (showCheckerboard) {
                val cell = 14
                val tileA = Color(0xE8E8E8)
                val tileB = Color(0xC8C8C8)
                var r = 0
                var y = 0
                while (y < height) {
                    var c = 0
                    var x = 0
                    while (x < width) {
                        g.color = if ((r + c) % 2 == 0) tileA else tileB
                        g.fillRect(x, y, cell, cell)
                        c++
                        x += cell
                    }
                    r++
                    y += cell
                }
            }
            val w = (img.width * zoom.zoom).toInt()
            val h = (img.height * zoom.zoom).toInt()
            val x = (width - w) / 2 + zoom.panX.toInt()
            val y = (height - h) / 2 + zoom.panY.toInt()
            g.drawImage(img, x, y, w, h, null)
        }
    }
}
