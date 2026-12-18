package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.mute.MuteType

/**
 * Interactive pending offer cards (mirror cycle 82 — Android PR #5 "group
 * chat sessions, group notices, and interactive pending offer cards",
 * merge 0637ec86, `OffersBanner` in InfoScreens.kt).
 *
 * Pure helpers over the base's `PendingOffer` sealed class. The trunk's
 * models are named differently — `InventoryOffer` / `GroupInvitation` /
 * `GroupChatEntry` — while the base has `Inventory` / `GroupInvite` with
 * the same wire meaning; these helpers speak the base's names and pin the
 * trunk's render rules (fee badge, accept labels, asset-type labels,
 * "1 of N", Block) onto them. Kept free of Swing so SelfTest can cover
 * the card rules offline; no live grid is needed for any of this.
 *
 * Base divergences, recorded not papered over:
 * - D1: the base's `GroupInvite` has no `groupName` (base follow-up B1:
 *   UUIDGroupNameRequest Low 237/238) — the name resolves from the
 *   membership list, else from the invite text's standard template
 *   (the trunk's two regexes, verbatim), else "—".
 * - D2: the base's `declineOffer` for an inventory offer does NOT move
 *   the refused item to Trash (base follow-up B3) — the trunk does, and
 *   its "Declining moves refused items safely to Trash" line is NOT
 *   reproduced here; the bridge says only that declining refuses it.
 * - D3: the trunk's `muteEntity` verb does not exist in the base — Block
 *   is decline + `addMute` (RESIDENT for an agent's offer, OBJECT for a
 *   scripted object's task offer), the same verb the Mute tab uses.
 * - D4: a lure decline in the base sends IM dialog 24 (DENY_TELEPORT);
 *   the trunk sends nothing (local-only removal). The bridge follows the
 *   base — the card's Decline button always goes through the base's
 *   `declineOffer`, whichever wire form that is. (Adjudication owed.)
 * - D5: the trunk's dialog-41 (TYPING_START) bug — typing-start mapped
 *   to creating a `PendingOffer.Friend` — is NOT reproduced: the bridge
 *   has no typing-event input surface (see GroupChatSessions.kt D4).
 */

/** The trunk's asset-type label table, verbatim (Models.kt `assetTypeLabelFor`). */
fun assetTypeLabelFor(assetType: Int): String = when (assetType) {
    0 -> "Texture"
    1 -> "Sound"
    2 -> "Calling Card"
    3 -> "Landmark"
    5 -> "Clothing"
    6 -> "Object"
    7 -> "Notecard"
    8 -> "Folder"
    10 -> "Script"
    13 -> "Body Part"
    20 -> "Animation"
    21 -> "Gesture"
    49 -> "Mesh"
    56 -> "Settings"
    57 -> "Material"
    else -> "Item"
}

/** The card's badge title, for every base offer kind (the trunk's `badgeTitle`). */
fun offerCardTitle(offer: PendingOffer): String = when (offer) {
    is PendingOffer.Lure -> "Teleport Offer"
    is PendingOffer.Friend -> "Friendship Offer"
    is PendingOffer.Inventory -> if (offer.fromTask) "Object Inventory Offer" else "Inventory Offer"
    is PendingOffer.GroupInvite -> "Group Invitation"
    is PendingOffer.ScriptDialog -> "Script dialog"
    is PendingOffer.ScriptPermissions -> "Permission request"
    is PendingOffer.LoadUrl -> "Web page offer"
}

/** The Accept button's label: a paid invite discloses its fee up front. */
fun offerAcceptLabel(offer: PendingOffer): String = when (offer) {
    is PendingOffer.GroupInvite ->
        if (offer.fee > 0) "Pay L$${offer.fee} & Join" else "Join Group"
    else -> "Accept"
}

/** The enrollment-fee badge line for a group invitation. */
fun offerFeeBadgeText(fee: Int): String =
    if (fee > 0) "Enrollment fee: L$$fee (charged upon joining)"
    else "Enrollment fee: L$0 (Free to join)"

