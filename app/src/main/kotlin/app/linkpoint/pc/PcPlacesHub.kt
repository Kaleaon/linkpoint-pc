package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.inventory.InventoryOrphans
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import java.awt.BorderLayout
import java.awt.Desktop
import java.awt.FlowLayout
import java.net.URI
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * Pure Places hub logic helpers matching Linkpoint Android's `PlacesDrawer.kt`
 * and `PlacesUiLogic`:
 * - Landmark name (63 chars) & description (127 chars) sanitization
 * - Read-only Library guards and blocked save folders (Library, Trash, Current Outfit)
 * - Favorites inventory-link resolution (`assetType == 24` -> target landmark)
 * - Hierarchical searchable landmark folder tree builder
 * - Date-bucketed teleport history (Today / Yesterday / Earlier)
 * - Per-grid Destination Guide URL resolution & HTTPS/SLurl navigation policy
 */
object PcPlacesLogic {
    const val MAX_LANDMARK_NAME_LENGTH: Int = 63
    const val MAX_LANDMARK_DESC_LENGTH: Int = 127

    const val ASSET_TYPE_LANDMARK: Int = 3
    const val ASSET_TYPE_LINK: Int = 24
    const val INV_TYPE_LANDMARK: Int = 3

    const val FT_LANDMARK: Int = InventoryOrphans.FT_LANDMARK // 3
    const val FT_TRASH: Int = 14
    const val FT_FAVORITES: Int = 23
    const val FT_CURRENT_OUTFIT: Int = 46

    const val SL_DESTINATIONS_URL: String = "https://secondlife.com/destinations"

    /** Sanitize a landmark name: strip control chars, trim, and clamp to 63 characters. */
    fun sanitizeLandmarkName(raw: String): String =
        raw.replace(Regex("[\\p{Cntrl}]+"), " ").trim().take(MAX_LANDMARK_NAME_LENGTH).trim()

    /** Sanitize a landmark description: strip control chars, trim, and clamp to 127 characters. */
    fun sanitizeLandmarkDescription(raw: String): String =
        raw.replace(Regex("[\\p{Cntrl}]+"), " ").trim().take(MAX_LANDMARK_DESC_LENGTH).trim()

    /**
     * Returns true when [folderId] belongs to the read-only grid Library tree
     * (either matching [libraryRootId], descending from it, or not descending from [state.rootId]).
     */
    fun isLibraryFolder(state: InventoryState, folderId: Uuid, libraryRootId: Uuid? = null): Boolean {
        if (libraryRootId != null && folderId == libraryRootId) return true
        val personalRoot = state.rootId
        var cur: Uuid? = folderId
        val visited = HashSet<Uuid>()
        while (cur != null && visited.add(cur)) {
            if (libraryRootId != null && cur == libraryRootId) return true
            if (personalRoot != null && cur == personalRoot) return false
            val folder = state.folders[cur] ?: break
            if (folder.name.equals("Library", ignoreCase = true) && folder.parentId == null) {
                return true
            }
            cur = folder.parentId
        }
        return personalRoot != null && folderId != personalRoot
    }

    /** Returns true when [item] sits inside the read-only grid Library tree. */
    fun isLibraryItem(state: InventoryState, item: InventoryItem, libraryRootId: Uuid? = null): Boolean =
        isLibraryFolder(state, item.parentId, libraryRootId)

    /**
     * Returns true when saving a new landmark into [folderId] must be blocked:
     * Library, Trash (`FT_TRASH = 14`), or Current Outfit (`FT_CURRENT_OUTFIT = 46`)
     * or any descendant of those folders.
     */
    fun isBlockedLandmarkSaveFolder(state: InventoryState, folderId: Uuid, libraryRootId: Uuid? = null): Boolean {
        if (isLibraryFolder(state, folderId, libraryRootId)) return true
        var cur: Uuid? = folderId
        val visited = HashSet<Uuid>()
        while (cur != null && visited.add(cur)) {
            val folder = state.folders[cur] ?: break
            if (folder.typeDefault == FT_TRASH || folder.typeDefault == FT_CURRENT_OUTFIT) {
                return true
            }
            cur = folder.parentId
        }
        return false
    }

