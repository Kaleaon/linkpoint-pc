package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Inventory shopping tools (mirror cycle 342 — Android a60b1d1c
 * "feat(viewer): add new UI layout packs and movement preferences",
 * remote Linkpoint-Android head d7557524; the fifth bounded piece of
 * the rest of a60b1d1c after theme data c337, movement prefs c338,
 * D261 AO c339, ChatLogStore c340, SavedAccountProfiles c341).
 *
 * Android sources, blob-verified against a60b1d1c via the Git Database
 * API this cycle (do not trust the brief alone):
 * - `ui/InventoryShoppingToolsUi.kt` blob e9572564 (608 lines): three
 *   composables — InventoryTexturePreviewDialog (zoomable J2K texture
 *   preview, assetType == 0), NotecardEditorDialog (create/edit via
 *   CreateInventoryItem + two-step UpdateNotecardAgentInventory cap
 *   upload), InventoryUnpackStatusBanner (Working/Done/Error/Idle
 *   banner over `host.unpackProgress`).
 * - `ui/InventoryActionLogic.kt` blob 0f92479c (+6/-2): adds
 *   OPEN_TEXTURE_PREVIEW to the primary-tap decision, ASSET_TEXTURE
 *   = 0 and ASSET_ANIMATION = 20 as named constants; texture taps
 *   open the preview, everything else keeps its old decision.
 * - `ViewerHost.kt` blob a5451036: UnpackProgressState (Idle /
 *   Working(itemName, stepLabel) / Done(itemName, summary) /
 *   Error(itemName, reason)), `unpackProgress` StateFlow,
 *   `unpackBoxItem(item)` (rez in front of avatar → poll the scene
 *   16×300 ms for the new root object → inspect + request task
 *   inventory → poll 14×350 ms for contents → create a folder named
 *   after the box → copy each entry 60 ms apart → delete the temp
 *   box + refresh the folder → Done; empty contents deletes the box
 *   and reports the touch-to-unpack hint), `dismissUnpackProgress`.
 * - `core/ViewerSession.kt` blob f43ea556 (+298): the session side —
 *   `saveNotecardText` (UpdateNotecardAgentInventory two-step cap
 *   upload, NotecardParser.encodeLindenNotecard), `createNotecardAsync`
 *   (CreateInventoryItem + saveNotecardText), `copyTaskInventoryToFolder`.
 * - `ui/InfoScreens.kt` blob c4caaec8: wiring — the banner sits at
 *   the top of the Inventory tab; the action sheet gains "Unpack Box
 *   (Rez & Copy Contents)" for objects; texture taps open the preview
 *   dialog; the notecard editor opens as a modal.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose UI):
 * - The bridge already had the inventory label table
 *   (`inventoryAssetTypeLabel`, Inventory.kt — 0 Texture … 20
 *   Animation … 57 Material), so no label changes were needed: this
 *   file adds only what was missing — the named asset-type constants
 *   and the primary-tap decision ([PcInventoryActionLogic]).
 * - The unpack flow is [PcUnpackFlow], a suspend step machine over a
 *   [PcUnpackSession] interface, with Android's step labels, poll
 *   counts, delays, copy spacing and error strings verbatim. The
 *   bridge adapter ([PcUnpackSessionAdapter]) maps what linkpoint-base
 *   already has (scene snapshot, selfId, create/fetch inventory
 *   folder, ObjectProperties request) and throws
 *   [PcUnpackSurfaceMissing] for what it does not — so tapping
 *   "Unpack Box" today reports the honest missing-surface error in
 *   the banner instead of pretending to unpack. The flow itself is
 *   fully exercised in SelfTest against a fake session.
 * - The texture preview is [textureDataToArgbPixels] (Android's
 *   bottom-up RGBA8 → upright ARGB flip, verbatim, minus Bitmap)
 *   + [PcTextureZoom] (1x/2x/4x presets, 1..4 clamp, ±360 pan clamp)
 *   + [textureInfoLine]; the Swing dialog lives in
 *   PcTexturePreviewDialog.kt and fetches through the bridge's
 *   TextureFetcher (GetTexture cap), which the Android host's
 *   `textures.awaitTexture` has no bridge equivalent for — the
 *   dialog polls `peek()`/`failure()` instead of awaiting.
 * - The notecard editor is [PcNotecardEditorState] (Create/Edit
 *   modes, title/body, UTF-8 byte count, dirty/canSave rules
 *   verbatim). Its SAVE path is base-owed (see below): no dialog is
 *   wired in this chunk, so no Save button exists that would pretend
 *   to save.
 * - WinUI 3 position: no second UI is built in this chunk. This file
 *   + the InventoryPanel wiring (Unpack Box button, unpack banner,
 *   double-click texture preview) are the parity reference the WinUI 3
 *   shell re-expresses (same decisions, same step labels, same banner
 *   states, same zoom presets). UNVERIFIED-ON-WINDOWS until Joe runs
 *   it on his PC.
 *
 * BASE SURFACE OWED (linkpoint-base has none of these; U-67 in flight,
 * base-seed is flag-gated — no base touch this cycle):
 * - rezInventoryItem (in-world RezObject — base has only attachment
 *   rez, Wire Low 395/396), requestTaskInventory / taskInventories,
 *   copyTaskInventoryToFolder, deleteObject (DeRezObject), inspectObject.
 * - saveNotecardText / the UpdateNotecardAgentInventory cap POST
 *   (ViewerSession.http is private; no cap-post helper) +
 *   NotecardParser.encodeLindenNotecard (absent from base entirely).
 * - Base DOES have: createInventoryItem (ViewerSession:4605),
 *   createInventoryFolder / fetchInventoryFolder, scene.snapshot(),
 *   requestObjectProperties, selfId — the adapter uses all of them.
 * Diffs from Android, recorded honestly: (1) the rezzed-object match
 * uses the name via requestObjectProperties (one UDP round-trip per
 * candidate per poll) because the bridge has no objectProperties
 * flow; the owner match uses ObjectProperties.ownerId (base SimObject
 * carries no ownerId). (2) The poll loops break early once the object
 * / contents are found; Android's `repeat` runs the full 16/14 polls
 * either way — same result, less waiting.
 *
 * Nothing here touches linkpoint-base.
 */

