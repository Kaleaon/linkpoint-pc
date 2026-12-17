package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.util.Locale
import javax.accessibility.AccessibleContext
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JRadioButton
import javax.swing.JSlider
import javax.swing.JSpinner
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SpinnerModel
import javax.swing.Timer
import javax.swing.UIManager
import kotlin.math.roundToInt

/**
 * Accessible form controls + live-region semantics for the bridge app —
 * mirror cycle 90, PR #12 ("feat(a11y): add accessible form controls
 * and live-region semantics across Compose UI", Linkpoint-Android merge
 * `6f17fea9`, parents `0fb524a8` + `b3a47522`, 19 files, +1815/−651).
 *
 * This is a TRANSLATION of the trunk contract into Windows parameters,
 * never a copy of Compose APIs (none exist in this Swing/JVM app):
 *
 * - The pure helpers (`PcAccessibleControlsDefaults`, `PcChatAnnouncementCoalescer`)
 *   are verbatim ports of the trunk's `AccessibleControlsDefaults` /
 *   `ChatAnnouncementCoalescer` where platform-neutral, so the trunk's
 *   test vectors hold byte-for-byte here (same formatter outputs, same
 *   milestone table, same coalescer scenario).
 * - `MIN_CONTROL_ROW_HEIGHT_PX = 44`: the Windows floor per the
 *   design-check loop, NOT Android's 48.dp. The trunk's 48 is kept as
 *   [PcAccessibleControlsDefaults.TRUNK_MIN_CONTROL_ROW_HEIGHT_DP] for
 *   the audit trail only.
 * - Swing has no split indicator to merge: a `JCheckBox` /
 *   `JRadioButton` IS the single focus stop, so the bridge equivalent
 *   of a themed row is one control carrying the full accessible name
 *   ("title. summary") + state via `AccessibleState.CHECKED`.
 * - LIVE-REGION HONESTY: Swing / Java Access Bridge exposes NO
 *   live-region priority. [PcLiveRegion.announce] with polite priority
 *   updates the target's accessible name + description and fires
 *   `ACCESSIBLE_TEXT_PROPERTY` on the showing component; assertive
 *   does the same AND moves keyboard focus to the alert — the only
 *   interrupt Swing has. The real Polite/Assertive distinction lives
 *   in the WinUI 3 shell via `AutomationProperties.LiveSetting` —
 *   SPEC-ONLY (see the mirror-90 spec §5); no second UI is built here
 *   and no MSVC/WinUI compile is attempted.
 * - Contrast is RE-MEASURED on the bridge matrix (24 palettes x 6
 *   layout packs = 144 combos) in SelfTest A90-9. The trunk's
 *   240-combination claim is NOT carried over.
 *
 * WCAG 2.2: SC 4.1.2 (name, role, value), 1.3.1 (info and
 * relationships), 3.3.2 (labels or instructions), 4.1.3 (status
 * messages), 3.3.1 (error identification), 1.4.1 (use of color),
 * 1.4.3 (contrast minimum), 1.4.11 (non-text contrast).
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC or real Windows
 * tooling exists (no MSVC/WinUI compile in this sandbox; the Swing
 * half is verified by the bridge selftest).
 */

/**
 * Supported domain value units for [PcAccessibleControls.accessibleSlider]
 * so Narrator announces real-world values (`75%`, `15°`, `256 MB`,
 * `64.0 mm`, `4.0 m`, `1.00x`) instead of raw slider positions.
 * Port of the trunk's `SliderValueUnit`.
 */
enum class PcSliderValueUnit {
    PERCENT,
    DEGREES,
    MEGABYTES,
    MILLIMETERS,
    METERS,
    MULTIPLIER,
    INTEGER,
}

/** Accessible name + description pair for one slider state. */
data class PcSliderSemantics(
    val accessibleName: String,
    val accessibleDescription: String,
)

/**
 * Contrast-verified foreground, icon, and border colors for a teleport
 * milestone tile. Port of the trunk's `MilestoneAccessibleColors` in
 * `java.awt.Color` terms (via [PcColorContrast]).
 */
data class PcMilestoneAccessibleColors(
    val effectiveBackground: Color,
    val itemBackground: Color,
    val borderColor: Color,
    val iconTint: Color,
    val textTint: Color,
)

/**
 * Pure, JVM-testable formatting, semantics, live-region coalescing, and
 * contrast helpers for Linkpoint's accessible form controls and dynamic
 * status surfaces. Port of the trunk's `AccessibleControlsDefaults`.
 */
object PcAccessibleControlsDefaults {
    /** Windows control-row floor: 44px (design-check loop), not Android's 48dp. */
    const val MIN_CONTROL_ROW_HEIGHT_PX: Int = 44

    /** The trunk's row-height value, kept only so the translation is auditable. */
    const val TRUNK_MIN_CONTROL_ROW_HEIGHT_DP: Int = 48

    const val CHAT_ANNOUNCE_THROTTLE_MS: Long = 1_500L

    /**
     * Milestone labels + thresholds as SHIPPED in the trunk's
     * `TELEPORT_MILESTONES` (TeleportModalSheet.kt @ 6f17fea9: Resolve 15 /
     * Contact 40 / Prepare 65 / Arrive 90). D6 (Android leg, session 297):
     * the trunk's own test uses [10, 45, 75, 100] — test-only vectors,
     * NOT the shipped values. The bridge ports the shipped values; the
     * resolver unit tests keep the trunk-test thresholds as their local
     * fixture (they test the resolver, which is threshold-agnostic).
     */
    val TELEPORT_MILESTONE_LABELS: List<String> =
        listOf("Resolve", "Contact", "Prepare", "Arrive")

