package app.linkpoint.pc

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import java.io.File

/**
 * A named priority-ordered list of auto-replace keyword-to-replacement mappings.
 *
 * Compatible with Firestorm / Official Second Life Viewer `autoreplace.xml` lists.
 */
data class PcAutoReplaceList(
    val name: String,
    val entries: Map<String, String> = emptyMap(),
)

/** A resolved keyword replacement match from the highest-priority matching [PcAutoReplaceList]. */
data class PcAutoReplaceMatch(
    val keyword: String,
    val replacement: String,
    val listName: String,
)

/**
 * Result of a live word-boundary replacement in a chat input field, including the original text
 * and cursor position needed for one-action Undo (`Ctrl+Z` or Undo chip).
 */
data class PcAutoReplaceEdit(
    val text: String,
    val cursorPosition: Int,
    val replacementStart: Int,
    val replacementEnd: Int,
    val originalKeyword: String,
    val replacementText: String,
    val listName: String,
    val originalText: String,
    val originalCursorPosition: Int,
)

/**
 * Tracks a single undone token so neither subsequent typing nor send-time expansion re-expands
 * the exact token the resident explicitly reverted.
 */
data class PcAutoReplaceSuppression(
    val startIndex: Int,
    val keyword: String,
) {
    fun matches(text: String, tokenStart: Int, token: String): Boolean = tokenStart == startIndex &&
        token == keyword &&
        startIndex >= 0 &&
        startIndex + keyword.length <= text.length &&
        text.regionMatches(startIndex, keyword, 0, keyword.length)
}

/** Bundled default auto-replace lists modeled on Firestorm's `app_settings/autoreplace.xml`. */
object PcDefaultAutoReplaceLists {
    const val ABBREVIATIONS_LIST_NAME = "Abbreviations"
    const val SPELLING_CORRECTIONS_LIST_NAME = "Spelling Corrections"

    fun defaults(): List<PcAutoReplaceList> = listOf(
        PcAutoReplaceList(
            name = ABBREVIATIONS_LIST_NAME,
            entries = linkedMapOf(
                "brb" to "be right back",
                "afk" to "away from keyboard",
                "wb" to "welcome back",
                "ty" to "thank you",
                "yw" to "you're welcome",
                "np" to "no problem",
                "imho" to "in my humble opinion",
                "imo" to "in my opinion",
                "btw" to "by the way",
                "fyi" to "for your information",
                "idk" to "I don't know",
                "omw" to "on my way",
                "gtg" to "got to go",
                "ttyl" to "talk to you later",
                "irl" to "in real life",
                "sl" to "Second Life",
                "tp" to "teleport",
                "lm" to "landmark",
            ),
        ),
        PcAutoReplaceList(
            name = SPELLING_CORRECTIONS_LIST_NAME,
            entries = linkedMapOf(
                "teh" to "the",
                "hte" to "the",
                "adn" to "and",
                "taht" to "that",
                "waht" to "what",
                "wiht" to "with",
                "becuase" to "because",
                "recieve" to "receive",
                "seperate" to "separate",
                "definately" to "definitely",
                "occured" to "occurred",
                "untill" to "until",
            ),
        ),
    )
}

/**
 * Pure-Kotlin Firestorm-compatible chat auto-replace engine for Linkpoint PC.
 *
 * Preserves command precedence with [LocalChatComposer.parse]:
 * - Never alters `/lua` (or custom [macroPrefix]) macro lines.
 * - Never alters leading `/N` channel prefixes, `/me`, `/say`, `/shout`, `/whisper` prefix tokens
 *   while still expanding regular message words typed after them.
 * - Never alters other leading `/...` viewer commands or CmdLine inputs in local chat.
 * - Supports `FIRE-36304` punctuation-aware keyword matching (punctuation keywords like `:)`,
 *   `<3`, `w/`, `etc.` and wrapped words like `(brb)`, `"ty"`, `brb!`).
 */
