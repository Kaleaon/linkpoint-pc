package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import java.util.Locale

/**
 * One animation row tracked by the desktop Animation Explorer.
 */
data class PcAnimationEntry(
    val animId: Uuid,
    val name: String,
    val priority: Int?,
    val sourceObjectId: Uuid? = null,
    val sourceObjectName: String = "Unknown source",
    val ownerId: Uuid? = null,
    val ownerName: String = "Unknown",
    val isOwnedBySelf: Boolean = false,
    val isActive: Boolean = true,
    val isBlacklisted: Boolean = false,
    val startedAtMs: Long = 0L,
    val stoppedAtMs: Long? = null,
)

enum class PcAnimationExplorerTab { ACTIVE, RECENT }

/**
 * Pure headless tracker and filter engine for the desktop Animation Explorer.
 * Tracks active animations on the self avatar and preserves a bounded recent
 * history when animations stop, enabling targeted Stop, Revoke, Preview, and
 * Blacklist recovery without typing raw UUIDs.
 */
class PcAnimationExplorerTracker(
    private val maxRecentEntries: Int = 64,
) {
    private val activeById = LinkedHashMap<Uuid, PcAnimationEntry>()
    private val recentList = ArrayList<PcAnimationEntry>()

    /**
     * Reconcile the current active animation snapshot with tracked history.
     * Any previously active animation missing from [currentActive] moves into
     * [recentList] with [nowMs] as its stop timestamp.
     */
    fun updateActive(currentActive: List<PcAnimationEntry>, nowMs: Long) {
        val incomingIds = currentActive.map { it.animId }.toHashSet()
        val stopped = activeById.values.filter { it.animId !in incomingIds }
        for (entry in stopped) {
            activeById.remove(entry.animId)
            recordRecent(entry.copy(isActive = false, stoppedAtMs = nowMs))
        }
        for (entry in currentActive) {
            val prev = activeById[entry.animId]
            activeById[entry.animId] = entry.copy(
                isActive = true,
                startedAtMs = prev?.startedAtMs?.takeIf { it > 0L } ?: entry.startedAtMs.takeIf { it > 0L } ?: nowMs,
                stoppedAtMs = null,
            )
        }
    }

    /** Record an animation into recent history (deduplicated by ID, newest first). */
    fun recordRecent(entry: PcAnimationEntry) {
        recentList.removeAll { it.animId == entry.animId }
        recentList.add(0, entry.copy(isActive = false))
        while (recentList.size > maxRecentEntries) {
            recentList.removeAt(recentList.lastIndex)
        }
    }

    /** Update blacklist flag across both active and recent lists. */
    fun setBlacklisted(animId: Uuid, blacklisted: Boolean) {
        activeById[animId]?.let { activeById[animId] = it.copy(isBlacklisted = blacklisted) }
        for (i in recentList.indices) {
            if (recentList[i].animId == animId) {
                recentList[i] = recentList[i].copy(isBlacklisted = blacklisted)
            }
        }
    }

    /** Filter active or recent entries by Hide Owned flag and case-insensitive search text. */
    fun filtered(
        tab: PcAnimationExplorerTab,
        hideOwned: Boolean,
        query: String = "",
    ): List<PcAnimationEntry> {
        val source = when (tab) {
            PcAnimationExplorerTab.ACTIVE -> activeById.values.toList()
            PcAnimationExplorerTab.RECENT -> recentList.toList()
        }
        val q = query.trim().lowercase(Locale.US)
        return source.filter { entry ->
            if (hideOwned && entry.isOwnedBySelf) return@filter false
            if (q.isEmpty()) return@filter true
            entry.name.lowercase(Locale.US).contains(q) ||
                entry.sourceObjectName.lowercase(Locale.US).contains(q) ||
                entry.ownerName.lowercase(Locale.US).contains(q) ||
                entry.animId.toString().lowercase(Locale.US).contains(q)
        }
    }

    fun activeCount(): Int = activeById.size
    fun recentCount(): Int = recentList.size
    fun clearRecent() = recentList.clear()
}

/**
 * Gateway connecting [PcAnimationExplorerPanel] to `ViewerSession` so unit tests
 * can exercise Stop, Revoke, Preview, Blacklist, and Stop All headlessly.
 */
interface PcAnimationExplorerGateway {
    fun snapshotActive(nowMs: Long): List<PcAnimationEntry>
    fun stopAnimation(animId: Uuid)
    fun revokeAnimation(animId: Uuid, sourceObjectId: Uuid?): String
    fun startPreview(animId: Uuid)
    fun stopPreview(animId: Uuid)
    fun setBlacklisted(animId: Uuid, blacklisted: Boolean)
    fun stopAllAnimations()
}

class SessionAnimationExplorerGateway(
    private val session: ViewerSession,
) : PcAnimationExplorerGateway {
    override fun snapshotActive(nowMs: Long): List<PcAnimationEntry> {
        val selfId = session.selfId ?: return emptyList()
        val started = session.animationPlayer.playingStartedAt(selfId)
        val aoIds = session.aoPlaying()
        val ids = (session.animationPlayer.playing(selfId) + started.keys + aoIds).toCollection(LinkedHashSet())
        val invByAsset = session.inventory.value.items.values.flatten()
            .filter { it.assetType == 20 && it.assetId != null }
            .associateBy { it.assetId!! }
        return ids.map { id ->
            val item = invByAsset[id]
            val owned = id in aoIds || (item != null && (item.ownerId == selfId || item.ownerId == Uuid.ZERO))
            val sourceName = when {
                id in aoIds -> "Client AO"
                item != null -> "Inventory (${item.name})"
                else -> "World / Scripted"
            }
            PcAnimationEntry(
                animId = id,
                name = item?.name ?: "Anim ${id.toString().take(8)}",
                priority = null,
                sourceObjectId = null,
                sourceObjectName = sourceName,
                ownerId = if (owned) selfId else item?.ownerId,
                ownerName = if (owned) "You" else "Unknown",
                isOwnedBySelf = owned,
                isActive = true,
                isBlacklisted = session.isBlacklisted(id),
                startedAtMs = nowMs,
            )
        }
    }

    override fun stopAnimation(animId: Uuid) {
        session.stopAnimation(animId)
    }

    override fun revokeAnimation(animId: Uuid, sourceObjectId: Uuid?): String {
        session.stopAnimation(animId)
        return if (sourceObjectId != null) {
            "Stopped animation $animId (RevokePermissions for object $sourceObjectId pending linkpoint-base verb)."
        } else {
            "Stopped animation $animId (source object unknown; script revoke requires source object metadata)."
        }
    }

    override fun startPreview(animId: Uuid) {
        session.startAnimation(animId)
    }

    override fun stopPreview(animId: Uuid) {
        session.stopAnimation(animId)
    }

    override fun setBlacklisted(animId: Uuid, blacklisted: Boolean) {
        if (blacklisted) {
            session.blacklistAsset(animId)
            session.stopAnimation(animId)
        } else {
            session.unblacklistAsset(animId)
        }
    }

    override fun stopAllAnimations() {
        session.stopAllAnimations()
    }
}