/**
 * The asset-type constants + primary-tap decision from Android's
 * InventoryActionLogic (blob 0f92479c), verbatim.
 */
object PcInventoryActionLogic {
    const val ASSET_TEXTURE = 0
    const val ASSET_LANDMARK = 3
    const val ASSET_CLOTHING = 5
    const val ASSET_OBJECT = 6
    const val ASSET_NOTECARD = 7
    const val ASSET_BODY_PART = 13
    const val ASSET_ANIMATION = 20
    const val ASSET_GESTURE = 21

    enum class PcInventoryPrimaryTapDecision {
        OPEN_LANDMARK_TELEPORT_CONFIRM,
        OPEN_NOTECARD_READER,
        OPEN_TEXTURE_PREVIEW,
        OPEN_ACTION_SHEET,
    }

    fun primaryTapDecision(item: InventoryItem): PcInventoryPrimaryTapDecision =
        when (item.assetType) {
            ASSET_LANDMARK -> PcInventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM
            ASSET_NOTECARD -> PcInventoryPrimaryTapDecision.OPEN_NOTECARD_READER
            ASSET_TEXTURE -> PcInventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW
            else -> PcInventoryPrimaryTapDecision.OPEN_ACTION_SHEET
        }

    /** Android's action sheet offers "Unpack Box" only for objects. */
    fun isUnpackable(item: InventoryItem): Boolean = item.assetType == ASSET_OBJECT
}

/**
 * Progress state for the boxed-object Quick Unpacker flow — Android's
 * UnpackProgressState (ViewerHost.kt blob a5451036), verbatim.
 */
sealed class PcUnpackProgressState {
    data object Idle : PcUnpackProgressState()
    data class Working(val itemName: String, val stepLabel: String) : PcUnpackProgressState()
    data class Done(val itemName: String, val summary: String) : PcUnpackProgressState()
    data class Error(val itemName: String, val reason: String) : PcUnpackProgressState()
}

/** One entry of a rezzed object's task inventory (Android core's TaskInventoryItem). */
data class PcTaskInventoryItem(val itemId: Uuid, val name: String)

/** The name + owner of a scene object, via requestObjectProperties. */
data class PcObjectProps(val name: String, val ownerId: Uuid)

/**
 * Thrown by [PcUnpackSessionAdapter] for the session calls
 * linkpoint-base does not have yet. The flow turns it into an
 * honest [PcUnpackProgressState.Error], never a silent success.
 */