object PcChatAutoReplaceEngine {
    private val TRAILING_BOUNDARY_PUNCTUATION: Set<Char> = setOf(
        '.', ',', '!', '?', ';', ':', ')', ']', '}', '"', '\'', '»', '”', '’',
    )

    private val LEADING_WRAPPER_PUNCTUATION: Set<Char> = setOf(
        '(', '[', '{', '"', '\'', '«', '“', '‘',
    )

    private val CHAT_PREFIX_SLASH_COMMANDS: Set<String> = setOf(
        "say",
        "shout",
        "whisper",
        "me",
    )

    /** Resolves [word] across [lists] in priority order (index 0 first), exact case-sensitive match. */
    fun replaceWord(
        word: String,
        lists: List<PcAutoReplaceList>,
    ): PcAutoReplaceMatch? {
        if (word.isEmpty() || lists.isEmpty()) return null
        for (list in lists) {
            val replacement = list.entries[word]
            if (replacement != null) {
                return PcAutoReplaceMatch(
                    keyword = word,
                    replacement = replacement,
                    listName = list.name,
                )
            }
        }
        return null
    }

    /** Returns `true` when [ch] is a whitespace or punctuation boundary that can trigger expansion. */
    fun isBoundaryChar(ch: Char): Boolean = ch.isWhitespace() || ch in TRAILING_BOUNDARY_PUNCTUATION

    /**
     * Attempts a live word-boundary replacement right before [cursorPosition] in [currentText].
     */
    fun tryLiveReplace(
        previousText: String,
        currentText: String,
        cursorPosition: Int,
        lists: List<PcAutoReplaceList>,
        isLocalChat: Boolean = false,
        macroPrefix: String = "/lua",
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
        suppressed: PcAutoReplaceSuppression? = null,
    ): PcAutoReplaceEdit? {
        if (lists.isEmpty()) return null
        if (currentText.length <= previousText.length) return null
        val safeCursor = cursorPosition.coerceIn(0, currentText.length)
        if (safeCursor <= 0) return null

        val triggerChar = currentText[safeCursor - 1]
        if (!isBoundaryChar(triggerChar)) return null

        if (shouldSkipWholeInput(currentText, isLocalChat, macroPrefix, commandLineEnabled, isViewerCommandInput)) {
            return null
        }

        val tokenEndExclusive = if (triggerChar.isWhitespace()) safeCursor - 1 else safeCursor
        val tokenStart = findWhitespaceTokenStart(currentText, tokenEndExclusive)
        if (tokenStart >= tokenEndExclusive) return null

        if (isExcludedSlashCommandToken(currentText, tokenStart, tokenEndExclusive)) {
            return null
        }

        val resolved = resolveCandidateToken(
            text = currentText,
            tokenStart = tokenStart,
            tokenEndExclusive = tokenEndExclusive,
            triggeredByPunctuation = !triggerChar.isWhitespace(),
            lists = lists,
            suppressed = suppressed,
        ) ?: return null

        val replacedText = buildString(
            currentText.length - (resolved.end - resolved.start) + resolved.match.replacement.length,
        ) {
            append(currentText, 0, resolved.start)
            append(resolved.match.replacement)
            append(currentText, resolved.end, currentText.length)
        }
        val lengthDelta = resolved.match.replacement.length - (resolved.end - resolved.start)
        val newCursor = (safeCursor + lengthDelta).coerceIn(0, replacedText.length)

        return PcAutoReplaceEdit(
            text = replacedText,
            cursorPosition = newCursor,
            replacementStart = resolved.start,
            replacementEnd = resolved.start + resolved.match.replacement.length,
            originalKeyword = resolved.match.keyword,
            replacementText = resolved.match.replacement,
            listName = resolved.match.listName,
            originalText = currentText,
            originalCursorPosition = safeCursor,
        )
    }