    val TELEPORT_MILESTONE_THRESHOLDS: List<Int> = listOf(15, 40, 65, 90)

    fun formatPercent(normalizedValue: Float): String =
        "${(normalizedValue * 100f).roundToInt()}%"

    fun formatDegrees(degrees: Float): String =
        "${degrees.roundToInt()}°"

    fun formatMegabytes(megabytes: Float): String =
        "${megabytes.roundToInt()} MB"

    fun formatMillimeters(millimeters: Float): String =
        String.format(Locale.US, "%.1f mm", millimeters)

    fun formatMeters(meters: Float): String =
        String.format(Locale.US, "%.1f m", meters)

    fun formatMultiplier(multiplier: Float): String =
        String.format(Locale.US, "%.2fx", multiplier)

    fun formatInteger(value: Float): String =
        "${value.roundToInt()}"

    fun formatSliderValue(value: Float, unit: PcSliderValueUnit): String = when (unit) {
        PcSliderValueUnit.PERCENT -> formatPercent(value)
        PcSliderValueUnit.DEGREES -> formatDegrees(value)
        PcSliderValueUnit.MEGABYTES -> formatMegabytes(value)
        PcSliderValueUnit.MILLIMETERS -> formatMillimeters(value)
        PcSliderValueUnit.METERS -> formatMeters(value)
        PcSliderValueUnit.MULTIPLIER -> formatMultiplier(value)
        PcSliderValueUnit.INTEGER -> formatInteger(value)
    }

    fun buildSliderSemantics(
        label: String,
        formattedState: String,
    ): PcSliderSemantics = PcSliderSemantics(
        accessibleName = label,
        accessibleDescription = formattedState,
    )

    /** Determinate progress as a 0..1 fraction (trunk: ProgressBarRangeInfo current). */
    fun buildDeterminateProgressFraction(percent: Int): Float =
        (percent.coerceIn(0, 100) / 100f).coerceIn(0f, 1f)

    fun buildDeterminateProgressDescription(
        percent: Int,
        description: String = "Teleport progress",
    ): String = "$description: ${percent.coerceIn(0, 100)}%"

    /**
     * Resolves `"Completed"`, `"In progress"`, `"Pending"`, or `"Failed"` for each teleport stage.
     * Verbatim port of the trunk's `resolveTeleportMilestoneState`.
     */
    fun resolveTeleportMilestoneState(
        milestoneIndex: Int,
        milestoneThresholds: List<Int>,
        percent: Int,
        isFailed: Boolean,
    ): String {
        if (milestoneThresholds.isEmpty() || milestoneIndex !in milestoneThresholds.indices) {
            return if (isFailed) "Failed" else "Pending"
        }
        val clamped = percent.coerceIn(0, 100)
        val threshold = milestoneThresholds[milestoneIndex]
        val nextThreshold = milestoneThresholds.getOrNull(milestoneIndex + 1)

        if (!isFailed && clamped >= 100) {
            return "Completed"
        }

        // Determine which milestone is currently active: the highest threshold reached, or 0 while initiating (< first threshold).
        val highestReachedIndex = milestoneThresholds.indexOfLast { clamped >= it }
        val activeIndex = if (highestReachedIndex >= 0) highestReachedIndex else 0

        return when {
            milestoneIndex < activeIndex -> "Completed"
            milestoneIndex == activeIndex -> when {
                isFailed -> "Failed"
                nextThreshold != null && clamped >= nextThreshold -> "Completed"
                clamped >= threshold || milestoneIndex == 0 -> "In progress"
                else -> "Pending"
            }
            else -> "Pending"
        }
    }

    /**
     * Computes contrast-safe colors (`>= 4.5:1` text, `>= 3.0:1` border and icon) for a teleport
     * milestone tile against the modal surface. Port of the trunk's
     * `resolveTeleportMilestoneColors` in `java.awt.Color` terms. The
     * caller re-measures the result against its own palettes — the
     * trunk's 240-combination claim is NOT carried over (bridge matrix
     * is 24 palettes x 6 layout packs = 144 combos, SelfTest A90-9).
     */
    fun resolveTeleportMilestoneColors(
        reached: Boolean,
        isFailed: Boolean,
        surface: Color,
        surfaceVariant: Color,
        onSurface: Color,
        onSurfaceVariant: Color,
        primary: Color,
        error: Color,
        outlineVariant: Color,
    ): PcMilestoneAccessibleColors {
        val itemBg = if (reached) PcColorContrast.blend(surface, surfaceVariant, 0.5f) else surface
        val effectiveBg = if (reached) {
            PcColorContrast.blend(surface, surfaceVariant, 0.5f)
        } else {
            surface
        }
        val rawAccent = if (isFailed) error else primary
        val rawBorder = if (reached) rawAccent else outlineVariant
        val rawIcon = if (reached) rawAccent else onSurfaceVariant
        val rawText = if (reached) onSurface else onSurfaceVariant

        val safeBorder = PcColorContrast.ensureMinContrastAgainstBoth(
            fg = rawBorder,
            bg1 = surface,
            bg2 = effectiveBg,
            minRatio = PcColorContrast.WCAG_AA_CHROME,
        )
        val safeIcon = PcColorContrast.ensureMinContrast(
            fg = rawIcon,
            bg = effectiveBg,
            minRatio = PcColorContrast.WCAG_AA_CHROME,
        )
        val safeText = PcColorContrast.ensureMinContrast(
            fg = rawText,
            bg = effectiveBg,
            minRatio = PcColorContrast.WCAG_AA_TEXT,
        )

        return PcMilestoneAccessibleColors(
            effectiveBackground = effectiveBg,
            itemBackground = itemBg,
            borderColor = safeBorder,
            iconTint = safeIcon,
            textTint = safeText,
        )
    }

