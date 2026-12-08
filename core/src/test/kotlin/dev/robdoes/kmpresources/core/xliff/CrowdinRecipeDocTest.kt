package dev.robdoes.kmpresources.core.xliff

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the `crowdin.yml` example of docs/translation.md, section "Crowdin": it sets `skip_untranslated_strings: true`
 * inside the `files` entry, where the Crowdin CLI reads it (`FileBean.java` reads the key per file entry,
 * https://github.com/crowdin/crowdin-cli/blob/5.6.1/src/main/java/com/crowdin/cli/properties/FileBean.java; documented
 * under "Configure export options for each file group",
 * https://crowdin.github.io/crowdin-cli/advanced#configure-export-options-for-each-file-group). At the top level the
 * CLI would ignore it.
 */
class CrowdinRecipeDocTest {

    private fun crowdinYml(): Map<*, *> {
        val doc = File("../docs/translation.md").readText()
        val start = doc.indexOf("`crowdin.yml` in the root project:")
        assertTrue(start >= 0, "crowdin.yml example missing in docs/translation.md")
        val block = doc.indexOf("```yaml", start)
        val body = doc.substring(doc.indexOf('\n', block) + 1, doc.indexOf("```", block + 1))
        return Load(LoadSettings.builder().build()).loadFromString(body) as Map<*, *>
    }

    @Test
    fun `the crowdin yml example skips untranslated strings per file entry`() {
        val config = crowdinYml()

        assertFalse("skip_untranslated_strings" in config, "a top-level key is not read by the CLI")
        val files = config["files"] as List<*>
        assertEquals(1, files.size)
        val entry = files.single() as Map<*, *>
        assertEquals("/l10n/en.xlf", entry["source"])
        assertEquals(true, entry["skip_untranslated_strings"])
    }
}
