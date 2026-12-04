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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.w3c.dom.Element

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
 */
data class PcColladaConversionResult(
    val modelName: String,
    val sourceUpAxis: String,
    val unitMeterScale: Float,
    val authoringTool: String,
    val convertedToYUp: Boolean,
    val appliedUnitScale: Boolean,
    val materials: List<PcColladaMaterialInfo>,
    val gltfJson: String,
    val glbBytes: ByteArray,
    val parsedModel: PcMeshUploadEncoder.ParsedModel,
    val diagnostics: PcMeshAssetDiagnosticReport,
    val conversionMs: Long,
) {
    val submeshCount: Int get() = parsedModel.submeshes.size
    val totalVertices: Int get() = parsedModel.totalVertices
    val totalTriangles: Int get() = parsedModel.totalTriangles
}

/**
 * Pure-Kotlin Collada 1.4/1.5 (`.dae`) to glTF 2.0 Binary (`.glb`) converter.
 *
 * Parses `<asset>`, `<library_materials>`, `<library_effects>`, and `<library_geometries>`
 * (`<triangles>` and `<polylist>`), applies optional axis/unit normalization, packs 4-byte-aligned
 * `POSITION`, `NORMAL`, `TEXCOORD_0`, and index accessors into a valid `.glb` container, and runs
 * [PcMeshAssetDiagnostics] so callers can surface reversed normals or inverted UVs prior to grid upload.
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

        val factory = DocumentBuilderFactory.newInstance()
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )) {
            runCatching { factory.setFeature(feature, value) }
        }
        factory.isExpandEntityReferences = false
        val doc = try {
            factory.newDocumentBuilder().parse(ByteArrayInputStream(daeBytes))
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Collada (.dae) XML: ${e.message ?: "parse error"}", e)
        }

        // 1. Parse <asset> metadata
        val assetEl = doc.getElementsByTagName("asset").item(0) as? Element
        val upAxis = firstChildByTag(assetEl, "up_axis")?.textContent?.trim()?.uppercase().orEmpty()
            .ifBlank { "Y_UP" }
        val unitMeter = firstChildByTag(assetEl, "unit")?.getAttribute("meter")?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f } ?: 1f
        val contributorEl = firstChildByTag(assetEl, "contributor")
        val authoringTool = firstChildByTag(contributorEl, "authoring_tool")?.textContent?.trim().orEmpty()
            .ifBlank { "Unknown" }

        val scale = if (options.applyUnitScale) unitMeter else 1f
        val rotateZUp = options.convertToYUp && upAxis == "Z_UP"
        val rotateXUp = options.convertToYUp && upAxis == "X_UP"

        // 2. Parse <library_effects> and <library_materials>
        val effectsById = parseEffects(doc.getElementsByTagName("effect"))
        val materials = ArrayList<PcColladaMaterialInfo>()
        val materialIndexById = LinkedHashMap<String, Int>()
        val matNodes = doc.getElementsByTagName("material")
        for (i in 0 until matNodes.length) {
            val matEl = matNodes.item(i) as? Element ?: continue
            val matId = matEl.getAttribute("id").ifBlank { continue }
            val matName = matEl.getAttribute("name").ifBlank { matId }
            val instEffect = firstChildByTag(matEl, "instance_effect")
            val effectId = instEffect?.getAttribute("url")?.removePrefix("#").orEmpty()
            val effectInfo = effectsById[effectId]
            val info = PcColladaMaterialInfo(
                id = matId,
                name = matName,
                baseColorFactor = effectInfo?.baseColorFactor ?: floatArrayOf(1f, 1f, 1f, 1f),
                metallicFactor = effectInfo?.metallicFactor ?: 0f,
                roughnessFactor = effectInfo?.roughnessFactor ?: 0.85f,
                emissiveFactor = effectInfo?.emissiveFactor ?: floatArrayOf(0f, 0f, 0f),
            )
            materialIndexById[matId] = materials.size
            if (matName.isNotBlank() && matName !in materialIndexById) {
                materialIndexById[matName] = materials.size
            }
            materials += info
        }

        // Also map material symbol -> target id from <bind_material><instance_material>
        val symbolToMaterialIdx = HashMap<String, Int>()
        val instMats = doc.getElementsByTagName("instance_material")
        for (i in 0 until instMats.length) {
            val im = instMats.item(i) as? Element ?: continue
            val symbol = im.getAttribute("symbol")
            val target = im.getAttribute("target").removePrefix("#")
            val idx = materialIndexById[target]
            if (symbol.isNotBlank() && idx != null) {
                symbolToMaterialIdx[symbol] = idx
            }
        }

        // 3. Parse <library_geometries>
        val primitives = ArrayList<PrimitiveWithMaterial>()
        val geometries = doc.getElementsByTagName("geometry")
        for (gIdx in 0 until geometries.length) {
            val geomEl = geometries.item(gIdx) as? Element ?: continue
            val geomName = geomEl.getAttribute("name").ifBlank {
                geomEl.getAttribute("id").ifBlank { "Geometry #$gIdx" }
            }
            val meshEl = firstChildByTag(geomEl, "mesh") ?: continue

            val floatArrays = HashMap<String, Pair<FloatArray, Int>>()
            for (src in childElementsByTag(meshEl, "source")) {
                val srcId = src.getAttribute("id")
                val fa = firstChildByTag(src, "float_array")?.textContent.orEmpty()
                val floats = parseFloatList(fa)
                val accessor = firstChildByTag(firstChildByTag(src, "technique_common"), "accessor")
                val stride = accessor?.getAttribute("stride")?.toIntOrNull() ?: 3
                if (srcId.isNotBlank() && floats.isNotEmpty()) {
                    floatArrays[srcId] = floats to stride
                }
            }

            val vertexPosMap = HashMap<String, String>()
            val vertexNormMap = HashMap<String, String>()
            val vertexUvMap = HashMap<String, String>()
            for (vertsEl in childElementsByTag(meshEl, "vertices")) {
                val vid = vertsEl.getAttribute("id")
                if (vid.isBlank()) continue
                for (inp in childElementsByTag(vertsEl, "input")) {
                    val ref = inp.getAttribute("source").removePrefix("#")
                    if (ref.isBlank()) continue
                    when (inp.getAttribute("semantic")) {
                        "POSITION" -> vertexPosMap[vid] = ref
                        "NORMAL" -> vertexNormMap[vid] = ref
                        "TEXCOORD" -> if (vid !in vertexUvMap) vertexUvMap[vid] = ref
                    }
                }
            }

            val primGroups = childElementsByTag(meshEl, "triangles") + childElementsByTag(meshEl, "polylist")
            for ((pIdx, pg) in primGroups.withIndex()) {
                val inputs = childElementsByTag(pg, "input")
                if (inputs.isEmpty()) continue
                var maxOffset = 0
                var posSrcId: String? = null; var posOffset = -1
                var normSrcId: String? = null; var normOffset = -1
                var uvSrcId: String? = null; var uvOffset = -1
                for (inp in inputs) {
                    val sem = inp.getAttribute("semantic")
                    val off = inp.getAttribute("offset").toIntOrNull() ?: 0
                    maxOffset = max(maxOffset, off)
                    val rawSrc = inp.getAttribute("source").removePrefix("#")
                    when (sem) {
                        "VERTEX" -> {
                            posSrcId = vertexPosMap[rawSrc] ?: rawSrc
                            posOffset = off
                            if (normSrcId == null && rawSrc in vertexNormMap) {
                                normSrcId = vertexNormMap[rawSrc]
                                normOffset = off
                            }
                            if (uvSrcId == null && rawSrc in vertexUvMap) {
                                uvSrcId = vertexUvMap[rawSrc]
                                uvOffset = off
                            }
                        }
                        "POSITION" -> { posSrcId = rawSrc; posOffset = off }
                        "NORMAL" -> { normSrcId = rawSrc; normOffset = off }
                        "TEXCOORD" -> if (uvSrcId == null) { uvSrcId = rawSrc; uvOffset = off }
                    }
                }
                val posData = posSrcId?.let { floatArrays[it] } ?: continue
                val normData = normSrcId?.let { floatArrays[it] }
                val uvData = uvSrcId?.let { floatArrays[it] }
                val stride = maxOffset + 1

                val pText = firstChildByTag(pg, "p")?.textContent.orEmpty()
                val rawIndices = parseIntList(pText)
                if (rawIndices.size < stride * 3) continue

                val vcountList = if (pg.tagName == "polylist") {
                    parseIntList(firstChildByTag(pg, "vcount")?.textContent.orEmpty())
                } else {
                    IntArray(0)
                }

                val cornerCount = rawIndices.size / stride
                val triCorners = ArrayList<Int>(cornerCount)
                if (vcountList.isEmpty()) {
                    for (c in 0 until cornerCount - (cornerCount % 3)) triCorners += c
                } else {
                    var cursor = 0
                    for (vc in vcountList) {
                        if (cursor + vc > cornerCount) break
                        for (k in 1 until vc - 1) {
                            triCorners += cursor
                            triCorners += cursor + k
                            triCorners += cursor + k + 1
                        }
                        cursor += vc
                    }
                }
                if (triCorners.size < 3) continue

                val vertKeyMap = LinkedHashMap<String, Int>()
                val outPos = ArrayList<Float>()
                val outNorm = ArrayList<Float>()
                val outUv = ArrayList<Float>()
                val outIdx = IntArray(triCorners.size)

                for ((i, corner) in triCorners.withIndex()) {
                    val base = corner * stride
                    val pi = rawIndices[base + posOffset]
                    val ni = if (normOffset >= 0) rawIndices[base + normOffset] else -1
                    val ui = if (uvOffset >= 0) rawIndices[base + uvOffset] else -1
                    val key = "$pi/$ni/$ui"
                    val mapped = vertKeyMap.getOrPut(key) {
                        val idx = vertKeyMap.size
                        val pStride = posData.second
                        val rx = posData.first.getOrElse(pi * pStride) { 0f } * scale
                        val ry = posData.first.getOrElse(pi * pStride + 1) { 0f } * scale
                        val rz = posData.first.getOrElse(pi * pStride + 2) { 0f } * scale
                        transformVec3(rx, ry, rz, rotateZUp, rotateXUp, outPos)

                        if (normData != null && ni >= 0) {
                            val nStride = normData.second
                            val nx = normData.first.getOrElse(ni * nStride) { 0f }
                            val ny = normData.first.getOrElse(ni * nStride + 1) { 0f }
                            val nz = normData.first.getOrElse(ni * nStride + 2) { 1f }
                            transformVec3(nx, ny, nz, rotateZUp, rotateXUp, outNorm)
                        }
                        if (uvData != null && ui >= 0) {
                            val uStride = uvData.second
                            outUv += uvData.first.getOrElse(ui * uStride) { 0f }
                            outUv += uvData.first.getOrElse(ui * uStride + 1) { 0f }
                        }
                        idx
                    }
                    outIdx[i] = mapped
                }

                val posArr = outPos.toFloatArray()
                val normArr = if (outNorm.size == posArr.size) {
                    normalizeVec3Array(outNorm.toFloatArray())
                } else {
                    computeNormals(posArr, outIdx)
                }
                val uvArr = if (outUv.size == (posArr.size / 3) * 2) {
                    outUv.toFloatArray()
                } else {
                    FloatArray((posArr.size / 3) * 2)
                }

                val matSym = pg.getAttribute("material")
                val matIdx = symbolToMaterialIdx[matSym] ?: materialIndexById[matSym]
                primitives += PrimitiveWithMaterial(
                    submesh = PcMeshUploadEncoder.SubmeshInput("$geomName #$pIdx", posArr, normArr, uvArr, outIdx),
                    materialIndex = matIdx,
                )
            }
        }

        require(primitives.isNotEmpty()) { "Collada file contains no triangulated mesh geometry" }

        val modelName = fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }
        val (gltfJson, glbBytes) = packGlb(modelName, primitives, materials)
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
            gltfJson = gltfJson,
            glbBytes = glbBytes,
            parsedModel = parsedModel,
            diagnostics = diagnostics,
            conversionMs = elapsedMs,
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
    ): Pair<String, ByteArray> {
        val binOut = ByteArrayOutputStream()
        val bufferViews = ArrayList<BufferViewDef>()
        val accessors = ArrayList<AccessorDef>()

        fun padBinTo4() {
            val rem = binOut.size() % 4
            if (rem != 0) {
                repeat(4 - rem) { binOut.write(0) }
            }
        }

        fun appendFloats(arr: FloatArray, target: Int): Int {
            padBinTo4()
            val offset = binOut.size()
            val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in arr) bb.putFloat(v)
            binOut.write(bb.array())
            val bvIdx = bufferViews.size
            bufferViews += BufferViewDef(offset, arr.size * 4, target)
            return bvIdx
        }

        fun appendIndices(indices: IntArray, maxVert: Int): Pair<Int, Int> {
            padBinTo4()
            val offset = binOut.size()
            return if (maxVert <= 65535) {
                val bb = ByteBuffer.allocate(indices.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in indices) bb.putShort(i.coerceIn(0, 65535).toShort())
                binOut.write(bb.array())
                val bvIdx = bufferViews.size
                bufferViews += BufferViewDef(offset, indices.size * 2, TARGET_ELEMENT_ARRAY_BUFFER)
                bvIdx to COMPONENT_UNSIGNED_SHORT
            } else {
                val bb = ByteBuffer.allocate(indices.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in indices) bb.putInt(i.coerceAtLeast(0))
                binOut.write(bb.array())
                val bvIdx = bufferViews.size
                bufferViews += BufferViewDef(offset, indices.size * 4, TARGET_ELEMENT_ARRAY_BUFFER)
                bvIdx to COMPONENT_UNSIGNED_INT
            }
        }

        data class GltfPrimRef(
            val posAccessor: Int,
            val normAccessor: Int,
            val uvAccessor: Int,
            val idxAccessor: Int,
            val materialIdx: Int?,
        )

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

            val posBv = appendFloats(sm.positions, TARGET_ARRAY_BUFFER)
            val posAcc = accessors.size
            accessors += AccessorDef(
                bufferView = posBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
                min = listOf(minX, minY, minZ),
                max = listOf(maxX, maxY, maxZ),
            )

            val normBv = appendFloats(sm.normals, TARGET_ARRAY_BUFFER)
            val normAcc = accessors.size
            accessors += AccessorDef(
                bufferView = normBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC3",
            )

            val uvBv = appendFloats(sm.uvs, TARGET_ARRAY_BUFFER)
            val uvAcc = accessors.size
            accessors += AccessorDef(
                bufferView = uvBv,
                componentType = COMPONENT_FLOAT,
                count = vCount,
                type = "VEC2",
            )

            val (idxBv, idxCompType) = appendIndices(sm.indices, (vCount - 1).coerceAtLeast(0))
            val idxAcc = accessors.size
            accessors += AccessorDef(
                bufferView = idxBv,
                componentType = idxCompType,
                count = sm.indices.size,
                type = "SCALAR",
            )

            primRefs += GltfPrimRef(posAcc, normAcc, uvAcc, idxAcc, prim.materialIndex)
        }

        padBinTo4()
        val binBytes = binOut.toByteArray()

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
                    put("byteLength", binBytes.size)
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

        val compactJsonBytes = gltfRoot.toString().toByteArray(Charsets.UTF_8)
        val jsonPadding = (4 - (compactJsonBytes.size % 4)) % 4
        val paddedJsonLen = compactJsonBytes.size + jsonPadding
        val totalLen = 12 + 8 + paddedJsonLen + 8 + binBytes.size

        val glb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(GLB_MAGIC)
        glb.putInt(GLB_VERSION)
        glb.putInt(totalLen)

        // JSON chunk (padded with ASCII space 0x20 per glTF 2.0 spec §4.4.2.2)
        glb.putInt(paddedJsonLen)
        glb.putInt(CHUNK_JSON)
        glb.put(compactJsonBytes)
        repeat(jsonPadding) { glb.put(0x20.toByte()) }

        // BIN chunk (already 4-byte padded with 0x00)
        glb.putInt(binBytes.size)
        glb.putInt(CHUNK_BIN)
        glb.put(binBytes)

        val readableJson = prettyJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), gltfRoot)
        return readableJson to glb.array()
    }

    private fun parseEffects(effectNodes: org.w3c.dom.NodeList): Map<String, PcColladaMaterialInfo> {
        val out = HashMap<String, PcColladaMaterialInfo>()
        for (i in 0 until effectNodes.length) {
            val eff = effectNodes.item(i) as? Element ?: continue
            val id = eff.getAttribute("id").ifBlank { continue }
            val profile = firstChildByTag(eff, "profile_COMMON") ?: continue
            val tech = firstChildByTag(profile, "technique") ?: continue
            val shader = firstChildByTag(tech, "phong")
                ?: firstChildByTag(tech, "blinn")
                ?: firstChildByTag(tech, "lambert")
                ?: firstChildByTag(tech, "constant")
                ?: continue
            val diffuseColor = firstChildByTag(firstChildByTag(shader, "diffuse"), "color")
                ?.textContent?.let(::parseFloatList)
            val emissionColor = firstChildByTag(firstChildByTag(shader, "emission"), "color")
                ?.textContent?.let(::parseFloatList)
            val shininess = firstChildByTag(firstChildByTag(shader, "shininess"), "float")
                ?.textContent?.trim()?.toFloatOrNull()
            val baseColor = if (diffuseColor != null && diffuseColor.size >= 3) {
                floatArrayOf(
                    diffuseColor[0].coerceIn(0f, 1f),
                    diffuseColor[1].coerceIn(0f, 1f),
                    diffuseColor[2].coerceIn(0f, 1f),
                    diffuseColor.getOrElse(3) { 1f }.coerceIn(0f, 1f),
                )
            } else {
                floatArrayOf(1f, 1f, 1f, 1f)
            }
            val emissive = if (emissionColor != null && emissionColor.size >= 3) {
                floatArrayOf(
                    emissionColor[0].coerceIn(0f, 1f),
                    emissionColor[1].coerceIn(0f, 1f),
                    emissionColor[2].coerceIn(0f, 1f),
                )
            } else {
                floatArrayOf(0f, 0f, 0f)
            }
            // Convert Collada Phong/Blinn shininess (0..128) to approximate PBR roughness (1..0.15)
            val roughness = if (shininess != null && shininess >= 0f) {
                (1f - (shininess.coerceIn(0f, 128f) / 128f) * 0.85f).coerceIn(0.15f, 1f)
            } else {
                0.85f
            }
            out[id] = PcColladaMaterialInfo(
                id = id,
                name = id,
                baseColorFactor = baseColor,
                metallicFactor = 0f,
                roughnessFactor = roughness,
                emissiveFactor = emissive,
            )
        }
        return out
    }

    private fun transformVec3(
        x: Float,
        y: Float,
        z: Float,
        rotateZUp: Boolean,
        rotateXUp: Boolean,
        dst: MutableList<Float>,
    ) {
        when {
            rotateZUp -> {
                // Right-handed Z-up -> Y-up (-90° around X): (x, y, z) -> (x, z, -y)
                dst += x
                dst += z
                dst += -y
            }
            rotateXUp -> {
                // Right-handed X-up -> Y-up (+90° around Z): (x, y, z) -> (-y, x, z)
                dst += -y
                dst += x
                dst += z
            }
            else -> {
                dst += x
                dst += y
                dst += z
            }
        }
    }

    private fun normalizeVec3Array(n: FloatArray): FloatArray {
        var i = 0
        while (i + 2 < n.size) {
            val l = sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2])
            if (l > 1e-12f) {
                n[i] /= l; n[i + 1] /= l; n[i + 2] /= l
            } else {
                n[i] = 0f; n[i + 1] = 1f; n[i + 2] = 0f
            }
            i += 3
        }
        return n
    }

    private fun computeNormals(p: FloatArray, idx: IntArray): FloatArray {
        val n = FloatArray(p.size)
        var i = 0
        while (i + 2 < idx.size) {
            val a = idx[i] * 3; val b = idx[i + 1] * 3; val c = idx[i + 2] * 3
            if (a + 2 < p.size && b + 2 < p.size && c + 2 < p.size) {
                val ux = p[b] - p[a]; val uy = p[b + 1] - p[a + 1]; val uz = p[b + 2] - p[a + 2]
                val vx = p[c] - p[a]; val vy = p[c + 1] - p[a + 1]; val vz = p[c + 2] - p[a + 2]
                val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
                for (q in intArrayOf(a, b, c)) { n[q] += nx; n[q + 1] += ny; n[q + 2] += nz }
            }
            i += 3
        }
        return normalizeVec3Array(n)
    }

    private fun firstChildByTag(parent: Element?, tag: String): Element? {
        parent ?: return null
        var node = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) return node
            node = node.nextSibling
        }
        return null
    }

    private fun childElementsByTag(parent: Element, tag: String): List<Element> {
        val out = ArrayList<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) out += node
            node = node.nextSibling
        }
        return out
    }

    private fun parseFloatList(raw: String): FloatArray {
        if (raw.isBlank()) return FloatArray(0)
        val list = ArrayList<Float>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toFloatOrNull()?.let { list += it }
        }
        return list.toFloatArray()
    }

    private fun parseIntList(raw: String): IntArray {
        if (raw.isBlank()) return IntArray(0)
        val list = ArrayList<Int>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toIntOrNull()?.let { list += it }
        }
        return list.toIntArray()
    }
}
