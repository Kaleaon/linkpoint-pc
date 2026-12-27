package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.NearbyAvatar
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** How a resident was recently encountered in the active session. */
enum class RecentSource(val wire: String, val label: String) {
    LOCAL_CHAT("chat", "Chat"),
    IM("im", "IM"),
    NEARBY("nearby", "Nearby"),
    REGION_LEAVE("leave", "Left region"),
    ;

    companion object {
        fun fromWire(wire: String): RecentSource =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: NEARBY
    }
}

/** Filter chips for [RecentPeoplePanel]. */
enum class RecentPeopleFilter(val label: String) {
    ALL("All"),
    CHAT("Chat"),
    IM("IM"),
    NEARBY("Nearby"),
    ;

    fun matches(source: RecentSource): Boolean = when (this) {
        ALL -> true
        CHAT -> source == RecentSource.LOCAL_CHAT
        IM -> source == RecentSource.IM
        NEARBY -> source == RecentSource.NEARBY || source == RecentSource.REGION_LEAVE
    }
}

/** Sort modes for [RecentPeoplePanel]. */
enum class RecentPeopleSort(val label: String) {
    RECENCY("Most recent"),
    NAME("Name (A–Z)"),
    ;

    override fun toString(): String = PcStrings.desktop(label)
}

/** One resident tracked by [RecentPeopleTracker]. */
data class RecentPerson(
    val id: Uuid,
    val name: String,
    val lastSeenMs: Long,
    val source: RecentSource,
    val regionName: String? = null,
    val count: Int = 1,
)

/**
 * Bounded 200-entry tracker for recently encountered residents, ported from
 * Linkpoint Android's `RecentPeopleTracker`.
 *
 * Derives all entries purely from existing `ViewerSession` streams (local chat,
 * IM, nearby radar, and region-leave transitions) with zero extra grid packets.
 */
