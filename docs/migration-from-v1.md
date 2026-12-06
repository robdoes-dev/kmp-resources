# Migrating from v1

KMP Resources 1.x was an IDE plugin that edited the `strings.xml` files of each module directly. Version 2.0 is a
**hard cut**: the XML files are now *generated* from one central catalog, and the IDE plugin edits the catalog. This
page explains what changed and how to move an existing project over in a few minutes.

## What changed

| v1 (1.0 – 1.1.1) | v2 |
|---|---|
| Table editor per resource file, editing XML directly | Catalog table for **all** modules, editing `kmp-resources.yml` |
| XML files are the source of truth | The catalog is the source of truth; XML is generated and marked |
| Locale management in the editor toolbar (add, rename, remove) | *Manage Locales…* in the catalog toolbar, stored in the catalog (`locales:`) |
| Rename updated the usages in one module | Rename updates the references and imports in all modules of the entry, in one undoable step |
| Alt+Enter wrote a new tag into a `strings.xml` | Alt+Enter opens the catalog dialog, prefilled with name, type and module |
| Cmd+B opened the table editor | Cmd+B selects the entry in the catalog table |
| Diagnostics tool window and issue badges in the Project view | Filters in the catalog table, `kmpResourcesCheck` in Gradle |
| No Gradle plugin | Gradle settings plugin generates, imports and checks |

Removed in v2: the *Resources View* table editor, the old diagnostics tab of the tool window, the issue counts in
the Project view and the toolbar actions that opened the editor.

Still there: the **format argument inspection** for `stringResource(…)` / `pluralStringResource(…)`, the **duplicate
key inspection** for XML files, and **quick documentation** on `Res.string.*`.

## Migration steps

1. **Update the IDE plugin** to 2.x and restart the IDE.
2. **Exclude files that other tools generate** (if any) with a `.kmpresourcesignore` in the project root, for example
   `**/values*/timezones.xml`. See [Ignoring files](ignore-files.md).
3. **Import the existing XML**, in the IDE or with Gradle. Both run the same task and show the same report; fix
   everything listed under *Blocking* first – typical cases are files that mix strings with colors or dimensions,
   texts with markup such as `<b>`, or the same key defined twice in one module with different values. Details:
   [Importing existing XML](gradle/import.md#blocking-findings).

    === "In the IDE"

        Click **Import existing strings.xml files…** in the empty *Catalog* tab. The IDE adds the Gradle plugin to
        `settings.gradle.kts` and syncs if needed, asks for the language of your `values/` folders, shows the
        dry-run report and applies the import after you confirm. Step by step:
        [Import in the IDE](getting-started.md#import-in-the-ide).

    === "With Gradle"

        Apply the Gradle settings plugin in `settings.gradle.kts` (see
        [Getting started](getting-started.md#1-apply-the-gradle-settings-plugin)), run the dry run and read the
        report:

        ```bash
        ./gradlew kmpResourcesImport --default-locale=en-US
        ```

        Then apply it:

        ```bash
        ./gradlew kmpResourcesImport --default-locale=en-US --apply
        ```

4. **Build once and commit** `kmp-resources.yml` together with the taken-over XML files. The XML content is unchanged
   – the import verifies that – but each file now starts with the generated marker.
5. **Clean up** (optional): the report lists *name clashes* (same name, different texts in different modules) and
   *duplicate values* (same text under different names). They do not block anything; resolve them over time in the
   catalog table with the *Name clashes* and *Duplicate values* filters.

## What changes in daily work

- **Edit texts in the catalog**, not in XML. A generated file that was edited by hand is not overwritten; generation
  skips it with a warning and `kmpResourcesCheck` fails until the change is moved into the catalog (see
  [Generation](gradle/generation.md#manual-edits)).
- **Shared texts are one entry.** An entry can belong to many modules; changing its modules regenerates only those.
- **Locales:** add or remove a locale with *Manage Locales…* in the catalog toolbar (see
  [Locales](ide/editing-and-rename.md#locales)).
- **Projects without a catalog** still get Cmd+B and quick documentation into the XML files and the inspections, but
  no editor. The *Catalog* tab offers the import.
