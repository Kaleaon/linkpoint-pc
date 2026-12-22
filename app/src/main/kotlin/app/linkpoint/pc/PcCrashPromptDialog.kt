package app.linkpoint.pc

import app.linkpoint.core.diagnostics.BugReport
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * The post-crash popup + manual-report dialog for the login window
 * (PR #20, mirror cycle 84; spec §4 M4/M7). Swing, modal, Ktheme
 * colours via [PcTheme] on the owning frame (the dialog inherits the
 * frame's palette through `PcTheme.applyTo` at construction time —
 * the same pattern the Appearance dialog uses).
 *
 * Copy honesty (spec §4 M8, trap T84-7 — V9 guards the strings):
 * the redaction line claims full sanitization ONLY for the
 * GitHub-bound payload. The collector-bound copy is redacted by the
 * base redactor only, and a bare capability URL in a stack trace
 * still ships there until base B84-2 lands — the dialog says so in
 * plain words rather than repeating Android's "were redacted
 * automatically" claim, which would be false on Windows for the
 * collector path.
 *
 * Buttons are 44 px minimum height (the PR #7 floor, spec §4 M9 —
 * Android's 48 dp is NOT imported). Every close path — Send, Share,
 * Upload, Copy Markdown, "Not now", the window X — acknowledges the
 * crash through [BugReports.dismissCrashPrompt], so a crash never
 * re-prompts on the next launch. "Share" on Windows has no share
 * sheet: it shows the pre-filled issue URL in a dialog with a Copy
 * button (the same fallback the failed-browse path uses) — no
 * invented share target.
 *
 * This is a minimal title+notes manual dialog, NOT the C5
 * diagnostics panel: no report list, no filters, no per-report
 * actions (§0 scope guard). The session window's existing "Send bug
 * report" button stays the collector MANUAL report — it is NOT
 * retargeted to GitHub, and there is no in-session GitHub entry
 * point in this landing (recorded choice, spec §5 step 5).
 */
object PcCrashPromptDialog {
    /** The redaction line shown in the crash dialog (V9 guards its honesty split). */
    const val REDACTION_LINE =
        "The GitHub report is fully sanitized before it leaves this computer — " +
            "passwords, auth tokens, session IDs, capability URLs, and public IPs are redacted. " +
            "The copy kept on-device for Tinker's collector is redacted by the base redactor only; " +
            "capability URLs in stack traces are not stripped there yet."

    /**
     * Confirmation after Send opens the browser (Erin gap, Dec 22,
     * 2026): opening the pre-filled GitHub form is NOT sending — the
     * report only goes when the person presses Submit on GitHub. The
     * dialog stays open with this line until they close it, instead
     * of auto-closing after 1.2 s and leaving them unsure.
     */
    const val GITHUB_FORM_OPENED_LINE =
        "GitHub form opened in your browser — your report is NOT sent yet. " +
            "Press \"Submit new issue\" on that page to send it. " +
            "The full report is also copied to your clipboard."

    /** Status line after an Upload that sent nothing (V17 guards it). */
    const val COLLECTOR_NOT_DEPLOYED_LINE =
        "collector endpoint not deployed yet — report stays queued on-device"

    /** Tooltip shown on the Upload button when no custom collector endpoint is configured. */
    const val UPLOAD_DISABLED_TOOLTIP =
        "Collector endpoint is not deployed yet — configure a custom Reports endpoint in Settings to enable Upload."

    /** The repo a Windows crash is filed against (V18 guards it — never the Android repo). */
    const val GITHUB_REPO_LABEL = "Kaleaon/linkpoint-pc"

    /** True when a custom collector endpoint is configured and Upload should be enabled. */
    fun isCollectorUploadEnabled(config: AppConfig): Boolean =
        config.bugReportEndpoint.isNotBlank()

    /** Enable or disable [uploadButton] with a tooltip based on [config.bugReportEndpoint]. */
    internal fun configureUploadButton(uploadButton: JButton, config: AppConfig) {
        val enabled = isCollectorUploadEnabled(config)
        uploadButton.isEnabled = enabled
        uploadButton.toolTipText = if (enabled) null else UPLOAD_DISABLED_TOOLTIP
    }

    private const val MIN_BUTTON_HEIGHT = 44
    private const val NOTES_MAX_CHARS = 2_000

    private fun min44(button: JButton): JButton {
        button.minimumSize = Dimension(140, MIN_BUTTON_HEIGHT)
        return button
    }

    private fun crashHeader(report: BugReport): String {
        val whenText = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(report.epochMs))
        return "<${PcGitHubBugReportBuilder.severityLabel(report.kind)}> · $whenText"
    }

    /**
     * Show the post-crash dialog for [report] once. Returns after
     * the dialog closes; every close path has already called
     * [BugReports.dismissCrashPrompt] for the report. [config] is
     * the login window's config (theme label for the payload).
     */
    fun showCrashDialog(owner: Component, report: BugReport, config: AppConfig) {
        val dialog = JDialog(SwingUtilities.getWindowAncestor(owner) as? JFrame, "Previous Crash Detected", true)
        val themeLabel = "${config.layoutKey}/${config.paletteKey}"
        val statusLabel = JLabel(" ")
        val notesArea = JTextArea(4, 40)
        notesArea.lineWrap = true
        notesArea.wrapStyleWord = true
        val stackArea = JTextArea(PcGitHubSanitizer.sanitize(report.detail), 10, 60)
        stackArea.isEditable = false
        stackArea.lineWrap = true
        val stackScroll = JScrollPane(stackArea)
        stackScroll.isVisible = false
        val truncationLabel = JLabel(" ")
        fun refreshPayloadPreview() {
            val payload = PcGitHubBugReportBuilder.build(
                report, notesArea.text, themeLabel = themeLabel,
            )
            truncationLabel.text = if (payload.isTruncated) {
                "The GitHub URL is long — the full sanitized report is copied to the clipboard on Send."
            } else {
                " "
            }
        }
        notesArea.onDocumentChange { refreshPayloadPreview() }
        refreshPayloadPreview()

        val inspectBox = JCheckBox(PcStrings.desktop("Inspect Sanitized Stack Trace"))
        inspectBox.addActionListener {
            stackScroll.isVisible = inspectBox.isSelected
            dialog.pack()
        }

        val body = JPanel(BorderLayout(8, 8))
        body.border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
        val header = JPanel(BorderLayout(4, 4))
        header.add(JLabel(crashHeader(report)), BorderLayout.NORTH)
        val redactionLabel = JLabel("<html><body style='width: 420px'>$REDACTION_LINE</body></html>")
        header.add(redactionLabel, BorderLayout.CENTER)
        header.add(JLabel(report.title), BorderLayout.SOUTH)
        body.add(header, BorderLayout.NORTH)
        val middle = JPanel(BorderLayout(4, 4))
        middle.add(JLabel("Notes for Tinker (optional, max $NOTES_MAX_CHARS characters):"), BorderLayout.NORTH)
        middle.add(JScrollPane(notesArea), BorderLayout.CENTER)
        middle.add(inspectBox, BorderLayout.SOUTH)
        body.add(middle, BorderLayout.CENTER)
        val lower = JPanel(BorderLayout(4, 4))
        lower.add(stackScroll, BorderLayout.CENTER)
        lower.add(truncationLabel, BorderLayout.SOUTH)
        body.add(lower, BorderLayout.SOUTH)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val sendButton = min44(JButton(PcStrings.shell("shell_bug_report_send_bug_report")))
        val shareButton = min44(JButton(PcStrings.shell("shell_bug_report_share")))
        val uploadButton = min44(JButton(PcStrings.desktop("Upload")))
        configureUploadButton(uploadButton, config)
        val copyButton = min44(JButton(PcStrings.shell("shell_bug_report_copy_markdown")))
        val notNowButton = min44(JButton(PcStrings.shell("shell_bug_report_not_now")))
        buttons.add(sendButton)
        buttons.add(shareButton)
        buttons.add(uploadButton)
        buttons.add(copyButton)
        buttons.add(notNowButton)

        fun closeWithDismiss() {
            runCatching { BugReports.dismissCrashPrompt(report.id) }
            dialog.dispose()
        }
        sendButton.addActionListener {
            val notes = notesArea.text.take(NOTES_MAX_CHARS)
            val result = BugReports.sendCrashReportToGitHub(report, notes, themeLabel)
            if (result == null) {
                statusLabel.text = "Could not build the GitHub report — the crash stays queued on-device."
                return@addActionListener
            }
            if (result.launched) {
                // Stay open: the person must see that the report is
                // not sent until they submit the GitHub form, and
                // close this dialog themselves when done.
                statusLabel.text = "<html><body style='width:420px'>$GITHUB_FORM_OPENED_LINE</body></html>"
                sendButton.isEnabled = false
                notNowButton.text = PcStrings.base("common.close")
                dialog.pack()
            } else {
                showIssueUrlDialog(dialog, result.payload.issueUrl)
                statusLabel.text = "The browser did not open — the issue URL is shown above; copy it to file the report."
            }
        }
        shareButton.addActionListener {
            val payload = PcGitHubBugReportBuilder.build(report, notesArea.text.take(NOTES_MAX_CHARS), themeLabel = themeLabel)
            showIssueUrlDialog(dialog, payload.issueUrl)
        }
        copyButton.addActionListener {
            val payload = PcGitHubBugReportBuilder.build(report, notesArea.text.take(NOTES_MAX_CHARS), themeLabel = themeLabel)
            BugReports.copyToClipboard(payload.fullMarkdown)
            statusLabel.text = "Full sanitized report copied to clipboard."
        }
        uploadButton.addActionListener {
            statusLabel.text = "Uploading to the collector…"
            Thread {
                val sent = runCatching {
                    kotlinx.coroutines.runBlocking { BugReports.flushNow(force = true) }
                }.getOrDefault(0)
                SwingUtilities.invokeLater {
                    statusLabel.text = if (sent > 0) {
                        "Sent $sent report(s) to the collector."
                    } else {
                        COLLECTOR_NOT_DEPLOYED_LINE
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        notNowButton.addActionListener { closeWithDismiss() }
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dialog.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosed(e: java.awt.event.WindowEvent) {
                // The X button: acknowledge, never silently re-prompt next launch.
                runCatching { BugReports.dismissCrashPrompt(report.id) }
            }
        })

        val south = JPanel(BorderLayout())
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(buttons, BorderLayout.SOUTH)
        dialog.contentPane.layout = BorderLayout()
        dialog.contentPane.add(body, BorderLayout.CENTER)
        dialog.contentPane.add(south, BorderLayout.SOUTH)
        PcTheme.applyTo(dialog.contentPane)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }

    /** The failed-browse / Share fallback: the pre-filled issue URL, selectable, with a Copy button. */
    fun showIssueUrlDialog(owner: Component, issueUrl: String) {
        val dialog = JDialog(SwingUtilities.getWindowAncestor(owner) as? JFrame, "GitHub issue URL", true)
        val urlArea = JTextArea(issueUrl, 4, 60)
        urlArea.isEditable = false
        urlArea.lineWrap = true
        val copyButton = min44(JButton(PcStrings.shell("settings_mcp_control_center_copy_url")))
        val closeButton = min44(JButton(PcStrings.base("common.close")))
        copyButton.addActionListener {
            BugReports.copyToClipboard(issueUrl)
            copyButton.text = "Copied"
        }
        closeButton.addActionListener { dialog.dispose() }
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        buttons.add(copyButton)
        buttons.add(closeButton)
        dialog.contentPane.layout = BorderLayout()
        dialog.contentPane.add(JScrollPane(urlArea), BorderLayout.CENTER)
        dialog.contentPane.add(buttons, BorderLayout.SOUTH)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }

    /**
     * The minimal manual-report dialog (M7): title + notes only, no
     * report list, no filters, no per-report actions — NOT the C5
     * diagnostics panel. Sends through the GitHub flow; a blank title
     * becomes "Bug report from Linkpoint PC v<version>".
     */
    fun showManualDialog(owner: Component, config: AppConfig) {
        val dialog = JDialog(SwingUtilities.getWindowAncestor(owner) as? JFrame, "Send bug report", true)
        val titleField = PcAccessibleControls.accessibleTextField("Title", columns = 40)
        val notesArea = JTextArea(6, 40)
        notesArea.lineWrap = true
        notesArea.wrapStyleWord = true
        val statusLabel = JLabel(" ")
        val themeLabel = "${config.layoutKey}/${config.paletteKey}"

        val form = JPanel(BorderLayout(8, 8))
        form.border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
        val fields = JPanel(java.awt.GridLayout(4, 1, 4, 4))
        fields.add(
            PcAccessibleControls.accessibleLabel(
                "Title (blank = \"Bug report from Linkpoint PC v$LINKPOINT_PC_VERSION\"):",
                titleField,
                "Title",
            ),
        )
        fields.add(titleField)
        fields.add(JLabel("Notes (optional, max $NOTES_MAX_CHARS characters):"))
        fields.add(JScrollPane(notesArea))
        form.add(fields, BorderLayout.CENTER)
        form.add(JLabel("<html><body style='width: 420px'>$REDACTION_LINE</body></html>"), BorderLayout.SOUTH)

        val sendButton = min44(JButton(PcStrings.shell("shell_bug_report_send_bug_report")))
        val cancelButton = min44(JButton(PcStrings.base("chrome.cancel_radial")))
        sendButton.addActionListener {
            val result = BugReports.createAndSendManualBugReportToGitHub(
                titleField.text.trim(), notesArea.text.take(NOTES_MAX_CHARS), themeLabel,
            )
            if (result == null) {
                statusLabel.text = "Could not build the GitHub report — try again after restart."
                return@addActionListener
            }
            if (result.launched) {
                statusLabel.text = "<html><body style='width:420px'>$GITHUB_FORM_OPENED_LINE</body></html>"
                sendButton.isEnabled = false
                cancelButton.text = PcStrings.base("common.close")
                dialog.pack()
            } else {
                showIssueUrlDialog(dialog, result.payload.issueUrl)
                statusLabel.text = "The browser did not open — the issue URL is shown above; copy it to file the report."
            }
        }
        cancelButton.addActionListener { dialog.dispose() }
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        buttons.add(sendButton)
        buttons.add(cancelButton)
        val south = JPanel(BorderLayout())
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(buttons, BorderLayout.SOUTH)
        dialog.contentPane.layout = BorderLayout()
        dialog.contentPane.add(form, BorderLayout.CENTER)
        dialog.contentPane.add(south, BorderLayout.SOUTH)
        PcTheme.applyTo(dialog.contentPane)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }
}

/** Copy [text] to the system clipboard (extracted so tests can stub it via [BugReports.clipboardWriter]). */
fun copyTextToClipboard(text: String) {
    runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }
}
