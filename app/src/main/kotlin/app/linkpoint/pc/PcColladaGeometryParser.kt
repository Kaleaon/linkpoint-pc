package app.linkpoint.pc

import app.linkpoint.pc.PcXmlSupport.childElementsByTag
import app.linkpoint.pc.PcXmlSupport.firstChildByTag
import kotlin.math.max
import kotlin.math.sqrt
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Shared internal COLLADA `<library_geometries>` parser and vector/list helpers
 * used by [PcColladaToGltfConverter] and [PcMeshUploadEncoder].
 *
 * Caller-specific semantics (axis/unit transforms, `<vertices>` NORMAL/TEXCOORD
 * resolution, normalization of provided normals, and zero-length normal fallback
 * vectors) are passed explicitly via [ParseOptions] and method parameters so
 * both callers preserve their exact behavior.
 */
internal object PcColladaGeometryParser {

    data class ParseOptions(
        val scale: Float = 1f,
        val rotateZUp: Boolean = false,
        val rotateXUp: Boolean = false,
        val resolveVertexNormalsAndUvs: Boolean = false,
        val normalizeProvidedNormals: Boolean = false,
        val fallbackNormalX: Float = 0f,
        val fallbackNormalY: Float = 0f,
        val fallbackNormalZ: Float = 1f,
    )

    data class ParsedGeometry(
        val submesh: PcMeshUploadEncoder.SubmeshInput,
        val materialSymbol: String,
    )

    fun parseGeometries(
        doc: Document,
        options: ParseOptions = ParseOptions(),
    ): List<ParsedGeometry> {
        val geometries = doc.getElementsByTagName("geometry")
        val results = ArrayList<ParsedGeometry>()

        for (gIdx in 0 until geometries.length) {
            val geomEl = geometries.item(gIdx) as? Element ?: continue
            val geomName = geomEl.getAttribute("name").ifBlank {
                geomEl.getAttribute("id").ifBlank { "Geometry #$gIdx" }
            }
            val meshEl = firstChildByTag(geomEl, "mesh") ?: continue

            val floatArrays = HashMap<String, Pair<FloatArray, Int>>() // sourceId -> (floats, stride)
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
                        "NORMAL" -> if (options.resolveVertexNormalsAndUvs) vertexNormMap[vid] = ref
                        "TEXCOORD" -> if (options.resolveVertexNormalsAndUvs && vid !in vertexUvMap) {
                            vertexUvMap[vid] = ref
                        }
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
                            if (options.resolveVertexNormalsAndUvs) {
                                if (normSrcId == null && rawSrc in vertexNormMap) {
                                    normSrcId = vertexNormMap[rawSrc]
                                    normOffset = off
                                }
                                if (uvSrcId == null && rawSrc in vertexUvMap) {
                                    uvSrcId = vertexUvMap[rawSrc]
                                    uvOffset = off
                                }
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

                // Expand and fan-triangulate polylist / triangles into indexed vertices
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
                        val rx = posData.first.getOrElse(pi * pStride) { 0f } * options.scale
                        val ry = posData.first.getOrElse(pi * pStride + 1) { 0f } * options.scale
                        val rz = posData.first.getOrElse(pi * pStride + 2) { 0f } * options.scale
                        transformVec3(rx, ry, rz, options.rotateZUp, options.rotateXUp, outPos)

                        if (normData != null && ni >= 0) {
                            val nStride = normData.second
                            val nx = normData.first.getOrElse(ni * nStride) { 0f }
                            val ny = normData.first.getOrElse(ni * nStride + 1) { 0f }
                            val nz = normData.first.getOrElse(ni * nStride + 2) { 1f }
                            transformVec3(nx, ny, nz, options.rotateZUp, options.rotateXUp, outNorm)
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
                    val provided = outNorm.toFloatArray()
                    if (options.normalizeProvidedNormals) {
                        normalizeVec3Array(
                            provided,
                            options.fallbackNormalX,
                            options.fallbackNormalY,
                            options.fallbackNormalZ,
                        )
                    } else {
                        provided
                    }
                } else {
                    computeNormals(
                        posArr,
                        outIdx,
                        options.fallbackNormalX,
                        options.fallbackNormalY,
                        options.fallbackNormalZ,
                    )
                }
                val uvArr = if (outUv.size == (posArr.size / 3) * 2) {
                    outUv.toFloatArray()
                } else {
                    FloatArray((posArr.size / 3) * 2)
                }

                results += ParsedGeometry(
                    submesh = PcMeshUploadEncoder.SubmeshInput("$geomName #$pIdx", posArr, normArr, uvArr, outIdx),
                    materialSymbol = pg.getAttribute("material"),
                )
            }
        }
        return results
    }

    fun transformVec3(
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

    fun normalizeVec3Array(
        n: FloatArray,
        fallbackX: Float,
        fallbackY: Float,
        fallbackZ: Float,
    ): FloatArray {
        var i = 0
        while (i + 2 < n.size) {
            val l = sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2])
            if (l > 1e-12f) {
                n[i] /= l; n[i + 1] /= l; n[i + 2] /= l
            } else {
                n[i] = fallbackX; n[i + 1] = fallbackY; n[i + 2] = fallbackZ
            }
            i += 3
        }
        return n
    }

    fun computeNormals(
        p: FloatArray,
        idx: IntArray,
        fallbackX: Float,
        fallbackY: Float,
        fallbackZ: Float,
    ): FloatArray {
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
        return normalizeVec3Array(n, fallbackX, fallbackY, fallbackZ)
    }

    fun parseFloatList(raw: String): FloatArray {
        if (raw.isBlank()) return FloatArray(0)
        val list = ArrayList<Float>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toFloatOrNull()?.let { list += it }
        }
        return list.toFloatArray()
    }

    fun parseIntList(raw: String): IntArray {
        if (raw.isBlank()) return IntArray(0)
        val list = ArrayList<Int>()
        for (tok in raw.trim().split(Regex("\\s+"))) {
            tok.toIntOrNull()?.let { list += it }
        }
        return list.toIntArray()
    }
}
