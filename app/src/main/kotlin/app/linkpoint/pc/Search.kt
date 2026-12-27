package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.directory.DirSearchStatus
import app.linkpoint.core.directory.DirectoryStore
import app.linkpoint.core.directory.EventCategory
import app.linkpoint.core.directory.EventHit
import app.linkpoint.core.directory.ParcelCategory
import app.linkpoint.core.directory.PlaceHit
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.names.PeopleHit
import app.linkpoint.core.profile.AvatarGroupMembership
import app.linkpoint.core.profile.ClassifiedDetail
import app.linkpoint.core.profile.ClassifiedSummary
import app.linkpoint.core.profile.ProfileFlags
import app.linkpoint.core.profile.ProfilePick
import app.linkpoint.core.profile.ProfilePickDetail
import app.linkpoint.core.scene.AreaHit
import app.linkpoint.core.scene.AreaQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Directory search, profiles/picks, and area search (Firestorm-parity chunk,
 * design §14 U-25 / U-26 / U-51) — pure formatting helpers and the Swing
 * panels over the core's landed [ViewerSession] verbs:
 *
 *  - Directory: [ViewerSession.searchPeople] / `searchPlaces` /
 *    `searchEvents`. A null answer means the grid never replied — the
 *    panels say search is unavailable on this grid, never fake an
 *    empty result (search-screen-spec G10).
 *  - Profiles: [ViewerSession.requestProfile] / `requestPicks` /
 *    `requestPickDetail` / `requestNotes`.
 *  - Area search: [ViewerSession.searchArea] plus the session derender
 *    verbs ([ViewerSession.derender] / `underender` / `isDerendered`).
 *
 * The pure helpers below have no Swing or session dependency and are
 * exercised directly by `--selftest`.
 */

// ---- Directory search lines -------------------------------------------------

/**
 * One people-hit row: the full name, plus the active group title when the
 * reply carried one. The wire's `online` field is obsolete (OpenSim always
 * sends false) — it is never rendered as presence.
 */
fun peopleHitLine(hit: PeopleHit): String {
    val name = hit.fullName.ifBlank { hit.id.toString() }
    return if (hit.group.isBlank()) name else "$name — ${hit.group}"
}

/** One places-hit row: name, sale/auction marker, and the dwell (traffic) figure. */
fun placeHitLine(hit: PlaceHit): String {
    val marker = when {
        hit.auction -> " (auction)"
        hit.forSale -> " (for sale)"
        else -> ""
    }
    return "${hit.name}$marker — dwell ${hit.dwell.toInt()}"
}

/** The maturity word for an event hit's flags (a single rating, not a bit set). */
fun eventMaturityLabel(flags: Int): String = when (flags) {
    app.linkpoint.core.directory.DirEventFlags.PG -> "PG"
    app.linkpoint.core.directory.DirEventFlags.MATURE -> "Mature"
    app.linkpoint.core.directory.DirEventFlags.ADULT -> "Adult"
    else -> "Rating $flags"
}

/** One events-hit row: name, the grid's own start string, and the maturity rating. */
fun eventHitLine(hit: EventHit): String =
    "${hit.name} — ${hit.date} [${eventMaturityLabel(hit.flags)}]"

/**
 * The shell note for a directory reply's status word, or null when the
 * status needs no note. Only the bits the viewer itself surfaces are
 * turned into words; an answered-but-empty page speaks for itself.
 */
fun directoryStatusNote(status: Int): String? = when {
    status and DirSearchStatus.BANNED_WORD != 0 ->
        "The grid flagged a word in this search as banned."
    status and DirSearchStatus.SEARCH_DISABLED != 0 ->
        "Search is disabled on this grid."
    else -> null
}

// ---- Profile text -------------------------------------------------------------

/** The human summary of a profile's flag word: only the bits a viewer renders. */
fun profileFlagsSummary(flags: Long): String {
    val parts = mutableListOf<String>()
    if (flags and ProfileFlags.ONLINE != 0L) parts += "online"
    if (flags and ProfileFlags.IDENTIFIED != 0L) parts += "payment info on file"
    if (flags and ProfileFlags.TRANSACTED != 0L) parts += "has transacted"
    if (flags and ProfileFlags.AGE_VERIFIED != 0L) parts += "age verified"
    if (flags and ProfileFlags.ALLOW_PUBLISH != 0L) parts += "profile published"
    if (flags and ProfileFlags.MATURE_PUBLISH != 0L) parts += "mature publish"
    return parts.joinToString(", ")
}

/**
 * The profile panel's text for one resident: name, account facts, the
 * Second Life about text, the First Life text when present, and the
 * viewer's own notes when fetched. Blank sections are omitted, never
 * padded with placeholder copy.
 */
fun profileText(name: String, profile: AvatarProfile, notes: String?): String {
    val out = StringBuilder()
    out.append(name).append('\n')
    if (profile.bornOn.isNotBlank()) out.append("Resident since ").append(profile.bornOn).append('\n')
    val partner = profile.partnerId
    if (partner != null && partner != Uuid.ZERO) out.append("Partner: ").append(partner).append('\n')
    val flags = profileFlagsSummary(profile.flags)
    if (flags.isNotEmpty()) out.append(flags).append('\n')
    if (profile.profileUrl.isNotBlank()) out.append(profile.profileUrl).append('\n')
    if (profile.about.isNotBlank()) out.append('\n').append(profile.about).append('\n')
    if (profile.flAbout.isNotBlank()) out.append("\nFirst Life:\n").append(profile.flAbout).append('\n')
    if (!notes.isNullOrBlank()) out.append("\nYour notes:\n").append(notes).append('\n')
    return out.toString().trimEnd()
}

/** One pick row: just its name (the detail fetch carries the rest). */
fun pickLine(pick: ProfilePick): String = pick.name.ifBlank { pick.id.toString() }

/**
 * A pick in full: name, region, the region-local position derived from
 * the global coordinates the wire carries, and the description.
 */
fun pickDetailText(detail: ProfilePickDetail): String {
    val out = StringBuilder()
    out.append(detail.name).append('\n')
    if (detail.simName.isNotBlank()) {
        val lx = (detail.posGlobal.x % 256).toInt()
        val ly = (detail.posGlobal.y % 256).toInt()
        val lz = detail.posGlobal.z.toInt()
        out.append(detail.simName).append(" (").append(lx).append(", ").append(ly).append(", ").append(lz).append(")\n")
    }
    if (detail.desc.isNotBlank()) out.append('\n').append(detail.desc).append('\n')
    return out.toString().trimEnd()
}

// ---- Area search ----------------------------------------------------------------

/**
 * One area-search row: the object's name once its properties arrived
 * (else its local id), the owner when known, the distance when known,
 * and a derendered / blacklisted marker driven by the session's
 * derender set and Asset Blacklist.
 */
fun areaHitLine(hit: AreaHit, derendered: Boolean, blacklisted: Boolean = false): String {
    val name = hit.properties?.name?.takeIf { it.isNotBlank() }
        ?: "Object ${hit.obj.localId}"
    val owner = hit.ownerName ?: hit.properties?.ownerId?.toString()
    val out = StringBuilder(name)
    if (owner != null) out.append(" — owner ").append(owner)
    if (hit.distance != null) out.append(" — ").append("%.1f".format(hit.distance)).append(" m")
    if (derendered) out.append(" (derendered)")
    if (blacklisted) out.append(" (blacklisted)")
    return out.toString()
}

/** Display order for area hits: nearest first (unknown distance last), then by display name. */
fun sortedAreaHits(hits: List<AreaHit>): List<AreaHit> =
    hits.sortedWith(
        compareBy<AreaHit> { it.distance ?: Float.MAX_VALUE }
            .thenBy { (it.properties?.name ?: "").lowercase() }
            .thenBy { it.obj.localId },
    )

/** Parse a "within N metres" field: blank or unparseable means no far bound. */
fun parseMaxDistance(text: String): Float? =
    text.trim().toFloatOrNull()?.takeIf { it > 0 }

// ---- Shared panel layout and teleport status helpers ------------------------------

private fun JPanel.installFormAndResultsScaffold(
    rows: List<Pair<String, JComponent>>,
    buttons: List<java.awt.Component>,
    resultList: JList<*>,
    statusLabel: JLabel,
) {
    val form = JPanel(GridBagLayout())
    val rowInsets = Insets(3, 6, 3, 6)
    rows.forEachIndexed { y, (label, field) ->
        PcAccessibleControls.accessibleFormRow(form, y, label, field, insets = rowInsets)
    }
    val buttonBar = JPanel(FlowLayout(FlowLayout.LEFT))
    buttons.forEach { buttonBar.add(it) }
    val north = JPanel(BorderLayout())
    north.add(form, BorderLayout.CENTER)
    north.add(buttonBar, BorderLayout.SOUTH)
    add(north, BorderLayout.NORTH)
    resultList.selectionMode = ListSelectionModel.SINGLE_SELECTION
    add(JScrollPane(resultList), BorderLayout.CENTER)
    add(statusLabel, BorderLayout.SOUTH)
}

internal fun applyTeleportResolution(
    resolution: TeleportResolution,
    statusLabel: JLabel,
    onStatus: (String) -> Unit,
) {
    val msg = resolution.toStatusMessage()
    statusLabel.text = msg
    onStatus(msg)
}

// ---- Directory search panel -------------------------------------------------------

/** One land-sale hit row: parcel name, sale/auction marker, price in L$, and area in m². */
fun landSaleHitLine(hit: LandSaleHit): String {
    val tag = when {
        hit.auction -> " [Auction]"
        hit.forSale -> " [For Sale]"
        else -> ""
    }
    return "${hit.name.ifBlank { hit.parcelId.toString() }}$tag — L$${hit.salePrice} · ${hit.actualArea} m²"
}

/** One group directory hit row: group name and member count. */
fun groupDirHitLine(hit: GroupDirHit): String =
    "${hit.name.ifBlank { hit.groupId.toString() }} — ${hit.members} members"

/** One classified directory hit row: title and listing fee. */
fun classifiedDirHitLine(hit: ClassifiedDirHit): String =
    "${hit.name.ifBlank { hit.classifiedId.toString() }} — L$${hit.priceForListing}"

/** Format a [ParcelInfoDetail] for the desktop detail inspector pane. */
fun parcelDetailText(detail: ParcelInfoDetail): String = buildString {
    appendLine(detail.name.ifBlank { detail.parcelId.toString() })
    val loc = detail.toTeleportLocation()
    if (loc != null) {
        appendLine("Region: ${loc.region} (${loc.clampedX}, ${loc.clampedY}, ${loc.clampedZ}) [${detail.maturityLabel()}]")
    } else if (detail.simName.isNotBlank()) {
        appendLine("Region: ${detail.simName} [${detail.maturityLabel()}]")
    }
    appendLine("Area: ${detail.actualArea} m² · Traffic (dwell): ${detail.dwell.toInt()}")
    if (detail.salePrice > 0) appendLine("For sale: L$${detail.salePrice}")
    if (detail.auctionId > 0) appendLine("Auction ID: ${detail.auctionId}")
    if (detail.description.isNotBlank()) {
        appendLine()
        append(detail.description.trim())
    }
}.trimEnd()

