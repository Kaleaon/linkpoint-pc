package app.linkpoint.pc

import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale

/**
 * Headless JVM benchmark mode (`app.linkpoint.pc.MainKt --benchmark [--json-out <path>]`).
 *
 * Measures JVM cold-start uptime, peak heap memory usage, and deterministic
 * median-of-N microbenchmarks over core bridge rendering math ([Mat4]),
 * codec/XML routines ([PcLlsdBinary], [PcXmlSupport]), CPU OBB ray picking
 * ([PcWorldPicker]), cached settings reads ([AppConfig]), COLLADA mesh
 * parsing ([PcColladaGeometryParser]), bounded LRU prim/GPU cache churn
 * ([BoundedGpuGeometryCache]), disk cache I/O ([PcDiskByteCache]),
 * and RLVa restriction evaluation ([PcRlvaEngine]). No network, no Swing
 * windows, and no OpenGL context required.
 */
object Benchmark {

    private data class SampleResult(
        val name: String,
        val iterationsPerSample: Int,
        val warmupSamples: Int,
        val measuredSamples: Int,
        val medianMs: Double,
        val minMs: Double,
        val maxMs: Double,
    )

    @Volatile
    private var sink: Long = 0L

    fun run(args: Array<String>): Int {
        var jsonOutPath: String? = null
        var i = 0
        while (i < args.size) {
            when (val arg = args[i]) {
                "--benchmark" -> {}
                "--json-out" -> {
                    if (i + 1 >= args.size) {
                        System.err.println("ERROR: --json-out requires a file path")
                        return 2
                    }
                    jsonOutPath = args[++i]
                }
                else -> {
                    if (arg.startsWith("--json-out=")) {
                        jsonOutPath = arg.substring("--json-out=".length)
                    } else if (arg == "--help" || arg == "-h") {
                        println("Usage: app.linkpoint.pc.MainKt --benchmark [--json-out <path>]")
                        return 0
                    } else {
                        System.err.println("ERROR: unknown --benchmark argument: $arg")
                        return 2
                    }
                }
            }
            i++
        }

        val jvmStartupMs = ManagementFactory.getRuntimeMXBean().uptime.toDouble()
        AppDataPaths.configure(args)
        var peakHeapBytes = currentHeapBytes()

        val warmup = 12
        val samples = 15
        val benchmarks = ArrayList<SampleResult>(9)

        // 1. 4x4 matrix multiplication, cofactor inverse, and point transform (View3DMath.kt).
        benchmarks += runMicrobenchmark("mat4_multiply_inverse_ms", 2000, warmup, samples) { iter ->
            val t = Mat4.translation(Vec3(1.5f + (iter and 7) * 0.1f, -2.25f, 4.0f))
            val s = Mat4.scaling(Vec3(1.2f, 0.85f, 1.1f))
            val m = t * s
            val inv = m.inverse() ?: Mat4.identity()
            val p = inv.transform(Vec3(3.0f, -1.0f, 2.5f))
            java.lang.Float.floatToRawIntBits(p.x + p.y + p.z).toLong()
        }
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 2. LLSD binary encoding of nested maps/lists/primitives (PcLlsdBinary.kt).
        val llsdPayload = linkedMapOf<String, Any?>(
            "region" to "Ahern",
            "x" to 128.5,
            "y" to 128.25,
            "z" to 23.0,
            "active" to true,
            "count" to 42,
            "raw" to ByteArray(64) { idx -> (idx * 7).toByte() },
            "items" to List(16) { idx ->
                linkedMapOf<String, Any?>(
                    "id" to idx,
                    "name" to "submesh_$idx",
                    "lod" to (idx % 4),
                )
            },
        )
        benchmarks += runMicrobenchmark("llsd_binary_encode_ms", 500, warmup, samples) {
            PcLlsdBinary.encode(llsdPayload).size.toLong()
        }
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 3. XML escaping across default and attribute-quote modes (PcXmlSupport.kt).
        val xmlSample =
            "<llsd><map><key>region</key><string>Ahern &amp; Sandbox &lt;test&gt; \"main\" 'slot'</string>" +
                "<key>desc</key><string>Avatar &lt;rig&gt; &amp; mesh attributes: a < b && c > d</string></map></llsd>"
        benchmarks += runMicrobenchmark("xml_escape_ms", 1000, warmup, samples) { iter ->
            PcXmlSupport.escapeXml(xmlSample, escapeQuotes = (iter and 1) != 0).length.toLong()
        }
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 4. CPU ray-vs-OBB nearest pick across 500 rotated candidates (PcWorldPicker.kt).
        val pickCam = OrbitCamera().apply {
            target = Vec3(128f, 128f, 25f)
            yaw = 0f
            pitch = 0.02f
            distance = 20f
        }
        val pickView = pickCam.viewMatrix()
        val pickProj = Mat4.perspective(1.05f, 16f / 9f, 0.1f, 1200f)
        val centerRay = PcWorldPicker.screenPointToRay(640f, 360f, 1280, 720, pickView, pickProj)
            ?: error("Benchmark failed to construct center ray")
        val angle45 = (kotlin.math.PI / 4.0).toFloat()
        val rotZ45 = Quat(0f, 0f, kotlin.math.sin(angle45 * 0.5f), kotlin.math.cos(angle45 * 0.5f))
        val pickCandidates = ArrayList<PcPickCandidate>(500)
        for (idx in 0 until 500) {
            pickCandidates += PcPickCandidate(
                localId = 1000L + idx,
                fullId = null,
                center = Vec3(100f + (idx % 25) * 4f, 100f + (idx / 25) * 4f, 25f),
                rotation = rotZ45,
                scale = Vec3(1.5f, 1.5f, 1.5f),
            )
        }
        benchmarks += runMicrobenchmark("world_picker_500_ms", 100, warmup, samples) {
            PcWorldPicker.pickNearest(centerRay, pickCandidates, 192f)?.localId ?: 0L
        }
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 5. Cached AppConfig.load reads on a populated settings file (AppConfig.kt).
        val benchConfigDir = kotlin.io.path.createTempDirectory("lp-bench-config").toFile()
        val benchSettings = File(benchConfigDir, "linkpoint-pc.properties")
        try {
            val benchConfig = AppConfig(
                deviceId = "bench-device-id",
                username = "Benchmark Resident",
                soundVolume = 65,
                drawDistance = 256,
                maxAvatarComplexity = 180_000,
                loginProfiles = List(4) { idx ->
                    PcLoginProfile("Resident$idx", "agni", "", "last", 1_700_000_000_000L + idx)
                },
                tosAcceptedGrids = setOf("agni", "aditi"),
            )
            check(benchConfig.save(benchSettings, async = false)) {
                "Benchmark failed to save temporary AppConfig file"
            }
            AppConfig.load(benchSettings)
            benchmarks += runMicrobenchmark("app_config_cached_load_ms", 100, warmup, samples) {
                AppConfig.load(benchSettings).soundVolume.toLong()
            }
        } finally {
            AppConfig.invalidateCache(benchSettings)
            benchConfigDir.deleteRecursively()
        }
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 6. Streaming COLLADA 1.4.1 mesh geometry parsing (PcColladaGeometryParser.kt).
        benchmarks += runColladaGeometryParseBenchmark(warmup, samples)
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 7. Bounded LRU prim/GPU cache hit, miss, and eviction churn (BoundedGpuGeometryCache).
        benchmarks += runPrimMeshCacheChurnBenchmark(warmup, samples)
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 8. On-disk LRU byte cache put/get/eviction I/O in java.io.tmpdir (PcDiskByteCache.kt).
        benchmarks += runDiskByteCacheIoBenchmark(warmup, samples)
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        // 9. RLVa command parsing and restriction gate evaluation (PcRlvaEngine.kt).
        benchmarks += runRlvaRestrictionEvalBenchmark(warmup, samples)
        peakHeapBytes = maxOf(peakHeapBytes, currentHeapBytes())

        val peakHeapMb = peakHeapBytes.toDouble() / (1024.0 * 1024.0)
        val json = buildJsonReport(jvmStartupMs, peakHeapMb, benchmarks)

        if (jsonOutPath != null) {
            val outFile = File(jsonOutPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(json, Charsets.UTF_8)
            println("JVM Benchmark Summary (version $LINKPOINT_PC_VERSION):")
            println(String.format(Locale.ROOT, "  jvm_startup_ms = %.3f ms", jvmStartupMs))
            println(String.format(Locale.ROOT, "  peak_heap_mb   = %.3f MB", peakHeapMb))
            for (b in benchmarks) {
                println(
                    String.format(
                        Locale.ROOT,
                        "  %-28s median=%.3f ms (min=%.3f, max=%.3f, %d iters/sample)",
                        b.name,
                        b.medianMs,
                        b.minMs,
                        b.maxMs,
                        b.iterationsPerSample,
                    ),
                )
            }
            println("Wrote JVM benchmark report to ${outFile.path}")
        } else {
            print(json)
        }
        return 0
    }

    private fun currentHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        val rtUsed = rt.totalMemory() - rt.freeMemory()
        val mxUsed = runCatching { ManagementFactory.getMemoryMXBean().heapMemoryUsage.used }.getOrDefault(0L)
        return maxOf(rtUsed, mxUsed)
    }

