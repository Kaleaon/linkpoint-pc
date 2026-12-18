package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.Vec3
import java.util.Locale
import kotlin.math.floor

/**
 * Pure-Kotlin parcel administration models, dirty-tracked draft state,
 * timed ban duration bounds/presets, permission gating, boundary snapping,
 * terraform brush state, and session gateway boundary.
 *
 * Kept completely free of Swing dependencies so `SelfTest.kt` can verify
 * every rule offline without a live grid or AWT window.
 */

/** Official Second Life parcel flag bitmasks (`ParcelFlags` U32). */
object PcParcelFlags {
    const val ALLOW_FLY: Long = 1L shl 0
    const val ALLOW_OTHER_SCRIPTS: Long = 1L shl 1
    const val FOR_SALE: Long = 1L shl 2
    const val FOR_SALE_OBJECTS: Long = 1L shl 3
    const val ALLOW_LANDMARK: Long = 1L shl 4
    const val ALLOW_TERRAFORM: Long = 1L shl 5
    const val ALLOW_DAMAGE: Long = 1L shl 6
    const val CREATE_OBJECTS: Long = 1L shl 7
    const val USE_ACCESS_GROUP: Long = 1L shl 8
    const val USE_ACCESS_LIST: Long = 1L shl 9
    const val USE_BAN_LIST: Long = 1L shl 10
    const val USE_PASS_LIST: Long = 1L shl 11
    const val SHOW_DIRECTORY: Long = 1L shl 12
    const val MATURE_PUBLISH: Long = 1L shl 13
    const val SOUND_LOCAL: Long = 1L shl 15
    const val SELL_PARCEL_OBJECTS: Long = 1L shl 16
    const val ALLOW_GROUP_OBJECTS: Long = 1L shl 26
    const val ALLOW_GROUP_SCRIPTS: Long = 1L shl 25
    const val RESTRICT_PUSHOBJECT: Long = 1L shl 21
    const val ALLOW_VOICE_CHAT: Long = 1L shl 29
    const val USE_ESTATE_VOICE_CHAN: Long = 1L shl 30
}

/** Official Second Life `ParcelPropertiesUpdate` dirty-field bitmask. */
object PcParcelUpdateFlags {
    const val PARCEL_FLAGS: Long = 1L shl 0
    const val NAME: Long = 1L shl 1
    const val DESC: Long = 1L shl 2
    const val MUSIC_URL: Long = 1L shl 3
    const val MEDIA_URL: Long = 1L shl 4
    const val PASS_PRICE: Long = 1L shl 8
    const val PASS_HOURS: Long = 1L shl 9
    const val LANDING_TYPE: Long = 1L shl 11
    const val USER_LOCATION: Long = 1L shl 12
    const val USER_LOOK_AT: Long = 1L shl 13
}

/** Official Second Life group power bits for parcel administration and commerce. */
object PcGroupLandPowers {
    const val LAND_DEED: Long = 1L shl 14
    const val LAND_OPTIONS: Long = 1L shl 18
    const val LAND_EDIT: Long = 1L shl 19
    const val LAND_DIVIDE_JOIN: Long = 1L shl 20
    const val LAND_SET_SALE_INFO: Long = 1L shl 22
    const val LAND_MANAGE_ALLOWED: Long = 1L shl 24
    const val LAND_MANAGE_BANNED: Long = 1L shl 25
    const val LAND_MANAGE_PASSES: Long = 1L shl 26
    const val LAND_RETURN_GROUP_OWNED: Long = 1L shl 32
    const val LAND_RETURN_NON_GROUP: Long = 1L shl 33
}

/** Parcel landing-point policy (`LandingType` U8 in `ParcelProperties`). */
enum class PcParcelLandingType(val code: Int, val label: String) {
    NONE(0, "Blocked"),
    LANDING_POINT(1, "Landing Point"),
    DIRECT(2, "Anywhere"),
    ;

    companion object {
        fun fromCode(code: Int): PcParcelLandingType =
            entries.firstOrNull { it.code == code } ?: DIRECT
    }
}

/** 4m-aligned parcel selection rectangle within a 256×256m simulator region. */
data class PcParcelSelectionBounds(
    val west: Float,
    val south: Float,
    val east: Float,
    val north: Float,
) {
    val widthMeters: Float get() = (east - west).coerceAtLeast(0f)
    val depthMeters: Float get() = (north - south).coerceAtLeast(0f)
    val areaSqm: Int get() = (widthMeters * depthMeters).toInt()
    val isValid: Boolean
        get() = west.isFinite() && south.isFinite() && east.isFinite() && north.isFinite() &&
            west >= 0f && south >= 0f &&
            east <= REGION_SIZE_METERS && north <= REGION_SIZE_METERS &&
            east > west && north > south &&
            (west % GRID_STEP_METERS == 0f) && (south % GRID_STEP_METERS == 0f) &&
            (east % GRID_STEP_METERS == 0f) && (north % GRID_STEP_METERS == 0f)

    companion object {
        const val GRID_STEP_METERS: Float = 4f
        const val REGION_SIZE_METERS: Float = 256f

        /** Snap arbitrary coordinates to a valid 4m-aligned parcel selection rectangle. */
        fun snapped(west: Float, south: Float, east: Float, north: Float): PcParcelSelectionBounds {
            val maxOrigin = REGION_SIZE_METERS - GRID_STEP_METERS
            val w = (floor(west.coerceIn(0f, maxOrigin) / GRID_STEP_METERS) * GRID_STEP_METERS).coerceIn(0f, maxOrigin)
            val s = (floor(south.coerceIn(0f, maxOrigin) / GRID_STEP_METERS) * GRID_STEP_METERS).coerceIn(0f, maxOrigin)
            val e = (floor(east.coerceIn(w + GRID_STEP_METERS, REGION_SIZE_METERS) / GRID_STEP_METERS) * GRID_STEP_METERS)
                .coerceIn(w + GRID_STEP_METERS, REGION_SIZE_METERS)
            val n = (floor(north.coerceIn(s + GRID_STEP_METERS, REGION_SIZE_METERS) / GRID_STEP_METERS) * GRID_STEP_METERS)
                .coerceIn(s + GRID_STEP_METERS, REGION_SIZE_METERS)
            return PcParcelSelectionBounds(west = w, south = s, east = e, north = n)
        }
    }
}

