# KMP Resources

**One string catalog for every module of your Kotlin Multiplatform or Android project.**

KMP Resources keeps all strings, plurals and string arrays of a multi-module project in a single YAML file in the
project root, `kmp-resources.yml`. Every entry lists the Gradle modules it belongs to. A Gradle settings plugin
generates the ordinary `strings.xml` files of each module from it, and an IntelliJ IDEA / Android Studio plugin is
the editor: a searchable table, an edit dialog with live validation, and a safe rename that updates every
`Res.string.*` reference and import.

![The catalog table in Android Studio, showing entries of several modules with all translations side by side](assets/screenshots/catalog-table.png)

## The idea in one picture

```text
kmp-resources.yml                         (single source of truth, edited in the IDE)
        │
        │  ./gradlew kmpResourcesSync     (or automatically before every build)
        ▼
:feature:auth      src/commonMain/composeResources/values/strings.xml
                   src/commonMain/composeResources/values-de/strings.xml
:feature:settings  src/commonMain/composeResources/values/strings.xml
:app               src/main/res/values/strings.xml
                   src/main/res/values-de-rDE/strings.xml
```

The generated files are plain resource XML. Compose Multiplatform and the Android Gradle Plugin process them exactly
as before, so `Res.string.save`, `stringResource(…)` and `R.string.save` keep working. KMP Resources does not replace
Compose Multiplatform resources or Android resources – it builds on them.

## What you get

**One place for all texts**
:   All modules and all locales in one table. Shared texts (`Save`, `Cancel`) are one entry used by many modules
    instead of a copy per module.

**Safe changes**
:   Renaming a key in the IDE renames every `Res.*` reference and import in the affected modules, in one undoable
    step. Changing the modules of an entry regenerates only those modules.

**Checks that span modules**
:   Missing translations, mismatching format arguments (`%1$s` vs `%d`), missing plural forms, the same name with
    different texts in different modules, and identical texts under different names are reported – in the IDE and in
    `./gradlew kmpResourcesCheck` for CI. See [Validation](catalog/validation.md).

**No lock-in, no data loss**
:   The output is normal resource XML that you keep in Git. Existing `strings.xml` files are imported with a
    verified import that only applies when regenerating reproduces every original file. Gradle backs files up before
    it replaces them (in the IDE, undo restores them), and generated files that were edited by hand are never overwritten silently.

**Works with translators and platforms**
:   Export the catalog as XLIFF 1.2 for Crowdin, Lokalise, Phrase, Weblate or an agency, and import the translations
    back with a dry run and a report ([Translation platforms](translation.md)).

**Coexists with other tools**
:   Resource files written by other tools can be excluded with a `.kmpresourcesignore` file
    ([Ignoring files](ignore-files.md)).

## When it fits – and when it does not

KMP Resources pays off when **several modules have string resources**: feature-modularized Android apps, Kotlin
Multiplatform projects with Compose Multiplatform resources, or a mix of both. The more modules and locales, the
more it helps.

It is probably not worth it when:

- your app has a single module with a handful of strings – Compose resources plus the Android Studio Translations
  Editor are enough;
- a translation management platform (Crowdin, Lokalise, Phrase, Tolgee, …) is already the master of your texts and
  you do not need module assignment or code refactoring. The two can be combined, but you have to decide which side
  is the master (see [FAQ](faq.md#can-i-use-it-together-with-crowdin-lokalise-phrase-or-tolgee)).

## Components

| Component | What it does | Where it runs |
|---|---|---|
| Gradle settings plugin `dev.rob-does.kmp-resources` | Parses and validates the catalog, generates the XML of every module, imports existing XML, checks in CI | Gradle 8.8+ |
| IDE plugin *KMP Resources* | Catalog table and editor, rename, navigation, quick documentation, inspections | IntelliJ IDEA / Android Studio |
| `core` library | Shared catalog model, YAML parser/writer, validator and generator used by both | – |

Both plugins read the same catalog and the same `.kmpresourcesignore`, so the IDE and the build always agree.

## Next steps

- [Getting started](getting-started.md) – set up a new project or import an existing one in a few minutes.
- [Migrating from v1](migration-from-v1.md) – if you used the KMP Resources table editor before.
- [YAML format](catalog/format.md) – the complete catalog reference.

!!! note "Feedback"
    Feedback and bug reports are very welcome in the
    [issue tracker](https://github.com/robdoes-dev/kmp-resources/issues).
