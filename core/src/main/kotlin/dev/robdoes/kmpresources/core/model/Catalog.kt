package dev.robdoes.kmpresources.core.model

/**
 * One resource key of the catalog together with its metadata and all translations.
 *
 * @property key the resource name as written to `name="…"` in XML (e.g. `generic_button_save`).
 * @property type the resource kind; every value in [values] has this type.
 * @property modules the Gradle modules this resource is generated into, sorted and without duplicates.
 * @property values translations keyed by locale. The catalog's default locale should always be present.
 * @property context free-text description for translators and reviewers; not part of the generated output
 *   unless [xmlComment] is set.
 * @property translatable `false` marks values that must not be translated (e.g. brand names);
 *   rendered as `translatable="false"` and only generated for the default locale.
 * @property sourceSet optional source set override (e.g. `androidMain`); `null` uses the module's default.
 * @property xmlComment whether [context] is also written as an XML comment above the generated element.
 */
public data class CatalogEntry(
    val key: String,
    val type: ResourceType,
    val modules: List<ModulePath>,
    val values: Map<LocaleTag, ResourceValue>,
    val context: String? = null,
    val translatable: Boolean = true,
    val sourceSet: String? = null,
    val xmlComment: Boolean = false,
)

/**
 * The complete, in-memory representation of the YAML catalog (base file plus all locale files).
 *
 * Instances are immutable; use [copy] or the builders in the use cases to derive changed catalogs.
 *
 * @property schemaVersion version of the YAML schema the catalog was read from / will be written as.
 * @property defaultLocale the locale rendered into the unqualified `values/` directory.
 * @property locales all locales of the project, including [defaultLocale], in declaration order.
 * @property entries all resources keyed by [CatalogEntry.key], sorted by key.
 */
public data class Catalog(
    val defaultLocale: LocaleTag,
    val locales: List<LocaleTag>,
    val entries: Map<String, CatalogEntry>,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {

    /** All modules referenced by at least one entry, sorted. */
    val modules: List<ModulePath> by lazy { entries.values.flatMap { it.modules }.distinct().sorted() }

    public companion object {
        /** The schema version this library reads and writes. */
        public const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