/**
 * Computes a valid 4m-snapped [PcParcelSelectionBounds] cell around [position] for retrying
 * parcel property requests, falling back to the region center `(124..128)` when unavailable.
 */
fun parcelRetryBoundsForPosition(position: Vec3?): PcParcelSelectionBounds {
    val step = PcParcelSelectionBounds.GRID_STEP_METERS
    val maxOrigin = PcParcelSelectionBounds.REGION_SIZE_METERS - step
    if (position == null || !position.x.isFinite() || !position.y.isFinite()) {
        return PcParcelSelectionBounds(west = 124f, south = 124f, east = 128f, north = 128f)
    }
    val west = (floor(position.x.coerceIn(0f, maxOrigin) / step) * step).coerceIn(0f, maxOrigin)
    val south = (floor(position.y.coerceIn(0f, maxOrigin) / step) * step).coerceIn(0f, maxOrigin)
    return PcParcelSelectionBounds(west = west, south = south, east = west + step, north = south + step)
}

/**
 * Enriched parcel snapshot bridging `linkpoint-base`'s `ParcelInfo` with the extended
 * fields tracked by parcel administration and land commerce.
 */
data class PcParcelSnapshot(
    val localId: Int,
    val name: String,
    val description: String,
    val areaSqm: Int,
    val ownerId: Uuid?,
    val groupId: Uuid? = null,
    val isGroupOwned: Boolean = false,
    val maxPrims: Int? = null,
    val totalPrims: Int? = null,
    val ownerPrims: Int? = null,
    val groupPrims: Int? = null,
    val otherPrims: Int? = null,
    val musicUrl: String = "",
    val mediaUrl: String = "",
    val mediaType: String = "",
    val mediaDescription: String = "",
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
    val mediaAutoScale: Boolean = false,
    val mediaLoop: Boolean = false,
    val parcelFlags: Long = 0L,
    val landingType: Int = PcParcelLandingType.DIRECT.code,
    val userLocation: Vec3 = Vec3(128f, 128f, 25f),
    val userLookAt: Vec3 = Vec3(1f, 0f, 0f),
    val otherCleanTime: Int = 0,
    val passPrice: Int = 0,
    val passHours: Float = 0f,
    val salePrice: Int = 0,
    val authBuyerId: Uuid? = null,
) {
    val isForSale: Boolean get() = (parcelFlags and PcParcelFlags.FOR_SALE) != 0L

    companion object {
        fun fromBase(parcel: ParcelInfo): PcParcelSnapshot = PcParcelSnapshot(
            localId = parcel.localId,
            name = parcel.name,
            description = parcel.description,
            areaSqm = parcel.areaSqm,
            ownerId = parcel.ownerId,
            groupId = parcel.groupId,
            isGroupOwned = parcel.isGroupOwned,
            maxPrims = parcel.maxPrims,
            totalPrims = parcel.totalPrims,
            musicUrl = parcel.musicUrl,
            mediaUrl = parcel.mediaUrl,
            mediaType = parcel.media?.type.orEmpty(),
            mediaDescription = parcel.media?.description.orEmpty(),
            mediaWidth = parcel.media?.width ?: 0,
            mediaHeight = parcel.media?.height ?: 0,
            mediaAutoScale = parcel.media?.autoScale ?: false,
            mediaLoop = parcel.media?.loop ?: false,
            parcelFlags = parcel.parcelFlags?.toLong()?.and(0xFFFFFFFFL) ?: 0L,
        )
    }
}

/** Format parcel pass hours cleanly for text fields (e.g., `1`, `1.5`, `24`). */
fun formatParcelPassHoursInput(hours: Float): String {
    if (!hours.isFinite() || hours <= 0f) return "0"
    return if (hours % 1f == 0f) {
        hours.toInt().toString()
    } else {
        String.format(Locale.US, "%.1f", hours)
    }
}

/** Editable parcel fields tracked individually by [PcParcelEditDraft]. */
enum class PcParcelDraftField {
    NAME,
    DESCRIPTION,
    MUSIC_URL,
    MEDIA_URL,
    FLAGS,
    LANDING_TYPE,
    LANDING_LOCATION,
    LANDING_LOOK_AT,
    AUTO_RETURN,
    PASS_PRICE,
    PASS_HOURS,
}

/**
 * Pure-Kotlin dirty-tracked draft state holder matching `linkpoint-android` `ParcelEditDraft.kt`.
 *
 * Preserves unsaved edits across incoming `ParcelProperties` packets, syncs clean fields,
 * flags [serverChangedWhileDirty] when the simulator modifies a dirty field to a different value,
 * and records [pendingParcelSwitch] when the avatar crosses onto another parcel while unsaved
 * edits exist.
 */
