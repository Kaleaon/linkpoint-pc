package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Window
import java.awt.event.KeyEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.JTextArea
import javax.swing.KeyStroke
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

/**
 * Reusable Swing banner surfacing L$ spend guardrail hard blocks, soft
 * warnings, and rapid duplicate-payment alerts inside commerce dialogs
 * ([LindenPaymentDialog] and [PcBuyLandDialog]).
 */
class PcSpendGuardrailBannerPanel(
    evaluation: PcSpendGuardrailEvaluation,
    acknowledged: Boolean,
    onAcknowledgmentChanged: (Boolean) -> Unit,
    onAdjustGuardrails: (() -> Unit)? = null,
) : JPanel(BorderLayout(6, 6)) {

    internal val titleBanner: PcStatusLabel
    internal val detailsArea: JTextArea
    internal val confirmCheckBox: JCheckBox?
    internal val adjustButton: JButton?

    init {
        val isHardBlock = evaluation.isHardBlocked
        val bgColor = if (isHardBlock) Color(0x5C, 0x1D, 0x1D) else Color(0x59, 0x3D, 0x12)
        val borderColor = if (isHardBlock) Color(0xE0, 0x52, 0x52) else Color(0xE5, 0xA9, 0x3C)
        val fgColor = PcColorContrast.bestOnColor(bgColor, Color(0xFF, 0xF8, 0xF0))

        isOpaque = true
        background = bgColor
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(borderColor, 2),
            BorderFactory.createEmptyBorder(8, 10, 8, 10),
        )

        val titleText = when {
            isHardBlock -> PcStrings.desktop("Spend Guardrail Hard Block — Payment Disabled")
            evaluation.recentDuplicate != null && evaluation.limitTriggered ->
                PcStrings.desktop("Spend Guardrail & Duplicate Payment Warning")
            evaluation.recentDuplicate != null ->
                PcStrings.desktop("Duplicate Payment Warning")
            else ->
                PcStrings.desktop("Spend Guardrail Warning")
        }

        titleBanner = PcAccessibleControls.accessibleErrorBanner(
            initialText = titleText,
            accessibleName = PcStrings.desktop("Spend guardrail alert"),
        ).apply {
            foreground = fgColor
            font = font.deriveFont(Font.BOLD, font.size + 1f)
            SwingSafeText.disableHtml(this)
        }
        add(titleBanner, BorderLayout.NORTH)

        val reasons = PcLindenSpendGuardrailEvaluator.reasonLines(evaluation)
        detailsArea = PcPreferenceSectionBuilder.createWrappingNote(reasons.joinToString("\n")).apply {
            foreground = fgColor
            border = BorderFactory.createEmptyBorder(2, 0, 2, 0)
            accessibleContext.accessibleName = PcStrings.desktop("Spend guardrail details")
        }
        add(detailsArea, BorderLayout.CENTER)

        val footer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            alignmentX = java.awt.Component.LEFT_ALIGNMENT
        }

        confirmCheckBox = if (evaluation.requiresExplicitConfirmation) {
            val cbLabel = if (evaluation.recentDuplicate != null) {
                PcStrings.desktop("I confirm I want to send this payment anyway")
            } else {
                PcStrings.desktop("I confirm I want to exceed my spend guardrail")
            }
            PcAccessibleControls.accessibleCheckBox(
                title = cbLabel,
                checked = acknowledged,
                summary = PcStrings.desktop("Required before confirming this payment"),
            ).apply {
                isOpaque = false
                foreground = fgColor
                alignmentX = java.awt.Component.LEFT_ALIGNMENT
                addActionListener { onAcknowledgmentChanged(isSelected) }
            }.also { footer.add(it) }
        } else {
            null
        }

        adjustButton = if (onAdjustGuardrails != null) {
            val actionRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 2)).apply {
                isOpaque = false
                alignmentX = java.awt.Component.LEFT_ALIGNMENT
            }
            val btn = PcAccessibleControls.accessibleActionButton(
                text = PcStrings.desktop("Adjust Guardrails…"),
                accessibleDescription = PcStrings.desktop("Open per-account L$ spend guardrail settings"),
            ) {
                onAdjustGuardrails()
            }
            actionRow.add(btn)
            footer.add(actionRow)
            btn
        } else {
            null
        }

        if (confirmCheckBox != null || adjustButton != null) {
            add(footer, BorderLayout.SOUTH)
        }
    }
}

/**
 * Modal Swing dialog for configuring per-account L$ spend guardrails.
 *
 * Uses [PcAccessibleControls], [PcStrings.desktop], keyboard focus traversal,
 * and Escape-to-close handling.
 */
