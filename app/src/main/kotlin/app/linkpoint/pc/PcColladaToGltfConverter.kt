/**
 * Bridge port of the Android trunk's `core/scene/ColladaToGltfConverter`
 * (Android 6bb511b5, mirror cycle 121) — pure-Kotlin Collada 1.4/1.5 to
 * glTF 2.0 `.glb`. 1:1 port; DELETE when linkpoint-base lands its own in
 * commonMain (O-C120-BASE).
 *
 * Traps carried verbatim (T-C120-1): this converter's `computeNormals`
 * zero-length fallback is `(0,1,0)`; `PcMeshUploadEncoder.computeNormals`
 * uses `(0,0,1)`. Do NOT "fix" the difference.
 */
package app.linkpoint.pc

import app.linkpoint.core.scene.MeshFace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Options controlling how Collada (`.dae`) geometry is normalized during conversion to glTF 2.0.
 */
data class PcColladaToGltfOptions(
    /**
     * When true, converts `Z_UP` (Second Life / Blender Collada) or `X_UP` geometry into glTF 2.0's
     * canonical right-handed `Y_UP` coordinate system (`(x, y, z) -> (x, z, -y)` for `Z_UP`).
     */
    val convertToYUp: Boolean = true,
    /** When true, applies the Collada `<asset><unit meter="..."/>` scale factor so coordinates are in meters. */
    val applyUnitScale: Boolean = true,
)

/** Simple PBR material extracted from Collada `<library_effects>` / `<library_materials>`. */
data class PcColladaMaterialInfo(
    val id: String,
    val name: String,
    val baseColorFactor: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
    val metallicFactor: Float = 0f,
    val roughnessFactor: Float = 0.85f,
    val emissiveFactor: FloatArray = floatArrayOf(0f, 0f, 0f),
)

/**
 * Full result of converting a Collada (`.dae`) document into a spec-compliant glTF 2.0 binary (`.glb`)
 * plus inspectable JSON manifest, pre-flight 3D mesh diagnostics, and decoded [PcMeshUploadEncoder.ParsedModel].
 *
 * [gltfJson] is formatted lazily on demand so conversion avoids unconditional double JSON serialization.
 */
class PcColladaConversionResult internal constructor(
    val modelName: String,
    val sourceUpAxis: String,
    val unitMeterScale: Float,
    val authoringTool: String,
    val convertedToYUp: Boolean,
    val appliedUnitScale: Boolean,
    val materials: List<PcColladaMaterialInfo>,
    val glbBytes: ByteArray,
    val parsedModel: PcMeshUploadEncoder.ParsedModel,
    val diagnostics: PcMeshAssetDiagnosticReport,
    val conversionMs: Long,
    gltfJsonProvider: () -> String,
) {
    constructor(
        modelName: String,
        sourceUpAxis: String,
        unitMeterScale: Float,
        authoringTool: String,
        convertedToYUp: Boolean,
        appliedUnitScale: Boolean,
        materials: List<PcColladaMaterialInfo>,
        gltfJson: String,
        glbBytes: ByteArray,
        parsedModel: PcMeshUploadEncoder.ParsedModel,
        diagnostics: PcMeshAssetDiagnosticReport,
        conversionMs: Long,
    ) : this(
        modelName = modelName,
        sourceUpAxis = sourceUpAxis,
        unitMeterScale = unitMeterScale,
        authoringTool = authoringTool,
        convertedToYUp = convertedToYUp,
        appliedUnitScale = appliedUnitScale,
        materials = materials,
        glbBytes = glbBytes,
        parsedModel = parsedModel,
        diagnostics = diagnostics,
        conversionMs = conversionMs,
        gltfJsonProvider = { gltfJson },
    )

    val gltfJson: String by lazy(LazyThreadSafetyMode.PUBLICATION, gltfJsonProvider)

    val submeshCount: Int get() = parsedModel.submeshes.size
    val totalVertices: Int get() = parsedModel.totalVertices
    val totalTriangles: Int get() = parsedModel.totalTriangles
}

/**
 * Pure-Kotlin Collada 1.4/1.5 (`.dae`) to glTF 2.0 Binary (`.glb`) converter.
 *
 * Streams `<asset>`, `<library_materials>`, `<library_effects>`, and `<library_geometries>`
 * (`<triangles>` and `<polylist>`) via XXE-hardened StAX, applies optional axis/unit normalization,
 * packs 4-byte-aligned `POSITION`, `NORMAL`, `TEXCOORD_0`, and index accessors directly into one
 * pre-sized `.glb` container, and runs [PcMeshAssetDiagnostics] so callers can surface reversed
 * normals or inverted UVs prior to grid upload.
 */
object PcColladaToGltfConverter {

    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val GLB_VERSION = 2
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942 // "BIN\0"