    /**
     * Resolve an inventory link (such as an entry in the Favorites folder, `assetType == 24`)
     * to its target landmark item before editing, matching `PlacesDrawer.kt:L276-L295`.
     * Returns the item itself when it is already a real landmark.
     */
    fun resolveFavoriteLandmarkTarget(state: InventoryState, item: InventoryItem): InventoryItem {
        if (item.assetType != ASSET_TYPE_LINK) return item
        val targetId = item.assetId ?: return item
        for (list in state.items.values) {
            val match = list.firstOrNull { it.id == targetId }
            if (match != null) return match
        }
        return item
    }

    /** True when [item] is a landmark or a link to a landmark. */
    fun isLandmarkOrLink(item: InventoryItem): Boolean =
        item.assetType == ASSET_TYPE_LANDMARK ||
            (item.assetType == ASSET_TYPE_LINK && item.invType == INV_TYPE_LANDMARK)

    /** Return all personal folders eligible as targets for Save Landmark Here or Move. */
    fun writablePersonalLandmarkFolders(
        state: InventoryState,
        libraryRootId: Uuid? = null,
    ): List<InventoryFolder> {
        val landmarksRoot = state.folders.values.firstOrNull {
            it.typeDefault == FT_LANDMARK && !isLibraryFolder(state, it.id, libraryRootId)
        }
        val candidates = state.folders.values.filter { folder ->
            !isBlockedLandmarkSaveFolder(state, folder.id, libraryRootId)
        }
        return candidates.sortedWith(
            compareBy<InventoryFolder>(
                { it.id != landmarksRoot?.id },
                { it.typeDefault != FT_LANDMARK },
                { it.name.lowercase(Locale.ROOT) },
            ),
        )
    }

    /** Node in the hierarchical landmark folder tree. */
    data class LandmarkTreeNodeData(
        val folder: InventoryFolder? = null,
        val item: InventoryItem? = null,
        val isLibrary: Boolean = false,
        val children: List<LandmarkTreeNodeData> = emptyList(),
    ) {
        val isFolder: Boolean get() = folder != null
        val displayLabel: String
            get() = when {
                folder != null -> if (isLibrary) "${folder.name} [Library]" else folder.name
                item != null -> {
                    val base = item.name.ifBlank { item.id.toString() }
                    val tags = buildList {
                        if (item.assetType == ASSET_TYPE_LINK) add("Link")
                        if (isLibrary) add("Library")
                    }
                    if (tags.isEmpty()) base else "$base [${tags.joinToString(", ")}]"
                }
                else -> ""
            }
    }

