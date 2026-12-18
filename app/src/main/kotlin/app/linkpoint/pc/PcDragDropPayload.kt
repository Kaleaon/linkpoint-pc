package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryItem
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import javax.swing.JComponent
import javax.swing.TransferHandler

/**
 * Typed inventory drag-and-drop payload codec (mirroring Android's `CockpitDragAndDrop.kt`)
 * plus Swing [TransferHandler] wiring for dragging inventory objects onto [View3DPanel].
 *
 * Pure encoding/decoding helpers have no Swing dependency so `SelfTest.kt` tests them headlessly.
 */
data class PcInventoryDragPayload(
    val itemId: Uuid,
    val parentId: Uuid,
    val assetType: Int,
    val invType: Int,
    val name: String,
    val assetId: Uuid? = null,
) {
    /** True when this inventory item can be rezzed directly into the 3D scene (Object=6, Mesh=49). */
    val isRezzableInWorld: Boolean
        get() = isRezzableAssetType(assetType)

    fun encode(): String {
        val safeName = name.replace("\t", " ").replace("\n", " ").replace("\r", " ")
        return listOf(
            PAYLOAD_PREFIX,
            itemId.toString(),
            parentId.toString(),
            assetType.toString(),
            invType.toString(),
            assetId?.toString().orEmpty(),
            safeName,
        ).joinToString("\t")
    }

    companion object {
        const val PAYLOAD_PREFIX = "LP_INV_ITEM_V1"
        const val ASSET_OBJECT = 6
        const val ASSET_MESH = 49

        val FLAVOR: DataFlavor = DataFlavor(
            DataFlavor.javaJVMLocalObjectMimeType + ";class=" + PcInventoryDragPayload::class.java.name,
            "Linkpoint Inventory Item",
        )

        fun isRezzableAssetType(assetType: Int): Boolean =
            assetType == ASSET_OBJECT || assetType == ASSET_MESH

        fun fromItem(item: InventoryItem): PcInventoryDragPayload = PcInventoryDragPayload(
            itemId = item.id,
            parentId = item.parentId,
            assetType = item.assetType,
            invType = item.invType,
            name = item.name,
            assetId = item.assetId,
        )

        fun decode(encoded: String): PcInventoryDragPayload? {
            if (!encoded.startsWith(PAYLOAD_PREFIX + "\t")) return null
            val parts = encoded.split("\t", limit = 7)
            if (parts.size < 7) return null
            val itemId = runCatching { Uuid.fromString(parts[1]) }.getOrNull() ?: return null
            val parentId = runCatching { Uuid.fromString(parts[2]) }.getOrNull() ?: return null
            val assetType = parts[3].toIntOrNull() ?: return null
            val invType = parts[4].toIntOrNull() ?: return null
            val assetId = parts[5].takeIf { it.isNotBlank() }?.let { runCatching { Uuid.fromString(it) }.getOrNull() }
            val name = parts[6]
            return PcInventoryDragPayload(itemId, parentId, assetType, invType, name, assetId)
        }
    }
}

/** Swing [Transferable] carrying both a typed [PcInventoryDragPayload] and a UTF-8 fallback string. */
class PcInventoryTransferable(private val payload: PcInventoryDragPayload) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> =
        arrayOf(PcInventoryDragPayload.FLAVOR, DataFlavor.stringFlavor)

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean =
        flavor == PcInventoryDragPayload.FLAVOR || flavor == DataFlavor.stringFlavor

    override fun getTransferData(flavor: DataFlavor): Any = when (flavor) {
        PcInventoryDragPayload.FLAVOR -> payload
        DataFlavor.stringFlavor -> payload.encode()
        else -> throw UnsupportedFlavorException(flavor)
    }
}

/** Export-only Swing [TransferHandler] attached to [InventoryPanel] item list. */
class PcInventoryDragExportHandler(
    private val selectedItemProvider: () -> InventoryItem?,
) : TransferHandler() {
    override fun getSourceActions(c: JComponent): Int = COPY

    override fun createTransferable(c: JComponent): Transferable? {
        val item = selectedItemProvider() ?: return null
        return PcInventoryTransferable(PcInventoryDragPayload.fromItem(item))
    }
}

/** Import-only Swing [TransferHandler] attached to [View3DPanel] for drop-to-rez. */
class PcViewportDropRezHandler(
    private val onDropPayload: (payload: PcInventoryDragPayload, dropX: Int, dropY: Int) -> Boolean,
) : TransferHandler() {

    override fun canImport(support: TransferSupport): Boolean {
        if (!support.isDrop) return false
        return support.isDataFlavorSupported(PcInventoryDragPayload.FLAVOR) ||
            support.isDataFlavorSupported(DataFlavor.stringFlavor)
    }

    override fun importData(support: TransferSupport): Boolean {
        if (!canImport(support)) return false
        val payload = extractPayload(support.transferable) ?: return false
        val pt = support.dropLocation.dropPoint
        return onDropPayload(payload, pt.x, pt.y)
    }

    private fun extractPayload(t: Transferable): PcInventoryDragPayload? = try {
        when {
            t.isDataFlavorSupported(PcInventoryDragPayload.FLAVOR) ->
                t.getTransferData(PcInventoryDragPayload.FLAVOR) as? PcInventoryDragPayload
            t.isDataFlavorSupported(DataFlavor.stringFlavor) ->
                (t.getTransferData(DataFlavor.stringFlavor) as? String)?.let(PcInventoryDragPayload::decode)
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
