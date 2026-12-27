package app.linkpoint.pc

import app.linkpoint.base.Uuid
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.win32.StdCallLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.net.URI
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * Pure, unit-testable rules for resolving per-face Shared Media (MOAP) entries, enforcing
 * `firstClickInteract`, `MediaEntry.controls` (STANDARD vs MINI), `permsControl`, and mapping
 * probed Content-Type headers into [MediaPlayback.resolvePlugin] — parity with Linkpoint Android
 * `SharedMediaSheet.kt`.
 */
object PcSharedMediaLogic {
    const val CONTROLS_STANDARD: Int = 0
    const val CONTROLS_MINI: Int = 1

    data class ResolvedMediaFace(
        val faceIndex: Int,
        val entry: MediaEntry,
        val isPickedFace: Boolean,
    )

    data class ProbeResult(
        val contentType: String?,
        val plugin: MediaPlayback.MediaPlugin,
        val blockedByGuard: Boolean = false,
        val errorMessage: String? = null,
    )

    /** Returns every face on [fullId] in [tracker] that carries a non-null [MediaEntry]. */
    fun listMediaFaces(tracker: ObjectMediaTracker, fullId: Uuid): List<Pair<Int, MediaEntry>> =
        tracker.entries(fullId).mapIndexedNotNull { index, entry ->
            entry?.let { index to it }
        }

    /**
     * Resolves the best Shared Media face for a picked prim: prefers [pickedFaceIndex] when that
     * face has a [MediaEntry], otherwise falls back to the first media face on [fullId].
     */
    fun resolveMediaFace(
        tracker: ObjectMediaTracker,
        fullId: Uuid,
        pickedFaceIndex: Int,
    ): ResolvedMediaFace? {
        val entries = tracker.entries(fullId)
        val picked = entries.getOrNull(pickedFaceIndex)
        if (picked != null) {
            return ResolvedMediaFace(pickedFaceIndex, picked, isPickedFace = true)
        }
        val first = listMediaFaces(tracker, fullId).firstOrNull() ?: return null
        return ResolvedMediaFace(first.first, first.second, isPickedFace = false)
    }

    /** Evaluates whether clicking [pickedFaceIndex] should open Shared Media directly. */
    fun shouldOpenSharedMediaOnFirstClick(
        tracker: ObjectMediaTracker,
        fullId: Uuid,
        pickedFaceIndex: Int,
        mediaImpl: MediaPlayback.MediaImplState?,
        settingAllows: Boolean = true,
    ): ResolvedMediaFace? {
        val entry = tracker.entries(fullId).getOrNull(pickedFaceIndex) ?: return null
        val shouldInteract = MediaPlayback.firstClickShouldInteract(
            focused = mediaImpl?.focused == true,
            firstClickInteract = entry.firstClickInteract,
            settingAllows = settingAllows,
        )
        return if (shouldInteract) ResolvedMediaFace(pickedFaceIndex, entry, isPickedFace = true) else null
    }

    /** True when the actor satisfies [MediaEntry.permsControl] for this media face. */
    fun canControlMedia(entry: MediaEntry, isOwner: Boolean, isGroupMember: Boolean): Boolean =
        MediaPlayback.permitsInteract(entry.permsControl, isOwner, isGroupMember)

    /** True when URL editing and Back/Forward/Home/Reload controls should be interactive. */
    fun canEditUrlOrNavigate(entry: MediaEntry, isOwner: Boolean, isGroupMember: Boolean): Boolean =
        entry.controls == CONTROLS_STANDARD && canControlMedia(entry, isOwner, isGroupMember)

    /** Active URL to display/load: live impl URL when present, else [MediaPlayback.effectiveUrl]. */
    fun activeUrlFor(entry: MediaEntry, mediaImpl: MediaPlayback.MediaImplState?): String =
        mediaImpl?.currentUrl?.takeIf { it.isNotBlank() } ?: MediaPlayback.effectiveUrl(entry)

