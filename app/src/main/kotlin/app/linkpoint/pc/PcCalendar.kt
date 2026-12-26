package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.time.Instant as KInstant

/** Timezone choice for composing manual calendar invites. */
enum class CalendarTimeZoneMode(val label: String) {
    SLT("SLT (Second Life Time)"),
    LOCAL("Local time"),
    ;

    fun zoneId(): ZoneId = when (this) {
        SLT -> ZoneId.of("America/Los_Angeles")
        LOCAL -> ZoneId.systemDefault()
    }

    override fun toString(): String = PcStrings.desktop(label)
}

/** Teleport reminder lead-time presets matching Linkpoint Android's `EventReminderDialog`. */
enum class ReminderLeadMinutes(val minutes: Int, val label: String) {
    M15(15, "15 minutes before"),
    M30(30, "30 minutes before"),
    H1(60, "1 hour before"),
    ;

    override fun toString(): String = PcStrings.desktop(label)

    companion object {
        fun fromMinutes(minutes: Int): ReminderLeadMinutes =
            entries.firstOrNull { it.minutes == minutes } ?: M15
    }
}

/** One persisted event teleport reminder scoped to a specific account and grid. */
data class ScheduledEventReminder(
    val id: String,
    val title: String,
    val slurl: String,
    val description: String,
    val startEpochMs: Long,
    val durationMinutes: Int,
    val leadMinutes: Int,
    val gridKey: String,
    val accountScope: String,
    val fired: Boolean = false,
) {
    val triggerEpochMs: Long
        get() = startEpochMs - leadMinutes.coerceAtLeast(1) * 60_000L
}

/** Result of validating manual calendar event form fields. */
sealed class CalendarEventValidation {
    data class Valid(
        val title: String,
        val slurl: String,
        val description: String,
        val startEpochMs: Long,
        val durationMinutes: Int,
        val leadMinutes: Int,
    ) : CalendarEventValidation()

    data class Invalid(val message: String) : CalendarEventValidation()
}

/** Pure manual invite validation and `.ics` generation backed by [Ics.build] and [Ics.fileName]. */
object PcCalendarIcs {
    private val DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME_FMT = DateTimeFormatter.ofPattern("H:mm")

    fun validateDraft(
        titleRaw: String,
        slurlRaw: String,
        dateRaw: String,
        timeRaw: String,
        timeZoneMode: CalendarTimeZoneMode,
        durationMinutes: Int,
        descriptionRaw: String,
        leadMinutes: Int,
    ): CalendarEventValidation {
        val title = titleRaw.trim()
        if (title.isEmpty()) {
            return CalendarEventValidation.Invalid(PcStrings.desktop("Enter an event title."))
        }
        val date = runCatching { LocalDate.parse(dateRaw.trim(), DATE_FMT) }.getOrNull()
            ?: return CalendarEventValidation.Invalid(PcStrings.desktop("Enter a valid date (YYYY-MM-DD)."))
        val time = runCatching { LocalTime.parse(timeRaw.trim(), TIME_FMT) }.getOrNull()
            ?: return CalendarEventValidation.Invalid(PcStrings.desktop("Enter a valid 24-hour time (HH:MM)."))
        if (durationMinutes !in 15..1440) {
            return CalendarEventValidation.Invalid(PcStrings.desktop("Duration must be between 15 and 1440 minutes."))
        }
        val slurl = slurlRaw.trim()
        val startMs = LocalDateTime.of(date, time).atZone(timeZoneMode.zoneId()).toInstant().toEpochMilli()
        return CalendarEventValidation.Valid(
            title = title,
            slurl = slurl,
            description = descriptionRaw.trim(),
            startEpochMs = startMs,
            durationMinutes = durationMinutes,
            leadMinutes = leadMinutes,
        )
    }

