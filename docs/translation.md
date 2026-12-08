# Translation platforms and agencies (XLIFF)

`kmpResourcesExport` writes the catalog as XLIFF 1.2 files, and `kmpResourcesTranslationImport` reads the translated
files back into the catalog. XLIFF 1.2 is the version that Crowdin, Lokalise, Phrase, Weblate, memoQ and Trados all
read and write. CI checks the format against [translate-toolkit](https://github.com/translate/translate) 3.21.2, the
library behind Weblate and Pootle: it must read every unit, plural group, note and `translate="no"`, and the files it
writes must import unchanged.

Existing translations are exported with `approved="yes"`, so tools do not show them as fuzzy. Use the XLIFF files
directly: converting them to gettext PO and back (`xliff2po` / `po2xliff`) is not supported, because those converters
merge plural forms with the same source text and drop the ids the import needs.

```bash
./gradlew kmpResourcesExport --locale=de                               # → build/kmpResources/xliff/de.xlf
./gradlew kmpResourcesTranslationImport --file=de.xlf                  # dry run: report only
./gradlew kmpResourcesTranslationImport --file=de.xlf --apply          # write the catalog
```

## Export

| Option | Description |
|---|---|
| `--locale=<tag>` | Locale to export. Repeat it (or separate with commas) for several. Default: every locale except the default locale. |
| `--output=<path>` | Output directory, or the `.xlf` file if exactly one file is written. Relative paths start at the root project. Default: `build/kmpResources/xliff/`. |
| `--untranslated-only` | Only entries that still need work: no translation, a plural without a form the language needs, or an array with fewer items than the default locale. |
| `--source-template` | Also write `<default locale>.xlf` with the source texts and no `target-language`, for tools that want a source file (see [Crowdin](#crowdin)). |

Every file is one `<file>` with `source-language` = the catalog's default locale and `target-language` = the exported
locale. The export only reads the catalog.

### What the file looks like

```xml
<trans-unit id=":feature:auth/greeting" resname=":feature:auth/greeting" xml:space="preserve">
  <source>Hello %1$s</source>
  <target state="needs-translation"></target>
  <note>Shown after login</note>
</trans-unit>
<group id="items" resname="items" restype="x-gettext-plurals">
  <trans-unit id="items[one]" resname="items[one]" xml:space="preserve">
    <source>%1$d item</source>
    <target state="translated">%1$d Element</target>
  </trans-unit>
  <trans-unit id="items[other]" resname="items[other]" xml:space="preserve">
    <source>%1$d items</source>
    <target state="needs-translation"></target>
  </trans-unit>
</group>
```

| Catalog | XLIFF |
|---|---|
| Entry id | `id` and `resname` of the unit. XLIFF 1.2 defines both as free text, so module-qualified ids such as `:feature:auth/save` are used as they are. |
| Default-locale text | `<source>` |
| Existing translation | `<target state="translated">` |
| No translation yet | empty `<target state="needs-translation">`. Weblate treats a `<target>` without `state` as translated, so the state is always set. |
| `context` | `<note>` on every unit of the entry |
| `translatable: false` | the unit is exported with `translate="no"` and without `<target>`, so translators see it but are not asked to translate it |
| Plural | `<group restype="x-gettext-plurals">` with one unit per CLDR category, id `<entry>[<category>]` |
| Array | a group with one unit per item, id `<entry>[<index>]` |

**Plurals.** The group follows the [OASIS XLIFF 1.2 Representation Guide for Gettext
PO](https://docs.oasis-open.org/xliff/v1.2/xliff-profile-po/xliff-profile-po-1.2.html), which Crowdin
([XLIFF format page](https://store.crowdin.com/xliff), "Supports pluralization") and
[Weblate](https://docs.weblate.org/en/latest/formats/xliff.html) read as plurals. The guide numbers the forms
(`1[0]`, `1[1]`); KMP Resources writes the CLDR keyword instead (`items[one]`), so the id does not depend on a
language's plural formula. The export contains the categories the target language uses (Polish: `one`, `few`,
`many`, `other`) plus any form the translation already has. A category the default language does not have gets the
default `other` text as source, like the guide uses `msgid_plural` for extra forms. On import, numeric suffixes
(`items[0]`) are accepted too and mapped to the target language's categories in CLDR order.

**Placeholders and markup stay plain text.** `%1$s`, `%%`, `<b>` and newlines are written as escaped text, not as
`<x/>` or `<ph>` elements, so the text a translator returns is exactly the text that lands in the catalog. Highlighting
placeholders is left to the tool's own placeholder detection. If a tool wraps placeholders in
`<ph>`, `<bpt>`/`<ept>`, `<it>`, `<g>` or `<mrk>`, the import takes their text content (the original code). A target
that contains `<x/>`, `<bx/>` or `<ex/>` cannot be turned back into text; that entry is reported and skipped.

## Import

| Option | Description |
|---|---|
| `--file=<path>` | **Required.** The XLIFF 1.2 file. Relative paths start at the root project. |
| `--apply` | Write the catalog. Without it, only the report is printed and written to `build/kmpResources/translation-import-report.md`. |
| `--add-locale` | Add the file's locale to the catalog if it is not declared yet. Without it, an unknown locale stops the import. |
| `--locale=<tag>` | Use this locale instead of the file's `target-language`, e.g. when the tool writes `de` and the catalog uses `de-DE`. |
| `--accept-identical-ids=<id>,<id>` | Also apply the targets of these ids when they equal their source text without a confirming state (see [Which targets are imported](#which-targets-are-imported)), for texts that really are the same in both languages, such as "OK" or a brand name. Separate ids with commas or repeat the option. |
| `--accept-identical` | Apply *every* target that equals its source text without a confirming state. Prints a warning, and the report says that all identical targets were accepted. Cannot be combined with `--accept-identical-ids`. |

Units are matched by `resname`, or by `id` if there is no `resname` (as Weblate does), so files that a tool rebuilt
with its own ids still match. The report lists:

- **new**, **changed** and **unchanged** translations;
- **needs review** – units whose `state` says the text is translated but not reviewed; imported, check them;
- **target equals source** – the target is the source text and no state confirms it, so the tool probably filled it
  in; not applied unless its id is listed in `--accept-identical-ids` or `--accept-identical` is given;
- **target equals source, accepted** – the identical targets that `--accept-identical-ids` or `--accept-identical`
  let through; they still pass every other check below;
- **unknown ids in `--accept-identical-ids`** – listed ids that match no unit in the file; ignored;
- **unknown ids** – units that match no entry; ignored;
- **source text changed since the export** – the `<source>` differs from the current default-locale text. The
  translation was made for the old text, so it is *not* applied. Export again and let the translator check it;
- **format arguments** that differ from the default locale (the same check as
  [`format-argument-mismatch`](catalog/validation.md)); not applied;
- entries with `translatable: false`, arrays whose items are not all translated, and units with unsupported inline
  codes; not applied.

With `--apply`, everything else is written to the catalog in the layout it is stored in (a split catalog stays split;
a new locale gets its own `kmp-resources.<locale>.yml`). The catalog files are backed up to
`build/kmpResources/backup/translation-import-<timestamp>/` first. The import never changes ids, metadata or the
default locale, and an empty `<target>` never deletes a translation. Plural forms missing in the file are kept from the
catalog; array items missing in the file are taken from the existing translation. Which targets count depends on
their `state`, see below. Run `./gradlew kmpResourcesSync` afterwards to regenerate the XML.

### Which targets are imported

The import reads the `state` attribute of `<target>` and the `approved` attribute of `<trans-unit>` as the
[XLIFF 1.2 specification](https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#state) defines them. An empty
`<target>` never deletes a translation, whatever its state. For a non-empty target:

| `state` | Definition in the XLIFF 1.2 spec | Import |
|---|---|---|
| `new` | "Indicates that the item is new." | not imported, counted as untranslated |
| `needs-translation` | "Indicates that the item needs to be translated." | not imported, counted as untranslated |
| `needs-l10n` | "Indicates both text and non-textual information needs adaptation." | not imported, counted as untranslated |
| `needs-review-translation` | "Indicates that only the text of the item needs to be reviewed." | imported, listed under *needs review* |
| `needs-review-l10n` | "Indicates both text and non-textual information needs review." | imported, listed under *needs review* |
| `needs-adaptation` | "Indicates only non-textual information needs adaptation." | imported, unless the target equals the source |
| `needs-review-adaptation` | "Indicates only non-textual information needs review." | imported, unless the target equals the source |
| `translated` | "Indicates that the item has been translated." | imported, also when the target equals the source |
| `final` | "Indicates the terminating state." | imported, also when the target equals the source |
| `signed-off` | "Indicates that changes are reviewed and approved." | imported, also when the target equals the source |
| no `state`, or a custom `x-…` value | default "Undefined." | imported, unless the target equals the source |
| `approved="yes"` on the `<trans-unit>`, any `state` | "Indicates whether a translation is final or has passed its final review." | imported, also when the target equals the source |

*Target equals source* means the text of `<target>` is exactly the text of `<source>`. Tools fill untranslated units
that way: Crowdin, for example, "fills untranslated strings with source text to avoid exporting empty files" unless
the project is set to skip them ([Crowdin: Export](https://support.crowdin.com/project-settings/export/)). Such a
target is listed under *target equals source* and not applied, so the source text never lands in the catalog as a
translation and the entry keeps showing up as missing. If the texts really are the same (`OK`, a brand name), rerun
with their ids, or confirm the unit in the tool so it is exported as `translated`, `final` or with `approved="yes"`:

```bash
./gradlew kmpResourcesTranslationImport --file=l10n/de.xlf --accept-identical-ids=ok_button,:feature:auth/brand_name --apply
```

An id in `--accept-identical-ids` is the unit key exactly as the file's `resname` (or `id`) carries it: `ok_button`
for an entry of the root module, `:feature:auth/brand_name` for one of a feature module, `items[one]` for one plural
form. The id of a plural or array entry (`items`) covers all of its forms or items. A bare name does not match a
module-qualified id: `brand_name` does not accept `:feature:auth/brand_name`, because several modules can have a
`brand_name`. Only listed units whose target equals the source are affected; all other identical targets stay under
*target equals source*.

`--accept-identical` without ids accepts every identical target, including the ones the tool filled in for strings
nobody translated. Gradle cannot give one option an optional value: a boolean option takes no value and a string
option requires one ([Gradle: Declaring command-line options](https://docs.gradle.org/current/userguide/custom_tasks.html#sec:declaring_task_option)),
so the ids have their own option. A list option is passed as repeated declarations (`--accept-identical-ids=ok_button
--accept-identical-ids=:feature:auth/brand_name`); KMP Resources also splits each value at commas.

The rules apply to every unit on its own, so to every plural form and every array item. A plural form that is not
imported keeps its existing translation; an array item that is not imported is taken from the existing translation,
and an array that then still misses items is reported as incomplete.

Files written by `kmpResourcesExport` round-trip: existing translations are exported as `state="translated"` with
`approved="yes"`, missing ones as an empty target with `state="needs-translation"`. When you edit a file by hand, set
`state="translated"` on the targets you fill in, or remove the `state` attribute; a filled target that still says
`needs-translation` is not imported.

## Crowdin

Export a source file and the existing translations into a directory under version control:

```bash
./gradlew kmpResourcesExport --source-template --output=l10n
# l10n/en.xlf (source), l10n/de.xlf, l10n/fr.xlf, …
```

The source file is named after the catalog's `defaultLocale`; this recipe assumes `defaultLocale: en`. With
`en-US`, use `l10n/en-US.xlf` in `crowdin.yml` and in the commands below.

`crowdin.yml` in the root project:

```yaml
project_id_env: CROWDIN_PROJECT_ID
api_token_env: CROWDIN_PERSONAL_TOKEN
preserve_hierarchy: true
files:
  - source: /l10n/en.xlf
    translation: /l10n/%two_letters_code%.xlf
    # Leave untranslated strings out of the downloaded files instead of filling them with the source text:
    skip_untranslated_strings: true
    # Map Crowdin's language codes to the catalog's locales where they differ:
    languages_mapping:
      two_letters_code:
        pt-BR: pt-BR
        zh-TW: zh-Hant
```

Then, with the [Crowdin CLI](https://crowdin.github.io/crowdin-cli/):

```bash
crowdin upload sources                  # l10n/en.xlf
crowdin upload translations             # existing translations, once
# … translators work in Crowdin …
crowdin download
for f in l10n/*.xlf; do
  [ "$f" = l10n/en.xlf ] || ./gradlew kmpResourcesTranslationImport --file="$f" --apply
done
```

In the Crowdin project settings, turn on **Skip untranslated strings** under *Export*. By default Crowdin "fills
untranslated strings with source text to avoid exporting empty files"; with the option, untranslated strings are left
out of exported XLIFF files ([Crowdin: Export](https://support.crowdin.com/project-settings/export/)).
`skip_untranslated_strings: true` in `crowdin.yml` sets the same export option for this file group when the CLI
downloads it, so the recipe does not depend on the project setting
([Crowdin CLI: Configure export options for each file group](https://crowdin.github.io/crowdin-cli/advanced#configure-export-options-for-each-file-group)).
The import guards against the default anyway: a target that equals its source is only applied when its state confirms it (see
[Which targets are imported](#which-targets-are-imported)), and the report lists the others under *target equals
source*.

Re-export the source file whenever texts were added or changed (`./gradlew kmpResourcesExport --source-template
--output=l10n`, then `crowdin upload sources`). If Crowdin writes a `target-language` that is not a catalog locale
(`pt` for `pt-BR`), fix it in `languages_mapping` or pass `--locale=pt-BR` to the import.

## Agencies and other tools

1. `./gradlew kmpResourcesExport --locale=fr --untranslated-only --output=handoff/fr.xlf` and send the file.
   `--untranslated-only` keeps the order small; leave it out for a full review.
2. The agency translates it in memoQ, Trados, Phrase, Lokalise or similar and returns the XLIFF 1.2 file. Ask them to
   keep the `id`/`resname` attributes and not to edit `<source>`.
3. `./gradlew kmpResourcesTranslationImport --file=handoff/fr.xlf` and read the report. Texts that changed in the
   meantime are listed under *Source text changed since the export*.
4. `./gradlew kmpResourcesTranslationImport --file=handoff/fr.xlf --apply`, then `./gradlew kmpResourcesSync`.

For a language the catalog does not have yet, add `--add-locale` in step 4 (or add the locale to `locales:` first and
export it, so the agency gets a file with every unit).
