package app.linkpoint.pc

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader
import javax.xml.stream.util.StreamReaderDelegate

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

    private val safeDocumentBuilderFactory: DocumentBuilderFactory by lazy {
        DocumentBuilderFactory.newInstance().apply {
            // Never resolve DTDs or external entities on untrusted XML inputs.
            for ((feature, value) in XXE_FEATURES) {
                runCatching { setFeature(feature, value) }
            }
            isExpandEntityReferences = false
        }
    }

    private val safeXmlInputFactory: XMLInputFactory by lazy {
        XMLInputFactory.newInstance().apply {
            // Never resolve DTDs or external entities on untrusted XML inputs.
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }
    }

    private class SafeXmlStreamReader(delegate: XMLStreamReader) : StreamReaderDelegate(delegate) {
        override fun next(): Int {
            val event = try {
                super.next()
            } catch (e: XMLStreamException) {
                throw toSaxParseException(e)
            }
            if (event == XMLStreamConstants.DTD) {
                throw doctypeDisallowedException()
            }
            return event
        }

        override fun nextTag(): Int {
            val event = try {
                super.nextTag()
            } catch (e: XMLStreamException) {
                throw toSaxParseException(e)
            }
            if (event == XMLStreamConstants.DTD) {
                throw doctypeDisallowedException()
            }
            return event
        }

        private fun doctypeDisallowedException(): SAXParseException {
            val loc = location
            return SAXParseException(
                "DOCTYPE is disallowed when the feature \"http://apache.org/xml/features/disallow-doctype-decl\" set to true.",
                loc?.publicId,
                loc?.systemId,
                loc?.lineNumber ?: -1,
                loc?.columnNumber ?: -1,
            )
        }
    }

    private fun toSaxParseException(e: XMLStreamException): SAXParseException {
        val loc = e.location
        return SAXParseException(
            e.message ?: "XML stream parse error",
            loc?.publicId,
            loc?.systemId,
            loc?.lineNumber ?: -1,
            loc?.columnNumber ?: -1,
            e,
        )
    }

    fun newSafeDocumentBuilder(): DocumentBuilder = synchronized(safeDocumentBuilderFactory) {
        safeDocumentBuilderFactory.newDocumentBuilder()
    }

    fun parseDocument(bytes: ByteArray): Document =
        newSafeDocumentBuilder().parse(ByteArrayInputStream(bytes))

    fun newSafeXmlStreamReader(bytes: ByteArray): XMLStreamReader {
        val raw = synchronized(safeXmlInputFactory) {
            try {
                safeXmlInputFactory.createXMLStreamReader(ByteArrayInputStream(bytes))
            } catch (e: XMLStreamException) {
                throw toSaxParseException(e)
            }
        }
        return SafeXmlStreamReader(raw)
    }

    inline fun <T> withSafeXmlStreamReader(bytes: ByteArray, block: (XMLStreamReader) -> T): T {
        val reader = newSafeXmlStreamReader(bytes)
        return try {
            block(reader)
        } finally {
            runCatching { reader.close() }
        }
    }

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
