package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.AttributeSet
import javax.swing.text.DocumentFilter
import javax.swing.text.PlainDocument

/**
 * Confirmed L$ payment modal — the Windows bridge mirror (mirror cycle 77)
 * of the Android trunk landing `a5a82c21` (Merge PR #3, 2026-12-02):
 * "feat(payments): add confirmed L$ payment modal, PayPriceReply support,
 * and tappable balance notices". Expressed in this shell's parameters:
 * a Swing JDialog in the bridge app (the WinUI 3 native-shell
 * translation is `winui/mirror77-windows-followup.md`, spec-only —
 * no MSVC/WinUI compile exists in this sandbox).
 *
 * Behaviour mirrored 1:1 from the trunk (`LindenPaymentModal.kt` +
 * `core/model/Models.kt` payment types + `Messages.kt` + `ViewerSession.kt`
 * pay-price half, all read at `a5a82c21`, never at the broken remote
 * head): explicit two-step ENTRY → CONFIRM so MoneyTransferRequest is
 * NEVER sent on a single tap; Resident vs InWorldObject targets;
 * resident presets [1, 5, 10, 20] + custom amount always; object
 * presets from the PayPriceReply price (PAY_HIDE = -1 hides a button,
 * PAY_DEFAULT = -2 resolves to the resident default at the same index,
 * defaultPayPrice = suggested custom amount); BEFORE PayPriceReply
 * arrives, object presets + custom input stay HIDDEN (loading state);
 * custom input digits-only, max 9 digits; balance validation on
 * confirm; tappable balance notices opening the modal. Reference:
 * official viewer `llfloaterpay.cpp` / `llpayinfo.h`.
 *
 * BASE SURFACE (local base-seed 9ab9dd4, read-only here — U-67 in flight):
 * the base ALREADY has the send half — `ViewerSession.payResident` /
 * `payGroup` / `payObject` / `transferMoney` (MoneyTransferRequest,
 * Low 311), `refreshBalance` (MoneyBalanceRequest, Low 313),
 * `balance: StateFlow<Int?>`, the MoneyBalanceReply TransactionInfo
 * decode feeding `moneyTransactions` + the U-21 `transactionHistory`
 * ledger, and `requestObjectProperties` (RequestObjectPropertiesFamily,
 * Medium 5 → ObjectPropertiesFamily, Medium 10, with `propertiesStore`).
 * What the base does NOT have yet — carried LOCAL here, recorded as a
 * base follow-up (U-20 remainder), NOT invented as base exports:
 * PayPriceReply decode (Low 162), `requestPayPrice` builder (Low 161),
 * `ObjectPayPrice` / `PaymentValidator` / `PaymentNotice` /
 * `paymentNotices` / `submitConfirmedPayment` / `requestObjectPayPrice` /
 * `knownObjectOwnerName`. Until that lands, the object path shows the
 * trunk's loading state and then the honest pay-price-unavailable
 * panel (presets + custom stay hidden, exactly the trunk rule for
 * "no reply yet") — the mapping itself is implemented and pinned by
 * `--selftest`, and the dialog takes an optional injected
 * [PcObjectPayPrice] so the same dialog lights up the moment the base
 * flow exists. The resident path is fully live today.
 *
 * TRUNK NUMBERS BUG (do NOT mirror): PR #3 decodes ObjectPropertiesFamily
 * on Medium **9** — the generated stubs from `message_template.msg`
 * (secondlife_protocol skill) say Medium **10**, and the base already
 * decodes Medium 10 with the full field order. Medium 9 is
 * ObjectProperties. The bridge uses the base's Medium 10 decode via
 * `requestObjectProperties`; the trunk's Medium-9 decode would never
 * fire on a real reply. Flagged to the mirror parent as a trunk-side
 * fix, same class as the 430/431 script-dialog bug.
 *
 * NO live transfer leg: sending real L$ is Joe-gated. Verification is
 * vectors + harness only (`--selftest`); the dialog's send path is
 * guarded by the same validator the selftest pins.
 */

/** Target of a confirmed L$ transfer opened via [LindenPaymentDialog]. */
sealed class PcPaymentTarget {
    abstract val targetId: Uuid
    abstract val initialName: String
    abstract val isResident: Boolean

    data class Resident(
        val id: Uuid,
        val name: String,
    ) : PcPaymentTarget() {
        override val targetId: Uuid get() = id
        override val initialName: String get() = name
        override val isResident: Boolean get() = true
    }

    data class InWorldObject(
        val id: Uuid,
        val name: String,
        val localId: Long? = null,
        val ownerId: Uuid? = null,
        /**
         * The properties' GroupID, nil-dropped at the construction site
         (mirror cycle 86, PR #18): a group-owned object carries a nil
         owner + a real group id, and the group id is what the owner
         label resolves through ([PcObjectOwnerName]). Null when the
         properties never arrived or carried no group.
         */
        val groupId: Uuid? = null,
    ) : PcPaymentTarget() {
        override val targetId: Uuid get() = id
        override val initialName: String get() = name
        override val isResident: Boolean get() = false
    }
}

/**
 * Group-owned object owner resolution — the Windows bridge mirror
 * (mirror cycle 86) of Android PR #18 (`15ea10ce`, "fix(payments):
 * resolve PR #3 post-merge regressions cleanly against latest main").
 *
 * The trunk change, in bridge terms:
 * - `WorldActionSheet.kt`: a zero-UUID owner falls back to the scene
 *   object's owner when the pay target is built
 *   (`ownerId?.takeIf { it != UUID(0, 0) } ?: obj.ownerId`). The bridge
 *   mirrors the zero-drop half only: base `SimObject` carries NO owner
 *   field, so there is no scene owner to fall back to (base follow-up
 *   BF-86-1) — a nil owner becomes null ("unknown"), never a wrong id.
 * - `ViewerSession.knownObjectOwnerName`: the pre-PR-#18 test compared
 *   the OWNER id against `_groupOwnedObjects` (a set of OBJECT ids) and
 *   was dead code, so group-owned vendors showed no owner at all. The
 *   fix tests the OBJECT id and resolves through the group name:
 *   `"<Group Name> (Group)"`, else the `"Group-owned"` fallback label.
 *   The bridge has no `_groupOwnedObjects` set — group-owned-ness is
 *   derived per-read from (owner, group), exactly the trunk's arm logic
 *   (nil owner + real group), recomputed each time, so it cannot go
 *   stale the way the trunk's set could (the trunk also had to REMOVE
 *   the object from the set when a valid owner later appeared).
 * - `requestGroupNames` (UUIDGroupNameRequest, Low 237 / Reply Low 238)
 *   has NO base spelling yet (base follow-up BF-86-0 — the cycle-86
 *   brief's claim that base "already has" it is wrong; remote base
 *   @ `f251ca87` has zero `GroupName` hits in `ViewerSession.kt`,
 *   `Messages.kt`, or `Wire.kt`). Until it lands, [groupNameOf] is the
 *   membership list (`session.groups`) — a group the agent does not
 *   belong to resolves to `"Group-owned"`, pinned by vector V12, never
 *   faked with a request the bridge cannot send.
 *
 * Wire numbers (trunk `Wire.kt` @ `15ea10ce`, verified): UUIDNameRequest
 * Low 235, UUIDGroupNameRequest Low 237, UUIDGroupNameReply Low 238,
 * ObjectPropertiesFamily Medium 10 (the PR #18 doc fix agrees with the
 * base, which always decoded Medium 10 — the trunk's Medium 9 was the bug).
 */
object PcObjectOwnerName {
    /** Drop ONLY the zero UUID (the trunk's `takeIf { it != UUID(0, 0) }`); any other id passes through untouched. */
    fun sanitizeOwnerId(ownerId: Uuid?): Uuid? = ownerId?.takeIf { it != Uuid.ZERO }

