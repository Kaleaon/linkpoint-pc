package app.linkpoint.pc

import java.awt.Component
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.net.URLEncoder
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPopupMenu
import javax.swing.JTextPane
import javax.swing.SwingUtilities
import javax.swing.text.AttributeSet
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import javax.swing.text.StyledDocument

/** A validated SLurl span `[start, endExclusive)` inside a chat message string. */
data class ChatSlurlSpan(
    val start: Int,
    val endExclusive: Int,
    val rawUrl: String,
    val destination: PcSlurlDestination,
)

/** Metadata stored on a [StyledDocument] link run for click / context-menu handling. */
data class ChatSlurlLink(
    val rawUrl: String,
    val destination: PcSlurlDestination,
)

/**
 * Shared clickable SLurl transcript controller for `localChatPane`, `imTranscript`,
 * `tornOffPanes`, and `groupTranscript`.
 *
 * Every candidate URL token is strictly validated through [PcSlurlParser.parseUrl]
 * so plain region names, arbitrary web URLs, and non-location `/app/` URIs remain
 * plain text. Left-clicking always shows a confirmation dialog before teleporting,
 * matching the external SLurl safety policy.
 */
object ChatLinkController {
    const val SLURL_LINK_ATTR = "linkpoint.slurl.link"

    private val CANDIDATE_URL_REGEX = Regex("""(?i)\b(?:secondlife|sl|hop|https?)://[^\s<>"]+""")
    private const val TRAILING_PUNCTUATION = ".,;:!?"