    /**
     * Expands the final token in [text] at send time (when the resident presses Enter without
     * typing a trailing space or punctuation).
     */
    fun expandFinalWordOnSend(
        text: String,
        lists: List<PcAutoReplaceList>,
        isLocalChat: Boolean = false,
        macroPrefix: String = "/lua",
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
        suppressed: PcAutoReplaceSuppression? = null,
    ): String {
        if (text.isBlank() || lists.isEmpty()) return text
        if (shouldSkipWholeInput(text, isLocalChat, macroPrefix, commandLineEnabled, isViewerCommandInput)) {
            return text
        }

        var tokenEndExclusive = text.length
        while (tokenEndExclusive > 0 && text[tokenEndExclusive - 1].isWhitespace()) {
            tokenEndExclusive--
        }
        if (tokenEndExclusive <= 0) return text

        val tokenStart = findWhitespaceTokenStart(text, tokenEndExclusive)
        if (tokenStart >= tokenEndExclusive) return text
        if (isExcludedSlashCommandToken(text, tokenStart, tokenEndExclusive)) {
            return text
        }

        val lastChar = text[tokenEndExclusive - 1]
        val resolved = resolveCandidateToken(
            text = text,
            tokenStart = tokenStart,
            tokenEndExclusive = tokenEndExclusive,
            triggeredByPunctuation = lastChar in TRAILING_BOUNDARY_PUNCTUATION,
            lists = lists,
            suppressed = suppressed,
        ) ?: return text

        return buildString(text.length - (resolved.end - resolved.start) + resolved.match.replacement.length) {
            append(text, 0, resolved.start)
            append(resolved.match.replacement)
            append(text, resolved.end, text.length)
        }
    }

    private data class ResolvedCandidate(
        val start: Int,
        val end: Int,
        val match: PcAutoReplaceMatch,
    )

    private fun resolveCandidateToken(
        text: String,
        tokenStart: Int,
        tokenEndExclusive: Int,
        triggeredByPunctuation: Boolean,
        lists: List<PcAutoReplaceList>,
        suppressed: PcAutoReplaceSuppression?,
    ): ResolvedCandidate? {
        fun trySpan(start: Int, end: Int): ResolvedCandidate? {
            if (start >= end) return null
            val candidate = text.substring(start, end)
            if (suppressed != null && suppressed.matches(text, start, candidate)) {
                return null
            }
            val match = replaceWord(candidate, lists) ?: return null
            return ResolvedCandidate(start = start, end = end, match = match)
        }

        trySpan(tokenStart, tokenEndExclusive)?.let { return it }

        val strippedLeadingStart = stripLeadingWrappers(text, tokenStart, tokenEndExclusive)
        if (strippedLeadingStart > tokenStart) {
            trySpan(strippedLeadingStart, tokenEndExclusive)?.let { return it }
        }

        if (triggeredByPunctuation) {
            var trimmedEnd = tokenEndExclusive
            while (trimmedEnd > tokenStart && text[trimmedEnd - 1] in TRAILING_BOUNDARY_PUNCTUATION) {
                trimmedEnd--
            }
            if (trimmedEnd < tokenEndExclusive && trimmedEnd > tokenStart) {
                trySpan(tokenStart, trimmedEnd)?.let { return it }
                val innerStart = stripLeadingWrappers(text, tokenStart, trimmedEnd)
                if (innerStart > tokenStart) {
                    trySpan(innerStart, trimmedEnd)?.let { return it }
                }
            }
        }

        return null
    }

    private fun stripLeadingWrappers(text: String, start: Int, end: Int): Int {
        var idx = start
        while (idx < end && text[idx] in LEADING_WRAPPER_PUNCTUATION) {
            idx++
        }
        return idx
    }

    private fun findWhitespaceTokenStart(text: String, endExclusive: Int): Int {
        var idx = endExclusive
        while (idx > 0 && !text[idx - 1].isWhitespace()) {
            idx--
        }
        return idx
    }