    /** Normalizes user-typed URLs: trims whitespace and prepends `https://` when no scheme is present. */
    fun normalizeUserUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("://") ||
            trimmed.startsWith("about:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun isHttpOrHttps(url: String): Boolean {
        val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return scheme == "http" || scheme == "https"
    }

    /** True when [url] uses an allowed WebView2 navigation scheme (blocks `file://`, `javascript:`, etc.). */
    fun isAllowedWebViewScheme(url: String): Boolean {
        val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data"
    }

    /** Normalizes HLS and XHTML Content-Types so [MediaPlayback.resolvePlugin] routes them cleanly. */
    fun normalizeContentTypeForPlugin(rawContentType: String?): String? {
        if (rawContentType.isNullOrBlank()) return null
        val mime = rawContentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when (mime) {
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            -> "video/x-mpegurl"
            "application/xhtml+xml" -> "text/html"
            else -> rawContentType
        }
    }

    /** Extension heuristic used only when HEAD probing fails or returns an unknown Content-Type. */
    fun fallbackContentTypeForUrl(url: String): String? {
        if (!isHttpOrHttps(url)) return null
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m3u8") ||
                path.endsWith(".mov") || path.endsWith(".mkv") || path.endsWith(".m4v") -> "video/mp4"
            path.endsWith(".mp3") || path.endsWith(".ogg") || path.endsWith(".aac") ||
                path.endsWith(".flac") || path.endsWith(".wav") || path.endsWith(".m4a") ||
                path.endsWith(".opus") || path.endsWith(".pls") || path.endsWith(".m3u") -> "audio/mpeg"
            else -> "text/html"
        }
    }

    /** Resolves plugin using [MediaPlayback.resolvePlugin] with clean fallback for HTTP/HTTPS URLs. */
    fun resolvePluginWithFallback(url: String, rawContentType: String?): Pair<MediaPlayback.MediaPlugin, String?> {
        val normalized = normalizeContentTypeForPlugin(rawContentType)
        val direct = MediaPlayback.resolvePlugin(url, normalized)
        if (direct != MediaPlayback.MediaPlugin.UNKNOWN) return direct to normalized
        val fallback = fallbackContentTypeForUrl(url) ?: return MediaPlayback.MediaPlugin.UNKNOWN to normalized
        return MediaPlayback.resolvePlugin(url, fallback) to fallback
    }

    /**
     * Probes [url] with an SSRF-guarded HTTP `HEAD` request and resolves the target plugin
     * (`MediaPlugin.WEB` for WebView2 vs `MediaPlugin.VIDEO` for `libvlc`).
     */
    fun probeContentType(url: String): ProbeResult {
        if (url.isBlank()) {
            return ProbeResult(null, MediaPlayback.MediaPlugin.UNKNOWN)
        }
        if (!isHttpOrHttps(url)) {
            if (!isAllowedWebViewScheme(url)) {
                return ProbeResult(
                    contentType = null,
                    plugin = MediaPlayback.MediaPlugin.UNKNOWN,
                    blockedByGuard = true,
                    errorMessage = "Blocked unsupported media scheme",
                )
            }
            return ProbeResult(null, MediaPlayback.resolvePlugin(url, null))
        }
        if (!ParcelMediaHttpGuard.isPlayableHttpUrl(url)) {
            return ProbeResult(
                contentType = null,
                plugin = MediaPlayback.MediaPlugin.UNKNOWN,
                blockedByGuard = true,
                errorMessage = "Blocked private-network or loopback media URL",
            )
        }
        var rawContentType: String? = null
        try {
            val conn = ParcelMediaHttpGuard.openGuardedConnection(
                rawUrl = url,
                method = "HEAD",
                connectTimeoutMs = 6_000,
                readTimeoutMs = 6_000,
            )
            try {
                if (conn.responseCode in 200..399) {
                    rawContentType = conn.contentType
                }
            } finally {
                conn.disconnect()
            }
        } catch (blocked: BlockedMediaTargetException) {
            return ProbeResult(
                contentType = null,
                plugin = MediaPlayback.MediaPlugin.UNKNOWN,
                blockedByGuard = true,
                errorMessage = blocked.message ?: "Blocked private-network or loopback media URL",
            )
        } catch (_: Exception) {
            // Fall back to extension/web heuristic when HEAD is rejected (e.g. 405).
        }
        val (plugin, effectiveType) = resolvePluginWithFallback(url, rawContentType)
        return ProbeResult(contentType = effectiveType, plugin = plugin)
    }
}

