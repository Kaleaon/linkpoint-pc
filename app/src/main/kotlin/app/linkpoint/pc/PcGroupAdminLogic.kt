package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupBanListState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile

/**
 * Pure desktop group-administration policy, ability catalog, role-deletion guards,
 * tier contribution validation, and accounting permission gates.
 *
 * Shared protocol encoding lives in `linkpoint-base` (`GroupPowers`, `GroupStore`,
 * `ViewerSession`); this module holds only desktop UI policy helpers verified offline
 * by `SelfTest.kt`.
 */
data class GroupAbilityDescriptor(
    val mask: Long,
    val label: String,
    val description: String,
)

enum class GroupContributionValidation {
    VALID,
    NEGATIVE,
    EXCEEDS_AVAILABLE,
    INVALID_NUMBER,
}

object PcGroupAdminLogic {

    /**
     * The 12 editable [GroupPowers] abilities surfaced in the Group Inspector Roles editor,
     * matching Android's `GroupAdminPanels.kt` ability list.
     */
    val EDITABLE_ABILITIES: List<GroupAbilityDescriptor> = listOf(
        GroupAbilityDescriptor(
            GroupPowers.MEMBER_INVITE,
            "Invite members",
            "Invite residents to join this group.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.MEMBER_EJECT,
            "Eject members",
            "Eject non-owner members from this group.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.MEMBER_OPTIONS,
            "Change enrollment options",
            "Toggle open enrollment and set membership fee.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_CREATE,
            "Create roles",
            "Create new custom roles in this group.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_DELETE,
            "Delete roles",
            "Delete custom roles (Everyone and Owners are always protected).",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_PROPERTIES,
            "Change role properties",
            "Rename roles and edit their titles and descriptions.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_ASSIGN_MEMBER_LIMITED,
            "Assign members (limited)",
            "Assign members to roles the officer belongs to.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_ASSIGN_MEMBER,
            "Assign members (any role)",
            "Assign members to any non-owner role.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_REMOVE_MEMBER,
            "Remove members from roles",
            "Remove members from custom roles.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.ROLE_CHANGE_ACTIONS,
            "Change role abilities",
            "Grant or revoke abilities on custom roles.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.GROUP_CHANGE_IDENTITY,
            "Edit group identity",
            "Edit group charter, insignia, and directory visibility.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.NOTICES_SEND,
            "Send group notices",
            "Send group notices with optional inventory attachments.",
        ),
    )

    /** Additional moderator/accounting/ban powers displayed in role ability summaries. */
    val EXTENDED_ABILITIES: List<GroupAbilityDescriptor> = listOf(
        GroupAbilityDescriptor(
            GroupPowers.SESSION_MODERATE,
            "Moderate group chat",
            "Mute or unmute text and voice participants in group chat.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.GROUP_BAN_ACCESS,
            "Manage ban list",
            "View, add, and remove residents from the group ban list.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.GP_ACCOUNTING_ACCOUNTABLE,
            "View L$ accounting",
            "Inspect weekly Planning, Details, and Sales L$ ledgers.",
        ),
        GroupAbilityDescriptor(
            GroupPowers.GP_LAND_DEED,
            "Deed land to group",
            "Deed owned land parcels to this group.",
        ),
    )

    /**
     * Returns `true` when [roleId] is a built-in protected role (`Everyone` = `Uuid.ZERO`,
     * or `Owners` = [ownerRoleId]) that must NEVER be deleted.
     */
    fun isProtectedRole(roleId: Uuid, ownerRoleId: Uuid?): Boolean {
        if (roleId == Uuid.ZERO) return true
        if (ownerRoleId != null && ownerRoleId != Uuid.ZERO && roleId == ownerRoleId) return true
        return false
    }

    /** Returns `true` if the local user can delete [roleId]. */
    fun canDeleteRole(roleId: Uuid, ownerRoleId: Uuid?, localPowers: Long): Boolean {
        if (isProtectedRole(roleId, ownerRoleId)) return false
        return GroupPowers.hasPower(localPowers, GroupPowers.ROLE_DELETE)
    }