    /** Build an RFC 5545 `.ics` document using `linkpoint-base`'s [Ics.build]. */
    fun buildIcs(
        uid: String,
        title: String,
        slurl: String,
        description: String,
        startEpochMs: Long,
        durationMinutes: Int,
        leadMinutes: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val start = KInstant.fromEpochMilliseconds(startEpochMs)
        val end = KInstant.fromEpochMilliseconds(startEpochMs + durationMinutes.coerceAtLeast(15) * 60_000L)
        val stamp = KInstant.fromEpochMilliseconds(nowMs)
        val fullDesc = buildString {
            if (description.isNotBlank()) append(description.trim())
            if (slurl.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append("SLurl: ").append(slurl.trim())
            }
        }.ifBlank { null }
        return Ics.build(
            IcsEvent(
                uid = uid,
                summary = title.trim(),
                start = start,
                end = end,
                description = fullDesc,
                location = slurl.trim().ifBlank { null },
                stamp = stamp,
                reminders = listOf(leadMinutes.coerceIn(1, 40320)),
            ),
        )
    }

    fun suggestedFileName(title: String): String = Ics.fileName(title)
}

/**
 * Per-account, grid-scoped persistence for [ScheduledEventReminder] via [AtomicFiles].
 */
object CalendarReminderStore {
    private const val HEADER = "LINKPOINT_CALENDAR_REMINDERS_V1"

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    '\\' -> sb.append('\\')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    fun fileFor(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, "calendar-reminders-${accountSlug(gridKey, username)}.txt")

    fun encode(reminders: List<ScheduledEventReminder>): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        for (r in reminders.sortedBy { it.startEpochMs }) {
            sb.append(escape(r.id)).append('\t')
                .append(r.startEpochMs).append('\t')
                .append(r.durationMinutes).append('\t')
                .append(r.leadMinutes).append('\t')
                .append(if (r.fired) "1" else "0").append('\t')
                .append(escape(r.gridKey)).append('\t')
                .append(escape(r.accountScope)).append('\t')
                .append(escape(r.title)).append('\t')
                .append(escape(r.slurl)).append('\t')
                .append(escape(r.description))
                .append('\n')
        }
        return sb.toString()
    }

    fun decode(raw: String?): List<ScheduledEventReminder> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<ScheduledEventReminder>()
        for (line in raw.lineSequence()) {
            if (line.isBlank() || line == HEADER) continue
            val parts = line.split('\t')
            if (parts.size < 10) continue
            val id = unescape(parts[0]).ifBlank { continue }
            val startMs = parts[1].trim().toLongOrNull() ?: continue
            val dur = parts[2].trim().toIntOrNull()?.coerceIn(15, 1440) ?: 60
            val lead = parts[3].trim().toIntOrNull()?.coerceIn(1, 1440) ?: 15
            val fired = parts[4].trim() == "1"
            val gridKey = unescape(parts[5])
            val accountScope = unescape(parts[6])
            val title = unescape(parts[7])
            val slurl = unescape(parts[8])
            val desc = unescape(parts[9])
            out.add(ScheduledEventReminder(id, title, slurl, desc, startMs, dur, lead, gridKey, accountScope, fired))
        }
        return out
    }

    fun load(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): List<ScheduledEventReminder> =
        decode(AtomicFiles.readTextOrNull(fileFor(gridKey, username, dir)))

    fun save(
        gridKey: String,
        username: String,
        reminders: List<ScheduledEventReminder>,
        dir: File = AtomicFiles.appDir(),
    ): Boolean = AtomicFiles.writeText(fileFor(gridKey, username, dir), encode(reminders))

    /**
     * Verify that [reminder] belongs to [currentGridKey] before teleporting so
     * cross-grid reminders never teleport blindly on the wrong grid.
     */
    fun isGridScopeMatch(reminder: ScheduledEventReminder, currentGridKey: String): Boolean {
        val expected = reminder.gridKey.trim()
        val actual = currentGridKey.trim()
        return expected.isNotEmpty() && expected.equals(actual, ignoreCase = true)
    }
}

