package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.CatalogSettings
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.model.SplitThreshold
import dev.robdoes.kmpresources.core.model.ClashResolution
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.XmlNamespaces
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.schema.CoreSchema

/**
 * Reads the catalog from its base file and optional locale files.
 *
 * The parser is strict: unknown fields, duplicate keys, invalid locales or module paths and values that
 * do not match the entry type are reported as [CatalogProblem]s with file name and line. If any error is
 * found, [parse] returns [CatalogParseResult.Failure] so that callers never generate resources from a
 * partially understood catalog.
 *
 * The parser is stateless and thread-safe.
 *
 * Base file schema (`kmp-resources.yml`):
 * ```yaml
 * schemaVersion: 1
 * defaultLocale: en-US
 * locales: [en-US, de-DE]
 * strings:
 *   generic_button_save:         # shared id (= resource name), or ":module/name" for module-specific entries
 *     type: string              # string (default) | plural | array
 *     context: "Label of save buttons"
 *     modules: [":feature:timer:setup"]
 *     values:
 *       en-US: "Save"
 *       de-DE: "Speichern"
 * ```
 *
 * Locale file schema (`kmp-resources.de-DE.yml`), used in [CatalogLayout.SPLIT]:
 * ```yaml
 * strings:
 *   generic_button_save: "Speichern"
 * ```
 *
 * @property fileNames naming rules used to derive the locale of a locale file from its name.
 */
public class CatalogParser(private val fileNames: CatalogFileNames = CatalogFileNames()) {

    /**
     * Parses [base] and [localeFiles] into a [Catalog].
     *
     * @param base the base file.
     * @param localeFiles locale files; their locale is taken from the file name (see [CatalogFileNames.localeOf]).
     */
    public fun parse(base: CatalogSource, localeFiles: List<CatalogSource> = emptyList()): CatalogParseResult {
        val problems = mutableListOf<CatalogProblem>()
        val header = parseBase(base, problems)
        if (header == null) return CatalogParseResult.Failure(problems)

        val values = header.entries.mapValuesTo(linkedMapOf()) { (_, draft) -> draft.values.toMutableMap() }
        for (file in localeFiles.sortedBy { it.fileName }) {
            mergeLocaleFile(file, header, values, problems)
        }

        if (problems.any { it.severity == CatalogProblem.Severity.ERROR }) return CatalogParseResult.Failure(problems)

        val entries = header.entries.mapValues { (id, draft) ->
            CatalogEntry(
                id = id,
                type = draft.type,
                modules = draft.modules,
                values = orderValues(values.getValue(id), header.locales),
                name = draft.name ?: EntryIds.defaultName(id),
                context = draft.context,
                translatable = draft.translatable,
                sourceSet = draft.sourceSet,
                xmlComment = draft.xmlComment,
                duplicates = draft.duplicates,
                resolution = draft.resolution,
                formatted = draft.formatted,
                xmlAttributes = draft.xmlAttributes,
            )
        }.toSortedMap()

        return CatalogParseResult.Success(
            Catalog(
                defaultLocale = header.defaultLocale,
                locales = header.locales,
                entries = entries,
                schemaVersion = header.schemaVersion,
                settings = header.settings,
                xmlNamespaces = header.xmlNamespaces,
            ),
            problems,
        )
    }

    // ---------------------------------------------------------------------------------------------------------
    // Base file

    private class Header(
        val schemaVersion: Int,
        val defaultLocale: LocaleTag,
        val locales: List<LocaleTag>,
        val entries: Map<String, EntryDraft>,
        val settings: CatalogSettings,
        val xmlNamespaces: Map<String, String>,
    )

    private class EntryDraft(
        val type: ResourceType,
        val modules: List<ModulePath>,
        val values: Map<LocaleTag, ResourceValue>,
        val name: String?,
        val context: String?,
        val translatable: Boolean,
        val sourceSet: String?,
        val xmlComment: Boolean,
        val duplicates: List<String>,
        val resolution: ClashResolution?,
        val formatted: Boolean,
        val xmlAttributes: Map<String, String>,
    )

