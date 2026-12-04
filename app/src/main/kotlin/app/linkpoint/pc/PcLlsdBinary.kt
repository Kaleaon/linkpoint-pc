package app.linkpoint.pc

import app.linkpoint.base.Uuid
import java.io.ByteArrayOutputStream

/**
 * Bridge-local LLSD binary writer — the exact inverse of base
 * `LlsdBinary.parse` (commonMain `llsd/LlsdBinary.kt`). DELETE when base
 * lands `LlsdBinary.encode` (T-C120-8).
 *
 * Wire format, pinned by the parser (binary maps open with `{` + 4-byte
 * count; notation maps are NOT produced here):
 * - null `'!'`; true `'1'`; false `'0'`
 * - Int/Long `'i'` + s32BE (Long must fit in 32 bits)
 * - Double/Float `'r'` + f64BE
 * - String `'s'` + s32BE length + UTF-8 bytes
 * - ByteArray `'b'` + s32BE length + bytes
 * - Uuid `'u'` + msb u64BE + lsb u64BE
 * - List `'['` + s32BE count + items + `']'`
 * - Map `'{'` + s32BE count + (`'k'` + s32BE key length + key UTF-8 bytes
 *   + value)* + `'}'`
 *
 * Used only by [PcMeshUploadEncoder.encodeToLlMesh] (header + deflated
 * submesh maps). Verified by the c120-5 vector: the output round-trips
 * through base `LlsdBinary.parse` and `LlMesh.decode`.
 */
object PcLlsdBinary {

    fun encode(value: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value)
        return out.toByteArray()
    }

    private fun write(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> out.write('!'.code)
            is Boolean -> out.write(if (value) '1'.code else '0'.code)
            is Int -> {
                out.write('i'.code)
                putS32(out, value)
            }
            is Long -> {
                require(value in Int.MIN_VALUE..Int.MAX_VALUE) {
                    "PcLlsdBinary cannot encode Long $value outside Int range"
                }
                out.write('i'.code)
                putS32(out, value.toInt())
            }
            is Double -> {
                out.write('r'.code)
                putF64(out, value)
            }
            is Float -> {
                out.write('r'.code)
                putF64(out, value.toDouble())
            }
            is String -> {
                out.write('s'.code)
                val bytes = value.toByteArray(Charsets.UTF_8)
                putS32(out, bytes.size)
                out.write(bytes)
            }
            is ByteArray -> {
                out.write('b'.code)
                putS32(out, value.size)
                out.write(value)
            }
            is Uuid -> {
                out.write('u'.code)
                putU64(out, value.mostSignificantBits)
                putU64(out, value.leastSignificantBits)
            }
            is List<*> -> {
                out.write('['.code)
                putS32(out, value.size)
                for (item in value) write(out, item)
                out.write(']'.code)
            }
            is Map<*, *> -> {
                out.write('{'.code)
                putS32(out, value.size)
                for ((k, v) in value) {
                    out.write('k'.code)
                    val keyBytes = k.toString().toByteArray(Charsets.UTF_8)
                    putS32(out, keyBytes.size)
                    out.write(keyBytes)
                    write(out, v)
                }
                out.write('}'.code)
            }
            else -> throw IllegalArgumentException(
                "PcLlsdBinary cannot encode ${value::class.simpleName}",
            )
        }
    }

    private fun putS32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun putF64(out: ByteArrayOutputStream, v: Double) {
        val bits = java.lang.Double.doubleToRawLongBits(v)
        putU64(out, bits)
    }

    private fun putU64(out: ByteArrayOutputStream, v: Long) {
        for (shift in 56 downTo 0 step 8) {
            out.write(((v ushr shift) and 0xFF).toInt())
        }
    }
}
