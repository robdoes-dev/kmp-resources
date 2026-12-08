package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins documented promises of the XML import and of non-breaking spaces:
 *
 * - docs/gradle/import.md, "Applying": XML comments of the original files are not carried over into the catalog
 *   (only `context:` with `xmlComment: true` ends up as a comment in the XML);
 * - docs/catalog/format.md, "Text rules": AAPT2 only collapses ASCII whitespace; a non-breaking space (U+00A0) is
 *   kept as it is, also at the start or end; and CHANGELOG [Unreleased], "Fixed": non-breaking spaces at the start or
 *   end of an Android string, or next to each other, no longer turn into normal spaces or vanish on import;
 * - docs/gradle/import.md, "Blocking findings" and "Attributes that differ per locale": an attribute on an `<item>`
 *   (other than `quantity` on plural items) blocks; attributes that differ per locale block with the documented
 *   message, except `tools:*` attributes, which are reported as a warning while the default locale's ones are kept.
 */
class ImportDocPromisesTest {

    private val en = LocaleTag.parse("en-US")
    private val app = ModulePath.parse(":app")

    private fun android(xml: String) = ImportSource(app, ResourcePlatform.ANDROID, "main", "values", "strings.xml", xml)

    private fun compose(xml: String) = ImportSource(app, ResourcePlatform.COMPOSE, "commonMain", "values", "strings.xml", xml)

    // import.md:126-128 "XML comments of the original files are not carried over (use context: with xmlComment: true
    // if a comment should end up in the XML)".
    @Test
    fun `xml comments of the imported files are not carried over into the catalog`() {
        val xml = """
            <resources>
                <!-- Header comment of the file -->
                <!-- Label of every save button -->
                <string name="save">Save</string>
                <string name="cancel">Cancel<!-- inline comment --></string>
            </resources>
        """.trimIndent()

        for (source in listOf(android(xml), compose(xml))) {
            val result = XmlImporter.import(listOf(source), en)

            assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
            val entries = result.catalog.entries.values
            assertEquals(setOf("save", "cancel"), entries.map { it.name }.toSet(), "${source.platform}")
            entries.forEach { entry ->
                assertNull(entry.context, "${source.platform} ${entry.id}: comment became context")
                assertFalse(entry.xmlComment, "${source.platform} ${entry.id}")
            }
            assertEquals(ResourceValue.Text("Cancel"), entries.single { it.name == "cancel" }.values[en], "${source.platform}")

            // The taken-over file is the generated form of the catalog, so the comments are gone from the XML too.
            val generated = ResourceGenerator.plan(result.catalog, app, source.platform).files.single()
                .render(source.platform, "kmp-resources.yml")
            assertFalse("Header comment" in generated || "save button" in generated || "inline comment" in generated, generated)
        }
    }

    // format.md:253 "a non-breaking space (U+00A0) is kept as it is, also at the start or end".
    // CHANGELOG [Unreleased] Fixed: "Non-breaking spaces (U+00A0) at the start or end of an Android string, or next to
    // each other, turned into normal spaces or vanished on import."
    @Test
    fun `non-breaking spaces at the start, at the end and next to each other survive the android import`() {
        val nbsp = ' '
        val texts = mapOf(
            "edges" to "${nbsp}x$nbsp",
            "double" to "a$nbsp${nbsp}b",
            "only" to "$nbsp",
        )
        val xml = texts.entries.joinToString("", "<resources>", "</resources>") { (name, text) -> """<string name="$name">$text</string>""" }

        val catalog = XmlImporter.import(listOf(android(xml)), en).catalog

        assertEquals(
            texts.mapValues { ResourceValue.Text(it.value) },
            catalog.entries.values.associate { it.name to it.values.getValue(en) },
        )
    }

    private fun androidIn(folder: String, body: String) = ImportSource(
        app, ResourcePlatform.ANDROID, "main", folder, "strings.xml",
        """<resources xmlns:tools="http://schemas.android.com/tools">$body</resources>""",
    )

