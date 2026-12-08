# File layout

A small catalog lives in one file. Large catalogs – many entries or many locales – can be split into one file per
locale, so translators (or translation tools) work on a file that contains only their language, and diffs stay
readable.

## Inline and split

=== "Inline"

    Everything in the base file; each entry contains the values of all locales.

    ```text
    kmp-resources.yml
    ```

=== "Split"

    The base file contains the metadata of every entry and the **default-locale** values. Every other locale has its
    own file next to it, named `<base name>.<locale>.yml`:

    ```text
    kmp-resources.yml
    kmp-resources.de.yml
    kmp-resources.fr-FR.yml
    ```

    ```yaml title="kmp-resources.de.yml"
    # KMP Resources – translations for 'de'. Edit via the KMP Resources IDE plugin; keys are defined in kmp-resources.yml.
    strings:
      generic_save: "Speichern"
      ":feature:timer/remaining":
        one: "Noch %d Minute"
        other: "Noch %d Minuten"
    ```

    Rules for locale files:

    - the only allowed root field is `strings`, mapping entry ids to values of the entry's type;
    - every id must exist in the base file;
    - the locale must be declared in `locales:` of the base file, and the default locale must stay in the base file;
    - a value may not appear both in the base file and in the locale file;
    - files for every non-default locale are written even when they are still empty, so there is a place to add
      translations.

Both layouts describe exactly the same catalog. Generated resources do not depend on the layout.

## Choosing the layout

The layout is a team setting in the catalog:

```yaml
settings:
  layout: auto        # inline | split | auto
  splitThreshold:
    maxEntries: 500
    maxLocales: 4
```

A catalog fits one file while it has **at most** `maxEntries` entries and **at most** `maxLocales` locales (the
default locale counts). With the defaults, 500 entries and 4 locales still fit one file; the 501st entry or a fifth
locale exceeds the threshold.

| `layout` | Behaviour |
|---|---|
| `inline` | Always one file. Above the threshold, the validator recommends splitting (`split-recommended`). |
| `split` | Always one file per non-default locale. No recommendation. |
| `auto` (default) | A **new** catalog starts with one file if it fits the threshold, otherwise with one file per locale. An **existing** catalog keeps the layout it is stored in; the validator recommends the other layout when it fits better (`split-recommended` above the threshold, `merge-recommended` within it). |

The layout is applied whenever the catalog is written – by the IDE after an edit, or by the import. With `auto`, an
edit never creates or deletes locale files just because the catalog crossed the threshold: such a switch would turn a
one-line change into a diff over several files. The warning names the command that switches:

```text
warning: The catalog has 501 keys and 3 locales (split threshold: at most 500 keys and 4 locales per file);
one file per locale is recommended. Run './gradlew kmpResourcesSplit' to split it
```

A catalog counts as new when its base file does not exist yet, for example on the first `kmpResourcesImport --apply`.
An import with `--overwrite-catalog` replaces an existing catalog and keeps its layout.

## Switching explicitly

```bash
./gradlew kmpResourcesSplit   # one file per locale, sets layout: split
./gradlew kmpResourcesMerge   # everything back into the base file, sets layout: inline
```

Both tasks rewrite the catalog files in place, store the chosen layout in `settings.layout` (so the IDE keeps it)
and remove locale files that are no longer used. This is the only way the layout of an existing catalog changes. The
IDE has no action for it; run the task from the terminal or the Gradle tool window. The catalog content does not change and no resources are
regenerated.

## Custom file name

The base name follows the configured catalog file: with `kmpResources { catalogFile = file("texts.yml") }` the locale
files are called `texts.de-DE.yml`. Configure the same path in the IDE (*Settings → Tools → KMP Resources → Catalog
file*).
