package dev.robdoes.kmpresources

import dev.robdoes.kmpresources.index.KmpResourceDeclarationIndex
import dev.robdoes.kmpresources.index.KmpResourceUsageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards `META-INF/plugin.xml` against changes users would notice:
 *
 * - CHANGELOG [Unreleased], Fixed: the plugin "declares its dependency on XML support (`com.intellij.modules.xml`)"
 *   and "on the bundled Gradle plugin, so IDEs without Gradle support … are no longer listed as compatible".
 * - CHANGELOG [Unreleased], Changed (IDE plugin internals): "the rest moved to feature packages … Extension IDs, index
 *   IDs, inspection names and settings stay the same."
 *
 * The pinned identifiers were taken from the plugin.xml of release 2.0.1 (tag commit 1ee4a9f) and from its index
 * classes (`ID.create(...)`). Implementation class names are deliberately not compared: they may move between
 * packages, the identifiers persisted in user settings, keymaps and indexes may not.
 */
internal class PluginXmlIdsTest {

    private val pluginXml: Element by lazy {
        // The test classpath holds the plugin's resources and its packaged (patched) copy; the ids are the same.
        val url = javaClass.classLoader.getResources("META-INF/plugin.xml").toList()
            .first { it.readText().contains("<id>dev.robdoes.kmpresources</id>") }
        url.openStream().use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }
    }

    private fun Element.all(): Sequence<Element> = sequence {
        val nodes = getElementsByTagName("*")
        for (i in 0 until nodes.length) yield(nodes.item(i) as Element)
    }

    /** `tag@attribute=value` for every identifier, message key and bundle reference, plus intention metadata. */
    private fun identifiers(): Set<String> = pluginXml.all().flatMap { element ->
        val attributes = IDENTIFYING_ATTRIBUTES.filter { element.hasAttribute(it) }.map { "${element.tagName}@$it=${element.getAttribute(it)}" }
        val texts = if (element.tagName in IDENTIFYING_TEXTS) listOf("${element.tagName}=${element.textContent.trim()}") else emptyList()
        attributes + texts
    }.toSet()

    @Test
    fun declaresTheXmlAndGradleDependencies() {
        val depends = pluginXml.all().filter { it.tagName == "depends" }.map { it.textContent.trim() }.toList()
        assertTrue(depends.toString(), "com.intellij.modules.xml" in depends)
        assertTrue(depends.toString(), "com.intellij.gradle" in depends)
        assertTrue(depends.toString(), "com.intellij.modules.platform" in depends && "org.jetbrains.kotlin" in depends)
        assertTrue("no optional dependency: both are required", pluginXml.all().none { it.tagName == "depends" && it.hasAttribute("optional") })
    }

    @Test
    fun pluginIdIsUnchanged() {
        assertEquals("dev.robdoes.kmpresources", pluginXml.all().first { it.tagName == "id" }.textContent.trim())
    }

    @Test
    fun extensionActionAndInspectionIdsAreTheOnesOf201() {
        assertEquals(PINNED_2_0_1.sorted(), identifiers().sorted())
    }

    @Test
    fun intentionKeepsItsSimpleClassNameForItsDescriptionDirectory() {
        // intentionDescriptions/<simple class name>/ holds the description and the before/after templates.
        val className = pluginXml.all().single { it.tagName == "className" }.textContent.trim()
        assertEquals("KmpCreateResourceIntention", className.substringAfterLast('.'))
        assertTrue(javaClass.classLoader.getResource("intentionDescriptions/KmpCreateResourceIntention/description.html") != null)
    }

    @Test
    fun indexIdsAreTheOnesOf201() {
        assertEquals("dev.robdoes.kmpresources.UsageIndex", KmpResourceUsageIndex().name.name)
        assertEquals("dev.robdoes.kmpresources.DeclarationIndex", KmpResourceDeclarationIndex().name.name)
    }

    private companion object {
        val IDENTIFYING_ATTRIBUTES = listOf("id", "shortName", "key", "groupKey", "bundle")
        val IDENTIFYING_TEXTS = setOf("categoryKey", "bundleName")

        /** Extracted from `git show 1ee4a9f:ide-plugin/src/main/resources/META-INF/plugin.xml`. */
        val PINNED_2_0_1 = setOf(
            "action@id=dev.robdoes.kmpresources.OpenCatalog",
            "action@id=dev.robdoes.kmpresources.Sync",
            "action@id=dev.robdoes.kmpresources.ToggleIgnore",
            "bundleName=messages.KmpResourcesBundle",
            "categoryKey=intention.category",
            "group@id=dev.robdoes.kmpresources.MainToolbarGroup",
            "localInspection@bundle=messages.KmpResourcesBundle",
            "localInspection@groupKey=inspection.format.args.group_name",
            "localInspection@key=inspection.duplicate.key.display_name",
            "localInspection@key=inspection.format.args.display_name",
            "localInspection@shortName=KmpDuplicateResourceKey",
            "localInspection@shortName=KmpFormat",
            "notificationGroup@bundle=messages.KmpResourcesBundle",
            "notificationGroup@id=KMP Resources",
            "notificationGroup@key=notification.group.name",
            "platform.backend.documentation.psiTargetProvider@id=kmpResourceDocProvider",
            "projectConfigurable@bundle=messages.KmpResourcesBundle",
            "projectConfigurable@id=dev.robdoes.kmpresources.settings",
            "projectConfigurable@key=settings.display.name",
            "renamePsiElementProcessor@id=KmpResourcesCatalog",
            "toolWindow@id=KMP Resources",
        )
    }
}
