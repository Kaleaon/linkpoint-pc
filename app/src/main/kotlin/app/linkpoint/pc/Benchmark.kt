package app.linkpoint.pc

import app.linkpoint.core.scene.Vec3
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale

/**
 * Headless JVM benchmark mode (`app.linkpoint.pc.MainKt --benchmark [--json-out <path>]`).
 *
 * Measures JVM cold-start uptime, peak heap memory usage, and deterministic
 * median-of-N microbenchmarks over core bridge rendering math ([Mat4]) and
 * codec/XML routines ([PcLlsdBinary], [PcXmlSupport]). No network, no Swing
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
        var peakHeapBytes = currentHeapBytes()

        val warmup = 5
        val samples = 15
        val benchmarks = ArrayList<SampleResult>(3)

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