/** Pure reminder scheduler that evaluates due reminders and marks them fired once. */
class CalendarReminderScheduler(
    initialReminders: List<ScheduledEventReminder> = emptyList(),
) {
    private val lock = Any()
    private val reminders = ArrayList(initialReminders)

    fun list(): List<ScheduledEventReminder> = synchronized(lock) {
        reminders.sortedBy { it.startEpochMs }
    }

    fun add(reminder: ScheduledEventReminder) {
        synchronized(lock) {
            reminders.removeAll { it.id == reminder.id }
            reminders.add(reminder)
        }
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        reminders.removeAll { it.id == id }
    }

    fun replaceAll(next: List<ScheduledEventReminder>) {
        synchronized(lock) {
            reminders.clear()
            reminders.addAll(next)
        }
    }

    /**
     * Return all unfired reminders matching [currentGridKey] whose [ScheduledEventReminder.triggerEpochMs]
     * is `<= nowMs` and whose event has not ended yet, marking them as fired.
     */
    fun pollDue(nowMs: Long, currentGridKey: String): List<ScheduledEventReminder> = synchronized(lock) {
        val due = ArrayList<ScheduledEventReminder>()
        for (i in reminders.indices) {
            val r = reminders[i]
            if (r.fired) continue
            if (!CalendarReminderStore.isGridScopeMatch(r, currentGridKey)) continue
            val endMs = r.startEpochMs + r.durationMinutes.coerceAtLeast(15) * 60_000L
            if (nowMs >= r.triggerEpochMs && nowMs <= endMs) {
                val firedReminder = r.copy(fired = true)
                reminders[i] = firedReminder
                due.add(firedReminder)
            }
        }
        due
    }
}

/**
 * Dockable/tabbed Calendar panel (`"calendar"`):
 * manual in-world invite composer, `.ics` export via [Ics.build] and [Ics.fileName],
 * and upcoming teleport reminders (`15m`, `30m`, `1h`) with grid-scope-verified
 * one-click teleport.
 */