    /** True when the properties describe a group-owned object: nil owner + a real group id. */
    fun isGroupOwned(ownerId: Uuid?, groupId: Uuid?): Boolean =
        sanitizeOwnerId(ownerId) == null && groupId != null && groupId != Uuid.ZERO

    /**
     * Mirror of trunk `knownObjectOwnerName` (PR #18 fixed form).
     * Group-owned objects resolve through the group name first
     * (`"<Name> (Group)"`), else the `"Group-owned"` fallback label;
     * resident-owned objects resolve through the agent-name cache;
     * unknown owners are null — never the nil UUID. Group names that
     * are blank or exactly "—" count as unknown (trunk
     * `resolveGroupNameOrNull` rule). A real owner always wins over a
     * group id (the trunk removes the object from `_groupOwnedObjects`
     * when a valid owner appears).
     */
    fun resolve(
        ownerId: Uuid?,
        groupId: Uuid?,
        nameOf: (Uuid) -> String?,
        groupNameOf: (Uuid) -> String?,
    ): String? {
        if (isGroupOwned(ownerId, groupId)) {
            val gid = groupId!!
            return groupNameOf(gid)?.takeIf { it.isNotBlank() && it != "—" }?.let { "$it (Group)" }
                ?: "Group-owned"
        }
        val cleanOwner = sanitizeOwnerId(ownerId) ?: return null
        return nameOf(cleanOwner)?.takeIf { it.isNotBlank() }
    }

    /**
     * The dialog's owner line for one (owner, group) pair: the resolved
     * label, else the raw id for a real but unnamed owner (cycle-77
     * behaviour), else "—". The nil UUID never renders: it is dropped by
     * [sanitizeOwnerId] before any string is built. The dialog's
     * `ownerName()` delegates to this; vectors V10–V11 pin it.
     */
    fun ownerLineText(
        ownerId: Uuid?,
        groupId: Uuid?,
        nameOf: (Uuid) -> String?,
        groupNameOf: (Uuid) -> String?,
    ): String =
        resolve(ownerId, groupId, nameOf, groupNameOf)
            ?: sanitizeOwnerId(ownerId)?.toString()
            ?: "—"
}

/** Explicit two-step flow so `MoneyTransferRequest` is never sent on a single tap. */
enum class PcPaymentStep {
    ENTRY,
    CONFIRM,
}

/**
 * Scripted object pay-price configuration from `PayPriceReply` (Low 162,
 * `llSetPayPrice`), matching the official viewer's `llfloaterpay.cpp` /
 * `llpayinfo.h`. Wire body order (for the base decode follow-up):
 * ObjectID (UUID), DefaultPayPrice (S32), button count (U8), then one
 * S32 per button, in wire order.
 */
data class PcObjectPayPrice(
    val objectId: Uuid,
    val defaultPayPrice: Int,
    val rawButtons: List<Int>,
) {
    /** True unless `DefaultPayPrice == PAY_HIDE` (-1). */
    val allowCustomAmount: Boolean get() = defaultPayPrice != PAY_HIDE

    /** Pre-filled positive custom amount when `DefaultPayPrice > 0`, else null. */
    val suggestedCustomAmount: Int? get() = defaultPayPrice.takeIf { it > 0 }

    /**
     * Resolved quick-pay preset amounts in wire order (`llfloaterpay.cpp`
     * `processPayPriceReply`): slots marked [PAY_HIDE] (-1) or
     * non-positive are omitted; slots marked [PAY_DEFAULT] (-2) resolve
     * to [DEFAULT_BUTTONS] at the same index.
     */
    val visiblePresetButtons: List<Int>
        get() = rawButtons.take(MAX_PAY_BUTTONS).mapIndexedNotNull { index, raw ->
            when {
                raw == PAY_HIDE -> null
                raw == PAY_DEFAULT -> DEFAULT_BUTTONS.getOrNull(index)
                raw > 0 -> raw
                else -> null
            }
        }

    /** True when at least one preset button or custom amount entry is available. */
    val isPayable: Boolean get() = allowCustomAmount || visiblePresetButtons.isNotEmpty()

    companion object {
        const val PAY_HIDE = -1
        const val PAY_DEFAULT = -2
        const val MAX_PAY_BUTTONS = 4
        val DEFAULT_BUTTONS: List<Int> = listOf(1, 5, 10, 20)
    }
}

/**
 * Local `RequestPayPrice` (Low 161) / `PayPriceReply` (Low 162) wire helpers
 * over `linkpoint-base`'s public `Circuit` and `WireWriter`/`WireReader` APIs.
 */
object PcPayPriceWire {
    /** Build a reliable `RequestPayPrice` (Low 161) packet with the 16-byte ObjectID. */
    fun buildRequestPayPrice(objectId: Uuid): Outgoing =
        Outgoing(Msg.RequestPayPrice, WireWriter().uuid(objectId).toByteArray(), true)

    /**
     * Decode a `PayPriceReply` (Low 162) packet body:
     * ObjectID (UUID), DefaultPayPrice (S32), button count (U8), then count × S32.
     * Returns null on truncated or malformed payloads.
     */
    fun parsePayPriceReply(body: ByteArray): PcObjectPayPrice? {
        val r = WireReader(body)
        if (r.remaining < 16 + 4 + 1) return null
        val objectId = r.uuid()
        val defaultPayPrice = r.s32()
        val buttonCount = r.u8()
        if (r.remaining < buttonCount * 4) return null
        val buttons = ArrayList<Int>(buttonCount)
        for (i in 0 until buttonCount) {
            buttons.add(r.s32())
        }
        return PcObjectPayPrice(
            objectId = objectId,
            defaultPayPrice = defaultPayPrice,
            rawButtons = buttons,
        )
    }
}

private val payPriceCache =
    java.util.WeakHashMap<ViewerSession, java.util.concurrent.ConcurrentHashMap<Uuid, PcObjectPayPrice>>()

private fun payPriceCacheFor(session: ViewerSession): java.util.concurrent.ConcurrentHashMap<Uuid, PcObjectPayPrice> =
    synchronized(payPriceCache) {
        payPriceCache.getOrPut(session) { java.util.concurrent.ConcurrentHashMap() }
    }

/**
 * Request an in-world object's `llSetPayPrice` configuration via `RequestPayPrice`
 * (Low 161) and await the matching `PayPriceReply` (Low 162) on [ViewerSession.currentCircuit].
 * Returns null if not connected or if the simulator does not reply within [timeoutMs].
 */
suspend fun ViewerSession.requestObjectPayPrice(
    objectId: Uuid,
    forceRefresh: Boolean = false,
    timeoutMs: Long = 5_000L,
): PcObjectPayPrice? {
    val cache = payPriceCacheFor(this)
    if (!forceRefresh) {
        cache[objectId]?.let { return it }
    }
    val circuit = currentCircuit ?: return null
    val deferred = CompletableDeferred<PcObjectPayPrice>()
    return coroutineScope {
        val listener = launch {
            circuit.messages.collect { received ->
                if (received.id == Msg.PayPriceReply) {
                    val parsed = PcPayPriceWire.parsePayPriceReply(received.body)
                    if (parsed != null && parsed.objectId == objectId) {
                        cache[objectId] = parsed
                        deferred.complete(parsed)
                    }
                }
            }
        }
        try {
            circuit.send(PcPayPriceWire.buildRequestPayPrice(objectId))
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            listener.cancel()
        }
    }
}

/** Local pre-flight validation result for an L$ transfer before enabling confirmation or sending packets. */
sealed class PcPaymentValidationResult {
    data class Valid(val amount: Int) : PcPaymentValidationResult()
    data object EmptyAmount : PcPaymentValidationResult()
    data object InvalidAmount : PcPaymentValidationResult()
    data object BalanceUnavailable : PcPaymentValidationResult()
    data class InsufficientBalance(val available: Int, val requested: Int) : PcPaymentValidationResult()
    data object SelfTransferNotAllowed : PcPaymentValidationResult()
    data object CustomAmountHidden : PcPaymentValidationResult()
    data object ObjectNotPayable : PcPaymentValidationResult()
    data class SpendGuardrailBlocked(val evaluation: PcSpendGuardrailEvaluation) : PcPaymentValidationResult()
}

