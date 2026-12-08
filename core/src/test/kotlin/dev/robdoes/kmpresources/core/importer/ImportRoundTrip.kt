package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * Test helper: runs the importer, regenerates every imported module from the new catalog and compares the
 * attributes of the original string resources with the regenerated ones.
 *
 * It only uses the public API (import, plan, render) and a plain DOM parser, so the comparison does not depend on
 * how the importer models attributes internally.
 */
internal object ImportRoundTrip {

    /** Tags of the string resources the importer is responsible for. */
    private val STRING_TAGS = setOf("string", "plurals", "string-array")

    /** Child elements of `<plurals>` and `<string-array>` that AAPT2 skips. */
    private val IGNORED_CHILD_TAGS = setOf("skip", "eat-comment")

    /**
     * One top-level string resource reduced to what AAPT2 and Lint see in its start tag.
     *
     * @property tag the element name, e.g. `string`.
     * @property name the `name` attribute.
     * @property attributes every other attribute as `{namespaceUri}localName=value`, sorted.
     * @property itemAttributes the attributes of each `<item>` child in the same form (including `quantity`), one
     *   sorted list per item; the items are sorted too, because plural items may be written in any order. Any other
     *   child element of a `<plurals>` or `<string-array>` except `<skip>` and `<eat-comment>` appears as a
     *   one-element list `<{namespaceUri}localName>`.
     */
    data class ResourceSignature(
        val tag: String,
        val name: String,
        val attributes: List<String>,
        val itemAttributes: List<List<String>> = emptyList(),
    ) {
        override fun toString(): String =
            "<$tag name=\"$name\" ${attributes.joinToString(" ")}>" + itemAttributes.joinToString("") { "<item ${it.joinToString(" ")}>" }
    }

    /**
     * The outcome of [run].
     *
     * @property result the importer result.
     * @property regenerated rendered XML per `module` and `values*` folder of every planned file.
     */
    class Outcome(val result: ImportResult, val regenerated: Map<Pair<ModulePath, String>, String>) {
        val report: ImportReport get() = result.report
    }

    /** Imports [sources] and renders every planned file of every module that appears in [sources]. */
    fun run(sources: List<ImportSource>, defaultLocale: LocaleTag): Outcome {
        val result = XmlImporter.import(sources, defaultLocale)
        val sourceSets = XmlImporter.moduleSourceSets(sources)
        val regenerated = mutableMapOf<Pair<ModulePath, String>, String>()
        for ((module, platform) in sources.map { it.module to it.platform }.distinct()) {
            val plan = ResourceGenerator.plan(
                result.catalog,
                module,
                platform,
                sourceSets[module] ?: platform.defaultSourceSet,
            )
            for (file in plan.files) {
                regenerated[module to file.relativeDir.substringAfterLast('/')] = file.render(platform, "kmp-resources.yml")
            }
        }
        return Outcome(result, regenerated)
    }

    /**
     * Returns the signatures of all original string resources whose start tag or `<item>` start tags (attributes,
     * including namespaced ones such as `tools:ignore`) do not appear in the regenerated file of the same module and
     * folder.
     *
     * Files in folders that the importer reports as not imported (listed in [ImportReport.skipped]) are left out:
     * they are not taken over, so nothing in them changes.
     */
    fun lostAttributes(sources: List<ImportSource>, outcome: Outcome): Map<String, List<ResourceSignature>> {
        val lost = mutableMapOf<String, List<ResourceSignature>>()
        for (source in sources) {
            if (outcome.report.skipped.any { isAbout(it, source) }) continue
            val original = signatures(source.text)
            if (original.isEmpty()) continue
            val regeneratedText = outcome.regenerated[source.module to source.folder]
            val regenerated = regeneratedText?.let(::signatures).orEmpty().toSet()
            val missing = original.filter { it !in regenerated }
            if (missing.isNotEmpty()) lost[source.displayPath] = missing
        }
        return lost
    }

    /** Whether the report line [line] names the directory of [source] (e.g. a "not imported" entry). */
    private fun isAbout(line: String, source: ImportSource): Boolean {
        if (source.displayPath in line) return true
        val folderPattern = Regex("/" + Regex.escape(source.folder) + "(/|\\s|$|[:,;)'\"])")
        return source.module.toString() in line && folderPattern.containsMatchIn(line)
    }

    /** Parses [xml] namespace-aware and returns the signature of every top-level string resource. */
    fun signatures(xml: String): List<ResourceSignature> {
        val root = parse(xml)
        val result = mutableListOf<ResourceSignature>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val element = children.item(i) as? Element ?: continue
            val tag = element.localName ?: element.tagName
            if (tag !in STRING_TAGS) continue
            val items = mutableListOf<List<String>>()
            val itemNodes = element.childNodes
            for (j in 0 until itemNodes.length) {
                if (tag == "string") break
                val item = itemNodes.item(j) as? Element ?: continue
                val childTag = item.localName ?: item.tagName
                when {
                    item.namespaceURI == null && childTag == "item" -> items += attributesOf(item, skipName = false)
                    // AAPT2 ignores these two (ShouldIgnoreElement in tools/aapt2/ResourceParser.cpp), so losing them
                    // changes nothing.
                    item.namespaceURI == null && childTag in IGNORED_CHILD_TAGS -> Unit
                    else -> items += listOf("<{${item.namespaceURI.orEmpty()}}$childTag>")
                }
            }
            result += ResourceSignature(
                tag,
                element.getAttribute("name"),
                attributesOf(element, skipName = true),
                items.sortedBy { it.joinToString(" ") },
            )
        }
        return result
    }

    /** Every attribute of [element] except namespace declarations (and `name` if [skipName]), sorted. */
    private fun attributesOf(element: Element, skipName: Boolean): List<String> {
        val attributes = mutableListOf<String>()
        val attrs = element.attributes
        for (a in 0 until attrs.length) {
            val attr = attrs.item(a)
            if (attr.namespaceURI == XMLConstants.XMLNS_ATTRIBUTE_NS_URI) continue
            if (skipName && attr.namespaceURI == null && attr.localName == "name") continue
            attributes += "{${attr.namespaceURI.orEmpty()}}${attr.localName}=${attr.nodeValue}"
        }
        return attributes.sorted()
    }

    private fun parse(xml: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }

    /** Builds an Android [ImportSource] for [module] in the `main` source set. */
    fun android(module: ModulePath, folder: String, text: String): ImportSource =
        ImportSource(module, ResourcePlatform.ANDROID, "main", folder, "strings.xml", text)

    /** Builds a Compose Multiplatform [ImportSource] for [module] in the `commonMain` source set. */
    fun compose(module: ModulePath, folder: String, fileName: String, text: String): ImportSource =
        ImportSource(module, ResourcePlatform.COMPOSE, "commonMain", folder, fileName, text)

    /** Everything a report says, for "is it visible in the report" checks. */
    fun reportText(report: ImportReport): String =
        (report.blocking + report.skipped + report.legacyEscapes).joinToString("\n")
}
