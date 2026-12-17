package app.linkpoint.pc

import kotlin.math.max
import kotlin.math.min

/**
 * Thin desktop UI presentation gates for RLVa (`app/`), mirroring the UI
 * contract from `winui/LinkpointWinUI/RlvaPolicy.h` (Android PR #114,
 * mirror cycle 456).
 *
 * Architecture guardrail (`docs/WINUI-POLICY-TRIAGE.md` / `mirror456-windows-followup.md`):
 * `RlvaEngine` itself (command parser, restriction store, `#RLV` folder tree
 * resolution, `@getinvworn` masks) is shared core business logic and belongs
 * in `linkpoint-base` `commonMain` (U-67) rather than being duplicated in
 * `app/`. This file implements only the Windows desktop UI presentation
 * helpers (name/location masking, lure lock labels, touch distance pre-check
 * with HUD exemption, camera distance clamping, and radial vision-sphere
 * overlay geometry) so `app/` can consume `RlvaEngine` directly once U-67
 * lands in `linkpoint-base`.
 */
data class PcRlvaVisionSphereState(
    val active: Boolean = false,
    val distMinMeters: Float = 0f,
    val distMaxMeters: Float = 10f,
    val valueMin: Float = 0f,
    val valueMax: Float = 1f,
    val tintRed: Float = 0f,
    val tintGreen: Float = 0f,
    val tintBlue: Float = 0f,
    val mode: Int = 0,
) {
    fun computeOverlayAlpha(cameraDistanceMeters: Float): Float {
        if (!active) return 0f
        val dMin = max(distMinMeters, 0f)
        val dMax = max(distMaxMeters, dMin + 0.01f)
        val t = ((cameraDistanceMeters - dMin) / (dMax - dMin)).coerceIn(0f, 1f)
        val vMin = valueMin.coerceIn(0f, 1f)
        val vMax = valueMax.coerceIn(0f, 1f)
        return (vMin + (vMax - vMin) * t).coerceIn(0f, 0.94f)
    }

    companion object {
        val INACTIVE = PcRlvaVisionSphereState()
    }
}

data class PcRlvaSphereOverlay(
    val centerAlpha: Float = 0f,
    val edgeAlpha: Float = 0f,
    val radiusPx: Float = 0f,
    val tintRed: Float = 0f,
    val tintGreen: Float = 0f,
    val tintBlue: Float = 0f,
)

data class PcRlvaTouchCheck(
    val allowed: Boolean,
    val reason: String? = null,
)

object PcRlvaUiGates {
    const val MASKED_RESIDENT_NAME = "A resident"
    const val MASKED_LOCATION_TITLE = "Location hidden (RLVa)"
    const val MASKED_LOCATION_COORDS = "(—, —, —)"
    const val LURE_LOCKED_BUTTON = "Locked"
    const val LURE_LOCKED_TOOLTIP = "Blocked by RLVa (@tplure=n)"
    const val ENV_LOCKED_MESSAGE = "Environment changes are restricted by RLVa"
    const val CAMERA_MIN_DISTANCE_METERS = 1.2f
    const val CAMERA_MAX_DISTANCE_METERS = 64.0f
    const val TOUCH_EPSILON_METERS = 1e-3f

    /** Attachment points 31..38 are HUD slots (AttachmentPoints.isHud). */
    fun isHudAttachmentPoint(attachmentPoint: Int): Boolean = attachmentPoint in 31..38

    fun displayResidentName(actualName: String, canShowNames: Boolean): String =
        if (canShowNames) actualName else MASKED_RESIDENT_NAME

    fun displayLocationTitle(actualRegion: String, canShowLocation: Boolean): String =
        if (canShowLocation) actualRegion else MASKED_LOCATION_TITLE

    fun displayLocationCoords(actualCoords: String, canShowLocation: Boolean): String =
        if (canShowLocation) actualCoords else MASKED_LOCATION_COORDS

    fun lureAcceptLabel(canAcceptLure: Boolean, defaultLabel: String = "Accept"): String =
        if (canAcceptLure) defaultLabel else LURE_LOCKED_BUTTON

    /**
     * Pre-check whether touching an object is allowed under `@fartouch`.
     * HUD attachments (points 31..38), self-attached objects, and unknown
     * distances are exempt; otherwise distances > `limit + 1e-3` are blocked.
     */
    fun checkTouchDistance(
        distanceMeters: Float?,
        maxTouchDistanceMeters: Float?,
        attachmentPoint: Int = 0,
        isSelfAttached: Boolean = false,
    ): PcRlvaTouchCheck {
        if (maxTouchDistanceMeters == null) return PcRlvaTouchCheck(allowed = true)
        if (isSelfAttached || isHudAttachmentPoint(attachmentPoint)) {
            return PcRlvaTouchCheck(allowed = true)
        }
        if (distanceMeters == null) return PcRlvaTouchCheck(allowed = true)
        if (distanceMeters > maxTouchDistanceMeters + TOUCH_EPSILON_METERS) {
            val formatted = String.format(java.util.Locale.US, "%.1f", maxTouchDistanceMeters)
            return PcRlvaTouchCheck(
                allowed = false,
                reason = "Too far to touch (RLVa limit: $formatted m)",
            )
        }
        return PcRlvaTouchCheck(allowed = true)
    }

    /**
     * Clamp camera distance against optional RLVa `@camdistmin`/`@camdistmax`
     * limits (matching `RlvaPolicy.h` CameraRig bounds).
     */
    fun clampCameraDistance(
        requestedMeters: Float,
        minLimitMeters: Float?,
        maxLimitMeters: Float?,
    ): Float {
        val effectiveMax = maxLimitMeters?.coerceIn(0f, CAMERA_MAX_DISTANCE_METERS)
            ?: CAMERA_MAX_DISTANCE_METERS
        val effectiveMin = min(
            minLimitMeters?.coerceIn(0f, CAMERA_MAX_DISTANCE_METERS) ?: CAMERA_MIN_DISTANCE_METERS,
            effectiveMax,
        )
        return requestedMeters.coerceIn(effectiveMin, effectiveMax)
    }

    /** Compute radial vision-sphere overlay geometry for a viewport size. */
    fun sphereOverlay(
        state: PcRlvaVisionSphereState,
        cameraDistanceMeters: Float,
        widthPx: Float,
        heightPx: Float,
    ): PcRlvaSphereOverlay {
        val alpha = state.computeOverlayAlpha(cameraDistanceMeters)
        return PcRlvaSphereOverlay(
            centerAlpha = (alpha * 0.45f).coerceIn(0f, 0.85f),
            edgeAlpha = max(alpha, 0.25f).coerceIn(0f, 0.94f),
            radiusPx = max(max(widthPx, heightPx) * 0.75f, 1f),
            tintRed = state.tintRed.coerceIn(0f, 1f),
            tintGreen = state.tintGreen.coerceIn(0f, 1f),
            tintBlue = state.tintBlue.coerceIn(0f, 1f),
        )
    }
}