data class PcParcelEditDraft(
    val baseline: PcParcelSnapshot,
    val localId: Int = baseline.localId,
    val name: String = baseline.name,
    val description: String = baseline.description,
    val musicUrl: String = baseline.musicUrl,
    val mediaUrl: String = baseline.mediaUrl,
    val flags: Long = baseline.parcelFlags,
    val landingType: PcParcelLandingType = PcParcelLandingType.fromCode(baseline.landingType),
    val landingLocation: Vec3 = baseline.userLocation,
    val landingLookAt: Vec3 = baseline.userLookAt,
    val autoReturnText: String = baseline.otherCleanTime.toString(),
    val passPriceText: String = baseline.passPrice.coerceAtLeast(0).toString(),
    val passHoursText: String = formatParcelPassHoursInput(baseline.passHours),
    val dirtyFields: Set<PcParcelDraftField> = emptySet(),
    val serverChangedWhileDirty: Boolean = false,
    val pendingParcelSwitch: PcParcelSnapshot? = null,
    val dismissedSwitchLocalId: Int? = null,
) {
    val hasDirtyFields: Boolean get() = dirtyFields.isNotEmpty()

    fun isDirty(field: PcParcelDraftField): Boolean = field in dirtyFields

    fun withName(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.NAME,
        matchesBaseline = value == baseline.name,
    ) { copy(name = value) }

    fun withDescription(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.DESCRIPTION,
        matchesBaseline = value == baseline.description,
    ) { copy(description = value) }

    fun withMusicUrl(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.MUSIC_URL,
        matchesBaseline = value == baseline.musicUrl,
    ) { copy(musicUrl = value) }

    fun withMediaUrl(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.MEDIA_URL,
        matchesBaseline = value == baseline.mediaUrl,
    ) { copy(mediaUrl = value) }

    fun withFlags(value: Long): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.FLAGS,
        matchesBaseline = value == baseline.parcelFlags,
    ) { copy(flags = value) }

    fun withFlagBit(bit: Long, enabled: Boolean): PcParcelEditDraft {
        val next = if (enabled) flags or bit else flags and bit.inv()
        return withFlags(next)
    }

    fun withLandingType(value: PcParcelLandingType): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.LANDING_TYPE,
        matchesBaseline = value == PcParcelLandingType.fromCode(baseline.landingType),
    ) { copy(landingType = value) }

    fun withLandingLocation(value: Vec3): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.LANDING_LOCATION,
        matchesBaseline = value == baseline.userLocation,
    ) { copy(landingLocation = value) }

    fun withLandingLookAt(value: Vec3): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.LANDING_LOOK_AT,
        matchesBaseline = value == baseline.userLookAt,
    ) { copy(landingLookAt = value) }

    fun withAutoReturnText(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.AUTO_RETURN,
        matchesBaseline = value == baseline.otherCleanTime.toString(),
    ) { copy(autoReturnText = value) }

    fun withPassPriceText(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.PASS_PRICE,
        matchesBaseline = value == baseline.passPrice.coerceAtLeast(0).toString(),
    ) { copy(passPriceText = value) }

    fun withPassHoursText(value: String): PcParcelEditDraft = updateField(
        field = PcParcelDraftField.PASS_HOURS,
        matchesBaseline = value == formatParcelPassHoursInput(baseline.passHours),
    ) { copy(passHoursText = value) }

    /** Reconciles an incoming live simulator `ParcelProperties` snapshot against this draft. */
    fun reconcile(incoming: PcParcelSnapshot): PcParcelEditDraft {
        if (incoming.localId != localId) {
            if (!hasDirtyFields) {
                return fromParcel(incoming)
            }
            val nextPending = if (incoming.localId == dismissedSwitchLocalId) null else incoming
            return copy(pendingParcelSwitch = nextPending)
        }

        if (incoming == baseline && pendingParcelSwitch == null && dismissedSwitchLocalId == null) {
            return this
        }

        val conflicted = dirtyFields.any { field ->
            serverFieldChanged(baseline, incoming, field) && !draftMatchesServer(incoming, field)
        }

        return copy(
            baseline = incoming,
            name = if (PcParcelDraftField.NAME in dirtyFields) name else incoming.name,
            description = if (PcParcelDraftField.DESCRIPTION in dirtyFields) description else incoming.description,
            musicUrl = if (PcParcelDraftField.MUSIC_URL in dirtyFields) musicUrl else incoming.musicUrl,
            mediaUrl = if (PcParcelDraftField.MEDIA_URL in dirtyFields) mediaUrl else incoming.mediaUrl,
            flags = if (PcParcelDraftField.FLAGS in dirtyFields) flags else incoming.parcelFlags,
            landingType = if (PcParcelDraftField.LANDING_TYPE in dirtyFields) landingType else PcParcelLandingType.fromCode(incoming.landingType),
            landingLocation = if (PcParcelDraftField.LANDING_LOCATION in dirtyFields) landingLocation else incoming.userLocation,
            landingLookAt = if (PcParcelDraftField.LANDING_LOOK_AT in dirtyFields) landingLookAt else incoming.userLookAt,
            autoReturnText = if (PcParcelDraftField.AUTO_RETURN in dirtyFields) autoReturnText else incoming.otherCleanTime.toString(),
            passPriceText = if (PcParcelDraftField.PASS_PRICE in dirtyFields) passPriceText else incoming.passPrice.coerceAtLeast(0).toString(),
            passHoursText = if (PcParcelDraftField.PASS_HOURS in dirtyFields) passHoursText else formatParcelPassHoursInput(incoming.passHours),
            serverChangedWhileDirty = serverChangedWhileDirty || conflicted,
            pendingParcelSwitch = null,
            dismissedSwitchLocalId = null,
        )
    }

    fun keepLocalEdits(): PcParcelEditDraft = copy(serverChangedWhileDirty = false)

    fun reloadServerValues(): PcParcelEditDraft = fromParcel(baseline)

    fun discardAndLoadPendingParcel(): PcParcelEditDraft = pendingParcelSwitch?.let(::fromParcel) ?: this

    fun keepEditingAfterParcelSwitch(): PcParcelEditDraft = copy(
        pendingParcelSwitch = null,
        dismissedSwitchLocalId = pendingParcelSwitch?.localId ?: dismissedSwitchLocalId,
    )

    fun clearDirtyForUpdateFlags(
        updateFlags: Long,
        confirmedParcel: PcParcelSnapshot? = null,
    ): PcParcelEditDraft = clearDirtyFields(fieldsForUpdateFlags(updateFlags), confirmedParcel)

    fun clearDirtyForAutoReturn(
        confirmedParcel: PcParcelSnapshot? = null,
    ): PcParcelEditDraft = clearDirtyFields(setOf(PcParcelDraftField.AUTO_RETURN), confirmedParcel)

    /** Compute the `ParcelUpdateFlags` bitmask for all currently dirty metadata/flag/media/landing/pass fields. */
    fun dirtyUpdateFlags(): Long {
        var mask = 0L
        if (PcParcelDraftField.NAME in dirtyFields) mask = mask or PcParcelUpdateFlags.NAME
        if (PcParcelDraftField.DESCRIPTION in dirtyFields) mask = mask or PcParcelUpdateFlags.DESC
        if (PcParcelDraftField.MUSIC_URL in dirtyFields) mask = mask or PcParcelUpdateFlags.MUSIC_URL
        if (PcParcelDraftField.MEDIA_URL in dirtyFields) mask = mask or PcParcelUpdateFlags.MEDIA_URL
        if (PcParcelDraftField.FLAGS in dirtyFields) mask = mask or PcParcelUpdateFlags.PARCEL_FLAGS
        if (PcParcelDraftField.LANDING_TYPE in dirtyFields) mask = mask or PcParcelUpdateFlags.LANDING_TYPE
        if (PcParcelDraftField.LANDING_LOCATION in dirtyFields) mask = mask or PcParcelUpdateFlags.USER_LOCATION
        if (PcParcelDraftField.LANDING_LOOK_AT in dirtyFields) mask = mask or PcParcelUpdateFlags.USER_LOOK_AT
        if (PcParcelDraftField.PASS_PRICE in dirtyFields) mask = mask or PcParcelUpdateFlags.PASS_PRICE
        if (PcParcelDraftField.PASS_HOURS in dirtyFields) mask = mask or PcParcelUpdateFlags.PASS_HOURS
        return mask
    }

    private fun clearDirtyFields(
        fieldsToClear: Set<PcParcelDraftField>,
        confirmedParcel: PcParcelSnapshot?,
    ): PcParcelEditDraft {
        val remainingDirty = dirtyFields - fieldsToClear
        val cleared = copy(
            name = if (PcParcelDraftField.NAME in fieldsToClear) baseline.name else name,
            description = if (PcParcelDraftField.DESCRIPTION in fieldsToClear) baseline.description else description,
            musicUrl = if (PcParcelDraftField.MUSIC_URL in fieldsToClear) baseline.musicUrl else musicUrl,
            mediaUrl = if (PcParcelDraftField.MEDIA_URL in fieldsToClear) baseline.mediaUrl else mediaUrl,
            flags = if (PcParcelDraftField.FLAGS in fieldsToClear) baseline.parcelFlags else flags,
            landingType = if (PcParcelDraftField.LANDING_TYPE in fieldsToClear) PcParcelLandingType.fromCode(baseline.landingType) else landingType,
            landingLocation = if (PcParcelDraftField.LANDING_LOCATION in fieldsToClear) baseline.userLocation else landingLocation,
            landingLookAt = if (PcParcelDraftField.LANDING_LOOK_AT in fieldsToClear) baseline.userLookAt else landingLookAt,
            autoReturnText = if (PcParcelDraftField.AUTO_RETURN in fieldsToClear) baseline.otherCleanTime.toString() else autoReturnText,
            passPriceText = if (PcParcelDraftField.PASS_PRICE in fieldsToClear) baseline.passPrice.coerceAtLeast(0).toString() else passPriceText,
            passHoursText = if (PcParcelDraftField.PASS_HOURS in fieldsToClear) formatParcelPassHoursInput(baseline.passHours) else passHoursText,
            dirtyFields = remainingDirty,
            serverChangedWhileDirty = if (remainingDirty.isEmpty()) false else serverChangedWhileDirty,
            pendingParcelSwitch = if (remainingDirty.isEmpty()) null else pendingParcelSwitch,
            dismissedSwitchLocalId = if (remainingDirty.isEmpty()) null else dismissedSwitchLocalId,
        )
        return if (confirmedParcel != null && confirmedParcel.localId == localId && confirmedParcel != baseline) {
            cleared.reconcile(confirmedParcel)
        } else {
            cleared
        }
    }

    private inline fun updateField(
        field: PcParcelDraftField,
        matchesBaseline: Boolean,
        mutate: PcParcelEditDraft.() -> PcParcelEditDraft,
    ): PcParcelEditDraft {
        val nextDirty = if (matchesBaseline) dirtyFields - field else dirtyFields + field
        val mutated = mutate()
        return if (nextDirty.isEmpty()) {
            mutated.copy(
                dirtyFields = emptySet(),
                serverChangedWhileDirty = false,
                pendingParcelSwitch = null,
                dismissedSwitchLocalId = null,
            )
        } else {
            mutated.copy(dirtyFields = nextDirty)
        }
    }

    private fun draftMatchesServer(server: PcParcelSnapshot, field: PcParcelDraftField): Boolean = when (field) {
        PcParcelDraftField.NAME -> name == server.name
        PcParcelDraftField.DESCRIPTION -> description == server.description
        PcParcelDraftField.MUSIC_URL -> musicUrl == server.musicUrl
        PcParcelDraftField.MEDIA_URL -> mediaUrl == server.mediaUrl
        PcParcelDraftField.FLAGS -> flags == server.parcelFlags
        PcParcelDraftField.LANDING_TYPE -> landingType == PcParcelLandingType.fromCode(server.landingType)
        PcParcelDraftField.LANDING_LOCATION -> landingLocation == server.userLocation
        PcParcelDraftField.LANDING_LOOK_AT -> landingLookAt == server.userLookAt
        PcParcelDraftField.AUTO_RETURN -> autoReturnText == server.otherCleanTime.toString()
        PcParcelDraftField.PASS_PRICE -> passPriceText == server.passPrice.coerceAtLeast(0).toString()
        PcParcelDraftField.PASS_HOURS -> passHoursText == formatParcelPassHoursInput(server.passHours)
    }

    companion object {
        fun fromParcel(parcel: PcParcelSnapshot): PcParcelEditDraft = PcParcelEditDraft(baseline = parcel)

        fun fromBaseParcel(parcel: ParcelInfo): PcParcelEditDraft = fromParcel(PcParcelSnapshot.fromBase(parcel))

        fun fieldsForUpdateFlags(updateFlags: Long): Set<PcParcelDraftField> = buildSet {
            if ((updateFlags and PcParcelUpdateFlags.NAME) != 0L) add(PcParcelDraftField.NAME)
            if ((updateFlags and PcParcelUpdateFlags.DESC) != 0L) add(PcParcelDraftField.DESCRIPTION)
            if ((updateFlags and PcParcelUpdateFlags.MUSIC_URL) != 0L) add(PcParcelDraftField.MUSIC_URL)
            if ((updateFlags and PcParcelUpdateFlags.MEDIA_URL) != 0L) add(PcParcelDraftField.MEDIA_URL)
            if ((updateFlags and PcParcelUpdateFlags.PARCEL_FLAGS) != 0L) add(PcParcelDraftField.FLAGS)
            if ((updateFlags and PcParcelUpdateFlags.LANDING_TYPE) != 0L) add(PcParcelDraftField.LANDING_TYPE)
            if ((updateFlags and PcParcelUpdateFlags.USER_LOCATION) != 0L) add(PcParcelDraftField.LANDING_LOCATION)
            if ((updateFlags and PcParcelUpdateFlags.USER_LOOK_AT) != 0L) add(PcParcelDraftField.LANDING_LOOK_AT)
            if ((updateFlags and PcParcelUpdateFlags.PASS_PRICE) != 0L) add(PcParcelDraftField.PASS_PRICE)
            if ((updateFlags and PcParcelUpdateFlags.PASS_HOURS) != 0L) add(PcParcelDraftField.PASS_HOURS)
        }

        private fun serverFieldChanged(
            previous: PcParcelSnapshot,
            incoming: PcParcelSnapshot,
            field: PcParcelDraftField,
        ): Boolean = when (field) {
            PcParcelDraftField.NAME -> previous.name != incoming.name
            PcParcelDraftField.DESCRIPTION -> previous.description != incoming.description
            PcParcelDraftField.MUSIC_URL -> previous.musicUrl != incoming.musicUrl
            PcParcelDraftField.MEDIA_URL -> previous.mediaUrl != incoming.mediaUrl
            PcParcelDraftField.FLAGS -> previous.parcelFlags != incoming.parcelFlags
            PcParcelDraftField.LANDING_TYPE -> previous.landingType != incoming.landingType
            PcParcelDraftField.LANDING_LOCATION -> previous.userLocation != incoming.userLocation
            PcParcelDraftField.LANDING_LOOK_AT -> previous.userLookAt != incoming.userLookAt
            PcParcelDraftField.AUTO_RETURN -> previous.otherCleanTime != incoming.otherCleanTime
            PcParcelDraftField.PASS_PRICE -> previous.passPrice != incoming.passPrice
            PcParcelDraftField.PASS_HOURS ->
                formatParcelPassHoursInput(previous.passHours) != formatParcelPassHoursInput(incoming.passHours)
        }
    }
}

