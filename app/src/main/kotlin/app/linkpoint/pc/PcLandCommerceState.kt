package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import java.text.NumberFormat
import java.util.Locale

/**
 * Pure-Kotlin Buy Land and Sell Land validation and formatting models,
 * mirroring `linkpoint-android` `BuyLandModal.kt`, `SellLandModal.kt`,
 * `ParcelPurchaseValidator`, and `ParcelSaleValidator`.
 *
 * Swing-free so `SelfTest.kt` covers every land commerce rule offline.
 */

data class PcEstateCovenantInfo(
    val estateName: String = "",
    val covenantId: Uuid? = null,
    val covenantTimestamp: Long = 0L,
    val covenantText: String = "",
    val loaded: Boolean = false,
) {
    val hasCovenantText: Boolean get() = covenantText.isNotBlank()
}

enum class PcLandPurchaseOwnership {
    PERSONAL,
    GROUP,
}

sealed class PcParcelPurchaseValidationResult {
    data class Valid(
        val salePrice: Int,
        val forGroup: Boolean,
        val groupId: Uuid?,
    ) : PcParcelPurchaseValidationResult()

    data object NoParcelSelected : PcParcelPurchaseValidationResult()
    data object NotForSale : PcParcelPurchaseValidationResult()
    data object InvalidPrice : PcParcelPurchaseValidationResult()
    data class RestrictedToAnotherBuyer(val authorizedBuyerId: Uuid) : PcParcelPurchaseValidationResult()
    data object BalanceUnavailable : PcParcelPurchaseValidationResult()
    data class InsufficientBalance(val balance: Int, val price: Int) : PcParcelPurchaseValidationResult() {
        val shortfall: Int get() = (price - balance).coerceAtLeast(0)
    }
    data object CovenantNotLoaded : PcParcelPurchaseValidationResult()
    data object CovenantNotAccepted : PcParcelPurchaseValidationResult()
    data object NoEligibleGroupSelected : PcParcelPurchaseValidationResult()
    data class MissingGroupLandDeedPower(val groupName: String) : PcParcelPurchaseValidationResult()
}

object PcParcelPurchaseValidator {
    fun eligibleLandGroups(groups: List<GroupInfo>): List<GroupInfo> =
        groups.filter { it.id != Uuid.ZERO && (it.powers and PcGroupLandPowers.LAND_DEED) != 0L }

    fun validatePurchase(
        parcel: PcParcelSnapshot?,
        selfId: Uuid?,
        currentBalance: Int?,
        covenant: PcEstateCovenantInfo?,
        covenantAccepted: Boolean,
        ownership: PcLandPurchaseOwnership,
        selectedGroup: GroupInfo? = null,
    ): PcParcelPurchaseValidationResult {
        if (parcel == null || parcel.localId < 0) {
            return PcParcelPurchaseValidationResult.NoParcelSelected
        }
        if (!parcel.isForSale) {
            return PcParcelPurchaseValidationResult.NotForSale
        }
        if (parcel.salePrice < 0) {
            return PcParcelPurchaseValidationResult.InvalidPrice
        }
        val restrictedBuyer = parcel.authBuyerId?.takeIf { it != Uuid.ZERO }
        if (restrictedBuyer != null && restrictedBuyer != selfId) {
            return PcParcelPurchaseValidationResult.RestrictedToAnotherBuyer(restrictedBuyer)
        }
        if (parcel.salePrice > 0) {
            if (currentBalance == null) return PcParcelPurchaseValidationResult.BalanceUnavailable
            if (currentBalance < parcel.salePrice) {
                return PcParcelPurchaseValidationResult.InsufficientBalance(currentBalance, parcel.salePrice)
            }
        }
        if (covenant == null || !covenant.loaded) {
            return PcParcelPurchaseValidationResult.CovenantNotLoaded
        }
        if (!covenantAccepted) {
            return PcParcelPurchaseValidationResult.CovenantNotAccepted
        }
        if (ownership == PcLandPurchaseOwnership.GROUP) {
            val group = selectedGroup ?: return PcParcelPurchaseValidationResult.NoEligibleGroupSelected
            if (group.id == Uuid.ZERO) return PcParcelPurchaseValidationResult.NoEligibleGroupSelected
            if ((group.powers and PcGroupLandPowers.LAND_DEED) == 0L) {
                return PcParcelPurchaseValidationResult.MissingGroupLandDeedPower(group.name.ifBlank { group.id.toString() })
            }
            return PcParcelPurchaseValidationResult.Valid(
                salePrice = parcel.salePrice,
                forGroup = true,
                groupId = group.id,
            )
        }
        return PcParcelPurchaseValidationResult.Valid(
            salePrice = parcel.salePrice,
            forGroup = false,
            groupId = null,
        )
    }
}

sealed class PcParcelSaleValidationResult {
    data class Valid(
        val salePrice: Int,
        val authBuyerId: Uuid?,
        val isFreePublicSale: Boolean,
    ) : PcParcelSaleValidationResult()

    data object NoParcelSelected : PcParcelSaleValidationResult()
    data object NotAuthorized : PcParcelSaleValidationResult()
    data object InvalidPrice : PcParcelSaleValidationResult()
    data object MissingAuthorizedBuyer : PcParcelSaleValidationResult()
}