object PcPaymentValidator {
    /** Official viewer `MoneyTransferRequest` transaction types (`lltransactiontypes.h`). */
    const val TRANS_GIFT = 5001
    const val TRANS_PAY_OBJECT = 5008

    /** Variable 1 UTF-8 budget excluding the trailing NUL byte written by the wire writer. */
    const val MAX_DESCRIPTION_BYTES = 254

    /** Parse a strictly positive integer L$ amount (`>= 1`), rejecting zero, negatives, decimals, and overflow. */
    fun parsePositiveAmount(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.all(Char::isDigit)) return null
        val value = trimmed.toIntOrNull() ?: return null
        return value.takeIf { it >= 1 }
    }

    /** Validate a proposed L$ payment against the current session balance and optional `PayPriceReply` rules. */
    fun validate(
        amount: Int?,
        rawInputEmpty: Boolean = amount == null,
        currentBalance: Int?,
        isResident: Boolean,
        targetId: Uuid,
        selfId: Uuid?,
        payPrice: PcObjectPayPrice? = null,
        usingCustomInput: Boolean = false,
    ): PcPaymentValidationResult {
        if (isResident && selfId != null && targetId == selfId) {
            return PcPaymentValidationResult.SelfTransferNotAllowed
        }
        if (!isResident && payPrice != null) {
            if (!payPrice.isPayable) return PcPaymentValidationResult.ObjectNotPayable
            if (usingCustomInput && !payPrice.allowCustomAmount) return PcPaymentValidationResult.CustomAmountHidden
        }
        if (amount == null) {
            return if (rawInputEmpty) PcPaymentValidationResult.EmptyAmount else PcPaymentValidationResult.InvalidAmount
        }
        if (amount < 1) return PcPaymentValidationResult.InvalidAmount
        if (currentBalance == null) return PcPaymentValidationResult.BalanceUnavailable
        if (amount > currentBalance) return PcPaymentValidationResult.InsufficientBalance(currentBalance, amount)
        return PcPaymentValidationResult.Valid(amount)
    }

    /** Truncate a UTF-8 description cleanly on code-point boundaries within [maxBytes]. */
    fun sanitizeDescription(description: String, maxBytes: Int = MAX_DESCRIPTION_BYTES): String {
        val trimmed = description.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.toByteArray(Charsets.UTF_8).size <= maxBytes) return trimmed
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < trimmed.length) {
            val cp = Character.codePointAt(trimmed, i)
            val charCount = Character.charCount(cp)
            val chunk = trimmed.substring(i, i + charCount)
            val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
            if (used + chunkBytes > maxBytes) break
            sb.append(chunk)
            used += chunkBytes
            i += charCount
        }
        return sb.toString()
    }
}

enum class PcPaymentDirection { OUTGOING, INCOMING, SYSTEM }

enum class PcPaymentStatus { SENT, CONFIRMED, RECEIVED, FAILED }

/** Session-scoped record of an L$ transfer sent from this bridge session. */
data class PcPaymentNotice(
    val id: Long,
    val direction: PcPaymentDirection,
    val status: PcPaymentStatus,
    val targetId: Uuid?,
    val targetName: String,
    val isResident: Boolean,
    val ownerName: String? = null,
    val amount: Int,
    val description: String = "",
    val simulatorMessage: String = "",
    val balanceAfter: Int? = null,
    val timestampMs: Long,
)

/** Outcome of [submitPcPayment]. */
sealed class PcPaymentSubmissionResult {
    data class Sent(val notice: PcPaymentNotice) : PcPaymentSubmissionResult()
    data class Rejected(val reason: PcPaymentValidationResult) : PcPaymentSubmissionResult()
    data object Disconnected : PcPaymentSubmissionResult()
}

data class PcPaymentDraftEvaluation(
    val effectiveAmount: Int?,
    val usingCustomInput: Boolean,
    val validation: PcPaymentValidationResult,
)

/**
 * Pure presentation & guardrail rules for [LindenPaymentDialog], mirroring
 * the trunk's `LindenPaymentModalDefaults` 1:1 (official viewer
 * `llfloaterpay.cpp` / `llpayinfo.h`: PAY_HIDE = -1, PAY_DEFAULT = -2,
 * resident presets [1, 5, 10, 20]).
 */
object PcLindenPayment {
    fun visiblePresetAmounts(isResident: Boolean, payPrice: PcObjectPayPrice?): List<Int> =
        if (isResident) {
            PcObjectPayPrice.DEFAULT_BUTTONS
        } else {
            payPrice?.visiblePresetButtons ?: emptyList()
        }

    fun isCustomInputVisible(isResident: Boolean, payPrice: PcObjectPayPrice?): Boolean =
        if (isResident) {
            true
        } else {
            payPrice?.allowCustomAmount == true
        }

    fun initialCustomInput(isResident: Boolean, payPrice: PcObjectPayPrice?): String =
        if (isResident) {
            ""
        } else {
            payPrice?.suggestedCustomAmount?.toString().orEmpty()
        }

    fun sanitizeDigitsInput(raw: String, maxDigits: Int = 9): String =
        raw.filter(Char::isDigit).take(maxDigits)

    fun evaluateDraft(
        selectedPreset: Int?,
        customInput: String,
        currentBalance: Int?,
        isResident: Boolean,
        targetId: Uuid,
        selfId: Uuid?,
        payPrice: PcObjectPayPrice?,
    ): PcPaymentDraftEvaluation {
        val trimmedCustom = customInput.trim()
        val usingCustom = selectedPreset == null || trimmedCustom.isNotEmpty()
        val parsedAmount = if (!usingCustom) {
            selectedPreset
        } else {
            PcPaymentValidator.parsePositiveAmount(trimmedCustom)
        }
        val rawEmpty = usingCustom && trimmedCustom.isEmpty()
        val validation = PcPaymentValidator.validate(
            amount = parsedAmount,
            rawInputEmpty = rawEmpty,
            currentBalance = currentBalance,
            isResident = isResident,
            targetId = targetId,
            selfId = selfId,
            payPrice = payPrice,
            usingCustomInput = usingCustom,
        )
        return PcPaymentDraftEvaluation(
            effectiveAmount = parsedAmount,
            usingCustomInput = usingCustom,
            validation = validation,
        )
    }

    fun validationMessage(validation: PcPaymentValidationResult): String? = when (validation) {
        is PcPaymentValidationResult.Valid -> null
        PcPaymentValidationResult.EmptyAmount -> null
        PcPaymentValidationResult.InvalidAmount -> "Enter a whole-number amount of at least L$ 1."
        PcPaymentValidationResult.BalanceUnavailable -> "Waiting for your L$ balance from the grid. Tap Refresh to retry."
        is PcPaymentValidationResult.InsufficientBalance ->
            "Insufficient balance: L$ ${validation.requested} exceeds your available L$ ${validation.available}."
        PcPaymentValidationResult.SelfTransferNotAllowed -> "You cannot send L$ to yourself."
        PcPaymentValidationResult.CustomAmountHidden -> "This vendor only accepts its preset L$ buttons."
        PcPaymentValidationResult.ObjectNotPayable -> "This object has disabled all L$ payment options."
        is PcPaymentValidationResult.SpendGuardrailBlocked ->
            PcLindenSpendGuardrailEvaluator.hardBlockMessage(validation.evaluation)
    }

