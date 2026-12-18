package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import javax.imageio.ImageIO
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Bridge port of the Android trunk's Local Asset Upload Studio
 * (`ui/MeshUploadDialog.kt` + `ui/AssetUploadPreviewCards.kt`, Android
 * 6bb511b5, mirror cycle 121) as a Swing panel — the parity reference for
 * the WinUI 3 shell (see mirror120-windows-spec.md §5). No second upload
 * UI is built.
 *
 * State machine (trunk §8): kind picker (6 kinds) → file pick
 * (`JFileChooser` replaces the Android document/photo pickers; `.glb`
 * save via save dialog replaces `CreateDocument("model/gltf-binary")`)
 * → per-kind inspection → Collada convert → upload dispatch. Receipts /
 * preview cards are the panel's receipts list + inspection summary (no
 * separate preview-cards file — the Swing panel renders them inline).
 *
 * HONEST LIMITS, stated on the panel, not hidden:
 * - Grid upload is DISABLED in the bridge: the session is
 *   [UnavailablePcAssetUploadSession] (base has no upload verbs yet,
 *   O-C120-BASE), so `hasUploadCapability()` is false and the Upload
 *   button never enables. Conversion, inspection, and local `.glb` save
 *   work offline. The live upload leg is Joe-gated.
 * - Image dimensions come from `ImageIO` (PNG/JPEG); WebP/TGA/J2K report
 *   0×0 here — the format label still comes from the header magic.
 * - No folder picker: the bridge tab passes no `initialFolderId`, so the
 *   target is always the kind's default folder (the "Current Folder"
 *   toggle is disabled, not faked).
 * - Live OpenSim proof unattempted. UNVERIFIED-ON-WINDOWS until Joe runs it.
 */
data class PcUploadedAssetReceipt(
    val kind: UploadAssetKind,
    val name: String,
    val assetId: UUID,
    val convertedFromCollada: Boolean,
)

/** Details presented in the modal L$ fee confirmation dialog before paid uploads. */
data class PcUploadFeePrompt(
    val assetName: String,
    val kind: UploadAssetKind,
    val targetFolderName: String,
    val expectedCostLinden: Int,
    val currentBalanceLinden: Int?,
)