    private fun parseBase(source: CatalogSource, problems: MutableList<CatalogProblem>): Header? {
        val ctx = FileContext(source.fileName, problems)
        val problemsBefore = problems.size
        val root = compose(source, ctx) ?: run {
            // Only report "empty" if compose() did not already report a syntax error.
            if (problems.size == problemsBefore) ctx.error(null, "Catalog file is empty")
            return null
        }
        val rootMap = ctx.mapping(root, "catalog root") ?: return null
        val fields = ctx.fields(rootMap, ROOT_FIELDS, "catalog root")

        val schemaVersion = fields["schemaVersion"]?.let { ctx.scalar(it, "schemaVersion")?.toIntOrNull() }
            ?: run {
                ctx.error(fields["schemaVersion"] ?: rootMap, "'schemaVersion' must be an integer, e.g. 'schemaVersion: 1'")
                return null
            }
        if (schemaVersion > Catalog.CURRENT_SCHEMA_VERSION) {
            ctx.error(fields.getValue("schemaVersion"), "Unsupported schemaVersion $schemaVersion; this version of KMP Resources supports up to ${Catalog.CURRENT_SCHEMA_VERSION}. Please update the plugin.")
            return null
        }

        val defaultLocale = fields["defaultLocale"]?.let { ctx.locale(it) } ?: run {
            if (fields["defaultLocale"] == null) ctx.error(rootMap, "Missing required field 'defaultLocale'")
            return null
        }

        val declaredLocales = fields["locales"]?.let { node ->
            ctx.sequence(node, "locales")?.mapNotNull { ctx.locale(it) }
        } ?: emptyList()
        val locales = (listOf(defaultLocale) + declaredLocales).distinct()

        val xmlNamespaces = fields["xmlNamespaces"]?.takeUnless { it.isNull() }?.let { parseXmlNamespaces(it, ctx) }.orEmpty()

        val stringsNode = fields["strings"]
        val entries = linkedMapOf<String, EntryDraft>()
        if (stringsNode != null && !stringsNode.isNull()) {
            val stringsMap = ctx.mapping(stringsNode, "strings") ?: return null
            for ((keyNode, valueNode) in ctx.uniqueTuples(stringsMap, "strings")) {
                val key = ctx.scalar(keyNode, "resource id") ?: continue
                if (!EntryIds.isValid(key)) {
                    ctx.error(keyNode, "Invalid id '$key': use a resource name (letters, digits, '_' or '.', starting with a letter or '_') or ':module/name'", key)
                    continue
                }
                parseEntry(key, valueNode, locales.toSet(), xmlNamespaces, ctx)?.let { entries[key] = it }
            }
        }
        val settings = fields["settings"]?.takeUnless { it.isNull() }?.let { parseSettings(it, ctx) } ?: CatalogSettings()
        return Header(schemaVersion, defaultLocale, locales, entries, settings, xmlNamespaces)
    }

    /** Parses `xmlNamespaces:` (prefix → URI). `tools` may only be declared with its standard URI; `xml`/`xmlns` never. */
    private fun parseXmlNamespaces(node: Node, ctx: FileContext): Map<String, String> {
        val map = ctx.mapping(node, "xmlNamespaces") ?: return emptyMap()
        val result = sortedMapOf<String, String>()
        for ((prefixNode, uriNode) in ctx.uniqueTuples(map, "xmlNamespaces")) {
            val prefix = ctx.scalar(prefixNode, "namespace prefix") ?: continue
            val uri = ctx.scalar(uriNode, "namespace URI") ?: continue
            when {
                !XmlNamespaces.isValidNcName(prefix) ->
                    ctx.error(prefixNode, "Invalid namespace prefix '$prefix': use letters, digits, '_', '-' or '.', starting with a letter or '_'")
                prefix == XmlNamespaces.XML_PREFIX || prefix == "xmlns" ->
                    ctx.error(prefixNode, "The prefix '$prefix' is reserved by XML and cannot be declared")
                XmlNamespaces.PREDEFINED[prefix]?.let { it != uri } == true ->
                    ctx.error(uriNode, "The prefix '$prefix' is predefined as '${XmlNamespaces.PREDEFINED[prefix]}' and cannot be bound to another URI")
                uri.isBlank() -> ctx.error(uriNode, "The namespace URI of '$prefix' must not be empty")
                else -> result[prefix] = uri
            }
        }
        return result
    }