class PcUnpackSurfaceMissing(feature: String) : IllegalStateException(
    "Unpacking needs the base $feature surface, which linkpoint-base does not have yet " +
        "(mirror cycle 342 — see PcInventoryShoppingTools.kt).",
)

/** The session calls the unpack flow needs, in Android's terms. */
interface PcUnpackSession {
    val connected: Boolean
    val selfId: Uuid?
    fun sceneSnapshot(): List<SimObject>
    suspend fun objectProps(fullId: Uuid): PcObjectProps?
    suspend fun rezInventoryItem(item: InventoryItem)
    suspend fun inspectObject(localId: Long)
    suspend fun requestTaskInventory(localId: Long)
    fun taskInventory(fullId: Uuid): List<PcTaskInventoryItem>
    suspend fun createInventoryFolder(parentId: Uuid, name: String): Uuid
    suspend fun copyTaskInventoryToFolder(localId: Long, folderId: Uuid, itemId: Uuid)
    suspend fun deleteObject(localId: Long)
    suspend fun fetchInventoryFolder(folderId: Uuid)
}

/**
 * The Quick Unpacker step machine — Android's `ViewerHost.unpackBoxItem`
 * (blob a5451036) as a suspend function over [PcUnpackSession], with
 * Android's step labels, poll counts, delays and error strings
 * verbatim. [delayMs] is injectable so tests drive the polls with no
 * real waiting; production passes real [delay].
 */
object PcUnpackFlow {
    suspend fun run(
        item: InventoryItem,
        session: PcUnpackSession,
        emit: (PcUnpackProgressState) -> Unit,
        delayMs: suspend (Long) -> Unit = { delay(it) },
    ): PcUnpackProgressState {
        if (!session.connected) {
            val err = PcUnpackProgressState.Error(item.name, "Not connected to a region.")
            emit(err)
            return err
        }
        val boxName = item.name.ifBlank { "Unpacked Item" }
        fun fail(reason: String): PcUnpackProgressState.Error {
            val err = PcUnpackProgressState.Error(boxName, reason)
            emit(err)
            return err
        }
        var rezzedForCleanup: SimObject? = null
        try {
            emit(PcUnpackProgressState.Working(boxName, "Rezzing box in front of avatar…"))
            val beforeLocalIds = session.sceneSnapshot().map { it.localId }.toSet()
            val selfId = session.selfId
            session.rezInventoryItem(item)

            var rezzedObj: SimObject? = null
            var rezAttempts = 0
            while (rezAttempts++ < 16) {
                delayMs(300L)
                val candidates = session.sceneSnapshot().filter { obj ->
                    obj.localId !in beforeLocalIds && !obj.isAvatar && obj.parentId == 0L
                }
                var match: SimObject? = null
                for (obj in candidates) {
                    val props = obj.fullId?.let { runCatching { session.objectProps(it) }.getOrNull() }
                    if ((props?.name?.equals(boxName, ignoreCase = true) == true) ||
                        (selfId != null && props?.ownerId == selfId)
                    ) {
                        match = obj
                        break
                    }
                }
                rezzedObj = match ?: candidates.firstOrNull()
                if (rezzedObj != null) break
            }

            val targetObj = rezzedObj
            if (targetObj == null) {
                return fail(
                    "Box did not rez here. Check that this parcel allows building/rezzing, " +
                        "or move to a sandbox.",
                )
            }
            rezzedForCleanup = targetObj

            emit(PcUnpackProgressState.Working(boxName, "Reading contents inside box…"))
            session.inspectObject(targetObj.localId)
            session.requestTaskInventory(targetObj.localId)

            val objId = targetObj.fullId
            var contents = emptyList<PcTaskInventoryItem>()
            var fetchAttempts = 0
            while (fetchAttempts++ < 14) {
                delayMs(350L)
                if (objId != null) {
                    val fetched = session.taskInventory(objId)
                    if (fetched.isNotEmpty()) {
                        contents = fetched
                        break
                    }
                }
            }

            if (contents.isEmpty()) {
                runCatching { session.deleteObject(targetObj.localId) }
                rezzedForCleanup = null
                return fail(
                    "No copyable items were found inside \"$boxName\" (it may use a " +
                        "touch-to-unpack script — try wearing or touching it in-world).",
                )
            }

            emit(
                PcUnpackProgressState.Working(
                    boxName,
                    "Creating folder & copying ${contents.size} items…",
                ),
            )
            val parentId = item.parentId
            val destFolderId = runCatching {
                session.createInventoryFolder(parentId, boxName)
            }.getOrElse { parentId }

            var copied = 0
            for (entry in contents) {
                session.copyTaskInventoryToFolder(targetObj.localId, destFolderId, entry.itemId)
                copied++
                delayMs(60L)
            }

            emit(PcUnpackProgressState.Working(boxName, "Cleaning up temporary box…"))
            delayMs(350L)
            runCatching { session.deleteObject(targetObj.localId) }
            rezzedForCleanup = null
            runCatching { session.fetchInventoryFolder(destFolderId) }

            val done = PcUnpackProgressState.Done(
                boxName,
                "Copied $copied item${if (copied == 1) "" else "s"} into \"$boxName\".",
            )
            emit(done)
            return done
        } catch (e: CancellationException) {
            rezzedForCleanup?.let { obj -> runCatching { session.deleteObject(obj.localId) } }
            throw e
        } catch (e: Exception) {
            rezzedForCleanup?.let { obj -> runCatching { session.deleteObject(obj.localId) } }
            val err = PcUnpackProgressState.Error(boxName, e.message ?: "Unpacking failed.")
            emit(err)
            return err
        }
    }
}