// ---------------------------------------------------------------------------
// WebView2 runtime probe & per-grid profile binding bridge (Windows OS runtime)
// ---------------------------------------------------------------------------

internal interface WebView2LoaderNative : StdCallLibrary {
    fun GetAvailableCoreWebView2BrowserVersionString(
        browserExecutableFolder: WString?,
        versionInfo: com.sun.jna.ptr.PointerByReference,
    ): Int
}

/**
 * Probes for an app-local Fixed Version WebView2 runtime (`app/webview2` or `webview2`) and,
 * when permitted, the OS Microsoft Edge WebView2 Evergreen Runtime (`WebView2Loader.dll`).
 * Always binds a per-grid `grid_<key>` user-data folder through [PcGridWebViewStorageManager]
 * before any navigation occurs.
 */
object WebView2Runtime {
    data class ProbeResult(
        val available: Boolean,
        val version: String?,
        val message: String,
        val browserExecutableFolder: String? = null,
    )

    internal fun candidateSearchDirs(installDir: File = AppDataPaths.installDir()): List<File> =
        listOf(installDir, File(installDir, "app"), File(installDir, "runtime/bin"))

    @Volatile private var cached: ProbeResult? = null
    @Volatile internal var probeOverrideForTest: (() -> ProbeResult)? = null

    internal fun resetCache() {
        synchronized(this) {
            cached = null
        }
    }

    internal fun resetCacheForTest() {
        synchronized(this) {
            cached = null
            probeOverrideForTest = null
        }
    }

    fun candidateLoaderDirs(installDir: File = AppDataPaths.installDir()): List<File> =
        listOf(File(installDir, "app"), installDir, File(installDir, "runtime/bin")).distinct()

    fun candidateFixedVersionDirs(installDir: File = AppDataPaths.installDir()): List<File> =
        listOf(File(installDir, "app/webview2"), File(installDir, "webview2")).distinct()

    internal fun readAndFreeVersionString(
        hr: Int,
        ptr: Pointer?,
        readWideString: (Pointer) -> String? = { it.getWideString(0) },
        freeTaskMem: (Pointer) -> Unit = { p -> Ole32.INSTANCE.CoTaskMemFree(p) },
    ): String? {
        if (ptr == null) return null
        return try {
            if (hr == 0) {
                runCatching { readWideString(ptr) }.getOrNull()
            } else {
                null
            }
        } finally {
            try {
                freeTaskMem(ptr)
            } catch (_: Throwable) {
                // Ignore UnsatisfiedLinkError or COM teardown failures safely.
            }
        }
    }

    private fun queryBrowserVersion(
        loader: WebView2LoaderNative,
        browserExecutableFolder: String?,
        versionReader: (Pointer) -> String?,
        freeTaskMem: (Pointer) -> Unit,
    ): String? {
        val verRef = com.sun.jna.ptr.PointerByReference()
        val folderArg = browserExecutableFolder?.let { WString(it) }
        val hr = runCatching {
            loader.GetAvailableCoreWebView2BrowserVersionString(folderArg, verRef)
        }.getOrDefault(-1)
        return readAndFreeVersionString(
            hr = hr,
            ptr = verRef.value,
            readWideString = versionReader,
            freeTaskMem = freeTaskMem,
        )?.takeIf { it.isNotBlank() }
    }

