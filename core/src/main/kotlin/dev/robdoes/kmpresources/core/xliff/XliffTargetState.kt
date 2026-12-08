package dev.robdoes.kmpresources.core.xliff

/**
 * How [XliffImporter] treats the `<target>` of a unit, derived from the XLIFF 1.2 `state` attribute of `<target>` and
 * the `approved` attribute of `<trans-unit>`.
 *
 * The values are mapped by their definitions in the XLIFF 1.2 specification
 * (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#state, OASIS Standard, 1 February 2008). The spec
 * describes `state` as "The status of a particular translation in a `<target>` or `<bin-target>` element." with the
 * default value "Undefined."; user-defined values "must start with an "x-" prefix".
 *
 * | state | spec definition | treatment |
 * |---|---|---|
 * | `new` | "Indicates that the item is new. For example, translation units that were not in a previous version of the document." | [NOT_TRANSLATED] |
 * | `needs-translation` | "Indicates that the item needs to be translated." | [NOT_TRANSLATED] |
 * | `needs-l10n` | "Indicates both text and non-textual information needs adaptation." | [NOT_TRANSLATED] |
 * | `needs-review-translation` | "Indicates that only the text of the item needs to be reviewed." | [NEEDS_REVIEW] |
 * | `needs-review-l10n` | "Indicates both text and non-textual information needs review." | [NEEDS_REVIEW] |
 * | `needs-adaptation` | "Indicates only non-textual information needs adaptation." | [UNCONFIRMED] |
 * | `needs-review-adaptation` | "Indicates only non-textual information needs review." | [UNCONFIRMED] |
 * | `translated` | "Indicates that the item has been translated." | [CONFIRMED] |
 * | `final` | "Indicates the terminating state." | [CONFIRMED] |
 * | `signed-off` | "Indicates that changes are reviewed and approved." | [CONFIRMED] |
 * | missing, `x-…` or any other value | no definition | [UNCONFIRMED] |
 *
 * `needs-l10n` says the *text* still needs adaptation, so the target is not a usable translation yet; the two
 * `needs-review-…` values that include the text say it exists but is unreviewed. `needs-adaptation` and
 * `needs-review-adaptation` concern only non-textual information, so the text counts.
 *
 * `approved="yes"` (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#approved: "Indicates whether a
 * translation is final or has passed its final review.") makes a unit [CONFIRMED] whatever its state. Crowdin
 * documents `approved="yes"` as equal to `state="final"` (https://store.crowdin.com/xliff), and translate-toolkit
 * 3.21.2 (`xliffunit.get_state_n`) raises an approved unit to at least "translated".
 */
internal enum class XliffTargetState {
    /** The text is not translated yet; the target is treated like an empty one. */
    NOT_TRANSLATED,

    /** The text is translated but not reviewed; imported and reported. */
    NEEDS_REVIEW,

    /** No state says whether the text is translated; imported unless the target equals the source. */
    UNCONFIRMED,

    /** The text is translated (or approved); imported, also when it equals the source. */
    CONFIRMED,
    ;

    internal companion object {
        private val BY_STATE = mapOf(
            "new" to NOT_TRANSLATED,
            "needs-translation" to NOT_TRANSLATED,
            "needs-l10n" to NOT_TRANSLATED,
            "needs-review-translation" to NEEDS_REVIEW,
            "needs-review-l10n" to NEEDS_REVIEW,
            "translated" to CONFIRMED,
            "final" to CONFIRMED,
            "signed-off" to CONFIRMED,
        )

        /** The treatment of [unit]'s target; see the class documentation. */
        fun of(unit: XliffUnit): XliffTargetState =
            if (unit.approved) CONFIRMED else BY_STATE[unit.state] ?: UNCONFIRMED
    }
}