// ---------------------------------------------------------------------------
// Timed parcel bans (matching ParcelBanDurationDialog.kt)
// ---------------------------------------------------------------------------

const val PARCEL_BAN_MIN_HOURS: Int = 1
const val PARCEL_BAN_MAX_HOURS: Int = 8766
const val PARCEL_BAN_DEFAULT_TEMPORARY_HOURS: Int = 24
private const val SECONDS_PER_HOUR: Long = 3600L

enum class PcParcelBanDurationMode {
    ALWAYS,
    TEMPORARY,
}

data class PcParcelBanPreset(
    val hours: Int,
    val label: String,
)

val PC_PARCEL_BAN_PRESETS: List<PcParcelBanPreset> = listOf(
    PcParcelBanPreset(hours = 1, label = "1h"),
    PcParcelBanPreset(hours = 24, label = "24h"),
    PcParcelBanPreset(hours = 168, label = "7d"),
)

data class PcParcelAccessEntry(
    val agentId: Uuid,
    val time: Int = 0,
    val name: String = "",
)

/** Parse temporary ban hours in [PARCEL_BAN_MIN_HOURS]..[PARCEL_BAN_MAX_HOURS]; null otherwise. */
fun parseParcelBanHours(rawText: String): Int? {
    val parsed = rawText.trim().toIntOrNull() ?: return null
    return parsed.takeIf { it in PARCEL_BAN_MIN_HOURS..PARCEL_BAN_MAX_HOURS }
}