    /**
     * Extracts all validated SLurl spans in [text], in order and non-overlapping.
     * Trims trailing sentence punctuation, unmatched closing brackets, and matching
     * surrounding single quotes before validating with [PcSlurlParser.parseUrl].
     */
    fun extractSlurlSpans(text: String): List<ChatSlurlSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<ChatSlurlSpan>()
        for (match in CANDIDATE_URL_REGEX.findAll(text)) {
            val start = match.range.first
            var end = match.range.last + 1
            val precedingChar = if (start > 0) text[start - 1] else null

            while (end > start) {
                val last = text[end - 1]
                val trim = when {
                    last in TRAILING_PUNCTUATION -> true
                    last == ')' -> countChar(text, start, end, ')') > countChar(text, start, end, '(')
                    last == ']' -> countChar(text, start, end, ']') > countChar(text, start, end, '[')
                    last == '}' -> countChar(text, start, end, '}') > countChar(text, start, end, '{')
                    last == '\'' && precedingChar == '\'' -> true
                    else -> false
                }
                if (trim) end-- else break
            }

            if (end <= start) continue
            val candidate = text.substring(start, end)
            val destination = PcSlurlParser.parseUrl(candidate) ?: continue
            spans += ChatSlurlSpan(
                start = start,
                endExclusive = end,
                rawUrl = candidate,
                destination = destination,
            )
        }
        return spans
    }

    /**
     * Converts any validated [PcSlurlDestination] (including `sl://`, `hop://`,
     * `secondlife:///app/teleport/...`, and web map SLurls) into a canonical
     * `secondlife://` URL accepted by [MinimapPanel.setWaypointFromSlurl].
     */
    fun toMinimapSlurl(destination: PcSlurlDestination): String {
        val encodedRegion = URLEncoder.encode(destination.region, "UTF-8").replace("+", "%20")
        return "secondlife://$encodedRegion/${destination.x}/${destination.y}/${destination.z}"
    }

    /**
     * Appends [text] to [doc] using [baseAttrs], styling any validated SLurl spans
     * as underlined clickable links while preserving base attributes (such as
     * `@mention` bold/background, history italic, or system italic).
     */
    fun appendSpanWithLinks(doc: StyledDocument, text: String, baseAttrs: AttributeSet) {
        val spans = extractSlurlSpans(text)
        if (spans.isEmpty()) {
            doc.insertString(doc.length, text, baseAttrs)
            return
        }
        var cursor = 0
        for (span in spans) {
            if (span.start > cursor) {
                doc.insertString(doc.length, text.substring(cursor, span.start), baseAttrs)
            }
            val linkAttrs = SimpleAttributeSet(baseAttrs).apply {
                StyleConstants.setUnderline(this, true)
                StyleConstants.setForeground(this, PcTheme.chatTextColor(PcTheme.colors.pri))
                addAttribute(SLURL_LINK_ATTR, ChatSlurlLink(span.rawUrl, span.destination))
            }
            doc.insertString(doc.length, span.rawUrl, linkAttrs)
            cursor = span.endExclusive
        }
        if (cursor < text.length) {
            doc.insertString(doc.length, text.substring(cursor), baseAttrs)
        }
    }

    /** Appends [text] followed by a newline, rendering validated SLurl spans as links. */
    fun appendLineWithLinks(doc: StyledDocument, text: String, baseAttrs: AttributeSet) {
        appendSpanWithLinks(doc, text, baseAttrs)
        doc.insertString(doc.length, "\n", baseAttrs)
    }

    /**
     * Attaches hover cursor/tooltip, confirmed left-click teleport, and right-click
     * context menu (Teleport, Set Minimap Waypoint, Copy SLurl) to [pane].
     */
    fun attach(
        pane: JTextPane,
        parentComponent: Component?,
        onTeleport: (ChatSlurlLink) -> Unit,
        onSetWaypoint: (ChatSlurlLink) -> Unit,
        onCopySlurl: (ChatSlurlLink) -> Unit,
        onExtraContextMenu: ((JPopupMenu, MouseEvent) -> Unit)? = null,
    ) {
        val listener = object : MouseAdapter() {
            private var hoveringLink = false

            override fun mouseMoved(e: MouseEvent) {
                val link = linkAtPoint(pane, e.point)
                if (link != null) {
                    if (!hoveringLink) {
                        pane.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        hoveringLink = true
                    }
                    pane.toolTipText = "${link.destination.toDisplayLabel()} — Click to teleport, right-click for options"
                } else if (hoveringLink) {
                    pane.cursor = Cursor.getDefaultCursor()
                    pane.toolTipText = null
                    hoveringLink = false
                }
            }

            override fun mouseExited(e: MouseEvent) {
                if (hoveringLink) {
                    pane.cursor = Cursor.getDefaultCursor()
                    pane.toolTipText = null
                    hoveringLink = false
                }
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) showContextMenu(e)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) showContextMenu(e)
            }

            override fun mouseClicked(e: MouseEvent) {
                if (e.isPopupTrigger || !SwingUtilities.isLeftMouseButton(e) || e.clickCount != 1) return
                // Never trigger a teleport when the user dragged to select text.
                if (pane.selectionStart != pane.selectionEnd) return
                val link = linkAtPoint(pane, e.point) ?: return
                confirmAndTeleport(parentComponent ?: pane, link, onTeleport)
            }

            private fun showContextMenu(e: MouseEvent) {
                val link = linkAtPoint(pane, e.point)
                val menu = JPopupMenu()
                if (link != null) {
                    val teleportItem = JMenuItem(PcStrings.desktopFmt("Teleport to {0}…", link.destination.toDisplayLabel()))
                    teleportItem.addActionListener {
                        confirmAndTeleport(parentComponent ?: pane, link, onTeleport)
                    }
                    val waypointItem = JMenuItem(PcStrings.desktop("Set Minimap Waypoint"))
                    waypointItem.addActionListener { onSetWaypoint(link) }
                    val copyItem = JMenuItem(PcStrings.desktop("Copy SLurl"))
                    copyItem.addActionListener { onCopySlurl(link) }
                    menu.add(teleportItem)
                    menu.add(waypointItem)
                    menu.addSeparator()
                    menu.add(copyItem)
                }
                if (onExtraContextMenu != null) {
                    if (menu.componentCount > 0) menu.addSeparator()
                    onExtraContextMenu(menu, e)
                }
                if (menu.componentCount > 0) {
                    menu.show(pane, e.x, e.y)
                }
            }
        }
        pane.addMouseListener(listener)
        pane.addMouseMotionListener(listener)
    }

    private fun confirmAndTeleport(
        parent: Component,
        link: ChatSlurlLink,
        onTeleport: (ChatSlurlLink) -> Unit,
    ) {
        val choice = JOptionPane.showConfirmDialog(
            parent,
            "Teleport to ${link.destination.toDisplayLabel()}?\n\n${link.rawUrl}",
            "Confirm Teleport",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (choice == JOptionPane.YES_OPTION) {
            onTeleport(link)
        }
    }

    private fun linkAtPoint(pane: JTextPane, point: Point): ChatSlurlLink? {
        val doc = pane.styledDocument
        if (doc.length == 0) return null
        val pos = runCatching { pane.viewToModel2D(point) }.getOrNull() ?: return null
        if (pos < 0 || pos >= doc.length) return null

        // Verify the click actually landed near the character's rendered bounds
        // rather than in trailing whitespace past the end of the line.
        val bounds = runCatching { pane.modelToView2D(pos) }.getOrNull() ?: return null
        val maxY = bounds.maxY + 4.0
        val minY = bounds.minY - 4.0
        if (point.y < minY || point.y > maxY) return null
        val nextBounds = if (pos + 1 < doc.length) {
            runCatching { pane.modelToView2D(pos + 1) }.getOrNull()
        } else {
            null
        }
        val charRight = if (nextBounds != null && kotlin.math.abs(nextBounds.y - bounds.y) < 1.0 && nextBounds.x > bounds.x) {
            nextBounds.x
        } else {
            bounds.maxX + 12.0
        }
        if (point.x < bounds.minX - 2.0 || point.x > charRight + 2.0) return null

        val elem = doc.getCharacterElement(pos)
        return elem.attributes.getAttribute(SLURL_LINK_ATTR) as? ChatSlurlLink
    }

    private fun countChar(s: String, start: Int, end: Int, target: Char): Int {
        var count = 0
        for (i in start until end) {
            if (s[i] == target) count++
        }
        return count
    }
}
