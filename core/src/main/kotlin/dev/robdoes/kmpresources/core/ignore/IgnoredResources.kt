package dev.robdoes.kmpresources.core.ignore

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.ResourceXmlException
import dev.robdoes.kmpresources.core.xml.XmlResourceElement
import dev.robdoes.kmpresources.core.yaml.CatalogProblem

/**
 * A string resource from a file excluded by `.kmpresourcesignore`. It is not part of the catalog and is never
 * touched, but it is still compiled into the module, so it must not collide with generated resources.
 *
 * @property module the module the file belongs to.
 * @property platform resource platform of the file's directory.
 * @property folder the `values*` folder, e.g. `values-de`.
 * @property relativePath path of the file relative to the project root.
 * @property rule the `.kmpresourcesignore` pattern that excluded the file.
 * @property element the resource itself.
 */
public data class IgnoredResource(
    val module: ModulePath,
    val platform: ResourcePlatform,
    val folder: String,
    val relativePath: String,
    val rule: String,
    val element: XmlResourceElement,
) {
    /** The locale of [folder]; `null` for the unqualified `values` folder (= the catalog's default locale). */
    val locale: LocaleTag? get() = ResourcePlatform.localeOfFolder(folder)
}

/** Reading ignored files and checking them against the catalog. Stateless and thread-safe. */
public object IgnoredResources {

    /** Stable problem code for a generated resource that also exists in an ignored file. */
    public const val CODE_DUPLICATE: String = "duplicate-with-ignored-file"

    /** Parses one ignored file; unreadable files yield no resources. */
    public fun read(
        module: ModulePath,
        platform: ResourcePlatform,
        folder: String,
        relativePath: String,
        rule: String,
        text: String,
    ): List<IgnoredResource> = try {
        ResourceXml.read(text, platform).elements.map { IgnoredResource(module, platform, folder, relativePath, rule, it) }
    } catch (_: ResourceXmlException) {
        emptyList()
    }

    /**
     * Catalog entries that would be generated into the same module and locale as an ignored resource of the same type
     * and name. Both would be compiled, which fails with "duplicate resource" on Android and Compose Multiplatform.
     */
    public fun conflicts(catalog: Catalog, ignored: List<IgnoredResource>, catalogFileName: String): List<CatalogProblem> =
        ignored.flatMap { resource ->
            val locale = resource.locale ?: catalog.defaultLocale
            val accessor = resource.element.name.replace('.', '_')
            catalog.entries.values
                .filter { entry ->
                    resource.module in entry.modules &&
                        entry.type == resource.element.type &&
                        entry.name.replace('.', '_') == accessor &&
                        locale in entry.values
                }
                .map { entry ->
                    CatalogProblem(
                        catalogFileName, null,
                        "'${entry.name}' is also defined in ${resource.relativePath} (excluded by '${resource.rule}' in " +
                            "${IgnoreRules.FILE_NAME}); the module would contain the resource twice. Rename one of them or " +
                            "remove the entry from the catalog.",
                        CatalogProblem.Severity.ERROR, entry.id, CODE_DUPLICATE, listOf(resource.module),
                    )
                }
        }.distinct()
}
