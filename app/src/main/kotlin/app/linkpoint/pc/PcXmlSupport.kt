package app.linkpoint.pc

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Shared XXE-hardened DOM parsing, child-element traversal, and XML
 * escaping helpers for the Windows bridge — mirror of Android PR #90
 * (90d3ee76, "Consolidate XXE-hardened DOM parsers into internal
 * XmlSupport", mirror cycle 453).
 *
 * PR #90 was a consolidation, not new hardening: the three XXE
 * features + expandEntityReferences=false below are byte-identical
 * to what PcColladaToGltfConverter / PcMeshUploadEncoder already
 * set inline (credited, not re-hardened). What changes here is that
 * the Windows shell now has ONE copy instead of two, plus the
 * shared escapeXml (with PR #90's optional quote mode) replacing
 * AccessibilityRemap's private copy. LLSD XML / XML-RPC / grid-info
 * parsing lives in core (base) on this platform — the bridge only
 * consumes Llsd.parseXml/toXml — so those surfaces inherit core's
 * XmlSupport and have no local parser to consolidate.
 */
internal object PcXmlSupport {
    private val XXE_FEATURES = listOf(
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
    )

    fun newSafeDocumentBuilder(): DocumentBuilder {
        val factory = DocumentBuilderFactory.newInstance()
        // Never resolve DTDs or external entities on untrusted XML inputs.
        for ((feature, value) in XXE_FEATURES) {
            runCatching { factory.setFeature(feature, value) }
        }
        factory.isExpandEntityReferences = false
        return factory.newDocumentBuilder()
    }

    fun parseDocument(bytes: ByteArray): Document =
        newSafeDocumentBuilder().parse(ByteArrayInputStream(bytes))

    fun childElements(parent: Element?): List<Element> {
        parent ?: return emptyList()
        val out = ArrayList<Element>()
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element) out.add(node)
            node = node.nextSibling
        }
        return out
    }

    fun firstChildByTag(parent: Element?, tag: String): Element? {
        parent ?: return null
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) return node
            node = node.nextSibling
        }
        return null
    }

    fun childElementsByTag(parent: Element?, tag: String): List<Element> {
        parent ?: return emptyList()
        val out = ArrayList<Element>()
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element && node.tagName == tag) out.add(node)
            node = node.nextSibling
        }
        return out
    }

    fun escapeXml(text: String, escapeQuotes: Boolean = false): String = buildString(text.length) {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> if (escapeQuotes) append("&quot;") else append(c)
                '\'' -> if (escapeQuotes) append("&apos;") else append(c)
                else -> append(c)
            }
        }
    }
}