/**
 * Bridge-side owner of the unpack progress state, mirroring Android's
 * `ViewerHost.unpackProgress` StateFlow + `unpackBoxItem` /
 * `dismissUnpackProgress`. Listeners run on whatever thread the flow
 * emits on — the panel marshals to the EDT.
 */
class PcUnpackHost(
    private val scope: CoroutineScope,
    private val session: PcUnpackSession,
) {
    @Volatile
    var state: PcUnpackProgressState = PcUnpackProgressState.Idle
        private set

    private val listeners = mutableListOf<(PcUnpackProgressState) -> Unit>()

    fun addListener(listener: (PcUnpackProgressState) -> Unit) {
        synchronized(listeners) { listeners += listener }
    }

    fun dismiss() {
        setState(PcUnpackProgressState.Idle)
    }

    fun unpackBoxItem(item: InventoryItem) {
        scope.launch {
            PcUnpackFlow.run(item, session, ::setState)
        }
    }

    private fun setState(next: PcUnpackProgressState) {
        state = next
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it(next) }
    }
}

/**
 * [PcUnpackSession] over the bridge's [ViewerSession] and [PcUnpackProtocol]:
 * wires all five unpack surfaces (`rezInventoryItem`, `inspectObject`,
 * `requestTaskInventory` / `taskInventory`, `copyTaskInventoryToFolder`,
 * `deleteObject`) so [PcUnpackFlow] runs end to end.
 */
class PcUnpackSessionAdapter(
    private val session: ViewerSession,
    sessionIdProvider: () -> Uuid? = { null },
    scope: CoroutineScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
) : PcUnpackSession {
    private val protocol = PcUnpackProtocol(session, sessionIdProvider, scope)

    override val connected: Boolean
        get() = session.state.value == ConnectionState.CONNECTED
    override val selfId: Uuid?
        get() = session.selfId

    override fun sceneSnapshot(): List<SimObject> = session.scene.snapshot()

    override suspend fun objectProps(fullId: Uuid): PcObjectProps? {
        val props = session.requestObjectProperties(listOf(fullId))[fullId] ?: return null
        return PcObjectProps(props.name, props.ownerId)
    }

    override suspend fun rezInventoryItem(item: InventoryItem) {
        protocol.rezInventoryItem(item)
    }

    override suspend fun inspectObject(localId: Long) {
        protocol.inspectObject(localId)
    }

    override suspend fun requestTaskInventory(localId: Long) {
        protocol.requestTaskInventory(localId)
    }

    override fun taskInventory(fullId: Uuid): List<PcTaskInventoryItem> =
        protocol.taskInventory(fullId)

    override suspend fun createInventoryFolder(parentId: Uuid, name: String): Uuid =
        session.createInventoryFolder(parentId, name)

    override suspend fun copyTaskInventoryToFolder(localId: Long, folderId: Uuid, itemId: Uuid) {
        protocol.copyTaskInventoryToFolder(localId, folderId, itemId)
    }

    override suspend fun deleteObject(localId: Long) {
        protocol.deleteObject(localId)
    }

    override suspend fun fetchInventoryFolder(folderId: Uuid) {
        session.fetchInventoryFolder(folderId)
    }
}