    /**
     * Non-color authorship prefix (`"You"` vs `"Incoming"`) so sender identity is never conveyed
     * by color alone (WCAG 1.4.1 / 1.3.1).
     */
    fun chatAuthorshipPrefix(entry: ChatEntry): String =
        if (entry.outgoing) "You" else "Incoming"

    fun formatChatSenderHeader(entry: ChatEntry): String {
        val prefix = chatAuthorshipPrefix(entry)
        val sender = entry.fromName.trim()
        return if (sender.isEmpty() || sender.equals(prefix, ignoreCase = true)) {
            prefix
        } else {
            "$prefix · $sender"
        }
    }

    fun formatChatBodyText(entry: ChatEntry): String = when {
        entry.kind == ChatKind.LOCAL && entry.chatType == 0 -> "(whispers) ${entry.text}"
        entry.kind == ChatKind.LOCAL && entry.chatType == 2 -> "(shouts) ${entry.text}"
        else -> entry.text
    }

    /**
     * Full single-stop spoken description for a 3-part chat message row (`authorship + sender`,
     * `timestamp`, `message body`).
     */
    fun formatChatRowAnnouncement(entry: ChatEntry, formattedTime: String): String {
        val header = formatChatSenderHeader(entry)
        val body = formatChatBodyText(entry)
        return "$header, $formattedTime: $body"
    }

    /**
     * Formats one or more newly arrived chat/IM entries coalesced within a single throttle window.
     */
    fun formatCoalescedChatAnnouncement(entries: List<ChatEntry>): String {
        if (entries.isEmpty()) return ""
        val latest = entries.last()
        val latestBody = formatChatBodyText(latest)
        val sender = latest.fromName.ifBlank { "Unknown" }
        if (entries.size == 1) {
            return when (latest.kind) {
                ChatKind.IM -> "Incoming message from $sender: $latestBody"
                ChatKind.SYSTEM -> "System notice: $latestBody"
                ChatKind.LOCAL, ChatKind.OBJECT_IM -> "Incoming from $sender: $latestBody"
            }
        }
        return "${entries.size} new messages. Latest from $sender: $latestBody"
    }
}

/**
 * Pure state machine that suppresses historical chat scrollback on mount, filters outgoing and
 * muted messages, and coalesces bursts of newly arrived chat/IM messages into rate-limited
 * polite announcements (`throttleMs`, default 1.5s). Verbatim port of the trunk's
 * `ChatAnnouncementCoalescer`; `mutedIds` is `Set<app.linkpoint.base.Uuid>` (the bridge's
 * `ChatEntry.fromId` type).
 */
class PcChatAnnouncementCoalescer(
    val throttleMs: Long = PcAccessibleControlsDefaults.CHAT_ANNOUNCE_THROTTLE_MS,
) {
    private var initialized = false
    private var lastSeenId: Long = Long.MIN_VALUE
    private var lastEmitMs: Long = Long.MIN_VALUE
    private val pending = ArrayList<ChatEntry>()

    val hasPending: Boolean
        get() = pending.isNotEmpty()

    /**
     * Ingests the current transcript snapshot. On the first call, establishes the baseline high-water
     * mark so existing scrollback is not re-announced. Returns `true` when new announceable entries
     * were queued.
     */
    fun ingest(entries: List<ChatEntry>, mutedIds: Set<Uuid> = emptySet()): Boolean {
        if (!initialized) {
            initialized = true
            lastSeenId = entries.maxOfOrNull { it.id } ?: Long.MIN_VALUE
            return false
        }
        var added = false
        for (entry in entries) {
            if (entry.id <= lastSeenId) continue
            lastSeenId = entry.id
            if (entry.outgoing) continue
            if (entry.fromId != null && entry.fromId in mutedIds) continue
            if (entry.text.isBlank()) continue
            pending += entry
            added = true
        }
        return added
    }

    /**
     * Remaining delay in milliseconds before the next announcement may be emitted at [nowMs].
     */
    fun remainingDelayMs(nowMs: Long): Long {
        if (pending.isEmpty()) return 0L
        if (lastEmitMs == Long.MIN_VALUE) return throttleMs
        val elapsed = (nowMs - lastEmitMs).coerceAtLeast(0L)
        return (throttleMs - elapsed).coerceAtLeast(0L)
    }

    /**
     * Flushes all queued entries if the throttle window has elapsed (or when [force] is true after
     * a scheduled delay) and returns the coalesced polite announcement text.
     */
    fun flush(nowMs: Long, force: Boolean = false): String? {
        if (pending.isEmpty()) return null
        if (!force && lastEmitMs != Long.MIN_VALUE && (nowMs - lastEmitMs) < throttleMs) {
            return null
        }
        val snapshot = pending.toList()
        pending.clear()
        lastEmitMs = nowMs
        return PcAccessibleControlsDefaults.formatCoalescedChatAnnouncement(snapshot)
    }
}

