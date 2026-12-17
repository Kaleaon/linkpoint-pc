/**
 * Bridge port of the Android trunk's `ui/AssetUploadLogic` (Android 6bb511b5,
 * mirror cycle 121) — pure rules for the Local Asset Upload Studio: kind
 * detection, perms, inspection, upload gating. DELETE when linkpoint-base
 * lands its own upload surface in commonMain (O-C120-BASE).
 *
 * Port notes: package + `Pc*` renames only, plus the IMAGE hint reworded
 * for the bridge file picker. `GltfMaterial` / `MeshFace` resolve against
 * base commonMain.
 */
package app.linkpoint.pc

import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MeshFace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

enum class UploadAssetKind(
    val shortLabel: String,
    val title: String,
    val extensionsLabel: String,
    val hint: String,
    val expectedUploadCostLinden: Int,
    val defaultFolderType: Int,
    val defaultFolderLabel: String,
) {
    MESH(
        shortLabel = "3D Mesh",
        title = pcStr("pc.ui.s_3d_mesh_dae_gltf_2_0_glb"),
        extensionsLabel = ".dae, .glb, .gltf",
        hint = "Collada (.dae) models are automatically converted to spec-compliant glTF 2.0 (.glb) and validated before uploading to the grid.",
        expectedUploadCostLinden = 10,
        defaultFolderType = 49,
        defaultFolderLabel = "Objects / Meshes",
    ),
    IMAGE(
        shortLabel = "Image",
        title = pcStr("pc.ui.texture_image"),
        extensionsLabel = ".png, .jpg, .webp, .tga, .j2k",
        hint = "Select via the file picker. Power-of-two dimensions (e.g. 512×512, 1024×1024) work best in-world.",
        expectedUploadCostLinden = 10,
        defaultFolderType = 0,
        defaultFolderLabel = "Textures",
    ),
    ANIMATION(
        shortLabel = "Animation",
        title = pcStr("pc.ui.avatar_animation"),
        extensionsLabel = ".anim, .bvh",
        hint = "Second Life binary .anim or Biovision Hierarchy (.bvh) motion capture files for avatar playback.",
        expectedUploadCostLinden = 10,
        defaultFolderType = 20,
        defaultFolderLabel = "Animations",
    ),
    SOUND(
        shortLabel = "Sound",
        title = pcStr("pc.ui.audio_clip"),
        extensionsLabel = ".wav, .ogg",
        hint = "Uncompressed 16-bit PCM .wav or .ogg clips (44.1 kHz, up to 30 seconds on Second Life / OpenSim).",
        expectedUploadCostLinden = 10,
        defaultFolderType = 1,
        defaultFolderLabel = "Sounds",
    ),
    MATERIAL(
        shortLabel = "Material",
        title = pcStr("pc.ui.pbr_material_gltf"),
        extensionsLabel = ".gltf, .json",
        hint = "glTF 2.0 PBR Metallic-Roughness material JSON asset (AT_MATERIAL = 57) for prims and meshes.",
        expectedUploadCostLinden = 0,
        defaultFolderType = 57,
        defaultFolderLabel = "Materials",
    ),
    TEXT(
        shortLabel = "Notecard / LSL",
        title = pcStr("pc.ui.notecard_or_lsl_script"),
        extensionsLabel = ".txt, .lsl",
        hint = "Plain UTF-8 text uploaded as a Notecard (.txt) or Linden Scripting Language source (.lsl).",
        expectedUploadCostLinden = 0,
        defaultFolderType = 7,
        defaultFolderLabel = "Notecards / Scripts",
    ),
}

/** Explicit stages of the Collada (.dae) -> glTF 2.0 -> Grid Upload pipeline. */
enum class MeshConversionStage {
    NO_FILE,
    COLLADA_LOADED_PENDING_CONVERSION,
    CONVERTING_COLLADA_TO_GLTF,
    GLTF_READY,
    DIRECT_GLTF_READY,
    CONVERSION_FAILED,
}

/** Format-specific pre-flight inspection metadata displayed before triggering the grid upload. */
sealed class AssetInspection {
    data class Mesh(
        val isColladaSource: Boolean,
        val conversionResult: PcColladaConversionResult?,
        val parsedModel: PcMeshUploadEncoder.ParsedModel,
        val glbBytes: ByteArray?,
        val llMeshBytes: ByteArray,
        val diagnostics: PcMeshAssetDiagnosticReport,
    ) : AssetInspection()