/**
 * Compute `ParcelAccessEntry.time` Unix epoch seconds matching Official Viewer / Firestorm:
 * `0` for permanent bans, or `(nowEpochSeconds + hours * 3600).toInt()` for temporary bans.
 */
fun computeParcelBanExpiryEpochSeconds(
    mode: PcParcelBanDurationMode,
    hours: Int,
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): Int {
    if (mode == PcParcelBanDurationMode.ALWAYS) return 0
    val clampedHours = hours.coerceIn(PARCEL_BAN_MIN_HOURS, PARCEL_BAN_MAX_HOURS)
    return (nowEpochSeconds + clampedHours.toLong() * SECONDS_PER_HOUR)
        .coerceIn(1L, Int.MAX_VALUE.toLong())
        .toInt()
}

/** Replace any existing ban entry for [agentId] with a new entry carrying [expiryEpochSeconds]. */
fun upsertParcelBanEntry(
    existing: List<PcParcelAccessEntry>,
    agentId: Uuid,
    expiryEpochSeconds: Int,
    name: String,
): List<PcParcelAccessEntry> = existing.filterNot { it.agentId == agentId } +
    PcParcelAccessEntry(agentId = agentId, time = expiryEpochSeconds, name = name)

/** Human-readable ban expiry label (Permanent, Expired, or remaining hours/minutes). */
fun formatParcelBanExpiryLabel(
    expiryEpochSeconds: Int,
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): String {
    if (expiryEpochSeconds <= 0) return "Permanent"
    val remainingSec = expiryEpochSeconds.toLong() - nowEpochSeconds
    if (remainingSec <= 0L) return "Expired"
    val hours = remainingSec / 3600L
    val mins = (remainingSec % 3600L) / 60L
    return when {
        hours >= 24L -> "${hours / 24L}d ${hours % 24L}h remaining"
        hours > 0L -> "${hours}h ${mins}m remaining"
        else -> "${mins.coerceAtLeast(1L)}m remaining"
    }
}

