package app.linkpoint.pc

enum class PcTranscriptSearchField {
    SENDER,
    BODY,
}

data class PcSearchableTranscriptItem(
    val messageIndex: Int,
    val messageId: Any,
    val senderHeader: String,
    val displayBody: String,
)

data class PcTranscriptSearchMatch(
    val messageIndex: Int,
    val messageId: Any,
    val field: PcTranscriptSearchField,
    val occurrenceIndex: Int,
    val start: Int,
    val end: Int,
)

/** Literal character span `[start, end)` inside a rendered `JTextPane` document. */
data class PcDocumentMatchSpan(
    val start: Int,
    val end: Int,
)

/**
 * Pure-Kotlin live transcript search engine matching Android `TranscriptSearch.kt`.
 *
 * Performs literal case-insensitive substring matching (no regex syntax) across
 * sender headers and message bodies as well as full rendered `JTextPane` documents.
 */
object PcTranscriptSearchEngine {
    /**
     * Finds all non-overlapping literal case-insensitive substring ranges for [query] in [text].
     */
    fun findCaseInsensitiveRanges(text: String, query: String): List<IntRange> {
        val needle = query.trim()
        if (needle.isEmpty() || text.isEmpty() || needle.length > text.length) return emptyList()
        val ranges = ArrayList<IntRange>()
        var startIndex = 0
        while (startIndex <= text.length - needle.length) {
            val found = text.indexOf(needle, startIndex = startIndex, ignoreCase = true)
            if (found < 0) break
            ranges.add(found until (found + needle.length))
            startIndex = found + needle.length
        }
        return ranges
    }

    /**
     * Computes ordered search matches across sender headers and rendered message bodies.
     */
    fun computeMatches(
        items: List<PcSearchableTranscriptItem>,
        query: String,
    ): List<PcTranscriptSearchMatch> {
        val needle = query.trim()
        if (needle.isEmpty() || items.isEmpty()) return emptyList()
        val matches = ArrayList<PcTranscriptSearchMatch>()
        for (item in items) {
            findCaseInsensitiveRanges(item.senderHeader, needle).forEachIndexed { occurrence, range ->
                matches.add(
                    PcTranscriptSearchMatch(
                        messageIndex = item.messageIndex,
                        messageId = item.messageId,
                        field = PcTranscriptSearchField.SENDER,
                        occurrenceIndex = occurrence,
                        start = range.first,
                        end = range.last + 1,
                    ),
                )
            }
            findCaseInsensitiveRanges(item.displayBody, needle).forEachIndexed { occurrence, range ->
                matches.add(
                    PcTranscriptSearchMatch(
                        messageIndex = item.messageIndex,
                        messageId = item.messageId,
                        field = PcTranscriptSearchField.BODY,
                        occurrenceIndex = occurrence,
                        start = range.first,
                        end = range.last + 1,
                    ),
                )
            }
        }
        return matches
    }

    /** Computes ordered literal case-insensitive spans across a rendered transcript document. */
    fun findDocumentMatches(documentText: String, query: String): List<PcDocumentMatchSpan> =
        findCaseInsensitiveRanges(documentText, query).map { PcDocumentMatchSpan(it.first, it.last + 1) }

    /** Formats the inline 1-based match counter, e.g. `"2 / 5"` or `"0 / 0"`. */
    fun formatMatchCounter(activeIndex: Int, totalMatches: Int): String {
        if (totalMatches <= 0) return "0 / 0"
        val clamped = activeIndex.coerceIn(0, totalMatches - 1)
        return "${clamped + 1} / $totalMatches"
    }
}

/**
 * Pure navigation state for a live transcript find bar.
 */
class PcTranscriptSearchState {
    var query: String = ""
        private set
    var matches: List<PcDocumentMatchSpan> = emptyList()
        private set
    var activeIndex: Int = -1
        private set

    fun update(documentText: String, newQuery: String): List<PcDocumentMatchSpan> {
        val queryChanged = newQuery != query
        query = newQuery
        matches = PcTranscriptSearchEngine.findDocumentMatches(documentText, newQuery)
        activeIndex = when {
            matches.isEmpty() -> -1
            queryChanged || activeIndex !in matches.indices -> 0
            else -> activeIndex
        }
        return matches
    }

    fun nextMatch(): PcDocumentMatchSpan? {
        if (matches.isEmpty()) return null
        activeIndex = if (activeIndex < 0) 0 else (activeIndex + 1) % matches.size
        return matches[activeIndex]
    }

    fun prevMatch(): PcDocumentMatchSpan? {
        if (matches.isEmpty()) return null
        activeIndex = if (activeIndex <= 0) matches.size - 1 else activeIndex - 1
        return matches[activeIndex]
    }

    fun activeMatch(): PcDocumentMatchSpan? = matches.getOrNull(activeIndex)

    fun counterText(): String = PcTranscriptSearchEngine.formatMatchCounter(activeIndex, matches.size)

    fun clear() {
        query = ""
        matches = emptyList()
        activeIndex = -1
    }
}
