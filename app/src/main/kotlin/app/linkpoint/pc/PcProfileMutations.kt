package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.profile.ClassifiedDetail
import app.linkpoint.core.profile.ClassifiedSummary
import app.linkpoint.core.profile.ProfileFlags
import app.linkpoint.core.profile.ProfilePick
import app.linkpoint.core.profile.ProfilePickDetail
import app.linkpoint.core.profile.Vec3d

/**
 * Second Life UDP protocol helpers, validation rules, and [ViewerSession]
 * mutation verbs for inline profile, Picks, Classifieds, and Notes editing.
 *
 * Mirrors Linkpoint Android's `ViewerSession` profile mutation verbs
 * (`updateOwnProfile`, `savePick`, `deletePick`, `saveClassified`,
 * `deleteClassified`, `updateAvatarNotes`) over `linkpoint-base`'s public
 * [ViewerSession.currentCircuit] and [WireWriter] APIs.
 */
object PcProfileWire {
    /** Low-frequency message IDs from Second Life's `message_template.msg`. */
    const val MSG_CLASSIFIED_INFO_UPDATE: Int = 0xFFFF0000.toInt() or 45
    const val MSG_CLASSIFIED_DELETE: Int = 0xFFFF0000.toInt() or 46
    const val MSG_AVATAR_PROPERTIES_UPDATE: Int = 0xFFFF0000.toInt() or 174
    const val MSG_PICK_INFO_UPDATE: Int = 0xFFFF0000.toInt() or 185
    const val MSG_PICK_DELETE: Int = 0xFFFF0000.toInt() or 186

    /** Bakes-on-Mesh sentinel texture UUIDs that should be masked as blank/zero in portrait fields. */
    val BOM_SENTINEL_UUIDS: Set<Uuid> = setOf(
        Uuid.fromString("5a9f4a74-30f2-821c-b88d-70499d3e7183"), // IMG_USE_BAKED_HEAD
        Uuid.fromString("ae2de45c-d252-50b8-5c6e-19f39ce79317"), // IMG_USE_BAKED_UPPER
        Uuid.fromString("24daea5f-0539-cfcf-047f-fbc40b2786ba"), // IMG_USE_BAKED_LOWER
        Uuid.fromString("52cc6bb6-2ee5-e632-d3ad-50197b1dcb8a"), // IMG_USE_BAKED_EYES
        Uuid.fromString("43529ce8-7faa-ad92-165a-bc4078371687"), // IMG_USE_BAKED_SKIRT
        Uuid.fromString("09aac1fb-6bce-0bee-7d44-caac6dbb6c63"), // IMG_USE_BAKED_HAIR
        Uuid.fromString("ff62763f-d60a-9855-890b-0c96f8f8cd98"), // IMG_USE_BAKED_LEFTARM
        Uuid.fromString("8e915e25-31d1-cc95-ae08-d58a47489095"), // IMG_USE_BAKED_LEFTLEG
        Uuid.fromString("9742065b-19b5-297c-858a-29711d539043"), // IMG_USE_BAKED_AUX1
        Uuid.fromString("03642e83-2bd1-4eb9-34b4-4c47ed586d2d"), // IMG_USE_BAKED_AUX2
        Uuid.fromString("edd51b77-fc10-ce7a-4b3d-011dfc349e4f"), // IMG_USE_BAKED_AUX3
    )

    /** Mask null, zero, or Bakes-on-Mesh sentinel UUIDs to null for portrait inputs. */
    fun maskPortraitUuid(uuid: Uuid?): Uuid? =
        if (uuid == null || uuid == Uuid.ZERO || uuid in BOM_SENTINEL_UUIDS) null else uuid

