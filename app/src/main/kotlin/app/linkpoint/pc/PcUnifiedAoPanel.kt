package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRadioButton

/**
 * The two Animation Override engines available in the unified
 * Animation Override panel. Exactly one engine may be active at a time
 * so the two engines never fight over `AgentAnimation` toggles.
 */
enum class PcAoEngineMode(val label: String, val summary: String) {
    CLIENT_SIDE(
        "Client-side AO (PcAoHost)",
        "Standalone client-side AO sets with stand cycling and sit-yield",
    ),
    FIRESTORM(
        "Firestorm Multi-Track Engine",
        "Built-in 26-state Firestorm-compatible multi-track AO engine",
    ),
}

/**
 * Pure mutual-exclusion coordinator for the two AO engines, testable
 * headless without a live [app.linkpoint.core.ViewerSession].
 */
class PcAoEngineCoordinator(
    initialMode: PcAoEngineMode = PcAoEngineMode.CLIENT_SIDE,
    private val disableClientAo: () -> Unit,
    private val disableFirestormAo: () -> Unit,
) {
    var activeMode: PcAoEngineMode = initialMode
        private set

    /**
     * Switch the selected engine and park the inactive engine so the
     * two never send competing `AgentAnimation` toggles.
     */
    fun selectMode(mode: PcAoEngineMode) {
        activeMode = mode
        when (mode) {
            PcAoEngineMode.CLIENT_SIDE -> disableFirestormAo()
            PcAoEngineMode.FIRESTORM -> disableClientAo()
        }
    }

    /** Called when the Client-side AO is explicitly enabled: parks Firestorm. */
    fun onClientAoEnabled() {
        activeMode = PcAoEngineMode.CLIENT_SIDE
        disableFirestormAo()
    }

    /** Called when the Firestorm AO is explicitly enabled: disables Client-side AO. */
    fun onFirestormAoEnabled() {
        activeMode = PcAoEngineMode.FIRESTORM
        disableClientAo()
    }
}

/**
 * Unified Animation Override panel merging [PcAoPanel] (`PcAoHost`) and
 * [AnimationOverridePanel] (Firestorm multi-track engine) behind an
 * explicit engine selector that keeps both engines mutually exclusive.
 */
class PcUnifiedAoPanel(
    private val clientAoPanel: JComponent,
    private val firestormAoPanel: JComponent,
    private val coordinator: PcAoEngineCoordinator,
    private val onRefreshClient: () -> Unit = {},
    private val onRefreshFirestorm: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val cards = CardLayout()
    private val cardsHost = JPanel(cards)
    private val clientRadio: JRadioButton
    private val firestormRadio: JRadioButton
    private val noteLabel = JLabel(
        PcStrings.desktop("Only one AO engine runs at a time; switching parks the other."),
    )
    private var syncing = false

    val selectedEngine: PcAoEngineMode
        get() = coordinator.activeMode

    init {
        name = "animation_override"

        clientRadio = PcAccessibleControls.accessibleRadioButton(
            title = PcAoEngineMode.CLIENT_SIDE.label,
            selected = coordinator.activeMode == PcAoEngineMode.CLIENT_SIDE,
            summary = PcAoEngineMode.CLIENT_SIDE.summary,
        ).apply {
            name = "ao_engine_client_side"
        }
        firestormRadio = PcAccessibleControls.accessibleRadioButton(
            title = PcAoEngineMode.FIRESTORM.label,
            selected = coordinator.activeMode == PcAoEngineMode.FIRESTORM,
            summary = PcAoEngineMode.FIRESTORM.summary,
        ).apply {
            name = "ao_engine_firestorm"
        }

        val group = ButtonGroup()
        group.add(clientRadio)
        group.add(firestormRadio)

        val selectorBar = JPanel(BorderLayout()).apply {
            border = BorderFactory.createEmptyBorder(6, 8, 6, 8)
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2))
            row.add(JLabel(PcStrings.desktop("AO Engine:")))
            row.add(clientRadio)
            row.add(firestormRadio)
            add(row, BorderLayout.NORTH)
            add(noteLabel, BorderLayout.SOUTH)
        }

        cardsHost.add(clientAoPanel, PcAoEngineMode.CLIENT_SIDE.name)
        cardsHost.add(firestormAoPanel, PcAoEngineMode.FIRESTORM.name)

        add(selectorBar, BorderLayout.NORTH)
        add(cardsHost, BorderLayout.CENTER)

        clientRadio.addActionListener {
            if (!syncing) selectEngine(PcAoEngineMode.CLIENT_SIDE)
        }
        firestormRadio.addActionListener {
            if (!syncing) selectEngine(PcAoEngineMode.FIRESTORM)
        }

        cards.show(cardsHost, coordinator.activeMode.name)
    }

    /** Switch the visible engine card and enforce mutual exclusion. */
    fun selectEngine(mode: PcAoEngineMode) {
        coordinator.selectMode(mode)
        syncing = true
        try {
            clientRadio.isSelected = mode == PcAoEngineMode.CLIENT_SIDE
            firestormRadio.isSelected = mode == PcAoEngineMode.FIRESTORM
            cards.show(cardsHost, mode.name)
        } finally {
            syncing = false
        }
        onRefreshClient()
        onRefreshFirestorm()
        onStatus("Animation Override engine: ${mode.label}")
    }

    /** Refresh both underlying AO panels. */
    fun refresh() {
        onRefreshClient()
        onRefreshFirestorm()
    }
}