// ---------------------------------------------------------------------------
// Permission gating & Terraform controls
// ---------------------------------------------------------------------------

/** Permission gate snapshot for parcel, land commerce, and estate controls. */
data class PcParcelPermissionState(
    val connected: Boolean,
    val hasParcel: Boolean,
    val isParcelOwner: Boolean,
    val isEstateManager: Boolean,
    val canEditMetadata: Boolean,
    val canManageAccess: Boolean,
    val canReturnObjects: Boolean,
    val canSetSale: Boolean,
    val canSubdivideOrJoin: Boolean,
    val canTerraform: Boolean,
    val statusSummary: String,
)

object PcParcelPermissions {
    fun evaluate(
        connectionState: ConnectionState,
        parcel: PcParcelSnapshot?,
        region: RegionInfo?,
        selfId: Uuid?,
        groups: List<GroupInfo>,
    ): PcParcelPermissionState {
        val connected = connectionState == ConnectionState.CONNECTED
        val isEstateMgr = region?.isEstateManager == true ||
            (selfId != null && selfId != Uuid.ZERO && region?.simOwner == selfId)
        if (!connected) {
            return PcParcelPermissionState(
                connected = false,
                hasParcel = parcel != null,
                isParcelOwner = false,
                isEstateManager = false,
                canEditMetadata = false,
                canManageAccess = false,
                canReturnObjects = false,
                canSetSale = false,
                canSubdivideOrJoin = false,
                canTerraform = false,
                statusSummary = "Disconnected — parcel controls are read-only.",
            )
        }
        if (parcel == null || parcel.localId < 0) {
            return PcParcelPermissionState(
                connected = true,
                hasParcel = false,
                isParcelOwner = false,
                isEstateManager = isEstateMgr,
                canEditMetadata = false,
                canManageAccess = false,
                canReturnObjects = false,
                canSetSale = false,
                canSubdivideOrJoin = false,
                canTerraform = false,
                statusSummary = "Waiting for simulator ParcelProperties…",
            )
        }
        val isOwner = selfId != null && selfId != Uuid.ZERO && !parcel.isGroupOwned && parcel.ownerId == selfId
        val groupPowers = if (parcel.isGroupOwned && parcel.groupId != null) {
            groups.firstOrNull { it.id == parcel.groupId }?.powers ?: 0L
        } else {
            0L
        }
        val hasGroupPower = { bit: Long -> (groupPowers and bit) != 0L }
        val canEdit = isOwner || isEstateMgr || hasGroupPower(PcGroupLandPowers.LAND_OPTIONS)
        val canAccess = isOwner || isEstateMgr ||
            hasGroupPower(PcGroupLandPowers.LAND_MANAGE_ALLOWED) ||
            hasGroupPower(PcGroupLandPowers.LAND_MANAGE_BANNED)
        val canReturn = isOwner || isEstateMgr ||
            hasGroupPower(PcGroupLandPowers.LAND_RETURN_GROUP_OWNED) ||
            hasGroupPower(PcGroupLandPowers.LAND_RETURN_NON_GROUP)
        val canSale = isOwner || isEstateMgr || hasGroupPower(PcGroupLandPowers.LAND_SET_SALE_INFO)
        val canDivide = isOwner || isEstateMgr || hasGroupPower(PcGroupLandPowers.LAND_DIVIDE_JOIN)
        val canTerraform = isOwner || isEstateMgr ||
            hasGroupPower(PcGroupLandPowers.LAND_EDIT) ||
            (parcel.parcelFlags and PcParcelFlags.ALLOW_TERRAFORM) != 0L

        val summary = when {
            isOwner -> "Parcel owner — full parcel controls enabled."
            isEstateMgr -> "Estate manager — parcel and estate controls enabled."
            canEdit || canAccess || canReturn -> "Group land officer — permitted controls enabled."
            else -> "Read-only — you do not own this parcel or hold group land powers."
        }
        return PcParcelPermissionState(
            connected = true,
            hasParcel = true,
            isParcelOwner = isOwner,
            isEstateManager = isEstateMgr,
            canEditMetadata = canEdit,
            canManageAccess = canAccess,
            canReturnObjects = canReturn,
            canSetSale = canSale,
            canSubdivideOrJoin = canDivide,
            canTerraform = canTerraform,
            statusSummary = summary,
        )
    }
}

