package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.events.ScalarEvent

/**
 * Reads `settings.composeResourcesOutput` from the base catalog file at configuration time.
 *
 * The setting decides whether the plugin registers a Compose resource directory in the build directory
 * (`compose.resources.customDirectory`), which must happen while projects are configured. A [ValueSource] keeps the
 * configuration cache valid when only texts of the catalog change: Gradle stores the *value* (`source` or `build`), not
 * the file, and reuses the cache as long as the value is the same.
 *
 * A missing or unreadable catalog counts as the default ([ComposeResourcesOutput.SOURCE]); the generate and check tasks
 * report catalog errors with file and line when they run.
 */
internal abstract class ComposeOutputSource : ValueSource<String, ComposeOutputSource.Parameters> {

    /** Parameters of [ComposeOutputSource]. */
    interface Parameters : ValueSourceParameters {
        /** The base catalog file (`kmp-resources.yml`). */
        val catalogFile: RegularFileProperty
    }

    override fun obtain(): String {
        val file = parameters.catalogFile.get().asFile
        val text = if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        return (text?.let(::readComposeResourcesOutput) ?: ComposeResourcesOutput.SOURCE).yamlName
    }
}

/**
 * The value of `settings.composeResourcesOutput` in the catalog [text], or `null` if it is absent, unknown or the YAML
 * cannot be read. Walks the YAML events and stops at the end of the `settings:` block, so a large catalog is not
 * loaded into memory (the canonical form writes `settings:` before `strings:`).
 */
internal fun readComposeResourcesOutput(text: String): ComposeResourcesOutput? = runCatching {
    // One open mapping or sequence: its path from the root, the current key and whether the next scalar is a key.
    class Frame(val mapping: Boolean, val path: List<String>) {
        var key: String? = null
        var expectKey: Boolean = true
    }
    val stack = ArrayDeque<Frame>()
    for (event in Parse(LoadSettings.builder().build()).parseString(text)) {
        val parent = stack.lastOrNull()
        when (event.eventId) {
            Event.ID.MappingStart, Event.ID.SequenceStart -> {
                val path = if (parent == null) emptyList() else parent.path + (parent.key ?: "")
                stack.addLast(Frame(event.eventId == Event.ID.MappingStart, path))
            }
            Event.ID.MappingEnd, Event.ID.SequenceEnd -> {
                val closed = stack.removeLast()
                if (closed.path == listOf(SETTINGS)) return@runCatching null
                stack.lastOrNull()?.let { it.expectKey = true }
            }
            Event.ID.Scalar, Event.ID.Alias -> if (parent != null && parent.mapping) {
                val value = (event as? ScalarEvent)?.value
                if (parent.expectKey) {
                    parent.key = value
                    parent.expectKey = false
                } else {
                    if (parent.path == listOf(SETTINGS) && parent.key == FIELD) return@runCatching value?.let(ComposeResourcesOutput::fromYamlName)
                    parent.expectKey = true
                }
            }
            else -> Unit
        }
    }
    null
}.getOrNull()

private const val SETTINGS = "settings"
private const val FIELD = "composeResourcesOutput"
