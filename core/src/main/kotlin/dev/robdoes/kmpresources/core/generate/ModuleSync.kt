package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.XmlResourceElement

/**
 * An XML file in one of a module's `values*` directories, as read by the caller of [ModuleSync.decide].
 *
 * @property path path relative to the module directory with `/` separators,
 *   e.g. `src/commonMain/composeResources/values-de/strings.xml`.
 * @property text the file content (in the IDE including unsaved editor changes, so they count as hand edits).
 * @property ignored whether `.kmpresourcesignore` excludes the file; ignored files are never touched and do not count
 *   as string files.
 */
public data class ModuleXmlFile(val path: String, val text: String, val ignored: Boolean = false) {

    /** The directory of the file, relative to the module directory. */
    val directory: String get() = path.substringBeforeLast('/', "")

    /** The file name, e.g. `strings.xml`. */
    val fileName: String get() = path.substringAfterLast('/')
}

/**
 * Options of one [ModuleSync.decide] run.
 *
 * @property defaultFileName name for newly created files (`settings.defaultFileName`).
 * @property overwriteModified overwrite (or delete) generated files that were edited by hand, discarding the edit.
 * @property adoptExisting take over a single hand-written string file per directory (only after a verified import).
 */
public data class SyncOptions(
    val defaultFileName: String = XmlTargetResolver.DEFAULT_FILE_NAME,
    val overwriteModified: Boolean = false,
    val adoptExisting: Boolean = false,
)

/**
 * What to do with one file or directory of a module. Produced by [ModuleSync.decide]; the caller performs the I/O
 * (Gradle: `java.io` with backups, IDE: VFS documents) and renders the messages.
 */
public sealed interface SyncAction {

    /** File or directory the action concerns, relative to the module directory. */
    public val path: String

    /**
     * Write [content] to [path]. [replacesExisting] is `true` if the file exists (callers back it up first) and
     * `false` for a new file.
     */
    public data class Write(override val path: String, val content: String, val replacesExisting: Boolean) : SyncAction

    /** The generated file at [path] is already up to date (content and marker). */
    public data class Unchanged(override val path: String) : SyncAction

    /** The generated file at [path] is no longer produced by the catalog and was not edited by hand: delete it. */
    public data class Delete(override val path: String) : SyncAction

    /** Something is left untouched; the subtype says why. */
    public sealed interface Skip : SyncAction

    /**
     * The directory [path] is not generated because the planned [names] also exist in the ignored files
     * [ignoredFiles] (file names); generating would create duplicate resources.
     */
    public data class IgnoredDuplicates(override val path: String, val names: List<String>, val ignoredFiles: List<String>) : Skip

    /** The generated file [path] was edited by hand and the edit is not in the catalog yet. */
    public data class ModifiedByHand(override val path: String) : Skip

    /** The file [path] holds hand-written string resources; it must be imported first. */
    public data class AdoptionRequired(override val path: String) : Skip

    /** The directory [path] contains several string resource files ([fileNames]). */
    public data class Conflict(override val path: String, val fileNames: List<String>) : Skip

    /** The file [path] could not be parsed ([reason]); its directory is left alone. */
    public data class Unreadable(override val path: String, val reason: String) : Skip

    /** The generated file [path] is no longer produced by the catalog, but was edited by hand or cannot be parsed. */
    public data class OrphanModified(override val path: String) : Skip
}

/**
 * The decision part of generating one module, shared by the Gradle task `generateKmpResources` and the IDE: given the
 * [ModuleGenerationPlan] and the XML files that exist in the module, it decides per file whether to write, keep,
 * delete or skip it. The callers only read the files and carry out the returned [SyncAction]s.
 *
 * Rules (docs/gradle/generation.md, "Which file is written" and "Manual edits"):
 * - per planned directory, [XmlTargetResolver] picks the one file that receives the strings; only files with the
 *   KMP Resources marker are written,
 * - a generated file edited by hand is skipped unless [SyncOptions.overwriteModified] is set; a hand edit that
 *   already matches the plan is rewritten to refresh the marker,
 * - a file is only rewritten when its semantic content or its marker hash differs from the plan,
 * - files excluded by `.kmpresourcesignore` are never touched; a directory whose planned names clash with an ignored
 *   file is skipped as a whole,
 * - generated files the plan no longer produces (removed locale, entry left the module, no entries left at all) are
 *   deleted, unless they were edited by hand; a skipped directory keeps all its files.
 *
 * Stateless and thread-safe.
 */
public object ModuleSync {

