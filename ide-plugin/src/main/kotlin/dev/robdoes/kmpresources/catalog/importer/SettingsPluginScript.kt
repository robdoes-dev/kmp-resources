package dev.robdoes.kmpresources.catalog.importer

/**
 * Finds and adds the KMP Resources settings plugin in the text of a `settings.gradle(.kts)` file.
 *
 * Works on plain text so the result can be applied as one undoable document change. Only the root `plugins {}`
 * block of the settings script counts; a block inside `pluginManagement {}` is a different thing.
 */
internal object SettingsPluginScript {

    /** Gradle plugin ID of the KMP Resources settings plugin. */
    const val PLUGIN_ID = "dev.rob-does.kmp-resources"

    private val ROOT_PLUGINS = Regex("""^plugins\s*\{""", RegexOption.MULTILINE)
    private val HEADER_BLOCKS = Regex("""^(pluginManagement|buildscript)\s*\{""", RegexOption.MULTILINE)

    /** Whether [script] applies the plugin; lines that are `//` comments do not count. */
    fun isApplied(script: String): Boolean =
        script.lineSequence().any { line -> PLUGIN_ID in line.substringBefore("//") }

    /**
     * Returns [script] with the plugin added in [version].
     *
     * The plugin goes into the root `plugins {}` block. Without one, a new block is inserted after
     * `pluginManagement {}` and `buildscript {}` (Gradle requires that order) or at the top of the file.
     *
     * @param kotlinDsl `true` for `settings.gradle.kts`, `false` for Groovy `settings.gradle`.
     */
    fun withPlugin(script: String, kotlinDsl: Boolean, version: String): String {
        val declaration = if (kotlinDsl) "id(\"$PLUGIN_ID\") version \"$version\"" else "id '$PLUGIN_ID' version '$version'"
        ROOT_PLUGINS.find(script)?.let { block ->
            val lineEnd = script.indexOf('\n', block.range.last).let { if (it < 0) script.length else it }
            val indent = script.substring(minOf(lineEnd + 1, script.length)).takeWhile { it == ' ' || it == '\t' }.ifEmpty { "    " }
            return script.substring(0, lineEnd) + "\n$indent$declaration" + script.substring(lineEnd)
        }
        val newBlock = "plugins {\n    $declaration\n}\n"
        val insertAt = HEADER_BLOCKS.findAll(script).mapNotNull { closingBraceEnd(script, it.range.last) }.maxOrNull()
            ?: return newBlock + (if (script.isEmpty()) "" else "\n") + script
        return script.substring(0, insertAt) + "\n\n" + newBlock.trimEnd('\n') + script.substring(insertAt)
    }

    /** Index after the brace that closes the block opened at [openBrace]; `null` if unbalanced. */
    private fun closingBraceEnd(text: String, openBrace: Int): Int? {
        var depth = 0
        for (i in openBrace until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
        }
        return null
    }
}
