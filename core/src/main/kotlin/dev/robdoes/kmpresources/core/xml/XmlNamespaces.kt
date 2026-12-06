package dev.robdoes.kmpresources.core.xml

/**
 * Namespace rules for prefixed attributes on resource elements, such as `tools:ignore`.
 *
 * Attributes are kept by their qualified name as written in the file (`prefix:local`). The URI of each prefix is
 * declared once on the generated `<resources>` element.
 */
public object XmlNamespaces {

    /** The Android tools namespace used by `tools:ignore`, `tools:targetApi`, … */
    public const val TOOLS_URI: String = "http://schemas.android.com/tools"

    /** The prefix bound by the XML specification itself; it is never declared. */
    public const val XML_PREFIX: String = "xml"

    /** Prefixes whose URI is known without a declaration in the catalog. */
    public val PREDEFINED: Map<String, String> = mapOf("tools" to TOOLS_URI)

    private val NC_NAME = Regex("""^[A-Za-z_][A-Za-z0-9_.\-]*$""")

    /** The prefix of the qualified attribute name [name] (`tools` for `tools:ignore`), or `null` if it has none. */
    public fun prefixOf(name: String): String? = name.substringBefore(':', "").ifEmpty { null }

    /** Whether [name] is a valid XML name without a colon (an NCName, restricted to ASCII). */
    public fun isValidNcName(name: String): Boolean = NC_NAME.matches(name)

    /** Whether [name] is a valid attribute name: `local` or `prefix:local`, both parts NCNames. */
    public fun isValidAttributeName(name: String): Boolean {
        val parts = name.split(':')
        return parts.size in 1..2 && parts.all(::isValidNcName)
    }

    /** All prefixes used by attributes of [elements] that need a declaration, sorted (`xml` is left out). */
    public fun usedPrefixes(elements: Collection<XmlResourceElement>): List<String> =
        elements.flatMap { it.attributes.keys }.mapNotNull(::prefixOf).filter { it != XML_PREFIX }.distinct().sorted()

    /**
     * The declarations `<resources>` needs for [elements]: every used prefix mapped to its URI from [namespaces]
     * or [PREDEFINED], sorted by prefix.
     *
     * @throws IllegalArgumentException if a used prefix has no URI.
     */
    public fun declarationsFor(elements: Collection<XmlResourceElement>, namespaces: Map<String, String>): Map<String, String> =
        usedPrefixes(elements).associateWithTo(sortedMapOf()) { prefix ->
            requireNotNull(namespaces[prefix] ?: PREDEFINED[prefix]) { "No namespace URI declared for prefix '$prefix'" }
        }
}
