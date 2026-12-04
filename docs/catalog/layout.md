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
    kmp-resources.de-DE.yml
    kmp-resources.fr-FR.yml
    ```

    ```yaml title="kmp-resources.de-DE.yml"
    # KMP Resources – translations for 'de-DE'. Edit via the KMP Resources IDE plugin; keys are defined in kmp-resources.yml.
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

| `layout` | Behaviour |
|---|---|
| `inline` | Always one file. If the catalog exceeds the threshold, the validator suggests splitting (`split-recommended`). |
| `split` | Always one file per non-default locale. |
| `auto` (default) | One file while the catalog has at most `maxEntries` entries and at most `maxLocales` locales; above that, one file per locale. |

The layout is applied whenever the catalog is written – by the IDE after an edit, or by the import. With `auto`,
the switch to split files happens automatically on the first save after the threshold is exceeded; files that are no
longer needed are deleted.

## Switching explicitly

```bash
./gradlew kmpResourcesSplit   # one file per locale, sets layout: split
./gradlew kmpResourcesMerge   # everything back into the base file, sets layout: inline
```

Both tasks rewrite the catalog files in place, store the chosen layout in `settings.layout` (so the IDE keeps it)
and remove locale files that are no longer used. The catalog content does not change and no resources are
regenerated.

## Custom file name

The base name follows the configured catalog file: with `kmpResources { catalogFile = file("texts.yml") }` the locale
files are called `texts.de-DE.yml`. Configure the same path in the IDE (*Settings → Tools → KMP Resources → Catalog
file*).