/**
 * Converts a bottom-up RGBA8 [TextureData] mip level 0 into an upright
 * ARGB pixel array — Android's `textureDataToImageBitmap`
 * (InventoryShoppingToolsUi.kt blob e9572564), verbatim, minus Bitmap.
 * Null when the buffer is missing or too small for the declared size.
 */
fun textureDataToArgbPixels(data: TextureData): IntArray? {
    val w = data.width
    val h = data.height
    val rgba = data.levels.firstOrNull() ?: return null
    if (w <= 0 || h <= 0 || rgba.size < w * h * 4) return null
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        // TextureData stores row 0 at the bottom (SL v = 0); flip vertically for display.
        val srcRow = h - 1 - y
        val srcBase = srcRow * w * 4
        val dstBase = y * w
        for (x in 0 until w) {
            val s = srcBase + x * 4
            val r = rgba[s].toInt() and 0xFF
            val g = rgba[s + 1].toInt() and 0xFF
            val b = rgba[s + 2].toInt() and 0xFF
            val a = rgba[s + 3].toInt() and 0xFF
            pixels[dstBase + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return pixels
}

/** The "`${w} × ${h}px · RGBA (alpha)` / `RGB opaque`" line under the preview. */
fun textureInfoLine(width: Int, height: Int, hasAlpha: Boolean): String =
    "$width × $height" + "px · " + if (hasAlpha) "RGBA (alpha)" else "RGB opaque"

/**
 * Zoom/pan state for the texture preview — Android's pinch/pan gesture
 * block (blob e9572564), verbatim: zoom clamps to 1..4, pan clamps to
 * ±360, pan resets when zoom returns to (about) 1x.
 */
class PcTextureZoom {
    var zoom: Float = 1f
        private set
    var panX: Float = 0f
        private set
    var panY: Float = 0f
        private set

    fun applyPreset(preset: Float) {
        zoom = preset.coerceIn(1f, 4f)
        if (preset == 1f) {
            panX = 0f
            panY = 0f
        }
    }

    fun applyGesture(zoomChange: Float, panDx: Float, panDy: Float) {
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 4f)
        zoom = nextZoom
        if (nextZoom <= 1.01f) {
            panX = 0f
            panY = 0f
        } else {
            panX = (panX + panDx).coerceIn(-360f, 360f)
            panY = (panY + panDy).coerceIn(-360f, 360f)
        }
    }
}

/**
 * Mode for the notecard editor — Android's NotecardEditMode
 * (blob e9572564), verbatim.
 */
sealed interface PcNotecardEditMode {
    data class Create(val folderId: Uuid) : PcNotecardEditMode
    data class Edit(val item: InventoryItem, val initialText: String) : PcNotecardEditMode
}

/**
 * Editor state for the notecard editor — Android's NotecardEditorDialog
 * locals (blob e9572564), verbatim: title defaults to "New Notecard"
 * on create and the item name on edit; byte count is UTF-8; dirty is
 * "create, or body changed"; create can save only with a non-blank
 * title. The SAVE path itself is base-owed (UpdateNotecardAgentInventory
 * cap POST + NotecardParser.encodeLindenNotecard — neither in base),
 * so this state ships with no dialog wired to it yet.
 */
class PcNotecardEditorState(val mode: PcNotecardEditMode) {
    val isCreate: Boolean get() = mode is PcNotecardEditMode.Create

    val initialBody: String
        get() = when (mode) {
            is PcNotecardEditMode.Create -> ""
            is PcNotecardEditMode.Edit -> mode.initialText
        }

    var title: String = when (mode) {
        is PcNotecardEditMode.Create -> "New Notecard"
        is PcNotecardEditMode.Edit -> mode.item.name
    }

    var body: String = initialBody

    var saving: Boolean = false

    var error: String? = null

    val byteCount: Int get() = body.toByteArray(Charsets.UTF_8).size

    val isDirty: Boolean get() = isCreate || body != initialBody

    val canSave: Boolean get() = !saving && (!isCreate || title.isNotBlank())
}