    fun canAdvanceToConfirmation(step: PcPaymentStep, validation: PcPaymentValidationResult): Boolean =
        step == PcPaymentStep.ENTRY && validation is PcPaymentValidationResult.Valid

    fun canTransmitMoneyTransfer(
        step: PcPaymentStep,
        validation: PcPaymentValidationResult,
        guardrailEvaluation: PcSpendGuardrailEvaluation? = null,
        guardrailAcknowledged: Boolean = false,
    ): Boolean =
        step == PcPaymentStep.CONFIRM &&
            validation is PcPaymentValidationResult.Valid &&
            (guardrailEvaluation?.canProceed(guardrailAcknowledged) != false)
}

/** Resolution of the system-browser Buy L$ handoff for a given grid key. */
sealed class PcBuyLindenResolution {
    data class OpenUrl(val url: String) : PcBuyLindenResolution()
    data class Notice(val message: String) : PcBuyLindenResolution()
}

/** Result of attempting to open the Buy L$ page in the system browser. */
data class PcBuyLindenOutcome(
    val opened: Boolean,
    val statusMessage: String,
)

/**
 * Grid-aware Buy L$ browser handoff. The viewer never collects or transmits
 * Second Life credentials or billing details: purchases happen in the user's
 * system browser over HTTPS.
 */
object PcBuyLinden {
    const val AGNI_BUY_LINDEN_URL = "https://secondlife.com/my/lindex/buy.php"

    fun resolve(gridKey: String): PcBuyLindenResolution = when (gridKey.trim().lowercase()) {
        "agni" -> PcBuyLindenResolution.OpenUrl(AGNI_BUY_LINDEN_URL)
        "aditi" -> PcBuyLindenResolution.Notice(
            "Aditi is the Second Life test grid — test L$ cannot be purchased on LindeX.",
        )
        else -> PcBuyLindenResolution.Notice(
            "Buy L$ is not available on this grid (${gridKey.ifBlank { "custom" }}) — no currency purchase URL is configured.",
        )
    }

    /**
     * Launch the Buy L$ URL via [opener] (defaults to [openInBrowser]).
     * Never throws and never logs URLs on headless or restricted desktops.
     */
    fun launch(
        gridKey: String,
        opener: (String) -> Boolean = ::openInBrowser,
    ): PcBuyLindenOutcome = when (val res = resolve(gridKey)) {
        is PcBuyLindenResolution.Notice -> PcBuyLindenOutcome(opened = false, statusMessage = res.message)
        is PcBuyLindenResolution.OpenUrl -> {
            val ok = runCatching { opener(res.url) }.getOrDefault(false)
            if (ok) {
                PcBuyLindenOutcome(
                    opened = true,
                    statusMessage = "Opened LindeX Buy L$ in your browser. Click Refresh after completing your purchase.",
                )
            } else {
                PcBuyLindenOutcome(
                    opened = false,
                    statusMessage = "Could not open your system browser on this desktop. Visit the LindeX Buy L$ page in a web browser, then click Refresh.",
                )
            }
        }
    }
}

/**
 * In-memory log of L$ payments sent from this bridge session (newest
 * first, max 100 — the trunk's `MAX_PAYMENT_NOTICES`). The base has no
 * `paymentNotices` flow yet, so the bridge keeps its own sent list;
 * confirmations arrive as MoneyBalanceReply transactions in the
 * session's U-21 `transactionHistory` ledger, which the balance dialog
 * shows alongside this log.
 */
class PcPaymentNoticeLog {
    private val idCounter = AtomicLong(1L)
    private val lock = Any()
    private var notices: List<PcPaymentNotice> = emptyList()

    fun nextId(): Long = idCounter.getAndIncrement()

    fun record(notice: PcPaymentNotice) {
        synchronized(lock) {
            notices = (listOf(notice) + notices).take(MAX_NOTICES)
        }
    }

    fun snapshot(): List<PcPaymentNotice> = synchronized(lock) { notices }

    companion object {
        const val MAX_NOTICES = 100
    }
}

/**
 * Validate and transmit a confirmed L$ transfer (`MoneyTransferRequest`,
 * Low 311) via the base session, and record it in [noticeLog].
 * Rejects invalid or over-balance amounts locally without transmitting
 * any packet. The base's `payResident` / `payObject` are the send
 * primitives (GIFT 5001 / PAY_OBJECT 5008); the base never retries a
 * payment, and neither does this — the grid answers with a
 * MoneyBalanceReply whose TransactionInfo lands in the session's
 * transaction history. No transfer is ever sent from ENTRY: callers
 * must have passed [PcLindenPayment.canTransmitMoneyTransfer] first —
 * this function re-validates as the last gate, so a stale caller
 * cannot slip a single-tap send through.
 */
fun submitPcPayment(
    session: ViewerSession,
    target: PcPaymentTarget,
    amount: Int,
    description: String = "",
    usingCustomInput: Boolean = false,
    payPrice: PcObjectPayPrice? = null,
    noticeLog: PcPaymentNoticeLog? = null,
    guardrailHost: PcSpendGuardrailHost? = null,
    nowMs: Long = System.currentTimeMillis(),
): PcPaymentSubmissionResult {
    if (session.state.value != ConnectionState.CONNECTED) {
        return PcPaymentSubmissionResult.Disconnected
    }
    val validation = PcPaymentValidator.validate(
        amount = amount,
        rawInputEmpty = false,
        currentBalance = session.balance.value,
        isResident = target.isResident,
        targetId = target.targetId,
        selfId = session.selfId,
        payPrice = payPrice,
        usingCustomInput = usingCustomInput,
    )
    if (validation !is PcPaymentValidationResult.Valid) {
        return PcPaymentSubmissionResult.Rejected(validation)
    }
    val cleanDescription = if (target.isResident) PcPaymentValidator.sanitizeDescription(description) else ""
    val resolvedName = (session.nameOf(target.targetId) ?: target.initialName).ifBlank { "—" }
    val guardrailEval = guardrailHost?.evaluate(
        proposedAmountLinden = validation.amount,
        targetId = target.targetId,
        targetName = resolvedName,
        nowMs = nowMs,
    )
    if (guardrailEval != null && guardrailEval.isHardBlocked) {
        return PcPaymentSubmissionResult.Rejected(PcPaymentValidationResult.SpendGuardrailBlocked(guardrailEval))
    }
    // Mirror cycle 86 (PR #18): the notice carries the same owner label
    // the dialog shows — "<Name> (Group)" / "Group-owned" for a
    // group-owned object, the resolved agent name otherwise, null when
    // unknown. The group name comes from the membership list today
    // (session.groups); there is no base group-name request verb yet
    // (BF-86-0), so an unlisted group stays "Group-owned".
    val ownerName = if (target is PcPaymentTarget.InWorldObject) {
        PcObjectOwnerName.resolve(
            target.ownerId,
            target.groupId,
            session::nameOf,
        ) { gid -> session.groups.value.firstOrNull { it.id == gid }?.name }
    } else {
        null
    }
    val notice = PcPaymentNotice(
        id = noticeLog?.nextId() ?: nowMs,
        direction = PcPaymentDirection.OUTGOING,
        status = PcPaymentStatus.SENT,
        targetId = target.targetId,
        targetName = resolvedName,
        isResident = target.isResident,
        ownerName = ownerName,
        amount = validation.amount,
        description = cleanDescription,
        timestampMs = nowMs,
    )
    try {
        if (target.isResident) {
            session.payResident(target.targetId, validation.amount, cleanDescription)
        } else {
            session.payObject(target.targetId, validation.amount, resolvedName)
        }
    } catch (e: IllegalStateException) {
        return PcPaymentSubmissionResult.Disconnected
    }
    noticeLog?.record(notice)
    runCatching { session.refreshBalance() }
    return PcPaymentSubmissionResult.Sent(notice)
}

