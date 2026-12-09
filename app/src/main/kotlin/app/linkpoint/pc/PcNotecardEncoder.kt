package app.linkpoint.pc

/**
 * Linden text version 2 notecard encode (+ decode twin for the
 * round-trip) — the D261 follow-up as LANDED on Android in a60b1d1c
 * (v2.0.0.106), mirror cycle 354.
 *
 * Android sources, pinned-rev verified this cycle (git show at
 * a60b1d1c — the local Android tree HEAD 3616dcf is NOT on the
 * a60b1d1c line, never grepped for these files):
 * - `core/.../tools/PresenceAndAo.kt` blob 983ef37b, 454 lines:
 *   `NotecardEncoder.encodeLindenTextV2` (:433–454) — the contract
 *   this file mirrors byte-identically.
 * - `core/.../inventory/NotecardParser.kt` (130 lines):
 *   `extractBodyText` (decode) + `encodeLindenNotecard` — the
 *   decode twin below mirrors `extractBodyText`'s Linden-v2 path.
 * - `core/.../tools/NotecardParser.kt` (24 lines): a thin re-export
 *   (`parseText` → inventory `extractBodyText`) + SLurl extraction —
 *   no second encoder lives there.
 *
 * ENCODE CONTRACT (PresenceAndAo.kt:433–454, verbatim): normalize
 * `\r\n` and `\r` to `\n`; body = UTF-8 bytes; header
 * `Linden text version 2\n{\nLLEmbeddedItems version 1\n{\ncount 0\n}\nText length <byteCount>\n`;
 * footer `\n}\n`. `Text length` counts UTF-8 BYTES, not chars —
 * a multi-byte body (é = 2 bytes, → = 3) must not be counted by
 * `String.length`. ZERO call sites in a60b1d1c — no upload flow is
 * wired on Android either; this is an encode-only contract.
 *
 * DIVERGENCE FOUND THIS CYCLE (G354-1): Android has TWO encoders
 * and they disagree on line endings. `NotecardParser.
 * encodeLindenNotecard` does NOT normalize `\r\n` — it encodes the
 * raw body (its `Text length` is still self-consistent, since it
 * counts the raw body's bytes). `NotecardEncoder.encodeLindenTextV2`
 * normalizes first. This file follows the pinned brief's encoder
 * (PresenceAndAo.kt — the normalize-first one); the inventory
 * encoder's raw-body behaviour is NOT reproduced here. Which one
 * the upload verb should use is an Android-side call once the base
 * verbs land.
 *
 * UPLOAD: honestly unimplemented — the base verbs
 * (`createNotecardAsync` / `saveNotecardText`) do not exist yet
 * (standing base gaps; base f251ca87, U-67 in flight, no base-seed
 * touch this cycle). This file exposes encode + decode-round-trip
 * only. `extractBodyText` is the decode twin for the round-trip
 * check, not a full parser: it returns the body of a Linden-v2
 * asset (or the raw text of a header-less asset) and never parses
 * embedded items.
 *
 * Pure Kotlin (stdlib only — no Swing, no AppConfig, no base
 * import) so it compiles standalone with kotlinc, like PcAo.kt.
 * Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
object PcNotecardEncoder {
    private val HEADER_PREFIX = "Linden text version ".toByteArray(Charsets.US_ASCII)
    private val TEXT_LENGTH_MARKER = "Text length ".toByteArray(Charsets.US_ASCII)

    /** Wraps plain text into the standard `Linden text version 2` notecard asset envelope. */
    fun encodeLindenTextV2(plainText: String): ByteArray {
        val normalized = plainText.replace("\r\n", "\n").replace("\r", "\n")
        val bodyBytes = normalized.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("Linden text version 2\n")
            append("{\n")
            append("LLEmbeddedItems version 1\n")
            append("{\n")
            append("count 0\n")
            append("}\n")
            append("Text length ")
            append(bodyBytes.size)
            append("\n")
        }
        val footer = "\n}\n"
        return header.toByteArray(Charsets.UTF_8) + bodyBytes + footer.toByteArray(Charsets.UTF_8)
    }

    /**
     * Decode twin of [encodeLindenTextV2] (Android
     * `NotecardParser.extractBodyText`, Linden-v2 path): returns the
     * body text of a v2 asset, or the raw UTF-8 text when the asset
     * carries no `Linden text version` header (e.g. a custom OpenSim
     * text asset). Trailing NULs are stripped; `\r\n` decodes to `\n`.
     */
    fun extractBodyText(assetBytes: ByteArray): String {
        if (assetBytes.isEmpty()) return ""
        val startOffset = skipUtf8Bom(assetBytes)
        val headerStart = skipHorizontalWhitespace(assetBytes, startOffset, assetBytes.size)
        if (!startsWithAt(assetBytes, headerStart, HEADER_PREFIX)) {
            return decodeCleanUtf8(assetBytes, startOffset, assetBytes.size - startOffset)
        }

        // Scan line-by-line in raw bytes for the outer `Text length <N>` header so multi-byte UTF-8
        // inside embedded item names or body text never skews byte offsets.
        var cursor = startOffset
        var braceDepth = 0
        while (cursor < assetBytes.size) {
            val lineEnd = indexOfByte(assetBytes, '\n'.code.toByte(), cursor)
            val contentEnd = when {
                lineEnd == -1 -> assetBytes.size
                lineEnd > cursor && assetBytes[lineEnd - 1] == '\r'.code.toByte() -> lineEnd - 1
                else -> lineEnd
            }
            val trimmedStart = skipHorizontalWhitespace(assetBytes, cursor, contentEnd)
            // Outer notecard block is braceDepth == 1 (`Linden text version N` followed by `{`).
            // Embedded items live at braceDepth >= 2, so checking braceDepth == 1 avoids mistaking
            // an embedded item's description for the outer `Text length` header.
            if (braceDepth <= 1 && startsWithAt(assetBytes, trimmedStart, TEXT_LENGTH_MARKER, contentEnd)) {
                val lengthStr = String(
                    assetBytes,
                    trimmedStart + TEXT_LENGTH_MARKER.size,
                    contentEnd - (trimmedStart + TEXT_LENGTH_MARKER.size),
                    Charsets.US_ASCII,
                ).trim()
                val byteLength = lengthStr.toIntOrNull()
                if (byteLength != null && lineEnd != -1) {
                    val bodyStart = lineEnd + 1
                    val safeLen = byteLength.coerceAtLeast(0).coerceAtMost(assetBytes.size - bodyStart)
                    return decodeCleanUtf8(assetBytes, bodyStart, safeLen)
                }
            }

            // Track `{` and `}` depth on header lines prior to `Text length`.
            for (i in trimmedStart until contentEnd) {
                when (assetBytes[i]) {
                    '{'.code.toByte() -> braceDepth++
                    '}'.code.toByte() -> if (braceDepth > 0) braceDepth--
                }
            }
            if (lineEnd == -1) break
            cursor = lineEnd + 1
        }

        return decodeCleanUtf8(assetBytes, startOffset, assetBytes.size - startOffset)
    }

    private fun decodeCleanUtf8(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 0) return ""
        // Strip trailing NUL terminator if present in legacy assets.
        var actualLen = length
        while (actualLen > 0 && bytes[offset + actualLen - 1] == 0.toByte()) {
            actualLen--
        }
        return String(bytes, offset, actualLen, Charsets.UTF_8).replace("\r\n", "\n")
    }

    private fun skipUtf8Bom(bytes: ByteArray): Int =
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) 3 else 0

    private fun skipHorizontalWhitespace(bytes: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i < to && (bytes[i] == ' '.code.toByte() || bytes[i] == '\t'.code.toByte())) i++
        return i
    }

    private fun indexOfByte(bytes: ByteArray, target: Byte, from: Int): Int {
        for (i in from until bytes.size) {
            if (bytes[i] == target) return i
        }
        return -1
    }

    private fun startsWithAt(bytes: ByteArray, offset: Int, prefix: ByteArray, limit: Int = bytes.size): Boolean {
        if (offset < 0 || offset + prefix.size > limit) return false
        for (i in prefix.indices) {
            if (bytes[offset + i] != prefix[i]) return false
        }
        return true
    }
}