    // import.md "Blocking findings": "… 'tasks_left' has the attribute 'tools:ignore' on an <item>, which the catalog
    // cannot represent yet" / "Remove the attribute from the item; an attribute on the <plurals> or <string-array>
    // element itself is kept."
    @Test
    fun `an attribute on a plural item blocks, the same attribute on the plurals element is kept`() {
        val onItem = XmlImporter.import(
            listOf(androidIn("values", """<plurals name="tasks_left"><item quantity="one" tools:ignore="ImpliedQuantity">One task</item><item quantity="other">%d tasks</item></plurals>""")),
            en,
        ).report
        assertEquals(
            listOf(":app/src/main/res/values/strings.xml: 'tasks_left' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet"),
            onItem.blocking,
        )

        val onElement = XmlImporter.import(
            listOf(androidIn("values", """<plurals name="tasks_left" tools:ignore="ImpliedQuantity"><item quantity="one">One task</item><item quantity="other">%d tasks</item></plurals>""")),
            en,
        )
        assertTrue(onElement.report.isSafeToApply, onElement.report.blocking.joinToString("\n"))
        assertEquals(mapOf("tools:ignore" to "ImpliedQuantity"), onElement.catalog.entries.values.single().xmlAttributes)
    }

    // import.md "Blocking findings": "… 'tasks_left' has an <item> with an invalid quantity ('ones'); use one of zero,
    // one, two, few, many, other" / "Write quantity as exactly one of these categories (lower case, no spaces) …".
    @Test
    fun `an invalid plural quantity blocks, the corrected quantity imports`() {
        val typo = XmlImporter.import(
            listOf(androidIn("values", """<plurals name="tasks_left"><item quantity="ones">One task</item><item quantity="other">%d tasks</item></plurals>""")),
            en,
        ).report
        assertEquals(
            listOf(":app/src/main/res/values/strings.xml: 'tasks_left' has an <item> with an invalid quantity ('ones'); use one of zero, one, two, few, many, other"),
            typo.blocking,
        )

        val fixed = XmlImporter.import(
            listOf(androidIn("values", """<plurals name="tasks_left"><item quantity="one">One task</item><item quantity="other">%d tasks</item></plurals>""")),
            en,
        )
        assertTrue(fixed.report.isSafeToApply, fixed.report.blocking.joinToString("\n"))
    }

    // import.md "Blocking findings": "… 'tasks_left' has more than one <item> with the quantity 'one'; keep one" and
    // "… 'sizes' contains <string> next to its items; only <item> (and <skip>, <eat-comment>) can be imported".
    @Test
    fun `a duplicate quantity and an unknown child element block, the cleaned-up file imports`() {
        val broken = XmlImporter.import(
            listOf(
                androidIn(
                    "values",
                    """<plurals name="tasks_left"><item quantity="one">One task</item><item quantity="one">Only one task</item><item quantity="other">%d tasks</item></plurals>""" +
                        """<string-array name="sizes"><item>Small</item><string>Medium</string></string-array>""",
                ),
            ),
            en,
        ).report
        assertEquals(
            listOf(
                ":app/src/main/res/values/strings.xml: 'tasks_left' has more than one <item> with the quantity 'one'; keep one",
                ":app/src/main/res/values/strings.xml: 'sizes' contains <string> next to its items; only <item> (and <skip>, <eat-comment>) can be imported",
            ),
            broken.blocking,
        )

        val cleaned = XmlImporter.import(
            listOf(
                androidIn(
                    "values",
                    """<plurals name="tasks_left"><item quantity="one">One task</item><item quantity="other">%d tasks</item></plurals>""" +
                        """<string-array name="sizes"><item>Small</item><item>Medium</item><skip/></string-array>""",
                ),
            ),
            en,
        )
        assertTrue(cleaned.report.isSafeToApply, cleaned.report.blocking.joinToString("\n"))
    }

