package dev.robdoes.kmpresources.core.model

/**
 * One resource of the catalog together with its metadata and all translations.
 *
 * @property id unique identifier inside the catalog. Either a plain resource name for resources shared by several
 *   modules (`generic_button_save`) or a module-qualified id (`:feature:auth/save`) for module-specific ones.
 * @property type the resource kind; every value in [values] has this type.
 * @property modules the Gradle modules this resource is generated into, sorted and without duplicates.
 * @property values translations keyed by locale. The catalog's default locale should always be present.
 * @property name the resource name written to `name="…"` in XML and used by `Res.string.<name>`;
 *   derived from [id] by default (see [EntryIds.defaultName]).
 * @property context free-text description for translators and reviewers; not part of the generated output
 *   unless [xmlComment] is set.
 * @property translatable `false` marks values that must not be translated (e.g. brand names);
 *   rendered as `translatable="false"` and only generated for the default locale.
 * @property sourceSet optional source set override (e.g. `androidMain`); `null` uses the module's default.
 * @property xmlComment whether [context] is also written as an XML comment above the generated element.
 * @property duplicates ids of other entries with the same type and default value, maintained by the tooling as a
 *   merge hint for the IDE. Informational only; it does not affect generation.
 * @property resolution how a name clash with other entries was resolved, or `null` if not (yet) resolved.
 * @property formatted `false` tells AAPT2 not to treat the text as a format string; rendered as
 *   `formatted="false"` in every locale. Needed for texts with several non-positional placeholders (`%s of %s`),
 *   which AAPT2 rejects otherwise.
 * @property xmlAttributes further attributes written on the generated element in every locale, by qualified name
 *   (e.g. `tools:ignore` → `MissingTranslation`, `product` → `tablet`). Prefixes other than `tools` and `xml`
 *   must be declared in [Catalog.xmlNamespaces]. `name`, `translatable` and `formatted` are not allowed here.
 */
public data class CatalogEntry(
    val id: String,
    val type: ResourceType,
    val modules: List<ModulePath>,
    val values: Map<LocaleTag, ResourceValue>,
    val name: String = EntryIds.defaultName(id),
    val context: String? = null,
    val translatable: Boolean = true,
    val sourceSet: String? = null,
    val xmlComment: Boolean = false,
    val duplicates: List<String> = emptyList(),
    val resolution: ClashResolution? = null,
    val formatted: Boolean = true,
    val xmlAttributes: Map<String, String> = emptyMap(),
)

/**
 * Resolution of a name clash: entries with the same [CatalogEntry.name] but different values in different modules.
 *
 * @property yamlName the value used for the `resolution:` field.
 */
public enum class ClashResolution(public val yamlName: String) {
    /** The entries intentionally stay separate (same name, different texts per module). */
    SEPARATE("separate"),
    ;

    public companion object {
        /** Resolves a `resolution:` value, or `null` if unknown. */
        public fun fromYamlName(name: String): ClashResolution? = entries.firstOrNull { it.yamlName == name }
    }
}

/**
 * Rules for entry ids and resource names.
 *
 * - Resource names: letters, digits, `_` and `.`, starting with a letter or `_` (Android / Compose compatible).
 * - Ids: a resource name (`save`) or `<module path>/<resource name>` (`:feature:auth/save`).
 */
public object EntryIds {

    private val NAME = Regex("""^[A-Za-z_][A-Za-z0-9_.]*$""")

    /** Whether [name] is a valid resource name. */
    public fun isValidName(name: String): Boolean = NAME.matches(name)

    /** Whether [id] is a valid plain or module-qualified id. */
    public fun isValid(id: String): Boolean {
        val slash = id.lastIndexOf('/')
        if (slash < 0) return isValidName(id)
        return ModulePath.parseOrNull(id.substring(0, slash))?.value == id.substring(0, slash) && isValidName(id.substring(slash + 1))
    }

    /** Builds the module-qualified id `:module/name`. */
    public fun qualified(module: ModulePath, name: String): String = "${module.value}/$name"

    /** The resource name implied by [id]: the part after the last `/`, or the id itself. */
    public fun defaultName(id: String): String = id.substringAfterLast('/')

    /** The module of a module-qualified [id], or `null` for plain ids. */
    public fun moduleOf(id: String): ModulePath? =
        if ('/' in id) ModulePath.parseOrNull(id.substringBeforeLast('/')) else null
}

/**
 * The complete, in-memory representation of the YAML catalog (base file plus all locale files).
 *
 * Instances are immutable; use [copy] or the builders in the use cases to derive changed catalogs.
 *
 * @property schemaVersion version of the YAML schema the catalog was read from / will be written as.
 * @property defaultLocale the locale rendered into the unqualified `values/` directory.
 * @property locales all locales of the project, including [defaultLocale], in declaration order.
 * @property entries all resources keyed by [CatalogEntry.id], sorted by id.
 * @property settings team-wide settings from the `settings:` block.
 * @property xmlNamespaces namespace URIs by prefix for the prefixed [CatalogEntry.xmlAttributes] (e.g.
 *   `my` → `urn:example:custom`). The `tools` prefix is predefined and needs no entry.
 */
public data class Catalog(
    val defaultLocale: LocaleTag,
    val locales: List<LocaleTag>,
    val entries: Map<String, CatalogEntry>,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val settings: CatalogSettings = CatalogSettings(),
    val xmlNamespaces: Map<String, String> = emptyMap(),
) {

    /** All modules referenced by at least one entry, sorted. */
    val modules: List<ModulePath> by lazy { entries.values.flatMap { it.modules }.distinct().sorted() }

    public companion object {
        /** The schema version this library reads and writes. */
        public const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
