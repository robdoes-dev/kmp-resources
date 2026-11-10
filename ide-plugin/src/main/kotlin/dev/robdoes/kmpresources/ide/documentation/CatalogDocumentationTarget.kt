package dev.robdoes.kmpresources.ide.documentation

import com.intellij.icons.AllIcons
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.model.Pointer
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.settings.KmpResourcesSettings

/**
 * Quick documentation for a `Res.<type>.<name>` reference backed by a catalog entry: all translations, modules and
 * the translator context, plus a link that opens the entry in the catalog table.
 *
 * Holds only the entry id and re-reads the entry from the current catalog, so the popup never shows stale data.
 */
@Suppress("UnstableApiUsage")
internal class CatalogDocumentationTarget(val project: Project, val entryId: String) : DocumentationTarget {

    private fun entry(): CatalogEntry? = CatalogLookup.loaded(project)?.catalog?.entries?.get(entryId)

    override fun computePresentation(): TargetPresentation =
        TargetPresentation.builder(entry()?.name ?: entryId).icon(AllIcons.Nodes.ResourceBundle).presentation()

    override fun createPointer(): Pointer<out DocumentationTarget> {
        val project = project
        val id = entryId
        return Pointer { if (project.isDisposed) null else CatalogDocumentationTarget(project, id) }
    }

    override fun computeDocumentation(): DocumentationResult? {
        val state = CatalogLookup.loaded(project) ?: return null
        val entry = state.catalog.entries[entryId] ?: return null
        val html = buildString {
            append(DocumentationMarkup.DEFINITION_START)
            append("<b>").append(escape(entry.name)).append("</b> (").append(entry.type.yamlName).append(")")
            append("<br>").append(message("doc.catalog.modules", escape(entry.modules.joinToString())))
            append(DocumentationMarkup.DEFINITION_END)

            entry.context?.let { append(DocumentationMarkup.CONTENT_START).append(escape(it)).append(DocumentationMarkup.CONTENT_END) }

            append(DocumentationMarkup.SECTIONS_START)
            // Setting off: only the default and the preview locale, for a compact popup.
            val locales = if (KmpResourcesSettings.getInstance().state.showTranslationsOnHover) state.catalog.locales
            else listOf(state.catalog.defaultLocale, CatalogLookup.previewLocale(state)).distinct()
            for (locale in locales) {
                val isDefault = locale == state.catalog.defaultLocale
                if (!entry.translatable && !isDefault) continue
                val label = if (isDefault) message("doc.catalog.default.locale", locale.value) else locale.value
                append(DocumentationMarkup.SECTION_HEADER_START).append(escape(label)).append(DocumentationMarkup.SECTION_SEPARATOR)
                append(entry.values[locale]?.let(::render) ?: "<i>${message("doc.catalog.missing")}</i>")
                append(DocumentationMarkup.SECTION_END)
            }
            append(DocumentationMarkup.SECTIONS_END)

            append(DocumentationMarkup.CONTENT_START)
            append("<a href='$OPEN_IN_CATALOG'>").append(message("doc.catalog.open")).append(" &rarr;</a>")
            append(DocumentationMarkup.CONTENT_END)
        }
        return DocumentationResult.documentation(html)
    }

    private fun render(value: ResourceValue): String = when (value) {
        is ResourceValue.Text -> escape(value.text)
        is ResourceValue.Plural -> value.forms.entries.joinToString("<br>") { "<i>${it.key.yamlName}:</i> ${escape(it.value)}" }
        is ResourceValue.StringArray -> value.items.joinToString("<br>") { escape(it) }
    }

    private fun escape(text: String) = StringUtil.escapeXmlEntities(text)

    companion object {
        /** Link in the popup that opens the entry in the catalog table. */
        const val OPEN_IN_CATALOG = "kmp_open_catalog"
    }
}
