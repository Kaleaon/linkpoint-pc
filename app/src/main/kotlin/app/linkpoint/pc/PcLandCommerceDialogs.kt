package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Guarded desktop Swing dialogs for Buy Land and Sell Land workflows,
 * mirroring `BuyLandModal.kt` and `SellLandModal.kt`.
 *
 * All validation delegates to [PcParcelPurchaseValidator] and [PcParcelSaleValidator].
 * Every user-facing Swing label passes through [PcStrings.desktop].
 */

class PcBuyLandDialog(
    owner: Window?,
    private val parcel: PcParcelSnapshot?,
    private val selfId: Uuid?,
    private val currentBalance: Int?,
    private val groups: List<GroupInfo>,
    private val covenant: PcEstateCovenantInfo,
    private val gateway: PcWorldAdminGateway,
    private val onStatus: (String) -> Unit,
    private val guardrailHost: PcSpendGuardrailHost? = null,
) : JDialog(owner, PcStrings.desktop("Buy Land"), ModalityType.APPLICATION_MODAL) {

    private val eligibleGroups = PcParcelPurchaseValidator.eligibleLandGroups(groups)
    private val personalRadio = JRadioButton(PcStrings.desktop("Buy for myself (personal ownership)"), true)
    private val groupRadio = JRadioButton(PcStrings.desktop("Buy for group (requires land-deed power)"))
    private val groupCombo = JComboBox(eligibleGroups.map { "${it.name} (${it.id})" }.toTypedArray())
    private val acceptCovenantCheck = JCheckBox(PcStrings.desktop("I have read and accept the estate covenant"))
    private val guardrailBannerSlot = JPanel(BorderLayout())
    private val validationLabel = JLabel("")
    private val confirmButton = JButton(PcStrings.desktop("Purchase Parcel…"))
    private val cancelButton = JButton(PcStrings.desktop("Cancel"))
    private var guardrailAcknowledged: Boolean = false
    private var activeGuardrailBanner: PcSpendGuardrailBannerPanel? = null

    private val guardrailListener: () -> Unit = {
        SwingUtilities.invokeLater {
            guardrailAcknowledged = false
            refreshValidation()
        }
    }

    internal val confirmButtonForTest: JButton get() = confirmButton
    internal val acceptCovenantCheckForTest: JCheckBox get() = acceptCovenantCheck
    internal val guardrailBannerForTest: PcSpendGuardrailBannerPanel? get() = activeGuardrailBanner

    internal fun submitPurchaseProgrammaticallyForTest(): Boolean =
        executePurchase(requireConfirmPrompt = false)

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(560, 480)
        layout = BorderLayout(10, 10)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val title = JLabel(
                PcStrings.desktopFmt(
                    "Parcel: {0} ({1} m²)",
                    parcel?.name?.ifBlank { "Unnamed Parcel" } ?: "None",
                    PcLandCommerceDefaults.formatWholeNumber(parcel?.areaSqm ?: 0),
                ),
            ).apply {
                font = font.deriveFont(Font.BOLD, font.size + 2f)
            }
            val priceText = if (parcel != null) {
                PcStrings.desktopFmt(
                    "Sale Price: L\${0}  ·  Your Balance: {1}",
                    PcLandCommerceDefaults.formatWholeNumber(parcel.salePrice),
                    currentBalance?.let { "L$${PcLandCommerceDefaults.formatWholeNumber(it)}" } ?: "Unavailable",
                )
            } else {
                PcStrings.desktop("No parcel selected.")
            }
            add(title)
            add(JLabel(priceText))
        }
        add(header, BorderLayout.NORTH)

        val center = JPanel(BorderLayout(8, 8))

        val covenantPanel = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createTitledBorder(
                PcStrings.desktopFmt("Estate Covenant — {0}", covenant.estateName.ifBlank { "Current Estate" }),
            )
            val area = JTextArea(
                if (!covenant.loaded) PcStrings.desktop("Loading estate covenant from simulator…")
                else covenant.covenantText.ifBlank { PcStrings.desktop("No covenant text provided for this estate.") },
            ).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                rows = 8
            }
            add(JScrollPane(area), BorderLayout.CENTER)
            add(acceptCovenantCheck, BorderLayout.SOUTH)
        }
        center.add(covenantPanel, BorderLayout.CENTER)

        val ownershipPanel = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Ownership"))
            val bg = ButtonGroup()
            bg.add(personalRadio)
            bg.add(groupRadio)
            groupRadio.isEnabled = eligibleGroups.isNotEmpty()
            groupCombo.isEnabled = false

            val gc = GridBagConstraints().apply {
                gridx = 0
                gridy = 0
                anchor = GridBagConstraints.WEST
                fill = GridBagConstraints.HORIZONTAL
                weightx = 1.0
                insets = Insets(2, 4, 2, 4)
            }
            add(personalRadio, gc)
            gc.gridy = 1
            add(groupRadio, gc)
            gc.gridy = 2
            add(groupCombo, gc)
        }
        center.add(ownershipPanel, BorderLayout.SOUTH)
        add(center, BorderLayout.CENTER)

        val footer = JPanel(BorderLayout(6, 6)).apply {
            add(guardrailBannerSlot, BorderLayout.NORTH)
            add(validationLabel, BorderLayout.CENTER)
            val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                add(cancelButton)
                add(confirmButton)
            }
            add(btns, BorderLayout.EAST)
        }
        add(footer, BorderLayout.SOUTH)

        personalRadio.addActionListener {
            groupCombo.isEnabled = false
            refreshValidation()
        }
        groupRadio.addActionListener {
            groupCombo.isEnabled = eligibleGroups.isNotEmpty()
            refreshValidation()
        }
        groupCombo.addActionListener { refreshValidation() }
        acceptCovenantCheck.addActionListener { refreshValidation() }
        cancelButton.addActionListener { dispose() }
        confirmButton.addActionListener { submitPurchase() }

        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        guardrailHost?.addListener(guardrailListener)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                guardrailHost?.removeListener(guardrailListener)
            }
        })

        refreshValidation()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun currentGuardrailEvaluation(): PcSpendGuardrailEvaluation? {
        val p = parcel ?: return null
        if (p.salePrice <= 0) return null
        return guardrailHost?.evaluate(
            proposedAmountLinden = p.salePrice,
            targetId = p.ownerId,
            targetName = p.name.ifBlank { "Parcel #${p.localId}" },
        )
    }

    private fun openAdjustGuardrailsDialog() {
        val host = guardrailHost ?: return
        PcSpendGuardrailsConfigDialog(
            owner = this,
            guardrailHost = host,
            onStatus = onStatus,
            onSaved = {
                guardrailAcknowledged = false
                refreshValidation()
            },
        ).isVisible = true
    }

    private fun currentValidation(): PcParcelPurchaseValidationResult {
        val ownership = if (groupRadio.isSelected) PcLandPurchaseOwnership.GROUP else PcLandPurchaseOwnership.PERSONAL
        val group = if (ownership == PcLandPurchaseOwnership.GROUP) eligibleGroups.getOrNull(groupCombo.selectedIndex) else null
        return PcParcelPurchaseValidator.validatePurchase(
            parcel = parcel,
            selfId = selfId,
            currentBalance = currentBalance,
            covenant = covenant,
            covenantAccepted = acceptCovenantCheck.isSelected,
            ownership = ownership,
            selectedGroup = group,
        )
    }

    private fun refreshValidation() {
        val result = currentValidation()
        val guardrailEval = currentGuardrailEvaluation()
        guardrailBannerSlot.removeAll()
        activeGuardrailBanner = null
        if (guardrailEval != null && guardrailEval.hasAlert) {
            val banner = PcSpendGuardrailBannerPanel(
                evaluation = guardrailEval,
                acknowledged = guardrailAcknowledged,
                onAcknowledgmentChanged = { checked ->
                    guardrailAcknowledged = checked
                    confirmButton.isEnabled =
                        result is PcParcelPurchaseValidationResult.Valid &&
                        guardrailEval.canProceed(guardrailAcknowledged)
                },
                onAdjustGuardrails = if (guardrailHost != null) {
                    { openAdjustGuardrailsDialog() }
                } else {
                    null
                },
            )
            activeGuardrailBanner = banner
            guardrailBannerSlot.add(banner, BorderLayout.CENTER)
        }
        guardrailBannerSlot.revalidate()
        guardrailBannerSlot.repaint()

        val guardrailAllows = guardrailEval?.canProceed(guardrailAcknowledged) != false
        confirmButton.isEnabled = result is PcParcelPurchaseValidationResult.Valid && guardrailAllows
        validationLabel.text = when {
            result !is PcParcelPurchaseValidationResult.Valid ->
                PcLandCommerceDefaults.purchaseValidationSummary(result)
            guardrailEval?.isHardBlocked == true ->
                PcStrings.desktop("Blocked by spend guardrails.")
            guardrailEval?.requiresExplicitConfirmation == true && !guardrailAcknowledged ->
                PcStrings.desktop("Check the spend guardrail confirmation box above to enable purchase.")
            else ->
                PcStrings.desktop("Ready to purchase.")
        }
    }

    private fun submitPurchase() {
        executePurchase(requireConfirmPrompt = true)
    }

    private fun executePurchase(requireConfirmPrompt: Boolean): Boolean {
        val valid = currentValidation() as? PcParcelPurchaseValidationResult.Valid ?: return false
        val p = parcel ?: return false
        val guardrailEval = currentGuardrailEvaluation()
        if (guardrailEval != null && guardrailEval.isHardBlocked) {
            val msg = PcLindenSpendGuardrailEvaluator.hardBlockMessage(guardrailEval)
            validationLabel.text = msg
            onStatus(msg)
            refreshValidation()
            return false
        }
        if (requireConfirmPrompt) {
            val choice = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktopFmt(
                    "Confirm purchasing \"{0}\" for L\${1}?",
                    p.name.ifBlank { "Parcel #${p.localId}" },
                    PcLandCommerceDefaults.formatWholeNumber(valid.salePrice),
                ),
                PcStrings.desktop("Confirm Land Purchase"),
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE,
            )
            if (choice != JOptionPane.OK_OPTION) return false
        }
        val finalGuardrailEval = currentGuardrailEvaluation()
        if (finalGuardrailEval != null && finalGuardrailEval.isHardBlocked) {
            val msg = PcLindenSpendGuardrailEvaluator.hardBlockMessage(finalGuardrailEval)
            validationLabel.text = msg
            onStatus(msg)
            refreshValidation()
            return false
        }
        val res = gateway.buyParcel(p.localId, valid.forGroup, valid.groupId, valid.salePrice)
        onStatus(res.message)
        dispose()
        return true
    }
}

