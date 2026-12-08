# <img src="assets/pluginIcon.svg" width="36" align="center" alt="KMP Resources icon" /> KMP Resources

[![CI](https://img.shields.io/github/actions/workflow/status/robdoes-dev/kmp-resources/ci.yml?branch=main&label=CI)](https://github.com/robdoes-dev/kmp-resources/actions/workflows/ci.yml)
[![JetBrains Marketplace](https://img.shields.io/jetbrains/plugin/v/31018.svg?label=Marketplace)](https://plugins.jetbrains.com/plugin/31018)
[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/dev.rob-does.kmp-resources?label=Plugin%20Portal)](https://plugins.gradle.org/plugin/dev.rob-does.kmp-resources)
[![Downloads](https://img.shields.io/jetbrains/plugin/d/31018.svg)](https://plugins.jetbrains.com/plugin/31018)
[![Docs](https://img.shields.io/badge/docs-GitHub%20Pages-7F52FF.svg)](https://robdoes-dev.github.io/kmp-resources/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

**One string catalog for every module of your Kotlin Multiplatform or Android project.**

KMP Resources keeps all strings, plurals and string arrays of a multi-module project in a single YAML catalog,
`kmp-resources.yml`. A Gradle settings plugin generates the normal `strings.xml` of every module from it, and the
IntelliJ IDEA / Android Studio plugin is the editor – with a searchable table, live validation and a safe rename of
all `Res.string.*` references.

![The catalog table in Android Studio](docs/assets/screenshots/catalog-table.png)

## Why

- **One place for all texts** – every module and every locale in one table; shared texts are one entry used by many
  modules instead of copies.
- **Safe changes** – rename a key and all references and imports follow, in one undoable step; changing an entry's
  modules regenerates exactly those modules.
- **Checks across modules** – missing translations, mismatching format arguments, missing plural forms, name clashes
  and duplicate texts, in the IDE and in `./gradlew kmpResourcesCheck` for CI.
- **Translation platforms** – export the catalog as XLIFF 1.2 for Crowdin, Lokalise or an agency and import the
  translations back with a report; source text and unfinished targets never land in the catalog.
- **No lock-in** – the output is plain Compose Multiplatform / Android resource XML. Existing files are imported with a
  verified import, backed up, and never overwritten silently.

## Quick start

```kotlin
// settings.gradle.kts
plugins {
    id("dev.rob-does.kmp-resources") version "2.1.0"
}
```

The snippet uses the version this README belongs to; newer versions are listed on the [Gradle Plugin Portal](https://plugins.gradle.org/plugin/dev.rob-does.kmp-resources).

```bash
./gradlew kmpResourcesImport --default-locale=en-US          # dry run: report only
./gradlew kmpResourcesImport --default-locale=en-US --apply  # create the catalog from your strings.xml files
./gradlew kmpResourcesSync                                   # generate resources and Res accessors
```

Then install **KMP Resources** from the JetBrains Marketplace and open the *KMP Resources* tool window.

👉 **[Read the documentation](https://robdoes-dev.github.io/kmp-resources/)** – getting started, the catalog format,
Gradle tasks, IDE features and the [migration guide from v1](docs/migration-from-v1.md).

> **Version 2.0** replaces the XML table editor of 1.x with the catalog workflow – see the migration guide.

## Repository layout

| Module | Content |
|---|---|
| [`core`](core) | Catalog model, YAML parser/writer, validator, generator and importer – shared by both plugins |
| [`gradle-plugin`](gradle-plugin) | Settings plugin `dev.rob-does.kmp-resources` |
| [`ide-plugin`](ide-plugin) | IntelliJ IDEA / Android Studio plugin |
| [`docs`](docs) | Documentation (MkDocs, published to GitHub Pages) |

Build everything with `./gradlew check buildPlugin`. Preview the docs with
`pip install -r docs/requirements.txt && mkdocs serve`.

## Contributing

Contributions are welcome – please read the [contributing guide](CONTRIBUTING.md) and the
[code of conduct](CODE_OF_CONDUCT.md) first, and open an issue for bugs or ideas.

## License

Apache License 2.0 – see [LICENSE](LICENSE).