object PcParcelSaleValidator {
    /** Parse a user-entered non-negative L$ sale price (allowing commas/spaces), or null if invalid. */
    fun parseSalePrice(raw: String): Int? {
        val cleaned = raw.trim().replace(",", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        val parsed = cleaned.toIntOrNull() ?: return null
        return parsed.takeIf { it >= 0 }
    }

    /** True when listing a parcel for L$ 0 to Anyone, which triggers an explicit warning. */
    fun isFreeSaleToAnyone(salePrice: Int, authBuyerId: Uuid?): Boolean =
        salePrice == 0 && (authBuyerId == null || authBuyerId == Uuid.ZERO)

    /** Parse a UUID string, returning null when blank, malformed, or zero. */
    fun parseBuyerUuid(raw: String): Uuid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { Uuid.fromString(trimmed) }.getOrNull()?.takeIf { it != Uuid.ZERO }
    }

    fun canSetParcelSale(
        parcel: PcParcelSnapshot,
        selfId: Uuid?,
        groups: List<GroupInfo>,
        isEstateManager: Boolean = false,
    ): Boolean {
        if (isEstateManager) return true
        if (selfId == null || selfId == Uuid.ZERO) return false
        if (!parcel.isGroupOwned && parcel.ownerId == selfId) return true
        if (parcel.isGroupOwned && parcel.groupId != null) {
            val g = groups.firstOrNull { it.id == parcel.groupId } ?: return false
            return (g.powers and PcGroupLandPowers.LAND_SET_SALE_INFO) != 0L
        }
        return false
    }

    fun validateSale(
        parcel: PcParcelSnapshot?,
        selfId: Uuid?,
        groups: List<GroupInfo>,
        forSale: Boolean,
        salePrice: Int?,
        specificBuyer: Boolean = false,
        authBuyerId: Uuid? = null,
        isEstateManager: Boolean = false,
    ): PcParcelSaleValidationResult {
        if (parcel == null || parcel.localId < 0) {
            return PcParcelSaleValidationResult.NoParcelSelected
        }
        if (!canSetParcelSale(parcel, selfId, groups, isEstateManager)) {
            return PcParcelSaleValidationResult.NotAuthorized
        }
        if (!forSale) {
            return PcParcelSaleValidationResult.Valid(
                salePrice = 0,
                authBuyerId = null,
                isFreePublicSale = false,
            )
        }
        if (salePrice == null || salePrice < 0) {
            return PcParcelSaleValidationResult.InvalidPrice
        }
        val normalizedBuyer = authBuyerId?.takeIf { it != Uuid.ZERO }
        if (specificBuyer && normalizedBuyer == null) {
            return PcParcelSaleValidationResult.MissingAuthorizedBuyer
        }
        val effectiveBuyer = if (specificBuyer) normalizedBuyer else null
        return PcParcelSaleValidationResult.Valid(
            salePrice = salePrice,
            authBuyerId = effectiveBuyer,
            isFreePublicSale = isFreeSaleToAnyone(salePrice, effectiveBuyer),
        )
    }
}

object PcLandCommerceDefaults {
    fun formatWholeNumber(value: Int, locale: Locale = Locale.US): String =
        NumberFormat.getIntegerInstance(locale).format(value)

    fun purchaseValidationSummary(
        reason: PcParcelPurchaseValidationResult,
        locale: Locale = Locale.US,
    ): String = when (reason) {
        is PcParcelPurchaseValidationResult.Valid -> ""
        PcParcelPurchaseValidationResult.NoParcelSelected -> "No parcel is currently selected."
        PcParcelPurchaseValidationResult.NotForSale -> "This parcel is not marked for sale."
        PcParcelPurchaseValidationResult.InvalidPrice -> "Parcel sale price is invalid."
        is PcParcelPurchaseValidationResult.RestrictedToAnotherBuyer -> "This parcel is reserved for another buyer."
        PcParcelPurchaseValidationResult.BalanceUnavailable -> "Live L$ balance is currently unavailable."
        is PcParcelPurchaseValidationResult.InsufficientBalance ->
            "Insufficient L$ balance (short by L$${formatWholeNumber(reason.shortfall, locale)})."
        PcParcelPurchaseValidationResult.CovenantNotLoaded -> "Estate covenant has not finished loading."
        PcParcelPurchaseValidationResult.CovenantNotAccepted -> "You must accept the estate covenant before purchasing."
        PcParcelPurchaseValidationResult.NoEligibleGroupSelected -> "Select an eligible group with land-deed powers."
        is PcParcelPurchaseValidationResult.MissingGroupLandDeedPower ->
            "You lack land-deed powers in ${reason.groupName}."
    }

    fun saleValidationSummary(reason: PcParcelSaleValidationResult): String = when (reason) {
        is PcParcelSaleValidationResult.Valid -> ""
        PcParcelSaleValidationResult.NoParcelSelected -> "No parcel is currently selected."
        PcParcelSaleValidationResult.NotAuthorized -> "You are not authorized to set sale terms for this parcel."
        PcParcelSaleValidationResult.InvalidPrice -> "Enter a valid non-negative L$ sale price."
        PcParcelSaleValidationResult.MissingAuthorizedBuyer -> "Enter or select a valid resident UUID for a restricted sale."
    }
}