    private const val COMPONENT_UNSIGNED_SHORT = 5123
    private const val COMPONENT_UNSIGNED_INT = 5125
    private const val COMPONENT_FLOAT = 5126

    private const val TARGET_ARRAY_BUFFER = 34962
    private const val TARGET_ELEMENT_ARRAY_BUFFER = 34963

    private val prettyJson = Json { prettyPrint = true }

    private data class PrimitiveWithMaterial(
        val submesh: PcMeshUploadEncoder.SubmeshInput,
        val materialIndex: Int?,
    )

    /**
     * Converts Collada `.dae` XML bytes into a glTF 2.0 `.glb` container and inspectable metadata.
     * Throws [IllegalArgumentException] when the XML is malformed or contains no triangle geometry.
     */
    fun convert(
        daeBytes: ByteArray,
        fileName: String = "mesh.dae",
        options: PcColladaToGltfOptions = PcColladaToGltfOptions(),
    ): PcColladaConversionResult {
        val startedNs = System.nanoTime()
        require(daeBytes.isNotEmpty()) { "Collada (.dae) payload is empty" }

        val parsedDoc = try {
            PcColladaGeometryParser.parseColladaDocument(
                xmlBytes = daeBytes,
                convertToYUp = options.convertToYUp,
                applyUnitScale = options.applyUnitScale,
            )
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Collada (.dae) XML: ${e.message ?: "parse error"}", e)
        }

        val upAxis = parsedDoc.upAxis
        val unitMeter = parsedDoc.unitMeter
        val authoringTool = parsedDoc.authoringTool
        val rotateZUp = options.convertToYUp && upAxis == "Z_UP"
        val rotateXUp = options.convertToYUp && upAxis == "X_UP"

        // Resolve <library_materials> against <library_effects>
        val effectsById = parsedDoc.effectsById
        val materials = ArrayList<PcColladaMaterialInfo>(parsedDoc.materials.size)
        val materialIndexById = LinkedHashMap<String, Int>(parsedDoc.materials.size * 2)
        for (rawMat in parsedDoc.materials) {
            val effectInfo = effectsById[rawMat.effectId]
            val info = PcColladaMaterialInfo(
                id = rawMat.id,
                name = rawMat.name,
                baseColorFactor = effectInfo?.baseColorFactor ?: floatArrayOf(1f, 1f, 1f, 1f),
                metallicFactor = effectInfo?.metallicFactor ?: 0f,
                roughnessFactor = effectInfo?.roughnessFactor ?: 0.85f,
                emissiveFactor = effectInfo?.emissiveFactor ?: floatArrayOf(0f, 0f, 0f),
            )
            materialIndexById[rawMat.id] = materials.size
            if (rawMat.name.isNotBlank() && rawMat.name !in materialIndexById) {
                materialIndexById[rawMat.name] = materials.size
            }
            materials += info
        }

        // Map material symbol -> target id from <bind_material><instance_material>
        val symbolToMaterialIdx = HashMap<String, Int>(parsedDoc.instanceMaterials.size * 2)
        for ((symbol, target) in parsedDoc.instanceMaterials) {
            val idx = materialIndexById[target]
            if (idx != null) {
                symbolToMaterialIdx[symbol] = idx
            }
        }

        val primitives = parsedDoc.geometries.map { parsed ->
            val matIdx = symbolToMaterialIdx[parsed.materialSymbol] ?: materialIndexById[parsed.materialSymbol]
            PrimitiveWithMaterial(
                submesh = parsed.submesh,
                materialIndex = matIdx,
            )
        }

        require(primitives.isNotEmpty()) { "Collada file contains no triangulated mesh geometry" }

        val modelName = fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }
        val glbBytes = packGlb(modelName, primitives, materials)
        val parsedModel = PcMeshUploadEncoder.ParsedModel(modelName, primitives.map { it.submesh })