    /** Returns `true` if the local user can edit role properties or abilities. */
    fun canEditRoles(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.ROLE_PROPERTIES) ||
            GroupPowers.hasPower(localPowers, GroupPowers.ROLE_CHANGE_ACTIONS)

    /** Returns `true` if the local user can create a new custom role. */
    fun canCreateRole(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.ROLE_CREATE)

    /** Returns `true` if the local user can assign or remove member roles. */
    fun canManageMemberRoles(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.ROLE_ASSIGN_MEMBER) ||
            GroupPowers.hasPower(localPowers, GroupPowers.ROLE_ASSIGN_MEMBER_LIMITED) ||
            GroupPowers.hasPower(localPowers, GroupPowers.ROLE_REMOVE_MEMBER)

    /** Returns `true` if the local user can eject group members. */
    fun canEjectMembers(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.MEMBER_EJECT)

    /** Returns `true` if the local user can edit charter/enrollment/identity settings. */
    fun canEditGroupInfo(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.GROUP_CHANGE_IDENTITY) ||
            GroupPowers.hasPower(localPowers, GroupPowers.MEMBER_OPTIONS)

    /** Returns `true` if the local user can manage the group ban list. */
    fun canManageBanList(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.GROUP_BAN_ACCESS)

    /**
     * Gates the Planning, Details, and Sales L$ accounting views on
     * [GroupPowers.GP_ACCOUNTING_ACCOUNTABLE], matching Android `GroupLandAndMoneyTab.kt`.
     */
    fun canViewGroupAccounting(group: GroupInfo?): Boolean =
        group?.hasPower(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE) == true

    fun canViewGroupAccounting(localPowers: Long): Boolean =
        GroupPowers.hasPower(localPowers, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)

    /** Toggle a single ability bit in [currentMask]. */
    fun toggleAbility(currentMask: Long, abilityMask: Long, enabled: Boolean): Long =
        if (enabled) currentMask or abilityMask else currentMask and abilityMask.inv()

    /** Count how many of the 12 editable abilities are set in [powersMask]. */
    fun countEditableAbilities(powersMask: Long): Int =
        EDITABLE_ABILITIES.count { GroupPowers.hasPower(powersMask, it.mask) }

    /**
     * Validate a user-entered personal tier contribution in square meters.
     * [maxAvailableSqm] is optional (null when the viewer has not yet received a cap ceiling).
     */
    fun validateTierContribution(
        rawText: String,
        maxAvailableSqm: Int? = null,
    ): Pair<GroupContributionValidation, Int?> {
        val parsed = rawText.trim().toIntOrNull()
            ?: return GroupContributionValidation.INVALID_NUMBER to null
        if (parsed < 0) return GroupContributionValidation.NEGATIVE to parsed
        if (maxAvailableSqm != null && parsed > maxAvailableSqm) {
            return GroupContributionValidation.EXCEEDS_AVAILABLE to parsed
        }
        return GroupContributionValidation.VALID to parsed
    }

    /** Compute remaining unallocated group land (`totalContribution - totalLandInUse`). */
    fun availableGroupLandSqm(totalContributionSqm: Int, totalLandInUseSqm: Int): Int =
        totalContributionSqm - totalLandInUseSqm

    /** Compute total land contributed by all members from a member list. */
    fun totalContributedSqm(profile: GroupProfile?, memberContributions: List<Int>): Int {
        val sum = memberContributions.sumOf { it.coerceAtLeast(0) }
        return if (profile != null && profile.memberCount >= 0) sum else sum
    }

    /** Honest inline status line for the Bans tab, including OpenSim missing-capability guidance. */
    fun banListStatusMessage(state: GroupBanListState?): String {
        if (state == null) return "Click Refresh to load the group ban list."
        if (state.loading) return "Loading group ban list..."
        if (!state.capAvailable) {
            return "GroupBanList capability is unavailable on this region/grid (common on OpenSim). Ban list management is disabled."
        }
        if (!state.error.isNullOrBlank()) return "Ban list error: ${state.error}"
        return if (state.entries.isEmpty()) {
            "No residents are currently banned from this group."
        } else {
            "${state.entries.size} banned resident(s)."
        }
    }
}
