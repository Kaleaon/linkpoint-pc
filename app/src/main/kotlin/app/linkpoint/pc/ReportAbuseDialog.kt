package app.linkpoint.pc

import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.model.AbuseReportRequest
import app.linkpoint.core.model.AbuseReportResult
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Frame
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Guided desktop Swing Report Abuse dialog matching Android `ReportAbuseDialog.kt:L64-L94`.
 *
 * Guardrails:
 * - Category defaults to unselected (`null`) — submission stays disabled until chosen.
 * - Summary must be non-empty.
 * - Manual confirmation dialog is required before submitting any report.
 * - Clearly informs the user when `SendUserReportWithScreenshot` is unavailable on OpenSim
 *   and falls back cleanly to UDP `UserReport` (Low 133).
 */
class ReportAbuseDialog(
    owner: Frame?,
    private val target: PcAbuseReportTarget,
    private val screenshotCapAvailable: Boolean,
    private val captureScreenshotJ2k: (() -> ByteArray?)? = null,
    private val onSubmit: (
        request: AbuseReportRequest,
        onComplete: (Result<AbuseReportResult>) -> Unit,
    ) -> Unit,
) : JDialog(owner, PcStrings.desktop("Report Abuse"), true) {

    private val categoryCombo = JComboBox<AbuseReportCategory?>()
    private val summaryField = JTextField(36)
    private val detailsArea = JTextArea(6, 36)
    private val attachScreenshotBox = JCheckBox(PcStrings.desktop("Attach current viewport screenshot"))
    private val validationLabel = JLabel("")
    private val submitButton = JButton(PcStrings.desktop("Submit Report..."))
    private val cancelButton = JButton(PcStrings.desktop("Cancel"))

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        preferredSize = Dimension(620, 520)

        // Default unselected item at index 0.
        categoryCombo.addItem(null)
        AbuseReportCategory.entries.forEach { categoryCombo.addItem(it) }
        categoryCombo.selectedIndex = 0
        categoryCombo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val cat = value as? AbuseReportCategory
                text = cat?.label ?: PcStrings.desktop("-- Select an abuse category --")
                return c
            }
        }

        detailsArea.lineWrap = true
        detailsArea.wrapStyleWord = true

        val canAttachScreenshot = screenshotCapAvailable && captureScreenshotJ2k != null
        attachScreenshotBox.isEnabled = canAttachScreenshot
        attachScreenshotBox.isSelected = canAttachScreenshot

        val form = JPanel(GridBagLayout())
        form.border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
        val gbc = GridBagConstraints().apply {
            insets = Insets(4, 4, 4, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }

        var row = 0
        fun addRow(label: String, comp: Component, fillVertical: Boolean = false) {
            gbc.gridx = 0; gbc.gridy = row; gbc.weightx = 0.0; gbc.weighty = 0.0
            gbc.fill = GridBagConstraints.NONE
            form.add(JLabel(PcStrings.desktop(label)), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0
            gbc.weighty = if (fillVertical) 1.0 else 0.0
            gbc.fill = if (fillVertical) GridBagConstraints.BOTH else GridBagConstraints.HORIZONTAL
            form.add(comp, gbc)
            row++
        }

        addRow("Abuser:", JLabel(PcAbuseReportLogic.formatOffender(target.abuserName, target.abuserId)))
        addRow("Object:", JLabel(PcAbuseReportLogic.formatObject(target.objectName, target.objectId)))
        addRow("Location:", JLabel(PcAbuseReportLogic.formatLocation(target.regionName, target.position)))
        addRow("Category:", categoryCombo)
        addRow("Summary:", summaryField)
        addRow("Details:", JScrollPane(detailsArea), fillVertical = true)

        gbc.gridx = 0; gbc.gridy = row; gbc.gridwidth = 2; gbc.weightx = 1.0; gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        form.add(attachScreenshotBox, gbc)
        row++

        val capNotice = JLabel("<html><body style='width: 440px'><i>${PcAbuseReportLogic.screenshotCapabilityNotice(screenshotCapAvailable)}</i></body></html>")
        capNotice.foreground = if (screenshotCapAvailable) Color(46, 125, 50) else Color(180, 95, 6)
        gbc.gridy = row
        form.add(capNotice, gbc)
        row++

        validationLabel.foreground = Color(165, 42, 42)
        gbc.gridy = row
        form.add(validationLabel, gbc)

        categoryCombo.addActionListener { updateValidation() }
        summaryField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updateValidation()
            override fun removeUpdate(e: DocumentEvent) = updateValidation()
            override fun changedUpdate(e: DocumentEvent) = updateValidation()
        })

        cancelButton.addActionListener { dispose() }
        submitButton.addActionListener { confirmAndSubmit() }

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 6))
        buttons.add(cancelButton)
        buttons.add(submitButton)

        contentPane = JPanel(BorderLayout(6, 6)).apply {
            add(form, BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }

        updateValidation()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun updateValidation() {
        val cat = categoryCombo.selectedItem as? AbuseReportCategory
        val summary = summaryField.text
        val ok = PcAbuseReportLogic.canSubmit(cat, summary)
        submitButton.isEnabled = ok
        validationLabel.text = PcAbuseReportLogic.validationHint(cat, summary).orEmpty()
    }

    private fun confirmAndSubmit() {
        val category = categoryCombo.selectedItem as? AbuseReportCategory ?: return
        val summary = summaryField.text.trim().take(PcAbuseReportLogic.MAX_SUMMARY_LENGTH)
        val details = detailsArea.text.trim().take(PcAbuseReportLogic.MAX_DETAILS_LENGTH)
        if (!PcAbuseReportLogic.canSubmit(category, summary)) return

        val confirm = JOptionPane.showConfirmDialog(
            this,
            "${PcStrings.desktop("Submit this abuse report to grid governance?")}\n\n" +
                "${PcStrings.desktop("Category:")} ${category.label}\n" +
                "${PcStrings.desktop("Summary:")} $summary",
            PcStrings.desktop("Confirm Abuse Report"),
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (confirm != JOptionPane.YES_OPTION) return

        val screenshotBytes = if (attachScreenshotBox.isEnabled && attachScreenshotBox.isSelected) {
            runCatching { captureScreenshotJ2k?.invoke() }.getOrNull()
        } else {
            null
        }

        val request = AbuseReportRequest(
            category = category,
            summary = summary,
            details = details,
            abuserId = target.abuserId,
            abuserName = target.abuserName,
            objectId = target.objectId,
            objectName = target.objectName,
            position = target.position,
            regionName = target.regionName,
            regionId = target.regionId,
            screenshotJ2kBytes = screenshotBytes,
        )

        submitButton.isEnabled = false
        validationLabel.foreground = Color(21, 101, 192)
        validationLabel.text = PcStrings.desktop("Submitting abuse report...")

        onSubmit(request) { result ->
            result.onSuccess { res ->
                JOptionPane.showMessageDialog(
                    this,
                    res.message,
                    PcStrings.desktop("Abuse Report Sent"),
                    JOptionPane.INFORMATION_MESSAGE,
                )
                dispose()
            }.onFailure { err ->
                submitButton.isEnabled = true
                validationLabel.foreground = Color(165, 42, 42)
                validationLabel.text = err.message ?: PcStrings.desktop("Failed to submit abuse report.")
            }
        }
    }
}
