# Getting started

This page takes you from zero to a working catalog. There are two ways:

- **[In the IDE](#import-in-the-ide)** – the quickest way for a project that already has `strings.xml` files. The IDE
  adds the Gradle plugin, runs the import as a dry run, shows the report and applies it after you confirm.
- **[With Gradle, step by step](#1-apply-the-gradle-settings-plugin)** – for new projects, for CI, or if you prefer the
  command line. Both ways run the same Gradle task and lead to the same result.

## Import in the IDE

1. **Install the IDE plugin** in IntelliJ IDEA or Android Studio: **Settings → Plugins → Marketplace**, search for
   **KMP Resources**, install and restart (see [Install the IDE plugin](#4-install-the-ide-plugin)).
2. **Open the catalog:** the **KMP Resources** tool window in the bottom bar, or **Tools → KMP Resources → Open KMP
   Resources Catalog**. Without a catalog, the *Catalog* tab offers **Import existing strings.xml files…**. Click it.
3. **Add the Gradle plugin** if the IDE asks for it. The import runs through the Gradle settings plugin; if
   `settings.gradle.kts` does not apply it yet, **Add and Sync** adds it to the `plugins {}` block (same version as
   the IDE plugin, one undoable change) and syncs Gradle. The import continues when the sync is done.

    ![The IDE offers to add the Gradle plugin](assets/screenshots/import-plugin.png)

4. **Choose the language of your `values/` folders**, the folders without a language suffix. The list contains every
   locale Java knows; type to filter by tag (`de`) or name (`austria`), or type any other BCP 47 tag. Below the field
   the IDE lists the translations it found (`values-de` …); their language is known, so they cannot be the default.

    ![Choosing the language of the values/ folders](assets/screenshots/import-locale.png)

5. **Read the preview.** The IDE runs `kmpResourcesImport` as a dry run, which changes nothing, and shows the number
   of entries, files and modules, the name clashes and duplicate values, and the full
   [report](gradle/import.md#the-report). **Apply Import** is disabled while the report lists *Blocking* problems;
   fix them and start again.

    ![The preview of the import](assets/screenshots/import-preview.png)

6. **Apply Import.** The IDE writes `kmp-resources.yml`, backs up every touched file to
   `build/kmpResources/backup/import-<timestamp>/` and regenerates the resource files from the catalog. Their content
   stays the same – the import is only applied if regenerating reproduces every original file. The *Catalog* tab
   then shows all entries.
7. **Clean up over time:** the filters *Name clashes* and *Duplicate values* in the
   [catalog table](ide/catalog-table.md) list what the report found. Nothing in the build depends on it.
8. **Commit** `kmp-resources.yml` together with the taken-over resource files and `settings.gradle.kts`, and
   [add a check to CI](#5-add-a-check-to-ci).

## 1. Apply the Gradle settings plugin

KMP Resources is a **settings plugin**: you apply it once in `settings.gradle.kts`, not in every module.

```kotlin title="settings.gradle.kts"
plugins {
    id("dev.rob-does.kmp-resources") version "2.1.0"
}
```

The snippet uses the version this documentation belongs to; newer versions are listed on the [Gradle Plugin Portal](https://plugins.gradle.org/plugin/dev.rob-does.kmp-resources).

That is all the configuration most projects need. Optional settings:

```kotlin title="settings.gradle.kts"
kmpResources {
    catalogFile = file("kmp-resources.yml")   // default: kmp-resources.yml next to settings.gradle.kts
    generateOnBuild = true                    // default: regenerate before every build
}
```

The plugin detects per module whether it uses **Compose Multiplatform resources** (plugin `org.jetbrains.compose`,
files in `src/<sourceSet>/composeResources/values*`) or **Android resources** (`com.android.application`,
`com.android.library`, `com.android.dynamic-feature`, `com.android.kotlin.multiplatform.library`, files in
`src/<sourceSet>/res/values*`). If both are applied,
Compose wins. Modules that the catalog does not mention are not touched, unless they still contain files generated
by KMP Resources: those are deleted (Gradle keeps a backup) once the last entry of the module has left the catalog.

## 2. Create the catalog

=== "Existing project (import)"

    If your modules already have `strings.xml` files, let KMP Resources import them. Start with a **dry run** – it
    only writes a report and changes nothing:

    ```bash
    ./gradlew kmpResourcesImport --default-locale=en-US
    ```

    `--default-locale` is the language of your unqualified `values/` directories. Read the report in the console
    or in `build/kmpResources/import-report.md`. If it ends with *✔ Safe to apply*, apply the import:

    ```bash
    ./gradlew kmpResourcesImport --default-locale=en-US --apply
    ```

    This writes `kmp-resources.yml`, backs up every touched file to `build/kmpResources/backup/import-<timestamp>/`
    and takes over the existing resource files. The import is only applied if regenerating from the new catalog
    reproduces every original file. Details and all report sections: [Importing existing XML](gradle/import.md).

    The same import with a preview and a confirmation: [Import in the IDE](#import-in-the-ide).

=== "New project"

    Create `kmp-resources.yml` next to `settings.gradle.kts`:

    ```yaml title="kmp-resources.yml"
    schemaVersion: 1
    defaultLocale: en-US
    locales: [en-US, de]
    strings:
      generic_save:
        modules: [":feature:auth", ":feature:settings"]
        values:
          en-US: "Save"
          de: "Speichern"
    ```

    From now on, add and change entries in the IDE. The plugin rewrites the file in its canonical form on the first
    save. The full format is described in [YAML format](catalog/format.md).

## 3. Generate the resources

```bash
./gradlew kmpResourcesSync
```

This regenerates the string resources of every module in the catalog and then runs the Compose accessor generation
(`generateResourceAccessorsFor…` / `generateComposeResClass`), so `Res.string.*` is up to date right away. Limit it to
some modules with `-Pmod=:feature:auth,:feature:settings`.

You rarely need to run it by hand: with `generateOnBuild = true` (default), generation runs before the resource
processing of every build, and the IDE plugin writes the XML of the affected modules itself after each change and
updates the `Res` accessors (see [How the IDE keeps in sync](ide/overview.md#how-the-ide-keeps-in-sync)).

Generated files start with a marker comment:

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by KMP Resources from kmp-resources.yml. Do not edit: edit the catalog via the KMP Resources IDE plugin. kmpres:hash=3f9a1c0d5e7b2a64 -->
<resources>
    <string name="generic_save">Save</string>
</resources>
```

Commit the catalog **and** the generated files. See [Generation](gradle/generation.md) for where files go and how
manual edits are detected. Compose Multiplatform modules can get their XML in the build directory instead, so it is
not committed: [Generating into the build directory](gradle/generation.md#generating-into-the-build-directory).

## 4. Install the IDE plugin

In IntelliJ IDEA or Android Studio: **Settings → Plugins → Marketplace**, search for **KMP Resources**, install and
restart. To install a downloaded build: **Settings → Plugins → ⚙ → Install Plugin from Disk…** and pick the `.zip`.

Open the **KMP Resources** tool window (bottom bar, or **Tools → KMP Resources → Open KMP Resources Catalog**). The
*Catalog* tab shows all entries:

- double-click a row to edit it, click the *Modules* cell to change its modules,
- use the filter to find problems, name clashes, duplicates, missing translations or unused keys,
- press <kbd>Cmd</kbd>+<kbd>B</kbd> / <kbd>Ctrl</kbd>+<kbd>B</kbd> on `Res.string.x` in code to jump to its entry.

Continue with the [IDE overview](ide/overview.md).

## 5. Add a check to CI

```bash
./gradlew kmpResourcesCheck
```

prints one report for the catalog and all modules and fails on errors – for example a generated file that was edited
by hand or is out of date, or a translation with different format arguments. Each module's `check` task also depends
on its own `checkKmpResources`, which runs after the build has regenerated the files. To catch an out-of-date file in
the commit, run `./gradlew kmpResourcesCheck build`: `kmpResourcesCheck` always runs before the build regenerates any
file, so it sees the committed state. See
[Tasks and options](gradle/tasks.md#in-ci).
