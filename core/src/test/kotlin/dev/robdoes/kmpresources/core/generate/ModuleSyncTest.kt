package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The decision table of [ModuleSync] (docs/gradle/generation.md, "Which file is written", "Manual edits", "Safety"),
 * shared by the Gradle task `generateKmpResources` and the IDE.
 */
class ModuleSyncTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val platform = ResourcePlatform.COMPOSE
    private val values = "src/commonMain/composeResources/values"
    private val valuesDe = "src/commonMain/composeResources/values-de"

    private fun entry(name: String, vararg texts: Pair<LocaleTag, String>, modules: List<ModulePath> = listOf(app)) =
        CatalogEntry(":app/$name", ResourceType.STRING, modules, texts.associate { it.first to ResourceValue.Text(it.second) })

    private fun catalog(vararg entries: CatalogEntry) = Catalog(en, listOf(en, de), entries.associateBy { it.id })

    private val catalog = catalog(entry("title", en to "Title", de to "Titel"))
    private val plan = ResourceGenerator.plan(catalog, app, platform)

    /** The file core would generate into [dir], as an earlier sync left it. */
    private fun generated(dir: String, plan: ModuleGenerationPlan = this.plan, name: String = "strings.xml"): ModuleXmlFile =
        ModuleXmlFile("$dir/$name", plan.files.first { it.relativeDir == dir }.render(platform, "kmp-resources.yml"))

    private fun decide(files: List<ModuleXmlFile>, plan: ModuleGenerationPlan = this.plan, options: SyncOptions = SyncOptions()) =
        ModuleSync.decide(plan, files, "kmp-resources.yml", options)

    @Test
    fun `no files - every planned directory gets a new file with the default name`() {
        val actions = decide(emptyList())

        assertEquals(listOf("$values/strings.xml", "$valuesDe/strings.xml"), actions.map { it.path })
        actions.forEach { assertIs<SyncAction.Write>(it); assertFalse(it.replacesExisting) }
    }

    @Test
    fun `the default file name comes from the options`() {
        val actions = decide(emptyList(), options = SyncOptions(defaultFileName = "texts.xml"))

        assertEquals("$values/texts.xml", actions.first().path)
    }

    @Test
    fun `up-to-date generated files are unchanged`() {
        val actions = decide(listOf(generated(values), generated(valuesDe)))

        assertEquals(listOf(SyncAction.Unchanged("$values/strings.xml"), SyncAction.Unchanged("$valuesDe/strings.xml")), actions)
    }

    @Test
    fun `an outdated generated file is rewritten under its own name`() {
        val old = ResourceGenerator.plan(catalog(entry("title", en to "Old", de to "Titel")), app, platform)
        val actions = decide(listOf(generated(values, old, "texts.xml"), generated(valuesDe)))

        val write = assertIs<SyncAction.Write>(actions.first())
        assertEquals("$values/texts.xml", write.path)
        assertTrue(write.replacesExisting)
        assertTrue(write.content.contains(">Title</string>"))
    }

    @Test
    fun `a hand edit is skipped, and overwritten with overwriteModified`() {
        val edited = generated(values).let { it.copy(text = it.text.replace(">Title<", ">Edited<")) }

        assertEquals(SyncAction.ModifiedByHand(edited.path), decide(listOf(edited, generated(valuesDe))).first())
        assertIs<SyncAction.Write>(decide(listOf(edited, generated(valuesDe)), options = SyncOptions(overwriteModified = true)).first())
    }

    @Test
    fun `a hand edit that already matches the catalog only refreshes the marker`() {
        val old = ResourceGenerator.plan(catalog(entry("title", en to "Old", de to "Titel")), app, platform)
        // Generated from the old catalog, then edited by hand to the new text: content matches the plan, marker does not.
        val edited = generated(values, old).let { it.copy(text = it.text.replace(">Old<", ">Title<")) }

        val write = assertIs<SyncAction.Write>(decide(listOf(edited, generated(valuesDe))).first())
        assertTrue(write.replacesExisting)
    }

    @Test
    fun `a hand-written string file needs an import, unless adoptExisting is set`() {
        val handWritten = ModuleXmlFile("$values/strings.xml", """<resources><string name="title">Title</string></resources>""")

        assertEquals(SyncAction.AdoptionRequired(handWritten.path), decide(listOf(handWritten, generated(valuesDe))).first())
        assertIs<SyncAction.Write>(decide(listOf(handWritten, generated(valuesDe)), options = SyncOptions(adoptExisting = true)).first())
    }

    @Test
    fun `several string files are a conflict and their generated files are not cleaned up`() {
        val other = ModuleXmlFile("$values/more.xml", """<resources><string name="x">X</string></resources>""")
        val actions = decide(listOf(generated(values), other, generated(valuesDe)))

        assertEquals(SyncAction.Conflict(values, listOf("more.xml", "strings.xml")), actions.first())
        assertFalse(actions.any { it is SyncAction.Delete }, "a skipped directory keeps its files")
    }

    @Test
    fun `an unreadable file leaves its directory alone`() {
        val broken = ModuleXmlFile("$values/strings.xml", "<resources>")

        assertIs<SyncAction.Unreadable>(decide(listOf(broken, generated(valuesDe))).first())
    }

    @Test
    fun `a file without strings keeps its name and the generated file gets a free one`() {
        val colors = ModuleXmlFile("$values/strings.xml", """<resources><color name="red">#f00</color></resources>""")

        assertEquals("$values/strings_kmpres1.xml", decide(listOf(colors, generated(valuesDe))).first().path)
    }

    @Test
    fun `ignored files are never touched and do not count, but a name clash with them skips the directory`() {
        val ignoredOther = ModuleXmlFile("$values/legacy.xml", """<resources><string name="other">X</string></resources>""", ignored = true)
        assertIs<SyncAction.Write>(decide(listOf(ignoredOther, generated(valuesDe))).first(), "ignored files do not count as string files")

        val ignoredClash = ModuleXmlFile("$values/legacy.xml", """<resources><string name="title">X</string></resources>""", ignored = true)
        val actions = decide(listOf(ignoredClash, generated(values), generated(valuesDe)))
        assertEquals(SyncAction.IgnoredDuplicates(values, listOf("title"), listOf("legacy.xml")), actions.first())
        assertFalse(actions.any { it is SyncAction.Delete }, "the skipped directory keeps its generated file")
    }

    @Test
    fun `a generated file the catalog no longer produces is deleted, unless edited by hand`() {
        val withoutDe = ResourceGenerator.plan(catalog(entry("title", en to "Title")), app, platform)
        assertEquals(SyncAction.Delete("$valuesDe/strings.xml"), decide(listOf(generated(values), generated(valuesDe)), withoutDe).last())

        val edited = generated(valuesDe).let { it.copy(text = it.text.replace(">Titel<", ">Edited<")) }
        assertEquals(SyncAction.OrphanModified(edited.path), decide(listOf(generated(values), edited), withoutDe).last())
        assertEquals(SyncAction.Delete(edited.path), decide(listOf(generated(values), edited), withoutDe, SyncOptions(overwriteModified = true)).last())
    }

    @Test
    fun `a module without entries gets all its generated files deleted`() {
        val empty = ResourceGenerator.plan(catalog(entry("title", en to "Title", modules = listOf(ModulePath.parse(":other")))), app, platform)

        assertEquals(
            setOf(SyncAction.Delete("$values/strings.xml"), SyncAction.Delete("$valuesDe/strings.xml")),
            decide(listOf(generated(values), generated(valuesDe)), empty).toSet(),
        )
    }

    @Test
    fun `files without marker and ignored generated files are never deleted`() {
        val empty = ResourceGenerator.plan(catalog(), app, platform)
        val handWritten = ModuleXmlFile("$values/strings.xml", """<resources><string name="title">Title</string></resources>""")
        val ignoredGenerated = generated(valuesDe).copy(ignored = true)

        assertEquals(emptyList(), decide(listOf(handWritten, ignoredGenerated), empty))
    }

    @Test
    fun `source set - the one with the most XML files wins, ties alphabetically`() {
        assertEquals("b", ModuleSync.chooseSourceSet(platform, listOf("a", "b"), mapOf("a" to 1, "b" to 2)))
        assertEquals("a", ModuleSync.chooseSourceSet(platform, listOf("a", "b"), mapOf("a" to 1, "b" to 1)))
    }

    @Test
    fun `source set - without files the platform default, androidMain for KMP Android modules`() {
        assertEquals("commonMain", ModuleSync.chooseSourceSet(ResourcePlatform.COMPOSE, listOf("androidMain"), emptyMap()))
        assertEquals("main", ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, listOf("main", "androidMain"), mapOf("main" to 0)))
        assertEquals("androidMain", ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, listOf("androidMain"), emptyMap()))
        assertEquals("androidMain", ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, emptyList(), emptyMap(), kmpAndroidLibrary = true))
    }

    @Test
    fun `xml file counts and BCP folders are read from the paths`() {
        val files = listOf(
            ModuleXmlFile("src/commonMain/composeResources/values/strings.xml", ""),
            ModuleXmlFile("src/commonMain/composeResources/values-de/strings.xml", ""),
            ModuleXmlFile("src/jvmMain/composeResources/values/strings.xml", ""),
        )
        assertEquals(mapOf("commonMain" to 2, "jvmMain" to 1), ModuleSync.xmlFileCounts(files))
        assertFalse(ModuleSync.hasBcpFolders(files))
        assertTrue(ModuleSync.hasBcpFolders(files + ModuleXmlFile("src/commonMain/composeResources/values-b+zh+Hant/strings.xml", "")))
    }

    @Test
    fun `hasGeneratedFiles looks at the marker of files that are not ignored`() {
        assertTrue(ModuleSync.hasGeneratedFiles(listOf(generated(values))))
        assertFalse(ModuleSync.hasGeneratedFiles(listOf(generated(values).copy(ignored = true))))
        assertFalse(ModuleSync.hasGeneratedFiles(listOf(ModuleXmlFile("$values/strings.xml", "<resources/>"))))
    }
}
