package dev.robdoes.kmpresources.ide.linter

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Negative tests for [KmpFormatInspection]: calls that are correct on their platform must not be flagged.
 *
 * The expectations are derived from the platform format rules, not from the inspection's implementation:
 * - Android (`R.string.*`) uses `java.util.Formatter`: `%1$.2f`, `%2$d`, `%s`, ... each consume an argument;
 *   `%%` (literal percent) and `%n` (line separator) consume none. The required argument count is the
 *   highest explicit index, or the number of sequential specifiers.
 * - Compose Multiplatform (`Res.string.*`) replaces only `%<n>$s` and `%<n>$d`. Every other specifier stays
 *   literal in the output and therefore requires no argument at runtime.
 *
 * Each platform has a positive control that proves the inspection is active for that call shape.
 */
internal class KmpFormatInspectionNegativeTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(KmpFormatInspection::class.java)

        myFixture.addFileToProject(
            "app/src/main/res/values/strings.xml",
            """
            <resources>
                <string name="price">Total: %1${'$'}.2f €</string>
                <string name="name_and_count">%1${'$'}s und %2${'$'}d</string>
                <string name="two_sequential">%s und %s</string>
                <string name="percent_and_newline">100%% sicher%nzweite Zeile</string>
                <string name="count_with_percent">%1${'$'}d%% erledigt%n</string>
            </resources>
            """.trimIndent(),
        )
        myFixture.addFileToProject(
            "composeResources/values/strings.xml",
            """
            <resources>
                <string name="greeting">Hello %1${'$'}s</string>
                <string name="greeting_and_count">Hello %1${'$'}s, you have %2${'$'}d tasks</string>
                <string name="float_price">Total: %1${'$'}.2f</string>
                <string name="compose_percent">100%% done</string>
            </resources>
            """.trimIndent(),
        )
    }

    /** Stub declarations for the Android and Compose call shapes; only the call structure matters. */
    private val stubs = """
        package dev.robdoes.ui

        object R {
            object string {
                const val price = 1
                const val name_and_count = 2
                const val two_sequential = 3
                const val percent_and_newline = 4
                const val count_with_percent = 5
            }
        }
        class Context {
            fun getString(resId: Int, vararg formatArgs: Any): String = ""
        }
        fun stringResource(id: Int, vararg formatArgs: Any): String = ""

        class StringResource(val key: String)
        object Res {
            object string {
                val greeting = StringResource("greeting")
                val greeting_and_count = StringResource("greeting_and_count")
                val float_price = StringResource("float_price")
                val compose_percent = StringResource("compose_percent")
            }
        }
        fun stringResource(resource: StringResource, vararg formatArgs: Any): String = ""
        suspend fun getString(resource: StringResource, vararg formatArgs: Any): String = ""
    """.trimIndent()

    /** Highlights [body] (appended after the stubs) and returns the inspection's problem descriptions. */
    private fun problemsIn(body: String): List<String> {
        myFixture.configureByText("Screen.kt", stubs + "\n\n" + body.trimIndent())
        return myFixture.doHighlighting()
            .mapNotNull { it.description }
            .filter { it.startsWith("KMP Resource:") }
    }

    // ---------------------------------------------------------------- Android

    /** Fact: java.util.Formatter `%1$.2f` consumes exactly one argument (highest explicit index = 1). */
    fun testAndroidFloatWithPrecisionAndOneArgumentIsNotFlagged() {
        val problems = problemsIn(
            """
            fun ui(context: Context) {
                stringResource(R.string.price, 9.99)
                context.getString(R.string.price, 9.99)
            }
            """,
        )
        assertEquals("Total: %1\$.2f € takes one argument on Android", emptyList<String>(), problems)
    }

    /** Fact: required count = highest explicit index; `%1$s und %2$d` needs two arguments. */
    fun testAndroidTwoIndexedArgumentsWithTwoArgumentsIsNotFlagged() {
        val problems = problemsIn(
            """
            fun ui(context: Context) {
                stringResource(R.string.name_and_count, "Ada", 3)
                context.getString(R.string.name_and_count, "Ada", 3)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Positive control (Android, stringResource): `%1$s und %2$d` with one argument is one too few. */
    fun testAndroidStringResourceWithTooFewArgumentsIsFlagged() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(R.string.name_and_count, "Ada")
            }
            """,
        )
        assertEquals("the inspection must be active for R.string via stringResource", 1, problems.size)
    }

    /** Positive control (Android, Context.getString): `%1$s und %2$d` with one argument is one too few. */
    fun testAndroidContextGetStringWithTooFewArgumentsIsFlagged() {
        val problems = problemsIn(
            """
            fun ui(context: Context) {
                context.getString(R.string.name_and_count, "Ada")
            }
            """,
        )
        assertEquals("the inspection must be active for R.string via context.getString", 1, problems.size)
    }

    /** Fact: without explicit indices the count is the number of sequential specifiers; `%s und %s` needs two. */
    fun testAndroidSequentialSpecifiersAreCounted() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(R.string.two_sequential, "a", "b")
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: `%%` and `%n` take no argument; a text with only those needs zero arguments. */
    fun testAndroidPercentAndNewlineNeedNoArgument() {
        val problems = problemsIn(
            """
            fun ui(context: Context) {
                stringResource(R.string.percent_and_newline)
                context.getString(R.string.percent_and_newline)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: `%%` and `%n` count zero, so `%1$d%% erledigt%n` needs exactly one argument. */
    fun testAndroidPercentAndNewlineDoNotAddToIndexedCount() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(R.string.count_with_percent, 42)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: with the spread operator the argument count is unknown at the call site, so nothing can be claimed. */
    fun testAndroidSpreadArgumentsAreNotFlagged() {
        val problems = problemsIn(
            """
            fun ui(context: Context, args: Array<Any>) {
                stringResource(R.string.name_and_count, *args)
                context.getString(R.string.name_and_count, *args)
                context.getString(R.string.price, *args)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    // ---------------------------------------------------------------- Compose Multiplatform

    /** Fact: Compose replaces `%1$s`; one argument for `Hello %1$s` is correct. */
    fun testComposeIndexedStringWithOneArgumentIsNotFlagged() {
        val problems = problemsIn(
            """
            suspend fun ui() {
                stringResource(Res.string.greeting, "Ada")
                getString(Res.string.greeting, "Ada")
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Positive control (Compose, stringResource): `%1$s ... %2$d` with one argument is one too few. */
    fun testComposeStringResourceWithTooFewArgumentsIsFlagged() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(Res.string.greeting_and_count, "Ada")
            }
            """,
        )
        assertEquals("the inspection must be active for Res.string via stringResource", 1, problems.size)
    }

    /** Positive control (Compose, suspend getString): `%1$s ... %2$d` with one argument is one too few. */
    fun testComposeGetStringWithTooFewArgumentsIsFlagged() {
        val problems = problemsIn(
            """
            suspend fun ui() {
                getString(Res.string.greeting_and_count, "Ada")
            }
            """,
        )
        assertEquals("the inspection must be active for Res.string via getString", 1, problems.size)
    }

    /**
     * Fact: Compose does not replace `%1$.2f`; it stays literal and needs no argument at runtime.
     * A call with one argument is therefore not missing anything, and a call without arguments is
     * not missing one either. The inspection must stay silent for both.
     *
     * Note: the unsupported specifier itself deserves a warning, but that belongs to the catalog
     * validator, not to this argument-count inspection.
     */
    fun testComposeUnsupportedFloatSpecifierIsNotReportedAsMissingArgument() {
        val problems = problemsIn(
            """
            suspend fun ui() {
                stringResource(Res.string.float_price, 9.99)
                getString(Res.string.float_price, 9.99)
                stringResource(Res.string.float_price)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: Compose leaves `%%` literal (it replaces only `%<n>$s`/`%<n>$d`), so `100%% done` needs no argument. */
    fun testComposePercentNeedsNoArgument() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(Res.string.compose_percent)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: with the spread operator the argument count is unknown at the call site. */
    fun testComposeSpreadArgumentsAreNotFlagged() {
        val problems = problemsIn(
            """
            suspend fun ui(args: Array<Any>) {
                stringResource(Res.string.greeting_and_count, *args)
                getString(Res.string.greeting_and_count, *args)
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /**
     * Fact: the Compose API is `stringResource(resource: StringResource, vararg formatArgs: Any)`; a named
     * call passes the arguments as an array to `formatArgs`, so the count at the call site is not the number
     * of value arguments. The correct call with two values must not be flagged.
     */
    fun testComposeNamedArgumentsAreNotFlagged() {
        val problems = problemsIn(
            """
            suspend fun ui() {
                stringResource(resource = Res.string.greeting_and_count, formatArgs = *arrayOf("Ada", 3))
                getString(resource = Res.string.greeting_and_count, formatArgs = *arrayOf("Ada", 3))
                stringResource(resource = Res.string.greeting_and_count, formatArgs = arrayOf("Ada", 3))
            }
            """,
        )
        assertEquals(emptyList<String>(), problems)
    }

    /** Fact: a named `resource` is still the resource; a spread `formatArgs` has unknown count. Only the call without any argument is wrong. */
    fun testComposeNamedResourceIsResolvedAndSpreadFormArgsAreNotFlagged() {
        val problems = problemsIn(
            """
            fun ui() {
                stringResource(resource = Res.string.greeting)
                stringResource(Res.string.greeting, formatArgs = *arrayOf("Ada"))
            }
            """,
        )
        // `stringResource(resource = Res.string.greeting)` lacks an argument, so exactly one problem is correct.
        assertEquals(1, problems.size)
    }
}
