package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.macro.MacroCallback
import app.linkpoint.core.macro.MacroCallbackKind
import app.linkpoint.core.macro.MacroCommand
import app.linkpoint.core.macro.MacroError
import app.linkpoint.core.macro.MacroOutcome
import app.linkpoint.core.macro.MacroRunResult
import app.linkpoint.core.macro.MacroSettings
import app.linkpoint.core.macro.MacroSource
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import java.io.File
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * U-59 Lua scripting / automation — the bridge app's shell-side piece.
 *
 * The core owns the macro DSL, the engine, the settings shape, and the
 * enforcement gate (core/macro/ in linkpoint-base); this file owns only
 * what a shell must own: the automation-script file on disk, the
 * per-account settings file, the `/lua` console UI, and the plain-words
 * rendering of a run result (Print output + errors with line numbers +
 * on-chat/on-im callback status).
 *
 * WinUI 3 shell position: the native WinUI 3 shell has NO console home
 * yet — its session-window spec lists no Automation tab, and this Swing
 * console is the parity reference, not a second console to duplicate.
 * When the WinUI shell gains its session window, its Automation tab is
 * this panel translated to Windows parameters (keyboard-first, menu-bar
 * entry, resizable multi-window desktop UI); until then the WinUI side
 * is a spec note, not a build. Nothing here is a botting affordance:
 * no variables, conditionals, or loops exist in the DSL, every macro
 * action routes through the same enforcement points as the equivalent
 * manual action, and the LSL channel stays OFF unless the user opts in.
 */

// ---- The automation-script file store (per-account, D59.6) -------------------

/**
 * The shell's per-account macro files, next to the app (the same home
 * AppConfig uses). The settings file carries the core's
 * `# linkpoint-macro-settings v1` format; the script file is the plain
 * macro text the core parses. Both survive disconnect — settings are a
 * per-account preference, not session state.
 */
object MacroStore {
    const val SETTINGS_FILE_NAME = "linkpoint-macro-settings.txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(dir: File = appDir()): File = File(dir, SETTINGS_FILE_NAME)

    /**
     * The automation script's file. The name is reduced to its file
     * name, so a stored name can never escape the app dir (`../` and
     * absolute paths are dropped, not followed).
     */
    fun scriptFile(settings: MacroSettings, dir: File = appDir()): File {
        val name = settings.automationScriptName.ifBlank { MacroSettings.DEFAULT.automationScriptName }
        return File(dir, File(name).name)
    }

    /** Missing or unreadable settings fail safe to the core defaults (LSL channel OFF). */
    fun loadSettings(dir: File = appDir()): MacroSettings {
        val text = runCatching { settingsFile(dir).readText() }.getOrNull() ?: return MacroSettings.DEFAULT
        return MacroSettings.parse(text)
    }

    fun saveSettings(settings: MacroSettings, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(dir), settings.serialize()) }
    }

    /** Null when no automation file exists yet — that is the normal first-run state, not an error. */
    fun loadScript(settings: MacroSettings, dir: File = appDir()): String? {
        val file = scriptFile(settings, dir)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()
    }

    fun saveScript(settings: MacroSettings, text: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(scriptFile(settings, dir), text) }
    }
}

/** True when a chat-bar line is a `/lua` macro line: the configured prefix, then whitespace or end-of-line. */
fun isMacroChatLine(text: String, prefix: String): Boolean {
    val trimmed = text.trim()
    if (prefix.isEmpty() || !trimmed.startsWith(prefix)) return false
    return trimmed.length == prefix.length || trimmed[prefix.length].isWhitespace()
}