    /** Truncate [text] so its UTF-8 byte encoding fits within [maxBytes] without splitting characters. */
    fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return text
        val sb = StringBuilder(text.length)
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val charCount = Character.charCount(cp)
            val cpBytes = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (used + cpBytes > maxBytes) break
            sb.appendCodePoint(cp)
            used += cpBytes
            i += charCount
        }
        return sb.toString()
    }

    /** Build an `AvatarPropertiesUpdate` (Low 174) packet. */
    fun buildAvatarPropertiesUpdate(
        agentId: Uuid,
        sessionId: Uuid,
        imageId: Uuid,
        flImageId: Uuid,
        aboutText: String,
        flAboutText: String,
        allowPublish: Boolean,
        maturePublish: Boolean,
        profileUrl: String,
    ): Outgoing {
        val safeImage = maskPortraitUuid(imageId) ?: Uuid.ZERO
        val safeFlImage = maskPortraitUuid(flImageId) ?: Uuid.ZERO
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(safeImage)
            .uuid(safeFlImage)
            .str2(truncateUtf8(aboutText, 511))
            .str1(truncateUtf8(flAboutText, 254))
            .bool(allowPublish)
            .bool(maturePublish)
            .str1(truncateUtf8(profileUrl.trim(), 254))
        return Outgoing(MSG_AVATAR_PROPERTIES_UPDATE, w.toByteArray(), true)
    }

    /** Build a `PickInfoUpdate` (Low 185) packet. */
    fun buildPickInfoUpdate(
        agentId: Uuid,
        sessionId: Uuid,
        pickId: Uuid,
        topPick: Boolean,
        parcelId: Uuid,
        name: String,
        desc: String,
        snapshotId: Uuid,
        posGlobal: Vec3d,
        sortOrder: Int,
        enabled: Boolean,
    ): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(pickId)
            .uuid(agentId)
            .bool(topPick)
            .uuid(parcelId)
            .str1(truncateUtf8(name.trim(), 63))
            .str2(truncateUtf8(desc, 1023))
            .uuid(maskPortraitUuid(snapshotId) ?: Uuid.ZERO)
            .vec3d(posGlobal.x, posGlobal.y, posGlobal.z)
            .s32(sortOrder)
            .bool(enabled)
        return Outgoing(MSG_PICK_INFO_UPDATE, w.toByteArray(), true)
    }

    /** Build a `PickDelete` (Low 186) packet. */
    fun buildPickDelete(agentId: Uuid, sessionId: Uuid, pickId: Uuid): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(agentId)
            .uuid(pickId)
        return Outgoing(MSG_PICK_DELETE, w.toByteArray(), true)
    }

    /** Build a `ClassifiedInfoUpdate` (Low 45) packet. */
    fun buildClassifiedInfoUpdate(
        agentId: Uuid,
        sessionId: Uuid,
        classifiedId: Uuid,
        category: Long,
        name: String,
        desc: String,
        parcelId: Uuid,
        parentEstate: Long,
        snapshotId: Uuid,
        posGlobal: Vec3d,
        classifiedFlags: Int,
        priceForListing: Int,
    ): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(classifiedId)
            .u32(category and 0xFFFFFFFFL)
            .str1(truncateUtf8(name.trim(), 63))
            .str2(truncateUtf8(desc, 1023))
            .uuid(parcelId)
            .u32(parentEstate and 0xFFFFFFFFL)
            .uuid(maskPortraitUuid(snapshotId) ?: Uuid.ZERO)
            .vec3d(posGlobal.x, posGlobal.y, posGlobal.z)
            .u8(classifiedFlags and 0xFF)
            .s32(priceForListing.coerceAtLeast(0))
        return Outgoing(MSG_CLASSIFIED_INFO_UPDATE, w.toByteArray(), true)
    }

    /** Build a `ClassifiedDelete` (Low 46) packet. */
    fun buildClassifiedDelete(agentId: Uuid, sessionId: Uuid, classifiedId: Uuid): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(classifiedId)
        return Outgoing(MSG_CLASSIFIED_DELETE, w.toByteArray(), true)
    }
}

/** Standard Second Life classified category options. */
enum class PcClassifiedCategory(val code: Long, val label: String) {
    ANY(0L, "Any"),
    SHOPPING(1L, "Shopping"),
    LAND_RENTAL(2L, "Land Rental"),
    PROPERTY_RENTAL(3L, "Property Rental"),
    SPECIAL_ATTRACTION(4L, "Special Attraction"),
    NEW_PRODUCTS(5L, "New Products"),
    EMPLOYMENT(6L, "Employment"),
    WANTED(7L, "Wanted"),
    SERVICE(8L, "Service"),
    PERSONAL(9L, "Personal"),
    ;

    override fun toString(): String = PcStrings.desktop(label)

    companion object {
        fun fromCode(code: Long): PcClassifiedCategory =
            entries.firstOrNull { it.code == code } ?: ANY
    }
}

/** Bitmask constants for `ClassifiedInfoUpdate.ClassifiedFlags`. */
object PcClassifiedFlags {
    const val MATURE: Int = 0x02
    const val ENABLED: Int = 0x04
    const val AUTO_RENEW: Int = 0x20
}