/** Phase 2 terraform brush operation modes (`ModifyLand` action codes). */
enum class PcTerraformTool(val code: Int, val label: String) {
    FLATTEN(0, "Flatten"),
    RAISE(1, "Raise"),
    LOWER(2, "Lower"),
    SMOOTH(3, "Smooth"),
    NOISE(4, "Noise"),
    REVERT(5, "Revert"),
}

/** Validated Phase 2 terraform brush configuration. */
data class PcTerraformBrush(
    val tool: PcTerraformTool = PcTerraformTool.FLATTEN,
    val sizeLevel: Int = 1,
    val strength: Float = 0.5f,
) {
    fun normalized(): PcTerraformBrush = copy(
        sizeLevel = sizeLevel.coerceIn(1, 3),
        strength = strength.coerceIn(0.1f, 1.0f),
    )
}

/** Return-object scope selector for `ParcelReturnObjects`. */
enum class PcParcelReturnType(val label: String) {
    OWNER("Owner Objects"),
    GROUP("Group Objects"),
    OTHER("Other Residents' Objects"),
}

/** Result of dispatching an admin command through [PcWorldAdminGateway]. */
data class PcAdminActionResult(
    val accepted: Boolean,
    val message: String,
)

/**
 * Adapter boundary between desktop Swing admin suites and the underlying session transport.
 *
 * Allows live `ViewerSession` wiring today (with honest reporting when `linkpoint-base`
 * does not yet expose a given mutating RPC) and deterministic offline testing in `SelfTest.kt`.
 */
interface PcWorldAdminGateway {
    fun updateParcelProperties(draft: PcParcelEditDraft, updateFlags: Long): PcAdminActionResult
    fun setAutoReturnMinutes(localId: Int, minutes: Int): PcAdminActionResult
    fun updateAccessList(localId: Int, isBanList: Boolean, entries: List<PcParcelAccessEntry>): PcAdminActionResult
    fun returnParcelObjects(localId: Int, returnType: PcParcelReturnType): PcAdminActionResult
    fun buyParcel(localId: Int, forGroup: Boolean, groupId: Uuid?, price: Int): PcAdminActionResult
    fun setParcelSale(localId: Int, forSale: Boolean, salePrice: Int, authBuyerId: Uuid?): PcAdminActionResult
    fun subdivideParcel(bounds: PcParcelSelectionBounds): PcAdminActionResult
    fun joinParcels(bounds: PcParcelSelectionBounds): PcAdminActionResult
    fun applyTerraform(bounds: PcParcelSelectionBounds, brush: PcTerraformBrush): PcAdminActionResult
    fun updateEstateAccess(kind: PcEstateAccessListKind, targetId: Uuid, add: Boolean): PcAdminActionResult
    fun kickOrTeleportHomeFromEstate(targetId: Uuid, kick: Boolean): PcAdminActionResult
    fun applyEstateRegionSettings(draft: PcEstateRegionDraft): PcAdminActionResult
    fun requestLandStats(reportType: PcLandStatReportType, filter: String): PcAdminActionResult
    fun returnEstateObject(entry: PcLandStatEntry): PcAdminActionResult
    fun disableEstateObject(entry: PcLandStatEntry): PcAdminActionResult
    fun sendEstateMessage(message: String): PcAdminActionResult
    fun restartRegion(cancel: Boolean): PcAdminActionResult
    fun updateAgentExperiences(llsdXmlPayload: String, experienceId: Uuid, action: PcAgentExperienceAction): PcAdminActionResult
}

/**
 * Default session-backed gateway. Uses live `ViewerSession` state for connection checks
 * and reports honestly when the pinned `linkpoint-base` core does not yet expose the
 * corresponding mutating RPC.
 */