/**
 * Swing builders for accessible controls. A `JCheckBox` / `JRadioButton`
 * IS the single focus stop in Swing (there is no separate inner
 * indicator to silence, unlike Compose): the row's title + summary ride
 * on the control's accessible name, and its checked state is exposed
 * via `AccessibleState.CHECKED` automatically.
 */
object PcAccessibleControls {
    /**
     * Applies the control-row contract to an EXISTING control: the full
     * accessible name ("title. summary"), the description, and the 44px
     * minimum row height. Returns the control for chaining.
     */
    fun <T : JComponent> styleControlRow(
        control: T,
        accessibleName: String,
        accessibleDescription: String? = null,
    ): T {
        val ac = control.accessibleContext
        ac.accessibleName = accessibleName
        if (accessibleDescription != null) ac.accessibleDescription = accessibleDescription
        val pref = control.preferredSize
        val height = maxOf(PcAccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT_PX, pref.height)
        control.preferredSize = Dimension(pref.width, height)
        control.minimumSize = Dimension(pref.width, PcAccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT_PX)
        return control
    }

    /** One-stop checkbox row: title + optional summary in the accessible name. */
    fun accessibleCheckBox(
        title: String,
        checked: Boolean,
        summary: String? = null,
        enabled: Boolean = true,
    ): JCheckBox {
        val box = JCheckBox(title, checked)
        box.isEnabled = enabled
        val name = if (summary.isNullOrBlank()) title else "$title. $summary"
        return styleControlRow(box, name, summary)
    }

    /** One-stop radio row: title + optional summary in the accessible name. */
    fun accessibleRadioButton(
        title: String,
        selected: Boolean,
        summary: String? = null,
        enabled: Boolean = true,
    ): JRadioButton {
        val button = JRadioButton(title, selected)
        button.isEnabled = enabled
        val name = if (summary.isNullOrBlank()) title else "$title. $summary"
        return styleControlRow(button, name, summary)
    }

    /** Labeled text input: sets programmatic accessibleName (and optional description). */
    fun accessibleTextField(
        label: String,
        text: String = "",
        columns: Int = 0,
        accessibleDescription: String? = null,
    ): JTextField {
        val field = if (columns > 0) JTextField(text, columns) else JTextField(text)
        field.accessibleContext.accessibleName = label
        if (accessibleDescription != null) field.accessibleContext.accessibleDescription = accessibleDescription
        return field
    }

    /** Labeled password input: sets programmatic accessibleName (and optional description). */
    fun accessiblePasswordField(
        label: String,
        columns: Int = 0,
        accessibleDescription: String? = null,
    ): JPasswordField {
        val field = if (columns > 0) JPasswordField(columns) else JPasswordField()
        field.accessibleContext.accessibleName = label
        if (accessibleDescription != null) field.accessibleContext.accessibleDescription = accessibleDescription
        return field
    }

    /** Labeled combo box: sets programmatic accessibleName (and optional description). */
    fun <T> accessibleComboBox(
        label: String,
        items: Array<T>? = null,
        accessibleDescription: String? = null,
    ): JComboBox<T> {
        val box = if (items != null) JComboBox(items) else JComboBox()
        box.accessibleContext.accessibleName = label
        if (accessibleDescription != null) box.accessibleContext.accessibleDescription = accessibleDescription
        return box
    }

    /**
     * Labeled spinner: sets programmatic accessibleName on both the `JSpinner` and its inner
     * `DefaultEditor` text field so Java Access Bridge announces the label when editing.
     */
    fun accessibleSpinner(
        label: String,
        model: SpinnerModel,
        accessibleDescription: String? = null,
    ): JSpinner {
        val spinner = JSpinner(model)
        spinner.accessibleContext.accessibleName = label
        if (accessibleDescription != null) spinner.accessibleContext.accessibleDescription = accessibleDescription
        (spinner.editor as? JSpinner.DefaultEditor)?.textField?.let { editorField ->
            editorField.accessibleContext.accessibleName = label
            if (accessibleDescription != null) editorField.accessibleContext.accessibleDescription = accessibleDescription
        }
        return spinner
    }

    /**
     * Labeled slider: accessible name = label, description = domain-formatted value, with a
     * change listener that automatically calls [updateSliderAnnouncement] on every value update.
     */
    fun accessibleSlider(
        label: String,
        value: Float,
        min: Int,
        max: Int,
        unit: PcSliderValueUnit = PcSliderValueUnit.PERCENT,
        initialSliderValue: Int = value.roundToInt().coerceIn(min, max),
        valueTransform: (Int) -> Float = { raw ->
            if (unit == PcSliderValueUnit.PERCENT && max > 1) {
                raw.toFloat() / max.toFloat()
            } else {
                raw.toFloat()
            }
        },
    ): JSlider {
        val slider = JSlider(min, max, initialSliderValue)
        updateSliderAnnouncement(slider, label, value, unit)
        slider.addChangeListener {
            updateSliderAnnouncement(slider, label, valueTransform(slider.value), unit)
        }
        return slider
    }