private val INVITE_COLON_GROUP =
    Regex("""invited you to join (?:(?:a|the)\s+)?group:\s*\r?\n\s*([^\r\n]+)""", RegexOption.IGNORE_CASE)
private val INVITE_QUOTED_GROUP =
    Regex("""invited you to join (?:(?:a|the)\s+group\s+)?["'“]([^"'”\r\n]+)["'”]""", RegexOption.IGNORE_CASE)

/**
 * Extract an explicit group name when formatted by the standard SL/OpenSim
 * group invite templates, or null if absent (trunk `extractGroupNameFromInvitationText`, verbatim).
 */
fun extractGroupNameFromInvitationText(text: String): String? {
    INVITE_COLON_GROUP.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    INVITE_QUOTED_GROUP.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return null
}

/** The group name for an invitation: membership list, else the invite text, else "—" (D1). */
fun offerGroupName(invite: PendingOffer.GroupInvite, groups: List<GroupInfo>): String =
    groups.firstOrNull { it.id == invite.fromId }?.name?.takeIf { it.isNotBlank() }
        ?: extractGroupNameFromInvitationText(invite.text)
        ?: "—"

/**
 * The sender Block can mute, or null when there is no sender to mute:
 * group invitations are never blockable (the sender is the group itself),
 * and the zero UUID / our own id are never blockable. (D3.)
 */
fun offerBlockableSenderId(offer: PendingOffer, selfId: Uuid?): Uuid? = when (offer) {
    is PendingOffer.GroupInvite -> null
    else -> offer.fromId.takeIf { it != Uuid.ZERO && it != selfId }
}

/** The mute kind Block files the sender under: objects mute as objects, agents as residents. */
fun offerBlockMuteType(offer: PendingOffer): MuteType =
    if (offer is PendingOffer.Inventory && offer.fromTask) MuteType.OBJECT else MuteType.RESIDENT

/** The "1 of N" counter, shown only when more than one offer is waiting. */
fun offerCounterText(selectedIndex: Int, total: Int): String =
    if (total > 1) "${selectedIndex + 1} of $total" else ""

/** The inventory card's body: item text, type line, and the honest accept/decline lines (D2). */
fun offerInventoryBody(offer: PendingOffer.Inventory): String {
    val label = assetTypeLabelFor(offer.assetType)
    val item = offer.text.ifBlank { label }
    val acceptLine = if (offer.fromTask) {
        "Accepting saves this ${label.lowercase()} to your inventory."
    } else {
        "Accepting files the offered item into your inventory; declining refuses it."
    }
    return "$item\n\nType: $label\n\n$acceptLine"
}

/** The full detail text for the selected offer — the Offers tab's detail pane. */
fun offerDetailText(offer: PendingOffer, groups: List<GroupInfo>): String = when (offer) {
    is PendingOffer.Friend ->
        "Friend request from ${offer.fromName}\n\n${offer.text}\n\nAccepting adds them to your friends and sends a calling card, as the core does it."
    is PendingOffer.Lure ->
        "Teleport offer from ${offer.fromName}\n\n${offer.text}\n\nAccepting starts the teleport to where they are."
    is PendingOffer.Inventory ->
        "Inventory offer from ${offer.fromName}${if (offer.fromTask) " (scripted object)" else ""}\n\n${offerInventoryBody(offer)}"
    is PendingOffer.GroupInvite -> {
        val name = offerGroupName(offer, groups)
        val feeLine = offerFeeBadgeText(offer.fee)
        val inviteLine = if (offer.text.isNotBlank()) "\n\n${offer.text}" else ""
        "Invitation to join $name, from ${offer.fromName}\n\n$feeLine$inviteLine\n\nAccepting joins the group; declining refuses the invitation."
    }
    is PendingOffer.ScriptDialog ->
        if (ScriptDialogs.isTextBox(offer.buttons))
            "Text-box dialog from the object ${offer.fromName}\n\n${offer.text}\n\nType your reply and Accept to send it (max ${ScriptDialogs.MAX_REPLY_BYTES} UTF-8 bytes; empty text is not an answer). Decline dismisses the dialog without answering."
        else
            "Dialog from the object ${offer.fromName}\n\n${offer.text}\n\nButtons: ${offer.buttons.joinToString(", ")}\n\nAccept asks you to pick a button and answers with it; Decline dismisses the dialog without answering."
    is PendingOffer.ScriptPermissions -> {
        val permLabels = PcNotificationPolicy.permissionLabels(offer.questions).joinToString(", ")
        val cautionBanner = if (PcNotificationPolicy.requiresCaution(offer.questions)) {
            "⚠ ${PcNotificationPolicy.permissionTitle(offer.questions)}\n${PcNotificationPolicy.permissionBody(offer.questions)}\n\n"
        } else {
            ""
        }
        "${cautionBanner}The object ${offer.fromName} asks for script permissions ($permLabels; bits 0x${offer.questions.toString(16)}).\n\n${offer.text}\n\nAccepting grants them; declining answers with no permissions granted."
    }
    is PendingOffer.LoadUrl ->
        "Offer to open a web page, from ${offer.fromName}\n\n${offer.text}\n\n${offer.url}\n\nAccepting opens the page in your browser after host confirmation; declining just dismisses the offer."
}

