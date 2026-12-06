package dev.robdoes.kmpresources.catalog.importer

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/**
 * Helps to answer the one question of the import: which language the unqualified `values/` folders contain.
 *
 * The language of `values-de` and friends is known from the folder name, so those locales are shown as hints and
 * are not offered as the default.
 */
internal object ImportLocales {

    /** Offered at the top of the list; English first because most projects start with it. */
    private val COMMON = listOf(
        "en", "en-US", "en-GB", "de", "de-DE", "de-AT", "de-CH", "fr", "es", "it", "pt", "pt-BR", "nl", "pl",
        "sv", "da", "nb", "fi", "cs", "tr", "ru", "uk", "ja", "ko", "zh-CN", "zh-TW",
    ).map(LocaleTag::parse)

    /** Directories that never contain module sources; skipped to keep the scan fast. */
    private val SKIPPED_DIRS = setOf("build", "node_modules", "Pods", "DerivedData")

    /**
     * Finds the locales of all translated `values-*` folders below `src/<sourceSet>/{res,composeResources}` in
     * [root]. Folders with other qualifiers (`values-night`, `values-v31`) are left out.
     *
     * @param isCancelled checked for every directory; the scan stops early (with a partial result) once it is `true`.
     */
    fun translationsIn(root: Path, isCancelled: () -> Boolean = { false }): Set<LocaleTag> {
        val found = sortedSetOf<LocaleTag>()
        val resourceDirs = ResourcePlatform.entries.map { it.resourceDirName }.toSet()
        try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (isCancelled()) return FileVisitResult.TERMINATE
                    val name = dir.fileName?.toString() ?: return FileVisitResult.CONTINUE
                    if (dir != root && (name.startsWith(".") || name in SKIPPED_DIRS)) return FileVisitResult.SKIP_SUBTREE
                    val parent = dir.parent
                    if (parent?.fileName?.toString() in resourceDirs && parent?.parent?.parent?.fileName?.toString() == "src") {
                        ResourcePlatform.localeOfFolder(name)?.let(found::add)
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (_: IOException) {
            // A partial result still helps; the user can type any locale.
        }
        return found
    }

    /**
     * Every locale Java knows (language, optionally with script and region), as canonical tags. Variants and
     * extensions are left out because resource qualifiers cannot express them.
     */
    private val ALL: List<LocaleTag> by lazy {
        Locale.getAvailableLocales().asSequence()
            .filter { it.language.isNotEmpty() && it.variant.isEmpty() && it.extensionKeys.isEmpty() }
            .mapNotNull { LocaleTag.parseOrNull(it.toLanguageTag()) }
            .distinct()
            .toList()
    }

    /**
     * Locales to offer as the default, without those that already have their own folder: the common ones first,
     * then all other locales Java knows, sorted by English name. Any other tag can still be typed.
     */
    fun suggestions(translations: Set<LocaleTag>): List<LocaleTag> {
        val others = (ALL - COMMON.toSet()).sortedWith(compareBy({ displayName(it) }, { it.value }))
        return (COMMON + others).filter { it !in translations }
    }

    /**
     * The entries of [locales] that match what the user typed: tags that start with [query] first (`de` finds
     * `de`, `de-AT` …), then English names that contain it (`aust` finds `de-AT`). Empty input matches everything.
     */
    fun matching(locales: List<LocaleTag>, query: String): List<LocaleTag> {
        val q = query.trim().replace('_', '-')
        if (q.isEmpty()) return locales
        val byTag = locales.filter { it.value.startsWith(q, ignoreCase = true) }
        val tagMatches = byTag.toSet()
        val byName = locales.filter { it !in tagMatches && displayName(it).contains(q, ignoreCase = true) }
        return byTag + byName
    }

    /** Why [input] cannot be the default locale, or `null` if it can. */
    fun problem(input: String, translations: Set<LocaleTag>): Problem? {
        val tag = LocaleTag.parseOrNull(input) ?: return Problem.Invalid
        return if (tag in translations) Problem.AlreadyTranslation(tag) else null
    }

    /** English display name, e.g. "English (United States)"; empty if Java does not know the tag. */
    fun displayName(tag: LocaleTag): String = Locale.forLanguageTag(tag.value).getDisplayName(Locale.ENGLISH)

    /** A reason why a locale cannot be the default locale of the import. */
    sealed interface Problem {
        /** Not a BCP 47 tag. */
        data object Invalid : Problem

        /** A `values-<tag>` folder exists, so [tag] is a translation, not the language of `values/`. */
        data class AlreadyTranslation(val tag: LocaleTag) : Problem
    }
}