    /** Refreshes a slider's announced value after a change (same label + unit). */
    fun updateSliderAnnouncement(
        slider: JSlider,
        label: String,
        value: Float,
        unit: PcSliderValueUnit = PcSliderValueUnit.PERCENT,
    ) {
        val formatted = PcAccessibleControlsDefaults.formatSliderValue(value, unit)
        val semantics = PcAccessibleControlsDefaults.buildSliderSemantics(label, formatted)
        slider.accessibleContext.accessibleName = semantics.accessibleName
        slider.accessibleContext.accessibleDescription = semantics.accessibleDescription
    }

    /**
     * Single focus stop for a labelled field: binds `label.labelFor` to [field] and ensures
     * [field] (and its inner editor if [field] is a `JSpinner`) exposes a non-blank accessible name.
     */
    fun applyLabelFor(label: JLabel, field: JComponent, accessibleName: String? = null) {
        val resolvedName = accessibleName?.takeIf { it.isNotBlank() }
            ?: label.text?.trim()?.removeSuffix(":")?.takeIf { it.isNotBlank() }
        if (resolvedName != null && field.accessibleContext.accessibleName.isNullOrBlank()) {
            field.accessibleContext.accessibleName = resolvedName
        }
        if (field is JSpinner) {
            (field.editor as? JSpinner.DefaultEditor)?.textField?.let { editorField ->
                if (resolvedName != null && editorField.accessibleContext.accessibleName.isNullOrBlank()) {
                    editorField.accessibleContext.accessibleName = resolvedName
                }
            }
        }
        label.labelFor = field
    }

    /** Creates a `JLabel` bound to [target] via [applyLabelFor]. */
    fun accessibleLabel(
        text: String,
        target: JComponent,
        accessibleName: String? = null,
    ): JLabel {
        val label = JLabel(text)
        applyLabelFor(label, target, accessibleName)
        return label
    }