    fun probe(): ProbeResult {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val override = probeOverrideForTest
            val result = if (override != null) override() else probeInternal()
            cached = result
            return result
        }
    }

    fun probe(
        installDir: File = AppDataPaths.installDir(),
        isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win"),
        portable: Boolean = AppDataPaths.isPortable(installDir),
        allowHostFallback: Boolean = AppConfig.load().allowPortableHostMediaFallback,
    ): ProbeResult = probeInternal(
        installDir = installDir,
        isWindows = isWindows,
        portable = portable,
        allowHostFallback = allowHostFallback,
    )

    internal fun probeInternal(
        installDir: File = AppDataPaths.installDir(),
        isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win"),
        portable: Boolean = AppDataPaths.isPortable(installDir),
        allowHostFallback: Boolean = AppConfig.load().allowPortableHostMediaFallback,
        loaderProvider: (List<File>) -> WebView2LoaderNative? = { dirs ->
            for (dir in dirs) {
                if (dir.isDirectory) {
                    runCatching { NativeLibrary.addSearchPath("WebView2Loader", dir.absolutePath) }
                }
            }
            runCatching { Native.load("WebView2Loader", WebView2LoaderNative::class.java) }.getOrNull()
        },
        versionReader: (Pointer) -> String? = { ptr -> ptr.getWideString(0) },
        freeTaskMem: (Pointer) -> Unit = { p -> Ole32.INSTANCE.CoTaskMemFree(p) },
    ): ProbeResult {
        if (!isWindows) {
            return ProbeResult(
                available = false,
                version = null,
                message = "WebView2 Runtime is available on Windows 10/11 — use Open in Browser on this platform.",
            )
        }
        val loader = loaderProvider(candidateLoaderDirs(installDir))
            ?: return ProbeResult(
                available = false,
                version = null,
                message = "Microsoft Edge WebView2 Runtime or WebView2Loader.dll not found — restore app/WebView2Loader.dll or use Open in Browser.",
            )

        // 1. Check app-local Fixed Version WebView2 folders before any host Evergreen probe.
        for (folder in candidateFixedVersionDirs(installDir)) {
            if (!folder.isDirectory) continue
            val fixedVersion = queryBrowserVersion(loader, folder.absolutePath, versionReader, freeTaskMem)
            if (!fixedVersion.isNullOrBlank()) {
                return ProbeResult(
                    available = true,
                    version = fixedVersion,
                    message = "WebView2 Fixed Version $fixedVersion ready (${folder.name})",
                    browserExecutableFolder = folder.absolutePath,
                )
            }
        }

        // 2. Gate host OS Evergreen probe in portable mode unless explicitly opted in.
        if (portable && !allowHostFallback) {
            return ProbeResult(
                available = false,
                version = null,
                message = "Portable mode: no app-local WebView2 runtime in app/webview2 — install a Fixed Version WebView2 sidecar, enable host fallback in Settings, or use Open in Browser.",
            )
        }

        // 3. Probe host OS Evergreen WebView2 Runtime.
        val evergreenVersion = queryBrowserVersion(loader, null, versionReader, freeTaskMem)
        return if (!evergreenVersion.isNullOrBlank()) {
            ProbeResult(true, evergreenVersion, "WebView2 Runtime $evergreenVersion ready")
        } else {
            ProbeResult(
                available = false,
                version = null,
                message = "Microsoft Edge WebView2 Runtime is not installed — place a Fixed Version pack in app/webview2, install Evergreen WebView2 Runtime, or use Open in Browser.",
            )
        }
    }
}

/**
 * 2D Shared Media (MOAP) dialog for Linkpoint PC.
 *
 * - Probes `Content-Type` via [PcSharedMediaLogic.probeContentType] (SSRF-guarded).
 * - Routes `text/html` to a per-grid isolated WebView2 surface (`grid_<key>` profile bound BEFORE
 *   any URL loads) with Back, Forward, Reload, Home, URL bar, and Mute controls.
 * - Routes video, audio, and HLS streams to `libvlc` embedded in an AWT [Canvas].
 * - Enforces whitelist rules, `permsInteract` / `permsControl`, and `ObjectMediaNavigate` cap posts
 *   through [MediaPlaybackSession].
 */