/** Validation helpers for profile, pick, and classified edit forms. */
object PcProfileFormValidator {
    /**
     * Parse an optional texture/portrait UUID input.
     * Blank input resolves to [Uuid.ZERO] (clears the image); malformed text returns null.
     */
    fun parseOptionalUuid(raw: String): Uuid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Uuid.ZERO
        val parsed = runCatching { Uuid.fromString(trimmed) }.getOrNull() ?: return null
        return PcProfileWire.maskPortraitUuid(parsed) ?: Uuid.ZERO
    }

    /**
     * Validate a classified listing fee (in L$).
     * Blank input resolves to 0; negative, non-numeric, or overflow inputs return null.
     */
    fun parseListingFee(raw: String, maxFee: Int = 1_000_000): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0
        val parsed = trimmed.toIntOrNull() ?: return null
        if (parsed < 0 || parsed > maxFee) return null
        return parsed
    }

    /** Compute the current avatar global position (`Vec3d`) from the session's region info. */
    fun currentGlobalPosition(session: ViewerSession): Vec3d {
        val region = session.region.value ?: return Vec3d(0.0, 0.0, 0.0)
        val regionGlobalX = region.gridX.toDouble() * 256.0
        val regionGlobalY = region.gridY.toDouble() * 256.0
        val pos = region.position
        val lx = pos?.getOrNull(0)?.toDouble() ?: 128.0
        val ly = pos?.getOrNull(1)?.toDouble() ?: 128.0
        val lz = pos?.getOrNull(2)?.toDouble() ?: 25.0
        return Vec3d(regionGlobalX + lx, regionGlobalY + ly, lz)
    }
}

/** Update our own profile via `AvatarPropertiesUpdate` and update [ViewerSession.profileStore]. */
fun ViewerSession.updateOwnProfile(
    sessionId: Uuid,
    aboutText: String,
    flAboutText: String,
    profileUrl: String,
    imageId: Uuid,
    flImageId: Uuid,
    allowPublish: Boolean,
    maturePublish: Boolean,
): AvatarProfile {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val agentId = selfId ?: error("No agent UUID available.")
    val circuit = currentCircuit ?: error("No active simulator circuit.")
    circuit.send(
        PcProfileWire.buildAvatarPropertiesUpdate(
            agentId = agentId,
            sessionId = sessionId,
            imageId = imageId,
            flImageId = flImageId,
            aboutText = aboutText,
            flAboutText = flAboutText,
            allowPublish = allowPublish,
            maturePublish = maturePublish,
            profileUrl = profileUrl,
        ),
    )
    val existing = profileStore.profileOf(agentId)?.properties
    var flags = existing?.flags ?: 0L
    flags = if (allowPublish) flags or ProfileFlags.ALLOW_PUBLISH else flags and ProfileFlags.ALLOW_PUBLISH.inv()
    flags = if (maturePublish) flags or ProfileFlags.MATURE_PUBLISH else flags and ProfileFlags.MATURE_PUBLISH.inv()
    val updated = AvatarProfile(
        id = agentId,
        about = PcProfileWire.truncateUtf8(aboutText, 511),
        bornOn = existing?.bornOn ?: "",
        partnerId = existing?.partnerId,
        profileUrl = PcProfileWire.truncateUtf8(profileUrl.trim(), 254),
        flags = flags,
        imageId = PcProfileWire.maskPortraitUuid(imageId) ?: Uuid.ZERO,
        flImageId = PcProfileWire.maskPortraitUuid(flImageId) ?: Uuid.ZERO,
        flAbout = PcProfileWire.truncateUtf8(flAboutText, 254),
        captionIndex = existing?.captionIndex,
        captionText = existing?.captionText,
    )
    profileStore.putProperties(updated)
    return updated
}

/** Create or update one of our own profile picks via `PickInfoUpdate`. */
fun ViewerSession.savePick(
    sessionId: Uuid,
    pickId: Uuid = Uuid.random(),
    name: String,
    desc: String,
    snapshotId: Uuid = Uuid.ZERO,
    parcelId: Uuid = Uuid.ZERO,
    posGlobal: Vec3d = PcProfileFormValidator.currentGlobalPosition(this),
    topPick: Boolean = false,
    sortOrder: Int = 0,
    enabled: Boolean = true,
): ProfilePickDetail {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val agentId = selfId ?: error("No agent UUID available.")
    val circuit = currentCircuit ?: error("No active simulator circuit.")
    val trimmedName = PcProfileWire.truncateUtf8(name.trim(), 63)
    val trimmedDesc = PcProfileWire.truncateUtf8(desc, 1023)
    val safeSnap = PcProfileWire.maskPortraitUuid(snapshotId) ?: Uuid.ZERO
    circuit.send(
        PcProfileWire.buildPickInfoUpdate(
            agentId = agentId,
            sessionId = sessionId,
            pickId = pickId,
            topPick = topPick,
            parcelId = parcelId,
            name = trimmedName,
            desc = trimmedDesc,
            snapshotId = safeSnap,
            posGlobal = posGlobal,
            sortOrder = sortOrder,
            enabled = enabled,
        ),
    )
    val existingPicks = profileStore.profileOf(agentId)?.picks.orEmpty()
    val updatedPicks = existingPicks.filterNot { it.id == pickId } + ProfilePick(pickId, trimmedName)
    profileStore.putPicks(agentId, updatedPicks)
    val simName = region.value?.name ?: ""
    return ProfilePickDetail(
        pickId = pickId,
        creatorId = agentId,
        topPick = topPick,
        parcelId = parcelId,
        name = trimmedName,
        desc = trimmedDesc,
        snapshotId = safeSnap,
        userName = nameOf(agentId) ?: "",
        originalName = trimmedName,
        simName = simName,
        posGlobal = posGlobal,
        sortOrder = sortOrder,
        enabled = enabled,
    )
}

