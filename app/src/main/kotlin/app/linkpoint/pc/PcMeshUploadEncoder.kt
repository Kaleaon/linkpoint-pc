/**
 * Bridge port of the Android trunk's `core/scene/MeshUploadEncoder`
 * (Android 6bb511b5, mirror cycle 121) — `.glb` / `.gltf` / `.dae` parsing
 * + LLMesh encoding. 1:1 port incl. the multi-buffer `bufferView["buffer"]`
 * read; DELETE when linkpoint-base lands its own in commonMain (O-C120-BASE).
 *
 * The two `LlsdBinary.encode` calls go through [PcLlsdBinary] — base
 * `LlsdBinary` has parse only, no encoder (T-C120-8).
 */
package app.linkpoint.pc

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.Deflater
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Parses Collada (`.dae`) and binary glTF 2.0 (`.glb`) 3D models into submeshes and encodes them
 * into the Second Life / OpenSim `LLMesh` binary format so they can be uploaded to inventory
 * and previewed/decoded identically via [LlMesh].
 */
object PcMeshUploadEncoder {

    private const val MAX_GLTF_VERTEX_COUNT = 65535
    private const val MAX_GLTF_INDEX_COUNT = 1_000_000

    data class SubmeshInput(
        val name: String,
        val positions: FloatArray,
        val normals: FloatArray,
        val uvs: FloatArray,
        val indices: IntArray,
    )

    data class ParsedModel(
        val name: String,
        val submeshes: List<SubmeshInput>,
    ) {
        val totalTriangles: Int get() = submeshes.sumOf { it.indices.size / 3 }
        val totalVertices: Int get() = submeshes.sumOf { it.positions.size / 3 }
    }

    /** Parse a `.glb` (magic `glTF`), `.gltf` (glTF 2.0 JSON), or `.dae` (Collada XML) payload into normalized submeshes. */
    fun parseModel(bytes: ByteArray, fileName: String = "mesh.dae"): ParsedModel {
        val isGlb = bytes.size >= 12 &&
            bytes[0] == 0x67.toByte() && bytes[1] == 0x6C.toByte() &&
            bytes[2] == 0x54.toByte() && bytes[3] == 0x46.toByte()
        val lower = fileName.lowercase()
        val startsWithJson = bytes.firstOrNull { !Char(it.toInt() and 0xFFFF).isWhitespace() } == '{'.code.toByte()
        return when {
            isGlb || lower.endsWith(".glb") -> parseGlb(bytes, fileName)
            lower.endsWith(".gltf") || startsWithJson -> parseGltfJson(bytes, fileName)
            else -> parseCollada(bytes, fileName)
        }
    }