    /**
     * Parses `xmlAttributes:` of entry [key]: qualified attribute name → value. Names must be valid XML names, must not
     * be `name`, `translatable`, `formatted` or a namespace declaration, and their prefix must be predefined or declared
     * in [xmlNamespaces].
     */
    private fun parseXmlAttributes(node: Node, key: String, xmlNamespaces: Map<String, String>, ctx: FileContext): Map<String, String> {
        val map = ctx.mapping(node, "xmlAttributes of '$key'", key) ?: return emptyMap()
        val result = sortedMapOf<String, String>()
        for ((nameNode, valueNode) in ctx.uniqueTuples(map, "xmlAttributes of '$key'")) {
            val name = ctx.scalar(nameNode, "attribute name") ?: continue
            val value = ctx.scalar(valueNode, "attribute value") ?: continue
            val prefix = XmlNamespaces.prefixOf(name)
            when {
                !XmlNamespaces.isValidAttributeName(name) ->
                    ctx.error(nameNode, "Invalid attribute name '$name': use 'name' or 'prefix:name'", key)
                name in RESERVED_ATTRIBUTES ->
                    ctx.error(nameNode, "'$name' cannot be set in xmlAttributes; use the entry field instead", key)
                name == "xmlns" || prefix == "xmlns" ->
                    ctx.error(nameNode, "Namespace declarations belong in 'xmlNamespaces', not in xmlAttributes", key)
                prefix != null && prefix != XmlNamespaces.XML_PREFIX && prefix !in XmlNamespaces.PREDEFINED && prefix !in xmlNamespaces ->
                    ctx.error(nameNode, "The prefix '$prefix' of '$name' is not declared in 'xmlNamespaces'", key)
                else -> result[name] = value
            }
        }
        return result
    }

    private fun parseSettings(node: Node, ctx: FileContext): CatalogSettings {
        val map = ctx.mapping(node, "settings") ?: return CatalogSettings()
        val fields = ctx.fields(map, SETTINGS_FIELDS, "settings")
        val defaults = CatalogSettings()
        val layout = fields["layout"]?.let { layoutNode ->
            ctx.scalar(layoutNode, "layout")?.let { raw ->
                LayoutMode.fromYamlName(raw) ?: run {
                    ctx.error(layoutNode, "Unknown layout '$raw' (expected ${LayoutMode.entries.joinToString { it.yamlName }})")
                    null
                }
            }
        } ?: defaults.layout
        val threshold = fields["splitThreshold"]?.let { thresholdNode ->
            val thresholdMap = ctx.mapping(thresholdNode, "splitThreshold") ?: return@let null
            val values = ctx.fields(thresholdMap, setOf("maxEntries", "maxLocales"), "splitThreshold")
            fun int(name: String, default: Int): Int = values[name]?.let { n ->
                ctx.scalar(n, name)?.toIntOrNull()?.takeIf { it > 0 } ?: run { ctx.error(n, "'$name' must be a positive integer"); null }
            } ?: default
            SplitThreshold(int("maxEntries", defaults.splitThreshold.maxEntries), int("maxLocales", defaults.splitThreshold.maxLocales))
        } ?: defaults.splitThreshold
        val defaultFileName = fields["defaultFileName"]?.let { nameNode ->
            ctx.scalar(nameNode, "defaultFileName")?.takeIf { FILE_NAME.matches(it) } ?: run {
                ctx.error(nameNode, "'defaultFileName' must be a file name ending in .xml, e.g. strings.xml"); null
            }
        } ?: defaults.defaultFileName
        val composeOutput = fields["composeResourcesOutput"]?.let { outputNode ->
            ctx.scalar(outputNode, "composeResourcesOutput")?.let { raw ->
                ComposeResourcesOutput.fromYamlName(raw) ?: run {
                    ctx.error(outputNode, "Unknown composeResourcesOutput '$raw' (expected ${ComposeResourcesOutput.entries.joinToString { it.yamlName }})")
                    null
                }
            }
        } ?: defaults.composeResourcesOutput
        return CatalogSettings(layout, threshold, defaultFileName, composeOutput)
    }