    private fun shouldSkipWholeInput(
        text: String,
        isLocalChat: Boolean,
        macroPrefix: String,
        commandLineEnabled: Boolean,
        isViewerCommandInput: (String) -> Boolean,
    ): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.isEmpty()) return false

        // Highest priority: never touch /lua (or custom macroPrefix) lines in local chat.
        if (isLocalChat && isMacroChatLine(text, macroPrefix)) {
            return true
        }

        if (trimmed.startsWith("/")) {
            val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
            if (spaceIdx < 0) {
                return true
            }
            val cmdToken = trimmed.substring(1, spaceIdx)
            if (cmdToken.isEmpty()) return false
            if (isChatMessageSlashPrefix(cmdToken)) {
                return false
            }
            return isLocalChat
        }

        if (isLocalChat && commandLineEnabled && isViewerCommandInput(text)) {
            return true
        }
        return false
    }

    private fun isChatMessageSlashPrefix(cmdToken: String): Boolean {
        if (cmdToken.toIntOrNull() != null) return true
        return cmdToken.lowercase() in CHAT_PREFIX_SLASH_COMMANDS
    }

    private fun isExcludedSlashCommandToken(
        text: String,
        tokenStart: Int,
        tokenEndExclusive: Int,
    ): Boolean {
        var firstNonSpace = 0
        while (firstNonSpace < text.length && text[firstNonSpace].isWhitespace()) {
            firstNonSpace++
        }
        if (firstNonSpace >= text.length || text[firstNonSpace] != '/') return false
        var firstTokenEnd = firstNonSpace
        while (firstTokenEnd < text.length && !text[firstTokenEnd].isWhitespace()) {
            firstTokenEnd++
        }
        return tokenStart <= firstTokenEnd && tokenEndExclusive <= firstTokenEnd
    }
}

/** Failure reasons when importing a Firestorm `autoreplace.xml` LLSD file. */
enum class PcAutoReplaceImportError {
    EMPTY_INPUT,
    FILE_TOO_LARGE,
    MALFORMED_XML,
    INVALID_SCHEMA,
    NO_VALID_LISTS,
}

sealed class PcAutoReplaceImportResult {
    data class Success(val lists: List<PcAutoReplaceList>) : PcAutoReplaceImportResult()
    data class Failure(
        val error: PcAutoReplaceImportError,
        val message: String,
    ) : PcAutoReplaceImportResult()
}

/**
 * LLSD XML import/export codec compatible with Firestorm and Official Second Life Viewer
 * `autoreplace.xml` files (`Order` + `Lists`, plus Firestorm single-list `Name` + `List`).
 */
object PcAutoReplaceLlsdCodec {
    const val KEY_ORDER = "Order"
    const val KEY_LISTS = "Lists"
    const val KEY_SINGLE_NAME = "Name"
    const val KEY_SINGLE_LIST = "List"
    const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

    fun exportToXml(lists: List<PcAutoReplaceList>): String {
        val order = ArrayList<String>(lists.size)
        val listsMap = LinkedHashMap<String, Map<String, String>>(lists.size)
        for (list in lists) {
            val cleanName = list.name.trim()
            if (cleanName.isEmpty() || listsMap.containsKey(cleanName)) continue
            order.add(cleanName)
            val entriesCopy = LinkedHashMap<String, String>(list.entries.size)
            for ((keyword, replacement) in list.entries) {
                if (keyword.isNotEmpty()) {
                    entriesCopy[keyword] = replacement
                }
            }
            listsMap[cleanName] = entriesCopy
        }
        val root = linkedMapOf<String, Any?>(
            KEY_ORDER to order,
            KEY_LISTS to listsMap,
        )
        return Llsd.toXml(root)
    }

