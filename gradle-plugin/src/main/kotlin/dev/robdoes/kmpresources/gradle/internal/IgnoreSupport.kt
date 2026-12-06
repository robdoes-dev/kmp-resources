package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.ignore.IgnoredResource
import dev.robdoes.kmpresources.core.ignore.IgnoredResources
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.io.File

/**
 * `.kmpresourcesignore` of a build, resolved against the root directory.
 *
 * @property rootDir the build's root directory (where `.kmpresourcesignore` lives).
 */
internal class IgnoreSupport(private val rootDir: File) {

    private val rules: IgnoreRules =
        File(rootDir, IgnoreRules.FILE_NAME).takeIf { it.isFile }?.let { IgnoreRules.parse(it.readText()) } ?: IgnoreRules.NONE

    /** The rule that ignores [file], or `null` if the file is managed normally. */
    fun ruleFor(file: File): String? {
        if (rules.isEmpty) return null
        val relative = file.relativeToOrNull(rootDir)?.invariantSeparatorsPath ?: return null
        return rules.matchingRule(relative)?.takeIf { !it.negated }?.pattern
    }

    fun isIgnored(file: File): Boolean = ruleFor(file) != null

    /** All string resources in ignored files of [module]'s `values*` directories for [platform]. */
    fun ignoredResources(module: ModulePath, moduleDir: File, platform: ResourcePlatform): List<IgnoredResource> {
        if (rules.isEmpty) return emptyList()
        return File(moduleDir, "src").listFiles { f -> f.isDirectory }.orEmpty()
            .map { File(it, platform.resourceDirName) }
            .flatMap { res -> res.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty().toList() }
            .flatMap { values -> values.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().toList() }
            .sortedBy { it.path }
            .flatMap { file ->
                val rule = ruleFor(file) ?: return@flatMap emptyList()
                IgnoredResources.read(module, platform, file.parentFile.name, file.relativeTo(rootDir).invariantSeparatorsPath, rule, file.readText())
            }
    }
}