        // Run pre-flight 3D asset diagnostics (reversed normals, inverted UVs, degenerate geometry).
        val diagFaces = primitives.mapIndexed { idx, p ->
            MeshFace(
                faceIndex = idx,
                positions = p.submesh.positions,
                normals = p.submesh.normals,
                uvs = p.submesh.uvs,
                indices = p.submesh.indices,
            )
        }
        val diagnostics = PcMeshAssetDiagnostics.analyzeAsset(
            assetId = "local:$fileName",
            name = modelName,
            sourceKind = PcMeshAssetSourceKind.LLMESH,
            lod = "HIGH",
            faces = diagFaces,
        )

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return PcColladaConversionResult(
            modelName = modelName,
            sourceUpAxis = upAxis,
            unitMeterScale = unitMeter,
            authoringTool = authoringTool,
            convertedToYUp = rotateZUp || rotateXUp,
            appliedUnitScale = options.applyUnitScale && unitMeter != 1f,
            materials = materials,
            glbBytes = glbBytes,
            parsedModel = parsedModel,
            diagnostics = diagnostics,
            conversionMs = elapsedMs,
            gltfJsonProvider = { extractPrettyGltfJson(glbBytes) },
        )
    }

    private data class BufferViewDef(val byteOffset: Int, val byteLength: Int, val target: Int)
    private data class AccessorDef(
        val bufferView: Int,
        val componentType: Int,
        val count: Int,
        val type: String,
        val min: List<Float>? = null,
        val max: List<Float>? = null,
    )

    private fun packGlb(
        modelName: String,
        primitives: List<PrimitiveWithMaterial>,
        materials: List<PcColladaMaterialInfo>,
    ): ByteArray {
        val bufferViews = ArrayList<BufferViewDef>(primitives.size * 4)
        val accessors = ArrayList<AccessorDef>(primitives.size * 4)

        data class GltfPrimRef(
            val posAccessor: Int,
            val normAccessor: Int,
            val uvAccessor: Int,
            val idxAccessor: Int,
            val idxCompType: Int,
            val materialIdx: Int?,
        )

        // Pass 1: compute exact 4-byte-aligned BIN layout, bufferViews, accessors, and bounds
        // without allocating temporary per-attribute ByteBuffers or a ByteArrayOutputStream.
        var binCursor = 0
        fun alignCursorTo4() {
            val rem = binCursor and 3
            if (rem != 0) binCursor += 4 - rem
        }

        val primRefs = ArrayList<GltfPrimRef>(primitives.size)
        for (prim in primitives) {
            val sm = prim.submesh
            val vCount = sm.positions.size / 3
            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            for (i in 0 until vCount) {
                val x = sm.positions[i * 3]; val y = sm.positions[i * 3 + 1]; val z = sm.positions[i * 3 + 2]
                if (x < minX) minX = x; if (y < minY) minY = y; if (z < minZ) minZ = z
                if (x > maxX) maxX = x; if (y > maxY) maxY = y; if (z > maxZ) maxZ = z
            }
            if (!minX.isFinite()) { minX = 0f; minY = 0f; minZ = 0f; maxX = 0f; maxY = 0f; maxZ = 0f }

            alignCursorTo4()
            val posLen = sm.positions.size * 4
            val posBv = bufferViews.size
            bufferViews += BufferViewDef(binCursor, posLen, TARGET_ARRAY_BUFFER)
            binCursor += posLen
            val posAcc = accessors.size
            accessors += AccessorDef(
                bufferView = posBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
                min = listOf(minX, minY, minZ),
                max = listOf(maxX, maxY, maxZ),
            )

            alignCursorTo4()
            val normLen = sm.normals.size * 4
            val normBv = bufferViews.size
            bufferViews += BufferViewDef(binCursor, normLen, TARGET_ARRAY_BUFFER)
            binCursor += normLen
            val normAcc = accessors.size
            accessors += AccessorDef(
                bufferView = normBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
            )

            alignCursorTo4()
            val uvLen = sm.uvs.size * 4
            val uvBv = bufferViews.size
            bufferViews += BufferViewDef(binCursor, uvLen, TARGET_ARRAY_BUFFER)
            binCursor += uvLen
            val uvAcc = accessors.size
            accessors += AccessorDef(
                bufferView = uvBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC2",
            )

            alignCursorTo4()
            val maxVert = (vCount - 1).coerceAtLeast(0)
            val idxCompType = if (maxVert <= 65535) COMPONENT_UNSIGNED_SHORT else COMPONENT_UNSIGNED_INT
            val idxLen = if (idxCompType == COMPONENT_UNSIGNED_SHORT) sm.indices.size * 2 else sm.indices.size * 4
            val idxBv = bufferViews.size
            bufferViews += BufferViewDef(binCursor, idxLen, TARGET_ELEMENT_ARRAY_BUFFER)
            binCursor += idxLen
            val idxAcc = accessors.size
            accessors += AccessorDef(
                bufferView = idxBv,
                componentType = idxCompType,
                count = sm.indices.size,
                type = "SCALAR",
            )

            primRefs += GltfPrimRef(posAcc, normAcc, uvAcc, idxAcc, idxCompType, prim.materialIndex)
        }
        alignCursorTo4()
        val binByteLength = binCursor

        val gltfRoot = buildJsonObject {
            putJsonObject("asset") {
                put("version", "2.0")
                put("generator", "Linkpoint Collada-to-glTF Converter")
            }
            put("scene", 0)
            putJsonArray("scenes") {
                addJsonObject {
                    put("name", modelName)
                    putJsonArray("nodes") { add(0) }
                }
            }
            putJsonArray("nodes") {
                addJsonObject {
                    put("name", modelName)
                    put("mesh", 0)
                }
            }
            putJsonArray("meshes") {
                addJsonObject {
                    put("name", modelName)
                    putJsonArray("primitives") {
                        for (pr in primRefs) {
                            addJsonObject {
                                putJsonObject("attributes") {
                                    put("POSITION", pr.posAccessor)
                                    put("NORMAL", pr.normAccessor)
                                    put("TEXCOORD_0", pr.uvAccessor)
                                }
                                put("indices", pr.idxAccessor)
                                put("mode", 4) // TRIANGLES
                                pr.materialIdx?.let { put("material", it) }
                            }
                        }
                    }
                }
            }
            if (materials.isNotEmpty()) {
                putJsonArray("materials") {
                    for (m in materials) {
                        addJsonObject {
                            put("name", m.name)
                            putJsonObject("pbrMetallicRoughness") {
                                putJsonArray("baseColorFactor") {
                                    for (c in m.baseColorFactor) add(JsonPrimitive(c))
                                }
                                put("metallicFactor", m.metallicFactor)
                                put("roughnessFactor", m.roughnessFactor)
                            }
                            if (m.emissiveFactor.any { it > 0.001f }) {
                                putJsonArray("emissiveFactor") {
                                    for (c in m.emissiveFactor) add(JsonPrimitive(c))
                                }
                            }
                        }
                    }
                }
            }
            putJsonArray("buffers") {
                addJsonObject {
                    put("byteLength", binByteLength)
                }
            }
            putJsonArray("bufferViews") {
                for (bv in bufferViews) {
                    addJsonObject {
                        put("buffer", 0)
                        put("byteOffset", bv.byteOffset)
                        put("byteLength", bv.byteLength)
                        put("target", bv.target)
                    }
                }
            }
            putJsonArray("accessors") {
                for (acc in accessors) {
                    addJsonObject {
                        put("bufferView", acc.bufferView)
                        put("componentType", acc.componentType)
                        put("count", acc.count)
                        put("type", acc.type)
                        acc.min?.let { mins ->
                            put("min", buildJsonArray { mins.forEach { add(JsonPrimitive(it)) } })
                        }
                        acc.max?.let { maxs ->
                            put("max", buildJsonArray { maxs.forEach { add(JsonPrimitive(it)) } })
                        }
                    }
                }
            }
        }

        // Serialize compact JSON once for the GLB JSON chunk.
        val compactJsonBytes = gltfRoot.toString().toByteArray(Charsets.UTF_8)
        val jsonPadding = (4 - (compactJsonBytes.size and 3)) and 3
        val paddedJsonLen = compactJsonBytes.size + jsonPadding
        val totalLen = 12 + 8 + paddedJsonLen + 8 + binByteLength

        // Pass 2: write header, JSON chunk, and all binary attributes/indices directly into one GLB ByteBuffer.
        val glb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(GLB_MAGIC)
        glb.putInt(GLB_VERSION)
        glb.putInt(totalLen)

        // JSON chunk (padded with ASCII space 0x20 per glTF 2.0 spec §4.4.2.2)
        glb.putInt(paddedJsonLen)
        glb.putInt(CHUNK_JSON)
        glb.put(compactJsonBytes)
        repeat(jsonPadding) { glb.put(0x20.toByte()) }

        // BIN chunk (4-byte padded with 0x00)
        glb.putInt(binByteLength)
        glb.putInt(CHUNK_BIN)
        val binStart = glb.position()

        fun padBinInPlace() {
            val rem = (glb.position() - binStart) and 3
            if (rem != 0) {
                repeat(4 - rem) { glb.put(0.toByte()) }
            }
        }

        for (i in primitives.indices) {
            val sm = primitives[i].submesh
            val ref = primRefs[i]

            padBinInPlace()
            for (v in sm.positions) glb.putFloat(v)

            padBinInPlace()
            for (v in sm.normals) glb.putFloat(v)

            padBinInPlace()
            for (v in sm.uvs) glb.putFloat(v)

            padBinInPlace()
            if (ref.idxCompType == COMPONENT_UNSIGNED_SHORT) {
                for (idx in sm.indices) glb.putShort(idx.coerceIn(0, 65535).toShort())
            } else {
                for (idx in sm.indices) glb.putInt(idx.coerceAtLeast(0))
            }
        }
        padBinInPlace()

        return glb.array()
    }

    private fun extractPrettyGltfJson(glbBytes: ByteArray): String {
        if (glbBytes.size < 20) return ""
        val buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(12)
        val jsonChunkLen = buf.int
        val chunkType = buf.int
        if (chunkType != CHUNK_JSON || jsonChunkLen < 0 || 20 + jsonChunkLen > glbBytes.size) return ""
        val compact = String(glbBytes, 20, jsonChunkLen, Charsets.UTF_8).trimEnd()
        val parsed = Json.parseToJsonElement(compact).jsonObject
        return prettyJson.encodeToString(JsonObject.serializer(), parsed)
    }
}
