package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.scene.BuyObjectResult
import app.linkpoint.core.scene.ObjectPermissionsField
import app.linkpoint.core.scene.ObjectProperties
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure validation, formatting, and affordability logic for in-world object purchasing
 * (mirroring Android's `ObjectBuySheet.kt`), decoupled from Swing for `SelfTest.kt`.
 */
object PcObjectBuyLogic {
    const val SALE_NOT_FOR_SALE = 0
    const val SALE_ORIGINAL = 1
    const val SALE_COPY = 2
    const val SALE_CONTENTS = 3

    fun saleTypeLabel(saleType: Int): String = when (saleType) {
        SALE_ORIGINAL -> "Original"
        SALE_COPY -> "Copy"
        SALE_CONTENTS -> "Contents"
        else -> "Not for sale"
    }

    fun formatNextOwnerPermissions(nextOwnerMask: Long): String {
        val parts = ArrayList<String>(3)
        parts += if ((nextOwnerMask and ObjectPermissionsField.PERM_MODIFY) != 0L) "Modify" else "No Modify"
        parts += if ((nextOwnerMask and ObjectPermissionsField.PERM_COPY) != 0L) "Copy" else "No Copy"
        parts += if ((nextOwnerMask and ObjectPermissionsField.PERM_TRANSFER) != 0L) "Transfer" else "No Transfer"
        return parts.joinToString(" · ")
    }

    data class PurchaseEvaluation(
        val canBuy: Boolean,
        val saleValid: Boolean,
        val affordable: Boolean,
        val blockingReason: String? = null,
    )

    fun evaluatePurchase(
        saleType: Int,
        salePrice: Int,
        balance: Int?,
    ): PurchaseEvaluation {
        if (saleType !in SALE_ORIGINAL..SALE_CONTENTS) {
            return PurchaseEvaluation(
                canBuy = false,
                saleValid = false,
                affordable = true,
                blockingReason = "This object is not currently for sale.",
            )
        }
        if (salePrice < 0) {
            return PurchaseEvaluation(
                canBuy = false,
                saleValid = false,
                affordable = false,
                blockingReason = "Invalid sale price.",
            )
        }
        if (salePrice > 0 && balance != null && balance < salePrice) {
            return PurchaseEvaluation(
                canBuy = false,
                saleValid = true,
                affordable = false,
                blockingReason = "Insufficient L$ balance (need L$$salePrice, have L$$balance).",
            )
        }
        return PurchaseEvaluation(canBuy = true, saleValid = true, affordable = true, blockingReason = null)
    }

    fun formatContentsLine(item: TaskInventoryItem): String {
        val type = inventoryAssetTypeLabel(item.assetType)
        val perms = formatPermissionMask(item.nextOwnerMask)
        return if (perms.isEmpty()) "${item.name} [$type]" else "${item.name} [$type] ($perms)"
    }
}

/**
 * Desktop modal dialog for safely purchasing an in-world object (`ObjectBuy`, Low 102):
 * loads properties & task inventory, checks live L$ balance, blocks unaffordable purchases,
 * summarizes next-owner permissions, and executes [ViewerSession.buyObjectAsync].
 */
class ObjectBuyDialog(
    owner: Window?,
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val localId: Long,
    private val objectId: Uuid?,
    private val initialProps: ObjectProperties?,
    private val onStatus: (String) -> Unit,
) : JDialog(owner, PcStrings.desktop("Buy Object"), ModalityType.APPLICATION_MODAL) {

    private val nameLabel = JLabel(PcStrings.desktop("Loading object details…"))
    private val saleSummaryLabel = JLabel(PcStrings.desktop("Sale: —"))
    private val balanceLabel = JLabel(PcStrings.desktop("Your balance: —"))
    private val permsLabel = JLabel(PcStrings.desktop("Next-owner permissions: —"))
    private val warningLabel = JLabel("")
    private val contentsModel = DefaultListModel<String>()
    private val contentsList = JList(contentsModel)
    private val buyButton = JButton(PcStrings.desktop("Buy"))
    private val cancelButton = JButton(PcStrings.desktop("Cancel"))

    private var activeProps: ObjectProperties? = initialProps
    private var purchasing = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(460, 420)

        val header = JPanel(GridLayout(0, 1, 4, 4)).apply {
            border = BorderFactory.createEmptyBorder(10, 12, 6, 12)
            nameLabel.font = nameLabel.font.deriveFont(Font.BOLD, 14f)
            warningLabel.foreground = Color(190, 45, 45)
            add(nameLabel)
            add(saleSummaryLabel)
            add(balanceLabel)
            add(permsLabel)
            add(warningLabel)
        }

        val center = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createEmptyBorder(0, 12, 6, 12)
            add(JLabel(PcStrings.desktop("Object Contents Preview:")), BorderLayout.NORTH)
            add(JScrollPane(contentsList), BorderLayout.CENTER)
        }

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
            border = BorderFactory.createEmptyBorder(4, 12, 10, 12)
            add(cancelButton)
            add(buyButton)
        }

        add(header, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        add(buttons, BorderLayout.SOUTH)

        cancelButton.addActionListener { dispose() }
        buyButton.addActionListener { executePurchase() }

        refreshFromState()
        loadLiveDetails()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun refreshFromState() {
        val props = activeProps
        val bal = session.balance.value
        val balText = bal?.let { "L$$it" } ?: "Unknown"
        balanceLabel.text = PcStrings.desktop("Your balance:") + " $balText"

        if (props == null) {
            nameLabel.text = "Object #$localId"
            saleSummaryLabel.text = PcStrings.desktop("Waiting for object sale info…")
            permsLabel.text = PcStrings.desktop("Next-owner permissions: —")
            warningLabel.text = ""
            buyButton.isEnabled = false
            return
        }

        nameLabel.text = props.name.ifBlank { "Object #$localId" }
        val saleLabel = PcObjectBuyLogic.saleTypeLabel(props.saleType)
        saleSummaryLabel.text = "$saleLabel — L$${props.salePrice}"
        permsLabel.text = PcStrings.desktop("Next-owner permissions:") +
            " " + PcObjectBuyLogic.formatNextOwnerPermissions(props.nextOwnerMask)

        val eval = PcObjectBuyLogic.evaluatePurchase(props.saleType, props.salePrice, bal)
        warningLabel.text = eval.blockingReason.orEmpty()
        buyButton.text = if (eval.saleValid) "${PcStrings.desktop("Buy")} (L$${props.salePrice})" else PcStrings.desktop("Buy")
        buyButton.isEnabled = eval.canBuy && !purchasing
    }

    private fun loadLiveDetails() {
        contentsModel.clear()
        contentsModel.addElement(PcStrings.desktop("Loading task inventory…"))
        scope.launch {
            runCatching { session.inspectObject(localId) }
            runCatching { session.requestTaskInventory(localId) }
            val resolvedId = objectId ?: session.scene.get(localId)?.fullId
            if (resolvedId != null) {
                val fetched = runCatching { session.requestObjectProperties(listOf(resolvedId))[resolvedId] }.getOrNull()
                if (fetched != null) {
                    activeProps = fetched
                    SwingUtilities.invokeLater { refreshFromState() }
                }
                for (attempt in 0 until 8) {
                    val items = session.taskInventoryFor(resolvedId)
                    if (items != null) {
                        SwingUtilities.invokeLater { populateContents(items) }
                        return@launch
                    }
                    delay(250L)
                }
            }
            SwingUtilities.invokeLater {
                if (contentsModel.size() == 1 && contentsModel[0] == PcStrings.desktop("Loading task inventory…")) {
                    contentsModel.clear()
                    contentsModel.addElement(PcStrings.desktop("(No contents reported)"))
                }
            }
        }
    }

    private fun populateContents(items: List<TaskInventoryItem>) {
        contentsModel.clear()
        if (items.isEmpty()) {
            contentsModel.addElement(PcStrings.desktop("(Empty)"))
            return
        }
        for (item in items) {
            contentsModel.addElement(PcObjectBuyLogic.formatContentsLine(item))
        }
    }

    private fun executePurchase() {
        val props = activeProps ?: return
        val eval = PcObjectBuyLogic.evaluatePurchase(props.saleType, props.salePrice, session.balance.value)
        if (!eval.canBuy) {
            warningLabel.text = eval.blockingReason.orEmpty()
            return
        }
        purchasing = true
        buyButton.isEnabled = false
        scope.launch {
            val result = runCatching {
                session.buyObjectAsync(
                    localId = localId,
                    saleType = props.saleType,
                    salePrice = props.salePrice,
                    objectName = props.name,
                    objectId = objectId ?: props.fullId,
                )
            }.getOrElse { BuyObjectResult.InvalidSale(it.message ?: "Purchase failed.") }
            SwingUtilities.invokeLater {
                purchasing = false
                when (result) {
                    is BuyObjectResult.Sent -> {
                        onStatus("Purchase sent for ${props.name.ifBlank { "Object #$localId" }} (L$${props.salePrice}).")
                        dispose()
                    }
                    is BuyObjectResult.Disconnected -> {
                        warningLabel.text = PcStrings.desktop("Not connected to a region.")
                        refreshFromState()
                    }
                    is BuyObjectResult.InsufficientBalance -> {
                        warningLabel.text = "Insufficient L$ balance (need L$${result.required}, have L$${result.balance})."
                        refreshFromState()
                    }
                    is BuyObjectResult.InvalidSale -> {
                        warningLabel.text = result.reason
                        refreshFromState()
                    }
                }
            }
        }
    }
}