class PcSellLandDialog(
    owner: Window?,
    private val parcel: PcParcelSnapshot?,
    private val selfId: Uuid?,
    private val groups: List<GroupInfo>,
    private val isEstateManager: Boolean,
    private val gateway: PcWorldAdminGateway,
    private val onStatus: (String) -> Unit,
) : JDialog(owner, PcStrings.desktop("Sell Land"), ModalityType.APPLICATION_MODAL) {

    private val priceField = JTextField(if (parcel?.isForSale == true) parcel.salePrice.toString() else "", 14)
    private val anyoneRadio = JRadioButton(PcStrings.desktop("Sell to anyone"), parcel?.authBuyerId == null)
    private val specificRadio = JRadioButton(PcStrings.desktop("Sell to specific resident"), parcel?.authBuyerId != null)
    private val buyerUuidField = JTextField(parcel?.authBuyerId?.toString().orEmpty(), 34)
    private val warningLabel = JLabel("")
    private val submitButton = JButton(PcStrings.desktop("Set Land For Sale"))
    private val cancelSaleButton = JButton(PcStrings.desktop("Cancel Sale"))
    private val closeButton = JButton(PcStrings.desktop("Close"))

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(520, 320)
        layout = BorderLayout(10, 10)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        val form = JPanel(GridBagLayout())
        val gc = GridBagConstraints().apply {
            insets = Insets(4, 4, 4, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }

        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0.0
        form.add(JLabel(PcStrings.desktop("Parcel:")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        form.add(JLabel(parcel?.name?.ifBlank { "Parcel #${parcel.localId}" } ?: PcStrings.desktop("None")), gc)

        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0.0
        form.add(JLabel(PcStrings.desktop("Sale Price (L$):")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        form.add(priceField, gc)

        val bg = ButtonGroup()
        bg.add(anyoneRadio)
        bg.add(specificRadio)
        gc.gridx = 0; gc.gridy = 2; gc.gridwidth = 2
        form.add(anyoneRadio, gc)
        gc.gridy = 3
        form.add(specificRadio, gc)

        gc.gridwidth = 1
        gc.gridx = 0; gc.gridy = 4; gc.weightx = 0.0
        form.add(JLabel(PcStrings.desktop("Authorized Buyer UUID:")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        form.add(buyerUuidField, gc)

        gc.gridx = 0; gc.gridy = 5; gc.gridwidth = 2
        form.add(warningLabel, gc)

        add(form, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            if (parcel?.isForSale == true) {
                add(cancelSaleButton)
            }
            add(closeButton)
            add(submitButton)
        }
        add(buttons, BorderLayout.SOUTH)

        val docListener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = refreshValidation()
            override fun removeUpdate(e: DocumentEvent?) = refreshValidation()
            override fun changedUpdate(e: DocumentEvent?) = refreshValidation()
        }
        priceField.document.addDocumentListener(docListener)
        buyerUuidField.document.addDocumentListener(docListener)
        anyoneRadio.addActionListener { refreshValidation() }
        specificRadio.addActionListener { refreshValidation() }
        closeButton.addActionListener { dispose() }
        submitButton.addActionListener { submitSale(forSale = true) }
        cancelSaleButton.addActionListener { submitSale(forSale = false) }

        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        refreshValidation()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun currentValidation(forSale: Boolean = true): PcParcelSaleValidationResult {
        val parsedPrice = PcParcelSaleValidator.parseSalePrice(priceField.text)
        val buyerId = PcParcelSaleValidator.parseBuyerUuid(buyerUuidField.text)
        return PcParcelSaleValidator.validateSale(
            parcel = parcel,
            selfId = selfId,
            groups = groups,
            forSale = forSale,
            salePrice = parsedPrice,
            specificBuyer = specificRadio.isSelected,
            authBuyerId = buyerId,
            isEstateManager = isEstateManager,
        )
    }

    private fun refreshValidation() {
        buyerUuidField.isEnabled = specificRadio.isSelected
        val result = currentValidation(forSale = true)
        submitButton.isEnabled = result is PcParcelSaleValidationResult.Valid
        cancelSaleButton.isEnabled = currentValidation(forSale = false) is PcParcelSaleValidationResult.Valid
        warningLabel.text = when (result) {
            is PcParcelSaleValidationResult.Valid ->
                if (result.isFreePublicSale) {
                    PcStrings.desktop("Warning: listing for L$0 to Anyone lets any resident claim this parcel immediately.")
                } else {
                    PcStrings.desktop("Sale settings valid.")
                }
            else -> PcLandCommerceDefaults.saleValidationSummary(result)
        }
    }

    private fun submitSale(forSale: Boolean) {
        val valid = currentValidation(forSale) as? PcParcelSaleValidationResult.Valid ?: return
        val p = parcel ?: return
        if (forSale && valid.isFreePublicSale) {
            val confirm = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktop("List this parcel for L$0 to Anyone? Any resident will be able to claim it."),
                PcStrings.desktop("Confirm Free Public Land Sale"),
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE,
            )
            if (confirm != JOptionPane.OK_OPTION) return
        }
        val res = gateway.setParcelSale(p.localId, forSale, valid.salePrice, valid.authBuyerId)
        onStatus(res.message)
        dispose()
    }
}
