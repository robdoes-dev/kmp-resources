package dev.robdoes.kmpresources.catalog.importer

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

internal class ImportReportSummaryTest {

    // Shape of the report written by ImportKmpResourcesTask.renderReport.
    private val safeReport = """
        # KMP Resources import report

        - Files read: 69 in 35 module(s)
        - Entries: 1829 (82 shared by several modules)
        - Locales: en, de (default en)

        ## Name clashes – same name, different texts; kept as separate entries, resolve them in the IDE (9)
        - 'a': :x/a, :y/a

        ## Duplicate values – different names, same text; candidates for merging in the IDE (193)
        - a, b = "x"

        ✔ Safe to apply: regenerating from the catalog reproduces every original file.
    """.trimIndent()

    @Test
    fun `reads the figures of a safe report`() {
        assertEquals(
            ImportReportSummary(files = 69, modules = 35, entries = 1829, clashes = 9, duplicates = 193, blocking = 0, safe = true),
            ImportReportSummary.parse(safeReport),
        )
    }

    @Test
    fun `blocking problems prevent applying`() {
        val report = safeReport.replace("✔ Safe to apply", "") +
            "\n## Blocking – the import cannot be applied until these are fixed (2)\n- one\n- two\n"
        val summary = ImportReportSummary.parse(report)!!
        assertEquals(2, summary.blocking)
        assertFalse(summary.canApply)
    }

    @Test
    fun `other text is not a report`() {
        assertNull(ImportReportSummary.parse("BUILD FAILED"))
    }
}