class CalendarPanel(
    private val scheduler: CalendarReminderScheduler,
    private val gridKey: String,
    private val accountScope: String,
    private val currentLocationSlurlProvider: () -> String? = { null },
    private val onPersist: (List<ScheduledEventReminder>) -> Unit = {},
    private val onTeleportReminder: (ScheduledEventReminder) -> TeleportResolution = {
        TeleportResolution.Unavailable(PcStrings.desktop("Teleport handler not wired."))
    },
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private val titleField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Event title"), columns = 22)
    private val slurlField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Event SLurl"), columns = 22)
    private val useCurrentLocButton = JButton(PcStrings.desktop("Current")).apply {
        toolTipText = PcStrings.desktop("Use current region location")
    }
    private val dateField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Event date (YYYY-MM-DD)"), columns = 12)
    private val timeField = PcAccessibleControls.accessibleTextField(PcStrings.desktop("Event start time (HH:MM)"), columns = 8)
    private val tzCombo = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Event time zone"),
        items = CalendarTimeZoneMode.entries.toTypedArray(),
    )
    private val durationSpinner = PcAccessibleControls.accessibleSpinner(
        label = PcStrings.desktop("Duration in minutes"),
        model = SpinnerNumberModel(60, 15, 1440, 15),
    )
    private val leadCombo = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Reminder lead time"),
        items = ReminderLeadMinutes.entries.toTypedArray(),
    )
    private val descArea = JTextArea(4, 24).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = PcStrings.desktop("Event description")
    }
    private val exportIcsButton = JButton(PcStrings.desktop("Export .ics…"))
    private val saveReminderButton = JButton(PcStrings.desktop("Save reminder"))

    private val reminderModel = DefaultListModel<ScheduledEventReminder>()
    private val reminderList = JList(reminderModel)
    private val teleportButton = JButton(PcStrings.desktop("Teleport")).apply {
        toolTipText = PcStrings.desktop("Teleport to selected event")
    }
    private val exportSelectedButton = JButton(PcStrings.desktop("Export .ics…")).apply {
        toolTipText = PcStrings.desktop("Export selected event to .ics")
    }
    private val deleteReminderButton = JButton(PcStrings.desktop("Delete")).apply {
        toolTipText = PcStrings.desktop("Delete selected reminder")
    }
    private val statusLabel = JLabel(PcStrings.desktop("Create an event invite (.ics) or schedule a teleport reminder."))

    private val displayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

    init {
        name = "calendar_panel"
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        // Default date/time to next upcoming hour in SLT.
        val nextHour = LocalDateTime.now(CalendarTimeZoneMode.SLT.zoneId()).plusHours(1).withMinute(0).withSecond(0)
        dateField.text = nextHour.toLocalDate().toString()
        timeField.text = String.format("%02d:%02d", nextHour.hour, nextHour.minute)

        val form = JPanel(GridBagLayout())
        form.border = BorderFactory.createTitledBorder(PcStrings.desktop("Manual Event Invite & Reminder"))
        val gbc = GridBagConstraints().apply {
            insets = Insets(3, 4, 3, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }

        fun addRow(row: Int, labelText: String, comp: javax.swing.JComponent, extra: javax.swing.JComponent? = null) {
            gbc.gridx = 0
            gbc.gridy = row
            gbc.weightx = 0.0
            form.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop(labelText), comp), gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            if (extra == null) {
                gbc.gridwidth = 2
                form.add(comp, gbc)
                gbc.gridwidth = 1
            } else {
                form.add(comp, gbc)
                gbc.gridx = 2
                gbc.weightx = 0.0
                form.add(extra, gbc)
            }
        }

        addRow(0, "Title:", titleField)
        addRow(1, "SLurl:", slurlField, useCurrentLocButton)
        addRow(2, "Date (YYYY-MM-DD):", dateField)
        addRow(3, "Start time (HH:MM):", timeField, tzCombo)
        addRow(4, "Duration (min):", durationSpinner)
        addRow(5, "Reminder:", leadCombo)

        gbc.gridx = 0
        gbc.gridy = 6
        gbc.weightx = 0.0
        gbc.anchor = GridBagConstraints.NORTHWEST
        form.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Description:"), descArea), gbc)
        gbc.gridx = 1
        gbc.gridwidth = 2
        gbc.weightx = 1.0
        gbc.weighty = 1.0
        gbc.fill = GridBagConstraints.BOTH
        form.add(JScrollPane(descArea), gbc)
        gbc.gridwidth = 1
        gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL

        val formButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        formButtons.add(saveReminderButton)
        formButtons.add(exportIcsButton)

        val leftPane = JPanel(BorderLayout(4, 4))
        leftPane.add(form, BorderLayout.CENTER)
        leftPane.add(formButtons, BorderLayout.SOUTH)

        reminderList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        reminderList.accessibleContext.accessibleName = PcStrings.desktop("Upcoming teleport reminders")
        reminderList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? ScheduledEventReminder)?.let { r ->
                    val startStr = runCatching { displayFmt.format(Instant.ofEpochMilli(r.startEpochMs)) }.getOrDefault("")
                    val statusTag = if (r.fired) PcStrings.desktop("Triggered") else "${r.leadMinutes}m"
                    val scopeWarn = if (CalendarReminderStore.isGridScopeMatch(r, gridKey)) "" else " [${r.gridKey}]"
                    text = "${r.title} · $startStr ($statusTag)$scopeWarn"
                }
                return c
            }
        }
        val rightActions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightActions.add(teleportButton)
        rightActions.add(exportSelectedButton)
        rightActions.add(deleteReminderButton)

        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Upcoming Reminders"))
        rightPane.add(JScrollPane(reminderList), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 430
        split.resizeWeight = 0.52
        add(split, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        useCurrentLocButton.addActionListener {
            val slurl = currentLocationSlurlProvider()
            if (slurl.isNullOrBlank()) {
                setStatus(PcStrings.desktop("Current region location is unavailable."))
            } else {
                slurlField.text = slurl
                setStatus(PcStrings.desktop("Filled SLurl from current region."))
            }
        }
        exportIcsButton.addActionListener { exportComposerIcs() }
        saveReminderButton.addActionListener { saveReminderFromComposer() }
        reminderList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateReminderButtons()
        }
        teleportButton.addActionListener {
            val selected = reminderList.selectedValue ?: return@addActionListener
            if (!CalendarReminderStore.isGridScopeMatch(selected, gridKey)) {
                setStatus(PcStrings.desktop("Blocked cross-grid teleport: reminder belongs to ${selected.gridKey}."))
                return@addActionListener
            }
            if (selected.slurl.isBlank()) {
                setStatus(PcStrings.desktop("This reminder has no SLurl to teleport to."))
                return@addActionListener
            }
            val resolution = onTeleportReminder(selected)
            applyTeleportResolution(resolution, statusLabel, onStatus)
        }
        exportSelectedButton.addActionListener {
            val selected = reminderList.selectedValue ?: return@addActionListener
            val ics = PcCalendarIcs.buildIcs(
                uid = "${selected.id}@linkpoint",
                title = selected.title,
                slurl = selected.slurl,
                description = selected.description,
                startEpochMs = selected.startEpochMs,
                durationMinutes = selected.durationMinutes,
                leadMinutes = selected.leadMinutes,
            )
            writeIcsWithChooser(selected.title, ics)
        }
        deleteReminderButton.addActionListener {
            val selected = reminderList.selectedValue ?: return@addActionListener
            scheduler.remove(selected.id)
            onPersist(scheduler.list())
            refreshReminders()
            setStatus(PcStrings.desktop("Deleted reminder: ${selected.title}"))
        }

        refreshReminders()
    }

    private fun validateCurrentDraft(): CalendarEventValidation.Valid? {
        val tz = (tzCombo.selectedItem as? CalendarTimeZoneMode) ?: CalendarTimeZoneMode.SLT
        val lead = ((leadCombo.selectedItem as? ReminderLeadMinutes) ?: ReminderLeadMinutes.M15).minutes
        val duration = (durationSpinner.value as? Number)?.toInt() ?: 60
        return when (
            val res = PcCalendarIcs.validateDraft(
                titleRaw = titleField.text,
                slurlRaw = slurlField.text,
                dateRaw = dateField.text,
                timeRaw = timeField.text,
                timeZoneMode = tz,
                durationMinutes = duration,
                descriptionRaw = descArea.text,
                leadMinutes = lead,
            )
        ) {
            is CalendarEventValidation.Valid -> res
            is CalendarEventValidation.Invalid -> {
                setStatus(res.message)
                null
            }
        }
    }

    private fun exportComposerIcs() {
        val valid = validateCurrentDraft() ?: return
        val ics = PcCalendarIcs.buildIcs(
            uid = "${Uuid.random()}@linkpoint",
            title = valid.title,
            slurl = valid.slurl,
            description = valid.description,
            startEpochMs = valid.startEpochMs,
            durationMinutes = valid.durationMinutes,
            leadMinutes = valid.leadMinutes,
        )
        writeIcsWithChooser(valid.title, ics)
    }

    private fun saveReminderFromComposer() {
        val valid = validateCurrentDraft() ?: return
        val reminder = ScheduledEventReminder(
            id = Uuid.random().toString(),
            title = valid.title,
            slurl = valid.slurl,
            description = valid.description,
            startEpochMs = valid.startEpochMs,
            durationMinutes = valid.durationMinutes,
            leadMinutes = valid.leadMinutes,
            gridKey = gridKey,
            accountScope = accountScope,
            fired = false,
        )
        scheduler.add(reminder)
        onPersist(scheduler.list())
        refreshReminders()
        setStatus(PcStrings.desktop("Saved reminder for ${valid.title} (${valid.leadMinutes}m before start)."))
    }

    private fun writeIcsWithChooser(title: String, icsBody: String) {
        val chooser = JFileChooser()
        chooser.dialogTitle = PcStrings.desktop("Export Calendar Event (.ics)")
        chooser.fileFilter = FileNameExtensionFilter(PcStrings.desktop("iCalendar files (*.ics)"), "ics")
        chooser.selectedFile = File(PcCalendarIcs.suggestedFileName(title))
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val target = chooser.selectedFile.let { f ->
            if (f.name.endsWith(".ics", ignoreCase = true)) f else File(f.parentFile, "${f.name}.ics")
        }
        val ok = AtomicFiles.writeText(target, icsBody)
        if (ok) {
            setStatus(PcStrings.desktop("Exported ${target.name}."))
        } else {
            JOptionPane.showMessageDialog(
                this,
                PcStrings.desktop("Could not write ${target.absolutePath}."),
                PcStrings.desktop("Export Failed"),
                JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    private fun setStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    private fun updateReminderButtons() {
        val sel = reminderList.selectedValue
        teleportButton.isEnabled = sel != null && sel.slurl.isNotBlank()
        exportSelectedButton.isEnabled = sel != null
        deleteReminderButton.isEnabled = sel != null
    }

    /** Refresh the upcoming reminders list from [scheduler]. */
    fun refreshReminders() {
        val selectedId = reminderList.selectedValue?.id
        val items = scheduler.list()
        reminderModel.clear()
        items.forEach { reminderModel.addElement(it) }
        if (selectedId != null) {
            val idx = items.indexOfFirst { it.id == selectedId }
            if (idx >= 0) reminderList.selectedIndex = idx
        }
        updateReminderButtons()
    }
}
