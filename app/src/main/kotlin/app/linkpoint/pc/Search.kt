package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.directory.DirSearchStatus
import app.linkpoint.core.directory.EventHit
import app.linkpoint.core.directory.PlaceHit
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.names.PeopleHit
import app.linkpoint.core.profile.ProfileFlags
import app.linkpoint.core.profile.ProfilePick
import app.linkpoint.core.profile.ProfilePickDetail
import app.linkpoint.core.scene.AreaHit
import app.linkpoint.core.scene.AreaQuery
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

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

// ---- Directory search panel -------------------------------------------------------

/**
 * Directory search (U-25): one query box over the core's people / places /
 * events searches, with paging. People rows can open the resident's
 * profile through [onShowProfile]. A search the grid does not answer is
 * reported as unavailable on this grid — the core returns null on its
 * 15 s timeout, which is the grid's silence, not an empty page.
 */
class SearchPanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
    private val onTeleportPlace: ((PlaceHit) -> TeleportResolution)? = null,
    private val onTeleportEvent: ((EventHit) -> TeleportResolution)? = null,
    private val onShowProfile: (Uuid) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val kindCombo = PcAccessibleControls.accessibleComboBox("Search", arrayOf("People", "Places", "Events"))
    private val queryField = PcAccessibleControls.accessibleTextField("For")
    private val searchButton = JButton(PcStrings.base("common.search"))
    private val nextPageButton = JButton(PcStrings.desktop("Next page"))
    private val profileButton = JButton(PcStrings.desktop("View profile"))
    private val teleportButton = JButton(PcStrings.base("screen.teleport"))
    private val resultModel = DefaultListModel<String>()
    private val resultList = JList(resultModel)
    private val statusLabel = JLabel(PcStrings.desktop("Search the grid directory."))

    private var peopleHits: List<PeopleHit> = emptyList()
    private var placeHits: List<PlaceHit> = emptyList()
    private var eventHits: List<EventHit> = emptyList()
    private var queryStart = 0
    private var searching = false

    init {
        val form = JPanel(GridBagLayout())
        val rowInsets = Insets(3, 6, 3, 6)
        PcAccessibleControls.accessibleFormRow(form, 0, "Search", kindCombo, insets = rowInsets)
        PcAccessibleControls.accessibleFormRow(form, 1, "For", queryField, insets = rowInsets)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT))
        buttons.add(searchButton)
        buttons.add(nextPageButton)
        buttons.add(profileButton)
        buttons.add(teleportButton)
        val north = JPanel(BorderLayout())
        north.add(form, BorderLayout.CENTER)
        north.add(buttons, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)
        resultList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        add(JScrollPane(resultList), BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        nextPageButton.isEnabled = false
        profileButton.isEnabled = false
        teleportButton.isEnabled = false
        resultList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateSelectionButtons()
        }
        kindCombo.addActionListener { updateSelectionButtons() }
        searchButton.addActionListener { runSearch(nextPage = false) }
        queryField.addActionListener { runSearch(nextPage = false) }
        nextPageButton.addActionListener { runSearch(nextPage = true) }
        profileButton.addActionListener {
            val hit = peopleHits.getOrNull(resultList.selectedIndex) ?: return@addActionListener
            onShowProfile(hit.id)
        }
        teleportButton.addActionListener { teleportSelectedResult() }
    }

    private fun updateSelectionButtons() {
        val kind = kindCombo.selectedItem as? String
        val idx = resultList.selectedIndex
        profileButton.isEnabled = kind == "People" && idx in peopleHits.indices
        teleportButton.isEnabled =
            (kind == "Places" && idx in placeHits.indices) ||
                (kind == "Events" && idx in eventHits.indices)
    }

    private fun teleportSelectedResult() {
        val kind = kindCombo.selectedItem as? String
        val idx = resultList.selectedIndex
        val resolution = when (kind) {
            "Places" -> {
                val hit = placeHits.getOrNull(idx) ?: return
                onTeleportPlace?.invoke(hit) ?: DefaultTeleportDestinationResolver.resolvePlace(hit)
            }
            "Events" -> {
                val hit = eventHits.getOrNull(idx) ?: return
                onTeleportEvent?.invoke(hit) ?: DefaultTeleportDestinationResolver.resolveEvent(hit)
            }
            else -> return
        }
        when (resolution) {
            is TeleportResolution.Target -> {
                val msg = "Teleporting to ${resolution.location.toDisplayLabel()}…"
                statusLabel.text = msg
                onStatus(msg)
            }
            is TeleportResolution.Unavailable -> {
                statusLabel.text = resolution.reason
                onStatus(resolution.reason)
            }
        }
    }

    private fun runSearch(nextPage: Boolean) {
        if (searching) return
        val kind = kindCombo.selectedItem as String
        val text = queryField.text.trim()
        if (kind != "Places" && text.isEmpty()) {
            statusLabel.text = "Type a name to search."
            return
        }
        queryStart = if (nextPage) queryStart + app.linkpoint.core.directory.DirectoryStore.PAGE_SIZE else 0
        searching = true
        searchButton.isEnabled = false
        nextPageButton.isEnabled = false
        profileButton.isEnabled = false
        teleportButton.isEnabled = false
        statusLabel.text = "Searching…"
        val start = queryStart
        panelScope.launch {
            try {
                when (kind) {
                    "People" -> {
                        val hits = session.searchPeople(text, start)
                        SwingUtilities.invokeLater {
                            if (hits == null) {
                                showUnavailable("people")
                            } else {
                                peopleHits = hits
                                placeHits = emptyList()
                                eventHits = emptyList()
                                resultModel.clear()
                                hits.forEach { resultModel.addElement(peopleHitLine(it)) }
                                nextPageButton.isEnabled = hits.size > app.linkpoint.core.directory.DirectoryStore.PAGE_SIZE
                                statusLabel.text = when {
                                    hits.isEmpty() -> "No residents match \"$text\"."
                                    start > 0 -> "${hits.size} residents (page from $start)."
                                    else -> "${hits.size} residents found."
                                }
                                updateSelectionButtons()
                            }
                        }
                    }
                    "Places" -> {
                        val page = session.searchPlaces(text, start)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("places")
                            } else {
                                peopleHits = emptyList()
                                placeHits = page.hits
                                eventHits = emptyList()
                                resultModel.clear()
                                page.hits.forEach { resultModel.addElement(placeHitLine(it)) }
                                nextPageButton.isEnabled = page.hasMore
                                val note = directoryStatusNote(page.status)
                                statusLabel.text = when {
                                    page.hits.isEmpty() -> "No places match \"$text\"."
                                    else -> "${page.hits.size} places found."
                                } + (note?.let { " $it" } ?: "")
                                updateSelectionButtons()
                            }
                        }
                    }
                    else -> {
                        val page = session.searchEvents(text, start)
                        SwingUtilities.invokeLater {
                            if (page == null) {
                                showUnavailable("events")
                            } else {
                                peopleHits = emptyList()
                                placeHits = emptyList()
                                eventHits = page.hits
                                resultModel.clear()
                                page.hits.forEach { resultModel.addElement(eventHitLine(it)) }
                                nextPageButton.isEnabled = page.hasMore
                                val note = directoryStatusNote(page.status)
                                statusLabel.text = when {
                                    page.hits.isEmpty() -> "No events match \"$text\"."
                                    else -> "${page.hits.size} events found."
                                } + (note?.let { " $it" } ?: "")
                                updateSelectionButtons()
                            }
                        }
                    }
                }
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

    private fun showUnavailable(kind: String) {
        resultModel.clear()
        peopleHits = emptyList()
        placeHits = emptyList()
        eventHits = emptyList()
        nextPageButton.isEnabled = false
        profileButton.isEnabled = false
        teleportButton.isEnabled = false
        statusLabel.text = "The grid did not answer the $kind search — search may be unavailable on this grid."
        onStatus("Directory search unanswered by this grid")
    }

    fun stop() {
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
)

/**
 * Fetch profile, picks, and notes concurrently under structured concurrency.
 * Non-cancellation failures in [requestNotes] fall back to `null` without
 * cancelling the profile or picks requests; [CancellationException] always
 * propagates so caller cancellation unwinds cleanly.
 */
internal suspend fun fetchProfileBundle(
    requestProfile: suspend () -> AvatarProfile?,
    requestPicks: suspend () -> List<ProfilePick>?,
    requestNotes: suspend () -> String?,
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
    ProfileLoadResult(
        profile = profileDeferred.await(),
        picks = picksDeferred.await(),
        notes = notesDeferred.await(),
    )
}

/**
 * Profiles and picks (U-26): load a resident's profile by UUID (or via
 * [showProfile] from the Search tab), read their picks, and open a pick
 * for its full detail. Sections the grid never sends stay absent — the
 * panel reports what did not arrive instead of inventing it.
 */
class ProfilePanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
    private val onPayResident: (Uuid) -> Unit = {},
    private val onShareWithResident: (Uuid, String) -> Unit = { _, _ -> },
    private val onTeleportPick: ((ProfilePickDetail) -> TeleportResolution)? = null,
) : JPanel(BorderLayout()) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val uuidField = PcAccessibleControls.accessibleTextField("Avatar UUID")
    private val loadButton = JButton(PcStrings.desktop("Load profile"))
    private val payButton = JButton(PcStrings.desktop("Pay L$…"))
    private val shareButton = JButton(PcStrings.desktop("Share item…"))
    private val profileArea = JTextArea()
    private val pickModel = DefaultListModel<String>()
    private val pickList = JList(pickModel)
    private val pickDetailArea = JTextArea()
    private val teleportPickButton = JButton(PcStrings.desktop("Teleport to pick"))
    private val statusLabel = JLabel(PcStrings.desktop("Enter an avatar UUID, or pick a resident in Search."))

    private var currentAvatar: Uuid? = null
    private var picks: List<ProfilePick> = emptyList()
    private var currentPickDetail: ProfilePickDetail? = null
    private var loading = false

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

        profileArea.isEditable = false
        profileArea.lineWrap = true
        profileArea.wrapStyleWord = true
        pickDetailArea.isEditable = false
        pickDetailArea.lineWrap = true
        pickDetailArea.wrapStyleWord = true
        pickList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val picksSide = JPanel(BorderLayout())
        picksSide.add(JScrollPane(pickList), BorderLayout.CENTER)
        val pickDetailPane = JPanel(BorderLayout())
        pickDetailPane.add(JScrollPane(pickDetailArea), BorderLayout.CENTER)
        val pickActions = JPanel(FlowLayout(FlowLayout.LEFT))
        teleportPickButton.isEnabled = false
        pickActions.add(teleportPickButton)
        pickDetailPane.add(pickActions, BorderLayout.SOUTH)
        picksSide.add(pickDetailPane, BorderLayout.SOUTH)
        pickDetailArea.preferredSize = java.awt.Dimension(0, 120)
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(profileArea), picksSide)
        split.dividerLocation = 340
        add(split, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        loadButton.addActionListener {
            val id = runCatching { Uuid.fromString(uuidField.text.trim()) }.getOrNull()
            if (id == null) {
                statusLabel.text = "That is not an avatar UUID."
            } else {
                showProfile(id)
            }
        }
        // L$ payments (mirror cycle 77): opens the confirmed payment
        // modal for the profile on screen. Disabled until a profile is
        // loaded — there is no resident to pay before then.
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
        pickList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val pick = picks.getOrNull(pickList.selectedIndex) ?: return@addListSelectionListener
            val avatar = currentAvatar ?: return@addListSelectionListener
            loadPickDetail(avatar, pick)
        }
        teleportPickButton.addActionListener {
            val detail = currentPickDetail ?: return@addActionListener
            val resolution = onTeleportPick?.invoke(detail)
                ?: DefaultTeleportDestinationResolver.resolvePick(detail)
            when (resolution) {
                is TeleportResolution.Target -> {
                    val msg = "Teleporting to ${resolution.location.toDisplayLabel()}…"
                    statusLabel.text = msg
                    onStatus(msg)
                }
                is TeleportResolution.Unavailable -> {
                    statusLabel.text = resolution.reason
                    onStatus(resolution.reason)
                }
            }
        }
    }

    /** Load [id]'s profile and picks (the Search tab's View profile lands here). */
    fun showProfile(id: Uuid) {
        if (loading) return
        uuidField.text = id.toString()
        currentAvatar = id
        loading = true
        loadButton.isEnabled = false
        statusLabel.text = "Loading profile…"
        profileArea.text = ""
        pickDetailArea.text = ""
        pickModel.clear()
        picks = emptyList()
        currentPickDetail = null
        teleportPickButton.isEnabled = false
        panelScope.launch {
            try {
                val result = fetchProfileBundle(
                    requestProfile = { session.requestProfile(id) },
                    requestPicks = { session.requestPicks(id) },
                    requestNotes = { session.requestNotes(id) },
                )
                val profile = result.profile
                val fetchedPicks = result.picks
                val notes = result.notes
                SwingUtilities.invokeLater {
                    if (profile == null) {
                        statusLabel.text = "The grid did not send a profile for this resident."
                    } else {
                        val name = session.nameOf(id) ?: id.toString()
                        profileArea.text = profileText(name, profile, notes)
                        profileArea.caretPosition = 0
                        statusLabel.text = "Profile loaded."
                    }
                    if (fetchedPicks != null) {
                        picks = fetchedPicks
                        fetchedPicks.forEach { pickModel.addElement(pickLine(it)) }
                        if (profile != null) {
                            statusLabel.text = "Profile loaded — ${fetchedPicks.size} pick(s)."
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Profile failed: ${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                SwingUtilities.invokeLater {
                    loading = false
                    loadButton.isEnabled = true
                    payButton.isEnabled = currentAvatar != null
                    shareButton.isEnabled = currentAvatar != null
                }
            }
        }
    }

    private fun loadPickDetail(creatorId: Uuid, pick: ProfilePick) {
        currentPickDetail = null
        teleportPickButton.isEnabled = false
        pickDetailArea.text = "Loading pick…"
        panelScope.launch {
            try {
                val detail = session.requestPickDetail(creatorId, pick.id)
                SwingUtilities.invokeLater {
                    currentPickDetail = detail
                    teleportPickButton.isEnabled = detail != null && detail.simName.isNotBlank()
                    pickDetailArea.text =
                        if (detail == null) "The grid did not send this pick's detail." else pickDetailText(detail)
                    pickDetailArea.caretPosition = 0
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    currentPickDetail = null
                    teleportPickButton.isEnabled = false
                    pickDetailArea.text = "Pick failed: ${e.message ?: e.javaClass.simpleName}"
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
        val form = JPanel(GridBagLayout())
        val rowInsets = Insets(3, 6, 3, 6)
        PcAccessibleControls.accessibleFormRow(form, 0, "Name contains", nameField, insets = rowInsets)
        PcAccessibleControls.accessibleFormRow(form, 1, "Owner contains", ownerField, insets = rowInsets)
        PcAccessibleControls.accessibleFormRow(form, 2, "Description contains", descField, insets = rowInsets)
        PcAccessibleControls.accessibleFormRow(form, 3, "Within (m)", withinField, insets = rowInsets)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT))
        buttons.add(searchButton)
        buttons.add(loadNamesButton)
        buttons.add(derenderButton)
        buttons.add(restoreButton)
        buttons.add(blacklistButton)
        buttons.add(teleportButton)
        buttons.add(payButton)
        val north = JPanel(BorderLayout())
        north.add(form, BorderLayout.CENTER)
        north.add(buttons, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)
        resultList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        add(JScrollPane(resultList), BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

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
            statusLabel.text = "Teleporting to ${region} (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})…"
            panelScope.launch {
                try {
                    session.teleport(region, pos.x, pos.y, pos.z)
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Teleporting to ${region} (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})."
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
