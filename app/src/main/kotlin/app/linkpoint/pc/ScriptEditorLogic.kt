package app.linkpoint.pc

import app.linkpoint.base.Uuid

/** Supported script languages / compile targets in the desktop script editor. */
enum class ScriptLanguage(val displayName: String, val compileTarget: String) {
    LSL_MONO("LSL (Mono)", "mono"),
    LSL_LSO("LSL (LSO)", "lsl2"),
    SLUA("SLua", "slua"),
}

/** Syntax token categories produced by [ScriptEditorLogic.tokenize]. */
enum class ScriptTokenKind {
    KEYWORD,
    TYPE,
    BUILTIN,
    EVENT,
    STRING,
    COMMENT,
    NUMBER,
}

/** One highlighted span `[start, end)` in a script buffer. */
data class ScriptTokenSpan(
    val start: Int,
    val end: Int,
    val kind: ScriptTokenKind,
)

/** One search match `[start, end)` in a script buffer. */
data class ScriptSearchMatch(
    val start: Int,
    val end: Int,
)

/** Pure state for one open tab in the multi-tab desktop script editor. */
data class ScriptTabState(
    val tabKey: String,
    val title: String,
    val itemId: Uuid,
    val objectId: Uuid? = null,
    val assetId: Uuid? = null,
    val language: ScriptLanguage = ScriptLanguage.LSL_MONO,
    val savedText: String = "",
    val currentText: String = "",
    val running: Boolean = true,
    val compileErrors: List<String> = emptyList(),
) {
    val isDirty: Boolean get() = currentText != savedText
    val isTaskScript: Boolean get() = objectId != null
    val tabLabel: String get() = if (isDirty) "$title*" else title
}

/**
 * Pure headless-testable logic for the desktop LSL & SLua script editor:
 * single-pass syntax lexing, language detection, search & replace, and line counting.
 */
object ScriptEditorLogic {

    private val LSL_TYPES = setOf("integer", "float", "string", "key", "vector", "rotation", "quaternion", "list")
    private val LSL_KEYWORDS = setOf(
        "default", "state", "if", "else", "for", "do", "while", "jump", "return", "TRUE", "FALSE",
        "NULL_KEY", "EOF", "ZERO_VECTOR", "ZERO_ROTATION", "PI", "TWO_PI", "DEG_TO_RAD", "RAD_TO_DEG",
    )
    private val LSL_EVENTS = setOf(
        "state_entry", "state_exit", "touch_start", "touch", "touch_end", "listen", "timer",
        "on_rez", "changed", "money", "sensor", "no_sensor", "dataserver", "http_response",
        "link_message", "collision_start", "collision", "collision_end", "attach", "run_time_permissions",
        "control", "object_rez", "email", "moving_start", "moving_end", "at_target", "not_at_target",
    )

    private val SLUA_KEYWORDS = setOf(
        "local", "function", "if", "then", "elseif", "else", "end", "for", "in", "do",
        "while", "repeat", "until", "return", "break", "continue", "and", "or", "not",
        "nil", "true", "false", "type", "export",
    )
    private val SLUA_BUILTINS = setOf(
        "ll", "LLEvents", "LLTimers", "vector", "quaternion", "uuid", "print", "tostring",
        "tonumber", "pairs", "ipairs", "next", "pcall", "xpcall", "error", "assert",
        "math", "string", "table", "bit32", "utf8", "os",
    )

    /** Heuristic language detection from script source text (defaults to LSL Mono). */
    fun detectLanguage(source: String): ScriptLanguage {
        val trimmed = source.trimStart()
        if (trimmed.startsWith("--") ||
            Regex("""\blocal\s+[A-Za-z_]""").containsMatchIn(source) ||
            Regex("""\bfunction\s+[A-Za-z_(:]""").containsMatchIn(source) ||
            source.contains("LLEvents") ||
            source.contains("ll.")
        ) {
            return ScriptLanguage.SLUA
        }
        return ScriptLanguage.LSL_MONO
    }

