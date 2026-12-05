package dev.robdoes.kmpresources.catalog.importer

/**
 * The key figures of `build/kmpResources/import-report.md`, written by the dry run of `kmpResourcesImport`.
 *
 * @property files number of resource files that the import takes over.
 * @property modules number of modules with resource files.
 * @property entries number of catalog entries.
 * @property clashes same name with different texts, kept as separate entries.
 * @property duplicates groups of different names with the same text.
 * @property blocking problems that stop the import from being applied.
 * @property safe whether the report confirms that regenerating reproduces every original file.
 */
internal data class ImportReportSummary(
    val files: Int,
    val modules: Int,
    val entries: Int,
    val clashes: Int,
    val duplicates: Int,
    val blocking: Int,
    val safe: Boolean,
) {
    /** Whether the import may be applied. */
    val canApply: Boolean get() = blocking == 0 && safe

    companion object {
        private val FILES = Regex("""^- Files read: (\d+) in (\d+) module""", RegexOption.MULTILINE)
        private val ENTRIES = Regex("""^- Entries: (\d+)""", RegexOption.MULTILINE)

        /** Reads the figures from [report]; `null` if it is not an import report. */
        fun parse(report: String): ImportReportSummary? {
            val files = FILES.find(report) ?: return null
            val entries = ENTRIES.find(report) ?: return null
            return ImportReportSummary(
                files = files.groupValues[1].toInt(),
                modules = files.groupValues[2].toInt(),
                entries = entries.groupValues[1].toInt(),
                clashes = sectionCount(report, "Name clashes"),
                duplicates = sectionCount(report, "Duplicate values"),
                blocking = sectionCount(report, "Blocking"),
                safe = report.lineSequence().any { it.startsWith("✔ Safe to apply") },
            )
        }

        /** Count in the heading `## <title> … (<count>)`; 0 when the section is missing. */
        private fun sectionCount(report: String, title: String): Int =
            Regex("""^## ${Regex.escape(title)}.*\((\d+)\)\s*$""", RegexOption.MULTILINE).find(report)?.groupValues?.get(1)?.toInt() ?: 0
    }
}