    /**
     * Decides what to do with the module's files.
     *
     * @param plan the module's plan; its [ModuleGenerationPlan.platform] is used to parse the files.
     * @param files all `*.xml` files in the module's `src/<sourceSet>/<resourceDir>/values*` directories of the plan's
     *   platform (see [ResourcePlatform.resourceDirName]).
     * @param catalogFileName catalog file name written into the marker.
     */
    public fun decide(plan: ModuleGenerationPlan, files: List<ModuleXmlFile>, catalogFileName: String, options: SyncOptions = SyncOptions()): List<SyncAction> {
        val platform = plan.platform
        val byDirectory = files.groupBy { it.directory }
        val actions = mutableListOf<SyncAction>()
        val targeted = mutableSetOf<String>()

        for (planned in plan.files) {
            val dir = planned.relativeDir
            val (ignoredFiles, managedFiles) = byDirectory[dir].orEmpty().sortedBy { it.fileName }.partition { it.ignored }
            val duplicates = duplicatesWithIgnored(planned.elements, ignoredFiles, platform)
            if (duplicates.isNotEmpty()) {
                actions += SyncAction.IgnoredDuplicates(dir, duplicates, ignoredFiles.map { it.fileName })
                targeted += managedFiles.map { it.path }
                continue
            }
            val decision = XmlTargetResolver.resolve(
                managedFiles.map { ExistingXmlFile(it.fileName, it.text) }, platform, options.defaultFileName, options.adoptExisting,
            )
            // A skipped directory is left exactly as it is: its generated files must not be cleaned up as orphans below.
            if (decision !is TargetDecision.Create && decision !is TargetDecision.Update) targeted += managedFiles.map { it.path }
            when (decision) {
                is TargetDecision.Create -> {
                    val path = "$dir/${decision.fileName}"
                    actions += SyncAction.Write(path, planned.render(platform, catalogFileName), replacesExisting = false)
                    targeted += path
                }
                is TargetDecision.Update -> {
                    val file = managedFiles.first { it.fileName == decision.fileName }
                    targeted += file.path
                    actions += when {
                        // A hand edit that has meanwhile been moved into the catalog matches the plan: rewrite to refresh the marker.
                        decision.modifiedByHand && !options.overwriteModified && decision.currentHash != planned.hash ->
                            SyncAction.ModifiedByHand(file.path)
                        decision.currentHash == planned.hash && ResourceXml.readMarker(file.text)?.hash == planned.hash ->
                            SyncAction.Unchanged(file.path)
                        else -> SyncAction.Write(file.path, planned.render(platform, catalogFileName), replacesExisting = true)
                    }
                }
                is TargetDecision.AdoptionRequired -> actions += SyncAction.AdoptionRequired("$dir/${decision.fileName}")
                is TargetDecision.Conflict -> actions += SyncAction.Conflict(dir, decision.fileNames)
                is TargetDecision.Unreadable -> actions += SyncAction.Unreadable("$dir/${decision.fileName}", decision.reason)
            }
        }

        // Generated files that the catalog no longer produces (removed locale, module removed from an entry, …).
        for (file in files.sortedBy { it.path }) {
            if (file.path in targeted || file.ignored || ResourceXml.readMarker(file.text) == null) continue
            val content = try {
                ResourceXml.read(file.text, platform)
            } catch (_: RuntimeException) {
                // Not only ResourceXmlException: a broken file must never stop the run, it is just left alone.
                null
            }
            actions += if (content == null || (content.isModifiedSinceGeneration && !options.overwriteModified)) {
                SyncAction.OrphanModified(file.path)
            } else {
                SyncAction.Delete(file.path)
            }
        }
        return actions
    }

    /** Whether any of [files] (not ignored) carries the KMP Resources marker, i.e. was generated earlier. */
    public fun hasGeneratedFiles(files: List<ModuleXmlFile>): Boolean =
        files.any { !it.ignored && ResourceXml.readMarker(it.text) != null }

    /**
     * Whether the module already has XML files in a BCP 47 `values-b+…` folder (e.g. `values-b+zh+Hant`). A Compose
     * Multiplatform build with such a folder compiles, so the module's Compose version reads it; used where the
     * Compose version cannot be seen (IDE, `kmpResourcesCheck`). Ignored files count, as Compose reads them too.
     */
    public fun hasBcpFolders(files: List<ModuleXmlFile>): Boolean =
        files.any { it.directory.substringAfterLast('/').startsWith(ResourcePlatform.BCP_FOLDER_PREFIX) }

    /**
     * The source set a module keeps its resources in: the one whose `values*` directories contain the most XML files
     * (ties: alphabetically first). Without existing files, Kotlin Multiplatform modules use `androidMain` for Android
     * resources: always when [kmpAndroidLibrary] is set, otherwise when an `androidMain` directory exists and `main`
     * does not. In all other cases the platform default (`commonMain` / `main`) applies.
     *
     * @param sourceSets names of the directories below the module's `src/`.
     * @param xmlFileCounts number of XML files in the `values*` directories of [platform], by source set.
     * @param kmpAndroidLibrary whether the module applies `com.android.kotlin.multiplatform.library`.
     */
    public fun chooseSourceSet(
        platform: ResourcePlatform,
        sourceSets: Collection<String>,
        xmlFileCounts: Map<String, Int>,
        kmpAndroidLibrary: Boolean = false,
    ): String {
        xmlFileCounts.entries.filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .firstOrNull()?.let { return it.key }
        val androidMain = kmpAndroidLibrary || ("androidMain" in sourceSets && "main" !in sourceSets)
        return if (platform == ResourcePlatform.ANDROID && androidMain) "androidMain" else platform.defaultSourceSet
    }

    /** Number of [files] per source set, derived from their paths (`src/<sourceSet>/…`). */
    public fun xmlFileCounts(files: List<ModuleXmlFile>): Map<String, Int> =
        files.groupingBy { it.path.removePrefix("src/").substringBefore('/') }.eachCount()

    /** Names of planned elements that also exist (same type) in one of [ignoredFiles]. */
    private fun duplicatesWithIgnored(planned: List<XmlResourceElement>, ignoredFiles: List<ModuleXmlFile>, platform: ResourcePlatform): List<String> {
        if (ignoredFiles.isEmpty()) return emptyList()
        val ignoredKeys = ignoredFiles.flatMap { file ->
            try {
                ResourceXml.read(file.text, platform).elements
            } catch (_: RuntimeException) {
                emptyList()
            }
        }.map { it.type to it.name.replace('.', '_') }.toSet()
        return planned.filter { (it.type to it.name.replace('.', '_')) in ignoredKeys }.map { it.name }.sorted()
    }
}
