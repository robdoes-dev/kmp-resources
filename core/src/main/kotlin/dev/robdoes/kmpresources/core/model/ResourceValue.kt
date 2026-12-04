package dev.robdoes.kmpresources.core.model

/**
 * The translated value of a catalog entry for one locale. Its shape always matches the entry's [ResourceType].
 */
public sealed interface ResourceValue {

    /** The [ResourceType] this value belongs to. */
    public val type: ResourceType

    /** A single text, used by [ResourceType.STRING]. */
    public data class Text(val text: String) : ResourceValue {
        override val type: ResourceType get() = ResourceType.STRING
    }

    /**
     * Plural forms keyed by CLDR category, used by [ResourceType.PLURAL].
     * [PluralCategory.OTHER] is mandatory in valid catalogs (checked by the validator, not here).
     */
    public data class Plural(val forms: Map<PluralCategory, String>) : ResourceValue {
        override val type: ResourceType get() = ResourceType.PLURAL
    }

    /** An ordered list of items, used by [ResourceType.ARRAY]. */
    public data class StringArray(val items: List<String>) : ResourceValue {
        override val type: ResourceType get() = ResourceType.ARRAY
    }
}