/** A [DocumentFilter] that keeps only digits, at most [maxDigits] of them. */
private class DigitsOnlyFilter(private val maxDigits: Int = 9) : DocumentFilter() {
    override fun insertString(fb: FilterBypass, offset: Int, string: String?, attr: AttributeSet?) {
        if (string == null) return
        val kept = PcLindenPayment.sanitizeDigitsInput(string, maxDigits)
        val room = maxDigits - fb.document.length
        if (kept.isNotEmpty() && room > 0) super.insertString(fb, offset, kept.take(room), attr)
    }

    override fun replace(fb: FilterBypass, offset: Int, length: Int, text: String?, attrs: AttributeSet?) {
        if (text == null) {
            super.replace(fb, offset, length, text, attrs)
            return
        }
        val kept = PcLindenPayment.sanitizeDigitsInput(text, maxDigits)
        val room = maxDigits - (fb.document.length - length)
        if (room > 0) super.replace(fb, offset, length, kept.take(room), attrs)
    }
}

/**
 * Confirmed L$ payment dialog (Swing). ENTRY shows recipient / owner /
 * live balance, preset buttons, digits-only custom amount, and an
 * optional note (residents only); Review advances to CONFIRM only on a
 * valid draft; CONFIRM shows recipient, owner, exact amount and
 * balance-after, and only its Confirm button transmits. For objects the
 * dialog first fetches name + owner through the base's
 * `requestObjectProperties` (Medium 10 — live today); the pay price
 * itself stays in the trunk's loading state and then the unavailable
 * panel until the base lands PayPriceReply (Low 162) delivery — the
 * [initialPayPrice] parameter is the wiring point for that flow.
 */