    /**
     * Build a searchable hierarchical landmark folder tree from [state].
     * Includes the personal Landmarks subtree (plus Favorites if it holds landmark links)
     * and any Library folders containing landmarks (marked `isLibrary = true`).
     */
    fun buildLandmarkFolderTree(
        state: InventoryState,
        query: String = "",
        libraryRootId: Uuid? = null,
    ): List<LandmarkTreeNodeData> {
        val needle = query.trim().lowercase(Locale.ROOT)
        val roots = ArrayList<LandmarkTreeNodeData>()

        fun buildFolderNode(folder: InventoryFolder, visited: MutableSet<Uuid>): LandmarkTreeNodeData? {
            if (!visited.add(folder.id)) return null
            val isLib = isLibraryFolder(state, folder.id, libraryRootId)
            val childFolders = state.children(folder.id).mapNotNull { buildFolderNode(it, visited) }
            val landmarkItems = state.items[folder.id].orEmpty()
                .filter { isLandmarkOrLink(it) }
                .filter { item ->
                    needle.isEmpty() ||
                        item.name.lowercase(Locale.ROOT).contains(needle) ||
                        item.description.lowercase(Locale.ROOT).contains(needle) ||
                        folder.name.lowercase(Locale.ROOT).contains(needle)
                }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .map { LandmarkTreeNodeData(item = it, isLibrary = isLib) }

            val folderNameMatches = needle.isEmpty() || folder.name.lowercase(Locale.ROOT).contains(needle)
            val keepEmptyPersonalLandmarks = needle.isEmpty() && !isLib && folder.typeDefault == FT_LANDMARK
            if (childFolders.isEmpty() && landmarkItems.isEmpty() && !keepEmptyPersonalLandmarks && (!folderNameMatches || needle.isEmpty())) {
                return null
            }
            return LandmarkTreeNodeData(
                folder = folder,
                isLibrary = isLib,
                children = childFolders + landmarkItems,
            )
        }

        val personalLandmarks = state.folders.values.firstOrNull {
            it.typeDefault == FT_LANDMARK && !isLibraryFolder(state, it.id, libraryRootId)
        }
        val visited = HashSet<Uuid>()
        if (personalLandmarks != null) {
            buildFolderNode(personalLandmarks, visited)?.let { roots.add(it) }
        }
        val favoritesFolder = state.folders.values.firstOrNull {
            it.typeDefault == FT_FAVORITES && !isLibraryFolder(state, it.id, libraryRootId)
        }
        if (favoritesFolder != null) {
            buildFolderNode(favoritesFolder, visited)?.let { node ->
                if (node.children.isNotEmpty()) roots.add(node)
            }
        }
        // Include any Library landmark folders (read-only).
        val libFolders = state.folders.values.filter { f ->
            f.id !in visited && isLibraryFolder(state, f.id, libraryRootId) &&
                (f.typeDefault == FT_LANDMARK || state.items[f.id].orEmpty().any { isLandmarkOrLink(it) })
        }.sortedBy { it.name.lowercase(Locale.ROOT) }
        for (lf in libFolders) {
            buildFolderNode(lf, visited)?.let { roots.add(it) }
        }
        // Include any remaining personal folders that contain landmarks outside the Landmarks subtree.
        val otherLandmarkFolders = state.folders.values.filter { f ->
            f.id !in visited && !isLibraryFolder(state, f.id, libraryRootId) &&
                state.items[f.id].orEmpty().any { isLandmarkOrLink(it) }
        }.sortedBy { it.name.lowercase(Locale.ROOT) }
        for (of in otherLandmarkFolders) {
            buildFolderNode(of, visited)?.let { roots.add(it) }
        }
        return roots
    }

    // ---- Date-bucketed teleport history --------------------------------------------

    enum class HistoryBucket(val label: String) {
        TODAY("Today"),
        YESTERDAY("Yesterday"),
        EARLIER("Earlier"),
    }

    data class BucketedHistoryGroup(
        val bucket: HistoryBucket,
        val entries: List<TeleportLocation>,
    )

    /**
     * Group recent teleport history entries into Today, Yesterday, and Earlier buckets.
     * Entries with `timestampMs <= 0` fall into [HistoryBucket.EARLIER].
     */
    fun bucketTeleportHistory(
        entries: List<TeleportLocation>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<BucketedHistoryGroup> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val yesterday = today.minusDays(1)
        val todayList = mutableListOf<TeleportLocation>()
        val yesterdayList = mutableListOf<TeleportLocation>()
        val earlierList = mutableListOf<TeleportLocation>()

        for (entry in entries) {
            val bucket = if (entry.timestampMs <= 0L) {
                HistoryBucket.EARLIER
            } else {
                val date: LocalDate = Instant.ofEpochMilli(entry.timestampMs).atZone(zoneId).toLocalDate()
                when {
                    !date.isBefore(today) -> HistoryBucket.TODAY
                    date == yesterday -> HistoryBucket.YESTERDAY
                    else -> HistoryBucket.EARLIER
                }
            }
            when (bucket) {
                HistoryBucket.TODAY -> todayList.add(entry)
                HistoryBucket.YESTERDAY -> yesterdayList.add(entry)
                HistoryBucket.EARLIER -> earlierList.add(entry)
            }
        }
        return buildList {
            if (todayList.isNotEmpty()) add(BucketedHistoryGroup(HistoryBucket.TODAY, todayList))
            if (yesterdayList.isNotEmpty()) add(BucketedHistoryGroup(HistoryBucket.YESTERDAY, yesterdayList))
            if (earlierList.isNotEmpty()) add(BucketedHistoryGroup(HistoryBucket.EARLIER, earlierList))
        }
    }

