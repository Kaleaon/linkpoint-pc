package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.base.systemLanguage
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.im.ChatHistoryProtocol
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.JoinFlow
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.macro.MacroSettings
import app.linkpoint.core.macro.MacroSource
import app.linkpoint.core.mode.ViewerMode
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.GroupRole
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.mute.MuteFlags
import app.linkpoint.core.names.PeopleHit
import app.linkpoint.core.net.GroupRoleChange
import app.linkpoint.core.net.Http
import app.linkpoint.core.render.RenderSettings
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.pc.layout.LpLayoutModel
import app.linkpoint.pc.layout.LpPanelCategory
import app.linkpoint.pc.layout.LpViewport
import app.linkpoint.pc.layout.swing.PcCategorizedTabs
import app.linkpoint.pc.layout.swing.PcCommandPaletteCommand
import app.linkpoint.pc.layout.swing.PcCommandPaletteDialog
import app.linkpoint.pc.layout.swing.PcDockedLayoutSaver
import app.linkpoint.pc.layout.swing.PcDockedSessionWindow
import app.linkpoint.pc.layout.swing.PcExitGuard
import app.linkpoint.pc.layout.swing.PcSessionMenuBar
import app.linkpoint.pc.layout.swing.PcSessionShellActions
import app.linkpoint.pc.layout.swing.PcSessionShortcuts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Point
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.*
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

/**
 * Linkpoint PC — Milestone 1+2 bridge app.
 *
 * A small Swing front-end over the linkpoint-base core (the same core code the
 * Android app uses): a login window (grid picker, MFA prompt-and-retry) and a
 * session window with local chat, IM conversations, friends with live
 * presence, nearby people, pending offers (friend requests and teleport
 * lures), groups, and the L$ balance. This is a functional bridge that runs
 * on Windows today; the native C++ / WinUI 3 shell in this repo remains the
 * destination and replaces it milestone by milestone.
 *
 * The password is held only in memory for the duration of a login call; the
 * core hashes it before anything goes on the wire, and nothing here stores or
 * logs it.
 */

val LOCAL_GRID = Grid("local", "Local OpenSim (127.0.0.1:9000)", "http://127.0.0.1:9000/")
const val CUSTOM_LABEL = "Custom grid URI…"
// O3 login screen spec §2 item 3: Aditi + Kitely join the picker —
// the base already carries all four grids (Grid.ALL); the order is
// Agni / Aditi / OSgrid / Kitely / Local grid / + CUSTOM.
val PICKER_GRIDS = listOf(Grid.AGNI, Grid.ADITI, Grid.OSGRID, Grid.KITELY, LOCAL_GRID)

/** Plain-language login screen title (Focused Utility -> Essential). */
const val LOGIN_SCREEN_TITLE = "Sign in to Linkpoint"

/** The login form's centred-column cap (O3 spec §4/§7): at any
 *  window size the form column never stretches past ~480 px; at
 *  smaller sizes it takes the full width. Pure, so the selftest can
 *  pin the fullscreen-capable rule without a window. */
fun loginFormColumnWidth(viewportWidth: Int): Int =
    viewportWidth.coerceIn(0, 480)

/** Clamp a packed login-window size to usable screen bounds so the full form
 *  displays without clipping on normal screens and stays inside the visible
 *  work area (with vertical scrolling) on low-res or high-DPI screens. Pure,
 *  so the selftest can pin the clamping rule without a window. */
fun clampedLoginWindowSize(
    packedWidth: Int,
    packedHeight: Int,
    usableWidth: Int,
    usableHeight: Int,
): Dimension {
    val w = if (usableWidth > 0) packedWidth.coerceIn(1, usableWidth) else packedWidth.coerceAtLeast(1)
    val h = if (usableHeight > 0) packedHeight.coerceIn(1, usableHeight) else packedHeight.coerceAtLeast(1)
    return Dimension(w, h)
}

/** Clamp the packed login window dimensions to the usable screen bounds
 *  so the window opens sized to its content without overflowing smaller
 *  displays. Pure, so the selftest can pin it without a window. */
fun clampLoginWindowSize(
    packedWidth: Int,
    packedHeight: Int,
    usableScreenWidth: Int,
    usableScreenHeight: Int,
): Dimension {
    val maxW = (usableScreenWidth * 0.92).toInt().coerceAtLeast(360)
    val maxH = (usableScreenHeight * 0.90).toInt().coerceAtLeast(320)
    val minW = minOf(460, maxW)
    val w = packedWidth.coerceIn(minW, maxW)
    val h = packedHeight.coerceIn(320, maxH)
    return Dimension(w, h)
}

/** Whether the Saved profile row should be shown above Avatar name. */
fun shouldShowLoginProfileRow(profiles: List<PcLoginProfile>): Boolean =
    profiles.isNotEmpty()

/** Whether the collapsible Advanced options panel should auto-expand. */
fun shouldAutoExpandLoginAdvanced(
    startMode: PcStartMode,
    hasExternalSlurl: Boolean,
): Boolean = startMode == PcStartMode.CUSTOM || hasExternalSlurl

/** Login button enabled rule: always clickable while idle so unaccepted
 *  ToS is guided inline on click instead of silently disabling Log in. */
fun isLoginButtonEnabled(loginWorking: Boolean): Boolean = !loginWorking

/** Concise inline Terms of Service guidance shown on the login status line. */
fun loginTosGuidanceLine(grid: Grid): String =
    "Accept ${grid.label}'s Terms of Service above to log in."

/** Resolve the login form's initial start location in precedence order:
 *  valid external `--slurl` > preselected saved profile > persisted config. */
fun resolveInitialLoginStart(
    configStart: String,
    preselectProfileStart: String?,
    externalSlurl: String?,
): String {
    val external = externalSlurl?.let { PcSlurlParser.parseUrl(it)?.toStartLocationUri() }
    if (external != null) return external
    if (!preselectProfileStart.isNullOrBlank()) return preselectProfileStart
    return configStart
}

/** Specific reason a login submission failed client-side validation. */
enum class PcLoginValidationError {
    MISSING_CREDENTIALS,
    TOS_NOT_ACCEPTED,
    INVALID_START_LOCATION,
}

/** Outcome of validating a login submission before clearing the password field
 *  or starting network login. Pure, so the selftest can verify password
 *  retention on failed validation without a window. */
sealed class PcLoginValidation {
    data class Valid(val username: String, val grid: Grid, val start: String) : PcLoginValidation()
    data class Invalid(
        val message: String,
        val assertive: Boolean,
        val reason: PcLoginValidationError,
    ) : PcLoginValidation()
}

fun validateLoginSubmission(
    usernameRaw: String,
    password: String,
    grid: Grid,
    tosAccepted: Boolean,
    startMode: PcStartMode,
    customStartText: String,
): PcLoginValidation {
    val username = usernameRaw.trim()
    if (username.isEmpty() || password.isEmpty()) {
        return PcLoginValidation.Invalid(
            message = "Enter your avatar name and password.",
            assertive = false,
            reason = PcLoginValidationError.MISSING_CREDENTIALS,
        )
    }
    if (!tosAccepted) {
        return PcLoginValidation.Invalid(
            message = loginTosGuidanceLine(grid),
            assertive = true,
            reason = PcLoginValidationError.TOS_NOT_ACCEPTED,
        )
    }
    val start = resolvePcLoginStart(startMode, customStartText)
        ?: return PcLoginValidation.Invalid(
            message = "Enter a valid region name, Region/x/y/z, or SLurl.",
            assertive = false,
            reason = PcLoginValidationError.INVALID_START_LOCATION,
        )
    return PcLoginValidation.Valid(username, grid, start)
}

/** Serialized startup modal order on [LoginWindow.show]: synchronous rollback
 *  verification first, post-crash dialog second, async auto-update check last. */
enum class PcStartupModalStep { ROLLBACK, CRASH_PROMPT, AUTO_UPDATE }

val LOGIN_STARTUP_MODAL_ORDER: List<PcStartupModalStep> = listOf(
    PcStartupModalStep.ROLLBACK,
    PcStartupModalStep.CRASH_PROMPT,
    PcStartupModalStep.AUTO_UPDATE,
)

/** Whether an automatic update gate dialog may open on the login window:
 *  never while a login is in flight and never after the frame is hidden. */
fun canShowLoginUpdatePrompt(loginWorking: Boolean, frameShowing: Boolean): Boolean =
    !loginWorking && frameShowing

/** Upsert a saved login profile by (name, gridKey) — O3 spec §6.
 *  Returns the new list; an existing entry with the same name + grid
 *  is replaced in place, a new one appends. Blank names never save.
 *  Mirror cycle 341 (SavedAccountProfiles, a60b1d1c): when [nowMs] is
 *  given (> 0) the upserted profile is stamped with it as its
 *  lastLoginMs — the caller passes the login/save instant; the load
 *  side (AppConfig.fromProperties) sorts most-recent-first. With no
 *  [nowMs] the profile keeps its own lastLoginMs, so the helper stays
 *  pure and the O3 selftest pins hold. */
fun upsertLoginProfile(
    profiles: List<PcLoginProfile>,
    profile: PcLoginProfile,
    nowMs: Long = 0L,
): List<PcLoginProfile> {
    if (profile.name.isBlank()) return profiles
    val stamped = if (nowMs > 0) profile.copy(lastLoginMs = nowMs) else profile
    val idx = profiles.indexOfFirst { it.name == stamped.name && it.gridKey == stamped.gridKey }
    return if (idx >= 0) profiles.toMutableList().also { it[idx] = stamped } else profiles + stamped
}

/** Remove the saved login profile with this exact name + gridKey. */
fun removeLoginProfile(profiles: List<PcLoginProfile>, name: String, gridKey: String): List<PcLoginProfile> =
    profiles.filterNot { it.name == name && it.gridKey == gridKey }

/**
 * Wrap the Settings form in a top-aligned JPanel inside a JScrollPane so all
 * sections remain reachable in both the 880x560 tabbed frame and the 480x360
 * docked floating dialog.
 */
internal fun createSettingsTab(settingsForm: JComponent): JPanel {
    val formWrapper = JPanel(BorderLayout()).apply {
        add(settingsForm, BorderLayout.NORTH)
    }
    val scrollPane = JScrollPane(
        formWrapper,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED,
    ).apply {
        border = BorderFactory.createEmptyBorder()
        verticalScrollBar.unitIncrement = 16
    }
    return JPanel(BorderLayout()).apply {
        add(scrollPane, BorderLayout.CENTER)
    }
}

/**
 * The Diagnostics surface's lines (modernization 2026-12-04, closes
 * bridge gap G-D1 at the surface level): everything shown is a real
 * value read from the running app, and the one surface the base does
 * not have yet — simulator statistics — is named NOT CONNECTED
 * rather than estimated (the honest-state rule; base B3.13 owns the
 * decoder). Pure, so the selftest pins the wording without a window.
 */
fun diagnosticsSummaryLines(
    version: String,
    gridKey: String,
    regionName: String,
    pendingReports: Int,
    pendingCrashes: Int,
    cacheLimitMb: Int,
    logFileName: String,
    logBytes: Long,
): List<String> = listOf(
    "Linkpoint PC v$version — Diagnostics · 5020",
    "Grid: $gridKey",
    "Region: ${regionName.ifBlank { "not connected" }}",
    "Queued bug reports: $pendingReports (crash reports: $pendingCrashes)",
    "Asset cache limit: $cacheLimitMb MB",
    "Log file: $logFileName ($logBytes bytes, rotates at 1 MiB)",
    "Simulator statistics (ping / packet loss / frame time): NOT CONNECTED — " +
        "the shared core has no SimStats surface yet, so nothing here is estimated.",
    "3D renderer: LWJGL OpenGL (bridge). The Filament/Vulkan renderer belongs to the native shell.",
)

/**
 * Pure gating state for the unexpected-disconnect modal dialog.
 *
 * Suppresses the modal during user-initiated logout / window close, ignores
 * the initial [ConnectionState.DISCONNECTED] emitted before the session begins
 * connecting, and coalesces rapid [ViewerNotice.Disconnected] +
 * [ConnectionState.DISCONNECTED] events so only a single dialog opens per
 * disconnect.
 */
class DisconnectDialogGate {
    var userInitiatedLogout: Boolean = false
        private set
    var dialogActive: Boolean = false
        private set
    private var hasBeenActiveSession: Boolean = false
    private var disconnectAlertShown: Boolean = false

    /** Record that the user deliberately logged out or closed the session window. */
    fun markUserInitiatedLogout() {
        userInitiatedLogout = true
    }

    /**
     * Observe a [ConnectionState] emission. Returns true iff the disconnect
     * modal should be opened for this transition.
     */
    fun onConnectionState(state: ConnectionState): Boolean = when (state) {
        ConnectionState.CONNECTING, ConnectionState.CONNECTED -> {
            hasBeenActiveSession = true
            disconnectAlertShown = false
            false
        }
        ConnectionState.DISCONNECTED -> {
            if (!hasBeenActiveSession || userInitiatedLogout || dialogActive || disconnectAlertShown) {
                false
            } else {
                dialogActive = true
                disconnectAlertShown = true
                true
            }
        }
        // LOGGING_OUT, RECOVERING, or any other transitional state.
        else -> false
    }

    /**
     * Observe a [ViewerNotice.Disconnected] event. Returns true iff the
     * disconnect modal should be opened.
     */
    fun onDisconnectNotice(): Boolean {
        if (userInitiatedLogout || dialogActive || disconnectAlertShown) return false
        dialogActive = true
        disconnectAlertShown = true
        return true
    }

    /** Record that the disconnect modal dialog has closed (Dismiss, Relog, or X). */
    fun onDialogClosed() {
        dialogActive = false
    }
}

fun gridForSelection(label: String?, customUrl: String): Grid = when (label) {
    CUSTOM_LABEL -> Grid("custom", "Custom grid", customUrl.trim().ifEmpty { LOCAL_GRID.loginUrl })
    else -> PICKER_GRIDS.firstOrNull { it.label == label } ?: Grid.AGNI
}

// Mirror cycle 74 — the login form's start-location control (the cycle-1
// defect, fixed: the bridge previously had no start-location control and
// always sent the "last" default). Labels in combo order; the stored
// config value ("last" / "home" / "uri:Region&x&y&z") maps back to a mode
// via [startModeForStored], the combo selection via [startModeForSelection].
val START_MODE_LABELS = arrayOf("Last location", "Home", "Custom region or SLurl")

fun startModeForStored(stored: String): PcStartMode = when {
    stored.equals("home", ignoreCase = true) -> PcStartMode.HOME
    stored.startsWith("uri:", ignoreCase = true) -> PcStartMode.CUSTOM
    else -> PcStartMode.LAST
}

fun startModeForSelection(label: String?): PcStartMode = when (label) {
    START_MODE_LABELS[PcStartMode.HOME.ordinal] -> PcStartMode.HOME
    START_MODE_LABELS[PcStartMode.CUSTOM.ordinal] -> PcStartMode.CUSTOM
    else -> PcStartMode.LAST
}

fun platformVersion(): String = "${System.getProperty("os.name")} ${System.getProperty("os.version")}".trim()

/**
 * The bridge's coroutine scope — process-lifetime, built directly in Kotlin.
 *
 * Mirror cycle 42 — linkpointMainScope() adoption: the Windows bridge does
 * NOT need the base helper (linkpoint-base f251ca87, ShellScope.kt). That
 * helper exists only for shells that cannot construct a CoroutineScope
 * themselves (the Apple shell, from Swift); its own KDoc says
 * "Android/Windows shells running Kotlin call MainScope() directly and do
 * not need this."
 *
 * Two bridge specifics, pinned here so a future edit does not "fix" them:
 * (1) This is NOT literally MainScope(): MainScope() is
 * CoroutineScope(SupervisorJob() + Dispatchers.Main), and the Swing/JVM
 * bridge has no Main dispatcher (no kotlinx-coroutines-swing) —
 * Dispatchers.Default is the honest equivalent, and every launch in the
 * bridge is already written against it. (2) This scope is NEVER cancelled:
 * it is process-lifetime and shared across logins — each login builds a
 * fresh ViewerSession on this same scope (Main.kt:497), and session teardown
 * is ViewerSession.logout() -> teardown() cancelling its own tracked jobs
 * (jobs / circuitJobs / capsJob / directorTicker) and closing the circuit,
 * never a scope cancellation. Cancelling appScope on logout would break
 * the next login's session. Per-panel scopes (Inventory / Search /
 * VoicePanel) are separate and ARE cancelled on panel stop.
 * Selftest: runSessionScopeChecks() in SelfTest.kt pins the rule.
 */
private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * Streaming cache (mirror cycle 75, C3): the asset cache manager is built
 * in [main] from `AppConfig` (total limit + bucket enables) BEFORE any
 * window opens. The base [http] client stays uncached (`UrlConnectionHttp`)
 * so `LoginClient`, `ViewerSession`, `MediaPlaybackSession`, capability
 * fetchers, and `BugReports` never persist session-scoped capability
 * payloads or authenticated responses to the shared `Cache/downloads/`
 * store. [publicCachingHttp] wraps [http] with [PcCachingHttp] for
 * explicitly public, unauthenticated callers (map tiles, playlists,
 * public web images) only.
 */
private lateinit var cacheManager: PcAssetCacheManager
private var backgroundCacheEngine: PcBackgroundAssetCacheEngine? = null
private val http: Http = PcBoundedHttp()
internal lateinit var publicCachingHttp: Http

internal const val BACKGROUND_CACHE_SHUTDOWN_FLUSH_TIMEOUT_MS: Long = 5_000L

/**
 * Flush queued background cache writes with a bounded timeout before stopping
 * [engine], so JVM shutdown drains pending writes without hanging process exit
 * even if the underlying IO dispatcher is stalled.
 */
internal fun shutdownBackgroundCacheEngine(
    engine: PcBackgroundAssetCacheEngine?,
    flushTimeoutMs: Long = BACKGROUND_CACHE_SHUTDOWN_FLUSH_TIMEOUT_MS,
) {
    if (engine == null) return
    val timeoutMs = flushTimeoutMs.coerceAtLeast(0L)
    val done = java.util.concurrent.CountDownLatch(1)
    val flushThread = Thread(
        {
            try {
                runCatching {
                    runBlocking {
                        withTimeoutOrNull(timeoutMs) {
                            engine.flushPendingWrites()
                        }
                    }
                }
            } finally {
                done.countDown()
            }
        },
        "linkpoint-cache-shutdown-flush",
    ).apply { isDaemon = true }
    try {
        flushThread.start()
        runCatching {
            if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                flushThread.interrupt()
            }
        }
    } finally {
        runCatching { engine.stop() }
    }
}

/**
 * Complete deferred startup cache indexing and then start [engine] so
 * write-behind persistence and periodic auto-purge sweeps run in production.
 */
internal fun startBackgroundCacheEngineAfterScan(
    manager: PcAssetCacheManager,
    engine: PcBackgroundAssetCacheEngine,
) {
    runCatching { manager.completeInitialScan() }
        .onFailure { AppLog.error("cache startup index failed", it) }
    runCatching { engine.start() }
        .onFailure { AppLog.error("background asset cache engine start failed", it) }
}

/**
 * Flush queued background asset cache writes before stopping [engine] so
 * application shutdown never drops pending disk writes (Trap T-C120-12).
 */
internal suspend fun shutdownBackgroundCacheEngineSuspend(
    engine: PcBackgroundAssetCacheEngine?,
    flushTimeoutMs: Long = BACKGROUND_CACHE_SHUTDOWN_FLUSH_TIMEOUT_MS,
) {
    if (engine == null) return
    runCatching {
        withTimeoutOrNull(flushTimeoutMs) {
            engine.flushPendingWrites()
        }
    }.onFailure { AppLog.error("background asset cache flush failed", it) }
    runCatching { engine.stop() }
        .onFailure { AppLog.error("background asset cache stop failed", it) }
}

/**
 * Install a voice media engine on the core's voice controller, the
 * M5.1 deferred way: the engine is created by [makeEngine] only when
 * this is called (after login, from the session window), and any
 * failure — a constructor throw, a class-init error from the native
 * library — is logged and reported as null with the controller left
 * engine-less, so voice simply stays disabled. The grid key feeds the
 * core's STUN defaults, which are Second Life hosts, so only the
 * Linden grids pass theirs through. Covered by --selftest.
 */
internal fun <E : VoiceEngine> installVoiceEngine(
    voice: VoiceController,
    gridKey: String,
    makeEngine: () -> E,
): E? {
    val engine = guarded("voice engine install") { makeEngine() } ?: return null
    voice.engine = engine
    voice.gridKey = gridKey.takeIf { it == Grid.AGNI.key || it == Grid.ADITI.key }
    return engine
}

/**
 * The first log line of every run. It carries the build's version so a
 * returned linkpoint-pc.log names the build that wrote it (Joe's 6.0.0
 * log had no version string, which made the run harder to identify).
 */
internal fun startupLogLine(): String =
    "Linkpoint PC starting (version $LINKPOINT_PC_VERSION, " +
        "os=${System.getProperty("os.name")} ${System.getProperty("os.version")}, " +
        "java=${System.getProperty("java.version")})"

internal fun raiseFrameToFront(frame: JFrame) {
    if ((frame.extendedState and java.awt.Frame.ICONIFIED) != 0) {
        frame.extendedState = frame.extendedState and java.awt.Frame.ICONIFIED.inv()
    }
    frame.isVisible = true
    frame.toFront()
    frame.requestFocus()
}

/**
 * Routes external SLURLs received via loopback IPC onto the Swing EDT to
 * whichever window (`SessionWindow` or `LoginWindow`) is currently active.
 */
internal object PcActiveSlurlRouter {
    private var activeLoginWindow: LoginWindow? = null
    private var activeSessionWindow: SessionWindow? = null
    private var queuedSlurl: String? = null

    fun attachLogin(window: LoginWindow) {
        activeLoginWindow = window
        activeSessionWindow = null
        val pending = queuedSlurl
        queuedSlurl = null
        if (pending != null) window.receiveExternalSlurl(pending)
    }

    fun detachLogin(window: LoginWindow) {
        if (activeLoginWindow === window) activeLoginWindow = null
    }

    fun attachSession(window: SessionWindow) {
        activeSessionWindow = window
        activeLoginWindow = null
        val pending = queuedSlurl
        queuedSlurl = null
        if (pending != null) window.receiveExternalSlurl(pending)
    }

    fun detachSession(window: SessionWindow) {
        if (activeSessionWindow === window) activeSessionWindow = null
    }

    fun dispatchOnEdt(rawUrl: String) {
        SwingUtilities.invokeLater {
            if (PcSlurlParser.parseUrl(rawUrl) == null) {
                AppLog.info("slurl: ignored malformed external URI on EDT")
                return@invokeLater
            }
            val sessionWin = activeSessionWindow
            val loginWin = activeLoginWindow
            when {
                sessionWin != null -> sessionWin.receiveExternalSlurl(rawUrl)
                loginWin != null -> loginWin.receiveExternalSlurl(rawUrl)
                else -> queuedSlurl = rawUrl
            }
        }
    }
}

private var ipcServer: PcLoopbackIpcServer? = null

/**
 * Deterministic, headless-safe, zero-disk-write warmup path used during
 * Windows packaging (`app/package-windows.ps1`) to record the JDK/platform
 * class list for AppCDS (`-XX:DumpLoadedClassList`). Never opens a window
 * or writes user state files.
 */
internal fun runAppCdsWarmup(): Int {
    val cfg = AppConfig()
    AppConfig.fromProperties(cfg.toProperties())
    PcPalettes.ALL.size
    PcLayoutPacks.ALL.size
    runCatching { javax.xml.parsers.DocumentBuilderFactory.newInstance() }
    runCatching { javax.net.ssl.SSLContext.getDefault() }
    runCatching { java.net.http.HttpClient.newBuilder() }
    runCatching { javax.imageio.ImageIO.getReaderFormatNames() }
    runCatching { javax.swing.UIManager.getLookAndFeelDefaults() }
    return 0
}

/**
 * Pure guard for automatic first-run HKCU protocol registration on Windows.
 * Portable launches skip auto-registration so they never leave stale absolute
 * executable paths in the host registry; explicit opt-in via CLI or Settings
 * remains available.
 */
internal fun shouldAutoRegisterProtocolsOnFirstRun(
    isWindows: Boolean = JnaWindowsRegistryBackend.isWindows,
    isPortable: Boolean = AppDataPaths.isPortable(),
    protocolAutoRegisterDone: Boolean,
): Boolean = isWindows && !isPortable && !protocolAutoRegisterDone

fun main(args: Array<String>) {
    val launchArgs = parseLaunchArgs(args)
    if (launchArgs.selftest) {
        kotlin.system.exitProcess(SelfTest.run())
    }
    if ("--benchmark" in args) {
        kotlin.system.exitProcess(Benchmark.run(args))
    }
    if ("--appcds-warmup" in args) {
        kotlin.system.exitProcess(runAppCdsWarmup())
    }
    // Pin native library & app-local temp paths before any native loader runs
    // (JNA DPAPI, LWJGL OpenGL/OpenAL/STB, WebRTC, XInput). Non-throwing by design.
    val nativeBootstrap = NativeLibraryBootstrap.initialize()
    // User-state root & one-time migration: default to app-relative <installDir>/data/
    // (or explicit override / --os-profile / read-only fallback) and consolidate any
    // flat install-root or prior OS-global PR-#60 state before AppLog, BugReports, or
    // AppConfig open any files. Non-throwing by design.
    AppDataPaths.configure(args)
    val storageResolution = AppDataPaths.activeResolution()
    val osProfileForReverseImport = if (storageResolution.mode == AppDataPaths.StorageMode.APP_RELATIVE) {
        AppDataPaths.resolveOsProfileDir()
    } else {
        null
    }
    val migrationResult = AppDataMigration.migrateIfNeeded(
        legacyDir = AppDataPaths.installDir(),
        targetDir = storageResolution.dataDir,
        osProfileDir = osProfileForReverseImport,
    )
    // Crash evidence first (M5.1): an uncaught-exception handler plus a
    // plain log file in the data folder, so a failure after the login
    // window closes is written down instead of vanishing with javaw.
    AppLog.install()
    if (nativeBootstrap.prunedStaleCount > 0) {
        AppLog.info("native bootstrap: pruned ${nativeBootstrap.prunedStaleCount} stale native temp item(s)")
    }
    when (storageResolution.mode) {
        AppDataPaths.StorageMode.OS_PROFILE_OPT_IN ->
            AppLog.info("storage: using OS profile directory (explicit opt-in)")
        AppDataPaths.StorageMode.OS_PROFILE_FALLBACK_READ_ONLY ->
            AppLog.info("storage: install directory is not writable; falling back to OS profile directory")
        else -> Unit
    }
    if (migrationResult.migratedCount > 0 || migrationResult.failedCount > 0) {
        AppLog.info(
            "data migration: status=${migrationResult.status}, " +
                "source=${migrationResult.sourceKind}, " +
                "migrated=${migrationResult.migratedCount}, " +
                "skipped=${migrationResult.skippedExistingCount}, " +
                "failed=${migrationResult.failedCount}",
        )
    }
    if (launchArgs.registerProtocols || launchArgs.unregisterProtocols) {
        val result = if (launchArgs.registerProtocols) {
            PcProtocolRegistrar.registerAll()
        } else {
            PcProtocolRegistrar.unregisterOwned()
        }
        AppLog.info("protocol cli: ${result.message}")
        println(result.message)
        if (launchArgs.unregisterProtocols && result.ok) {
            runCatching { AppConfig.load().copy(protocolAutoRegisterDone = true).save() }
        }
        kotlin.system.exitProcess(if (result.ok) 0 else 1)
    }
    // Single-instance loopback IPC handoff: if launched with a SLurl and a
    // primary instance is listening on 127.0.0.1, forward the URI with the
    // shared token and exit cleanly without opening a second window.
    val slurlArg = launchArgs.slurl
    if (slurlArg != null) {
        val fwd = PcLoopbackIpcClient.tryForward(slurlArg)
        when (fwd.status) {
            PcIpcForwardStatus.FORWARDED -> {
                AppLog.info("ipc: forwarded SLurl to running instance")
                kotlin.system.exitProcess(0)
            }
            PcIpcForwardStatus.REJECTED_INVALID -> {
                AppLog.info("ipc: running instance rejected malformed SLurl (${fwd.detail})")
                kotlin.system.exitProcess(0)
            }
            PcIpcForwardStatus.STALE_CLEANED -> {
                AppLog.info("ipc: cleaned stale lockfile (${fwd.detail}); starting as primary")
            }
            PcIpcForwardStatus.NO_INSTANCE -> Unit
        }
    }
    // Read startup configuration once and reuse the snapshot across
    // BugReports, update attempt tracking, appearance, and cache setup.
    val startupConfig = AppConfig.load()
    // Bug reporting (mirror cycle 64, Joe's order Dec 1, 2026): the
    // uncaught handler that captures + queues a report (chaining to
    // AppLog's handler), reloads the on-disk queue, and flushes on a
    // background thread. Until the Vercel endpoint deploys, flushes
    // fail and reports stay queued in bug-reports/ — capture and
    // queue work from day one.
    BugReports.install(http, startupConfig)
    // Appearance (design §7, Android parity): apply the persisted
    // colour pack × layout pack before any window opens, so the login
    // window itself is themed — Android does the same (its theme wraps
    // the login screen). Defaults: palette "ink", layout "polished".
    // O6 (pass 2): stamp the pending-update attempt counter NOW -
    // before any window exists - so a launch that dies before login
    // still counts toward the rollback offer (audit L6). No-op unless
    // an update is mid-verification.
    runCatching {
        PcUpdateAttempts.stamp(AppDataPaths.installDir(), startupConfig)
    }
    // First-run per-user HKCU protocol registration (non-portable Windows only):
    // claim unclaimed secondlife://, sl://, and hop:// handlers without admin
    // rights, never overwriting another viewer's existing registration. Portable
    // launches skip auto-registration and leave protocolAutoRegisterDone unchanged
    // so a later non-portable install can still register unclaimed schemes.
    // Dispatched off the main thread so LoginWindow opens immediately.
    if (shouldAutoRegisterProtocolsOnFirstRun(protocolAutoRegisterDone = startupConfig.protocolAutoRegisterDone)) {
        appScope.launch(Dispatchers.IO) {
            val regResult = runCatching { PcProtocolRegistrar.registerUnclaimed() }.getOrNull()
            if (regResult != null) AppLog.info("protocol: first-run — ${regResult.message}")
            runCatching { AppConfig.load().copy(protocolAutoRegisterDone = true).save() }
        }
    }
    val startupA11y = AccessibilityStore.loadSettings(startupConfig.gridKey, startupConfig.username)
    PcUiFontScale.currentScale = startupA11y.textScale
    PcTheme.apply(startupConfig.paletteKey, startupConfig.layoutKey, startupConfig.activeCustomTheme())
    // Streaming cache (mirror cycle 75, C3): build the manager from the
    // stored prefs and expose an opt-in caching wrapper for explicitly
    // public, unauthenticated callers (map tiles, playlists, public web
    // images) only. Keep `http` uncached so login, session capabilities,
    // media playback, and bug reports never write to Cache/downloads/.
    cacheManager = PcAssetCacheManager.fromConfig(startupConfig, deferInitialScan = true)
    publicCachingHttp = PcCachingHttp(http, cacheManager.downloads)
    val bgCacheEngine = PcBackgroundAssetCacheEngine(
        cacheManager = cacheManager,
        scope = appScope,
    )
    backgroundCacheEngine = bgCacheEngine
    runCatching {
        Runtime.getRuntime().addShutdownHook(
            Thread(
                { shutdownBackgroundCacheEngine(bgCacheEngine) },
                "linkpoint-cache-shutdown",
            ),
        )
    }
    appScope.launch(Dispatchers.IO) {
        startBackgroundCacheEngineAfterScan(cacheManager, bgCacheEngine)
        runCatching {
            bgCacheEngine.runMaintenanceNow(forceSweep = false)
        }.onFailure { AppLog.error("cache startup maintenance failed", it) }
    }
    AppLog.info(startupLogLine())
    // Start the single-instance loopback IPC listener on 127.0.0.1 if no
    // other live instance currently holds the lockfile.
    if (!PcLoopbackIpcClient.isLiveOrCleanStale()) {
        val server = PcLoopbackIpcServer(
            onSlurl = { rawUrl, _ -> PcActiveSlurlRouter.dispatchOnEdt(rawUrl) },
        )
        if (server.start()) {
            ipcServer = server
            AppLog.info("ipc: listening on 127.0.0.1:${server.port}")
            Runtime.getRuntime().addShutdownHook(Thread({ server.stop() }, "linkpoint-ipc-shutdown"))
        }
    }
    // Mirror cycle 74: `--slurl <url>` (or positional `secondlife://`,
    // `sl://`, `hop://`) prefills the login form's start location from an
    // external SLurl. An invalid value is reported on the form, never acted on.
    SwingUtilities.invokeLater {
        guarded("login window") { LoginWindow(slurlArg).show() }
            ?: run {
                val dir = AppDataPaths.installDir()
                val pending = PcPendingUpdate.read(dir)
                val backupDir = java.io.File(dir, PcPendingUpdate.BACKUP_DIR_NAME)
                if (canOfferPreWindowRollback(dir) && pending != null) {
                    val choice = JOptionPane.showOptionDialog(
                        null,
                        "Linkpoint $pending could not open the login window after updating.\n" +
                            "Details are in linkpoint-pc.log, next to the app.\n\n" +
                            "Roll back to the previous version kept in ${PcPendingUpdate.BACKUP_DIR_NAME}?",
                        "Linkpoint — Update failed to start",
                        JOptionPane.YES_NO_OPTION,
                        JOptionPane.ERROR_MESSAGE,
                        null,
                        arrayOf("Roll back to previous version", "Close"),
                        "Roll back to previous version",
                    )
                    if (choice == JOptionPane.YES_OPTION) {
                        if (launchRollbackScript(dir, backupDir)) {
                            AppLog.info("pre-window crash: rollback to previous version launched; exiting so it can restore the files")
                            AppConfig.flush()
                            kotlin.system.exitProcess(0)
                        } else {
                            JOptionPane.showMessageDialog(
                                null,
                                "The rollback script could not be started — nothing was changed.\nDetails are in linkpoint-pc.log.",
                                "Rollback not applied",
                                JOptionPane.ERROR_MESSAGE,
                            )
                        }
                    }
                } else {
                    JOptionPane.showMessageDialog(
                        null,
                        "Linkpoint could not open the login window.\nDetails are in linkpoint-pc.log, next to the app.",
                        "Linkpoint",
                        JOptionPane.ERROR_MESSAGE,
                    )
                }
                kotlin.system.exitProcess(1)
            }
    }
}

class LoginWindow(
    private val pendingSlurl: String? = null,
    // Mirror cycle 343 (alt switcher): a Switch from the session
    // window reopens the login form with this profile selected.
    private val preselectProfile: PcLoginProfile? = null,
    private val autoLogin: Boolean = false,
    private val credentialStore: PcCredentialStore = PcCredentialStore.shared,
    existingUpdateController: PcUpdateController? = null,
) {
    private var config = AppConfig.load().also { cfg ->
        val pref = LanguagePreferenceStore.loadPreference(cfg.gridKey, cfg.username)
        PcStrings.setLanguage(pref.language)
    }
    // Self-update (mirror cycle 76, C4): one controller per login
    // window; the session window shares this instance (passed at
    // construction) and passes it back on logout so a staged update
    // survives logout without re-downloading. Persists through the
    // config lambdas — the throttle + skip-tag live in AppConfig, so a
    // re-login inside six hours does not re-check.
    private val updateController = existingUpdateController ?: PcUpdateController(
        { config },
        { updated -> config = updated; updated.save() },
    )
    private val frame = JFrame("Linkpoint — Log in")
    private val usernameField = PcAccessibleControls.accessibleTextField("Avatar name", columns = 24)
    private val passwordField = PcAccessibleControls.accessiblePasswordField("Password", columns = 24)
    private val defaultPasswordEchoChar: Char = passwordField.echoChar.takeIf { it != 0.toChar() } ?: '\u2022'
    private val togglePasswordButton = JToggleButton(PcStrings.desktop("Show"))
    private val rememberPasswordBox = JCheckBox(PcStrings.desktop("Remember password"))
    private val gridCombo = PcAccessibleControls.accessibleComboBox("Grid", (PICKER_GRIDS.map { it.label } + CUSTOM_LABEL).toTypedArray())
    private val customUrlField = PcAccessibleControls.accessibleTextField("Custom URI", columns = 24)
    // Mirror cycle 74 — the start-location control (the cycle-1 defect,
    // fixed): Last / Home / Custom region or SLurl. The custom field
    // takes a region name, `Region/x/y/z`, or a full SLurl and is
    // validated through PcSlurlParser before any login is attempted.
    private val startCombo = PcAccessibleControls.accessibleComboBox("Start location", START_MODE_LABELS)
    private val customStartField = PcAccessibleControls.accessibleTextField("Custom start", columns = 24)
    // O3 login screen spec §3: saved profiles — a dropdown above the
    // avatar-name row ("-- Custom Profile --" first, then one entry
    // per saved profile) + SAVE PROFILE + REMOVE. Selecting a profile
    // fills name/grid/start — never the password (there is none
    // stored). SAVE PROFILE stores the form's current name + grid +
    // start; REMOVE deletes the selected profile.
    private val profileCombo = PcAccessibleControls.accessibleComboBox<String>("Saved profile")
    private val saveProfileButton = JButton(PcStrings.desktop("Save profile"))
    private val removeProfileButton = JButton(PcStrings.shell("shell_more_remove"))
    private val profileRow = JPanel(BorderLayout(4, 0))
    private lateinit var profileLabel: JLabel
    private lateinit var customUrlLabel: JLabel
    private lateinit var customStartLabel: JLabel
    private val linksRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val advancedToggleButton = JButton(PcStrings.desktop("▸ Advanced options"))
    private val advancedPanel = JPanel(GridBagLayout())
    private val advancedSaveProfileButton = JButton(PcStrings.desktop("Save profile"))
    private var advancedExpanded = false
    private var formPanel: JPanel? = null
    private var formScrollPane: JScrollPane? = null
    private var lastTosGuidanceText: String? = null
    // Mirror cycle 345 (a60b1d1c login remainder — Android's chip
    // `selected` rule): two re-entry guards for the live profile
    // derivation. [applyingProfile] is set while applySelectedProfile
    // fills the form, so the name/grid listeners do not re-derive
    // mid-fill; [syncingProfileCombo] is set while syncProfileCombo-
    // ToForm moves the dropdown, so the move does not itself trigger
    // a fill (the dropdown move is a highlight, not a pick — the
    // fill stays a tap/pick action, as on Android).
    private var applyingProfile = false
    private var syncingProfileCombo = false
    // The start string the last login attempt sent ("last" / "home" /
    // "uri:Region&x&y&z") — persisted to config on a successful login.
    private var lastStart: String = "last"
    private val statusLabel = SwingSafeText.plainLabel(" ")
    // Mirror cycle 90 (PR #12 live regions): the login status line is
    // the login live region — polite for progress/validation, assertive
    // for failures that block progress (see startLogin).
    private val loginLiveRegion = PcLiveRegion(statusLabel)
    private val loginButton = JButton(PcStrings.desktop("Log in"))
    // U-64: the LINKS row's CREATE ACCOUNT button (u64-account-creation-
    // spec.md §2). Visible ONLY on Linden system grids (hidden, never
    // greyed); disabled while busy. The bridge has no WebView2, so the
    // button opens the JoinURL in the system browser — the WinUI 3
    // modal (WebView2 child Window, 1024×768, 0.8 dim) is spec-only for
    // the native shell.
    private val createAccountButton = JButton(PcStrings.desktop("Create account"))
    // U-64 (mirror cycle 26): FORGOT PASSWORD? — same LINKS row, same
    // system-grid gate. The URL is now pinned by core
    // (JoinFlow.FORGOT_PASSWORD_URL, http as shipped in the official
    // viewer's panel_login.xml — G-U64-1 CLOSED) and opens in the
    // EXTERNAL browser, never in a floater.
    private val forgotPasswordButton = JButton(PcStrings.desktop("Forgot password?"))
    // U-60: the login window's text-mode checkbox (the secondary
    // entry point, spec §3) — checked from the same persisted value
    // the Settings tab writes; it applies to the session about to
    // start, so a user who wants text mode never has to log in to
    // 3D first to turn 3D off.
    private val textModeBox = JCheckBox(PcStrings.desktop("Text mode (no 3D view)"))
    // TPV compliance (mirror cycle 110 — Android 41e8d244): the login
    // form's Terms of Service row — a link to this grid's ToS plus the
    // explicit-acceptance checkbox. Login stays blocked until the user
    // accepts THIS grid's terms; acceptance is persisted per grid in
    // AppConfig and is the only thing that lets startLogin proceed.
    // The WinUI 3 shell owns the checkbox's native presentation; this
    // is the bridge's working gate until then.
    private val tosPanel = JPanel()
    private val tosCheckBox = JCheckBox(PcStrings.desktop("I agree to the Terms of Service of the grid I'm logging into"))
    private val tosLinkButton = JButton(PcStrings.desktop("Read the Terms of Service"))
    private val tosFallbackLabel = JLabel(" ")
    // Grid key whose critical login message has actually been shown to
    // the user this session (a `critical_message` refusal surfaces it
    // on the status line). Becomes LoginRequest.criticalRead once base
    // exposes the field — base still hardcodes read_critical = true.
    @Volatile private var criticalMessageSeenGridKey: String? = null
    // Whether a login attempt is in flight (setBusy's state, kept so
    // the ToS gate and the busy state share one login-button rule).
    private var loginWorking = false
    private val lanHandoffCoordinator = PcLanHandoffCoordinator()
    private val offlineHubButton = JButton(PcStrings.desktop("Offline Hub"))

    fun show() {
        usernameField.text = config.username
        gridCombo.selectedItem = PICKER_GRIDS.firstOrNull { it.key == config.gridKey }?.label
            ?: if (config.gridKey == "custom") CUSTOM_LABEL else Grid.AGNI.label
        customUrlField.text = config.customUrl
        // Mirror cycle 74 — start-location control (cycle-1 defect,
        // fixed): initialize from config.startLocation BEFORE applying
        // preselectProfile so a saved profile's start location survives
        // startup (and --slurl still overrides both later).
        val storedStartMode = startModeForStored(config.startLocation)
        startCombo.selectedItem = START_MODE_LABELS[storedStartMode.ordinal]
        customStartField.text = if (storedStartMode == PcStartMode.CUSTOM) {
            PcSlurlParser.parse(config.startLocation)?.toCoordinatePath()
                ?: config.startLocation.removePrefix("uri:").replace('&', '/')
        } else {
            ""
        }
        startCombo.addActionListener { updateConditionalFields() }
        gridCombo.addActionListener {
            updateConditionalFields()
            // U-64 (T17): changing the selected grid recomputes the
            // LINKS-row gate immediately — the row appears/disappears
            // with no animation and no toast.
            updateLinksRow()
            // Mirror cycle 110 (TPV): the ToS row + login-button gate
            // follow the newly selected grid's persisted acceptance.
            refreshTosRow()
            refreshLoginButton()
            // Mirror cycle 345: a grid change re-derives which saved
            // profile (if any) the form now matches — Android's chip
            // `selected` rule, live.
            syncProfileComboToForm()
        }
        createAccountButton.addActionListener { openCreateAccount() }
        forgotPasswordButton.addActionListener { openForgotPassword() }

        // O3 login screen spec §4: the form's geometry comes from the
        // active layout pack — gaps are the O1 geometry record's
        // panelGapDp, row insets follow the pack's spacingUnit. No
        // per-screen geometry table, no hardcoded hex (design §7).
        val loginPack = PcLayoutPacks.byKey(config.layoutKey)
        val loginGeometry = LpLayoutModel.geometryFor(config.layoutKey)
        // Mirror cycle 358 (a60b1d1c login headers/containers/CRT mount):
        // the pack-aware header + form container for the 4 new packs;
        // the 6 legacy chromes keep the existing title bar + bare form.
        // CRT is driven by the persisted AppConfig key (G350-4 closed
        // in cycle 353), NOT by a local default.
        val loginChrome = loginPack.navChrome
        val loginHeader = PcLoginScreen.headerFor(loginChrome, config.crtEffectsEnabled)
        val loginContainer = PcLoginScreen.containerFor(loginChrome, PcTheme.colors)
        val rowInsets = Insets(
            loginGeometry.panelGapDp / 2, loginPack.spacingUnit,
            loginGeometry.panelGapDp / 2, loginPack.spacingUnit,
        )
        val form = JPanel(GridBagLayout())
        formPanel = form
        fun addRow(target: JPanel, y: Int, label: String, field: JComponent, labelTarget: JComponent = field): JLabel =
            PcAccessibleControls.accessibleFormRow(
                container = target,
                row = y,
                labelText = label,
                field = field,
                insets = rowInsets,
                labelTarget = labelTarget,
                displayLabelText = PcTheme.headerText(label),
            )
        fun row(y: Int, label: String, field: JComponent, labelTarget: JComponent = field): JLabel =
            addRow(form, y, label, field, labelTarget = labelTarget)
        // O3 spec §3: saved profiles sit above the avatar-name row
        // when at least one profile exists; hidden on a fresh config.
        profileRow.isOpaque = false
        profileRow.add(profileCombo, BorderLayout.CENTER)
        val profileButtons = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0))
        profileButtons.isOpaque = false
        profileButtons.add(saveProfileButton)
        profileButtons.add(removeProfileButton)
        profileRow.add(profileButtons, BorderLayout.EAST)
        togglePasswordButton.toolTipText = PcStrings.desktop("Show password")
        togglePasswordButton.accessibleContext.accessibleName = PcStrings.desktop("Show password")
        togglePasswordButton.addActionListener {
            val reveal = togglePasswordButton.isSelected
            passwordField.echoChar = if (reveal) 0.toChar() else defaultPasswordEchoChar
            togglePasswordButton.text = if (reveal) PcStrings.desktop("Hide") else PcStrings.desktop("Show")
            val tip = if (reveal) PcStrings.desktop("Hide password") else PcStrings.desktop("Show password")
            togglePasswordButton.toolTipText = tip
            togglePasswordButton.accessibleContext.accessibleName = tip
        }
        PcAccessibleControls.styleControlRow(
            rememberPasswordBox,
            "Remember password. Encrypts password with Windows DPAPI for this Windows user",
            "Encrypts password with Windows DPAPI",
        )
        rememberPasswordBox.isEnabled = credentialStore.isAvailable
        if (!credentialStore.isAvailable) {
            rememberPasswordBox.isSelected = false
            rememberPasswordBox.toolTipText = PcStrings.desktop("Remembering passwords requires Windows DPAPI")
        }
        refreshProfileCombo()
        // Mirror cycle 343 (alt switcher): preselect the profile the
        // session window's Switch asked for, filling name/grid/start
        // and any remembered DPAPI password.
        var preselectCredentialLoaded = false
        preselectProfile?.let { wanted ->
            config.loginProfiles.firstOrNull { it.name == wanted.name && it.gridKey == wanted.gridKey }
                ?.let {
                    refreshProfileCombo(select = it)
                    preselectCredentialLoaded = applySelectedProfile()
                }
        }
        profileCombo.addActionListener { if (!syncingProfileCombo) applySelectedProfile() }
        // Mirror cycle 345 (a60b1d1c login remainder — Android's chip
        // `selected` rule): typing a name re-derives which saved
        // profile (if any) the form now matches. The derivation only
        // moves the dropdown highlight; it never fills the form.
        usernameField.onDocumentChange { syncProfileComboToForm() }
        // Initial derivation: the form opens pre-filled from config,
        // so the dropdown shows the matching profile (if any) instead
        // of the neutral entry — the chip row's initial state.
        if (preselectProfile == null) {
            syncProfileComboToForm()
            loadRememberedPasswordFor(currentGrid().key, usernameField.text)
        }
        saveProfileButton.addActionListener { saveProfileFromForm() }
        advancedSaveProfileButton.addActionListener { saveProfileFromForm() }
        removeProfileButton.addActionListener { removeSelectedProfile() }
        val loginLang = PcLocalization.resolveLanguage(
            LanguagePreferenceStore.loadPreference(config.gridKey, config.username),
        )
        frame.title = PcLocalization.loginWindowTitle(loginLang)
        saveProfileButton.text = PcLocalization.saveProfileLabel(loginLang)
        advancedSaveProfileButton.text = PcLocalization.saveProfileLabel(loginLang)
        removeProfileButton.text = PcLocalization.removeProfileLabel(loginLang)
        val passwordRow = JPanel(BorderLayout(4, 0))
        passwordRow.isOpaque = false
        passwordRow.add(passwordField, BorderLayout.CENTER)
        passwordRow.add(togglePasswordButton, BorderLayout.EAST)
        profileLabel = row(0, "Saved profile", profileRow, labelTarget = profileCombo)
        row(1, PcLocalization.avatarNameLabel(loginLang).removeSuffix(":"), usernameField)
        row(2, PcLocalization.passwordLabel(loginLang).removeSuffix(":"), passwordRow, labelTarget = passwordField)
        form.add(rememberPasswordBox, GridBagConstraints().apply {
            gridx = 1; gridy = 3; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        // U-64: the LINKS row sits below PASSWORD, above the grid picker
        // (visible only on Linden system grids, hidden otherwise).
        linksRow.isOpaque = false
        linksRow.add(createAccountButton)
        linksRow.add(forgotPasswordButton)
        form.add(linksRow, GridBagConstraints().apply {
            gridx = 1; gridy = 4; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        row(5, "Grid", gridCombo)
        customUrlLabel = row(6, "Custom URI", customUrlField)
        // Mirror cycle 74 — start-location control: Last / Home / Custom
        // region or SLurl, placed inside the collapsible Advanced options
        // panel so first-run sign-in stays focused on essential controls.
        advancedPanel.isOpaque = false
        addRow(advancedPanel, 0, "Start location", startCombo)
        customStartLabel = addRow(advancedPanel, 1, "Custom start", customStartField)
        textModeBox.isSelected = config.textMode
        // Mirror cycle 90 (PR #12): the login form's checkbox row —
        // single focus stop with the full accessible name, 44px row floor.
        PcAccessibleControls.styleControlRow(
            textModeBox,
            "Text mode (no 3D view). Runs without the 3D view",
            "Runs without the 3D view",
        )
        advancedPanel.add(textModeBox, GridBagConstraints().apply {
            gridx = 0; gridy = 2; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        advancedPanel.add(advancedSaveProfileButton, GridBagConstraints().apply {
            gridx = 0; gridy = 3; gridwidth = 2; anchor = GridBagConstraints.WEST
            insets = rowInsets
        })
        advancedToggleButton.horizontalAlignment = SwingConstants.LEFT
        advancedToggleButton.accessibleContext.accessibleName = "Advanced options"
        advancedToggleButton.accessibleContext.accessibleDescription =
            "Show or hide start location, text mode, and profile options"
        advancedToggleButton.addActionListener { setAdvancedExpanded(!advancedExpanded) }
        form.add(advancedToggleButton, GridBagConstraints().apply {
            gridx = 0; gridy = 7; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        form.add(advancedPanel, GridBagConstraints().apply {
            gridx = 0; gridy = 8; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
        })
        // Mirror cycle 110 (TPV): the Terms of Service block — link +
        // explicit-acceptance checkbox — and the not-Linden-Lab
        // disclosure, both spanning the form width and visible on initial open.
        tosPanel.isOpaque = false
        tosPanel.layout = BoxLayout(tosPanel, BoxLayout.Y_AXIS)
        tosLinkButton.alignmentX = java.awt.Component.LEFT_ALIGNMENT
        tosFallbackLabel.alignmentX = java.awt.Component.LEFT_ALIGNMENT
        tosCheckBox.alignmentX = java.awt.Component.LEFT_ALIGNMENT
        tosPanel.add(tosLinkButton)
        tosPanel.add(tosFallbackLabel)
        tosPanel.add(tosCheckBox)
        tosLinkButton.addActionListener { openTosLink() }
        tosCheckBox.addActionListener {
            config = config.withTosAccepted(currentGrid().key, tosCheckBox.isSelected)
            config.save()
            refreshLoginButton()
        }
        PcAccessibleControls.styleControlRow(
            tosCheckBox,
            "I agree to the Terms of Service of the grid I'm logging into",
            "Agree to the Terms of Service",
        )
        form.add(tosPanel, GridBagConstraints().apply {
            gridx = 0; gridy = 9; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        val disclosureLabel = JLabel(
            "<html><body style='width: 340px'>${TpvCompliance.NOT_AFFILIATED_DISCLOSURE}</body></html>",
        )
        form.add(disclosureLabel, GridBagConstraints().apply {
            gridx = 0; gridy = 10; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL
            insets = rowInsets; anchor = GridBagConstraints.WEST
        })
        loginButton.addActionListener { startLogin() }
        frame.rootPane.defaultButton = loginButton

        // Utility actions moved out of the footer into a compact overflow
        // menu in the header bar so the footer is dedicated to status + Log in.
        val crashCount = BugReports.pendingCrashCount()
        val utilityMenu = JPopupMenu()
        val updateMenuItem = JMenuItem(PcStrings.desktop("Check for Updates"))
        updateMenuItem.addActionListener { updateController.checkManual(frame) }
        val loginUpdateStatusLabel = JLabel(" ")
        val loginUpdateCancelButton = JButton(PcStrings.desktop("Cancel"))
        val loginUpdateInstallButton = JButton(PcStrings.desktop("Install update"))
        val loginUpdateDismissButton = JButton(PcStrings.desktop("Dismiss"))
        loginUpdateCancelButton.addActionListener { updateController.cancelDownload() }
        loginUpdateInstallButton.addActionListener { updateController.applyNow(frame) }
        loginUpdateDismissButton.addActionListener { updateController.dismiss() }
        loginUpdateStatusLabel.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                when (updateController.state) {
                    is PcUpdateState.Failed -> updateController.retry(frame)
                    is PcUpdateState.ReadyToInstall -> updateController.promptReadyToInstall(frame)
                    else -> Unit
                }
            }
        })
        val appearanceMenuItem = JMenuItem(PcTheme.headerText("Appearance"))
        appearanceMenuItem.addActionListener {
            showAppearanceDialog(frame, config) { updated ->
                config = updated
                PcTheme.applyTo(frame)
                PcTheme.applyTo(utilityMenu)
                frame.repaint()
            }
        }
        val crashReportMenuItem = JMenuItem(
            if (crashCount > 0) "Send bug report ($crashCount saved)" else "Send bug report",
        )
        crashReportMenuItem.addActionListener {
            val pending = BugReports.pendingCrashReport()
            if (pending != null) {
                PcCrashPromptDialog.showCrashDialog(frame, pending, config)
            } else {
                PcCrashPromptDialog.showManualDialog(frame, config)
            }
        }
        val offlineHubMenuItem = JMenuItem(PcStrings.desktop("Offline Companion Hub"))
        val openOfflineHub = {
            PcOfflineCompanionHubPanel.showDialog(frame, { config }) { req ->
                usernameField.text = req.accountName
                val gridIdx = PICKER_GRIDS.indexOfFirst { it.key.equals(req.gridKey, ignoreCase = true) }
                if (gridIdx >= 0) gridCombo.selectedIndex = gridIdx
                if (!req.destination.isNullOrBlank()) {
                    applyExternalSlurl(req.destination)
                }
                statusLabel.text = PcStrings.desktopFmt(
                    "Prepared {0} for Connect & Teleport. Click Log in to continue.",
                    req.accountName,
                )
                val pwd = passwordField.password
                val hasPwd = pwd.isNotEmpty()
                pwd.fill('\u0000')
                if (hasPwd && config.tosAccepted(currentGrid().key)) {
                    startLogin()
                } else {
                    passwordField.requestFocusInWindow()
                }
            }
        }
        offlineHubMenuItem.addActionListener { openOfflineHub() }
        offlineHubButton.addActionListener { openOfflineHub() }
        utilityMenu.add(offlineHubMenuItem)
        utilityMenu.add(updateMenuItem)
        utilityMenu.add(appearanceMenuItem)
        utilityMenu.addSeparator()
        utilityMenu.add(crashReportMenuItem)
        val utilityMenuButton = JButton(if (crashCount > 0) "More ($crashCount) ▾" else "More ▾")
        utilityMenuButton.accessibleContext.accessibleName = "More options"
        utilityMenuButton.accessibleContext.accessibleDescription =
            "Offline Companion Hub, Check for Updates, Appearance, and Send bug report"
        utilityMenuButton.addActionListener {
            PcTheme.applyTo(utilityMenu)
            utilityMenu.show(utilityMenuButton, 0, utilityMenuButton.height)
        }
        val utilityStrip = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        utilityStrip.isOpaque = false
        utilityStrip.add(JLabel("v$LINKPOINT_PC_VERSION"))
        utilityStrip.add(utilityMenuButton)

        val south = JPanel(BorderLayout(8, 4))
        south.border = BorderFactory.createEmptyBorder(
            loginGeometry.panelGapDp / 2, loginPack.spacingUnit,
            loginGeometry.panelGapDp, loginPack.spacingUnit,
        )
        statusLabel.minimumSize = Dimension(0, statusLabel.preferredSize.height)
        south.add(statusLabel, BorderLayout.NORTH)
        val loginUpdateBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        loginUpdateBar.isOpaque = false
        loginUpdateBar.add(loginUpdateStatusLabel)
        loginUpdateBar.add(loginUpdateCancelButton)
        loginUpdateBar.add(loginUpdateInstallButton)
        loginUpdateBar.add(loginUpdateDismissButton)
        south.add(loginUpdateBar, BorderLayout.CENTER)
        val syncLoginUpdateUi: (PcUpdateState) -> Unit = { state ->
            loginUpdateStatusLabel.text = pcUpdateStatusText(state)
            loginUpdateStatusLabel.isVisible = state !is PcUpdateState.Idle
            loginUpdateCancelButton.isVisible = state is PcUpdateState.Downloading
            loginUpdateInstallButton.isVisible = state is PcUpdateState.ReadyToInstall
            loginUpdateDismissButton.isVisible = state is PcUpdateState.ReadyToInstall
            loginUpdateBar.isVisible = state !is PcUpdateState.Idle
            updateMenuItem.isEnabled = !updateController.busy()
            south.revalidate()
            south.repaint()
        }
        syncLoginUpdateUi(updateController.state)
        updateController.statusListener = syncLoginUpdateUi
        val loginActionRow = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        loginActionRow.isOpaque = false
        loginActionRow.add(offlineHubButton)
        loginActionRow.add(loginButton)
        south.add(loginActionRow, BorderLayout.SOUTH)

        // Plain-language title bar with compact utility menu on the right;
        // spans full width at any window size while the form stays centred.
        val titleBar = JPanel(BorderLayout())
        val titleTopRow = JPanel(BorderLayout(8, 0))
        titleTopRow.isOpaque = false
        val titleLabel = JLabel(PcTheme.headerText(LOGIN_SCREEN_TITLE))
        titleLabel.font = titleLabel.font.deriveFont(java.awt.Font.BOLD, titleLabel.font.size2D + 4f)
        titleTopRow.add(titleLabel, BorderLayout.WEST)
        titleTopRow.add(utilityStrip, BorderLayout.EAST)
        titleBar.add(titleTopRow, BorderLayout.NORTH)
        titleBar.border = BorderFactory.createEmptyBorder(
            loginGeometry.panelGapDp, loginPack.spacingUnit,
            loginGeometry.panelGapDp, loginPack.spacingUnit,
        )
        // Mirror cycle 358: the pack header strip (Android LoginScreen.kt
        // header `when`, :275) sits under the LOGIN · 4010 title for the
        // 4 new packs only; the 6 legacy chromes keep the bare title bar.
        // Strings are verbatim from Android; colours come from
        // PcLoginScreen so the model stays the single source of truth.
        // Gap G358-1: PcTheme.applyTo repaints JLabel foregrounds to ink
        // on Appearance apply — header label colours are best-effort
        // until applyTo learns pack-aware header colours.
        val packHeaderStrip: JComponent? = loginHeader?.let { header ->
            val strip = JPanel()
            strip.layout = BoxLayout(strip, BoxLayout.Y_AXIS)
            strip.isOpaque = false
            when (header.kind) {
                PcLoginHeaderKind.PIP_BOY -> {
                    val topRow = JPanel(BorderLayout())
                    topRow.isOpaque = false
                    val title = JLabel(header.title)
                    title.foreground = PcLoginScreen.headerTitleColor(header, PcTheme.colors)
                    title.font = PcTheme.displayFont(12, true)
                    topRow.add(title, BorderLayout.WEST)
                    val badge = JLabel(header.badgeText)
                    badge.foreground = PcLoginScreen.headerBadgeColor(PcTheme.colors)
                    badge.font = PcTheme.displayFont(12, true)
                    topRow.add(badge, BorderLayout.EAST)
                    strip.add(topRow)
                    strip.add(Box.createVerticalStrut(PcLoginScreen.HEADER_STACK_SPACING_DP))
                    val divider = JPanel()
                    divider.background = PcLoginScreen.headerDividerColor(PcTheme.colors)
                    divider.preferredSize = Dimension(0, 2)
                    divider.maximumSize = Dimension(Int.MAX_VALUE, 2)
                    strip.add(divider)
                }
                PcLoginHeaderKind.STARGATE_COMMAND -> {
                    // 7 chevron bars, equal widths (GridBag weightx),
                    // centre bar 6px, the rest 4px, primary at 0/3/6.
                    // GridBag with fill HORIZONTAL keeps each bar's own
                    // preferred height, centred in the 6px row.
                    val chevrons = JPanel(GridBagLayout())
                    chevrons.isOpaque = false
                    repeat(PcLoginScreen.STARGATE_CHEVRON_COUNT) { idx ->
                        val bar = JPanel()
                        bar.background = PcLoginScreen.loginChevronColor(idx, PcTheme.colors)
                        val h = if (idx == 3) PcLoginScreen.STARGATE_CHEVRON_CENTER_HEIGHT_DP
                            else PcLoginScreen.STARGATE_CHEVRON_HEIGHT_DP
                        bar.preferredSize = Dimension(0, h)
                        chevrons.add(bar, GridBagConstraints().apply {
                            gridx = idx; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL
                            if (idx > 0) insets = Insets(0, 4, 0, 0)
                        })
                    }
                    strip.add(chevrons)
                    strip.add(Box.createVerticalStrut(PcLoginScreen.HEADER_STACK_SPACING_DP))
                    val label = JLabel(header.title)
                    label.foreground = PcLoginScreen.headerTitleColor(header, PcTheme.colors)
                    label.font = PcTheme.displayFont(12, true)
                    strip.add(label)
                }
                PcLoginHeaderKind.LIQUID_GLASS, PcLoginHeaderKind.M3_EXPRESSIVE -> {
                    val pill = object : JPanel(FlowLayout(FlowLayout.CENTER, 0, 0)) {
                        override fun paintComponent(g: java.awt.Graphics) {
                            val g2 = g as java.awt.Graphics2D
                            g2.setRenderingHint(
                                java.awt.RenderingHints.KEY_ANTIALIASING,
                                java.awt.RenderingHints.VALUE_ANTIALIAS_ON,
                            )
                            g2.color = PcLoginScreen.pillBackgroundColor(header, PcTheme.colors)
                                ?: PcTheme.colors.priC
                            g2.fillRoundRect(0, 0, width, height, height, height)
                            PcLoginScreen.pillBorder(header, PcTheme.colors)?.let { border ->
                                g2.color = border.color
                                g2.stroke = java.awt.BasicStroke(border.widthPx)
                                g2.drawRoundRect(0, 0, width - 1, height - 1, height, height)
                            }
                        }
                    }
                    pill.isOpaque = false
                    val label = JLabel(header.title)
                    label.foreground = PcLoginScreen.headerTitleColor(header, PcTheme.colors)
                    label.font = PcTheme.bodyFont(12)
                    label.border = BorderFactory.createEmptyBorder(
                        header.pillPaddingVerticalDp, header.pillPaddingHorizontalDp,
                        header.pillPaddingVerticalDp, header.pillPaddingHorizontalDp,
                    )
                    pill.add(label)
                    // Centred pill at its natural width, left-aligned in
                    // the strip (Android's Surface wraps its content).
                    val pillRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
                    pillRow.isOpaque = false
                    pillRow.add(pill)
                    strip.add(pillRow)
                }
            }
            strip
        }
        packHeaderStrip?.let { titleBar.add(it, BorderLayout.SOUTH) }
        // Mirror cycle 358: the form container (Android LoginScreen.kt
        // container `when`, :819) wraps the form in a per-pack Surface
        // for the 4 new packs only; the 6 legacy chromes keep the bare
        // form. The holder paints its own fill + border so a later
        // PcTheme.applyTo (which resets JPanel backgrounds to surf)
        // cannot clobber the pack colours.
        val formHolder: JComponent = loginContainer?.let { container ->
            form.isOpaque = false
            object : JPanel(BorderLayout()) {
                init {
                    isOpaque = false
                    border = BorderFactory.createEmptyBorder(
                        container.paddingDp, container.paddingDp,
                        container.paddingDp, container.paddingDp,
                    )
                }
                override fun paintComponent(g: java.awt.Graphics) {
                    val g2 = g as java.awt.Graphics2D
                    g2.setRenderingHint(
                        java.awt.RenderingHints.KEY_ANTIALIASING,
                        java.awt.RenderingHints.VALUE_ANTIALIAS_ON,
                    )
                    val arc = container.cornerRadiusDp * 2
                    g2.color = container.background
                    g2.fillRoundRect(0, 0, width, height, arc, arc)
                    g2.color = container.border.color
                    g2.stroke = java.awt.BasicStroke(container.border.widthPx)
                    g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
                }
            }.also { it.add(form, BorderLayout.CENTER) }
        } ?: form
        // Fullscreen-capable (O3 spec §7) with clean vertical scrolling:
        // the form lives in a width-capped centring wrapper inside a
        // JScrollPane (vertical scrollbar as needed, no horizontal scrollbar)
        // so expanding Advanced options or shrinking the window never clips
        // controls, while keeping the 480 px column cap without locking height.
        var columnWidthCap = 460
        val widthCappedHolder = object : JPanel(BorderLayout()) {
            init {
                isOpaque = false
                add(formHolder, BorderLayout.CENTER)
            }
            override fun getPreferredSize(): Dimension {
                val pref = super.getPreferredSize()
                if (PcUiFontScale.currentScale != TextScale.SYSTEM) {
                    return pref
                }
                val w = loginFormColumnWidth(columnWidthCap).coerceAtLeast(1)
                return Dimension(w, pref.height)
            }
        }
        val formViewportContent = object : JPanel(GridBagLayout()), Scrollable {
            override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
            override fun getScrollableUnitIncrement(
                visibleRect: java.awt.Rectangle, orientation: Int, direction: Int,
            ): Int = 16
            override fun getScrollableBlockIncrement(
                visibleRect: java.awt.Rectangle, orientation: Int, direction: Int,
            ): Int = 64
            override fun getScrollableTracksViewportWidth(): Boolean = true
            override fun getScrollableTracksViewportHeight(): Boolean = false
        }
        formViewportContent.add(widthCappedHolder, GridBagConstraints().apply {
            anchor = GridBagConstraints.NORTH
            weightx = 1.0
            weighty = 1.0
            insets = Insets(4, 8, 8, 8)
        })
        val formScroller = JScrollPane(
            formViewportContent,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
        )
        formScroller.border = BorderFactory.createEmptyBorder()
        formScroller.verticalScrollBar.unitIncrement = 16
        formScrollPane = formScroller
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent) {
                passwordField.text = ""
                updateController.applyDeferredOnExit()
            }
            override fun windowClosed(e: java.awt.event.WindowEvent) {
                passwordField.text = ""
            }
        })
        frame.contentPane.layout = BorderLayout()
        frame.isResizable = true
        frame.minimumSize = Dimension(360, 320)
        frame.add(titleBar, BorderLayout.NORTH)
        frame.add(formScrollPane, BorderLayout.CENTER)
        frame.add(south, BorderLayout.SOUTH)
        // Mirror cycle 358: the CRT overlay mounts Pip-Boy-only (see
        // below, after the frame is visible); this slot is synced to the
        // layered pane on every resize.
        var crtOverlay: JPanel? = null
        fun syncFormColumnWidth() {
            if (PcUiFontScale.currentScale == TextScale.SYSTEM) {
                val viewportW = (formScroller.viewport.width - 16).coerceAtLeast(0)
                val w = loginFormColumnWidth(viewportW)
                if (w > 0 && columnWidthCap != w) {
                    columnWidthCap = w
                    widthCappedHolder.revalidate()
                    formViewportContent.revalidate()
                }
            } else {
                widthCappedHolder.revalidate()
                formViewportContent.revalidate()
            }
        }
        formScroller.viewport.addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) {
                syncFormColumnWidth()
            }
        })
        frame.addComponentListener(object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) {
                syncFormColumnWidth()
                crtOverlay?.setBounds(0, 0, frame.layeredPane.width, frame.layeredPane.height)
            }
        })
        setAdvancedExpanded(
            shouldAutoExpandLoginAdvanced(
                startMode = startModeForSelection(startCombo.selectedItem as? String),
                hasExternalSlurl = false,
            ),
        )
        updateConditionalFields()
        updateLinksRow()
        // Mirror cycle 110 (TPV): the ToS row shows this grid's
        // persisted acceptance and statusLabel guides acceptance inline.
        refreshTosRow()
        refreshLoginButton()
        // Mirror cycle 74: a --slurl launch argument prefills the start
        // location and expands Advanced options (invalid values are
        // reported on the form, never acted on).
        pendingSlurl?.let { applyExternalSlurl(it) }
        frame.pack()
        val gc = frame.graphicsConfiguration
        val screenBounds = gc?.bounds ?: java.awt.Rectangle(0, 0, 1280, 800)
        val screenInsets = runCatching {
            java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc)
        }.getOrElse { Insets(0, 0, 0, 0) }
        val usableW = (screenBounds.width - screenInsets.left - screenInsets.right).coerceAtLeast(360)
        val usableH = (screenBounds.height - screenInsets.top - screenInsets.bottom).coerceAtLeast(320)
        frame.size = clampLoginWindowSize(frame.width, frame.height, usableW, usableH)
        PcUiFontScale.clampWindowToScreen(frame)
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        PcActiveSlurlRouter.attachLogin(this)
        AppLog.info("login window open")
        if (autoLogin && preselectProfile != null && preselectCredentialLoaded && config.tosAccepted(currentGrid().key)) {
            val prefilled = passwordField.password
            val hasPassword = prefilled.isNotEmpty()
            prefilled.fill('\u0000')
            if (hasPassword) {
                SwingUtilities.invokeLater { startLogin() }
            }
        }
        // Mirror cycle 358: the CRT scanline overlay mounts Pip-Boy-only
        // (Android LoginScreen.kt:1085–1086; the cycle-353 one-rule
        // reconciliation — PIP_BOY && crtEffectsEnabled). The panel is
        // click-transparent (contains() is false) so it can never eat a
        // form click, and it paints from PcCrtScanlineOverlay's records
        // (3px step / 1px stroke + the radial phosphor-glow/vignette),
        // so the mount is the model, not a copy.
        if (PcLoginScreen.crtOverlayVisible(loginChrome, config.crtEffectsEnabled)) {
            crtOverlay = object : JPanel() {
                init { isOpaque = false }
                override fun contains(x: Int, y: Int): Boolean = false
                override fun paintComponent(g: java.awt.Graphics) {
                    super.paintComponent(g)
                    val g2 = g as java.awt.Graphics2D
                    g2.color = PcDesignPackShells.crtLineColor(PcTheme.colors)
                    var y = 0
                    val stroke = PcDesignPackShells.CRT_STROKE_DP.toInt().coerceAtLeast(1)
                    val step = PcDesignPackShells.CRT_STEP_DP.toInt().coerceAtLeast(3)
                    while (y < height) {
                        g2.fillRect(0, y, width, stroke)
                        y += step
                    }
                    val radius = maxOf(width, height) * PcDesignPackShells.CRT_GRADIENT_RADIUS_FACTOR
                    if (radius > 1f) {
                        val gradient = java.awt.RadialGradientPaint(
                            java.awt.geom.Point2D.Float(
                                width * PcDesignPackShells.CRT_GRADIENT_CENTER_X,
                                height * PcDesignPackShells.CRT_GRADIENT_CENTER_Y,
                            ),
                            radius,
                            PcDesignPackShells.CRT_GRADIENT_STOPS.toFloatArray(),
                            arrayOf(
                                PcDesignPackShells.crtGlowColor(PcTheme.colors),
                                java.awt.Color(0, 0, 0, 0),
                                PcDesignPackShells.crtVignetteColor(PcTheme.colors),
                            ),
                        )
                        g2.paint = gradient
                        g2.fillRect(0, 0, width, height)
                    }
                }
            }
            frame.layeredPane.add(crtOverlay, JLayeredPane.PALETTE_LAYER)
            crtOverlay.setBounds(0, 0, frame.layeredPane.width, frame.layeredPane.height)
            frame.layeredPane.revalidate()
            frame.layeredPane.repaint()
        }
        // Serialize startup modals in LOGIN_STARTUP_MODAL_ORDER so dialogs
        // never stack:
        // 1. O6 first-run marker + kept-copy rollback evaluation (synchronous).
        runCatching { updateController.handleFirstRunAndRollback(frame) }
        // 2. Post-crash popup (PR #20, mirror cycle 84, M4): evaluated ONCE
        // per launch after rollback finishes, never while a login is in flight.
        val pendingCrash = BugReports.pendingCrashReport()
        if (PcCrashPromptLogic.shouldShowPostCrashPopup(
                pendingCrash,
                BugReports.promptAcknowledgedIds(),
                BugReports.promptGitHubSentIds(),
                isLoginWorking = false,
            ) && pendingCrash != null
        ) {
            PcCrashPromptDialog.showCrashDialog(frame, pendingCrash, config)
        }
        // 3. Self-update (mirror cycle 76, C4 — O-C76-4): one automatic
        // check on a daemon thread, started only after synchronous startup
        // modals finish, and guarded so its prompt never opens while a login
        // is in flight or after the login frame closes.
        updateController.checkAuto(frame) {
            canShowLoginUpdatePrompt(loginWorking = loginWorking, frameShowing = frame.isShowing)
        }
    }

    private fun setBusy(busy: Boolean, status: String) {
        loginWorking = busy
        refreshLoginButton()
        // U-64: the LINKS row is disabled while a login is in flight,
        // like the rest of the form — it is never greyed by the gate.
        createAccountButton.isEnabled = !busy
        forgotPasswordButton.isEnabled = !busy
        usernameField.isEnabled = !busy
        passwordField.isEnabled = !busy
        togglePasswordButton.isEnabled = !busy
        rememberPasswordBox.isEnabled = !busy && credentialStore.isAvailable
        // O3: profile controls are form controls — disabled while a
        // login is in flight, like the rest of the form; REMOVE keeps
        // its selection rule when re-enabled.
        profileCombo.isEnabled = !busy
        saveProfileButton.isEnabled = !busy
        advancedSaveProfileButton.isEnabled = !busy
        advancedToggleButton.isEnabled = !busy
        removeProfileButton.isEnabled = !busy && selectedProfile() != null
        gridCombo.isEnabled = !busy
        customUrlField.isEnabled = !busy && gridCombo.selectedItem == CUSTOM_LABEL
        startCombo.isEnabled = !busy
        customStartField.isEnabled = !busy &&
            startCombo.selectedItem == START_MODE_LABELS[PcStartMode.CUSTOM.ordinal]
        statusLabel.text = status
    }

    /** Toggle the collapsible Advanced options panel. */
    private fun setAdvancedExpanded(expanded: Boolean) {
        advancedExpanded = expanded
        advancedToggleButton.text = if (expanded) "▾ Advanced options" else "▸ Advanced options"
        advancedPanel.isVisible = expanded
        formPanel?.revalidate()
        formPanel?.repaint()
        formScrollPane?.revalidate()
        formScrollPane?.repaint()
    }

    /** Apply conditional visibility to profileRow, customUrlField, and customStartField. */
    private fun updateConditionalFields() {
        val hasProfiles = shouldShowLoginProfileRow(config.loginProfiles)
        if (::profileLabel.isInitialized) profileLabel.isVisible = hasProfiles
        profileRow.isVisible = hasProfiles
        advancedSaveProfileButton.isVisible = !hasProfiles

        val isCustomGrid = gridCombo.selectedItem == CUSTOM_LABEL
        if (::customUrlLabel.isInitialized) customUrlLabel.isVisible = isCustomGrid
        customUrlField.isVisible = isCustomGrid
        customUrlField.isEnabled = !loginWorking && isCustomGrid

        val isCustomStart = startCombo.selectedItem == START_MODE_LABELS[PcStartMode.CUSTOM.ordinal]
        if (::customStartLabel.isInitialized) customStartLabel.isVisible = isCustomStart
        customStartField.isVisible = isCustomStart
        customStartField.isEnabled = !loginWorking && isCustomStart

        formPanel?.revalidate()
        formPanel?.repaint()
        formScrollPane?.revalidate()
        formScrollPane?.repaint()
    }

    /**
     * Login button rule: enabled whenever no login is in flight so
     * unaccepted Terms of Service are guided inline on click rather
     * than silently disabling sign-in. The gate in startLogin still
     * blocks any network login request until ToS is accepted.
     */
    private fun refreshLoginButton() {
        loginButton.isEnabled = isLoginButtonEnabled(loginWorking)
        if (!loginWorking) {
            val grid = currentGrid()
            if (!config.tosAccepted(grid.key)) {
                val guidance = loginTosGuidanceLine(grid)
                lastTosGuidanceText = guidance
                statusLabel.text = guidance
            } else if (statusLabel.text == lastTosGuidanceText) {
                lastTosGuidanceText = null
                statusLabel.text = " "
            }
        }
    }

    /** The grid the form currently has selected. */
    private fun currentGrid(): Grid = gridForSelection(gridCombo.selectedItem as? String, customUrlField.text)

    // ---- Saved profiles (O3 spec §3/§6) ----

    /** The profile the dropdown currently selects, or null for the
     *  neutral "-- Custom Profile --" entry. Labels are matched back
     *  to the stored list — the combo never carries its own copy. */
    private fun selectedProfile(): PcLoginProfile? {
        val label = profileCombo.selectedItem as? String ?: return null
        return config.loginProfiles.firstOrNull { it.label == label }
    }

    /** Rebuild the profile dropdown from config (neutral entry first). */
    private fun refreshProfileCombo(select: PcLoginProfile? = null) {
        profileCombo.removeAllItems()
        profileCombo.addItem("-- Custom Profile --")
        config.loginProfiles.forEach { profileCombo.addItem(it.label) }
        if (select != null) profileCombo.selectedItem = select.label
        removeProfileButton.isEnabled = select != null
        updateConditionalFields()
    }

    private var unreadableCredentialKey: String? = null

    /** Selecting a profile fills avatar name, grid, custom URI and
     *  start location — never the password (none is stored, O3 §6). */
    private fun applySelectedProfile(): Boolean {
        applyingProfile = true
        return try {
            applySelectedProfileBody()
        } finally {
            applyingProfile = false
        }
    }

    private fun applySelectedProfileBody(): Boolean {
        val profile = selectedProfile()
        removeProfileButton.isEnabled = profile != null
        if (profile == null) {
            unreadableCredentialKey = null
            passwordField.text = ""
            rememberPasswordBox.isSelected = false
            return false
        }
        // Clear any password typed for the previous account when switching saved profiles.
        passwordField.text = ""
        usernameField.text = profile.name
        gridCombo.selectedItem = when (profile.gridKey) {
            "custom" -> CUSTOM_LABEL
            else -> PICKER_GRIDS.firstOrNull { it.key == profile.gridKey }?.label ?: Grid.AGNI.label
        }
        customUrlField.text = profile.customUrl
        val mode = startModeForStored(profile.start)
        startCombo.selectedItem = START_MODE_LABELS[mode.ordinal]
        customStartField.text = if (mode == PcStartMode.CUSTOM) {
            PcSlurlParser.parse(profile.start)?.toCoordinatePath()
                ?: profile.start.removePrefix("uri:").replace('&', '/')
        } else {
            ""
        }
        if (mode == PcStartMode.CUSTOM) setAdvancedExpanded(true)
        updateConditionalFields()
        updateLinksRow()
        refreshTosRow()
        refreshLoginButton()
        return loadRememberedPasswordFor(profile.gridKey, profile.name)
    }

    private fun loadRememberedPasswordFor(gridKey: String, residentName: String): Boolean {
        if (!credentialStore.isAvailable || gridKey.isBlank() || residentName.isBlank()) {
            unreadableCredentialKey = null
            passwordField.text = ""
            rememberPasswordBox.isSelected = false
            return false
        }
        return when (val result = credentialStore.load(gridKey, residentName)) {
            is PcCredentialStore.LoadResult.Found -> {
                unreadableCredentialKey = null
                try {
                    passwordField.text = String(result.password)
                } finally {
                    result.password.fill('\u0000')
                }
                rememberPasswordBox.isSelected = true
                true
            }
            PcCredentialStore.LoadResult.Missing -> {
                unreadableCredentialKey = null
                passwordField.text = ""
                rememberPasswordBox.isSelected = false
                false
            }
            PcCredentialStore.LoadResult.Corrupted -> {
                unreadableCredentialKey = null
                passwordField.text = ""
                rememberPasswordBox.isSelected = false
                statusLabel.text = "Saved password could not be decrypted and was cleared. Please re-enter your password."
                loginLiveRegion.announceCurrent(assertive = true)
                false
            }
            PcCredentialStore.LoadResult.UnreadableOnHost -> {
                unreadableCredentialKey = PcCredentialStore.credentialKey(gridKey, residentName)
                passwordField.text = ""
                rememberPasswordBox.isSelected = false
                statusLabel.text =
                    "Saved password belongs to another PC or Windows account. Please re-enter your password to sign in on this PC."
                loginLiveRegion.announceCurrent(assertive = true)
                false
            }
        }
    }

    /** Mirror cycle 345 (a60b1d1c login remainder — Android's chip
     *  `selected` rule, LoginScreen.kt @@ -347): derive the profile
     *  dropdown's selection from the form's current grid + name, on
     *  every name/grid edit. This moves the highlight only — it never
     *  fills the form (the [syncingProfileCombo] guard keeps the move
     *  from triggering applySelectedProfile) and never touches the
     *  password field. When no saved profile matches, the dropdown
     *  falls back to the neutral "-- Custom Profile --" entry. */
    private fun syncProfileComboToForm() {
        if (applyingProfile) return
        val candidates = config.loginProfiles.map { PcSavedAccountProfile.fromPcLoginProfile(it) }
        val match = matchingSavedProfile(candidates, currentGrid().key, usernameField.text)
        val label = match?.let { m ->
            config.loginProfiles.firstOrNull {
                it.gridKey.equals(m.gridKey, ignoreCase = true) &&
                    it.name.equals(m.residentName, ignoreCase = true)
            }?.label
        }
        syncingProfileCombo = true
        try {
            profileCombo.selectedItem = label ?: "-- Custom Profile --"
        } finally {
            syncingProfileCombo = false
        }
        removeProfileButton.isEnabled = match != null
    }

    /** SAVE PROFILE: store the form's current name + grid + start
     *  (validated through the same start resolver login uses). */
    private fun saveProfileFromForm() {
        val name = usernameField.text.trim()
        if (name.isEmpty()) {
            statusLabel.text = "Enter an avatar name before saving a profile."
            loginLiveRegion.announceCurrent(assertive = false)
            return
        }
        val start = resolvePcLoginStart(
            startModeForSelection(startCombo.selectedItem as? String),
            customStartField.text,
        )
        if (start == null) {
            statusLabel.text = "Enter a valid start location before saving a profile."
            loginLiveRegion.announceCurrent(assertive = false)
            return
        }
        val grid = currentGrid()
        val profile = PcLoginProfile.sanitized(
            name,
            if (grid.key == "custom") "custom" else grid.key,
            if (grid.key == "custom") customUrlField.text else "",
            start,
        )
        config = config.copy(
            loginProfiles = upsertLoginProfile(config.loginProfiles, profile, System.currentTimeMillis()),
        )
        config.save()
        refreshProfileCombo(select = profile)
        statusLabel.text = "Saved profile ${profile.label}."
        loginLiveRegion.announceCurrent(assertive = false)
    }

    /** REMOVE: delete the selected profile and clear the selection
     *  back to the neutral entry (O3 spec §3). */
    private fun removeSelectedProfile() {
        val profile = selectedProfile() ?: return
        config = config.copy(
            loginProfiles = removeLoginProfile(config.loginProfiles, profile.name, profile.gridKey),
        )
        config.save()
        credentialStore.delete(profile.gridKey, profile.name)
        if (unreadableCredentialKey == PcCredentialStore.credentialKey(profile.gridKey, profile.name)) {
            unreadableCredentialKey = null
        }
        if (currentGrid().key.equals(profile.gridKey, ignoreCase = true) &&
            usernameField.text.trim().equals(profile.name, ignoreCase = true)
        ) {
            passwordField.text = ""
            rememberPasswordBox.isSelected = false
        }
        refreshProfileCombo()
        statusLabel.text = "Removed profile ${profile.label}."
        loginLiveRegion.announceCurrent(assertive = false)
    }

    /**
     * Mirror cycle 110 (TPV): the ToS row follows the selected grid —
     * the checkbox reflects THIS grid's persisted acceptance, the link
     * button shows this grid's ToS (Linden grids) or the fallback line
     * (any other grid: read the ToS on the grid's own website).
     */
    private fun refreshTosRow() {
        val grid = currentGrid()
        tosCheckBox.isSelected = config.tosAccepted(grid.key)
        val url = TpvCompliance.termsUrlForGrid(grid)
        tosLinkButton.text = "Read the ${grid.label} Terms of Service"
        tosLinkButton.isVisible = url.isNotBlank()
        tosFallbackLabel.isVisible = url.isBlank()
        if (url.isBlank()) {
            tosFallbackLabel.text = SwingSafeText.formatTosFallbackHtml(grid.label)
        }
    }

    /** Mirror cycle 110 (TPV): open this grid's Terms of Service in the system browser (the bridge has no WebView2). */
    private fun openTosLink() {
        val url = TpvCompliance.termsUrlForGrid(currentGrid())
        if (url.isBlank()) return
        if (!openInBrowser(url)) statusLabel.text = CREATE_ACCOUNT_NO_BROWSER_LINE
    }

    /**
     * U-64 (spec §2/§7): the LINKS row is visible if and only if the
     * selected grid is a Linden system grid. Hidden, never greyed —
     * a greyed create-account button on an OpenSim grid would imply
     * the viewer could create the account and refuses to. The custom-
     * grid form never shows the row while it is open, and a custom
     * grid, once added, never shows it. FORGOT PASSWORD? rides the
     * same gate (core's isForgotPasswordAvailable).
     */
    private fun updateLinksRow() {
        val grid = gridForSelection(gridCombo.selectedItem as? String, customUrlField.text)
        val showCreate = isCreateAccountVisible(grid)
        val showForgot = isForgotPasswordVisible(grid)
        createAccountButton.isVisible = showCreate
        forgotPasswordButton.isVisible = showForgot
        linksRow.isVisible = showCreate || showForgot
    }

    /**
     * U-64: CREATE ACCOUNT in the bridge opens the JoinURL in the
     * system browser (the honest fallback — the bridge has no WebView2;
     * the WinUI modal is spec-only). The join page owns its step
     * order; the shell never assumes one. No URL is ever logged.
     */
    private fun openCreateAccount() {
        val unavailable = createAccountUnavailableLine(
            java.awt.Desktop.isDesktopSupported() &&
                java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE),
        )
        if (unavailable != null) {
            statusLabel.text = unavailable
            return
        }
        if (openInBrowser(JoinFlow.JOIN_URL)) {
            statusLabel.text = "Account creation opened in your browser — create the account there, then log in with your new name and password."
            AppLog.info("account creation: join page opened in system browser")
        } else {
            statusLabel.text = CREATE_ACCOUNT_NO_BROWSER_LINE
        }
    }

    /**
     * U-64 (mirror cycle 26 — G-U64-1 CLOSED): FORGOT PASSWORD? opens
     * the password-reset page in the EXTERNAL browser, never in a
     * floater. The URL is core's [JoinFlow.FORGOT_PASSWORD_URL],
     * carried verbatim — `http` as shipped in the official viewer's
     * `panel_login.xml`. This shell does NOT upgrade it to https:
     * core carries it verbatim and a shell that prefers https owns
     * that decision. No URL is ever logged.
     */
    private fun openForgotPassword() {
        val unavailable = forgotPasswordUnavailableLine(
            java.awt.Desktop.isDesktopSupported() &&
                java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE),
        )
        if (unavailable != null) {
            statusLabel.text = unavailable
            return
        }
        if (openInBrowser(JoinFlow.FORGOT_PASSWORD_URL)) {
            statusLabel.text = "Password reset opened in your browser."
            AppLog.info("account creation: forgot-password page opened in system browser")
        } else {
            statusLabel.text = FORGOT_PASSWORD_NO_BROWSER_LINE
        }
    }

    /**
     * Mirror cycle 74 — external SLurl deep link (`secondlife://`,
     * `sl://`, `hop://`, `maps.secondlife.com/secondlife/`). The live
     * callers are the WinUI URI-activation handler and the bridge's
     * `--slurl` CLI arg (see main()); in-session the WinUI shell shows
     * a confirm dialog first and never teleports on an external link
     * unasked (winui/mirror74-windows-followup.md). While logged out
     * this only PREFILLS the login form: the grid switches only to a
     * picker key the bridge actually offers (agni / osgrid / local — a
     * Kitely/Aditi SLurl keeps the picked grid, O-SLURL-2), the start
     * mode becomes Custom with the SLurl's coordinates, and the user
     * still presses Log in. Returns false (and says why on the form)
     * when the input is not a genuine SLurl — parseUrl is strict on
     * purpose, so a plain region name typed here is not a deep link.
     */
    fun applyExternalSlurl(rawUrl: String): Boolean {
        val dest = PcSlurlParser.parseUrl(rawUrl)
        if (dest == null) {
            statusLabel.text = "That link is not a valid SLurl."
            return false
        }
        BugReports.recordBreadcrumb("slurl", "External SLurl received: ${dest.toDisplayLabel()}")
        pickerGridKeyForSlurl(dest, PICKER_GRIDS.map { it.key }.toSet())?.let { key ->
            gridCombo.selectedItem = PICKER_GRIDS.firstOrNull { it.key == key }?.label
        }
        startCombo.selectedItem = START_MODE_LABELS[PcStartMode.CUSTOM.ordinal]
        customStartField.text = dest.toCoordinatePath()
        setAdvancedExpanded(true)
        updateConditionalFields()
        updateLinksRow()
        statusLabel.text = "Start location set to ${dest.toDisplayLabel()} — press Log in."
        AppLog.info("slurl: external link prefilled login start (${dest.toDisplayLabel()})")
        return true
    }

    /** Routes a forwarded external SLurl onto this open login window and brings it to front. */
    fun receiveExternalSlurl(rawUrl: String) {
        applyExternalSlurl(rawUrl)
        raiseFrameToFront(frame)
    }

    private fun startLogin() {
        val passwordChars = passwordField.password
        val rememberPassword = rememberPasswordBox.isSelected && credentialStore.isAvailable
        val selectedGrid = gridForSelection(gridCombo.selectedItem as? String, customUrlField.text)
        // Validate credentials, per-grid ToS acceptance (mirror cycle 110),
        // and start location (mirror cycle 74) BEFORE clearing passwordField
        // so a validation error never wipes what the user typed.
        val validated = validateLoginSubmission(
            usernameRaw = usernameField.text,
            password = String(passwordChars),
            grid = selectedGrid,
            tosAccepted = config.tosAccepted(selectedGrid.key),
            startMode = startModeForSelection(startCombo.selectedItem as? String),
            customStartText = customStartField.text,
        )
        if (validated is PcLoginValidation.Invalid) {
            passwordChars.fill('\u0000')
            when (validated.reason) {
                PcLoginValidationError.MISSING_CREDENTIALS -> {
                    statusLabel.text = validated.message
                    // Mirror cycle 90 (PR #12): validation feedback is a polite
                    // live-region announcement (SC 4.1.3 / 3.3.1).
                    loginLiveRegion.announceCurrent(assertive = validated.assertive)
                }
                PcLoginValidationError.TOS_NOT_ACCEPTED -> {
                    lastTosGuidanceText = validated.message
                    statusLabel.text = validated.message
                    loginLiveRegion.announceCurrent(assertive = validated.assertive)
                    tosPanel.scrollRectToVisible(java.awt.Rectangle(0, 0, tosPanel.width, tosPanel.height))
                    tosCheckBox.requestFocusInWindow()
                }
                PcLoginValidationError.INVALID_START_LOCATION -> {
                    setAdvancedExpanded(true)
                    updateConditionalFields()
                    statusLabel.text = validated.message
                    loginLiveRegion.announceCurrent(assertive = validated.assertive)
                    customStartField.requestFocusInWindow()
                }
            }
            return
        }
        val (username, grid, start) = validated as PcLoginValidation.Valid
        passwordField.text = ""
        lastStart = start
        setBusy(true, "Contacting the login server…")
        // Step logging for crash evidence: grid and avatar name only —
        // the password is never logged, here or anywhere.
        AppLog.info("login submitted (grid=${grid.key}, user=$username)")
        appScope.launch {
            try {
                // LAN session release handoff (compatible with Android LocalHandoffCoordinator):
                // degrades safely to normal login on NoPeerFound or timeout.
                when (val handoff = lanHandoffCoordinator.tryReleaseActivePeer(grid.key, username, start)) {
                    is PcHandoffOutcome.Released -> AppLog.info("LAN handoff released peer ${handoff.peer.deviceName}: ${handoff.message}")
                    is PcHandoffOutcome.TimedOut -> AppLog.info("LAN handoff timed out (${handoff.reason}); continuing normal login")
                    is PcHandoffOutcome.Rejected -> AppLog.info("LAN handoff rejected (${handoff.reason}); continuing normal login")
                    PcHandoffOutcome.NoPeerFound -> Unit
                }
                val storedMfaHash = PcMfaTokenStore.loadToken(grid.key, grid.loginUrl, username)
                var mfaToken = ""
                var attempts = 0
                while (true) {
                    attempts++
                    val req = LoginRequest(
                        grid = grid,
                        username = username,
                        password = String(passwordChars),
                        start = start,
                        mfaToken = mfaToken,
                        mfaHash = if (mfaToken.isEmpty()) PcLoginMfa.normalizeMfaHash(storedMfaHash).orEmpty() else "",
                        deviceId = config.deviceId,
                        platformVersion = platformVersion(),
                        // Mirror cycle 110 (TPV): the wire half is base-blocked —
                        // base buildParams still sends version "2.0.0" and
                        // agree_to_tos / read_critical = true. Once base exposes
                        // the fields this request gains:
                        //   viewerVersion = TpvCompliance.loginViewerVersion(),
                        //   tosAccepted = true, // gated above — genuine acceptance
                        //   criticalRead = criticalMessageSeenGridKey == grid.key,
                    )
                    try {
                        val result = LoginClient.login(http, req)
                        AppLog.info("login response: success (${result.fullName})")
                        onLoggedIn(grid, username, passwordChars, rememberPassword, result)
                        return@launch
                    } catch (e: LoginFailure) {
                        AppLog.info("login response: failure (${e.message})")
                        // Mirror cycle 110 (TPV): a critical-message refusal has
                        // now actually displayed the grid's message to the user
                        // (the status line shows it), so the next attempt for
                        // this grid may honestly assert read_critical once base
                        // exposes the field.
                        if (e.code == "critical_message") criticalMessageSeenGridKey = grid.key
                        val rejectedMfa = PcLoginMfa.isRejectedMfaCode(e.code, e.reason, mfaToken)
                        if ((e.mfaRequired || rejectedMfa) && attempts <= 3) {
                            val promptMessage = if (rejectedMfa && mfaToken.isNotEmpty()) {
                                "Multi-factor code was rejected. Enter a fresh code:\n${e.message}"
                            } else {
                                e.message
                            }
                            val token = promptForMfa(promptMessage)
                            if (token == null) {
                                SwingUtilities.invokeLater {
                                    setBusy(false, "Login cancelled.")
                                    loginLiveRegion.announceCurrent(assertive = false)
                                }
                                return@launch
                            }
                            mfaToken = token
                            SwingUtilities.invokeLater {
                                statusLabel.text = "Sending the multi-factor code…"
                                // Mirror cycle 90 (PR #12): MFA progress is a
                                // polite announcement; the modal MFA dialog
                                // itself takes focus by construction.
                                loginLiveRegion.announceCurrent(assertive = false)
                            }
                            continue
                        }
                        SwingUtilities.invokeLater {
                            setBusy(false, e.message)
                            // Mirror cycle 90 (PR #12): a failed login is an
                            // assertive alert — it blocks progress (SC 4.1.3).
                            loginLiveRegion.announceCurrent(assertive = true)
                        }
                        return@launch
                    } catch (e: Exception) {
                        AppLog.error("login attempt failed with an unexpected exception", e)
                        // Bug reporting (mirror cycle 64): a login attempt
                        // that fails outside the LoginFailure path must
                        // leave evidence — the Nov 28 silent login crash
                        // is exactly this shape. The report is redacted
                        // (no password, no session key) and queued.
                        BugReports.captureError("Login failed with an unexpected exception", e)
                        SwingUtilities.invokeLater {
                            setBusy(false, "Login failed: ${e.message ?: e.javaClass.simpleName}")
                            loginLiveRegion.announceCurrent(assertive = true)
                        }
                        return@launch
                    }
                }
            } finally {
                passwordChars.fill('\u0000')
            }
        }
    }

    private fun promptForMfa(message: String): String? {
        val answer = arrayOfNulls<String>(1)
        val latch = java.util.concurrent.CountDownLatch(1)
        SwingUtilities.invokeLater {
            val raw = SwingSafeText.showPlainInputDialog(
                frame, message, "Multi-factor authentication", JOptionPane.PLAIN_MESSAGE,
            )
            answer[0] = raw?.let { PcLoginMfa.sanitizeMfaToken(it).ifEmpty { null } }
            latch.countDown()
        }
        latch.await()
        return answer[0]
    }

    private fun onLoggedIn(
        grid: Grid,
        username: String,
        passwordChars: CharArray,
        rememberPassword: Boolean,
        result: LoginResult,
    ) {
        config = config.copy(
            gridKey = grid.key,
            customUrl = if (grid.key == "custom") grid.loginUrl else config.customUrl,
            username = username,
            // Mirror cycle 74: persist the start location this login sent,
            // so the form reopens on the same choice next time.
            startLocation = lastStart,
            textMode = textModeBox.isSelected,
        )
        PcLoginMfa.normalizeMfaHash(result.mfaHash)?.let { token ->
            if (!PcMfaTokenStore.saveToken(grid.key, grid.loginUrl, username, token)) {
                AppLog.info("mfa token store: failed to persist scoped MFA bypass token (grid=${grid.key})")
            }
        }
        config = config.copy(
            loginProfiles = upsertLoginProfile(
                config.loginProfiles,
                PcLoginProfile.sanitized(
                    username,
                    grid.key,
                    if (grid.key == "custom") grid.loginUrl else "",
                    lastStart,
                ),
                System.currentTimeMillis(),
            ),
        )
        config.save()
        if (credentialStore.isAvailable) {
            if (rememberPassword) {
                credentialStore.save(grid.key, username, passwordChars)
            } else {
                val loginKey = PcCredentialStore.credentialKey(grid.key, username)
                val preserveUnreadable = loginKey == unreadableCredentialKey ||
                    credentialStore.isUnreadableOnHost(grid.key, username)
                if (!preserveUnreadable) {
                    credentialStore.delete(grid.key, username)
                }
            }
        }
        // Bug reporting (mirror cycle 64): the session context for
        // reports from here on (grid + avatar; the region joins it
        // when the session window learns it), and a flush — a crashed
        // run's queued reports go out first, right after login.
        BugReports.setSessionContext(grid.key, username)
        BugReports.flushAsync()
        SwingUtilities.invokeLater {
            // Clear the password only once login has succeeded.
            passwordField.text = ""
            togglePasswordButton.isSelected = false
            togglePasswordButton.text = "Show"
            passwordField.echoChar = defaultPasswordEchoChar
            // M5.1 hardening: build and show the session window FIRST and
            // dispose the login window only once the session window is
            // really up. Before this, the login window was disposed first
            // and any failure while the session window was being built
            // (a native library failing to load, a tab that would not
            // construct) left no window at all and no trace — the app
            // simply vanished at login. Now the failure is logged, the
            // login window stays, and the status line says where to look.
            val window = guarded("session window") { SessionWindow(result, grid.key, updateController).apply { show() } }
            if (window != null) {
                AppLog.info("session window open")
                PcActiveSlurlRouter.detachLogin(this)
                frame.dispose()
            } else {
                setBusy(false, "Logged in, but the session window failed to open — see linkpoint-pc.log next to the app.")
            }
        }
    }
}

class SessionWindow(
    private val loginResult: LoginResult,
    private val gridKey: String = Grid.AGNI.key,
    private val updateController: PcUpdateController,
) {
    private val frame = JFrame("Linkpoint — ${loginResult.fullName}")
    private var dirPlacesClientRef: PcDirectoryAndPlacesClient? = null
    private val session = ViewerSession(
        http = http,
        scope = appScope,
        circuitFactory = { s, h, p ->
            app.linkpoint.core.net.Circuit.to(s, h, p).also { c ->
                dirPlacesClientRef?.attachCircuit(c)
            }
        },
    )
    private val accountMaturityLimit: AccountMaturityLimit = AccountMaturityLimit.fromLoginRaw(loginResult.raw)
    private val dirPlacesClient: PcDirectoryAndPlacesClient = PcDirectoryAndPlacesClient(session).apply {
        val aId = Uuid.parse(loginResult.agentId) ?: Uuid.ZERO
        val sId = Uuid.parse(loginResult.sessionId) ?: Uuid.ZERO
        configureCredentials(aId, sId)
        dirPlacesClientRef = this
    }
    // Per-session coroutine scope for this window's flow collectors and
    // periodic loops; cancelled on logout / window close while appScope
    // remains active for ViewerSession.logout() and subsequent logins.
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sessionTextureFetcher: TextureFetcher? = null
    // Object-media playback (design §6, Phase 5, mirror cycle 67): the
    // bridge's impl registry + frame queue over the cycle-63 tracker.
    // The auto-play prefs are the viewer's ParcelMediaAutoPlayEnable /
    // MediaTentativeAutoPlay (both default 1 in settings.xml), loaded
    // from AppConfig before connect and re-read on Apply. The navigate
    // cap comes from the live capability map — base Caps.WANTED does
    // not fetch ObjectMediaNavigate yet (base follow-up O-M67-1), so
    // the cap is absent today and the navigate POST is skipped by the
    // trunk's own guard, never faked.
    private val mediaTracker = ObjectMediaTracker()
    private var mediaAutoPlayEnable = true
    private var mediaTentativeAutoPlay = true
    private var sharedMediaEnabled = true
    @Volatile private var extraObjectMediaCaps: Map<String, String> = emptyMap()
    private val webViewStorage = PcGridWebViewStorageManager(
        storageRoot = AppDataPaths.file("webview2").toPath(),
        initialGridKey = gridKey,
    )
    private var parcelAudioPlayer: PcParcelAudioPlayer? = null
    private var parcelPanelRef: PcParcelPanel? = null
    private val mediaPlayback = MediaPlaybackSession(
        tracker = mediaTracker,
        parcelMediaAutoPlayEnabled = { mediaAutoPlayEnable },
        tentativeAutoPlay = { mediaTentativeAutoPlay },
        http = http,
        scope = appScope,
        navigateCap = { session.capabilities.value["ObjectMediaNavigate"] ?: extraObjectMediaCaps["ObjectMediaNavigate"] },
    )
    private val headerLabel = JLabel(PcStrings.desktop("Connecting…"))
    private val statusLabel = SwingSafeText.disableHtml(PcAccessibleControls.accessibleStatusLabel(" "))
    private val connectionRecovery = ConnectionRecoveryController()
    private val connectionBanner = ConnectionBannerPanel(
        onReconnect = { reconnectSession() },
        onReturnToLogin = { logoutToLogin() },
        onReviewOutbox = { openPostDisconnectOutboxDialog() },
    )
    private val refreshBalanceButton = JButton(PcStrings.desktop("Refresh L$"))
    // L$ payments (mirror cycle 77): the tappable balance pill — opens
    // the L$ Balance & Payments dialog (live balance, sent payments,
    // transaction history). The per-tab Pay buttons open the confirmed
    // payment modal for the selected resident / nearby avatar.
    private val paymentsButton = JButton(PcStrings.desktop("L$ Payments"))
    private val paymentNoticeLog = PcPaymentNoticeLog()
    private val checkUpdatesButton = JButton(PcStrings.desktop("Check for Updates"))
    // Self-update (mirror cycle 76, C4 — spec §5.4): the inline status
    // line beside the Check for Updates button, mirroring the trunk's
    // UpdateSettingsRow placement by the version line, plus inline
    // cancel / install / install-on-exit actions for non-blocking staging.
    private val updateStatusLabel = PcAccessibleControls.accessibleStatusLabel(" ")
    private val updateCancelButton = JButton(PcStrings.desktop("Cancel"))
    private val updateInstallButton = JButton(PcStrings.desktop("Restart now"))
    private val updateDeferButton = JButton(PcStrings.desktop("Install on exit"))
    private val shutdownStarted = AtomicBoolean(false)
    // Bug reporting (mirror cycle 64): the MANUAL "Send bug report
    // now" button in the header action row — the bridge has no
    // Help/About menu, so this is its home. Prompts for an optional
    // note, captures a MANUAL report, and sends it even when
    // automatic sending is off (the user asked for this one).
    private val sendBugReportButton = JButton(PcStrings.shell("shell_bug_report_send_bug_report"))
    // Diagnostics (modernization 2026-12-04, G-D1): a header button
    // in BOTH window shapes — the registry's Diagnostics panel stays
    // HIDDEN in the docked model until its O4 migration, so this
    // dialog is the reachable surface today.
    private val diagnosticsButton = JButton(PcStrings.base("screen.diagnostics"))
    private val directorButton = JButton(PcStrings.desktop("DIRECTOR"))
    // Mirror cycle 343 (PresenceAndLogsUi, a60b1d1c — Android's
    // PresenceStatusChip in the ChatScreen header + the account hub
    // in Root.kt): the header presence button. The dot + label show
    // the live status; clicking opens the alt switcher (presence
    // quick-picker + saved accounts), whose Edit button opens the
    // presence settings dialog.
    private val presenceButton = JButton(PcStrings.desktop("● Online"))
    private val logoutButton = JButton(PcStrings.desktop("Log out"))
    private val disconnectDialogGate = DisconnectDialogGate()
    private val tabs = JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT)
    private var categorizedTabs: PcCategorizedTabs? = null
    private var sessionMenuBar: PcSessionMenuBar? = null
    private var tabbedPanelComponents: Map<String, JComponent> = emptyMap()
    private val confirmSessionExitBox = JCheckBox(PcStrings.desktop("Ask for confirmation before closing or logging out while connected"))

    // Text styles for the chat panes. C1 (Android 1440e2c4 parity, G-T2):
    // these are functions of the CURRENT theme, not fixed values — the old
    // Color.GRAY / fixed-hex styles failed contrast on dark palettes, and a
    // live theme switch must recolour new lines. Lines already rendered
    // keep the colours they were rendered with. Name colours stay
    // accessibility-owned (AccessibilityCues.chatNameColor, U-74) and are
    // untouched here. System/history lines use ink2 (de-emphasised text);
    // object/outgoing lines use the info/ok status tokens lifted to the
    // 4.5 text floor by PcTheme.chatTextColor (the tokens themselves are
    // chrome-enforced at 3.0, which is not enough for body text).
    private val normalAttrs = SimpleAttributeSet()
    private fun systemAttrs() = SimpleAttributeSet().apply {
        StyleConstants.setItalic(this, true)
        StyleConstants.setForeground(this, PcTheme.colors.ink2)
    }
    private fun objectAttrs() = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, PcTheme.chatTextColor(PcTheme.colors.info))
    }
    private fun outgoingAttrs() = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, PcTheme.chatTextColor(PcTheme.colors.ok))
    }
    // U-54: history lines — service rows, not live arrivals. Italic
    // ink2 like a system line, but its own set (the [history] text
    // marker carries the distinction in plain text too).
    private fun historyAttrs() = SimpleAttributeSet().apply {
        StyleConstants.setItalic(this, true)
        StyleConstants.setForeground(this, PcTheme.colors.ink2)
    }
    // Modernization pass 2: a mention of the signed-in resident —
    // bold, on the accent colour lifted to the text floor, so the
    // line reads as addressed-to-you at a glance (official 26.5 /
    // Firestorm mention highlighting).
    private fun mentionAttrs() = SimpleAttributeSet().apply {
        StyleConstants.setBold(this, true)
        StyleConstants.setForeground(this, PcTheme.chatTextColor(PcTheme.colors.pri))
        StyleConstants.setBackground(this, PcTheme.colors.surf2)
    }

    // U-54: the transcript-consent toggle (the core's
    // KeepConversationLogTranscripts > 1 gate). Its state is set from
    // the stored consent after login; a user toggle saves + applies
    // immediately and re-renders the open transcript. setSelected
    // fires no ActionEvent, so the post-login push cannot trip this.
    private val transcriptConsentCheck = JCheckBox(PcStrings.desktop("Keep conversation transcripts")).apply {
        toolTipText = PcStrings.desktop("Cross-device chat history (U-54): when off, service history is never shown or synced.")
        addActionListener {
            val consent = isSelected
            runCatching {
                val account = AppConfig.load()
                ChatHistoryConsentStore.saveConsent(consent, account.gridKey, account.username)
                session.chatHistoryStore.transcriptConsent = consent
            }
            imTranscriptState.reset()
            tornOffTranscriptStates.values.forEach { it.reset() }
            renderImTranscript()
            renderTornOffTranscripts()
        }
    }

    // Local chat tab.
    private val localChatPane = JTextPane()
    private val sayField = PcAccessibleControls.accessibleTextField("Local chat message")
    private val chatRangeCombo = PcAccessibleControls.accessibleComboBox(
        "Local chat range",
        LocalChatRange.entries.map { it.label }.toTypedArray(),
    ).apply {
        selectedIndex = LocalChatRange.SAY.ordinal
        toolTipText = "Local chat range (Enter = selected, Shift+Enter = Whisper, Ctrl+Enter = Shout)"
    }
    private val sayButton = JButton(LocalChatRange.SAY.label)
    // U-65 (mirror cycle 30): the FILTER button (spec §1.1) beside
    // the composer — opens the MESSAGE RULES · OMNIFILTER editor
    // floater. The core has landed, so the button is live whenever
    // the window is up; the editor itself is honest about whether
    // a live session exists (rules are stored and apply at the next
    // login when there is none). It carries no badge, no count:
    // the filter log is the evidence, not a header number.
    private val filterButton = JButton(PcStrings.desktop("FILTER")).apply {
        toolTipText = PcStrings.desktop("Message rules (Omnifilter)")
    }
    private var shownLocalIds = HashSet<Long>()

    private fun mutedTextChatIds(): Set<Uuid> =
        session.muteStore.entries.value
            .filter { it.flags and MuteFlags.TEXT_CHAT != 0 }
            .map { it.id }.toSet()

    // Mirror cycle 90 (PR #12): chat announcements — the coalescer
    // suppresses scrollback on mount, ignores outgoing + muted, and
    // coalesces bursts over 1500 ms into one polite announcement on
    // the local transcript pane (its stable name is preserved).
    private val chatLiveRegion = PcLiveRegion(localChatPane, preserveName = true)
    private val chatAnnouncer = PcChatAnnouncer(
        chatLiveRegion,
        mutedIds = ::mutedTextChatIds,
    )

    // IM tab.
    private val conversationModel = DefaultListModel<ConversationSummary>()
    private val conversationList = JList(conversationModel)
    private val imTranscript = JTextPane()
    private val imLiveRegion = PcLiveRegion(imTranscript, preserveName = true)
    private var imAnnouncerPartner: Uuid? = null
    private var imChatAnnouncer: PcChatAnnouncer? = null
    private val imField = PcAccessibleControls.accessibleTextField("Instant message")
    private val imSendButton = JButton(PcStrings.base("profile.send_im"))
    private val newImField = PcAccessibleControls.accessibleTextField("Avatar UUID")
    private val newImButton = JButton(PcStrings.desktop("Open"))
    private val imTypingLabel = PcAccessibleControls.accessibleStatusLabel(" ")
    private var typingSignalled = false
    private var selectedPartner: Uuid? = null
    private val manualPartners = LinkedHashSet<Uuid>()
    private var updatingConversations = false
    private var currentConversationSummaries: List<ConversationSummary> = emptyList()
    private var fallbackIncomingNames: Map<Uuid, String> = emptyMap()
    private var lastImSessionKey: Uuid? = null
    private val imTranscriptState = IncrementalTranscriptState<Uuid?>()

    // Friends tab.
    private val friendsModel = DefaultListModel<Friend>()
    private val friendsList = JList(friendsModel)
    private val friendProfileButton = JButton(PcStrings.desktop("View profile"))
    private val friendImButton = JButton("IM")
    private val friendTeleportButton = JButton(PcStrings.desktop("Offer teleport"))
    private val friendRequestTpButton = JButton(PcStrings.desktop("Request TP"))
    private val friendPayButton = JButton(PcStrings.desktop("Pay L$…"))
    private val friendShareButton = JButton(PcStrings.desktop("Share item…"))
    private val friendRemoveButton = JButton(PcStrings.desktop("Remove friend"))
    private val friendContactSetsButton = JButton(PcStrings.desktop("Contact Sets…"))
    private val friendReportAbuseButton = JButton(PcStrings.desktop("Report Abuse…"))
    private val friendContactSetFilterCombo = JComboBox<String>()
    private var contactSetsState: ContactSetState =
        PcContactSetsStore.load(pcChatLogAccountKey(gridKey, loginResult.fullName))
    private val friendSeeOnlineBox = JCheckBox(PcStrings.desktop("See Online"))
    private val friendSeeOnMapBox = JCheckBox(PcStrings.desktop("See on Map"))
    private val friendModifyObjectsBox = JCheckBox(PcStrings.desktop("Modify Objects"))
    private var syncingFriendRights = false
    private val friendUuidField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Resident name or UUID"))
    private val friendLookupButton = JButton(PcStrings.desktop("Lookup"))
    private val friendLookupModel = DefaultListModel<PeopleHit>()
    private val friendLookupList = JList(friendLookupModel)
    private val friendLookupScroll = JScrollPane(friendLookupList)
    private val friendMessageField = PcAccessibleControls.accessibleTextField(
        PcStrings.desktop("Message"),
        "Would you like to be my friend?",
    )
    private val friendRequestButton = JButton(PcStrings.desktop("Send friend request"))

    // Nearby tab.
    private val nearbyModel = DefaultListModel<NearbyAvatar>()
    private val nearbyList = JList(nearbyModel)
    private val nearbySearchField = JTextField(14)
    private val nearbyFilterCombo = JComboBox(PcRadarAvatarFilter.entries.toTypedArray())
    private val nearbySortCombo = JComboBox(PcRadarAvatarSort.entries.toTypedArray())
    private val nearbyImButton = JButton("IM")
    private val nearbyFriendButton = JButton(PcStrings.desktop("Friend request"))
    private val nearbyTeleportButton = JButton(PcStrings.desktop("Offer teleport"))
    private val nearbyPayButton = JButton(PcStrings.desktop("Pay L$…"))
    private val nearbyReportAbuseButton = JButton(PcStrings.desktop("Report Abuse…"))
    private var nearbyRangeInitialized = false
    private var nearbyInChatRange: Map<Uuid, String> = emptyMap()
    private var lastNearbyRegionHandle: Long? = null

    // Offers tab.
    private val offersModel = DefaultListModel<PendingOffer>()
    private val offersList = JList(offersModel)
    private val offerDetailArea = JTextArea()
    private val acceptOfferButton = JButton(PcStrings.base("common.accept"))
    private val declineOfferButton = JButton(PcStrings.base("common.decline"))
    // Mirror cycle 82 (PR #5 offer cards): Block declines + mutes the
    // sender, and the counter shows which offer of N is selected.
    private val offerBlockButton = JButton(PcStrings.shell("chat_action_block"))
    private val offerCounterLabel = JLabel("")
    private val experienceStore = PcExperienceStore()
    private val worldAdminGateway: PcWorldAdminGateway by lazy { PcSessionWorldAdminGateway(session) }
    private val expOfferCardPanel = JPanel(BorderLayout(6, 4))
    private val expOfferTitleLabel = JLabel("")
    private val expOfferDetailArea = JTextArea(3, 40)
    private val expOfferCounterLabel = JLabel("")
    private val expOfferAllowButton = JButton(PcStrings.desktop("Allow"))
    private val expOfferBlockButton = JButton(PcStrings.desktop("Block"))
    private val expOfferIgnoreButton = JButton(PcStrings.desktop("Ignore"))
    private var offersTabIndex = -1
    private var offersTabComponent: java.awt.Component? = null
    private var profileTabComponent: java.awt.Component? = null
    private val allTabEntries = mutableListOf<Pair<String, java.awt.Component>>()

    // Groups tab: the groups list plus the selected group's chat (U-14).
    private val groupsModel = DefaultListModel<GroupInfo>()
    private val groupsList = JList(groupsModel)
    private val groupTranscript = JTextPane()
    private val groupLiveRegion = PcLiveRegion(groupTranscript, preserveName = true)
    private var groupAnnouncerGroup: Uuid? = null
    private var groupChatAnnouncer: PcChatAnnouncer? = null
    private val groupChatField = PcAccessibleControls.accessibleTextField("Group chat message")
    private val groupChatSendButton = JButton(PcStrings.base("common.send"))
    private val groupOpenButton = JButton(PcStrings.desktop("Open chat"))
    private val groupLeaveButton = JButton(PcStrings.desktop("Leave chat"))
    private val groupInspectButton = JButton(PcStrings.desktop("Inspect Group…"))
    private val groupCreateButton = JButton(PcStrings.desktop("Create Group…"))
    private val groupSearchField = JTextField(12)
    private val groupSortCombo = JComboBox(PcGroupListSortMode.entries.toTypedArray())
    private val groupUnreadTracker = PcGroupUnreadTracker()
    private val openGroupInspectors = LinkedHashMap<Uuid, GroupInspectorDialog>()
    private lateinit var groupRosterSidebar: GroupRosterSidebar
    private val groupActivateButton = JButton(PcStrings.desktop("Activate"))
    private val groupClearTagButton = JButton(PcStrings.desktop("Clear tag"))
    private val groupLeaveMembershipButton = JButton(PcStrings.desktop("Leave group…"))
    private var selectedGroup: Uuid? = null
    private var activeGroupId: Uuid? = null
    private val openGroups = HashSet<Uuid>()
    private val groupRightTabs = JTabbedPane()
    private val groupInfoSummaryArea = JTextArea()
    private val groupRolesModel = DefaultListModel<GroupRole>()
    private val groupRolesList = JList(groupRolesModel)
    private val groupMembersModel = DefaultListModel<GroupMember>()
    private val groupMembersList = JList(groupMembersModel)
    private val groupInfoRefreshButton = JButton(PcStrings.desktop("Refresh info"))
    private val groupInfoStatusLabel = JLabel(PcStrings.desktop("Select a group to inspect its details."))
    private val groupInviteField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Invite resident:"))
    private val groupInviteButton = JButton(PcStrings.desktop("Invite"))
    private var groupInfoFetchJob: Job? = null
    private val groupInfoTimedOut = HashSet<Uuid>()
    // Modernization pass 2 (ChatModern.kt): per-group snooze state,
    // persisted per account; torn-off IM windows; adaptive quality.
    private var groupSnoozes: Map<Uuid, Long> = GroupSnooze.load(gridKey, loginResult.fullName)
    private val groupSnoozeButton = JButton(PcStrings.desktop("Snooze group"))
    private var tornOffPartners: Set<Uuid> = emptySet()
    private val tornOffFrames = mutableMapOf<Uuid, JFrame>()
    private val tornOffPanes = mutableMapOf<Uuid, JTextPane>()
    private val tornOffSendControls = mutableMapOf<Uuid, Pair<JTextField, JButton>>()
    private val tornOffAnnouncers = mutableMapOf<Uuid, PcChatAnnouncer>()
    private val tornOffTranscriptStates = mutableMapOf<Uuid, IncrementalTranscriptState<Uuid>>()
    private val tornOffAutoReplaceBinders = mutableMapOf<Uuid, PcAutoReplaceComposerBinder>()
    private val tornOffFindBars = mutableMapOf<Uuid, PcTranscriptFindBar>()
    private var outfitsSessionAdapterRef: PcOutfitsSessionAdapter? = null
    private var inventoryActionsAdapterRef: PcInventoryActionsSessionAdapter? = null
    private var outboxReconnectReviewOffered = false
    private var autoReplaceEnabled: Boolean = AppConfig.load().autoReplaceEnabled
    private var autoReplaceLists: List<PcAutoReplaceList> = PcAutoReplaceStore.load(gridKey, AppConfig.load().username)
    private var sayAutoReplaceBinder: PcAutoReplaceComposerBinder? = null
    private var imAutoReplaceBinder: PcAutoReplaceComposerBinder? = null
    private var groupAutoReplaceBinder: PcAutoReplaceComposerBinder? = null
    private var localFindBar: PcTranscriptFindBar? = null
    private var imFindBar: PcTranscriptFindBar? = null
    private var groupFindBar: PcTranscriptFindBar? = null
    private val chatTranslationEngine = PcHttpChatTranslationEngine(
        configProvider = {
            val cfg = AppConfig.load()
            PcChatTranslationConfig(
                enabled = cfg.translationEnabled,
                endpointUrl = cfg.translationEndpointUrl,
                targetLanguage = cfg.translationTargetLanguage,
                autoTranslateLocal = cfg.translationAutoLocal,
            )
        },
    )
    private val autoReplaceEnabledBox = JCheckBox(PcStrings.desktop("Enable Firestorm Auto-Replace in chat"))
    private val autoReplaceManageButton = JButton(PcStrings.desktop("Manage Auto-Replace Lists…"))
    private val translationEnabledBox = JCheckBox(PcStrings.desktop("Enable chat translation (HTTPS)"))
    private val translationAutoLocalBox = JCheckBox(PcStrings.desktop("Auto-translate incoming local chat"))
    private val translationEndpointField = PcAccessibleControls.accessibleTextField(
        PcStrings.desktop("Translation HTTPS endpoint"),
    ).apply { columns = 28 }
    private val translationTargetCombo = JComboBox(PcSupportedTranslationLanguages.all.toTypedArray()).apply {
        renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val lang = value as? PcChatTranslationLanguage
                text = if (lang != null) "${lang.displayName} (${lang.code})" else ""
                return c
            }
        }
    }
    private val translationApiKeyField = JPasswordField(20)
    private val translationApplyButton = JButton(PcStrings.desktop("Save translation settings"))
    private val imDetachButton = JButton(PcStrings.desktop("Detach conversation"))
    private val imShareButton = JButton(PcStrings.desktop("Share item…"))
    private var adaptiveQuality: PcAdaptiveQualityController? = null
    private val adaptiveQualityBox = JCheckBox(PcStrings.desktop("Adaptive quality (auto-lower preset on sustained low FPS, restore on headroom)"))
    // Mirror cycle 82 (PR #5): the conversation rows behind the groups
    // list's preview/Live/notice rendering, rebuilt on every flow tick.
    private var groupRowsById: Map<Uuid, PcGroupConversation> = emptyMap()
    private val groupTranscriptState = IncrementalTranscriptState<Uuid?>()
    private var lastGroupChatEntries: List<ChatEntry>? = null
    // Mirror cycle 82 (PR #5): pending chat-session invitations from the
    // group store — the first one, with Accept / Dismiss.
    private val inviteLabel = JLabel("")
    private val inviteAcceptButton = JButton(PcStrings.desktop("Accept invite"))
    private val inviteDismissButton = JButton(PcStrings.base("common.dismiss"))

    // Group notices (U-14, C2): the selected group's notice list + detail.
    private val noticesModel = DefaultListModel<GroupNoticeSummary>()
    private val noticesList = JList(noticesModel)
    private val noticeDetailArea = JTextArea()
    private val noticeRefreshButton = JButton(PcStrings.desktop("Refresh notices"))
    private val noticeNewButton = JButton(PcStrings.desktop("New notice…"))
    private val noticeSearchField = JTextField(12)
    private val noticeSortCombo = JComboBox(PcGroupNoticeSortMode.entries.toTypedArray())
    private val noticeAttachmentsOnlyBox = JCheckBox(PcStrings.desktop("Attachments only"))
    private val noticeAcceptAttachmentButton = JButton(PcStrings.desktop("Accept attachment"))
    private val noticeDeclineAttachmentButton = JButton(PcStrings.desktop("Decline attachment"))
    private val noticesOnBox = JCheckBox(PcStrings.desktop("Group notices on"))
    private var selectedNoticeId: Uuid? = null
    private val noticesRequested = HashSet<Uuid>()
    private val noticeDetailRequested = HashSet<Uuid>()
    // Mirror cycle 82 (PR #5): bridge-local attachment answers (the
    // base's GroupNotice carries no attachment state, B5) and the .ics
    // export for event-like notices.
    private val noticeAnswers = HashMap<Uuid, Boolean>()
    private val noticeExportIcsButton = JButton(PcStrings.shell("social_info_export_ics"))

    // Transactions tab (U-21 + local persistent CSV archive): merged multi-session ledger.
    private val transactionsModel = DefaultListModel<String>()
    private val transactionsList = JList(transactionsModel)
    private val transactionsTotalsLabel = JLabel(" ")
    private val transactionsSearchField = PcAccessibleControls.accessibleTextField("Search transactions", columns = 16)
    private val transactionsDirectionCombo = PcAccessibleControls.accessibleComboBox("Transaction direction", PcLedgerDirectionFilter.entries.toTypedArray())
    private val transactionsStatusCombo = PcAccessibleControls.accessibleComboBox("Transaction status", PcLedgerStatusFilter.entries.toTypedArray())
    private val transactionsExportCsvButton = JButton(PcStrings.desktop("Export CSV"))
    private var transactionsFilteredRecords: List<PcLedgerRecord> = emptyList()
    private var pcTransactionLedgerHost: PcTransactionLedgerHost? = null
    private var pcSpendGuardrailHost: PcSpendGuardrailHost? = null
    private var transactionsGuardrailSummaryRow: PcSpendGuardrailSummaryRow? = null
    private var preferencesGuardrailSummaryRow: PcSpendGuardrailSummaryRow? = null

    // Mute tab (U-15): the core's mute list, with add/unmute.
    private val muteModel = DefaultListModel<app.linkpoint.core.mute.MuteEntry>()
    private val muteList = JList(muteModel)
    private val muteUuidField = PcAccessibleControls.accessibleTextField("UUID")
    private val muteNameField = PcAccessibleControls.accessibleTextField("Name")
    private val muteTypeCombo = PcAccessibleControls.accessibleComboBox("Kind", arrayOf("Resident", "Object", "Group", "Name"))
    private val muteAddButton = JButton(PcStrings.desktop("Mute"))
    private val muteRemoveButton = JButton(PcStrings.desktop("Unmute selected"))

    // Inventory tab: folder tree + item list over session.inventory.
    private var inventoryPanel: InventoryPanel? = null

    // Shared object selection model & creation suite (Wave 1 & Wave 2).
    private val objectSelectionModel = PcObjectSelectionModel()
    private var buildStudioPanel: BuildStudioPanel? = null
    private var scriptEditorWindow: ScriptEditorWindow? = null

    private fun openScriptEditorTab(
        title: String,
        itemId: app.linkpoint.base.Uuid,
        objectId: app.linkpoint.base.Uuid? = null,
        assetId: app.linkpoint.base.Uuid? = null,
    ) {
        val editor = scriptEditorWindow ?: ScriptEditorWindow(session, appScope) { msg ->
            statusLabel.text = msg
        }.also { scriptEditorWindow = it }
        editor.openScript(title = title, itemId = itemId, objectId = objectId, assetId = assetId)
    }

    private fun openObjectBuyDialog(localId: Long, fullId: app.linkpoint.base.Uuid?) {
        val initialProps = fullId?.let { session.propertiesStore[it] }
        ObjectBuyDialog(
            owner = frame,
            session = session,
            scope = appScope,
            localId = localId,
            objectId = fullId,
            initialProps = initialProps,
            onStatus = { msg -> statusLabel.text = msg },
        ).isVisible = true
    }

    // Search / Profile / Area search tabs (U-25 / U-26 / U-51 shell wiring).
    private var searchPanel: SearchPanel? = null
    private var profilePanel: ProfilePanel? = null
    private var recentPeopleTracker: RecentPeopleTracker? = null
    private var recentPeoplePanel: RecentPeoplePanel? = null
    private var calendarReminderScheduler: CalendarReminderScheduler? = null
    private var calendarPanel: CalendarPanel? = null
    private var calendarReminderTimer: javax.swing.Timer? = null
    private var areaSearchPanel: AreaSearchPanel? = null
    private var teleportNav: TeleportNavigationCoordinator? = null
    private var teleportPanel: PcTeleportPanel? = null
    private var assetBlacklistPanel: AssetBlacklistPanel? = null
    private var objectsPanelRef: PcObjectsPanel? = null
    private var objectsTabbedPane: JTabbedPane? = null
    private var materialEditorPanelRef: MaterialEditorPanel? = null
    private var animationOverridePanel: AnimationOverridePanel? = null
    // Client-side AO (mirror cycle 339 — D261 as landed on Android
    // in a60b1d1c): the host owns the per-account profile +
    // controller + live-apply; the panel is the drawer UI.
    private var pcAoHost: PcAoHost? = null
    private var pcAoPanel: PcAoPanel? = null
    private var unifiedAoPanel: PcUnifiedAoPanel? = null
    private var moreHubPanel: PcMoreHubPanel? = null
    private var showDeveloperPreviewPanels: Boolean = false
    // Mirror cycle 340 (ChatLogStore, a60b1d1c): the host owns the
    // per-account transcript append from the session's chat feed; the
    // panel is the search/filter/export UI.
    private var pcChatLogHost: PcChatLogHost? = null
    private var pcChatLogPanel: PcChatLogPanel? = null
    // Mirror cycle 343 (PresenceAndLogsUi, a60b1d1c): the host owns
    // the presence config + auto-reply policy + live-apply; the
    // header chip (below) opens the alt switcher, whose Edit button
    // opens the presence settings dialog.
    private var pcPresenceHost: PcPresenceHost? = null
    // Mirror cycle 344 (QuickPrefsDrawer, a60b1d1c): the panel is the
    // drawer UI; the host is an anonymous PcQuickPrefsHost built at
    // login (see the 3D-view block below) because it needs the live
    // 3D view's orbit camera.
    private var pcQuickPrefsPanel: PcQuickPrefsPanel? = null
    private var poserPanel: PoserPanel? = null
    private var bodyShapePanel: PcBodyShapePanel? = null
    private var animationExplorerPanel: PcAnimationExplorerPanel? = null
    private var avatarHealthCoordinator: PcAvatarHealthCoordinator? = null
    private var avatarHealthPanel: PcAvatarHealthPanel? = null
    private var gesturesPanel: PcGesturesPanel? = null
    private var cameraPanelRef: CameraPanel? = null
    private var photoToolsPanel: PhotoToolsPanel? = null
    private var snapshotPanel: SnapshotPanel? = null
    private var assetUploadPanel: PcAssetUploadPanel? = null
    private var profileTabIndex = -1

    // 3D view tab (Milestone 3): created in show(), stopped on logout/close.
    private var view3d: View3DPanel? = null

    // Bridge-local RLVa engine adapter (opt-in, default OFF; behind PcRlvaSessionAdapter seam).
    private val rlvaAdapter: PcBridgeRlvaSessionAdapter = PcBridgeRlvaSessionAdapter(
        sink = PcViewerSessionRlvaSink(session) { msg ->
            SwingUtilities.invokeLater { statusLabel.text = msg }
        },
        initialEnabled = AppConfig.load().rlvaEnabled,
    )
    private var rlvaStatusDialog: PcRlvaStatusDialog? = null
    private val eepController: PcEepController = PcEepController(
        session = session,
        http = http,
        scope = appScope,
        canSetEnvironmentCheck = { rlvaAdapter.canSetEnvironment() },
        onNotice = { msg -> SwingUtilities.invokeLater { statusLabel.text = msg } },
    )
    private var myEnvironmentsDialog: JDialog? = null
    private var myEnvironmentsPanel: PcMyEnvironmentsPanel? = null
    private var eepStudioDialog: JDialog? = null
    private var eepStudioPanel: PcEepEditorPanel? = null
    private var inventoryLockHost: PcRlvaLockedPanelHost? = null
    private var mapLockHost: PcRlvaLockedPanelHost? = null
    private var worldMapLockHost: PcRlvaLockedPanelHost? = null
    private val rlvaEnabledBox = JCheckBox(PcStrings.desktop("Enable RLVa (RestrainedLove API) — opt-in, default OFF"))
    private val rlvaOpenDialogButton = JButton(PcStrings.desktop("Open RLVa Status & Emergency Controls"))
    private val rlvaStatusLabel = JLabel(PcStrings.desktop("RLVa is OFF."))

    // Sound (Milestone 4 Phase A): unified OpenAL Soft backend + parcel audio coordinator & 7-channel mixer.
    private var soundScene: SoundScene? = null
    private var soundBackend: OpenAlSoundBackend? = null
    private var soundPreviewController: PcSoundPreviewController? = null
    private var outfitsPanelComp: PcOutfitsPanel? = null
    private var shareSessionAdapter: PcShareSession? = null
    private var parcelPanelComp: PcParcelAdminPanel? = null
    @Volatile private var audioMixerState: AudioMixerState = AudioMixerState()
    private var audioMixerPopover: AudioMixerPopover? = null
    private var syncingAudioControls = false
    private val masterMuteButton = JButton(PcStrings.desktop("Audio On"))
    private val musicToggleButton = JButton(PcStrings.desktop("Play Music"))
    private val mediaToggleButton = JButton(PcStrings.desktop("Media On"))
    private val mixerPopoverButton = JButton(PcStrings.desktop("Mixer ▾"))
    private val musicTitleLabel = SwingSafeText.plainLabel("")
    private val soundStatusLabel = PcAccessibleControls.accessibleStatusLabel(" ")

    // In-app alert engine: unread badges, clickable toast overlay, synthesized PCM chimes,
    // taskbar attention flash, and per-category Settings toggles.
    private val alertCoordinator = PcAlertCoordinator()
    @Volatile
    private var alertPrefs: PcAlertPrefs = PcAlertPrefs.fromConfig(AppConfig.load())
    private val alertChimePlayer = PcAlertChimePlayer(
        pcmSink = { clip, gain, _ -> soundBackend?.playOneShotPcm(clip, gain) == true },
        soundEnabled = { !audioMixerState.isEffectivelyMuted(AudioChannel.UI) },
        soundVolume = { (audioMixerState.effectiveGain(AudioChannel.UI) * 100f).toInt().coerceIn(0, 100) },
        outputDevice = { AppConfig.load().outputDevice.takeIf { it.isNotBlank() } },
    )
    private var alertToastOverlay: PcAlertToastOverlay? = null
    private val alertImBox = JCheckBox(PcStrings.desktop("Instant message (1:1 IM) alerts"))
    private val alertGroupBox = JCheckBox(PcStrings.desktop("Group chat alerts (honors per-group snooze)"))
    private val alertOfferBox = JCheckBox(PcStrings.desktop("Offer & invitation alerts (teleport, inventory, friendship, group)"))
    private val alertFriendOnlineBox = JCheckBox(PcStrings.desktop("Friend online / offline alerts"))
    private val alertToastsBox = JCheckBox(PcStrings.desktop("Show in-app toast popups"))
    private val alertSoundsBox = JCheckBox(PcStrings.desktop("Play UI alert chimes (uses master sound & volume)"))
    private val alertTaskbarFlashBox = JCheckBox(PcStrings.desktop("Flash taskbar button when window is unfocused"))

    // Animesh settings (U-58): the official viewer's AnimatedObjects*
    // settings, persisted per account in AppConfig and applied to the
    // session at login. Defaults are the viewer defaults (left-click off,
    // max offset 3.0 m, max size 64.0 m, debug off).
    private val animeshLeftClickBox = JCheckBox(PcStrings.desktop("Allow left-click on animated objects"))
    private val animeshOffsetSpinner = PcAccessibleControls.accessibleSpinner("Max visual offset (m)", SpinnerNumberModel(3.0, 0.5, 30.0, 0.5))
    private val animeshSizeSpinner = PcAccessibleControls.accessibleSpinner("Max bounding-box size (m)", SpinnerNumberModel(64.0, 1.0, 512.0, 1.0))
    private val animeshDebugBox = JCheckBox(PcStrings.desktop("Debug animated objects"))
    private val animeshApplyButton = JButton(PcStrings.desktop("Apply animesh settings"))
    private val animeshDefaultsButton = JButton(PcStrings.desktop("Reset to viewer defaults"))

    // HUD attachments (HUD contract §7): the viewer's "Show HUD
    // Attachments" master switch, persisted per account in AppConfig
    // (default ON) and applied to the live 3D view immediately — OFF
    // runs no HUD overlay pass and no HUD hit-testing.
    private val showHudBox = JCheckBox(PcStrings.desktop("Show HUD Attachments"))

    // Accessibility (U-74, mirror cycle 43): the Settings · 4030
    // ACCESSIBILITY pill (spec §2). Text size + colourblind preset +
    // reduce motion apply immediately on change (the file is written,
    // the chat panes re-scale / re-colour at once, no restart, no
    // session needed). High contrast is DISABLED (no Ktheme variant
    // minted — the toggle never writes `true`). Live captions is an
    // honest-unavailable line, never a toggle (no audio tap). The
    // screen-reader row is informational (Narrator/UIA + the U-60
    // text client). The remap button opens the keyboard-remap editor
    // dialog (CONTROLLER · MAPPING · 02 in bridge form). Comfort FOV
    // offers Standard only until the narrow value is pinned (G-U74-6)
    // and writes 60° into the ACTIVE preset on Apply (u61 §4
    // precedent) — only when the row was touched, so an unrelated
    // Apply never clobbers a custom FoV set in the camera editor.
    // `accessibilitySettings` is the session window's live copy (the
    // chat cue-split reads it); `chatBaseFontSize` is the chat panes'
    // font size before any scaling, captured once.
    private val textScaleBox = PcAccessibleControls.accessibleComboBox<String>("Text size")
    private val colourblindBox = PcAccessibleControls.accessibleComboBox<String>("Colourblind preset")
    private val highContrastBox = JCheckBox(PcStrings.desktop("High contrast theme")).apply { isEnabled = false }
    private val reduceMotionBox = JCheckBox(PcStrings.desktop("Reduce motion (crossfades instead of UI transitions)"))
    private val remapButton = JButton(PcStrings.desktop("Edit keyboard remapping…"))
    private val comfortFovBox = PcAccessibleControls.accessibleComboBox<String>("Comfort field of view")
    private val comfortFovValueLabel = JLabel(" ")
    private val accessibilityApplyButton = JButton(PcStrings.desktop("Apply accessibility settings"))
    private var accessibilitySettings = AccessibilitySettings.DEFAULT
    private var chatBaseFontSize: Float? = null
    private var comfortFovTouched = false

    // Game controller (design §14 U-55, mirror cycle 56): the XInput
    // gamepad adapter's Settings section — enable, sensitivity,
    // dead zone, stick-Y inversion, start mode, send-to-server, and
    // the per-action rumble toggles, persisted per account in
    // AppConfig and applied to the live bridge on Apply and at login.
    // The gate line shows the region's GameControlEnabled state; the
    // adapter idles while the gate is closed (see GameControl.kt).
    private val gamepadEnableBox = JCheckBox(PcStrings.desktop("Gamepad enabled (XInput controller)"))
    private val gamepadSensitivitySlider = PcAccessibleControls.accessibleSlider(
        "Sensitivity",
        1.0f,
        5,
        20,
        PcSliderValueUnit.MULTIPLIER,
        initialSliderValue = 10,
        valueTransform = { it / 10f },
    )
    private val gamepadDeadZoneSlider = PcAccessibleControls.accessibleSlider(
        "Dead zone (all axes)",
        2048f,
        0,
        16384,
        PcSliderValueUnit.INTEGER,
    )
    private val gamepadInvertLeftYBox = JCheckBox(PcStrings.desktop("Invert left stick Y"))
    private val gamepadInvertRightYBox = JCheckBox(PcStrings.desktop("Invert right stick Y"))
    private val gamepadModeBox = PcAccessibleControls.accessibleComboBox("Start mode", arrayOf("Avatar", "Mouselook", "Flycam", "Cursor"))
    private val gamepadSendBox = JCheckBox(PcStrings.desktop("Send game-control data to server"))
    private val gamepadRumbleTeleportBox = JCheckBox(PcStrings.desktop("Rumble on teleport"))
    private val gamepadRumbleImBox = JCheckBox(PcStrings.desktop("Rumble on instant message"))
    private val gamepadRumbleCollisionBox = JCheckBox(PcStrings.desktop("Rumble on collision"))
    private val gamepadApplyButton = JButton(PcStrings.desktop("Apply gamepad settings"))
    private val gamepadGateLabel = JLabel(PcStrings.desktop("Gamepad: region gate not checked yet — it is read at login."))
    private var gameControlBridge: GameControlBridge? = null

    // Movement preferences + virtual touch joystick (mirror cycle
    // 338 — Android a60b1d1c): the on-screen World movement pad
    // mode (D-Pad / Touch Joystick) + the joystick's horizontal-axis
    // mapping (Turn / Strafe), persisted per account in AppConfig
    // under Android's exact keys and applied to the live 3D view on
    // Apply and at login (View3DPanel.applyMovementSettings). The
    // mode picker enables only while JOYSTICK is selected — the
    // mapping means nothing under DPAD, and greying it out says so
    // instead of silently storing a dead value.
    private val movementStyleBox = PcAccessibleControls.accessibleComboBox("Movement control", arrayOf("D-Pad", "Touch Joystick"))
    private val joystickModeBox = PcAccessibleControls.accessibleComboBox("Joystick horizontal axis", arrayOf("Turn Left / Right", "Strafe Left / Right"))
    private val movementApplyButton = JButton(PcStrings.desktop("Apply movement settings"))
    private val movementStatusLabel = JLabel(" ")

    // Gamepad mapping visualizer (design §14 U-55, mirror cycle 126
    // — the cycle-123 follow-up §§1–5): the Settings tab's
    // PcGamepadMappingPanel (preset chips + controller diagram +
    // rebind dialog) and its live mapper session. The panel is built
    // in the Settings tab from the stored mapping; the session is
    // active only while the panel is showing, so polled frames are
    // telemetry there and world input everywhere else (see
    // GamepadMapping.kt). Main.kt owns both — the bridge only gains
    // the onFrame/onZoomDelta/onTriggerAction hooks (GameControl.kt).
    private var gamepadMappingPanel: PcGamepadMappingPanel? = null
    private val gamepadMapperSession = PcGamepadMapperSession()

    // Simplified / onboarding mode (design §14 U-56, mirror cycle 61):
    // the Settings section's mode picker + readouts. The mode itself
    // lives in the session (core ViewerModeState, loaded from the
    // per-account file before the tabs are built in show()); the combo
    // flips it live on Apply (the core re-sends AgentUpdate at once
    // when connected — D56.6) while the menu layout applies at the
    // next login (Scenegate: at startup). `modeFirstLoginLabel` shows
    // the grid's first_login flag after connect — a DIFFERENT flag from
    // install first-run, never conflated (D56.3).
    private val modeBox = PcAccessibleControls.accessibleComboBox("Viewer mode", arrayOf("Simplified", "Extended"))
    private val modeApplyButton = JButton(PcStrings.desktop("Apply viewer mode"))
    private val modeFirstRunLabel = JLabel(" ")
    private val modeDefaultsLabel = JLabel(" ")
    private val modeFirstLoginLabel = JLabel(" ")
    private var headerModeCombo: JComboBox<String>? = null
    private var syncingViewerModeControls = false

    // Animesh line on the Nearby tab (U-58): the bridge app's form of the
    // U-57 warning-bar animesh line — how many animated objects are in
    // this region and what they cost as control avatars. The bridge app
    // has no warning bar yet; this is the honest list-only half until
    // the M3 renderer draws control avatars and culls by animesh bounds.
    private val animeshLineLabel = JLabel(PcStrings.desktop("No animated objects in this region yet."))

    // Radar summary on the Nearby tab (mirror cycle 81, PR #7): the
    // count + nearest line from summarizeNearby (Minimap.kt) — the spoken
    // announcement string, refreshed with every nearby snapshot in
    // rebuildNearby. The row format (nearbyLine) is not this line's home.
    private val nearbySummaryLabel = JLabel(PcStrings.desktop("Region radar: 0 other avatars nearby"))

    // Avatar rendering (design §14 U-57, mirror cycle 62): the Settings
    // section's render-mode controls + the Nearby tab's warning-bar
    // line. The settings live in the session (core RenderSettings,
    // loaded from the per-account files before the tabs are built in
    // show()); the controls flip them live on Apply and persist them
    // per account (RenderComplexity.kt). The warning-bar line is the
    // bridge's form of the "Not Everyone Is Rendered Fully" bar — one
    // line per avatar that is not rendered fully (complexity +
    // decision + visibility rank), over the cycle-2 animesh line.
    private val renderOthersBox = PcAccessibleControls.accessibleComboBox("Render others as", RENDER_OTHERS_MODE_LABELS.toTypedArray())
    private val renderComplexityModeBox = PcAccessibleControls.accessibleComboBox("Complexity mode", RENDER_COMPLEXITY_MODE_LABELS.toTypedArray())
    private val renderMaxComplexitySpinner = PcAccessibleControls.accessibleSpinner("Max complexity (0 = unlimited)", SpinnerNumberModel(0, 0, 1000000, 1000))
    private val renderMaxNonImpostorsSpinner = PcAccessibleControls.accessibleSpinner("Non-impostors (0–66, 66 = unlimited)", SpinnerNumberModel(12, 0, 66, 1))
    private val renderFriendsOnlyBox = JCheckBox(PcStrings.desktop("Friends only (hide all non-friends)"))
    private val renderFriendsAlwaysFullBox = JCheckBox(PcStrings.desktop("Friends always render fully"))
    private val renderNearbyExceptionsBox = JCheckBox(PcStrings.desktop("Nearby avatars are exceptions"))
    private val renderColorizeJellyBox = JCheckBox(PcStrings.desktop("Colourise jellydolls by avatar (unofficial)"))
    private val renderSettingsApplyButton = JButton(PcStrings.desktop("Apply render settings"))
    private val renderSettingsSummaryLabel = JLabel(" ")
    private val renderExceptionsArea = JTextArea(6, 40)
    private val renderExceptionsApplyButton = JButton(PcStrings.desktop("Apply render exceptions"))
    private val renderExceptionsNoteLabel = JLabel(" ")
    private val renderWarningLineLabel = JLabel(PcStrings.desktop("No avatars nearby yet."))

    // U-79 (mirror cycle 44): the Map tab's live minimap + waypoint slot
    // (MinimapPanel). Created in show(); the 1 s timer drives waypoint
    // arrival + marker refresh and is stopped on logout / window close.
    private var minimapPanel: MinimapPanel? = null
    private var minimapTimer: javax.swing.Timer? = null
    private var worldMapPanel: PcWorldMapPanel? = null

    // Wave 2 Notification Center: persistent 200-item per-agent notification
    // coordinator + Swing drawer + debit caution deduplication.
    private val notificationCenter = PcNotificationCenterCoordinator()
    private var notificationCenterPanel: PcNotificationCenterPanel? = null
    private var regionRestartBanner: PcRegionRestartBanner? = null
    private val promptedCautionOfferIds = HashSet<Uuid>()

    // Desktop Automation Hub (Quick Routines, Automation Rules, Macro Console)
    private val automationPolicy = PcAutomationPolicyController()
    private var quickRoutineRunner: QuickRoutineRunner? = null
    private var automationRuleEngine: AutomationRuleEngine? = null
    private var automationHubPanel: PcAutomationHubPanel? = null
    private var quickPrefsHostRef: PcQuickPrefsHost? = null
    @Volatile private var windowFocused: Boolean = true
    private var publishAutomationSnapshot: () -> Unit = {}

    // Macro settings (U-59): the core's MacroSettings, persisted per
    // account in MacroStore and applied to the session at login. The
    // LSL channel stays OFF unless the user ticks the box — another
    // resident's object must not drive this viewer without an opt-in.
    private val macroLslBox = JCheckBox(PcStrings.desktop("Allow in-world objects to run /lua commands (llOwnerSay)"))
    private val macroPrefixField = PcAccessibleControls.accessibleTextField("Chat-bar / console prefix", "/lua", 8)
    private val macroLslPrefixField = PcAccessibleControls.accessibleTextField("In-world (llOwnerSay) prefix", "/lua", 8)
    private val macroScriptNameField = PcAccessibleControls.accessibleTextField("Automation file name", "automation.macro", 20)
    private val macroMaxStepsSpinner = PcAccessibleControls.accessibleSpinner("Max steps per run", SpinnerNumberModel(1000, 1, 100000, 100))
    private val macroApplyButton = JButton(PcStrings.desktop("Apply macro settings"))

    // Automation tab (U-59): the /lua console — created in show().
    private var macroConsolePanel: MacroConsolePanel? = null

    // Text-mode settings (U-60): the window-shape toggle (persisted
    // in AppConfig, applies at the next login) and the no-asset-fetch
    // gate (persisted in the TextModeStore file, live on the next
    // fetch). Defaults: text mode off, assets fetch.
    private val textModeBox = JCheckBox(PcStrings.desktop("Run the session window as a text client (no 3D view)"))
    private val noAssetFetchBox = JCheckBox(PcStrings.desktop("Skip asset downloads (no textures, meshes, sounds or gesture assets)"))
    private val textModeApplyButton = JButton(PcStrings.desktop("Apply text-mode settings"))

    // Docked-layout settings (O2): the experimental docked session
    // window (spec hidden_files/o2-session-window-migration-spec.md).
    // Persisted in AppConfig, read once at session-window build time;
    // takes effect at the next login.
    private val dockedLayoutBox = JCheckBox(PcStrings.desktop("Docked layout (world-first) — takes effect at next login"))
    private val dockedLayoutApplyButton = JButton(PcStrings.desktop("Apply docked-layout settings"))
    private val dockedLayoutStatusLabel = JLabel("")

    // The live docked session window (O2), when the flag is on; null
    // in the tabbed window. Built once in show() from the already-built
    // tab components (re-parented, never rebuilt).
    private var dockedWindow: PcDockedSessionWindow? = null
    private var dockedLayoutSaver: PcDockedLayoutSaver? = null

    // Mesh LOD settings (design §6, mirror cycle 14): the Settings tab's
    // LOD section — lodFactor slider 0.01–4.00 (the 4.0 cap is a
    // Linkpoint choice, O-LOD-UI-1), avatar LOD factor DISABLED (no
    // resolver exists, §3.2), draw-distance slider 16–512 m (default
    // 192), the debug-overlay toggle (default off). Persisted in
    // AppConfig; applied to the live renderer on Apply and at login.
    // The sliders are int-based: lodFactor 1–400 maps to 0.01–4.00.
    private val lodFactorSlider = PcAccessibleControls.accessibleSlider(
        "LOD factor",
        1.0f,
        1,
        400,
        PcSliderValueUnit.MULTIPLIER,
        initialSliderValue = 100,
        valueTransform = { it / 100f },
    )
    private val lodFactorValueLabel = JLabel("1.00")
    private val lodResetButton = JButton(PcStrings.desktop("Reset LOD factor to 1.0"))
    private val avatarLodSlider = PcAccessibleControls.accessibleSlider(
        "Avatar LOD factor",
        0.5f,
        1,
        400,
        PcSliderValueUnit.MULTIPLIER,
        initialSliderValue = 50,
        valueTransform = { it / 100f },
    ).apply { isEnabled = false }
    private val drawDistanceSlider = PcAccessibleControls.accessibleSlider(
        "Draw distance",
        192f,
        16,
        512,
        PcSliderValueUnit.METERS,
    )
    private val drawDistanceValueLabel = JLabel(PcStrings.desktop("192 m"))
    private val showLodDebugBox = JCheckBox(PcStrings.desktop("Show LOD debug overlay in the 3D view"))
    private val showRenderStatsBox = JCheckBox(PC_DEVELOPER_SETTINGS_RENDER_STATS_LABEL)
    private val lodApplyButton = JButton(PcStrings.desktop("Apply LOD settings"))

    // Shadow detail (design §6, E-3 spot shadows, mirror cycle 25):
    // the viewer's RenderShadowDetail — 0 None, 1 Sun/Moon, 2
    // Sun/Moon + Projectors (SHADOW_DETAIL_LEVELS). The three radio
    // buttons are LIVE in the bridge: Apply writes the per-account
    // store and applies the level to the live renderer on the next
    // light sync. Level 1 is currently a no-op (sun shadows are a
    // later gap); the bridge renders no shadow maps — the level gates
    // the winner SELECTION only. The WinUI 3 Settings · 4030
    // GRAPHICS section translates this section at M3.
    private val shadowDetailGroup = ButtonGroup()
    private val shadowDetailButtons = ArrayList<JRadioButton>()
    private val shadowDetailApplyButton = JButton(PcStrings.desktop("Apply shadow-detail setting"))

    // Glow / bloom (design §6, E-5, mirror cycle 45): the viewer's
    // RenderGlow — Filament's built-in bloom (strength 0.325,
    // resolution 512, 4 levels, ADD blend, 1.0 threshold) behind the
    // post-processing gate. The checkbox is LIVE in the bridge: Apply
    // writes the per-account store and applies the flag to the live
    // renderer on the next glow sync. The bridge renders no bloom pass
    // — the flag gates the resolved options + post-processing state
    // only (K-M45-1). The WinUI 3 Settings · 4030 GRAPHICS section
    // translates this section at M3.
    private val glowOnBox = JCheckBox(PcStrings.desktop("Glow / bloom (RenderGlow)"))
    private val glowApplyButton = JButton(PcStrings.desktop("Apply glow setting"))

    // Graphics / render settings (design §6, mirror cycle 116 —
    // Android 6bb511b5): the trunk's GraphicsSettingsSection, translated
    // to the Swing bridge panel. The preset combo stages one of the 7
    // SL Quality & Speed presets (Apply writes the whole snapshot —
    // draw, objects, LOD, dyn-res, shadow detail, glow — exactly like
    // the trunk's applyGraphicsSnapshot, complete, no partial apply);
    // the sliders/boxes own the render-budget fields; the saved-preset
    // row is the Firestorm Save/Load workflow (max 12, codec
    // PcSavedGraphicsPresetCodec). Draw distance + LOD factor stay in
    // the LOD section above — the preset apply syncs those sliders
    // rather than duplicating them. The dyn-res box is disabled (shown
    // checked) while Battery Saver is on — the saver forces the 50–72%
    // profile regardless of the stored toggle (trap T116-5) — and the
    // stored value is preserved, never overwritten by the display
    // state. The WinUI 3 Settings · 4030 GRAPHICS section translates
    // this section at M3.
    private val graphicsPresetCombo = PcAccessibleControls.accessibleComboBox("Quality preset", PcGraphicsPreset.entries.map { it.label }.toTypedArray())
    private val graphicsPresetApplyButton = JButton(PcStrings.desktop("Apply quality preset"))
    private val maxDrawnObjectsSlider = PcAccessibleControls.accessibleSlider(
        "Max drawn objects",
        1000f,
        300,
        2500,
        PcSliderValueUnit.INTEGER,
    )
    private val maxDrawnObjectsValueLabel = JLabel(PcStrings.desktop("1000 objects"))
    private val dynamicResolutionBox = JCheckBox(PcStrings.desktop("Dynamic resolution (scale render resolution under GPU load)"))
    private val batterySaverBox = JCheckBox(PcStrings.desktop("Battery saver (50–72% render scale, 30 FPS cap)"))
    private val disableCameraConstraintsBox = JCheckBox(PcStrings.desktop("Disable camera constraints (unlock orbit bounds; RLVa limits still enforced)"))
    private val vsyncGroup = ButtonGroup()
    private val vsyncButtons = ArrayList<JRadioButton>()
    private val predictivePreloadingBox = JCheckBox(PcStrings.desktop("Predictive texture preloading (preload low-res mipmaps before objects enter view)"))
    private val hapticFeedbackBox = JCheckBox(PcStrings.desktop("Haptic feedback (3D viewport, HUD, settings)"))
    private val graphicsApplyButton = JButton(PcStrings.desktop("Apply graphics settings"))
    private val graphicsResetButton = JButton(PcStrings.desktop("Reset graphics to Recommended (Mid)"))
    private val savedPresetNameField = PcAccessibleControls.accessibleTextField("Preset name", columns = 20)
    private val savePresetButton = JButton(PcStrings.desktop("Save as preset"))
    private val savedPresetCombo = PcAccessibleControls.accessibleComboBox<String>("Saved presets")
    private val loadPresetButton = JButton(PcStrings.desktop("Load preset"))
    private val deletePresetButton = JButton(PcStrings.desktop("Delete preset"))
    private val graphicsStatusLabel = JLabel("—")

    // Bug reporting (mirror cycle 64, Joe's order Dec 1, 2026): the
    // "Send bug reports to Tinker automatically" toggle (default ON)
    // + the endpoint override field, persisted per account in
    // AppConfig. The checkbox is LIVE in the bridge: Apply writes
    // the store and rebuilds the reporter at once. OFF still
    // captures + queues reports on-device — it only stops the
    // automatic send; the MANUAL "Send bug report now" button still
    // sends. The WinUI 3 Settings · 4030 PRIVACY section translates
    // this section at M3.
    private val bugReportsBox = JCheckBox(PcStrings.desktop("Send bug reports to Tinker automatically"))
    private val bugReportEndpointField = PcAccessibleControls.accessibleTextField("Reports endpoint (blank = default)", columns = 24)
    private val bugReportsApplyButton = JButton(PcStrings.desktop("Apply bug-report settings"))
    private val bugReportManualButton = JButton(PcStrings.desktop("Send bug report now"))

    // Object-media auto-play (design §6, Phase 5 playback, mirror cycle
    // 67): the viewer's ParcelMediaAutoPlayEnable / MediaTentativeAutoPlay
    // toggles, persisted per account in AppConfig. Both default ON
    // (settings.xml defaults: both 1). The checkboxes are LIVE in the
    // bridge: Apply writes the store and the session reads the new
    // values on the next entry arrival. The WinUI 3 Settings · 4030
    // PRIVACY section translates this section at M3.
    private val mediaAutoPlayBox = JCheckBox(PcStrings.desktop("Auto-play object media (parcel setting)"))
    private val mediaTentativeBox = JCheckBox(PcStrings.desktop("Tentative auto-play (media on first view)"))
    private val parcelMusicEnabledBox = JCheckBox(PcStrings.desktop("Enable parcel music & custom radio streaming (libvlc)"))
    private val parcelMediaEnabledBox = JCheckBox(PcStrings.desktop("Enable audio-only parcel media playback (libvlc)"))
    private val sharedMediaEnabledBox = JCheckBox(PcStrings.desktop("Enable interactive Shared Media (MOAP) sheets (WebView2 / libvlc)"))
    private val allowPortableHostMediaFallbackBox = JCheckBox(PcStrings.desktop("Allow host OS libvlc / WebView2 fallback in portable mode"))
    private val mediaApplyButton = JButton(PcStrings.desktop("Apply media settings"))

    // Voice-processing settings (U-62, mirror cycle 18): the core's
    // VoiceProcessingSettings — echo cancellation + AGC on/off (viewer
    // defaults on) and the noise-suppression level 0..4 (viewer default
    // 4 = VeryHigh, llwebrtc.cpp:579-612). Persisted per account in
    // VoiceProcessingStore and applied to the session at login; Apply
    // re-applies mid-session (the engine gets them at join and on
    // update). The DSP itself is the engine's (U-32's half) — these
    // controls hand it values, they never fake processing. The
    // slider is int-based: 0–4 maps to None–VeryHigh.
    private val voiceEchoBox = JCheckBox(PcStrings.desktop("Echo cancellation (WebRTC audio processing)"))
    private val voiceAgcBox = JCheckBox(PcStrings.desktop("Automatic gain control"))
    private val voiceNsSlider = PcAccessibleControls.accessibleSlider(
        "Noise suppression",
        4f,
        0,
        4,
        PcSliderValueUnit.INTEGER,
    )
    private val voiceNsValueLabel = JLabel(PcStrings.desktop("VeryHigh (4)"))
    private val voiceProcessingApplyButton = JButton(PcStrings.desktop("Apply voice-processing settings"))

    // Recording consent (U-67, mirror cycle 22): the "Don't include me
    // in other people's recordings" toggle — Settings · 4030 PRIVACY
    // (spec §2). The toggle is LIVE in the bridge (the parity
    // reference): flip writes the per-account store, then pushes the
    // bridge-side session flag. The core push is pending B8.17 — the
    // base has no recording-consent flag yet, so there is no
    // lp_set_recording_consent to call; the WinUI 3 M2 position stays
    // visible-but-disabled per spec §8 and is NOT built here. The
    // pill label lives in the Nearby tab's north panel and stays
    // hidden until a recorder arms (spec §4 D-U67-10) — the bridge
    // has no recorder yet (U-73), so recordingArmed is false and the
    // pill shows nothing today.
    private val recordingConsentBox = JCheckBox(PcStrings.desktop("Don't include me in other people's recordings"))
    private val recordingConsentPillLabel = JLabel(" ").apply { isVisible = false }
    private val recordingConsentSession = RecordingConsentSession()
    private var recordingArmed = false

    // Motion smoothing (U-68, mirror cycle 23): the five interpolation
    // settings — Settings · 4030 GRAPHICS, MOTION SMOOTHING sub-section
    // (spec §2/§4, D-U68-3/D-U68-4). All five rows are VISIBLE and
    // DISABLED in M2: the bridge has no MotionState, no per-frame tick,
    // and no core surface to push to, so the controls show the shipped
    // defaults as display values only — NO file is written and there is
    // NO Apply button, so nothing here can claim them saved (a disabled
    // control that writes a settings file is a fake control — the
    // voice-processing precedent, D-VPS). The sim-side
    // VelocityInterpolateOn/Off send is gated on packet-capture
    // verification (G-U68-5) and does not exist here. The WinUI 3
    // Settings · 4030 GRAPHICS sub-section translates this section at
    // M3, below the six renderer rows, with the frame contract (one
    // lp_motion_tick() per rendered frame — MotionFrameContract, §5).
    // The bridge has no Filament view, so no live tick is wired here.
    private val motionVelocityBox = JCheckBox(PcStrings.desktop("VelocityInterpolate (extrapolate object motion from the last update)")).apply { isEnabled = false }
    private val motionPingBox = JCheckBox(PcStrings.desktop("PingInterpolate (advance a fresh position by ping delay)")).apply { isEnabled = false }
    private val motionInterpolationTimeField = PcAccessibleControls.accessibleTextField("InterpolationTime (seconds)", "3.0", 6).apply { isEnabled = false }
    private val motionPhaseOutField = PcAccessibleControls.accessibleTextField("InterpolationPhaseOut (seconds)", "1.0", 6).apply { isEnabled = false }
    private val motionRegionCrossingField = PcAccessibleControls.accessibleTextField("RegionCrossingInterpolationTime (seconds)", "1.0", 6).apply { isEnabled = false }

    // Asset streaming (U-69, mirror cycle 28): the streaming +
    // priority half only — Settings · 4030 NETWORK gains no new
    // rows (spec §6/§9: the bandwidth row's honest line gains the
    // streaming pointer sentence, nothing else), so this bridge
    // section is LABELS ONLY: the verbatim on-demand honest-limit
    // sentence, the M2 card state (counts live in the WinUI shell;
    // budget + on-demand rows NOT CONNECTED until the U-69 base
    // claims land), and the no-file / no-computation rules. NO
    // controls, NO Apply button, NO file is written — the shell
    // does not compute virtual sizes, sort a queue, or simulate a
    // pump in M2 (D-U69-4), and there is no base surface to push to
    // (the §8 C-ABI names are proposals only, freeze 152 stands).
    // The Diagnostics · 5020 STREAMING card, the Cache rows, and
    // the M3 streaming pill stay spec-only for the WinUI 3 shell;
    // the LOD half lives in MeshLod.kt / LodUi.kt (cycles 13/14).
    // The bridge has no Filament view, so no live tick is wired here.

    // Omnifilter + CmdLine (U-65, mirror cycle 30): the two
    // Settings · 4030 chat-behaviour rows (spec §7). The toggles are
    // LIVE in the bridge — the core has landed (remote 679aebeb),
    // so each toggle writes its per-account file immediately and
    // pushes to the session (`updateOmnifilterSettings` /
    // `updateCmdLineSettings` are plain setters, safe offline);
    // there is no Apply button. The WinUI 3 shell shows the same
    // two rows visible-but-disabled in M2 with the honest lines
    // "Message rules arrive with the U-65 core." / "Chat commands
    // arrive with the U-65 core." (D-U65-1/D-U65-4) — the section
    // carries both lines so the M2 position and the bridge-live
    // position are never confused. Omnifilter ships OFF (D-U65-2);
    // CmdLine ships ON (survey).
    private val omnifilterBox = JCheckBox(PcStrings.desktop("Message rules (Omnifilter)"))
    private val cmdLineBox = JCheckBox(PcStrings.desktop("Chat commands (CmdLine)"))

    // Interface language (U-63, mirror cycle 24): the language picker
    // — Settings · 4030 LANGUAGE. The picker is LIVE in the bridge:
    // Apply writes the per-account store, then pushes the preference
    // to the live session (the core sets the purge flag when the
    // resolved language changes and launches the UpdateAgentLanguage
    // POST). The bridge's own Swing labels stay English — the picker
    // sets the preference the core and the future WinUI shell use.
    // The public checkbox is the llGetAgentLanguage visibility choice
    // (F335.3): what scripts read, not just a UI choice.
    private val languagePickerBox = PcAccessibleControls.accessibleComboBox<String>("Language (interface)")
    private val languageSectionLabel = JLabel(PcStrings.desktop("Language (interface)"))
    private val languageHonestLabel = JLabel(PcStrings.desktop(LANGUAGE_HONEST_LINE))
    private val languageScopeLabel = JLabel(PcStrings.desktop(LANGUAGE_SCOPE_LINE))
    private val languagePublicBox = JCheckBox(PcStrings.desktop("Share my language with scripts (llGetAgentLanguage)"))
    private val languageApplyButton = JButton(PcStrings.desktop("Apply language settings"))
    // The purge-pending line (U-63, mirror cycle 27, D-LANG-6): shown
    // only while the cache-purge flag reads 1 — "Names will
    // re-translate on next start." — never claiming a purge happened.
    // The bridge holds no inventory-name cache, so the flag is cleared
    // at login with nothing to purge; the line still shows the pending
    // state honestly while the flag is set.
    private val languagePurgeLabel = JLabel(PcStrings.desktop(LANGUAGE_PURGE_LINE))

    // Per-user Windows HKCU protocol registration controls (Settings tab).
    private val protocolStatusLabel = JLabel(" ")
    private val protocolRegisterButton = JButton("Register / Re-register").apply { isEnabled = false }
    private val protocolUnregisterButton = JButton("Unregister").apply { isEnabled = false }

    // Text mode tab (U-60): the object/landmark/gesture verb UI —
    // created in show().
    private var textModePanel: TextModePanel? = null

    // Voice tab (Milestone 4 Phase B). The media engine itself is
    // installed after the window is up — see scheduleVoiceEngineInstall.
    private var voicePanel: VoicePanel? = null
    private var voiceEngine: WebRtcVoiceEngine? = null

    fun show() {
        // U-56: load the per-account viewer mode BEFORE the tabs are
        // built — the Scenegate menu trim (Messages / Friends / Groups
        // hidden in Simplified) is a layout decision made at launch,
        // and the Settings section below reads the loaded state. A
        // missing file loads the fresh default (Simplified, first run
        // pending); a corrupt file fails open to Extended (D56.2).
        // The first-run flag is cleared by connect() and persisted
        // after login in collectSession(); the mode itself is never
        // touched by that transition (D56.3).
        session.loadViewerMode(ViewerModeStore.readText(gridKey, AppConfig.load().username))

        // U-57: load the per-account render settings + exceptions
        // before the tabs are built (RenderComplexity.kt). A missing
        // file loads the official defaults / empty exceptions; a
        // corrupt file fails open per key / per line. Never a login
        // failure.
        RenderComplexityStore.loadInto(session, gridKey, AppConfig.load().username)

        // ---- Local chat tab -------------------------------------------------
        localChatPane.isEditable = false
        // Mirror cycle 90 (PR #12): the transcript pane keeps its stable
        // accessible name; announcements ride on its description.
        localChatPane.accessibleContext.accessibleName = "Local chat transcript"
        attachChatLinks(localChatPane, frame)
        val localFind = PcTranscriptFindBar(localChatPane) { onChatMessageSent() }
        localFindBar = localFind
        val sayBinder = createAutoReplaceBinder(sayField, isLocalChat = true)
        sayAutoReplaceBinder = sayBinder
        val sayRow = JPanel(BorderLayout())
        sayRow.add(sayField, BorderLayout.CENTER)
        val composerButtons = JPanel()
        composerButtons.add(sayBinder.undoChipButton)
        composerButtons.add(chatRangeCombo)
        composerButtons.add(sayButton)
        composerButtons.add(filterButton)
        sayRow.add(composerButtons, BorderLayout.EAST)
        val localTab = JPanel(BorderLayout())
        localTab.add(localFind, BorderLayout.NORTH)
        localTab.add(JScrollPane(localChatPane), BorderLayout.CENTER)
        localTab.add(sayRow, BorderLayout.SOUTH)
        localFind.bindCtrlF(localTab)
        localFind.bindCtrlF(localChatPane)

        // ---- IM tab ----------------------------------------------------------
        conversationList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        conversationList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val s = value as? ConversationSummary
                text = if (s == null) "" else {
                    val snippet = s.lastText.take(40)
                    val base = if (s.messageCount == 0) s.title else "${s.title} — $snippet"
                    val unread = s.sessionKey?.let { session.unreadCount(it) } ?: 0
                    if (unread > 0) "$base  ($unread new)" else base
                }
                return c
            }
        }
        conversationList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || updatingConversations) return@addListSelectionListener
            val s = conversationList.selectedValue ?: return@addListSelectionListener
            selectedPartner = s.partnerId
            // Opening a conversation names it active in the core, which
            // marks it read and stops its traffic counting as unread.
            runCatching { session.setActiveConversation(s.sessionKey) }
            // U-54: same prioritized history sync as openConversation.
            runCatching { session.requestChatHistory(s.partnerId) }
            renderImTranscript()
            refreshAlertBadges()
        }
        imTranscript.isEditable = false
        imTranscript.accessibleContext.accessibleName = "Instant message transcript"
        attachChatLinks(imTranscript, frame)
        val imFind = PcTranscriptFindBar(imTranscript)
        imFindBar = imFind
        val imBinder = createAutoReplaceBinder(imField, isLocalChat = false)
        imAutoReplaceBinder = imBinder
        val imSendRow = JPanel(BorderLayout())
        imSendRow.add(imField, BorderLayout.CENTER)
        val imSendEast = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(imBinder.undoChipButton)
            add(imSendButton)
        }
        imSendRow.add(imSendEast, BorderLayout.EAST)
        val imSouth = JPanel(BorderLayout())
        imSouth.add(imTypingLabel, BorderLayout.NORTH)
        imSouth.add(imSendRow, BorderLayout.SOUTH)
        val imRight = JPanel(BorderLayout())
        imRight.add(imFind, BorderLayout.NORTH)
        imRight.add(JScrollPane(imTranscript), BorderLayout.CENTER)
        imRight.add(imSouth, BorderLayout.SOUTH)
        imFind.bindCtrlF(imRight)
        imFind.bindCtrlF(imTranscript)
        val newImRow = JPanel(BorderLayout())
        newImRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Avatar UUID: "), newImField), BorderLayout.WEST)
        newImRow.add(newImField, BorderLayout.CENTER)
        newImRow.add(newImButton, BorderLayout.EAST)
        val imLeft = JPanel(BorderLayout())
        // U-54: the transcript-consent toggle rides above the
        // conversation list — the gate the stitched view renders under.
        val historyRow = JPanel(FlowLayout(FlowLayout.LEFT))
        historyRow.add(transcriptConsentCheck)
        historyRow.add(imDetachButton)
        historyRow.add(imShareButton)
        imLeft.add(historyRow, BorderLayout.NORTH)
        imLeft.add(JScrollPane(conversationList), BorderLayout.CENTER)
        imLeft.add(newImRow, BorderLayout.SOUTH)
        imLeft.preferredSize = Dimension(280, 0)
        val imTab = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, imLeft, imRight)
        // Core social communication stays enabled in both Simplified and Extended modes.

        // ---- Friends tab ------------------------------------------------------
        friendsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        friendsList.accessibleContext.accessibleName = PcStrings.desktop("Friends")
        friendsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? Friend)?.let { friend ->
                    val isBlocked = session.muteStore.entries.value.any { it.id == friend.id }
                    val resolved = ContactSets.resolve(contactSetsState, friend.id, isBlocked)
                    val baseLine = friendLine(friend)
                    val setTag = resolved.primarySet?.let { " [${it.name}]" }.orEmpty()
                    val aliasPrefix = if (resolved.hasAlias) "${resolved.alias} — " else ""
                    text = "$aliasPrefix$baseLine$setTag"
                    if (!isSelected && resolved.colorArgb != null) {
                        foreground = Color((resolved.colorArgb and 0x00FFFFFFL).toInt())
                    }
                }
                return c
            }
        }
        val friendsFilterBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        friendsFilterBar.add(JLabel(PcStrings.desktop("Contact Set:")))
        friendsFilterBar.add(friendContactSetFilterCombo)
        friendsFilterBar.add(friendContactSetsButton)
        refreshContactSetFilterChoices()
        friendContactSetFilterCombo.addActionListener { rebuildFriends(session.friends.value) }
        friendsList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) syncFriendPermissionControls()
        }
        val friendsPopupListener = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) showFriendsContextMenu(e.point)
            }
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) showFriendsContextMenu(e.point)
            }
        }
        friendsList.addMouseListener(friendsPopupListener)
        friendSeeOnlineBox.accessibleContext.accessibleName = PcStrings.desktop("See Online")
        friendSeeOnMapBox.accessibleContext.accessibleName = PcStrings.desktop("See on Map")
        friendModifyObjectsBox.accessibleContext.accessibleName = PcStrings.desktop("Modify Objects")
        friendSeeOnlineBox.isEnabled = false
        friendSeeOnMapBox.isEnabled = false
        friendModifyObjectsBox.isEnabled = false
        val friendPermissionsBar = JPanel(FlowLayout(FlowLayout.LEFT))
        friendPermissionsBar.add(JLabel(PcStrings.desktop("Permissions:")))
        friendPermissionsBar.add(friendSeeOnlineBox)
        friendPermissionsBar.add(friendSeeOnMapBox)
        friendPermissionsBar.add(friendModifyObjectsBox)
        val friendActions = JPanel(FlowLayout(FlowLayout.LEFT))
        friendActions.add(friendProfileButton)
        friendActions.add(friendImButton)
        friendActions.add(friendTeleportButton)
        friendActions.add(friendRequestTpButton)
        friendActions.add(friendPayButton)
        friendActions.add(friendShareButton)
        friendActions.add(friendRemoveButton)
        friendActions.add(friendReportAbuseButton)
        friendUuidField.accessibleContext.accessibleName = PcStrings.desktop("Resident name or UUID")
        friendMessageField.accessibleContext.accessibleName = PcStrings.desktop("Message")
        friendLookupList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        friendLookupList.accessibleContext.accessibleName = PcStrings.desktop("Resident name or UUID")
        friendLookupList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PeopleHit)?.let { text = formatPeopleLookupRow(it) }
                return c
            }
        }
        friendLookupScroll.preferredSize = Dimension(0, 76)
        friendLookupScroll.isVisible = false
        val friendRequestForm = JPanel(GridBagLayout())
        fun frow(y: Int, label: String, field: JComponent, button: JButton?) {
            PcAccessibleControls.accessibleFormRow(
                friendRequestForm,
                y,
                label,
                field,
                insets = Insets(3, 6, 3, 6),
                trailing = button,
            )
        }
        frow(0, PcStrings.desktop("Resident name or UUID"), friendUuidField, friendLookupButton)
        run {
            val c = GridBagConstraints()
            c.insets = Insets(0, 6, 3, 6); c.gridx = 1; c.gridy = 1; c.gridwidth = 2
            c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1.0
            friendRequestForm.add(friendLookupScroll, c)
        }
        frow(2, PcStrings.desktop("Message"), friendMessageField, friendRequestButton)
        val friendsSouth = JPanel(BorderLayout())
        friendsSouth.add(friendPermissionsBar, BorderLayout.NORTH)
        friendsSouth.add(friendActions, BorderLayout.CENTER)
        friendsSouth.add(friendRequestForm, BorderLayout.SOUTH)
        val friendsTab = JPanel(BorderLayout())
        friendsTab.add(friendsFilterBar, BorderLayout.NORTH)
        friendsTab.add(JScrollPane(friendsList), BorderLayout.CENTER)
        friendsTab.add(friendsSouth, BorderLayout.SOUTH)
        // Core social communication stays enabled in both Simplified and Extended modes.

        // ---- Nearby tab --------------------------------------------------------
        nearbyList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        nearbyList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? NearbyAvatar)?.let { av ->
                    val masked = if (rlvaAdapter.canShowNames()) av else av.copy(
                        name = PcRlvaUiGates.displayResidentName(av.name ?: "", canShowNames = false),
                    )
                    text = nearbyLine(masked, selfRegionPosition()?.third)
                }
                return c
            }
        }
        val nearbyPopupListener = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) showNearbyContextMenu(e.point)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) showNearbyContextMenu(e.point)
            }
        }
        nearbyList.addMouseListener(nearbyPopupListener)
        nearbyList.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_CONTEXT_MENU, 0), "nearby-context-menu",
        )
        nearbyList.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK), "nearby-context-menu",
        )
        nearbyList.actionMap.put("nearby-context-menu", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) {
                val idx = nearbyList.selectedIndex
                if (idx < 0) return
                val bounds = nearbyList.getCellBounds(idx, idx) ?: return
                showNearbyContextMenu(Point(bounds.x + 8, bounds.y + bounds.height / 2))
            }
        })
        val nearbyActions = JPanel(FlowLayout(FlowLayout.LEFT))
        nearbyActions.add(nearbyImButton)
        nearbyActions.add(nearbyFriendButton)
        nearbyActions.add(nearbyTeleportButton)
        nearbyActions.add(nearbyPayButton)
        nearbyActions.add(nearbyReportAbuseButton)
        val nearbyTab = JPanel(BorderLayout())
        // U-58: the animesh line — animated objects in this region and
        // their control-avatar cost (see updateAnimeshLine). It sits
        // above the list so it is visible without scrolling; the list
        // itself stays avatars only (an animesh root is a control avatar,
        // not a resident — it is not also an attachment).
        val nearbyNorth = JPanel(FlowLayout(FlowLayout.LEFT))
        nearbyNorth.add(animeshLineLabel)
        nearbyNorth.add(recordingConsentPillLabel)
        // U-57: the warning-bar line sits under the animesh line so
        // both stay visible without scrolling; the list itself stays
        // avatars only (see updateRenderWarningLine).
        val nearbyWarningRow = JPanel(FlowLayout(FlowLayout.LEFT))
        nearbyWarningRow.add(renderWarningLineLabel)
        // Mirror cycle 81 (PR #7): the radar summary sits between the
        // animesh line and the warning-bar line, same north-stack
        // pattern — visible without scrolling, list stays avatars only.
        val nearbySummaryRow = JPanel(FlowLayout(FlowLayout.LEFT))
        nearbySummaryRow.add(nearbySummaryLabel)
        val nearbyFilterBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        nearbyFilterBar.add(JLabel(PcStrings.desktop("Search:")))
        nearbyFilterBar.add(nearbySearchField)
        nearbyFilterBar.add(JLabel(PcStrings.desktop("Filter:")))
        nearbyFilterBar.add(nearbyFilterCombo)
        nearbyFilterBar.add(JLabel(PcStrings.desktop("Sort:")))
        nearbyFilterBar.add(nearbySortCombo)
        nearbySearchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = rebuildNearby(session.nearby.value)
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = rebuildNearby(session.nearby.value)
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = rebuildNearby(session.nearby.value)
        })
        nearbyFilterCombo.addActionListener { rebuildNearby(session.nearby.value) }
        nearbySortCombo.addActionListener { rebuildNearby(session.nearby.value) }
        val nearbyNorthStack = JPanel(BorderLayout())
        val nearbyTopLines = JPanel(BorderLayout())
        nearbyTopLines.add(nearbyNorth, BorderLayout.NORTH)
        nearbyTopLines.add(nearbySummaryRow, BorderLayout.CENTER)
        nearbyTopLines.add(nearbyWarningRow, BorderLayout.SOUTH)
        nearbyNorthStack.add(nearbyTopLines, BorderLayout.NORTH)
        nearbyNorthStack.add(nearbyFilterBar, BorderLayout.SOUTH)
        nearbyTab.add(nearbyNorthStack, BorderLayout.NORTH)
        nearbyTab.add(JScrollPane(nearbyList), BorderLayout.CENTER)
        nearbyTab.add(nearbyActions, BorderLayout.SOUTH)

        // ---- Map tab (U-79, mirror cycle 44) ------------------------------------
        // The live minimap strip (300×300, D-U79-1) + the one waypoint slot
        // + the MARKERS list, in the bridge's own parameters. The WinUI 3
        // shell translates this tab at M2; the bridge is the parity
        // reference. M3 corner overlay, ROTATE, self arrow/wedge, beacon
        // and teleport-to-waypoint are specified-not-built (Minimap.kt).
        val mapAccount = AppConfig.load()
        val navCoordinator = TeleportNavigationCoordinator(
            isConnected = { session.state.value == ConnectionState.CONNECTED },
            currentLocationProvider = {
                val r = session.region.value ?: return@TeleportNavigationCoordinator null
                val name = r.name?.trim().orEmpty()
                if (name.isEmpty()) return@TeleportNavigationCoordinator null
                val pos = r.position
                TeleportLocation(
                    region = name,
                    x = pos?.getOrNull(0)?.toInt()?.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
                        ?: PcSlurlParser.DEFAULT_X,
                    y = pos?.getOrNull(1)?.toInt()?.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
                        ?: PcSlurlParser.DEFAULT_Y,
                    z = pos?.getOrNull(2)?.toInt()?.coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z)
                        ?: PcSlurlParser.DEFAULT_Z,
                )
            },
            dispatchTeleport = { region, x, y, z, onResult ->
                sessionScope.launch {
                    val res = runCatching { session.teleport(region, x, y, z) }
                    res.onFailure { AppLog.error("teleport to $region ($x,$y,$z) failed", it) }
                    onResult(res)
                }
            },
            dispatchTeleportHome = { onResult ->
                if (!rlvaAdapter.canTeleportHome()) {
                    SwingUtilities.invokeLater { statusLabel.text = PcRlvaEngine.TELEPORT_HOME_RESTRICTED_NOTICE }
                    onResult(Result.failure(IllegalStateException(PcRlvaEngine.TELEPORT_HOME_RESTRICTED_NOTICE)))
                } else {
                    sessionScope.launch {
                        val res = runCatching { session.teleportHome() }
                        res.onFailure { AppLog.error("teleport home failed", it) }
                        onResult(res)
                    }
                }
            },
            dispatchTeleportToLandmark = { id, label, onResult ->
                sessionScope.launch {
                    val res = runCatching { session.teleportToLandmark(id) }
                    res.onFailure { AppLog.error("teleport to landmark $label failed", it) }
                    onResult(res)
                }
            },
            setHomeHandler = {
                if (!dirPlacesClient.setHomeHere()) {
                    throw IllegalStateException("Not connected to a simulator")
                }
            },
            initialHistory = TeleportHistoryStore.load(mapAccount.gridKey, mapAccount.username),
            initialFavorites = TeleportFavoritesStore.load(mapAccount.gridKey, mapAccount.username),
            onSaveHistory = { hist -> TeleportHistoryStore.save(hist, mapAccount.gridKey, mapAccount.username) },
            onSaveFavorites = { favs -> TeleportFavoritesStore.save(favs, mapAccount.gridKey, mapAccount.username) },
        )
        teleportNav = navCoordinator
        val minimap = MinimapPanel(
            mapAccount.gridKey,
            mapAccount.username,
            WaypointStore.load(mapAccount.gridKey, mapAccount.username),
            onTeleportWaypoint = { wp ->
                statusLabel.text = navCoordinator.teleportToWaypoint(wp).toStatusMessage()
            },
        ) { msg -> statusLabel.text = msg }
        minimapPanel = minimap
        minimap.cameraYawProvider = { view3d?.camera?.yaw }
        val loginMapServerUrl = PcWorldMapPolicy.extractLoginMapServerUrl(loginResult.raw)
        val worldMap = PcWorldMapPanel(
            mapServerUrlProvider = { loginMapServerUrl },
            onTeleport = { regionName, x, y, z ->
                val loc = TeleportLocation(regionName, x.toInt(), y.toInt(), z.toInt())
                if (navCoordinator.teleportTo(loc)) {
                    statusLabel.text = "Teleporting to ${loc.toDisplayLabel()}…"
                } else {
                    statusLabel.text = "Could not start teleport to ${loc.toDisplayLabel()}."
                }
            },
            onStatus = { msg -> statusLabel.text = msg },
        )
        worldMapPanel = worldMap
        val mapTabContainer = JTabbedPane().apply {
            addTab(PcStrings.desktop("Minimap"), minimap)
            addTab(PcStrings.desktop("World Map"), worldMap)
        }
        val mapLocked = PcRlvaLockedPanelHost(
            content = mapTabContainer,
            lockedTitle = PcStrings.desktop(PcRlvaEngine.WORLD_MAP_LOCKED_TITLE),
            lockedMessage = PcStrings.desktop(PcRlvaEngine.WORLD_MAP_LOCKED_MESSAGE),
            onEmergencyClear = { emergencyClearRlva() },
            onDisableRlva = { disableRlvaFromUi() },
        )
        mapLockHost = mapLocked

        // ---- Offers & Persistent Notification Center tab ------------------------
        notificationCenter.restoreForAgent(loginResult.agentId)
        val restartEvacuationHost = object : PcRegionRestartEvacuationHost {
            override fun evacuationDestinations(): List<PcRestartEvacuationDestination> {
                val favorites = TeleportFavoritesStore.load(mapAccount.gridKey, mapAccount.username)
                val landmarks = runCatching { session.landmarks() }.getOrDefault(emptyList())
                return buildPcRestartEvacuationOptions(favorites, landmarks)
            }

            override fun evacuateTo(destination: PcRestartEvacuationDestination) {
                when (destination) {
                    is PcRestartEvacuationDestination.FavoriteLocation -> {
                        if (navCoordinator.teleportTo(destination.location)) {
                            statusLabel.text = PcStrings.desktopFmt(
                                "Evacuating to {0}...",
                                destination.label,
                            )
                        }
                    }
                    is PcRestartEvacuationDestination.SavedLandmark -> {
                        if (navCoordinator.teleportToLandmark(destination.itemId, destination.label)) {
                            statusLabel.text = PcStrings.desktopFmt(
                                "Evacuating to landmark {0}...",
                                destination.label,
                            )
                        }
                    }
                }
            }

            override fun teleportHome() {
                if (navCoordinator.teleportHome()) {
                    statusLabel.text = PcStrings.desktop("Evacuating to Home...")
                }
            }
        }
        val restartBanner = PcRegionRestartBanner(
            coordinator = notificationCenter,
            evacuationHost = restartEvacuationHost,
            onStatus = { msg -> statusLabel.text = msg },
        )
        regionRestartBanner = restartBanner
        val notifPanel = PcNotificationCenterPanel(
            coordinator = notificationCenter,
            parentFrame = frame,
            onStatus = { msg -> statusLabel.text = msg },
            evacuationHost = restartEvacuationHost,
        )
        notificationCenterPanel = notifPanel
        offersList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        offersList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PendingOffer)?.let { text = offerTitle(it) }
                return c
            }
        }
        offersList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            updateOfferDetail()
        }
        offerDetailArea.isEditable = false
        offerDetailArea.lineWrap = true
        offerDetailArea.wrapStyleWord = true
        val offerButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        offerButtons.add(acceptOfferButton)
        offerButtons.add(declineOfferButton)
        // Mirror cycle 82 (PR #5 offer cards): Block + the "1 of N" counter.
        offerButtons.add(offerBlockButton)
        offerButtons.add(offerCounterLabel)
        val offersSplit = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(offersList), JScrollPane(offerDetailArea))
        offersSplit.dividerLocation = 280
        expOfferDetailArea.isEditable = false
        expOfferDetailArea.lineWrap = true
        expOfferDetailArea.wrapStyleWord = true
        expOfferCardPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Experience Permission Request"))
        expOfferCardPanel.add(expOfferTitleLabel, BorderLayout.NORTH)
        expOfferCardPanel.add(JScrollPane(expOfferDetailArea), BorderLayout.CENTER)
        val expOfferButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(expOfferAllowButton)
            add(expOfferBlockButton)
            add(expOfferIgnoreButton)
            add(expOfferCounterLabel)
        }
        expOfferCardPanel.add(expOfferButtons, BorderLayout.SOUTH)
        expOfferCardPanel.isVisible = false

        fun refreshExperienceOfferCard(state: PcExperienceState) {
            val prompt = state.pendingPrompts.firstOrNull()
            expOfferCardPanel.isVisible = prompt != null
            if (prompt != null) {
                expOfferTitleLabel.text = experienceOfferCardTitle(prompt)
                expOfferDetailArea.text = experienceOfferDetailText(prompt)
                expOfferCounterLabel.text = experienceOfferCounterText(0, state.pendingPrompts.size)
            }
            expOfferCardPanel.revalidate()
            expOfferCardPanel.repaint()
        }
        fun decideExperiencePrompt(decision: PcExperienceDecision) {
            val prompt = experienceStore.state.pendingPrompts.firstOrNull() ?: return
            val next = experienceStore.resolvePrompt(prompt.experienceId, decision)
            if (decision == PcExperienceDecision.ALLOW || decision == PcExperienceDecision.BLOCK) {
                val action = if (decision == PcExperienceDecision.ALLOW) PcAgentExperienceAction.ALLOW else PcAgentExperienceAction.BLOCK
                val res = worldAdminGateway.updateAgentExperiences(next.lastUpdatePayloadXml.orEmpty(), prompt.experienceId, action)
                statusLabel.text = res.message
            } else {
                statusLabel.text = PcStrings.desktop("Experience permission request ignored.")
            }
            refreshExperienceOfferCard(next)
        }
        expOfferAllowButton.addActionListener { decideExperiencePrompt(PcExperienceDecision.ALLOW) }
        expOfferBlockButton.addActionListener { decideExperiencePrompt(PcExperienceDecision.BLOCK) }
        expOfferIgnoreButton.addActionListener { decideExperiencePrompt(PcExperienceDecision.IGNORE) }
        experienceStore.addListener { st -> SwingUtilities.invokeLater { refreshExperienceOfferCard(st) } }

        val activeOffersPanel = JPanel(BorderLayout())
        activeOffersPanel.add(expOfferCardPanel, BorderLayout.NORTH)
        activeOffersPanel.add(offersSplit, BorderLayout.CENTER)
        activeOffersPanel.add(offerButtons, BorderLayout.SOUTH)
        val offersTab = JTabbedPane().apply {
            addTab(PcStrings.desktop("Active Offers"), activeOffersPanel)
            addTab(PcStrings.desktop("Notification Center"), notifPanel)
        }

        // ---- Groups tab -----------------------------------------------------------
        groupsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        groupsList.accessibleContext.accessibleName = PcStrings.desktop("Groups")
        groupsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? GroupInfo)?.let { info ->
                    val row = groupRowsById[info.id]
                    val snoozed = GroupSnooze.isSnoozed(groupSnoozes, info.id, System.currentTimeMillis())
                    val trackerUnread = groupUnreadTracker.totalUnread(info.id)
                    val effectiveRow = row?.let {
                        val combinedUnread = maxOf(it.unreadCount, trackerUnread)
                        if (combinedUnread != it.unreadCount) it.copy(unreadCount = combinedUnread) else it
                    }
                    val baseText = formatGroupListRow(
                        info,
                        effectiveRow,
                        isActiveGroup = (info.id == activeGroupId),
                        isSnoozed = snoozed,
                    )
                    text = if (effectiveRow == null && trackerUnread > 0) {
                        "$baseText [$trackerUnread unread]"
                    } else {
                        baseText
                    }
                }
                return c
            }
        }
        groupsList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            selectedGroup = groupsList.selectedValue?.id
            selectedGroup?.let { groupUnreadTracker.markGroupRead(it) }
            if (alertCoordinator.clearGroupUnread(selectedGroup)) {
                rebuildGroupRows()
            } else {
                refreshAlertBadges()
                groupsList.repaint()
            }
            renderGroupTranscript()
            renderNotices()
            refreshGroupRosterSidebar()
            renderGroupInfo()
            if (groupRightTabs.selectedIndex == 1) {
                loadGroupInfo(selectedGroup)
            }
        }
        groupTranscript.isEditable = false
        groupTranscript.accessibleContext.accessibleName = "Group chat transcript"
        attachChatLinks(groupTranscript, frame)
        val groupFind = PcTranscriptFindBar(groupTranscript)
        groupFindBar = groupFind
        val groupBinder = createAutoReplaceBinder(groupChatField, isLocalChat = false)
        groupAutoReplaceBinder = groupBinder
        groupRosterSidebar = GroupRosterSidebar(
            selfIdProvider = { session.selfId },
            isLocalModeratorProvider = {
                val g = selectedGroup ?: return@GroupRosterSidebar false
                session.isLocalGroupModerator(g)
            },
            hasChatSessionCapProvider = { session.hasChatSessionRequestCapability() },
            onMuteParticipant = { participant, muteText, muteVoice, onResult ->
                val g = selectedGroup
                if (g == null) {
                    onResult(false, "Pick a group first.")
                } else {
                    sessionScope.launch {
                        val res = runCatching {
                            session.setGroupParticipantMute(g, participant.agentId, muteText, muteVoice)
                        }.getOrElse { GroupModerationResult(false, it.message) }
                        SwingUtilities.invokeLater { onResult(res.ok, res.errorMessage) }
                    }
                }
            },
            onReportAbuse = { participant ->
                openReportAbuseDialog(
                    PcAbuseReportTarget(
                        abuserId = participant.agentId,
                        abuserName = participant.name,
                    ),
                )
            },
        )
        val groupButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        groupButtons.add(groupOpenButton)
        groupButtons.add(groupLeaveButton)
        groupButtons.add(groupSnoozeButton)
        groupButtons.add(groupInspectButton)
        groupButtons.add(groupCreateButton)
        val groupSendRow = JPanel(BorderLayout())
        groupSendRow.add(groupChatField, BorderLayout.CENTER)
        val groupSendEast = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(groupBinder.undoChipButton)
            add(groupChatSendButton)
        }
        groupSendRow.add(groupSendEast, BorderLayout.EAST)
        val groupChatAndRoster = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            JScrollPane(groupTranscript),
            groupRosterSidebar,
        )
        groupChatAndRoster.resizeWeight = 0.72
        val groupRight = JPanel(BorderLayout())
        groupRight.add(groupFind, BorderLayout.NORTH)
        groupRight.add(groupChatAndRoster, BorderLayout.CENTER)
        val groupRightSouth = JPanel(BorderLayout())
        groupRightSouth.add(groupButtons, BorderLayout.NORTH)
        groupRightSouth.add(groupSendRow, BorderLayout.SOUTH)
        groupRight.add(groupRightSouth, BorderLayout.SOUTH)
        groupFind.bindCtrlF(groupRight)
        groupFind.bindCtrlF(groupTranscript)
        val groupsFilterBar = JPanel(BorderLayout(4, 2))
        groupsFilterBar.border = BorderFactory.createEmptyBorder(2, 4, 2, 4)
        groupsFilterBar.add(groupSearchField, BorderLayout.CENTER)
        groupsFilterBar.add(groupSortCombo, BorderLayout.EAST)
        groupSearchField.toolTipText = PcStrings.desktop("Filter groups by name")
        groupSearchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = rebuildGroupsList()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = rebuildGroupsList()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = rebuildGroupsList()
        })
        groupSortCombo.addActionListener { rebuildGroupsList() }
        val groupTagRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        groupTagRow.add(groupActivateButton)
        groupTagRow.add(groupClearTagButton)
        val groupLeaveRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        groupLeaveRow.add(groupLeaveMembershipButton)
        val groupMembershipButtons = JPanel(BorderLayout())
        groupMembershipButtons.add(groupTagRow, BorderLayout.NORTH)
        groupMembershipButtons.add(groupLeaveRow, BorderLayout.SOUTH)
        val groupsLeft = JPanel(BorderLayout())
        groupsLeft.add(JScrollPane(groupsList), BorderLayout.CENTER)
        groupsLeft.add(groupMembershipButtons, BorderLayout.SOUTH)
        groupsLeft.preferredSize = Dimension(300, 0)
        // Mirror cycle 82 (PR #5): pending chat-session invitations from
        // the group store — the first one, with Accept / Dismiss.
        val invitesStrip = JPanel(BorderLayout())
        invitesStrip.add(inviteLabel, BorderLayout.CENTER)
        val invitesButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        invitesButtons.add(inviteAcceptButton)
        invitesButtons.add(inviteDismissButton)
        invitesStrip.add(invitesButtons, BorderLayout.SOUTH)
        val groupsLeftNorth = JPanel(BorderLayout())
        groupsLeftNorth.add(invitesStrip, BorderLayout.NORTH)
        groupsLeftNorth.add(groupsFilterBar, BorderLayout.SOUTH)
        groupsLeft.add(groupsLeftNorth, BorderLayout.NORTH)
        // ---- Group notices (U-14, C2): list + detail for the selected group ----
        noticesList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        noticesList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? GroupNoticeSummary)?.let { text = noticeSummaryLine(it) }
                return c
            }
        }
        noticesList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            selectedNoticeId = noticesList.selectedValue?.id
            renderNoticeDetail()
        }
        noticeDetailArea.isEditable = false
        noticeDetailArea.lineWrap = true
        noticeDetailArea.wrapStyleWord = true
        val noticesHeader = JPanel(FlowLayout(FlowLayout.LEFT))
        noticesHeader.add(JLabel(PcStrings.base("screen.notices")))
        noticesHeader.add(noticeRefreshButton)
        noticesHeader.add(noticeNewButton)
        noticesHeader.add(noticesOnBox)
        noticesHeader.add(JLabel(PcStrings.desktop("Search:")))
        noticesHeader.add(noticeSearchField)
        noticesHeader.add(noticeSortCombo)
        noticesHeader.add(noticeAttachmentsOnlyBox)
        noticeSearchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = rebuildNoticesList()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = rebuildNoticesList()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = rebuildNoticesList()
        })
        noticeSortCombo.addActionListener { rebuildNoticesList() }
        noticeAttachmentsOnlyBox.addActionListener { rebuildNoticesList() }
        val noticesSplit = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(noticesList), JScrollPane(noticeDetailArea))
        noticesSplit.dividerLocation = 280
        val noticesButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        noticesButtons.add(noticeAcceptAttachmentButton)
        noticesButtons.add(noticeDeclineAttachmentButton)
        // Mirror cycle 82 (PR #5): .ics export for event-like notices.
        noticesButtons.add(noticeExportIcsButton)
        val noticesPanel = JPanel(BorderLayout())
        noticesPanel.add(noticesHeader, BorderLayout.NORTH)
        noticesPanel.add(noticesSplit, BorderLayout.CENTER)
        noticesPanel.add(noticesButtons, BorderLayout.SOUTH)
        val groupsVerticalSplit = JSplitPane(JSplitPane.VERTICAL_SPLIT, groupRight, noticesPanel)
        groupsVerticalSplit.resizeWeight = 0.55
        // ---- Group Info sub-pane (Phase B: charter, roles, members, invite) ----
        groupInfoSummaryArea.isEditable = false
        groupInfoSummaryArea.lineWrap = true
        groupInfoSummaryArea.wrapStyleWord = true
        groupInfoSummaryArea.rows = 6
        groupInfoSummaryArea.accessibleContext.accessibleName = PcStrings.desktop("Group Info")
        groupRolesList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        groupRolesList.accessibleContext.accessibleName = PcStrings.desktop("Roles")
        groupRolesList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? GroupRole)?.let { text = formatGroupRoleLine(it) }
                return c
            }
        }
        groupMembersList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        groupMembersList.accessibleContext.accessibleName = PcStrings.desktop("Members")
        groupMembersList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? GroupMember)?.let { text = formatGroupMemberLine(it, session.nameOf(it.id)) }
                return c
            }
        }
        val groupInfoHeader = JPanel(FlowLayout(FlowLayout.LEFT))
        groupInfoHeader.add(groupInfoRefreshButton)
        groupInfoHeader.add(groupInfoStatusLabel)
        val groupRolesPane = JPanel(BorderLayout())
        groupRolesPane.add(JLabel(PcStrings.desktop("Roles")), BorderLayout.NORTH)
        groupRolesPane.add(JScrollPane(groupRolesList), BorderLayout.CENTER)
        val groupMembersPane = JPanel(BorderLayout())
        groupMembersPane.add(JLabel(PcStrings.desktop("Members")), BorderLayout.NORTH)
        groupMembersPane.add(JScrollPane(groupMembersList), BorderLayout.CENTER)
        val groupListsSplit = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, groupRolesPane, groupMembersPane)
        groupListsSplit.resizeWeight = 0.45
        val groupInfoCenterSplit = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(groupInfoSummaryArea), groupListsSplit)
        groupInfoCenterSplit.resizeWeight = 0.35
        groupInviteField.accessibleContext.accessibleName = PcStrings.desktop("Invite resident:")
        val groupInviteBar = JPanel(BorderLayout(6, 0))
        groupInviteBar.add(JLabel(PcStrings.desktop("Invite resident:")), BorderLayout.WEST)
        groupInviteBar.add(groupInviteField, BorderLayout.CENTER)
        groupInviteBar.add(groupInviteButton, BorderLayout.EAST)
        val groupInfoPanel = JPanel(BorderLayout(0, 6))
        groupInfoPanel.add(groupInfoHeader, BorderLayout.NORTH)
        groupInfoPanel.add(groupInfoCenterSplit, BorderLayout.CENTER)
        groupInfoPanel.add(groupInviteBar, BorderLayout.SOUTH)
        groupRightTabs.addTab(PcStrings.desktop("Chat & Notices"), groupsVerticalSplit)
        groupRightTabs.addTab(PcStrings.desktop("Group Info"), groupInfoPanel)
        groupRightTabs.addChangeListener {
            if (groupRightTabs.selectedIndex == 1) {
                renderGroupInfo()
                loadGroupInfo(selectedGroup)
            }
        }
        val groupsSplit = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, groupsLeft, groupRightTabs)
        val groupsTab = JPanel(BorderLayout())
        groupsTab.add(groupsSplit, BorderLayout.CENTER)
        // Core social communication stays enabled in both Simplified and Extended modes.

        // ---- Transactions tab -------------------------------------------------------
        val ledgerAccountKey: () -> String = {
            pcChatLogAccountKey(
                gridKey,
                loginResult.fullName.ifBlank { AppConfig.load().username.ifBlank { "resident" } },
            )
        }
        val ledgerHost = PcTransactionLedgerHost(
            session = session,
            accountKey = ledgerAccountKey,
        )
        pcTransactionLedgerHost = ledgerHost
        val spendGuardrailHost = PcSpendGuardrailHost(
            session = session,
            accountKey = ledgerAccountKey,
            ledgerHost = ledgerHost,
            noticeLog = paymentNoticeLog,
        )
        pcSpendGuardrailHost = spendGuardrailHost
        transactionsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val transactionsFilterBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        transactionsFilterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Search:"), transactionsSearchField))
        transactionsFilterBar.add(transactionsSearchField)
        transactionsFilterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Direction:"), transactionsDirectionCombo))
        transactionsFilterBar.add(transactionsDirectionCombo)
        transactionsFilterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Status:"), transactionsStatusCombo))
        transactionsFilterBar.add(transactionsStatusCombo)
        transactionsFilterBar.add(transactionsExportCsvButton)
        val transactionsGuardrailRow = PcSpendGuardrailSummaryRow(
            ownerProvider = { frame },
            guardrailHost = spendGuardrailHost,
            onStatus = { msg -> statusLabel.text = msg },
        )
        transactionsGuardrailSummaryRow = transactionsGuardrailRow
        val transactionsTop = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(transactionsFilterBar)
            add(transactionsGuardrailRow)
        }
        val rerenderTransactions: () -> Unit = {
            rebuildTransactions(session.transactionHistory.entries.value)
        }
        transactionsSearchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = rerenderTransactions()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = rerenderTransactions()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = rerenderTransactions()
        })
        transactionsDirectionCombo.addActionListener { rerenderTransactions() }
        transactionsStatusCombo.addActionListener { rerenderTransactions() }
        transactionsExportCsvButton.addActionListener {
            val chooser = JFileChooser()
            val safeKey = PcChatLogStore.sanitizeKey(ledgerHost.accountKeyNow())
            chooser.selectedFile = java.io.File("linkpoint-transactions-$safeKey.csv")
            if (chooser.showSaveDialog(frame) == JFileChooser.APPROVE_OPTION) {
                val file = chooser.selectedFile
                if (file != null) {
                    val ok = ledgerHost.exportCsv(transactionsFilteredRecords, file)
                    statusLabel.text = if (ok) {
                        "Exported ${transactionsFilteredRecords.size} transaction(s) to ${file.name}."
                    } else {
                        "Could not write CSV file ${file.name}."
                    }
                }
            }
        }
        val transactionsTab = JPanel(BorderLayout())
        transactionsTab.add(transactionsTop, BorderLayout.NORTH)
        transactionsTab.add(JScrollPane(transactionsList), BorderLayout.CENTER)
        transactionsTab.add(transactionsTotalsLabel, BorderLayout.SOUTH)
        rebuildTransactions(session.transactionHistory.entries.value)

        // ---- Mute tab -----------------------------------------------------------------
        muteList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        muteList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? app.linkpoint.core.mute.MuteEntry)?.let { text = muteLine(it) }
                return c
            }
        }
        val muteForm = JPanel(GridBagLayout())
        val muteInsets = Insets(3, 6, 3, 6)
        PcAccessibleControls.accessibleFormRow(muteForm, 0, "UUID", muteUuidField, insets = muteInsets)
        PcAccessibleControls.accessibleFormRow(muteForm, 1, "Name", muteNameField, insets = muteInsets)
        PcAccessibleControls.accessibleFormRow(muteForm, 2, "Kind", muteTypeCombo, insets = muteInsets)
        val muteButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        muteButtons.add(muteAddButton)
        muteButtons.add(muteRemoveButton)
        val muteSouth = JPanel(BorderLayout())
        muteSouth.add(muteForm, BorderLayout.CENTER)
        muteSouth.add(muteButtons, BorderLayout.SOUTH)
        val muteTab = JPanel(BorderLayout())
        muteTab.add(JScrollPane(muteList), BorderLayout.CENTER)
        muteTab.add(muteSouth, BorderLayout.SOUTH)

        // ---- Desktop parity adapters + Inventory tab ----------------------------------
        val soundCachingHttp = PcAssetCachingHttp(http, cacheManager.sounds, PcAssetCachingHttp.AssetKind.SOUND)
        val textureCachingHttp = PcAssetCachingHttp(http, cacheManager.textures, PcAssetCachingHttp.AssetKind.TEXTURE)
        val sculptCachingHttp = PcAssetCachingHttp(http, cacheManager.meshesAssets, PcAssetCachingHttp.AssetKind.SCULPT)
        val sharedTextureFetcher = TextureFetcher(
            textureCachingHttp,
            sessionScope,
            { session.capabilities.value["GetTexture"] },
        )
        sessionTextureFetcher = sharedTextureFetcher
        val sharedSoundFetcher = SoundFetcher(soundCachingHttp, appScope, { session.capabilities.value["ViewerAsset"] })
        val localSoundPreview = PcSoundPreviewController(
            scope = appScope,
            fetcher = sharedSoundFetcher,
            backendProvider = { soundBackend },
        )
        soundPreviewController = localSoundPreview
        val outfitsReconciler = PcAttachmentStateReconciler()
        val outfitsAdapter = PcOutfitsSessionAdapter(session, outfitsReconciler)
        outfitsSessionAdapterRef = outfitsAdapter
        val appearanceAdapter = PcAppearanceSessionAdapter(session)
        val bomAdapter = PcBomSessionAdapter(session)
        val inventoryActionsAdapter = PcInventoryActionsSessionAdapter(session, outfitsAdapter, http)
        inventoryActionsAdapterRef = inventoryActionsAdapter
        val shareAdapter = PcShareSessionAdapter(session)
        shareSessionAdapter = shareAdapter
        val sharedThumbnailCache = PcOutfitThumbnailCache().apply { load() }
        val sharedUploadSession = DesktopCapabilityAssetUploadSession.forViewerSession(session, http)
        val inventoryAisAdapter = PcInventoryAisSessionAdapter(session, http, sharedThumbnailCache)
        val sharedThumbnailTextureFetcher = app.linkpoint.core.image.TextureFetcher(
            http = http,
            scope = sessionScope,
            capability = { session.capabilities.value["GetTexture"] },
        )

        val inventory = InventoryPanel(
            session = session,
            http = http,
            onEditScript = { item ->
                openScriptEditorTab(
                    title = item.name,
                    itemId = item.id,
                    objectId = null,
                    assetId = item.assetId,
                )
            },
            sessionId = Uuid.parse(loginResult.sessionId),
            seedCapability = loginResult.seedCapability,
            soundPreviewController = localSoundPreview,
            actionsSession = inventoryActionsAdapter,
            shareSession = shareAdapter,
            textureFetcher = sharedTextureFetcher,
            onStatus = { msg -> statusLabel.text = msg },
            aisSession = inventoryAisAdapter,
            uploadSession = sharedUploadSession,
            thumbnailCache = sharedThumbnailCache,
        )
        inventoryPanel = inventory

        // ---- Search / Profile / Area search tabs (U-25 / U-26 / U-51) ------------------
        // Profile is built first: the Search tab's "View profile" hands the
        // resident's UUID to it and brings its tab forward.
        val profile = ProfilePanel(
            session,
            { msg -> statusLabel.text = msg },
            onPayResident = { id ->
                openPaymentDialog(PcPaymentTarget.Resident(id, session.nameOf(id) ?: id.toString()))
            },
            onShareWithResident = { id, label ->
                PcInventoryShareDialog(
                    owner = frame,
                    shareSession = shareAdapter,
                    preselectedRecipientId = id,
                    preselectedRecipientLabel = label,
                    onStatus = { msg -> statusLabel.text = msg },
                ).isVisible = true
            },
            onTeleportPick = { detail -> navCoordinator.teleportToPick(detail) },
            sessionIdProvider = { runCatching { Uuid.parse(loginResult.sessionId) }.getOrNull() },
            onTeleportClassified = { detail ->
                if (detail.simName.isBlank()) {
                    TeleportResolution.Unavailable(PcStrings.desktop("This classified has no region destination."))
                } else {
                    val x = (detail.posGlobal.x % 256.0).toInt().coerceIn(0, 255)
                    val y = (detail.posGlobal.y % 256.0).toInt().coerceIn(0, 255)
                    val z = detail.posGlobal.z.toInt().coerceIn(0, 4096)
                    val loc = TeleportLocation(detail.simName, x, y, z)
                    if (navCoordinator.teleportTo(loc)) {
                        TeleportResolution.Target(loc)
                    } else {
                        TeleportResolution.Unavailable(PcStrings.desktop("Not connected to Second Life."))
                    }
                }
            },
        )
        profilePanel = profile
        val activeUsername = AppConfig.load().username
        val rpTracker = RecentPeopleTracker().also { tracker ->
            tracker.restore(RecentPeopleStore.load(gridKey, activeUsername), selfId = session.selfId)
        }
        recentPeopleTracker = rpTracker
        val recentPeople = RecentPeoplePanel(
            tracker = rpTracker,
            onViewProfile = { id ->
                profile.showProfile(id)
                selectSessionPanel("profile")
            },
            onStartIm = { id -> openConversation(id) },
            onPayResident = { id, label ->
                openPaymentDialog(PcPaymentTarget.Resident(id, label))
            },
            onShareWithResident = { id, label ->
                PcInventoryShareDialog(
                    owner = frame,
                    shareSession = shareAdapter,
                    preselectedRecipientId = id,
                    preselectedRecipientLabel = label,
                    onStatus = { msg -> statusLabel.text = msg },
                ).isVisible = true
            },
            onClearPersisted = {
                RecentPeopleStore.save(gridKey, activeUsername, emptyList())
            },
            onStatus = { msg -> statusLabel.text = msg },
        )
        recentPeoplePanel = recentPeople

        val reminderScheduler = CalendarReminderScheduler(
            initialReminders = CalendarReminderStore.load(gridKey, activeUsername),
        )
        calendarReminderScheduler = reminderScheduler
        val calendar = CalendarPanel(
            scheduler = reminderScheduler,
            gridKey = gridKey,
            accountScope = accountSlug(gridKey, activeUsername),
            currentLocationSlurlProvider = {
                val r = session.region.value
                val name = r?.name?.trim().orEmpty()
                if (name.isEmpty()) {
                    null
                } else {
                    val pos = r?.position
                    val x = pos?.getOrNull(0)?.toInt()?.coerceIn(0, 255) ?: 128
                    val y = pos?.getOrNull(1)?.toInt()?.coerceIn(0, 255) ?: 128
                    val z = pos?.getOrNull(2)?.toInt()?.coerceIn(0, 4096) ?: 25
                    "secondlife://${java.net.URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")}/$x/$y/$z"
                }
            },
            onPersist = { reminders ->
                CalendarReminderStore.save(gridKey, activeUsername, reminders)
            },
            onTeleportReminder = { reminder ->
                if (!CalendarReminderStore.isGridScopeMatch(reminder, gridKey)) {
                    TeleportResolution.Unavailable(
                        PcStrings.desktop("Blocked cross-grid teleport: reminder belongs to ${reminder.gridKey}."),
                    )
                } else {
                    navCoordinator.teleportToInput(reminder.slurl)
                }
            },
            onStatus = { msg -> statusLabel.text = msg },
        )
        calendarPanel = calendar
        calendarReminderTimer?.stop()
        calendarReminderTimer = javax.swing.Timer(15_000) {
            val due = reminderScheduler.pollDue(System.currentTimeMillis(), gridKey)
            if (due.isNotEmpty()) {
                CalendarReminderStore.save(gridKey, activeUsername, reminderScheduler.list())
                calendar.refreshReminders()
                val dispatches = due.map { r ->
                    PcAlertDispatch(
                        event = PcAlertEvent(
                            category = PcAlertCategory.EVENT_REMINDER,
                            title = PcStrings.desktop("Event reminder: ${r.title}"),
                            body = if (r.slurl.isNotBlank()) {
                                PcStrings.desktop("Starts in ${r.leadMinutes} min — click to teleport (${r.slurl})")
                            } else {
                                PcStrings.desktop("Starts in ${r.leadMinutes} min")
                            },
                            target = PcAlertTarget.CalendarReminder(r.id, r.title, r.slurl, r.gridKey),
                            timestampMs = System.currentTimeMillis(),
                        ),
                        showToast = true,
                        playChime = alertPrefs.soundsEnabled,
                        flashTaskbar = alertPrefs.taskbarFlashEnabled,
                    )
                }
                dispatchAlertDispatches(dispatches)
            }
        }.apply {
            isRepeats = true
            start()
        }
        val search = SearchPanel(
            session = session,
            onStatus = { msg -> statusLabel.text = msg },
            onTeleportPlace = { hit -> navCoordinator.teleportToPlace(hit) },
            onTeleportEvent = { hit -> navCoordinator.teleportToEvent(hit) },
            dirClient = dirPlacesClient,
            accountMaturityLimit = accountMaturityLimit,
            onTeleportLocation = { loc ->
                if (navCoordinator.teleportTo(loc)) {
                    TeleportResolution.Target(loc)
                } else {
                    TeleportResolution.Unavailable("Not connected to Second Life.")
                }
            },
            onShowProfile = { id ->
                profile.showProfile(id)
                // O2: in docked mode the Profile panel is raised instead of
                // selecting the (unshown) tab.
                selectSessionPanel("profile")
            },
        )
        searchPanel = search
        val areaSearch = AreaSearchPanel(
            session,
            { msg -> statusLabel.text = msg },
            onBlacklistChanged = { syncObjectVisibilityPanels() },
            gridKey = gridKey,
            username = AppConfig.load().username,
            onPayObject = { hit ->
                val fullId = hit.obj.fullId
                if (fullId == null) {
                    statusLabel.text = "That object has no UUID yet — pay is unavailable."
                } else {
                    openPayDialogForObject(hit.obj.localId, fullId, hit.properties)
                }
            },
        )
        areaSearchPanel = areaSearch
        // ---- Asset Blacklist manager (U-51) -----------------------------------------
        // The permanent half of the hiding pair, per account (the core owns
        // the set + line format; this tab owns the file). The WinUI 3
        // native shell has no search home yet — this tab is the parity
        // reference for it, no second UI built.
        val blacklistAccount = AppConfig.load()
        val assetBlacklist = AssetBlacklistPanel(
            session, gridKey, blacklistAccount.username,
        ) { msg -> statusLabel.text = msg }
        assetBlacklistPanel = assetBlacklist
        // ---- Unified Animation Override panel (Firestorm + Client-side PcAoHost) ----
        // Merges the Firestorm multi-track engine and client-side PcAoHost
        // behind one Animation Override surface with an explicit engine
        // selector that keeps both engines mutually exclusive.
        val aoAccount = AppConfig.load()
        val aoSlug = accountSlug(gridKey, aoAccount.username)
        val clientAoHost = PcAoHost(session, aoSlug) { runtime ->
            view3d?.setAoChipLabel(if (runtime.enabled) "AO · ${runtime.detectedSlot.shortLabel}" else "AO")
            pcAoPanel?.refresh()
            animationOverridePanel?.refresh()
        }
        pcAoHost = clientAoHost
        val aoCoordinator = PcAoEngineCoordinator(
            initialMode = if (session.animationOverride.enabled && !clientAoHost.profile.enabled) {
                PcAoEngineMode.FIRESTORM
            } else {
                PcAoEngineMode.CLIENT_SIDE
            },
            disableClientAo = { clientAoHost.setAoEnabled(false) },
            disableFirestormAo = { runCatching { session.setAnimationOverrideEnabled(false) } },
        )
        val animationOverride = AnimationOverridePanel(
            session = session,
            gridKey = gridKey,
            username = aoAccount.username,
            onEnabled = {
                aoCoordinator.onFirestormAoEnabled()
                pcAoPanel?.refresh()
            },
        ) { msg -> statusLabel.text = msg }
        animationOverridePanel = animationOverride
        val clientAo = PcAoPanel(
            clientAoHost,
            inventoryAnimations = {
                session.inventory.value.items.values.flatten()
                    .filter { it.assetType == 20 }
                    .distinctBy { it.id }
                    .sortedBy { it.name.lowercase() }
            },
            onLoadAnimationsFolder = {
                sessionScope.launch {
                    runCatching {
                        val inv = session.inventory.value
                        val animFolder = inv.folders.values.firstOrNull { it.typeDefault == 20 }
                        if (animFolder != null && animFolder.id !in inv.loaded) session.fetchInventoryFolder(animFolder.id)
                    }.onFailure { e -> if (e is CancellationException) throw e }
                }
            },
        ) { msg -> statusLabel.text = msg }
        pcAoPanel = clientAo
        val unifiedAo = PcUnifiedAoPanel(
            clientAoPanel = clientAo,
            firestormAoPanel = animationOverride,
            coordinator = aoCoordinator,
            onRefreshClient = { clientAo.refresh() },
            onRefreshFirestorm = { animationOverride.refresh() },
            onStatus = { msg -> statusLabel.text = msg },
        )
        unifiedAoPanel = unifiedAo
        // ---- Chat logs (mirror cycle 340 — ChatLogStore, a60b1d1c) --------------------
        // The bridge side of Android's PresenceAndLogsUi logs sheet +
        // ViewerHost append wiring: the host records the session's
        // chat/IM/group feed into the per-account transcript file
        // (`chat_logs/<sanitized accountKey>/transcript.log`, next to
        // the app — the MacroStore home); the panel is the search /
        // channel filter / plain-text export UI. The account key is
        // Android's verbatim `"<grid>_<name>"` (ViewerHost
        // activeAccountKey); the enabled toggle is Android's
        // `chat_logs_enabled` pref, persisted here as AppConfig
        // `chatLogsEnabled` (default true). The WinUI 3 native shell
        // has no logs home yet — this tab is the parity reference.
        val chatLogHost = PcChatLogHost(
            session = session,
            accountKey = {
                pcChatLogAccountKey(
                    gridKey,
                    loginResult.fullName.ifBlank { aoAccount.username.ifBlank { "resident" } },
                )
            },
            accountLabel = { loginResult.fullName.ifBlank { "Resident" } },
            enabled = { AppConfig.load().chatLogsEnabled },
        )
        pcChatLogHost = chatLogHost
        val chatLogs = PcChatLogPanel(
            chatLogHost,
            onStatus = { msg -> statusLabel.text = msg },
            enabled = AppConfig.load().chatLogsEnabled,
            onEnabledChanged = { on -> AppConfig.load().copy(chatLogsEnabled = on).save() },
        )
        pcChatLogPanel = chatLogs
        // ---- Presence (mirror cycle 343 — PresenceAndLogsUi, a60b1d1c) --------------------
        // The bridge side of Android's PresenceStatusChip +
        // AltAccountSwitcherDialog + PresenceSettingsDialog: the host
        // owns the config (global AppConfig presence_* fields, as
        // Android's global Prefs) + the auto-reply policy + the
        // live-apply (built-in anims over sendOwnAnimations; the
        // auto-reply text over sendInstantMessage — see B343-1/2/3 in
        // PcPresence.kt for the base gaps). The WinUI 3 native shell
        // has no presence home yet — the header chip + these dialogs
        // are the parity reference.
        val presenceHost = PcPresenceHost(
            session = session,
            loadConfig = {
                val account = AppConfig.load()
                PcPresenceConfig(
                    awayMessage = account.presenceAwayMessage,
                    busyMessage = account.presenceBusyMessage,
                    busyAutoDeclineTp = account.presenceBusyAutoDeclineTp,
                )
            },
            saveConfig = { updated ->
                AppConfig.load().copy(
                    presenceAwayMessage = updated.awayMessage,
                    presenceBusyMessage = updated.busyMessage,
                    presenceBusyAutoDeclineTp = updated.busyAutoDeclineTp,
                ).save()
            },
            sendAnimations = { updates ->
                if (updates.isNotEmpty() && session.state.value == ConnectionState.CONNECTED) {
                    session.sendOwnAnimations(pcAoToBaseToggles(updates))
                }
            },
            onStatus = { msg -> statusLabel.text = msg },
            onPresenceChanged = { status ->
                SwingUtilities.invokeLater { updatePresenceButton(status) }
            },
        )
        pcPresenceHost = presenceHost
        presenceButton.toolTipText = PcStrings.desktop("Presence — Online. Click for presence & saved accounts")
        presenceButton.addActionListener {
            PcAltSwitcherDialog(
                parent = frame,
                host = presenceHost,
                activeGridKey = gridKey,
                activeName = loginResult.fullName.ifBlank { "Resident" },
                loadAccounts = { AppConfig.load().loginProfiles },
                onSwitchAccount = { profile -> switchToSavedAccount(profile) },
                onRemoveAccount = { profile ->
                    val account = AppConfig.load()
                    account.copy(
                        loginProfiles = removeLoginProfile(account.loginProfiles, profile.name, profile.gridKey),
                    ).save()
                    PcCredentialStore.shared.delete(profile.gridKey, profile.name)
                },
                onEditAutoReply = { PcPresenceDialog(frame, presenceHost).isVisible = true },
            ).isVisible = true
        }
        // ---- Poser + Photo tools (U-53) ---------------------------------------------
        // The bridge side of Firestorm's Poser (bone-by-bone overrides over
        // the AV-2 skeleton, pose save/load in the linkpoint-pose v1 LLSD
        // form, presets, legacy pose animation) + the photo-tools settings
        // (DoF / lens flare / vignette / motion blur / B&W / shadow
        // distance, per account). The WinUI 3 native shell has no poser or
        // photo-tools home yet — these tabs are the parity reference for
        // it, no second UI built. The poser tab poses SELF only; the photo
        // settings are stored + session-applied, not rendered, in the
        // bridge (no Filament engine here — the M3 remainder).
        val poserAccount = AppConfig.load()
        val poser = PoserPanel(
            session, gridKey, poserAccount.username,
        ) { msg -> statusLabel.text = msg }
        poserPanel = poser
        val bodyShape = PcBodyShapePanel(
            session, gridKey, poserAccount.username,
        ) { msg -> statusLabel.text = msg }
        bodyShapePanel = bodyShape
        val animationExplorer = PcAnimationExplorerPanel(
            session,
        ) { msg -> statusLabel.text = msg }
        animationExplorerPanel = animationExplorer
        val healthCoord = PcAvatarHealthCoordinator(
            gateway = SessionAvatarHealthGateway(session = session, scope = sessionScope),
        )
        avatarHealthCoordinator = healthCoord
        val avatarHealth = PcAvatarHealthPanel(
            coordinator = healthCoord,
            onOpenAnimationExplorer = { selectSessionPanel("animation_explorer") },
            onOpenExperiences = {
                selectSessionPanel("parcel")
                parcelPanelComp?.selectExperiencesTab()
            },
            onStatus = { msg -> statusLabel.text = msg },
        )
        avatarHealthPanel = avatarHealth
        val gestures = PcGesturesPanel(
            session, appScope, gridKey, poserAccount.username,
        ) { msg -> statusLabel.text = msg }
        gesturesPanel = gestures
        val photoTools = PhotoToolsPanel(
            session,
            gridKey,
            poserAccount.username,
            canSetEnvironment = { rlvaAdapter.canSetEnvironment() },
            onOpenMyEnvironments = { openMyEnvironmentsDialog() },
            onOpenEepStudio = { openEepStudioDialog() },
        ) { msg -> statusLabel.text = msg }
        photoToolsPanel = photoTools
        val snapshot = SnapshotPanel(
            captureFrame = { includeHud, onCaptured ->
                val v3d = view3d
                if (v3d == null) {
                    onCaptured(Result.failure(IllegalStateException("3D view is not available in this session.")))
                } else {
                    v3d.requestSnapshot(includeHud, onCaptured)
                }
            },
            uploadSession = UnavailablePcAssetUploadSession,
            scope = appScope,
            initialShowHud = showHudBox.isSelected,
            onStatus = { msg -> statusLabel.text = msg },
        )
        snapshotPanel = snapshot
        fun openSnapshotFloater() {
            val v3d = view3d
            if (v3d != null && v3d.isViewportShowing()) {
                val includeHud = snapshot.showHudCheckBox.isSelected
                v3d.requestSnapshot(includeHud) { res ->
                    res.onSuccess { captured -> snapshot.acceptCapturedSnapshot(captured) }
                }
            }
            selectSessionPanel("snapshot")
        }

        // ---- Material editor tab (mirror cycle 60, Phase 4 shell) -----------
        // The bridge side of the trunk's live material editor (LLMaterialEditor):
        // the panel takes object UUID + face by hand — no selection model
        // exists yet — and live-commits every control change (no Apply
        // button). The WinUI 3 shell half is a follow-up spec note only
        // (winui/mirror60-windows-followup.md).
        val materialEditor = MaterialEditorPanel(
            session = session,
            scope = appScope,
            selectionModel = objectSelectionModel,
            onStatus = { msg -> statusLabel.text = msg },
        )
        materialEditorPanelRef = materialEditor

        // ---- Asset Upload tab (mirror cycle 121, asset-upload workflow) ----
        // Live NewFileAgentInventory capability adapter over the desktop http
        // client with loaded inventory folder selection and L$ fee confirmation.
        // Offline inspection, .dae -> glTF 2.0 conversion, and local .glb save
        // continue to work when disconnected or when the capability is absent.
        val uploadSession = DesktopCapabilityAssetUploadSession.forViewerSession(session, http)
        val assetUpload = PcAssetUploadPanel(
            session = uploadSession,
            scope = appScope,
            gltfCache = cacheManager.gltfAssets,
            capabilityStatusProvider = { uploadSession.capabilityStatus() },
            foldersProvider = { defaultLabel ->
                PcNewFileAgentInventoryProtocol.buildFolderOptions(session.inventory.value, defaultLabel)
            },
            balanceProvider = { session.balance.value },
        ) { msg -> statusLabel.text = msg }
        assetUploadPanel = assetUpload

        // ---- Settings tab: categorized Preferences panel --------------------------
        // Replaces the flat 194-row GridBagLayout form with a categorized,
        // live-searchable, vertically scrollable PcPreferencesPanel shared
        // across both docked (720x540 dp floating dialog) and tabbed (880x560)
        // modes. Viewer Mode is pinned at the top of General so fresh installs
        // can switch between Simplified and Extended mode immediately.
        val preferenceSections = mutableListOf<PcPreferenceSection>()

        // ---- General: Viewer mode (U-56, mirror cycle 61) — pinned first ----
        val modeState = session.viewerMode.value
        modeBox.selectedIndex = if (modeState.mode == ViewerMode.Simplified) 0 else 1
        modeFirstRunLabel.text = formatFirstRunLine(modeState.firstRun)
        modeDefaultsLabel.text = formatViewerModeDefaults(modeState.mode)
        modeFirstLoginLabel.text = formatFirstLoginLine(session.loginFirstLogin.value)
        val modeRow = PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Viewer mode:"), modeBox, modeApplyButton)
        modeApplyButton.addActionListener { applyViewerModeFromUi() }
        preferenceSections += buildPreferenceSection(
            id = "viewer_mode",
            category = PcPreferenceCategory.GENERAL,
            title = "Viewer mode (Simplified / Extended)",
            keywords = listOf("mode", "simplified", "extended", "onboarding", "panels", "tabs", "draw distance"),
        ) {
            addRow(modeRow)
            addRow(modeFirstRunLabel)
            addRow(modeDefaultsLabel)
            addRow(modeFirstLoginLabel)
            addNote("Simplified keeps chat, Messages, Friends, Groups, and core world tools visible while hiding advanced creator and diagnostic panels. Switching modes updates panels, tabs, and draw distance immediately without relogging.")
        }

        // ---- General: L$ Spend Guardrails (per-account commerce safety) ----
        val prefsGuardrailRow = PcSpendGuardrailSummaryRow(
            ownerProvider = { frame },
            guardrailHost = spendGuardrailHost,
            onStatus = { msg -> statusLabel.text = msg },
            buttonText = PcStrings.desktop("Configure Spend Guardrails…"),
        )
        preferencesGuardrailSummaryRow = prefsGuardrailRow
        preferenceSections += buildPreferenceSection(
            id = "spend_guardrails",
            category = PcPreferenceCategory.GENERAL,
            title = PcStrings.desktop("L$ Spend Guardrails"),
            keywords = listOf(
                "spend",
                "guardrail",
                "guardrails",
                "daily cap",
                "limit",
                "threshold",
                "duplicate",
                "payment",
                "linden",
                "l$",
                "commerce",
                "hard block",
                "soft warning",
            ),
        ) {
            addRow(prefsGuardrailRow)
            addNote(
                PcStrings.desktop(
                    "Set per-account daily L$ spend caps, single-payment thresholds, soft-warning or hard-block enforcement, and rapid duplicate-payment alerts across Pay L$ and Buy Land dialogs.",
                ),
            )
        }

        // ---- General: Appearance — theme & layout (design §7, Android parity) ----
        val appearanceAccount = AppConfig.load()
        val paletteCombo = PcAccessibleControls.accessibleComboBox(
            "Colour pack",
            PcPalettes.ALL.map { "${it.name} (${it.key})" }.toTypedArray(),
        )
        paletteCombo.selectedIndex = PcPalettes.ALL.indexOfFirst { it.key == appearanceAccount.paletteKey }.coerceAtLeast(0)
        val layoutCombo = PcAccessibleControls.accessibleComboBox(
            "Layout pack",
            PcLayoutPacks.ALL.map { "${it.name} (${it.key})" }.toTypedArray(),
        )
        layoutCombo.selectedIndex = PcLayoutPacks.ALL.indexOfFirst { it.key == appearanceAccount.layoutKey }.coerceAtLeast(0)
        var headerPackCombo: JComboBox<String>? = null
        var suppressAppearanceComboSync = false
        val packSubtitleLabel = JLabel(PcLayoutPacks.byKey(appearanceAccount.layoutKey).subtitle)
        fun applyAppearanceFromUi() {
            if (suppressAppearanceComboSync) return
            val pal = PcPalettes.ALL.getOrNull(paletteCombo.selectedIndex) ?: PcPalettes.ALL.first()
            val lay = PcLayoutPacks.ALL.getOrNull(layoutCombo.selectedIndex) ?: PcLayoutPacks.DEFAULT
            val updatedConfig = AppConfig.load().copy(paletteKey = pal.key, layoutKey = lay.key)
            updatedConfig.save()
            // Reset movement pad to NEUTRAL on every appearance change (cycle-346 §10.5 rule).
            view3d?.resetMovementPad()
            val docked = dockedWindow
            if (docked != null && lay.key != docked.state.packKey) {
                dockedLayoutSaver?.flush()
                docked.switchPack(lay.key, pal.key)
            }
            docked?.setCrtEffectsEnabled(updatedConfig.crtEffectsEnabled)
            PcTheme.apply(pal.key, lay.key, updatedConfig.activeCustomTheme())
            PcTheme.applyTo(frame)
            packSubtitleLabel.text = lay.subtitle
            headerPackCombo?.let { combo ->
                val idx = PcLayoutPacks.ALL.indexOfFirst { it.key == lay.key }.coerceAtLeast(0)
                if (combo.selectedIndex != idx) combo.selectedIndex = idx
                combo.toolTipText = lay.subtitle
            }
            statusLabel.text = when {
                docked != null && docked.state.zen -> "Layout: ${lay.name} (applies when Zen is off)"
                docked != null -> "Layout: ${lay.name} · ${pal.name}"
                else -> "Appearance: ${lay.name} · ${pal.name}"
            }
        }
        paletteCombo.addActionListener { applyAppearanceFromUi() }
        layoutCombo.addActionListener { applyAppearanceFromUi() }
        val openAppearanceStudioButton = JButton(PcTheme.headerText("Appearance Studio…"))
        openAppearanceStudioButton.addActionListener {
            showAppearanceDialog(
                owner = frame,
                config = AppConfig.load(),
                onMovementPadReset = { view3d?.resetMovementPad() },
            ) { updated ->
                val pIdx = PcPalettes.ALL.indexOfFirst { it.key == updated.paletteKey }.coerceAtLeast(0)
                val lIdx = PcLayoutPacks.ALL.indexOfFirst { it.key == updated.layoutKey }.coerceAtLeast(0)
                if (paletteCombo.selectedIndex != pIdx) paletteCombo.selectedIndex = pIdx
                if (layoutCombo.selectedIndex != lIdx) layoutCombo.selectedIndex = lIdx
                dockedWindow?.let { d ->
                    if (updated.layoutKey != d.state.packKey) {
                        dockedLayoutSaver?.flush()
                        d.switchPack(updated.layoutKey, updated.paletteKey)
                    }
                    d.setCrtEffectsEnabled(updated.crtEffectsEnabled)
                }
                PcTheme.apply(updated.paletteKey, updated.layoutKey, updated.activeCustomTheme())
                PcTheme.applyTo(frame)
            }
        }
        preferenceSections += buildPreferenceSection(
            id = "appearance",
            category = PcPreferenceCategory.GENERAL,
            title = PcTheme.headerText("Appearance — theme & layout"),
            keywords = listOf("theme", "palette", "colour", "color", "layout", "pack", "skin", "lcars", "studio"),
        ) {
            addPair(PcStrings.base("settings.colour_pack"), paletteCombo)
            addPair(PcStrings.base("settings.layout_pack"), layoutCombo)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(openAppearanceStudioButton) })
            addNote("Theme applies live. In the docked window, the layout pack also re-geometries the panels — open panels stay open, each pack remembers its own layout. The 3D view and chat name colours keep their own colours.")
            addRow(packSubtitleLabel)
        }

        // ---- General: Interface language (U-63, mirror cycle 24) ----
        val languageAccount = AppConfig.load()
        val languageOptions = languagePickerOptions()
        val storedLanguage = LanguagePreferenceStore.loadPreference(languageAccount.gridKey, languageAccount.username)
        PcStrings.setLanguage(storedLanguage.language)
        languagePickerBox.removeAllItems()
        languageOptions.forEach { languagePickerBox.addItem(it.label) }
        languagePickerBox.selectedIndex = pickerIndexForPreference(languageOptions, storedLanguage)
        languagePublicBox.isSelected = storedLanguage.languageIsPublic
        languagePurgeLabel.isVisible = storedLanguage.purgeCacheOnNextStartup
        preferenceSections += buildPreferenceSection(
            id = "language",
            category = PcPreferenceCategory.GENERAL,
            title = "Language (interface)",
            keywords = listOf("locale", "translation", "english", "french", "japanese", "i18n"),
        ) {
            addNote(LANGUAGE_HONEST_LINE)
            addRow(languagePickerBox)
            addRow(languagePublicBox)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(languageApplyButton) })
            addNote(LANGUAGE_SCOPE_LINE)
            addRow(languagePurgeLabel)
        }

        // ---- General: Docked layout (O2) ----
        dockedLayoutBox.isSelected = AppConfig.load().dockedLayoutEnabled
        preferenceSections += buildPreferenceSection(
            id = "docked_layout",
            category = PcPreferenceCategory.GENERAL,
            title = "Docked layout",
            keywords = listOf("dock", "tabbed", "window", "floating", "panels", "workspace"),
        ) {
            addRow(dockedLayoutBox)
            addNote("Replaces the session window's tab strip with docked panels around the 3D view — Chat at the bottom, Friends left, Nearby right, minimap corner, floating dialogs for Offers, Settings, Camera and Voice. Panels that have not migrated yet stay in a MORE · LEGACY strip. On by default since the 2026-12-04 modernization; uncheck to return to the tabbed window at next login.")
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(dockedLayoutApplyButton) })
            addRow(dockedLayoutStatusLabel)
        }

        // ---- General: Session exit guard ----
        confirmSessionExitBox.isSelected = AppConfig.load().confirmSessionExit
        confirmSessionExitBox.addActionListener {
            setConfirmSessionExit(confirmSessionExitBox.isSelected)
        }
        preferenceSections += buildPreferenceSection(
            id = "session_exit_guard",
            category = PcPreferenceCategory.GENERAL,
            title = "Session exit guard",
            keywords = listOf("exit", "quit", "close", "confirm", "disconnect", "logout"),
        ) {
            addRow(confirmSessionExitBox)
        }

        // ---- General: Accessibility (U-74, mirror cycle 43) ----
        val a11yAccount = AppConfig.load()
        accessibilitySettings = AccessibilityStore.loadSettings(a11yAccount.gridKey, a11yAccount.username)
        textScaleBox.removeAllItems()
        TextScale.entries.forEach { textScaleBox.addItem(it.label) }
        textScaleBox.selectedIndex = accessibilitySettings.textScale.ordinal
        colourblindBox.removeAllItems()
        ColourblindPreset.entries.forEach { colourblindBox.addItem(it.label) }
        colourblindBox.selectedIndex = accessibilitySettings.colourblind.ordinal
        highContrastBox.isSelected = false
        highContrastBox.isEnabled = false
        reduceMotionBox.isSelected = accessibilitySettings.reduceMotion
        comfortFovBox.removeAllItems()
        comfortFovBox.addItem("Standard (60°)")
        comfortFovBox.selectedIndex = 0
        comfortFovValueLabel.text = comfortFovLine()
        val textScaleRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Text size:")))
            add(textScaleBox)
        }
        val colourblindRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Colourblind preset:")))
            add(colourblindBox)
        }
        val comfortFovRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Comfort field of view:")))
            add(comfortFovBox)
        }
        textScaleBox.addActionListener { applyAccessibilitySettingsFromUi() }
        colourblindBox.addActionListener { applyAccessibilitySettingsFromUi() }
        reduceMotionBox.addActionListener { applyAccessibilitySettingsFromUi() }
        comfortFovBox.addActionListener { comfortFovTouched = true }
        remapButton.addActionListener { openRemapEditor() }
        accessibilityApplyButton.addActionListener { applyAccessibilitySettingsFromUi() }
        preferenceSections += buildPreferenceSection(
            id = "accessibility",
            category = PcPreferenceCategory.GENERAL,
            title = "Accessibility (U-74)",
            keywords = listOf("a11y", "font", "text size", "colourblind", "colorblind", "contrast", "motion", "remap", "fov", "screen reader", "captions"),
        ) {
            addRow(textScaleRow)
            addRow(colourblindRow)
            addRow(highContrastBox)
            addNote(HIGH_CONTRAST_DISABLED_LINE)
            addRow(reduceMotionBox)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(remapButton) })
            addRow(comfortFovRow)
            addRow(comfortFovValueLabel)
            addNote(COMFORT_FOV_NARROW_LINE)
            addNote(LIVE_CAPTIONS_UNAVAILABLE_LINE)
            addNote(SCREEN_READER_INFO_LINE)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(accessibilityApplyButton) })
            addNote("Saved for this account; the file is the record until the U-74 base half lands — nothing is pushed to a session yet.")
        }

        // ---- Graphics: quality & speed (Second Life presets, mirror cycle 116) ----
        val gfxPrefs = AppConfig.load()
        val gfxMatched = PcRenderOptimization.matchingPresetForBridge(gfxPrefs.toRenderSnapshot())
        graphicsPresetCombo.selectedIndex = gfxMatched?.level ?: -1
        maxDrawnObjectsSlider.value = gfxPrefs.maxDrawnObjects.coerceIn(300, 2500)
        maxDrawnObjectsValueLabel.text = "${gfxPrefs.maxDrawnObjects} objects"
        maxDrawnObjectsSlider.addChangeListener {
            maxDrawnObjectsValueLabel.text = "${maxDrawnObjectsSlider.value} objects"
        }
        dynamicResolutionBox.isSelected = gfxPrefs.dynamicResolutionEnabled
        batterySaverBox.isSelected = gfxPrefs.batterySaverEnabled
        disableCameraConstraintsBox.isSelected = gfxPrefs.disableCameraConstraints
        disableCameraConstraintsBox.addActionListener {
            applyDisableCameraConstraintsSetting(disableCameraConstraintsBox.isSelected)
        }
        adaptiveQualityBox.isSelected = gfxPrefs.adaptiveQualityEnabled
        for (mode in PcVSyncMode.entries) {
            val b = JRadioButton(mode.label)
            b.isSelected = PcVSyncMode.byKey(gfxPrefs.vsyncModeKey) == mode
            b.toolTipText = mode.summary
            vsyncGroup.add(b)
            vsyncButtons.add(b)
        }
        predictivePreloadingBox.isSelected = gfxPrefs.predictiveTexturePreloading
        hapticFeedbackBox.isSelected = gfxPrefs.hapticFeedbackEnabled
        syncGraphicsDynResRow()
        refreshSavedPresetCombo()
        refreshGraphicsStatusLine()
        batterySaverBox.addActionListener { syncGraphicsDynResRow() }
        val graphicsPresetRow = PcAccessibleControls.accessibleFormRow(
            PcStrings.desktop("Quality preset:"),
            graphicsPresetCombo,
            graphicsPresetApplyButton,
            graphicsResetButton,
        )
        val maxObjectsRow = PcAccessibleControls.accessibleFormRow(
            PcStrings.desktop("Max drawn objects (300–2500):"),
            maxDrawnObjectsSlider,
            maxDrawnObjectsValueLabel,
            accessibleName = "Max drawn objects",
        )
        val vsyncRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("V-Sync:")))
            for (b in vsyncButtons) add(b)
        }
        val savePresetRow = PcAccessibleControls.accessibleFormRow(
            PcStrings.desktop("Preset name:"),
            savedPresetNameField,
            savePresetButton,
        )
        val savedPresetRow = PcAccessibleControls.accessibleFormRow(
            PcStrings.desktop("Saved presets:"),
            savedPresetCombo,
            loadPresetButton,
            deletePresetButton,
        )
        preferenceSections += buildPreferenceSection(
            id = "graphics_quality",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Graphics — quality & speed (Second Life presets)",
            keywords = listOf("quality", "speed", "preset", "fps", "vsync", "battery", "dynamic resolution", "adaptive", "preloading", "haptic", "objects", "budget", "camera", "camera constraints"),
        ) {
            addNote("Quality presets, draw budget, dynamic resolution, battery saver and V-Sync. Presets are the official viewer's 7-step Quality & Speed ladder (Low–Ultra); Recommended is Mid.")
            addRow(graphicsPresetRow)
            addNote("A preset sets draw distance, object budget, LOD factor, dynamic resolution, shadow detail and glow together — including the LOD section's sliders.")
            addRow(maxObjectsRow)
            addNote("The object budget caps how many objects draw per frame (farthest first, beyond the draw cap). Default 1000 — the trunk's MID default.")
            addRow(dynamicResolutionBox)
            addRow(batterySaverBox)
            addRow(disableCameraConstraintsBox)
            addRow(adaptiveQualityBox)
            addNote("Battery saver forces 50–72% render scale and a 30 FPS cap in every V-Sync mode, even with dynamic resolution off. While it is on, dynamic resolution shows checked-but-disabled and your stored toggle is kept.")
            addRow(vsyncRow)
            addNote("Adaptive balances latency and tearing from refresh rate, power and GPU load; Strict locks every frame to V-Sync; Low Latency minimises frame queuing. Unknown stored modes fall back to Adaptive.")
            addRow(predictivePreloadingBox)
            addNote("Predictive preloading is stored and wired to the renderer, but the preloader itself is not built yet — the toggle takes effect when it lands; no mip counts are shown until then.")
            addRow(hapticFeedbackBox)
            addNote("Haptic feedback is stored only — no haptics exist on Windows yet, so the toggle changes nothing until the infra lands.")
            addRow(savePresetRow)
            addRow(savedPresetRow)
            addNote("Saved presets keep the last 12 (oldest dropped first); names are trimmed to 32 characters. A corrupt presets file loads as an empty list — presets are never recovered from bad JSON.")
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(graphicsApplyButton) })
            addRow(graphicsStatusLabel)
            addNote("Applies to the 3D view on the next frame and is saved for this account.")
        }

        // ---- Graphics: mesh LOD (design §6, mirror cycle 14) ----
        val lodPrefs = AppConfig.load()
        lodFactorSlider.value = (lodPrefs.renderVolumeLodFactor * 100).toInt().coerceIn(1, 400)
        lodFactorValueLabel.text = LodUi.formatLodFactor(lodPrefs.renderVolumeLodFactor)
        drawDistanceSlider.value = lodPrefs.drawDistance.coerceIn(16, 512)
        drawDistanceValueLabel.text = "${lodPrefs.drawDistance} m"
        showLodDebugBox.isSelected = lodPrefs.showLodDebug
        showRenderStatsBox.isSelected = lodPrefs.showRenderStats
        showRenderStatsBox.addActionListener { toggleRenderStatsFromUi() }
        lodFactorSlider.addChangeListener {
            lodFactorValueLabel.text = LodUi.formatLodFactor(lodFactorSlider.value / 100f)
        }
        drawDistanceSlider.addChangeListener {
            drawDistanceValueLabel.text = "${drawDistanceSlider.value} m"
        }
        lodResetButton.addActionListener { lodFactorSlider.value = 100 }
        val lodFactorRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("LOD factor (0.01–4.00):")))
            add(lodFactorSlider)
            add(lodFactorValueLabel)
            add(lodResetButton)
        }
        val avatarLodRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Avatar LOD factor (0.50, viewer default):")))
            add(avatarLodSlider)
            add(JLabel("0.50"))
        }
        val drawDistanceRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Draw distance:")))
            add(drawDistanceSlider)
            add(drawDistanceValueLabel)
        }
        val lodOverlayToggles = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(showLodDebugBox)
            add(showRenderStatsBox)
        }
        preferenceSections += buildPreferenceSection(
            id = "mesh_lod",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Level of detail (mesh LOD)",
            keywords = listOf("lod", "RenderVolumeLODFactor", "draw distance", "mesh", "detail", "render stats", "debug overlay"),
        ) {
            addNote("Mesh LOD: how far away objects keep their detail. LOD factor 1.00 is the viewer default.")
            addRow(lodFactorRow)
            addNote("Cap 4.00 is a Linkpoint choice, not viewer parity — the viewer's MAX_LOD_FACTOR is unpinned (O-LOD-UI-1).")
            addRow(avatarLodRow)
            addNote("Avatar LOD is not modelled yet — no avatar LOD resolver exists, so this control stays off and is never wired to the mesh LOD factor.")
            addRow(drawDistanceRow)
            addNote("Distance cull only — frustum culling is a later chunk. Draw distance removes objects; LOD factor degrades them.")
            addRow(lodOverlayToggles)
            addNote("The overlay is off by default and never turns on with telemetry verbosity — the two toggles are independent.")
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(lodApplyButton) })
            addNote("Applies to the 3D view on the next frame and is saved for this account.")
        }

        // ---- Graphics: shadow detail & glow (design §6, mirror cycles 25 & 45) ----
        val shadowPrefs = AppConfig.load()
        val shadowRow = JPanel(FlowLayout(FlowLayout.LEFT))
        for ((v, label, note) in SHADOW_DETAIL_LEVELS) {
            val b = JRadioButton(label).apply {
                toolTipText = note
                isSelected = shadowPrefs.shadowDetail == v
            }
            shadowDetailGroup.add(b)
            shadowDetailButtons.add(b)
            shadowRow.add(b)
        }
        glowOnBox.isSelected = shadowPrefs.glowOn
        glowOnBox.toolTipText = "Filament built-in bloom (strength 0.325, resolution 512, 4 levels, ADD, 1.0 threshold). $GLOW_MISMATCH_LINE"
        preferenceSections += buildPreferenceSection(
            id = "shadow_detail",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Shadow detail & glow",
            keywords = listOf("shadow", "sun", "moon", "projectors", "glow", "bloom", "RenderShadowDetail", "RenderGlow"),
        ) {
            addNote("Spot lights cast shadows at level 2 (the viewer default). Level 1 carries the sun shadows (4-split CSM, E-7).")
            addRow(shadowRow)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(shadowDetailApplyButton) })
            addNote("Applies to the 3D view on the next light sync and is saved for this account. The bridge renders no shadow maps — this gates the sun-shadow options + spot winner selection only.")
            addRow(glowOnBox)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(glowApplyButton) })
        }

        // ---- Graphics: avatar rendering (U-57, mirror cycle 62) ----
        val renderState = session.renderSettings.value
        renderOthersBox.selectedItem = renderOthersModeLabel(renderState.othersMode)
        renderComplexityModeBox.selectedItem = renderComplexityModeLabel(renderState.complexityMode)
        renderMaxComplexitySpinner.value = renderState.maxComplexity
        renderMaxNonImpostorsSpinner.value = renderState.maxNonImpostors
        renderFriendsOnlyBox.isSelected = renderState.friendsOnly
        renderFriendsAlwaysFullBox.isSelected = renderState.friendsAlwaysFull
        renderNearbyExceptionsBox.isSelected = renderState.nearbyExceptions
        renderColorizeJellyBox.isSelected = renderState.colorizeJellydolls
        renderSettingsSummaryLabel.text = formatRenderSettingsSummary(renderState)
        renderExceptionsArea.text = session.renderExceptionsText()
        renderExceptionsNoteLabel.text = "One per line: <avatar UUID> <0 normal | 1 never render | 2 always render>. Unknown lines are dropped, never fatal."
        val renderOthersRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Render others as:")))
            add(renderOthersBox)
        }
        val renderComplexityRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Complexity mode:")))
            add(renderComplexityModeBox)
            add(JLabel(PcStrings.desktop("Max complexity (0 = unlimited):")))
            add(renderMaxComplexitySpinner)
        }
        val renderNonImpostorsRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Non-impostors (0–66, 66 = unlimited):")))
            add(renderMaxNonImpostorsSpinner)
        }
        val renderFriendsRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(renderFriendsOnlyBox)
            add(renderFriendsAlwaysFullBox)
        }
        val renderNearbyRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(renderNearbyExceptionsBox)
            add(renderColorizeJellyBox)
        }
        renderSettingsApplyButton.addActionListener { applyRenderSettingsFromUi() }
        renderExceptionsApplyButton.addActionListener { applyRenderExceptionsFromUi() }
        preferenceSections += buildPreferenceSection(
            id = "avatar_rendering",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Avatar rendering (U-57)",
            keywords = listOf("avatar", "complexity", "jellydoll", "impostor", "exceptions", "friends only", "arc"),
        ) {
            addRow(renderOthersRow)
            addRow(renderComplexityRow)
            addRow(renderNonImpostorsRow)
            addRow(renderFriendsRow)
            addRow(renderNearbyRow)
            addRow(renderSettingsSummaryLabel)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(renderSettingsApplyButton) })
            addRow(JLabel(PcStrings.desktop("Render exceptions (per avatar)")))
            addRow(JScrollPane(renderExceptionsArea))
            addRow(renderExceptionsNoteLabel)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(renderExceptionsApplyButton) })
        }

        // ---- Graphics: motion smoothing (U-68, mirror cycle 23) ----
        val motionDefaults = MotionSettings.SHIPPED_DEFAULTS
        motionVelocityBox.isSelected = motionDefaults.velocityInterpolate
        motionPingBox.isSelected = motionDefaults.pingInterpolate
        motionInterpolationTimeField.text = motionDefaults.interpolationTime.toString()
        motionPhaseOutField.text = motionDefaults.phaseOut.toString()
        motionRegionCrossingField.text = motionDefaults.regionCrossingTime.toString()
        preferenceSections += buildPreferenceSection(
            id = "motion_smoothing",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Motion smoothing (interpolation)",
            keywords = listOf("motion", "interpolation", "velocity", "ping", "region crossing"),
        ) {
            addNote(MOTION_HONEST_LINE)
            addRow(motionVelocityBox)
            addNote(MOTION_TOGGLE_HELP_LINE)
            addRow(motionPingBox)
            addPair("InterpolationTime (seconds):", motionInterpolationTimeField)
            addPair("InterpolationPhaseOut (seconds):", motionPhaseOutField)
            addPair("RegionCrossingInterpolationTime (seconds):", motionRegionCrossingField)
            addNote("Shipped viewer defaults, shown only — nothing here is saved until the 3D view lands (M3). Full strength 0–1 s, tapering 1–3 s, hard stop past 3 s.")
            addNote(MotionFrameContract.contractLine())
        }

        // ---- Graphics: HUD attachments (HUD contract §7) ----
        showHudBox.isSelected = AppConfig.load().showHudAttachments
        showHudBox.addActionListener { applyShowHudFromUi() }
        preferenceSections += buildPreferenceSection(
            id = "hud_attachments",
            category = PcPreferenceCategory.GRAPHICS,
            title = "HUD attachments",
            keywords = listOf("hud", "overlay", "attachments", "worn"),
        ) {
            addRow(showHudBox)
            addNote("Worn HUDs draw over the 3D view and take clicks before the camera does. Off: no HUD overlay, clicks pass to the world.")
        }

        // ---- Graphics: animated objects / animesh (U-58) ----
        val animeshPrefs = AppConfig.load()
        animeshLeftClickBox.isSelected = animeshPrefs.animeshAllowLeftClick
        animeshOffsetSpinner.value = animeshPrefs.animeshMaxLegalOffset.toDouble()
        animeshSizeSpinner.value = animeshPrefs.animeshMaxLegalSize.toDouble()
        animeshDebugBox.isSelected = animeshPrefs.animeshDebug
        val animeshButtons = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(animeshApplyButton)
            add(animeshDefaultsButton)
        }
        preferenceSections += buildPreferenceSection(
            id = "animesh",
            category = PcPreferenceCategory.GRAPHICS,
            title = "Animated objects (animesh)",
            keywords = listOf("animesh", "animated", "bounding box", "offset", "debug"),
        ) {
            addNote("Viewer defaults: left-click off, max offset 3.0 m, max size 64.0 m.")
            addRow(animeshLeftClickBox)
            addPair("Max visual offset (m):", animeshOffsetSpinner)
            addPair("Max bounding-box size (m):", animeshSizeSpinner)
            addRow(animeshDebugBox)
            addRow(animeshButtons)
            addNote("Applies to this session immediately and is saved for this account.")
        }

        // ---- Audio and Voice: voice processing (U-62, mirror cycle 18) ----
        val voicePrefs = VoiceProcessingStore.loadSettings()
        voiceEchoBox.isSelected = voicePrefs.echoCancellation
        voiceAgcBox.isSelected = voicePrefs.automaticGainControl
        voiceNsSlider.value = voicePrefs.noiseSuppressionLevel.coerceIn(0, 4)
        voiceNsValueLabel.text = noiseSuppressionLabel(voiceNsSlider.value)
        voiceNsSlider.addChangeListener {
            voiceNsValueLabel.text = noiseSuppressionLabel(voiceNsSlider.value)
        }
        val voiceNsRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Noise suppression (0–4):")))
            add(voiceNsSlider)
            add(voiceNsValueLabel)
        }
        preferenceSections += buildPreferenceSection(
            id = "voice_processing",
            category = PcPreferenceCategory.AUDIO_VOICE,
            title = "Voice processing (noise suppression)",
            keywords = listOf("voice", "audio", "microphone", "echo", "agc", "gain", "noise", "webrtc"),
        ) {
            addNote("Echo cancellation, gain control and noise suppression for voice. Handed to the voice engine at join and on Apply.")
            addRow(voiceEchoBox)
            addRow(voiceAgcBox)
            addRow(voiceNsRow)
            addNote("0 is off, 4 is VeryHigh (the viewer default). The engine applies these; this panel does no audio processing itself.")
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(voiceProcessingApplyButton) })
            addNote("Applies to the voice engine on the next join (and mid-session where the engine allows) and is saved for this account.")
        }

        // ---- Audio and Voice: parcel audio & object media / MOAP playback (mirror cycle 67) ----
        val mediaAccount = AppConfig.load()
        mediaAutoPlayBox.isSelected = mediaAccount.mediaAutoPlayEnable
        mediaTentativeBox.isSelected = mediaAccount.mediaTentativeAutoPlay
        parcelMusicEnabledBox.isSelected = mediaAccount.parcelMusicEnabled
        parcelMediaEnabledBox.isSelected = mediaAccount.parcelMediaEnabled
        sharedMediaEnabledBox.isSelected = mediaAccount.sharedMediaEnabled
        allowPortableHostMediaFallbackBox.isSelected = mediaAccount.allowPortableHostMediaFallback
        mediaApplyButton.addActionListener { applyMediaSettingsFromUi() }
        val clearWebViewButton = JButton(PcStrings.desktop("Clear this grid's WebView2 data")).apply {
            addActionListener {
                val cleared = webViewStorage.clearGridStorage(gridKey)
                statusLabel.text = if (cleared) {
                    "Cleared WebView2 profile ${webViewStorage.profileName(gridKey)}."
                } else {
                    "Scheduled WebView2 profile ${webViewStorage.profileName(gridKey)} for cleanup on sheet close."
                }
            }
        }
        preferenceSections += buildPreferenceSection(
            id = "object_media",
            category = PcPreferenceCategory.AUDIO_VOICE,
            title = "Parcel audio & Object Media (MOAP) playback",
            keywords = listOf("media", "moap", "parcel", "autoplay", "video", "audio", "stream", "libvlc", "webview2", "radio", "shared media", "ssrf"),
        ) {
            addRow(parcelMusicEnabledBox)
            addRow(parcelMediaEnabledBox)
            addRow(sharedMediaEnabledBox)
            addRow(allowPortableHostMediaFallbackBox)
            addRow(mediaAutoPlayBox)
            addRow(mediaTentativeBox)
            addNote("Parcel music/radio and video/HLS streams play via libvlc; interactive HTML Shared Media opens in a per-grid isolated WebView2 sheet (${webViewStorage.profileName(gridKey)}).")
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply {
                add(mediaApplyButton)
                add(clearWebViewButton)
            })
            addNote("Private-network and loopback media URLs are blocked automatically (SSRF protection).")
        }

        // ---- Controls and Input: Movement / joystick (mirror cycle 338) ----
        val movementAccount = AppConfig.load()
        movementStyleBox.selectedIndex =
            if (movementAccount.toMovementControlStyle() == PcMovementControlStyle.JOYSTICK) 1 else 0
        joystickModeBox.selectedIndex =
            if (movementAccount.toJoystickHorizontalMode() == PcJoystickHorizontalMode.STRAFE) 1 else 0
        joystickModeBox.isEnabled = movementStyleBox.selectedIndex == 1
        movementStyleBox.addActionListener { joystickModeBox.isEnabled = movementStyleBox.selectedIndex == 1 }
        val movementStyleRow = PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Movement control:"), movementStyleBox)
        val joystickModeRow = PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Joystick horizontal axis:"), joystickModeBox)
        movementApplyButton.addActionListener { applyMovementSettingsFromUi() }
        preferenceSections += buildPreferenceSection(
            id = "movement",
            category = PcPreferenceCategory.CONTROLS_INPUT,
            title = "Movement (joystick)",
            keywords = listOf("movement", "joystick", "d-pad", "dpad", "strafe", "turn", "walk", "run"),
        ) {
            addRow(movementStyleRow)
            addRow(joystickModeRow)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(movementApplyButton) })
            addRow(movementStatusLabel)
            addNote(PcStrings.desktop("Keyboard WASD / arrow keys move, strafe (Shift+A/D), turn, jump/crouch (E/C), and fly (F) the avatar; Alt+arrows orbit the camera. Touch Joystick adds a focusable on-screen pad in the 3D view's toolbar (drag or use arrow keys + Shift to run). D-Pad is the default and hides the on-screen pad (the bridge has no on-screen D-pad UI yet; the WinUI 3 shell owns it). Applies at once and is saved for this account."))
        }

        // ---- Controls and Input: Gamepad + mapping visualizer (U-55, mirror cycles 56 & 126) ----
        val gamepadAccount = AppConfig.load()
        val gamepadStored = gamepadAccount.toGameControlSettings()
        gamepadEnableBox.isSelected = gamepadStored.enabled
        gamepadSensitivitySlider.value = (gamepadStored.sensitivity * 10).toInt().coerceIn(5, 20)
        gamepadDeadZoneSlider.value = gamepadStored.deadZones.firstOrNull() ?: 2048
        gamepadInvertLeftYBox.isSelected = gamepadStored.invertMask and (1 shl 1) != 0
        gamepadInvertRightYBox.isSelected = gamepadStored.invertMask and (1 shl 3) != 0
        gamepadModeBox.selectedIndex = when (gamepadStored.mode) {
            app.linkpoint.core.input.GameControlMode.MOUSELOOK -> 1
            app.linkpoint.core.input.GameControlMode.FLYCAM -> 2
            app.linkpoint.core.input.GameControlMode.CURSOR -> 3
            else -> 0
        }
        gamepadSendBox.isSelected = gamepadStored.sendToServer
        gamepadRumbleTeleportBox.isSelected = gamepadStored.rumbleTeleport
        gamepadRumbleImBox.isSelected = gamepadStored.rumbleIm
        gamepadRumbleCollisionBox.isSelected = gamepadStored.rumbleCollision
        val gamepadSensitivityRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Sensitivity:")))
            add(gamepadSensitivitySlider)
        }
        val gamepadDeadZoneRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Dead zone (all axes):")))
            add(gamepadDeadZoneSlider)
        }
        val gamepadModeRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Start mode:")))
            add(gamepadModeBox)
        }
        gamepadApplyButton.addActionListener { applyGamepadSettingsFromUi() }
        val gamepadMappingPanelLocal = PcGamepadMappingPanel(gamepadAccount.toGamepadMappingConfig())
        gamepadMappingPanelLocal.onConfigChanged = { cfg ->
            AppConfig.load().copy(gamepadMapping = cfg.serialize()).save()
            gameControlBridge?.mappingConfig = cfg
        }
        gamepadMappingPanelLocal.captureSource = { gamepadMapperSession.liveState.lastButton }
        gamepadMappingPanelLocal.addHierarchyListener { e ->
            if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                if (gamepadMappingPanelLocal.isShowing) gamepadMapperSession.activate()
                else gamepadMapperSession.deactivate()
            }
        }
        gamepadMappingPanel = gamepadMappingPanelLocal
        preferenceSections += buildPreferenceSection(
            id = "gamepad",
            category = PcPreferenceCategory.CONTROLS_INPUT,
            title = "Gamepad (U-55)",
            keywords = listOf("gamepad", "controller", "xinput", "xbox", "dead zone", "sensitivity", "rumble", "flycam", "mapping"),
        ) {
            addRow(gamepadEnableBox)
            addRow(gamepadSensitivityRow)
            addRow(gamepadDeadZoneRow)
            addRow(gamepadInvertLeftYBox)
            addRow(gamepadInvertRightYBox)
            addRow(gamepadModeRow)
            addRow(gamepadSendBox)
            addRow(gamepadRumbleTeleportBox)
            addRow(gamepadRumbleImBox)
            addRow(gamepadRumbleCollisionBox)
            addRow(gamepadGateLabel)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(gamepadApplyButton) })
            addRow(gamepadMappingPanelLocal)
            val xinputAvailabilityText = if (XInputGamepadPoller.isNativeAvailable) {
                PcStrings.desktop("XInput runtime active — plug in an XInput controller to use gamepad input. Collision rumble has no trigger yet (no collision event in the session).")
            } else {
                PcStrings.desktop("XInput runtime unavailable on this host — gamepad polling is disabled. Collision rumble has no trigger yet (no collision event in the session).")
            }
            addNote(xinputAvailabilityText)
        }

        // ---- Chat and Privacy: In-app alerts & notifications ----------------------------
        val alertCfg = AppConfig.load()
        alertPrefs = PcAlertPrefs.fromConfig(alertCfg)
        alertImBox.isSelected = alertCfg.alertImEnabled
        alertGroupBox.isSelected = alertCfg.alertGroupEnabled
        alertOfferBox.isSelected = alertCfg.alertOfferEnabled
        alertFriendOnlineBox.isSelected = alertCfg.alertFriendOnlineEnabled
        alertToastsBox.isSelected = alertCfg.alertToastsEnabled
        alertSoundsBox.isSelected = alertCfg.alertSoundsEnabled
        alertTaskbarFlashBox.isSelected = alertCfg.alertTaskbarFlashEnabled
        val alertToggleBoxes = listOf(
            alertImBox,
            alertGroupBox,
            alertOfferBox,
            alertFriendOnlineBox,
            alertToastsBox,
            alertSoundsBox,
            alertTaskbarFlashBox,
        )
        alertToggleBoxes.forEach { box -> box.addActionListener { saveAlertPrefsFromUi() } }
        preferenceSections += buildPreferenceSection(
            id = "alerts",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = PcStrings.desktop("Alerts & notifications"),
            keywords = listOf("alerts", "notifications", "im", "group", "offer", "friend", "toast", "sound", "chime", "taskbar", "flash", "badge", "busy"),
        ) {
            addRow(alertImBox)
            addRow(alertGroupBox)
            addRow(alertOfferBox)
            addRow(alertFriendOnlineBox)
            addRow(alertToastsBox)
            addRow(alertSoundsBox)
            addRow(alertTaskbarFlashBox)
            addNote(PcStrings.desktop("Changes apply immediately and are saved automatically. Presence set to Busy suppresses toasts, chimes, and taskbar flashes while keeping unread badges accurate."))
        }

        // ---- Chat and Privacy: Message rules + chat commands (U-65, mirror cycle 30) ----
        val u65Account = AppConfig.load()
        omnifilterBox.isSelected = OmnifilterStore.loadSettings(u65Account.gridKey, u65Account.username).enabled
        cmdLineBox.isSelected = CmdLineStore.loadSettings(u65Account.gridKey, u65Account.username).enabled
        preferenceSections += buildPreferenceSection(
            id = "message_rules",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = "Message rules + chat commands (U-65)",
            keywords = listOf("omnifilter", "cmdline", "chat", "filter", "commands", "rules"),
        ) {
            addNote(OMNIFILTER_BRIDGE_LIVE_LINE)
            addRow(omnifilterBox)
            addRow(cmdLineBox)
            addNote("In M2 the WinUI shell shows these rows visible-but-disabled: \"$OMNIFILTER_M2_HONEST_LINE\" / \"$CMDLINE_M2_HONEST_LINE\"")
            addNote("Rules are edited in the MESSAGE RULES floater (FILTER beside the composer); the filter log is its tab. CmdLine words are the 20 v1 words — deferred words (rezplat, /media, /music, /zoffset, trkpos, take/package) fall through to chat.")
        }

        // ---- Chat and Privacy: Firestorm Auto-Replace ----
        autoReplaceEnabledBox.isSelected = autoReplaceEnabled
        autoReplaceEnabledBox.addActionListener {
            autoReplaceEnabled = autoReplaceEnabledBox.isSelected
            val cfg = AppConfig.load()
            cfg.copy(autoReplaceEnabled = autoReplaceEnabled).save()
            statusLabel.text = if (autoReplaceEnabled) {
                PcStrings.desktop("Auto-Replace enabled.")
            } else {
                PcStrings.desktop("Auto-Replace disabled.")
            }
        }
        autoReplaceManageButton.addActionListener {
            val cfg = AppConfig.load()
            PcAutoReplaceDialog(
                owner = frame,
                initialEnabled = autoReplaceEnabled,
                initialLists = autoReplaceLists,
                onSave = { enabled, updatedLists ->
                    autoReplaceEnabled = enabled
                    autoReplaceLists = updatedLists
                    autoReplaceEnabledBox.isSelected = enabled
                    cfg.copy(autoReplaceEnabled = enabled).save()
                    PcAutoReplaceStore.save(updatedLists, gridKey, cfg.username)
                    statusLabel.text = PcStrings.desktop("Saved Auto-Replace lists.")
                },
            ).isVisible = true
        }
        preferenceSections += buildPreferenceSection(
            id = "auto_replace",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = PcStrings.desktop("Auto-Replace (Firestorm)"),
            keywords = listOf("autoreplace", "auto-replace", "firestorm", "shortcut", "shorthand", "xml", "llsd", "undo"),
        ) {
            addRow(autoReplaceEnabledBox)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(autoReplaceManageButton) })
            addNote(PcStrings.desktop("Expands keywords at word boundaries and on send in Local, IM, Group, and detached IM windows. Press Ctrl+Z or click Undo to revert; never alters /lua, /N, /me, or CmdLine commands."))
        }

        // ---- Chat and Privacy: Bounded HTTPS Chat Translation ----
        val transCfg = AppConfig.load()
        translationEnabledBox.isSelected = transCfg.translationEnabled
        translationAutoLocalBox.isSelected = transCfg.translationAutoLocal
        translationEndpointField.text = transCfg.translationEndpointUrl
        val selectedLangIdx = PcSupportedTranslationLanguages.all.indexOfFirst {
            it.code.equals(transCfg.translationTargetLanguage, ignoreCase = true)
        }
        if (selectedLangIdx >= 0) translationTargetCombo.selectedIndex = selectedLangIdx
        translationApiKeyField.text = PcHttpChatTranslationEngine.loadStoredApiKey().orEmpty()
        val transEndpointRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("HTTPS endpoint:")))
            add(translationEndpointField)
        }
        val transTargetRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Target language:")))
            add(translationTargetCombo)
        }
        val transKeyRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("API key (optional):")))
            add(translationApiKeyField)
        }
        translationApplyButton.addActionListener {
            val endpoint = translationEndpointField.text.trim()
            if (translationEnabledBox.isSelected && endpoint.isNotEmpty() && !endpoint.startsWith("https://", ignoreCase = true)) {
                statusLabel.text = PcStrings.desktop("Translation endpoint must start with https://.")
                return@addActionListener
            }
            val selectedLang = (translationTargetCombo.selectedItem as? PcChatTranslationLanguage)?.code ?: "en"
            val currentCfg = AppConfig.load()
            currentCfg.copy(
                translationEnabled = translationEnabledBox.isSelected,
                translationAutoLocal = translationAutoLocalBox.isSelected,
                translationEndpointUrl = endpoint,
                translationTargetLanguage = selectedLang,
            ).save()
            val keyChars = translationApiKeyField.password
            val keyStr = String(keyChars).trim()
            keyChars.fill('\u0000')
            if (keyStr.isEmpty()) {
                PcHttpChatTranslationEngine.saveStoredApiKey("")
            } else if (!PcHttpChatTranslationEngine.saveStoredApiKey(keyStr)) {
                statusLabel.text = PcStrings.desktop("Saved translation settings (API key storage requires Windows DPAPI).")
                return@addActionListener
            }
            chatTranslationEngine.clearCache()
            statusLabel.text = PcStrings.desktop("Saved chat translation settings.")
        }
        preferenceSections += buildPreferenceSection(
            id = "chat_translation",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = PcStrings.desktop("Chat translation"),
            keywords = listOf("translate", "translation", "language", "https", "libretranslate", "local", "im"),
        ) {
            addRow(translationEnabledBox)
            addRow(translationAutoLocalBox)
            addRow(transEndpointRow)
            addRow(transTargetRow)
            addRow(transKeyRow)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(translationApplyButton) })
            addNote(PcStrings.desktop("Right-click any chat message to translate on demand. Translation responses are size-bounded over HTTPS and cached only in memory until disconnect."))
        }

        // ---- Chat and Privacy: Recording consent (U-67, mirror cycle 22) ----
        val recordingPrefs = AppConfig.load()
        recordingConsentBox.isSelected = toggleFromConsent(
            RecordingConsentStore.loadConsent(recordingPrefs.gridKey, recordingPrefs.username),
        )
        preferenceSections += buildPreferenceSection(
            id = "recording_consent",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = "Privacy (recording consent)",
            keywords = listOf("privacy", "recording", "consent", "voice", "transcript"),
        ) {
            addNote(RECORDING_CONSENT_SCOPE_LINE)
            addRow(recordingConsentBox)
            addNote("Saved for this account; pushed to the session at login. Other viewers can't see it yet — no distribution channel exists.")
        }

        // ---- Chat and Privacy: Bug reports (mirror cycle 64) ----
        val bugReportAccount = AppConfig.load()
        bugReportsBox.isSelected = bugReportAccount.bugReportsOn
        bugReportEndpointField.text = bugReportAccount.bugReportEndpoint
        val bugReportEndpointRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(PcStrings.desktop("Reports endpoint (blank = default):")))
            add(bugReportEndpointField)
        }
        val bugReportButtons = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(bugReportsApplyButton)
            add(bugReportManualButton)
        }
        bugReportsApplyButton.addActionListener { applyBugReportsSettingsFromUi() }
        bugReportManualButton.addActionListener { sendManualBugReport() }
        preferenceSections += buildPreferenceSection(
            id = "bug_reports",
            category = PcPreferenceCategory.CHAT_PRIVACY,
            title = "Bug reports (crash + error reporting)",
            keywords = listOf("bug", "crash", "error", "telemetry", "diagnostics", "report", "tinker"),
        ) {
            addRow(bugReportsBox)
            addRow(bugReportEndpointRow)
            addNote("Reports go to Tinker. The reports endpoint is not deployed yet — until it is, reports queue on-device in bug-reports/ and send at launch or login.")
            addRow(bugReportButtons)
        }

        // ---- Advanced and Cache: Disk cache (mirror cycle 75, C3) ----
        val cacheSection = PcCacheSettingsSection(cacheManager, scope = appScope) { msg -> statusLabel.text = msg }
        preferenceSections += buildPreferenceSection(
            id = "disk_cache",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "Cache — disk cache (streaming cache)",
            keywords = listOf("cache", "disk", "storage", "limit", "clear", "lru", "mb", "gb", "downloads", "textures"),
        ) {
            cacheSection.addRows(rowAdapter(), 0)
        }

        // ---- Advanced and Cache: Asset streaming (U-69, mirror cycle 28) ----
        preferenceSections += buildPreferenceSection(
            id = "asset_streaming",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "Asset streaming (U-69)",
            keywords = listOf("streaming", "asset", "queue", "bandwidth", "diagnostics", "on-demand"),
        ) {
            addNote(STREAMING_ON_DEMAND_HONEST_LIMIT)
            addNote("Diagnostics · 5020 shows the queue: counts live in the WinUI shell, the frame-budget and on-demand rows stay NOT CONNECTED until the U-69 base claims land. No rate, no ETA, no percentage anywhere.")
            addNote(STREAMING_NETWORK_POINTER_LINE)
            addNote("On-demand fetch (drag-drop / double-click) is contract-only in M2 — no drag handle, no fetch button. The M3 streaming pill reads \"STREAMING n pending\" and opens Diagnostics.")
            addNote("No file is written, no priority is computed here — the card displays the base's numbers; where the base has none yet, it says so.")
        }

        // ---- Advanced and Cache: Automation scripts / macros (U-59) ----
        val macroPrefs = MacroStore.loadSettings()
        macroLslBox.isSelected = macroPrefs.acceptLslCommands
        macroPrefixField.text = macroPrefs.commandPrefix
        macroLslPrefixField.text = macroPrefs.lslCommandPrefix
        macroScriptNameField.text = macroPrefs.automationScriptName
        macroMaxStepsSpinner.value = macroPrefs.maxStepsPerRun
        preferenceSections += buildPreferenceSection(
            id = "macros",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "Automation scripts (macros)",
            keywords = listOf("macro", "automation", "lua", "lsl", "script", "prefix", "llOwnerSay"),
        ) {
            addNote("Scripts are one command per line; the automation file runs once after login.")
            addRow(macroLslBox)
            addPair("Chat-bar / console prefix:", macroPrefixField)
            addPair("In-world (llOwnerSay) prefix:", macroLslPrefixField)
            addPair("Automation file name:", macroScriptNameField)
            addPair("Max steps per run:", macroMaxStepsSpinner)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(macroApplyButton) })
            addNote("Saved for this account; the LSL channel stays OFF unless you tick the box.")
        }

        // ---- Advanced and Cache: Text-only client mode (U-60) ----
        val textPrefs = AppConfig.load()
        textModeBox.isSelected = textPrefs.textMode
        noAssetFetchBox.isSelected = TextModeStore.loadSettings().noAssetFetch
        preferenceSections += buildPreferenceSection(
            id = "text_mode",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "Text-only client mode",
            keywords = listOf("text", "text-only", "headless", "no asset fetch", "bandwidth", "3d"),
        ) {
            addNote("Chat, IM, friends, groups, inventory, search and the object verbs — without the 3D view.")
            addRow(textModeBox)
            addRow(noAssetFetchBox)
            addRow(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(textModeApplyButton) })
            addNote("Text mode applies at your next login. The asset gate takes effect on the next fetch; the nearby list keeps flowing.")
        }

        // ---- Advanced and Cache: RLVa (RestrainedLove API, opt-in) ----
        rlvaEnabledBox.isSelected = AppConfig.load().rlvaEnabled
        rlvaEnabledBox.addActionListener {
            val enabled = rlvaEnabledBox.isSelected
            AppConfig.load().withRlvaEnabled(enabled).save()
            rlvaAdapter.setEnabled(enabled)
            refreshRlvaUiGates()
            statusLabel.text = if (enabled) "RLVa enabled." else "RLVa disabled and restrictions cleared."
        }
        rlvaOpenDialogButton.addActionListener { openRlvaStatusDialog() }
        val rlvaRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(rlvaEnabledBox)
            add(rlvaOpenDialogButton)
        }
        preferenceSections += buildPreferenceSection(
            id = "rlva",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "RLVa (RestrainedLove API)",
            keywords = listOf("rlva", "rlv", "restrainedlove", "restrictions", "emergency", "clear", "llOwnerSay"),
        ) {
            addRow(rlvaRow)
            addRow(rlvaStatusLabel)
            addNote("Off by default. When enabled, worn scripts can query #RLV outfits and apply camera, touch, vision, or panel restrictions. Emergency Clear All and Disable RLVa remain reachable at all times.")
        }

        // ---- Advanced and Cache: SLurl protocol handlers (HKCU) ----
        refreshProtocolStatus()
        protocolRegisterButton.addActionListener {
            protocolRegisterButton.isEnabled = false
            protocolUnregisterButton.isEnabled = false
            sessionScope.launch(Dispatchers.IO) {
                val res = runCatching { PcProtocolRegistrar.registerAll() }.getOrElse { e ->
                    AppLog.error("protocol ui register failed", e)
                    PcProtocolOpResult(
                        ok = false,
                        affectedSchemes = emptyList(),
                        message = "Failed to register protocol handlers.",
                    )
                }
                AppLog.info("protocol ui register: ${res.message}")
                runCatching { AppConfig.load().copy(protocolAutoRegisterDone = true).save() }
                val report = runCatching { PcProtocolRegistrar.inspectStatus() }.getOrNull()
                SwingUtilities.invokeLater {
                    applyProtocolStatusOnEdt(report, res.message)
                }
            }
        }
        protocolUnregisterButton.addActionListener {
            protocolRegisterButton.isEnabled = false
            protocolUnregisterButton.isEnabled = false
            sessionScope.launch(Dispatchers.IO) {
                val res = runCatching { PcProtocolRegistrar.unregisterOwned() }.getOrElse { e ->
                    AppLog.error("protocol ui unregister failed", e)
                    PcProtocolOpResult(
                        ok = false,
                        affectedSchemes = emptyList(),
                        message = "Failed to unregister protocol handlers.",
                    )
                }
                AppLog.info("protocol ui unregister: ${res.message}")
                runCatching { AppConfig.load().copy(protocolAutoRegisterDone = true).save() }
                val report = runCatching { PcProtocolRegistrar.inspectStatus() }.getOrNull()
                SwingUtilities.invokeLater {
                    applyProtocolStatusOnEdt(report, res.message)
                }
            }
        }
        val protocolButtonsRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(protocolRegisterButton)
            add(protocolUnregisterButton)
        }
        preferenceSections += buildPreferenceSection(
            id = "protocol_handlers",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = "SLurl protocol handlers (secondlife://, sl://, hop://)",
            keywords = listOf("slurl", "protocol", "secondlife", "sl", "hop", "hkcu", "browser", "link", "handler", "register", "unregister"),
        ) {
            addRow(protocolStatusLabel)
            addRow(protocolButtonsRow)
            addNote("Registers secondlife://, sl://, and hop:// under your Windows user account (HKCU\\Software\\Classes) with no administrator rights required. Clicking a browser link forwards it to this window; in-session teleports always ask for confirmation first.")
        }

        // ---- Advanced and Cache: Backup, Restore & Reset (Android parity) ----
        fun reloadPreferencesAfterBackup(updated: AppConfig, affected: Set<PcSettingsCategory>) {
            val applyOnEdt = {
                // Appearance & UI
                if (PcSettingsCategory.APPEARANCE_UI in affected) {
                    val pal = PcPalettes.byKey(updated.paletteKey)
                    val lay = PcLayoutPacks.byKey(updated.layoutKey)
                    suppressAppearanceComboSync = true
                    try {
                        val pIdx = PcPalettes.ALL.indexOfFirst { it.key == pal.key }.coerceAtLeast(0)
                        val lIdx = PcLayoutPacks.ALL.indexOfFirst { it.key == lay.key }.coerceAtLeast(0)
                        if (paletteCombo.selectedIndex != pIdx) paletteCombo.selectedIndex = pIdx
                        if (layoutCombo.selectedIndex != lIdx) layoutCombo.selectedIndex = lIdx
                    } finally {
                        suppressAppearanceComboSync = false
                    }
                    packSubtitleLabel.text = lay.subtitle
                    dockedLayoutBox.isSelected = updated.dockedLayoutEnabled
                    confirmSessionExitBox.isSelected = updated.confirmSessionExit
                    dockedWindow?.let { d ->
                        if (lay.key != d.state.packKey) {
                            dockedLayoutSaver?.flush()
                            d.switchPack(lay.key, pal.key)
                        }
                        d.setCrtEffectsEnabled(updated.crtEffectsEnabled)
                    }
                    PcTheme.apply(pal.key, lay.key, updated.activeCustomTheme())
                    PcTheme.applyTo(frame)
                }

                // Graphics & Phototools
                if (PcSettingsCategory.GRAPHICS_PHOTOTOOLS in affected) {
                    syncGraphicsSectionFromConfig(updated)
                    disableCameraConstraintsBox.isSelected = updated.disableCameraConstraints
                    adaptiveQualityBox.isSelected = updated.adaptiveQualityEnabled
                    lodFactorSlider.value = (updated.renderVolumeLodFactor * 100).toInt().coerceIn(1, 400)
                    lodFactorValueLabel.text = LodUi.formatLodFactor(updated.renderVolumeLodFactor)
                    drawDistanceSlider.value = updated.drawDistance.coerceIn(16, 512)
                    drawDistanceValueLabel.text = "${updated.drawDistance} m"
                    showLodDebugBox.isSelected = updated.showLodDebug
                    showRenderStatsBox.isSelected = updated.showRenderStats
                    for ((i, entry) in SHADOW_DETAIL_LEVELS.withIndex()) {
                        if (i < shadowDetailButtons.size) {
                            shadowDetailButtons[i].isSelected = updated.shadowDetail == entry.first
                        }
                    }
                    glowOnBox.isSelected = updated.glowOn
                    showHudBox.isSelected = updated.showHudAttachments
                    animeshLeftClickBox.isSelected = updated.animeshAllowLeftClick
                    animeshOffsetSpinner.value = updated.animeshMaxLegalOffset.toDouble()
                    animeshSizeSpinner.value = updated.animeshMaxLegalSize.toDouble()
                    animeshDebugBox.isSelected = updated.animeshDebug
                    view3d?.applyLodSettings(updated.toLodSettings())
                    view3d?.applyShadowDetail(updated.shadowDetail)
                    view3d?.applyGlowOn(updated.glowOn)
                    view3d?.applyRenderSettings(updated.toRenderSettings())
                    view3d?.applyShowHudAttachments(updated.showHudAttachments)
                    view3d?.applyRenderStatsOverlay(updated.showRenderStats, updated.showRenderStats)
                    session.setAnimeshSettings(updated.toAnimeshSettings())
                }

                // Controls & Audio
                if (PcSettingsCategory.CONTROLS_AUDIO in affected) {
                    applyAudioMixerState(updated.toAudioMixerState(), commitPersist = false)
                    mediaAutoPlayBox.isSelected = updated.mediaAutoPlayEnable
                    mediaTentativeBox.isSelected = updated.mediaTentativeAutoPlay
                    parcelMusicEnabledBox.isSelected = updated.parcelMusicEnabled
                    parcelMediaEnabledBox.isSelected = updated.parcelMediaEnabled
                    sharedMediaEnabledBox.isSelected = updated.sharedMediaEnabled
                    disableCameraConstraintsBox.isSelected = updated.disableCameraConstraints
                    view3d?.applyDisableCameraConstraints(updated.disableCameraConstraints)
                    val style = updated.toMovementControlStyle()
                    val jMode = updated.toJoystickHorizontalMode()
                    movementStyleBox.selectedIndex = if (style == PcMovementControlStyle.JOYSTICK) 1 else 0
                    joystickModeBox.selectedIndex = if (jMode == PcJoystickHorizontalMode.STRAFE) 1 else 0
                    joystickModeBox.isEnabled = movementStyleBox.selectedIndex == 1
                    view3d?.applyMovementSettings(style, jMode)
                    val gp = updated.toGameControlSettings()
                    gamepadEnableBox.isSelected = gp.enabled
                    gamepadSensitivitySlider.value = (gp.sensitivity * 10).toInt().coerceIn(5, 20)
                    gamepadDeadZoneSlider.value = gp.deadZones.firstOrNull() ?: 2048
                    gamepadInvertLeftYBox.isSelected = gp.invertMask and (1 shl 1) != 0
                    gamepadInvertRightYBox.isSelected = gp.invertMask and (1 shl 3) != 0
                    gamepadModeBox.selectedIndex = when (gp.mode) {
                        app.linkpoint.core.input.GameControlMode.MOUSELOOK -> 1
                        app.linkpoint.core.input.GameControlMode.FLYCAM -> 2
                        app.linkpoint.core.input.GameControlMode.CURSOR -> 3
                        else -> 0
                    }
                    gamepadSendBox.isSelected = gp.sendToServer
                    gamepadRumbleTeleportBox.isSelected = gp.rumbleTeleport
                    gamepadRumbleImBox.isSelected = gp.rumbleIm
                    gamepadRumbleCollisionBox.isSelected = gp.rumbleCollision
                    gameControlBridge?.applySettings(gp)
                    gameControlBridge?.mappingConfig = updated.toGamepadMappingConfig()
                    val cmdText = CmdLineStore.readText(gridKey, updated.username)
                    if (cmdText != null) session.loadCmdLineSettings(cmdText)
                    cmdLineBox.isSelected = CmdLineStore.loadSettings(gridKey, updated.username).enabled
                }

                // Social & AO
                if (PcSettingsCategory.SOCIAL_AO in affected) {
                    alertPrefs = PcAlertPrefs.fromConfig(updated)
                    alertImBox.isSelected = updated.alertImEnabled
                    alertGroupBox.isSelected = updated.alertGroupEnabled
                    alertOfferBox.isSelected = updated.alertOfferEnabled
                    alertFriendOnlineBox.isSelected = updated.alertFriendOnlineEnabled
                    alertToastsBox.isSelected = updated.alertToastsEnabled
                    alertSoundsBox.isSelected = updated.alertSoundsEnabled
                    alertTaskbarFlashBox.isSelected = updated.alertTaskbarFlashEnabled
                    val omniText = OmnifilterStore.readText(gridKey, updated.username)
                    if (omniText != null) session.loadOmnifilterSettings(omniText)
                    omnifilterBox.isSelected = OmnifilterStore.loadSettings(gridKey, updated.username).enabled
                    AssetBlacklistStore.loadInto(session, gridKey, updated.username)
                }

                // Advanced & Storage
                if (PcSettingsCategory.ADVANCED_STORAGE in affected) {
                    val reloadedMacros = MacroStore.loadSettings()
                    macroLslBox.isSelected = reloadedMacros.acceptLslCommands
                    macroPrefixField.text = reloadedMacros.commandPrefix
                    macroLslPrefixField.text = reloadedMacros.lslCommandPrefix
                    macroScriptNameField.text = reloadedMacros.automationScriptName
                    macroMaxStepsSpinner.value = reloadedMacros.maxStepsPerRun
                    textModeBox.isSelected = updated.textMode
                    noAssetFetchBox.isSelected = TextModeStore.loadSettings().noAssetFetch
                    bugReportsBox.isSelected = updated.bugReportsOn
                    bugReportEndpointField.text = updated.bugReportEndpoint
                }
            }
            if (SwingUtilities.isEventDispatchThread()) {
                applyOnEdt()
            } else {
                SwingUtilities.invokeLater(applyOnEdt)
            }
        }
        val settingsBackupService = PcSettingsBackupService(
            onReloadLiveState = { updated, affected -> reloadPreferencesAfterBackup(updated, affected) },
        )
        val settingsBackupPanel = PcSettingsBackupPanel(
            service = settingsBackupService,
            parentComponentProvider = { frame },
            onStatus = { msg -> statusLabel.text = msg },
        )
        preferenceSections += buildPreferenceSection(
            id = "settings_backup_restore_reset",
            category = PcPreferenceCategory.ADVANCED_CACHE,
            title = PcStrings.desktop("Backup, Restore & Reset"),
            keywords = PcSettingsBackupPanel.SECTION_KEYWORDS,
        ) {
            addNote(PcStrings.desktop("Export preferences to JSON, migrate settings between Linkpoint Android and Linkpoint PC, or reset selected categories with one-click Undo."))
            addRow(settingsBackupPanel)
        }

        val settingsTab = PcPreferencesPanel(preferenceSections)

        // ---- Automation Hub tab: Quick Routines, Automation Rules & /lua console ---
        val macroConsole = MacroConsolePanel(session, appScope) { msg -> statusLabel.text = msg }
        macroConsolePanel = macroConsole
        val automationAccount = AppConfig.load()
        val automationExecutor = PcSessionAutomationExecutor(
            session = session,
            quickPrefsHostProvider = { quickPrefsHostRef },
            teleportNavProvider = { teleportNav },
            aoHostProvider = { pcAoHost },
            outfitsSessionProvider = { outfitsAdapter },
            rlvaStatusSummaryProvider = {
                if (rlvaAdapter.enabled) "RLVa active" else "RLVa inactive"
            },
        )
        val routineRunner = QuickRoutineRunner(
            policy = automationPolicy,
            executor = automationExecutor,
        )
        quickRoutineRunner = routineRunner
        val initialCustomRoutines = PcAutomationStore.loadCustomRoutines(
            automationAccount.gridKey,
            automationAccount.username,
        )
        val initialRules = PcAutomationStore.loadRules(
            automationAccount.gridKey,
            automationAccount.username,
        )
        val ruleEngine = AutomationRuleEngine(
            runner = routineRunner,
            policy = automationPolicy,
            scope = sessionScope,
            rulesProvider = { automationHubPanel?.currentRules() ?: initialRules },
            routinesProvider = { automationHubPanel?.allRoutines() ?: BuiltInRoutines.ALL },
        )
        automationRuleEngine = ruleEngine
        val automationHub = PcAutomationHubPanel(
            runner = routineRunner,
            policy = automationPolicy,
            ruleEngine = ruleEngine,
            macroConsole = macroConsole,
            scope = sessionScope,
            initialCustomRoutines = initialCustomRoutines,
            initialRules = initialRules,
            onSaveCustomRoutines = { routines ->
                PcAutomationStore.saveCustomRoutines(
                    routines,
                    automationAccount.gridKey,
                    automationAccount.username,
                )
            },
            onSaveRules = { rules ->
                PcAutomationStore.saveRules(
                    rules,
                    automationAccount.gridKey,
                    automationAccount.username,
                )
            },
            onStatus = { msg -> statusLabel.text = msg },
        )
        automationHubPanel = automationHub
        publishAutomationSnapshot = {
            val cfg = AppConfig.load()
            ruleEngine.onContextChanged(
                AutomationContextSnapshot(
                    regionName = session.region.value?.name,
                    parcelName = session.parcel.value?.name,
                    gridScope = cfg.gridKey,
                    batterySaverActive = cfg.batterySaverEnabled,
                    thermalThrottlingActive = false,
                    appInForeground = windowFocused,
                ),
            )
        }
        publishAutomationSnapshot()

        // ---- Text mode tab: the U-60 verb UI ------------------------------------
        // The bridge app's text-mode panel (touch/grab, landmarks,
        // gestures/animations). The WinUI 3 text-mode window (spec
        // §1) translates this tab into its six-tab + two-menu shape;
        // this panel is the parity reference, not a second text shell.
        val textMode = TextModePanel(session, appScope, rlvaGates = rlvaAdapter) { msg -> statusLabel.text = msg }
        textModePanel = textMode

        // ---- 3D view tab ------------------------------------------------------------
        // Guarded (M5.1): constructing the panel creates its LWJGL canvas,
        // whose platform class loads the LWJGL native library during class
        // initialisation — on this thread, while the window is being built.
        // If that load ever fails on a given machine, the tab degrades to a
        // note and the rest of the session window still opens, instead of
        // the failure escaping show() and taking the whole login with it.
        val panel3d = guarded("3D view") {
            View3DPanel(
                session = session,
                http = http,
                scope = appScope,
                mediaPlayback = mediaPlayback,
                environmentOverride = { nowSec -> eepController.sampleOverride(nowSec) },
                sharedTextureFetcher = sharedTextureFetcher,
                textureHttp = textureCachingHttp,
                sculptHttp = sculptCachingHttp,
                meshDiskCache = cacheManager.meshesAssets,
                selectionModel = objectSelectionModel,
                onEditObject = { localId ->
                    objectSelectionModel.selectSingle(localId)
                    objectsTabbedPane?.selectedIndex = 1
                    buildStudioPanel?.selectTab(BuildStudioTab.OBJECT)
                    selectSessionPanel("objects")
                },
                onBuyObject = { localId, fullId ->
                    openObjectBuyDialog(localId, fullId)
                },
            )
        }
        if (panel3d != null) {
            val panel3dConfig = AppConfig.load()
            view3d = panel3d
            panel3d.rlvaGates = rlvaAdapter
            panel3d.syncRlvaState()
            panel3d.onFpsSample = { fps -> onAdaptiveFpsSample(fps) }
            panel3d.hasSharedMedia = { fullId ->
                sharedMediaEnabled && PcSharedMediaLogic.listMediaFaces(mediaTracker, fullId).isNotEmpty()
            }
            panel3d.onOpenSharedMedia = { fullId, face ->
                SwingUtilities.invokeLater { openSharedMediaSheet(fullId, face) }
            }
            panel3d.onContinueIn2DMode = {
                selectSessionPanel("chat")
            }
            armAdaptiveQuality(panel3dConfig)
            // Mesh LOD (design §6, mirror cycle 14): the stored LOD
            // values apply to the fresh renderer before the first
            // frame, so a returning user's factor/distance/overlay
            // state is live from login, not only after Apply.
            panel3d.applyLodSettings(panel3dConfig.toLodSettings())
            // Shadow detail (design §6, E-3 spot shadows, mirror
            // cycle 25): the stored level applies to the fresh
            // renderer before the first frame, so a returning user's
            // level is live from login, not only after Apply.
            panel3d.applyShadowDetail(panel3dConfig.shadowDetail)
            // Glow / bloom (design §6, E-5, mirror cycle 45): the
            // stored flag applies to the fresh renderer before the
            // first frame, so a returning user's glow state is live
            // from login, not only after Apply.
            panel3d.applyGlowOn(panel3dConfig.glowOn)
            panel3d.applyDisableCameraConstraints(panel3dConfig.disableCameraConstraints)
            // Render settings (design §6, mirror cycle 116): the stored
            // graphics values apply to the fresh renderer before the
            // first frame, so a returning user's object budget, vsync
            // mode and battery-saver state are live from login, not
            // only after Apply.
            panel3d.applyRenderSettings(panel3dConfig.toRenderSettings())
            // HUD attachments (HUD contract §7): the stored switch
            // applies to the fresh renderer before the first frame.
            panel3d.applyShowHudAttachments(panel3dConfig.showHudAttachments)
            // Movement preferences (mirror cycle 338): the stored
            // style/mode apply to the fresh 3D view before the first
            // frame, so a returning user's joystick shows from login,
            // not only after Apply.
            panel3d.applyMovementSettings(
                panel3dConfig.toMovementControlStyle(),
                panel3dConfig.toJoystickHorizontalMode(),
            )
            // Client-side AO (mirror cycle 339): the toolbar chip
            // raises the AO panel (docked: raisePanel; tabbed: select
            // the tab), and the joystick dispatch + 1 s ticker feed
            // the host's locomotion evaluate.
            panel3d.onAoChipClick = {
                unifiedAoPanel?.selectEngine(PcAoEngineMode.CLIENT_SIDE)
                selectSessionPanel("animation_override")
            }
            panel3d.onAoEvaluate = { locomotion -> pcAoHost?.evaluate(locomotion, System.currentTimeMillis()) }
            // Quick-Prefs drawer (mirror cycle 344 — Android's
            // QuickPrefsDrawer, a60b1d1c blob ace465e8): the toolbar
            // Quick chip raises this panel (docked: raisePanel;
            // tabbed: select the tab), mirroring the AO chip above.
            // The host wires each row to its live source — presence
            // via the cycle-343 host, movement via the cycle-338
            // keys + applyMovementSettings, camera via this view's
            // orbit camera, graphics via AppConfig + the live render
            // applies. Rows the base cannot serve (Always Run /
            // Flight / Hover / Sky / Mouselook) are disabled on the
            // panel with the reason (see PcQuickPrefs.kt) — the host
            // has no methods for them.
            val quickPrefsHost = object : PcQuickPrefsHost {
                override val presenceStatus: PcPresenceStatus
                    get() = pcPresenceHost?.status ?: PcPresenceStatus.ONLINE
                override fun setPresenceStatus(status: PcPresenceStatus) {
                    pcPresenceHost?.setPresenceStatus(status)
                }
                override val movementStyle: PcMovementControlStyle
                    get() = AppConfig.load().toMovementControlStyle()
                override fun setMovementControlStyle(style: PcMovementControlStyle) {
                    val account = AppConfig.load()
                    account.copy(movementControlStyleKey = style.name).save()
                    view3d?.applyMovementSettings(style, account.toJoystickHorizontalMode())
                }
                override val joystickMode: PcJoystickHorizontalMode
                    get() = AppConfig.load().toJoystickHorizontalMode()
                override fun setJoystickHorizontalMode(mode: PcJoystickHorizontalMode) {
                    val account = AppConfig.load()
                    account.copy(joystickHorizontalModeKey = mode.name).save()
                    view3d?.applyMovementSettings(account.toMovementControlStyle(), mode)
                }
                override fun applyCameraPreset(preset: PcQuickCameraPreset) {
                    val view = view3d ?: return
                    val current = PcQuickCameraState(view.camera.yaw, view.camera.pitch, view.camera.distance)
                    val next = pcQuickCameraPresetState(current, preset) ?: return
                    view.camera.applyQuickCameraState(next)
                }
                override fun resetCamera() {
                    val view = view3d ?: return
                    val current = PcQuickCameraState(view.camera.yaw, view.camera.pitch, view.camera.distance)
                    view.camera.applyQuickCameraState(pcQuickCameraResetState(current))
                }
                override val drawDistanceMeters: Int
                    get() = AppConfig.load().drawDistance
                override fun setDrawDistanceMeters(meters: Int) {
                    val clamped = LodUi.clampDrawDistance(meters)
                    AppConfig.load().copy(drawDistance = clamped).save()
                    view3d?.applyDrawDistanceMeters(clamped.toFloat())
                    SwingUtilities.invokeLater {
                        drawDistanceSlider.value = clamped
                        drawDistanceValueLabel.text = "$clamped m"
                    }
                }
                override val renderVolumeLodFactor: Float
                    get() = AppConfig.load().renderVolumeLodFactor
                override fun setRenderVolumeLodFactor(factor: Float) {
                    val clamped = LodUi.clampLodFactor(factor)
                    val saved = AppConfig.load().copy(renderVolumeLodFactor = clamped)
                    saved.save()
                    view3d?.applyLodSettings(saved.toLodSettings())
                    SwingUtilities.invokeLater {
                        lodFactorSlider.value = kotlin.math.round(clamped * 100f).toInt().coerceIn(1, 400)
                        lodFactorValueLabel.text = LodUi.formatLodFactor(clamped)
                    }
                }
                override val maxAvatarComplexity: Int
                    get() = AppConfig.load().maxAvatarComplexity
                override fun setMaxAvatarComplexity(arc: Int) {
                    AppConfig.load().copy(maxAvatarComplexity = pcClampMaxComplexity(arc)).save()
                }
                override val glowOn: Boolean
                    get() = AppConfig.load().glowOn
                override fun setGlowOn(on: Boolean) {
                    AppConfig.load().copy(glowOn = on).save()
                    view3d?.applyGlowOn(on)
                }
                override val batterySaverEnabled: Boolean
                    get() = AppConfig.load().batterySaverEnabled
                override fun setBatterySaverEnabled(on: Boolean) {
                    AppConfig.load().copy(batterySaverEnabled = on).save()
                    view3d?.applyRenderSettings(AppConfig.load().toRenderSettings())
                    publishAutomationSnapshot()
                }
                override val disableCameraConstraints: Boolean
                    get() = AppConfig.load().disableCameraConstraints
                override fun setDisableCameraConstraints(disabled: Boolean) {
                    applyDisableCameraConstraintsSetting(disabled)
                }
                override val canSetEnvironment: Boolean
                    get() = rlvaAdapter.canSetEnvironment()
                override val activeSkyPreset: PcQuickSkyPreset
                    get() = PcQuickSkyPreset.entries.firstOrNull {
                        it.label.equals(eepController.activePresetLabel.value, ignoreCase = true)
                    } ?: PcQuickSkyPreset.REGION
                override fun applySkyPreset(preset: PcQuickSkyPreset) {
                    eepController.applyQuickSkyPreset(preset)
                    eepStudioPanel?.refresh()
                    myEnvironmentsPanel?.refresh()
                }
                override fun openMyEnvironments() {
                    openMyEnvironmentsDialog()
                }
                override fun openEepStudio() {
                    openEepStudioDialog()
                }
            }
            quickPrefsHostRef = quickPrefsHost
            val quickPrefs = PcQuickPrefsPanel(
                host = quickPrefsHost,
                onStatus = { msg -> statusLabel.text = msg },
                quickRoutinesHost = automationHub,
            )
            pcQuickPrefsPanel = quickPrefs
            panel3d.onQuickPrefsChipClick = { selectSessionPanel("quick_prefs") }
            // Mirror cycle 347, W5/W8 (WorldScreen chrome): the
            // Voice chip raises the Voice panel and the Tools chip's
            // menu entries raise their tabs — the same docked /
            // tabbed pattern as the AO and Quick chips above, resolved
            // through the W8 mount table (PcWorldDrawerMounts /
            // PcWorldToolsMenu). The Cam cluster's hover chip reads
            // the Quick-Prefs hover value through this provider.
            panel3d.onVoiceChipClick = { selectSessionPanel("voice") }
            panel3d.onToolsMenuEntry = { entry ->
                when (entry.id) {
                    "rlva" -> openRlvaStatusDialog()
                    "my_environments" -> openMyEnvironmentsDialog()
                    "eep_studio" -> openEepStudioDialog()
                    else -> {
                        val registryId = entry.dockedRegistryId
                        if (registryId == "snapshot") {
                            openSnapshotFloater()
                        } else if (registryId != null) {
                            selectSessionPanel(registryId)
                        }
                    }
                }
            }
            panel3d.onSnapshotClick = { openSnapshotFloater() }
            panel3d.onAvatarHealthClick = { selectSessionPanel("avatar_health") }
            panel3d.onToggleRenderStats = { toggleRenderStatsFromUi() }
            panel3d.applyRenderStatsOverlay(panel3dConfig.showRenderStats, perfMonitor = false)
            panel3d.hoverHeightMetersProvider = { pcQuickPrefsPanel?.currentHoverHeightMeters() ?: 0f }
            // Mirror cycle 347, W6: the pad style toggle swaps DPAD
            // ↔ JOYSTICK — the same save + apply path as the
            // QuickPrefs host's setMovementControlStyle above (the
            // apply resets the joystick state to NEUTRAL on every
            // change, the cycle-346 §10.5 stale-stick fix).
            panel3d.onMovementStyleToggle = { style ->
                val account = AppConfig.load()
                account.copy(movementControlStyleKey = style.name).save()
                view3d?.applyMovementSettings(style, account.toJoystickHorizontalMode())
            }
            panel3d.onFocusChat = {
                view3d?.setTextInputFocused(true)
                sayField.requestFocusInWindow()
            }
            panel3d.onToggleVoiceMute = {
                val muted = voicePanel?.toggleMicMute() ?: false
                statusLabel.text = if (muted) "Voice microphone muted." else "Voice microphone unmuted."
            }
            panel3d.onToggleHud = {
                val next = !showHudBox.isSelected
                showHudBox.isSelected = next
                applyShowHudFromUi()
            }
            panel3d.onStatusMessage = { msg ->
                SwingUtilities.invokeLater { statusLabel.text = msg }
            }
            panel3d.onPayObject = { localId, fullId, cachedProps ->
                openPayDialogForObject(localId, fullId, cachedProps)
            }
            panel3d.onEditMaterials = { fullId ->
                openMaterialEditorForObject(fullId)
            }
            panel3d.onInspectObject = { selected ->
                openInspectDialogForObject(selected)
            }
            panel3d.onBlacklistAsset = { assetId ->
                blacklistAssetAndSync(assetId)
            }
            panel3d.onObjectVisibilityChanged = {
                syncObjectVisibilityPanels()
            }
            panel3d.start()
        }

        // ---- Camera tab: U-61 preset picker + LEAP read-out -----------------
        // The bridge app's camera panel (preset picker, custom save/apply/
        // delete/reset, LEAP getCamera read-out). Applying a preset drives
        // the 3D view above through View3DPanel.applyCameraState when the
        // view started; when it did not (guarded tab), the drive is a
        // no-op and the preset still applies in the session. The WinUI 3
        // camera floater + FoV slider translate this tab later; this panel
        // is the parity reference, not a second camera shell.
        val cameraPanel = CameraPanel(
            session,
            onCameraApplied = { state -> view3d?.applyCameraState(state) },
            onModeSelected = { mode -> view3d?.setCameraMode(mode) },
            onStatus = { msg -> statusLabel.text = msg },
            initialDisableCameraConstraints = AppConfig.load().disableCameraConstraints,
            onDisableCameraConstraintsChanged = { disabled -> applyDisableCameraConstraintsSetting(disabled) },
        )
        cameraPanelRef = cameraPanel
        view3d?.onCameraModeChanged = { cameraPanel.refreshCameraMode() }

        // ---- Sound (M4 Phase A) + 7-channel audio mixer + unified OpenAL parcel audio ----
        val prefs = AppConfig.load()
        audioMixerState = prefs.toAudioMixerState()
        val soundFetcher = sharedSoundFetcher
        val backend = OpenAlSoundBackend(
            soundFetcher,
            initialOutputDevice = prefs.outputDevice.takeIf { it.isNotBlank() },
            categoryGain = { cat ->
                when (cat) {
                    SoundCategory.SOUNDS -> audioMixerState.categoryRelativeGain(AudioChannel.SOUNDS)
                    SoundCategory.AMBIENT -> audioMixerState.categoryRelativeGain(AudioChannel.AMBIENT)
                    SoundCategory.UI -> audioMixerState.effectiveGain(AudioChannel.UI)
                    SoundCategory.PREVIEW -> audioMixerState.effectiveGain(AudioChannel.MASTER)
                }
            },
        )
        val scene = SoundScene(backend, soundFetcher)
        backend.onFinished = { ch -> scene.onChannelFinished(ch) }
        val parcelAudio = PcParcelAudioPlayer(
            scope = sessionScope,
            musicBackend = OpenAlStreamMediaBackend(backend),
            mediaBackend = OpenAlStreamMediaBackend(backend),
            initialCustomUrl = prefs.customMusicUrl,
            initialMusicEnabled = prefs.parcelMusicEnabled,
            initialMusicVolume = prefs.parcelMusicVolume,
            initialMediaEnabled = prefs.parcelMediaEnabled,
            initialMediaVolume = prefs.parcelMediaVolume,
        )
        soundBackend = backend
        soundScene = scene
        parcelAudioPlayer = parcelAudio
        audioMixerPopover = AudioMixerPopover(audioMixerState) { next, commitPersist ->
            applyAudioMixerState(next, commitPersist)
        }
        applyAudioMixerState(audioMixerState, commitPersist = false)
        updateMusicUi(parcelAudio.toMusicSnapshot())

        // ---- Voice tab (M4 Phase B, engine wired in M5, deferred in M5.1) ---------------
        // The panel is built WITHOUT an engine. The engine — the app's half
        // of the core's voice stack — is installed only after this window
        // is up and the session is connecting (scheduleVoiceEngineInstall,
        // below), so nothing voice-related is constructed or class-loaded
        // on the login path at all. Until the install lands, the panel
        // honestly reports that no engine is installed; if the install
        // fails, voice stays disabled with a visible note and the session
        // is unaffected. gridKey feeds the core's STUN defaults, which are
        // Second Life hosts, so only the Linden grids pass theirs through.
        val voice = VoicePanel(
            session,
            null,
            prefs.inputDevice.takeIf { it.isNotBlank() },
            prefs.outputDevice.takeIf { it.isNotBlank() },
        ) { input, output ->
            AppConfig.load().copy(inputDevice = input ?: "", outputDevice = output ?: "").save()
            soundBackend?.setOutputDevice(output?.takeIf { it.isNotBlank() })
            voiceEngine?.applyDeviceChoices()
        }
        voicePanel = voice

        // ---- O4 new-code panels (pass 3) ------------------------------------------
        // The eight panels that had no docked presence: built once here
        // and handed to the docked adapter as builders below. Notices
        // re-parents the Groups tab's notices section (the adapter's
        // established re-parent pattern); Cache hosts a second
        // PcCacheSettingsSection over the same manager; the rest are
        // PcInfoPanel/PcTeleportPanel over live session surfaces.
        val diagnosticsPanel = PcInfoPanel {
            val cfg = AppConfig.load()
            val streamingSnapshot = StreamingSnapshot(
                texturesPending = 0,
                meshesPending = 0,
                materialsPending = 0,
                sculptsPending = 0,
                bytesDownloadedSession = 0L,
                topWaiting = null,
                budgetMs = null,
                budgetOverrunsSession = 0,
                onDemandInFlight = 0,
                onDemandCap = onDemandCap(TEXTURE_GATE_SLOTS),
                noAssetFetch = cfg.textMode,
                hasArrived = false,
            )
            diagnosticsSummaryLines(
                version = LINKPOINT_PC_VERSION,
                gridKey = gridKey,
                regionName = session.region.value?.name ?: "",
                pendingReports = BugReports.pendingCount(),
                pendingCrashes = BugReports.pendingCrashCount(),
                cacheLimitMb = cfg.cacheTotalLimitMb,
                logFileName = AppLog.file.name,
                logBytes = runCatching { AppLog.file.length() }.getOrDefault(0L),
            ) +
                "Render settings: ${formatRenderSettingsSummary(session.renderSettings.value)}" +
                streamingDiagnosticsLines(streamingSnapshot, StreamingCapabilities.m2())
        }
        val teleportPanelComp = PcTeleportPanel(
            coordinator = navCoordinator,
            currentRegion = { session.region.value?.name ?: "" },
            landmarksProvider = { runCatching { session.landmarks() }.getOrNull().orEmpty() },
            onStatus = { msg -> statusLabel.text = msg },
            session = session,
            dirClient = dirPlacesClient,
            inventoryProvider = { session.inventory.value },
            libraryRootIdProvider = {
                val rawLib = loginResult.raw["inventory-lib-root"]
                val idStr = when (rawLib) {
                    is List<*> -> (rawLib.firstOrNull() as? Map<*, *>)?.get("folder_id")?.toString()
                    is Map<*, *> -> rawLib["folder_id"]?.toString()
                    else -> rawLib?.toString()
                }
                idStr?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            },
            canMutateInventory = { rlvaAdapter.canOpenInventory() },
            webViewStorage = webViewStorage,
            gridKey = gridKey,
            gridLabel = Grid.byKey(gridKey).label,
            loginRaw = loginResult.raw,
        )
        teleportPanel = teleportPanelComp
        val inventoryGated = PcRlvaLockedPanelHost(
            content = inventory,
            lockedTitle = PcStrings.desktop(PcRlvaEngine.INVENTORY_LOCKED_TITLE),
            lockedMessage = PcStrings.desktop(PcRlvaEngine.INVENTORY_LOCKED_MESSAGE),
            onEmergencyClear = { emergencyClearRlva() },
            onDisableRlva = { disableRlvaFromUi() },
        )
        inventoryLockHost = inventoryGated
        val worldMapGated = PcRlvaLockedPanelHost(
            content = teleportPanelComp,
            lockedTitle = PcStrings.desktop(PcRlvaEngine.WORLD_MAP_LOCKED_TITLE),
            lockedMessage = PcStrings.desktop(PcRlvaEngine.WORLD_MAP_LOCKED_MESSAGE),
            onEmergencyClear = { emergencyClearRlva() },
            onDisableRlva = { disableRlvaFromUi() },
        )
        worldMapLockHost = worldMapGated
        rlvaAdapter.addListener { SwingUtilities.invokeLater { refreshRlvaUiGates() } }
        refreshRlvaUiGates()
        val cachePanelComp = JPanel(java.awt.BorderLayout()).also { host ->
            val section = PcCacheSettingsSection(cacheManager, scope = appScope) { msg -> statusLabel.text = msg }
            val rows = JPanel()
            rows.layout = javax.swing.BoxLayout(rows, javax.swing.BoxLayout.Y_AXIS)
            section.addRows({ _, comp -> rows.add(comp) }, 0)
            section.refreshFromConfig()
            host.add(rows, java.awt.BorderLayout.CENTER)
        }
        val nearbyObjectsPanel = PcObjectsPanel(
            session = session,
            scope = appScope,
            selectionModel = objectSelectionModel,
            gridKey = gridKey,
            username = AppConfig.load().username,
            onFocusCamera = { worldPos, label ->
                val v = view3d
                if (v != null) {
                    v.focusOnPoint(worldPos, label)
                    selectSessionPanel("view3d")
                } else {
                    statusLabel.text = "3D view is unavailable — cannot focus camera on $label."
                }
            },
            onPayObject = { localId, fullId, cachedProps ->
                openPayDialogForObject(localId, fullId, cachedProps)
            },
            onInspectObject = { selected ->
                openInspectDialogForObject(selected)
            },
            onEditMaterials = { fullId ->
                openMaterialEditorForObject(fullId)
            },
            onVisibilityChanged = {
                syncObjectVisibilityPanels()
            },
            onStatus = { msg ->
                SwingUtilities.invokeLater { statusLabel.text = msg }
            },
            mediaTracker = mediaTracker,
            onOpenSharedMedia = { fullId, face -> openSharedMediaSheet(fullId, face) },
        )
        objectsPanelRef = nearbyObjectsPanel
        val studioPanel = BuildStudioPanel(
            session = session,
            scope = appScope,
            selectionModel = objectSelectionModel,
            onStatus = { msg -> statusLabel.text = msg },
            onOpenMaterialEditor = { selectSessionPanel("material_editor") },
            onOpenScriptEditor = { title, itemId, objectId, assetId ->
                openScriptEditorTab(title, itemId, objectId, assetId)
            },
            onBuyObject = { localId, fullId ->
                openObjectBuyDialog(localId, fullId)
            },
        ).also { buildStudioPanel = it }
        val objectsPanel = JTabbedPane().apply {
            addTab(PcStrings.desktop("Objects"), nearbyObjectsPanel)
            addTab(PcStrings.desktop("Build Studio"), studioPanel)
        }.also { objectsTabbedPane = it }
        val liveAudioPanel = PcParcelPanel(
            parcelProvider = { session.parcel.value },
            regionProvider = { session.region.value?.name ?: "" },
            musicSnapshotProvider = { parcelAudioPlayer?.toMusicSnapshot() ?: ParcelMusicSnapshot() },
            onPlayMusic = { _ ->
                if (audioMixerState.musicMuted) {
                    applyAudioMixerState(audioMixerState.withMuted(AudioChannel.MUSIC, false), commitPersist = true)
                }
                parcelAudioPlayer?.playMusic()
            },
            onStopMusic = { parcelAudioPlayer?.stopMusic() },
            onStatus = { msg -> statusLabel.text = msg },
            audioPlayer = parcelAudioPlayer,
            onCustomUrlSaved = { url ->
                AppConfig.load().copy(customMusicUrl = url).save()
            },
            onVolumeChanged = { vol ->
                applyAudioMixerState(audioMixerState.withVolume(AudioChannel.MUSIC, vol), commitPersist = true)
                AppConfig.load().copy(parcelMusicVolume = vol, parcelMediaVolume = vol).save()
            },
        ).also { parcelPanelRef = it }
        val parcelPanel = PcParcelAdminPanel(
            owner = frame,
            session = session,
            experienceStore = experienceStore,
            onStatus = { msg -> statusLabel.text = msg },
            gateway = worldAdminGateway,
            musicSnapshotProvider = { parcelAudioPlayer?.toMusicSnapshot() ?: ParcelMusicSnapshot() },
            onPlayMusic = { _ ->
                if (audioMixerState.musicMuted) {
                    applyAudioMixerState(audioMixerState.withMuted(AudioChannel.MUSIC, false), commitPersist = true)
                }
                parcelAudioPlayer?.playMusic()
            },
            onStopMusic = { parcelAudioPlayer?.stopMusic() },
            liveAudioComponent = liveAudioPanel,
            guardrailHost = spendGuardrailHost,
        )
        parcelPanelComp = parcelPanel
        val outfitsPanel = PcOutfitsPanel(
            outfitsSession = outfitsAdapter,
            appearanceSession = appearanceAdapter,
            bomSession = bomAdapter,
            thumbnailCache = sharedThumbnailCache,
            onFindOriginal = { linkItem ->
                selectSessionPanel("inventory")
                inventory.findOriginalAndNavigate(linkItem)
            },
            onStatus = { msg -> statusLabel.text = msg },
            selfComplexitySummaryProvider = { healthCoord.snapshot().complexityBadgeText() },
            onOpenAvatarHealth = { selectSessionPanel("avatar_health") },
            aisSession = inventoryAisAdapter,
            uploadSession = sharedUploadSession,
            textureFetcher = sharedThumbnailTextureFetcher,
        )
        outfitsPanelComp = outfitsPanel
        val offlineGridPanel = PcOfflineCompanionHubPanel(
            configProvider = { AppConfig.load() },
            onConnectAndTeleport = { req ->
                val dest = req.destination
                if (!dest.isNullOrBlank()) {
                    when (val res = navCoordinator.teleportToInput(dest)) {
                        is TeleportResolution.Target ->
                            statusLabel.text = "Teleporting to ${res.location.toDisplayLabel()}…"
                        is TeleportResolution.Unavailable ->
                            statusLabel.text = res.reason
                    }
                }
            },
            onStatus = { msg -> statusLabel.text = msg },
            onSyncOutbox = { scope, approvedIds, onDone -> syncOfflineOutbox(scope, approvedIds, onDone) },
        )
        val gridConsolePanel = PcInfoPanel {
            val cfg = AppConfig.load()
            gridConsoleLines(
                diagnostics = diagnosticsSummaryLines(
                    version = LINKPOINT_PC_VERSION,
                    gridKey = gridKey,
                    regionName = session.region.value?.name ?: "",
                    pendingReports = BugReports.pendingCount(),
                    pendingCrashes = BugReports.pendingCrashCount(),
                    cacheLimitMb = cfg.cacheTotalLimitMb,
                    logFileName = AppLog.file.name,
                    logBytes = runCatching { AppLog.file.length() }.getOrDefault(0L),
                ),
                sessionState = session.state.value.name,
                capabilityNames = session.capabilities.value.keys.toList(),
                logTail = AppLog.tailLines(30),
            )
        }

        val noticesTabPanel = PcInfoPanel {
            val summaries = (0 until noticesModel.size()).map { noticeSummaryLine(noticesModel.getElementAt(it)) }
            noticesPanelLines(summaries)
        }
        offersTabComponent = offersTab
        profileTabComponent = profile

        // ---- Docked vs Categorized Tabbed session shell ---------------------------
        // Core social panels (chat.im / Messages, friends, groups) stay
        // enabled in both Simplified and Extended modes; Simplified hides
        // power-user creator and diagnostic panels and supports live switching.
        val initialMode = session.viewerMode.value.mode
        val panel3dFallback = {
            panel3d ?: JLabel(PcStrings.desktop("The 3D view could not start on this machine — see linkpoint-pc.log next to the app. Everything else works."))
        }
        val quickPrefsFallback = {
            pcQuickPrefsPanel ?: JLabel(PcStrings.desktop("Quick-Prefs unavailable — the 3D view could not start."))
        }
        // ---- Categorized More hub (G352-1) ----------------------------------------
        // Backed by PcMoreSection & PcMoreScreen: mounted as the `More` tab
        // in tabbed mode and as the categorized `PANELS` popover in docked
        // mode. Hosts secondary utilities moved out of headerButtons and
        // gates unwired read-only O4 panels behind the preview toggle.
        val o4StandalonePanels: Map<String, Pair<String, JComponent>> = mapOf(
            "objects" to ("Nearby objects" to objectsPanel),
            "parcel" to ("Land & parcel admin" to parcelPanel),
            "outfits" to ("Outfits (preview)" to outfitsPanel),
            "offline_grid" to ("Offline Grid (preview)" to offlineGridPanel),
            "grid_console" to ("Grid Console (preview)" to gridConsolePanel),
            "notices" to ("Group notices" to noticesPanel),
            "teleport" to ("Teleport" to teleportPanelComp),
            "cache" to ("Disk cache" to cachePanelComp),
            "diagnostics" to ("Diagnostics" to diagnosticsPanel),
        )
        fun openPanelFromHub(panelId: String) {
            val resolvedId = if (panelId == "ao_client") {
                unifiedAoPanel?.selectEngine(PcAoEngineMode.CLIENT_SIDE)
                "animation_override"
            } else panelId
            if (resolvedId == "profile") {
                val self = session.selfId
                if (self != null && profilePanel?.loadedAvatarId() == null) {
                    profilePanel?.showProfile(self)
                }
            }
            val docked = dockedWindow
            if (docked != null) {
                docked.raisePanel(resolvedId)
                return
            }
            if (categorizedTabs?.selectPanel(resolvedId) == true) {
                return
            }
            val tabTitle = PcMoreHubRouting.tabTitleFor(resolvedId)
            if (tabTitle != null) {
                val idx = tabs.indexOfTab(tabTitle)
                if (idx >= 0) {
                    tabs.selectedIndex = idx
                    return
                }
            }
            if (resolvedId == "diagnostics") {
                showDiagnosticsDialog()
                return
            }
            o4StandalonePanels[resolvedId]?.let { (title, comp) ->
                if (comp is PcInfoPanel) comp.refresh()
                val dialog = javax.swing.JDialog(frame, title, false)
                dialog.contentPane.layout = BorderLayout()
                dialog.contentPane.add(comp, BorderLayout.CENTER)
                dialog.setSize(520, 420)
                dialog.setLocationRelativeTo(frame)
                dialog.isVisible = true
            }
        }
        fun buildMoreHub(
            availableIds: Set<String>?,
            onNavigate: (String) -> Unit,
            onDismiss: (() -> Unit)? = null,
        ): PcMoreHubPanel = PcMoreHubPanel(
            accountLabel = loginResult.fullName.ifBlank { AppConfig.load().username.ifBlank { "Resident" } },
            presenceStatus = pcPresenceHost?.status ?: PcPresenceStatus.ONLINE,
            layoutPack = PcTheme.layout,
            themeColors = PcTheme.colors,
            initialShowDeveloperPreviewPanels = showDeveloperPreviewPanels,
            availablePanelIds = availableIds,
            onNavigatePanel = onNavigate,
            onCheckUpdates = { updateController.checkManual(frame) },
            onSendBugReport = { sendManualBugReport() },
            onOpenDiagnostics = {
                if (dockedWindow != null) dockedWindow?.raisePanel("diagnostics")
                else showDiagnosticsDialog()
            },
            onDeveloperPreviewChanged = { enabled ->
                showDeveloperPreviewPanels = enabled
                dockedWindow?.showDeveloperPreviewPanels = enabled
                moreHubPanel?.showDeveloperPreviewPanels = enabled
            },
            onDismissAfterAction = onDismiss,
            initialUpdateStatusText = pcUpdateStatusText(updateController.state),
        )
        val tabbedMoreHub = buildMoreHub(
            availableIds = null,
            onNavigate = ::openPanelFromHub,
        )
        moreHubPanel = tabbedMoreHub
        val layoutConfig = AppConfig.load()
        if (layoutConfig.dockedLayoutEnabled) {
            val builders = mutableMapOf<String, () -> javax.swing.JComponent>(
                // The 3D guard's fallback, verbatim: a null panel3d is
                // the same "could not start" note the tabbed window
                // shows (M5.1), not the adapter's generic placeholder.
                "world_3d" to panel3dFallback,
                "chat" to { localTab },
                "chat.im" to { imTab },
                "chat_logs" to { chatLogs },
                "friends" to { friendsTab },
                "radar" to { nearbyTab },
                "map" to { mapLocked },
                "offers" to { offersTab },
                "groups" to { groupsTab },
                "transactions" to { transactionsTab },
                "mute_list" to { muteTab },
                "inventory" to { inventoryGated },
                "search" to { search },
                "profile" to { profile },
                "recent_people" to { recentPeople },
                "calendar" to { calendar },
                "area_search" to { areaSearch },
                "blacklist" to { assetBlacklist },
                "animation_override" to { unifiedAo },
                // Mirror cycle 344: the Quick-Prefs drawer. The panel
                // is built in the 3D-view block above (it needs the
                // live orbit camera); if the 3D view never started,
                // the docked entry degrades to a note instead of
                // crashing the docked window build.
                "quick_prefs" to quickPrefsFallback,
                "body_shape" to { bodyShape },
                "avatar_health" to { avatarHealth },
                "animation_explorer" to { animationExplorer },
                "gestures" to { gestures },
                "poser" to { poser },
                "snapshot" to { snapshot },
                "photo_tools" to { photoTools },
                "material_editor" to { materialEditor },
                "asset_upload" to { assetUpload },
                "settings" to { settingsTab },
                "automation" to { automationHub },
                "text_mode" to { textMode },
                "camera" to { cameraPanel },
                "voice" to { voice },
                // O4 new-code panels (pass 3).
                "notices" to { noticesPanel },
                "teleport" to { worldMapGated },
                "cache" to { cachePanelComp },
                "diagnostics" to { diagnosticsPanel },
                "objects" to { objectsPanel },
                "parcel" to { parcelPanel },
                "outfits" to { outfitsPanel },
                "offline_grid" to { offlineGridPanel },
                "grid_console" to { gridConsolePanel },
            )
            val titles = LpLayoutModel.PANEL_CATALOG.associate { it.id to it.title } +
                ("animation_override" to "Animation Override")
            var initialState = PcDockedSessionWindow.loadLayoutState(
                layoutConfig.layoutKey,
                LpViewport(880, 560),
            )
            for (hiddenId in viewerModeHiddenPanelIds(initialMode)) {
                if (initialState.panels[hiddenId]?.open == true) {
                    initialState = LpLayoutModel.closePanel(initialState, hiddenId)
                }
            }
            val layoutSaver = PcDockedLayoutSaver()
            dockedLayoutSaver = layoutSaver
            dockedWindow = PcDockedSessionWindow(
                owner = frame,
                initialState = initialState,
                panelBuilders = builders,
                titles = titles,
                onStateChange = { layoutSaver.schedule(it) },
                onRaiseGroups = { dockedWindow?.raisePanel("groups") },
                moreHubFactory = { onSelect, onClose ->
                    buildMoreHub(
                        availableIds = builders.keys - viewerModeHiddenPanelIds(dockedWindow?.viewerMode ?: initialMode),
                        onNavigate = onSelect,
                        onDismiss = onClose,
                    )
                },
                initialShowDeveloperPreviewPanels = showDeveloperPreviewPanels,
                initialViewerMode = initialMode,
                onRequestExtendedMode = { applyViewerMode(ViewerMode.Extended) },
            ).also { it.setCrtEffectsEnabled(layoutConfig.crtEffectsEnabled) }
        } else {
            val catTabs = PcCategorizedTabs(tabs)
            val tabbedComponents = mapOf<String, javax.swing.JComponent>(
                "world_3d" to panel3dFallback(),
                "radar" to nearbyTab,
                "map" to mapLocked,
                "teleport" to worldMapGated,
                "parcel" to parcelPanel,
                "objects" to objectsPanel,
                "search" to search,
                "area_search" to areaSearch,
                "camera" to cameraPanel,
                "snapshot" to snapshot,
                "photo_tools" to photoTools,
                "calendar" to calendar,
                "chat" to localTab,
                "chat.im" to imTab,
                "chat_logs" to chatLogs,
                "voice" to voice,
                "offers" to offersTab,
                "notices" to noticesTabPanel,
                "friends" to friendsTab,
                "groups" to groupsTab,
                "profile" to profile,
                "recent_people" to recentPeople,
                "mute_list" to muteTab,
                "transactions" to transactionsTab,
                "inventory" to inventoryGated,
                "outfits" to outfitsPanel,
                "avatar_health" to avatarHealth,
                "body_shape" to bodyShape,
                "animation_explorer" to animationExplorer,
                "gestures" to gestures,
                "animation_override" to unifiedAo,
                "poser" to poser,
                "quick_prefs" to quickPrefsFallback(),
                "material_editor" to materialEditor,
                "asset_upload" to assetUpload,
                "blacklist" to assetBlacklist,
                "automation" to automationHub,
                "settings" to settingsTab,
                "cache" to cachePanelComp,
                "diagnostics" to diagnosticsPanel,
                "offline_grid" to offlineGridPanel,
                "grid_console" to gridConsolePanel,
                "text_mode" to textMode,
            )
            tabbedPanelComponents = tabbedComponents
            catTabs.syncForMode(initialMode == ViewerMode.Extended, tabbedComponents)
            tabs.addTab("More", tabbedMoreHub)
            categorizedTabs = catTabs
        }

        // ---- Frame -----------------------------------------------------------------
        // Core session controls only (<= 7 controls). Secondary utilities
        // (Check for Updates, Send Bug Report, Diagnostics) live in the
        // Viewer & System section of PcMoreHubPanel.
        val headerButtons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val retryUpdateButton = PcAccessibleControls.accessibleActionButton(
            text = "Retry update",
            accessibleDescription = "Retry checking for updates when the previous check failed",
        ) {
            if (updateController.state is PcUpdateState.Failed) updateController.retry(frame)
        }
        retryUpdateButton.isVisible = updateController.state is PcUpdateState.Failed
        retryUpdateButton.isEnabled = updateController.state is PcUpdateState.Failed
        // O2: the ZEN toggle and layout pack quick-switcher live in docked mode.
        if (dockedWindow != null) {
            val zenButton = JButton(PcStrings.desktop("ZEN"))
            zenButton.toolTipText = PcStrings.desktop("Toggle Zen mode (F11)")
            zenButton.addActionListener {
                dockedWindow?.let { it.toggleZen(); it.applyZenToFrame() }
            }
            headerButtons.add(zenButton)
            // O5: header quick-switcher (spec §2.2) — the same items in
            // the same order as the Settings combo, docked mode only
            // (the tabbed window has no dock geometry to switch, and
            // the Settings combo is the switcher there). Selecting here
            // drives the Settings combo, whose listener runs the shared
            // handler (persist + geometry + theme + status + sync,
            // D-O5-5); the header combo itself is synced back by that
            // handler, so the two cannot drift. Its tooltip is the
            // selected pack's subtitle (data, not copy).
            val packCombo = PcAccessibleControls.accessibleComboBox(
                "Layout pack",
                PcLayoutPacks.ALL.map { "${it.name} (${it.key})" }.toTypedArray(),
            )
            packCombo.selectedIndex = PcLayoutPacks.ALL.indexOfFirst { it.key == dockedWindow?.state?.packKey }.coerceAtLeast(0)
            packCombo.toolTipText = PcLayoutPacks.byKey(dockedWindow?.state?.packKey).subtitle
            packCombo.addActionListener {
                layoutCombo.selectedIndex = packCombo.selectedIndex
            }
            headerButtons.add(packCombo)
            headerPackCombo = packCombo
        }
        // Compact ViewerMode quick-switcher beside ZEN and headerPackCombo,
        // synchronized with the Settings selector and applied live.
        val modeHeaderCombo = PcAccessibleControls.accessibleComboBox("Viewer mode", arrayOf("Simplified", "Extended"))
        modeHeaderCombo.selectedIndex = if (session.viewerMode.value.mode == ViewerMode.Simplified) 0 else 1
        modeHeaderCombo.toolTipText = "Viewer mode — Simplified keeps core social & world tools ready; Extended unlocks all creator and diagnostic tools live"
        modeHeaderCombo.addActionListener {
            if (syncingViewerModeControls) return@addActionListener
            val picked = viewerModeFromLabel(modeHeaderCombo.selectedItem as? String)
            applyViewerMode(picked)
        }
        headerButtons.add(modeHeaderCombo)
        headerModeCombo = modeHeaderCombo
        headerButtons.add(presenceButton)
        headerButtons.add(logoutButton)
        val header = JPanel(BorderLayout())
        header.add(headerLabel, BorderLayout.WEST)
        header.add(headerButtons, BorderLayout.EAST)
        val shellActions = PcSessionShellActions(
            onOpenCommandPalette = { openCommandPalette(session.viewerMode.value.mode == ViewerMode.Extended) },
            onSelectPanel = { id -> selectSessionPanel(id) },
            onSelectCategory = { cat -> selectSessionCategory(cat, session.viewerMode.value.mode == ViewerMode.Extended) },
            onToggleZen = {
                dockedWindow?.let { it.toggleZen(); it.applyZenToFrame() }
            },
            onOpenPayments = { openBalanceDialog() },
            onRefreshBalance = {
                runSessionAction("Balance refresh requested") { session.refreshBalance() }
            },
            onTeleportHome = {
                if (!rlvaAdapter.canTeleportHome()) {
                    statusLabel.text = PcRlvaEngine.TELEPORT_HOME_RESTRICTED_NOTICE
                } else {
                    session.teleportHome()
                }
            },
            onOpenDirector = {
                val account = AppConfig.load()
                openDirectorEditor(frame, session, account.gridKey, account.username, rlvaGates = rlvaAdapter) { state ->
                    view3d?.applyCameraState(state)
                }
            },
            onOpenDiagnostics = { showDiagnosticsDialog() },
            onSendBugReport = { sendManualBugReport() },
            onCheckUpdates = { updateController.checkManual(frame) },
            onShowAbout = {
                JOptionPane.showMessageDialog(
                    frame,
                    "Linkpoint PC $LINKPOINT_PC_VERSION\n\n${TpvCompliance.NOT_AFFILIATED_DISCLOSURE}",
                    "About Linkpoint PC",
                    JOptionPane.INFORMATION_MESSAGE,
                )
            },
            onLogout = { logoutToLogin() },
            onExit = { requestCloseWindow() },
            onToggleConfirmExit = { enabled -> setConfirmSessionExit(enabled) },
            onSelectLayoutPack = { packKey ->
                val idx = PcLayoutPacks.ALL.indexOfFirst { it.key == packKey }
                if (idx >= 0) layoutCombo.selectedIndex = idx
            },
            onOpenAvatarHealth = { selectSessionPanel("avatar_health") },
            onStopAndRevokePermissions = {
                avatarHealthPanel?.triggerStopAndRevoke()
                    ?: run {
                        val res = avatarHealthCoordinator?.stopAndRevokePermissions()
                        if (res != null) statusLabel.text = res.formattedMessage()
                    }
            },
            onFullAvatarReset = {
                avatarHealthPanel?.triggerFullAvatarReset()
                    ?: sessionScope.launch(Dispatchers.Default) {
                        val res = avatarHealthCoordinator?.fullAvatarReset()
                        if (res != null) SwingUtilities.invokeLater { statusLabel.text = res.formattedMessage() }
                    }
            },
        )
        val menuBarHost = PcSessionMenuBar(
            initialExtendedMode = initialMode == ViewerMode.Extended,
            dockedMode = dockedWindow != null,
            initialConfirmExit = AppConfig.load().confirmSessionExit,
            actions = shellActions,
        )
        sessionMenuBar = menuBarHost
        frame.jMenuBar = menuBarHost.menuBar
        PcSessionShortcuts.install(frame.rootPane, shellActions)
        // Self-update (mirror cycle 76, C4 — spec §5.4): wire the
        // inline status line, polite live region, focusable Retry update
        // button on failure, inline cancel / ready actions, and More
        // hub's Viewer & System section to the controller. Clicking the
        // status label retries on failure or opens the ready-to-install
        // prompt when an update is staged.
        val updateStatusLiveRegion = PcLiveRegion(updateStatusLabel)
        updateStatusLabel.toolTipText = PcStrings.desktop("Update status — click to retry on failure or apply when ready")
        updateStatusLabel.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                when (updateController.state) {
                    is PcUpdateState.Failed -> updateController.retry(frame)
                    is PcUpdateState.ReadyToInstall -> updateController.promptReadyToInstall(frame)
                    else -> Unit
                }
            }
        })
        updateCancelButton.addActionListener { updateController.cancelDownload() }
        updateInstallButton.addActionListener { updateController.applyNow(frame) }
        updateDeferButton.addActionListener { updateController.deferInstallOnExit() }
        val southUpdateBar = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        southUpdateBar.add(updateStatusLabel)
        southUpdateBar.add(retryUpdateButton)
        southUpdateBar.add(updateCancelButton)
        southUpdateBar.add(updateInstallButton)
        southUpdateBar.add(updateDeferButton)
        val syncUpdateUi: (PcUpdateState, Boolean) -> Unit = { state, announce ->
            val statusText = pcUpdateStatusText(state)
            updateStatusLabel.text = statusText
            moreHubPanel?.setUpdateStatusText(statusText)
            val failed = state is PcUpdateState.Failed
            retryUpdateButton.isVisible = failed
            retryUpdateButton.isEnabled = failed
            updateCancelButton.isVisible = state is PcUpdateState.Downloading
            updateInstallButton.isVisible = state is PcUpdateState.ReadyToInstall
            updateDeferButton.isVisible = state is PcUpdateState.ReadyToInstall && !state.installOnExit
            checkUpdatesButton.isEnabled = !updateController.busy()
            if (announce && statusText.isNotBlank()) {
                updateStatusLiveRegion.announce(statusText, assertive = false)
            }
            southUpdateBar.revalidate()
            southUpdateBar.repaint()
        }
        syncUpdateUi(updateController.state, false)
        updateController.statusListener = { state -> syncUpdateUi(state, true) }
        updateController.registerSessionShutdownHook { timeoutMs, onComplete ->
            shutdownSessionGracefully(logoutTimeoutMs = timeoutMs) {
                frame.dispose()
                onComplete()
            }
        }
        val soundStrip = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        masterMuteButton.toolTipText = PcStrings.desktop("Mute or unmute all viewer audio (Master)")
        musicToggleButton.toolTipText = PcStrings.desktop("Play or pause parcel music stream")
        mediaToggleButton.toolTipText = PcStrings.desktop("Mute or unmute parcel media audio")
        mixerPopoverButton.toolTipText = PcStrings.desktop("Open 7-channel audio mixer (Master, Music, Media, Voice, Sounds, Ambient, UI)")
        soundStrip.add(masterMuteButton)
        soundStrip.add(musicToggleButton)
        soundStrip.add(mediaToggleButton)
        soundStrip.add(mixerPopoverButton)
        soundStrip.add(musicTitleLabel)
        soundStrip.add(soundStatusLabel)
        val north = JPanel(BorderLayout())
        north.add(header, BorderLayout.NORTH)
        // Mirror cycle 110 (TPV): the not-Linden-Lab disclosure under
        // the session window header — the bridge's About surface (same
        // wording as the login form and Android's Settings header).
        north.add(JLabel("<html>${TpvCompliance.NOT_AFFILIATED_DISCLOSURE}</html>"), BorderLayout.CENTER)
        val northSouth = JPanel(BorderLayout())
        northSouth.add(soundStrip, BorderLayout.NORTH)
        val bannerStack = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(connectionBanner)
            add(restartBanner)
        }
        northSouth.add(bannerStack, BorderLayout.SOUTH)
        north.add(northSouth, BorderLayout.SOUTH)

        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent) {
                requestCloseWindow()
            }

            override fun windowClosed(e: java.awt.event.WindowEvent) {
                updateController.clearSessionShutdownHook()
            }
        })
        frame.addWindowFocusListener(object : java.awt.event.WindowAdapter() {
            override fun windowGainedFocus(e: java.awt.event.WindowEvent) {
                windowFocused = true
                publishAutomationSnapshot()
            }

            override fun windowLostFocus(e: java.awt.event.WindowEvent) {
                windowFocused = false
                publishAutomationSnapshot()
            }
        })
        frame.contentPane.layout = BorderLayout()
        frame.add(north, BorderLayout.NORTH)
        // O2: the docked root replaces the tab strip as CENTER when the
        // flag is on; `tabs` stays populated-but-unshown.
        frame.add(dockedWindow?.dockedRoot ?: tabs, BorderLayout.CENTER)
        // Lightweight toast overlay in POPUP_LAYER of dockedRoot or frame.layeredPane;
        // never re-parents or resizes the heavyweight 3D canvas.
        val toastOverlay = PcAlertToastOverlay(
            onToastClick = { event -> handleAlertToastClick(event) },
            onQuickReply = { target, text -> handleAlertQuickReply(target, text) },
            onFocusReturn = { onChatMessageSent() },
            onTextInputFocusChanged = { focused -> view3d?.setTextInputFocused(focused) },
        )
        alertToastOverlay = toastOverlay
        val liveDocked = dockedWindow
        if (liveDocked != null) {
            liveDocked.setToastOverlay(toastOverlay)
        } else {
            val lp = frame.layeredPane
            toastOverlay.setBounds(0, 0, lp.width.coerceAtLeast(1), lp.height.coerceAtLeast(1))
            lp.add(toastOverlay, javax.swing.JLayeredPane.POPUP_LAYER)
            lp.addComponentListener(object : java.awt.event.ComponentAdapter() {
                override fun componentResized(e: java.awt.event.ComponentEvent?) {
                    toastOverlay.setBounds(0, 0, lp.width, lp.height)
                    toastOverlay.revalidate()
                }
            })
        }
        val southBar = JPanel(BorderLayout())
        southBar.add(statusLabel, BorderLayout.CENTER)
        southBar.add(southUpdateBar, BorderLayout.EAST)
        frame.add(southBar, BorderLayout.SOUTH)
        applyTextScaleToChatPanes()
        frame.preferredSize = Dimension(880, 560)
        frame.pack()
        applyTextScaleToChatPanes()
        frame.setLocationRelativeTo(null)
        // Modernization 2026-12-04 (completes O2 as the default
        // experience): in docked mode the session window opens
        // MAXIMISED — the 3D world is the base layer and fills the
        // screen, Firestorm-style; the tabbed fallback keeps the
        // historic 880×560 centred open. The docked root's resize
        // listener feeds the real size into the layout model, so the
        // docks re-lay-out live on maximise/restore/resize instead of
        // staying at the load-time viewport (O7-a slice-2 half).
        if (dockedWindow != null) {
            frame.extendedState = java.awt.Frame.MAXIMIZED_BOTH
            dockedWindow?.dockedRoot?.addComponentListener(object : java.awt.event.ComponentAdapter() {
                override fun componentResized(e: java.awt.event.ComponentEvent) {
                    val root = dockedWindow?.dockedRoot ?: return
                    dockedWindow?.resizeViewport(root.width, root.height)
                }
            })
        }
        frame.isVisible = true
        PcActiveSlurlRouter.attachSession(this)
        // The listener fires on layout once visible; push the first
        // real size explicitly so the first paint is already correct.
        if (dockedWindow != null) {
            val root = dockedWindow?.dockedRoot
            if (root != null && root.width > 0 && root.height > 0) {
                dockedWindow?.resizeViewport(root.width, root.height)
            }
        }

        wireActions()
        applySessionControlsEnabled(session.state.value == ConnectionState.CONNECTED)
        collectSession()
        // U-55 (mirror cycle 56): the XInput gamepad adapter over the
        // core input surface (GameControl.kt) — created after
        // collectSession() so the gate flow is live; the stored settings
        // apply at login and the bridge idles while the region gate is
        // closed. Stopped on logout / window close with the other tabs.
        gameControlBridge = GameControlBridge(
            session,
            appScope,
            cursorComponent = { view3d },
            onStatus = { msg -> SwingUtilities.invokeLater { statusLabel.text = msg } },
            onGateStatus = { msg -> SwingUtilities.invokeLater { gamepadGateLabel.text = msg } },
        )
        val gameControlConfig = AppConfig.load()
        gameControlBridge?.applySettings(gameControlConfig.toGameControlSettings())
        // Mirror cycle 126, §§1+4: the stored gamepad mapping is the
        // bridge's active mapping from login; the hooks below feed
        // the mapper session (§1 — live diagram state while the
        // Settings panel is showing), drive trigger-bound zoom on
        // the 3D camera (§4 — hold actions), and dispatch
        // trigger-bound one-shot actions to their session verbs (§4).
        // All three run on the poll timer's event thread.
        gameControlBridge?.mappingConfig = gameControlConfig.toGamepadMappingConfig()
        gameControlBridge?.onFrame = { frame ->
            if (gamepadMapperSession.noteFrame(frame)) {
                SwingUtilities.invokeLater {
                    gamepadMappingPanel?.setLiveState(gamepadMapperSession.liveState)
                }
            }
        }
        gameControlBridge?.onZoomDelta = { delta ->
            view3d?.camera?.zoomBy(gamepadTriggerZoomFactor(delta))
        }
        gameControlBridge?.onTriggerAction = { action -> invokeTriggerAction(action) }
        gameControlBridge?.start()
        // U-79: the minimap's 1 s poll (spec §4.7) — waypoint arrival
        // from the live distance + marker refresh. Stopped on logout /
        // window close with the other session tabs.
        minimapTimer = javax.swing.Timer(1000) { minimapPanel?.tick() }.apply { start() }
        scheduleVoiceEngineInstall()
    }

    /**
     * Install the voice media engine now that login has completed and
     * the session window is up (M5.1). Runs on the event thread after
     * show(); any failure — including a class-init error from the
     * engine's native library — disables voice with a visible note in
     * the Voice tab and is written to the log. It can never take the
     * session down: the install goes through [guarded].
     */
    private fun scheduleVoiceEngineInstall() {
        SwingUtilities.invokeLater {
            val engine = installVoiceEngine(session.voice, gridKey) {
                WebRtcVoiceEngine(
                    inputDeviceName = { AppConfig.load().inputDevice.takeIf { it.isNotBlank() } },
                    outputDeviceName = { AppConfig.load().outputDevice.takeIf { it.isNotBlank() } },
                )
            }
            if (engine != null) {
                voiceEngine = engine
                engine.setPlayoutVolume(
                    audioMixerState.effectiveGain(AudioChannel.VOICE),
                    audioMixerState.isEffectivelyMuted(AudioChannel.VOICE),
                )
                voicePanel?.setEngine(engine)
                AppLog.info("voice engine installed")
            } else {
                voicePanel?.setEngineUnavailable(
                    "The voice engine could not be loaded on this machine, so voice is disabled — see linkpoint-pc.log next to the app.",
                )
            }
        }
    }

    private fun wireActions() {
        chatRangeCombo.addActionListener {
            sayButton.text = selectedChatRange().label
        }
        sayButton.addActionListener { say() }
        sayField.addActionListener { say() }
        sayField.getInputMap(JComponent.WHEN_FOCUSED).put(
            KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK),
            "linkpoint.chat.whisper",
        )
        sayField.actionMap.put(
            "linkpoint.chat.whisper",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    say(LocalChatRange.WHISPER)
                }
            },
        )
        sayField.getInputMap(JComponent.WHEN_FOCUSED).put(
            KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK),
            "linkpoint.chat.shout",
        )
        sayField.actionMap.put(
            "linkpoint.chat.shout",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    say(LocalChatRange.SHOUT)
                }
            },
        )
        // Mirror cycle 90 (PR #12 worldTextInputFocus): typing in the
        // composer must never trigger WASD movement keys.
        PcWorldTextInputFocus.attach(sayField) { view3d?.setTextInputFocused(it) }
        filterButton.addActionListener {
            val account = AppConfig.load()
            openOmnifilterEditor(frame, session, account.gridKey, account.username)
        }
        // U-66 Director (mirror cycle 33): the DIRECTOR floater +
        // timeline strip (DirectorEditor.kt). The 3D view drive is the
        // state of record — playback publishes sampled camera states
        // into it, and the dialog applies them to the view while
        // playback or a live lock is active.
        directorButton.addActionListener {
            val account = AppConfig.load()
            openDirectorEditor(frame, session, account.gridKey, account.username, rlvaGates = rlvaAdapter) { state ->
                view3d?.applyCameraState(state)
            }
        }
        omnifilterBox.addActionListener { applyOmnifilterSettingsFromUi() }
        cmdLineBox.addActionListener { applyCmdLineSettingsFromUi() }
        imSendButton.addActionListener { sendIm() }
        imField.addActionListener { sendIm() }
        // Mirror cycle 90 (PR #12 worldTextInputFocus) — see sayField.
        PcWorldTextInputFocus.attach(imField) { view3d?.setTextInputFocused(it) }
        newImButton.addActionListener {
            val id = parseUuid(newImField.text)
            if (id == null) {
                statusLabel.text = "That is not a valid avatar UUID."
            } else {
                openConversation(id)
            }
        }
        friendProfileButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) {
                statusLabel.text = "Pick a friend first."
            } else {
                profilePanel?.showProfile(f.id)
                selectSessionPanel("profile")
            }
        }
        friendImButton.addActionListener {
            friendsList.selectedValue?.let { openConversation(it.id) }
                ?: run { statusLabel.text = "Pick a friend first." }
        }
        friendTeleportButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) statusLabel.text = "Pick a friend first." else offerTeleportTo(f.id)
        }
        friendRequestTpButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) {
                statusLabel.text = "Pick a friend first."
            } else {
                val displayName = session.nameOf(f.id) ?: f.name ?: f.id.toString()
                requestTeleportFrom(f.id, displayName)
            }
        }
        friendPayButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) {
                statusLabel.text = "Pick a friend first."
            } else {
                openPaymentDialog(PcPaymentTarget.Resident(f.id, session.nameOf(f.id) ?: f.name ?: f.id.toString()))
            }
        }
        friendShareButton.addActionListener {
            val f = friendsList.selectedValue
            val adapter = shareSessionAdapter
            if (f == null || adapter == null) {
                statusLabel.text = "Pick a friend first."
            } else {
                PcInventoryShareDialog(
                    owner = frame,
                    shareSession = adapter,
                    preselectedRecipientId = f.id,
                    preselectedRecipientLabel = session.nameOf(f.id) ?: f.name ?: f.id.toString(),
                    onStatus = { msg -> statusLabel.text = msg },
                ).isVisible = true
            }
        }
        friendSeeOnlineBox.addActionListener {
            if (!syncingFriendRights) applyFriendRightToggle(FriendRights.SEE_ONLINE, friendSeeOnlineBox.isSelected)
        }
        friendSeeOnMapBox.addActionListener {
            if (!syncingFriendRights) applyFriendRightToggle(FriendRights.SEE_ON_MAP, friendSeeOnMapBox.isSelected)
        }
        friendModifyObjectsBox.addActionListener {
            if (!syncingFriendRights) applyFriendRightToggle(FriendRights.MODIFY_OBJECTS, friendModifyObjectsBox.isSelected)
        }
        friendLookupButton.addActionListener { lookupFriendCandidate() }
        friendUuidField.addActionListener { lookupFriendCandidate() }
        friendLookupList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val hit = friendLookupList.selectedValue
                if (hit != null) {
                    statusLabel.text = "Selected ${hit.fullName.ifBlank { hit.id.toString() }} — click Send friend request."
                }
            }
        }
        friendRequestButton.addActionListener { submitFriendRequestForm() }
        nearbyImButton.addActionListener {
            nearbyList.selectedValue?.let { openConversation(it.id) }
                ?: run { statusLabel.text = "Pick someone nearby first." }
        }
        nearbyFriendButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) statusLabel.text = "Pick someone nearby first." else sendFriendRequestTo(a.id, "Would you like to be my friend?")
        }
        nearbyTeleportButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) statusLabel.text = "Pick someone nearby first." else offerTeleportTo(a.id)
        }
        nearbyPayButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) {
                statusLabel.text = "Pick someone nearby first."
            } else {
                openPaymentDialog(PcPaymentTarget.Resident(a.id, session.nameOf(a.id) ?: a.name ?: a.id.toString()))
            }
        }
        acceptOfferButton.addActionListener {
            val offer = offersList.selectedValue
            if (offer == null) {
                statusLabel.text = "Pick an offer first."
            } else if (offer is PendingOffer.ScriptDialog) {
                // A dialog is answered with one of its own buttons, not a
                // generic yes. A text box (one button labelled
                // !!llTextBox!!) asks for typed text instead: the marker is
                // never offered as a choice, the typed text goes back as
                // the marker button's label, and empty / over-254-byte
                // text is refused with the offer left in place (mirror
                // cycle 37, script dialogs; see ScriptDialogs.kt).
                if (ScriptDialogs.isTextBox(offer.buttons)) {
                    val messageArea = JTextArea(offer.text, 3, 30)
                    messageArea.isEditable = false
                    messageArea.lineWrap = true
                    messageArea.wrapStyleWord = true
                    val field = PcAccessibleControls.accessibleTextField("Script dialog reply", columns = 30)
                    val panel = JPanel(BorderLayout(0, 6))
                    panel.add(JScrollPane(messageArea), BorderLayout.NORTH)
                    panel.add(field, BorderLayout.CENTER)
                    panel.add(
                        PcAccessibleControls.accessibleLabel(
                            "Reply (max ${ScriptDialogs.MAX_REPLY_BYTES} UTF-8 bytes; empty text is not an answer):",
                            field,
                            "Script dialog reply",
                        ),
                        BorderLayout.SOUTH,
                    )
                    val choice = JOptionPane.showOptionDialog(
                        frame, panel, "Dialog from ${offer.fromName}",
                        JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null,
                        arrayOf("Submit", "Ignore"), null,
                    )
                    if (choice == 0) {
                        when (val v = ScriptDialogs.validateTextReply(field.text)) {
                            is ScriptDialogs.TextReplyValidation.Valid -> runSessionAction("Dialog answered") {
                                session.respondToScriptDialog(ScriptDialogs.textReplyOffer(offer, field.text), 0)
                                notificationCenter.resolveByReference(
                                    offerNotificationReferenceId(offer),
                                    PcNotificationStatus.RESOLVED,
                                    "Replied",
                                )
                            }
                            is ScriptDialogs.TextReplyValidation.Empty ->
                                statusLabel.text = "Type a reply first — empty text is not an answer."
                            is ScriptDialogs.TextReplyValidation.TooLong ->
                                statusLabel.text = "Reply is ${v.bytes} UTF-8 bytes — the limit is ${ScriptDialogs.MAX_REPLY_BYTES}."
                        }
                    }
                    // Ignore (or closing the dialog) leaves the offer in
                    // place; Decline dismisses it without answering.
                } else {
                    val visible = ScriptDialogs.visibleButtons(offer.buttons)
                    val choice = SwingSafeText.showPlainOptionDialog(
                        frame, offer.text, "Dialog from ${offer.fromName}",
                        visible, JOptionPane.PLAIN_MESSAGE,
                    )
                    if (choice >= 0) {
                        val wireIndex = ScriptDialogs.wireIndex(offer.buttons, choice)
                        runSessionAction("Dialog answered: ${visible[choice]}") {
                            session.respondToScriptDialog(offer, wireIndex)
                            notificationCenter.resolveByReference(
                                offerNotificationReferenceId(offer),
                                PcNotificationStatus.RESOLVED,
                                "Selected: ${visible[choice]}",
                            )
                        }
                    }
                }
            } else if (offer is PendingOffer.ScriptPermissions) {
                val granted = if (offerRequiresCaution(offer)) {
                    PcNotificationCenterDialogs.showScriptDebitCautionModal(frame, offer)
                } else {
                    true
                }
                val audit = PcNotificationPolicy.permissionAuditLine(
                    grant = granted,
                    questions = offer.questions,
                    objectName = offer.fromName,
                    objectOwner = offer.fromId.toString(),
                )
                AppLog.info(audit)
                if (granted) {
                    runSessionAction("Script permissions granted") {
                        session.acceptOffer(offer)
                        notificationCenter.resolveByReference(
                            offerNotificationReferenceId(offer),
                            PcNotificationStatus.RESOLVED,
                            "Granted",
                        )
                    }
                } else {
                    runSessionAction("Script permissions denied") {
                        session.declineOffer(offer)
                        notificationCenter.resolveByReference(
                            offerNotificationReferenceId(offer),
                            PcNotificationStatus.DISMISSED,
                            "Denied",
                        )
                    }
                }
            } else if (offer is PendingOffer.LoadUrl) {
                // No wire reply exists for a page offer: validate URL against
                // the shared HTTP/HTTPS allowlist and require explicit host
                // confirmation before browser launch (never log the URL).
                when (val validated = validateExternalUrl(offer.url)) {
                    is ExternalUrlValidation.Rejected -> {
                        statusLabel.text = LOAD_URL_REJECTED_LINE
                    }
                    is ExternalUrlValidation.Valid -> {
                        val opened = PcNotificationCenterDialogs.confirmAndOpenWebLink(
                            parent = frame,
                            rawUrl = validated.url,
                            senderName = offer.fromName,
                            onBlocked = { statusLabel.text = LOAD_URL_REJECTED_LINE },
                            onLaunchFailed = { statusLabel.text = LOAD_URL_NO_BROWSER_LINE },
                        )
                        if (opened) {
                            runSessionAction("Web page offer accepted") {
                                session.acceptOffer(offer)
                                notificationCenter.resolveByReference(
                                    offerNotificationReferenceId(offer),
                                    PcNotificationStatus.RESOLVED,
                                    "Opened",
                                )
                            }
                        }
                    }
                }
            } else if (offer is PendingOffer.Lure && !rlvaAdapter.canAcceptTeleportLure(offer.fromId.toString())) {
                statusLabel.text = PcRlvaEngine.LURE_RESTRICTED_NOTICE
            } else {
                runSessionAction("${offerKindLabel(offer)} accepted") {
                    session.acceptOffer(offer)
                    notificationCenter.resolveByReference(
                        offerNotificationReferenceId(offer),
                        PcNotificationStatus.RESOLVED,
                        "Accepted",
                    )
                }
            }
        }
        declineOfferButton.addActionListener {
            val offer = offersList.selectedValue
            if (offer == null) {
                statusLabel.text = "Pick an offer first."
            } else {
                runSessionAction("${offerKindLabel(offer)} declined") {
                    session.declineOffer(offer)
                    notificationCenter.resolveByReference(
                        offerNotificationReferenceId(offer),
                        PcNotificationStatus.DISMISSED,
                        if (offer is PendingOffer.ScriptDialog) "Dismissed" else "Declined",
                    )
                }
            }
        }
        // Mirror cycle 82 (PR #5 offer cards): Block declines the offer
        // and mutes the sender (D3 — the base has no muteEntity verb, so
        // this is decline + addMute). Group invitations are never
        // blockable: the sender is the group itself.
        offerBlockButton.addActionListener {
            val offer = offersList.selectedValue
            if (offer == null) {
                statusLabel.text = "Pick an offer first."
            } else {
                val senderId = offerBlockableSenderId(offer, session.selfId)
                if (senderId == null) {
                    statusLabel.text = "This offer can't be blocked — group invitations have no sender to mute."
                } else {
                    val type = offerBlockMuteType(offer)
                    val name = offer.fromName.ifBlank { senderId.toString() }
                    runSessionAction("${offer.fromName} blocked") {
                        session.declineOffer(offer)
                        session.addMute(type, senderId, name)
                    }
                }
            }
        }
        refreshBalanceButton.addActionListener {
            runSessionAction("Balance refresh requested") { session.refreshBalance() }
        }
        paymentsButton.addActionListener { openBalanceDialog() }
        // U-58: the Settings tab's animesh controls.
        animeshApplyButton.addActionListener { applyAnimeshSettingsFromUi() }
        macroApplyButton.addActionListener { applyMacroSettingsFromUi() }
        textModeApplyButton.addActionListener { applyTextModeSettingsFromUi() }
        dockedLayoutApplyButton.addActionListener { applyDockedLayoutSettingsFromUi() }
        lodApplyButton.addActionListener { applyLodSettingsFromUi() }
        shadowDetailApplyButton.addActionListener { applyShadowDetailFromUi() }
        glowApplyButton.addActionListener { applyGlowFromUi() }
        graphicsPresetApplyButton.addActionListener { applyGraphicsPresetFromUi() }
        graphicsResetButton.addActionListener {
            applyGraphicsPresetSnapshot(PcGraphicsPreset.RECOMMENDED.toSnapshot(), "Recommended graphics (Mid)")
        }
        graphicsApplyButton.addActionListener { applyGraphicsSettingsFromUi() }
        savePresetButton.addActionListener { saveGraphicsPresetFromUi() }
        loadPresetButton.addActionListener { loadSavedGraphicsPresetFromUi() }
        deletePresetButton.addActionListener { deleteSavedGraphicsPresetFromUi() }
        voiceProcessingApplyButton.addActionListener { applyVoiceProcessingSettingsFromUi() }
        languageApplyButton.addActionListener { applyLanguageSettingsFromUi() }
        recordingConsentBox.addActionListener { applyRecordingConsentFromUi() }
        animeshDefaultsButton.addActionListener {
            animeshLeftClickBox.isSelected = false
            animeshOffsetSpinner.value = 3.0
            animeshSizeSpinner.value = 64.0
            animeshDebugBox.isSelected = false
            applyAnimeshSettingsFromUi()
        }
        checkUpdatesButton.addActionListener { updateController.checkManual(frame) }
        sendBugReportButton.addActionListener { sendManualBugReport() }
        diagnosticsButton.addActionListener { showDiagnosticsDialog() }
        friendRemoveButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) {
                statusLabel.text = "Pick a friend first."
            } else {
                removeFriendWithConfirm(f)
            }
        }
        groupActivateButton.addActionListener {
            val g = groupsList.selectedValue
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                runSessionAction("Activated group tag: ${g.name}") {
                    session.activateGroup(g.id)
                    activeGroupId = g.id
                }
                groupsList.repaint()
            }
        }
        groupClearTagButton.addActionListener {
            runSessionAction("Cleared active group tag") {
                session.activateGroup(Uuid.ZERO)
                activeGroupId = null
            }
            groupsList.repaint()
        }
        groupLeaveMembershipButton.addActionListener {
            val g = groupsList.selectedValue
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                val go = JOptionPane.showConfirmDialog(
                    frame,
                    "Leave group \"${g.name}\"? You will lose your membership and group tag until re-invited.",
                    "Leave group",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (go == JOptionPane.YES_OPTION) {
                    runSessionAction("Left group ${g.name}") {
                        session.leaveGroup(g.id)
                        openGroups -= g.id
                        if (activeGroupId == g.id) activeGroupId = null
                    }
                    lastGroupChatEntries = null
                    groupTranscriptState.reset()
                    rebuildGroupRows()
                    renderGroupTranscript()
                    renderNotices()
                    renderGroupInfo()
                }
            }
        }
        friendContactSetsButton.addActionListener {
            val dlg = ContactSetsDialog(
                owner = frame,
                initialState = contactSetsState,
                friends = session.friends.value,
                onSave = { updated ->
                    contactSetsState = updated
                    PcContactSetsStore.save(pcChatLogAccountKey(gridKey, loginResult.fullName), updated)
                    refreshContactSetFilterChoices()
                    rebuildFriends(session.friends.value)
                    statusLabel.text = PcStrings.desktop("Saved Contact Sets.")
                },
            )
            dlg.isVisible = true
        }
        friendReportAbuseButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) {
                statusLabel.text = PcStrings.desktop("Pick a friend first.")
            } else {
                openReportAbuseDialog(PcAbuseReportTarget(abuserId = f.id, abuserName = f.name))
            }
        }
        nearbyReportAbuseButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) {
                statusLabel.text = PcStrings.desktop("Pick a nearby resident first.")
            } else {
                openReportAbuseDialog(
                    PcAbuseReportTarget(
                        abuserId = a.id,
                        abuserName = a.name,
                        position = Vec3(a.x.toFloat(), a.y.toFloat(), a.z.toFloat()),
                    ),
                )
            }
        }
        groupInspectButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = PcStrings.desktop("Pick a group first.")
            } else {
                openGroupInspector(g)
            }
        }
        groupCreateButton.addActionListener {
            GroupInspectorDialog.showCreateGroupDialog(frame) { name, charter, showInList, fee, openEnroll, allowPub, maturePub ->
                runSessionAction("Group creation requested: $name") {
                    session.createGroup(
                        name = name,
                        charter = charter,
                        showInList = showInList,
                        insigniaId = Uuid.ZERO,
                        membershipFee = fee,
                        openEnrollment = openEnroll,
                        allowPublish = allowPub,
                        maturePublish = maturePub,
                    )
                }
            }
        }
        groupInfoRefreshButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                loadGroupInfo(g, force = true)
            }
        }
        groupInviteButton.addActionListener { inviteResidentToSelectedGroup() }
        groupInviteField.addActionListener { inviteResidentToSelectedGroup() }
        groupOpenButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                runSessionAction("Group chat opened") {
                    session.openGroupChat(g)
                    openGroups += g
                }
                lastGroupChatEntries = null
                groupTranscriptState.reset()
                rebuildGroupRows()
                renderGroupTranscript()
            }
        }
        groupSnoozeButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else if (GroupSnooze.isSnoozed(groupSnoozes, g, System.currentTimeMillis())) {
                groupSnoozes = GroupSnooze.unsnooze(groupSnoozes, g)
                GroupSnooze.save(groupSnoozes, gridKey, loginResult.fullName)
                statusLabel.text = "Group snooze off — notifications for this group are live again."
                groupsList.repaint()
                refreshAlertBadges()
            } else {
                val choice = JOptionPane.showInputDialog(
                    frame, "Snooze this group's notifications for:", "Snooze group",
                    JOptionPane.PLAIN_MESSAGE, null,
                    arrayOf("1 hour", "8 hours", "Until I turn it back on"), "1 hour",
                ) as? String
                if (choice != null) {
                    val duration = when (choice) {
                        "8 hours" -> GroupSnooze.EIGHT_HOURS_MS
                        "Until I turn it back on" -> GroupSnooze.INDEFINITE
                        else -> GroupSnooze.ONE_HOUR_MS
                    }
                    groupSnoozes = GroupSnooze.snooze(groupSnoozes, g, duration, System.currentTimeMillis())
                    GroupSnooze.save(groupSnoozes, gridKey, loginResult.fullName)
                    if (alertCoordinator.clearGroupUnread(g)) {
                        rebuildGroupRows()
                    } else {
                        groupsList.repaint()
                        refreshAlertBadges()
                    }
                    statusLabel.text = "Group snoozed ($choice) — its chat still shows here, it just won't raise notifications."
                }
            }
        }
        imDetachButton.addActionListener {
            val partner = selectedPartner
            if (partner == null) {
                statusLabel.text = "Pick or open a conversation first."
            } else {
                detachConversation(partner)
            }
        }
        imShareButton.addActionListener {
            val partner = selectedPartner
            val adapter = shareSessionAdapter
            if (partner == null || adapter == null) {
                statusLabel.text = "Pick or open a conversation first."
            } else {
                PcInventoryShareDialog(
                    owner = frame,
                    shareSession = adapter,
                    preselectedRecipientId = partner,
                    preselectedRecipientLabel = session.nameOf(partner) ?: partner.toString(),
                    onStatus = { msg -> statusLabel.text = msg },
                ).isVisible = true
            }
        }
        groupLeaveButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                runSessionAction("Group chat left") {
                    session.leaveGroupChat(g)
                    openGroups -= g
                }
                lastGroupChatEntries = null
                groupTranscriptState.reset()
                rebuildGroupRows()
                renderGroupTranscript()
            }
        }
        // Mirror cycle 82 (PR #5): pending chat-session invitations —
        // Accept goes through the ChatSessionRequest cap, Dismiss is
        // local only (the base has no wire form for declining one).
        inviteAcceptButton.addActionListener {
            val invite = session.groupStore.invites.value.firstOrNull()
            if (invite == null) {
                statusLabel.text = "No chat invitation waiting."
            } else {
                runSessionAction("Chat invitation accepted") { session.acceptGroupChatInvite(invite) }
                updateInvitesStrip()
            }
        }
        inviteDismissButton.addActionListener {
            val invite = session.groupStore.invites.value.firstOrNull()
            if (invite == null) {
                statusLabel.text = "No chat invitation waiting."
            } else {
                session.groupStore.removeInvite(invite.sessionId)
                statusLabel.text = "Chat invitation dismissed."
                updateInvitesStrip()
            }
        }
        // Group notices (U-14, C2): refresh / compose / attachment answer / toggle.
        noticeRefreshButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
            } else {
                runSessionAction("Notices requested") { session.requestGroupNotices(g) }
            }
        }
        noticeNewButton.addActionListener {
            val g = selectedGroup
            if (g == null) {
                statusLabel.text = "Pick a group first."
                return@addActionListener
            }
            openComposeGroupNoticeDialog(g)
        }
        noticeAcceptAttachmentButton.addActionListener { answerSelectedNoticeAttachment(true) }
        noticeDeclineAttachmentButton.addActionListener { answerSelectedNoticeAttachment(false) }
        // Mirror cycle 82 (PR #5): .ics export for event-like notices —
        // offered only when the notice looks like an event (the heuristic
        // in GroupNotices.kt); the file goes where the user saves it.
        noticeExportIcsButton.addActionListener {
            val notice = selectedNoticeId?.let { session.groupStore.notices.value[it] }
            if (notice == null) {
                statusLabel.text = "Pick a notice first."
                return@addActionListener
            }
            val groupName = session.groups.value.firstOrNull { it.id == notice.groupId }?.name ?: "—"
            val chooser = JFileChooser()
            chooser.selectedFile = java.io.File(Ics.fileName(notice.subject))
            if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return@addActionListener
            val file = chooser.selectedFile
            guarded("export notice as .ics") {
                file.writeText(buildNoticeIcs(notice, groupName), Charsets.UTF_8)
                statusLabel.text = "Notice saved as ${file.name}."
            }
        }
        noticesOnBox.addItemListener {
            val g = selectedGroup ?: return@addItemListener
            val info = session.groups.value.firstOrNull { it.id == g } ?: return@addItemListener
            val listInProfile = info.listInProfile ?: return@addItemListener
            val on = noticesOnBox.isSelected
            // Programmatic syncs land here too; ignore them — only a real
            // change of mind sends.
            if (on == info.acceptNotices) return@addItemListener
            runSessionAction("Group notices ${if (on) "on" else "off"}") {
                session.setGroupAcceptNotices(g, on, listInProfile)
            }
        }
        groupChatSendButton.addActionListener { sendGroupChat() }
        groupChatField.addActionListener { sendGroupChat() }
        // Mirror cycle 90 (PR #12 worldTextInputFocus) — see sayField.
        PcWorldTextInputFocus.attach(groupChatField) { view3d?.setTextInputFocused(it) }
        muteAddButton.addActionListener {
            val id = parseUuid(muteUuidField.text)
            val name = muteNameField.text.trim()
            if (id == null && name.isEmpty()) {
                statusLabel.text = "Enter a UUID or a name to mute."
            } else {
                val type = when (muteTypeCombo.selectedItem as? String) {
                    "Object" -> app.linkpoint.core.mute.MuteType.OBJECT
                    "Group" -> app.linkpoint.core.mute.MuteType.GROUP
                    "Name" -> app.linkpoint.core.mute.MuteType.BY_NAME
                    else -> app.linkpoint.core.mute.MuteType.RESIDENT
                }
                val entryId = id ?: Uuid.ZERO
                runSessionAction("Muted $name") { session.addMute(type, entryId, name) }
            }
        }
        muteRemoveButton.addActionListener {
            val entry = muteList.selectedValue
            if (entry == null) {
                statusLabel.text = "Pick a mute entry first."
            } else {
                runSessionAction("Unmuted ${entry.name}") { session.removeMute(entry.id, entry.name) }
            }
        }
        // Outgoing typing (U-18): signal once when text appears, clear
        // when the field empties or the message goes out. Fire-and-forget
        // in the core; guarded here so a not-yet-connected session cannot
        // throw on the EDT.
        imField.onDocumentChange {
            val partner = selectedPartner ?: return@onDocumentChange
            val hasText = imField.text.isNotEmpty()
            if (hasText && !typingSignalled) {
                typingSignalled = true
                runCatching { session.sendTyping(partner, true) }
            } else if (!hasText && typingSignalled) {
                typingSignalled = false
                runCatching { session.sendTyping(partner, false) }
            }
        }
        masterMuteButton.addActionListener {
            if (syncingAudioControls) return@addActionListener
            applyAudioMixerState(audioMixerState.withMuted(AudioChannel.MASTER, !audioMixerState.masterMuted), commitPersist = true)
        }
        musicToggleButton.addActionListener {
            if (syncingAudioControls) return@addActionListener
            val player = parcelAudioPlayer
            val snap = player?.toMusicSnapshot() ?: ParcelMusicSnapshot()
            val active = snap.state.isActive
            if (!active) {
                if (audioMixerState.musicMuted) {
                    applyAudioMixerState(audioMixerState.withMuted(AudioChannel.MUSIC, false), commitPersist = true)
                }
                player?.playMusic()
            } else {
                player?.pauseMusic()
            }
            updateMusicUi(player?.toMusicSnapshot() ?: ParcelMusicSnapshot())
        }
        mediaToggleButton.addActionListener {
            if (syncingAudioControls) return@addActionListener
            applyAudioMixerState(audioMixerState.withMuted(AudioChannel.MEDIA, !audioMixerState.mediaMuted), commitPersist = true)
        }
        mixerPopoverButton.addActionListener {
            val pop = audioMixerPopover ?: return@addActionListener
            pop.syncFromState(audioMixerState)
            PcTheme.applyTo(pop)
            pop.show(mixerPopoverButton, 0, mixerPopoverButton.height)
        }
        logoutButton.addActionListener { logoutToLogin() }
    }

    private fun refreshProtocolStatus(overrideMessage: String? = null) {
        sessionScope.launch(Dispatchers.IO) {
            val report = runCatching { PcProtocolRegistrar.inspectStatus() }.getOrNull()
            SwingUtilities.invokeLater {
                applyProtocolStatusOnEdt(report, overrideMessage)
            }
        }
    }

    private fun applyProtocolStatusOnEdt(
        report: PcProtocolStatusReport?,
        overrideMessage: String? = null,
    ) {
        if (report != null) {
            protocolStatusLabel.text = if (overrideMessage != null) {
                "Status: ${report.summaryLine()} ($overrideMessage)"
            } else {
                "Status: ${report.summaryLine()}"
            }
            protocolRegisterButton.isEnabled = report.supportedOnOs
            protocolUnregisterButton.isEnabled = report.supportedOnOs
        } else {
            if (overrideMessage != null) {
                protocolStatusLabel.text = "Status: $overrideMessage"
            }
            val supported = JnaWindowsRegistryBackend.isWindows
            protocolRegisterButton.isEnabled = supported
            protocolUnregisterButton.isEnabled = supported
        }
    }

    /**
     * Handles an external SLurl forwarded to this active session over loopback
     * IPC. Raises the window and ALWAYS shows a confirmation dialog before
     * calling `session.teleport` (`winui/mirror74-windows-followup.md:L92-L105`).
     */
    fun receiveExternalSlurl(rawUrl: String) {
        val dest = PcSlurlParser.parseUrl(rawUrl)
        if (dest == null) {
            AppLog.info("slurl: rejected malformed external URI in active session")
            return
        }
        raiseFrameToFront(frame)
        val prompt = buildExternalTeleportPrompt(dest, gridKey)
        val choice = JOptionPane.showOptionDialog(
            frame,
            prompt.message,
            prompt.title,
            JOptionPane.OK_CANCEL_OPTION,
            if (prompt.hasGridMismatch) JOptionPane.WARNING_MESSAGE else JOptionPane.QUESTION_MESSAGE,
            null,
            arrayOf("Teleport", "Cancel"),
            "Cancel",
        )
        if (choice != 0) {
            AppLog.info("slurl: user cancelled external teleport to ${dest.toDisplayLabel()}")
            return
        }
        BugReports.recordBreadcrumb("slurl", "Confirmed external teleport: ${dest.toDisplayLabel()}")
        statusLabel.text = "Teleporting to ${dest.toDisplayLabel()}…"
        sessionScope.launch {
            try {
                session.teleport(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
                SwingUtilities.invokeLater {
                    statusLabel.text = "Teleporting to ${dest.toDisplayLabel()}."
                }
            } catch (e: Exception) {
                AppLog.error("slurl teleport to ${dest.toDisplayLabel()} failed", e)
                SwingUtilities.invokeLater {
                    statusLabel.text = "Teleport failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
    }

    private fun setConfirmSessionExit(enabled: Boolean) {
        AppConfig.load().copy(confirmSessionExit = enabled).save()
        if (confirmSessionExitBox.isSelected != enabled) {
            confirmSessionExitBox.isSelected = enabled
        }
        sessionMenuBar?.confirmExitCheckItem?.let { item ->
            if (item.isSelected != enabled) item.isSelected = enabled
        }
    }

    private fun applyDisableCameraConstraintsSetting(disabled: Boolean) {
        AppConfig.load().copy(disableCameraConstraints = disabled).save()
        view3d?.applyDisableCameraConstraints(disabled)
        if (disableCameraConstraintsBox.isSelected != disabled) {
            disableCameraConstraintsBox.isSelected = disabled
        }
        cameraPanelRef?.setDisableCameraConstraints(disabled)
        pcQuickPrefsPanel?.refresh()
        statusLabel.text = if (disabled) {
            PcStrings.desktop("Camera constraints disabled (RLVa limits still enforced).")
        } else {
            PcStrings.desktop("Camera constraints enabled.")
        }
    }

    /** Route any [PcMoreScreen] to its canonical desktop panel. */
    fun selectMoreScreen(screen: PcMoreScreen) {
        selectSessionPanel(screen.panelId)
    }

    private fun selectSessionPanel(id: String) {
        val resolvedId = if (id == "ao_client") {
            unifiedAoPanel?.selectEngine(PcAoEngineMode.CLIENT_SIDE)
            "animation_override"
        } else id
        val docked = dockedWindow
        if (docked != null) {
            when (resolvedId) {
                "chat" -> docked.showChatMode("chat")
                "chat.im" -> docked.showChatMode("chat.im")
                else -> docked.raisePanel(resolvedId)
            }
        } else {
            categorizedTabs?.selectPanel(resolvedId)
        }
    }

    private fun selectSessionCategory(category: LpPanelCategory, extendedMode: Boolean) {
        val docked = dockedWindow
        if (docked != null) {
            val first = LpLayoutModel.catalogByCategory(extendedMode)[category]?.firstOrNull()
            if (first != null) selectSessionPanel(first.id)
        } else {
            categorizedTabs?.selectCategory(category)
        }
    }

    private fun openCommandPalette(extendedMode: Boolean) {
        val recoveryCommands = listOf(
            PcCommandPaletteCommand(
                id = "avatar_health.full_reset",
                title = PcStrings.desktop("Avatar Health: Full Avatar Reset"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "reset undeform rebake stuck avatar",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.stop_revoke",
                title = PcStrings.desktop("Avatar Health: Stop & Revoke Permissions"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "stop animations revoke permissions release controls",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.stop_animations",
                title = PcStrings.desktop("Avatar Health: Stop Animations"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "stop animations stuck",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.release_controls",
                title = PcStrings.desktop("Avatar Health: Release Controls"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "release controls hijacked script",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.reset_skeleton",
                title = PcStrings.desktop("Avatar Health: Reset Skeleton & Undeform"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "undeform skeleton pose reset",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.refresh_attachments",
                title = PcStrings.desktop("Avatar Health: Refresh Attachments"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "attachments refresh worn complexity",
            ),
            PcCommandPaletteCommand(
                id = "avatar_health.force_rebake",
                title = PcStrings.desktop("Avatar Health: Force Appearance Rebake"),
                categoryLabel = PcStrings.desktop("Avatar Recovery"),
                keywords = "rebake bom appearance textures",
            ),
        )
        val hub = automationHubPanel
        val routineCommands = if (hub != null) {
            hub.allRoutines().map { routine ->
                PcCommandPaletteCommand(
                    id = "routine:${routine.id}",
                    title = PcStrings.desktopFmt("Run Routine: {0}", routine.name),
                    categoryLabel = routine.summary.ifBlank {
                        PcStrings.desktopFmt("{0} step(s)", routine.steps.size)
                    },
                    keywords = "routine automation quick ${routine.name}",
                    onInvoke = {
                        val result = hub.startRoutine(routine)
                        statusLabel.text = when (result) {
                            QuickRoutineStartResult.STARTED ->
                                PcStrings.desktopFmt("Running routine '{0}'...", routine.name)
                            QuickRoutineStartResult.ALREADY_RUNNING ->
                                PcStrings.desktop("Another routine is already running.")
                            QuickRoutineStartResult.BLOCKED_BY_KILL_SWITCH ->
                                PcStrings.desktop("Blocked by Emergency Kill Switch.")
                        }
                    },
                )
            }
        } else {
            emptyList()
        }
        PcCommandPaletteDialog(
            owner = frame,
            extendedMode = extendedMode,
            commands = recoveryCommands + routineCommands,
            onCommand = { cmd -> executeAvatarHealthCommand(cmd.id) },
            onSelect = { entry -> selectSessionPanel(entry.id) },
        ).isVisible = true
    }

    private fun executeAvatarHealthCommand(commandId: String) {
        val coord = avatarHealthCoordinator ?: return
        when (commandId) {
            "avatar_health.full_reset" -> avatarHealthPanel?.triggerFullAvatarReset()
            "avatar_health.stop_revoke" -> avatarHealthPanel?.triggerStopAndRevoke()
            "avatar_health.stop_animations" -> {
                statusLabel.text = coord.stopAnimations().formattedMessage()
                avatarHealthPanel?.refresh()
            }
            "avatar_health.release_controls" -> {
                statusLabel.text = coord.releaseControls().formattedMessage()
                avatarHealthPanel?.refresh()
            }
            "avatar_health.reset_skeleton" -> {
                statusLabel.text = coord.resetSkeletonAndUndeform().formattedMessage()
                avatarHealthPanel?.refresh()
            }
            "avatar_health.refresh_attachments" -> {
                sessionScope.launch(Dispatchers.Default) {
                    val res = coord.refreshAttachments()
                    SwingUtilities.invokeLater {
                        statusLabel.text = res.formattedMessage()
                        avatarHealthPanel?.refresh()
                    }
                }
            }
            "avatar_health.force_rebake" -> {
                statusLabel.text = coord.forceAppearanceRebake().formattedMessage()
                avatarHealthPanel?.refresh()
            }
        }
    }

    private fun requestCloseWindow() {
        val connected = session.state.value == ConnectionState.CONNECTED
        if (PcExitGuard.shouldConfirmSessionExit(connected, AppConfig.load().confirmSessionExit)) {
            val confirmed = PcExitGuard.confirmSessionExit(frame, "exit Linkpoint PC") {
                setConfirmSessionExit(false)
            }
            if (!confirmed) return
        }
        shutdownSessionGracefully(shuttingDown = true) {
            frame.dispose()
            updateController.applyDeferredOnExit()
            AppConfig.flush()
            kotlin.system.exitProcess(0)
        }
    }

    /**
     * Shared session teardown called by [shutdownSessionGracefully].
     * Saves durable chat history archives before host teardown and
     * `session.logout()`, cancels [sessionScope] (leaving process-global
     * [appScope] active), closes background host executors, detaches the
     * update shutdown hook and status listener, and disposes detached IM
     * frames.
     */
    private fun teardownSession() {
        PcActiveSlurlRouter.detachSession(this)
        updateController.clearSessionShutdownHook()
        updateController.statusListener = null
        disconnectDialogGate.markUserInitiatedLogout()
        minimapTimer?.stop()
        calendarReminderTimer?.stop()
        calendarReminderTimer = null
        gameControlBridge?.stop()
        // O2: floating dialogs die with the frame; flush any pending
        // debounced layout save before tearing down the session window.
        dockedWindow?.disposeFloatingDialogs()
        dockedLayoutSaver?.flushAndShutdown()
        view3d?.stop()
        rlvaStatusDialog?.dispose()
        rlvaStatusDialog = null
        myEnvironmentsDialog?.dispose()
        myEnvironmentsDialog = null
        myEnvironmentsPanel = null
        eepStudioDialog?.dispose()
        eepStudioDialog = null
        eepStudioPanel = null
        eepController.resetForLogout()
        rlvaAdapter.clearAll()
        inventoryPanel?.stop()
        searchPanel?.stop()
        dirPlacesClient.stop()
        profilePanel?.stop()
        areaSearchPanel?.stop()
        objectsPanelRef?.stop()
        teleportPanel?.stop()
        worldMapPanel?.stop()
        automationRuleEngine?.onKillSwitchTriggered()
        automationHubPanel?.stop()
        pcQuickPrefsPanel?.stop()
        regionRestartBanner?.stop()
        avatarHealthPanel?.stop()
        notificationCenterPanel?.stop()
        notificationCenter.expireAndClearOnLogout()
        chatAnnouncer.stop()
        imChatAnnouncer?.stop()
        imChatAnnouncer = null
        imAnnouncerPartner = null
        groupChatAnnouncer?.stop()
        groupChatAnnouncer = null
        groupAnnouncerGroup = null
        tornOffAnnouncers.values.forEach { it.stop() }
        tornOffAnnouncers.clear()
        alertToastOverlay?.dispose()
        alertToastOverlay = null
        alertChimePlayer.close()
        alertCoordinator.reset()
        chatTranslationEngine.clearCache()
        stopAudio()
        // U-67 (T17): the session flag is cleared with the session.
        // The store key persists — the next login re-pushes it.
        recordingConsentSession.clear()
        // U-54: the history archives save BEFORE logout and BEFORE host
        // teardown — the store is cleared by teardown, and the archives
        // are the durable half. Synchronous: the window-close and update-
        // restart paths exit the process after logout returns, so a
        // collector save could race it. A dropped connection (no logout)
        // loses the in-memory rows — the archive is a cache, the service
        // re-serves them on the next pass.
        runCatching {
            val account = AppConfig.load()
            recentPeopleTracker?.let { tracker ->
                RecentPeopleStore.save(account.gridKey, account.username, tracker.snapshot())
                tracker.clear()
            }
            calendarReminderScheduler?.let { sched ->
                CalendarReminderStore.save(account.gridKey, account.username, sched.list())
            }
            ChatHistoryArchiveStore.saveAll(session, loginResult.fullName, account.gridKey, account.username)
            PcOfflineLandmarkStore().saveFromSession(
                gridKey = account.gridKey,
                accountName = account.username,
                inventoryLandmarks = runCatching { session.landmarks() }.getOrNull().orEmpty(),
                favorites = TeleportFavoritesStore.load(account.gridKey, account.username),
            )
            PcOfflineOutfitStore().saveFromSession(
                gridKey = account.gridKey,
                accountName = account.username,
                wearables = session.ownAppearance.wearables.value,
                inventory = session.inventory.value,
            )
        }
        sessionTextureFetcher?.clear()
        sessionTextureFetcher = null
        sessionScope.cancel()
        runCatching { pcChatLogHost?.close() }
        runCatching { pcPresenceHost?.close() }
        val disposeDetached = {
            // Defensive copy because each frame's windowClosed listener mutates tornOffFrames.
            val detachedFrames = tornOffFrames.values.toList()
            detachedFrames.forEach { runCatching { it.dispose() } }
            tornOffFrames.clear()
            tornOffPanes.clear()
            tornOffSendControls.clear()
            tornOffPartners = emptySet()
        }
        if (SwingUtilities.isEventDispatchThread()) {
            disposeDetached()
        } else {
            SwingUtilities.invokeLater(disposeDetached)
        }
    }

    /**
     * Shared graceful session teardown used by window closing, logout to
     * login, and immediate update restart. Runs [teardownSession] on the
     * EDT and awaits [ViewerSession.logout] with a bounded timeout before
     * invoking [onComplete] on the EDT.
     */
    private fun shutdownSessionGracefully(
        logoutTimeoutMs: Long = UPDATE_LOGOUT_TIMEOUT_MS,
        shuttingDown: Boolean = false,
        onComplete: () -> Unit,
    ) {
        if (!shutdownStarted.compareAndSet(false, true)) return
        val runTeardown = {
            connectionBanner.applyState(connectionRecovery.onLoggingOut())
            logoutButton.isEnabled = false
            applySessionControlsEnabled(false)
            statusLabel.text = PcStrings.desktop("Logging out…")
            teardownSession()
            appScope.launch {
                withTimeoutOrNull(logoutTimeoutMs) {
                    runCatching { session.logout() }
                }
                AppConfig.flush()
                if (shuttingDown) {
                    shutdownBackgroundCacheEngineSuspend(backgroundCacheEngine)
                } else {
                    runCatching {
                        withTimeoutOrNull(2_000L) {
                            backgroundCacheEngine?.flushPendingWrites()
                        }
                    }
                }
                SwingUtilities.invokeLater { onComplete() }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            runTeardown()
        } else {
            SwingUtilities.invokeLater { runTeardown() }
        }
    }

    /**
     * Log out to the login form (mirror cycle 343: the alt switcher
     * passes the profile to preselect there — the user still types
     * the password, the bridge stores none).
     */
    private fun logoutToLogin(preselect: PcLoginProfile? = null, autoLogin: Boolean = false) {
        val connected = session.state.value == ConnectionState.CONNECTED
        if (PcExitGuard.shouldConfirmSessionExit(connected, AppConfig.load().confirmSessionExit)) {
            val confirmed = PcExitGuard.confirmSessionExit(frame, "log out") {
                setConfirmSessionExit(false)
            }
            if (!confirmed) return
        }
        shutdownSessionGracefully {
            frame.dispose()
            LoginWindow(
                preselectProfile = preselect,
                autoLogin = autoLogin,
                existingUpdateController = updateController,
            ).show()
        }
    }

    /**
     * Alt-switcher Switch: log out to the login form with [profile]
     * preselected, and auto-sign in when a remembered DPAPI credential
     * exists and the target grid's Terms of Service are accepted.
     */
    private fun switchToSavedAccount(profile: PcLoginProfile) {
        val canAutoLogin = PcCredentialStore.shared.hasCredential(profile.gridKey, profile.name) &&
            AppConfig.load().tosAccepted(profile.gridKey)
        logoutToLogin(profile, autoLogin = canAutoLogin)
    }

    private fun applyAudioMixerState(next: AudioMixerState, commitPersist: Boolean) {
        val clamped = next.clamped()
        audioMixerState = clamped
        val masterGain = clamped.effectiveGain(AudioChannel.MASTER)
        val masterOn = !clamped.masterMuted
        soundScene?.masterVolume = masterGain
        soundScene?.enabled = masterOn
        if (!masterOn) {
            soundScene?.stopAll()
            soundPreviewController?.stop()
        }
        soundBackend?.refreshCategoryGains()

        parcelAudioPlayer?.applyMixerState(clamped)

        voiceEngine?.setPlayoutVolume(
            clamped.effectiveGain(AudioChannel.VOICE),
            clamped.isEffectivelyMuted(AudioChannel.VOICE),
        )

        syncingAudioControls = true
        try {
            masterMuteButton.text = if (clamped.masterMuted) "Muted" else "Audio On"
            mediaToggleButton.text = if (clamped.mediaMuted) "Media Off" else "Media On"
            audioMixerPopover?.syncFromState(clamped)
        } finally {
            syncingAudioControls = false
        }
        soundStatusLabel.text = soundStatusText()
        if (commitPersist) {
            AppConfig.load().withAudioMixerState(clamped).save()
        }
    }

    private fun updateMusicUi(snap: ParcelMusicSnapshot) {
        val active = snap.state.isActive
        val hasUrl = snap.url.isNotBlank() || StreamUrlValidator.isValid(session.parcel.value?.musicUrl)
        syncingAudioControls = true
        try {
            musicToggleButton.isEnabled = active || hasUrl
            musicToggleButton.text = when (snap.state) {
                ParcelMusicState.PLAYING -> "Pause Music"
                ParcelMusicState.CONNECTING, ParcelMusicState.BUFFERING, ParcelMusicState.RECONNECTING -> "Stop Music"
                else -> "Play Music"
            }
        } finally {
            syncingAudioControls = false
        }
        val title = snap.displayTitle
        val shortTitle = when {
            title.isNotBlank() -> {
                val clipped = if (title.length > 48) title.take(47) + "…" else title
                "♪ $clipped"
            }
            snap.state == ParcelMusicState.CONNECTING -> "♪ Connecting…"
            snap.state == ParcelMusicState.BUFFERING -> "♪ Buffering…"
            snap.state == ParcelMusicState.RECONNECTING -> "♪ Reconnecting…"
            snap.state == ParcelMusicState.ERROR -> "♪ ${snap.errorMessage.take(48)}"
            else -> ""
        }
        musicTitleLabel.text = shortTitle
        musicTitleLabel.toolTipText = title.takeIf { it.isNotBlank() } ?: snap.errorMessage.takeIf { it.isNotBlank() }
        parcelPanelComp?.refresh()
    }

    private fun soundStatusText(): String {
        val scene = soundScene ?: return " "
        if (!scene.enabled) return "Master muted"
        val n = soundBackend?.activeCount ?: 0
        return if (n == 0) "Sound on (${audioMixerState.masterVolume}%)" else "Sound on (${audioMixerState.masterVolume}%) · $n playing"
    }

    /** One sound-scene evaluation: the listener stands where the avatar stands, facing its way. */
    private fun tickSound() {
        val scene = soundScene ?: return
        val selfId = session.selfId ?: return
        val self = session.scene.findByFullId(selfId) ?: return
        val (pos, rot) = session.scene.worldTransform(self) ?: return
        val forward = rot.rotate(app.linkpoint.core.scene.Vec3(1f, 0f, 0f))
        scene.tick(Listener(pos, forward), session.scene)
        val text = soundStatusText()
        SwingUtilities.invokeLater { if (soundStatusLabel.text != text) soundStatusLabel.text = text }
    }

    private fun stopAudio() {
        voicePanel?.stop()
        runCatching { parcelAudioPlayer?.release() }
        outfitsPanelComp?.stop()
        runCatching { soundPreviewController?.stop() }
        runCatching { soundScene?.stopAll() }
        runCatching { soundBackend?.shutdown() }
    }

    private fun collectSession() {
        val sessionConfig = AppConfig.load()
        // Object-media auto-play (design §6, Phase 5 playback, mirror cycle 67):
        // loaded before connect, per-account, surviving disconnect — the
        // same pattern as the animesh settings below. The session reads
        // these values on the next entry arrival.
        mediaAutoPlayEnable = sessionConfig.mediaAutoPlayEnable
        mediaTentativeAutoPlay = sessionConfig.mediaTentativeAutoPlay
        sharedMediaEnabled = sessionConfig.sharedMediaEnabled
        webViewStorage.onGridSwitched(gridKey)
        parcelAudioPlayer?.updatePreferences(
            musicOn = sessionConfig.parcelMusicEnabled,
            musicVol = sessionConfig.parcelMusicVolume,
            mediaOn = sessionConfig.parcelMediaEnabled,
            mediaVol = sessionConfig.parcelMediaVolume,
        )
        // U-58: apply this account's stored animesh settings before the
        // session connects. The settings are per-account and are not
        // cleared on connect/disconnect; the core owns the shape and the
        // defaults — the shell only hands over what it persisted.
        session.setAnimeshSettings(sessionConfig.toAnimeshSettings())
        // U-59: the same pattern for macro settings — applied before
        // connect, per-account, surviving disconnect. The automation
        // file runs once, after a successful connect, as LOCAL_FILE;
        // a missing or blank file is the normal first-run state and
        // runs nothing.
        // U-60: the same pattern for the text-mode fetch gate — applied
        // before connect, per-account, surviving disconnect. The mode
        // toggle itself applies at the next login (the session window
        // keeps its current shape until then); the gate is live on the
        // next fetch.
        session.updateTextModeSettings(TextModeStore.loadSettings())
        // U-61: the same pattern for camera presets — applied before
        // connect, per-account, surviving disconnect. The shell owns the
        // per-account file next to the app; the core owns the format.
        session.updateCameraPresetSettings(CameraPresetStore.loadSettings())
        // U-62: the same pattern for voice-processing settings — applied
        // before connect, per-account, surviving disconnect. The shell
        // owns the per-account file next to the app; the core owns the
        // format (and the tolerant parse, so a corrupt file fails safe
        // to the viewer defaults).
        session.updateVoiceProcessingSettings(VoiceProcessingStore.loadSettings())
        // U-63: the same pattern for the language preference — loaded
        // before connect, per-account, surviving disconnect. The shell
        // owns the per-account file next to the app; the core owns the
        // format (and the tolerant parse, so a corrupt file fails safe
        // to the defaults). A set purge flag means the resolved
        // language changed since the last start (EXT-8308): the bridge
        // holds no persistent inventory-name cache to purge (inventory
        // is fetched fresh each session — 0 inventory.*cache hits in
        // pc-seed), so the flag is cleared with nothing to purge. The
        // WinUI shell performs the real purge when it lands its own
        // cache.
        session.loadLanguagePreference(
            LanguagePreferenceStore.readText(sessionConfig.gridKey, sessionConfig.username),
        )
        if (session.languagePreference.value.purgeCacheOnNextStartup) {
            session.markLanguageCachePurged()
        }
        // U-65: the same pattern for message rules + chat commands —
        // loaded before connect, per-account, surviving disconnect.
        // The shell owns the per-account files next to the app; the
        // core owns the format (and the tolerant parse, so a corrupt
        // file fails safe to the defaults: Omnifilter OFF, CmdLine
        // ON). The corrupt file is left on disk, never deleted,
        // never silently repaired (spec §8).
        session.loadOmnifilterSettings(OmnifilterStore.readText(sessionConfig.gridKey, sessionConfig.username))
        session.loadCmdLineSettings(CmdLineStore.readText(sessionConfig.gridKey, sessionConfig.username))
        // U-67: the same pattern for recording consent — pushed once
        // at login from the stored value, always, even when it is the
        // default true (spec §2.2). The push target today is the
        // bridge's own session flag: the core has no recording-consent
        // flag yet (B8.17 unlanded), so there is no
        // lp_set_recording_consent to call — the core push is pending,
        // not faked. The Settings toggle was initialised from the same
        // store in show(), so the two agree.
        recordingConsentSession.apply(
            RecordingConsentStore.loadConsent(sessionConfig.gridKey, sessionConfig.username),
        )
        updateRecordingConsentPill()
        connectSession()
        sessionScope.launch {
            session.soundEvents.collect { e -> soundScene?.onEvent(e) }
        }
        sessionScope.launch {
            while (true) {
                runCatching { tickSound() }
                kotlinx.coroutines.delay(120)
            }
        }
        sessionScope.launch {
            session.state.collect { state ->
                val bannerState = connectionRecovery.onConnectionState(state)
                SwingUtilities.invokeLater {
                    if (state == ConnectionState.DISCONNECTED) {
                        statusLabel.announceError("Disconnected.", assertive = true)
                    } else {
                        @Suppress("REDUNDANT_ELSE_IN_WHEN")
                        statusLabel.text = when (state) {
                            ConnectionState.CONNECTED -> "Connected."
                            ConnectionState.CONNECTING -> "Connecting to the region…"
                            ConnectionState.LOGGING_OUT -> "Logging out…"
                            ConnectionState.DISCONNECTED -> "Disconnected."
                            else -> "Reconnecting to the region…"
                        }
                    }
                    connectionBanner.applyState(bannerState)
                    applySessionControlsEnabled(state == ConnectionState.CONNECTED)
                    updateHeader()
                    assetUploadPanel?.refreshSessionState()
                    // Mirror cycle 339: a dropped session stops any
                    // active client-side AO override cleanly (Android
                    // ViewerHost :449 + reset()).
                    if (state == ConnectionState.DISCONNECTED) pcAoHost?.onDisconnected()
                    // Mirror cycle 340: a dropped session resets the
                    // chat-log watermark too (Android ViewerHost :449)
                    // — entry ids are session-local, so a stale
                    // watermark would swallow the next session's lines.
                    if (state == ConnectionState.DISCONNECTED) pcChatLogHost?.onDisconnected()
                    // Mirror cycle 343: a dropped session clears the
                    // presence reply history + resets the status to
                    // ONLINE (same session-local rule as the chat log).
                    if (state == ConnectionState.DISCONNECTED) pcPresenceHost?.onDisconnected()
                    if (state == ConnectionState.DISCONNECTED) {
                        chatTranslationEngine.clearCache()
                        outboxReconnectReviewOffered = false
                    }
                    if (state == ConnectionState.CONNECTED && !outboxReconnectReviewOffered) {
                        val scope = currentAccountOutboxScope()
                        if (PcOfflineOutboxStore.shared.hasPendingItems(scope)) {
                            outboxReconnectReviewOffered = true
                            openReconnectOutboxReviewDialog()
                        }
                    }
                    if (disconnectDialogGate.onConnectionState(state)) {
                        showDisconnectDialog("Connection to the region was lost.")
                    }
                }
            }
        }
        // Single unified parcel audio coordinator collector (session.state, parcel, parcelMedia, mediaPlayback).
        sessionScope.launch {
            val audio = parcelAudioPlayer ?: return@launch
            fun syncParcelAudio() {
                val connected = session.state.value == app.linkpoint.core.model.ConnectionState.CONNECTED
                val parcel = session.parcel.value
                val pm = session.parcelMedia.value
                val pb = session.mediaPlayback.value
                audio.updateFromSession(
                    isConnected = connected,
                    musicUrl = parcel?.musicUrl,
                    media = pm,
                    simState = pb.state,
                    simLoop = pb.loop,
                )
                SwingUtilities.invokeLater {
                    parcelPanelRef?.refresh()
                    parcelPanelComp?.refresh()
                    updateMusicUi(audio.toMusicSnapshot())
                }
            }
            launch { session.state.collect { syncParcelAudio() } }
            launch { session.parcel.collect { syncParcelAudio() } }
            launch { session.parcelMedia.collect { syncParcelAudio() } }
            launch { session.mediaPlayback.collect { syncParcelAudio() } }
            launch {
                audio.state.collect {
                    SwingUtilities.invokeLater {
                        parcelPanelRef?.refresh()
                        parcelPanelComp?.refresh()
                        updateMusicUi(audio.toMusicSnapshot())
                    }
                }
            }
        }
        sessionScope.launch {
            val inFlight = java.util.Collections.synchronizedSet(HashSet<Uuid>())
            while (true) {
                kotlinx.coroutines.delay(1_500)
                val objs = session.scene.snapshot()
                if (objs.isNotEmpty()) {
                    mediaTracker.syncFromScene(objs)
                    val capUrl = session.capabilities.value["ObjectMedia"] ?: extraObjectMediaCaps["ObjectMedia"]
                    val planned = mediaTracker.planFetches(capUrl, System.currentTimeMillis(), inFlight)
                    for (req in planned) {
                        if (inFlight.add(req.fullId)) {
                            launch {
                                try {
                                    mediaPlayback.fetchObjectMedia(capUrl!!, req.fullId, req.versionRaw)
                                } finally {
                                    inFlight.remove(req.fullId)
                                }
                            }
                        }
                    }
                }
            }
        }
        sessionScope.launch { session.region.collect { region ->
            // Object-media playback (design §6, Phase 5, mirror cycle 67):
            // region change clears the tracked media state, the impls and
            // the queued frames — the trunk's `ViewerSession` rule (clear
            // on connect / region-switch). The first connect emits a region
            // into fresh state, so the clear is a no-op there; disconnect
            // emits null and clears too.
            mediaTracker.clearOnRegionChange()
            mediaPlayback.clear()
            notificationCenter.onRegionChanged(region?.name)
            publishAutomationSnapshot()
            BugReports.setContext("region", region?.name ?: "")
            if (region != null && !region.name.isNullOrBlank()) {
                val pos = region.position
                teleportNav?.onRegionArrived(
                    regionName = region.name,
                    x = pos?.getOrNull(0)?.toInt()?.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
                        ?: PcSlurlParser.DEFAULT_X,
                    y = pos?.getOrNull(1)?.toInt()?.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
                        ?: PcSlurlParser.DEFAULT_Y,
                    z = pos?.getOrNull(2)?.toInt()?.coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z)
                        ?: PcSlurlParser.DEFAULT_Z,
                )
            }
            SwingUtilities.invokeLater {
                if (region?.handle != lastNearbyRegionHandle) {
                    nearbyRangeInitialized = false
                    nearbyInChatRange = emptyMap()
                    lastNearbyRegionHandle = region?.handle
                }
                updateHeader()
                minimapPanel?.updateRegion(region)
                if (region != null) {
                    worldMapPanel?.updateCurrentRegion(
                        handle = region.handle,
                        regionName = region.name,
                        nearbyCount = session.nearby.value.size,
                    )
                }
                teleportPanel?.refresh()
            }
        } }
        sessionScope.launch { session.teleportSession.collect { tpState ->
            teleportNav?.onCoreTeleportSession(tpState)
        } }
        sessionScope.launch {
            session.parcel.collect {
                publishAutomationSnapshot()
            }
        }
        sessionScope.launch { session.capabilities.collect { SwingUtilities.invokeLater { assetUploadPanel?.refreshSessionState() } } }
        sessionScope.launch { session.inventory.collect { SwingUtilities.invokeLater { assetUploadPanel?.refreshSessionState() } } }
        sessionScope.launch { session.balance.collect { SwingUtilities.invokeLater { updateHeader(); assetUploadPanel?.refreshSessionState() } } }
        sessionScope.launch {
            session.chat.collect { entries ->
                val consumedRlvaIds = rlvaAdapter.onChatSnapshot(entries)
                SwingUtilities.invokeLater {
                    appendFreshLocalEntries(entries, consumedRlvaIds)
                    // Mirror cycle 90 (PR #12): polite coalesced chat
                    // announcements (scrollback suppressed on mount).
                    chatAnnouncer.onChatSnapshot(entries)
                    // Mirror cycle 340: the same snapshot feeds the
                    // per-account chat log (PcChatLogHost dedups by
                    // entry id, as Android's lastRecordedChatId).
                    pcChatLogHost?.noteChatEntries(entries)
                    // Mirror cycle 343: the same snapshot feeds the
                    // presence auto-reply (PcPresenceHost dedups by
                    // entry id and replies only to fresh 1:1 IMs).
                    pcPresenceHost?.noteChatEntries(entries)
                    // U-55: a fresh IM entry pulses the gamepad rumble.
                    gameControlBridge?.noteChatEntries(entries)
                    // Recent People tracker: derive local chat & IM encounters with zero extra packets.
                    if (recentPeopleTracker?.onChatSnapshot(
                            chatEntries = entries,
                            selfId = session.selfId,
                            regionName = session.region.value?.name,
                            nameResolver = { uid -> session.nameOf(uid) },
                        ) == true
                    ) {
                        recentPeoplePanel?.refresh()
                    }
                    val snapshot = session.chat.value
                    val groupIds = currentGroupIds()
                    val knownGroupIds = knownGroupIdsForAlerts(groupIds)
                    val groupNames = session.groups.value.associate { it.id to it.name }
                    val activeGroup = if (groupsList.isShowing) selectedGroup else null
                    val activeIm = if (imTranscript.isShowing) selectedPartner else null
                    val chatAlerts = alertCoordinator.onChatSnapshot(
                        entries = entries,
                        selfId = session.selfId,
                        knownGroupIds = knownGroupIds,
                        groupNames = groupNames,
                        groupSnoozes = groupSnoozes,
                        activeGroupId = activeGroup,
                        activeImPartnerId = activeIm,
                        prefs = alertPrefs,
                        presenceStatus = pcPresenceHost?.status ?: PcPresenceStatus.ONLINE,
                        windowFocused = frame.isFocused,
                        nowMs = System.currentTimeMillis(),
                        canShowNames = rlvaAdapter.canShowNames(),
                    )
                    val groupedOneToOne = groupedOneToOneImConversations(snapshot, groupIds)
                    updateConversationList(groupedOneToOne)
                    renderImTranscript(groupedOneToOne)
                    renderTornOffTranscripts(groupedOneToOne)
                    val groupEntries = currentGroupChatEntries(snapshot, groupIds)
                    if (groupEntries != lastGroupChatEntries) {
                        lastGroupChatEntries = groupEntries
                        rebuildGroupRows()
                        renderGroupTranscript()
                    }
                    dispatchAlertDispatches(chatAlerts)
                    refreshAlertBadges()
                }
            }
        }
        sessionScope.launch {
            session.conversationStore.conversations.collect {
                SwingUtilities.invokeLater {
                    conversationList.repaint()
                    refreshImTypingLabel()
                    refreshAlertBadges()
                }
            }
        }
        sessionScope.launch {
            session.transactionHistory.entries.collect { entries ->
                SwingUtilities.invokeLater { rebuildTransactions(entries) }
            }
        }
        sessionScope.launch {
            session.muteStore.entries.collect { entries ->
                SwingUtilities.invokeLater { rebuildMute(entries) }
            }
        }
        sessionScope.launch {
            session.friends.collect { friends ->
                SwingUtilities.invokeLater {
                    val friendAlerts = alertCoordinator.onFriendsSnapshot(
                        friends = friends,
                        prefs = alertPrefs,
                        presenceStatus = pcPresenceHost?.status ?: PcPresenceStatus.ONLINE,
                        windowFocused = frame.isFocused,
                        nowMs = System.currentTimeMillis(),
                    )
                    rebuildFriends(friends)
                    minimapPanel?.updateFriends(friends)
                    refreshConversationTitles()
                    dispatchAlertDispatches(friendAlerts)
                }
            }
        }
        sessionScope.launch {
            session.nearby.collect { nearby ->
                SwingUtilities.invokeLater {
                    rebuildNearby(nearby)
                    minimapPanel?.updateNearby(nearby, session.selfId)
                    if (recentPeopleTracker?.onNearbySnapshot(
                            nearby = nearby,
                            selfId = session.selfId,
                            regionName = session.region.value?.name,
                            nowMs = System.currentTimeMillis(),
                            nameResolver = { uid -> session.nameOf(uid) },
                        ) == true
                    ) {
                        recentPeoplePanel?.refresh()
                    }
                    refreshConversationTitles()
                }
            }
        }
        sessionScope.launch {
            session.offers.collect { offers ->
                SwingUtilities.invokeLater {
                    val offerAlerts = alertCoordinator.onOffersSnapshot(
                        offers = offers,
                        prefs = alertPrefs,
                        presenceStatus = pcPresenceHost?.status ?: PcPresenceStatus.ONLINE,
                        windowFocused = frame.isFocused,
                        nowMs = System.currentTimeMillis(),
                    )
                    rebuildOffers(offers)
                    dispatchAlertDispatches(offerAlerts)
                }
            }
        }
        sessionScope.launch {
            session.groups.collect { groups ->
                SwingUtilities.invokeLater {
                    rebuildGroupsList()
                    refreshAllOpenGroupInspectors()
                    // Group ids arriving also settles which chat entries
                    // are group traffic — refresh both IM views.
                    lastGroupChatEntries = null
                    val groupIds = groups.mapTo(HashSet(groups.size)) { it.id }
                    val groupedOneToOne = groupedOneToOneImConversations(session.chat.value, groupIds)
                    updateConversationList(groupedOneToOne)
                    renderImTranscript(groupedOneToOne)
                    renderTornOffTranscripts(groupedOneToOne)
                    if (activeGroupId != null && groups.none { it.id == activeGroupId }) {
                        activeGroupId = null
                    }
                    renderGroupTranscript()
                    renderNotices()
                    renderGroupInfo()
                }
            }
        }
        // Group notices (U-14, C2): the list reply and the full-notice
        // store both re-render the Notices view for the selected group.
        sessionScope.launch {
            session.groupStore.noticeLists.collect {
                SwingUtilities.invokeLater {
                    renderNotices()
                    refreshAllOpenGroupInspectors()
                }
            }
        }
        sessionScope.launch {
            session.groupStore.notices.collect { map ->
                SwingUtilities.invokeLater {
                    map.values.forEach { n ->
                        groupUnreadTracker.recordNotice(n.groupId, n.groupId == selectedGroup)
                    }
                    renderNotices()
                    refreshAllOpenGroupInspectors()
                }
            }
        }
        sessionScope.launch {
            session.groupStore.sessionRosters.collect {
                SwingUtilities.invokeLater { refreshGroupRosterSidebar() }
            }
        }
        sessionScope.launch {
            session.groupStore.profiles.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.roles.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.members.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.roleMembers.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.banLists.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.parcels.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        sessionScope.launch {
            session.groupStore.accounting.collect { SwingUtilities.invokeLater { refreshAllOpenGroupInspectors() } }
        }
        // Group Info (Phase B): profile, roles, and members flows update the Group Info sub-pane.
        sessionScope.launch {
            session.groupStore.profiles.collect { profiles ->
                val gid = selectedGroup
                val founderId = gid?.let { profiles[it]?.founderId }?.takeIf { it != Uuid.ZERO }
                if (gid != null && profiles.containsKey(gid)) {
                    SwingUtilities.invokeLater {
                        groupInfoTimedOut -= gid
                        renderGroupInfo()
                    }
                }
                if (founderId != null && session.nameOf(founderId) == null) {
                    runCatching { session.resolveNames(listOf(founderId)) }
                    SwingUtilities.invokeLater { renderGroupInfo() }
                }
            }
        }
        sessionScope.launch {
            session.groupStore.roles.collect { SwingUtilities.invokeLater { renderGroupInfo() } }
        }
        sessionScope.launch {
            session.groupStore.members.collect { membersByGroup ->
                SwingUtilities.invokeLater { renderGroupInfo() }
                val gid = selectedGroup ?: return@collect
                val missing = membersByGroup[gid].orEmpty()
                    .map { it.id }
                    .filter { session.nameOf(it) == null }
                    .distinct()
                    .take(100)
                if (missing.isNotEmpty()) {
                    runCatching { session.resolveNames(missing) }
                    SwingUtilities.invokeLater { renderGroupInfo() }
                }
            }
        }
        // Mirror cycle 82 (PR #5): chat-session invitations re-render the
        // strip and the conversation rows (an invite's group may be
        // unknown to the membership list).
        sessionScope.launch {
            session.groupStore.invites.collect {
                SwingUtilities.invokeLater { updateInvitesStrip(); rebuildGroupRows() }
            }
        }
        sessionScope.launch {
            session.notices.collect { notice ->
                // U-55: a completed teleport pulses the gamepad rumble.
                if (notice is ViewerNotice.Teleport) gameControlBridge?.rumbleTeleport()
                val text = when (notice) {
                    is ViewerNotice.Teleport -> notice.text
                    is ViewerNotice.Disconnected -> "Disconnected: ${notice.reason}"
                    is ViewerNotice.Error -> notice.text
                }
                SwingUtilities.invokeLater {
                    statusLabel.text = text
                    appendLocalLine(text, systemAttrs())
                    if (notice is ViewerNotice.Disconnected && disconnectDialogGate.onDisconnectNotice()) {
                        showDisconnectDialog(notice.reason)
                    }
                }
            }
        }
        // U-58: the animesh line on the Nearby tab follows the store and
        // the control-avatar cost map. Either flow changing recomputes
        // the line from both current values.
        sessionScope.launch {
            session.animesh.objects.collect {
                SwingUtilities.invokeLater { updateAnimeshLine() }
            }
        }
        sessionScope.launch {
            session.controlAvatarComplexity.collect {
                SwingUtilities.invokeLater { updateAnimeshLine() }
            }
        }
        // U-57: the warning-bar line follows the complexity map, the
        // render settings, and the region report. Either flow changing
        // recomputes the line from all current values (the nearby list
        // itself refreshes it via rebuildNearby).
        sessionScope.launch {
            session.avatarComplexity.collect {
                SwingUtilities.invokeLater { updateRenderWarningLine() }
            }
        }
        sessionScope.launch {
            session.renderSettings.collect {
                SwingUtilities.invokeLater { updateRenderWarningLine() }
            }
        }
        sessionScope.launch {
            session.renderInfoRegion.collect {
                SwingUtilities.invokeLater { updateRenderWarningLine() }
            }
        }
    }

    // ---- local chat ------------------------------------------------------------

    private fun appendLocalLine(text: String, attrs: SimpleAttributeSet) {
        val doc = localChatPane.styledDocument
        runCatching { ChatLinkController.appendLineWithLinks(doc, text, attrs) }
        localChatPane.caretPosition = doc.length
    }

    private fun appendLocalSpan(text: String, attrs: SimpleAttributeSet) {
        val doc = localChatPane.styledDocument
        runCatching { doc.insertString(doc.length, text, attrs) }
        localChatPane.caretPosition = doc.length
    }

    private fun appendFreshLocalEntries(entries: List<ChatEntry>, suppressedIds: Set<Long> = emptySet()) {
        val fresh = entries.filter { it.kind != ChatKind.IM && it.id !in shownLocalIds }
        if (fresh.isEmpty()) return
        shownLocalIds.addAll(fresh.map { it.id })
        val canShowNames = rlvaAdapter.canShowNames()
        for (entry in fresh) {
            if (entry.kind == ChatKind.SYSTEM &&
                (RegionRestartAlertParser.isRestartMessage(body = entry.text) ||
                    RegionRestartAlertParser.isCancellationMessage(body = entry.text))
            ) {
                notificationCenter.recordSimulatorAlert(
                    message = entry.text,
                    currentRegionName = session.region.value?.name,
                )
            }
            if (entry.id in suppressedIds) continue
            val displayEntry = if (!canShowNames && entry.kind == ChatKind.LOCAL && !entry.outgoing) {
                entry.copy(fromName = PcRlvaUiGates.displayResidentName(entry.fromName, canShowNames = false))
            } else {
                entry
            }
            val line = formatLocalChatLine(displayEntry)
            val mentioned = entry.kind != ChatKind.SYSTEM && MentionDetector.isMentionFor(entry, loginResult.fullName)
            val attrs = when {
                mentioned -> mentionAttrs()
                entry.kind == ChatKind.SYSTEM -> systemAttrs()
                entry.kind == ChatKind.OBJECT_IM -> objectAttrs()
                else -> normalAttrs
            }
            if (mentioned) {
                chatLiveRegion.announce("${entry.fromName} mentioned you in local chat")
            }
            // U-74 (mirror cycle 43, spec §3): the colourblind preset
            // recolours the chat NAME span only — the timestamp and the
            // body keep the line's own attributes. System lines carry
            // no name span (italic gray, unchanged by any preset).
            val parts = if (entry.kind == ChatKind.SYSTEM) null else AccessibilityCues.splitChatLine(line)
            if (parts == null) {
                appendLocalLine(line, attrs)
            } else {
                val kind = when {
                    entry.kind == ChatKind.OBJECT_IM -> ChatCueKind.OBJECT
                    entry.outgoing -> ChatCueKind.SELF
                    else -> ChatCueKind.OTHER_AVATAR
                }
                appendLocalSpan(parts.timestamp, attrs)
                val nameColor = AccessibilityCues.chatNameColor(kind, accessibilitySettings.colourblind)
                if (nameColor != null) {
                    val nameAttrs = SimpleAttributeSet().apply {
                        StyleConstants.setForeground(this, nameColor)
                    }
                    appendLocalSpan(parts.name, nameAttrs)
                } else {
                    appendLocalSpan(parts.name, attrs)
                }
                appendLocalLine(parts.body, attrs)
            }
            if (entry.kind == ChatKind.LOCAL && !entry.outgoing) {
                maybeAutoTranslateLocalEntry(displayEntry)
            }
        }
        localFindBar?.refreshIfVisible()
    }

    // ---- IM conversations --------------------------------------------------------

    private fun openConversation(partner: Uuid) {
        manualPartners += partner
        selectedPartner = partner
        // Mark the conversation active/read in the core immediately so opening
        // from a toast or Friends/Nearby clears its unread badge at once.
        val sessionKey = session.selfId?.let { app.linkpoint.core.net.Messages.imSessionId(it, partner) }
        if (sessionKey != null) {
            runCatching { session.setActiveConversation(sessionKey) }
        }
        // U-54: opening a conversation asks for its history first —
        // the prioritized sync, so the newest rows arrive without
        // waiting for the hourly list refresh. No-op when the caps are
        // absent or history is gated off; never a login failure.
        runCatching { session.requestChatHistory(partner) }
        rebuildConversations()
        refreshAlertBadges()
        // O2: in docked mode the Messages tab is the Chat panel's IM
        // mode, not a tab selection.
        selectSessionPanel("chat.im")
        imField.requestFocusInWindow()
    }

    private fun knownGroupIdsForAlerts(groupIds: Set<Uuid> = currentGroupIds()): Set<Uuid> {
        val known = HashSet<Uuid>(groupIds.size + openGroups.size)
        known.addAll(groupIds)
        known.addAll(openGroups)
        for (notice in session.groupStore.notices.value.values) {
            known.add(notice.groupId)
        }
        for (invite in session.groupStore.invites.value) {
            known.add(invite.sessionId)
        }
        return known
    }

    private fun saveAlertPrefsFromUi() {
        val updated = AppConfig.load().copy(
            alertImEnabled = alertImBox.isSelected,
            alertGroupEnabled = alertGroupBox.isSelected,
            alertOfferEnabled = alertOfferBox.isSelected,
            alertFriendOnlineEnabled = alertFriendOnlineBox.isSelected,
            alertToastsEnabled = alertToastsBox.isSelected,
            alertSoundsEnabled = alertSoundsBox.isSelected,
            alertTaskbarFlashEnabled = alertTaskbarFlashBox.isSelected,
        )
        updated.save()
        alertPrefs = PcAlertPrefs.fromConfig(updated)
    }

    private fun dispatchAlertDispatches(dispatches: List<PcAlertDispatch>) {
        if (dispatches.isEmpty()) return
        for (d in dispatches) {
            if (d.showToast) {
                alertToastOverlay?.showToast(d.event)
            }
            if (d.playChime) {
                alertChimePlayer.playAsync(d.event.category)
            }
            if (d.flashTaskbar) {
                requestTaskbarAttention()
            }
        }
    }

    private fun requestTaskbarAttention() {
        if (frame.isFocused) return
        runCatching {
            if (java.awt.Taskbar.isTaskbarSupported()) {
                val tb = java.awt.Taskbar.getTaskbar()
                if (tb.isSupported(java.awt.Taskbar.Feature.USER_ATTENTION_WINDOW)) {
                    tb.requestWindowUserAttention(frame)
                }
            }
        }
    }

    private fun handleAlertToastClick(event: PcAlertEvent) {
        if (frame.extendedState and java.awt.Frame.ICONIFIED != 0) {
            frame.extendedState = frame.extendedState and java.awt.Frame.ICONIFIED.inv()
        }
        frame.toFront()
        when (val target = event.target) {
            is PcAlertTarget.Im -> openConversation(target.partnerId)
            is PcAlertTarget.Group -> openGroupConversation(target.groupId)
            is PcAlertTarget.Offer -> focusOffer(target.offerId)
            is PcAlertTarget.Friend -> focusFriend(target.friendId)
            is PcAlertTarget.CalendarReminder -> {
                selectSessionPanel("calendar")
                if (!target.gridKey.equals(gridKey, ignoreCase = true)) {
                    statusLabel.text = PcStrings.desktop("Blocked cross-grid teleport: reminder belongs to ${target.gridKey}.")
                } else if (target.slurl.isNotBlank()) {
                    val nav = teleportNav
                    if (nav != null) {
                        applyTeleportResolution(nav.teleportToInput(target.slurl), statusLabel) { msg ->
                            statusLabel.text = msg
                        }
                    }
                }
            }
        }
    }

    private fun openGroupConversation(groupId: Uuid) {
        selectedGroup = groupId
        val idx = (0 until groupsModel.size()).firstOrNull { groupsModel.getElementAt(it).id == groupId }
        if (idx != null) {
            groupsList.selectedIndex = idx
            groupsList.ensureIndexIsVisible(idx)
        }
        alertCoordinator.clearGroupUnread(groupId)
        rebuildGroupRows()
        renderGroupTranscript()
        renderNotices()
        selectSessionPanel("groups")
    }

    private fun focusOffer(offerId: Uuid) {
        val idx = (0 until offersModel.size()).firstOrNull { offersModel.getElementAt(it).id == offerId }
        if (idx != null) {
            offersList.selectedIndex = idx
            offersList.ensureIndexIsVisible(idx)
            updateOfferDetail()
        }
        selectSessionPanel("offers")
    }

    private fun focusFriend(friendId: Uuid) {
        val idx = (0 until friendsModel.size()).firstOrNull { friendsModel.getElementAt(it).id == friendId }
        if (idx != null) {
            friendsList.selectedIndex = idx
            friendsList.ensureIndexIsVisible(idx)
        }
        selectSessionPanel("friends")
    }

    private fun refreshAlertBadges() {
        val badges = PcAlertBadges(
            imUnread = runCatching { session.totalUnreadCount }.getOrDefault(0),
            groupUnread = alertCoordinator.totalGroupUnread(),
            offerCount = offersModel.size(),
        )
        categorizedTabs?.setPanelTitle("chat.im", badges.messagesTabTitle)
        categorizedTabs?.setPanelTitle("groups", badges.groupsTabTitle)
        categorizedTabs?.setPanelTitle("offers", badges.offersTabTitle)
        dockedWindow?.setChatModeBadges(badges.imUnread, badges.groupUnread)
        dockedWindow?.setPanelTitle("chat.im", badges.messagesTabTitle)
        dockedWindow?.setPanelTitle("groups", badges.groupsTabTitle)
        dockedWindow?.setPanelTitle("offers", badges.offersTabTitle)
    }

    private fun currentGroupIds(): Set<Uuid> =
        session.groups.value.mapTo(HashSet()) { it.id }

    private fun groupedOneToOneImConversations(
        entries: List<ChatEntry> = session.chat.value,
        groupIds: Set<Uuid> = currentGroupIds(),
    ): Map<Uuid, List<ChatEntry>> =
        groupImConversations(entries.filterNot { isGroupSessionEntry(it, groupIds) })

    private fun currentGroupChatEntries(entries: List<ChatEntry>, groupIds: Set<Uuid>): List<ChatEntry> {
        val knownGroupIds = HashSet<Uuid>(groupIds.size + openGroups.size)
        knownGroupIds.addAll(groupIds)
        knownGroupIds.addAll(openGroups)
        for (notice in session.groupStore.notices.value.values) {
            knownGroupIds.add(notice.groupId)
        }
        for (invite in session.groupStore.invites.value) {
            knownGroupIds.add(invite.sessionId)
        }
        if (knownGroupIds.isEmpty()) return emptyList()
        return entries.filter { it.kind == ChatKind.IM && it.sessionId != null && it.sessionId in knownGroupIds }
    }

    private fun rebuildConversations() {
        val grouped = groupedOneToOneImConversations()
        updateConversationList(grouped)
        renderImTranscript(grouped)
        renderTornOffTranscripts(grouped)
    }

    private fun updateConversationList(grouped: Map<Uuid, List<ChatEntry>>) {
        val friendNames = indexFriendNames(session.friends.value)
        val nearbyNames = indexNearbyNames(session.nearby.value)
        val incomingNames = HashMap<Uuid, String>(grouped.size)
        for ((partner, list) in grouped) {
            list.lastOrNull { !it.outgoing && it.fromName.isNotBlank() }?.let {
                incomingNames[partner] = it.fromName
            }
        }
        fallbackIncomingNames = incomingNames
        var summaries = conversationSummariesFromGrouped(grouped, friendNames, nearbyNames)
        val have = summaries.mapTo(HashSet(summaries.size)) { it.partnerId }
        val extras = manualPartners.filter { it !in have }.map { p ->
            ConversationSummary(p, conversationDisplayName(p, emptyList(), friendNames, nearbyNames), "", 0L, 0)
        }
        summaries = summaries + extras
        if (summaries != currentConversationSummaries) {
            currentConversationSummaries = summaries
            updatingConversations = true
            try {
                conversationModel.clear()
                summaries.forEach { conversationModel.addElement(it) }
                val sel = selectedPartner
                if (sel != null) {
                    val idx = summaries.indexOfFirst { it.partnerId == sel }
                    if (idx >= 0) conversationList.selectedIndex = idx
                }
            } finally {
                updatingConversations = false
            }
        } else {
            val sel = selectedPartner
            if (sel != null && conversationList.selectedValue?.partnerId != sel) {
                val idx = summaries.indexOfFirst { it.partnerId == sel }
                if (idx >= 0) {
                    updatingConversations = true
                    try {
                        conversationList.selectedIndex = idx
                    } finally {
                        updatingConversations = false
                    }
                }
            }
        }
    }

    private fun refreshConversationTitles() {
        val count = conversationModel.size()
        if (count == 0) return
        val friendNames = indexFriendNames(session.friends.value)
        val nearbyNames = indexNearbyNames(session.nearby.value)
        var changed = false
        val updated = ArrayList<ConversationSummary>(count)
        for (i in 0 until count) {
            val current = conversationModel.getElementAt(i)
            val newTitle = friendNames[current.partnerId]
                ?: nearbyNames[current.partnerId]
                ?: fallbackIncomingNames[current.partnerId]
                ?: current.partnerId.toString()
            if (newTitle != current.title) {
                val copy = current.copy(title = newTitle)
                conversationModel.setElementAt(copy, i)
                updated += copy
                changed = true
            } else {
                updated += current
            }
        }
        if (changed) {
            currentConversationSummaries = updated
        }
    }

    private fun refreshImTypingLabel() {
        val partner = selectedPartner
        if (partner == null) {
            imTypingLabel.text = " "
            return
        }
        val key = lastImSessionKey
            ?: currentConversationSummaries.firstOrNull { it.partnerId == partner }?.sessionKey
        val typing = key?.let {
            session.conversationStore.typingIn(it, System.currentTimeMillis())
        }.orEmpty()
        imTypingLabel.text = if (partner in typing) "Typing…" else " "
    }

    private fun appendImEntryLine(doc: javax.swing.text.StyledDocument, entry: ChatEntry) {
        val line = if (entry.history) formatHistoryLine(entry, loginResult.fullName)
            else formatImLine(entry, loginResult.fullName)
        val attrs = when {
            entry.history -> historyAttrs()
            entry.outgoing -> outgoingAttrs()
            MentionDetector.isMentionFor(entry, loginResult.fullName) -> mentionAttrs()
            else -> normalAttrs
        }
        ChatLinkController.appendLineWithLinks(doc, line, attrs)
    }

    private fun renderImTranscript(grouped: Map<Uuid, List<ChatEntry>>? = null) {
        val doc = imTranscript.styledDocument
        runCatching {
            val partner = selectedPartner
            if (partner == null) {
                imChatAnnouncer?.stop()
                imChatAnnouncer = null
                imAnnouncerPartner = null
                imTypingLabel.text = " "
                lastImSessionKey = null
                val update = imTranscriptState.plan(
                    key = null,
                    emptyMessage = "Pick a conversation, or open one by avatar UUID.",
                    entries = emptyList(),
                )
                if (update is TranscriptUpdate.Rewrite) {
                    doc.remove(0, doc.length)
                    doc.insertString(0, (update.emptyMessage ?: "") + "\n", systemAttrs())
                }
                return
            }
            val byPartner = grouped ?: groupedOneToOneImConversations()
            // U-54: the stitched view — the core's chatHistoryEntries
            // merges this login's live 1:1 messages with the service
            // rows the live flow does not already cover (deduped +
            // interleaved by timestamp, service rows first on a tie),
            // newest 200. When the store knows nothing it returns the
            // live entries; when the join knows nothing at all the
            // defensive fallback keeps the live list visible. History
            // lines render dimmed with the [history] marker and never
            // count as unread or notify (the core's ChatEntry.history).
            val liveEntries = byPartner[partner].orEmpty()
            if (partner != imAnnouncerPartner) {
                imChatAnnouncer?.stop()
                imAnnouncerPartner = partner
                imChatAnnouncer = PcChatAnnouncer(imLiveRegion, ::mutedTextChatIds)
            }
            imChatAnnouncer?.onChatSnapshot(liveEntries)
            val entries = stitchedEntriesForRender(session.chatHistoryEntries(partner), liveEntries)
            // Typing indication (U-18) for the open conversation.
            lastImSessionKey = entries.firstOrNull { it.sessionId != null }?.sessionId
            refreshImTypingLabel()
            val emptyMessage = if (entries.isEmpty()) {
                // U-54: the honest empty state — consent, then muted,
                // then caps-absent, then plain no-messages. The caps
                // check reads the live capability map, so a region
                // without the history caps (the local OpenSim grid
                // among them) says so instead of claiming no history.
                val caps = session.capabilities.value
                val capsAvailable = caps.containsKey(ChatHistoryProtocol.LIST_CAP) &&
                    caps.containsKey(ChatHistoryProtocol.HISTORY_CAP)
                val muted = session.muteStore.isMuted(partner, null, MuteFlags.TEXT_CHAT)
                val consent = session.chatHistoryStore.transcriptConsent
                historyEmptyState(capsAvailable, muted, consent)
            } else {
                null
            }
            when (val update = imTranscriptState.plan(partner, emptyMessage, entries)) {
                TranscriptUpdate.NoOp -> return
                is TranscriptUpdate.Append -> {
                    for (entry in update.entries) {
                        appendImEntryLine(doc, entry)
                    }
                    imTranscript.caretPosition = doc.length
                }
                is TranscriptUpdate.Rewrite -> {
                    doc.remove(0, doc.length)
                    if (update.emptyMessage != null) {
                        doc.insertString(0, update.emptyMessage + "\n", systemAttrs())
                    } else {
                        for (entry in update.entries) {
                            appendImEntryLine(doc, entry)
                        }
                        imTranscript.caretPosition = doc.length
                    }
                }
            }
            imFindBar?.refreshIfVisible()
        }
    }

    // ---- torn-off IM conversations (pass 2, Firestorm pattern) ----

    /**
     * Detach [partner]'s conversation into its own window. The window
     * renders the same stitched entries as the Messages pane (updated
     * incrementally on chat/group changes) and sends through the same
     * session verb as the pane's Send button. Closing the window
     * reattaches (the conversation returns to the pane only).
     */
    private fun detachConversation(partner: Uuid) {
        tornOffPartners = TornOffConversations.detach(tornOffPartners, partner)
        if (tornOffFrames.containsKey(partner)) {
            tornOffFrames[partner]?.isVisible = true
            tornOffFrames[partner]?.toFront()
            return
        }
        val name = conversationDisplayName(partner, emptyList(), session.friends.value, session.nearby.value)
        val pane = JTextPane().apply {
            isEditable = false
            accessibleContext.accessibleName = "Instant message transcript with $name"
        }
        val paneAnnouncer = PcChatAnnouncer(
            PcLiveRegion(pane, preserveName = true),
            mutedIds = ::mutedTextChatIds,
        )
        val field = PcAccessibleControls.accessibleTextField("Instant message to $name")
        val win = JFrame("Linkpoint — IM with $name")
        attachChatLinks(pane, win)
        val findBar = PcTranscriptFindBar(pane)
        val binder = createAutoReplaceBinder(field, isLocalChat = false)
        val send = JButton(PcStrings.base("common.send"))
        val initiallyConnected = session.state.value == ConnectionState.CONNECTED
        field.isEnabled = initiallyConnected
        send.isEnabled = initiallyConnected
        val sendAction = {
            if (session.state.value != ConnectionState.CONNECTED) {
                statusLabel.text = "Not connected to the region."
            } else {
                val text = binder.expandBeforeSend(field.text)
                if (text.isNotBlank()) {
                    try {
                        session.sendInstantMessage(partner, text)
                        field.text = ""
                    } catch (e: Exception) {
                        AppLog.error("sendInstantMessage failed", e)
                        statusLabel.text = "Could not send IM: not connected."
                    }
                }
            }
        }
        send.addActionListener { sendAction() }
        field.addActionListener { sendAction() }
        val south = JPanel(BorderLayout())
        south.add(field, BorderLayout.CENTER)
        val southEast = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(binder.undoChipButton)
            add(send)
        }
        south.add(southEast, BorderLayout.EAST)
        win.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
        win.contentPane.add(findBar, BorderLayout.NORTH)
        win.contentPane.add(JScrollPane(pane), BorderLayout.CENTER)
        win.contentPane.add(south, BorderLayout.SOUTH)
        findBar.bindCtrlF(win.rootPane)
        findBar.bindCtrlF(pane)
        val imScale = PcUiFontScale.currentScale.multiplier
        win.setSize((420 * imScale).toInt(), (480 * imScale).toInt())
        PcUiFontScale.clampWindowToScreen(win)
        win.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosed(e: java.awt.event.WindowEvent?) {
                tornOffPartners = TornOffConversations.reattach(tornOffPartners, partner)
                tornOffFrames.remove(partner)
                tornOffPanes.remove(partner)
                tornOffSendControls.remove(partner)
                tornOffAnnouncers.remove(partner)?.stop()
                tornOffTranscriptStates.remove(partner)
                tornOffAutoReplaceBinders.remove(partner)
                tornOffFindBars.remove(partner)
            }
        })
        tornOffFrames[partner] = win
        tornOffPanes[partner] = pane
        tornOffSendControls[partner] = field to send
        tornOffAnnouncers[partner] = paneAnnouncer
        tornOffAutoReplaceBinders[partner] = binder
        tornOffFindBars[partner] = findBar
        win.isVisible = true
        renderTornOffTranscripts()
    }

    /** Re-render every torn-off transcript from the same stitched source as the pane. */
    private fun renderTornOffTranscripts(grouped: Map<Uuid, List<ChatEntry>>? = null) {
        if (tornOffPanes.isEmpty()) return
        val byPartner = grouped ?: groupedOneToOneImConversations()
        for ((partner, pane) in tornOffPanes) {
            val liveEntries = byPartner[partner].orEmpty()
            tornOffAnnouncers[partner]?.onChatSnapshot(liveEntries)
            val entries = stitchedEntriesForRender(session.chatHistoryEntries(partner), liveEntries)
            val state = tornOffTranscriptStates.getOrPut(partner) { IncrementalTranscriptState() }
            val doc = pane.styledDocument
            runCatching {
                when (val update = state.plan(partner, null, entries)) {
                    TranscriptUpdate.NoOp -> Unit
                    is TranscriptUpdate.Append -> {
                        for (entry in update.entries) {
                            appendImEntryLine(doc, entry)
                        }
                        pane.caretPosition = doc.length
                    }
                    is TranscriptUpdate.Rewrite -> {
                        doc.remove(0, doc.length)
                        for (entry in update.entries) {
                            appendImEntryLine(doc, entry)
                        }
                        pane.caretPosition = doc.length
                    }
                }
                tornOffFindBars[partner]?.refreshIfVisible()
            }
        }
    }

    // ---- friends / nearby / offers -------------------------------------------------

    private fun rebuildFriends(friends: List<Friend>) {
        val selectedId = friendsList.selectedValue?.id
        val selectedSetLabel = friendContactSetFilterCombo.selectedItem as? String
        val activeSet = if (selectedSetLabel != null && selectedSetLabel != PcStrings.desktop("All friends")) {
            contactSetsState.sets.firstOrNull { it.name == selectedSetLabel }
        } else {
            null
        }
        val filtered = if (activeSet != null) {
            ContactSets.membersInSet(activeSet, friends, contactSetsState)
        } else {
            friends
        }
        friendsModel.clear()
        filtered.forEach { friendsModel.addElement(it) }
        if (selectedId != null) {
            val idx = (0 until friendsModel.size()).firstOrNull { friendsModel.getElementAt(it).id == selectedId }
            if (idx != null) friendsList.selectedIndex = idx
        }
        syncFriendPermissionControls()
    }

    private fun syncFriendPermissionControls() {
        syncingFriendRights = true
        try {
            val f = friendsList.selectedValue
            val enabled = f != null
            friendSeeOnlineBox.isEnabled = enabled
            friendSeeOnMapBox.isEnabled = enabled
            friendModifyObjectsBox.isEnabled = enabled
            friendSeeOnlineBox.isSelected = f != null && (f.rightsGiven and FriendRights.SEE_ONLINE != 0)
            friendSeeOnMapBox.isSelected = f != null && (f.rightsGiven and FriendRights.SEE_ON_MAP != 0)
            friendModifyObjectsBox.isSelected = f != null && (f.rightsGiven and FriendRights.MODIFY_OBJECTS != 0)
        } finally {
            syncingFriendRights = false
        }
    }

    private fun applyFriendRightToggle(bit: Int, enabled: Boolean, target: Friend? = friendsList.selectedValue) {
        val f = target ?: run {
            statusLabel.text = "Pick a friend first."
            return
        }
        val updated = toggleFriendRight(f.rightsGiven, bit, enabled)
        syncingFriendRights = true
        try {
            if (friendsList.selectedValue?.id == f.id) {
                friendSeeOnlineBox.isSelected = updated and FriendRights.SEE_ONLINE != 0
                friendSeeOnMapBox.isSelected = updated and FriendRights.SEE_ON_MAP != 0
                friendModifyObjectsBox.isSelected = updated and FriendRights.MODIFY_OBJECTS != 0
            }
        } finally {
            syncingFriendRights = false
        }
        val name = session.nameOf(f.id) ?: f.name ?: f.id.toString()
        runSessionAction("Updated permissions for $name ${friendRightsBadge(updated).ifEmpty { "[None]" }}") {
            session.setFriendRights(f.id, updated)
        }
    }

    private fun removeFriendWithConfirm(f: Friend) {
        val name = f.name?.takeIf { it.isNotBlank() } ?: f.id.toString()
        val go = JOptionPane.showConfirmDialog(
            frame, "Remove $name from your friends?", "Remove friend",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE,
        )
        if (go == JOptionPane.OK_OPTION) {
            runSessionAction("$name removed from friends") { session.removeFriend(f.id) }
        }
    }

    private fun showFriendsContextMenu(point: Point) {
        val idx = friendsList.locationToIndex(point)
        if (idx < 0 || idx >= friendsModel.size()) return
        val cellBounds = friendsList.getCellBounds(idx, idx)
        if (cellBounds == null || !cellBounds.contains(point)) return
        friendsList.selectedIndex = idx
        val friend = friendsModel.getElementAt(idx)
        val displayName = session.nameOf(friend.id) ?: friend.name ?: friend.id.toString()
        val menu = JPopupMenu()
        menu.add(JMenuItem(PcStrings.desktop("View profile")).apply {
            addActionListener {
                profilePanel?.showProfile(friend.id)
                selectSessionPanel("profile")
            }
        })
        menu.add(JMenuItem("IM").apply {
            addActionListener { openConversation(friend.id) }
        })
        menu.add(JMenuItem(PcStrings.desktop("Offer TP")).apply {
            addActionListener { offerTeleportTo(friend.id) }
        })
        menu.add(JMenuItem(PcStrings.desktop("Request TP")).apply {
            addActionListener { requestTeleportFrom(friend.id, displayName) }
        })
        menu.add(JMenuItem(PcStrings.desktop("Pay L$…")).apply {
            addActionListener { openPaymentDialog(PcPaymentTarget.Resident(friend.id, displayName)) }
        })
        menu.addSeparator()
        menu.add(JCheckBoxMenuItem(PcStrings.desktop("See Online"), friend.rightsGiven and FriendRights.SEE_ONLINE != 0).apply {
            addActionListener { applyFriendRightToggle(FriendRights.SEE_ONLINE, isSelected, friend) }
        })
        menu.add(JCheckBoxMenuItem(PcStrings.desktop("See on Map"), friend.rightsGiven and FriendRights.SEE_ON_MAP != 0).apply {
            addActionListener { applyFriendRightToggle(FriendRights.SEE_ON_MAP, isSelected, friend) }
        })
        menu.add(JCheckBoxMenuItem(PcStrings.desktop("Modify Objects"), friend.rightsGiven and FriendRights.MODIFY_OBJECTS != 0).apply {
            addActionListener { applyFriendRightToggle(FriendRights.MODIFY_OBJECTS, isSelected, friend) }
        })
        menu.addSeparator()
        menu.add(JMenuItem(PcStrings.desktop("Remove friend")).apply {
            addActionListener { removeFriendWithConfirm(friend) }
        })
        menu.show(friendsList, point.x, point.y)
    }

    private fun lookupFriendCandidate() {
        when (val target = parseFriendRequestTarget(friendUuidField.text)) {
            FriendRequestTarget.Empty -> {
                statusLabel.text = "Enter a resident name or avatar UUID to look up."
            }
            is FriendRequestTarget.ByUuid -> {
                friendLookupModel.clear()
                friendLookupScroll.isVisible = false
                friendLookupScroll.parent?.revalidate()
                statusLabel.text = "Avatar UUID ready — click Send friend request."
            }
            is FriendRequestTarget.ByName -> {
                friendLookupButton.isEnabled = false
                statusLabel.text = "Searching residents for \"${target.query}\"…"
                sessionScope.launch {
                    val hits = runCatching { session.searchPeople(target.query) }.getOrNull()
                    SwingUtilities.invokeLater {
                        friendLookupButton.isEnabled = true
                        friendLookupModel.clear()
                        if (hits == null) {
                            friendLookupScroll.isVisible = false
                            friendLookupScroll.parent?.revalidate()
                            statusLabel.text = "Resident directory search timed out or is unavailable on this grid — paste an avatar UUID instead."
                        } else if (hits.isEmpty()) {
                            friendLookupScroll.isVisible = false
                            friendLookupScroll.parent?.revalidate()
                            statusLabel.text = "No residents matched \"${target.query}\"."
                        } else {
                            hits.forEach { friendLookupModel.addElement(it) }
                            val exactIdx = hits.indexOfFirst { it.fullName.equals(target.query, ignoreCase = true) }
                            friendLookupList.selectedIndex = if (exactIdx >= 0) exactIdx else 0
                            friendLookupScroll.isVisible = true
                            friendLookupScroll.parent?.revalidate()
                            statusLabel.text = "Found ${hits.size} resident(s) — select a match and click Send friend request."
                        }
                    }
                }
            }
        }
    }

    private fun submitFriendRequestForm() {
        val message = friendMessageField.text
        val selectedHit = if (friendLookupScroll.isVisible) friendLookupList.selectedValue else null
        if (selectedHit != null) {
            sendFriendRequestTo(selectedHit.id, message)
            return
        }
        when (val target = parseFriendRequestTarget(friendUuidField.text)) {
            FriendRequestTarget.Empty -> {
                statusLabel.text = "Enter a resident name or avatar UUID for the friend request."
            }
            is FriendRequestTarget.ByUuid -> {
                sendFriendRequestTo(target.id, message)
            }
            is FriendRequestTarget.ByName -> {
                friendRequestButton.isEnabled = false
                statusLabel.text = "Looking up \"${target.query}\"…"
                sessionScope.launch {
                    val hits = runCatching { session.searchPeople(target.query) }.getOrNull()
                    SwingUtilities.invokeLater {
                        friendRequestButton.isEnabled = true
                        if (hits == null) {
                            statusLabel.text = "Resident directory search timed out or is unavailable on this grid — paste an avatar UUID instead."
                        } else if (hits.isEmpty()) {
                            statusLabel.text = "No residents matched \"${target.query}\"."
                        } else {
                            val exact = hits.firstOrNull { it.fullName.equals(target.query, ignoreCase = true) }
                            val single = exact ?: hits.singleOrNull()
                            if (single != null) {
                                sendFriendRequestTo(single.id, message)
                            } else {
                                friendLookupModel.clear()
                                hits.forEach { friendLookupModel.addElement(it) }
                                friendLookupList.selectedIndex = 0
                                friendLookupScroll.isVisible = true
                                friendLookupScroll.parent?.revalidate()
                                statusLabel.text = "Multiple residents matched \"${target.query}\" — pick one from the list and click Send friend request."
                            }
                        }
                    }
                }
            }
        }
    }

    private fun refreshContactSetFilterChoices() {
        val prev = friendContactSetFilterCombo.selectedItem as? String
        friendContactSetFilterCombo.removeAllItems()
        val allLabel = PcStrings.desktop("All friends")
        friendContactSetFilterCombo.addItem(allLabel)
        contactSetsState.sets.forEach { friendContactSetFilterCombo.addItem(it.name) }
        if (prev != null) friendContactSetFilterCombo.selectedItem = prev
    }

    private fun rebuildNearby(nearby: List<NearbyAvatar>) {
        val selectedId = nearbyList.selectedValue?.id
        val selfPos = selfRegionPosition()
        val sorted = sortNearbyAvatars(nearby, selfPos)
        val friendIds = session.friends.value.mapTo(HashSet()) { it.id }
        val radarFilter = nearbyFilterCombo.selectedItem as? PcRadarAvatarFilter ?: PcRadarAvatarFilter.ALL
        val radarSort = nearbySortCombo.selectedItem as? PcRadarAvatarSort ?: PcRadarAvatarSort.DISTANCE_ASC
        val byId = sorted.associateBy { it.id }
        val radarEntries = sorted.map { a ->
            val dist = if (selfPos != null) {
                val dx = a.x.toFloat() - selfPos.first
                val dy = a.y.toFloat() - selfPos.second
                val dz = a.z.toFloat() - selfPos.third
                kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            } else {
                0f
            }
            PcRadarEntry(
                id = a.id,
                name = a.name?.takeIf { it.isNotBlank() } ?: a.id.toString(),
                distanceMeters = dist,
                isFriend = a.id in friendIds,
                contactSetName = ContactSets.resolve(contactSetsState, a.id, false).primarySet?.name,
            )
        }
        val filtered = PcSocialSortFilter.filterAndSortRadar(
            entries = radarEntries,
            query = nearbySearchField.text,
            filter = radarFilter,
            sort = radarSort,
        )
        nearbyModel.clear()
        filtered.forEach { entry -> byId[entry.id]?.let { nearbyModel.addElement(it) } }
        if (selectedId != null) {
            val idx = (0 until nearbyModel.size()).firstOrNull { nearbyModel.getElementAt(it).id == selectedId }
            if (idx != null) nearbyList.selectedIndex = idx
        }
        val regionHandle = session.region.value?.handle
        if (regionHandle == null) {
            nearbyRangeInitialized = false
            nearbyInChatRange = emptyMap()
            lastNearbyRegionHandle = null
        } else {
            if (regionHandle != lastNearbyRegionHandle) {
                nearbyRangeInitialized = false
                nearbyInChatRange = emptyMap()
                lastNearbyRegionHandle = regionHandle
            }
            val diff = diffChatRangeAvatars(nearbyInChatRange, sorted, selfPos, session.selfId)
            if (!nearbyRangeInitialized) {
                nearbyRangeInitialized = true
                nearbyInChatRange = diff.currentInRange
            } else {
                nearbyInChatRange = diff.currentInRange
                val rangeMetres = PcRadarScreen.SAY_RANGE_METERS.toInt()
                for (change in diff.entered) {
                    val who = PcRlvaUiGates.displayResidentName(change.displayName, rlvaAdapter.canShowNames())
                    appendLocalLine("* $who entered chat range ($rangeMetres m).", systemAttrs())
                }
                for (change in diff.left) {
                    val who = PcRlvaUiGates.displayResidentName(change.displayName, rlvaAdapter.canShowNames())
                    appendLocalLine("* $who left chat range ($rangeMetres m).", systemAttrs())
                }
            }
        }
        // Mirror cycle 81 (PR #7): the radar summary refreshes with
        // every nearby snapshot, from the same session region position
        // MinimapPanel.selfPosition() uses — never an invented position.
        nearbySummaryLabel.text = summarizeNearby(sorted, selfPos)
        updateRecordingConsentPill()
        updateRenderWarningLine()
    }

    private fun showNearbyContextMenu(point: Point) {
        val idx = nearbyList.locationToIndex(point)
        if (idx < 0) return
        val bounds = nearbyList.getCellBounds(idx, idx)
        if (bounds != null && !bounds.contains(point)) return
        nearbyList.selectedIndex = idx
        val avatar = nearbyModel.getElementAt(idx)
        val displayName = avatar.name?.takeIf { it.isNotBlank() } ?: avatar.id.toString()
        val menu = JPopupMenu()
        menu.add(JMenuItem(displayName).apply { isEnabled = false })
        menu.addSeparator()
        menu.add(JMenuItem(PcStrings.desktop("Cam")).apply {
            addActionListener {
                val v3d = view3d
                if (v3d == null) {
                    statusLabel.text = "3D view is not open — cannot focus camera on $displayName."
                } else {
                    val worldPos = session.scene.findByFullId(avatar.id)
                        ?.let { session.scene.worldTransform(it)?.first }
                    v3d.camera.target = worldPos
                        ?: Vec3(avatar.x.toFloat(), avatar.y.toFloat(), avatar.z.toFloat())
                    statusLabel.text = "Camera focused on $displayName."
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Profile")).apply {
            addActionListener {
                profilePanel?.showProfile(avatar.id)
                selectSessionPanel("profile")
            }
        })
        val existingMute = session.muteStore.entries.value.firstOrNull { it.id == avatar.id }
        if (existingMute != null) {
            menu.add(JMenuItem(PcStrings.desktop("Unmute")).apply {
                addActionListener {
                    runSessionAction("Unmuted ${existingMute.name}") {
                        session.removeMute(existingMute.id, existingMute.name)
                    }
                }
            })
        } else {
            menu.add(JMenuItem(PcStrings.desktop("Mute")).apply {
                addActionListener {
                    runSessionAction("Muted $displayName") {
                        session.addMute(app.linkpoint.core.mute.MuteType.RESIDENT, avatar.id, displayName)
                    }
                }
            })
        }
        menu.addSeparator()
        menu.add(JMenuItem(PcStrings.desktop("Offer TP")).apply {
            addActionListener { offerTeleportTo(avatar.id) }
        })
        menu.add(JMenuItem(PcStrings.desktop("Request TP")).apply {
            addActionListener { requestTeleportFrom(avatar.id, displayName) }
        })
        menu.addSeparator()
        menu.add(JMenuItem(PcStrings.desktop("Report Abuse...")).apply {
            addActionListener {
                openReportAbuseDialog(
                    PcAbuseReportTarget(
                        abuserId = avatar.id,
                        abuserName = displayName,
                        position = Vec3(avatar.x.toFloat(), avatar.y.toFloat(), avatar.z.toFloat()),
                    ),
                )
            }
        })
        menu.show(nearbyList, point.x, point.y)
    }

    /** The live self position in region metres, or null while disconnected (PR #7 radar summary source). */
    private fun selfRegionPosition(): Triple<Float, Float, Float>? {
        val pos = session.region.value?.position ?: return null
        if (pos.size < 3) return null
        return Triple(pos[0], pos[1], pos[2])
    }

    /**
     * The recorder count pill (spec §4): the opted-out count over the
     * current nearby snapshot + the verbatim honest-limit sentence.
     * Re-reads on every nearby snapshot (spec §3 refresh cadence).
     * The pill is visible only while a recording is armed
     * (D-U67-10) — the bridge has no recorder yet, so it stays
     * hidden and this update only keeps its text fresh for the U-73
     * capture piece. The count covers only the flags the base knows;
     * on SL today that is the self row (D-U67-11) — the pill does not
     * apologise for this, and it never names anyone (D-U67-1).
     */
    private fun updateRecordingConsentPill() {
        val nearby = (0 until nearbyModel.size()).map { nearbyModel.getElementAt(it) }
        val consents = nearbyRecordingConsents(nearby, session.selfId, recordingConsentSession.consent)
        recordingConsentPillLabel.text =
            "${optedOutCountLabel(countOptedOut(consents))} — $RECORDING_HONEST_LIMIT_SENTENCE"
        recordingConsentPillLabel.isVisible = isCountPillVisible(recordingArmed)
    }

    // ---- animesh (U-58) -----------------------------------------------------------

    /**
     * The Nearby tab's animesh line: how many animated objects are in
     * this region and what they cost as control avatars. A root with no
     * cost yet (its mesh has not arrived) is counted separately — the
     * viewer drops an unknown mesh's cost before the +1250 base term, so
     * an uncosted root is not a zero-cost root. Attached roots also join
     * their owner's avatar total; that join lives in the core's
     * complexity map, this line only reports the in-region total.
     */
    private fun updateAnimeshLine() {
        val roots = session.animesh.snapshot()
        if (roots.isEmpty()) {
            animeshLineLabel.text = "No animated objects in this region yet."
            return
        }
        val costs = session.controlAvatarComplexity.value
        val total = roots.sumOf { costs[it.objectId] ?: 0L }
        val uncosted = roots.count { !costs.containsKey(it.objectId) }
        animeshLineLabel.text = "Animated objects in this region: ${roots.size} — control-avatar cost $total" +
            (if (uncosted > 0) " ($uncosted not costed yet)" else "") +
            ". Attached roots also count toward their owner's avatar total."
    }

    /**
     * The Nearby tab's U-57 warning-bar line: one line per nearby
     * avatar that is NOT rendered fully (complexity + decision +
     * visibility rank), over the cycle-2 animesh line. The rank
     * follows the core's convention (RenderMode.kt's `decideRender`
     * doc): self = 1, visible avatars 2, 3, 4… in list order — the
     * nearby list holds others only, so the list starts at rank 2.
     * The region's latest reporting / over-limit counts ride on the
     * same line when the AvatarRenderInfo cap has answered (D57.10);
     * the 300 s pop-up delay is shell-side timing — this line shows,
     * it never pops up.
     */
    private fun updateRenderWarningLine() {
        val nearby = (0 until nearbyModel.size()).map { nearbyModel.getElementAt(it) }
        val entries = nearby.mapIndexed { index, avatar ->
            val id = avatar.id
            AvatarRenderEntry(
                name = avatar.name?.takeIf { it.isNotBlank() } ?: id.toString(),
                id = id,
                complexity = session.complexityFor(id),
                decision = session.renderDecisionFor(id, index + 2),
                visibilityRank = index + 2,
            )
        }
        renderWarningLineLabel.text = formatRenderWarningLine(entries, session.renderInfoRegion.value)
    }

    /** Read the Settings tab's animesh controls, persist them for this account, and apply them to the live session. */
    private fun applyAnimeshSettingsFromUi() {
        val offset = (animeshOffsetSpinner.value as Number).toFloat().coerceIn(0.5f, 30.0f)
        val size = (animeshSizeSpinner.value as Number).toFloat().coerceIn(1.0f, 512.0f)
        val saved = AppConfig.load().copy(
            animeshAllowLeftClick = animeshLeftClickBox.isSelected,
            animeshMaxLegalOffset = offset,
            animeshMaxLegalSize = size,
            animeshDebug = animeshDebugBox.isSelected,
        )
        saved.save()
        session.setAnimeshSettings(saved.toAnimeshSettings())
        statusLabel.text = "Animesh settings applied and saved for this account."
    }

    /** Persist the "Show HUD Attachments" switch for this account and apply it to the live 3D view (HUD contract §7). */
    private fun applyShowHudFromUi() {
        val show = showHudBox.isSelected
        AppConfig.load().copy(showHudAttachments = show).save()
        view3d?.applyShowHudAttachments(show)
        statusLabel.text = if (show) "HUD attachments shown." else "HUD attachments hidden — no overlay, clicks pass to the world."
    }

    /** Read the Settings tab's accessibility controls, persist them for this account, and apply them. */
    private fun applyAccessibilitySettingsFromUi() {
        val account = AppConfig.load()
        val settings = AccessibilitySettings(
            colourblind = ColourblindPreset.entries[colourblindBox.selectedIndex.coerceIn(0, ColourblindPreset.entries.size - 1)],
            // High contrast is DISABLED in M2 (spec §2.3) — the toggle never writes `true`.
            highContrast = false,
            textScale = TextScale.entries[textScaleBox.selectedIndex.coerceIn(0, TextScale.entries.size - 1)],
            reduceMotion = reduceMotionBox.isSelected,
        )
        accessibilitySettings = settings
        AccessibilityStore.saveSettings(settings, account.gridKey, account.username)
        PcUiFontScale.applyToAllWindows(settings.textScale)
        PcTheme.apply(account.paletteKey, account.layoutKey, account.activeCustomTheme())
        applyTextScaleToChatPanes()
        if (comfortFovTouched) {
            comfortFovTouched = false
            val presets = CameraPresetStore.loadSettings()
            val active = presets.activePreset()
            if (kotlin.math.abs(active.fovRadians - COMFORT_FOV_STANDARD_RADIANS) > 0.001f) {
                CameraPresetStore.saveSettings(presets.withCustom(active.copy(fovRadians = COMFORT_FOV_STANDARD_RADIANS)))
            }
            comfortFovValueLabel.text = comfortFovLine()
        }
        statusLabel.text = "Accessibility settings saved for this account."
    }

    /** Read the Settings tab's gamepad controls, persist them for this account, and apply them to the live bridge. */
    private fun applyGamepadSettingsFromUi() {
        val account = AppConfig.load()
        val mode = when (gamepadModeBox.selectedIndex) {
            1 -> app.linkpoint.core.input.GameControlMode.MOUSELOOK
            2 -> app.linkpoint.core.input.GameControlMode.FLYCAM
            3 -> app.linkpoint.core.input.GameControlMode.CURSOR
            else -> app.linkpoint.core.input.GameControlMode.AVATAR
        }
        // The dead-zone slider writes one value for all six axes; the
        // per-axis list the store carries stays editable through the
        // file (see parseGameControlDeadZones).
        val deadZone = gamepadDeadZoneSlider.value.coerceIn(0, 16384)
        var invertMask = 0
        if (gamepadInvertLeftYBox.isSelected) invertMask = invertMask or (1 shl 1)
        if (gamepadInvertRightYBox.isSelected) invertMask = invertMask or (1 shl 3)
        val updated = account.copy(
            gameControlOn = gamepadEnableBox.isSelected,
            gameControlSensitivity = (gamepadSensitivitySlider.value / 10f).coerceIn(0.5f, 2.0f),
            gameControlDeadZones = formatGameControlDeadZones(List(6) { deadZone }),
            gameControlInvertMask = invertMask,
            gameControlSendToServer = gamepadSendBox.isSelected,
            gameControlMode = mode.name,
            gameControlRumbleTeleport = gamepadRumbleTeleportBox.isSelected,
            gameControlRumbleIm = gamepadRumbleImBox.isSelected,
            gameControlRumbleCollision = gamepadRumbleCollisionBox.isSelected,
            // Mirror cycle 126, §2: the mapping panel's config is
            // stored with the rest of the gamepad settings (the panel
            // also persists on every change — this is the explicit
            // Apply save point for it).
            gamepadMapping = gamepadMappingPanel?.config?.serialize() ?: account.gamepadMapping,
        )
        updated.save()
        gameControlBridge?.applySettings(updated.toGameControlSettings())
        gameControlBridge?.mappingConfig = updated.toGamepadMappingConfig()
        statusLabel.text = "Gamepad settings saved for this account."
    }

    /** Apply the Settings Movement section (mirror cycle 338): save per account, push to the live 3D view at once. */
    private fun applyMovementSettingsFromUi() {
        val account = AppConfig.load()
        val style = if (movementStyleBox.selectedIndex == 1) {
            PcMovementControlStyle.JOYSTICK
        } else {
            PcMovementControlStyle.DPAD
        }
        val mode = if (joystickModeBox.selectedIndex == 1) {
            PcJoystickHorizontalMode.STRAFE
        } else {
            PcJoystickHorizontalMode.TURN
        }
        val updated = account.copy(
            movementControlStyleKey = style.name,
            joystickHorizontalModeKey = mode.name,
        )
        updated.save()
        view3d?.applyMovementSettings(style, mode)
        movementStatusLabel.text =
            "Movement settings saved for this account (${style.shortLabel}, ${mode.label})."
    }

    /**
     * Dispatches a trigger-bound one-shot gamepad action to its
     * session verb (mirror cycle 126, §4 — the bridge edge-detects
     * the threshold crossing and calls this). Only the actions with
     * a real bridge verb actuate; the rest are logged, not faked —
     * the same honesty rule as GameControlBridge.handleMiscActions:
     * TOGGLE_FLY has no bridge movement surface, INTERACT_RETICLE
     * needs a real pick, TOGGLE_VOICE_MUTE has no bridge PTT/mute
     * verb, OPEN_QUICK_MENU and TOGGLE_RUN have no bridge target —
     * the WinUI 3 shell owns those. RESET_CAMERA mirrors the 3D
     * view's reset button (yaw 0, pitch 0.45, distance 35 m) without
     * re-centring on the avatar.
     */
    private fun invokeTriggerAction(action: PcWorldAction) {
        when (action) {
            PcWorldAction.SIT_OR_STAND -> gameControlBridge?.toggleSit()
            PcWorldAction.TOGGLE_MOUSELOOK -> session.setGameControlMode(
                modeAfterMiscToggle(
                    session.gameControl.mode,
                    app.linkpoint.core.input.GameControlMiscAction.TOGGLE_MOUSELOOK,
                ),
            )
            PcWorldAction.RESET_CAMERA -> view3d?.let {
                it.camera.yaw = 0f
                it.camera.pitch = 0.45f
                it.camera.distance = 35f
            }
            PcWorldAction.FOCUS_CHAT -> sayField.requestFocusInWindow()
            PcWorldAction.TOGGLE_HUD -> {
                showHudBox.isSelected = !showHudBox.isSelected
                applyShowHudFromUi()
            }
            PcWorldAction.TOGGLE_FLY, PcWorldAction.INTERACT_RETICLE, PcWorldAction.TOGGLE_VOICE_MUTE,
            PcWorldAction.OPEN_QUICK_MENU, PcWorldAction.TOGGLE_RUN -> AppLog.info("gamepad: trigger-bound ${action.name} has no bridge verb yet — logged, not actuated (WinUI owns it)")
            else -> AppLog.info("gamepad: trigger-bound ${action.name} is a hold action without an analog drive — logged, not actuated")
        }
    }

    /**
     * Applies the Settings mode pick to the live session (U-56).
     * Delegates to [applyViewerMode] so draw distance, docked panels,
     * fallback tabs, and both selectors update immediately without relogging.
     */
    private fun applyViewerModeFromUi() {
        val mode = viewerModeFromLabel(modeBox.selectedItem as? String)
        applyViewerMode(mode)
    }

    /**
     * Live ViewerMode switch shared by the session header selector, the
     * docked `PANELS ▾` footer action, and the Settings Apply button.
     */
    private fun applyViewerMode(mode: ViewerMode) {
        session.setViewerMode(mode)
        val account = AppConfig.load()
        ViewerModeStore.save(session, account.gridKey, account.username)
        syncingViewerModeControls = true
        try {
            val idx = if (mode == ViewerMode.Simplified) 0 else 1
            if (modeBox.selectedIndex != idx) modeBox.selectedIndex = idx
            headerModeCombo?.let { combo ->
                if (combo.selectedIndex != idx) combo.selectedIndex = idx
            }
        } finally {
            syncingViewerModeControls = false
        }
        val docked = dockedWindow
        val isExtended = mode == ViewerMode.Extended
        if (docked != null) {
            docked.setViewerMode(mode)
        } else {
            val catTabs = categorizedTabs
            if (catTabs != null) {
                catTabs.syncForMode(isExtended, tabbedPanelComponents)
            } else {
                syncTabsForViewerMode(tabs, allTabEntries, mode)
                offersTabComponent?.let { offersTabIndex = tabs.indexOfComponent(it) }
                profileTabComponent?.let { profileTabIndex = tabs.indexOfComponent(it) }
            }
        }
        sessionMenuBar?.setExtendedMode(isExtended)
        modeDefaultsLabel.text = formatViewerModeDefaults(mode)
        modeFirstRunLabel.text = formatFirstRunLine(session.viewerMode.value.firstRun)
        statusLabel.text = "Viewer mode ${viewerModeLabel(mode)} — draw distance " +
            "${mode.defaults.drawDistanceMeters.toInt()} m and panels updated live."
    }

    /** Read the Settings tab's render controls, persist them for this account, and apply them to the live session. */
    private fun applyRenderSettingsFromUi() {
        val account = AppConfig.load()
        val settings = session.renderSettings.value.copy(
            othersMode = renderOthersModeFromLabel(renderOthersBox.selectedItem as? String),
            complexityMode = renderComplexityModeFromLabel(renderComplexityModeBox.selectedItem as? String),
            maxComplexity = (renderMaxComplexitySpinner.value as Number).toInt().coerceAtLeast(0),
            maxNonImpostors = (renderMaxNonImpostorsSpinner.value as Number).toInt()
                .coerceIn(0, RenderSettings.NON_IMPOSTORS_MAX_SLIDER),
            friendsOnly = renderFriendsOnlyBox.isSelected,
            friendsAlwaysFull = renderFriendsAlwaysFullBox.isSelected,
            nearbyExceptions = renderNearbyExceptionsBox.isSelected,
            colorizeJellydolls = renderColorizeJellyBox.isSelected,
        )
        session.setRenderSettings(settings)
        RenderComplexityStore.save(session, account.gridKey, account.username)
        renderSettingsSummaryLabel.text = formatRenderSettingsSummary(settings)
        updateRenderWarningLine()
        statusLabel.text = "Render settings applied and saved for this account."
    }

    /** Read the Settings tab's exceptions editor, load it into the session, and persist it for this account. */
    private fun applyRenderExceptionsFromUi() {
        val account = AppConfig.load()
        session.loadRenderExceptions(renderExceptionsArea.text)
        RenderComplexityStore.save(session, account.gridKey, account.username)
        renderExceptionsArea.text = session.renderExceptionsText()
        updateRenderWarningLine()
        statusLabel.text = "Render exceptions applied and saved for this account."
    }

    /** The active preset's current FoV line for the comfort-FOV row (the stored value, never the select's wish). */
    private fun comfortFovLine(): String {
        val active = CameraPresetStore.loadSettings().activePreset()
        return "Active preset ${active.name}: FoV ${"%.1f".format(fovDegrees(active.fovRadians))}°. Standard writes 60° on Apply."
    }

    /** Applies the stored text scale across all open windows, UIManager defaults, and chat panes. */
    private fun applyTextScaleToChatPanes() {
        val account = AppConfig.load()
        val scale = accessibilitySettings.textScale
        val previousScale = PcUiFontScale.currentScale
        runCatching { PcUiFontScale.applyToAllWindows(scale) }
        PcTheme.apply(account.paletteKey, account.layoutKey, account.activeCustomTheme())
        runCatching { PcUiFontScale.applyToTree(frame, scale, previousScale) }
        val base = chatBaseFontSize ?: run {
            val size = PcUiFontScale.baseSizeOf(localChatPane, assumedCurrentScale = previousScale)
            chatBaseFontSize = size
            size
        }
        val scaled = scale.scaled(base)
        for (pane in listOf(localChatPane, imTranscript, groupTranscript) + tornOffPanes.values) {
            pane.font = pane.font.deriveFont(scaled)
        }
    }

    /** Opens the keyboard-remap editor dialog; Save writes the controller mappings file for this account. */
    private fun openRemapEditor() {
        val account = AppConfig.load()
        val dialog = RemapEditorDialog(
            frame,
            ControllerMappingsStore.loadRemap(account.gridKey, account.username),
        ) { remap ->
            ControllerMappingsStore.saveRemap(remap, account.gridKey, account.username)
            statusLabel.text = "Keyboard remapping saved for this account."
        }
        dialog.isVisible = true
    }

    /** Read the Settings tab's macro controls, persist them for this account, and apply them to the live session. */
    private fun applyMacroSettingsFromUi() {
        val prefix = macroPrefixField.text.trim().ifEmpty { MacroSettings.DEFAULT.commandPrefix }
        val lslPrefix = macroLslPrefixField.text.trim().ifEmpty { MacroSettings.DEFAULT.lslCommandPrefix }
        // The file name is reduced to its bare name, like MacroStore
        // does — a stored name can never escape the app dir.
        val scriptName = java.io.File(
            macroScriptNameField.text.trim().ifEmpty { MacroSettings.DEFAULT.automationScriptName },
        ).name
        val maxSteps = (macroMaxStepsSpinner.value as Number).toInt().coerceIn(1, 100000)
        val settings = MacroSettings(
            automationScriptName = scriptName,
            commandPrefix = prefix,
            acceptLslCommands = macroLslBox.isSelected,
            lslCommandPrefix = lslPrefix,
            maxStepsPerRun = maxSteps,
        )
        MacroStore.saveSettings(settings)
        session.updateMacroSettings(settings)
        statusLabel.text = "Macro settings applied and saved for this account."
    }

    /** Read the Settings tab's text-mode controls, persist them for this account, and apply the gate to the live session. */
    private fun applyTextModeSettingsFromUi() {
        val saved = AppConfig.load().copy(textMode = textModeBox.isSelected)
        saved.save()
        val settings = app.linkpoint.core.mode.TextModeSettings(noAssetFetch = noAssetFetchBox.isSelected)
        TextModeStore.saveSettings(settings)
        session.updateTextModeSettings(settings)
        statusLabel.text = "Text-mode settings applied and saved for this account. Text mode itself applies at your next login."
    }

    /**
     * Read the Settings tab's docked-layout toggle, persist it for this
     * account (O2). The flag is read once when the session window is
     * built, so it takes effect at the next login.
     */
    private fun applyDockedLayoutSettingsFromUi() {
        val saved = AppConfig.load().copy(dockedLayoutEnabled = dockedLayoutBox.isSelected)
        saved.save()
        val state = if (dockedLayoutBox.isSelected) "on — the docked layout applies at your next login" else "off — the tabbed window returns at your next login"
        dockedLayoutStatusLabel.text = "Docked layout $state."
        statusLabel.text = "Docked-layout setting applied and saved for this account."
    }

    /**
     * Read the Settings tab's LOD controls, persist them for this
     * account, and apply them to the live 3D view (mirror cycle 14).
     * `lodFactor` + draw distance take effect on the next frame through
     * the renderer's fields; the overlay toggle shows/hides the debug
     * label. The avatar LOD factor is NOT read here: its slider is
     * disabled, its value is never persisted, and it is never wired to
     * the mesh `lodFactor` (§3.2).
     */
    private fun applyLodSettingsFromUi() {
        val settings = LodUi.LodSettings(
            lodFactor = lodFactorSlider.value / 100f,
            drawDistance = drawDistanceSlider.value,
            showLodDebug = showLodDebugBox.isSelected,
        ).clamped()
        val saved = AppConfig.load().copy(
            renderVolumeLodFactor = settings.lodFactor,
            drawDistance = settings.drawDistance,
            showLodDebug = settings.showLodDebug,
        )
        saved.save()
        view3d?.applyLodSettings(settings)
        pcQuickPrefsPanel?.refresh()
        statusLabel.text = "LOD settings applied and saved for this account. The avatar LOD factor stays off — no avatar LOD resolver exists yet."
    }

    /**
     * Toggle the compact render-stats HUD overlay (PcRenderStatsHud.kt) from
     * either Settings or the World Tools Stats menu item, persisting
     * `show_render_stats` in [AppConfig] and updating the live 3D view on the EDT.
     */
    private fun toggleRenderStatsFromUi() {
        val current = AppConfig.load()
        val toggled = togglePcRenderStats(current.showRenderStats)
        current.copy(showRenderStats = toggled.showRenderStats).save()
        SwingUtilities.invokeLater {
            showRenderStatsBox.isSelected = toggled.showRenderStats
        }
        view3d?.applyRenderStatsOverlay(toggled.showRenderStats, toggled.perfMonitorVisible)
        statusLabel.text = if (toggled.showRenderStats) {
            "Compact render stats overlay enabled and saved."
        } else {
            "Compact render stats overlay disabled and saved."
        }
    }

    /**
     * Read the Settings tab's shadow-detail radios, persist the level
     * for this account, and apply it to the live 3D view (mirror cycle
     * 25). Takes effect on the next light sync through the renderer's
     * field. No button selected cannot happen — the group always has
     * one selected after construction — but a missing selection keeps
     * the stored value instead of inventing one.
     */
    private fun applyShadowDetailFromUi() {
        val selected = shadowDetailButtons.indexOfFirst { it.isSelected }
        if (selected < 0) {
            statusLabel.text = "No shadow-detail level selected — the saved level is unchanged."
            return
        }
        val detail = clampShadowDetail(SHADOW_DETAIL_LEVELS[selected].first)
        val saved = AppConfig.load().copy(shadowDetail = detail)
        saved.save()
        view3d?.applyShadowDetail(detail)
        statusLabel.text = "Shadow detail applied and saved for this account (${SHADOW_DETAIL_LEVELS[selected].second})." +
            if (detail == 1) " Level 1 is reserved — sun shadows are not built yet." else ""
    }

    /**
     * Read the Settings tab's glow/bloom checkbox, persist the flag
     * for this account, and apply it to the live 3D view (design §6,
     * E-5, mirror cycle 45). Takes effect on the next glow sync
     * through the renderer's field (the applied-options gate — the
     * options only move when the flag flips). The bridge renders no
     * bloom pass — the flag gates the resolved options +
     * post-processing state only (K-M45-1).
     */
    private fun applyGlowFromUi() {
        val on = glowOnBox.isSelected
        val saved = AppConfig.load().copy(glowOn = on)
        saved.save()
        view3d?.applyGlowOn(on)
        statusLabel.text = "Glow / bloom ${if (on) "on" else "off"} — applied and saved for this account (bloom 0.325, 512px, 4 levels, ADD, 1.0 threshold)."
    }

    /**
     * Mirror the trunk's Battery-Saver interaction (trap T116-5): while
     * saver is on, the dyn-res toggle shows checked-but-disabled (the
     * saver forces the 50–72% profile regardless of the stored
     * toggle); off restores the stored value. Reads the stored config,
     * so call it after a save when the stored value has just changed.
     */
    private fun syncGraphicsDynResRow() {
        if (batterySaverBox.isSelected) {
            dynamicResolutionBox.isSelected = true
            dynamicResolutionBox.isEnabled = false
        } else {
            dynamicResolutionBox.isSelected = AppConfig.load().dynamicResolutionEnabled
            dynamicResolutionBox.isEnabled = true
        }
    }

    /** Sync this section's controls from a saved config (after a preset apply / load / reset). */
    private fun syncGraphicsSectionFromConfig(saved: AppConfig) {
        val matched = PcRenderOptimization.matchingPresetForBridge(saved.toRenderSnapshot())
        graphicsPresetCombo.selectedIndex = matched?.level ?: -1
        maxDrawnObjectsSlider.value = saved.maxDrawnObjects.coerceIn(300, 2500)
        maxDrawnObjectsValueLabel.text = "${saved.maxDrawnObjects} objects"
        batterySaverBox.isSelected = saved.batterySaverEnabled
        for ((i, mode) in PcVSyncMode.entries.withIndex()) {
            if (i < vsyncButtons.size) vsyncButtons[i].isSelected = PcVSyncMode.byKey(saved.vsyncModeKey) == mode
        }
        predictivePreloadingBox.isSelected = saved.predictiveTexturePreloading
        hapticFeedbackBox.isSelected = saved.hapticFeedbackEnabled
        syncGraphicsDynResRow()
        refreshSavedPresetCombo()
        refreshGraphicsStatusLine()
    }

    /** Rebuild the saved-preset combo from the stored list, keeping the selection when it still exists. */
    private fun refreshSavedPresetCombo() {
        val keep = savedPresetCombo.selectedItem as? String
        savedPresetCombo.removeAllItems()
        for (preset in AppConfig.load().savedGraphicsPresets) savedPresetCombo.addItem(preset.name)
        if (keep != null) savedPresetCombo.selectedItem = keep
    }

    /** The Graphics section's status line: matched preset (or Custom ~nearest) + live renderer state. */
    private fun refreshGraphicsStatusLine() {
        val config = AppConfig.load()
        val snapshot = config.toRenderSnapshot()
        val matched = PcRenderOptimization.matchingPresetForBridge(snapshot)
        val label = matched?.label
            ?: "Custom (~${PcGraphicsPreset.byLevel(PcRenderOptimization.nearestPresetLevel(snapshot)).label})"
        graphicsStatusLabel.text = "Current: $label · ${config.drawDistance} m draw · ${config.maxDrawnObjects} objs · " +
            "${LodUi.formatLodFactor(config.renderVolumeLodFactor)}x LOD · " +
            (view3d?.graphicsStatusLine() ?: "V-Sync: — (no 3D view yet)")
    }

    /**
     * Read the Settings tab's Graphics controls, persist them for this
     * account, and apply them to the live 3D view (design §6, mirror
     * cycle 116). Draw distance / LOD factor / shadow detail / glow are
     * NOT read here — they belong to the LOD / shadow / glow sections
     * and their own Apply buttons; this section owns the object
     * budget, dyn-res, battery saver, vsync, predictive preloading and
     * haptics. While Battery Saver is on, the dyn-res box is disabled
     * and shows checked — the STORED toggle is preserved, never
     * overwritten by the display state (T116-5).
     */
    private fun applyGraphicsSettingsFromUi() {
        val settings = PcRenderOptimization.PcRenderSettings(
            maxDrawnObjects = maxDrawnObjectsSlider.value,
            dynamicResolutionEnabled = if (dynamicResolutionBox.isEnabled) dynamicResolutionBox.isSelected
            else AppConfig.load().dynamicResolutionEnabled,
            batterySaverEnabled = batterySaverBox.isSelected,
            vsyncModeKey = PcVSyncMode.entries.getOrNull(
                vsyncButtons.indexOfFirst { it.isSelected },
            )?.key ?: PcVSyncMode.DEFAULT.key,
            predictiveTexturePreloading = predictivePreloadingBox.isSelected,
            hapticFeedbackEnabled = hapticFeedbackBox.isSelected,
        ).clamped()
        val saved = AppConfig.load().copy(
            maxDrawnObjects = settings.maxDrawnObjects,
            dynamicResolutionEnabled = settings.dynamicResolutionEnabled,
            batterySaverEnabled = settings.batterySaverEnabled,
            adaptiveQualityEnabled = adaptiveQualityBox.isSelected,
            vsyncModeKey = settings.vsyncModeKey,
            predictiveTexturePreloading = settings.predictiveTexturePreloading,
            hapticFeedbackEnabled = settings.hapticFeedbackEnabled,
        )
        saved.save()
        view3d?.applyRenderSettings(settings)
        armAdaptiveQuality(saved)
        syncGraphicsDynResRow()
        refreshGraphicsStatusLine()
        statusLabel.text = "Graphics settings applied and saved for this account (max ${settings.maxDrawnObjects} objects, " +
            "${PcVSyncMode.byKey(settings.vsyncModeKey).label}, battery saver " +
            if (settings.batterySaverEnabled) "on — 50–72% scale, 30 FPS cap." else "off."
    }

    /**
     * Apply one graphics preset snapshot — the trunk's
     * `applyGraphicsSnapshot`, complete, no partial-apply trap: all
     * six modelled fields are written (draw, objects, LOD, dyn-res,
     * shadow detail, glow) and the LOD / shadow / glow sections'
     * controls are synced to match, so no section disagrees with the
     * store afterwards. The five unmodelled snapshot fields are not
     * written anywhere (D116-13).
     */
    private fun applyGraphicsPresetSnapshot(snapshot: PcGraphicsQualitySnapshot, sourceLabel: String) {
        val saved = AppConfig.load().withGraphicsSnapshot(snapshot)
        saved.save()
        lodFactorSlider.value = (saved.renderVolumeLodFactor * 100).toInt().coerceIn(1, 400)
        lodFactorValueLabel.text = LodUi.formatLodFactor(saved.renderVolumeLodFactor)
        drawDistanceSlider.value = saved.drawDistance.coerceIn(16, 512)
        drawDistanceValueLabel.text = "${saved.drawDistance} m"
        for ((i, level) in SHADOW_DETAIL_LEVELS.withIndex()) {
            if (i < shadowDetailButtons.size) shadowDetailButtons[i].isSelected = level.first == saved.shadowDetail
        }
        glowOnBox.isSelected = saved.glowOn
        syncGraphicsSectionFromConfig(saved)
        view3d?.applyLodSettings(saved.toLodSettings())
        view3d?.applyShadowDetail(saved.shadowDetail)
        view3d?.applyGlowOn(saved.glowOn)
        view3d?.applyRenderSettings(saved.toRenderSettings())
        pcQuickPrefsPanel?.refresh()
        statusLabel.text = "$sourceLabel applied and saved for this account " +
            "(${saved.drawDistance} m draw · ${saved.maxDrawnObjects} objs · " +
            "${LodUi.formatLodFactor(saved.renderVolumeLodFactor)}x LOD · shadow ${saved.shadowDetail} · glow ${if (saved.glowOn) "on" else "off"})."
    }

    /** Apply the preset staged in the combo (nothing staged = no-op with an honest line). */
    // ---- adaptive quality (pass 2, DeltaFPS pattern) ----

    /** (Re)arm the controller from the stored config: ceiling = the
     *  currently matched preset level (or Recommended when custom). */
    private fun armAdaptiveQuality(config: AppConfig) {
        if (!config.adaptiveQualityEnabled) {
            adaptiveQuality = null
            return
        }
        val ceiling = PcRenderOptimization.matchingPresetForBridge(config.toRenderSnapshot())?.level
            ?: PcGraphicsPreset.RECOMMENDED.level
        val existing = adaptiveQuality
        if (existing == null || existing.ceilingLevel != ceiling) {
            adaptiveQuality = PcAdaptiveQualityController(ceilingLevel = ceiling)
        }
    }

    /** One FPS sample from the 3D view (~2/sec): apply a step when the controller decides. */
    private fun onAdaptiveFpsSample(fps: Int) {
        val controller = adaptiveQuality ?: return
        val decision = controller.evaluate(fps)
        val target = decision.targetLevel ?: return
        SwingUtilities.invokeLater {
            val preset = PcGraphicsPreset.byLevel(target)
            applyGraphicsPresetSnapshot(preset.toSnapshot(), "Adaptive quality: ${preset.label} (${decision.reason})")
            // Applying a snapshot rewrites the stored preset, which
            // would raise the ceiling — re-pin the controller to the
            // level it chose (it tracks current/ceiling itself).
            adaptiveQuality?.let { it.currentLevel = target }
        }
    }

    private fun applyGraphicsPresetFromUi() {
        val idx = graphicsPresetCombo.selectedIndex
        if (idx < 0) {
            statusLabel.text = "Pick a quality preset first — or Reset to Recommended (Mid)."
            return
        }
        val preset = PcGraphicsPreset.byLevel(idx)
        adaptiveQuality?.onUserPreset(preset.level)
        applyGraphicsPresetSnapshot(preset.toSnapshot(), "Quality preset ${preset.label}")
    }

    /**
     * Read the current UI state as a snapshot and save it under the
     * typed name — the trunk's `ViewerHost.saveGraphicsPreset`. The
     * snapshot is read from the CONTROLS (the live UI state, including
     * the LOD / shadow / glow sections), not from the stored config,
     * so saving does not need an Apply first. Same-name (case-insensitive)
     * replaces; the host keeps the LAST 12 (trap T116-11).
     */
    private fun saveGraphicsPresetFromUi() {
        val name = PcSavedGraphicsPresetCodec.sanitizeName(savedPresetNameField.text)
        if (name.isEmpty()) {
            statusLabel.text = "Name the preset first — an empty name cannot be saved."
            return
        }
        val snapshot = readGraphicsSnapshotFromUi()
        val config = AppConfig.load()
        val kept = config.savedGraphicsPresets
            .filterNot { it.name.equals(name, ignoreCase = true) } +
            PcSavedGraphicsPreset(name, snapshot)
        val trimmed = kept.takeLast(PcSavedGraphicsPresetCodec.MAX_SAVED_PRESETS)
        config.copy(savedGraphicsPresets = trimmed).save()
        savedPresetNameField.text = ""
        refreshSavedPresetCombo()
        savedPresetCombo.selectedItem = name
        statusLabel.text = "Graphics preset \"$name\" saved (${trimmed.size}/${PcSavedGraphicsPresetCodec.MAX_SAVED_PRESETS})."
    }

    /** The current UI state as a graphics snapshot (controls, not the stored config). */
    private fun readGraphicsSnapshotFromUi(): PcGraphicsQualitySnapshot {
        val shadow = SHADOW_DETAIL_LEVELS.getOrNull(
            shadowDetailButtons.indexOfFirst { it.isSelected },
        )?.first ?: AppConfig.load().shadowDetail
        return PcGraphicsQualitySnapshot(
            drawDistanceMeters = drawDistanceSlider.value.toFloat(),
            maxDrawnObjects = maxDrawnObjectsSlider.value,
            lodFactor = lodFactorSlider.value / 100f,
            dynamicResolutionEnabled = if (dynamicResolutionBox.isEnabled) dynamicResolutionBox.isSelected
            else AppConfig.load().dynamicResolutionEnabled,
            shadowDetail = shadow,
            shadowResolutionScale = 1.0f,
            glowOn = glowOnBox.isSelected,
            dynamicSkyIbl = true,
            gpuSkinningEnabled = false,
            vramBudgetMb = 256,
            maxAvatarComplexity = 120_000,
        ).clamped()
    }

    /** Load the selected saved preset (complete snapshot apply, same as a quality preset). */
    private fun loadSavedGraphicsPresetFromUi() {
        val name = savedPresetCombo.selectedItem as? String
        if (name == null) {
            statusLabel.text = "No saved preset selected — save one first."
            return
        }
        val preset = AppConfig.load().savedGraphicsPresets.firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (preset == null) {
            statusLabel.text = "Saved preset \"$name\" is gone — the list was rebuilt; pick another."
            refreshSavedPresetCombo()
            return
        }
        applyGraphicsPresetSnapshot(preset.snapshot, "Saved preset \"${preset.name}\"")
    }

    /** Delete the selected saved preset (case-insensitive name match). */
    private fun deleteSavedGraphicsPresetFromUi() {
        val name = savedPresetCombo.selectedItem as? String
        if (name == null) {
            statusLabel.text = "No saved preset selected — nothing to delete."
            return
        }
        val config = AppConfig.load()
        val kept = config.savedGraphicsPresets.filterNot { it.name.equals(name, ignoreCase = true) }
        if (kept.size == config.savedGraphicsPresets.size) {
            statusLabel.text = "Saved preset \"$name\" is already gone."
            refreshSavedPresetCombo()
            return
        }
        config.copy(savedGraphicsPresets = kept).save()
        refreshSavedPresetCombo()
        statusLabel.text = "Graphics preset \"$name\" deleted (${kept.size} left)."
    }

    /**
     * Read the Settings tab's bug-report controls, persist them for
     * this account, and rebuild the reporter at once (mirror cycle
     * 64). The toggle takes effect immediately for the next capture;
     * turning it off stops the automatic send but keeps capturing +
     * queueing on-device — only the MANUAL button still sends.
     */
    private fun applyBugReportsSettingsFromUi() {
        val saved = AppConfig.load().copy(
            bugReportsOn = bugReportsBox.isSelected,
            bugReportEndpoint = bugReportEndpointField.text.trim(),
        )
        saved.save()
        BugReports.configure(http, saved)
        statusLabel.text = "Bug-report settings saved — automatic reports " +
            "${if (saved.bugReportsOn) "on" else "off (captures still queue on-device)"}."
    }

    /**
     * Read the Settings tab's object-media controls, persist them for
     * this account, and apply them to the live playback session at once
     * (mirror cycle 67). The session reads the new values on the next
     * entry arrival — an impl already loading is not re-driven by the
     * flip, which matches the viewer's `updateMediaImpl` sync (it runs
     * on entry arrival, not on the setting change).
     */
    private fun openSharedMediaSheet(objectId: Uuid, faceIndex: Int) {
        if (!sharedMediaEnabled) {
            statusLabel.text = "Shared Media is disabled in Settings."
            return
        }
        val resolved = PcSharedMediaLogic.resolveMediaFace(mediaTracker, objectId, faceIndex)
        if (resolved == null) {
            statusLabel.text = "Selected object has no Shared Media (MOAP) entries."
            return
        }
        val dialog = PcSharedMediaDialog(
            owner = frame,
            objectId = objectId,
            initialFaceIndex = resolved.faceIndex,
            gridKey = gridKey,
            tracker = mediaTracker,
            mediaPlayback = mediaPlayback,
            storageManager = webViewStorage,
            scope = sessionScope,
        )
        dialog.setLocationRelativeTo(frame)
        dialog.isVisible = true
    }

    private fun applyMediaSettingsFromUi() {
        val saved = AppConfig.load().copy(
            mediaAutoPlayEnable = mediaAutoPlayBox.isSelected,
            mediaTentativeAutoPlay = mediaTentativeBox.isSelected,
            parcelMusicEnabled = parcelMusicEnabledBox.isSelected,
            parcelMediaEnabled = parcelMediaEnabledBox.isSelected,
            sharedMediaEnabled = sharedMediaEnabledBox.isSelected,
            allowPortableHostMediaFallback = allowPortableHostMediaFallbackBox.isSelected,
        )
        saved.save()
        LibVlcRuntime.resetCache()
        WebView2Runtime.resetCache()
        mediaAutoPlayEnable = saved.mediaAutoPlayEnable
        mediaTentativeAutoPlay = saved.mediaTentativeAutoPlay
        sharedMediaEnabled = saved.sharedMediaEnabled
        parcelAudioPlayer?.updatePreferences(
            musicOn = saved.parcelMusicEnabled,
            musicVol = saved.parcelMusicVolume,
            mediaOn = saved.parcelMediaEnabled,
            mediaVol = saved.parcelMediaVolume,
        )
        statusLabel.text = "Media settings saved — parcel music ${if (saved.parcelMusicEnabled) "on" else "off"}, " +
            "Shared Media ${if (saved.sharedMediaEnabled) "on" else "off"}, " +
            "auto-play ${if (saved.mediaAutoPlayEnable) "on" else "off"}."
    }

    /**
     * The MANUAL leg (mirror cycle 64): prompt for an optional note,
     * capture a MANUAL report, and send it even when automatic
     * sending is off. Until the reports endpoint deploys the report
     * queues in bug-reports/ instead — the status line says so
     * honestly rather than claiming it was delivered.
     */
    private fun showDisconnectDialog(reason: String) {
        val dialog = JDialog(frame, "Disconnected", true)
        val trimmedReason = reason.trim()
        val messageArea = JTextArea(
            if (trimmedReason.isNotEmpty()) {
                "You have been disconnected from the region.\n\nReason: $trimmedReason"
            } else {
                "You have been disconnected from the region."
            },
            4,
            44,
        ).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        }
        val outboxButton = JButton(PcStrings.desktop("Queue Offline Actions…"))
        val relogButton = JButton(PcStrings.desktop("Relog"))
        val dismissButton = JButton(PcStrings.desktop("Dismiss"))
        outboxButton.addActionListener {
            openPostDisconnectOutboxDialog(dialog)
        }
        relogButton.addActionListener {
            dialog.dispose()
            logoutToLogin()
        }
        dismissButton.addActionListener {
            dialog.dispose()
        }
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dialog.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosed(e: java.awt.event.WindowEvent) {
                disconnectDialogGate.onDialogClosed()
            }
        })
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
            add(outboxButton)
            add(relogButton)
            add(dismissButton)
        }
        val body = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(JScrollPane(messageArea), BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }
        dialog.contentPane.layout = BorderLayout()
        dialog.contentPane.add(body, BorderLayout.CENTER)
        PcTheme.applyTo(dialog.contentPane)
        dialog.pack()
        dialog.setLocationRelativeTo(frame)
        dialog.isVisible = true
    }

    /** Diagnostics dialog (G-D1): live values only, refreshed on
     *  every open — version, grid/region, the bug-report queue, the
     *  cache limit, the log file, and the honest SimStats line. */
    private fun showDiagnosticsDialog() {
        fun buildDiagnosticsText(): String {
            val cfg = AppConfig.load()
            val lines = diagnosticsSummaryLines(
                version = LINKPOINT_PC_VERSION,
                gridKey = gridKey,
                regionName = session.region.value?.name ?: "",
                pendingReports = BugReports.pendingCount(),
                pendingCrashes = BugReports.pendingCrashCount(),
                cacheLimitMb = cfg.cacheTotalLimitMb,
                logFileName = AppLog.file.name,
                logBytes = runCatching { AppLog.file.length() }.getOrDefault(0L),
            ) + "Render settings: ${formatRenderSettingsSummary(session.renderSettings.value)}"
            return lines.joinToString("\n")
        }

        val dialog = JDialog(frame, "Diagnostics", true)
        val textArea = JTextArea(buildDiagnosticsText(), 12, 64).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            caretPosition = 0
        }
        val dialogStatusLabel = JLabel(" ")

        val copyButton = JButton(PcStrings.desktop("Copy"))
        val openLogsButton = JButton(PcStrings.desktop("Open Logs"))
        val clearCacheButton = JButton(PcStrings.desktop("Clear Cache"))
        val closeButton = JButton(PcStrings.base("common.close"))

        copyButton.addActionListener {
            BugReports.copyToClipboard(textArea.text)
            dialogStatusLabel.text = "Diagnostics copied to clipboard."
        }
        openLogsButton.addActionListener {
            val logDir = AppLog.file.absoluteFile.parentFile ?: java.io.File(".")
            runCatching { if (!logDir.exists()) logDir.mkdirs() }
            val opened = runCatching {
                java.awt.Desktop.isDesktopSupported() &&
                    java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN) &&
                    run {
                        java.awt.Desktop.getDesktop().open(logDir)
                        true
                    }
            }.getOrDefault(false)
            if (opened) {
                dialogStatusLabel.text = "Opened logs folder: ${logDir.absolutePath}"
            } else {
                BugReports.copyToClipboard(logDir.absolutePath)
                dialogStatusLabel.text = "Could not open logs folder — path copied to clipboard: ${logDir.absolutePath}"
            }
        }
        clearCacheButton.addActionListener {
            val total = PcAssetCacheManager.formatBytes(cacheManager.overview().totalBytesUsed)
            val answer = JOptionPane.showConfirmDialog(
                dialog,
                "Clear all caches? This deletes $total of cached files. They re-download on demand.",
                "Clear all caches",
                JOptionPane.YES_NO_OPTION,
            )
            if (answer != JOptionPane.YES_OPTION) return@addActionListener
            cacheManager.clearAll()
            textArea.text = buildDiagnosticsText()
            textArea.caretPosition = 0
            val msg = "All caches cleared ($total deleted)."
            dialogStatusLabel.text = msg
            statusLabel.text = msg
        }
        closeButton.addActionListener { dialog.dispose() }

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
            add(copyButton)
            add(openLogsButton)
            add(clearCacheButton)
            add(closeButton)
        }
        val south = JPanel(BorderLayout(4, 4)).apply {
            add(dialogStatusLabel, BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }
        val body = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(JScrollPane(textArea), BorderLayout.CENTER)
            add(south, BorderLayout.SOUTH)
        }
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dialog.contentPane.layout = BorderLayout()
        dialog.contentPane.add(body, BorderLayout.CENTER)
        PcTheme.applyTo(dialog.contentPane)
        dialog.pack()
        dialog.setLocationRelativeTo(frame)
        dialog.isVisible = true
    }

    private fun sendManualBugReport() {
        PcCrashPromptDialog.showManualDialog(frame, AppConfig.load())
    }

    private fun applyVoiceProcessingSettingsFromUi() {
        val settings = voiceProcessingFromUi(
            echoCancellation = voiceEchoBox.isSelected,
            automaticGainControl = voiceAgcBox.isSelected,
            noiseSuppressionLevel = voiceNsSlider.value,
        )
        VoiceProcessingStore.saveSettings(settings)
        session.updateVoiceProcessingSettings(settings)
        statusLabel.text = "Voice-processing settings applied and saved for this account. " +
            "Echo cancellation ${if (settings.echoCancellation) "on" else "off"}, " +
            "gain control ${if (settings.automaticGainControl) "on" else "off"}, " +
            "noise suppression ${noiseSuppressionLabel(settings.noiseSuppressionLevel)}."
    }

    /**
     * Read the Settings tab's Omnifilter toggle, persist it for this
     * account, and push it to the session (U-65, spec §7). The toggle
     * is the same store as the editor floater's master toggle — one
     * source of truth, the file (`omnifilter-<slug>.xml`). The core
     * setter is a plain StateFlow write, safe offline; the matcher
     * reads the live value on every message, so flipping it takes
     * effect at once. OFF means the matcher never runs (D-U65-2).
     */
    private fun applyOmnifilterSettingsFromUi() {
        val account = AppConfig.load()
        val settings = OmnifilterStore.loadSettings(account.gridKey, account.username)
            .copy(enabled = omnifilterBox.isSelected)
        OmnifilterStore.saveSettings(settings, account.gridKey, account.username)
        session.updateOmnifilterSettings(settings)
        statusLabel.text = "Message rules (Omnifilter) ${if (settings.enabled) "on" else "off"} — saved for this account."
    }

    /**
     * Read the Settings tab's CmdLine toggle, persist it for this
     * account, and push it to the session (U-65, spec §7). The
     * toggle is the `FSCmdLine` master toggle, shipped ON. OFF
     * means the composer skips the CmdLine step entirely: every
     * line goes to chat (the `/lua` check still runs — U-59 is
     * independent of this toggle).
     */
    private fun applyCmdLineSettingsFromUi() {
        val account = AppConfig.load()
        val settings = CmdLineStore.loadSettings(account.gridKey, account.username)
            .copy(enabled = cmdLineBox.isSelected)
        CmdLineStore.saveSettings(settings, account.gridKey, account.username)
        session.updateCmdLineSettings(settings)
        statusLabel.text = "Chat commands (CmdLine) ${if (settings.enabled) "on" else "off"} — saved for this account."
    }

    /**
     * Read the Settings tab's language picker, persist it for this
     * account, and push it to the live session. The core sets the
     * purge flag when the resolved language changes and launches
     * the UpdateAgentLanguage POST; the bridge never POSTs to the
     * cap itself — except the re-POST: the core posts only on a
     * resolved-language change, so after a public-only flip the
     * bridge calls `session.updateAgentLanguage()` itself (D-U63-C4;
     * mirror cycle 27 closes the K-LANG-9 / O-U63-C6 gap). The
     * per-account file is re-saved after the setter so the flag the
     * core set survives in the file until a shell clears it (the
     * cycle-24 order saved only the pre-setter value, so the flag
     * never survived a restart). The status line names the resolved
     * catalogue, never the raw picker label — the stored value is
     * the code — and its grid half is "told now" with a live session,
     * "told when you connect" pre-login (K-LANG-5). The purge line
     * shows only while the flag reads 1 (D-LANG-6). This is the
     * section's own Apply (D-LANG-3): the bridge has no SAVE CHANGES
     * the language write could piggyback on.
     */
    private fun applyLanguageSettingsFromUi() {
        val prefs = AppConfig.load()
        val options = languagePickerOptions()
        val code = languageCodeForPickerLabel(options, languagePickerBox.selectedItem as? String ?: "")
        val preference = LanguagePreference(
            language = code,
            languageIsPublic = languagePublicBox.isSelected,
        )
        val oldPreference = session.languagePreference.value
        LanguagePreferenceStore.savePreference(preference, prefs.gridKey, prefs.username)
        session.updateLanguagePreference(preference)
        // Persist the value the core now holds — including the purge
        // flag it set on a resolved-language change — so the flag
        // survives in the per-account file until a shell clears it.
        LanguagePreferenceStore.savePreference(session.languagePreference.value, prefs.gridKey, prefs.username)
        // Public-only flip (D-U63-C4): the core alone would not POST.
        if (languageApplyNeedsRepost(oldPreference, preference, systemLanguage())) {
            sessionScope.launch { session.updateAgentLanguage() }
        }
        languagePurgeLabel.isVisible = session.languagePreference.value.purgeCacheOnNextStartup
        val resolved = PcStrings.setLanguage(code, systemLanguage())
        refreshLocalizedUi()
        statusLabel.text = PcStrings.desktopFmt(
            "Interface language saved for this account — {0} ({1}). {2}",
            LanguageResolver.nativeName(resolved),
            resolved,
            PcStrings.desktop(languageStatusGridLine(session.selfId != null)),
        )
    }

    /**
     * Refresh top-level Swing chrome (header buttons, tabs, Settings language
     * controls, and layout bounds) immediately after [PcStrings.setLanguage]
     * so French and Japanese labels update without restarting the app.
     */
    private fun refreshLocalizedUi() {
        refreshBalanceButton.text = PcStrings.desktop("Refresh L$")
        paymentsButton.text = PcStrings.desktop("L$ Payments")
        checkUpdatesButton.text = PcStrings.desktop("Check for Updates")
        sendBugReportButton.text = PcStrings.desktop("Send bug report")
        diagnosticsButton.text = PcStrings.desktop("Diagnostics")
        directorButton.text = PcStrings.desktop("DIRECTOR")
        logoutButton.text = PcStrings.desktop("Log out")
        languageSectionLabel.text = PcStrings.desktop("Language (interface)")
        languageHonestLabel.text = PcStrings.desktop(LANGUAGE_HONEST_LINE)
        languageScopeLabel.text = PcStrings.desktop(LANGUAGE_SCOPE_LINE)
        languagePublicBox.text = PcStrings.desktop("Share my language with scripts (llGetAgentLanguage)")
        languageApplyButton.text = PcStrings.desktop("Apply language settings")
        languagePurgeLabel.text = PcStrings.desktop(LANGUAGE_PURGE_LINE)
        frame.rootPane?.revalidate()
        frame.rootPane?.repaint()
    }

    /**
     * Read the Settings tab's recording-consent toggle, persist it
     * for this account, and push it to the session flag (spec §2.2:
     * write the store key first, then set the flag). A flip with a
     * live session applies immediately; the value is re-pushed at
     * the next login from the store. The status line claims nothing
     * about other viewers — the flag cannot reach them until a
     * distribution channel exists (D-U67-7).
     */
    private fun applyRecordingConsentFromUi() {
        val prefs = AppConfig.load()
        val consent = consentFromToggle(recordingConsentBox.isSelected)
        RecordingConsentStore.saveConsent(consent, prefs.gridKey, prefs.username)
        recordingConsentSession.apply(consent)
        updateRecordingConsentPill()
        statusLabel.text = if (consent) {
            "Recording consent saved for this account — you may be included in other viewers' recordings."
        } else {
            "Recording consent saved for this account — you asked not to be included in other people's recordings."
        }
    }

    private fun rebuildOffers(offers: List<PendingOffer>) {
        val selected = offersList.selectedValue
        offersModel.clear()
        offers.forEach { offersModel.addElement(it) }
        if (selected != null) {
            val idx = (0 until offersModel.size()).firstOrNull { offersModel.getElementAt(it) == selected }
            if (idx != null) offersList.selectedIndex = idx
        }
        notificationCenter.ingestPendingOffers(offers, session.groups.value)
        val badge = PcNotificationPolicy.badgeLabel(maxOf(offers.size, notificationCenter.unreadCount))
        val offersTitle = if (badge == null) "Offers" else "Offers ($badge)"
        categorizedTabs?.setPanelTitle("offers", offersTitle)
        // O2: the Offers title also updates the PANELS launcher and its floating dialog.
        dockedWindow?.setPanelTitle("offers", offersTitle)
        updateOfferDetail()

        // Requirement 4: ALWAYS prompt with a modal warning for script L$ debit
        // permission bits (0x0002 and 0x80000), even when Do Not Disturb is active.
        val pendingCaution = offers.filterIsInstance<PendingOffer.ScriptPermissions>()
            .firstOrNull { offerRequiresCaution(it) && promptedCautionOfferIds.add(it.id) }
        if (pendingCaution != null) {
            SwingUtilities.invokeLater {
                val granted = PcNotificationCenterDialogs.showScriptDebitCautionModal(frame, pendingCaution)
                val audit = PcNotificationPolicy.permissionAuditLine(
                    grant = granted,
                    questions = pendingCaution.questions,
                    objectName = pendingCaution.fromName,
                    objectOwner = pendingCaution.fromId.toString(),
                )
                AppLog.info(audit)
                if (granted) {
                    runSessionAction("Script permissions granted") {
                        session.acceptOffer(pendingCaution)
                        notificationCenter.resolveByReference(
                            offerNotificationReferenceId(pendingCaution),
                            PcNotificationStatus.RESOLVED,
                            "Granted",
                        )
                    }
                } else {
                    runSessionAction("Script permissions denied") {
                        session.declineOffer(pendingCaution)
                        notificationCenter.resolveByReference(
                            offerNotificationReferenceId(pendingCaution),
                            PcNotificationStatus.DISMISSED,
                            "Denied",
                        )
                    }
                }
            }
        }
    }

    private fun updateOfferDetail() {
        val offer = offersList.selectedValue
        // Mirror cycle 82 (PR #5 offer cards): the detail text, the
        // fee-aware Accept label, the Block availability, and the counter
        // all come from the OfferCards helpers.
        offerDetailArea.text = offer?.let { offerDetailText(it, session.groups.value) }
            ?: "Friend requests, teleport offers and other requests land here. Pick one to see its message, then Accept or Decline."
        val lureAllowed = offer !is PendingOffer.Lure || rlvaAdapter.canAcceptTeleportLure(offer.fromId.toString())
        val baseAcceptLabel = offer?.let { offerAcceptLabel(it) } ?: "Accept"
        acceptOfferButton.text = if (offer is PendingOffer.Lure) {
            PcRlvaUiGates.lureAcceptLabel(lureAllowed, baseAcceptLabel)
        } else {
            baseAcceptLabel
        }
        acceptOfferButton.isEnabled = offer != null && lureAllowed
        acceptOfferButton.toolTipText = if (offer is PendingOffer.Lure && !lureAllowed) {
            PcRlvaUiGates.LURE_LOCKED_TOOLTIP
        } else {
            null
        }
        offerBlockButton.isEnabled = offer != null && offerBlockableSenderId(offer, session.selfId) != null
        offerCounterLabel.text = offerCounterText(offersList.selectedIndex, offersModel.size())
    }

    // ---- actions ----------------------------------------------------------------------

    private fun runSessionAction(doneStatus: String, action: () -> Unit) {
        try {
            action()
            statusLabel.text = doneStatus
        } catch (e: Exception) {
            statusLabel.text = "Could not: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun sendFriendRequestTo(id: Uuid, message: String) {
        runSessionAction("Friend request sent") {
            session.sendFriendRequest(id, message.trim().ifEmpty { "Would you like to be my friend?" })
        }
    }

    private fun offerTeleportTo(id: Uuid) {
        runSessionAction("Teleport offer sent") { session.offerTeleport(id) }
    }

    private fun syncObjectVisibilityPanels() {
        SwingUtilities.invokeLater {
            assetBlacklistPanel?.refresh()
            areaSearchPanel?.refreshDisplay()
            objectsPanelRef?.refresh()
        }
    }

    private fun blacklistAssetAndSync(assetId: Uuid) {
        session.blacklistAsset(assetId)
        AssetBlacklistStore.save(session, gridKey, AppConfig.load().username)
        syncObjectVisibilityPanels()
    }

    private fun openMaterialEditorForObject(fullId: Uuid) {
        SwingUtilities.invokeLater {
            selectSessionPanel("material_editor")
            materialEditorPanelRef?.selectObject(fullId, face = 0)
        }
    }

    private fun openPayDialogForObject(
        localId: Long,
        fullId: Uuid,
        cachedProps: app.linkpoint.core.scene.ObjectProperties?,
    ) {
        val existing = cachedProps ?: session.propertiesStore[fullId]
        if (existing != null &&
            existing.name.isNotBlank() &&
            (existing.ownerId != Uuid.ZERO || existing.groupId != Uuid.ZERO)
        ) {
            openPaymentDialog(
                PcPaymentTarget.InWorldObject(
                    id = fullId,
                    name = existing.name,
                    localId = localId,
                    ownerId = existing.ownerId.takeIf { it != Uuid.ZERO },
                    groupId = existing.groupId.takeIf { it != Uuid.ZERO },
                ),
            )
            return
        }
        statusLabel.text = "Fetching object properties for payment…"
        appScope.launch {
            val fetched = runCatching { session.requestObjectProperties(listOf(fullId))[fullId] }.getOrNull()
                ?: existing
            if (fetched != null) {
                objectSelectionModel.updateProperties(fullId, fetched)
            }
            SwingUtilities.invokeLater {
                openPaymentDialog(
                    PcPaymentTarget.InWorldObject(
                        id = fullId,
                        name = fetched?.name?.ifBlank { null } ?: "Object #$localId",
                        localId = localId,
                        ownerId = fetched?.ownerId?.takeIf { it != Uuid.ZERO },
                        groupId = fetched?.groupId?.takeIf { it != Uuid.ZERO },
                    ),
                )
            }
        }
    }

    private fun openInspectDialogForObject(selected: PcSelectedObject) {
        val fullId = selected.fullId
        val cached = selected.properties ?: fullId?.let { session.propertiesStore[it] }
        val initialSelection = if (cached != null && selected.properties == null) {
            selected.copy(properties = cached)
        } else {
            selected
        }
        val initialNote = if (fullId != null && cached == null) "Fetching object properties…" else null
        val dialog = PcObjectInspectDialog(
            owner = frame,
            initial = PcObjectInspectDetails.fromSelection(initialSelection, statusNote = initialNote),
            onStatus = { msg -> statusLabel.text = msg },
        )
        dialog.isVisible = true
        if (fullId != null && cached == null) {
            appScope.launch {
                val fetched = runCatching { session.requestObjectProperties(listOf(fullId))[fullId] }.getOrNull()
                if (fetched != null) {
                    objectSelectionModel.updateProperties(fullId, fetched)
                    val enriched = initialSelection.copy(properties = fetched)
                    dialog.updateDetails(PcObjectInspectDetails.fromSelection(enriched))
                } else {
                    dialog.updateDetails(
                        PcObjectInspectDetails.fromSelection(
                            initialSelection,
                            statusNote = "Simulator did not return extended properties.",
                        ),
                    )
                }
            }
        }
    }

    private fun requestTeleportFrom(id: Uuid, displayName: String) {
        when (val outcome = tryNativeTeleportRequest(session, id)) {
            TeleportRequestOutcome.NativeSent -> {
                statusLabel.text = "Teleport request sent to $displayName."
            }
            TeleportRequestOutcome.UnsupportedByCore -> {
                openConversation(id)
                statusLabel.text = "Opened IM with $displayName to request a teleport (native teleport requests are not supported by core)."
            }
            is TeleportRequestOutcome.Failed -> {
                openConversation(id)
                statusLabel.text = "Native teleport request to $displayName failed (${outcome.reason}) — opened IM as fallback."
            }
        }
    }

    private fun loadGroupInfo(groupId: Uuid?, force: Boolean = false) {
        groupInfoFetchJob?.cancel()
        if (groupId == null) {
            renderGroupInfo()
            return
        }
        val hasProfile = session.groupStore.profiles.value.containsKey(groupId)
        if (!force && hasProfile) {
            renderGroupInfo()
            return
        }
        groupInfoTimedOut -= groupId
        groupInfoStatusLabel.text = "Loading group info…"
        renderGroupInfo()
        runCatching { session.requestGroupProfile(groupId) }
            .onFailure { statusLabel.text = "Could not request group profile: ${it.message ?: it.javaClass.simpleName}" }
        runCatching { session.requestGroupRoles(groupId) }
        groupInfoFetchJob = sessionScope.launch {
            runCatching { session.requestGroupMembers(groupId) }
                .onFailure { err ->
                    SwingUtilities.invokeLater {
                        if (selectedGroup == groupId) {
                            statusLabel.text = "Group member query failed: ${err.message ?: err.javaClass.simpleName}"
                        }
                    }
                }
            delay(12_000L)
            SwingUtilities.invokeLater {
                if (selectedGroup == groupId && !session.groupStore.profiles.value.containsKey(groupId)) {
                    groupInfoTimedOut += groupId
                    val msg = "Group info query timed out — this grid or region may not answer group queries."
                    groupInfoStatusLabel.text = msg
                    statusLabel.text = msg
                    renderGroupInfo()
                }
            }
        }
    }

    private fun renderGroupInfo() {
        val group = groupsList.selectedValue ?: selectedGroup?.let { gid ->
            (0 until groupsModel.size()).asSequence().map { groupsModel.getElementAt(it) }.firstOrNull { it.id == gid }
        }
        val gid = group?.id
        val profile = gid?.let { session.groupStore.profiles.value[it] }
        val founderName = profile?.founderId?.takeIf { it != Uuid.ZERO }?.let { session.nameOf(it) }
        val timedOut = gid != null && gid in groupInfoTimedOut
        groupInfoSummaryArea.text = formatGroupProfileSummary(group, profile, founderName, timedOut)
        groupInfoSummaryArea.caretPosition = 0
        val roles = gid?.let { session.groupStore.roles.value[it] }.orEmpty()
        val selectedRoleId = groupRolesList.selectedValue?.id
        groupRolesModel.clear()
        roles.forEach { groupRolesModel.addElement(it) }
        if (selectedRoleId != null) {
            val idx = (0 until groupRolesModel.size()).firstOrNull { groupRolesModel.getElementAt(it).id == selectedRoleId }
            if (idx != null) groupRolesList.selectedIndex = idx
        }
        val members = gid?.let { session.groupStore.members.value[it] }.orEmpty()
        groupMembersModel.clear()
        members.forEach { groupMembersModel.addElement(it) }
        groupInfoStatusLabel.text = when {
            group == null -> PcStrings.desktop("Select a group to inspect its details.")
            profile != null -> "${profile.memberCount} member(s), ${roles.size} role(s) loaded."
            timedOut -> "Group info query timed out."
            else -> "Loading group info…"
        }
    }

    private fun inviteResidentToSelectedGroup() {
        val group = groupsList.selectedValue
        if (group == null) {
            statusLabel.text = "Pick a group first."
            return
        }
        val roleId = groupRolesList.selectedValue?.id ?: Uuid.ZERO
        when (val target = parseFriendRequestTarget(groupInviteField.text)) {
            FriendRequestTarget.Empty -> {
                statusLabel.text = "Enter a resident name or avatar UUID to invite."
            }
            is FriendRequestTarget.ByUuid -> {
                runSessionAction("Invited ${target.id} to ${group.name}") {
                    session.inviteToGroup(group.id, target.id, roleId)
                }
                groupInviteField.text = ""
            }
            is FriendRequestTarget.ByName -> {
                groupInviteButton.isEnabled = false
                statusLabel.text = "Looking up \"${target.query}\" to invite to ${group.name}…"
                sessionScope.launch {
                    val hits = runCatching { session.searchPeople(target.query) }.getOrNull()
                    SwingUtilities.invokeLater {
                        groupInviteButton.isEnabled = true
                        if (hits == null) {
                            statusLabel.text = "Resident directory search timed out or is unavailable — paste an avatar UUID to invite."
                        } else if (hits.isEmpty()) {
                            statusLabel.text = "No residents matched \"${target.query}\"."
                        } else {
                            val match = hits.firstOrNull { it.fullName.equals(target.query, ignoreCase = true) } ?: hits.first()
                            val name = match.fullName.ifBlank { match.id.toString() }
                            runSessionAction("Invited $name to ${group.name}") {
                                session.inviteToGroup(group.id, match.id, roleId)
                            }
                            groupInviteField.text = ""
                        }
                    }
                }
            }
        }
    }

    // L$ payments (mirror cycle 77): the confirmed payment modal and
    // the balance & payments dialog. Both are modal JDialogs owned by
    // the session frame; the payment dialog never sends on a single
    // tap — ENTRY can only advance to CONFIRM, and only CONFIRM's
    // button transmits (see LindenPayment.kt).
    private fun openPaymentDialog(target: PcPaymentTarget) {
        LindenPaymentDialog(
            frame,
            session,
            target,
            noticeLog = paymentNoticeLog,
            gridKey = gridKey,
            guardrailHost = pcSpendGuardrailHost,
        ) { msg ->
            statusLabel.text = msg
            transactionsGuardrailSummaryRow?.refresh()
            preferencesGuardrailSummaryRow?.refresh()
        }.isVisible = true
    }

    private fun openBalanceDialog() {
        BalanceAndPaymentsDialog(
            frame,
            session,
            paymentNoticeLog,
            gridKey = gridKey,
            ledgerHost = pcTransactionLedgerHost,
            guardrailHost = pcSpendGuardrailHost,
        ) { target ->
            openPaymentDialog(target)
        }.isVisible = true
    }

    private fun openMyEnvironmentsDialog() {
        val existing = myEnvironmentsDialog
        if (existing != null && existing.isDisplayable) {
            myEnvironmentsPanel?.refresh()
            existing.isVisible = true
            existing.toFront()
            return
        }
        val panel = PcMyEnvironmentsPanel(
            eepSession = eepController,
            scope = appScope,
            showUseSharedButton = true,
            onStatus = { msg -> SwingUtilities.invokeLater { statusLabel.text = msg } },
        )
        myEnvironmentsPanel = panel
        val dlg = JDialog(frame, PcStrings.desktop("My Environments"), false).apply {
            defaultCloseOperation = javax.swing.WindowConstants.HIDE_ON_CLOSE
            contentPane.add(panel, BorderLayout.CENTER)
            PcTheme.applyTo(this)
            pack()
            setLocationRelativeTo(frame)
        }
        myEnvironmentsDialog = dlg
        dlg.isVisible = true
    }

    private fun openEepStudioDialog() {
        val existing = eepStudioDialog
        if (existing != null && existing.isDisplayable) {
            eepStudioPanel?.refresh()
            existing.isVisible = true
            existing.toFront()
            return
        }
        val panel = PcEepEditorPanel(
            eepSession = eepController,
            scope = appScope,
            onStatus = { msg -> SwingUtilities.invokeLater { statusLabel.text = msg } },
        )
        eepStudioPanel = panel
        val dlg = JDialog(frame, PcStrings.desktop("EEP Studio"), false).apply {
            defaultCloseOperation = javax.swing.WindowConstants.HIDE_ON_CLOSE
            contentPane.add(panel, BorderLayout.CENTER)
            PcTheme.applyTo(this)
            pack()
            setLocationRelativeTo(frame)
        }
        eepStudioDialog = dlg
        dlg.isVisible = true
    }

    private fun openRlvaStatusDialog() {
        val existing = rlvaStatusDialog
        if (existing != null && existing.isDisplayable) {
            existing.refresh()
            existing.isVisible = true
            existing.toFront()
            return
        }
        val dlg = PcRlvaStatusDialog(
            owner = frame,
            adapter = rlvaAdapter,
            onEmergencyClear = { emergencyClearRlva() },
            onDisableRlva = { disableRlvaFromUi() },
        )
        rlvaStatusDialog = dlg
        dlg.isVisible = true
    }

    private fun emergencyClearRlva() {
        rlvaAdapter.clearAll()
        refreshRlvaUiGates()
        statusLabel.text = "RLVa emergency clear: all active restrictions cleared."
    }

    private fun disableRlvaFromUi() {
        AppConfig.load().withRlvaEnabled(false).save()
        rlvaAdapter.setEnabled(false)
        rlvaEnabledBox.isSelected = false
        refreshRlvaUiGates()
        statusLabel.text = "RLVa disabled and all active restrictions cleared."
    }

    private fun refreshRlvaUiGates() {
        val enabled = rlvaAdapter.enabled
        val count = rlvaAdapter.activeCount()
        rlvaEnabledBox.isSelected = enabled
        rlvaStatusLabel.text = if (enabled) {
            PcStrings.desktop("RLVa is ON ($count active restrictions).")
        } else {
            PcStrings.desktop("RLVa is OFF.")
        }
        inventoryLockHost?.setLocked(!rlvaAdapter.canOpenInventory())
        mapLockHost?.setLocked(!rlvaAdapter.canOpenWorldMap())
        worldMapLockHost?.setLocked(!rlvaAdapter.canOpenWorldMap())
        view3d?.syncRlvaState()
        updateHeader()
        updateOfferDetail()
        nearbyList.repaint()
        rlvaStatusDialog?.refresh()
        pcQuickPrefsPanel?.refresh()
        photoToolsPanel?.refresh()
        myEnvironmentsPanel?.refresh()
        eepStudioPanel?.refresh()
    }

    private fun updateHeader() {
        val regionName = session.region.value?.name
        val visibleRegion = if (regionName.isNullOrBlank()) {
            "region …"
        } else {
            PcRlvaUiGates.displayLocationTitle(regionName, rlvaAdapter.canShowLocation())
        }
        headerLabel.text = buildString {
            append(loginResult.fullName)
            append("  —  ")
            append(visibleRegion)
            session.balance.value?.let { append("  —  L\$").append(it) }
        }
    }

    /**
     * Mirror cycle 343 (PresenceAndLogsUi): the header presence
     * button shows the live status (Android's PresenceStatusChip
     * colours: primary / tertiary / error — the bridge has no theme
     * tokens here, so the dot + label carry it in text).
     */
    private fun updatePresenceButton(status: PcPresenceStatus) {
        presenceButton.text = "● ${status.label}"
        presenceButton.toolTipText = "Presence — ${status.label}. Click for presence & saved accounts"
    }

    private fun connectSession() {
        sessionScope.launch {
            try {
                session.connect(loginResult)
                // Request ObjectMedia & ObjectMediaNavigate caps directly from the seed capability
                // so live MOAP tracking works even before linkpoint-base adds them to Caps.WANTED.
                val seedCap = loginResult.seedCapability
                if (seedCap.isNotBlank()) {
                    extraObjectMediaCaps = runCatching {
                        app.linkpoint.core.net.Caps.fetch(http, seedCap, ObjectMedia.WANTED_CAP_NAMES)
                    }.getOrDefault(emptyMap())
                }
                // U-56: connect() clears the first-run flag (D56.3) —
                // persist the transition so the next start is no longer
                // a first run.
                val postConnectAccount = AppConfig.load()
                ViewerModeStore.save(session, gridKey, postConnectAccount.username)
                SwingUtilities.invokeLater {
                    modeFirstRunLabel.text = formatFirstRunLine(session.viewerMode.value.firstRun)
                    modeFirstLoginLabel.text = formatFirstLoginLine(session.loginFirstLogin.value)
                }
                // U-51: permanent Asset Blacklist loads AFTER login.
                AssetBlacklistStore.loadInto(session, gridKey, postConnectAccount.username)
                SwingUtilities.invokeLater { assetBlacklistPanel?.refresh() }
                // U-52: per-account AO set loads AFTER login.
                AnimationOverrideStore.loadInto(session, gridKey, postConnectAccount.username)
                SwingUtilities.invokeLater { animationOverridePanel?.refresh() }
                // Mirror cycle 339: client-side AO profile loads AFTER login.
                pcAoHost?.onLogin()
                SwingUtilities.invokeLater { pcAoPanel?.refresh() }
                // Mirror cycle 344: Quick-Prefs refreshes after login.
                SwingUtilities.invokeLater { pcQuickPrefsPanel?.refresh() }
                // Mirror cycle 343: presence messages load AFTER login.
                pcPresenceHost?.onLogin()
                // U-53: per-account photo settings load AFTER login.
                PhotoSettingsStore.loadInto(session, gridKey, postConnectAccount.username)
                SwingUtilities.invokeLater { photoToolsPanel?.refresh(); poserPanel?.refresh() }
                // U-54: cross-device chat history loads AFTER login.
                ChatHistoryConsentStore.applyTo(session, gridKey, postConnectAccount.username)
                ChatHistoryArchiveStore.loadStateInto(session, gridKey, postConnectAccount.username)
                ChatHistoryArchiveStore.loadInto(session, gridKey, postConnectAccount.username)
                SwingUtilities.invokeLater {
                    transcriptConsentCheck.isSelected = session.chatHistoryStore.transcriptConsent
                }
                macroConsolePanel?.runAutomationFile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("session.connect failed", e)
                val plain = plainConnectionError(e)
                val bannerState = connectionRecovery.onConnectFailure(plain)
                SwingUtilities.invokeLater {
                    statusLabel.announceError(plain, assertive = true)
                    connectionBanner.applyState(bannerState)
                    applySessionControlsEnabled(false)
                }
            }
        }
    }

    private fun reconnectSession() {
        if (!connectionRecovery.tryBeginReconnect(session.state.value)) return
        connectionBanner.applyState(connectionRecovery.state)
        statusLabel.text = "Reconnecting to the region…"
        connectSession()
    }

    private fun applySessionControlsEnabled(connected: Boolean) {
        sayField.isEnabled = connected
        sayButton.isEnabled = connected
        chatRangeCombo.isEnabled = connected
        imField.isEnabled = connected
        imSendButton.isEnabled = connected
        groupChatField.isEnabled = connected
        groupChatSendButton.isEnabled = connected
        val tip = if (connected) null else "Connect to a region to send messages."
        sayButton.toolTipText = tip
        imSendButton.toolTipText = tip
        groupChatSendButton.toolTipText = tip
        for ((field, send) in tornOffSendControls.values) {
            field.isEnabled = connected
            send.isEnabled = connected
            send.toolTipText = tip
        }
        macroConsolePanel?.setConnected(connected)
        teleportPanel?.setConnected(connected)
    }

    private fun selectedChatRange(): LocalChatRange =
        LocalChatRange.entries.getOrElse(chatRangeCombo.selectedIndex) { LocalChatRange.SAY }

    private fun attachChatLinks(pane: JTextPane, parent: java.awt.Component?) {
        ChatLinkController.attach(
            pane = pane,
            parentComponent = parent,
            onTeleport = { link ->
                val dest = link.destination
                statusLabel.text = "Teleporting to ${dest.toDisplayLabel()}…"
                sessionScope.launch {
                    runCatching {
                        session.teleport(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
                    }.onSuccess {
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Teleporting to ${dest.toDisplayLabel()}."
                        }
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Teleport failed: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                }
            },
            onSetWaypoint = { link ->
                val minimap = minimapPanel
                if (minimap == null) {
                    statusLabel.text = "Minimap is not available."
                } else {
                    minimap.setWaypointFromSlurl(ChatLinkController.toMinimapSlurl(link.destination))
                }
            },
            onCopySlurl = { link ->
                runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(link.rawUrl), null)
                    statusLabel.text = "Copied SLurl: ${link.rawUrl}"
                }.onFailure {
                    statusLabel.text = "Could not copy SLurl to clipboard."
                }
            },
            onExtraContextMenu = { menu, event ->
                val translateItem = JMenuItem(PcStrings.desktop("Translate message"))
                translateItem.addActionListener {
                    val sample = extractLineOrSelection(pane, event.point)
                    if (sample.isBlank()) {
                        statusLabel.text = PcStrings.desktop("No message text selected to translate.")
                    } else {
                        translateChatSnippetOnDemand(sample, parent)
                    }
                }
                val findItem = JMenuItem(PcStrings.desktop("Find in chat (Ctrl+F)"))
                findItem.addActionListener {
                    findBarForPane(pane)?.openAndFocus()
                }
                menu.add(translateItem)
                menu.add(findItem)
            },
        )
    }

    private fun createAutoReplaceBinder(field: JTextField, isLocalChat: Boolean): PcAutoReplaceComposerBinder =
        PcAutoReplaceComposerBinder(
            field = field,
            isLocalChat = isLocalChat,
            enabledProvider = { autoReplaceEnabled },
            listsProvider = { autoReplaceLists },
            macroPrefixProvider = { session.macroSettings.value.commandPrefix },
            commandLineEnabledProvider = { cmdLineBox.isSelected },
            isViewerCommandInput = { raw ->
                val trimmed = raw.trim()
                trimmed.startsWith("/") && !trimmed.startsWith("/me ", ignoreCase = true)
            },
            onStatus = { msg -> statusLabel.text = msg },
        )

    private fun currentAccountKey(): PcOfflineAccountKey {
        val cfg = AppConfig.load()
        return PcOfflineAccountKey(
            gridKey = gridKey,
            gridLabel = gridKey,
            accountName = cfg.username.ifBlank { loginResult.fullName },
        )
    }

    private fun currentAccountOutboxScope(): String {
        val key = currentAccountKey()
        return PcOfflineOutboxStore.canonicalScope(key.gridKey, key.accountName)
    }

    private fun openPostDisconnectOutboxDialog(owner: java.awt.Window = frame) {
        val key = currentAccountKey()
        val cachedOutfits: List<PcOfflineOutfit> = runCatching {
            PcOfflineOutfitStore().load(key.gridKey, key.accountName)
        }.getOrDefault(emptyList())
        PcPostDisconnectOutboxDialog.show(
            owner = owner,
            account = key,
            outfits = cachedOutfits,
            onStatus = { msg -> statusLabel.text = msg },
        )
    }

    private fun openReconnectOutboxReviewDialog() {
        val key = currentAccountKey()
        PcReconnectOutboxReviewDialog.show(
            owner = frame,
            account = key,
            onSyncApproved = { scope, approvedIds, onDone -> syncOfflineOutbox(scope, approvedIds, onDone) },
            onStatus = { msg -> statusLabel.text = msg },
        )
    }

    private fun syncOfflineOutbox(
        accountScope: String,
        approvedIds: Set<String>,
        onDone: (PcOfflineOutboxSyncReport) -> Unit,
    ) {
        val activeScope = currentAccountOutboxScope()
        val gateway = object : PcOfflineOutboxSyncGateway {
            override fun isConnected(): Boolean = session.state.value == ConnectionState.CONNECTED

            override fun currentAccountScope(): String = activeScope

            override suspend fun sendInstantMessage(peerId: Uuid, messageBody: String, peerDisplayName: String) {
                check(session.state.value == ConnectionState.CONNECTED) { "Not connected." }
                session.sendInstantMessage(peerId, messageBody)
            }

            override suspend fun createNotecard(title: String, description: String, bodyText: String): Result<Uuid> {
                val invAdapter = inventoryActionsAdapterRef
                    ?: return Result.failure(IllegalStateException("Inventory adapter not initialized."))
                val inv = session.inventory.value
                val folderId = inv.folders.values.firstOrNull {
                    it.name.equals("Notecards", ignoreCase = true)
                }?.id ?: inv.rootId
                    ?: return Result.failure(IllegalStateException("Inventory root folder not loaded yet."))
                return invAdapter.createNotecard(
                    folderId = folderId,
                    name = title,
                    body = bodyText,
                )
            }

            override suspend fun wearOutfitFolder(folderId: Uuid, replace: Boolean): Result<String> {
                val outfits = outfitsSessionAdapterRef
                    ?: return Result.failure(IllegalStateException("Outfits adapter not initialized."))
                return outfits.wearOutfit(folderId = folderId, replace = replace)
            }
        }
        val coordinator = PcOfflineOutboxSyncCoordinator(PcOfflineOutboxStore.shared, gateway)
        sessionScope.launch {
            val report = coordinator.syncApproved(
                accountScope = accountScope,
                approvedIds = approvedIds,
            )
            SwingUtilities.invokeLater {
                onDone(report)
            }
        }
    }

    private fun handleAlertQuickReply(target: PcAlertTarget, rawText: String): Boolean {
        if (session.state.value != ConnectionState.CONNECTED) {
            statusLabel.text = PcStrings.desktop("Not connected to the region.")
            return false
        }
        val text = PcChatAutoReplaceEngine.expandFinalWordOnSend(
            text = rawText,
            lists = if (autoReplaceEnabled) autoReplaceLists else emptyList(),
            isLocalChat = false,
            commandLineEnabled = false,
        ).trim()
        if (text.isEmpty()) return false
        return when (target) {
            is PcAlertTarget.Im -> runCatching {
                session.sendInstantMessage(target.partnerId, text)
                statusLabel.text = PcStrings.desktop("Quick reply sent.")
                true
            }.getOrElse { e ->
                AppLog.error("Quick reply IM failed", e)
                statusLabel.text = PcStrings.desktop("Could not send quick reply.")
                false
            }
            is PcAlertTarget.Group -> runCatching {
                if (target.groupId !in openGroups) {
                    session.openGroupChat(target.groupId)
                    openGroups += target.groupId
                }
                session.sendGroupChat(target.groupId, text)
                statusLabel.text = PcStrings.desktop("Quick reply sent to group.")
                true
            }.getOrElse { e ->
                AppLog.error("Quick reply group chat failed", e)
                statusLabel.text = PcStrings.desktop("Could not send group quick reply.")
                false
            }
            else -> false
        }
    }

    private fun findBarForPane(pane: JTextPane): PcTranscriptFindBar? = when (pane) {
        localChatPane -> localFindBar
        imTranscript -> imFindBar
        groupTranscript -> groupFindBar
        else -> tornOffPanes.entries.firstOrNull { it.value === pane }?.key?.let { tornOffFindBars[it] }
    }

    private fun extractLineOrSelection(pane: JTextPane, point: java.awt.Point): String {
        val selected = pane.selectedText?.trim()
        if (!selected.isNullOrEmpty()) return selected
        val doc = pane.document
        val full = runCatching { doc.getText(0, doc.length) }.getOrDefault("")
        if (full.isEmpty()) return ""
        val offset = runCatching { pane.viewToModel2D(point) }.getOrDefault(-1).coerceIn(0, full.length)
        val lineStart = full.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = full.indexOf('\n', offset).let { if (it < 0) full.length else it }
        val rawLine = full.substring(lineStart, lineEnd).trim()
        val colonIdx = rawLine.indexOf(": ")
        return if (colonIdx >= 0 && colonIdx + 2 < rawLine.length) rawLine.substring(colonIdx + 2).trim() else rawLine
    }

    private fun translateChatSnippetOnDemand(snippet: String, parent: java.awt.Component?) {
        val cfg = AppConfig.load()
        if (!cfg.translationEnabled || cfg.translationEndpointUrl.isBlank()) {
            statusLabel.text = PcStrings.desktop("Configure an HTTPS translation endpoint in Preferences → Chat & Privacy first.")
            return
        }
        statusLabel.text = PcStrings.desktop("Translating message…")
        sessionScope.launch {
            val res = chatTranslationEngine.translate(
                text = snippet,
                targetLanguage = cfg.translationTargetLanguage,
            )
            SwingUtilities.invokeLater {
                when (res) {
                    is PcTranslationResult.Translated -> {
                        val header = "[${res.sourceLanguage} → ${res.targetLanguage}]"
                        statusLabel.text = "$header ${res.translatedText.take(120)}"
                        JOptionPane.showMessageDialog(
                            parent ?: frame,
                            "$header\n${res.translatedText}",
                            PcStrings.desktop("Translated Message"),
                            JOptionPane.INFORMATION_MESSAGE,
                        )
                    }
                    is PcTranslationResult.Skipped -> {
                        statusLabel.text = PcStrings.desktopFmt("Translation skipped ({0}).", res.reason.name.lowercase())
                    }
                    is PcTranslationResult.Error -> {
                        statusLabel.text = PcStrings.desktopFmt("Translation failed: {0}", res.message)
                    }
                }
            }
        }
    }

    private fun maybeAutoTranslateLocalEntry(entry: ChatEntry) {
        val cfg = AppConfig.load()
        if (!cfg.translationEnabled || !cfg.translationAutoLocal || cfg.translationEndpointUrl.isBlank()) return
        val body = entry.text.trim()
        if (body.isEmpty()) return
        sessionScope.launch {
            val res = chatTranslationEngine.translate(
                text = body,
                targetLanguage = cfg.translationTargetLanguage,
            )
            if (res is PcTranslationResult.Translated) {
                SwingUtilities.invokeLater {
                    appendLocalLine(
                        "  [${res.sourceLanguage}→${res.targetLanguage}] ${entry.fromName}: ${res.translatedText}",
                        systemAttrs(),
                    )
                    localFindBar?.refreshIfVisible()
                }
            }
        }
    }

    private fun say(rangeOverride: LocalChatRange? = null) {
        if (!sayButton.isEnabled) return
        if (session.state.value != ConnectionState.CONNECTED) {
            statusLabel.text = "Not connected to the region."
            return
        }
        val text = sayAutoReplaceBinder?.expandBeforeSend(sayField.text) ?: sayField.text
        val effectiveRange = rangeOverride ?: selectedChatRange()
        val dispatch = LocalChatComposer.parse(
            rawText = text,
            range = effectiveRange,
            macroPrefix = session.macroSettings.value.commandPrefix,
        )
        when (dispatch) {
            LocalChatDispatch.Ignore -> return
            is LocalChatDispatch.Macro -> {
                // U-59: a chat-bar line starting with the configured prefix
                // (default /lua) is a macro line, not chat — it runs through the
                // core's macro engine as CHAT_LINE and its result is shown in
                // the local chat pane and on the Automation tab. It never goes
                // on the wire as chat.
                sayField.text = ""
                // Mirror cycle 347, W9 (Android WorldChatBar
                // onMessageSent): the line is sent — hand keyboard focus
                // back to the 3D viewport (see onChatMessageSent).
                onChatMessageSent()
                sessionScope.launch {
                    val result = try {
                        session.runMacroCommand(dispatch.rawText, MacroSource.CHAT_LINE)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    SwingUtilities.invokeLater {
                        if (result == null) {
                            statusLabel.text = "Could not run macro: not connected"
                            return@invokeLater
                        }
                        appendLocalLine(formatMacroResult(result), systemAttrs())
                        macroConsolePanel?.appendResult(result)
                        statusLabel.text = "Macro ${result.outcome.name.lowercase()} — ${result.stepsUsed} step(s)."
                    }
                }
            }
            is LocalChatDispatch.PlainSay -> {
                // U-65: plain channel-0 Say goes through the core's CmdLine
                // interceptor (sendChatLine) — a command word is consumed and
                // its report goes out as a local system line (D65.13), anything
                // else is sent as chat on channel 0 (D65.15).
                sayField.text = ""
                onChatMessageSent()
                sessionScope.launch {
                    runCatching { session.sendChatLine(dispatch.text) }.onFailure { e ->
                        if (e is CancellationException) throw e
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Could not send: ${e.message ?: "not connected"}"
                        }
                    }
                }
            }
            is LocalChatDispatch.DirectChat -> {
                // Non-zero channels (/N) and Whisper/Shout ranges bypass CmdLine
                // and route through the core's channel-and-range sendChat verb.
                sayField.text = ""
                onChatMessageSent()
                sessionScope.launch {
                    runCatching {
                        session.sendChat(dispatch.text, dispatch.range.chatType, dispatch.channel)
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Could not send: ${e.message ?: "not connected"}"
                        }
                    }
                }
            }
        }
    }

    /**
     * Mirror cycle 347, W9 — Android WorldChatBar's `onMessageSent`:
     * on send, the chat bar clears its focus FIRST and then calls
     * `requestViewportFocus` (cycle-346 W3 helper) — in that order
     * ([PcChatBarFocus.MESSAGE_SENT_FOCUS_STEPS]). Clearing the
     * composer's focus moves the next WASD press to the viewport
     * instead of typing into the cleared composer; the viewport
     * request then takes focus for the world view. Bridge panels are
     * tabs, not modals, so there is no overlay-close call site here
     * — that one still belongs to the WinUI 3 shell.
     */
    private fun onChatMessageSent() {
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().clearGlobalFocusOwner()
        view3d?.requestViewportFocus()
    }

    private fun sendIm() {
        if (session.state.value != ConnectionState.CONNECTED) {
            statusLabel.text = "Not connected to the region."
            return
        }
        val partner = selectedPartner
        val text = imAutoReplaceBinder?.expandBeforeSend(imField.text) ?: imField.text
        if (partner == null) {
            statusLabel.text = "Pick or open a conversation first."
            return
        }
        if (text.isBlank()) return
        try {
            session.sendInstantMessage(partner, text)
            if (typingSignalled) {
                typingSignalled = false
                runCatching { session.sendTyping(partner, false) }
            }
            imField.text = ""
        } catch (e: Exception) {
            AppLog.error("sendInstantMessage failed", e)
            statusLabel.text = "Could not send IM: not connected."
        }
    }

    private fun sendGroupChat() {
        if (session.state.value != ConnectionState.CONNECTED) {
            statusLabel.text = "Not connected to the region."
            return
        }
        val group = selectedGroup
        val text = groupAutoReplaceBinder?.expandBeforeSend(groupChatField.text) ?: groupChatField.text
        if (group == null) {
            statusLabel.text = "Pick a group first."
            return
        }
        if (text.isBlank()) return
        if (group !in openGroups) {
            statusLabel.text = "Open the group chat first."
            return
        }
        try {
            session.sendGroupChat(group, text)
            groupChatField.text = ""
        } catch (e: Exception) {
            AppLog.error("sendGroupChat failed", e)
            statusLabel.text = "Could not send group chat: not connected."
        }
    }

    private fun answerSelectedNoticeAttachment(accept: Boolean) {
        val notice = selectedNoticeId?.let { session.groupStore.notices.value[it] }
        if (notice == null || notice.attachment == null) {
            statusLabel.text = "Pick a notice with an attachment first."
            return
        }
        runSessionAction("Notice attachment ${if (accept) "accepted" else "declined"}") {
            session.respondToGroupNoticeAttachment(notice, accept)
            // Recorded only when the send did not throw (B5: the base's
            // GroupNotice carries no attachment state, so the shell
            // tracks this session's answers itself).
            noticeAnswers[notice.id] = accept
            renderNoticeDetail()
        }
    }

    /**
     * Group notices (U-14, C2): rebuild the Notices view for the selected
     * group. The list is asked once per group per session on first
     * selection; Refresh re-asks. The toggle syncs from the membership
     * feed and stays disabled until the feed has carried listInProfile —
     * the shell must not invent that value (it is sent back with the
     * toggle).
     */
    private fun renderNotices() {
        val group = selectedGroup
        if (group != null && group !in noticesRequested) {
            noticesRequested += group
            runCatching { session.requestGroupNotices(group) }
        }
        val info = session.groups.value.firstOrNull { it.id == group }
        noticesOnBox.isSelected = info?.acceptNotices == true
        noticesOnBox.isEnabled = group != null && info?.listInProfile != null
        noticesOnBox.toolTipText =
            if (group != null && info?.listInProfile == null) "The grid hasn't reported this group's profile listing yet." else null
        rebuildNoticesList()
        renderNoticeDetail()
        // Mirror cycle 82 (PR #5): notice counts feed the conversation rows.
        rebuildGroupRows()
    }

    /**
     * Mirror cycle 82 (PR #5): rebuild the conversation rows behind the
     * groups list's preview / Live / notice-count rendering, from the
     * current flows. Called on every flow tick that can change a row.
     */
    private fun rebuildGroupRows() {
        groupRowsById = mergeGroupConversations(
            session.groups.value,
            session.chat.value,
            openGroups,
            session.groupStore.notices.value,
            session.groupStore.invites.value,
            alertCoordinator.groupUnreadCounts(),
        ).associateBy { it.groupId }
        groupsList.repaint()
        refreshAlertBadges()
    }

    /** Mirror cycle 82 (PR #5): the pending chat-invitation strip. */
    private fun updateInvitesStrip() {
        val invite = session.groupStore.invites.value.firstOrNull()
        inviteLabel.text = invite?.let { groupInviteLine(it) } ?: "No chat invitations."
        inviteAcceptButton.isEnabled = invite != null
        inviteDismissButton.isEnabled = invite != null
    }

    private fun rebuildGroupsList() {
        val selectedId = groupsList.selectedValue?.id ?: selectedGroup
        val sortMode = groupSortCombo.selectedItem as? PcGroupListSortMode ?: PcGroupListSortMode.NAME_ASC
        val sorted = PcSocialSortFilter.filterAndSortGroups(
            groups = session.groups.value,
            query = groupSearchField.text,
            sortMode = sortMode,
            unreadCounts = groupUnreadTracker.snapshotTotals(),
        )
        groupsModel.clear()
        sorted.forEach { groupsModel.addElement(it) }
        if (selectedId != null) {
            val idx = (0 until groupsModel.size()).firstOrNull { groupsModel.getElementAt(it).id == selectedId }
            if (idx != null) groupsList.selectedIndex = idx
        }
    }

    private fun refreshGroupRosterSidebar() {
        if (!::groupRosterSidebar.isInitialized) return
        val g = selectedGroup
        val roster = if (g != null) session.groupStore.sessionRosters.value[g].orEmpty().values else emptyList()
        groupRosterSidebar.setParticipants(roster)
    }

    private fun openComposeGroupNoticeDialog(groupId: Uuid) {
        val subjectField = PcAccessibleControls.accessibleTextField("Subject", columns = 32)
        val bodyArea = JTextArea(6, 40).apply {
            lineWrap = true
            wrapStyleWord = true
        }
        data class AttachmentChoice(val itemId: Uuid?, val label: String) {
            override fun toString(): String = label
        }
        val attachmentCombo = JComboBox<AttachmentChoice>()
        attachmentCombo.addItem(AttachmentChoice(null, PcStrings.desktop("(None — text only)")))
        session.inventory.value.items.values
            .flatten()
            .sortedBy { it.name.lowercase() }
            .take(500)
            .forEach { item ->
                attachmentCombo.addItem(AttachmentChoice(item.id, "${item.name} [${item.assetType}]"))
            }

        val go = JOptionPane.showConfirmDialog(
            frame,
            arrayOf<Any>(
                PcAccessibleControls.accessibleLabel(PcStrings.desktop("Subject:"), subjectField),
                subjectField,
                JLabel(PcStrings.desktop("Body:")),
                JScrollPane(bodyArea),
                PcAccessibleControls.accessibleLabel(PcStrings.desktop("Inventory attachment (optional):"), attachmentCombo),
                attachmentCombo,
            ),
            PcStrings.desktop("New group notice"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (go != JOptionPane.OK_OPTION) return
        val subject = subjectField.text.trim()
        val body = bodyArea.text.trim()
        if (subject.isEmpty()) {
            statusLabel.text = PcStrings.desktop("A notice needs a subject.")
            return
        }
        val chosenItemId = (attachmentCombo.selectedItem as? AttachmentChoice)?.itemId
        runSessionAction(if (chosenItemId != null) "Notice with attachment sent" else "Notice sent") {
            session.sendGroupNotice(groupId, subject, body, chosenItemId)
            session.requestGroupNotices(groupId)
        }
    }

    private fun buildGroupInspectorSnapshot(groupId: Uuid): GroupInspectorSnapshot? {
        val group = session.groups.value.firstOrNull { it.id == groupId } ?: return null
        val store = session.groupStore
        return GroupInspectorSnapshot(
            group = group,
            profile = store.profiles.value[groupId],
            roles = store.roles.value[groupId].orEmpty(),
            members = store.members.value[groupId].orEmpty(),
            roleMembers = store.roleMembers.value[groupId].orEmpty(),
            noticeEntries = store.noticeLists.value[groupId].orEmpty(),
            noticesById = store.notices.value,
            banList = store.banLists.value[groupId],
            parcels = store.parcels.value[groupId],
            accounting = store.accounting.value[groupId],
            resolveName = { id ->
                session.friends.value.firstOrNull { it.id == id }?.name
                    ?: session.nearby.value.firstOrNull { it.id == id }?.name
                    ?: id.toString()
            },
        )
    }

    private fun refreshAllOpenGroupInspectors() {
        val it = openGroupInspectors.entries.iterator()
        while (it.hasNext()) {
            val (gid, dlg) = it.next()
            if (!dlg.isDisplayable) {
                it.remove()
                continue
            }
            buildGroupInspectorSnapshot(gid)?.let { dlg.updateSnapshot(it) }
        }
    }

    private fun openGroupInspector(groupId: Uuid) {
        val existing = openGroupInspectors[groupId]
        if (existing != null && existing.isDisplayable) {
            existing.toFront()
            return
        }
        val snap = buildGroupInspectorSnapshot(groupId) ?: return
        val host = object : GroupInspectorHost {
            override fun onRefreshAll(groupId: Uuid) {
                runSessionAction("Refreshing group data") {
                    session.requestGroupProfile(groupId)
                    session.requestGroupRoles(groupId)
                    session.requestGroupRoleMembers(groupId)
                    session.requestGroupNotices(groupId)
                    session.requestGroupParcels(groupId)
                }
                sessionScope.launch {
                    runCatching { session.requestGroupMembers(groupId) }
                    runCatching { session.fetchGroupBanList(groupId) }
                }
            }
            override fun onSaveGroupInfo(
                groupId: Uuid,
                charter: String,
                showInList: Boolean,
                insigniaId: Uuid,
                membershipFee: Int,
                openEnrollment: Boolean,
                allowPublish: Boolean,
                maturePublish: Boolean,
            ) {
                runSessionAction("Group info updated") {
                    session.updateGroupInfo(
                        groupId, charter, showInList, insigniaId,
                        membershipFee, openEnrollment, allowPublish, maturePublish,
                    )
                    session.requestGroupProfile(groupId)
                }
            }
            override fun onActivateGroup(groupId: Uuid) {
                runSessionAction("Group activated") { session.activateGroup(groupId) }
            }
            override fun onLeaveGroup(groupId: Uuid) {
                runSessionAction("Left group") { session.leaveGroup(groupId) }
            }
            override fun onComposeNotice(groupId: Uuid) {
                openComposeGroupNoticeDialog(groupId)
            }
            override fun onRequestNoticeDetail(groupId: Uuid, noticeId: Uuid) {
                runSessionAction("Requesting notice body") { session.requestGroupNotice(noticeId) }
            }
            override fun onInviteMember(groupId: Uuid, targetAgentId: Uuid, roleId: Uuid) {
                runSessionAction("Group invitation sent") { session.inviteToGroup(groupId, targetAgentId, roleId) }
            }
            override fun onApplyMemberRoleChanges(
                groupId: Uuid,
                memberId: Uuid,
                addedRoleIds: List<Uuid>,
                removedRoleIds: List<Uuid>,
            ) {
                val changes = addedRoleIds.map { GroupRoleChange(it, memberId, add = true) } +
                    removedRoleIds.map { GroupRoleChange(it, memberId, add = false) }
                runSessionAction("Member roles updated") {
                    session.applyGroupRoleChanges(groupId, changes)
                    session.requestGroupRoleMembers(groupId)
                }
            }
            override fun onEjectMember(groupId: Uuid, memberId: Uuid) {
                runSessionAction("Member ejected") {
                    session.ejectGroupMembers(groupId, listOf(memberId))
                }
                sessionScope.launch { runCatching { session.requestGroupMembers(groupId) } }
            }
            override fun onSaveRole(groupId: Uuid, action: GroupRoleUpdateAction) {
                runSessionAction("Role saved") {
                    session.updateGroupRole(groupId, action)
                    session.requestGroupRoles(groupId)
                }
            }
            override fun onDeleteRole(groupId: Uuid, roleId: Uuid) {
                runSessionAction("Role deleted") {
                    session.updateGroupRole(
                        groupId,
                        GroupRoleUpdateAction(
                            roleId = roleId,
                            name = "",
                            description = "",
                            title = "",
                            powers = 0L,
                            updateType = GroupRoleUpdateType.DELETE,
                        ),
                    )
                    session.requestGroupRoles(groupId)
                }
            }
            override fun onRefreshBanList(groupId: Uuid) {
                sessionScope.launch { session.fetchGroupBanList(groupId) }
            }
            override fun onBanResidents(groupId: Uuid, agentIds: List<Uuid>) {
                sessionScope.launch { session.banGroupMembers(groupId, agentIds) }
            }
            override fun onUnbanResidents(groupId: Uuid, agentIds: List<Uuid>) {
                sessionScope.launch { session.unbanGroupMembers(groupId, agentIds) }
            }
            override fun onRefreshParcels(groupId: Uuid) {
                runSessionAction("Refreshing group parcels") { session.requestGroupParcels(groupId) }
            }
            override fun onTeleportToParcel(parcel: GroupParcelInfo) {
                if (parcel.simName.isNotBlank()) {
                    statusLabel.text = "Teleporting to ${parcel.name} (${parcel.simName})..."
                    sessionScope.launch {
                        runCatching { session.teleport(parcel.simName, parcel.localX, parcel.localY, parcel.localZ) }
                    }
                }
            }
            override fun onSetContribution(groupId: Uuid, amountSqm: Int) {
                runSessionAction("Tier contribution updated") { session.setGroupContribution(groupId, amountSqm) }
            }
            override fun onRefreshAccounting(groupId: Uuid, intervalDays: Int, currentInterval: Int) {
                runSessionAction("Refreshing L$ accounting") {
                    session.requestGroupAccountSummary(groupId, intervalDays, currentInterval)
                    session.requestGroupAccountDetails(groupId, intervalDays, currentInterval)
                    session.requestGroupAccountTransactions(groupId, intervalDays, currentInterval)
                }
            }
            override fun onReportAbuse(target: PcAbuseReportTarget) {
                openReportAbuseDialog(target)
            }
        }
        val dlg = GroupInspectorDialog(frame, snap, host)
        openGroupInspectors[groupId] = dlg
        dlg.isVisible = true
        host.onRefreshAll(groupId)
    }

    private fun openReportAbuseDialog(target: PcAbuseReportTarget) {
        val reg = session.region.value
        val pos = selfRegionPosition()?.let { Vec3(it.first, it.second, it.third) }
        val enriched = target.copy(
            regionName = target.regionName ?: reg?.name,
            position = target.position ?: pos,
        )
        val dlg = ReportAbuseDialog(
            owner = frame,
            target = enriched,
            screenshotCapAvailable = session.hasAbuseReportScreenshotCapability(),
            captureScreenshotJ2k = null,
            onSubmit = { req, onComplete ->
                sessionScope.launch {
                    val res = runCatching { session.submitAbuseReport(req) }
                    SwingUtilities.invokeLater { onComplete(res) }
                }
            },
        )
        dlg.isVisible = true
    }

    private fun rebuildNoticesList() {
        val group = selectedGroup
        val rawSummaries = if (group == null) emptyList() else mergedNoticeSummaries(
            group, session.groupStore.noticeLists.value, session.groupStore.notices.value,
        )
        val needle = noticeSearchField.text.trim().lowercase()
        val attachmentsOnly = noticeAttachmentsOnlyBox.isSelected
        val sortMode = noticeSortCombo.selectedItem as? PcGroupNoticeSortMode ?: PcGroupNoticeSortMode.NEWEST_FIRST
        val filtered = rawSummaries.filter { s ->
            if (attachmentsOnly && !s.hasAttachment) return@filter false
            if (needle.isEmpty()) return@filter true
            s.subject.lowercase().contains(needle) || s.fromName.lowercase().contains(needle)
        }
        val sorted = when (sortMode) {
            PcGroupNoticeSortMode.NEWEST_FIRST -> filtered.sortedByDescending { it.timestampSec }
            PcGroupNoticeSortMode.OLDEST_FIRST -> filtered.sortedBy { it.timestampSec }
            PcGroupNoticeSortMode.SUBJECT_ASC -> filtered.sortedBy { it.subject.lowercase() }
            PcGroupNoticeSortMode.SENDER_ASC -> filtered.sortedBy { it.fromName.lowercase() }
        }
        val selectedId = noticesList.selectedValue?.id
        noticesModel.clear()
        sorted.forEach { noticesModel.addElement(it) }
        if (selectedId != null) {
            val idx = (0 until noticesModel.size()).firstOrNull { noticesModel.getElementAt(it).id == selectedId }
            if (idx != null) noticesList.selectedIndex = idx else selectedNoticeId = null
        }
    }

    private fun renderNoticeDetail() {
        val group = selectedGroup
        noticeExportIcsButton.isEnabled = false
        if (group == null) {
            noticeDetailArea.text = "Pick a group to see its notices.\n"
            setNoticeAttachmentButtonsEnabled(false)
            return
        }
        val id = selectedNoticeId
        if (id == null) {
            noticeDetailArea.text = if (noticesModel.size() == 0) {
                "No notices yet — use Refresh notices to ask the grid.\n"
            } else {
                "Pick a notice to read it.\n"
            }
            setNoticeAttachmentButtonsEnabled(false)
            return
        }
        val notice = session.groupStore.notices.value[id]
        if (notice == null) {
            noticeDetailArea.text = "Fetching the full notice…\n"
            if (id !in noticeDetailRequested) {
                noticeDetailRequested += id
                runCatching { session.requestGroupNotice(id) }
            }
            setNoticeAttachmentButtonsEnabled(false)
            return
        }
        // Mirror cycle 82 (PR #5): the answered state (bridge-local, B5)
        // and the .ics export, offered only for event-like notices.
        noticeDetailArea.text = noticeDetailText(notice, noticeAnswers[notice.id])
        noticeDetailArea.caretPosition = 0
        setNoticeAttachmentButtonsEnabled(notice.attachment != null && noticeAnswers[notice.id] == null)
        noticeExportIcsButton.isEnabled = looksLikeEventNotice(notice.subject, notice.body)
    }

    private fun setNoticeAttachmentButtonsEnabled(enabled: Boolean) {
        noticeAcceptAttachmentButton.isEnabled = enabled
        noticeDeclineAttachmentButton.isEnabled = enabled
    }

    private fun appendGroupEntryLine(doc: javax.swing.text.StyledDocument, entry: ChatEntry) {
        ChatLinkController.appendLineWithLinks(
            doc,
            formatImLine(entry, loginResult.fullName),
            when {
                entry.outgoing -> outgoingAttrs()
                MentionDetector.isMentionFor(entry, loginResult.fullName) -> mentionAttrs()
                else -> normalAttrs
            },
        )
    }

    private fun renderGroupTranscript() {
        val doc = groupTranscript.styledDocument
        runCatching {
            val group = selectedGroup
            val emptyMessage: String?
            val entries: List<ChatEntry>
            when {
                group == null -> {
                    groupChatAnnouncer?.stop()
                    groupChatAnnouncer = null
                    groupAnnouncerGroup = null
                    emptyMessage = "Pick a group to see its chat."
                    entries = emptyList()
                }
                group !in openGroups -> {
                    groupChatAnnouncer?.stop()
                    groupChatAnnouncer = null
                    groupAnnouncerGroup = null
                    emptyMessage = "This group's chat is not open — use Open chat to join it."
                    entries = emptyList()
                }
                else -> {
                    // Mirror cycle 82 (PR #5): the self-echo dedup (B11) is
                    // applied at render time — the base does not dedup yet.
                    entries = dedupedGroupChatEntries(session.chat.value, group, session.selfId)
                    if (group != groupAnnouncerGroup) {
                        groupChatAnnouncer?.stop()
                        groupAnnouncerGroup = group
                        groupChatAnnouncer = PcChatAnnouncer(groupLiveRegion, ::mutedTextChatIds)
                    }
                    groupChatAnnouncer?.onChatSnapshot(entries)
                    emptyMessage = if (entries.isEmpty()) "No group messages yet." else null
                }
            }
            when (val update = groupTranscriptState.plan(group, emptyMessage, entries)) {
                TranscriptUpdate.NoOp -> return
                is TranscriptUpdate.Append -> {
                    for (entry in update.entries) {
                        appendGroupEntryLine(doc, entry)
                    }
                    groupTranscript.caretPosition = doc.length
                }
                is TranscriptUpdate.Rewrite -> {
                    doc.remove(0, doc.length)
                    if (update.emptyMessage != null) {
                        doc.insertString(0, update.emptyMessage + "\n", systemAttrs())
                    } else {
                        for (entry in update.entries) {
                            appendGroupEntryLine(doc, entry)
                        }
                        groupTranscript.caretPosition = doc.length
                    }
                }
            }
            groupFindBar?.refreshIfVisible()
        }
    }

    private fun rebuildTransactions(entries: List<app.linkpoint.core.money.TransactionHistoryEntry>) {
        val ledgerHost = pcTransactionLedgerHost
        val allRecords = if (ledgerHost != null) {
            ledgerHost.syncFromSession(entries)
        } else {
            entries.map { e ->
                PcTransactionLedgerStore.fromHistoryEntry(e, session.nameOf(e.counterpartId))
            }
        }
        val dir = (transactionsDirectionCombo.selectedItem as? PcLedgerDirectionFilter) ?: PcLedgerDirectionFilter.ALL
        val status = (transactionsStatusCombo.selectedItem as? PcLedgerStatusFilter) ?: PcLedgerStatusFilter.ALL
        val filtered = PcTransactionLedgerStore.filter(allRecords, transactionsSearchField.text ?: "", dir, status)
        transactionsFilteredRecords = filtered
        transactionsModel.clear()
        if (filtered.isEmpty()) {
            transactionsModel.addElement(
                if (allRecords.isEmpty()) "(No recorded transactions yet.)"
                else "(No transactions match the current filter.)",
            )
        } else {
            filtered.forEach { transactionsModel.addElement(PcTransactionLedgerStore.formatDisplayLine(it)) }
        }
        val sessionTotals = session.transactionHistory.totals()
        val storedTotals = PcTransactionLedgerStore.totals(allRecords)
        val filteredTotals = PcTransactionLedgerStore.totals(filtered)
        transactionsTotalsLabel.text =
            "This session: earned L\$${sessionTotals.earned}, spent L\$${sessionTotals.spent} (${sessionTotals.count} settled)  |  " +
                "Local archive: earned L\$${storedTotals.earned}, spent L\$${storedTotals.spent} (${storedTotals.count} settled, ${allRecords.size} total)  |  " +
                "Showing ${filtered.size} (earned L\$${filteredTotals.earned}, spent L\$${filteredTotals.spent})."
        transactionsGuardrailSummaryRow?.refresh()
        preferencesGuardrailSummaryRow?.refresh()
    }

    private fun rebuildMute(entries: List<app.linkpoint.core.mute.MuteEntry>) {
        val selected = muteList.selectedValue
        muteModel.clear()
        entries.forEach { muteModel.addElement(it) }
        if (selected != null) {
            val idx = (0 until muteModel.size()).firstOrNull {
                val e = muteModel.getElementAt(it)
                e.id == selected.id && e.name == selected.name
            }
            if (idx != null) muteList.selectedIndex = idx
        }
    }
}