    private fun parseEntry(
        key: String,
        node: Node,
        knownLocales: Set<LocaleTag>,
        xmlNamespaces: Map<String, String>,
        ctx: FileContext,
    ): EntryDraft? {
        val map = ctx.mapping(node, "entry '$key'", key) ?: return null
        val fields = ctx.fields(map, ENTRY_FIELDS, "entry '$key'", key)

        val type = when (val typeNode = fields["type"]) {
            null -> ResourceType.STRING
            else -> ctx.scalar(typeNode, "type")?.let { raw ->
                ResourceType.fromYamlName(raw) ?: run {
                    ctx.error(typeNode, "Unknown type '$raw' (expected one of ${ResourceType.entries.joinToString { it.yamlName }})", key)
                    null
                }
            } ?: return null
        }

        val modules = fields["modules"]?.let { modulesNode ->
            ctx.sequence(modulesNode, "modules", key)?.mapNotNull { moduleNode ->
                ctx.scalar(moduleNode, "module")?.let { raw ->
                    ModulePath.parseOrNull(raw) ?: run {
                        ctx.error(moduleNode, "Invalid module path '$raw' (expected e.g. ':feature:timer')", key)
                        null
                    }
                }
            }
        }.orEmpty()
        modules.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach {
            ctx.warning(fields.getValue("modules"), "Module '$it' is listed more than once", key)
        }

        val values = linkedMapOf<LocaleTag, ResourceValue>()
        fields["values"]?.takeUnless { it.isNull() }?.let { valuesNode ->
            val valuesMap = ctx.mapping(valuesNode, "values of '$key'", key) ?: return@let
            for ((localeNode, valueNode) in ctx.uniqueTuples(valuesMap, "values of '$key'")) {
                val locale = ctx.locale(localeNode) ?: continue
                if (locale !in knownLocales) {
                    ctx.error(localeNode, "Locale '$locale' is not declared in 'locales'", key)
                    continue
                }
                if (valueNode.isNull()) continue // explicitly empty = not translated yet
                ctx.value(valueNode, type, key)?.let { values[locale] = it }
            }
        }

        val name = fields["name"]?.takeUnless { it.isNull() }?.let { nameNode ->
            ctx.scalar(nameNode, "name")?.also {
                if (!EntryIds.isValidName(it)) ctx.error(nameNode, "Invalid resource name '$it': use letters, digits, '_' or '.', starting with a letter or '_'", key)
            }
        }
        val duplicates = fields["duplicates"]?.takeUnless { it.isNull() }?.let { node ->
            ctx.sequence(node, "duplicates", key)?.mapNotNull { ctx.scalar(it, "duplicate id") }
        }.orEmpty()
        val resolution = fields["resolution"]?.takeUnless { it.isNull() }?.let { node ->
            ctx.scalar(node, "resolution")?.let { raw ->
                ClashResolution.fromYamlName(raw) ?: run {
                    ctx.error(node, "Unknown resolution '$raw' (expected ${ClashResolution.entries.joinToString { it.yamlName }})", key)
                    null
                }
            }
        }

        return EntryDraft(
            type = type,
            modules = modules.distinct().sorted(),
            values = values,
            name = name,
            duplicates = duplicates.distinct().sorted(),
            resolution = resolution,
            context = fields["context"]?.takeUnless { it.isNull() }?.let { ctx.scalar(it, "context") },
            translatable = fields["translatable"]?.let { ctx.boolean(it, "translatable", key) } ?: true,
            sourceSet = fields["sourceSet"]?.takeUnless { it.isNull() }?.let { ctx.scalar(it, "sourceSet") },
            xmlComment = fields["xmlComment"]?.let { ctx.boolean(it, "xmlComment", key) } ?: false,
            formatted = fields["formatted"]?.let { ctx.boolean(it, "formatted", key) } ?: true,
            xmlAttributes = fields["xmlAttributes"]?.takeUnless { it.isNull() }
                ?.let { parseXmlAttributes(it, key, xmlNamespaces, ctx) }.orEmpty(),
        )
    }

    // ---------------------------------------------------------------------------------------------------------
    // Locale files

