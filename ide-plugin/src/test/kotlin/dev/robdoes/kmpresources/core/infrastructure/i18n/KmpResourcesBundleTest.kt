package dev.robdoes.kmpresources.core.infrastructure.i18n

import com.intellij.testFramework.fixtures.BasePlatformTestCase

internal class KmpResourcesBundleTest : BasePlatformTestCase() {

    fun testMessageReturnsCorrectStringForValidKey() {
        assertEquals("Catalog", KmpResourcesBundle.message("catalog.tab.title"))
    }

    fun testMessageFormatsParametersCorrectly() {
        // catalog.count={0} of {1} entries
        assertEquals("3 of 10 entries", KmpResourcesBundle.message("catalog.count", 3, 10))
    }
}