class LindenPaymentDialog(
    parent: JFrame,
    private val session: ViewerSession,
    private val target: PcPaymentTarget,
    private val initialPayPrice: PcObjectPayPrice? = null,
    private val noticeLog: PcPaymentNoticeLog? = null,
    private val gridKey: String = "agni",
    private val guardrailHost: PcSpendGuardrailHost? = null,
    private val balanceProvider: () -> Int? = { session.balance.value },
    private val onStatus: (String) -> Unit = {},
) : JDialog(parent, if (target.isResident) "Pay L$ — Resident" else "Pay L$ — Object", true) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var step = PcPaymentStep.ENTRY
    private var payPrice: PcObjectPayPrice? = initialPayPrice
    private var loadingPayPrice = !target.isResident && initialPayPrice == null
    private var payPriceTimedOut = false
    private var propertiesLoaded = target.isResident
    // The properties' GroupID for this object (mirror cycle 86, PR #18):
    // starts at the target's group id (the Area Search snapshot's) and is
    // replaced by the fetched properties, which are authoritative. Drives
    // the group-owned owner label via [PcObjectOwnerName].
    private var objectGroupId: Uuid? = (target as? PcPaymentTarget.InWorldObject)?.groupId
    private var selectedPreset: Int? = null
    private var submitError: String? = null
    private var buyLindenNotice: String? = null
    private var guardrailAcknowledged: Boolean = false
    private var suppressCustomFieldEvents: Boolean = false

    private val cards = JPanel(CardLayout())
    private val recipientLabel = JLabel()
    private val ownerLabel = JLabel()
    private val balanceLabel = JLabel()
    private val statusLine = PcAccessibleControls.accessibleErrorBanner(" ")
    private val customField = PcAccessibleControls.accessibleTextField("Custom L$ amount", columns = 12)
    private val noteField = PcAccessibleControls.accessibleTextField("Note (optional)", columns = 20)
    private var entryReviewButton: JButton? = null
    private var confirmActionButton: JButton? = null
    private var activeGuardrailBanner: PcSpendGuardrailBannerPanel? = null

    private val guardrailListener: () -> Unit = {
        SwingUtilities.invokeLater {
            guardrailAcknowledged = false
            rebuildCards()
        }
    }

    internal val customFieldForTest get() = customField
    internal val confirmButtonForTest: JButton? get() = confirmActionButton
    internal val guardrailBannerForTest: PcSpendGuardrailBannerPanel? get() = activeGuardrailBanner
    internal val guardrailAcknowledgedForTest: Boolean get() = guardrailAcknowledged

    internal fun advanceToConfirmForTest() {
        val draft = currentDraft()
        if (PcLindenPayment.canAdvanceToConfirmation(step, draft.validation)) {
            submitError = null
            step = PcPaymentStep.CONFIRM
            rebuildCards()
        }
    }

    internal fun submitProgrammaticallyForTest(): PcPaymentSubmissionResult {
        val draft = currentDraft()
        val amount = draft.effectiveAmount ?: 0
        return submitPcPayment(
            session = session,
            target = target,
            amount = amount,
            description = noteField.text ?: "",
            usingCustomInput = draft.usingCustomInput,
            payPrice = payPrice,
            noticeLog = noticeLog,
            guardrailHost = guardrailHost,
        )
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = true
        val scaleMult = PcUiFontScale.currentScale.multiplier
        preferredSize = Dimension((580 * scaleMult).toInt(), (500 * scaleMult).toInt())
        (customField.document as PlainDocument).documentFilter = DigitsOnlyFilter()
        customField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = onCustomAmountEdited()
            override fun removeUpdate(e: DocumentEvent) = onCustomAmountEdited()
            override fun changedUpdate(e: DocumentEvent) = onCustomAmountEdited()
        })
        contentPane.layout = BorderLayout()
        contentPane.add(
            JScrollPane(cards).apply {
                border = BorderFactory.createEmptyBorder()
                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
                verticalScrollBar.unitIncrement = 16
            },
            BorderLayout.CENTER,
        )
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        guardrailHost?.addListener(guardrailListener)
        rebuildCards()
        pack()
        PcUiFontScale.clampWindowToScreen(this)
        setLocationRelativeTo(parent)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                guardrailHost?.removeListener(guardrailListener)
                scope.cancel()
            }
        })
        scope.launch {
            session.balance.collect {
                SwingUtilities.invokeLater { refreshBalanceLabel(); rebuildCards() }
            }
        }
        if (target is PcPaymentTarget.InWorldObject) {
            loadObjectDetails(forceRefresh = false)
        }
        runCatching { session.refreshBalance() }
        refreshBalanceLabel()
    }

    private fun loadObjectDetails(forceRefresh: Boolean) {
        val objTarget = target as? PcPaymentTarget.InWorldObject ?: return
        val needPayPrice = payPrice == null || forceRefresh
        if (needPayPrice) {
            loadingPayPrice = true
            payPriceTimedOut = false
            submitError = null
            rebuildCards()
        }
        scope.launch {
            try {
                // linkpoint-base does not yet expose ViewerSession.requestObjectPayPrice /
                // PayPriceReply (Low 162) delivery; fetch authoritative object properties
                // now and fall back to the unavailable state when no initialPayPrice was provided.
                val props = runCatching { session.requestObjectProperties(listOf(objTarget.id)) }.getOrNull()
                val p = props?.get(objTarget.id)
                SwingUtilities.invokeLater {
                    if (p != null) {
                        recipientLabel.text = p.name.ifBlank { objTarget.initialName }
                        objectGroupId = p.groupId.takeIf { it != Uuid.ZERO }
                        ownerLabel.text = PcObjectOwnerName.ownerLineText(
                            p.ownerId,
                            p.groupId,
                            session::nameOf,
                        ) { gid -> session.groups.value.firstOrNull { it.id == gid }?.name }
                    }
                    propertiesLoaded = true
                    if (needPayPrice && payPrice == null) {
                        payPriceTimedOut = true
                    }
                    loadingPayPrice = false
                    rebuildCards()
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    propertiesLoaded = true
                    loadingPayPrice = false
                    payPriceTimedOut = payPrice == null
                    submitError = "Could not load this object's details: ${e.message ?: e.javaClass.simpleName}"
                    rebuildCards()
                }
            }
        }
    }

    private fun onCustomAmountEdited() {
        if (suppressCustomFieldEvents) return
        guardrailAcknowledged = false
        submitError = null
        if ((customField.text ?: "").isNotEmpty()) {
            selectedPreset = null
        }
        val draft = currentDraft()
        val validAmt = (draft.validation as? PcPaymentValidationResult.Valid)?.amount
        entryReviewButton?.let { btn ->
            btn.text = if (validAmt != null) {
                PcStrings.desktopFmt("Review L$ {0}", validAmt)
            } else {
                PcStrings.desktop("Review Payment")
            }
            btn.isEnabled = PcLindenPayment.canAdvanceToConfirmation(step, draft.validation)
        }
        val issue = submitError ?: PcLindenPayment.validationMessage(draft.validation)
        statusLine.text = issue ?: " "
    }

    private fun currentGuardrailEvaluation(amount: Int): PcSpendGuardrailEvaluation? {
        if (amount <= 0) return null
        return guardrailHost?.evaluate(
            proposedAmountLinden = amount,
            targetId = target.targetId,
            targetName = recipientName(),
        )
    }

    private fun openAdjustGuardrailsDialog() {
        val host = guardrailHost ?: return
        PcSpendGuardrailsConfigDialog(
            owner = this,
            guardrailHost = host,
            onStatus = onStatus,
            onSaved = {
                guardrailAcknowledged = false
                submitError = null
                rebuildCards()
            },
        ).isVisible = true
    }

    private fun triggerBuyLinden() {
        val outcome = PcBuyLinden.launch(gridKey)
        buyLindenNotice = outcome.statusMessage
        onStatus(outcome.statusMessage)
        rebuildCards()
    }

    private fun refreshBalanceLabel() {
        val b = balanceProvider()
        balanceLabel.text = if (b == null) "Your balance: L$ —" else "Your balance: L$ $b"
    }

    private fun currentDraft(): PcPaymentDraftEvaluation {
        val custom = customField.text ?: ""
        return PcLindenPayment.evaluateDraft(
            selectedPreset = selectedPreset,
            customInput = custom,
            currentBalance = balanceProvider(),
            isResident = target.isResident,
            targetId = target.targetId,
            selfId = session.selfId,
            payPrice = payPrice,
        )
    }

    private fun recipientName(): String {
        val known = session.nameOf(target.targetId)
        return (known?.takeIf { it.isNotBlank() } ?: target.initialName).ifBlank { "—" }
    }

    private fun ownerName(): String? {
        if (target !is PcPaymentTarget.InWorldObject) return null
        // Mirror cycle 86 (PR #18): group-owned objects resolve to
        // "<Name> (Group)" or "Group-owned"; a real owner resolves through
        // the agent-name cache; an unknown owner is null (the header shows
        // "—"). The nil UUID never renders as owner text. The group name
        // comes from the membership list today (session.groups); there is
        // no base group-name request verb yet (BF-86-0).
        return PcObjectOwnerName.ownerLineText(
            target.ownerId,
            objectGroupId,
            session::nameOf,
        ) { gid -> session.groups.value.firstOrNull { it.id == gid }?.name }
            .takeIf { it != "—" }
    }

    private fun rebuildCards() {
        val entry = buildEntryCard()
        val confirm = buildConfirmCard()
        cards.removeAll()
        cards.add(entry, PcPaymentStep.ENTRY.name)
        cards.add(confirm, PcPaymentStep.CONFIRM.name)
        (cards.layout as CardLayout).show(cards, step.name)
        cards.revalidate()
        cards.repaint()
    }

    private fun headerPanel(): JPanel {
        val p = JPanel()
        p.layout = BoxLayout(p, BoxLayout.Y_AXIS)
        p.border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
        recipientLabel.text = recipientName()
        val who = JLabel(if (target.isResident) "Recipient: ${recipientLabel.text}" else "Object: ${recipientLabel.text}")
        p.add(who)
        if (!target.isResident) {
            val owner = ownerName() ?: "—"
            p.add(JLabel(PcStrings.shell("settings_parcel_admin_owner_uuid", owner)))
        }
        refreshBalanceLabel()
        p.add(balanceLabel)
        val refresh = JButton(PcStrings.desktop("Refresh balance"))
        refresh.addActionListener {
            runCatching { session.refreshBalance() }
            refreshBalanceLabel()
            rebuildCards()
        }
        val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        row.add(refresh)
        p.add(row)
        return p
    }

    private fun buildEntryCard(): JPanel {
        val panel = JPanel(BorderLayout())
        panel.add(headerPanel(), BorderLayout.NORTH)
        val body = JPanel()
        body.layout = BoxLayout(body, BoxLayout.Y_AXIS)
        body.border = BorderFactory.createEmptyBorder(4, 10, 4, 10)
        when {
            !target.isResident && loadingPayPrice -> {
                body.add(JLabel(PcStrings.desktop("Loading this object's pay price…")))
            }
            !target.isResident && payPrice == null -> {
                body.add(JLabel(PcStrings.desktop("Timed out waiting for this object's pay price from the simulator.")))
                body.add(JLabel(PcStrings.desktop("Preset buttons and custom input stay hidden until PayPriceReply arrives.")))
                val retryRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4))
                val retryButton = JButton(PcStrings.base("common.retry"))
                retryButton.addActionListener { loadObjectDetails(forceRefresh = true) }
                retryRow.add(retryButton)
                body.add(retryRow)
            }
            !target.isResident && payPrice?.isPayable == false -> {
                body.add(JLabel(PcStrings.shell("commerce_linden_payment_modal_this_object_has_hidden_all")))
            }
            else -> {
                val presets = PcLindenPayment.visiblePresetAmounts(target.isResident, payPrice)
                if (presets.isNotEmpty()) {
                    body.add(JLabel(if (target.isResident) "Quick amounts:" else "Vendor amounts:"))
                    val row = JPanel(FlowLayout(FlowLayout.LEFT))
                    val group = ButtonGroup()
                    for (amt in presets) {
                        val b = JToggleButton("L$ $amt")
                        b.isSelected = selectedPreset == amt && customField.text.isEmpty()
                        b.addActionListener {
                            selectedPreset = amt
                            suppressCustomFieldEvents = true
                            try {
                                customField.text = ""
                            } finally {
                                suppressCustomFieldEvents = false
                            }
                            guardrailAcknowledged = false
                            submitError = null
                            rebuildCards()
                        }
                        group.add(b)
                        row.add(b)
                    }
                    body.add(row)
                }
                if (PcLindenPayment.isCustomInputVisible(target.isResident, payPrice)) {
                    if (customField.text.isEmpty() && !target.isResident) {
                        suppressCustomFieldEvents = true
                        try {
                            customField.text = PcLindenPayment.initialCustomInput(target.isResident, payPrice)
                        } finally {
                            suppressCustomFieldEvents = false
                        }
                    }
                    body.add(PcAccessibleControls.accessibleFormRow(PcStrings.shell("commerce_linden_payment_modal_custom_l_amount") + ":", customField))
                }
                if (target.isResident) {
                    body.add(PcAccessibleControls.accessibleFormRow(PcStrings.desktop("Note (optional):"), noteField))
                }
            }
        }
        val draft = currentDraft()
        val issue = submitError ?: PcLindenPayment.validationMessage(draft.validation)
        if (issue != null) {
            statusLine.text = issue
            body.add(statusLine)
        } else {
            statusLine.text = " "
        }
        if (draft.validation is PcPaymentValidationResult.InsufficientBalance) {
            val buyRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4))
            val buyButton = JButton(PcStrings.desktop("Buy L$"))
            buyButton.addActionListener { triggerBuyLinden() }
            buyRow.add(buyButton)
            body.add(buyRow)
        }
        buyLindenNotice?.let { notice ->
            body.add(JLabel(notice))
        }
        panel.add(body, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val cancel = JButton(PcStrings.base("chrome.cancel_radial"))
        cancel.addActionListener { dispose() }
        buttons.add(cancel)
        val validAmt = (draft.validation as? PcPaymentValidationResult.Valid)?.amount
        // Fresh button per rebuild: a shared instance would accumulate
        // one ActionListener per rebuildCards() call, and Confirm would
        // then transmit once per listener.
        val reviewButton = JButton(if (validAmt != null) "Review L$ $validAmt" else "Review Payment")
        entryReviewButton = reviewButton
        reviewButton.isEnabled = PcLindenPayment.canAdvanceToConfirmation(step, draft.validation)
        reviewButton.addActionListener {
            submitError = null
            guardrailAcknowledged = false
            step = PcPaymentStep.CONFIRM
            rebuildCards()
        }
        buttons.add(reviewButton)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }

    private fun buildConfirmCard(): JPanel {
        val panel = JPanel(BorderLayout())
        panel.add(headerPanel(), BorderLayout.NORTH)
        val body = JPanel()
        body.layout = BoxLayout(body, BoxLayout.Y_AXIS)
        body.border = BorderFactory.createEmptyBorder(4, 10, 4, 10)
        val draft = currentDraft()
        val amount = draft.effectiveAmount ?: 0
        fun addLeft(comp: javax.swing.JComponent) {
            comp.alignmentX = java.awt.Component.LEFT_ALIGNMENT
            body.add(comp)
        }
        addLeft(JLabel(PcStrings.desktop("Please confirm the exact payment details.")))
        addLeft(JLabel(PcStrings.desktopFmt("Recipient: {0}", recipientName())))
        ownerName()?.let { addLeft(JLabel(PcStrings.shell("settings_parcel_admin_owner_uuid", it))) }
        addLeft(JLabel(PcStrings.desktopFmt("Exact amount: L$ {0}", amount)))
        val bal = balanceProvider()
        addLeft(JLabel(if (bal == null) "Balance after: L$ —" else "Balance after: L$ ${bal - amount}"))
        if (target.isResident) {
            val clean = PcPaymentValidator.sanitizeDescription(noteField.text ?: "")
            if (clean.isNotEmpty()) addLeft(JLabel("Note: $clean"))
        }
        val guardrailEval = currentGuardrailEvaluation(amount)
        activeGuardrailBanner = null
        val confirmButton = JButton(PcStrings.shell("commerce_linden_payment_modal_confirm_pay_l", amount))
        confirmActionButton = confirmButton
        confirmButton.isEnabled = PcLindenPayment.canTransmitMoneyTransfer(
            step = step,
            validation = draft.validation,
            guardrailEvaluation = guardrailEval,
            guardrailAcknowledged = guardrailAcknowledged,
        )
        if (guardrailEval != null && guardrailEval.hasAlert) {
            val banner = PcSpendGuardrailBannerPanel(
                evaluation = guardrailEval,
                acknowledged = guardrailAcknowledged,
                onAcknowledgmentChanged = { checked ->
                    guardrailAcknowledged = checked
                    confirmButton.isEnabled = PcLindenPayment.canTransmitMoneyTransfer(
                        step = step,
                        validation = draft.validation,
                        guardrailEvaluation = guardrailEval,
                        guardrailAcknowledged = guardrailAcknowledged,
                    )
                },
                onAdjustGuardrails = if (guardrailHost != null) {
                    { openAdjustGuardrailsDialog() }
                } else {
                    null
                },
            )
            activeGuardrailBanner = banner
            addLeft(banner)
        }
        val issue = submitError ?: PcLindenPayment.validationMessage(draft.validation)
        if (issue != null) {
            statusLine.text = issue
            body.add(statusLine)
        } else {
            statusLine.text = " "
        }
        if (draft.validation is PcPaymentValidationResult.InsufficientBalance) {
            val buyRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4))
            val buyButton = JButton(PcStrings.desktop("Buy L$"))
            buyButton.addActionListener { triggerBuyLinden() }
            buyRow.add(buyButton)
            body.add(buyRow)
        }
        buyLindenNotice?.let { notice ->
            body.add(JLabel(notice))
        }
        panel.add(body, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val back = JButton(PcStrings.base("common.back"))
        back.addActionListener {
            submitError = null
            guardrailAcknowledged = false
            step = PcPaymentStep.ENTRY
            rebuildCards()
        }
        buttons.add(back)
        // Fresh button per rebuild: a shared instance would accumulate
        // one ActionListener per rebuildCards() call, and Confirm would
        // then transmit once per listener.
        confirmButton.addActionListener {
            val result = submitPcPayment(
                session = session,
                target = target,
                amount = amount,
                description = noteField.text ?: "",
                usingCustomInput = draft.usingCustomInput,
                payPrice = payPrice,
                noticeLog = noticeLog,
                guardrailHost = guardrailHost,
            )
            when (result) {
                is PcPaymentSubmissionResult.Sent -> {
                    onStatus("Paid L$ ${result.notice.amount} to ${result.notice.targetName}")
                    dispose()
                }
                is PcPaymentSubmissionResult.Rejected -> {
                    submitError = PcLindenPayment.validationMessage(result.reason) ?: "Payment rejected locally."
                    rebuildCards()
                }
                PcPaymentSubmissionResult.Disconnected -> {
                    submitError = "Disconnected from simulator. Payment was not sent."
                    rebuildCards()
                }
            }
        }
        buttons.add(confirmButton)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }
}