    private fun mergeLocaleFile(
        source: CatalogSource,
        header: Header,
        values: MutableMap<String, MutableMap<LocaleTag, ResourceValue>>,
        problems: MutableList<CatalogProblem>,
    ) {
        val ctx = FileContext(source.fileName, problems)
        val locale = fileNames.localeOf(source.fileName) ?: run {
            ctx.error(null, "File name does not match '${fileNames.baseName}.<BCP 47 tag>.${CatalogFileNames.EXTENSION}'")
            return
        }
        if (locale == header.defaultLocale) {
            ctx.error(null, "The default locale '$locale' must be kept in ${fileNames.baseFileName}, not in a separate file")
            return
        }
        if (locale !in header.locales) {
            ctx.error(null, "Locale '$locale' is not declared in 'locales' of ${fileNames.baseFileName}")
            return
        }
        val root = compose(source, ctx) ?: return // an empty locale file simply has no translations
        val rootMap = ctx.mapping(root, "locale file root") ?: return
        val fields = ctx.fields(rootMap, LOCALE_FILE_FIELDS, "locale file root")
        val stringsNode = fields["strings"]?.takeUnless { it.isNull() } ?: return
        val stringsMap = ctx.mapping(stringsNode, "strings") ?: return

        for ((keyNode, valueNode) in ctx.uniqueTuples(stringsMap, "strings")) {
            val key = ctx.scalar(keyNode, "resource key") ?: continue
            val entry = header.entries[key]
            if (entry == null) {
                ctx.error(keyNode, "Key '$key' does not exist in ${fileNames.baseFileName}", key)
                continue
            }
            if (valueNode.isNull()) continue
            val target = values.getValue(key)
            if (locale in target) {
                ctx.error(keyNode, "Key '$key' has a '$locale' value both here and in ${fileNames.baseFileName}", key)
                continue
            }
            ctx.value(valueNode, entry.type, key)?.let { target[locale] = it }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers

    private fun compose(source: CatalogSource, ctx: FileContext): Node? = try {
        Compose(
            LoadSettings.builder()
                .setLabel(source.fileName)
                .setAllowRecursiveKeys(false)
                .setMaxAliasesForCollections(0)
                // YAML 1.2 core schema: a plain `~`, `null`, `Null` or `NULL` is null; quoted, it stays text.
                .setSchema(CoreSchema())
                .build(),
        ).composeString(source.text).orElse(null)
    } catch (e: MarkedYamlEngineException) {
        ctx.errorAtLine(e.problemMark.map { it.line + 1 }.orElse(null), "Invalid YAML: ${e.problem ?: e.message}")
        null
    } catch (e: YamlEngineException) {
        ctx.errorAtLine(null, "Invalid YAML: ${e.message}")
        null
    }

    private fun orderValues(values: Map<LocaleTag, ResourceValue>, locales: List<LocaleTag>): Map<LocaleTag, ResourceValue> {
        val ordered = linkedMapOf<LocaleTag, ResourceValue>()
        locales.forEach { locale -> values[locale]?.let { ordered[locale] = it } }
        return ordered
    }

    /** Collects problems for one file and offers typed accessors on YAML nodes. */
    private class FileContext(val fileName: String, val problems: MutableList<CatalogProblem>) {

        fun error(node: Node?, message: String, key: String? = null) =
            add(node, message, CatalogProblem.Severity.ERROR, key)

        fun warning(node: Node?, message: String, key: String? = null) =
            add(node, message, CatalogProblem.Severity.WARNING, key)

        fun errorAtLine(line: Int?, message: String) {
            problems += CatalogProblem(fileName, line, message)
        }

        private fun add(node: Node?, message: String, severity: CatalogProblem.Severity, key: String?) {
            problems += CatalogProblem(fileName, node?.line(), message, severity, key)
        }

        fun mapping(node: Node, what: String, key: String? = null): MappingNode? =
            node as? MappingNode ?: run { error(node, "Expected a mapping for $what", key); null }

        fun sequence(node: Node, what: String, key: String? = null): List<Node>? =
            (node as? SequenceNode)?.value ?: run { error(node, "Expected a list for '$what'", key); null }

        fun scalar(node: Node, what: String): String? =
            (node as? ScalarNode)?.value ?: run { error(node, "Expected a single value for '$what'"); null }

        fun boolean(node: Node, what: String, key: String?): Boolean? =
            when (scalar(node, what)) {
                "true" -> true
                "false" -> false
                null -> null
                else -> { error(node, "'$what' must be 'true' or 'false'", key); null }
            }

        fun locale(node: Node): LocaleTag? {
            val raw = scalar(node, "locale") ?: return null
            return LocaleTag.parseOrNull(raw) ?: run {
                error(node, "Invalid locale '$raw': use a BCP 47 tag such as 'en', 'de-DE' or 'zh-Hant-TW'")
                null
            }
        }

        /** Returns the tuples of [map], reporting duplicate keys (YAML allows them syntactically). */
        fun uniqueTuples(map: MappingNode, what: String): List<Pair<Node, Node>> {
            val seen = mutableSetOf<String>()
            return map.value.mapNotNull { tuple ->
                val keyText = (tuple.keyNode as? ScalarNode)?.value
                if (keyText != null && !seen.add(keyText)) {
                    error(tuple.keyNode, "Duplicate key '$keyText' in $what", keyText)
                    null
                } else {
                    tuple.keyNode to tuple.valueNode
                }
            }
        }

        /** Returns the fields of [map] by name, reporting unknown fields and duplicates. */
        fun fields(map: MappingNode, allowed: Set<String>, what: String, key: String? = null): Map<String, Node> {
            val result = linkedMapOf<String, Node>()
            for ((nameNode, valueNode) in uniqueTuples(map, what)) {
                val name = scalar(nameNode, "field name") ?: continue
                if (name !in allowed) {
                    error(nameNode, "Unknown field '$name' in $what (allowed: ${allowed.joinToString()})", key)
                    continue
                }
                result[name] = valueNode
            }
            return result
        }

        fun value(node: Node, type: ResourceType, key: String): ResourceValue? = when (type) {
            ResourceType.STRING -> (node as? ScalarNode)?.value?.let(ResourceValue::Text)
                ?: run { error(node, "'$key' is a string; expected a single text value", key); null }

            ResourceType.ARRAY -> (node as? SequenceNode)?.value?.let { items ->
                val texts = items.mapNotNull { item ->
                    (item as? ScalarNode)?.value ?: run { error(item, "Array items of '$key' must be texts", key); null }
                }
                if (texts.size == items.size) ResourceValue.StringArray(texts) else null
            } ?: run { error(node, "'$key' is an array; expected a list of texts", key); null }

            ResourceType.PLURAL -> (node as? MappingNode)?.let { map ->
                val forms = linkedMapOf<PluralCategory, String>()
                for ((categoryNode, textNode) in uniqueTuples(map, "plural '$key'")) {
                    val raw = scalar(categoryNode, "plural category") ?: continue
                    val category = PluralCategory.fromYamlName(raw) ?: run {
                        error(categoryNode, "Unknown plural category '$raw' (expected ${PluralCategory.entries.joinToString { it.yamlName }})", key)
                        null
                    } ?: continue
                    val text = (textNode as? ScalarNode)?.value ?: run {
                        error(textNode, "Plural form '$raw' of '$key' must be a text", key); null
                    } ?: continue
                    forms[category] = text
                }
                ResourceValue.Plural(PluralCategory.entries.filter { it in forms }.associateWith { forms.getValue(it) })
            } ?: run { error(node, "'$key' is a plural; expected a mapping like 'one: …' / 'other: …'", key); null }
        }
    }

    private companion object {
        val ROOT_FIELDS = setOf("schemaVersion", "defaultLocale", "locales", "settings", "xmlNamespaces", "strings")
        val SETTINGS_FIELDS = setOf("layout", "splitThreshold", "defaultFileName", "composeResourcesOutput")
        val FILE_NAME = Regex("""^[A-Za-z0-9_.\-]+\.xml$""")
        val ENTRY_FIELDS = setOf(
            "type", "name", "context", "modules", "translatable", "formatted", "sourceSet", "xmlComment", "xmlAttributes",
            "duplicates", "resolution", "values",
        )
        val LOCALE_FILE_FIELDS = setOf("strings")

        /** Attributes modelled by their own entry fields, so they cannot appear in `xmlAttributes`. */
        val RESERVED_ATTRIBUTES = setOf("name", "translatable", "formatted")

        fun Node.line(): Int? = startMark.map { it.line + 1 }.orElse(null)

        fun Node.isNull(): Boolean = this is ScalarNode && tag == Tag.NULL
    }
}
