package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.SemanticHash
import dev.robdoes.kmpresources.core.xml.XmlNamespaces
import dev.robdoes.kmpresources.core.xml.XmlResourceElement

/**
 * The generated content for one `values*` directory of one module.
 *
 * @property relativeDir directory relative to the module root, e.g. `src/commonMain/composeResources/values-de`.
 * @property locale the locale of this directory.
 * @property elements the string resources to write, sorted by type and name.
 * @property comments XML comments per element name (from `context` when `xmlComment: true`).
 * @property namespaces namespace declarations for the prefixed attributes of [elements] (prefix → URI), sorted.
 * @property hash the [SemanticHash] of [elements]; also stored in the file marker.
 */
public data class PlannedResourceFile(
    val relativeDir: String,
    val locale: LocaleTag,
    val elements: List<XmlResourceElement>,
    val comments: Map<String, String>,
    val namespaces: Map<String, String> = emptyMap(),
) {
    val hash: String by lazy { SemanticHash.of(elements, namespaces) }

    /** Renders the file content for [platform]. */
    public fun render(platform: ResourcePlatform, sourceFile: String): String =
        ResourceXml.render(elements, platform, sourceFile, comments, namespaces)
}

/**
 * Everything that has to be generated for one module.
 *
 * @property module the Gradle module.
 * @property platform the module's resource system.
 * @property files planned files, one per `values*` directory that has content.
 * @property unsupportedLocales locales that get no folder on [platform]: a language subtag Compose cannot express or,
 *   when the module's Compose Multiplatform is older than 1.12.0, a locale that needs a BCP 47 `values-b+…` folder;
 *   nothing is generated for them.
 */
public data class ModuleGenerationPlan(
    val module: ModulePath,
    val platform: ResourcePlatform,
    val files: List<PlannedResourceFile>,
    val unsupportedLocales: List<LocaleTag>,
) {
    /** Fingerprint over all planned files; changes whenever anything this module generates changes. */
    val fingerprint: String by lazy {
        SemanticHash.of(
            files.flatMap { file -> file.elements.map { it.copy(name = "${file.relativeDir}/${it.name}") } },
            files.fold(emptyMap()) { namespaces, file -> namespaces + file.namespaces },
        )
    }
}

/**
 * Projects the catalog onto modules: decides which entries and translations end up in which directory.
 *
 * Rules:
 * - an entry is generated into every module listed in [CatalogEntry.modules],
 * - the default locale goes to `values/`, other locales to their qualifier folder,
 * - untranslated values are skipped, so the app falls back to the default locale at runtime,
 * - entries with `translatable: false` are only generated for the default locale,
 * - entries without a default-locale value are skipped entirely (reported by the validator),
 * - the XML element uses [CatalogEntry.name]; two entries with the same name in one module are a validator error
 *   and must be resolved before generating.
 *
 * Stateless and thread-safe.
 */
public object ResourceGenerator {

    /**
     * Creates the [ModuleGenerationPlan] of [module] for [platform].
     *
     * @param moduleSourceSet the source set this module keeps its resources in (e.g. `androidMain` for a Kotlin
     *   Multiplatform library with Android resources). Entries without a [CatalogEntry.sourceSet] override go there.
     * @param composeSupportsScripts whether the module's Compose Multiplatform version reads BCP 47 folders
     *   (`values-b+zh+Hant`, `values-b+es+419`), see [ComposeVersions.supportsBcpFolders]. When `false`, such locales
     *   are reported in [ModuleGenerationPlan.unsupportedLocales] instead of generated, because older Compose versions
     *   stop the build with "contains unknown qualifier". Ignored for Android.
     */
    public fun plan(
        catalog: Catalog,
        module: ModulePath,
        platform: ResourcePlatform,
        moduleSourceSet: String = platform.defaultSourceSet,
        composeSupportsScripts: Boolean = true,
    ): ModuleGenerationPlan {
        val entries = catalog.entries.values
            .filter { module in it.modules && catalog.defaultLocale in it.values }
        val unsupported = mutableListOf<LocaleTag>()
        val files = mutableListOf<PlannedResourceFile>()

        for (locale in catalog.locales) {
            val isDefault = locale == catalog.defaultLocale
            val folder = platform.valuesFolder(locale, isDefault)
            val needsNewerCompose = platform == ResourcePlatform.COMPOSE && !composeSupportsScripts &&
                folder != null && folder.startsWith(ResourcePlatform.BCP_FOLDER_PREFIX)
            if (folder == null || needsNewerCompose) {
                unsupported += locale
                continue
            }
            // Entries may override the source set; group so each source set gets its own directory.
            entries.filter { isDefault || it.translatable }
                .filter { locale in it.values }
                .groupBy { it.sourceSet ?: moduleSourceSet }
                .toSortedMap()
                .forEach { (sourceSet, group) ->
                    val sorted = group.sortedWith(compareBy({ it.type.ordinal }, { it.name }))
                    val elements = sorted.map { it.toElement(locale, isDefault) }
                    files += PlannedResourceFile(
                        relativeDir = platform.valuesDir(sourceSet, folder),
                        locale = locale,
                        elements = elements,
                        comments = sorted.filter { it.xmlComment && !it.context.isNullOrBlank() }.associate { it.name to it.context!! },
                        namespaces = XmlNamespaces.declarationsFor(elements, catalog.xmlNamespaces),
                    )
                }
        }
        return ModuleGenerationPlan(module, platform, files.sortedBy { it.relativeDir }, unsupported)
    }

    private fun CatalogEntry.toElement(locale: LocaleTag, isDefault: Boolean) = XmlResourceElement(
        type = type,
        name = name,
        value = values.getValue(locale),
        // translatable="false" only makes sense on the default value; other locales never contain such entries.
        translatable = translatable || !isDefault,
        formatted = formatted,
        attributes = xmlAttributes,
    )
}
