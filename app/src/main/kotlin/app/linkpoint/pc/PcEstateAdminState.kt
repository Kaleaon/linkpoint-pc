package app.linkpoint.pc

import app.linkpoint.base.Uuid
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Phase 2 Estate Administration and Top Scripts / Top Colliders
 * state, validation, filtering, and sorting helpers.
 *
 * Mirrors `linkpoint-android` `EstateAdminTabs.kt` and `EstateTopObjectsSheet.kt`.
 * Swing-free so `SelfTest.kt` verifies all sorting, filtering, and region-setting
 * validation offline.
 */

enum class PcEstateAdminTab(val title: String) {
    ACCESS("Access"),
    REGION("Region"),
    DEBUG("Debug"),
    ESTATE("Estate"),
}

/** Official `EstateOwnerMessage` `estateaccessdelta` bit flags. */
object PcEstateAccessDeltaFlags {
    const val ALLOWED_AGENT_ADD: Int = 1 shl 0
    const val ALLOWED_AGENT_REMOVE: Int = 1 shl 1
    const val ALLOWED_GROUP_ADD: Int = 1 shl 2
    const val ALLOWED_GROUP_REMOVE: Int = 1 shl 3
    const val BANNED_AGENT_ADD: Int = 1 shl 6
    const val BANNED_AGENT_REMOVE: Int = 1 shl 7
    const val MANAGER_ADD: Int = 1 shl 8
    const val MANAGER_REMOVE: Int = 1 shl 9
}

enum class PcEstateAccessListKind(
    val label: String,
    val addFlag: Int,
    val removeFlag: Int,
    val isGroup: Boolean = false,
) {
    BANNED("Banned Residents", PcEstateAccessDeltaFlags.BANNED_AGENT_ADD, PcEstateAccessDeltaFlags.BANNED_AGENT_REMOVE),
    ALLOWED("Allowed Residents", PcEstateAccessDeltaFlags.ALLOWED_AGENT_ADD, PcEstateAccessDeltaFlags.ALLOWED_AGENT_REMOVE),
    GROUPS("Allowed Groups", PcEstateAccessDeltaFlags.ALLOWED_GROUP_ADD, PcEstateAccessDeltaFlags.ALLOWED_GROUP_REMOVE, isGroup = true),
    MANAGERS("Estate Managers", PcEstateAccessDeltaFlags.MANAGER_ADD, PcEstateAccessDeltaFlags.MANAGER_REMOVE),
}

data class PcEstateAccessEntry(
    val id: Uuid,
    val name: String,
)

/** Editable Region + Debug settings for the Estate Administration dialog. */
data class PcEstateRegionDraft(
    val blockTerraform: Boolean = false,
    val blockFly: Boolean = false,
    val allowDamage: Boolean = false,
    val restrictPush: Boolean = false,
    val allowLandResell: Boolean = true,
    val allowParcelChanges: Boolean = true,
    val agentLimit: Int = 40,
    val objectBonus: Float = 1.0f,
    val disableScripts: Boolean = false,
    val disableCollisions: Boolean = false,
    val disablePhysics: Boolean = false,
    val fixedSun: Boolean = false,
    val sunHour: Float = 12.0f,
    val allowDirectTeleport: Boolean = true,
    val publicAccess: Boolean = true,
) {
    companion object {
        const val MIN_AGENT_LIMIT = 1
        const val MAX_AGENT_LIMIT = 100
        const val MIN_OBJECT_BONUS = 0.01f
        const val MAX_OBJECT_BONUS = 10.0f

        fun parseAgentLimit(raw: String): Int? =
            raw.trim().toIntOrNull()?.takeIf { it in MIN_AGENT_LIMIT..MAX_AGENT_LIMIT }

        fun parseObjectBonus(raw: String): Float? =
            raw.trim().toFloatOrNull()?.takeIf { it.isFinite() && it in MIN_OBJECT_BONUS..MAX_OBJECT_BONUS }

        fun parseSunHour(raw: String): Float? =
            raw.trim().toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..24f }
    }
}

/** Report type for `LandStatRequest` / `LandStatReply`. */
enum class PcLandStatReportType(val code: Int, val label: String) {
    TOP_COLLIDERS(0, "Top Colliders"),
    TOP_SCRIPTS(1, "Top Scripts"),
}

/** Single row in a `LandStatReply` report. */
data class PcLandStatEntry(
    val taskLocalId: Long,
    val taskId: Uuid,
    val locationX: Float,
    val locationY: Float,
    val locationZ: Float,
    val score: Float,
    val taskName: String,
    val ownerName: String,
    val monoScore: Float = 0f,
    val scriptCount: Int = 0,
)

enum class PcLandStatSortOrder(val label: String) {
    SCORE_DESC("Score (High → Low)"),
    NAME_ASC("Object Name (A → Z)"),
    OWNER_ASC("Owner (A → Z)"),
}

/** Pure-Kotlin filter, sort, and formatting helpers for Top Scripts / Top Colliders `JTable`. */
object PcEstateTopObjectsState {
    fun filterAndSort(
        entries: List<PcLandStatEntry>,
        filterText: String,
        sortOrder: PcLandStatSortOrder,
        locale: Locale = Locale.US,
    ): List<PcLandStatEntry> {
        val needle = filterText.trim().lowercase(locale)
        val filtered = if (needle.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                entry.taskName.lowercase(locale).contains(needle) ||
                    entry.ownerName.lowercase(locale).contains(needle)
            }
        }
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        return when (sortOrder) {
            PcLandStatSortOrder.SCORE_DESC -> filtered.sortedWith(
                compareByDescending<PcLandStatEntry> { it.score }
                    .thenBy(collator) { it.taskName }
                    .thenBy { it.taskLocalId },
            )
            PcLandStatSortOrder.NAME_ASC -> filtered.sortedWith(
                compareBy<PcLandStatEntry, String>(collator) { it.taskName }
                    .thenByDescending { it.score }
                    .thenBy { it.taskLocalId },
            )
            PcLandStatSortOrder.OWNER_ASC -> filtered.sortedWith(
                compareBy<PcLandStatEntry, String>(collator) { it.ownerName }
                    .thenByDescending { it.score }
                    .thenBy(collator) { it.taskName }
                    .thenBy { it.taskLocalId },
            )
        }
    }

    fun formatScore(score: Float, locale: Locale = Locale.US): String =
        String.format(locale, "%.3f ms", score)

    fun formatCoordinates(x: Float, y: Float, z: Float): String =
        "(${x.roundToInt()}, ${y.roundToInt()}, ${z.roundToInt()})"
}