    // import.md "Attributes that differ per locale": "tools:* attributes (namespace http://schemas.android.com/tools)
    // that differ between values* folders do not block. [...] The catalog keeps the tools:* attributes of the default
    // locale's values/ folder, and the report lists a warning per entry" with the quoted line; "After --apply,
    // values-de/strings.xml is generated without tools:ignore="Typos""; "the dropped attribute is not reported as a
    // hand edit later".
    @Test
    fun `tools attributes that differ per locale do not block, the default locale's ones win and a warning is listed`() {
        val de = LocaleTag.parse("de")
        val result = XmlImporter.import(
            listOf(androidIn("values", """<string name="colour">Colour</string>"""), androidIn("values-de", """<string name="colour" tools:ignore="Typos">Farbe</string>""")),
            en,
        )

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        assertEquals(
            listOf(
                ":app: 'colour' has different tools:* attributes per locale (values-de: tools:ignore=\"Typos\"; values: no attributes); the catalog " +
                    "keeps those of values (no tools:* attributes), so regenerating writes them into every values folder",
            ),
            result.report.toolsAttributeWarnings,
        )
        val entry = result.catalog.entries.values.single()
        assertEquals(emptyMap(), entry.xmlAttributes)
        assertEquals(ResourceValue.Text("Farbe"), entry.values[de])
        val files = ResourceGenerator.plan(result.catalog, app, ResourcePlatform.ANDROID).files
        assertEquals(2, files.size)
        files.forEach { file ->
            val read = ResourceXml.read(file.render(ResourcePlatform.ANDROID, "kmp-resources.yml"), ResourcePlatform.ANDROID)
            assertEquals(emptyMap(), read.elements.single().attributes, file.relativeDir)
            assertFalse(read.isModifiedSinceGeneration, "${file.relativeDir}: the written file must not count as a hand edit")
        }
    }

    // import.md "Attributes that differ per locale": the default locale's tools:* attributes win in both directions,
    // also when both folders have the attribute with another value; and a prefix is only an alias: t:ignore bound to
    // the tools URI is the same attribute as tools:ignore, so no warning.
    @Test
    fun `the default locale's tools attributes are kept and written into every locale file`() {
        val onlyDefault = XmlImporter.import(
            listOf(androidIn("values", """<string name="colour" tools:ignore="Typos">Colour</string>"""), androidIn("values-de", """<string name="colour">Farbe</string>""")),
            en,
        )
        assertTrue(onlyDefault.report.isSafeToApply, onlyDefault.report.blocking.joinToString("\n"))
        assertEquals(1, onlyDefault.report.toolsAttributeWarnings.size)
        assertEquals(mapOf("tools:ignore" to "Typos"), onlyDefault.catalog.entries.values.single().xmlAttributes)
        ResourceGenerator.plan(onlyDefault.catalog, app, ResourcePlatform.ANDROID).files.forEach { file ->
            val element = ResourceXml.read(file.render(ResourcePlatform.ANDROID, "kmp-resources.yml"), ResourcePlatform.ANDROID).elements.single()
            assertEquals(mapOf("tools:ignore" to "Typos"), element.attributes, file.relativeDir)
        }

        val otherValue = XmlImporter.import(
            listOf(
                androidIn("values", """<string name="colour" tools:ignore="Typos">Colour</string>"""),
                androidIn("values-de", """<string name="colour" tools:ignore="MissingTranslation">Farbe</string>"""),
            ),
            en,
        )
        assertTrue(otherValue.report.isSafeToApply, otherValue.report.blocking.joinToString("\n"))
        assertEquals(1, otherValue.report.toolsAttributeWarnings.size)
        assertEquals(mapOf("tools:ignore" to "Typos"), otherValue.catalog.entries.values.single().xmlAttributes)

        val aliased = XmlImporter.import(
            listOf(
                androidIn("values", """<string name="colour" tools:ignore="Typos">Colour</string>"""),
                ImportSource(
                    app, ResourcePlatform.ANDROID, "main", "values-de", "strings.xml",
                    """<resources xmlns:t="http://schemas.android.com/tools"><string name="colour" t:ignore="Typos">Farbe</string></resources>""",
                ),
            ),
            en,
        )
        assertEquals(emptyList(), aliased.report.toolsAttributeWarnings)
    }