    fun importFromXml(xml: String): PcAutoReplaceImportResult {
        if (xml.isBlank()) {
            return PcAutoReplaceImportResult.Failure(
                error = PcAutoReplaceImportError.EMPTY_INPUT,
                message = "Selected auto-replace XML file is empty.",
            )
        }
        if (xml.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
            return PcAutoReplaceImportResult.Failure(
                error = PcAutoReplaceImportError.FILE_TOO_LARGE,
                message = "Auto-replace XML exceeds the 2 MiB size limit.",
            )
        }
        val parsed = try {
            Llsd.parseXml(xml)
        } catch (e: Exception) {
            return PcAutoReplaceImportResult.Failure(
                error = PcAutoReplaceImportError.MALFORMED_XML,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Malformed LLSD XML.",
            )
        }
        val rootMap = parsed.asLlsdMap()
            ?: return PcAutoReplaceImportResult.Failure(
                error = PcAutoReplaceImportError.INVALID_SCHEMA,
                message = "Root LLSD element must be a <map>.",
            )

        val rawLists = rootMap[KEY_LISTS]?.asLlsdMap()
        if (rawLists != null) {
            val parsedListsByName = LinkedHashMap<String, PcAutoReplaceList>()
            for ((rawName, rawEntries) in rawLists) {
                val listName = rawName.trim()
                if (listName.isEmpty()) continue
                val entriesMap = rawEntries.asLlsdMap() ?: continue
                parsedListsByName[listName] = PcAutoReplaceList(
                    name = listName,
                    entries = extractStringEntries(entriesMap),
                )
            }
            val ordered = ArrayList<PcAutoReplaceList>(parsedListsByName.size)
            val seen = HashSet<String>(parsedListsByName.size)
            val rawOrder = rootMap[KEY_ORDER]?.asLlsdList().orEmpty()
            for (item in rawOrder) {
                val name = (item as? String)?.trim().orEmpty()
                val match = parsedListsByName[name]
                if (match != null && seen.add(name)) {
                    ordered.add(match)
                }
            }
            for ((name, list) in parsedListsByName) {
                if (seen.add(name)) {
                    ordered.add(list)
                }
            }
            if (ordered.isEmpty() && rawLists.isNotEmpty()) {
                return PcAutoReplaceImportResult.Failure(
                    error = PcAutoReplaceImportError.NO_VALID_LISTS,
                    message = "No valid replacement lists were found in the XML file.",
                )
            }
            return PcAutoReplaceImportResult.Success(ordered)
        }

        val singleName = (rootMap[KEY_SINGLE_NAME] as? String)?.trim()
        val singleMap = rootMap[KEY_SINGLE_LIST]?.asLlsdMap()
        if (!singleName.isNullOrEmpty() && singleMap != null) {
            return PcAutoReplaceImportResult.Success(
                listOf(
                    PcAutoReplaceList(
                        name = singleName,
                        entries = extractStringEntries(singleMap),
                    ),
                ),
            )
        }

        return PcAutoReplaceImportResult.Failure(
            error = PcAutoReplaceImportError.INVALID_SCHEMA,
            message = "Expected Firestorm autoreplace.xml with 'Lists' map or single-list 'Name'/'List' keys.",
        )
    }

    private fun extractStringEntries(rawMap: Map<String, Any?>): Map<String, String> {
        val entries = LinkedHashMap<String, String>(rawMap.size)
        for ((k, v) in rawMap) {
            if (k.isNotEmpty() && v is String) {
                entries[k] = v
            }
        }
        return entries
    }
}

/**
 * Pure per-composer state tracking previous input text, the most recent live expansion for
 * one-action Undo (`Ctrl+Z` / Undo chip), and token suppression so undone tokens never re-expand.
 */
class PcAutoReplaceComposerState {
    var previousText: String = ""
        private set
    var lastEdit: PcAutoReplaceEdit? = null
        private set
    var suppression: PcAutoReplaceSuppression? = null
        private set