    /**
     * Builds a left-aligned `FlowLayout` form row containing a bound `JLabel`, [field], and any
     * [trailing] components (such as value readouts or reset buttons).
     */
    fun accessibleFormRow(
        labelText: String,
        field: JComponent,
        vararg trailing: JComponent,
        accessibleName: String? = null,
        labelTarget: JComponent = field,
    ): JPanel = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(accessibleLabel(labelText, labelTarget, accessibleName))
        add(field)
        trailing.forEach { add(it) }
    }

    /**
     * Adds a two-column form row to a `GridBagLayout` [container] at [row], binding the `JLabel`
     * to [labelTarget] (which may be an inner control inside a wrapper [field] panel).
     */
    fun accessibleFormRow(
        container: JPanel,
        row: Int,
        labelText: String,
        field: JComponent,
        insets: Insets = Insets(4, 6, 4, 6),
        labelTarget: JComponent = field,
        displayLabelText: String = labelText,
        trailing: JComponent? = null,
    ): JLabel {
        val c = GridBagConstraints()
        c.insets = insets
        c.anchor = GridBagConstraints.WEST
        val jLabel = JLabel(displayLabelText)
        c.gridx = 0
        c.gridy = row
        c.fill = GridBagConstraints.NONE
        c.weightx = 0.0
        container.add(jLabel, c)
        c.gridx = 1
        c.fill = GridBagConstraints.HORIZONTAL
        c.weightx = 1.0
        container.add(field, c)
        if (trailing != null) {
            c.gridx = 2
            c.fill = GridBagConstraints.NONE
            c.weightx = 0.0
            container.add(trailing, c)
        }
        applyLabelFor(jLabel, labelTarget, labelText.trim().removeSuffix(":"))
        return jLabel
    }

    /**
     * Assigns distinct accessible names (`"$groupLabel, $partLabel"`) to each sub-input in a
     * multi-part field group (e.g. RGB channels, XYZ coordinates, cascade splits) to avoid
     * WCAG 2.2 failure F86, and binds [groupLabelComponent] (when provided) to the first input.
     */
    fun applyMultiPartLabels(
        groupLabel: String,
        parts: List<Pair<String, JComponent>>,
        groupLabelComponent: JLabel? = null,
    ) {
        val cleanGroup = groupLabel.trim().removeSuffix(":")
        parts.forEachIndexed { index, (partLabel, component) ->
            val fullName = "$cleanGroup, ${partLabel.trim()}"
            component.accessibleContext.accessibleName = fullName
            if (component is JSpinner) {
                (component.editor as? JSpinner.DefaultEditor)?.textField?.let { editorField ->
                    editorField.accessibleContext.accessibleName = fullName
                }
            }
            if (index == 0 && groupLabelComponent != null) {
                groupLabelComponent.labelFor = component
            }
        }
    }

    /**
     * Convenience builder for a horizontal multi-part field row (`FlowLayout.LEFT`): assigns
     * distinct accessible names (`"$groupLabel, $partLabel"`) to each sub-input.
     */
    fun accessibleMultiPartRow(
        groupLabel: String,
        vararg parts: Pair<String, JComponent>,
        groupLabelComponent: JLabel? = null,
    ): JPanel {
        applyMultiPartLabels(groupLabel, parts.toList(), groupLabelComponent)
        return JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            parts.forEach { (_, component) -> add(component) }
        }
    }

    /**
     * Accessible push button with consistent name, description, and the 44 px
     * Windows minimum row height floor ([PcAccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT_PX])
     * when layout space allows (`compact = false`).
     */
    fun accessibleActionButton(
        text: String,
        accessibleName: String = text,
        accessibleDescription: String? = null,
        compact: Boolean = false,
        onAction: () -> Unit,
    ): JButton {
        val button = JButton(text)
        if (!accessibleDescription.isNullOrBlank()) {
            button.toolTipText = accessibleDescription
        }
        button.addActionListener { onAction() }
        if (compact) {
            button.accessibleContext.accessibleName = accessibleName
            if (accessibleDescription != null) {
                button.accessibleContext.accessibleDescription = accessibleDescription
            }
            return button
        }
        return styleControlRow(button, accessibleName, accessibleDescription)
    }

    /**
     * Binds Enter on a focused [JList] (WCAG 2.2 SC 2.1.1 / G202) to invoke
     * [onActivate] with the currently selected value, sharing the same callback
     * as double-click listeners without altering existing mouse handlers.
     */
    fun <T> bindListActivation(
        list: JList<T>,
        actionKey: String = "pc-list-activate",
        onActivate: (T) -> Unit,
    ) {
        val inputMap = list.getInputMap(JComponent.WHEN_FOCUSED)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), actionKey)
        list.actionMap.put(actionKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                val selected = list.selectedValue ?: return
                onActivate(selected)
            }
        })
    }

    /**
     * Binds Enter (and optionally Space) on a focused [JTable] (WCAG 2.2 SC 2.1.1 / G202)
     * to invoke [onActivateRow] with `table.selectedRow` when a row is selected and
     * no inline cell editor is active.
     */
    fun bindTableRowAction(
        table: JTable,
        actionKey: String = "pc-table-row-action",
        includeSpace: Boolean = true,
        onActivateRow: (Int) -> Unit,
    ) {
        val inputMap = table.getInputMap(JComponent.WHEN_FOCUSED)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), actionKey)
        if (includeSpace) {
            inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), actionKey)
        }
        table.actionMap.put(actionKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                if (table.isEditing) return
                val row = table.selectedRow
                if (row < 0) return
                onActivateRow(row)
            }
        })
    }

    /**
     * Binds hold-to-activate on Space press/release and toggle-to-activate on
     * Enter press on a focused [JButton] (WCAG 2.2 SC 2.1.1 / G202), and always
     * releases when the button loses focus or becomes disabled.
     */
    fun bindHoldAndToggleButton(
        button: JButton,
        actionPrefix: String = "pc-hold-toggle",
        onPress: () -> Unit,
        onRelease: () -> Unit,
        onStateChanged: ((Boolean) -> Unit)? = null,
    ) {
        var active = false
        var spaceHeld = false

        fun activate() {
            if (!button.isEnabled || active) return
            active = true
            onPress()
            onStateChanged?.invoke(true)
        }

        fun deactivate() {
            spaceHeld = false
            if (!active) return
            active = false
            onRelease()
            onStateChanged?.invoke(false)
        }

        val inputMap = button.getInputMap(JComponent.WHEN_FOCUSED)
        val spacePressKey = "$actionPrefix-space-press"
        val spaceReleaseKey = "$actionPrefix-space-release"
        val enterToggleKey = "$actionPrefix-enter-toggle"

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, false), spacePressKey)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, true), spaceReleaseKey)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, false), enterToggleKey)

        button.actionMap.put(spacePressKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                if (!spaceHeld) {
                    spaceHeld = true
                    activate()
                }
            }
        })
        button.actionMap.put(spaceReleaseKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                if (spaceHeld) {
                    deactivate()
                }
            }
        })
        button.actionMap.put(enterToggleKey, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) {
                if (active) deactivate() else activate()
            }
        })
        button.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                deactivate()
            }
        })
        button.addPropertyChangeListener("enabled") {
            if (!button.isEnabled) deactivate()
        }
    }

    /**
     * Makes a custom drag/pan surface focusable with a visible focus border and
     * binds arrow keys (plus optional Home and Escape) strictly on
     * [JComponent.WHEN_FOCUSED] (WCAG 2.2 SC 2.1.1 / G202 and SC 2.5.7 / G219)
     * so global shortcuts and text inputs are never hijacked.
     */
    fun bindDirectionalPan(
        component: JComponent,
        actionPrefix: String = "pc-dir-pan",
        onStep: (dx: Int, dy: Int) -> Unit,
        onHome: (() -> Unit)? = null,
        onStop: (() -> Unit)? = null,
    ) {
        component.isFocusable = true
        installFocusBorder(component)

        val inputMap = component.getInputMap(JComponent.WHEN_FOCUSED)
        val directions = listOf(
            Triple(KeyEvent.VK_LEFT, -1, 0) to "$actionPrefix-left",
            Triple(KeyEvent.VK_RIGHT, 1, 0) to "$actionPrefix-right",
            Triple(KeyEvent.VK_UP, 0, -1) to "$actionPrefix-up",
            Triple(KeyEvent.VK_DOWN, 0, 1) to "$actionPrefix-down",
        )
        for ((spec, key) in directions) {
            val (keyCode, dx, dy) = spec
            inputMap.put(KeyStroke.getKeyStroke(keyCode, 0), key)
            component.actionMap.put(key, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    onStep(dx, dy)
                }
            })
        }
        if (onHome != null) {
            val homeKey = "$actionPrefix-home"
            inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, 0), homeKey)
            component.actionMap.put(homeKey, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    onHome()
                }
            })
        }
        if (onStop != null) {
            val stopKey = "$actionPrefix-stop"
            inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), stopKey)
            component.actionMap.put(stopKey, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    onStop()
                }
            })
        }
    }

    /** Installs a visible high-contrast focus ring on a custom focusable Swing surface. */
    fun installFocusBorder(component: JComponent) {
        val unfocused = component.border ?: BorderFactory.createEmptyBorder(2, 2, 2, 2)
        val focusColor = UIManager.getColor("Focus.color") ?: Color(0x00, 0x5F, 0xCC)
        val focused = BorderFactory.createLineBorder(focusColor, 2)
        component.border = unfocused
        component.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                component.border = focused
                component.repaint()
            }

            override fun focusLost(e: FocusEvent) {
                component.border = unfocused
                component.repaint()
            }
        })
    }

    /**
     * Live-region-backed status label (WCAG 2.2 SC 4.1.3 / ARIA22).
     * Initial constructor text is never announced; subsequent non-blank
     * changes announce politely via `ACCESSIBLE_TEXT_PROPERTY` without
     * taking keyboard focus.
     */
    fun accessibleStatusLabel(
        initialText: String = " ",
        accessibleName: String? = null,
    ): PcStatusLabel = PcStatusLabel(
        initialText = initialText,
        preserveName = accessibleName != null,
    ).apply {
        if (accessibleName != null) {
            accessibleContext.accessibleName = accessibleName
        }
    }

    /**
     * Live-region-backed error or warning banner (WCAG 2.2 SC 3.3.1 /
     * SC 4.1.3 / ARIA19, G83, G85). Polite by default on `text = ...`,
     * with [PcStatusLabel.announceError] for blocking failures that need
     * assertive focus movement.
     */
    fun accessibleErrorBanner(
        initialText: String = "",
        accessibleName: String? = null,
    ): PcStatusLabel = PcStatusLabel(
        initialText = initialText,
        preserveName = accessibleName != null,
    ).apply {
        if (accessibleName != null) {
            accessibleContext.accessibleName = accessibleName
        }
    }

    /**
     * Live-region-backed multiline read-only status area (WCAG 2.2
     * SC 4.1.3 / ARIA22) for surfaces like [VoicePanel]'s status box.
     */
    fun accessibleStatusArea(
        initialText: String = "",
        accessibleName: String? = null,
    ): PcStatusTextArea = PcStatusTextArea(
        initialText = initialText,
        preserveName = accessibleName != null,
    ).apply {
        if (accessibleName != null) {
            accessibleContext.accessibleName = accessibleName
        }
    }
}

