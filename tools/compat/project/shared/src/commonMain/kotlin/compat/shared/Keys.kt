package compat.shared

import compat.shared.res.Res
import compat.shared.res.apostrophe
import compat.shared.res.brand
import compat.shared.res.greeting
import compat.shared.res.lint_ignored
import compat.shared.res.minutes
import compat.shared.res.of_count
import compat.shared.res.percent
import compat.shared.res.quotes
import compat.shared.res.starts_with_at
import compat.shared.res.weekdays
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringArrayResource
import org.jetbrains.compose.resources.StringResource

/**
 * Every string generated from the catalog. Compiling this module proves that the Compose accessors were generated
 * for this module.
 */
val allStrings: List<StringResource> = listOf(
    Res.string.apostrophe,
    Res.string.brand,
    Res.string.greeting,
    Res.string.lint_ignored,
    Res.string.of_count,
    Res.string.percent,
    Res.string.quotes,
    Res.string.starts_with_at,
)

/** The plural generated from the catalog. */
val minutesPlural: PluralStringResource = Res.plurals.minutes

/** The string array generated from the catalog. */
val weekdaysArray: StringArrayResource = Res.array.weekdays