    // ---- Destination Guide URL resolution & navigation policy ----------------------

    /**
     * Resolve the active grid's Destination Guide URL.
     * Checks login metadata first (`destination_guide_url`), then built-in Second Life
     * grids (`agni`, `aditi`). Returns `null` when no valid HTTPS Destination Guide URL
     * is configured for the grid.
     */
    fun destinationsUrlForGrid(gridKey: String, loginRaw: Map<String, Any?> = emptyMap()): String? {
        val rawUrl = (loginRaw["destination_guide_url"] ?: loginRaw["destinations_url"])?.toString()?.trim()
        if (!rawUrl.isNullOrEmpty()) {
            val validated = validateDestinationNavigationUrl(rawUrl)
            if (validated is DestinationNavigationTarget.HttpsUrl) return validated.url
        }
        return when (gridKey.trim().lowercase(Locale.ROOT)) {
            "agni", "aditi", "secondlife", "second_life" -> SL_DESTINATIONS_URL
            else -> null
        }
    }

    sealed class DestinationNavigationTarget {
        data class HttpsUrl(val url: String) : DestinationNavigationTarget()
        data class Slurl(val rawSlurl: String) : DestinationNavigationTarget()
        data class Blocked(val reason: String) : DestinationNavigationTarget()
    }

    /**
     * Restrict Destinations navigation strictly to `https://` URLs or handled SLurl
     * schemes (`secondlife://`, `hop://`). Rejects `http://`, `file://`, `javascript:`,
     * blank strings, or malformed URIs.
     */
    fun validateDestinationNavigationUrl(rawUrl: String): DestinationNavigationTarget {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return DestinationNavigationTarget.Blocked("Empty URL")
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("secondlife://") || lower.startsWith("hop://")) {
            return DestinationNavigationTarget.Slurl(trimmed)
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return DestinationNavigationTarget.Blocked("Malformed URL")
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            return DestinationNavigationTarget.Blocked("Only HTTPS URLs and SLurl links (secondlife://, hop://) are permitted.")
        }
        return DestinationNavigationTarget.HttpsUrl(trimmed)
    }
}

/**
 * Embedded Destinations Guide pane for `PcTeleportPanel`.
 *
 * - Always binds its per-grid isolated WebView2 `userDataFolder` via
 *   [PcGridWebViewStorageManager.attachWebView] BEFORE loading any URL, and
 *   detaches via [PcGridWebViewStorageManager.detachWebView] on [stop].
 * - Restricts navigation to HTTPS URLs or handled SLurl schemes (`secondlife://`, `hop://`),
 *   routing SLurl clicks directly into [onSlurlTeleport].
 * - Displays the localized `shell_grid_splash_no_destinations_guide_url_is` fallback
 *   when no Destination Guide URL is configured for the active grid.
 */
