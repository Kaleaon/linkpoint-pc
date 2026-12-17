package app.linkpoint.pc

/**
 * Shared pure-Kotlin delimited wire-format escaper/unescaper for
 * persistence codecs ([PcAoCodec], [PcChatLogStore],
 * [PcSavedAccountCodec]).
 *
 * Keeps no Swing, [AppConfig], or `linkpoint-base` dependencies so
 * pure codec files continue to compile standalone.
 */
internal class PcDelimitedEscape(
    private val delimiter: Char,
    private val delimiterEscape: Char,
    private val escapeNewline: Boolean = true,
    private val stripCarriageReturn: Boolean = true,
) {
    private val delimiterText = delimiter.toString()
    private val delimiterEscaped = "\\$delimiterEscape"
    private val newlineReplacement = if (escapeNewline) "\\n" else ""

    fun escape(s: String): String {
        var out = s
            .replace("\\", "\\\\")
            .replace(delimiterText, delimiterEscaped)
            .replace("\n", newlineReplacement)
        if (stripCarriageReturn) {
            out = out.replace("\r", "")
        }
        return out
    }

    fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                val next = s[i + 1]
                when {
                    next == '\\' -> sb.append('\\')
                    next == delimiterEscape -> sb.append(delimiter)
                    escapeNewline && next == 'n' -> sb.append('\n')
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
