package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.scene.Vec3
import kotlin.math.roundToInt

/** Context target pre-populated when launching the guided Report Abuse dialog. */
data class PcAbuseReportTarget(
    val abuserId: Uuid? = null,
    val abuserName: String? = null,
    val objectId: Uuid? = null,
    val objectName: String? = null,
    val regionName: String? = null,
    val regionId: Uuid? = null,
    val position: Vec3? = null,
)

/**
 * Pure validation, formatting, and capability-fallback helpers for the guided
 * desktop Report Abuse workflow.
 *
 * Guardrails:
 * - Category defaults to unselected (`null`); submission is blocked until a category is chosen.
 * - Summary must be non-blank.
 * - When `SendUserReportWithScreenshot` is unavailable (OpenSim), the dialog informs the user
 *   clearly that the report will be submitted via UDP `UserReport` (Low 133) without a screenshot.
 */
object PcAbuseReportLogic {
    const val MAX_SUMMARY_LENGTH: Int = 128
    const val MAX_DETAILS_LENGTH: Int = 1024

    fun canSubmit(category: AbuseReportCategory?, summary: String): Boolean =
        category != null && summary.trim().isNotEmpty()

    fun validationHint(category: AbuseReportCategory?, summary: String): String? = when {
        category == null -> "Select an abuse category before submitting."
        summary.trim().isEmpty() -> "Enter a brief summary before submitting."
        else -> null
    }

    fun formatOffender(name: String?, id: Uuid?): String {
        val cleanName = name?.trim().orEmpty()
        val cleanId = id?.takeIf { it != Uuid.ZERO }?.toString()
        return when {
            cleanName.isNotEmpty() && cleanId != null -> "$cleanName ($cleanId)"
            cleanName.isNotEmpty() -> cleanName
            cleanId != null -> cleanId
            else -> "Unknown / Not specified"
        }
    }

    fun formatObject(name: String?, id: Uuid?): String {
        val cleanName = name?.trim().orEmpty()
        val cleanId = id?.takeIf { it != Uuid.ZERO }?.toString()
        return when {
            cleanName.isNotEmpty() && cleanId != null -> "$cleanName ($cleanId)"
            cleanName.isNotEmpty() -> cleanName
            cleanId != null -> cleanId
            else -> "None"
        }
    }

    fun formatLocation(regionName: String?, position: Vec3?): String {
        val reg = regionName?.trim().takeIf { !it.isNullOrEmpty() } ?: "Unknown region"
        return if (position != null) {
            "$reg (${position.x.roundToInt()}, ${position.y.roundToInt()}, ${position.z.roundToInt()})"
        } else {
            reg
        }
    }

    fun screenshotCapabilityNotice(capAvailable: Boolean): String = if (capAvailable) {
        "SendUserReportWithScreenshot capability is available. You may optionally attach a viewport screenshot."
    } else {
        "SendUserReportWithScreenshot is unavailable on this region/grid (OpenSim). Report will be sent via UDP UserReport (Low 133) without a screenshot."
    }
}