/** One command in plain words, for the callback status list. */
fun describeMacroCommand(command: MacroCommand): String = when (command) {
    is MacroCommand.Say -> when (command.chatType) {
        0 -> "whisper \"${command.text}\""
        2 -> "shout \"${command.text}\""
        else -> "say \"${command.text}\""
    }
    is MacroCommand.Im -> "im ${command.toId} \"${command.text}\""
    is MacroCommand.Teleport -> "teleport ${command.region} ${command.x} ${command.y} ${command.z}"
    MacroCommand.Home -> "home"
    MacroCommand.Sit -> "sit"
    MacroCommand.Stand -> "stand"
    is MacroCommand.MoveItem -> "moveitem ${command.itemId} ${command.folderId}" +
        (if (command.newName.isNotEmpty()) " \"${command.newName}\"" else "")
    is MacroCommand.Wait -> "wait ${command.seconds}s"
    is MacroCommand.Print -> "print \"${command.text}\""
    MacroCommand.Stop -> "stop"
}

/** One registered `on chat` / `on im` callback, in plain words. */
fun describeMacroCallback(callback: MacroCallback): String {
    val from = callback.fromId?.let { " from $it" } ?: ""
    val source = " (${callback.source.name.lowercase().replace('_', ' ')})"
    return "on ${callback.kind.name.lowercase()}$from ${describeMacroCommand(callback.command)}$source"
}

/** The callback status block: every registered callback, or the honest empty line. */
fun formatMacroCallbacks(callbacks: List<MacroCallback>): String {
    if (callbacks.isEmpty()) return "No on chat / on im callbacks registered."
    return callbacks.joinToString("\n", prefix = "Registered callbacks (${callbacks.size}):\n") { describeMacroCallback(it) }
}

private fun formatMacroError(error: MacroError, stepsUsed: Int): String = when (error) {
    is MacroError.ParseError -> "Line ${error.line}: ${error.message}"
    is MacroError.UnknownCommand -> "Line ${error.line}: unknown command '${error.command}'"
    MacroError.BudgetExceeded -> "Step budget exceeded — the run stopped after $stepsUsed step(s)."
    is MacroError.Denied -> "Denied: ${error.action} — ${error.reason}"
    is MacroError.ActionFailed -> "Failed: ${error.action} — ${error.cause}"
}

/**
 * A run result in plain words: outcome + steps, then the Print log,
 * then the first error with its line number. Nothing throws here —
 * a result that cannot be read is still a result the user can see.
 */
fun formatMacroResult(result: MacroRunResult): String = buildString {
    append("Macro ${result.outcome.name.lowercase()} — ${result.stepsUsed} step(s).")
    if (result.log.isEmpty() && result.error == null && result.outcome == MacroOutcome.COMPLETED) {
        append("\nDone — nothing printed.")
    }
    for (line in result.log) append("\n").append(line)
    result.error?.let { append("\n").append(formatMacroError(it, result.stepsUsed)) }
}

// ---- The /lua console --------------------------------------------------------

private const val DEFAULT_SCRIPT_TEXT = """# Automation script — runs once after login (LOCAL_FILE source).
# One command per line. Commands: say / whisper / shout / im / teleport / home / sit / stand / moveitem / wait / print / stop
# Callbacks: on chat [from <uuid>] <command>  —  on im [from <uuid>] <command>
# Example (commented out — uncomment to use):
# print "Automation ready."
# on chat say "Hello!"
"""

private const val CONSOLE_HINT = "Automation console — /lua commands run here print their output, with errors and line numbers.\n" +
    "The automation file runs once after login. Chat-bar lines starting with /lua run as macros too.\n"

/**
 * The `/lua` console tab: a script editor, Run / Run-automation-file /
 * Save-as-automation-file, the run output, and the registered-callback
 * status. Runs are suspending core calls on [scope]; results land back
 * on the Swing thread. A run that is still going disables its own
 * buttons — there is no cancel surface in the core, so none is faked
 * here (`stop` inside a script halts that run).
 */
class MacroConsolePanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout()) {
    private val scriptArea = JTextArea(DEFAULT_SCRIPT_TEXT, 10, 60)
    private val outputArea = JTextArea(CONSOLE_HINT, 10, 60)
    private val callbacksArea = JTextArea("No on chat / on im callbacks registered.", 3, 60)
    private val runButton = JButton("Run script")
    private val runFileButton = JButton("Run automation file")
    private val saveButton = JButton("Save as automation file")
    private val refreshButton = JButton("Refresh callbacks")
    private var connected = true
    private var runningScript = false

