package com.mmetem55.prytinq.scan

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Tiny namespace-blind view of an XML element: matches tags by local name, which is all the scanner dialects need. */
internal class XNode(private val e: Element) {
    val name: String get() = e.tagName.substringAfter(':')
    val text: String get() = e.textContent.trim()

    fun children(tag: String? = null): List<XNode> {
        val out = ArrayList<XNode>()
        var n: Node? = e.firstChild
        while (n != null) {
            if (n is Element) { val x = XNode(n); if (tag == null || x.name == tag) out += x }
            n = n.nextSibling
        }
        return out
    }

    fun child(tag: String): XNode? = children(tag).firstOrNull()

    /** All descendants called [tag], document order. */
    fun all(tag: String): List<XNode> {
        val out = ArrayList<XNode>()
        fun walk(x: XNode) { for (c in x.children()) { if (c.name == tag) out += c; walk(c) } }
        walk(this)
        return out
    }

    fun first(tag: String): XNode? = all(tag).firstOrNull()
    fun textOf(tag: String): String? = first(tag)?.text
    fun intOf(tag: String): Int? = textOf(tag)?.toIntOrNull()
}

internal fun parseXml(bytes: ByteArray): XNode? = runCatching {
    val f = DocumentBuilderFactory.newInstance()
    f.isNamespaceAware = false
    runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    val doc = f.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    XNode(doc.documentElement)
}.getOrNull()

/** Resolutions worth offering when a device reports a continuous range. */
internal val STANDARD_DPI = listOf(75, 100, 150, 200, 300, 400, 600, 1200, 2400)
