package dev.robdoes.kmpresources.core.xliff

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** The XLIFF input cannot be used at all (malformed XML, wrong root element, missing languages, …). */
public class XliffException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * A parsed XLIFF 1.2 document, reduced to what the import needs.
 *
 * @property files the `<file>` elements in document order.
 */
public data class XliffDocument(val files: List<XliffFile>)

/**
 * One `<file>` element.
 *
 * @property sourceLanguage the `source-language` attribute.
 * @property targetLanguage the `target-language` attribute, or `null` if absent.
 * @property units all `<trans-unit>` elements of the body, also those inside `<group>`s, in document order.
 */
public data class XliffFile(val sourceLanguage: String, val targetLanguage: String?, val units: List<XliffUnit>)

/**
 * One `<trans-unit>`.
 *
 * @property id the `id` attribute.
 * @property resname the `resname` attribute, or `null`.
 * @property source the text of `<source>`.
 * @property target the text of `<target>`, or `null` if the unit has no `<target>`.
 * @property state the `state` attribute of `<target>`, or `null`.
 * @property translate `false` for `translate="no"` on the unit or an enclosing group.
 * @property approved `true` for `approved="yes"` on the `<trans-unit>`: the spec defines it as "Indicates whether a
 *   translation is final or has passed its final review."
 * @property unsupportedMarkup names of inline elements in `<source>`/`<target>` whose original text cannot be
 *   restored (`<x/>`, `<bx/>`, `<ex/>`); empty for plain text.
 */
public data class XliffUnit(
    val id: String,
    val resname: String?,
    val source: String,
    val target: String?,
    val state: String?,
    val translate: Boolean = true,
    val unsupportedMarkup: List<String> = emptyList(),
    val approved: Boolean = false,
) {
    /** The key that identifies the unit: `resname` if present (as Weblate and Symfony do), otherwise `id`. */
    val key: String get() = resname?.takeIf { it.isNotEmpty() } ?: id
}

/**
 * Parses XLIFF 1.2 documents (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html).
 *
 * Inline elements: `<g>`, `<mrk>`, `<ph>`, `<bpt>`, `<ept>`, `<it>` and `<sub>` contribute their text content (for
 * the placeholder elements that is the original native code, e.g. `%1$s`), so plain-text round trips also survive
 * tools that wrap placeholders. `<x/>`, `<bx/>` and `<ex/>` only reference code stored elsewhere; units containing
 * them are reported in [XliffUnit.unsupportedMarkup]. DTDs and external entities are rejected.
 *
 * Stateless and thread-safe.
 */
public object XliffReader {

    private val EMPTY_CODES = setOf("x", "bx", "ex")

    /** Parses [text]. @throws XliffException if it is not a well-formed XLIFF document. */
    public fun read(text: String): XliffDocument {
        val document = try {
            factory().newDocumentBuilder().apply { setErrorHandler(null) }.parse(InputSource(StringReader(text)))
        } catch (e: SAXException) {
            throw XliffException("Malformed XML: ${e.message}", e)
        }
        val root = document.documentElement
        if (root == null || root.localName != "xliff") throw XliffException("Root element must be <xliff>")
        val version = root.getAttribute("version")
        if (version.isNotEmpty() && !version.startsWith("1.")) {
            throw XliffException("XLIFF version $version is not supported; export XLIFF 1.2 from your translation tool")
        }
        val files = root.children("file").map { file ->
            val units = mutableListOf<XliffUnit>()
            file.children("body").forEach { collect(it, translate = true, into = units) }
            XliffFile(
                sourceLanguage = file.getAttribute("source-language"),
                targetLanguage = file.getAttribute("target-language").takeIf { it.isNotBlank() },
                units = units,
            )
        }
        if (files.isEmpty()) throw XliffException("The document contains no <file> element")
        return XliffDocument(files)
    }

    private fun collect(container: Element, translate: Boolean, into: MutableList<XliffUnit>) {
        container.childElements().forEach { element ->
            val ownTranslate = translate && element.getAttribute("translate") != "no"
            when (element.localName) {
                "group" -> collect(element, ownTranslate, into)
                "trans-unit" -> into += unit(element, ownTranslate)
            }
        }
    }

    private fun unit(element: Element, translate: Boolean): XliffUnit {
        val id = element.getAttribute("id")
        val unsupported = mutableListOf<String>()
        val source = element.children("source").firstOrNull()?.let { content(it, unsupported) }
            ?: throw XliffException("<trans-unit id=\"$id\"> has no <source>")
        val targetElement = element.children("target").firstOrNull()
        return XliffUnit(
            id = id,
            resname = element.getAttribute("resname").takeIf { element.hasAttribute("resname") },
            source = source,
            target = targetElement?.let { content(it, unsupported) },
            state = targetElement?.getAttribute("state")?.takeIf { it.isNotEmpty() },
            translate = translate,
            unsupportedMarkup = unsupported.distinct(),
            approved = element.getAttribute("approved") == "yes",
        )
    }

    /** Text of [element] with inline elements flattened; see the class documentation. */
    private fun content(element: Element, unsupported: MutableList<String>): String = buildString {
        fun walk(node: Node) {
            val children = node.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                when (child.nodeType) {
                    Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> append(child.nodeValue)
                    Node.ELEMENT_NODE -> {
                        val name = child.localName ?: child.nodeName
                        if (name in EMPTY_CODES) unsupported += "<$name/>" else walk(child)
                    }
                }
            }
        }
        walk(element)
    }

    private fun Element.childElements(): List<Element> {
        val nodes = childNodes
        return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>()
    }

    private fun Element.children(name: String): List<Element> = childElements().filter { it.localName == name }

    private fun factory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isXIncludeAware = false
        isExpandEntityReferences = false
        isNamespaceAware = true
        isCoalescing = true
    }
}