/**
 * `JLabel` backed by a [PcLiveRegion] that automatically emits polite
 * `ACCESSIBLE_TEXT_PROPERTY` announcements whenever [setText] receives
 * new, non-blank text. Constructor text, blank placeholders (`""`, `" "`),
 * and consecutive identical strings are suppressed.
 */
class PcStatusLabel(
    initialText: String = " ",
    preserveName: Boolean = false,
) : JLabel(initialText) {
    private val liveRegion = PcLiveRegion(this, preserveName = preserveName)
    private var lastAnnounced: String? = initialText.trim().takeIf { it.isNotEmpty() }
    private var ready: Boolean = true

    init {
        isFocusable = false
    }

    override fun setText(text: String?) {
        super.setText(text)
        if (!ready) return
        val normalized = text?.trim().orEmpty()
        if (normalized.isEmpty()) {
            lastAnnounced = null
            return
        }
        if (normalized == lastAnnounced) return
        lastAnnounced = normalized
        liveRegion.announce(normalized, assertive = false)
    }

    /**
     * Updates visible text and announces an error or warning. Pass
     * `assertive = true` only for blocking failures that warrant moving
     * keyboard focus to the banner.
     */
    fun announceError(text: String, assertive: Boolean = false) {
        super.setText(text)
        val normalized = text.trim()
        if (normalized.isEmpty()) {
            lastAnnounced = null
            return
        }
        if (!assertive && normalized == lastAnnounced) return
        lastAnnounced = normalized
        liveRegion.announce(normalized, assertive = assertive)
    }
}

/**
 * Read-only multiline `JTextArea` backed by a [PcLiveRegion]. Suppresses
 * initial constructor text, blank strings, and consecutive identical
 * updates, announcing new status text politely without taking focus.
 */
class PcStatusTextArea(
    initialText: String = "",
    preserveName: Boolean = false,
) : JTextArea(initialText) {
    private val liveRegion = PcLiveRegion(this, preserveName = preserveName)
    private var lastAnnounced: String? = initialText.trim().takeIf { it.isNotEmpty() }
    private var ready: Boolean = true

    init {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        isFocusable = false
    }

    override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext == null) {
            accessibleContext = object : AccessibleJTextArea() {
                override fun firePropertyChange(propertyName: String?, oldValue: Any?, newValue: Any?) {
                    if (propertyName == AccessibleContext.ACCESSIBLE_TEXT_PROPERTY && newValue !is String) {
                        return
                    }
                    super.firePropertyChange(propertyName, oldValue, newValue)
                }
            }
        }
        return accessibleContext
    }

    override fun setText(t: String?) {
        super.setText(t)
        if (!ready) return
        val normalized = t?.trim().orEmpty()
        if (normalized.isEmpty()) {
            lastAnnounced = null
            return
        }
        if (normalized == lastAnnounced) return
        lastAnnounced = normalized
        liveRegion.announce(normalized, assertive = false)
    }

    /**
     * Updates visible text and announces an error. Pass `assertive = true`
     * only for blocking failures that warrant assertive focus movement.
     */
    fun announceError(text: String, assertive: Boolean = false) {
        super.setText(text)
        val normalized = text.trim()
        if (normalized.isEmpty()) {
            lastAnnounced = null
            return
        }
        if (!assertive && normalized == lastAnnounced) return
        lastAnnounced = normalized
        liveRegion.announce(normalized, assertive = assertive)
    }
}

