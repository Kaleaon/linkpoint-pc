package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.image.BufferedImage
import java.net.HttpURLConnection
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Interactive grid-aware Swing World Map panel:
 * - Mouse pan & wheel/button zoom (levels 1..8)
 * - Grid-aware tile loading from `mapServerUrl` ONLY (never falls back to SL Agni)
 * - Region search bar + result list
 * - Sim Info Card showing maturity/access rating, resident count, grid & local coords
 * - Live `session.teleport` launch gated on online regions (offline/water unavailable)
 */
class PcWorldMapPanel(
    private val store: PcWorldMapStore = PcWorldMapStore(),
    private val mapServerUrlProvider: () -> String? = { null },
    private val onSearchRegionRemote: ((String, (List<PcWorldMapBlock>) -> Unit) -> Unit)? = null,
    private val onTeleport: (regionName: String, x: Float, y: Float, z: Float) -> Unit = { _, _, _, _ -> },
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var viewport = PcWorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 72f, zoomLevel = 1)
    private var currentGridX: Int = 1000
    private var currentGridY: Int = 1000
    private var currentRegionName: String? = null
    private var currentAccess: Int? = null
    private var selectedTap: PcWorldMapTapResult? = null

    private val tileCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, BufferedImage>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BufferedImage>?): Boolean = size > 96
        },
    )
    private val tileInFlight = ConcurrentHashMap.newKeySet<String>()
    private val tileExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "linkpoint-worldmap-tile").apply { isDaemon = true }
    }

    private val searchField = JTextField(20).apply {
        toolTipText = PcStrings.desktop("Search region name")
    }
    private val searchButton = JButton(PcStrings.desktop("Search"))
    private val zoomInButton = JButton(PcStrings.desktop("Zoom +"))
    private val zoomOutButton = JButton(PcStrings.desktop("Zoom -"))
    private val centerButton = JButton(PcStrings.desktop("Center on Me"))
    private val tileModeLabel = JLabel(PcStrings.desktop("Map tiles: awaiting login"))

    private val searchResultsModel = DefaultListModel<PcWorldMapBlock>()
    private val searchResultsList = JList(searchResultsModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    private val simTitleLabel = JLabel(PcStrings.desktop("Select a region on the map")).apply {
        font = font.deriveFont(Font.BOLD, 13f)
    }
    private val simMetaLabel = JLabel(PcStrings.desktop("Click a tile or search a region."))
    private val simCoordsLabel = JLabel("")
    private val teleportButton = JButton(PcStrings.base("screen.teleport")).apply {
        isEnabled = false
    }

    private val canvas = WorldMapCanvas()

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        topBar.add(JLabel(PcStrings.desktop("Region:")))
        topBar.add(searchField)
        topBar.add(searchButton)
        topBar.add(zoomInButton)
        topBar.add(zoomOutButton)
        topBar.add(centerButton)
        topBar.add(tileModeLabel)
        add(topBar, BorderLayout.NORTH)

        canvas.preferredSize = Dimension(420, 320)
        add(canvas, BorderLayout.CENTER)

        // Right side: search results + Sim Info Card
        val sidePanel = JPanel(BorderLayout(0, 6))
        sidePanel.preferredSize = Dimension(240, 320)

        val resultsBox = JPanel(BorderLayout(0, 4))
        resultsBox.border = BorderFactory.createTitledBorder(PcStrings.desktop("Region Search"))
        searchResultsList.setCellRenderer { list, value, _, isSelected, _ ->
            JLabel(
                if (value != null) {
                    val status = PcWorldMapPolicy.ratingName(value.access)
                    "${value.name} (${value.x}, ${value.y}) [$status]"
                } else {
                    ""
                },
            ).apply {
                isOpaque = true
                background = if (isSelected) list.selectionBackground else list.background
                foreground = if (isSelected) list.selectionForeground else list.foreground
                border = BorderFactory.createEmptyBorder(2, 4, 2, 4)
            }
        }
        resultsBox.add(JScrollPane(searchResultsList), BorderLayout.CENTER)
        sidePanel.add(resultsBox, BorderLayout.CENTER)

        val simCard = JPanel()
        simCard.layout = BoxLayout(simCard, BoxLayout.Y_AXIS)
        simCard.border = BorderFactory.createCompoundBorder(
            BorderFactory.createTitledBorder(PcStrings.desktop("Sim Info")),
            BorderFactory.createEmptyBorder(4, 6, 6, 6),
        )
        simTitleLabel.alignmentX = LEFT_ALIGNMENT
        simMetaLabel.alignmentX = LEFT_ALIGNMENT
        simCoordsLabel.alignmentX = LEFT_ALIGNMENT
        teleportButton.alignmentX = LEFT_ALIGNMENT
        simCard.add(simTitleLabel)
        simCard.add(simMetaLabel)
        simCard.add(simCoordsLabel)
        simCard.add(teleportButton)
        sidePanel.add(simCard, BorderLayout.SOUTH)

        add(sidePanel, BorderLayout.EAST)

        searchButton.addActionListener { runRegionSearch() }
        searchField.addActionListener { runRegionSearch() }
        zoomInButton.addActionListener { adjustZoom(-1) }
        zoomOutButton.addActionListener { adjustZoom(+1) }
        centerButton.addActionListener { centerOnCurrentRegion() }
        searchResultsList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val blk = searchResultsList.selectedValue ?: return@addListSelectionListener
            focusBlock(blk)
        }
        teleportButton.addActionListener {
            val tap = selectedTap
            if (tap == null || !tap.online || tap.regionName.isBlank()) {
                onStatus(PcStrings.desktop("Selected cell is offline or water — teleport unavailable."))
                return@addActionListener
            }
            onTeleport(tap.regionName, tap.localX, tap.localY, 30f)
        }

        updateTileModeLabel()
    }

    fun stop() {
        tileExecutor.shutdownNow()
    }

    fun updateCurrentRegion(
        handle: Long,
        regionName: String?,
        access: Int? = null,
        waterHeight: Float? = null,
        nearbyCount: Int = 0,
    ) {
        if (handle != 0L) {
            val (gx, gy) = PcWorldMapPolicy.gridCoordsFromHandle(handle)
            currentGridX = gx
            currentGridY = gy
            currentRegionName = regionName
            currentAccess = access
            store.seedCurrentRegion(handle, gx, gy, regionName, access, waterHeight, nearbyCount)
            if (selectedTap == null) {
                viewport = viewport.copy(centerGridX = gx + 0.5f, centerGridY = gy + 0.5f)
            }
        }
        updateTileModeLabel()
        canvas.repaint()
    }

    fun mergeBlocks(blocks: List<PcWorldMapBlock>) {
        store.merge(blocks)
        canvas.repaint()
    }

    fun centerOnCurrentRegion() {
        viewport = viewport.copy(centerGridX = currentGridX + 0.5f, centerGridY = currentGridY + 0.5f)
        canvas.repaint()
    }

    fun focusBlock(block: PcWorldMapBlock) {
        viewport = viewport.copy(centerGridX = block.x + 0.5f, centerGridY = block.y + 0.5f)
        val tap = PcWorldMapPolicy.resolveTap(
            worldX = block.x + 0.5f,
            worldY = block.y + 0.5f,
            block = block,
            currentGridX = currentGridX,
            currentGridY = currentGridY,
            currentRegionName = currentRegionName,
            currentAccess = currentAccess,
        )
        applySelection(tap)
        canvas.repaint()
    }

    private fun adjustZoom(deltaLevel: Int) {
        val nextZoom = (viewport.zoomLevel + deltaLevel).coerceIn(1, 8)
        val nextTileSize = when (nextZoom) {
            1 -> 72f
            2 -> 56f
            3 -> 44f
            4 -> 34f
            5 -> 26f
            6 -> 20f
            7 -> 16f
            else -> 12f
        }
        viewport = viewport.copy(zoomLevel = nextZoom, tileSizePx = nextTileSize)
        canvas.repaint()
    }

    private fun runRegionSearch() {
        val query = searchField.text.trim()
        if (query.isEmpty()) {
            onStatus(PcStrings.desktop("Enter a region name to search."))
            return
        }
        val localMatches = store.searchByName(query)
        populateSearchResults(localMatches)
        val remote = onSearchRegionRemote
        if (remote != null) {
            onStatus(PcStrings.desktopFmt("Searching grid map for \"{0}\"…", query))
            remote(query) { blocks ->
                store.merge(blocks)
                SwingUtilities.invokeLater {
                    val combined = store.searchByName(query)
                    populateSearchResults(combined)
                    if (combined.isEmpty()) {
                        onStatus(PcStrings.desktopFmt("No regions found matching \"{0}\".", query))
                    } else {
                        focusBlock(combined.first())
                        onStatus(PcStrings.desktopFmt("Found {0} region(s) for \"{1}\".", combined.size, query))
                    }
                }
            }
        } else if (localMatches.isNotEmpty()) {
            focusBlock(localMatches.first())
            onStatus(PcStrings.desktopFmt("Found {0} cached region(s).", localMatches.size))
        } else {
            onStatus(PcStrings.desktopFmt("No cached region matches \"{0}\".", query))
        }
    }

    private fun populateSearchResults(blocks: List<PcWorldMapBlock>) {
        searchResultsModel.clear()
        for (b in blocks) searchResultsModel.addElement(b)
    }

    private fun applySelection(tap: PcWorldMapTapResult) {
        selectedTap = tap
        if (tap.online) {
            val rating = PcWorldMapPolicy.ratingName(tap.access)
            simTitleLabel.text = tap.regionName
            simMetaLabel.text = "Rating: $rating · Residents: ${tap.agents} · Water: ${tap.waterHeight}m"
            simCoordsLabel.text = "Grid (${tap.gridX}, ${tap.gridY}) · Local (${tap.localX.toInt()}, ${tap.localY.toInt()}, 30)"
            teleportButton.isEnabled = true
        } else {
            val rating = PcWorldMapPolicy.ratingName(tap.access ?: 255)
            simTitleLabel.text = if (tap.regionName.isNotBlank()) "${tap.regionName} ($rating)" else "Offline / Water"
            simMetaLabel.text = PcStrings.desktop("Teleport unavailable for offline or water cells.")
            simCoordsLabel.text = "Grid (${tap.gridX}, ${tap.gridY})"
            teleportButton.isEnabled = false
        }
    }

    private fun updateTileModeLabel() {
        val baseUrl = PcWorldMapPolicy.sanitizeMapServerBase(mapServerUrlProvider())
        tileModeLabel.text = if (baseUrl != null) {
            PcStrings.desktopFmt("Tiles: {0}", baseUrl.substringAfter("://").substringBefore('/'))
        } else {
            PcStrings.desktop("Grid vector mode (no map-server-url)")
        }
    }

    private fun requestTileAsync(url: String) {
        if (tileCache.containsKey(url) || !tileInFlight.add(url)) return
        runCatching {
            tileExecutor.submit {
                try {
                    val conn = URI(url).toURL().openConnection() as HttpURLConnection
                    conn.connectTimeout = 4000
                    conn.readTimeout = 4000
                    conn.requestMethod = "GET"
                    if (conn.responseCode == 200) {
                        conn.inputStream.use { stream ->
                            val img = ImageIO.read(stream)
                            if (img != null) {
                                tileCache[url] = img
                                SwingUtilities.invokeLater { canvas.repaint() }
                            }
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                    // Best-effort tile imagery; grid cells render cleanly without tiles.
                } finally {
                    tileInFlight.remove(url)
                }
            }
        }
    }

    private inner class WorldMapCanvas : JPanel() {
        private var dragLast: Point? = null
        private var dragged = false

        init {
            background = MINIMAP_WATER_COLOR
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    dragLast = e.point
                    dragged = false
                }

                override fun mouseReleased(e: MouseEvent) {
                    if (!dragged) {
                        val (wx, wy) = PcWorldMapPolicy.screenToGrid(
                            viewport,
                            e.x.toFloat(),
                            e.y.toFloat(),
                            width.toFloat(),
                            height.toFloat(),
                        )
                        val gx = floor(wx.toDouble()).toInt()
                        val gy = floor(wy.toDouble()).toInt()
                        val block = store.blockAt(gx, gy)
                        val tap = PcWorldMapPolicy.resolveTap(
                            worldX = wx,
                            worldY = wy,
                            block = block,
                            currentGridX = currentGridX,
                            currentGridY = currentGridY,
                            currentRegionName = currentRegionName,
                            currentAccess = currentAccess,
                        )
                        applySelection(tap)
                        repaint()
                    }
                    dragLast = null
                }
            })
            addMouseMotionListener(object : MouseMotionAdapter() {
                override fun mouseDragged(e: MouseEvent) {
                    val prev = dragLast ?: return
                    val dx = (e.x - prev.x).toFloat()
                    val dy = (e.y - prev.y).toFloat()
                    if (dx != 0f || dy != 0f) {
                        dragged = true
                        viewport = PcWorldMapPolicy.panByPixels(viewport, dx, dy)
                        dragLast = e.point
                        repaint()
                    }
                }
            })
            addMouseWheelListener { e ->
                adjustZoom(if (e.wheelRotation > 0) +1 else -1)
            }
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val g2 = g as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val (minWx, maxWy) = PcWorldMapPolicy.screenToGrid(viewport, 0f, 0f, w, h)
            val (maxWx, minWy) = PcWorldMapPolicy.screenToGrid(viewport, w, h, w, h)

            val minGx = floor(minWx.toDouble()).toInt().coerceAtLeast(0)
            val maxGx = ceil(maxWx.toDouble()).toInt().coerceAtMost(65535)
            val minGy = floor(minWy.toDouble()).toInt().coerceAtLeast(0)
            val maxGy = ceil(maxWy.toDouble()).toInt().coerceAtMost(65535)

            val blocks = store.snapshot()
            val mapServerUrl = mapServerUrlProvider()
            val tilePx = viewport.tileSizePx.toInt().coerceAtLeast(4)

            for (gx in minGx..maxGx) {
                for (gy in minGy..maxGy) {
                    val (sx, syBottom) = PcWorldMapPolicy.gridToScreen(viewport, gx.toFloat(), gy.toFloat(), w, h)
                    val x0 = sx.toInt()
                    val y0 = (syBottom - viewport.tileSizePx).toInt()
                    val blk = blocks[gx to gy]
                    val isCurrent = gx == currentGridX && gy == currentGridY

                    val tileUrl = PcWorldMapPolicy.resolveTileUrl(gx, gy, mapServerUrl, viewport.zoomLevel)
                    val cachedTile = tileUrl?.let { tileCache[it] }
                    if (cachedTile != null) {
                        g2.drawImage(cachedTile, x0, y0, tilePx, tilePx, null)
                    } else {
                        if (tileUrl != null) requestTileAsync(tileUrl)
                        g2.color = when {
                            isCurrent -> Color(0x2B, 0x6C, 0xB0)
                            PcWorldMapPolicy.isBlockOnline(blk) -> when (blk?.access) {
                                42 -> Color(0x6B, 0x3A, 0x52)
                                21 -> Color(0x3B, 0x62, 0x4A)
                                else -> Color(0x2E, 0x5B, 0x3E)
                            }
                            blk?.access == 254 -> Color(0x4A, 0x34, 0x34)
                            else -> Color(0x16, 0x30, 0x4E)
                        }
                        g2.fillRect(x0, y0, tilePx, tilePx)
                    }

                    g2.color = Color(255, 255, 255, 45)
                    g2.drawRect(x0, y0, tilePx, tilePx)

                    if (tilePx >= 36 && (blk != null || isCurrent)) {
                        val label = blk?.name?.ifBlank { null } ?: currentRegionName ?: "$gx,$gy"
                        g2.color = Color.WHITE
                        g2.font = font.deriveFont(if (isCurrent) Font.BOLD else Font.PLAIN, 10f)
                        g2.drawString(label.take(12), x0 + 4, y0 + 14)
                        if (blk != null && blk.agents > 0) {
                            g2.color = Color(0x90, 0xEE, 0x90)
                            g2.drawString("${blk.agents}", x0 + 4, y0 + tilePx - 6)
                        }
                    }

                    val sel = selectedTap
                    if (sel != null && sel.gridX == gx && sel.gridY == gy) {
                        g2.color = if (sel.online) Color(0xFF, 0xD1, 0x66) else Color(0xEF, 0x47, 0x6F)
                        g2.drawRect(x0 + 1, y0 + 1, tilePx - 2, tilePx - 2)
                        g2.drawRect(x0 + 2, y0 + 2, tilePx - 4, tilePx - 4)
                    }
                }
            }
        }
    }
}