    data class Image(
        val formatLabel: String,
        val widthPx: Int,
        val heightPx: Int,
        val byteSize: Int,
        val isPowerOfTwo: Boolean,
    ) : AssetInspection()

    data class Animation(
        val formatLabel: String,
        val jointCount: Int?,
        val frameCount: Int?,
        val durationSec: Float?,
        val priority: Int?,
        val warning: String?,
        val byteSize: Int,
    ) : AssetInspection()

    data class Sound(
        val formatLabel: String,
        val channels: Int?,
        val sampleRateHz: Int?,
        val bitsPerSample: Int?,
        val durationSec: Float?,
        val warning: String?,
        val byteSize: Int,
    ) : AssetInspection()

    data class Material(
        val parsed: GltfMaterial,
        val byteSize: Int,
    ) : AssetInspection()

    data class Text(
        val isLslScript: Boolean,
        val lineCount: Int,
        val charCount: Int,
        val previewSnippet: String,
        val byteSize: Int,
    ) : AssetInspection()
}

/**
 * Pure, JVM-testable rules for local asset type detection, Collada -> glTF 2.0 preparation,
 * pre-flight header inspection, SL permission bitmasks, and upload readiness gating.
 */
object PcAssetUploadLogic {

    const val PERM_TRANSFER = 0x00002000
    const val PERM_MODIFY = 0x00004000
    const val PERM_COPY = 0x00008000
    const val PERM_MOVE = 0x00080000

    /** Compute standard Second Life `next_owner_mask` from Modify / Copy / Transfer toggles. */
    fun nextOwnerPermissionsMask(
        modify: Boolean,
        copy: Boolean,
        transfer: Boolean,
    ): Int {
        // SL enforces at least Copy OR Transfer on next-owner permissions; fall back to Transfer if both off.
        val effectiveCopy = copy
        val effectiveTransfer = if (!copy && !transfer) true else transfer
        var mask = PERM_MOVE
        if (modify) mask = mask or PERM_MODIFY
        if (effectiveCopy) mask = mask or PERM_COPY
        if (effectiveTransfer) mask = mask or PERM_TRANSFER
        return mask
    }

    /** True when the file is a Collada `.dae` source (by extension or XML `<COLLADA` tag). */
    fun isColladaSource(fileName: String, bytes: ByteArray): Boolean {
        val lower = fileName.lowercase()
        if (lower.endsWith(".dae")) return true
        if (bytes.size < 16) return false
        val head = bytes.copyOfRange(0, minOf(bytes.size, 512)).toString(Charsets.UTF_8)
        return head.contains("<COLLADA", ignoreCase = true)
    }