/**
 * The bridge's live region: the closest Swing/JAB equivalent of a
 * Compose `liveRegion` modifier.
 *
 * Polite (`assertive = false`, WCAG 2.2 SC 4.1.3 status messages):
 * updates the target's accessible name + description and fires
 * `ACCESSIBLE_TEXT_PROPERTY` so Java Access Bridge clients (NVDA/JAWS
 * via JAB) pick the change up on the showing component.
 *
 * Assertive (`assertive = true`, errors that block progress — login
 * Failed, script permission, grid errors): the same announcement AND
 * the target is made focusable + focus is requested, because focus
 * movement is the only interrupt Swing offers. Use it only where the
 * trunk uses `linkpointAssertiveAlert`.
 *
 * The WinUI 3 shell expresses the same two priorities natively via
 * `AutomationProperties.LiveSetting` (Polite/Assertive) — spec-only,
 * see the mirror-90 spec §5.
 */
class PcLiveRegion(
    private val target: JComponent,
    /**
     * When true, announcements set only the accessible DESCRIPTION and
     * fire the change, preserving the target's stable accessible name
     * (transcript panes: the name stays "Local chat transcript" while
     * the description carries the latest announcement).
     */
    private val preserveName: Boolean = false,
) {
    fun announce(text: String, assertive: Boolean = false) {
        val ac: AccessibleContext = target.accessibleContext
        if (!preserveName) ac.accessibleName = text
        ac.accessibleDescription = text
        ac.firePropertyChange(AccessibleContext.ACCESSIBLE_TEXT_PROPERTY, null, text)
        if (assertive) {
            target.isFocusable = true
            target.requestFocusInWindow()
        }
    }

    /**
     * Re-announces the target's current text (login status-line path:
     * `setBusy` already set the text; this only fires the change).
     * For a `JLabel` target the current text is used; otherwise the
     * accessible name is re-fired.
     */
    fun announceCurrent(assertive: Boolean = false) {
        val text = if (target is JLabel) target.text else target.accessibleContext.accessibleName
        if (!text.isNullOrBlank()) announce(text, assertive)
    }
}

/**
 * The bridge equivalent of the trunk's `worldTextInputFocus` modifier:
 * tracks focus on a text input and reports it so typing never triggers
 * 3D movement keys (WASD / Space / E / C — `PcWorldInputController.textInputFocused`,
 * WorldInput.kt:529-533). Returns the listener so the caller can remove
 * it on dispose; focus-lost always resets the flag, so a field that
 * leaves the window while focused cannot strand WASD suppression.
 */
object PcWorldTextInputFocus {
    fun attach(
        field: JTextField,
        onFocusChange: (Boolean) -> Unit,
    ): FocusAdapter {
        val listener = object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                onFocusChange(true)
            }

            override fun focusLost(e: FocusEvent) {
                onFocusChange(false)
            }
        }
        field.addFocusListener(listener)
        return listener
    }
}

/**
 * Chat announcement wiring: feeds session-chat snapshots through
 * [PcChatAnnouncementCoalescer] and announces the coalesced text via a
 * [PcLiveRegion] (polite only — chat arrivals never interrupt). The
 * first arrival flushes immediately on the calling (EDT) thread; a
 * burst inside the throttle window arms a one-shot Swing Timer for the
 * remainder, then flushes with force. Call only from the EDT (the
 * `session.chat.collect` block already runs there via invokeLater).
 */
class PcChatAnnouncer(
    private val liveRegion: PcLiveRegion,
    private val mutedIds: () -> Set<Uuid>,
    throttleMs: Long = PcAccessibleControlsDefaults.CHAT_ANNOUNCE_THROTTLE_MS,
) {
    private val coalescer = PcChatAnnouncementCoalescer(throttleMs)
    private var timer: Timer? = null

    /** True while a coalescing throttle timer is currently armed. */
    val hasActiveTimer: Boolean
        get() = timer?.isRunning == true

    /** Stops and releases any pending throttle timer (call on window close). */
    fun stop() {
        timer?.stop()
        timer = null
    }

    fun onChatSnapshot(entries: List<ChatEntry>) {
        if (!coalescer.ingest(entries, mutedIds())) return
        val now = System.currentTimeMillis()
        val immediate = coalescer.flush(now)
        if (immediate != null) {
            liveRegion.announce(immediate, assertive = false)
            return
        }
        if (timer?.isRunning != true) {
            val waitMs = coalescer.remainingDelayMs(now).toInt().coerceAtLeast(0)
            timer = Timer(waitMs) {
                coalescer.flush(System.currentTimeMillis(), force = true)?.let {
                    liveRegion.announce(it, assertive = false)
                }
            }.apply {
                isRepeats = false
                start()
            }
        }
    }
}
