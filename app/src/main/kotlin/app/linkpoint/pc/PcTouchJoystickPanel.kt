package app.linkpoint.pc

import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * The on-screen virtual thumbstick (Android's VirtualTouchJoystick
 * composable, Swing-shaped): a 136 px pad whose knob follows the
 * mouse while pressed, resolving through [PcVirtualJoystickMath] and
 * reporting via [onStateChanged]. Mouse drag is the desktop
 * translation of the touch drag — there is no touch surface in the
 * bridge, and no haptics (Android's MOVEMENT_PRESS / SELECTION_TICK
 * have no bridge equivalent; the run ring still lights up at the
 * 0.82 detent so the state is visible).
 *
 * Geometry mirrors Android exactly: max radius = diameter * 0.34,
 * outer ring = minDimension * 0.46, run ring = outer * 0.82, knob
 * radius = outer * 0.40. Colours come from the current palette
 * (primary / tertiary / surface / outline tokens, with Swing
 * fallbacks when a token is missing — never a throw). Emits NEUTRAL
 * on release and on removeNotify (Android's DisposableEffect).
 */
class PcTouchJoystickPanel(
    initialMode: PcJoystickHorizontalMode = PcJoystickHorizontalMode.TURN,
    private val diameterPx: Int = DIAMETER_PX,
) : JPanel() {
    var horizontalMode: PcJoystickHorizontalMode = initialMode
        set(value) {
            field = value
            repaint()
        }

    /** Called on every resolved state change, including NEUTRAL on release / dispose. */
    var onStateChanged: ((PcTouchJoystickState) -> Unit)? = null

    /** The latest resolved state (NEUTRAL when no press is in flight). */
    var state: PcTouchJoystickState = PcTouchJoystickState.NEUTRAL
        private set

    /** Knob position as normalised (-1..1, -1..1) offsets, for paint. */
    private var knobNormX: Float = 0f
    private var knobNormY: Float = 0f
    private var pressed: Boolean = false
    private val heldArrowKeys = HashSet<Int>()
    private var shiftHeld: Boolean = false
    private val liveRegion = PcLiveRegion(this, preserveName = true)

    /**
     * Compact single-click directional pad (WCAG 2.2 SC 2.5.7 / G219) routed
     * through [stepDirection] (`emitState`) and [release], kept as a sibling
     * component so this panel preserves its exact 136x136 thumbstick geometry.
     */
    val directionalPad: JPanel = JPanel(GridLayout(3, 3, 2, 2)).apply {
        isOpaque = false
        getAccessibleContext().accessibleName = "Virtual movement directional pad"
        getAccessibleContext().accessibleDescription =
            "Single-click buttons to move forward, backward, left, right, or stop without dragging."
        add(JLabel())
        add(
            PcAccessibleControls.accessibleActionButton(
                text = "Up",
                accessibleName = "Move forward",
                accessibleDescription = "Move avatar forward",
                compact = true,
            ) { stepDirection(0, -1) },
        )
        add(JLabel())
        add(
            PcAccessibleControls.accessibleActionButton(
                text = "Left",
                accessibleName = "Move left",
                accessibleDescription = "Turn or strafe avatar left",
                compact = true,
            ) { stepDirection(-1, 0) },
        )
        add(
            PcAccessibleControls.accessibleActionButton(
                text = "Stop",
                accessibleName = "Stop movement",
                accessibleDescription = "Return movement joystick to neutral",
                compact = true,
            ) { release() },
        )
        add(
            PcAccessibleControls.accessibleActionButton(
                text = "Right",
                accessibleName = "Move right",
                accessibleDescription = "Turn or strafe avatar right",
                compact = true,
            ) { stepDirection(1, 0) },
        )
        add(JLabel())
        add(
            PcAccessibleControls.accessibleActionButton(
                text = "Down",
                accessibleName = "Move backward",
                accessibleDescription = "Move avatar backward",
                compact = true,
            ) { stepDirection(0, 1) },
        )
        add(JLabel())
    }

    /** Re-paint with the current cached [PcTheme.uiPalette] (no disk I/O). */
    fun refreshPalette() {
        repaint()
    }

    init {
        preferredSize = Dimension(diameterPx, diameterPx)
        minimumSize = Dimension(diameterPx, diameterPx)
        maximumSize = Dimension(diameterPx, diameterPx)
        isOpaque = false
        isFocusable = true
        getAccessibleContext().accessibleName = "Virtual movement joystick"
        getAccessibleContext().accessibleDescription =
            "Use arrow keys (+ Shift to run) or the directional pad buttons to move, Escape or Stop to halt, or drag with the mouse."
        toolTipText = if (horizontalMode == PcJoystickHorizontalMode.TURN) {
            "Virtual movement joystick: drag, use arrow keys (+ Shift to run), or click directional buttons to walk, run, and turn"
        } else {
            "Virtual movement joystick: drag, use arrow keys (+ Shift to run), or click directional buttons to walk, run, and strafe"
        }
        PcAccessibleControls.bindDirectionalPan(
            component = this,
            actionPrefix = "touch-joystick",
            onStep = { dx, dy -> stepDirection(dx, dy) },
            onHome = { release() },
            onStop = { release() },
        )
        addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                release()
            }
        })
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                requestFocusInWindow()
                pressed = true
                emitForPosition(e.x.toFloat(), e.y.toFloat())
            }

            override fun mouseDragged(e: MouseEvent) {
                if (!pressed) return
                emitForPosition(e.x.toFloat(), e.y.toFloat())
            }

            override fun mouseReleased(e: MouseEvent) {
                pressed = false
                knobNormX = 0f
                knobNormY = 0f
                emitState(PcTouchJoystickState.NEUTRAL)
                repaint()
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (handleKey(e.keyCode, down = true, shiftDown = e.isShiftDown)) e.consume()
            }

            override fun keyReleased(e: KeyEvent) {
                if (handleKey(e.keyCode, down = false, shiftDown = e.isShiftDown)) e.consume()
            }
        })
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                repaint()
            }

            override fun focusLost(e: FocusEvent) {
                if (heldArrowKeys.isNotEmpty() || shiftHeld) {
                    heldArrowKeys.clear()
                    shiftHeld = false
                    if (!pressed) {
                        knobNormX = 0f
                        knobNormY = 0f
                        emitState(PcTouchJoystickState.NEUTRAL)
                    }
                }
                repaint()
            }
        })
    }

    /**
     * Handle an arrow or Shift key event on the focused joystick pad
     * (shared by the Swing KeyListener and the headless selftest seam).
     * Arrow keys displace the knob along walk radius (0.60x); holding
     * Shift pushes past the 0.82 run-detent threshold (0.95x).
     */
    fun handleKey(keyCode: Int, down: Boolean, shiftDown: Boolean = false): Boolean {
        val handled = when (keyCode) {
            KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT -> {
                if (down) heldArrowKeys += keyCode else heldArrowKeys -= keyCode
                shiftHeld = shiftDown
                true
            }
            KeyEvent.VK_SHIFT -> {
                shiftHeld = down
                heldArrowKeys.isNotEmpty()
            }
            else -> false
        }
        if (!handled) return false
        emitForKeyboard()
        return true
    }

    private fun emitForKeyboard() {
        val dirX = (if (KeyEvent.VK_RIGHT in heldArrowKeys) 1f else 0f) -
            (if (KeyEvent.VK_LEFT in heldArrowKeys) 1f else 0f)
        val dirY = (if (KeyEvent.VK_DOWN in heldArrowKeys) 1f else 0f) -
            (if (KeyEvent.VK_UP in heldArrowKeys) 1f else 0f)
        if (dirX == 0f && dirY == 0f) {
            if (!pressed) {
                knobNormX = 0f
                knobNormY = 0f
                emitState(PcTouchJoystickState.NEUTRAL)
                repaint()
            }
            return
        }
        val maxRadiusPx = diameterPx * MAX_RADIUS_FRACTION
        val mag = if (shiftHeld) 0.95f else 0.60f
        val len = kotlin.math.hypot(dirX.toDouble(), dirY.toDouble()).toFloat().coerceAtLeast(1f)
        val dxPx = (dirX / len) * maxRadiusPx * mag
        val dyPx = (dirY / len) * maxRadiusPx * mag
        val (resolved, norm) = PcVirtualJoystickMath.resolve(
            dxPx = dxPx,
            dyPx = dyPx,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = horizontalMode,
        )
        knobNormX = norm.first
        knobNormY = norm.second
        emitState(resolved)
        repaint()
    }

    /** Resolve a pointer position (px, panel-relative) to a joystick state — the mouse listeners' shared path, and the selftest seam. */
    fun stateForPointer(xPx: Float, yPx: Float): Pair<PcTouchJoystickState, Pair<Float, Float>> {
        val cx = width / 2f
        val cy = height / 2f
        val maxRadiusPx = diameterPx * MAX_RADIUS_FRACTION
        return PcVirtualJoystickMath.resolve(
            dxPx = xPx - cx,
            dyPx = yPx - cy,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = horizontalMode,
        )
    }

    /**
     * Single-click / keyboard directional step routed through [PcVirtualJoystickMath.resolve]
     * and [emitState] without requiring pointer dragging (WCAG 2.2 SC 2.5.7 / G219).
     */
    fun stepDirection(dx: Int, dy: Int) {
        val maxRadiusPx = diameterPx * MAX_RADIUS_FRACTION
        val (resolved, norm) = PcVirtualJoystickMath.resolve(
            dxPx = dx * maxRadiusPx * 0.7f,
            dyPx = dy * maxRadiusPx * 0.7f,
            maxRadiusPx = maxRadiusPx,
            horizontalMode = horizontalMode,
        )
        pressed = resolved.active
        knobNormX = norm.first
        knobNormY = norm.second
        emitState(resolved)
        repaint()
        val label = when {
            dy < 0 -> "Moving forward"
            dy > 0 -> "Moving backward"
            dx < 0 -> if (horizontalMode == PcJoystickHorizontalMode.TURN) "Turning left" else "Strafing left"
            dx > 0 -> if (horizontalMode == PcJoystickHorizontalMode.TURN) "Turning right" else "Strafing right"
            else -> "Neutral"
        }
        liveRegion.announce(label, assertive = false)
    }

    private fun emitForPosition(xPx: Float, yPx: Float) {
        val (resolved, norm) = stateForPointer(xPx, yPx)
        knobNormX = norm.first
        knobNormY = norm.second
        emitState(resolved)
        repaint()
    }

    private fun emitState(next: PcTouchJoystickState) {
        state = next
        onStateChanged?.invoke(next)
    }

    /** Release the press programmatically (view stop / mode switch): NEUTRAL out, knob centred. */
    fun release() {
        heldArrowKeys.clear()
        shiftHeld = false
        if (!pressed && state == PcTouchJoystickState.NEUTRAL) return
        pressed = false
        knobNormX = 0f
        knobNormY = 0f
        emitState(PcTouchJoystickState.NEUTRAL)
        repaint()
        liveRegion.announce("Stopped — neutral", assertive = false)
    }

    override fun removeNotify() {
        // Android's DisposableEffect: NEUTRAL on dispose, so a press
        // torn down with the panel never sticks.
        if (state != PcTouchJoystickState.NEUTRAL) emitState(PcTouchJoystickState.NEUTRAL)
        super.removeNotify()
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        val cx = width / 2f
        val cy = height / 2f
        val outerRadius = minOf(width, height) * OUTER_RADIUS_FRACTION
        val runRingRadius = outerRadius * PcVirtualJoystickMath.DEFAULT_RUN_THRESHOLD
        val maxRadiusPx = diameterPx * MAX_RADIUS_FRACTION
        val isRun = state.runDetent
        val jc = resolveColors(PcTheme.uiPalette(), pressed = pressed, isRun = isRun)

        // Translucent themed base ring.
        g2.color = jc.padFill
        g2.fillOval(
            (cx - outerRadius).toInt(), (cy - outerRadius).toInt(),
            (outerRadius * 2).toInt(), (outerRadius * 2).toInt(),
        )
        // Outer border: run detent highlights in accent (sec2), press/focus in primary (pri), idle in outvChrome.
        g2.color = jc.outerBorder
        g2.stroke = java.awt.BasicStroke(if (isRun || hasFocus()) 4f else 3f)
        g2.drawOval(
            (cx - outerRadius).toInt(), (cy - outerRadius).toInt(),
            (outerRadius * 2).toInt(), (outerRadius * 2).toInt(),
        )
        // Inner run-threshold guide ring (>= 3.0:1 composited contrast over pad).
        g2.color = jc.runRing
        g2.stroke = java.awt.BasicStroke(2f)
        g2.drawOval(
            (cx - runRingRadius).toInt(), (cy - runRingRadius).toInt(),
            (runRingRadius * 2).toInt(), (runRingRadius * 2).toInt(),
        )
        // Crosshair direction ticks (>= 3.0:1 composited contrast over pad).
        val tickInner = outerRadius * 0.72f
        val tickOuter = outerRadius * 0.88f
        g2.color = jc.ticks
        g2.stroke = java.awt.BasicStroke(3f)
        g2.drawLine(cx.toInt(), (cy - tickInner).toInt(), cx.toInt(), (cy - tickOuter).toInt())
        g2.drawLine(cx.toInt(), (cy + tickInner).toInt(), cx.toInt(), (cy + tickOuter).toInt())
        g2.drawLine((cx - tickInner).toInt(), cy.toInt(), (cx - tickOuter).toInt(), cy.toInt())
        g2.drawLine((cx + tickInner).toInt(), cy.toInt(), (cx + tickOuter).toInt(), cy.toInt())
        // Thumbstick knob.
        val knobCenterX = cx + knobNormX * maxRadiusPx
        val knobCenterY = cy - knobNormY * maxRadiusPx
        val knobRadius = outerRadius * KNOB_RADIUS_FRACTION
        g2.color = jc.knobFill
        g2.fillOval(
            (knobCenterX - knobRadius).toInt(), (knobCenterY - knobRadius).toInt(),
            (knobRadius * 2).toInt(), (knobRadius * 2).toInt(),
        )
        g2.color = jc.knobBorder
        g2.stroke = java.awt.BasicStroke(3f)
        g2.drawOval(
            (knobCenterX - knobRadius).toInt(), (knobCenterY - knobRadius).toInt(),
            (knobRadius * 2).toInt(), (knobRadius * 2).toInt(),
        )
    }

    /** Contrast-enforced paint colors for one joystick state (shared by [paintComponent] and `SelfTest`). */
    data class JoystickColors(
        val padFill: Color,
        val outerBorder: Color,
        val runRing: Color,
        val ticks: Color,
        val knobFill: Color,
        val knobBorder: Color,
    )

    companion object {
        /** Android's 136dp diameter (Windows dp ≈ px at 96 DPI). */
        const val DIAMETER_PX = 136

        /** maxRadius = diameter * 0.34 (Android's `with(density) { (diameter * 0.34f).toPx() }`). */
        const val MAX_RADIUS_FRACTION = 0.34f

        /** Outer ring = minDimension * 0.46 (Android's Canvas). */
        const val OUTER_RADIUS_FRACTION = 0.46f

        /** Knob radius = outer radius * 0.40 (Android's Canvas). */
        const val KNOB_RADIUS_FRACTION = 0.40f

        /**
         * Resolve all joystick paint colors from a typed [PcUiPalette] with WCAG AA
         * non-text contrast (>= 3.0:1, G207) enforced on every ring, tick, and knob stroke.
         */
        fun resolveColors(ui: PcUiPalette, pressed: Boolean, isRun: Boolean): JoystickColors {
            val padFill = Color(ui.surf.red, ui.surf.green, ui.surf.blue, if (pressed) 184 else 143)
            val padOnBg = PcOverlayContrast.compositeOver(padFill, ui.bg)
            val padOnSurf = PcOverlayContrast.compositeOver(padFill, ui.surf)

            val rawOuter = when {
                isRun -> ui.sec2
                pressed -> ui.pri
                else -> Color(ui.outvChrome.red, ui.outvChrome.green, ui.outvChrome.blue, 217)
            }
            val outerBorder = PcOverlayContrast.ensureCompositedContrastAgainstBoth(
                rawOuter, ui.bg, ui.surf, PcColorContrast.WCAG_AA_CHROME,
            )

            val runRingBase = if (isRun) ui.sec2 else ui.ink2
            val rawRunRing = Color(runRingBase.red, runRingBase.green, runRingBase.blue, if (isRun) 115 else 46)
            val runRing = PcOverlayContrast.ensureCompositedContrastAgainstBoth(
                rawRunRing, padOnBg, padOnSurf, PcColorContrast.WCAG_AA_CHROME,
            )

            val rawTicks = Color(ui.ink2.red, ui.ink2.green, ui.ink2.blue, 107)
            val ticks = PcOverlayContrast.ensureCompositedContrastAgainstBoth(
                rawTicks, padOnBg, padOnSurf, PcColorContrast.WCAG_AA_CHROME,
            )

            val rawKnobFill = when {
                isRun -> ui.sec2
                pressed -> ui.pri
                else -> ui.surf2
            }
            val knobFill = if (pressed || isRun) {
                PcOverlayContrast.ensureCompositedContrastAgainstBoth(
                    rawKnobFill, padOnBg, padOnSurf, PcColorContrast.WCAG_AA_CHROME,
                )
            } else {
                rawKnobFill
            }
            val rawKnobBorder = when {
                isRun -> ui.sec2
                pressed -> ui.pri
                else -> ui.outvChrome
            }
            val knobBorder = PcOverlayContrast.ensureCompositedContrastAgainstBoth(
                rawKnobBorder, padOnBg, padOnSurf, PcColorContrast.WCAG_AA_CHROME,
            )

            return JoystickColors(
                padFill = padFill,
                outerBorder = outerBorder,
                runRing = runRing,
                ticks = ticks,
                knobFill = knobFill,
                knobBorder = knobBorder,
            )
        }
    }
}