    init {
        val mono = Font(Font.MONOSPACED, Font.PLAIN, 12)
        scriptArea.font = mono
        outputArea.font = mono
        outputArea.isEditable = false
        callbacksArea.font = mono
        callbacksArea.isEditable = false
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT))
        buttons.add(runButton)
        buttons.add(runFileButton)
        buttons.add(saveButton)
        buttons.add(refreshButton)
        val body = JPanel()
        body.layout = BoxLayout(body, BoxLayout.Y_AXIS)
        body.add(JLabel("Automation script (one command per line; # comments):"))
        body.add(JScrollPane(scriptArea))
        body.add(buttons)
        body.add(JLabel("Run output (Print lines, outcome, errors with line numbers):"))
        body.add(JScrollPane(outputArea))
        body.add(JLabel("Callback status (on chat / on im):"))
        body.add(JScrollPane(callbacksArea))
        add(body, BorderLayout.CENTER)

        runButton.addActionListener { runScriptText(scriptArea.text, MacroSource.CONSOLE) }
        runFileButton.addActionListener { runAutomationFile() }
        saveButton.addActionListener {
            MacroStore.saveScript(session.macroSettings.value, scriptArea.text)
            onStatus("Automation script saved as ${MacroStore.scriptFile(session.macroSettings.value).name}.")
        }
        refreshButton.addActionListener { refreshCallbacks() }
    }

    /** Runs [text] from [source] and shows the result in the output pane. */
    fun runScriptText(text: String, source: MacroSource) {
        setRunning(true)
        scope.launch {
            val result = runCatching { session.runMacro(text, source) }.getOrNull()
            SwingUtilities.invokeLater {
                setRunning(false)
                if (result == null) {
                    outputArea.append("\nCould not run macro: the session is gone or the run was cancelled.")
                    onStatus("Could not run macro.")
                    return@invokeLater
                }
                appendResult(result)
                onStatus("Macro ${result.outcome.name.lowercase()} — ${result.stepsUsed} step(s).")
            }
        }
    }

    /**
     * Runs the automation file once, as LOCAL_FILE — the startup run
     * the session window triggers after a successful connect. A missing
     * or blank file is the normal first-run state: nothing runs, and
     * nothing is reported as an error.
     */
    fun runAutomationFile() {
        val settings = session.macroSettings.value
        val text = MacroStore.loadScript(settings) ?: return
        if (text.isBlank()) return
        setRunning(true)
        scope.launch {
            val result = runCatching { session.runMacro(text, MacroSource.LOCAL_FILE) }.getOrNull()
            SwingUtilities.invokeLater {
                setRunning(false)
                if (result == null) {
                    outputArea.append("\nAutomation file could not run: the session is gone or the run was cancelled.")
                    return@invokeLater
                }
                outputArea.append("\n--- Automation file (${MacroStore.scriptFile(settings).name}) ---")
                appendResult(result)
            }
        }
    }

    /** Appends one formatted run result to the output pane and refreshes the callback status. */
    fun appendResult(result: MacroRunResult) {
        outputArea.append("\n" + formatMacroResult(result))
        outputArea.caretPosition = outputArea.document.length
        refreshCallbacks()
    }

    /** Re-reads the session's registered callbacks into the status pane. */
    fun refreshCallbacks() {
        callbacksArea.text = formatMacroCallbacks(session.macros.registeredCallbacks)
    }

    /** Enable or disable session-dependent macro run controls based on connection state. */
    fun setConnected(isConnected: Boolean) {
        val update = {
            connected = isConnected
            applyButtonStates()
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    private fun setRunning(running: Boolean) {
        runningScript = running
        applyButtonStates()
    }

    private fun applyButtonStates() {
        val canRun = connected && !runningScript
        runButton.isEnabled = canRun
        runFileButton.isEnabled = canRun
        saveButton.isEnabled = !runningScript
        val tip = if (connected) null else "Connect to a region to run automation scripts."
        runButton.toolTipText = tip
        runFileButton.toolTipText = tip
    }
}
