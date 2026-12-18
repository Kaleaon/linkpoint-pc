package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * The presence dialogs (mirror cycle 343 — Android
 * `ui/PresenceAndLogsUi.kt`, same commit as PcPresence.kt):
 * [PcPresenceDialog] (PresenceSettingsDialog) + [PcAltSwitcherDialog]
 * (AltAccountSwitcherDialog).
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - Android's status chips become a radio group (dialog) / a button
 *   row (switcher); the message fields become text fields; the
 *   auto-decline switch becomes a checkbox. Statuses apply
 *   immediately on selection, exactly as Android's chips call
 *   `host.setPresenceStatus` on tap; Save applies only the message
 *   drafts + the switch, as Android's Save applies
 *   `updatePresenceSettings`.
 * - Android's account rows show a saved-password key icon
 *   (hasSavedPassword). The bridge stores NO password with any
 *   profile (O3 §6, cycle 341) — there is never a key icon here,
 *   and the dialog does not pretend otherwise.
 * - SWITCH means something different here than on Android, and the
 *   dialog is honest about it in the row button's tooltip: Android
 *   logs straight into the saved account (it holds an encrypted
 *   password); the bridge holds no password, so Switch logs out to
 *   the login form with that profile preselected — the user still
 *   types the password. The switch itself never invents a login.
 * - The auto-decline checkbox carries the B343-2 honesty footnote:
 *   the base has no deny-lure send, so the setting is persisted
 *   but offers still arrive while Busy until the base verb lands.
 * - The logs sheet is NOT rebuilt here — cycle 340's PcChatLogPanel
 *   already is that sheet (search + channel filter + export +
 *   clear). The ChatScreen "Logs" chip has no bridge twin because
 *   the bridge's Chat Logs tab is always visible, not a sheet.
 */
class PcPresenceDialog(
    parent: Component,
    private val host: PcPresenceHost,
) : JDialog(SwingUtilities.getWindowAncestor(parent) as? JFrame, "Presence & Auto-Response", true) {
    private val awayField = PcAccessibleControls.accessibleTextField("Away auto-reply", host.config.awayMessage, 40)
    private val busyField = PcAccessibleControls.accessibleTextField("Busy auto-reply", host.config.busyMessage, 40)
    private val declineBox = JCheckBox(PcStrings.desktop("Auto-decline teleports when Busy"), host.config.busyAutoDeclineTp)

    init {
        layout = BorderLayout(8, 8)
        val body = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        body.border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        body.add(JLabel(PcStrings.desktop("Current Status")))
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT))
        val group = ButtonGroup()
        for (status in PcPresenceStatus.entries) {
            val radio = JRadioButton(status.label, status == host.status)
            radio.addActionListener { host.setPresenceStatus(status) }
            group.add(radio)
            statusRow.add(radio)
        }
        body.add(statusRow)
        body.add(
            JLabel(
                "<html>Away and Busy trigger simulator presence animations and " +
                    "auto-reply at most once every 10 minutes per resident.</html>",
            ),
        )

        body.add(PcAccessibleControls.accessibleLabel(PcStrings.shell("social_presence_and_logs_away_auto_reply"), awayField))
        body.add(awayField)
        body.add(PcAccessibleControls.accessibleLabel(PcStrings.shell("social_presence_and_logs_busy_auto_reply"), busyField))
        body.add(busyField)
        body.add(declineBox)
        body.add(
            JLabel(
                "<html><i>Auto-decline needs the base teleport-decline send, " +
                    "which is not available yet — offers still arrive while " +
                    "Busy. The setting is saved and will apply once it lands.</i></html>",
            ),
        )

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val saveButton = JButton(PcStrings.base("common.save"))
        saveButton.addActionListener {
            host.updatePresenceSettings(
                awayMessage = awayField.text ?: "",
                busyMessage = busyField.text ?: "",
                busyAutoDeclineTp = declineBox.isSelected,
            )
            dispose()
        }
        val closeButton = JButton(PcStrings.base("common.close"))
        closeButton.addActionListener { dispose() }
        buttons.add(saveButton)
        buttons.add(closeButton)

        add(body, BorderLayout.CENTER)
        add(buttons, BorderLayout.SOUTH)
        pack()
        setLocationRelativeTo(parent)
    }
}