/** Reference ID used to resolve a notification when [offer] is accepted, declined, or dismissed. */
fun offerNotificationReferenceId(offer: PendingOffer): String = when (offer) {
    is PendingOffer.ScriptPermissions ->
        PcNotificationPolicy.scriptPermissionRefId(offer.taskId.toString(), offer.itemId.toString(), offer.questions)
    is PendingOffer.ScriptDialog ->
        PcNotificationPolicy.scriptDialogRefId(offer.objectId.toString(), offer.chatChannel, 0L)
    else -> offer.id.toString()
}

/** Whether [offer] is session-bound and must expire on logout / restore from a previous session. */
fun offerIsSessionBound(offer: PendingOffer): Boolean = when (offer) {
    is PendingOffer.ScriptPermissions,
    is PendingOffer.ScriptDialog,
    is PendingOffer.Lure -> true
    is PendingOffer.Friend,
    is PendingOffer.Inventory,
    is PendingOffer.GroupInvite,
    is PendingOffer.LoadUrl -> false
}

/** Whether [offer] carries script debit / elevated permission bits (`0x0002` or `0x80000`). */
fun offerRequiresCaution(offer: PendingOffer): Boolean =
    offer is PendingOffer.ScriptPermissions && PcNotificationPolicy.requiresCaution(offer.questions)