    private fun runColladaGeometryParseBenchmark(warmup: Int, samples: Int): SampleResult {
        val colladaBytes = buildDeterministicColladaXml(gridCells = 8).toByteArray(Charsets.UTF_8)
        val probe = PcColladaGeometryParser.parseColladaDocument(
            xmlBytes = colladaBytes,
            convertToYUp = true,
            applyUnitScale = true,
        )
        check(probe.geometries.isNotEmpty() && probe.geometries[0].submesh.indices.isNotEmpty()) {
            "Benchmark COLLADA fixture produced empty geometry"
        }
        return runMicrobenchmark("collada_geometry_parse_ms", 20, warmup, samples) {
            val doc = PcColladaGeometryParser.parseColladaDocument(
                xmlBytes = colladaBytes,
                convertToYUp = true,
                applyUnitScale = true,
            )
            doc.geometries.size.toLong() * 31L + doc.geometries[0].submesh.indices.size.toLong()
        }
    }

    private fun buildDeterministicColladaXml(gridCells: Int): String {
        val vertsPerSide = gridCells + 1
        val vertCount = vertsPerSide * vertsPerSide
        val positions = StringBuilder(vertCount * 20)
        val normals = StringBuilder(vertCount * 12)
        val uvs = StringBuilder(vertCount * 12)
        for (row in 0 until vertsPerSide) {
            for (col in 0 until vertsPerSide) {
                val x = col.toFloat() / gridCells.toFloat()
                val y = row.toFloat() / gridCells.toFloat()
                val z = ((row * 3 + col * 5) % 7) * 0.02f
                if (positions.isNotEmpty()) {
                    positions.append(' ')
                    normals.append(' ')
                    uvs.append(' ')
                }
                positions.append(String.format(Locale.ROOT, "%.3f %.3f %.3f", x, y, z))
                normals.append("0.0 0.0 1.0")
                uvs.append(String.format(Locale.ROOT, "%.3f %.3f", x, y))
            }
        }
        val triCount = gridCells * gridCells * 2
        val indices = StringBuilder(triCount * 30)
        for (row in 0 until gridCells) {
            for (col in 0 until gridCells) {
                val v0 = row * vertsPerSide + col
                val v1 = v0 + 1
                val v2 = v0 + vertsPerSide
                val v3 = v2 + 1
                if (indices.isNotEmpty()) indices.append(' ')
                indices.append("$v0 $v0 $v0 $v1 $v1 $v1 $v2 $v2 $v2 ")
                indices.append("$v1 $v1 $v1 $v3 $v3 $v3 $v2 $v2 $v2")
            }
        }
        return buildString(positions.length + normals.length + uvs.length + indices.length + 1200) {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<COLLADA xmlns=\"http://www.collada.org/2005/11/COLLADASchema\" version=\"1.4.1\">\n")
            append("  <asset>\n")
            append("    <contributor><authoring_tool>LinkpointBenchmark</authoring_tool></contributor>\n")
            append("    <unit name=\"centimeter\" meter=\"0.01\"/>\n")
            append("    <up_axis>Z_UP</up_axis>\n")
            append("  </asset>\n")
            append("  <library_effects>\n")
            append("    <effect id=\"mat0-effect\"><profile_COMMON><technique sid=\"common\">\n")
            append("      <phong><diffuse><color>0.8 0.6 0.4 1.0</color></diffuse></phong>\n")
            append("    </technique></profile_COMMON></effect>\n")
            append("  </library_effects>\n")
            append("  <library_materials>\n")
            append("    <material id=\"mat0\" name=\"BenchMat\"><instance_effect url=\"#mat0-effect\"/></material>\n")
            append("  </library_materials>\n")
            append("  <library_geometries>\n")
            append("    <geometry id=\"grid-mesh\" name=\"BenchGrid\">\n")
            append("      <mesh>\n")
            append("        <source id=\"grid-pos\">\n")
            append("          <float_array id=\"grid-pos-arr\" count=\"").append(vertCount * 3).append("\">")
            append(positions)
            append("</float_array>\n")
            append("          <technique_common><accessor source=\"#grid-pos-arr\" count=\"")
            append(vertCount)
            append("\" stride=\"3\"><param name=\"X\" type=\"float\"/><param name=\"Y\" type=\"float\"/>")
            append("<param name=\"Z\" type=\"float\"/></accessor></technique_common>\n")
            append("        </source>\n")
            append("        <source id=\"grid-norm\">\n")
            append("          <float_array id=\"grid-norm-arr\" count=\"").append(vertCount * 3).append("\">")
            append(normals)
            append("</float_array>\n")
            append("          <technique_common><accessor source=\"#grid-norm-arr\" count=\"")
            append(vertCount)
            append("\" stride=\"3\"><param name=\"X\" type=\"float\"/><param name=\"Y\" type=\"float\"/>")
            append("<param name=\"Z\" type=\"float\"/></accessor></technique_common>\n")
            append("        </source>\n")
            append("        <source id=\"grid-uv\">\n")
            append("          <float_array id=\"grid-uv-arr\" count=\"").append(vertCount * 2).append("\">")
            append(uvs)
            append("</float_array>\n")
            append("          <technique_common><accessor source=\"#grid-uv-arr\" count=\"")
            append(vertCount)
            append("\" stride=\"2\"><param name=\"S\" type=\"float\"/><param name=\"T\" type=\"float\"/>")
            append("</accessor></technique_common>\n")
            append("        </source>\n")
            append("        <vertices id=\"grid-verts\"><input semantic=\"POSITION\" source=\"#grid-pos\"/></vertices>\n")
            append("        <triangles material=\"mat0\" count=\"").append(triCount).append("\">\n")
            append("          <input semantic=\"VERTEX\" source=\"#grid-verts\" offset=\"0\"/>\n")
            append("          <input semantic=\"NORMAL\" source=\"#grid-norm\" offset=\"1\"/>\n")
            append("          <input semantic=\"TEXCOORD\" source=\"#grid-uv\" offset=\"2\" set=\"0\"/>\n")
            append("          <p>").append(indices).append("</p>\n")
            append("        </triangles>\n")
            append("      </mesh>\n")
            append("    </geometry>\n")
            append("  </library_geometries>\n")
            append("</COLLADA>\n")
        }
    }

    private class BenchLruCache<K, V>(
        private val maxEntries: Int,
        private val onEvict: (V) -> Unit,
    ) {
        private val map = LinkedHashMap<K, V>(minOf(maxEntries, 64), 0.75f, true)

        operator fun get(key: K): V? = map[key]

        fun getOrPut(key: K, defaultValue: () -> V): V {
            map[key]?.let { return it }
            val value = defaultValue()
            val previous = map.put(key, value)
            if (previous != null && previous !== value) {
                onEvict(previous)
            }
            while (map.size > maxEntries) {
                val it = map.entries.iterator()
                val eldest = it.next().value
                it.remove()
                onEvict(eldest)
            }
            return value
        }

        fun destroy() {
            for (v in map.values) {
                onEvict(v)
            }
            map.clear()
        }
    }

    private fun runPrimMeshCacheChurnBenchmark(warmup: Int, samples: Int): SampleResult {
        val keyCount = 192
        val primKeys = Array(keyCount) { idx ->
            PrimParams(
                pathCurve = if ((idx and 1) == 0) 0x10 else 0x20,
                profileCurve = idx % 6,
                pathBegin = (idx % 10) * 0.02f,
                pathEnd = 1f - (idx % 5) * 0.03f,
                twist = (idx % 12) * 0.1f,
                taperX = (idx % 7) * 0.05f,
                profileHollow = (idx % 8) * 0.05f,
            )
        }
        val gpuKeys = Array(keyCount) { idx -> Pair(idx, "lod_${idx % 4}") }
        return runMicrobenchmark("prim_mesh_cache_churn_ms", 80, warmup, samples) { iter ->
            var evicted = 0L
            val primCache = BoundedGpuGeometryCache<PrimParams, Int>(
                maxEntries = 64,
                maxEstimatedBytes = Long.MAX_VALUE,
                onEvictKey = { evicted++ },
            ) { 64L }
            val gpuCache = BoundedGpuGeometryCache<Pair<Int, String>, Int>(
                maxEntries = 64,
                maxEstimatedBytes = Long.MAX_VALUE,
                onEvictKey = { evicted++ },
            ) { 64L }
            var hits = 0L
            val offset = (iter * 13) % keyCount
            for (step in 0 until 128) {
                val idx = (offset + step) % keyCount
                hits += (primCache.getOrPut(primKeys[idx]) { listOf(idx + 1) }?.firstOrNull() ?: 0).toLong()
                hits += (gpuCache.getOrPut(gpuKeys[idx]) { listOf((idx + 1) * 3) }?.firstOrNull() ?: 0).toLong()
            }
            for (step in 0 until 128) {
                val hotIdx = (offset + 64 + (step and 63)) % keyCount
                hits += (primCache[primKeys[hotIdx]]?.firstOrNull() ?: 0).toLong()
                hits += (gpuCache[gpuKeys[hotIdx]]?.firstOrNull() ?: 0).toLong()
            }
            primCache.destroyAll { evicted += it.toLong() }
            gpuCache.destroyAll { evicted += it.toLong() }
            hits xor evicted
        }
    }

    private fun runDiskByteCacheIoBenchmark(warmup: Int, samples: Int): SampleResult {
        val benchCacheDir = kotlin.io.path.createTempDirectory("lp-bench-disk-cache").toFile()
        val payloads = Array(16) { idx ->
            ByteArray(2048) { byteIdx -> ((idx * 31 + byteIdx) and 0xFF).toByte() }
        }
        val keys = Array(48) { idx -> "mesh_bench_asset_$idx" }
        try {
            val cache = PcDiskByteCache(initialDir = benchCacheDir, maxBytes = 48L * 1024L)
            return runMicrobenchmark("disk_byte_cache_io_ms", 12, warmup, samples) { iter ->
                var bytesTotal = 0L
                val base = (iter * 6) % keys.size
                for (slot in 0 until 6) {
                    val keyIdx = (base + slot) % keys.size
                    val key = keys[keyIdx]
                    if (cache.put(key, payloads[keyIdx % payloads.size])) {
                        bytesTotal += payloads[keyIdx % payloads.size].size.toLong()
                    }
                    val readBack = cache.get(key)
                    if (readBack != null) {
                        bytesTotal += readBack.size.toLong()
                    }
                }
                bytesTotal + cache.statsSnapshot().entryCount.toLong()
            }
        } finally {
            benchCacheDir.deleteRecursively()
        }
    }

    private fun runRlvaRestrictionEvalBenchmark(warmup: Int, samples: Int): SampleResult {
        val commands = arrayOf(
            "@sit=n,unsit=n,tplm=n,tploc=n,tplure=n,sendchat=n,sendim=n,showinv=n,showworldmap=n,shownames=n",
            "@tplure:friend-1=add,sendim:friend-1=add,attach:/Outfits/Formal/=n,detach:Outfits=n",
            "@camdistmin:1.5=n,camdistmax:6.0=n,setsphere=n,setsphere_distmin:2.0=n,setsphere_distmax:8.0=n",
            "@getstatus=42,getstatusall:outfits=43,versionnum=44",
        )
        return runMicrobenchmark("rlva_restriction_eval_ms", 100, warmup, samples) { iter ->
            val engine = PcRlvaEngine().apply { enabled = true }
            var acc = 0L
            for (cIdx in commands.indices) {
                val objId = "bench-obj-${(iter + cIdx) and 3}"
                acc += engine.processCommand(objId, "BenchCollar", commands[cIdx]).size.toLong()
            }
            if (!engine.canSit()) acc += 1L
            if (!engine.canUnsit()) acc += 2L
            if (!engine.canTeleportLandmark()) acc += 4L
            if (!engine.canTeleportLocation()) acc += 8L
            if (engine.canAcceptTeleportLure("friend-1")) acc += 16L
            if (!engine.canAcceptTeleportLure("stranger")) acc += 32L
            if (engine.canSendIm("friend-1")) acc += 64L
            if (!engine.canSendIm("stranger")) acc += 128L
            if (!engine.canSendChat(0) && engine.canSendChat(9)) acc += 256L
            if (!engine.canOpenInventory() && !engine.canOpenWorldMap() && !engine.canShowNames()) acc += 512L
            if (!engine.canAttachSharedFolder("Outfits/Formal/Sub")) acc += 1024L
            if (!engine.canDetachSharedFolder("Outfits/Casual")) acc += 2048L
            if ((engine.maxCameraDistanceMeters() ?: 0f) <= 6.0f) acc += 4096L
            if (engine.visionSphereState().active) acc += 8192L
            acc += engine.activeCount().toLong() + engine.auditFlags().size.toLong()
            engine.processCommand("bench-obj-${iter and 3}", "BenchCollar", "@clear")
            acc
        }
    }

    private inline fun runMicrobenchmark(
        name: String,
        iterationsPerSample: Int,
        warmupSamples: Int,
        measuredSamples: Int,
        crossinline block: (Int) -> Long,
    ): SampleResult {
        var acc = 0L
        var w = 0
        while (w < warmupSamples) {
            w++
            for (i in 0 until iterationsPerSample) {
                acc = acc xor block(i)
            }
        }

        val samplesMs = DoubleArray(measuredSamples)
        for (s in 0 until measuredSamples) {
            val t0 = System.nanoTime()
            for (i in 0 until iterationsPerSample) {
                acc = acc xor block(i)
            }
            val t1 = System.nanoTime()
            samplesMs[s] = (t1 - t0).toDouble() / 1_000_000.0
        }
        sink = sink xor acc

        samplesMs.sort()
        val median = samplesMs[samplesMs.size / 2]
        return SampleResult(
            name = name,
            iterationsPerSample = iterationsPerSample,
            warmupSamples = warmupSamples,
            measuredSamples = measuredSamples,
            medianMs = median,
            minMs = samplesMs.first(),
            maxMs = samplesMs.last(),
        )
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun buildJsonReport(
        jvmStartupMs: Double,
        peakHeapMb: Double,
        benchmarks: List<SampleResult>,
    ): String {
        val osName = System.getProperty("os.name").orEmpty()
        val osArch = System.getProperty("os.arch").orEmpty()
        val javaVer = System.getProperty("java.version").orEmpty()
        val sb = StringBuilder(1024)
        sb.append("{\n")
        sb.append("  \"schema_version\": 1,\n")
        sb.append("  \"suite\": \"jvm_bridge\",\n")
        sb.append("  \"platform\": \"").append(escapeJson("$osName ($osArch)")).append("\",\n")
        sb.append("  \"java_version\": \"").append(escapeJson(javaVer)).append("\",\n")
        sb.append("  \"metrics\": {\n")
        sb.append(String.format(Locale.ROOT, "    \"jvm_startup_ms\": %.4f,\n", jvmStartupMs))
        sb.append(String.format(Locale.ROOT, "    \"peak_heap_mb\": %.4f", peakHeapMb))
        for (b in benchmarks) {
            sb.append(String.format(Locale.ROOT, ",\n    \"%s\": %.4f", b.name, b.medianMs))
        }
        sb.append("\n  },\n")
        sb.append("  \"benchmarks\": [\n")
        for (idx in benchmarks.indices) {
            val b = benchmarks[idx]
            sb.append("    {\n")
            sb.append("      \"name\": \"").append(b.name).append("\",\n")
            sb.append("      \"iterations_per_sample\": ").append(b.iterationsPerSample).append(",\n")
            sb.append("      \"warmup_samples\": ").append(b.warmupSamples).append(",\n")
            sb.append("      \"measured_samples\": ").append(b.measuredSamples).append(",\n")
            sb.append(String.format(Locale.ROOT, "      \"median_ms\": %.4f,\n", b.medianMs))
            sb.append(String.format(Locale.ROOT, "      \"min_ms\": %.4f,\n", b.minMs))
            sb.append(String.format(Locale.ROOT, "      \"max_ms\": %.4f\n", b.maxMs))
            sb.append("    }").append(if (idx + 1 < benchmarks.size) "," else "").append("\n")
        }
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }
}
