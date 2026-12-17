package app.linkpoint.pc

import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Shared internal streaming COLLADA parser, primitive numeric scanners,
 * open-addressing vertex deduplication, and vector/normal helpers used by
 * [PcColladaToGltfConverter] and [PcMeshUploadEncoder].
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

    data class RawMaterialRef(
        val id: String,
        val name: String,
        val effectId: String,
    )

    data class ParsedColladaDocument(
        val upAxis: String,
        val unitMeter: Float,
        val authoringTool: String,
        val effectsById: Map<String, PcColladaMaterialInfo>,
        val materials: List<RawMaterialRef>,
        val instanceMaterials: List<Pair<String, String>>,
        val geometries: List<ParsedGeometry>,
    )

    internal class FloatList(initialCapacity: Int = 64) {
        var data: FloatArray = FloatArray(initialCapacity.coerceAtLeast(16))
        var size: Int = 0

        fun add(v: Float) {
            if (size == data.size) grow(size + 1)
            data[size++] = v
        }

        fun add2(a: Float, b: Float) {
            val need = size + 2
            if (need > data.size) grow(need)
            val d = data
            val s = size
            d[s] = a
            d[s + 1] = b
            size = need
        }

        fun add3(a: Float, b: Float, c: Float) {
            val need = size + 3
            if (need > data.size) grow(need)
            val d = data
            val s = size
            d[s] = a
            d[s + 1] = b
            d[s + 2] = c
            size = need
        }

        private fun grow(minCapacity: Int) {
            var newCap = data.size shl 1
            if (newCap < minCapacity) newCap = minCapacity
            data = data.copyOf(newCap)
        }

        fun toFloatArray(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }

    internal class IntList(initialCapacity: Int = 64) {
        var data: IntArray = IntArray(initialCapacity.coerceAtLeast(16))
        var size: Int = 0

        fun add(v: Int) {
            if (size == data.size) {
                data = data.copyOf(data.size shl 1)
            }
            data[size++] = v
        }

        fun toIntArray(): IntArray = if (size == data.size) data else data.copyOf(size)
    }

    /**
     * Open-addressing hash table mapping integer vertex attribute triples `(pi, ni, ui)`
     * to compact output vertex indices without allocating `String` keys or boxed `Int`s.
     */
    internal class VertexIndexMap(expectedSize: Int) {
        private var capacity: Int = tableSizeFor(expectedSize)
        private var mask: Int = capacity - 1
        private var threshold: Int = (capacity * 2) / 3
        private var keyPi: IntArray = IntArray(capacity)
        private var keyNi: IntArray = IntArray(capacity)
        private var keyUi: IntArray = IntArray(capacity)
        private var values: IntArray = IntArray(capacity) { -1 }
        var size: Int = 0
            private set

        inline fun getOrPut(pi: Int, ni: Int, ui: Int, onInsert: () -> Unit): Int {
            var slot = hash(pi, ni, ui) and mask
            val vals = values
            val kPi = keyPi
            val kNi = keyNi
            val kUi = keyUi
            while (true) {
                val existing = vals[slot]
                if (existing == -1) break
                if (kPi[slot] == pi && kNi[slot] == ni && kUi[slot] == ui) {
                    return existing
                }
                slot = (slot + 1) and mask
            }
            val newIdx = size++
            kPi[slot] = pi
            kNi[slot] = ni
            kUi[slot] = ui
            vals[slot] = newIdx
            onInsert()
            if (size >= threshold) {
                rehash()
            }
            return newIdx
        }

        @PublishedApi
        internal fun hash(pi: Int, ni: Int, ui: Int): Int {
            var h = pi * -1640531527
            h = (h xor ni) * -2048144789
            h = (h xor ui) * -1028477387
            return h xor (h ushr 16)
        }

        @PublishedApi
        internal fun rehash() {
            val oldCap = capacity
            val oldPi = keyPi
            val oldNi = keyNi
            val oldUi = keyUi
            val oldVals = values

            val newCap = oldCap shl 1
            val newMask = newCap - 1
            val newPi = IntArray(newCap)
            val newNi = IntArray(newCap)
            val newUi = IntArray(newCap)
            val newVals = IntArray(newCap) { -1 }

            for (i in 0 until oldCap) {
                val v = oldVals[i]
                if (v != -1) {
                    val pi = oldPi[i]
                    val ni = oldNi[i]
                    val ui = oldUi[i]
                    var slot = hash(pi, ni, ui) and newMask
                    while (newVals[slot] != -1) {
                        slot = (slot + 1) and newMask
                    }
                    newPi[slot] = pi
                    newNi[slot] = ni
                    newUi[slot] = ui
                    newVals[slot] = v
                }
            }

            capacity = newCap
            mask = newMask
            threshold = (newCap * 2) / 3
            keyPi = newPi
            keyNi = newNi
            keyUi = newUi
            values = newVals
        }

        companion object {
            private fun tableSizeFor(expected: Int): Int {
                val target = max(16, ((expected.coerceAtLeast(1) * 3L) / 2L + 1L).coerceAtMost(1L shl 28).toInt())
                var cap = 16
                while (cap < target) cap = cap shl 1
                return cap
            }
        }
    }

    /**
     * Streams a Collada document in a single StAX pass without building a W3C DOM tree,
     * extracting `<asset>`, `<library_effects>`, `<library_materials>`, `<instance_material>`,
     * and `<library_geometries>`.
     */
    fun parseColladaDocument(
        xmlBytes: ByteArray,
        convertToYUp: Boolean,
        applyUnitScale: Boolean,
    ): ParsedColladaDocument {
        var upAxis = "Y_UP"
        var unitMeter = 1f
        var authoringTool = "Unknown"
        var assetSeen = false

        val effectsById = HashMap<String, PcColladaMaterialInfo>()
        val materials = ArrayList<RawMaterialRef>()
        val instanceMaterials = ArrayList<Pair<String, String>>()
        val geometries = ArrayList<ParsedGeometry>()
        val untransformedGeometries = ArrayList<ParsedGeometry>()
        var geometryIndex = 0

        PcXmlSupport.withSafeXmlStreamReader(xmlBytes) { reader ->
            while (reader.hasNext()) {
                val event = reader.next()
                if (event != XMLStreamConstants.START_ELEMENT) continue
                when (reader.localName) {
                    "asset" -> {
                        if (!assetSeen) {
                            val asset = parseAssetElement(reader)
                            upAxis = asset.upAxis
                            unitMeter = asset.unitMeter
                            authoringTool = asset.authoringTool
                            assetSeen = true
                        } else {
                            skipElement(reader)
                        }
                    }
                    "effect" -> {
                        parseEffectElement(reader)?.let { effectsById[it.id] = it }
                    }
                    "material" -> {
                        parseMaterialElement(reader)?.let { materials += it }
                    }
                    "instance_material" -> {
                        val symbol = reader.getAttributeValue(null, "symbol").orEmpty()
                        val target = reader.getAttributeValue(null, "target").orEmpty().removePrefix("#")
                        if (symbol.isNotBlank() && target.isNotBlank()) {
                            instanceMaterials += symbol to target
                        }
                    }
                    "geometry" -> {
                        val gIdx = geometryIndex++
                        val scale = if (assetSeen && applyUnitScale) unitMeter else 1f
                        val rotateZUp = assetSeen && convertToYUp && upAxis == "Z_UP"
                        val rotateXUp = assetSeen && convertToYUp && upAxis == "X_UP"
                        val parsed = parseGeometryElement(
                            reader = reader,
                            geomIndex = gIdx,
                            options = ParseOptions(
                                scale = scale,
                                rotateZUp = rotateZUp,
                                rotateXUp = rotateXUp,
                                resolveVertexNormalsAndUvs = true,
                                normalizeProvidedNormals = true,
                                fallbackNormalX = 0f,
                                fallbackNormalY = 1f,
                                fallbackNormalZ = 0f,
                            ),
                        )
                        geometries += parsed
                        if (!assetSeen) {
                            untransformedGeometries += parsed
                        }
                    }
                }
            }
        }

        // Handle rare Collada files where <asset> appears after <library_geometries>.
        if (untransformedGeometries.isNotEmpty() && assetSeen) {
            val scale = if (applyUnitScale) unitMeter else 1f
            val rotateZUp = convertToYUp && upAxis == "Z_UP"
            val rotateXUp = convertToYUp && upAxis == "X_UP"
            if (scale != 1f || rotateZUp || rotateXUp) {
                for (geom in untransformedGeometries) {
                    transformPositionsInPlace(geom.submesh.positions, scale, rotateZUp, rotateXUp)
                    if (rotateZUp || rotateXUp) {
                        transformNormalsInPlace(geom.submesh.normals, rotateZUp, rotateXUp)
                    }
                }
            }
        }

        return ParsedColladaDocument(
            upAxis = upAxis,
            unitMeter = unitMeter,
            authoringTool = authoringTool,
            effectsById = effectsById,
            materials = materials,
            instanceMaterials = instanceMaterials,
            geometries = geometries,
        )
    }

    /**
     * Streams only `<geometry>` elements from Collada XML without building a W3C DOM tree.
     * Used by [PcMeshUploadEncoder.parseCollada].
     */
    fun parseGeometriesStream(
        xmlBytes: ByteArray,
        options: ParseOptions = ParseOptions(),
    ): List<ParsedGeometry> {
        val results = ArrayList<ParsedGeometry>()
        var geometryIndex = 0
        PcXmlSupport.withSafeXmlStreamReader(xmlBytes) { reader ->
            while (reader.hasNext()) {
                val event = reader.next()
                if (event == XMLStreamConstants.START_ELEMENT && reader.localName == "geometry") {
                    results += parseGeometryElement(reader, geometryIndex++, options)
                }
            }
        }
        return results
    }

    private data class AssetMeta(
        val upAxis: String,
        val unitMeter: Float,
        val authoringTool: String,
    )

    private fun parseAssetElement(reader: XMLStreamReader): AssetMeta {
        var upAxis = "Y_UP"
        var unitMeter = 1f
        var authoringTool = "Unknown"
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "up_axis" -> {
                                val text = readElementText(reader).trim().uppercase()
                                if (text.isNotBlank()) upAxis = text
                            }
                            "unit" -> {
                                val meter = reader.getAttributeValue(null, "meter")?.toFloatOrNull()
                                if (meter != null && meter.isFinite() && meter > 0f) {
                                    unitMeter = meter
                                }
                                skipElement(reader)
                            }
                            "contributor" -> {
                                val tool = parseContributorAuthoringTool(reader)
                                if (tool.isNotBlank()) authoringTool = tool
                            }
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return AssetMeta(upAxis, unitMeter, authoringTool)
    }

    private fun parseContributorAuthoringTool(reader: XMLStreamReader): String {
        var authoringTool = ""
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "authoring_tool" && authoringTool.isEmpty()) {
                        authoringTool = readElementText(reader).trim()
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return authoringTool
    }

    private fun parseEffectElement(reader: XMLStreamReader): PcColladaMaterialInfo? {
        val id = reader.getAttributeValue(null, "id").orEmpty()
        if (id.isBlank()) {
            skipElement(reader)
            return null
        }
        var result: PcColladaMaterialInfo? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "profile_COMMON" && result == null) {
                        result = parseProfileCommon(reader, id)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return result
    }

    private fun parseProfileCommon(reader: XMLStreamReader, effectId: String): PcColladaMaterialInfo? {
        var result: PcColladaMaterialInfo? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "technique" && result == null) {
                        result = parseEffectTechnique(reader, effectId)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return result
    }

    private fun parseEffectTechnique(reader: XMLStreamReader, effectId: String): PcColladaMaterialInfo? {
        var phong: PcColladaMaterialInfo? = null
        var blinn: PcColladaMaterialInfo? = null
        var lambert: PcColladaMaterialInfo? = null
        var constant: PcColladaMaterialInfo? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "phong" -> if (phong == null) phong = parseShaderElement(reader, effectId) else skipElement(reader)
                            "blinn" -> if (blinn == null) blinn = parseShaderElement(reader, effectId) else skipElement(reader)
                            "lambert" -> if (lambert == null) lambert = parseShaderElement(reader, effectId) else skipElement(reader)
                            "constant" -> if (constant == null) constant = parseShaderElement(reader, effectId) else skipElement(reader)
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return phong ?: blinn ?: lambert ?: constant
    }

    private fun parseShaderElement(reader: XMLStreamReader, effectId: String): PcColladaMaterialInfo {
        var diffuseColor: FloatArray? = null
        var emissionColor: FloatArray? = null
        var shininess: Float? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "diffuse" -> if (diffuseColor == null) diffuseColor = readChildColor(reader) else skipElement(reader)
                            "emission" -> if (emissionColor == null) emissionColor = readChildColor(reader) else skipElement(reader)
                            "shininess" -> if (shininess == null) shininess = readChildFloat(reader) else skipElement(reader)
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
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
        return PcColladaMaterialInfo(
            id = effectId,
            name = effectId,
            baseColorFactor = baseColor,
            metallicFactor = 0f,
            roughnessFactor = roughness,
            emissiveFactor = emissive,
        )
    }

    private fun readChildColor(reader: XMLStreamReader): FloatArray? {
        var color: FloatArray? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "color" && color == null) {
                        color = readFloatArray(reader, 4)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return color
    }

    private fun readChildFloat(reader: XMLStreamReader): Float? {
        var value: Float? = null
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "float" && value == null) {
                        value = readElementText(reader).trim().toFloatOrNull()
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return value
    }

    private fun parseMaterialElement(reader: XMLStreamReader): RawMaterialRef? {
        val matId = reader.getAttributeValue(null, "id").orEmpty()
        if (matId.isBlank()) {
            skipElement(reader)
            return null
        }
        val matName = reader.getAttributeValue(null, "name").orEmpty().ifBlank { matId }
        var effectId = ""
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "instance_effect" && effectId.isEmpty()) {
                        effectId = reader.getAttributeValue(null, "url").orEmpty().removePrefix("#")
                        skipElement(reader)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return RawMaterialRef(matId, matName, effectId)
    }

    private fun parseGeometryElement(
        reader: XMLStreamReader,
        geomIndex: Int,
        options: ParseOptions,
    ): List<ParsedGeometry> {
        val geomName = reader.getAttributeValue(null, "name").orEmpty().ifBlank {
            reader.getAttributeValue(null, "id").orEmpty().ifBlank { "Geometry #$geomIndex" }
        }
        var results: List<ParsedGeometry> = emptyList()
        var parsedMesh = false
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "mesh" && !parsedMesh) {
                        results = parseMeshElement(reader, geomName, options)
                        parsedMesh = true
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return results
    }

    private class FloatSource(val data: FloatArray, val stride: Int)

    private fun parseMeshElement(
        reader: XMLStreamReader,
        geomName: String,
        options: ParseOptions,
    ): List<ParsedGeometry> {
        val floatArrays = HashMap<String, FloatSource>()
        val vertexPosMap = HashMap<String, String>()
        val vertexNormMap = HashMap<String, String>()
        val vertexUvMap = HashMap<String, String>()

        val triResults = ArrayList<ParsedGeometry>()
        val polyResults = ArrayList<ParsedGeometry>()

        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "source" -> parseSourceElement(reader, floatArrays)
                            "vertices" -> parseVerticesElement(
                                reader,
                                options.resolveVertexNormalsAndUvs,
                                vertexPosMap,
                                vertexNormMap,
                                vertexUvMap,
                            )
                            "triangles" -> parsePrimitiveElement(
                                reader = reader,
                                isPolylist = false,
                                floatArrays = floatArrays,
                                vertexPosMap = vertexPosMap,
                                vertexNormMap = vertexNormMap,
                                vertexUvMap = vertexUvMap,
                                options = options,
                            )?.let { triResults += it }
                            "polylist" -> parsePrimitiveElement(
                                reader = reader,
                                isPolylist = true,
                                floatArrays = floatArrays,
                                vertexPosMap = vertexPosMap,
                                vertexNormMap = vertexNormMap,
                                vertexUvMap = vertexUvMap,
                                options = options,
                            )?.let { polyResults += it }
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }

        val total = triResults.size + polyResults.size
        if (total == 0) return emptyList()
        val combined = ArrayList<ParsedGeometry>(total)
        var pIdx = 0
        for (item in triResults) {
            val sm = item.submesh
            combined += ParsedGeometry(
                submesh = PcMeshUploadEncoder.SubmeshInput("$geomName #$pIdx", sm.positions, sm.normals, sm.uvs, sm.indices),
                materialSymbol = item.materialSymbol,
            )
            pIdx++
        }
        for (item in polyResults) {
            val sm = item.submesh
            combined += ParsedGeometry(
                submesh = PcMeshUploadEncoder.SubmeshInput("$geomName #$pIdx", sm.positions, sm.normals, sm.uvs, sm.indices),
                materialSymbol = item.materialSymbol,
            )
            pIdx++
        }
        return combined
    }

    private fun parseSourceElement(
        reader: XMLStreamReader,
        floatArrays: HashMap<String, FloatSource>,
    ) {
        val srcId = reader.getAttributeValue(null, "id").orEmpty()
        var floats: FloatArray? = null
        var stride = 3
        var seenTechnique = false
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "float_array" -> if (floats == null) {
                                val countHint = reader.getAttributeValue(null, "count")?.toIntOrNull() ?: 64
                                floats = readFloatArray(reader, countHint)
                            } else {
                                skipElement(reader)
                            }
                            "technique_common" -> if (!seenTechnique) {
                                seenTechnique = true
                                stride = parseAccessorStride(reader)
                            } else {
                                skipElement(reader)
                            }
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        val f = floats
        if (srcId.isNotBlank() && f != null && f.isNotEmpty()) {
            floatArrays[srcId] = FloatSource(f, stride)
        }
    }

    private fun parseAccessorStride(reader: XMLStreamReader): Int {
        var stride = 3
        var found = false
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "accessor" && !found) {
                        stride = reader.getAttributeValue(null, "stride")?.toIntOrNull() ?: 3
                        found = true
                        skipElement(reader)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return stride
    }

    private fun parseVerticesElement(
        reader: XMLStreamReader,
        resolveVertexNormalsAndUvs: Boolean,
        vertexPosMap: HashMap<String, String>,
        vertexNormMap: HashMap<String, String>,
        vertexUvMap: HashMap<String, String>,
    ) {
        val vid = reader.getAttributeValue(null, "id").orEmpty()
        if (vid.isBlank()) {
            skipElement(reader)
            return
        }
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1 && reader.localName == "input") {
                        val ref = reader.getAttributeValue(null, "source").orEmpty().removePrefix("#")
                        val sem = reader.getAttributeValue(null, "semantic").orEmpty()
                        if (ref.isNotBlank()) {
                            when (sem) {
                                "POSITION" -> vertexPosMap[vid] = ref
                                "NORMAL" -> if (resolveVertexNormalsAndUvs) vertexNormMap[vid] = ref
                                "TEXCOORD" -> if (resolveVertexNormalsAndUvs && vid !in vertexUvMap) {
                                    vertexUvMap[vid] = ref
                                }
                            }
                        }
                        skipElement(reader)
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
    }

    private fun parsePrimitiveElement(
        reader: XMLStreamReader,
        isPolylist: Boolean,
        floatArrays: HashMap<String, FloatSource>,
        vertexPosMap: HashMap<String, String>,
        vertexNormMap: HashMap<String, String>,
        vertexUvMap: HashMap<String, String>,
        options: ParseOptions,
    ): ParsedGeometry? {
        val materialSymbol = reader.getAttributeValue(null, "material").orEmpty()
        val countHint = reader.getAttributeValue(null, "count")?.toIntOrNull() ?: 64

        var hasInputs = false
        var maxOffset = 0
        var posSrcId: String? = null
        var posOffset = -1
        var normSrcId: String? = null
        var normOffset = -1
        var uvSrcId: String? = null
        var uvOffset = -1

        var rawIndices: IntArray? = null
        var vcountList: IntArray? = null

        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (depth == 1) {
                        when (reader.localName) {
                            "input" -> {
                                hasInputs = true
                                val sem = reader.getAttributeValue(null, "semantic").orEmpty()
                                val off = reader.getAttributeValue(null, "offset")?.toIntOrNull() ?: 0
                                maxOffset = max(maxOffset, off)
                                val rawSrc = reader.getAttributeValue(null, "source").orEmpty().removePrefix("#")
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
                                skipElement(reader)
                            }
                            "p" -> if (rawIndices == null) {
                                val strideEst = (maxOffset + 1).coerceAtLeast(1)
                                rawIndices = readIntArray(reader, countHint * 3 * strideEst)
                            } else {
                                skipElement(reader)
                            }
                            "vcount" -> if (isPolylist && vcountList == null) {
                                vcountList = readIntArray(reader, countHint)
                            } else {
                                skipElement(reader)
                            }
                            else -> depth++
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }

        if (!hasInputs) return null
        val posData = posSrcId?.let { floatArrays[it] } ?: return null
        val normData = normSrcId?.let { floatArrays[it] }
        val uvData = uvSrcId?.let { floatArrays[it] }
        val stride = maxOffset + 1
        val indices = rawIndices ?: return null
        if (indices.size < stride * 3) return null

        val vcounts = if (isPolylist) vcountList ?: IntArray(0) else IntArray(0)
        val cornerCount = indices.size / stride

        val triCornerCount = if (vcounts.isEmpty()) {
            cornerCount - (cornerCount % 3)
        } else {
            var count = 0
            var cursor = 0
            for (vc in vcounts) {
                if (cursor + vc > cornerCount) break
                if (vc >= 3) {
                    count += (vc - 2) * 3
                }
                cursor += vc
            }
            count
        }
        if (triCornerCount < 3) return null

        val estVerts = minOf(cornerCount, triCornerCount).coerceAtLeast(16)
        val vertKeyMap = VertexIndexMap(estVerts)
        val outPos = FloatList(estVerts * 3)
        val outNorm = if (normData != null) FloatList(estVerts * 3) else null
        val outUv = if (uvData != null) FloatList(estVerts * 2) else null
        val outIdx = IntArray(triCornerCount)

        val posArrSrc = posData.data
        val pStride = posData.stride
        val normArrSrc = normData?.data
        val nStride = normData?.stride ?: 3
        val uvArrSrc = uvData?.data
        val uStride = uvData?.stride ?: 2
        val scale = options.scale
        val rotateZUp = options.rotateZUp
        val rotateXUp = options.rotateXUp

        fun emitCorner(corner: Int): Int {
            val base = corner * stride
            val pi = indices[base + posOffset]
            val ni = if (normOffset >= 0) indices[base + normOffset] else -1
            val ui = if (uvOffset >= 0) indices[base + uvOffset] else -1
            return vertKeyMap.getOrPut(pi, ni, ui) {
                val pBase = pi * pStride
                val rx = (if (pBase in posArrSrc.indices) posArrSrc[pBase] else 0f) * scale
                val ry = (if (pBase + 1 in posArrSrc.indices) posArrSrc[pBase + 1] else 0f) * scale
                val rz = (if (pBase + 2 in posArrSrc.indices) posArrSrc[pBase + 2] else 0f) * scale
                transformVec3(rx, ry, rz, rotateZUp, rotateXUp, outPos)

                if (outNorm != null && normArrSrc != null && ni >= 0) {
                    val nBase = ni * nStride
                    val nx = if (nBase in normArrSrc.indices) normArrSrc[nBase] else 0f
                    val ny = if (nBase + 1 in normArrSrc.indices) normArrSrc[nBase + 1] else 0f
                    val nz = if (nBase + 2 in normArrSrc.indices) normArrSrc[nBase + 2] else 1f
                    transformVec3(nx, ny, nz, rotateZUp, rotateXUp, outNorm)
                }
                if (outUv != null && uvArrSrc != null && ui >= 0) {
                    val uBase = ui * uStride
                    val u = if (uBase in uvArrSrc.indices) uvArrSrc[uBase] else 0f
                    val v = if (uBase + 1 in uvArrSrc.indices) uvArrSrc[uBase + 1] else 0f
                    outUv.add2(u, v)
                }
            }
        }

        if (vcounts.isEmpty()) {
            for (c in 0 until triCornerCount) {
                outIdx[c] = emitCorner(c)
            }
        } else {
            var outCursor = 0
            var cursor = 0
            for (vc in vcounts) {
                if (cursor + vc > cornerCount) break
                for (k in 1 until vc - 1) {
                    outIdx[outCursor++] = emitCorner(cursor)
                    outIdx[outCursor++] = emitCorner(cursor + k)
                    outIdx[outCursor++] = emitCorner(cursor + k + 1)
                }
                cursor += vc
            }
        }

        val posArr = outPos.toFloatArray()
        val normArr = if (outNorm != null && outNorm.size == posArr.size) {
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
        val uvArr = if (outUv != null && outUv.size == (posArr.size / 3) * 2) {
            outUv.toFloatArray()
        } else {
            FloatArray((posArr.size / 3) * 2)
        }

        return ParsedGeometry(
            submesh = PcMeshUploadEncoder.SubmeshInput("", posArr, normArr, uvArr, outIdx),
            materialSymbol = materialSymbol,
        )
    }

    private fun transformPositionsInPlace(
        positions: FloatArray,
        scale: Float,
        rotateZUp: Boolean,
        rotateXUp: Boolean,
    ) {
        var i = 0
        while (i + 2 < positions.size) {
            val rx = positions[i] * scale
            val ry = positions[i + 1] * scale
            val rz = positions[i + 2] * scale
            when {
                rotateZUp -> {
                    positions[i] = rx
                    positions[i + 1] = rz
                    positions[i + 2] = -ry
                }
                rotateXUp -> {
                    positions[i] = -ry
                    positions[i + 1] = rx
                    positions[i + 2] = rz
                }
                else -> {
                    positions[i] = rx
                    positions[i + 1] = ry
                    positions[i + 2] = rz
                }
            }
            i += 3
        }
    }

    private fun transformNormalsInPlace(
        normals: FloatArray,
        rotateZUp: Boolean,
        rotateXUp: Boolean,
    ) {
        var i = 0
        while (i + 2 < normals.size) {
            val nx = normals[i]
            val ny = normals[i + 1]
            val nz = normals[i + 2]
            when {
                rotateZUp -> {
                    normals[i] = nx
                    normals[i + 1] = nz
                    normals[i + 2] = -ny
                }
                rotateXUp -> {
                    normals[i] = -ny
                    normals[i + 1] = nx
                    normals[i + 2] = nz
                }
            }
            i += 3
        }
    }

    private fun transformVec3(
        x: Float,
        y: Float,
        z: Float,
        rotateZUp: Boolean,
        rotateXUp: Boolean,
        dst: FloatList,
    ) {
        when {
            rotateZUp -> {
                // Right-handed Z-up -> Y-up (-90° around X): (x, y, z) -> (x, z, -y)
                dst.add3(x, z, -y)
            }
            rotateXUp -> {
                // Right-handed X-up -> Y-up (+90° around Z): (x, y, z) -> (-y, x, z)
                dst.add3(-y, x, z)
            }
            else -> {
                dst.add3(x, y, z)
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
            val a = idx[i] * 3
            val b = idx[i + 1] * 3
            val c = idx[i + 2] * 3
            if (a >= 0 && b >= 0 && c >= 0 && a + 2 < p.size && b + 2 < p.size && c + 2 < p.size) {
                val ux = p[b] - p[a]; val uy = p[b + 1] - p[a + 1]; val uz = p[b + 2] - p[a + 2]
                val vx = p[c] - p[a]; val vy = p[c + 1] - p[a + 1]; val vz = p[c + 2] - p[a + 2]
                val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
                n[a] += nx; n[a + 1] += ny; n[a + 2] += nz
                n[b] += nx; n[b + 1] += ny; n[b + 2] += nz
                n[c] += nx; n[c + 1] += ny; n[c + 2] += nz
            }
            i += 3
        }
        return normalizeVec3Array(n, fallbackX, fallbackY, fallbackZ)
    }

    /** Shared primitive float list scanner (no Regex, no boxed ArrayList<Float>). */
    fun parseFloatList(raw: String): FloatArray {
        val len = raw.length
        if (len == 0) return FloatArray(0)
        val out = FloatList(max(16, len / 6))
        var i = 0
        while (i < len) {
            while (i < len && isWs(raw[i])) i++
            if (i >= len) break
            val start = i
            while (i < len && !isWs(raw[i])) i++
            tryParseFloatAndAdd(raw, start, i, out)
        }
        return out.toFloatArray()
    }

    /** Shared primitive int list scanner (no Regex, no boxed ArrayList<Int>). */
    fun parseIntList(raw: String): IntArray {
        val len = raw.length
        if (len == 0) return IntArray(0)
        val out = IntList(max(16, len / 4))
        var i = 0
        while (i < len) {
            while (i < len && isWs(raw[i])) i++
            if (i >= len) break
            val start = i
            while (i < len && !isWs(raw[i])) i++
            tryParseIntAndAdd(raw, start, i, out)
        }
        return out.toIntArray()
    }

    private fun readFloatArray(reader: XMLStreamReader, countHint: Int): FloatArray {
        val out = FloatList(countHint.coerceIn(16, 4_000_000))
        var carry = CharArray(64)
        var carryLen = 0
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (depth != 1) continue
                    val chars = reader.textCharacters
                    val start = reader.textStart
                    val end = start + reader.textLength
                    var i = start
                    if (carryLen > 0) {
                        while (i < end && !isWs(chars[i])) {
                            if (carryLen == carry.size) carry = carry.copyOf(carry.size shl 1)
                            carry[carryLen++] = chars[i++]
                        }
                        if (i < end) {
                            tryParseFloatAndAdd(carry, 0, carryLen, out)
                            carryLen = 0
                        }
                    }
                    while (i < end) {
                        while (i < end && isWs(chars[i])) i++
                        if (i >= end) break
                        val tokStart = i
                        while (i < end && !isWs(chars[i])) i++
                        if (i == end) {
                            val rem = end - tokStart
                            if (rem > carry.size) carry = CharArray(max(rem, carry.size shl 1))
                            System.arraycopy(chars, tokStart, carry, 0, rem)
                            carryLen = rem
                        } else {
                            tryParseFloatAndAdd(chars, tokStart, i, out)
                        }
                    }
                }
            }
        }
        if (carryLen > 0) {
            tryParseFloatAndAdd(carry, 0, carryLen, out)
        }
        return out.toFloatArray()
    }

    private fun readIntArray(reader: XMLStreamReader, countHint: Int): IntArray {
        val out = IntList(countHint.coerceIn(16, 4_000_000))
        var carry = CharArray(64)
        var carryLen = 0
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (depth != 1) continue
                    val chars = reader.textCharacters
                    val start = reader.textStart
                    val end = start + reader.textLength
                    var i = start
                    if (carryLen > 0) {
                        while (i < end && !isWs(chars[i])) {
                            if (carryLen == carry.size) carry = carry.copyOf(carry.size shl 1)
                            carry[carryLen++] = chars[i++]
                        }
                        if (i < end) {
                            tryParseIntAndAdd(carry, 0, carryLen, out)
                            carryLen = 0
                        }
                    }
                    while (i < end) {
                        while (i < end && isWs(chars[i])) i++
                        if (i >= end) break
                        val tokStart = i
                        while (i < end && !isWs(chars[i])) i++
                        if (i == end) {
                            val rem = end - tokStart
                            if (rem > carry.size) carry = CharArray(max(rem, carry.size shl 1))
                            System.arraycopy(chars, tokStart, carry, 0, rem)
                            carryLen = rem
                        } else {
                            tryParseIntAndAdd(chars, tokStart, i, out)
                        }
                    }
                }
            }
        }
        if (carryLen > 0) {
            tryParseIntAndAdd(carry, 0, carryLen, out)
        }
        return out.toIntArray()
    }

    private fun readElementText(reader: XMLStreamReader): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (depth == 1) {
                        sb.append(reader.textCharacters, reader.textStart, reader.textLength)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun skipElement(reader: XMLStreamReader) {
        var depth = 1
        while (depth > 0 && reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
    }

    private fun isWs(c: Char): Boolean = c <= ' ' || c.isWhitespace()

    private fun tryParseIntAndAdd(chars: CharArray, start: Int, end: Int, dst: IntList) {
        if (start >= end) return
        var i = start
        var neg = false
        val first = chars[i]
        if (first == '-') {
            neg = true
            i++
        } else if (first == '+') {
            i++
        }
        if (i >= end) return
        var acc = 0L
        while (i < end) {
            val d = chars[i] - '0'
            if (d !in 0..9) return
            acc = acc * 10L + d
            if (acc > 2147483648L) return
            i++
        }
        val signed = if (neg) -acc else acc
        if (signed < Int.MIN_VALUE || signed > Int.MAX_VALUE) return
        dst.add(signed.toInt())
    }

    private fun tryParseIntAndAdd(raw: String, start: Int, end: Int, dst: IntList) {
        if (start >= end) return
        var i = start
        var neg = false
        val first = raw[i]
        if (first == '-') {
            neg = true
            i++
        } else if (first == '+') {
            i++
        }
        if (i >= end) return
        var acc = 0L
        while (i < end) {
            val d = raw[i] - '0'
            if (d !in 0..9) return
            acc = acc * 10L + d
            if (acc > 2147483648L) return
            i++
        }
        val signed = if (neg) -acc else acc
        if (signed < Int.MIN_VALUE || signed > Int.MAX_VALUE) return
        dst.add(signed.toInt())
    }

    private fun tryParseFloatAndAdd(chars: CharArray, start: Int, end: Int, dst: FloatList) {
        if (start >= end) return
        var i = start
        var neg = false
        val first = chars[i]
        if (first == '-') {
            neg = true
            i++
        } else if (first == '+') {
            i++
        }
        var mantissa = 0L
        var digits = 0
        var fracDigits = 0
        var seenDot = false
        var fallback = false
        while (i < end) {
            val c = chars[i]
            if (c in '0'..'9') {
                digits++
                if (digits > 15) {
                    fallback = true
                    break
                }
                mantissa = mantissa * 10L + (c - '0')
                if (seenDot) fracDigits++
            } else if (c == '.' && !seenDot) {
                seenDot = true
            } else {
                fallback = true
                break
            }
            i++
        }
        if (!fallback && digits > 0) {
            var v = mantissa.toDouble()
            if (fracDigits > 0) {
                v /= POW10[fracDigits]
            }
            if (neg) v = -v
            dst.add(v.toFloat())
            return
        }
        String(chars, start, end - start).toFloatOrNull()?.let { dst.add(it) }
    }

    private fun tryParseFloatAndAdd(raw: String, start: Int, end: Int, dst: FloatList) {
        if (start >= end) return
        var i = start
        var neg = false
        val first = raw[i]
        if (first == '-') {
            neg = true
            i++
        } else if (first == '+') {
            i++
        }
        var mantissa = 0L
        var digits = 0
        var fracDigits = 0
        var seenDot = false
        var fallback = false
        while (i < end) {
            val c = raw[i]
            if (c in '0'..'9') {
                digits++
                if (digits > 15) {
                    fallback = true
                    break
                }
                mantissa = mantissa * 10L + (c - '0')
                if (seenDot) fracDigits++
            } else if (c == '.' && !seenDot) {
                seenDot = true
            } else {
                fallback = true
                break
            }
            i++
        }
        if (!fallback && digits > 0) {
            var v = mantissa.toDouble()
            if (fracDigits > 0) {
                v /= POW10[fracDigits]
            }
            if (neg) v = -v
            dst.add(v.toFloat())
            return
        }
        raw.substring(start, end).toFloatOrNull()?.let { dst.add(it) }
    }

    private val POW10 = doubleArrayOf(
        1.0,
        1e1, 1e2, 1e3, 1e4, 1e5,
        1e6, 1e7, 1e8, 1e9, 1e10,
        1e11, 1e12, 1e13, 1e14, 1e15,
    )
}