    // import.md "Attributes that differ per locale": "Every other attribute that differs between values* folders
    // blocks, for example formatted", with the quoted message; also when tools:* attributes differ at the same time.
    // The workaround of the tools section, "add tools:ignore="Typos" to the values/ definition", makes the import
    // clean and keeps the attribute.
    @Test
    fun `other attributes that differ per locale still block as documented`() {
        val blocked = XmlImporter.import(
            listOf(
                androidIn("values", """<string name="page_of" formatted="false">%s of %s</string>"""),
                androidIn("values-de", """<string name="page_of">%1${'$'}s von %2${'$'}s</string>"""),
            ),
            en,
        ).report
        assertTrue(
            ":app: 'page_of' has different attributes per locale (values-de: no attributes; values: formatted=\"false\"); the catalog keeps one " +
                "set per entry, so regenerating would change some files. Make them the same in every values folder first" in blocked.blocking,
            blocked.blocking.joinToString("\n"),
        )

        val customNamespace = """<resources xmlns:my="https://example.com/my">"""
        val other = XmlImporter.import(
            listOf(
                ImportSource(app, ResourcePlatform.ANDROID, "main", "values", "strings.xml", "$customNamespace<string name=\"a\" my:origin=\"x\">A</string></resources>"),
                ImportSource(app, ResourcePlatform.ANDROID, "main", "values-de", "strings.xml", "$customNamespace<string name=\"a\">A-de</string></resources>"),
            ),
            en,
        ).report
        assertTrue(other.blocking.any { "'a' has different attributes per locale" in it }, other.blocking.joinToString("\n"))
        assertEquals(emptyList(), other.toolsAttributeWarnings)

        val both = XmlImporter.import(
            listOf(
                androidIn("values", """<string name="page_of" formatted="false" tools:ignore="Typos">%s of %s</string>"""),
                androidIn("values-de", """<string name="page_of">%1${'$'}s von %2${'$'}s</string>"""),
            ),
            en,
        ).report
        assertTrue(both.blocking.any { "'page_of' has different attributes per locale" in it }, both.blocking.joinToString("\n"))

        val withIgnore = """<string name="colour" tools:ignore="Typos">Colour</string>"""
        val added = XmlImporter.import(listOf(androidIn("values", withIgnore), androidIn("values-de", """<string name="colour" tools:ignore="Typos">Farbe</string>""")), en)
        assertTrue(added.report.isSafeToApply, added.report.blocking.joinToString("\n"))
        assertEquals(emptyList(), added.report.toolsAttributeWarnings)
        assertEquals(mapOf("tools:ignore" to "Typos"), added.catalog.entries.values.single().xmlAttributes)
    }

    // format.md:252-253 the generator protects spaces from AAPT2 collapsing; U+00A0 is kept, also at the start or end.
    @Test
    fun `non-breaking spaces at the start and end are generated so that reading the file gives them back`() {
        val nbsp = ' '
        val texts = listOf("${nbsp}x$nbsp", "$nbsp $nbsp", " ${nbsp}a$nbsp ")
        val catalog = Catalog(
            en,
            listOf(en),
            texts.mapIndexed { index, text -> CatalogEntry("t$index", ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text(text))) }
                .associateBy { it.id },
        )

        for (platform in ResourcePlatform.entries) {
            val xml = ResourceGenerator.plan(catalog, app, platform).files.single().render(platform, "kmp-resources.yml")
            val read = ResourceXml.read(xml, platform).elements.associate { it.name to it.value }
            assertEquals(
                texts.mapIndexed { index, text -> "t$index" to ResourceValue.Text(text) }.toMap(),
                read,
                "$platform:\n$xml",
            )
        }
    }
}