class PcSharedMediaDialog(
    owner: Frame?,
    private val objectId: Uuid,
    initialFaceIndex: Int,
    private val gridKey: String,
    private val tracker: ObjectMediaTracker,
    private val mediaPlayback: MediaPlaybackSession,
    private val storageManager: PcGridWebViewStorageManager,
    private val scope: CoroutineScope,
    private val isOwner: Boolean = false,
    private val isGroupMember: Boolean = false,
    private val videoBackendFactory: () -> StreamMediaBackend = { LibVlcStreamBackend(audioOnly = false) },
) : JDialog(owner, "Shared Media", false) {

    private var currentFaceIndex: Int = initialFaceIndex
    private var currentEntry: MediaEntry? = tracker.entries(objectId).getOrNull(initialFaceIndex)
    private var boundProfileName: String = storageManager.profileName(gridKey)
    private var boundProfileDir: Path? = null
    private var videoBackend: StreamMediaBackend? = null
    private var probeJob: Job? = null
    private val disposed = AtomicBoolean(false)
    private val videoGeneration = AtomicLong(0L)
    private var muted: Boolean = false
    private var volume: Int = 80
    private val history = ArrayList<String>()
    private var historyIndex: Int = -1

    private val backButton = JButton(PcStrings.desktop("Back"))
    private val forwardButton = JButton(PcStrings.desktop("Forward"))
    private val reloadButton = JButton(PcStrings.desktop("Reload"))
    private val homeButton = JButton(PcStrings.desktop("Home"))
    private val urlField = JTextField(36)
    private val goButton = JButton(PcStrings.desktop("Go"))
    private val muteButton = JButton(PcStrings.desktop("Mute"))
    private val volumeSlider = JSlider(0, 100, 80).apply { preferredSize = Dimension(90, 24) }
    private val openExternalButton = JButton(PcStrings.desktop("Open in Browser"))
    private val faceCombo = JComboBox<String>()
    private val statusLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("Ready")))
    private val profileLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("Profile: $boundProfileName")))
    private val contentHost = JPanel(BorderLayout())
    private val videoCanvas = Canvas().apply { background = Color.BLACK }
    private val surfaceMessageLabel = SwingSafeText.disableHtml(JLabel("", JLabel.CENTER))

    private val videoPlayButton = JButton(PcStrings.desktop("Play"))
    private val videoPauseButton = JButton(PcStrings.desktop("Pause"))
    private val videoStopButton = JButton(PcStrings.desktop("Stop"))
    private val videoControlBar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(videoPlayButton)
        add(videoPauseButton)
        add(videoStopButton)
        isVisible = false
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(720, 500)
        size = Dimension(880, 600)
        layout = BorderLayout(6, 6)

        // Bind per-grid WebView2 profile BEFORE any URL is loaded (Requirement 7 / guardrail).
        val (profile, dir) = storageManager.attachWebView(this, gridKey)
        boundProfileName = profile
        boundProfileDir = dir
        profileLabel.text = "Profile: $boundProfileName"

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4)).apply {
            add(backButton)
            add(forwardButton)
            add(reloadButton)
            add(homeButton)
            add(urlField)
            add(goButton)
            add(muteButton)
            add(volumeSlider)
            add(openExternalButton)
        }
        val faces = PcSharedMediaLogic.listMediaFaces(tracker, objectId)
        if (faces.size > 1) {
            for ((idx, _) in faces) faceCombo.addItem("Face $idx")
            val sel = faces.indexOfFirst { it.first == currentFaceIndex }.coerceAtLeast(0)
            faceCombo.selectedIndex = sel
            toolbar.add(faceCombo)
            faceCombo.addActionListener {
                val chosen = faces.getOrNull(faceCombo.selectedIndex) ?: return@addActionListener
                switchToFace(chosen.first, chosen.second)
            }
        }

        val topPanel = JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.CENTER)
            add(videoControlBar, BorderLayout.SOUTH)
        }
        add(topPanel, BorderLayout.NORTH)

        contentHost.border = BorderFactory.createLineBorder(Color.DARK_GRAY)
        contentHost.add(surfaceMessageLabel, BorderLayout.CENTER)
        add(contentHost, BorderLayout.CENTER)

        val footer = JPanel(BorderLayout(8, 2)).apply {
            border = BorderFactory.createEmptyBorder(2, 8, 6, 8)
            add(statusLabel, BorderLayout.CENTER)
            add(profileLabel, BorderLayout.EAST)
        }
        add(footer, BorderLayout.SOUTH)

        backButton.addActionListener { navigateHistory(-1) }
        forwardButton.addActionListener { navigateHistory(+1) }
        reloadButton.addActionListener {
            val url = urlField.text.trim()
            if (url.isNotEmpty()) navigateToUrl(url, recordHistory = false)
        }
        homeButton.addActionListener {
            val home = currentEntry?.homeUrl?.trim().orEmpty()
            if (home.isNotEmpty()) navigateToUrl(home, recordHistory = true)
        }
        goButton.addActionListener { navigateFromAddressBar() }
        urlField.addActionListener { navigateFromAddressBar() }
        muteButton.addActionListener {
            muted = !muted
            muteButton.text = if (muted) "Unmute" else "Mute"
            videoBackend?.setMuted(muted)
        }
        volumeSlider.addChangeListener {
            volume = volumeSlider.value
            videoBackend?.setVolume(volume)
        }
        openExternalButton.addActionListener { openExternalBrowser() }
        videoPlayButton.addActionListener {
            videoBackend?.setPaused(false)
            mediaPlayback.playObjectMedia(objectId, currentFaceIndex)
            statusLabel.text = "Playing video/audio stream via libvlc"
        }
        videoPauseButton.addActionListener {
            videoBackend?.setPaused(true)
            mediaPlayback.pauseObjectMedia(objectId, currentFaceIndex)
            statusLabel.text = "Paused"
        }
        videoStopButton.addActionListener {
            videoGeneration.incrementAndGet()
            videoBackend?.stop()
            mediaPlayback.stopObjectMedia(objectId, currentFaceIndex)
            statusLabel.text = "Stopped"
        }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                cleanup()
            }
        })

        val initialEntry = currentEntry
        if (initialEntry != null) {
            applyPermissions(initialEntry)
            val startUrl = PcSharedMediaLogic.activeUrlFor(initialEntry, mediaPlayback.mediaImplFor(objectId, currentFaceIndex))
            if (startUrl.isNotBlank()) {
                urlField.text = startUrl
                navigateToUrl(startUrl, recordHistory = true, enforceNavigateCap = false)
            } else {
                statusLabel.text = "This face has no media URL configured."
                surfaceMessageLabel.text = "No media URL on face $currentFaceIndex."
            }
        } else {
            statusLabel.text = "No Shared Media entry found for this object face."
            surfaceMessageLabel.text = "No Shared Media entry on face $currentFaceIndex."
        }
    }

    private fun switchToFace(faceIndex: Int, entry: MediaEntry) {
        currentFaceIndex = faceIndex
        currentEntry = entry
        applyPermissions(entry)
        val url = PcSharedMediaLogic.activeUrlFor(entry, mediaPlayback.mediaImplFor(objectId, faceIndex))
        urlField.text = url
        if (url.isNotBlank()) {
            navigateToUrl(url, recordHistory = true, enforceNavigateCap = false)
        }
    }

    private fun applyPermissions(entry: MediaEntry) {
        val canNav = PcSharedMediaLogic.canEditUrlOrNavigate(entry, isOwner, isGroupMember)
        backButton.isEnabled = canNav && historyIndex > 0
        forwardButton.isEnabled = canNav && historyIndex in 0 until (history.size - 1)
        reloadButton.isEnabled = canNav
        homeButton.isEnabled = canNav && entry.homeUrl.isNotBlank()
        urlField.isEditable = canNav
        goButton.isEnabled = canNav
    }

    private fun navigateFromAddressBar() {
        val normalized = PcSharedMediaLogic.normalizeUserUrl(urlField.text)
        if (normalized.isEmpty()) return
        navigateToUrl(normalized, recordHistory = true, enforceNavigateCap = true)
    }

    private fun navigateHistory(delta: Int) {
        val nextIdx = historyIndex + delta
        if (nextIdx !in history.indices) return
        historyIndex = nextIdx
        navigateToUrl(history[nextIdx], recordHistory = false, enforceNavigateCap = true)
    }

    internal fun navigateToUrl(
        rawUrl: String,
        recordHistory: Boolean,
        enforceNavigateCap: Boolean = true,
    ) {
        val entry = currentEntry
        if (entry == null) {
            statusLabel.text = "No media entry active."
            return
        }
        // 1. Scheme + SSRF guard BEFORE any network probe or WebView2 navigation.
        if (!PcSharedMediaLogic.isAllowedWebViewScheme(rawUrl)) {
            statusLabel.text = "Blocked unsupported URL scheme."
            return
        }
        if (PcSharedMediaLogic.isHttpOrHttps(rawUrl) && !ParcelMediaHttpGuard.isPlayableHttpUrl(rawUrl)) {
            statusLabel.text = "Blocked private-network or loopback media URL (SSRF protection)."
            return
        }

        // 2. Whitelist + interaction permission + ObjectMediaNavigate cap enforcement.
        if (enforceNavigateCap) {
            if (!MediaPlayback.isNavigationAllowed(entry, rawUrl, isOwner, isGroupMember)) {
                statusLabel.text = "Navigation blocked by object media whitelist or permissions."
                return
            }
            when (val res = mediaPlayback.onMediaLocationChanged(objectId, currentFaceIndex, rawUrl, isOwner, isGroupMember)) {
                is MediaNavigateResult.Failed -> {
                    statusLabel.text = "Navigation blocked by object media policy."
                    return
                }
                is MediaNavigateResult.BounceBack -> {
                    urlField.text = res.url
                    statusLabel.text = "Navigation blocked — bounced back to ${res.url}"
                    return
                }
                MediaNavigateResult.Allowed -> Unit
            }
        }

        urlField.text = rawUrl
        if (recordHistory) {
            while (history.size > historyIndex + 1) history.removeAt(history.lastIndex)
            history.add(rawUrl)
            historyIndex = history.lastIndex
        }
        applyPermissions(entry)
        statusLabel.text = "Probing Content-Type…"

        probeJob?.cancel()
        videoGeneration.incrementAndGet()
        probeJob = scope.launch(Dispatchers.IO) {
            val probe = PcSharedMediaLogic.probeContentType(rawUrl)
            val webView2Probe = if (!probe.blockedByGuard && probe.plugin != MediaPlayback.MediaPlugin.VIDEO) {
                WebView2Runtime.probe()
            } else {
                null
            }
            SwingUtilities.invokeLater {
                if (disposed.get()) return@invokeLater
                if (probe.blockedByGuard) {
                    statusLabel.text = probe.errorMessage ?: "Blocked non-public media target."
                    return@invokeLater
                }
                mediaPlayback.navigateObjectMedia(objectId, currentFaceIndex, rawUrl, probe.contentType)
                when (probe.plugin) {
                    MediaPlayback.MediaPlugin.VIDEO -> showVideoSurface(rawUrl, probe.contentType)
                    MediaPlayback.MediaPlugin.WEB -> showWebView2Surface(rawUrl, webView2Probe ?: WebView2Runtime.probe())
                    MediaPlayback.MediaPlugin.UNKNOWN -> showWebView2Surface(rawUrl, webView2Probe ?: WebView2Runtime.probe())
                }
            }
        }
    }

    private fun showWebView2Surface(url: String, webView2Probe: WebView2Runtime.ProbeResult) {
        videoGeneration.incrementAndGet()
        videoBackend?.stop()
        videoControlBar.isVisible = false
        contentHost.removeAll()
        if (webView2Probe.available) {
            surfaceMessageLabel.text = "WebView2 (${webView2Probe.version}) bound to $boundProfileName — $url"
            statusLabel.text = "Loaded in WebView2 ($boundProfileName · ${boundProfileDir?.toString().orEmpty()})"
        } else {
            surfaceMessageLabel.text = webView2Probe.message
            statusLabel.text = "WebView2 unavailable (${webView2Probe.message}) · Profile: $boundProfileName"
        }
        contentHost.add(surfaceMessageLabel, BorderLayout.CENTER)
        contentHost.revalidate()
        contentHost.repaint()
    }

    private fun showVideoSurface(url: String, contentType: String?) {
        if (disposed.get()) return
        val gen = videoGeneration.incrementAndGet()
        val backend = videoBackend ?: videoBackendFactory().also { videoBackend = it }
        contentHost.removeAll()
        if (!backend.isAvailable) {
            videoControlBar.isVisible = false
            val msg = backend.unavailableMessage ?: "libvlc runtime unavailable"
            surfaceMessageLabel.text = msg
            statusLabel.text = msg
            contentHost.add(surfaceMessageLabel, BorderLayout.CENTER)
            contentHost.revalidate()
            contentHost.repaint()
            return
        }
        videoControlBar.isVisible = true
        contentHost.add(videoCanvas, BorderLayout.CENTER)
        contentHost.revalidate()
        contentHost.repaint()
        val hwnd = runCatching {
            if (videoCanvas.isDisplayable) Native.getComponentID(videoCanvas) else 0L
        }.getOrDefault(0L)
        val faceIndex = currentFaceIndex
        val autoLoop = currentEntry?.autoLoop == true
        val startVolume = volume
        val startMuted = muted
        statusLabel.text = "Starting ${contentType ?: "media"} via libvlc…"
        runCatching {
            LibVlcRuntime.submitMediaTask {
                if (disposed.get() || videoGeneration.get() != gen) return@submitMediaTask
                val started = runCatching {
                    backend.play(url, startVolume, startMuted, loop = autoLoop, videoHwnd = hwnd)
                }.getOrDefault(false)
                if (disposed.get() || videoGeneration.get() != gen) {
                    if (started) runCatching { backend.stop() }
                    return@submitMediaTask
                }
                SwingUtilities.invokeLater {
                    if (disposed.get() || videoGeneration.get() != gen) {
                        if (started) runCatching { backend.stop() }
                        return@invokeLater
                    }
                    if (started) {
                        mediaPlayback.playObjectMedia(objectId, faceIndex)
                        statusLabel.text = "Streaming ${contentType ?: "media"} via libvlc"
                    } else {
                        statusLabel.text = "libvlc failed to start stream: $url"
                    }
                }
            }
        }.onFailure {
            statusLabel.text = "libvlc failed to start stream: $url"
        }
    }

    private fun openExternalBrowser() {
        val url = PcSharedMediaLogic.normalizeUserUrl(urlField.text)
        if (!PcSharedMediaLogic.isHttpOrHttps(url) || !ParcelMediaHttpGuard.isPlayableHttpUrl(url)) {
            statusLabel.text = "Blocked opening non-public or unsupported URL in external browser."
            return
        }
        runCatching {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url))
        }.onFailure { err ->
            statusLabel.text = "Unable to launch browser: ${err.message}"
        }
    }

    internal fun cleanup() {
        disposed.set(true)
        videoGeneration.incrementAndGet()
        probeJob?.cancel()
        videoBackend?.release()
        videoBackend = null
        storageManager.detachWebView(this, gridKey)
    }
}