    /** Encode [ParsedModel] into a Second Life / OpenSim `LLMesh` binary asset byte array. */
    fun encodeToLlMesh(model: ParsedModel): ByteArray {
        require(model.submeshes.isNotEmpty()) { "Model contains no triangle geometry" }
        val submeshMaps = model.submeshes.map { sm ->
            val vertCount = sm.positions.size / 3
            require(vertCount > 0 && vertCount <= 65535) { "Submesh vertex count $vertCount out of bounds (1..65535)" }
            require(sm.indices.size >= 3) { "Submesh has no triangles" }

            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            for (i in 0 until vertCount) {
                val x = sm.positions[i * 3]; val y = sm.positions[i * 3 + 1]; val z = sm.positions[i * 3 + 2]
                if (x < minX) minX = x; if (y < minY) minY = y; if (z < minZ) minZ = z
                if (x > maxX) maxX = x; if (y > maxY) maxY = y; if (z > maxZ) maxZ = z
            }
            if (maxX - minX < 1e-6f) maxX = minX + 1e-4f
            if (maxY - minY < 1e-6f) maxY = minY + 1e-4f
            if (maxZ - minZ < 1e-6f) maxZ = minZ + 1e-4f

            var minU = 0f; var minV = 0f; var maxU = 1f; var maxV = 1f
            if (sm.uvs.size >= vertCount * 2) {
                minU = Float.POSITIVE_INFINITY; minV = Float.POSITIVE_INFINITY
                maxU = Float.NEGATIVE_INFINITY; maxV = Float.NEGATIVE_INFINITY
                for (i in 0 until vertCount) {
                    val u = sm.uvs[i * 2]; val v = sm.uvs[i * 2 + 1]
                    if (u < minU) minU = u; if (v < minV) minV = v
                    if (u > maxU) maxU = u; if (v > maxV) maxV = v
                }
            }
            if (maxU - minU < 1e-6f) maxU = minU + 1f
            if (maxV - minV < 1e-6f) maxV = minV + 1f

            val posBytes = ByteArray(vertCount * 6)
            val normBytes = ByteArray(vertCount * 6)
            val uvBytes = ByteArray(vertCount * 4)
            for (i in 0 until vertCount) {
                putU16(posBytes, i * 6, quantize(sm.positions[i * 3], minX, maxX))
                putU16(posBytes, i * 6 + 2, quantize(sm.positions[i * 3 + 1], minY, maxY))
                putU16(posBytes, i * 6 + 4, quantize(sm.positions[i * 3 + 2], minZ, maxZ))

                val nx = sm.normals.getOrElse(i * 3) { 0f }
                val ny = sm.normals.getOrElse(i * 3 + 1) { 0f }
                val nz = sm.normals.getOrElse(i * 3 + 2) { 1f }
                putU16(normBytes, i * 6, quantize(nx.coerceIn(-1f, 1f), -1f, 1f))
                putU16(normBytes, i * 6 + 2, quantize(ny.coerceIn(-1f, 1f), -1f, 1f))
                putU16(normBytes, i * 6 + 4, quantize(nz.coerceIn(-1f, 1f), -1f, 1f))

                val u = sm.uvs.getOrElse(i * 2) { 0f }
                val v = sm.uvs.getOrElse(i * 2 + 1) { 0f }
                putU16(uvBytes, i * 4, quantize(u, minU, maxU))
                putU16(uvBytes, i * 4 + 2, quantize(v, minV, maxV))
            }

            val triCountAligned = sm.indices.size - (sm.indices.size % 3)
            val triBytes = ByteArray(triCountAligned * 2)
            for (i in 0 until triCountAligned) {
                putU16(triBytes, i * 2, sm.indices[i].coerceIn(0, vertCount - 1))
            }

            linkedMapOf<String, Any?>(
                "PositionDomain" to linkedMapOf(
                    "Min" to listOf(minX.toDouble(), minY.toDouble(), minZ.toDouble()),
                    "Max" to listOf(maxX.toDouble(), maxY.toDouble(), maxZ.toDouble()),
                ),
                "Position" to posBytes,
                "Normal" to normBytes,
                "TexCoord0Domain" to linkedMapOf(
                    "Min" to listOf(minU.toDouble(), minV.toDouble()),
                    "Max" to listOf(maxU.toDouble(), maxV.toDouble()),
                ),
                "TexCoord0" to uvBytes,
                "TriangleList" to triBytes,
            )
        }

        val highBlock = deflate(PcLlsdBinary.encode(submeshMaps))
        val header = PcLlsdBinary.encode(
            linkedMapOf(
                "version" to 1,
                "creator" to "Linkpoint Mesh Uploader",
                "high_lod" to linkedMapOf("offset" to 0, "size" to highBlock.size),
            ),
        )
        return ByteArray(header.size + highBlock.size).also { out ->
            System.arraycopy(header, 0, out, 0, header.size)
            System.arraycopy(highBlock, 0, out, header.size, highBlock.size)
        }
    }