/**
 * L$ balance & payments dialog — the bridge's tappable balance pill.
 * Shows the live balance (with Refresh), the payments sent from this
 * session (tappable: double-click re-opens the payment modal for that
 * target), and the session's U-21 transaction-history ledger (settled
 * and refused MoneyBalanceReply transactions, as the grid reported
 * them). Opened from the session header's "L$ Payments" button.
 */
class BalanceAndPaymentsDialog(
    parent: JFrame,
    private val session: ViewerSession,
    private val noticeLog: PcPaymentNoticeLog,
    private val gridKey: String = "agni",
    private val ledgerHost: PcTransactionLedgerHost? = null,
    private val guardrailHost: PcSpendGuardrailHost? = null,
    private val onPayTarget: (PcPaymentTarget) -> Unit,
) : JDialog(parent, "L$ Balance & Payments", true) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val balanceLabel = JLabel()
    private val actionStatusLabel = JLabel(" ")
    private val totalsLabel = JLabel(" ")
    private val guardrailSummaryRow: PcSpendGuardrailSummaryRow? = guardrailHost?.let { host ->
        PcSpendGuardrailSummaryRow(
            ownerProvider = { this },
            guardrailHost = host,
            onStatus = { msg -> actionStatusLabel.text = msg },
        )
    }
    private val searchField = PcAccessibleControls.accessibleTextField("Search transactions", columns = 14)
    private val directionCombo = PcAccessibleControls.accessibleComboBox("Transaction direction", PcLedgerDirectionFilter.entries.toTypedArray())
    private val statusCombo = PcAccessibleControls.accessibleComboBox("Transaction status", PcLedgerStatusFilter.entries.toTypedArray())
    private val sentModel = DefaultListModel<String>()
    private val historyModel = DefaultListModel<String>()
    private var sentNotices: List<PcPaymentNotice> = emptyList()
    private var currentFilteredRecords: List<PcLedgerRecord> = emptyList()

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        preferredSize = Dimension(780, 580)
        val root = JPanel(BorderLayout())
        val topContainer = JPanel()
        topContainer.layout = BoxLayout(topContainer, BoxLayout.Y_AXIS)
        val top = JPanel(FlowLayout(FlowLayout.LEFT))
        refreshBalanceLabel()
        top.add(balanceLabel)
        val refresh = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
        refresh.addActionListener {
            runCatching { session.refreshBalance() }
            refreshBalanceLabel()
            refreshLists()
        }
        top.add(refresh)
        val buyButton = JButton(PcStrings.desktop("Buy L$"))
        buyButton.addActionListener {
            val outcome = PcBuyLinden.launch(gridKey)
            actionStatusLabel.text = outcome.statusMessage
        }
        top.add(buyButton)
        topContainer.add(top)
        guardrailSummaryRow?.let { topContainer.add(it) }
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        statusRow.add(actionStatusLabel)
        topContainer.add(statusRow)
        root.add(topContainer, BorderLayout.NORTH)

        val lists = JPanel(GridLayout(2, 1))
        val sentList = JList(sentModel)
        sentList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        fun paySelectedNotice() {
            val notice = sentNotices.getOrNull(sentList.selectedIndex) ?: return
            val id = notice.targetId ?: return
            dispose()
            onPayTarget(
                if (notice.isResident) PcPaymentTarget.Resident(id, notice.targetName)
                else PcPaymentTarget.InWorldObject(id, notice.targetName, ownerId = null),
            )
        }
        val payAgainButton = PcAccessibleControls.accessibleActionButton(
            text = "Pay again",
            accessibleDescription = "Open the payment dialog for the selected recipient",
        ) {
            paySelectedNotice()
        }.apply {
            isEnabled = false
        }
        sentList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                payAgainButton.isEnabled = sentNotices.getOrNull(sentList.selectedIndex)?.targetId != null
            }
        }
        sentList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 2) return
                paySelectedNotice()
            }
        })
        PcAccessibleControls.bindListActivation(
            list = sentList,
            actionKey = "payment-sent-pay-again",
        ) {
            paySelectedNotice()
        }
        val sentPane = JPanel(BorderLayout())
        val sentHeader = JPanel(BorderLayout())
        sentHeader.add(JLabel(PcStrings.desktop("Payments sent this session (Enter, Pay again, or double-click):")), BorderLayout.WEST)
        sentHeader.add(payAgainButton, BorderLayout.EAST)
        sentPane.add(sentHeader, BorderLayout.NORTH)
        sentPane.add(JScrollPane(sentList), BorderLayout.CENTER)
        lists.add(sentPane)

        val historyPane = JPanel(BorderLayout())
        val historyTop = JPanel()
        historyTop.layout = BoxLayout(historyTop, BoxLayout.Y_AXIS)
        val historyHeader = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        historyHeader.add(JLabel(PcStrings.desktop("Transaction ledger (local archive + current session):")))
        historyTop.add(historyHeader)
        val filterBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        filterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Search:"), searchField))
        filterBar.add(searchField)
        filterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Direction:"), directionCombo))
        filterBar.add(directionCombo)
        filterBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Status:"), statusCombo))
        filterBar.add(statusCombo)
        val exportCsvButton = JButton(PcStrings.desktop("Export CSV"))
        exportCsvButton.addActionListener { exportFilteredCsv() }
        filterBar.add(exportCsvButton)
        historyTop.add(filterBar)
        historyPane.add(historyTop, BorderLayout.NORTH)
        historyPane.add(JScrollPane(JList(historyModel)), BorderLayout.CENTER)
        historyPane.add(totalsLabel, BorderLayout.SOUTH)
        lists.add(historyPane)
        root.add(lists, BorderLayout.CENTER)

        val close = JButton(PcStrings.base("common.close"))
        close.addActionListener { dispose() }
        val bottom = JPanel(FlowLayout(FlowLayout.RIGHT))
        bottom.add(close)
        root.add(bottom, BorderLayout.SOUTH)
        contentPane.add(root)
        pack()
        setLocationRelativeTo(parent)

        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = refreshLists()
            override fun removeUpdate(e: DocumentEvent) = refreshLists()
            override fun changedUpdate(e: DocumentEvent) = refreshLists()
        })
        directionCombo.addActionListener { refreshLists() }
        statusCombo.addActionListener { refreshLists() }

        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                guardrailSummaryRow?.disposeBinding()
                scope.cancel()
            }
        })
        refreshLists()
        scope.launch {
            session.balance.collect {
                SwingUtilities.invokeLater { refreshBalanceLabel() }
            }
        }
        scope.launch {
            session.transactionHistory.entries.collect {
                SwingUtilities.invokeLater { refreshLists() }
            }
        }
    }

    private fun refreshBalanceLabel() {
        val b = session.balance.value
        balanceLabel.text = if (b == null) "Current balance: L$ —" else "Current balance: L$ $b"
    }

    private fun allLedgerRecords(): List<PcLedgerRecord> {
        val sessionEntries = session.transactionHistory.entries.value
        return if (ledgerHost != null) {
            ledgerHost.syncFromSession(sessionEntries)
        } else {
            sessionEntries.map { e ->
                PcTransactionLedgerStore.fromHistoryEntry(e, session.nameOf(e.counterpartId))
            }
        }
    }

    private fun exportFilteredCsv() {
        val chooser = JFileChooser()
        val safeKey = PcChatLogStore.sanitizeKey(ledgerHost?.accountKeyNow() ?: gridKey)
        chooser.selectedFile = File("linkpoint-transactions-$safeKey.csv")
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile ?: return
        val ok = ledgerHost?.exportCsv(currentFilteredRecords, file)
            ?: AtomicFiles.writeText(file, PcTransactionLedgerStore.formatCsv(currentFilteredRecords))
        actionStatusLabel.text = if (ok) {
            "Exported ${currentFilteredRecords.size} transaction(s) to ${file.name}."
        } else {
            "Could not write CSV file ${file.name}."
        }
    }

    private fun refreshLists() {
        sentNotices = noticeLog.snapshot()
        sentModel.clear()
        if (sentNotices.isEmpty()) {
            sentModel.addElement("(No payments sent yet this session.)")
        } else {
            for (n in sentNotices) {
                val sign = if (n.direction == PcPaymentDirection.OUTGOING) "-" else "+"
                val status = when (n.status) {
                    PcPaymentStatus.SENT -> "Sent"
                    PcPaymentStatus.CONFIRMED -> "Confirmed"
                    PcPaymentStatus.RECEIVED -> "Received"
                    PcPaymentStatus.FAILED -> "Failed"
                }
                sentModel.addElement("$status $sign L$ ${n.amount} — ${n.targetName}")
            }
        }
        historyModel.clear()
        val allRecords = allLedgerRecords()
        val dir = (directionCombo.selectedItem as? PcLedgerDirectionFilter) ?: PcLedgerDirectionFilter.ALL
        val status = (statusCombo.selectedItem as? PcLedgerStatusFilter) ?: PcLedgerStatusFilter.ALL
        val filtered = PcTransactionLedgerStore.filter(allRecords, searchField.text ?: "", dir, status)
        currentFilteredRecords = filtered
        if (filtered.isEmpty()) {
            historyModel.addElement(
                if (allRecords.isEmpty()) "(No recorded transactions yet.)"
                else "(No transactions match the current filter.)",
            )
        } else {
            for (r in filtered) {
                historyModel.addElement(PcTransactionLedgerStore.formatDisplayLine(r))
            }
        }
        val filteredTotals = PcTransactionLedgerStore.totals(filtered)
        val storedTotals = PcTransactionLedgerStore.totals(allRecords)
        val sessionTotals = session.transactionHistory.totals()
        totalsLabel.text =
            "Showing ${filtered.size}/${allRecords.size} (+L\$${filteredTotals.earned} / -L\$${filteredTotals.spent})  |  " +
                "Session: +L\$${sessionTotals.earned} / -L\$${sessionTotals.spent} (${sessionTotals.count})  |  " +
                "Archive: +L\$${storedTotals.earned} / -L\$${storedTotals.spent} (${storedTotals.count})"
        guardrailSummaryRow?.refresh()
    }
}