class PcSpendGuardrailsConfigDialog(
    owner: Window?,
    private val guardrailHost: PcSpendGuardrailHost,
    private val onStatus: (String) -> Unit = {},
    private val onSaved: (PcLindenSpendGuardrailConfig) -> Unit = {},
) : JDialog(owner, PcStrings.desktop("L$ Spend Guardrails"), ModalityType.APPLICATION_MODAL) {

    private val initialConfig = guardrailHost.config()

    internal val dailyCapSpinner: JSpinner = PcAccessibleControls.accessibleSpinner(
        label = PcStrings.desktop("Daily spend cap (L$)"),
        model = SpinnerNumberModel(
            initialConfig.dailyCapLinden,
            0,
            PcLindenSpendGuardrailConfig.MAX_LINDEN_LIMIT,
            100,
        ),
        accessibleDescription = PcStrings.desktop("Maximum daily outgoing L$ before warning or blocking. Set 0 to disable."),
    )

    internal val singlePaymentSpinner: JSpinner = PcAccessibleControls.accessibleSpinner(
        label = PcStrings.desktop("Single-payment threshold (L$)"),
        model = SpinnerNumberModel(
            initialConfig.singlePaymentWarningLinden,
            0,
            PcLindenSpendGuardrailConfig.MAX_LINDEN_LIMIT,
            100,
        ),
        accessibleDescription = PcStrings.desktop("Single payment amount above which guardrails trigger. Set 0 to disable."),
    )

    internal val modeCombo = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Enforcement mode"),
        items = PcSpendGuardrailMode.entries.toTypedArray(),
        accessibleDescription = PcStrings.desktop("Choose whether crossing a limit shows a soft warning or hard-blocks sending."),
    ).apply {
        selectedItem = initialConfig.mode
    }

    internal val duplicateWindowSpinner: JSpinner = PcAccessibleControls.accessibleSpinner(
        label = PcStrings.desktop("Duplicate-payment window (seconds)"),
        model = SpinnerNumberModel(
            initialConfig.duplicateWindowSeconds,
            0,
            PcLindenSpendGuardrailConfig.MAX_DUPLICATE_WINDOW_SECONDS,
            15,
        ),
        accessibleDescription = PcStrings.desktop("Warn when repeating the same recipient and amount within this many seconds. Set 0 to disable."),
    )

    internal val saveButton: JButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop("Save Guardrails"),
        accessibleDescription = PcStrings.desktop("Save spend guardrail settings for the signed-in account"),
    ) {
        saveAndClose()
    }

    internal val resetButton: JButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop("Reset Defaults"),
        accessibleDescription = PcStrings.desktop("Restore default spend guardrail values"),
    ) {
        applyConfigToInputs(PcLindenSpendGuardrailConfig.DEFAULT)
    }

    internal val cancelButton: JButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop("Cancel"),
        accessibleDescription = PcStrings.desktop("Close without saving changes"),
    ) {
        dispose()
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = true
        val scaleMult = PcUiFontScale.currentScale.multiplier
        minimumSize = Dimension((520 * scaleMult).toInt(), (360 * scaleMult).toInt())
        layout = BorderLayout(10, 10)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val title = JLabel(
                PcStrings.desktopFmt("Spend Guardrails for {0}", guardrailHost.accountKeyNow()),
            ).apply {
                font = font.deriveFont(Font.BOLD, font.size + 1f)
                SwingSafeText.disableHtml(this)
            }
            val summary = JLabel(guardrailHost.summaryLine()).apply {
                SwingSafeText.disableHtml(this)
            }
            add(title)
            add(summary)
        }
        add(header, BorderLayout.NORTH)

        val form = JPanel(GridBagLayout())
        val rowInsets = Insets(5, 4, 5, 6)
        PcAccessibleControls.accessibleFormRow(
            container = form,
            row = 0,
            labelText = PcStrings.desktop("Daily spend cap (L$, 0 = off):"),
            field = dailyCapSpinner,
            insets = rowInsets,
        )
        PcAccessibleControls.accessibleFormRow(
            container = form,
            row = 1,
            labelText = PcStrings.desktop("Single-payment limit (L$, 0 = off):"),
            field = singlePaymentSpinner,
            insets = rowInsets,
        )
        PcAccessibleControls.accessibleFormRow(
            container = form,
            row = 2,
            labelText = PcStrings.desktop("Enforcement mode:"),
            field = modeCombo,
            insets = rowInsets,
        )
        PcAccessibleControls.accessibleFormRow(
            container = form,
            row = 3,
            labelText = PcStrings.desktop("Duplicate alert window (seconds, 0–3600):"),
            field = duplicateWindowSpinner,
            insets = rowInsets,
        )

        val note = PcPreferenceSectionBuilder.createWrappingNote(
            PcStrings.desktop(
                "Limits are stored per account under transaction_logs and evaluated locally against today's outgoing ledger entries and unconfirmed session payments. Hard block mode disables sending until you raise the limit or switch to soft warning.",
            ),
        )
        val noteGc = GridBagConstraints().apply {
            gridx = 0
            gridy = 4
            gridwidth = 2
            weightx = 1.0
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            insets = Insets(8, 4, 2, 4)
        }
        form.add(note, noteGc)
        add(form, BorderLayout.CENTER)

        val footer = JPanel(BorderLayout()).apply {
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                add(resetButton)
            }
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                add(cancelButton)
                add(saveButton)
            }
            add(left, BorderLayout.WEST)
            add(right, BorderLayout.EAST)
        }
        add(footer, BorderLayout.SOUTH)

        rootPane.defaultButton = saveButton
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        pack()
        PcUiFontScale.clampWindowToScreen(this)
        setLocationRelativeTo(owner)
    }

    internal fun buildDraftConfig(): PcLindenSpendGuardrailConfig {
        runCatching { dailyCapSpinner.commitEdit() }
        runCatching { singlePaymentSpinner.commitEdit() }
        runCatching { duplicateWindowSpinner.commitEdit() }
        val dailyCap = (dailyCapSpinner.value as? Number)?.toInt() ?: 0
        val singleLimit = (singlePaymentSpinner.value as? Number)?.toInt() ?: 0
        val dupSec = (duplicateWindowSpinner.value as? Number)?.toInt()
            ?: PcLindenSpendGuardrailConfig.DEFAULT_DUPLICATE_WINDOW_SECONDS
        val mode = (modeCombo.selectedItem as? PcSpendGuardrailMode) ?: PcSpendGuardrailMode.SOFT_WARNING
        return PcLindenSpendGuardrailConfig(
            dailyCapLinden = dailyCap,
            singlePaymentWarningLinden = singleLimit,
            mode = mode,
            duplicateWindowSeconds = dupSec,
        ).normalized()
    }

    private fun applyConfigToInputs(cfg: PcLindenSpendGuardrailConfig) {
        val norm = cfg.normalized()
        dailyCapSpinner.value = norm.dailyCapLinden
        singlePaymentSpinner.value = norm.singlePaymentWarningLinden
        modeCombo.selectedItem = norm.mode
        duplicateWindowSpinner.value = norm.duplicateWindowSeconds
    }

    internal fun saveAndClose() {
        val updated = buildDraftConfig()
        val ok = guardrailHost.updateConfig(updated)
        val msg = if (ok) {
            PcStrings.desktopFmt("Saved L$ spend guardrails for {0}.", guardrailHost.accountKeyNow())
        } else {
            PcStrings.desktop("Updated L$ spend guardrails in memory (could not write config file).")
        }
        onStatus(msg)
        onSaved(updated)
        dispose()
    }
}