    fun parseCollada(xmlBytes: ByteArray, fileName: String = "mesh.dae"): ParsedModel {
        val doc = PcXmlSupport.parseDocument(xmlBytes)
        val submeshes = PcColladaGeometryParser.parseGeometries(
            doc = doc,
            options = PcColladaGeometryParser.ParseOptions(
                resolveVertexNormalsAndUvs = false,
                normalizeProvidedNormals = false,
                fallbackNormalX = 0f,
                fallbackNormalY = 0f,
                fallbackNormalZ = 1f,
            ),
        ).map { it.submesh }
        return ParsedModel(fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "ColladaMesh" }, submeshes)
    }

    fun parseGlb(bytes: ByteArray, fileName: String = "model.glb"): ParsedModel {
        require(bytes.size >= 20) { "GLB file too small" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        require(magic == 0x46546C67) { "Not a valid binary glTF (.glb) file" }
        buf.int // version
        buf.int // total length

        var jsonText: String? = null
        var binChunk: ByteArray? = null
        while (buf.remaining() >= 8) {
            val chunkLen = buf.int
            val chunkType = buf.int
            require(chunkLen >= 0 && chunkLen <= buf.remaining()) { "Truncated GLB chunk" }
            val data = ByteArray(chunkLen)
            buf.get(data)
            when (chunkType) {
                0x4E4F534A -> jsonText = data.toString(Charsets.UTF_8)
                0x004E4942 -> binChunk = data
            }
        }
        val jsonStr = jsonText ?: throw IllegalArgumentException("GLB missing JSON chunk")
        val bin = binChunk ?: ByteArray(0)
        return parseGltfDocument(jsonStr, listOf(bin), fileName)
    }

    /** Parse a standalone `.gltf` JSON file whose `buffers[].uri` uses embedded base64 `data:` URIs. */
    fun parseGltfJson(bytes: ByteArray, fileName: String = "model.gltf"): ParsedModel {
        val jsonStr = bytes.toString(Charsets.UTF_8)
        val root = Json.parseToJsonElement(jsonStr).jsonObject
        val buffersArr = root["buffers"]?.jsonArray.orEmpty()
        val decodedBuffers = buffersArr.map { elem ->
            val uri = elem.jsonObject["uri"]?.jsonPrimitive?.content.orEmpty()
            val marker = ";base64,"
            val idx = uri.indexOf(marker)
            if (uri.startsWith("data:") && idx >= 0) {
                Base64.getDecoder().decode(uri.substring(idx + marker.length).trim())
            } else {
                throw IllegalArgumentException(
                    "External .bin buffers in .gltf files are not self-contained. Export as binary .glb or embedded .gltf.",
                )
            }
        }
        return parseGltfDocument(jsonStr, decodedBuffers, fileName)
    }

    private fun parseGltfDocument(jsonStr: String, buffers: List<ByteArray>, fileName: String): ParsedModel {
        val root = Json.parseToJsonElement(jsonStr).jsonObject
        val accessors = root["accessors"]?.jsonArray.orEmpty()
        val bufferViews = root["bufferViews"]?.jsonArray.orEmpty()
        val meshes = root["meshes"]?.jsonArray.orEmpty()
        val submeshes = ArrayList<SubmeshInput>()

        fun JsonObject.optionalNonNegativeLong(key: String, default: Long): Long? {
            val elem = this[key] ?: return default
            val value = (elem as? JsonPrimitive)?.longOrNull ?: return null
            return if (value >= 0L) value else null
        }

        fun readFloats(accessorIdx: Int, components: Int): FloatArray? {
            if (components <= 0) return null
            val acc = accessors.getOrNull(accessorIdx)?.jsonObject ?: return null
            if (acc.containsKey("componentType")) {
                val compType = (acc["componentType"] as? JsonPrimitive)?.intOrNull ?: return null
                if (compType != 5126) return null
            }
            val bvIdx = (acc["bufferView"] as? JsonPrimitive)?.intOrNull ?: return null
            val bv = bufferViews.getOrNull(bvIdx)?.jsonObject ?: return null
            val bufIdx = if (bv.containsKey("buffer")) {
                (bv["buffer"] as? JsonPrimitive)?.intOrNull ?: return null
            } else {
                0
            }
            val bin = buffers.getOrNull(bufIdx) ?: return null
            val binLen = bin.size.toLong()
            val elemBytes = components.toLong() * 4L
            val viewOffset = bv.optionalNonNegativeLong("byteOffset", 0L) ?: return null
            val accOffset = acc.optionalNonNegativeLong("byteOffset", 0L) ?: return null
            val byteStride = bv.optionalNonNegativeLong("byteStride", elemBytes) ?: return null
            val viewLength = if (bv.containsKey("byteLength")) {
                bv.optionalNonNegativeLong("byteLength", -1L) ?: return null
            } else {
                null
            }
            val count = (acc["count"] as? JsonPrimitive)?.intOrNull ?: return null
            if (count !in 1..MAX_GLTF_VERTEX_COUNT) return null
            if (byteStride < elemBytes) return null
            if (viewOffset > binLen || accOffset > binLen) return null
            if (count > 1 && byteStride > binLen) return null
            val accEndInView = accOffset + (count - 1).toLong() * byteStride + elemBytes
            if (viewLength != null && accEndInView > viewLength) return null
            val accEndInBin = viewOffset + accEndInView
            if (accEndInBin > binLen) return null
            val out = FloatArray(count * components)
            val bBuf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val base = (viewOffset + accOffset + i.toLong() * byteStride).toInt()
                for (c in 0 until components) {
                    out[i * components + c] = bBuf.getFloat(base + c * 4)
                }
            }
            return out
        }

        fun readIndices(accessorIdx: Int): IntArray? {
            val acc = accessors.getOrNull(accessorIdx)?.jsonObject ?: return null
            val bvIdx = (acc["bufferView"] as? JsonPrimitive)?.intOrNull ?: return null
            val bv = bufferViews.getOrNull(bvIdx)?.jsonObject ?: return null
            val bufIdx = if (bv.containsKey("buffer")) {
                (bv["buffer"] as? JsonPrimitive)?.intOrNull ?: return null
            } else {
                0
            }
            val bin = buffers.getOrNull(bufIdx) ?: return null
            val binLen = bin.size.toLong()
            val viewOffset = bv.optionalNonNegativeLong("byteOffset", 0L) ?: return null
            val accOffset = acc.optionalNonNegativeLong("byteOffset", 0L) ?: return null
            val viewLength = if (bv.containsKey("byteLength")) {
                bv.optionalNonNegativeLong("byteLength", -1L) ?: return null
            } else {
                null
            }
            val count = (acc["count"] as? JsonPrimitive)?.intOrNull ?: return null
            if (count !in 1..MAX_GLTF_INDEX_COUNT) return null
            val compType = (acc["componentType"] as? JsonPrimitive)?.intOrNull ?: return null
            val elemBytes = when (compType) {
                5121 -> 1L
                5123 -> 2L
                5125 -> 4L
                else -> return null
            }
            if (viewOffset > binLen || accOffset > binLen) return null
            val accEndInView = accOffset + count.toLong() * elemBytes
            if (viewLength != null && accEndInView > viewLength) return null
            val accEndInBin = viewOffset + accEndInView
            if (accEndInBin > binLen) return null
            val out = IntArray(count)
            val bBuf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            val base = (viewOffset + accOffset).toInt()
            for (i in 0 until count) {
                when (compType) {
                    5121 -> out[i] = bin[base + i].toInt() and 0xFF
                    5123 -> out[i] = bBuf.getShort(base + i * 2).toInt() and 0xFFFF
                    5125 -> out[i] = bBuf.getInt(base + i * 4)
                }
            }
            return out
        }

        for ((mIdx, mElem) in meshes.withIndex()) {
            val mObj = mElem.jsonObject
            val mName = mObj["name"]?.jsonPrimitive?.content ?: "Mesh #$mIdx"
            val primitives = mObj["primitives"]?.jsonArray.orEmpty()
            for ((pIdx, pElem) in primitives.withIndex()) {
                val pObj = pElem.jsonObject
                val attrs = pObj["attributes"]?.jsonObject ?: continue
                val posIdx = attrs["POSITION"]?.jsonPrimitive?.intOrNull ?: continue
                val positions = readFloats(posIdx, 3) ?: continue
                val vertCount = positions.size / 3
                val indicesElem = pObj["indices"]?.takeIf { it !is JsonNull }
                val indices = if (indicesElem != null) {
                    val idxAcc = (indicesElem as? JsonPrimitive)?.intOrNull ?: continue
                    readIndices(idxAcc) ?: continue
                } else {
                    IntArray(vertCount) { it }
                }
                val normals = attrs["NORMAL"]?.jsonPrimitive?.intOrNull?.let { readFloats(it, 3) }
                    ?: PcColladaGeometryParser.computeNormals(positions, indices, 0f, 0f, 1f)
                val uvs = attrs["TEXCOORD_0"]?.jsonPrimitive?.intOrNull?.let { readFloats(it, 2) }
                    ?: FloatArray(vertCount * 2)
                submeshes += SubmeshInput("$mName #$pIdx", positions, normals, uvs, indices)
            }
        }
        return ParsedModel(fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "GltfMesh" }, submeshes)
    }

    private fun quantize(v: Float, minV: Float, maxV: Float): Int {
        val span = maxV - minV
        if (span <= 1e-7f) return 0
        return (((v - minV) / span).coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)
    }

    private fun putU16(dst: ByteArray, offset: Int, v: Int) {
        dst[offset] = (v and 0xFF).toByte()
        dst[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun deflate(raw: ByteArray): ByteArray {
        val def = Deflater()
        return try {
            def.setInput(raw)
            def.finish()
            val out = ByteArrayOutputStream(raw.size)
            val buf = ByteArray(4096)
            while (!def.finished()) {
                val n = def.deflate(buf)
                if (n > 0) out.write(buf, 0, n) else break
            }
            out.toByteArray()
        } finally {
            def.end()
        }
    }
}
