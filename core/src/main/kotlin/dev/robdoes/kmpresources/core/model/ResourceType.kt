package dev.robdoes.kmpresources.core.model

/**
 * The kind of a string resource.
 *
 * @property yamlName the value used for the `type:` field in the catalog.
 * @property xmlTag the XML element name in Android / Compose Multiplatform resource files.
 */
public enum class ResourceType(public val yamlName: String, public val xmlTag: String) {
    STRING("string", "string"),
    PLURAL("plural", "plurals"),
    ARRAY("array", "string-array"),
    ;

    public companion object {
        /** Resolves a `type:` value from the catalog, or `null` if unknown. */
        public fun fromYamlName(name: String): ResourceType? = entries.firstOrNull { it.yamlName == name }

        /** Resolves an XML element name, or `null` if the element is not a string resource. */
        public fun fromXmlTag(tag: String): ResourceType? = entries.firstOrNull { it.xmlTag == tag }
    }
}

/**
 * CLDR plural categories as used by `<item quantity="…">`.
 *
 * @property yamlName the key used in the catalog and as `quantity` attribute in XML.
 */
public enum class PluralCategory(public val yamlName: String) {
    ZERO("zero"),
    ONE("one"),
    TWO("two"),
    FEW("few"),
    MANY("many"),
    OTHER("other"),
    ;

    public companion object {
        /** Resolves a category name, or `null` if unknown. */
        public fun fromYamlName(name: String): PluralCategory? = entries.firstOrNull { it.yamlName == name }
    }
}