    fun onTextChanged(
        currentText: String,
        cursorPosition: Int,
        enabled: Boolean,
        lists: List<PcAutoReplaceList>,
        isLocalChat: Boolean,
        macroPrefix: String = "/lua",
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
    ): PcAutoReplaceEdit? {
        if (currentText.isEmpty()) {
            previousText = ""
            lastEdit = null
            suppression = null
            return null
        }
        val activeSuppression = suppression
        if (activeSuppression != null &&
            (activeSuppression.startIndex + activeSuppression.keyword.length > currentText.length ||
                !currentText.regionMatches(
                    activeSuppression.startIndex,
                    activeSuppression.keyword,
                    0,
                    activeSuppression.keyword.length,
                ))
        ) {
            suppression = null
        }
        if (!enabled || lists.isEmpty()) {
            previousText = currentText
            lastEdit = null
            return null
        }
        val edit = PcChatAutoReplaceEngine.tryLiveReplace(
            previousText = previousText,
            currentText = currentText,
            cursorPosition = cursorPosition,
            lists = lists,
            isLocalChat = isLocalChat,
            macroPrefix = macroPrefix,
            commandLineEnabled = commandLineEnabled,
            isViewerCommandInput = isViewerCommandInput,
            suppressed = suppression,
        )
        if (edit != null) {
            previousText = edit.text
            lastEdit = edit
            suppression = null
            return edit
        }
        previousText = currentText
        return null
    }

    /**
     * Reverts [lastEdit] if the current field text still matches the expanded text,
     * and records [PcAutoReplaceSuppression] so the undone token is not re-expanded.
     */
    fun undoLastEdit(currentText: String): PcAutoReplaceEdit? {
        val edit = lastEdit ?: return null
        if (currentText != edit.text) {
            lastEdit = null
            return null
        }
        lastEdit = null
        suppression = PcAutoReplaceSuppression(
            startIndex = edit.replacementStart,
            keyword = edit.originalKeyword,
        )
        previousText = edit.originalText
        return edit
    }

    /** Expands the trailing token on send (unless suppressed) and resets transient composer state. */
    fun expandOnSend(
        text: String,
        enabled: Boolean,
        lists: List<PcAutoReplaceList>,
        isLocalChat: Boolean,
        macroPrefix: String = "/lua",
        commandLineEnabled: Boolean = true,
        isViewerCommandInput: (String) -> Boolean = { false },
    ): String {
        val out = if (!enabled || lists.isEmpty()) {
            text
        } else {
            PcChatAutoReplaceEngine.expandFinalWordOnSend(
                text = text,
                lists = lists,
                isLocalChat = isLocalChat,
                macroPrefix = macroPrefix,
                commandLineEnabled = commandLineEnabled,
                isViewerCommandInput = isViewerCommandInput,
                suppressed = suppression,
            )
        }
        reset()
        return out
    }

    fun reset() {
        previousText = ""
        lastEdit = null
        suppression = null
    }
}

/**
 * Atomic per-account persistence for Firestorm-compatible `autoreplace.xml` lists.
 */
object PcAutoReplaceStore {
    fun fileFor(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File {
        val safe = PcChatLogStore.sanitizeKey("${gridKey.trim()}_${username.trim()}")
        return File(dir, "linkpoint-autoreplace-$safe.xml")
    }

    fun load(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): List<PcAutoReplaceList> {
        val raw = AtomicFiles.readTextOrNull(fileFor(gridKey, username, dir))
            ?: return PcDefaultAutoReplaceLists.defaults()
        return when (val result = PcAutoReplaceLlsdCodec.importFromXml(raw)) {
            is PcAutoReplaceImportResult.Success -> result.lists
            is PcAutoReplaceImportResult.Failure -> PcDefaultAutoReplaceLists.defaults()
        }
    }

    fun save(
        lists: List<PcAutoReplaceList>,
        gridKey: String,
        username: String,
        dir: File = AtomicFiles.appDir(),
    ): Boolean {
        val xml = PcAutoReplaceLlsdCodec.exportToXml(lists)
        return AtomicFiles.writeText(fileFor(gridKey, username, dir), xml)
    }
}