/**
 * Compact reusable summary bar displaying today's outgoing spend against the
 * active daily cap alongside a button to open [PcSpendGuardrailsConfigDialog].
 */
class PcSpendGuardrailSummaryRow(
    private val ownerProvider: () -> Window?,
    private val guardrailHost: PcSpendGuardrailHost,
    private val onStatus: (String) -> Unit = {},
    buttonText: String = PcStrings.desktop("Spend Guardrails…"),
) : JPanel(BorderLayout(8, 0)) {

    internal val summaryLabel: PcStatusLabel = PcAccessibleControls.accessibleStatusLabel(
        initialText = guardrailHost.summaryLine(),
        accessibleName = PcStrings.desktop("Daily L$ spend guardrail summary"),
    ).apply {
        SwingSafeText.disableHtml(this)
    }

    internal val configureButton: JButton = PcAccessibleControls.accessibleActionButton(
        text = buttonText,
        accessibleDescription = PcStrings.desktop("Configure per-account L$ daily spend caps, single-payment limits, and duplicate alerts"),
    ) {
        PcSpendGuardrailsConfigDialog(
            owner = ownerProvider(),
            guardrailHost = guardrailHost,
            onStatus = onStatus,
        ).isVisible = true
    }

    private val listener: () -> Unit = {
        SwingUtilities.invokeLater { refresh() }
    }

    init {
        border = BorderFactory.createEmptyBorder(2, 6, 2, 6)
        add(summaryLabel, BorderLayout.CENTER)
        add(configureButton, BorderLayout.EAST)
        guardrailHost.addListener(listener)
    }

    fun refresh() {
        summaryLabel.text = guardrailHost.summaryLine()
    }

    fun disposeBinding() {
        guardrailHost.removeListener(listener)
    }
}
