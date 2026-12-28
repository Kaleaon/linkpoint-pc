package app.linkpoint.pc

/**
 * One visible alert / quick-reply toast managed by [PcQuickReplyToastStateMachine].
 *
 * For IM and Group toasts, [supportsQuickReply] is `true`, allowing inline reply
 * drafting right inside [PcAlertToastOverlay]. While [replyFocused] is `true` or
 * [draft] is non-blank, [expiryPaused] prevents auto-dismissal and eviction.
 */
data class PcQuickReplyToastItem(
    val coalesceKey: String,
    val event: PcAlertEvent,
    val title: String,
    val latestBody: String,
    val messageCount: Int = 1,
    val firstShownAtMs: Long,
    val lastShownAtMs: Long,
    val expiresAtMs: Long,
    val replyFocused: Boolean = false,
    val draft: String = "",
) {
    val supportsQuickReply: Boolean
        get() = event.target is PcAlertTarget.Im || event.target is PcAlertTarget.Group

    /** Active focus or non-blank draft pauses expiry and protects against eviction. */
    val expiryPaused: Boolean
        get() = replyFocused || draft.isNotBlank()
}

/** Outcome of offering a [PcAlertEvent] to [PcQuickReplyToastStateMachine]. */
data class PcQuickReplyToastOfferResult(
    val item: PcQuickReplyToastItem? = null,
    val coalesced: Boolean = false,
    val evicted: PcQuickReplyToastItem? = null,
    val droppedForProtectedCap: Boolean = false,
)

/**
 * Pure, Swing-free state machine for foreground alert and quick-reply toasts.
 *
 * Mirrors Android `QuickReplyToastController.kt`:
 * - Coalesces arriving messages per conversation (`coalesceKey`) in place,
 *   incrementing [PcQuickReplyToastItem.messageCount] and preserving any active
 *   draft and focus state.
 * - Pauses auto-dismiss while the reply input is focused or holds a non-blank draft,
 *   and grants [unfocusGraceMs] when leaving an empty reply field.
 * - Evicts only unprotected (`!expiryPaused`) toasts when [maxVisible] is reached;
 *   if every visible toast is protected by focus or draft, drops the incoming toast
 *   (`droppedForProtectedCap = true`) rather than discarding a user's draft.
 */
class PcQuickReplyToastStateMachine(
    private val maxVisible: Int = DEFAULT_MAX_VISIBLE,
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val unfocusGraceMs: Long = DEFAULT_UNFOCUS_GRACE_MS,
) {
    private val lock = Any()
    private val active = ArrayList<PcQuickReplyToastItem>()

    fun snapshot(): List<PcQuickReplyToastItem> = synchronized(lock) { active.toList() }

    fun size(): Int = synchronized(lock) { active.size }

    fun offer(event: PcAlertEvent, nowMs: Long): PcQuickReplyToastOfferResult = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        val key = event.coalesceKey.ifBlank { defaultCoalesceKey(event.target) }
        val expiresAt = nowMs + defaultTtlMs
        val existingIdx = active.indexOfFirst { it.coalesceKey == key }
        if (existingIdx >= 0) {
            val existing = active[existingIdx]
            val updated = existing.copy(
                event = event,
                title = event.title.trim().ifBlank { existing.title },
                latestBody = event.body.trim(),
                messageCount = existing.messageCount + 1,
                lastShownAtMs = nowMs,
                expiresAtMs = maxOf(existing.expiresAtMs, expiresAt),
            )
            active[existingIdx] = updated
            return@synchronized PcQuickReplyToastOfferResult(item = updated, coalesced = true)
        }

        var evicted: PcQuickReplyToastItem? = null
        if (active.size >= maxVisible) {
            val evictIdx = active.indexOfFirst { !it.expiryPaused }
            if (evictIdx < 0) {
                return@synchronized PcQuickReplyToastOfferResult(droppedForProtectedCap = true)
            }
            evicted = active.removeAt(evictIdx)
        }

        val item = PcQuickReplyToastItem(
            coalesceKey = key,
            event = event,
            title = event.title.trim(),
            latestBody = event.body.trim(),
            messageCount = 1,
            firstShownAtMs = nowMs,
            lastShownAtMs = nowMs,
            expiresAtMs = expiresAt,
        )
        active.add(item)
        PcQuickReplyToastOfferResult(item = item, coalesced = false, evicted = evicted)
    }

    fun setReplyFocused(coalesceKey: String, focused: Boolean, nowMs: Long): Boolean = synchronized(lock) {
        val idx = active.indexOfFirst { it.coalesceKey == coalesceKey }
        if (idx < 0) return@synchronized false
        val item = active[idx]
        active[idx] = if (focused) {
            item.copy(replyFocused = true)
        } else {
            item.copy(
                replyFocused = false,
                expiresAtMs = if (item.draft.isBlank()) {
                    maxOf(item.expiresAtMs, nowMs + unfocusGraceMs)
                } else {
                    item.expiresAtMs
                },
            )
        }
        true
    }

    fun setDraft(coalesceKey: String, draft: String): Boolean = synchronized(lock) {
        val idx = active.indexOfFirst { it.coalesceKey == coalesceKey }
        if (idx < 0) return@synchronized false
        active[idx] = active[idx].copy(draft = draft)
        true
    }

    fun dismiss(coalesceKey: String): Boolean = synchronized(lock) {
        val removed = active.removeAll { it.coalesceKey == coalesceKey }
        removed
    }

    fun pruneExpired(nowMs: Long): List<PcQuickReplyToastItem> = synchronized(lock) {
        pruneExpiredLocked(nowMs)
    }

    fun clear() {
        synchronized(lock) {
            active.clear()
        }
    }

    private fun pruneExpiredLocked(nowMs: Long): List<PcQuickReplyToastItem> {
        val expired = ArrayList<PcQuickReplyToastItem>()
        val iter = active.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (!item.expiryPaused && item.expiresAtMs <= nowMs) {
                expired.add(item)
                iter.remove()
            }
        }
        return expired
    }

    companion object {
        const val DEFAULT_MAX_VISIBLE: Int = 4
        const val DEFAULT_TTL_MS: Long = 6_000L
        const val DEFAULT_UNFOCUS_GRACE_MS: Long = 3_000L

        fun defaultCoalesceKey(target: PcAlertTarget): String = when (target) {
            is PcAlertTarget.Im -> "im:${target.partnerId}"
            is PcAlertTarget.Group -> "group:${target.groupId}"
            is PcAlertTarget.Offer -> "offer:${target.offerId}"
            is PcAlertTarget.Friend -> "friend:${target.friendId}"
            is PcAlertTarget.CalendarReminder -> "calendar:${target.reminderId}"
        }
    }
}