/** Format an [EventInfoDetail] for the desktop detail inspector pane. */
fun eventDetailText(detail: EventInfoDetail): String = buildString {
    appendLine(detail.name.ifBlank { "Event ${detail.eventId}" })
    if (detail.category.isNotBlank()) appendLine("Category: ${detail.category}")
    if (detail.date.isNotBlank()) appendLine("Starts: ${detail.date} (${detail.durationMinutes} min)")
    if (detail.creator.isNotBlank()) appendLine("Host: ${detail.creator}")
    if (detail.coverCharge) appendLine("Cover: L$${detail.coverAmount}")
    val loc = detail.toTeleportLocation()
    if (loc != null) {
        appendLine("Location: ${loc.region} (${loc.clampedX}, ${loc.clampedY}, ${loc.clampedZ}) [${detail.maturityLabel()}]")
    }
    if (detail.description.isNotBlank()) {
        appendLine()
        append(detail.description.trim())
    }
}.trimEnd()

/** Format a [GroupProfile] for the desktop detail inspector pane. */
fun groupProfileDetailText(profile: GroupProfile): String = buildString {
    appendLine(profile.name.ifBlank { profile.id.toString() })
    appendLine("Members: ${profile.memberCount} · Roles: ${profile.roleCount}")
    val enroll = if (profile.openEnrollment) "Open enrollment" else "Invite only"
    val fee = if (profile.membershipFee > 0) "L$${profile.membershipFee} join fee" else "Free to join"
    appendLine("$enroll · $fee")
    if (profile.charter.isNotBlank()) {
        appendLine()
        append(profile.charter.trim())
    }
}.trimEnd()

/** Format a [ClassifiedDetail] for the desktop detail inspector pane. */
fun classifiedDetailText(detail: ClassifiedDetail): String = buildString {
    appendLine(detail.name.ifBlank { detail.classifiedId.toString() })
    if (detail.parcelName.isNotBlank()) appendLine("Parcel: ${detail.parcelName}")
    if (detail.simName.isNotBlank()) {
        val (lx, ly, lz) = PcDirectoryFilters.localCoordsFromGlobal(
            detail.posGlobal.x,
            detail.posGlobal.y,
            detail.posGlobal.z,
        )
        appendLine("Location: ${detail.simName} ($lx, $ly, $lz)")
    }
    if (detail.priceForListing > 0) appendLine("Listing fee: L$${detail.priceForListing}")
    if (detail.desc.isNotBlank()) {
        appendLine()
        append(detail.desc.trim())
    }
}.trimEnd()

/**
 * Six-tab desktop Grid Search panel (U-25 / Android `GridSearchScreen` parity):
 * - Tabs: Places, Land Sales, Events, Groups, People, Classifieds.
 * - Collapsible per-tab filter controls respecting [accountMaturityLimit].
 * - Paged results list + right-hand detail inspector pane with 8,000 ms timeout.
 * - Explicit Teleport, Join Group (with non-zero fee confirmation), and View Profile actions.
 * - Never fakes an empty result when the grid fails to answer (`null` -> unavailable notice).
 */
class SearchPanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
    private val onTeleportPlace: ((PlaceHit) -> TeleportResolution)? = null,
    private val onTeleportEvent: ((EventHit) -> TeleportResolution)? = null,
    private val dirClient: PcDirectoryAndPlacesClient = PcDirectoryAndPlacesClient(session),
    private val accountMaturityLimit: AccountMaturityLimit = AccountMaturityLimit.MODERATE,
    private val onTeleportLocation: ((TeleportLocation) -> TeleportResolution)? = null,
    private val onShowProfile: (Uuid) -> Unit = {},
) : JPanel(BorderLayout(0, 6)) {

    private data class ParcelCategoryChoice(val label: String, val wireId: Int) {
        override fun toString(): String = label
    }

    private data class EventCategoryChoice(val label: String, val wireId: Int) {
        override fun toString(): String = label
    }

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var inspectJob: Job? = null

    private val categoryTabs = JTabbedPane()

    val tabCountForTest: Int get() = categoryTabs.tabCount
    val tabTitlesForTest: List<String> get() = (0 until categoryTabs.tabCount).map { categoryTabs.getTitleAt(it) }
    val moderateCheckEnabledForTest: Boolean get() = moderateCheck.isEnabled
    val adultCheckEnabledForTest: Boolean get() = adultCheck.isEnabled
    private val queryField = PcAccessibleControls.accessibleTextField("Search query", columns = 22)
    private val searchButton = JButton(PcStrings.base("common.search"))
    private val toggleFiltersButton = JButton(PcStrings.desktop("Filters ▾"))
    private val prevPageButton = JButton(PcStrings.desktop("Prev page"))
    private val nextPageButton = JButton(PcStrings.desktop("Next page"))
    private val resultCountLabel = JLabel(PcStrings.desktop("0 results"))

    // Collapsible filter controls
    private val filterContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createTitledBorder(PcStrings.desktop("Filters")),
            BorderFactory.createEmptyBorder(2, 6, 4, 6),
        )
        isVisible = false
    }
    private val pgCheck = JCheckBox(PcStrings.desktop("General"), true)
    private val moderateCheck = JCheckBox(PcStrings.desktop("Moderate"), accountMaturityLimit.allowsModerate).apply {
        isEnabled = accountMaturityLimit.allowsModerate
        if (!isEnabled) toolTipText = PcStrings.desktop("Moderate search is disabled by your account maturity limit.")
    }
    private val adultCheck = JCheckBox(PcStrings.desktop("Adult"), accountMaturityLimit.allowsAdult).apply {
        isEnabled = accountMaturityLimit.allowsAdult
        if (!isEnabled) toolTipText = PcStrings.desktop("Adult search is disabled by your account maturity limit.")
    }

    // Places filters
    private val placesFilterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
    private val placeCategoryCombo = JComboBox(
        arrayOf(
            ParcelCategoryChoice("Any Category", ParcelCategory.ANY),
            ParcelCategoryChoice("Linden Location", ParcelCategory.LINDEN),
            ParcelCategoryChoice("Arts & Culture", ParcelCategory.ARTS),
            ParcelCategoryChoice("Business", ParcelCategory.BUSINESS),
            ParcelCategoryChoice("Educational", ParcelCategory.EDUCATIONAL),
            ParcelCategoryChoice("Gaming", ParcelCategory.GAMING),
            ParcelCategoryChoice("Hangout", ParcelCategory.HANGOUT),
            ParcelCategoryChoice("Newcomer Friendly", ParcelCategory.NEWCOMER),
            ParcelCategoryChoice("Parks & Nature", ParcelCategory.PARK),
            ParcelCategoryChoice("Residential", ParcelCategory.RESIDENTIAL),
            ParcelCategoryChoice("Shopping", ParcelCategory.SHOPPING),
            ParcelCategoryChoice("Stage / Live", ParcelCategory.STAGE),
            ParcelCategoryChoice("Adult", ParcelCategory.ADULT),
            ParcelCategoryChoice("Other", ParcelCategory.OTHER),
        ),
    )
    private val placeRegionField = PcAccessibleControls.accessibleTextField("Region filter", columns = 12)
    private val placeSortCombo = JComboBox(arrayOf("Traffic (Dwell)", "Name"))

    // Land Sales filters
    private val landFilterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
    private val landTypeCombo = JComboBox(LandSearchType.entries.map { it.label }.toTypedArray())
    private val landMaxPriceField = PcAccessibleControls.accessibleTextField("Max price L$", columns = 7)
    private val landMinAreaField = PcAccessibleControls.accessibleTextField("Min area m²", columns = 7)
    private val landSortCombo = JComboBox(LandSortOrder.entries.map { it.label }.toTypedArray())
    private val landSortAscCheck = JCheckBox(PcStrings.desktop("Ascending"), true)

    // Events filters
    private val eventsFilterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
    private val eventCategoryCombo = JComboBox(
        arrayOf(
            EventCategoryChoice("All Categories", EventCategory.ALL),
            EventCategoryChoice("Discussion", EventCategory.DISCUSSION),
            EventCategoryChoice("Sports", EventCategory.SPORTS),
            EventCategoryChoice("Live Music", EventCategory.LIVE_MUSIC),
            EventCategoryChoice("Commercial", EventCategory.COMMERCIAL),
            EventCategoryChoice("Nightlife", EventCategory.NIGHTLIFE),
            EventCategoryChoice("Games / Contests", EventCategory.GAMES),
            EventCategoryChoice("Pageants", EventCategory.PAGEANTS),
            EventCategoryChoice("Education", EventCategory.EDUCATION),
            EventCategoryChoice("Arts & Culture", EventCategory.ARTS),
            EventCategoryChoice("Charity / Support", EventCategory.CHARITY),
            EventCategoryChoice("Miscellaneous", EventCategory.MISCELLANEOUS),
        ),
    )
    private val eventDateModeCombo = JComboBox(EventDateMode.entries.map { it.label }.toTypedArray())
    private val eventPrevDayButton = JButton(PcStrings.desktop("-1 day"))
    private val eventTodayButton = JButton(PcStrings.desktop("Today"))
    private val eventNextDayButton = JButton(PcStrings.desktop("+1 day"))
    private val eventDayOffsetLabel = JLabel(PcStrings.desktop("Upcoming"))
    private var eventDayOffset = 0

    // Classifieds filters
    private val classifiedsFilterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
    private val classifiedCategoryCombo = JComboBox(ClassifiedCategory.entries.map { it.label }.toTypedArray())

    // Results & Inspector split
    private val resultModel = DefaultListModel<String>()
    private val resultList = JList(resultModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val inspectorArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        text = PcStrings.desktop("Select a search result to inspect details.")
    }
    private val teleportButton = JButton(PcStrings.base("screen.teleport")).apply { isEnabled = false }
    private val joinGroupButton = JButton(PcStrings.desktop("Join Group")).apply { isEnabled = false }
    private val profileButton = JButton(PcStrings.desktop("View profile")).apply { isEnabled = false }
    private val statusLabel = JLabel(PcStrings.desktop("Search the grid directory."))

    private var activeTab: GridSearchTab = GridSearchTab.PLACES
    private var placeHits: List<PlaceHit> = emptyList()
    private var landHits: List<LandSaleHit> = emptyList()
    private var eventHits: List<EventHit> = emptyList()
    private var groupHits: List<GroupDirHit> = emptyList()
    private var peopleHits: List<PeopleHit> = emptyList()
    private var classifiedHits: List<ClassifiedDirHit> = emptyList()

    private var inspectedTeleportTarget: TeleportLocation? = null
    private var inspectedGroupProfile: GroupProfile? = null
    private var inspectedGroupHit: GroupDirHit? = null
    private var queryStart = 0
    private var searching = false

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        for (tab in GridSearchTab.entries) {
            categoryTabs.addTab(PcStrings.desktop(tab.label), JPanel())
        }
        categoryTabs.preferredSize = Dimension(640, 28)

        val queryBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        queryBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Search:"), queryField))
        queryBar.add(queryField)
        queryBar.add(searchButton)
        queryBar.add(toggleFiltersButton)
        queryBar.add(resultCountLabel)

        val maturityRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        maturityRow.add(JLabel(PcStrings.desktop("Maturity:")))
        maturityRow.add(pgCheck)
        maturityRow.add(moderateCheck)
        maturityRow.add(adultCheck)
        filterContainer.add(maturityRow)

        placesFilterRow.add(JLabel(PcStrings.desktop("Category:")))
        placesFilterRow.add(placeCategoryCombo)
        placesFilterRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Region:"), placeRegionField))
        placesFilterRow.add(placeRegionField)
        placesFilterRow.add(JLabel(PcStrings.desktop("Sort:")))
        placesFilterRow.add(placeSortCombo)
        filterContainer.add(placesFilterRow)

        landFilterRow.add(JLabel(PcStrings.desktop("Type:")))
        landFilterRow.add(landTypeCombo)
        landFilterRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Max L$:"), landMaxPriceField))
        landFilterRow.add(landMaxPriceField)
        landFilterRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Min m²:"), landMinAreaField))
        landFilterRow.add(landMinAreaField)
        landFilterRow.add(JLabel(PcStrings.desktop("Sort:")))
        landFilterRow.add(landSortCombo)
        landFilterRow.add(landSortAscCheck)
        filterContainer.add(landFilterRow)

        eventsFilterRow.add(JLabel(PcStrings.desktop("Category:")))
        eventsFilterRow.add(eventCategoryCombo)
        eventsFilterRow.add(JLabel(PcStrings.desktop("When:")))
        eventsFilterRow.add(eventDateModeCombo)
        eventsFilterRow.add(eventPrevDayButton)
        eventsFilterRow.add(eventTodayButton)
        eventsFilterRow.add(eventNextDayButton)
        eventsFilterRow.add(eventDayOffsetLabel)
        filterContainer.add(eventsFilterRow)

        classifiedsFilterRow.add(JLabel(PcStrings.desktop("Category:")))
        classifiedsFilterRow.add(classifiedCategoryCombo)
        filterContainer.add(classifiedsFilterRow)

        val north = JPanel()
        north.layout = BoxLayout(north, BoxLayout.Y_AXIS)
        categoryTabs.alignmentX = LEFT_ALIGNMENT
        queryBar.alignmentX = LEFT_ALIGNMENT
        filterContainer.alignmentX = LEFT_ALIGNMENT
        north.add(categoryTabs)
        north.add(queryBar)
        north.add(filterContainer)
        add(north, BorderLayout.NORTH)

        val leftPane = JPanel(BorderLayout(0, 4))
        leftPane.add(JScrollPane(resultList), BorderLayout.CENTER)
        val pagingBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        prevPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        pagingBar.add(prevPageButton)
        pagingBar.add(nextPageButton)
        leftPane.add(pagingBar, BorderLayout.SOUTH)

        val rightPane = JPanel(BorderLayout(0, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Details"))
        rightPane.add(JScrollPane(inspectorArea), BorderLayout.CENTER)
        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actionBar.add(teleportButton)
        actionBar.add(joinGroupButton)
        actionBar.add(profileButton)
        rightPane.add(actionBar, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.resizeWeight = 0.52
        split.dividerLocation = 340
        add(split, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        // Wire events
        categoryTabs.addChangeListener {
            val idx = categoryTabs.selectedIndex
            activeTab = GridSearchTab.entries.getOrElse(idx) { GridSearchTab.PLACES }
            updateFilterVisibility()
            clearResultsForTabSwitch()
        }
        toggleFiltersButton.addActionListener {
            filterContainer.isVisible = !filterContainer.isVisible
            toggleFiltersButton.text = if (filterContainer.isVisible) {
                PcStrings.desktop("Filters ▴")
            } else {
                PcStrings.desktop("Filters ▾")
            }
            revalidate()
            repaint()
        }
        eventDateModeCombo.addActionListener { updateEventDateControls() }
        eventPrevDayButton.addActionListener {
            eventDayOffset = (eventDayOffset - 1).coerceAtLeast(-30)
            updateEventDateControls()
        }
        eventTodayButton.addActionListener {
            eventDayOffset = 0
            updateEventDateControls()
        }
        eventNextDayButton.addActionListener {
            eventDayOffset = (eventDayOffset + 1).coerceAtMost(365)
            updateEventDateControls()
        }

        searchButton.addActionListener { runSearch(pageDelta = 0) }
        queryField.addActionListener { runSearch(pageDelta = 0) }
        prevPageButton.addActionListener { runSearch(pageDelta = -DirectoryStore.PAGE_SIZE) }
        nextPageButton.addActionListener { runSearch(pageDelta = DirectoryStore.PAGE_SIZE) }

        resultList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) inspectSelectedResult()
        }
        profileButton.addActionListener {
            val hit = peopleHits.getOrNull(resultList.selectedIndex) ?: return@addActionListener
            onShowProfile(hit.id)
        }
        teleportButton.addActionListener { teleportSelectedResult() }
        joinGroupButton.addActionListener { confirmAndJoinSelectedGroup() }

        updateFilterVisibility()
        updateEventDateControls()
    }

    /** Expose active tab count for verification. */
    fun tabCount(): Int = categoryTabs.tabCount

    /** Programmatically select a search tab. */
    fun selectTab(tab: GridSearchTab) {
        categoryTabs.selectedIndex = tab.ordinal
    }

    private fun updateFilterVisibility() {
        placesFilterRow.isVisible = activeTab == GridSearchTab.PLACES
        landFilterRow.isVisible = activeTab == GridSearchTab.LAND_SALES
        eventsFilterRow.isVisible = activeTab == GridSearchTab.EVENTS
        classifiedsFilterRow.isVisible = activeTab == GridSearchTab.CLASSIFIEDS
        val showMaturity = activeTab != GridSearchTab.PEOPLE
        pgCheck.isVisible = showMaturity
        moderateCheck.isVisible = showMaturity
        adultCheck.isVisible = showMaturity
        queryField.isEnabled = activeTab != GridSearchTab.LAND_SALES
        revalidate()
        repaint()
    }

    private fun updateEventDateControls() {
        val byDate = eventDateModeCombo.selectedIndex == EventDateMode.BY_DATE.ordinal
        eventPrevDayButton.isEnabled = byDate
        eventTodayButton.isEnabled = byDate
        eventNextDayButton.isEnabled = byDate
        eventDayOffsetLabel.text = if (!byDate) {
            PcStrings.desktop("Upcoming")
        } else {
            when {
                eventDayOffset == 0 -> PcStrings.desktop("Today (SLT)")
                eventDayOffset > 0 -> PcStrings.desktop("+$eventDayOffset day(s)")
                else -> PcStrings.desktop("$eventDayOffset day(s)")
            }
        }
    }

    private fun clearResultsForTabSwitch() {
        inspectJob?.cancel()
        resultModel.clear()
        placeHits = emptyList()
        landHits = emptyList()
        eventHits = emptyList()
        groupHits = emptyList()
        peopleHits = emptyList()
        classifiedHits = emptyList()
        inspectedTeleportTarget = null
        inspectedGroupProfile = null
        inspectedGroupHit = null
        queryStart = 0
        prevPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        teleportButton.isEnabled = false
        joinGroupButton.isEnabled = false
        profileButton.isEnabled = false
        resultCountLabel.text = PcStrings.desktop("0 results")
        inspectorArea.text = PcStrings.desktop("Select a search result to inspect details.")
    }

    private fun runSearch(pageDelta: Int) {
        if (searching) return
        val tab = activeTab
        val text = queryField.text.trim()
        if ((tab == GridSearchTab.PEOPLE || tab == GridSearchTab.GROUPS) && text.isEmpty()) {
            statusLabel.text = PcStrings.desktop("Type a name to search.")
            return
        }
        val nextStart = if (pageDelta == 0) 0 else (queryStart + pageDelta).coerceAtLeast(0)
        queryStart = nextStart
        searching = true
        searchButton.isEnabled = false
        prevPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        teleportButton.isEnabled = false
        joinGroupButton.isEnabled = false
        profileButton.isEnabled = false
        inspectedTeleportTarget = null
        inspectedGroupProfile = null
        inspectedGroupHit = null
        statusLabel.text = PcStrings.desktop("Searching…")

        val includePg = pgCheck.isSelected
        val includeModerate = moderateCheck.isSelected
        val includeAdult = adultCheck.isSelected

        panelScope.launch {
            try {
                when (tab) {
                    GridSearchTab.PLACES -> {
                        val cat = (placeCategoryCombo.selectedItem as? ParcelCategoryChoice)?.wireId ?: ParcelCategory.ANY
                        val sortByDwell = placeSortCombo.selectedIndex == 0
                        val flags = PcDirectoryFilters.encodePlacesFlags(
                            includePg,
                            includeModerate,
                            includeAdult,
                            accountMaturityLimit,
                            sortByDwell,
                        )
                        val simFilter = placeRegionField.text.trim()
                        val page = dirClient.searchPlaces(text, nextStart, cat, flags, simFilter)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("places")
                            } else {
                                placeHits = page.hits
                                populateList(page.hits.map { placeHitLine(it) }, page.hasMore, nextStart, "places", page.status)
                            }
                        }
                    }
                    GridSearchTab.LAND_SALES -> {
                        val landType = LandSearchType.entries.getOrElse(landTypeCombo.selectedIndex) { LandSearchType.ALL }
                        val sortOrder = LandSortOrder.entries.getOrElse(landSortCombo.selectedIndex) { LandSortOrder.PRICE }
                        val maxPrice = landMaxPriceField.text.trim().toIntOrNull()?.takeIf { it > 0 }
                        val minArea = landMinAreaField.text.trim().toIntOrNull()?.takeIf { it > 0 }
                        val flags = PcDirectoryFilters.encodeLandFlags(
                            includePg,
                            includeModerate,
                            includeAdult,
                            accountMaturityLimit,
                            sortOrder,
                            landSortAscCheck.isSelected,
                            maxPrice,
                            minArea,
                        )
                        val page = dirClient.searchLandSales(
                            queryStart = nextStart,
                            flags = flags,
                            searchType = landType.wireMask,
                            maxPrice = maxPrice ?: 0,
                            minArea = minArea ?: 0,
                        )
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("land sales")
                            } else {
                                landHits = page.hits
                                populateList(page.hits.map { landSaleHitLine(it) }, page.hasMore, nextStart, "land parcels", page.status)
                            }
                        }
                    }
                    GridSearchTab.EVENTS -> {
                        val cat = (eventCategoryCombo.selectedItem as? EventCategoryChoice)?.wireId ?: EventCategory.ALL
                        val mode = EventDateMode.entries.getOrElse(eventDateModeCombo.selectedIndex) { EventDateMode.UPCOMING }
                        val dayToken = PcDirectoryFilters.encodeEventDayToken(mode, eventDayOffset)
                        val flags = PcDirectoryFilters.encodeEventsFlags(
                            includePg,
                            includeModerate,
                            includeAdult,
                            accountMaturityLimit,
                        )
                        val page = dirClient.searchEvents(text, nextStart, dayToken, cat, flags)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("events")
                            } else {
                                eventHits = page.hits
                                populateList(page.hits.map { eventHitLine(it) }, page.hasMore, nextStart, "events", page.status)
                            }
                        }
                    }
                    GridSearchTab.GROUPS -> {
                        val flags = PcDirectoryFilters.encodeGroupsFlags(
                            includePg,
                            includeModerate,
                            includeAdult,
                            accountMaturityLimit,
                        )
                        val page = dirClient.searchGroups(text, nextStart, flags)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("groups")
                            } else {
                                groupHits = page.hits
                                populateList(page.hits.map { groupDirHitLine(it) }, page.hasMore, nextStart, "groups", page.status)
                            }
                        }
                    }
                    GridSearchTab.PEOPLE -> {
                        val hits = dirClient.searchPeople(text, nextStart)
                        SwingUtilities.invokeLater {
                            if (hits == null) {
                                showUnavailable("people")
                            } else {
                                peopleHits = hits
                                val hasMore = hits.size > DirectoryStore.PAGE_SIZE
                                populateList(hits.map { peopleHitLine(it) }, hasMore, nextStart, "residents", 0)
                            }
                        }
                    }
                    GridSearchTab.CLASSIFIEDS -> {
                        val cat = ClassifiedCategory.entries.getOrElse(classifiedCategoryCombo.selectedIndex) { ClassifiedCategory.ANY }
                        val flags = PcDirectoryFilters.encodeClassifiedFlags(
                            includePg,
                            includeModerate,
                            includeAdult,
                            accountMaturityLimit,
                        )
                        val page = dirClient.searchClassifieds(text, nextStart, cat.wireId, flags)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("classifieds")
                            } else {
                                classifiedHits = page.hits
                                populateList(page.hits.map { classifiedDirHitLine(it) }, page.hasMore, nextStart, "classifieds", page.status)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Search failed: ${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                SwingUtilities.invokeLater {
                    searching = false
                    searchButton.isEnabled = true
                }
            }
        }
    }

    private fun populateList(rows: List<String>, hasMore: Boolean, start: Int, noun: String, status: Int) {
        resultModel.clear()
        rows.forEach { resultModel.addElement(it) }
        prevPageButton.isEnabled = start > 0
        nextPageButton.isEnabled = hasMore
        resultCountLabel.text = "${rows.size} $noun"
        val note = directoryStatusNote(status)
        statusLabel.text = when {
            rows.isEmpty() -> "No $noun matched your search."
            start > 0 -> "${rows.size} $noun (page from $start)."
            else -> "${rows.size} $noun found."
        } + (note?.let { " $it" } ?: "")
        inspectorArea.text = PcStrings.desktop("Select a search result to inspect details.")
    }

    private fun inspectSelectedResult() {
        inspectJob?.cancel()
        inspectedTeleportTarget = null
        inspectedGroupProfile = null
        inspectedGroupHit = null
        teleportButton.isEnabled = false
        joinGroupButton.isEnabled = false
        profileButton.isEnabled = false

        val idx = resultList.selectedIndex
        if (idx < 0) return

        when (activeTab) {
            GridSearchTab.PLACES -> {
                val hit = placeHits.getOrNull(idx) ?: return
                inspectorArea.text = "Loading parcel details for ${hit.name}…"
                inspectJob = panelScope.launch {
                    val detail = dirClient.requestParcelInfo(hit.parcelId)
                    SwingUtilities.invokeLater {
                        if (detail == null) {
                            inspectorArea.text = "${placeHitLine(hit)}\n\nParcel details timed out (8 s) or unavailable on this grid."
                            teleportButton.isEnabled = onTeleportPlace != null
                        } else {
                            inspectedTeleportTarget = detail.toTeleportLocation()
                            inspectorArea.text = parcelDetailText(detail)
                            inspectorArea.caretPosition = 0
                            teleportButton.isEnabled = inspectedTeleportTarget != null || onTeleportPlace != null
                        }
                    }
                }
            }
            GridSearchTab.LAND_SALES -> {
                val hit = landHits.getOrNull(idx) ?: return
                inspectorArea.text = "Loading land parcel details for ${hit.name}…"
                inspectJob = panelScope.launch {
                    val detail = dirClient.requestParcelInfo(hit.parcelId)
                    SwingUtilities.invokeLater {
                        if (detail == null) {
                            inspectorArea.text = "${landSaleHitLine(hit)}\n\nParcel details timed out (8 s) or unavailable on this grid."
                            teleportButton.isEnabled = false
                        } else {
                            inspectedTeleportTarget = detail.toTeleportLocation()
                            inspectorArea.text = parcelDetailText(detail)
                            inspectorArea.caretPosition = 0
                            teleportButton.isEnabled = inspectedTeleportTarget != null
                        }
                    }
                }
            }
            GridSearchTab.EVENTS -> {
                val hit = eventHits.getOrNull(idx) ?: return
                inspectorArea.text = "Loading event details for ${hit.name}…"
                inspectJob = panelScope.launch {
                    val detail = dirClient.requestEventInfo(hit.eventId)
                    SwingUtilities.invokeLater {
                        if (detail == null) {
                            inspectorArea.text = "${eventHitLine(hit)}\n\nEvent details timed out (8 s) or unavailable on this grid."
                            teleportButton.isEnabled = onTeleportEvent != null
                        } else {
                            inspectedTeleportTarget = detail.toTeleportLocation()
                            inspectorArea.text = eventDetailText(detail)
                            inspectorArea.caretPosition = 0
                            teleportButton.isEnabled = inspectedTeleportTarget != null || onTeleportEvent != null
                        }
                    }
                }
            }
            GridSearchTab.GROUPS -> {
                val hit = groupHits.getOrNull(idx) ?: return
                inspectedGroupHit = hit
                inspectorArea.text = "Loading group profile for ${hit.name}…"
                joinGroupButton.isEnabled = true
                inspectJob = panelScope.launch {
                    val profile = dirClient.requestGroupProfile(hit.groupId)
                    SwingUtilities.invokeLater {
                        inspectedGroupProfile = profile
                        if (profile == null) {
                            inspectorArea.text = "${groupDirHitLine(hit)}\n\nGroup profile timed out (8 s) or unavailable."
                        } else {
                            inspectorArea.text = groupProfileDetailText(profile)
                            inspectorArea.caretPosition = 0
                            joinGroupButton.isEnabled = profile.openEnrollment
                        }
                    }
                }
            }
            GridSearchTab.PEOPLE -> {
                val hit = peopleHits.getOrNull(idx) ?: return
                inspectorArea.text = buildString {
                    appendLine(hit.fullName.ifBlank { hit.id.toString() })
                    appendLine("UUID: ${hit.id}")
                    if (hit.group.isNotBlank()) appendLine("Active group: ${hit.group}")
                }.trimEnd()
                inspectorArea.caretPosition = 0
                profileButton.isEnabled = true
            }
            GridSearchTab.CLASSIFIEDS -> {
                val hit = classifiedHits.getOrNull(idx) ?: return
                inspectorArea.text = "Loading classified details for ${hit.name}…"
                inspectJob = panelScope.launch {
                    val detail = dirClient.requestClassifiedDetail(hit.classifiedId)
                    SwingUtilities.invokeLater {
                        if (detail == null) {
                            inspectorArea.text = "${classifiedDirHitLine(hit)}\n\nClassified details timed out (8 s) or unavailable."
                            teleportButton.isEnabled = false
                        } else {
                            val sim = detail.simName.trim()
                            inspectedTeleportTarget = if (sim.isNotEmpty()) {
                                val (lx, ly, lz) = PcDirectoryFilters.localCoordsFromGlobal(
                                    detail.posGlobal.x,
                                    detail.posGlobal.y,
                                    detail.posGlobal.z,
                                )
                                TeleportLocation(sim, lx, ly, lz, label = detail.name.trim())
                            } else {
                                null
                            }
                            inspectorArea.text = classifiedDetailText(detail)
                            inspectorArea.caretPosition = 0
                            teleportButton.isEnabled = inspectedTeleportTarget != null
                        }
                    }
                }
            }
        }
    }

    private fun teleportSelectedResult() {
        val target = inspectedTeleportTarget
        if (target != null && onTeleportLocation != null) {
            applyTeleportResolution(onTeleportLocation.invoke(target), statusLabel, onStatus)
            return
        }
        val idx = resultList.selectedIndex
        val resolution = when (activeTab) {
            GridSearchTab.PLACES -> {
                val hit = placeHits.getOrNull(idx) ?: return
                onTeleportPlace?.invoke(hit) ?: DefaultTeleportDestinationResolver.resolvePlace(hit)
            }
            GridSearchTab.EVENTS -> {
                val hit = eventHits.getOrNull(idx) ?: return
                onTeleportEvent?.invoke(hit) ?: DefaultTeleportDestinationResolver.resolveEvent(hit)
            }
            else -> return
        }
        applyTeleportResolution(resolution, statusLabel, onStatus)
    }

    private fun confirmAndJoinSelectedGroup() {
        val hit = inspectedGroupHit ?: return
        val profile = inspectedGroupProfile
        val fee = profile?.membershipFee ?: 0
        val label = profile?.name?.ifBlank { null } ?: hit.name.ifBlank { hit.groupId.toString() }
        if (fee > 0) {
            val choice = JOptionPane.showConfirmDialog(
                this,
                "Joining \"$label\" costs L$$fee. Do you want to pay L$$fee and join this group?",
                PcStrings.desktop("Confirm Group Join Fee"),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE,
            )
            if (choice != JOptionPane.YES_OPTION) {
                statusLabel.text = PcStrings.desktop("Group join cancelled.")
                return
            }
        }
        joinGroupButton.isEnabled = false
        statusLabel.text = "Joining $label…"
        panelScope.launch {
            val result = dirClient.joinGroup(hit.groupId, label)
            SwingUtilities.invokeLater {
                statusLabel.text = result.message
                onStatus(result.message)
                joinGroupButton.isEnabled = !result.success
            }
        }
    }

    private fun showUnavailable(kind: String) {
        resultModel.clear()
        placeHits = emptyList()
        landHits = emptyList()
        eventHits = emptyList()
        groupHits = emptyList()
        peopleHits = emptyList()
        classifiedHits = emptyList()
        prevPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        profileButton.isEnabled = false
        teleportButton.isEnabled = false
        joinGroupButton.isEnabled = false
        resultCountLabel.text = PcStrings.desktop("Unavailable")
        statusLabel.text = "The grid did not answer the $kind search — search may be unavailable on this grid."
        onStatus("Directory search unanswered by this grid")
    }

    fun stop() {
        inspectJob?.cancel()
        panelScope.cancel()
    }
}