/** Mutable screen state for the upload studio; the panel renders it. */
class PcAssetUploadState(
    private val session: PcAssetUploadSession,
    private val scope: CoroutineScope,
    private val gltfCache: PcDiskByteCache?,
    private val capabilityStatusProvider: () -> PcUploadCapabilityStatus = {
        when {
            session is DesktopCapabilityAssetUploadSession -> session.capabilityStatus()
            session.hasUploadCapability() -> PcUploadCapabilityStatus.READY
            else -> PcUploadCapabilityStatus.CAPABILITY_UNAVAILABLE
        }
    },
    private val foldersProvider: (defaultFolderLabel: String) -> List<PcUploadFolderOption> = { defaultLabel ->
        listOf(PcUploadFolderOption(null, "Default ($defaultLabel)"))
    },
    private val balanceProvider: () -> Int? = { null },
    private val confirmPaidUpload: (PcUploadFeePrompt) -> Boolean = { true },
    private val onChanged: () -> Unit = {},
) {
    var kind: UploadAssetKind = UploadAssetKind.MESH
    var fileName: String = ""
    var assetName: String = ""
    var assetDesc: String = "Uploaded from Linkpoint"
    var rawBytes: ByteArray? = null
    var colladaOptions: PcColladaToGltfOptions = PcColladaToGltfOptions()
    var meshStage: MeshConversionStage = MeshConversionStage.NO_FILE
    var inspection: AssetInspection? = null
    var imageWidthPx: Int = 0
    var imageHeightPx: Int = 0
    var parseError: String? = null
    var statusNotice: String? = null
    var permModify: Boolean = true
    var permCopy: Boolean = true
    var permTransfer: Boolean = true
    var useCurrentFolder: Boolean = false
    var initialFolderId: UUID? = null
    var selectedFolderId: UUID? = null
    var selectedFolderLabel: String? = null
    var uploading: Boolean = false
    var uploadError: String? = null
    var receipts: List<PcUploadedAssetReceipt> = emptyList()

    val defaultFolderLabel: String
        get() = if (kind == UploadAssetKind.TEXT && (inspection as? AssetInspection.Text)?.isLslScript == true) {
            "Scripts"
        } else {
            kind.defaultFolderLabel
        }

    val targetFolderId: UUID?
        get() = selectedFolderId ?: if (useCurrentFolder) initialFolderId else null

    val targetFolderName: String
        get() = selectedFolderLabel?.takeIf { selectedFolderId != null } ?: defaultFolderLabel

    val hasUploadCap: Boolean get() = session.hasUploadCapability()
    val capabilityStatus: PcUploadCapabilityStatus get() = capabilityStatusProvider()
    val currentBalanceLinden: Int? get() = balanceProvider()

    fun folderOptions(): List<PcUploadFolderOption> = foldersProvider(defaultFolderLabel)

    fun selectFolder(option: PcUploadFolderOption?) {
        if (option == null || option.folderId == null) {
            selectedFolderId = null
            selectedFolderLabel = null
        } else {
            selectedFolderId = option.folderId
            selectedFolderLabel = option.label
        }
        onChanged()
    }

    fun refreshSessionState() {
        val options = folderOptions()
        val currentId = selectedFolderId
        if (currentId != null) {
            val match = options.firstOrNull { it.folderId == currentId }
            if (match != null) {
                selectedFolderLabel = match.label
            } else {
                selectedFolderId = null
                selectedFolderLabel = null
            }
        }
        onChanged()
    }

    val payloadReady: Boolean
        get() = PcAssetUploadLogic.isReadyForGridUpload(kind, meshStage, inspection, rawBytes, parseError)

    fun nextOwnerMask(): Int =
        PcAssetUploadLogic.nextOwnerPermissionsMask(permModify, permCopy, permTransfer)

    /** Upload button label, trunk §8 (T-C120-6: the pending label is instructional — the button stays disabled). */
    fun uploadButtonLabel(): String = when {
        kind == UploadAssetKind.MESH && meshStage == MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION ->
            "Convert .dae to glTF Before Upload"
        kind == UploadAssetKind.MESH && meshStage == MeshConversionStage.CONVERTING_COLLADA_TO_GLTF ->
            "Converting Collada → glTF 2.0…"
        kind == UploadAssetKind.MESH && (inspection as? AssetInspection.Mesh)?.isColladaSource == true ->
            "Upload Converted Mesh to Grid (L$10)"
        kind.expectedUploadCostLinden > 0 ->
            "Upload ${kind.shortLabel} to Grid (L$${kind.expectedUploadCostLinden})"
        else -> "Upload ${kind.shortLabel} to Grid (Free)"
    }

    /** Dynamic capability status notice reflecting live session readiness. */
    fun capabilityLine(): String = when (capabilityStatus) {
        PcUploadCapabilityStatus.READY -> {
            val balSuffix = currentBalanceLinden?.let { " · Balance: L$$it" }.orEmpty()
            "Grid Ready · NewFileAgentInventory active · Target: $targetFolderName$balSuffix"
        }
        PcUploadCapabilityStatus.DISCONNECTED ->
            "Disconnected from grid — offline inspection, .dae → glTF 2.0 conversion, and local .glb save are available."
        PcUploadCapabilityStatus.CAPABILITY_UNAVAILABLE ->
            "Grid upload unavailable — this region does not advertise NewFileAgentInventory. Offline inspection, .dae → glTF 2.0 conversion, and local .glb save still work."
    }

    fun ingestFile(file: File, preferredKind: UploadAssetKind? = null) {
        parseError = null
        uploadError = null
        statusNotice = null
        onChanged()
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { file.readBytes() }.getOrNull() ?: ByteArray(0)
            }
            if (bytes.isEmpty()) {
                parseError = "Selected file is empty or unreadable."
                rawBytes = null
                inspection = null
                imageWidthPx = 0
                imageHeightPx = 0
                meshStage = MeshConversionStage.NO_FILE
                onChanged()
                return@launch
            }
            val pickedName = file.name
            fileName = pickedName
            assetName = pickedName.substringBeforeLast('.').ifBlank { pickedName }.take(63)
            rawBytes = bytes
            imageWidthPx = 0
            imageHeightPx = 0
            val resolvedKind = if (preferredKind == UploadAssetKind.IMAGE) {
                UploadAssetKind.IMAGE
            } else {
                PcAssetUploadLogic.detectKind(pickedName, bytes, kind)
            }
            kind = resolvedKind
            when (resolvedKind) {
                UploadAssetKind.MESH -> {
                    if (PcAssetUploadLogic.isColladaSource(pickedName, bytes)) {
                        meshStage = MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION
                        onChanged()
                        runColladaConversion(bytes, pickedName, colladaOptions)
                    } else {
                        meshStage = MeshConversionStage.CONVERTING_COLLADA_TO_GLTF
                        onChanged()
                        val result = withContext(Dispatchers.Default) {
                            runCatching { PcAssetUploadLogic.prepareDirectGltfMesh(bytes, pickedName) }
                        }
                        result.onSuccess { mesh ->
                            inspection = mesh
                            meshStage = MeshConversionStage.DIRECT_GLTF_READY
                            statusNotice = "Validated glTF 2.0 mesh (${mesh.parsedModel.totalTriangles} triangles)."
                        }.onFailure { err ->
                            inspection = null
                            meshStage = MeshConversionStage.CONVERSION_FAILED
                            parseError = err.message ?: "Failed to parse glTF 3D model."
                        }
                        onChanged()
                    }
                }
                UploadAssetKind.IMAGE -> {
                    meshStage = MeshConversionStage.NO_FILE
                    val (w, h) = withContext(Dispatchers.Default) {
                        runCatching {
                            ImageIO.read(ByteArrayInputStream(bytes))?.let { it.width to it.height }
                        }.getOrNull() ?: (0 to 0)
                    }
                    imageWidthPx = w
                    imageHeightPx = h
                    inspection = PcAssetUploadLogic.inspectImage(bytes, pickedName, w, h)
                    onChanged()
                }
                UploadAssetKind.ANIMATION -> {
                    meshStage = MeshConversionStage.NO_FILE
                    inspection = withContext(Dispatchers.Default) {
                        PcAssetUploadLogic.inspectAnimation(bytes, pickedName)
                    }
                    onChanged()
                }
                UploadAssetKind.SOUND -> {
                    meshStage = MeshConversionStage.NO_FILE
                    inspection = withContext(Dispatchers.Default) {
                        PcAssetUploadLogic.inspectSound(bytes, pickedName)
                    }
                    onChanged()
                }
                UploadAssetKind.MATERIAL -> {
                    meshStage = MeshConversionStage.NO_FILE
                    val res = withContext(Dispatchers.Default) {
                        runCatching { PcAssetUploadLogic.inspectMaterial(bytes) }
                    }
                    res.onSuccess { inspection = it }
                        .onFailure { err ->
                            inspection = null
                            parseError = err.message ?: "Invalid glTF PBR material JSON."
                        }
                    onChanged()
                }
                UploadAssetKind.TEXT -> {
                    meshStage = MeshConversionStage.NO_FILE
                    inspection = withContext(Dispatchers.Default) {
                        PcAssetUploadLogic.inspectText(bytes, pickedName)
                    }
                    onChanged()
                }
            }
        }
    }

    /** Re-run the Collada conversion with the current options (pipeline card's Convert / Re-convert). */
    fun convertNow() {
        val bytes = rawBytes ?: return
        if (kind != UploadAssetKind.MESH) return
        if (!PcAssetUploadLogic.isColladaSource(fileName, bytes)) return
        if (meshStage != MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION &&
            meshStage != MeshConversionStage.CONVERSION_FAILED
        ) return
        runColladaConversion(bytes, fileName, colladaOptions)
    }

    private fun runColladaConversion(bytes: ByteArray, pickedName: String, options: PcColladaToGltfOptions) {
        meshStage = MeshConversionStage.CONVERTING_COLLADA_TO_GLTF
        parseError = null
        statusNotice = null
        onChanged()
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    PcAssetUploadLogic.convertColladaToGltfAndPrepareMesh(
                        daeBytes = bytes,
                        fileName = pickedName,
                        options = options,
                        gltfCache = gltfCache,
                    )
                }
            }
            result.onSuccess { mesh ->
                inspection = mesh
                meshStage = MeshConversionStage.GLTF_READY
                val conv = mesh.conversionResult
                statusNotice = if (conv != null) {
                    "Converted Collada (.dae) → glTF 2.0 (.glb, ${PcAssetUploadLogic.formatByteSize(conv.glbBytes.size)}) in ${conv.conversionMs} ms."
                } else {
                    "Converted Collada (.dae) to glTF 2.0."
                }
            }.onFailure { err ->
                inspection = null
                meshStage = MeshConversionStage.CONVERSION_FAILED
                parseError = err.message ?: "Collada (.dae) → glTF 2.0 conversion failed."
            }
            onChanged()
        }
    }

    /** Save the converted `.glb` to [file] (trunk `CreateDocument("model/gltf-binary")`). */
    fun saveGlbTo(file: File): Boolean {
        val glb = (inspection as? AssetInspection.Mesh)?.glbBytes ?: return false
        return runCatching { file.writeBytes(glb) }.isSuccess.also { ok ->
            if (ok) statusNotice = "Saved converted glTF 2.0 binary (${PcAssetUploadLogic.formatByteSize(glb.size)})."
            else uploadError = "Could not save .glb."
            onChanged()
        }
    }

    fun upload() {
        val bytes = rawBytes ?: return
        val currentInspection = inspection
        if (!payloadReady || uploading || !hasUploadCap) return
        val plan = PcUploadTriggerPlan(
            name = PcUploadTriggerPlan.cleanName(assetName),
            description = PcUploadTriggerPlan.cleanDescription(assetDesc),
            targetFolderId = targetFolderId,
            nextOwnerMask = nextOwnerMask(),
        )
        val destinationLabel = targetFolderName
        val expectedCost = kind.expectedUploadCostLinden
        if (expectedCost > 0) {
            val balance = currentBalanceLinden
            if (balance != null && balance < expectedCost) {
                uploadError = "Insufficient L$ balance: uploading \"${plan.name}\" costs L$$expectedCost, but your current balance is L$$balance."
                onChanged()
                return
            }
            val prompt = PcUploadFeePrompt(
                assetName = plan.name,
                kind = kind,
                targetFolderName = destinationLabel,
                expectedCostLinden = expectedCost,
                currentBalanceLinden = balance,
            )
            if (!confirmPaidUpload(prompt)) {
                statusNotice = "Upload canceled."
                onChanged()
                return
            }
        }
        uploadError = null
        uploading = true
        onChanged()
        scope.launch {
            try {
                val assetId = when (kind) {
                    UploadAssetKind.MESH -> {
                        val mesh = currentInspection as? AssetInspection.Mesh
                            ?: error("Mesh conversion incomplete")
                        session.uploadMeshModel(plan.name, mesh.llMeshBytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                    }
                    UploadAssetKind.IMAGE -> session.uploadTexture(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                    UploadAssetKind.ANIMATION -> session.uploadAnimationAsset(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                    UploadAssetKind.SOUND -> session.uploadSoundAsset(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                    UploadAssetKind.MATERIAL -> session.uploadMaterialAsset(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                    UploadAssetKind.TEXT -> {
                        val textInfo = currentInspection as? AssetInspection.Text
                        if (textInfo?.isLslScript == true) {
                            session.uploadScriptAsset(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                        } else {
                            session.uploadNotecardAsset(plan.name, bytes, plan.description, plan.targetFolderId, plan.nextOwnerMask)
                        }
                    }
                }
                val wasCollada = (currentInspection as? AssetInspection.Mesh)?.isColladaSource == true
                receipts = listOf(
                    PcUploadedAssetReceipt(kind, plan.name, assetId, wasCollada),
                ) + receipts.take(PcUploadTriggerPlan.MAX_RECEIPTS - 1)
                statusNotice = "Uploaded \"${plan.name}\" to $destinationLabel ($assetId)."
            } catch (e: Exception) {
                uploadError = e.message ?: "Asset upload failed"
            } finally {
                uploading = false
                onChanged()
            }
        }
    }

    /** Pipeline card text (trunk `ColladaToGltfPipelineCard`): stage badge + steps + telemetry + diagnostics banner. */
    fun pipelineSummary(): String {
        val badge = when (meshStage) {
            MeshConversionStage.NO_FILE -> "Idle"
            MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION -> "Needs glTF Convert"
            MeshConversionStage.CONVERTING_COLLADA_TO_GLTF -> "Converting…"
            MeshConversionStage.GLTF_READY -> "glTF 2.0 Ready"
            MeshConversionStage.DIRECT_GLTF_READY -> "glTF Ready"
            MeshConversionStage.CONVERSION_FAILED -> "Error"
        }
        val mesh = inspection as? AssetInspection.Mesh
        val step1 = mesh != null || (rawBytes?.isNotEmpty() == true)
        val step2 = meshStage == MeshConversionStage.GLTF_READY || meshStage == MeshConversionStage.DIRECT_GLTF_READY
        val step3 = step2 && (mesh?.llMeshBytes?.isNotEmpty() == true)
        val sb = StringBuilder()
        sb.appendLine("Stage: $badge")
        sb.appendLine("Steps: [${if (step1) "x" else " "}] 1 Source  [${if (step2) "x" else " "}] 2 glTF 2.0 .glb  [${if (step3) "x" else " "}] 3 Grid LLMesh")
        val conv = mesh?.conversionResult
        if (conv != null) {
            sb.appendLine("Source Axis / Unit: ${conv.sourceUpAxis} · ${conv.unitMeterScale}m (${conv.authoringTool})")
            sb.appendLine("glTF 2.0 Binary (.glb): ${PcAssetUploadLogic.formatByteSize(conv.glbBytes.size)} · ${conv.materials.size} material(s) · ${conv.conversionMs} ms")
            sb.appendLine("Geometry: ${conv.totalTriangles} face(s) · ${conv.totalVertices} verts · ${conv.totalTriangles} tris")
        }
        if (mesh != null) {
            sb.appendLine("Grid LLMesh Payload: ${PcAssetUploadLogic.formatByteSize(mesh.llMeshBytes.size)}")
            val diag = mesh.diagnostics
            if (diag.isHealthy) {
                sb.appendLine("3D Pre-Flight Check: Normals, winding, and UV coordinates look healthy.")
            } else {
                sb.appendLine("3D Pre-Flight Warning: ${diag.anomalies.joinToString(", ") { it.label }}")
            }
        }
        return sb.toString().trimEnd()
    }

    /** Inspection card text (trunk `NonMeshAssetInspectionCard`): per-kind pre-flight. */
    fun inspectionSummary(): String {
        val insp = inspection ?: return "No inspection yet — pick a file."
        return when (insp) {
            is AssetInspection.Mesh -> {
                val conv = insp.conversionResult
                val sb = StringBuilder()
                sb.appendLine("Mesh ready (${insp.parsedModel.totalTriangles} tris, ${insp.parsedModel.totalVertices} verts, ${insp.parsedModel.submeshes.size} submesh(es))")
                if (conv != null) sb.appendLine("Converted from Collada: ${conv.modelName} (${conv.sourceUpAxis}, unit ${conv.unitMeterScale}m)")
                sb.appendLine("Diagnostics: ${insp.diagnostics.summaryMessage}")
                sb.toString().trimEnd()
            }
            is AssetInspection.Image -> {
                val pot = if (insp.isPowerOfTwo) "Power-of-2" else "Non-POT, grid may rescale"
                "${insp.formatLabel} · ${insp.widthPx} × ${insp.heightPx} px ($pot) · ${PcAssetUploadLogic.formatByteSize(insp.byteSize)}"
            }
            is AssetInspection.Animation -> {
                val sb = StringBuilder()
                sb.appendLine("${insp.formatLabel} · joints ${insp.jointCount ?: "—"} · frames ${insp.frameCount ?: "—"} · priority ${insp.priority ?: "—"} · duration ${PcAssetUploadLogic.formatDuration(insp.durationSec)} · ${PcAssetUploadLogic.formatByteSize(insp.byteSize)}")
                insp.warning?.let { sb.appendLine("Warning: $it") }
                sb.toString().trimEnd()
            }
            is AssetInspection.Sound -> {
                val sb = StringBuilder()
                sb.appendLine("${insp.formatLabel} · channels ${insp.channels ?: "—"} · ${insp.sampleRateHz ?: "—"} Hz · ${insp.bitsPerSample ?: "—"}-bit · duration ${PcAssetUploadLogic.formatDuration(insp.durationSec)} · ${PcAssetUploadLogic.formatByteSize(insp.byteSize)}")
                insp.warning?.let { sb.appendLine("Warning: $it") }
                sb.toString().trimEnd()
            }
            is AssetInspection.Material -> {
                val p = insp.parsed
                val c = p.baseColor
                "Base Color RGBA(%.2f, %.2f, %.2f, %.2f) · Metallic / Roughness %.2f / %.2f · Alpha ${p.alphaMode} · ${PcAssetUploadLogic.formatByteSize(insp.byteSize)}"
                    .format(c.getOrElse(0) { 1f }, c.getOrElse(1) { 1f }, c.getOrElse(2) { 1f }, c.getOrElse(3) { 1f }, p.metallicFactor, p.roughnessFactor)
            }
            is AssetInspection.Text -> {
                val type = if (insp.isLslScript) "LSL Script" else "Notecard"
                "$type · ${insp.lineCount} lines · ${insp.charCount} chars · ${PcAssetUploadLogic.formatByteSize(insp.byteSize)}\n${insp.previewSnippet}"
            }
        }
    }

    /** Receipts card text (trunk `UploadReceiptsCard`): newest-first, capped at 10. */
    fun receiptsSummary(): String {
        if (receipts.isEmpty()) return "No uploads yet."
        return receipts.joinToString("\n") { r ->
            "${r.kind.shortLabel} · ${r.name}${if (r.convertedFromCollada) " (.dae→glTF)" else ""} · ${r.assetId}"
        }
    }
}

/** Swing panel for the upload studio; the parity reference for the WinUI 3 shell. */
class PcAssetUploadPanel(
    session: PcAssetUploadSession,
    scope: CoroutineScope,
    gltfCache: PcDiskByteCache?,
    capabilityStatusProvider: () -> PcUploadCapabilityStatus = {
        when {
            session is DesktopCapabilityAssetUploadSession -> session.capabilityStatus()
            session.hasUploadCapability() -> PcUploadCapabilityStatus.READY
            else -> PcUploadCapabilityStatus.CAPABILITY_UNAVAILABLE
        }
    },
    foldersProvider: (defaultFolderLabel: String) -> List<PcUploadFolderOption> = { defaultLabel ->
        listOf(PcUploadFolderOption(null, "Default ($defaultLabel)"))
    },
    balanceProvider: () -> Int? = { null },
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout()) {

    private var updatingFolderBox = false
    private var lastReportedStatus: String? = null

    private val state: PcAssetUploadState = PcAssetUploadState(
        session = session,
        scope = scope,
        gltfCache = gltfCache,
        capabilityStatusProvider = capabilityStatusProvider,
        foldersProvider = foldersProvider,
        balanceProvider = balanceProvider,
        confirmPaidUpload = { prompt -> showFeeConfirmationDialog(prompt) },
    ) {
        SwingUtilities.invokeLater {
            refresh()
            val notice = state.statusNotice
            if (!notice.isNullOrBlank() && notice != lastReportedStatus) {
                lastReportedStatus = notice
                onStatus(notice)
            }
        }
    }

    private val kindBox = PcAccessibleControls.accessibleComboBox(
        "Asset category",
        UploadAssetKind.entries.map { it.shortLabel }.toTypedArray(),
    )
    private val pickButton = JButton(PcStrings.desktop("Pick file…"))
    private val fileLabel = JLabel(PcStrings.desktop("No file picked."))
    private val folderBox = PcAccessibleControls.accessibleComboBox<PcUploadFolderOption>("Target folder")
    private val nameField = PcAccessibleControls.accessibleTextField("Asset name", columns = 32)
    private val descField = PcAccessibleControls.accessibleTextField("Description", columns = 32)
    private val yUpBox = JCheckBox(PcStrings.desktop("Convert Z/X-up to Y-up"), true)
    private val unitScaleBox = JCheckBox(PcStrings.desktop("Apply Collada unit scale"), true)
    private val convertButton = JButton(PcStrings.shell("commerce_asset_upload_preview_c_convert_dae_gltf_2_0"))
    private val saveGlbButton = JButton(PcStrings.desktop("Save .glb…"))
    private val modifyBox = JCheckBox(PcStrings.shell("upload_perm_modify"), true)
    private val copyBox = JCheckBox(PcStrings.shell("shell_more_copy"), true)
    private val transferBox = JCheckBox(PcStrings.shell("upload_perm_transfer"), true)
    private val uploadButton = JButton(PcStrings.desktop("Upload"))
    private val capabilityLabel = PcAccessibleControls.accessibleStatusLabel("")
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel("")
    private val errorLabel = PcAccessibleControls.accessibleErrorBanner("")
    private val pipelineArea = JTextArea(8, 60)
    private val inspectionArea = JTextArea(6, 60)
    private val receiptsArea = JTextArea(6, 60)

    init {
        kindBox.addActionListener {
            state.kind = UploadAssetKind.entries[kindBox.selectedIndex]
            refresh()
        }
        pickButton.addActionListener { pickFile() }
        folderBox.addActionListener {
            if (!updatingFolderBox) {
                state.selectFolder(folderBox.selectedItem as? PcUploadFolderOption)
            }
        }
        nameField.addActionListener { state.assetName = nameField.text; refresh() }
        descField.addActionListener { state.assetDesc = descField.text; refresh() }
        yUpBox.addActionListener {
            state.colladaOptions = state.colladaOptions.copy(convertToYUp = yUpBox.isSelected)
            if (state.meshStage == MeshConversionStage.GLTF_READY || state.meshStage == MeshConversionStage.CONVERSION_FAILED) {
                state.meshStage = MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION
                state.statusNotice = "Conversion options updated — tap Convert .dae → glTF 2.0 before uploading."
            }
            refresh()
        }
        unitScaleBox.addActionListener {
            state.colladaOptions = state.colladaOptions.copy(applyUnitScale = unitScaleBox.isSelected)
            if (state.meshStage == MeshConversionStage.GLTF_READY || state.meshStage == MeshConversionStage.CONVERSION_FAILED) {
                state.meshStage = MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION
                state.statusNotice = "Conversion options updated — tap Convert .dae → glTF 2.0 before uploading."
            }
            refresh()
        }
        convertButton.addActionListener { state.convertNow() }
        saveGlbButton.addActionListener { saveGlb() }
        // Copy-or-transfer invariant (trunk §3.4): turning off Copy while
        // Transfer is off forces Transfer on, and vice versa.
        modifyBox.addActionListener { state.permModify = modifyBox.isSelected; refresh() }
        copyBox.addActionListener {
            state.permCopy = copyBox.isSelected
            if (!state.permCopy && !state.permTransfer) {
                state.permTransfer = true
                transferBox.isSelected = true
            }
            refresh()
        }
        transferBox.addActionListener {
            state.permTransfer = transferBox.isSelected
            if (!state.permTransfer && !state.permCopy) {
                state.permCopy = true
                copyBox.isSelected = true
            }
            refresh()
        }
        uploadButton.addActionListener {
            state.assetName = nameField.text
            state.assetDesc = descField.text
            state.upload()
        }
        pipelineArea.isEditable = false
        inspectionArea.isEditable = false
        receiptsArea.isEditable = false

        val form = JPanel()
        form.layout = BoxLayout(form, BoxLayout.Y_AXIS)
        fun row(vararg comps: java.awt.Component): JPanel {
            val p = JPanel(FlowLayout(FlowLayout.LEFT))
            comps.forEach { p.add(it) }
            return p
        }
        form.add(row(PcAccessibleControls.accessibleLabel(PcStrings.desktop("1. Select Asset Category"), kindBox, "Asset category")))
        form.add(row(kindBox, pickButton, fileLabel))
        form.add(row(capabilityLabel))
        form.add(PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Target folder:"), folderBox))
        form.add(PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Asset name:"), nameField))
        form.add(PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Description:"), descField))
        form.add(row(yUpBox, unitScaleBox))
        form.add(row(convertButton, saveGlbButton))
        form.add(row(JLabel(PcStrings.desktop("Next-owner permissions (Modify / Copy / Transfer; at least Copy or Transfer stays on):"))))
        form.add(row(modifyBox, copyBox, transferBox))
        form.add(row(uploadButton))
        form.add(row(statusLabel))
        form.add(row(errorLabel))
        form.add(row(JLabel(PcStrings.desktop("Conversion pipeline:"))))
        form.add(JScrollPane(pipelineArea))
        form.add(row(JLabel(PcStrings.desktop("Inspection:"))))
        form.add(JScrollPane(inspectionArea))
        form.add(row(JLabel(PcStrings.desktop("Receipts:"))))
        form.add(JScrollPane(receiptsArea))
        add(JScrollPane(form), BorderLayout.CENTER)
        refresh()
    }

    /** Refresh capability readiness, target folder list, and balance from live session state. */
    fun refreshSessionState() {
        state.refreshSessionState()
    }

    private fun showFeeConfirmationDialog(prompt: PcUploadFeePrompt): Boolean {
        val balanceText = prompt.currentBalanceLinden?.let { "L$$it" } ?: PcStrings.desktop("Unknown")
        val message = PcStrings.desktop(
            "Confirm paid asset upload?\n\n" +
                "Asset: ${prompt.assetName}\n" +
                "Category: ${prompt.kind.shortLabel}\n" +
                "Target folder: ${prompt.targetFolderName}\n" +
                "Expected upload fee: L$${prompt.expectedCostLinden}\n" +
                "Current balance: $balanceText",
        )
        val choice = JOptionPane.showConfirmDialog(
            this,
            message,
            PcStrings.desktop("Confirm Upload Fee (L$${prompt.expectedCostLinden})"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        return choice == JOptionPane.OK_OPTION
    }

    private fun pickFile() {
        val chooser = JFileChooser()
        chooser.fileFilter = when (state.kind) {
            UploadAssetKind.MESH -> FileNameExtensionFilter("Mesh (.dae, .glb, .gltf)", "dae", "glb", "gltf")
            UploadAssetKind.IMAGE -> FileNameExtensionFilter("Image (.png, .jpg, .webp, .tga, .j2k)", "png", "jpg", "jpeg", "webp", "tga", "j2k", "jp2")
            UploadAssetKind.ANIMATION -> FileNameExtensionFilter("Animation (.anim, .bvh)", "anim", "bvh")
            UploadAssetKind.SOUND -> FileNameExtensionFilter("Sound (.wav, .ogg)", "wav", "ogg")
            UploadAssetKind.MATERIAL -> FileNameExtensionFilter("Material (.gltf, .json)", "gltf", "json")
            UploadAssetKind.TEXT -> FileNameExtensionFilter("Notecard / LSL (.txt, .lsl)", "txt", "lsl")
        }
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            val file = chooser.selectedFile ?: return
            state.ingestFile(file)
        }
    }

    private fun saveGlb() {
        val glb = (state.inspection as? AssetInspection.Mesh)?.glbBytes ?: return
        val chooser = JFileChooser()
        chooser.fileFilter = FileNameExtensionFilter("glTF Binary (.glb)", "glb")
        chooser.selectedFile = File(state.fileName.substringBeforeLast('.').ifBlank { "model" } + ".glb")
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            val file = chooser.selectedFile ?: return
            if (state.saveGlbTo(file)) onStatus("Saved converted glTF 2.0 binary (${PcAssetUploadLogic.formatByteSize(glb.size)}).")
        }
    }

    private fun refresh() {
        kindBox.selectedIndex = UploadAssetKind.entries.indexOf(state.kind)
        fileLabel.text = if (state.fileName.isEmpty()) PcStrings.desktop("No file picked.") else state.fileName
        syncFolderBox()
        if (nameField.text != state.assetName) nameField.text = state.assetName
        if (descField.text != state.assetDesc) descField.text = state.assetDesc
        yUpBox.isSelected = state.colladaOptions.convertToYUp
        unitScaleBox.isSelected = state.colladaOptions.applyUnitScale
        convertButton.isEnabled = state.kind == UploadAssetKind.MESH &&
            (state.meshStage == MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION ||
                state.meshStage == MeshConversionStage.CONVERSION_FAILED) &&
            state.rawBytes != null
        saveGlbButton.isEnabled = (state.inspection as? AssetInspection.Mesh)?.glbBytes != null
        modifyBox.isSelected = state.permModify
        copyBox.isSelected = state.permCopy
        transferBox.isSelected = state.permTransfer
        uploadButton.text = state.uploadButtonLabel()
        uploadButton.isEnabled = state.payloadReady && !state.uploading && state.hasUploadCap
        capabilityLabel.text = state.capabilityLine()
        statusLabel.text = state.statusNotice ?: ""
        errorLabel.text = state.parseError ?: state.uploadError ?: ""
        pipelineArea.text = state.pipelineSummary()
        inspectionArea.text = state.inspectionSummary()
        receiptsArea.text = state.receiptsSummary()
    }

    private fun syncFolderBox() {
        val options = state.folderOptions()
        updatingFolderBox = true
        try {
            val needsRebuild = folderBox.itemCount != options.size ||
                (0 until options.size).any { folderBox.getItemAt(it) != options[it] }
            if (needsRebuild) {
                folderBox.removeAllItems()
                options.forEach { folderBox.addItem(it) }
            }
            val selectedId = state.selectedFolderId
            val idx = if (selectedId == null) 0 else options.indexOfFirst { it.folderId == selectedId }.takeIf { it >= 0 } ?: 0
            if (folderBox.itemCount > idx && folderBox.selectedIndex != idx) {
                folderBox.selectedIndex = idx
            }
        } finally {
            updatingFolderBox = false
        }
    }
}