/**
 * Multi-account alt switcher + quick presence picker (Android
 * AltAccountSwitcherDialog, same commit): a presence button row,
 * an Edit-auto-reply button opening [PcPresenceDialog], and the
 * saved-profiles list (most-recent-first, as stored) with Switch /
 * Remove per row. The active account's row shows "Active" and has
 * no Switch button.
 */
class PcAltSwitcherDialog(
    parent: Component,
    private val host: PcPresenceHost,
    private val activeGridKey: String,
    private val activeName: String,
    private val loadAccounts: () -> List<PcLoginProfile>,
    private val onSwitchAccount: (PcLoginProfile) -> Unit,
    private val onRemoveAccount: (PcLoginProfile) -> Unit,
    private val onEditAutoReply: () -> Unit,
) : JDialog(SwingUtilities.getWindowAncestor(parent) as? JFrame, "Presence & Switch Alt", true) {
    private val listPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

    init {
        layout = BorderLayout(8, 8)
        val body = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
        }

        val presenceRow = JPanel(FlowLayout(FlowLayout.LEFT))
        presenceRow.add(JLabel(PcStrings.desktop("Presence Status")))
        for (status in PcPresenceStatus.entries) {
            val button = JButton(status.shortLabel)
            button.isEnabled = status != host.status
            button.toolTipText = if (status == host.status) "Current status" else "Switch presence to ${status.label}"
            button.addActionListener {
                host.setPresenceStatus(status)
                rebuildList()
                // Refresh the row enablement too: the clicked status
                // is now current and disables itself.
                for (i in 0 until presenceRow.componentCount) {
                    val c = presenceRow.getComponent(i)
                    if (c is JButton && c.text in PcPresenceStatus.entries.map { it.shortLabel }) {
                        c.isEnabled = c.text != status.shortLabel
                    }
                }
            }
            presenceRow.add(button)
        }
        val editButton = JButton(PcStrings.desktop("Auto-Reply…"))
        editButton.addActionListener { onEditAutoReply() }
        presenceRow.add(editButton)
        body.add(presenceRow)
        body.add(JLabel(PcStrings.shell("shell_login_saved_accounts")))
        body.add(JScrollPane(listPanel))
        rebuildList()

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val closeButton = JButton(PcStrings.base("common.close"))
        closeButton.addActionListener { dispose() }
        buttons.add(closeButton)

        add(body, BorderLayout.CENTER)
        add(buttons, BorderLayout.SOUTH)
        pack()
        setLocationRelativeTo(parent)
    }

    private fun rebuildList() {
        listPanel.removeAll()
        val accounts = loadAccounts()
        if (accounts.isEmpty()) {
            listPanel.add(JLabel(PcStrings.desktop("No saved profiles yet — a successful login saves its account here.")))
        } else {
            for (profile in accounts) {
                listPanel.add(accountRow(profile))
            }
        }
        listPanel.revalidate()
        listPanel.repaint()
    }

    private fun accountRow(profile: PcLoginProfile): JPanel {
        val row = JPanel(FlowLayout(FlowLayout.LEFT))
        val isActive = profile.gridKey.equals(activeGridKey, ignoreCase = true) &&
            profile.name.equals(activeName, ignoreCase = true)
        val nameLabel = JLabel(
            if (isActive) "${profile.label} · Active" else profile.label,
        )
        row.add(nameLabel)
        if (!isActive) {
            val switchButton = JButton(PcStrings.shell("social_presence_and_logs_switch"))
            switchButton.toolTipText = PcStrings.desktop("Log out to the login form with this profile selected (password still required)")
            switchButton.addActionListener {
                dispose()
                onSwitchAccount(profile)
            }
            row.add(switchButton)
        }
        val removeButton = JButton(PcStrings.shell("shell_more_remove"))
        removeButton.addActionListener {
            val answer = JOptionPane.showConfirmDialog(
                this,
                "Remove saved profile ${profile.label}?",
                "Remove profile",
                JOptionPane.OK_CANCEL_OPTION,
            )
            if (answer == JOptionPane.OK_OPTION) {
                onRemoveAccount(profile)
                rebuildList()
            }
        }
        row.add(removeButton)
        return row
    }
}