// ---- Profile panel ------------------------------------------------------------------

/**
 * Combined result of the three independent resident profile fetches
 * ([ViewerSession.requestProfile], [ViewerSession.requestPicks], and
 * [ViewerSession.requestNotes]).
 */
internal data class ProfileLoadResult(
    val profile: AvatarProfile?,
    val picks: List<ProfilePick>?,
    val notes: String?,
    val classifieds: List<ClassifiedSummary>? = null,
)

/**
 * Fetch profile, picks, notes, and classifieds concurrently under structured
 * concurrency. Non-cancellation failures in [requestNotes] or [requestClassifieds]
 * fall back to `null` without cancelling the profile or picks requests;
 * [CancellationException] always propagates so caller cancellation unwinds cleanly.
 */
internal suspend fun fetchProfileBundle(
    requestProfile: suspend () -> AvatarProfile?,
    requestPicks: suspend () -> List<ProfilePick>?,
    requestNotes: suspend () -> String?,
    requestClassifieds: suspend () -> List<ClassifiedSummary>? = { null },
): ProfileLoadResult = coroutineScope {
    val profileDeferred = async { requestProfile() }
    val picksDeferred = async { requestPicks() }
    val notesDeferred = async {
        try {
            requestNotes()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val classifiedsDeferred = async {
        try {
            requestClassifieds()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    ProfileLoadResult(
        profile = profileDeferred.await(),
        picks = picksDeferred.await(),
        notes = notesDeferred.await(),
        classifieds = classifiedsDeferred.await(),
    )
}

/**
 * Profiles, Picks, Classifieds, Groups, and Notes (U-26): load a resident's
 * profile by UUID (or via [showProfile] from Search, Recent People, or More hub).
 *
 * Renders five tabs (`About`, `Groups`, `Picks`, `Classifieds`, `Notes`) matching
 * Linkpoint Android's `ProfileExtrasDialog`:
 *  - When viewing our own profile (`currentAvatar == session.selfId`), inline
 *    editors are enabled on `About`, `Picks`, and `Classifieds`.
 *  - When viewing another resident, `About`, `Picks`, and `Classifieds` stay
 *    read-only while `Notes` remains editable with a live character count.
 */
class ProfilePanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
    private val onPayResident: (Uuid) -> Unit = {},
    private val onShareWithResident: (Uuid, String) -> Unit = { _, _ -> },
    private val onTeleportPick: ((ProfilePickDetail) -> TeleportResolution)? = null,
    private val sessionIdProvider: () -> Uuid? = { null },
    private val onTeleportClassified: ((ClassifiedDetail) -> TeleportResolution)? = null,
) : JPanel(BorderLayout()) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val uuidField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Avatar UUID"))
    private val loadButton = JButton(PcStrings.desktop("Load profile"))
    private val payButton = JButton(PcStrings.desktop("Pay L$…"))
    private val shareButton = JButton(PcStrings.desktop("Share item…"))
    private val statusLabel = JLabel(PcStrings.desktop("Enter an avatar UUID, or pick a resident in Search."))
    private val profileTabs = JTabbedPane()

    // ---- About tab ----
    private val profileArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Resident profile summary")
    }
    private val aboutMetaLabel = JLabel(PcStrings.desktop("No profile loaded."))
    private val slAboutField = JTextArea(4, 28).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Second Life bio")
    }
    private val flAboutField = JTextArea(3, 28).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("First Life bio")
    }
    private val webUrlField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Profile web URL"), columns = 24)
    private val slPortraitField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Second Life portrait UUID"), columns = 28)
    private val flPortraitField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("First Life portrait UUID"), columns = 28)
    private val allowPublishBox = PcAccessibleControls.accessibleCheckBox(PcStrings.desktop("Allow publish on web"), false)
    private val maturePublishBox = PcAccessibleControls.accessibleCheckBox(PcStrings.desktop("Mature publish"), false)
    private val saveAboutButton = JButton(PcStrings.desktop("Save profile"))
    private val revertAboutButton = JButton(PcStrings.desktop("Revert"))
    private val aboutEditorPanel = JPanel(BorderLayout(4, 4))
    private val aboutHost = JPanel(BorderLayout())

    // ---- Groups tab ----
    private val groupModel = DefaultListModel<String>()
    private val groupList = JList(groupModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        accessibleContext.accessibleName = PcStrings.desktop("Resident groups")
    }

    // ---- Picks tab ----
    private val pickModel = DefaultListModel<String>()
    private val pickList = JList(pickModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        accessibleContext.accessibleName = PcStrings.desktop("Resident picks")
    }
    private val pickDetailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        preferredSize = Dimension(0, 110)
        accessibleContext.accessibleName = PcStrings.desktop("Pick details")
    }
    private val pickNameField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Pick title"), columns = 20)
    private val pickSnapshotField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Pick snapshot UUID"), columns = 24)
    private val pickDescArea = JTextArea(3, 24).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Pick description")
    }
    private val pickEnabledBox = PcAccessibleControls.accessibleCheckBox(PcStrings.desktop("Pick enabled"), true)
    private val pickNewButton = JButton(PcStrings.desktop("New pick"))
    private val pickSaveButton = JButton(PcStrings.desktop("Save pick"))
    private val pickDeleteButton = JButton(PcStrings.desktop("Delete pick"))
    private val teleportPickButton = JButton(PcStrings.desktop("Teleport to pick"))
    private val pickEditorPanel = JPanel(BorderLayout(4, 4))

    // ---- Classifieds tab ----
    private val classifiedModel = DefaultListModel<String>()
    private val classifiedList = JList(classifiedModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        accessibleContext.accessibleName = PcStrings.desktop("Resident classifieds")
    }
    private val classifiedDetailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        preferredSize = Dimension(0, 110)
        accessibleContext.accessibleName = PcStrings.desktop("Classified details")
    }
    private val classifiedNameField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Classified title"), columns = 20)
    private val classifiedCategoryCombo = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Classified category"),
        items = PcClassifiedCategory.entries.toTypedArray(),
    )
    private val classifiedPriceField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Listing fee in L$"), text = "0", columns = 8)
    private val classifiedSnapshotField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Classified snapshot UUID"), columns = 24)
    private val classifiedDescArea = JTextArea(3, 24).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Classified description")
    }
    private val classifiedMatureBox = PcAccessibleControls.accessibleCheckBox(PcStrings.desktop("Mature listing"), false)
    private val classifiedAutoRenewBox = PcAccessibleControls.accessibleCheckBox(PcStrings.desktop("Auto-renew weekly"), false)
    private val classifiedNewButton = JButton(PcStrings.desktop("New classified"))
    private val classifiedSaveButton = JButton(PcStrings.desktop("Save classified"))
    private val classifiedDeleteButton = JButton(PcStrings.desktop("Delete classified"))
    private val teleportClassifiedButton = JButton(PcStrings.desktop("Teleport to classified"))
    private val classifiedEditorPanel = JPanel(BorderLayout(4, 4))

    // ---- Notes tab ----
    private val notesArea = JTextArea(8, 30).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Private resident notes")
    }
    private val notesCountLabel = JLabel(PcStrings.desktop("0 / 65534 chars"))
    private val saveNotesButton = JButton(PcStrings.desktop("Save notes"))

    private var currentAvatar: Uuid? = null
    private var currentProfile: AvatarProfile? = null
    private var picks: List<ProfilePick> = emptyList()
    private var currentPickDetail: ProfilePickDetail? = null
    private var editingNewPick = false
    private var classifieds: List<ClassifiedSummary> = emptyList()
    private var currentClassifiedDetail: ClassifiedDetail? = null
    private var editingNewClassified = false
    private var loading = false
    private var suppressDirty = false
    private var aboutDirty = false
    private var pickDirty = false
    private var classifiedDirty = false
    private var notesDirty = false

    init {
        val form = JPanel(BorderLayout(6, 0))
        form.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Avatar UUID:"), uuidField), BorderLayout.WEST)
        form.add(uuidField, BorderLayout.CENTER)
        val formEast = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        formEast.add(loadButton)
        formEast.add(payButton)
        formEast.add(shareButton)
        form.add(formEast, BorderLayout.EAST)
        add(form, BorderLayout.NORTH)

        buildAboutTab()
        val groupsTab = buildGroupsTab()
        val picksTab = buildPicksTab()
        val classifiedsTab = buildClassifiedsTab()
        val notesTab = buildNotesTab()

        profileTabs.addTab(PcStrings.desktop("About"), aboutHost)
        profileTabs.addTab(PcStrings.desktop("Groups"), groupsTab)
        profileTabs.addTab(PcStrings.desktop("Picks"), picksTab)
        profileTabs.addTab(PcStrings.desktop("Classifieds"), classifiedsTab)
        profileTabs.addTab(PcStrings.desktop("Notes"), notesTab)
        add(profileTabs, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        wireDirtyTrackers()
        wireActions()
        updateEditModeUi()
    }

    /** Test/inspection helper: titles of the five profile tabs. */
    fun tabTitles(): List<String> = (0 until profileTabs.tabCount).map { profileTabs.getTitleAt(it) }

    /** True when the currently loaded profile belongs to `session.selfId`. */
    fun isOwnProfileLoaded(): Boolean {
        val self = session.selfId ?: return false
        return currentAvatar == self
    }

    /** True when any inline editor has unsaved modifications. */
    fun hasUnsavedChanges(): Boolean = aboutDirty || pickDirty || classifiedDirty || notesDirty

    /** Currently loaded avatar UUID, if any. */
    fun loadedAvatarId(): Uuid? = currentAvatar

    private fun buildAboutTab() {
        val editGrid = JPanel(GridBagLayout())
        editGrid.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
        val gbc = GridBagConstraints().apply {
            insets = Insets(3, 4, 3, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }
        fun row(y: Int, label: String, comp: JComponent, growY: Double = 0.0) {
            gbc.gridx = 0
            gbc.gridy = y
            gbc.weightx = 0.0
            gbc.weighty = 0.0
            gbc.fill = GridBagConstraints.NONE
            editGrid.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop(label), comp), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            gbc.weighty = growY
            gbc.fill = if (growY > 0.0) GridBagConstraints.BOTH else GridBagConstraints.HORIZONTAL
            editGrid.add(comp, gbc)
        }
        row(0, "SL Bio:", JScrollPane(slAboutField), growY = 0.6)
        row(1, "FL Bio:", JScrollPane(flAboutField), growY = 0.4)
        row(2, "Web URL:", webUrlField)
        row(3, "SL Portrait UUID:", slPortraitField)
        row(4, "FL Portrait UUID:", flPortraitField)
        val flagsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(allowPublishBox)
            add(maturePublishBox)
        }
        gbc.gridx = 0
        gbc.gridy = 5
        gbc.gridwidth = 2
        gbc.weightx = 1.0
        gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        editGrid.add(flagsRow, gbc)
        gbc.gridwidth = 1

        val aboutButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(saveAboutButton)
            add(revertAboutButton)
        }
        aboutEditorPanel.add(aboutMetaLabel, BorderLayout.NORTH)
        aboutEditorPanel.add(editGrid, BorderLayout.CENTER)
        aboutEditorPanel.add(aboutButtons, BorderLayout.SOUTH)

        aboutHost.add(JScrollPane(profileArea), BorderLayout.CENTER)
    }

    private fun buildGroupsTab(): JPanel = JPanel(BorderLayout()).apply {
        add(JScrollPane(groupList), BorderLayout.CENTER)
    }

    private fun buildPicksTab(): JPanel {
        val grid = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(2, 4, 2, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }
        fun row(y: Int, label: String, comp: JComponent, growY: Double = 0.0) {
            gbc.gridx = 0
            gbc.gridy = y
            gbc.weightx = 0.0
            gbc.weighty = 0.0
            gbc.fill = GridBagConstraints.NONE
            grid.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop(label), comp), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            gbc.weighty = growY
            gbc.fill = if (growY > 0.0) GridBagConstraints.BOTH else GridBagConstraints.HORIZONTAL
            grid.add(comp, gbc)
        }
        row(0, "Title:", pickNameField)
        row(1, "Snapshot UUID:", pickSnapshotField)
        row(2, "Description:", JScrollPane(pickDescArea), growY = 1.0)
        gbc.gridx = 1
        gbc.gridy = 3
        gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        grid.add(pickEnabledBox, gbc)

        val editButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(pickNewButton)
            add(pickSaveButton)
            add(pickDeleteButton)
        }
        pickEditorPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Edit Pick"))
        pickEditorPanel.add(grid, BorderLayout.CENTER)
        pickEditorPanel.add(editButtons, BorderLayout.SOUTH)

        val detailPane = JPanel(BorderLayout(4, 4))
        detailPane.add(JScrollPane(pickDetailArea), BorderLayout.CENTER)
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            teleportPickButton.isEnabled = false
            add(teleportPickButton)
        }
        detailPane.add(actions, BorderLayout.NORTH)
        detailPane.add(pickEditorPanel, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(pickList), detailPane)
        split.dividerLocation = 210
        return JPanel(BorderLayout()).apply { add(split, BorderLayout.CENTER) }
    }

    private fun buildClassifiedsTab(): JPanel {
        val grid = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(2, 4, 2, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }
        fun row(y: Int, label: String, comp: JComponent, growY: Double = 0.0) {
            gbc.gridx = 0
            gbc.gridy = y
            gbc.weightx = 0.0
            gbc.weighty = 0.0
            gbc.fill = GridBagConstraints.NONE
            grid.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop(label), comp), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            gbc.weighty = growY
            gbc.fill = if (growY > 0.0) GridBagConstraints.BOTH else GridBagConstraints.HORIZONTAL
            grid.add(comp, gbc)
        }
        row(0, "Title:", classifiedNameField)
        row(1, "Category:", classifiedCategoryCombo)
        row(2, "Listing fee (L$):", classifiedPriceField)
        row(3, "Snapshot UUID:", classifiedSnapshotField)
        row(4, "Description:", JScrollPane(classifiedDescArea), growY = 1.0)
        val flags = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(classifiedMatureBox)
            add(classifiedAutoRenewBox)
        }
        gbc.gridx = 0
        gbc.gridy = 5
        gbc.gridwidth = 2
        gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        grid.add(flags, gbc)
        gbc.gridwidth = 1

        val editButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(classifiedNewButton)
            add(classifiedSaveButton)
            add(classifiedDeleteButton)
        }
        classifiedEditorPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Edit Classified"))
        classifiedEditorPanel.add(grid, BorderLayout.CENTER)
        classifiedEditorPanel.add(editButtons, BorderLayout.SOUTH)

        val detailPane = JPanel(BorderLayout(4, 4))
        detailPane.add(JScrollPane(classifiedDetailArea), BorderLayout.CENTER)
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            teleportClassifiedButton.isEnabled = false
            add(teleportClassifiedButton)
        }
        detailPane.add(actions, BorderLayout.NORTH)
        detailPane.add(classifiedEditorPanel, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(classifiedList), detailPane)
        split.dividerLocation = 210
        return JPanel(BorderLayout()).apply { add(split, BorderLayout.CENTER) }
    }

    private fun buildNotesTab(): JPanel {
        val bar = JPanel(BorderLayout())
        bar.add(notesCountLabel, BorderLayout.WEST)
        saveNotesButton.isEnabled = false
        bar.add(saveNotesButton, BorderLayout.EAST)
        return JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
            add(JScrollPane(notesArea), BorderLayout.CENTER)
            add(bar, BorderLayout.SOUTH)
        }
    }

    private fun docListener(onChange: () -> Unit): DocumentListener = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) {
            if (!suppressDirty) onChange()
        }

        override fun removeUpdate(e: DocumentEvent) {
            if (!suppressDirty) onChange()
        }

        override fun changedUpdate(e: DocumentEvent) {
            if (!suppressDirty) onChange()
        }
    }

    private fun wireDirtyTrackers() {
        val markAbout = docListener { aboutDirty = true }
        slAboutField.document.addDocumentListener(markAbout)
        flAboutField.document.addDocumentListener(markAbout)
        webUrlField.document.addDocumentListener(markAbout)
        slPortraitField.document.addDocumentListener(markAbout)
        flPortraitField.document.addDocumentListener(markAbout)
        allowPublishBox.addActionListener { if (!suppressDirty) aboutDirty = true }
        maturePublishBox.addActionListener { if (!suppressDirty) aboutDirty = true }

        val markPick = docListener { pickDirty = true }
        pickNameField.document.addDocumentListener(markPick)
        pickSnapshotField.document.addDocumentListener(markPick)
        pickDescArea.document.addDocumentListener(markPick)
        pickEnabledBox.addActionListener { if (!suppressDirty) pickDirty = true }

        val markClassified = docListener { classifiedDirty = true }
        classifiedNameField.document.addDocumentListener(markClassified)
        classifiedPriceField.document.addDocumentListener(markClassified)
        classifiedSnapshotField.document.addDocumentListener(markClassified)
        classifiedDescArea.document.addDocumentListener(markClassified)
        classifiedCategoryCombo.addActionListener { if (!suppressDirty) classifiedDirty = true }
        classifiedMatureBox.addActionListener { if (!suppressDirty) classifiedDirty = true }
        classifiedAutoRenewBox.addActionListener { if (!suppressDirty) classifiedDirty = true }

        notesArea.document.addDocumentListener(object : DocumentListener {
            private fun update() {
                notesCountLabel.text = PcStrings.desktop("${notesArea.text.length} / 65534 chars")
                if (!suppressDirty) notesDirty = true
            }

            override fun insertUpdate(e: DocumentEvent) = update()
            override fun removeUpdate(e: DocumentEvent) = update()
            override fun changedUpdate(e: DocumentEvent) = update()
        })
    }

    private fun wireActions() {
        loadButton.addActionListener {
            val id = runCatching { Uuid.fromString(uuidField.text.trim()) }.getOrNull()
            if (id == null) {
                statusLabel.text = PcStrings.desktop("That is not an avatar UUID.")
            } else {
                showProfile(id)
            }
        }
        payButton.isEnabled = false
        payButton.addActionListener {
            val id = currentAvatar ?: return@addActionListener
            onPayResident(id)
        }
        shareButton.isEnabled = false
        shareButton.addActionListener {
            val id = currentAvatar ?: return@addActionListener
            onShareWithResident(id, session.nameOf(id) ?: id.toString())
        }
        saveAboutButton.addActionListener { saveOwnProfileFromUi() }
        revertAboutButton.addActionListener {
            currentProfile?.let { populateAboutFields(it) }
            aboutDirty = false
            statusLabel.text = PcStrings.desktop("Reverted profile edits.")
        }

        pickList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val pick = picks.getOrNull(pickList.selectedIndex) ?: return@addListSelectionListener
            val avatar = currentAvatar ?: return@addListSelectionListener
            editingNewPick = false
            loadPickDetail(avatar, pick)
        }
        teleportPickButton.addActionListener {
            val detail = currentPickDetail ?: return@addActionListener
            val resolution = onTeleportPick?.invoke(detail)
                ?: DefaultTeleportDestinationResolver.resolvePick(detail)
            applyTeleportResolution(resolution, statusLabel, onStatus)
        }
        pickNewButton.addActionListener {
            editingNewPick = true
            currentPickDetail = null
            pickList.clearSelection()
            suppressDirty = true
            pickNameField.text = ""
            pickSnapshotField.text = ""
            pickDescArea.text = ""
            pickEnabledBox.isSelected = true
            suppressDirty = false
            pickDirty = false
            pickDeleteButton.isEnabled = false
            statusLabel.text = PcStrings.desktop("Creating a new pick at your current location.")
        }
        pickSaveButton.addActionListener { savePickFromUi() }
        pickDeleteButton.addActionListener { deleteSelectedPickFromUi() }

        classifiedList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val summary = classifieds.getOrNull(classifiedList.selectedIndex) ?: return@addListSelectionListener
            editingNewClassified = false
            loadClassifiedDetail(summary)
        }
        teleportClassifiedButton.addActionListener {
            val detail = currentClassifiedDetail ?: return@addActionListener
            val resolution = onTeleportClassified?.invoke(detail) ?: resolveClassifiedTeleport(detail)
            applyTeleportResolution(resolution, statusLabel, onStatus)
        }
        classifiedNewButton.addActionListener {
            editingNewClassified = true
            currentClassifiedDetail = null
            classifiedList.clearSelection()
            suppressDirty = true
            classifiedNameField.text = ""
            classifiedCategoryCombo.selectedItem = PcClassifiedCategory.ANY
            classifiedPriceField.text = "0"
            classifiedSnapshotField.text = ""
            classifiedDescArea.text = ""
            classifiedMatureBox.isSelected = false
            classifiedAutoRenewBox.isSelected = false
            suppressDirty = false
            classifiedDirty = false
            classifiedDeleteButton.isEnabled = false
            statusLabel.text = PcStrings.desktop("Creating a new classified at your current location.")
        }
        classifiedSaveButton.addActionListener { saveClassifiedFromUi() }
        classifiedDeleteButton.addActionListener { deleteSelectedClassifiedFromUi() }

        saveNotesButton.addActionListener { saveNotesFromUi() }
    }

    private fun resolveClassifiedTeleport(detail: ClassifiedDetail): TeleportResolution {
        if (detail.simName.isBlank()) {
            return TeleportResolution.Unavailable(PcStrings.desktop("This classified has no region destination."))
        }
        val x = (detail.posGlobal.x % 256.0).toInt().coerceIn(0, 255)
        val y = (detail.posGlobal.y % 256.0).toInt().coerceIn(0, 255)
        val z = detail.posGlobal.z.toInt().coerceIn(0, 4096)
        return TeleportResolution.Target(TeleportLocation(detail.simName, x, y, z))
    }

    private fun updateEditModeUi() {
        val isOwn = isOwnProfileLoaded()
        aboutHost.removeAll()
        if (isOwn && currentProfile != null) {
            aboutHost.add(aboutEditorPanel, BorderLayout.CENTER)
        } else {
            aboutHost.add(JScrollPane(profileArea), BorderLayout.CENTER)
        }
        aboutHost.revalidate()
        aboutHost.repaint()

        pickEditorPanel.isVisible = isOwn
        pickDeleteButton.isEnabled = isOwn && currentPickDetail != null && !editingNewPick
        classifiedEditorPanel.isVisible = isOwn
        classifiedDeleteButton.isEnabled = isOwn && currentClassifiedDetail != null && !editingNewClassified

        val hasAvatar = currentAvatar != null
        notesArea.isEditable = hasAvatar
        saveNotesButton.isEnabled = hasAvatar
    }

    private fun populateAboutFields(profile: AvatarProfile) {
        suppressDirty = true
        val name = session.nameOf(profile.id) ?: profile.id.toString()
        aboutMetaLabel.text = PcStrings.desktop("$name · Born: ${profile.bornOn.ifBlank { "Unknown" }}")
        slAboutField.text = profile.about
        flAboutField.text = profile.flAbout
        webUrlField.text = profile.profileUrl
        slPortraitField.text = PcProfileWire.maskPortraitUuid(profile.imageId)?.toString().orEmpty()
        flPortraitField.text = PcProfileWire.maskPortraitUuid(profile.flImageId)?.toString().orEmpty()
        allowPublishBox.isSelected = (profile.flags and ProfileFlags.ALLOW_PUBLISH) != 0L
        maturePublishBox.isSelected = (profile.flags and ProfileFlags.MATURE_PUBLISH) != 0L
        suppressDirty = false
        aboutDirty = false
    }

    private fun populateGroups(groups: List<AvatarGroupMembership>?) {
        groupModel.clear()
        if (groups.isNullOrEmpty()) {
            groupModel.addElement(PcStrings.desktop("No groups reported by the grid."))
        } else {
            for (g in groups) {
                val titlePart = if (g.groupTitle.isNotBlank()) " — ${g.groupTitle}" else ""
                groupModel.addElement("${g.groupName.ifBlank { g.groupId.toString() }}$titlePart")
            }
        }
    }

    private fun saveOwnProfileFromUi() {
        val sid = sessionIdProvider()
        if (!isOwnProfileLoaded() || sid == null) {
            statusLabel.text = PcStrings.desktop("Session unavailable — cannot save profile.")
            return
        }
        val slImage = PcProfileFormValidator.parseOptionalUuid(slPortraitField.text)
        if (slImage == null) {
            statusLabel.text = PcStrings.desktop("Second Life portrait UUID is invalid.")
            return
        }
        val flImage = PcProfileFormValidator.parseOptionalUuid(flPortraitField.text)
        if (flImage == null) {
            statusLabel.text = PcStrings.desktop("First Life portrait UUID is invalid.")
            return
        }
        runCatching {
            val updated = session.updateOwnProfile(
                sessionId = sid,
                aboutText = slAboutField.text,
                flAboutText = flAboutField.text,
                profileUrl = webUrlField.text,
                imageId = slImage,
                flImageId = flImage,
                allowPublish = allowPublishBox.isSelected,
                maturePublish = maturePublishBox.isSelected,
            )
            currentProfile = updated
            aboutDirty = false
            statusLabel.text = PcStrings.desktop("Profile saved to grid.")
            onStatus(PcStrings.desktop("Profile updated."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Save profile failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun savePickFromUi() {
        val sid = sessionIdProvider()
        if (!isOwnProfileLoaded() || sid == null) {
            statusLabel.text = PcStrings.desktop("Session unavailable — cannot save pick.")
            return
        }
        val name = pickNameField.text.trim()
        if (name.isEmpty()) {
            statusLabel.text = PcStrings.desktop("Enter a title for the pick.")
            return
        }
        val snapId = PcProfileFormValidator.parseOptionalUuid(pickSnapshotField.text)
        if (snapId == null) {
            statusLabel.text = PcStrings.desktop("Pick snapshot UUID is invalid.")
            return
        }
        val existing = if (editingNewPick) null else currentPickDetail
        runCatching {
            val saved = session.savePick(
                sessionId = sid,
                pickId = existing?.pickId ?: Uuid.random(),
                name = name,
                desc = pickDescArea.text,
                snapshotId = snapId,
                parcelId = existing?.parcelId ?: Uuid.ZERO,
                posGlobal = existing?.posGlobal ?: PcProfileFormValidator.currentGlobalPosition(session),
                topPick = existing?.topPick ?: false,
                sortOrder = existing?.sortOrder ?: picks.size,
                enabled = pickEnabledBox.isSelected,
            )
            currentPickDetail = saved
            editingNewPick = false
            pickDirty = false
            picks = picks.filterNot { it.id == saved.pickId } + ProfilePick(saved.pickId, saved.name)
            pickModel.clear()
            picks.forEach { pickModel.addElement(pickLine(it)) }
            pickDetailArea.text = pickDetailText(saved)
            pickDeleteButton.isEnabled = true
            statusLabel.text = PcStrings.desktop("Pick saved: ${saved.name}")
            onStatus(PcStrings.desktop("Pick saved."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Save pick failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun deleteSelectedPickFromUi() {
        val sid = sessionIdProvider()
        val detail = currentPickDetail ?: return
        if (!isOwnProfileLoaded() || sid == null) return
        val confirm = JOptionPane.showConfirmDialog(
            this,
            PcStrings.desktop("Delete pick \"${detail.name}\"?"),
            PcStrings.desktop("Delete Pick"),
            JOptionPane.YES_NO_OPTION,
        )
        if (confirm != JOptionPane.YES_OPTION) return
        runCatching {
            session.deletePick(sid, detail.pickId)
            picks = picks.filterNot { it.id == detail.pickId }
            currentPickDetail = null
            pickDirty = false
            pickModel.clear()
            picks.forEach { pickModel.addElement(pickLine(it)) }
            pickDetailArea.text = ""
            pickDeleteButton.isEnabled = false
            teleportPickButton.isEnabled = false
            statusLabel.text = PcStrings.desktop("Pick deleted.")
            onStatus(PcStrings.desktop("Pick deleted."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Delete pick failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun saveClassifiedFromUi() {
        val sid = sessionIdProvider()
        if (!isOwnProfileLoaded() || sid == null) {
            statusLabel.text = PcStrings.desktop("Session unavailable — cannot save classified.")
            return
        }
        val name = classifiedNameField.text.trim()
        if (name.isEmpty()) {
            statusLabel.text = PcStrings.desktop("Enter a title for the classified.")
            return
        }
        val price = PcProfileFormValidator.parseListingFee(classifiedPriceField.text)
        if (price == null) {
            statusLabel.text = PcStrings.desktop("Listing fee must be a whole number >= 0 L$.")
            return
        }
        val snapId = PcProfileFormValidator.parseOptionalUuid(classifiedSnapshotField.text)
        if (snapId == null) {
            statusLabel.text = PcStrings.desktop("Classified snapshot UUID is invalid.")
            return
        }
        if (price > 0) {
            val confirm = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktop("Publish classified \"$name\" with a listing fee of L\$$price?"),
                PcStrings.desktop("Confirm Classified Fee"),
                JOptionPane.YES_NO_OPTION,
            )
            if (confirm != JOptionPane.YES_OPTION) return
        }
        val existing = if (editingNewClassified) null else currentClassifiedDetail
        val cat = (classifiedCategoryCombo.selectedItem as? PcClassifiedCategory) ?: PcClassifiedCategory.ANY
        var flags = PcClassifiedFlags.ENABLED
        if (classifiedMatureBox.isSelected) flags = flags or PcClassifiedFlags.MATURE
        if (classifiedAutoRenewBox.isSelected) flags = flags or PcClassifiedFlags.AUTO_RENEW
        runCatching {
            val saved = session.saveClassified(
                sessionId = sid,
                classifiedId = existing?.classifiedId ?: Uuid.random(),
                name = name,
                desc = classifiedDescArea.text,
                category = cat.code,
                snapshotId = snapId,
                parcelId = existing?.parcelId ?: Uuid.ZERO,
                parentEstate = existing?.parentEstate ?: 0L,
                posGlobal = existing?.posGlobal ?: PcProfileFormValidator.currentGlobalPosition(session),
                classifiedFlags = flags,
                priceForListing = price,
            )
            currentClassifiedDetail = saved
            editingNewClassified = false
            classifiedDirty = false
            classifieds = classifieds.filterNot { it.id == saved.classifiedId } + ClassifiedSummary(saved.classifiedId, saved.name)
            classifiedModel.clear()
            classifieds.forEach { classifiedModel.addElement(it.name.ifBlank { it.id.toString() }) }
            classifiedDetailArea.text = classifiedDetailText(saved)
            classifiedDeleteButton.isEnabled = true
            statusLabel.text = PcStrings.desktop("Classified saved: ${saved.name}")
            onStatus(PcStrings.desktop("Classified saved."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Save classified failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun deleteSelectedClassifiedFromUi() {
        val sid = sessionIdProvider()
        val detail = currentClassifiedDetail ?: return
        if (!isOwnProfileLoaded() || sid == null) return
        val confirm = JOptionPane.showConfirmDialog(
            this,
            PcStrings.desktop("Delete classified \"${detail.name}\"?"),
            PcStrings.desktop("Delete Classified"),
            JOptionPane.YES_NO_OPTION,
        )
        if (confirm != JOptionPane.YES_OPTION) return
        runCatching {
            session.deleteClassified(sid, detail.classifiedId)
            classifieds = classifieds.filterNot { it.id == detail.classifiedId }
            currentClassifiedDetail = null
            classifiedDirty = false
            classifiedModel.clear()
            classifieds.forEach { classifiedModel.addElement(it.name.ifBlank { it.id.toString() }) }
            classifiedDetailArea.text = ""
            classifiedDeleteButton.isEnabled = false
            teleportClassifiedButton.isEnabled = false
            statusLabel.text = PcStrings.desktop("Classified deleted.")
            onStatus(PcStrings.desktop("Classified deleted."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Delete classified failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun saveNotesFromUi() {
        val avatar = currentAvatar ?: return
        runCatching {
            session.updateAvatarNotes(avatar, notesArea.text)
            notesDirty = false
            statusLabel.text = PcStrings.desktop("Notes saved.")
            onStatus(PcStrings.desktop("Resident notes saved."))
        }.onFailure { err ->
            statusLabel.text = PcStrings.desktop("Save notes failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun classifiedDetailText(d: ClassifiedDetail): String = buildString {
        appendLine(d.name.ifBlank { PcStrings.desktop("(untitled classified)") })
        appendLine("${PcStrings.desktop("Category:")} ${PcClassifiedCategory.fromCode(d.category).label}")
        appendLine("${PcStrings.desktop("Listing fee:")} L\$${d.priceForListing}")
        if (d.simName.isNotBlank()) {
            val parcelPart = if (d.parcelName.isNotBlank()) " — ${d.parcelName}" else ""
            appendLine("${PcStrings.desktop("Location:")} ${d.simName}$parcelPart")
        }
        if (d.desc.isNotBlank()) {
            appendLine()
            append(d.desc.trim())
        }
    }

    /** Load [id]'s profile, groups, picks, classifieds, and notes. */
    fun showProfile(id: Uuid, force: Boolean = false) {
        if (loading) return
        if (!force && hasUnsavedChanges() && currentAvatar != null && currentAvatar != id) {
            val confirm = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktop("Discard unsaved profile edits and load another resident?"),
                PcStrings.desktop("Unsaved Changes"),
                JOptionPane.YES_NO_OPTION,
            )
            if (confirm != JOptionPane.YES_OPTION) return
        }
        uuidField.text = id.toString()
        currentAvatar = id
        currentProfile = null
        aboutDirty = false
        pickDirty = false
        classifiedDirty = false
        notesDirty = false
        loading = true
        loadButton.isEnabled = false
        statusLabel.text = PcStrings.desktop("Loading profile…")
        profileArea.text = ""
        groupModel.clear()
        pickDetailArea.text = ""
        pickModel.clear()
        picks = emptyList()
        currentPickDetail = null
        editingNewPick = false
        teleportPickButton.isEnabled = false
        classifiedDetailArea.text = ""
        classifiedModel.clear()
        classifieds = emptyList()
        currentClassifiedDetail = null
        editingNewClassified = false
        teleportClassifiedButton.isEnabled = false
        suppressDirty = true
        notesArea.text = ""
        notesCountLabel.text = PcStrings.desktop("0 / 65534 chars")
        suppressDirty = false
        updateEditModeUi()
        panelScope.launch {
            try {
                val result = fetchProfileBundle(
                    requestProfile = { session.requestProfile(id) },
                    requestPicks = { session.requestPicks(id) },
                    requestNotes = { session.requestNotes(id) },
                    requestClassifieds = { session.requestClassifieds(id) },
                )
                val profile = result.profile
                val fetchedPicks = result.picks
                val notes = result.notes
                val fetchedClassifieds = result.classifieds
                val groups = session.profileStore.profileOf(id)?.groups
                SwingUtilities.invokeLater {
                    currentProfile = profile
                    if (profile == null) {
                        statusLabel.text = PcStrings.desktop("The grid did not send a profile for this resident.")
                    } else {
                        val name = session.nameOf(id) ?: id.toString()
                        profileArea.text = profileText(name, profile, notes)
                        profileArea.caretPosition = 0
                        populateAboutFields(profile)
                        statusLabel.text = PcStrings.desktop("Profile loaded.")
                    }
                    populateGroups(groups)
                    if (fetchedPicks != null) {
                        picks = fetchedPicks
                        fetchedPicks.forEach { pickModel.addElement(pickLine(it)) }
                    }
                    if (fetchedClassifieds != null) {
                        classifieds = fetchedClassifieds
                        fetchedClassifieds.forEach { classifiedModel.addElement(it.name.ifBlank { it.id.toString() }) }
                    }
                    suppressDirty = true
                    notesArea.text = notes.orEmpty()
                    notesCountLabel.text = PcStrings.desktop("${notesArea.text.length} / 65534 chars")
                    suppressDirty = false
                    notesDirty = false
                    if (profile != null) {
                        val pCount = fetchedPicks?.size ?: 0
                        val cCount = fetchedClassifieds?.size ?: 0
                        statusLabel.text = PcStrings.desktop("Profile loaded — $pCount pick(s), $cCount classified(s).")
                    }
                    updateEditModeUi()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = PcStrings.desktop("Profile failed: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                SwingUtilities.invokeLater {
                    loading = false
                    loadButton.isEnabled = true
                    payButton.isEnabled = currentAvatar != null && !isOwnProfileLoaded()
                    shareButton.isEnabled = currentAvatar != null && !isOwnProfileLoaded()
                }
            }
        }
    }

    private fun loadPickDetail(creatorId: Uuid, pick: ProfilePick) {
        currentPickDetail = null
        teleportPickButton.isEnabled = false
        pickDeleteButton.isEnabled = false
        pickDetailArea.text = PcStrings.desktop("Loading pick…")
        panelScope.launch {
            try {
                val detail = session.requestPickDetail(creatorId, pick.id)
                SwingUtilities.invokeLater {
                    currentPickDetail = detail
                    teleportPickButton.isEnabled = detail != null && detail.simName.isNotBlank()
                    pickDeleteButton.isEnabled = isOwnProfileLoaded() && detail != null
                    pickDetailArea.text =
                        if (detail == null) PcStrings.desktop("The grid did not send this pick's detail.") else pickDetailText(detail)
                    pickDetailArea.caretPosition = 0
                    if (detail != null) {
                        suppressDirty = true
                        pickNameField.text = detail.name
                        pickSnapshotField.text = PcProfileWire.maskPortraitUuid(detail.snapshotId)?.toString().orEmpty()
                        pickDescArea.text = detail.desc
                        pickEnabledBox.isSelected = detail.enabled
                        suppressDirty = false
                        pickDirty = false
                    }
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    currentPickDetail = null
                    teleportPickButton.isEnabled = false
                    pickDeleteButton.isEnabled = false
                    pickDetailArea.text = PcStrings.desktop("Pick failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun loadClassifiedDetail(summary: ClassifiedSummary) {
        currentClassifiedDetail = null
        teleportClassifiedButton.isEnabled = false
        classifiedDeleteButton.isEnabled = false
        classifiedDetailArea.text = PcStrings.desktop("Loading classified…")
        panelScope.launch {
            try {
                val detail = session.requestClassifiedDetail(summary.id)
                SwingUtilities.invokeLater {
                    currentClassifiedDetail = detail
                    teleportClassifiedButton.isEnabled = detail != null && detail.simName.isNotBlank()
                    classifiedDeleteButton.isEnabled = isOwnProfileLoaded() && detail != null
                    classifiedDetailArea.text =
                        if (detail == null) PcStrings.desktop("The grid did not send this classified's detail.") else classifiedDetailText(detail)
                    classifiedDetailArea.caretPosition = 0
                    if (detail != null) {
                        suppressDirty = true
                        classifiedNameField.text = detail.name
                        classifiedCategoryCombo.selectedItem = PcClassifiedCategory.fromCode(detail.category)
                        classifiedPriceField.text = detail.priceForListing.toString()
                        classifiedSnapshotField.text = PcProfileWire.maskPortraitUuid(detail.snapshotId)?.toString().orEmpty()
                        classifiedDescArea.text = detail.desc
                        classifiedMatureBox.isSelected = (detail.classifiedFlags and PcClassifiedFlags.MATURE) != 0
                        classifiedAutoRenewBox.isSelected = (detail.classifiedFlags and PcClassifiedFlags.AUTO_RENEW) != 0
                        suppressDirty = false
                        classifiedDirty = false
                    }
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    currentClassifiedDetail = null
                    teleportClassifiedButton.isEnabled = false
                    classifiedDeleteButton.isEnabled = false
                    classifiedDetailArea.text = PcStrings.desktop("Classified failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun stop() {
        panelScope.cancel()
    }
}

// ---- Area search panel -----------------------------------------------------------------

/**
 * Area Search (U-51): Firestorm's region object search over the core's
 * scene + properties join, with the session derender verbs on the
 * selected hit. A search with no property filter does not fetch
 * properties for the whole region (the core's rule), so its rows may
 * show local ids until "Load names" fetches the visible rows'
 * properties on demand — the same on-demand fetch Firestorm does.
 * Blacklist blacklists the hit's first candidate asset (sculpt/mesh
 * first, per the core's order) permanently and saves the per-account
 * file at once; Teleport to moves the avatar to the hit's world
 * position in the current region. [onBlacklistChanged] fires after a
 * blacklist action so the Asset Blacklist manager tab can re-read.
 */
class AreaSearchPanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
    private val onBlacklistChanged: () -> Unit = {},
    private val gridKey: String = "",
    private val username: String = "",
    private val onPayObject: (AreaHit) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val nameField = PcAccessibleControls.accessibleTextField("Name contains")
    private val ownerField = PcAccessibleControls.accessibleTextField("Owner contains")
    private val descField = PcAccessibleControls.accessibleTextField("Description contains")
    private val withinField = PcAccessibleControls.accessibleTextField("Within (m)")
    private val searchButton = JButton(PcStrings.desktop("Search area"))
    private val loadNamesButton = JButton(PcStrings.desktop("Load names"))
    private val derenderButton = JButton(PcStrings.desktop("Derender"))
    private val restoreButton = JButton(PcStrings.desktop("Restore"))
    private val blacklistButton = JButton(PcStrings.desktop("Blacklist asset"))
    private val teleportButton = JButton(PcStrings.desktop("Teleport to"))
    private val payButton = JButton(PcStrings.desktop("Pay L$…"))
    private val resultModel = DefaultListModel<String>()
    private val resultList = JList(resultModel)
    private val statusLabel = JLabel(PcStrings.desktop("Search the objects in this region."))

    private var hits: List<AreaHit> = emptyList()
    private var lastQuery: AreaQuery? = null
    private var searching = false

    init {
        installFormAndResultsScaffold(
            rows = listOf(
                "Name contains" to nameField,
                "Owner contains" to ownerField,
                "Description contains" to descField,
                "Within (m)" to withinField,
            ),
            buttons = listOf(
                searchButton,
                loadNamesButton,
                derenderButton,
                restoreButton,
                blacklistButton,
                teleportButton,
                payButton,
            ),
            resultList = resultList,
            statusLabel = statusLabel,
        )

        loadNamesButton.isEnabled = false
        derenderButton.isEnabled = false
        restoreButton.isEnabled = false
        blacklistButton.isEnabled = false
        teleportButton.isEnabled = false
        payButton.isEnabled = false
        resultList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateActionButtons()
        }
        searchButton.addActionListener { runSearch() }
        loadNamesButton.addActionListener { loadNames() }
        derenderButton.addActionListener {
            val hit = selectedHit() ?: return@addActionListener
            val fullId = hit.obj.fullId ?: return@addActionListener
            session.derender(fullId)
            renderHits()
            onStatus("Derendered for this session")
        }
        restoreButton.addActionListener {
            val hit = selectedHit() ?: return@addActionListener
            val fullId = hit.obj.fullId ?: return@addActionListener
            session.underender(fullId)
            renderHits()
            onStatus("Object restored")
        }
        blacklistButton.addActionListener {
            val hit = selectedHit() ?: return@addActionListener
            val assetId = firstBlacklistCandidate(hit.obj)
            if (assetId == null) {
                statusLabel.text = "This object has no black-listable assets."
                return@addActionListener
            }
            session.blacklistAsset(assetId)
            AssetBlacklistStore.save(session, gridKey, username)
            renderHits()
            onBlacklistChanged()
            statusLabel.text = "Blacklisted asset $assetId — objects made of it stay hidden."
            onStatus("Blacklisted asset $assetId")
        }
        teleportButton.addActionListener {
            val hit = selectedHit() ?: return@addActionListener
            val region = session.region.value?.name
            val pos = session.scene.worldTransform(hit.obj)?.first
            if (region == null) {
                statusLabel.text = "No region yet — teleport is unavailable."
                return@addActionListener
            }
            if (pos == null) {
                statusLabel.text = "This object's position is unknown — cannot teleport to it."
                return@addActionListener
            }
            teleportButton.isEnabled = false
            statusLabel.text = "Teleporting to $region (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})…"
            panelScope.launch {
                try {
                    session.teleport(region, pos.x, pos.y, pos.z)
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Teleporting to $region (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})."
                    }
                } catch (e: Exception) {
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Teleport failed: ${e.message ?: e.javaClass.simpleName}"
                        teleportButton.isEnabled = true
                    }
                }
            }
        }
        // L$ payments (mirror cycle 77): opens the confirmed payment
        // modal for the selected object. The modal fetches the object's
        // name + owner through the base's requestObjectProperties and
        // shows the pay-price loading / unavailable states until the
        // base lands PayPriceReply delivery (see LindenPayment.kt).
        payButton.addActionListener {
            val hit = selectedHit() ?: return@addActionListener
            onPayObject(hit)
        }
    }

    private fun selectedHit(): AreaHit? = hits.getOrNull(resultList.selectedIndex)

    private fun updateActionButtons() {
        val hit = selectedHit()
        val fullId = hit?.obj?.fullId
        derenderButton.isEnabled = fullId != null && !session.isDerendered(fullId)
        restoreButton.isEnabled = fullId != null && session.isDerendered(fullId)
        blacklistButton.isEnabled = hit != null && firstBlacklistCandidate(hit.obj) != null
        teleportButton.isEnabled = hit != null
        payButton.isEnabled = fullId != null
    }

    private fun currentQuery(): AreaQuery = AreaQuery(
        name = nameField.text.trim().ifEmpty { null },
        ownerName = ownerField.text.trim().ifEmpty { null },
        description = descField.text.trim().ifEmpty { null },
        maxDistance = parseMaxDistance(withinField.text),
    )

    private fun runSearch() {
        if (searching) return
        val query = currentQuery()
        lastQuery = query
        searching = true
        searchButton.isEnabled = false
        statusLabel.text = "Searching the region…"
        panelScope.launch {
            try {
                val found = session.searchArea(query)
                SwingUtilities.invokeLater {
                    hits = sortedAreaHits(found)
                    renderHits()
                    loadNamesButton.isEnabled = hits.any { it.properties == null && it.obj.fullId != null }
                    statusLabel.text = when {
                        hits.isEmpty() -> "No objects match in this region."
                        else -> "${hits.size} object(s) found."
                    }
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Area search failed: ${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                SwingUtilities.invokeLater {
                    searching = false
                    searchButton.isEnabled = true
                }
            }
        }
    }

    /** Fetch properties for the rows that lack them, then re-run the last query so names land. */
    private fun loadNames() {
        val query = lastQuery ?: return
        val ids = hits.mapNotNull { if (it.properties == null) it.obj.fullId else null }
        if (ids.isEmpty()) return
        loadNamesButton.isEnabled = false
        statusLabel.text = "Loading object names…"
        panelScope.launch {
            try {
                session.requestObjectProperties(ids)
                val found = session.searchArea(query)
                SwingUtilities.invokeLater {
                    hits = sortedAreaHits(found)
                    renderHits()
                    loadNamesButton.isEnabled = hits.any { it.properties == null && it.obj.fullId != null }
                    statusLabel.text = "${hits.size} object(s) found."
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Name load failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
    }

    /** Re-render current search hits after external derender/restore/blacklist changes, EDT-safe. */
    fun refreshDisplay() {
        if (SwingUtilities.isEventDispatchThread()) {
            renderHits()
        } else {
            SwingUtilities.invokeLater { renderHits() }
        }
    }

    private fun renderHits() {
        val selectedId = selectedHit()?.obj?.fullId
        resultModel.clear()
        hits.forEach { hit ->
            val derendered = hit.obj.fullId?.let { session.isDerendered(it) } ?: false
            val blacklisted = session.isHidden(hit.obj) && !derendered
            resultModel.addElement(areaHitLine(hit, derendered, blacklisted))
        }
        if (selectedId != null) {
            val idx = hits.indexOfFirst { it.obj.fullId == selectedId }
            if (idx >= 0) resultList.selectedIndex = idx
        }
        updateActionButtons()
    }

    fun stop() {
        panelScope.cancel()
    }
}