class PcSessionWorldAdminGateway(
    private val session: ViewerSession,
) : PcWorldAdminGateway {
    private fun requireConnectedOrFail(actionName: String): PcAdminActionResult? {
        if (session.state.value != ConnectionState.CONNECTED) {
            return PcAdminActionResult(false, "Cannot $actionName while disconnected.")
        }
        return null
    }

    private fun pendingBaseRpc(actionName: String, rpcName: String): PcAdminActionResult =
        requireConnectedOrFail(actionName) ?: PcAdminActionResult(
            accepted = false,
            message = "$actionName validated locally — waiting on linkpoint-base $rpcName RPC.",
        )

    override fun updateParcelProperties(draft: PcParcelEditDraft, updateFlags: Long): PcAdminActionResult =
        pendingBaseRpc("Parcel update (#${draft.localId})", "ParcelPropertiesUpdate")

    override fun setAutoReturnMinutes(localId: Int, minutes: Int): PcAdminActionResult =
        pendingBaseRpc("Auto-return ($minutes min)", "ParcelSetOtherCleanTime")

    override fun updateAccessList(localId: Int, isBanList: Boolean, entries: List<PcParcelAccessEntry>): PcAdminActionResult =
        pendingBaseRpc(
            if (isBanList) "Parcel ban list update (${entries.size} entries)" else "Parcel allow list update (${entries.size} entries)",
            "ParcelAccessListUpdate",
        )

    override fun returnParcelObjects(localId: Int, returnType: PcParcelReturnType): PcAdminActionResult =
        pendingBaseRpc("Return ${returnType.label}", "ParcelReturnObjects")

    override fun buyParcel(localId: Int, forGroup: Boolean, groupId: Uuid?, price: Int): PcAdminActionResult =
        pendingBaseRpc("Buy parcel #$localId for L$$price", "ParcelBuy")

    override fun setParcelSale(localId: Int, forSale: Boolean, salePrice: Int, authBuyerId: Uuid?): PcAdminActionResult =
        pendingBaseRpc(
            if (forSale) "List parcel #$localId for L$$salePrice" else "Cancel sale on parcel #$localId",
            "ParcelPropertiesUpdate (FOR_SALE)",
        )

    override fun subdivideParcel(bounds: PcParcelSelectionBounds): PcAdminActionResult =
        pendingBaseRpc("Subdivide parcel (${bounds.areaSqm} m²)", "ParcelDivide")

    override fun joinParcels(bounds: PcParcelSelectionBounds): PcAdminActionResult =
        pendingBaseRpc("Join parcels (${bounds.areaSqm} m²)", "ParcelJoin")

    override fun applyTerraform(bounds: PcParcelSelectionBounds, brush: PcTerraformBrush): PcAdminActionResult =
        pendingBaseRpc("Terraform (${brush.tool.label}, size ${brush.sizeLevel})", "ModifyLand")

    override fun updateEstateAccess(kind: PcEstateAccessListKind, targetId: Uuid, add: Boolean): PcAdminActionResult =
        pendingBaseRpc(
            "${if (add) "Add to" else "Remove from"} estate ${kind.label}",
            "EstateOwnerMessage (estateaccessdelta)",
        )

    override fun kickOrTeleportHomeFromEstate(targetId: Uuid, kick: Boolean): PcAdminActionResult =
        pendingBaseRpc(
            if (kick) "Kick resident from estate" else "Teleport resident home",
            "EstateOwnerMessage",
        )

    override fun applyEstateRegionSettings(draft: PcEstateRegionDraft): PcAdminActionResult =
        pendingBaseRpc("Apply region/debug settings", "EstateOwnerMessage (setregioninfo)")

    override fun requestLandStats(reportType: PcLandStatReportType, filter: String): PcAdminActionResult =
        pendingBaseRpc("Fetch ${reportType.label}", "LandStatRequest")

    override fun returnEstateObject(entry: PcLandStatEntry): PcAdminActionResult =
        pendingBaseRpc("Return object '${entry.taskName}'", "EstateOwnerMessage (returnestateobjects)")

    override fun disableEstateObject(entry: PcLandStatEntry): PcAdminActionResult =
        pendingBaseRpc("Disable scripts in '${entry.taskName}'", "EstateOwnerMessage (disableobject)")

    override fun sendEstateMessage(message: String): PcAdminActionResult =
        pendingBaseRpc("Broadcast estate message", "EstateOwnerMessage (simmessage)")

    override fun restartRegion(cancel: Boolean): PcAdminActionResult =
        pendingBaseRpc(if (cancel) "Cancel region restart" else "Schedule region restart", "EstateOwnerMessage (restart)")

    override fun updateAgentExperiences(
        llsdXmlPayload: String,
        experienceId: Uuid,
        action: PcAgentExperienceAction,
    ): PcAdminActionResult {
        requireConnectedOrFail("update Experience preferences")?.let { return it }
        val hasCap = session.capabilities.value.containsKey("UpdateAgentExperiences")
        return if (!hasCap) {
            PcAdminActionResult(
                accepted = false,
                message = "Experience ${action.label.lowercase()} saved locally — region did not grant UpdateAgentExperiences cap.",
            )
        } else {
            PcAdminActionResult(
                accepted = false,
                message = "Experience ${action.label.lowercase()} encoded (${llsdXmlPayload.length} bytes) — waiting on linkpoint-base UpdateAgentExperiences RPC.",
            )
        }
    }
}