    /** Single-pass syntax tokenizer for LSL and SLua. */
    fun tokenize(source: String, language: ScriptLanguage): List<ScriptTokenSpan> {
        val isSlua = language == ScriptLanguage.SLUA
        val spans = ArrayList<ScriptTokenSpan>()
        val n = source.length
        var i = 0
        while (i < n) {
            val c = source[i]
            // Comments
            if (isSlua && c == '-' && i + 1 < n && source[i + 1] == '-') {
                val start = i
                if (i + 3 < n && source[i + 2] == '[' && source[i + 3] == '[') {
                    val close = source.indexOf("]]", i + 4)
                    i = if (close >= 0) close + 2 else n
                } else {
                    while (i < n && source[i] != '\n') i++
                }
                spans += ScriptTokenSpan(start, i, ScriptTokenKind.COMMENT)
                continue
            }
            if (!isSlua && c == '/' && i + 1 < n && source[i + 1] == '/') {
                val start = i
                while (i < n && source[i] != '\n') i++
                spans += ScriptTokenSpan(start, i, ScriptTokenKind.COMMENT)
                continue
            }
            if (!isSlua && c == '/' && i + 1 < n && source[i + 1] == '*') {
                val start = i
                val close = source.indexOf("*/", i + 2)
                i = if (close >= 0) close + 2 else n
                spans += ScriptTokenSpan(start, i, ScriptTokenKind.COMMENT)
                continue
            }
            // Strings
            if (c == '"' || (isSlua && c == '\'')) {
                val quote = c
                val start = i++
                while (i < n && source[i] != quote) {
                    if (source[i] == '\\' && i + 1 < n) i += 2 else i++
                }
                if (i < n) i++
                spans += ScriptTokenSpan(start, i, ScriptTokenKind.STRING)
                continue
            }
            // Numbers
            if (c.isDigit() || (c == '.' && i + 1 < n && source[i + 1].isDigit())) {
                val start = i++
                if (c == '0' && i < n && (source[i] == 'x' || source[i] == 'X')) {
                    i++
                    while (i < n && (source[i].isDigit() || source[i] in 'a'..'f' || source[i] in 'A'..'F')) i++
                } else {
                    while (i < n && (source[i].isDigit() || source[i] == '.' || source[i] == 'e' || source[i] == 'E')) i++
                }
                spans += ScriptTokenSpan(start, i, ScriptTokenKind.NUMBER)
                continue
            }
            // Identifiers / keywords
            if (c.isLetter() || c == '_') {
                val start = i++
                while (i < n && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                val word = source.substring(start, i)
                val kind = if (isSlua) {
                    when {
                        word in SLUA_KEYWORDS -> ScriptTokenKind.KEYWORD
                        word in SLUA_BUILTINS -> ScriptTokenKind.BUILTIN
                        else -> null
                    }
                } else {
                    when {
                        word in LSL_TYPES -> ScriptTokenKind.TYPE
                        word in LSL_KEYWORDS -> ScriptTokenKind.KEYWORD
                        word in LSL_EVENTS -> ScriptTokenKind.EVENT
                        word.startsWith("ll") && word.length > 2 && word[2].isUpperCase() -> ScriptTokenKind.BUILTIN
                        else -> null
                    }
                }
                if (kind != null) spans += ScriptTokenSpan(start, i, kind)
                continue
            }
            i++
        }
        return spans
    }

    /** Find all non-overlapping matches of [query] in [source]. */
    fun findAll(source: String, query: String, caseSensitive: Boolean = false): List<ScriptSearchMatch> {
        if (query.isEmpty()) return emptyList()
        val matches = ArrayList<ScriptSearchMatch>()
        var idx = 0
        while (idx <= source.length - query.length) {
            val found = source.indexOf(query, startIndex = idx, ignoreCase = !caseSensitive)
            if (found < 0) break
            matches += ScriptSearchMatch(found, found + query.length)
            idx = found + query.length
        }
        return matches
    }

    /** Replace all occurrences of [query] with [replacement], returning `(newText, replacementCount)`. */
    fun replaceAll(
        source: String,
        query: String,
        replacement: String,
        caseSensitive: Boolean = false,
    ): Pair<String, Int> {
        val matches = findAll(source, query, caseSensitive)
        if (matches.isEmpty()) return source to 0
        val sb = StringBuilder(source.length)
        var cursor = 0
        for (m in matches) {
            sb.append(source, cursor, m.start)
            sb.append(replacement)
            cursor = m.end
        }
        sb.append(source, cursor, source.length)
        return sb.toString() to matches.size
    }

    /** Build line-number gutter text (`1\n2\n...`) matching the line count of [source]. */
    fun lineNumberGutter(source: String): String {
        val lines = source.count { it == '\n' } + 1
        return (1..lines).joinToString("\n")
    }
}