    /** Auto-detect the best [UploadAssetKind] from file name and leading magic bytes. */
    fun detectKind(fileName: String, bytes: ByteArray, fallback: UploadAssetKind): UploadAssetKind {
        val lower = fileName.lowercase()
        if (isColladaSource(fileName, bytes)) return UploadAssetKind.MESH
        if (lower.endsWith(".glb")) return UploadAssetKind.MESH
        if (bytes.size >= 4 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        ) {
            return UploadAssetKind.MESH
        }
        if (lower.endsWith(".gltf")) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.UTF_8)
            return if (head.contains("\"meshes\"")) UploadAssetKind.MESH else UploadAssetKind.MATERIAL
        }
        if (lower.endsWith(".json")) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 2048)).toString(Charsets.UTF_8)
            if (head.contains("pbrMetallicRoughness") || head.contains("\"materials\"")) {
                return UploadAssetKind.MATERIAL
            }
        }
        if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".tga") || lower.endsWith(".j2k") ||
            lower.endsWith(".jp2") || lower.endsWith(".bmp")
        ) {
            return UploadAssetKind.IMAGE
        }
        if (lower.endsWith(".anim") || lower.endsWith(".bvh")) return UploadAssetKind.ANIMATION
        if (lower.endsWith(".wav") || lower.endsWith(".ogg")) return UploadAssetKind.SOUND
        if (lower.endsWith(".lsl") || lower.endsWith(".txt")) return UploadAssetKind.TEXT

        // Magic-byte fallback
        if (bytes.size >= 4) {
            // PNG
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
                return UploadAssetKind.IMAGE
            }
            // JPEG
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
                return UploadAssetKind.IMAGE
            }
            // RIFF WAVE or OggS
            val fourCc = String(bytes, 0, 4, Charsets.US_ASCII)
            if (fourCc == "RIFF" || fourCc == "OggS") return UploadAssetKind.SOUND
        }
        if (bytes.size >= 9) {
            val head = bytes.copyOfRange(0, minOf(bytes.size, 64)).toString(Charsets.UTF_8).trimStart()
            if (head.startsWith("HIERARCHY")) return UploadAssetKind.ANIMATION
        }
        return fallback
    }

    /**
     * Execute the full Collada (`.dae`) -> glTF 2.0 (`.glb`) -> `LLMesh` preparation pipeline.
     *
     * Checks [gltfCache] before invoking [PcColladaToGltfConverter.convert] so repeat loads skip
     * Collada XML parsing and GLB packing. If cached `.glb` bytes are corrupt or fail to decode,
     * falls back to fresh conversion and overwrites the bad cache entry. On cache misses (or when
     * [gltfCache] is null), encodes [PcColladaConversionResult.parsedModel] directly into `LLMesh`
     * without re-parsing the freshly packed `.glb`.
     */
    fun convertColladaToGltfAndPrepareMesh(
        daeBytes: ByteArray,
        fileName: String,
        options: PcColladaToGltfOptions = PcColladaToGltfOptions(),
        gltfCache: PcDiskByteCache? = null,
    ): AssetInspection.Mesh {
        require(daeBytes.isNotEmpty()) { "Collada (.dae) payload is empty" }
        val cacheKey = if (gltfCache != null) {
            "gltf_conv_" + PcBackgroundAssetCacheEngine.contentHashKey(
                daeBytes,
                salt = options.toString(),
            )
        } else {
            null
        }
        val cachedGlb = if (cacheKey != null) gltfCache?.get(cacheKey) else null
        if (cachedGlb != null) {
            val modelName = fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }
            val cachedPrepared = runCatching {
                val parsed = PcMeshUploadEncoder.parseGlb(cachedGlb, "$modelName.glb")
                val llMesh = PcMeshUploadEncoder.encodeToLlMesh(parsed)
                parsed to llMesh
            }.getOrNull()
            if (cachedPrepared != null) {
                val (parsed, llMesh) = cachedPrepared
                return AssetInspection.Mesh(
                    isColladaSource = true,
                    conversionResult = null,
                    parsedModel = parsed,
                    glbBytes = cachedGlb,
                    llMeshBytes = llMesh,
                    diagnostics = analyzeParsedModel(parsed, fileName),
                )
            }
        }

        val converted = PcColladaToGltfConverter.convert(daeBytes, fileName, options)
        if (cacheKey != null) {
            gltfCache?.put(cacheKey, converted.glbBytes)
        }
        val llMesh = PcMeshUploadEncoder.encodeToLlMesh(converted.parsedModel)
        return AssetInspection.Mesh(
            isColladaSource = true,
            conversionResult = converted,
            parsedModel = converted.parsedModel,
            glbBytes = converted.glbBytes,
            llMeshBytes = llMesh,
            diagnostics = converted.diagnostics,
        )
    }

    /** Prepare a direct `.glb` or embedded `.gltf` 3D mesh for grid upload + diagnostics. */
    fun prepareDirectGltfMesh(
        bytes: ByteArray,
        fileName: String,
    ): AssetInspection.Mesh {
        val parsed = PcMeshUploadEncoder.parseModel(bytes, fileName)
        val llMesh = PcMeshUploadEncoder.encodeToLlMesh(parsed)
        val diagnostics = analyzeParsedModel(parsed, fileName)
        val isGlb = bytes.size >= 4 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        return AssetInspection.Mesh(
            isColladaSource = false,
            conversionResult = null,
            parsedModel = parsed,
            glbBytes = if (isGlb) bytes else null,
            llMeshBytes = llMesh,
            diagnostics = diagnostics,
        )
    }

    private fun analyzeParsedModel(
        parsed: PcMeshUploadEncoder.ParsedModel,
        fileName: String,
    ): PcMeshAssetDiagnosticReport {
        val diagFaces = parsed.submeshes.mapIndexed { idx, sm ->
            MeshFace(
                faceIndex = idx,
                positions = sm.positions,
                normals = sm.normals,
                uvs = sm.uvs,
                indices = sm.indices,
            )
        }
        return PcMeshAssetDiagnostics.analyzeAsset(
            assetId = "local:$fileName",
            name = parsed.name,
            sourceKind = PcMeshAssetSourceKind.LLMESH,
            lod = "HIGH",
            faces = diagFaces,
        )
    }

    /** Inspect image format and dimensions. */
    fun inspectImage(
        bytes: ByteArray,
        fileName: String,
        widthPx: Int,
        heightPx: Int,
    ): AssetInspection.Image {
        val format = when {
            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "PNG"
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "JPEG"
            bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "WebP"
            bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0x4F.toByte() -> "JPEG 2000"
            fileName.lowercase().endsWith(".tga") -> "TGA"
            fileName.lowercase().endsWith(".j2k") || fileName.lowercase().endsWith(".jp2") -> "JPEG 2000"
            else -> fileName.substringAfterLast('.', "IMAGE").uppercase()
        }
        val isPot = widthPx > 0 && heightPx > 0 && isPowerOfTwo(widthPx) && isPowerOfTwo(heightPx)
        return AssetInspection.Image(
            formatLabel = format,
            widthPx = widthPx,
            heightPx = heightPx,
            byteSize = bytes.size,
            isPowerOfTwo = isPot,
        )
    }

    /** Inspect `.wav` PCM or `.ogg` audio headers. */
    fun inspectSound(bytes: ByteArray, fileName: String): AssetInspection.Sound {
        if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "OggS") {
            return AssetInspection.Sound(
                formatLabel = "Ogg Vorbis (.ogg)",
                channels = null,
                sampleRateHz = null,
                bitsPerSample = null,
                durationSec = null,
                warning = null,
                byteSize = bytes.size,
            )
        }
        if (bytes.size >= 44 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
        ) {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var audioFormat = -1
            var channels: Int? = null
            var sampleRate: Int? = null
            var byteRate = 0
            var bitsPerSample: Int? = null
            var dataBytes = 0
            while (pos + 8 <= bytes.size) {
                val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(pos + 4)
                val dataStart = pos + 8
                if (chunkSize < 0 || dataStart > bytes.size) break
                if (chunkId == "fmt " && chunkSize >= 16 && dataStart + 16 <= bytes.size) {
                    audioFormat = bb.getShort(dataStart).toInt() and 0xFFFF
                    channels = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(dataStart + 4)
                    byteRate = bb.getInt(dataStart + 8)
                    bitsPerSample = bb.getShort(dataStart + 14).toInt() and 0xFFFF
                } else if (chunkId == "data") {
                    dataBytes = minOf(chunkSize, bytes.size - dataStart)
                }
                pos = dataStart + chunkSize + (chunkSize and 1)
            }
            val duration = if (byteRate > 0 && dataBytes > 0) dataBytes.toFloat() / byteRate.toFloat() else null
            val warning = when {
                audioFormat != -1 && audioFormat != 1 -> "WAV audio format $audioFormat is not uncompressed PCM (format 1)."
                duration != null && duration > 30.05f -> "Clip is %.1fs; Second Life limits sound uploads to 30 seconds.".format(duration)
                sampleRate != null && sampleRate != 44100 -> "Sample rate is ${sampleRate} Hz (44,100 Hz PCM is recommended)."
                else -> null
            }
            return AssetInspection.Sound(
                formatLabel = "RIFF WAVE (.wav)",
                channels = channels,
                sampleRateHz = sampleRate,
                bitsPerSample = bitsPerSample,
                durationSec = duration,
                warning = warning,
                byteSize = bytes.size,
            )
        }
        return AssetInspection.Sound(
            formatLabel = fileName.substringAfterLast('.', "AUDIO").uppercase(),
            channels = null,
            sampleRateHz = null,
            bitsPerSample = null,
            durationSec = null,
            warning = "Unrecognized audio header; Second Life requires 16-bit PCM .wav or .ogg.",
            byteSize = bytes.size,
        )
    }

    /** Inspect Second Life `.anim` binary or `.bvh` text animation headers. */
    fun inspectAnimation(bytes: ByteArray, fileName: String): AssetInspection.Animation {
        val lower = fileName.lowercase()
        val headText = bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.UTF_8)
        val isBvh = lower.endsWith(".bvh") || headText.trimStart().startsWith("HIERARCHY")
        if (isBvh) {
            val fullText = if (bytes.size <= 512_000) bytes.toString(Charsets.UTF_8) else headText
            val joints = Regex("\\b(ROOT|JOINT)\\b").findAll(fullText).count()
            val frames = Regex("Frames:\\s*(\\d+)", RegexOption.IGNORE_CASE)
                .find(fullText)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val frameTime = Regex("Frame Time:\\s*([0-9.eE+-]+)", RegexOption.IGNORE_CASE)
                .find(fullText)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            val duration = if (frames != null && frameTime != null && frameTime > 0f) frames * frameTime else null
            val warning = when {
                joints == 0 -> "No ROOT/JOINT hierarchy found in BVH file."
                duration != null && duration > 60.5f -> "Duration is %.1fs; Second Life limits animations to 60 seconds.".format(duration)
                else -> null
            }
            return AssetInspection.Animation(
                formatLabel = "Biovision Hierarchy (.bvh)",
                jointCount = joints.takeIf { it > 0 },
                frameCount = frames,
                durationSec = duration,
                priority = null,
                warning = warning,
                byteSize = bytes.size,
            )
        }

        // SL binary .anim header: version(u16), subVersion(u16), basePriority(i32), duration(f32)
        if (bytes.size >= 12) {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = bb.getShort(0).toInt() and 0xFFFF
            val subVersion = bb.getShort(2).toInt() and 0xFFFF
            val priority = bb.getInt(4)
            val duration = bb.getFloat(8)
            val plausible = version == 1 && subVersion == 0 && priority in -1..6 && duration.isFinite() && duration >= 0f && duration <= 600f
            return AssetInspection.Animation(
                formatLabel = if (plausible) "Second Life Binary (.anim v$version.$subVersion)" else "Animation Binary",
                jointCount = null,
                frameCount = null,
                durationSec = duration.takeIf { plausible },
                priority = priority.takeIf { plausible },
                warning = if (!plausible) "Binary header does not match standard SL .anim v1.0 format." else null,
                byteSize = bytes.size,
            )
        }
        return AssetInspection.Animation(
            formatLabel = "Animation",
            jointCount = null,
            frameCount = null,
            durationSec = null,
            priority = null,
            warning = "Animation file is too small to inspect.",
            byteSize = bytes.size,
        )
    }

    /** Inspect glTF 2.0 PBR Material JSON. */
    fun inspectMaterial(bytes: ByteArray): AssetInspection.Material {
        val text = bytes.toString(Charsets.UTF_8).trim()
        require(text.startsWith("{")) { "Not a valid glTF 2.0 PBR material JSON document." }
        val parsed = GltfMaterial.parseGltf(text)
        return AssetInspection.Material(parsed = parsed, byteSize = bytes.size)
    }

    /** Inspect plain text (.txt) or LSL script (.lsl). */
    fun inspectText(bytes: ByteArray, fileName: String): AssetInspection.Text {
        val text = bytes.toString(Charsets.UTF_8)
        val lines = text.lines()
        val isLsl = fileName.lowercase().endsWith(".lsl") || text.contains("default") && text.contains("state_entry")
        return AssetInspection.Text(
            isLslScript = isLsl,
            lineCount = lines.size,
            charCount = text.length,
            previewSnippet = lines.take(8).joinToString("\n").take(420),
            byteSize = bytes.size,
        )
    }

    /**
     * Gate grid upload trigger:
     * - For 3D Meshes sourced from Collada (`.dae`), conversion to glTF 2.0 MUST have succeeded
     *   (`MeshConversionStage.GLTF_READY` with non-null `glbBytes` and `llMeshBytes`).
     * - For direct `.glb`/`.gltf` meshes, `DIRECT_GLTF_READY` with non-null `llMeshBytes`.
     * - For all other asset types, non-empty raw bytes and no blocking parse error.
     */
    fun isReadyForGridUpload(
        kind: UploadAssetKind,
        meshStage: MeshConversionStage,
        inspection: AssetInspection?,
        rawBytes: ByteArray?,
        parseError: String?,
    ): Boolean {
        if (parseError != null) return false
        return when (kind) {
            UploadAssetKind.MESH -> {
                val mesh = inspection as? AssetInspection.Mesh ?: return false
                val stageOk = if (mesh.isColladaSource) {
                    meshStage == MeshConversionStage.GLTF_READY && mesh.glbBytes != null
                } else {
                    meshStage == MeshConversionStage.DIRECT_GLTF_READY
                }
                stageOk && mesh.llMeshBytes.isNotEmpty()
            }
            UploadAssetKind.MATERIAL -> inspection is AssetInspection.Material && rawBytes?.isNotEmpty() == true
            UploadAssetKind.IMAGE, UploadAssetKind.ANIMATION, UploadAssetKind.SOUND, UploadAssetKind.TEXT ->
                rawBytes?.isNotEmpty() == true
        }
    }

    fun formatByteSize(bytes: Int): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
        else -> "%.2f MB".format(bytes / (1024f * 1024f))
    }

    private fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0

    fun formatDuration(sec: Float?): String {
        if (sec == null || !sec.isFinite() || abs(sec) > 86400f) return "—"
        return "%.2fs".format(sec)
    }
}
