package app.linkpoint.pc

import app.linkpoint.core.model.PendingOffer

/**
 * Script dialogs (llDialog / llTextBox) in the bridge app — the Windows
 * mirror (cycle 37) of the Android trunk landing da6e1b062, expressed in
 * this shell's parameters (desktop window, mouse + keyboard, the Offers
 * tab as the dialog home).
 *
 * Protocol numbers — READ FIRST, because the mirror target got them wrong:
 * the official `message_template.msg` (and the secondlife_protocol skill's
 * generated stubs) says ScriptDialog is **Low 190** and ScriptDialogReply
 * is **Low 191**. Android da6e1b062 landed Low **430/431** — but Low 430 is
 * LargeGenericMessage and Low 431 is ObjectBypassModUpdate, so the trunk's
 * decode would never fire on a real dialog and its replies would go out as
 * the wrong message. The shared core this bridge builds against
 * (linkpoint-base) already has the CORRECT numbers (190/191) with the
 * decode, the reply builder and the offers queue — that half needed no
 * mirroring and was NOT re-landed here. What this file adds is the half the
 * core does not have: the llTextBox marker semantics (React-Linkpoint's
 * interactions layer), the 254-byte reply cap, and the bridge-side answer
 * path. The Android numbers bug is flagged to the mirror parent as a
 * trunk-side fix, not mirrored into this repo.
 *
 * The reply itself is ScriptDialogReply: the simulator delivers the label
 * to the script as a listen event on the dialog channel — NOT a
 * ChatFromViewer, so scripts hear exactly one answer (the Android commit
 * message states this correctly even though its numbers are wrong).
 * Dismissing sends nothing (the viewer's ignore path); the core's
 * `declineOffer` already does that for ScriptDialog offers.
 */
object ScriptDialogs {
    /** The button label a script uses (llTextBox) to ask for typed text instead of a choice. */
    const val TEXT_BOX_MARKER = "!!llTextBox!!"

    /**
     * Longest reply label in UTF-8 bytes: a ScriptDialogReply label is a
     * Variable 1 field, and the wire writer adds a NUL terminator inside
     * the same 255-byte budget.
     */
    const val MAX_REPLY_BYTES = 254

    /** Index of the text-box marker button, or -1 for an ordinary button dialog. */
    fun textBoxIndex(buttons: List<String>): Int = buttons.indexOf(TEXT_BOX_MARKER)

    /** True when one of the button labels is the text-box marker. */
    fun isTextBox(buttons: List<String>): Boolean = textBoxIndex(buttons) >= 0

    /** Labels offered as buttons; the text-box marker is a prompt for typed text, not a choice. */
    fun visibleButtons(buttons: List<String>): List<String> {
        val marker = textBoxIndex(buttons)
        return if (marker >= 0) buttons.filterIndexed { i, _ -> i != marker } else buttons
    }

    /**
     * Maps a choice among [visibleButtons] back to the wire index in
     * [buttons] (identical when there is no marker; skips it when there
     * is). Returns -1 when the visible index names no button.
     */
    fun wireIndex(buttons: List<String>, visibleIndex: Int): Int {
        val marker = textBoxIndex(buttons)
        var seen = -1
        for (i in buttons.indices) {
            if (i == marker) continue
            seen++
            if (seen == visibleIndex) return i
        }
        return -1
    }

    /** The outcome of validating typed text as a text-box reply. */
    sealed class TextReplyValidation {
        /** The text is a valid reply. */
        data object Valid : TextReplyValidation()

        /** Empty text is not an answer (the official viewer's rule, matching React-Linkpoint). */
        data object Empty : TextReplyValidation()

        /** The text is [bytes] UTF-8 bytes, past [MAX_REPLY_BYTES]. */
        data class TooLong(val bytes: Int) : TextReplyValidation()
    }

    /**
     * Validate typed text as a text-box reply: empty is refused, and text
     * past [MAX_REPLY_BYTES] UTF-8 bytes cannot travel in the reply field.
     * Both leave the dialog queued (the caller reports the reason and lets
     * the user retry). Byte size is UTF-8, not characters — a 2-byte 'é'
     * counts double, exactly as the wire writer counts it.
     */
    fun validateTextReply(text: String): TextReplyValidation {
        if (text.isEmpty()) return TextReplyValidation.Empty
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_REPLY_BYTES) return TextReplyValidation.TooLong(bytes)
        return TextReplyValidation.Valid
    }

    /**
     * Build the offer the core answers for a text-box reply: the typed
     * [text] as the label of a single-button offer carrying the original
     * dialog's id, object, owner and channel, so `respondToScriptDialog`
     * sends ScriptDialogReply with the typed text.
     *
     * BRIDGE WORKAROUND, documented not hidden: the core has no public
     * API for answering a dialog with an arbitrary label (only
     * `respondToScriptDialog(offer, index)`, which sends an existing
     * button's label), and base-seed work is blocked this cycle (Session 2
     * flag + U-67 in flight), so the bridge cannot call a proper
     * `answerDialogText` yet. The copy keeps the dialog's identity, so the
     * original offer leaves the list when the reply is sent. RECORDED
     * DEVIATION: the reply carries button index 0, not the marker button's
     * index as the official viewer sends it. Script-visible behaviour is
     * identical — llListen delivers the label, and scripts never see the
     * index — and index 0 is always valid (a text-box dialog always has
     * the marker button). The proper fix is a base `answerDialogText`
     * (marker index + typed text, as the Android trunk's session does it);
     * when it lands, this function and its call site go away.
     */
    fun textReplyOffer(offer: PendingOffer.ScriptDialog, text: String): PendingOffer.ScriptDialog =
        offer.copy(buttons = listOf(text))
}