/** Delete one of our own profile picks via `PickDelete`. */
fun ViewerSession.deletePick(sessionId: Uuid, pickId: Uuid) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val agentId = selfId ?: error("No agent UUID available.")
    val circuit = currentCircuit ?: error("No active simulator circuit.")
    circuit.send(PcProfileWire.buildPickDelete(agentId, sessionId, pickId))
    val existingPicks = profileStore.profileOf(agentId)?.picks.orEmpty()
    profileStore.putPicks(agentId, existingPicks.filterNot { it.id == pickId })
}

/** Create or update one of our own profile classifieds via `ClassifiedInfoUpdate`. */
fun ViewerSession.saveClassified(
    sessionId: Uuid,
    classifiedId: Uuid = Uuid.random(),
    name: String,
    desc: String,
    category: Long = PcClassifiedCategory.ANY.code,
    snapshotId: Uuid = Uuid.ZERO,
    parcelId: Uuid = Uuid.ZERO,
    parentEstate: Long = 0L,
    posGlobal: Vec3d = PcProfileFormValidator.currentGlobalPosition(this),
    classifiedFlags: Int = PcClassifiedFlags.ENABLED,
    priceForListing: Int = 0,
): ClassifiedDetail {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val agentId = selfId ?: error("No agent UUID available.")
    val circuit = currentCircuit ?: error("No active simulator circuit.")
    val trimmedName = PcProfileWire.truncateUtf8(name.trim(), 63)
    val trimmedDesc = PcProfileWire.truncateUtf8(desc, 1023)
    val safeSnap = PcProfileWire.maskPortraitUuid(snapshotId) ?: Uuid.ZERO
    val safePrice = priceForListing.coerceAtLeast(0)
    circuit.send(
        PcProfileWire.buildClassifiedInfoUpdate(
            agentId = agentId,
            sessionId = sessionId,
            classifiedId = classifiedId,
            category = category,
            name = trimmedName,
            desc = trimmedDesc,
            parcelId = parcelId,
            parentEstate = parentEstate,
            snapshotId = safeSnap,
            posGlobal = posGlobal,
            classifiedFlags = classifiedFlags,
            priceForListing = safePrice,
        ),
    )
    val existing = profileStore.profileOf(agentId)?.classifieds.orEmpty()
    profileStore.putClassifieds(agentId, existing.filterNot { it.id == classifiedId } + ClassifiedSummary(classifiedId, trimmedName))
    val nowSec = System.currentTimeMillis() / 1000L
    return ClassifiedDetail(
        classifiedId = classifiedId,
        creatorId = agentId,
        creationDate = nowSec,
        expirationDate = nowSec + 7L * 24L * 3600L,
        category = category,
        name = trimmedName,
        desc = trimmedDesc,
        parcelId = parcelId,
        parentEstate = parentEstate,
        snapshotId = safeSnap,
        simName = region.value?.name ?: "",
        posGlobal = posGlobal,
        parcelName = parcel.value?.name ?: "",
        classifiedFlags = classifiedFlags,
        priceForListing = safePrice,
    )
}

/** Delete one of our own profile classifieds via `ClassifiedDelete`. */
fun ViewerSession.deleteClassified(sessionId: Uuid, classifiedId: Uuid) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val agentId = selfId ?: error("No agent UUID available.")
    val circuit = currentCircuit ?: error("No active simulator circuit.")
    circuit.send(PcProfileWire.buildClassifiedDelete(agentId, sessionId, classifiedId))
    val existing = profileStore.profileOf(agentId)?.classifieds.orEmpty()
    profileStore.putClassifieds(agentId, existing.filterNot { it.id == classifiedId })
}

/** Store private per-resident notes via `ViewerSession.updateNotes` (`AvatarNotesUpdate`). */
fun ViewerSession.updateAvatarNotes(avatarId: Uuid, notes: String) {
    updateNotes(avatarId, notes)
}