/** Project a live core [PendingOffer] into a persistent [PcNotificationRecord]. */
fun offerToNotificationRecord(
    offer: PendingOffer,
    groups: List<GroupInfo>,
    timestampMs: Long = System.currentTimeMillis(),
): PcNotificationRecord {
    val refId = offerNotificationReferenceId(offer)
    return when (offer) {
        is PendingOffer.ScriptPermissions -> {
            val caution = PcNotificationPolicy.requiresCaution(offer.questions)
            PcNotificationRecord(
                id = "notif_perm:${offer.id}",
                category = PcNotificationCategory.ACTIONABLE,
                kind = PcNotificationKind.SCRIPT_PERMISSION,
                title = PcNotificationPolicy.permissionTitle(offer.questions),
                subtitle = offer.fromName.ifBlank { "Scripted Object" },
                body = PcNotificationPolicy.permissionBody(offer.questions) +
                    if (offer.text.isNotBlank()) "\n\n${offer.text}" else "",
                timestampMs = timestampMs,
                status = PcNotificationStatus.UNREAD,
                requiresCaution = caution,
                modal = caution,
                senderId = offer.fromId.toString(),
                senderName = offer.fromName.ifBlank { null },
                senderIsObject = true,
                referenceId = refId,
                sessionBound = true,
            )
        }
        is PendingOffer.ScriptDialog -> PcNotificationRecord(
            id = "notif_dlg:${offer.id}",
            category = PcNotificationCategory.ACTIONABLE,
            kind = PcNotificationKind.SCRIPT_DIALOG,
            title = "Script Dialog",
            subtitle = offer.fromName.ifBlank { "Scripted Object" },
            body = offer.text,
            timestampMs = timestampMs,
            status = PcNotificationStatus.UNREAD,
            senderId = offer.objectId.toString(),
            senderName = offer.fromName.ifBlank { null },
            senderIsObject = true,
            referenceId = refId,
            sessionBound = true,
        )
        is PendingOffer.LoadUrl -> {
            val validated = PcNotificationPolicy.validateLoadUrl(offer.url)
            val host = (validated as? PcLoadUrlValidation.Valid)?.host
            val safeUrl = (validated as? PcLoadUrlValidation.Valid)?.url ?: offer.url.trim()
            PcNotificationRecord(
                id = "notif_offer:${offer.id}",
                category = PcNotificationCategory.LINKS,
                kind = PcNotificationKind.WEB_LINK,
                title = if (host != null) "Web Link ($host)" else "Blocked Web Link",
                subtitle = offer.fromName.ifBlank { "Scripted Object" },
                body = offer.text.ifBlank { safeUrl },
                timestampMs = timestampMs,
                status = PcNotificationStatus.UNREAD,
                url = safeUrl,
                host = host,
                senderId = offer.fromId.toString(),
                senderName = offer.fromName.ifBlank { null },
                senderIsObject = true,
                referenceId = refId,
                sessionBound = false,
            )
        }
        else -> PcNotificationRecord(
            id = "notif_offer:${offer.id}",
            category = PcNotificationCategory.ACTIONABLE,
            kind = PcNotificationKind.OFFER,
            title = offerCardTitle(offer),
            subtitle = offer.fromName,
            body = offerDetailText(offer, groups),
            timestampMs = timestampMs,
            status = PcNotificationStatus.UNREAD,
            senderId = offer.fromId.toString(),
            senderName = offer.fromName.ifBlank { null },
            senderIsObject = offer is PendingOffer.Inventory && offer.fromTask,
            referenceId = refId,
            sessionBound = offerIsSessionBound(offer),
        )
    }
}

// ---------------------------------------------------------------------------
// ExperiencePermissionRequest offer cards
// ---------------------------------------------------------------------------

/** Card badge title for a live Second Life Experience permission prompt. */
fun experienceOfferCardTitle(prompt: PcExperiencePermissionPrompt): String =
    "Experience Permission — ${prompt.displayTitle}"

/** Action button labels for a live Experience permission prompt (Allow / Block / Ignore). */
fun experienceOfferActionLabels(): List<String> =
    listOf(
        PcExperienceDecision.ALLOW.label,
        PcExperienceDecision.BLOCK.label,
        PcExperienceDecision.IGNORE.label,
    )

/** Counter text for queued Experience permission prompts. */
fun experienceOfferCounterText(selectedIndex: Int, total: Int): String =
    if (total > 1) "${selectedIndex + 1} of $total" else ""

/** Full detail text for an Experience permission card showing name, owner, description, and prompt message. */
fun experienceOfferDetailText(prompt: PcExperiencePermissionPrompt): String {
    val lines = mutableListOf<String>()
    lines += "Experience: ${prompt.displayTitle}"
    if (prompt.ownerName.isNotBlank()) {
        lines += "Owner: ${prompt.ownerName}"
    }
    if (prompt.objectName.isNotBlank()) {
        lines += "Object: ${prompt.objectName}"
    }
    if (prompt.description.isNotBlank()) {
        lines += ""
        lines += prompt.description
    }
    if (prompt.permissionMessage.isNotBlank()) {
        lines += ""
        lines += prompt.permissionMessage
    }
    lines += ""
    lines += "Allow grants this Experience permission and adds it to your Allowed list; Block denies it and adds it to your Blocked list; Ignore dismisses this prompt without changing your Experience lists."
    return lines.joinToString("\n")
}