class PcDestinationsGuidePane(
    private val gridKey: String,
    private val gridLabel: String,
    private val initialUrl: String?,
    private val storageManager: PcGridWebViewStorageManager,
    private val onSlurlTeleport: (String) -> TeleportResolution,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(0, 6)) {

    private val webViewHandle = Any()
    val boundProfileName: String
    val boundProfileDir: Path
    private val webView2Probe = WebView2Runtime.probe()

    private val backButton = JButton(PcStrings.desktop("Back"))
    private val reloadButton = JButton(PcStrings.shell("shell_grid_splash_reload"))
    private val openExternalButton = JButton(PcStrings.shell("shell_grid_splash_open_in_browser"))
    private val urlField = PcAccessibleControls.accessibleTextField("Destinations URL or SLurl", columns = 26)
    private val goButton = JButton(PcStrings.desktop("Go"))
    private val profileLabel = SwingSafeText.disableHtml(JLabel(""))
    private val bodyLabel = SwingSafeText.disableHtml(JLabel("", JLabel.CENTER))
    val bodyLabelForTest: JLabel get() = bodyLabel

    private val navHistory = ArrayList<String>()
    private var navIndex = -1
    var currentUrl: String? = null
        private set

    init {
        border = BorderFactory.createEmptyBorder(4, 4, 4, 4)

        // Bind per-grid isolated WebView2 userDataFolder BEFORE loading any URL.
        val (profile, dir) = storageManager.attachWebView(webViewHandle, gridKey)
        boundProfileName = profile
        boundProfileDir = dir

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        toolbar.add(backButton)
        toolbar.add(reloadButton)
        toolbar.add(urlField)
        toolbar.add(goButton)
        toolbar.add(openExternalButton)
        add(toolbar, BorderLayout.NORTH)

        val contentBox = JPanel(BorderLayout(0, 6))
        contentBox.border = BorderFactory.createEtchedBorder()
        contentBox.add(bodyLabel, BorderLayout.CENTER)
        profileLabel.text = PcStrings.desktop("WebView2 profile: $boundProfileName")
        contentBox.add(profileLabel, BorderLayout.SOUTH)
        add(contentBox, BorderLayout.CENTER)

        backButton.isEnabled = false
        backButton.addActionListener { navigateBack() }
        reloadButton.addActionListener { currentUrl?.let { navigateTo(it, recordHistory = false) } }
        goButton.addActionListener { navigateTo(urlField.text, recordHistory = true) }
        urlField.addActionListener { navigateTo(urlField.text, recordHistory = true) }
        openExternalButton.addActionListener { openCurrentInBrowser() }

        if (initialUrl.isNullOrBlank()) {
            showNoDestinationGuideConfigured()
        } else {
            navigateTo(initialUrl, recordHistory = true)
        }
    }

    private fun showNoDestinationGuideConfigured() {
        currentUrl = null
        urlField.text = ""
        reloadButton.isEnabled = false
        openExternalButton.isEnabled = false
        bodyLabel.text = PcStrings.shell(
            "shell_grid_splash_no_destinations_guide_url_is",
            gridLabel.ifBlank { gridKey },
        )
    }

    /**
     * Navigate the Destinations pane to [rawUrl], enforcing the HTTPS/SLurl policy.
     * SLurl targets route directly into [onSlurlTeleport] without changing the web page.
     */
    fun navigateTo(rawUrl: String, recordHistory: Boolean = true): PcPlacesLogic.DestinationNavigationTarget {
        val target = PcPlacesLogic.validateDestinationNavigationUrl(rawUrl)
        when (target) {
            is PcPlacesLogic.DestinationNavigationTarget.Slurl -> {
                val res = onSlurlTeleport(target.rawSlurl)
                val msg = res.toStatusMessage()
                onStatus(msg)
            }
            is PcPlacesLogic.DestinationNavigationTarget.HttpsUrl -> {
                currentUrl = target.url
                urlField.text = target.url
                if (recordHistory) {
                    if (navIndex in 0 until navHistory.lastIndex) {
                        navHistory.subList(navIndex + 1, navHistory.size).clear()
                    }
                    if (navHistory.lastOrNull() != target.url) {
                        navHistory.add(target.url)
                    }
                    navIndex = navHistory.lastIndex
                }
                backButton.isEnabled = navIndex > 0
                reloadButton.isEnabled = true
                openExternalButton.isEnabled = true
                val hostStatus = if (webView2Probe.available) {
                    "WebView2 (${webView2Probe.version}) · ${target.url}"
                } else {
                    "${target.url} — ${webView2Probe.message}"
                }
                bodyLabel.text = hostStatus
            }
            is PcPlacesLogic.DestinationNavigationTarget.Blocked -> {
                onStatus("Blocked navigation: ${target.reason}")
            }
        }
        return target
    }

    fun navigateBack(): Boolean {
        if (navIndex <= 0) return false
        navIndex -= 1
        navigateTo(navHistory[navIndex], recordHistory = false)
        return true
    }

    private fun openCurrentInBrowser() {
        val target = currentUrl ?: return
        val validated = PcPlacesLogic.validateDestinationNavigationUrl(target)
        if (validated !is PcPlacesLogic.DestinationNavigationTarget.HttpsUrl) return
        runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(validated.url))
            }
        }.onFailure { err ->
            SwingUtilities.invokeLater {
                onStatus("Could not open browser: ${err.message ?: err.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        storageManager.detachWebView(webViewHandle, gridKey)
    }
}