class RecentPeopleTracker(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<Uuid, RecentPerson>()
    private var lastProcessedChatId: Long = 0L
    private var lastNearbyMap: Map<Uuid, NearbyAvatar> = emptyMap()

    /** Record or merge a single resident encounter. Ignores [Uuid.ZERO] and [selfId]. */
    fun record(
        id: Uuid,
        name: String?,
        source: RecentSource,
        regionName: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
        selfId: Uuid? = null,
    ): Boolean {
        if (id == Uuid.ZERO || (selfId != null && id == selfId)) return false
        synchronized(lock) {
            val cleanName = name?.trim().orEmpty()
            val existing = entries[id]
            val resolvedName = when {
                cleanName.isNotEmpty() -> cleanName
                existing != null && existing.name.isNotBlank() -> existing.name
                else -> id.toString()
            }
            val resolvedRegion = regionName?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.regionName
            val nextLastSeen = if (existing != null) maxOf(existing.lastSeenMs, timestampMs) else timestampMs
            val nextCount = (existing?.count ?: 0) + 1
            entries[id] = RecentPerson(
                id = id,
                name = resolvedName,
                lastSeenMs = nextLastSeen,
                source = source,
                regionName = resolvedRegion,
                count = nextCount,
            )
            trimToLimitLocked()
            return true
        }
    }

    /**
     * Consume a `session.chat` snapshot, recording fresh `LOCAL` and `IM` entries
     * above the watermark so scrollback re-emissions are never double-counted.
     */
    fun onChatSnapshot(
        chatEntries: List<ChatEntry>,
        selfId: Uuid?,
        regionName: String?,
        nameResolver: (Uuid) -> String? = { null },
    ): Boolean {
        var changed = false
        synchronized(lock) {
            for (entry in chatEntries) {
                if (entry.id <= lastProcessedChatId) continue
                lastProcessedChatId = entry.id
                if (entry.outgoing) continue
                val senderId = entry.fromId ?: continue
                if (senderId == Uuid.ZERO || (selfId != null && senderId == selfId)) continue
                val source = when (entry.kind) {
                    ChatKind.LOCAL -> RecentSource.LOCAL_CHAT
                    ChatKind.IM -> RecentSource.IM
                    else -> continue
                }
                val displayName = entry.fromName.trim().ifEmpty { nameResolver(senderId) ?: senderId.toString() }
                if (record(senderId, displayName, source, regionName, entry.timestampMs, selfId)) {
                    changed = true
                }
            }
        }
        return changed
    }

    /**
     * Consume a `session.nearby` snapshot, recording newly visible nearby avatars
     * and avatars that departed the region/radar since the previous snapshot.
     */
    fun onNearbySnapshot(
        nearby: List<NearbyAvatar>,
        selfId: Uuid?,
        regionName: String?,
        nowMs: Long = System.currentTimeMillis(),
        nameResolver: (Uuid) -> String? = { null },
    ): Boolean {
        var changed = false
        synchronized(lock) {
            val currentMap = LinkedHashMap<Uuid, NearbyAvatar>(nearby.size)
            for (av in nearby) {
                if (av.id == Uuid.ZERO || (selfId != null && av.id == selfId)) continue
                currentMap[av.id] = av
                val previous = lastNearbyMap[av.id]
                val resolvedName = av.name?.trim()?.takeIf { it.isNotEmpty() }
                    ?: nameResolver(av.id)
                if (previous == null) {
                    if (record(av.id, resolvedName, RecentSource.NEARBY, regionName, nowMs, selfId)) {
                        changed = true
                    }
                } else if (resolvedName != null) {
                    val existing = entries[av.id]
                    if (existing != null && (existing.name == av.id.toString() || existing.name.isBlank())) {
                        entries[av.id] = existing.copy(name = resolvedName)
                        changed = true
                    }
                }
            }
            for ((leftId, leftAvatar) in lastNearbyMap) {
                if (leftId !in currentMap) {
                    val resolvedName = leftAvatar.name?.trim()?.takeIf { it.isNotEmpty() }
                        ?: nameResolver(leftId)
                    if (record(leftId, resolvedName, RecentSource.REGION_LEAVE, regionName, nowMs, selfId)) {
                        changed = true
                    }
                }
            }
            lastNearbyMap = currentMap
        }
        return changed
    }

    /** Replace in-memory state from a persisted snapshot (e.g. on account login). */
    fun restore(persisted: List<RecentPerson>, selfId: Uuid? = null) {
        synchronized(lock) {
            entries.clear()
            for (p in persisted.sortedByDescending { it.lastSeenMs }) {
                if (p.id == Uuid.ZERO || (selfId != null && p.id == selfId)) continue
                entries[p.id] = p
                if (entries.size >= maxEntries) break
            }
            trimToLimitLocked()
        }
    }

    /** Clear all in-memory entries and stream watermarks (e.g. logout or Clear action). */
    fun clear() {
        synchronized(lock) {
            entries.clear()
            lastProcessedChatId = 0L
            lastNearbyMap = emptyMap()
        }
    }

    /** Return all tracked residents ordered by most recent first. */
    fun snapshot(): List<RecentPerson> = synchronized(lock) {
        entries.values.sortedByDescending { it.lastSeenMs }
    }

    /** Filter by source & name/region query and apply [sort]. */
    fun filterAndSort(
        filter: RecentPeopleFilter,
        query: String,
        sort: RecentPeopleSort,
    ): List<RecentPerson> {
        val q = query.trim().lowercase()
        val filtered = snapshot().filter { person ->
            filter.matches(person.source) && (
                q.isEmpty() ||
                    person.name.lowercase().contains(q) ||
                    person.regionName?.lowercase()?.contains(q) == true ||
                    person.id.toString().lowercase().contains(q)
                )
        }
        return when (sort) {
            RecentPeopleSort.RECENCY -> filtered.sortedByDescending { it.lastSeenMs }
            RecentPeopleSort.NAME -> filtered.sortedWith(
                compareBy<RecentPerson> { it.name.lowercase() }.thenByDescending { it.lastSeenMs },
            )
        }
    }

    private fun trimToLimitLocked() {
        if (entries.size <= maxEntries) return
        val keep = entries.values
            .sortedByDescending { it.lastSeenMs }
            .take(maxEntries)
        entries.clear()
        for (p in keep) {
            entries[p.id] = p
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 200
    }
}

/**
 * Line-oriented codec for persisting [RecentPerson] snapshots via [AtomicFiles].
 * Format per line: `uuid\tlastSeenMs\tsource\tcount\tescapedName\tescapedRegion`
 */
object RecentPeopleCodec {
    private const val HEADER = "LINKPOINT_RECENT_PEOPLE_V1"

    private fun escapeField(raw: String): String =
        raw.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

    private fun unescapeField(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    '\\' -> sb.append('\\')
                    else -> sb.append(raw[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(entries: List<RecentPerson>, maxEntries: Int = RecentPeopleTracker.DEFAULT_MAX_ENTRIES): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        for (p in entries.sortedByDescending { it.lastSeenMs }.take(maxEntries)) {
            sb.append(p.id).append('\t')
                .append(p.lastSeenMs).append('\t')
                .append(p.source.wire).append('\t')
                .append(p.count.coerceAtLeast(1)).append('\t')
                .append(escapeField(p.name)).append('\t')
                .append(escapeField(p.regionName.orEmpty()))
                .append('\n')
        }
        return sb.toString()
    }

    fun decode(raw: String?): List<RecentPerson> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<RecentPerson>()
        val lines = raw.lineSequence()
        for (line in lines) {
            if (line.isBlank() || line == HEADER) continue
            val parts = line.split('\t')
            if (parts.size < 5) continue
            val id = runCatching { Uuid.fromString(parts[0].trim()) }.getOrNull() ?: continue
            val ts = parts[1].trim().toLongOrNull() ?: continue
            val source = RecentSource.fromWire(parts[2].trim())
            val count = parts[3].trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
            val name = unescapeField(parts[4]).ifBlank { id.toString() }
            val region = parts.getOrNull(5)?.let { unescapeField(it) }?.takeIf { it.isNotBlank() }
            out.add(RecentPerson(id, name, ts, source, region, count))
        }
        return out
    }
}

/** Per-account, grid-scoped persistence for [RecentPeopleTracker] over [AtomicFiles]. */
object RecentPeopleStore {
    fun fileFor(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, "recent-people-${accountSlug(gridKey, username)}.txt")

    fun load(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): List<RecentPerson> =
        RecentPeopleCodec.decode(AtomicFiles.readTextOrNull(fileFor(gridKey, username, dir)))

    fun save(
        gridKey: String,
        username: String,
        entries: List<RecentPerson>,
        dir: File = AtomicFiles.appDir(),
    ): Boolean = AtomicFiles.writeText(fileFor(gridKey, username, dir), RecentPeopleCodec.encode(entries))
}

/**
 * Dockable/tabbed Recent People panel (`"recent_people"`):
 * source filters (`All`, `Chat`, `IM`, `Nearby`), live name search, recency or
 * alphabetical sort, Clear history action, and one-click Profile, IM, Pay, and
 * Share resident quick actions.
 */
class RecentPeoplePanel(
    private val tracker: RecentPeopleTracker,
    private val onViewProfile: (Uuid) -> Unit,
    private val onStartIm: (Uuid) -> Unit,
    private val onPayResident: (Uuid, String) -> Unit,
    private val onShareWithResident: (Uuid, String) -> Unit,
    private val onClearPersisted: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var activeFilter: RecentPeopleFilter = RecentPeopleFilter.ALL
    private val searchField = PcAccessibleControls.accessibleTextField(
        label = PcStrings.desktop("Search recent residents"),
        columns = 18,
    )
    private val sortCombo = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Sort recent residents"),
        items = RecentPeopleSort.entries.toTypedArray(),
    )
    private val clearButton = JButton(PcStrings.desktop("Clear"))
    private val listModel = DefaultListModel<RecentPerson>()
    private val peopleList = JList(listModel)
    private val profileButton = JButton(PcStrings.desktop("Profile"))
    private val imButton = JButton(PcStrings.desktop("IM"))
    private val payButton = JButton(PcStrings.desktop("Pay L$…"))
    private val shareButton = JButton(PcStrings.desktop("Share item…"))
    private val statusLabel = JLabel(PcStrings.desktop("No recent residents recorded yet."))

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    init {
        name = "recent_people_panel"
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val filterBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val filterGroup = ButtonGroup()
        for (filter in RecentPeopleFilter.entries) {
            val btn = JToggleButton(PcStrings.desktop(filter.label), filter == RecentPeopleFilter.ALL)
            btn.accessibleContext.accessibleName = PcStrings.desktop("Filter by ${filter.label}")
            btn.addActionListener {
                activeFilter = filter
                refresh()
            }
            filterGroup.add(btn)
            filterBar.add(btn)
        }

        val searchBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        searchBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Search:"), searchField))
        searchBar.add(searchField)
        searchBar.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Sort:"), sortCombo))
        searchBar.add(sortCombo)
        searchBar.add(clearButton)

        val north = JPanel(BorderLayout(4, 4))
        north.add(filterBar, BorderLayout.NORTH)
        north.add(searchBar, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)

        peopleList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        peopleList.accessibleContext.accessibleName = PcStrings.desktop("Recent residents list")
        peopleList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? RecentPerson)?.let { p ->
                    val time = runCatching { timeFormatter.format(Instant.ofEpochMilli(p.lastSeenMs)) }.getOrDefault("")
                    val regionSuffix = p.regionName?.let { " · $it" } ?: ""
                    text = "${p.name}  [${PcStrings.desktop(p.source.label)}]$regionSuffix  ($time)"
                }
                return c
            }
        }
        add(JScrollPane(peopleList), BorderLayout.CENTER)

        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actionBar.add(profileButton)
        actionBar.add(imButton)
        actionBar.add(payButton)
        actionBar.add(shareButton)

        val south = JPanel(BorderLayout(4, 2))
        south.add(actionBar, BorderLayout.NORTH)
        south.add(statusLabel, BorderLayout.SOUTH)
        add(south, BorderLayout.SOUTH)

        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = refresh()
            override fun removeUpdate(e: DocumentEvent) = refresh()
            override fun changedUpdate(e: DocumentEvent) = refresh()
        })
        sortCombo.addActionListener { refresh() }
        peopleList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateActionButtons()
        }
        clearButton.addActionListener {
            val confirm = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktop("Clear all recorded recent residents for this account?"),
                PcStrings.desktop("Clear Recent People"),
                JOptionPane.YES_NO_OPTION,
            )
            if (confirm == JOptionPane.YES_OPTION) {
                tracker.clear()
                onClearPersisted()
                refresh()
                onStatus(PcStrings.desktop("Recent People cleared."))
            }
        }
        profileButton.addActionListener {
            selectedPerson()?.let { onViewProfile(it.id) }
        }
        imButton.addActionListener {
            selectedPerson()?.let { onStartIm(it.id) }
        }
        payButton.addActionListener {
            selectedPerson()?.let { onPayResident(it.id, it.name) }
        }
        shareButton.addActionListener {
            selectedPerson()?.let { onShareWithResident(it.id, it.name) }
        }

        refresh()
    }

    private fun selectedPerson(): RecentPerson? = peopleList.selectedValue

    private fun updateActionButtons() {
        val hasSelection = selectedPerson() != null
        profileButton.isEnabled = hasSelection
        imButton.isEnabled = hasSelection
        payButton.isEnabled = hasSelection
        shareButton.isEnabled = hasSelection
    }

    /** Re-read [tracker] with active filter, search query, and sort order. */
    fun refresh() {
        val selectedId = selectedPerson()?.id
        val sort = (sortCombo.selectedItem as? RecentPeopleSort) ?: RecentPeopleSort.RECENCY
        val items = tracker.filterAndSort(activeFilter, searchField.text, sort)
        listModel.clear()
        items.forEach { listModel.addElement(it) }
        if (selectedId != null) {
            val idx = items.indexOfFirst { it.id == selectedId }
            if (idx >= 0) peopleList.selectedIndex = idx
        }
        val total = tracker.snapshot().size
        statusLabel.text = if (total == 0) {
            PcStrings.desktop("No recent residents recorded yet.")
        } else {
            PcStrings.desktop("Showing ${items.size} of $total recent resident(s).")
        }
        updateActionButtons()
    }
}
