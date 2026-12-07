package dev.robdoes.kmpresources.core.validate

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [FormatArgs.signature] for a position that is used more than once: the first use decides the kind, as
 * `java.util.Formatter` formats each use with its own conversion but the caller passes one argument.
 * Found by mutation testing (`./gradlew :core:pitest`).
 */
class FormatArgsSignatureTest {

    @Test
    fun `a position used twice keeps the conversion of its first use`() {
        assertEquals(mapOf(1 to 'd'), FormatArgs.signature("%1\$d of %1\$s"))
        assertEquals(mapOf(1 to 's', 2 to 'f'), FormatArgs.signature("%1\$s %2\$.1f %1\$d"))
    }
}
