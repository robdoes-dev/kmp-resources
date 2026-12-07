# IDE plugin

The **KMP Resources** plugin for IntelliJ IDEA and Android Studio is the editor of the catalog. It reads the same
`kmp-resources.yml` and `.kmpresourcesignore` as the Gradle plugin and validates with the same rules.

![The KMP Resources tool window with the catalog table, filter and detail pane](../assets/screenshots/tool-window-overview.png)

## Where to find it

| What | Where |
|---|---|
| Catalog table | Tool window **KMP Resources** (bottom bar) → tab *Catalog* |
| Open the catalog / sync | Main toolbar → KMP Resources menu, or **Tools → KMP Resources**: *Open KMP Resources Catalog*, *Sync KMP Resources* |
| Settings | **Settings → Tools → KMP Resources** |
| Inspections | **Settings → Editor → Inspections**, groups *Kotlin* and *XML* |

![The KMP Resources menu in the main toolbar](../assets/screenshots/toolbar-menu.png)

## Features at a glance

- **[Catalog table](catalog-table.md)** – every entry of every module with all translations; search, filters for
  problems, name clashes, duplicates, missing translations, unused keys and ignored files; a detail pane that
  explains each finding.
- **[Editing and renaming](editing-and-rename.md)** – edit dialog with live validation, module chooser, delete,
  rename with automatic update of `Res.*` references and imports, full undo.
- **[Code insight](code-insight.md)** – <kbd>Cmd</kbd>+<kbd>B</kbd> from `Res.string.x` to its catalog entry, quick
  documentation with all translations, <kbd>Alt</kbd>+<kbd>Enter</kbd> to create a missing entry, format argument
  inspection.
- **[Settings](settings.md)** – catalog location, ignore file, sync behaviour.

## How the IDE keeps in sync

- The catalog is reloaded when a catalog file, `.kmpresourcesignore` or an ignored resource file changes – on disk or
  in an open editor, including unsaved changes. Reloading is debounced and runs in the background; unrelated code
  changes never trigger it.
- After every change made in the IDE, the IDE writes the generated XML of the affected modules itself, in the same
  undoable step as the catalog (can be turned off in the settings). It uses the same generator and the same safety
  rules as the Gradle plugin: only files with the KMP Resources marker are written, and a generated file edited by
  hand is left alone and reported in a notification. No Gradle run is needed for that, so the configuration cache
  stays valid.
- Gradle is only started when the IDE cannot do the work itself:
    - a **Gradle project sync** when the names of a Compose Multiplatform module change (new, renamed or removed
      entries). The Compose plugin regenerates its `Res.*` accessors during the IDE sync. Changed texts need no sync.
      Android `R` fields follow without Gradle.
    - `kmpResourcesSync -Pmod=…` for modules the IDE cannot generate: a module without any generated file yet (for
      example the first entry of a new module) or a module whose directory the IDE does not know. Whether a module
      uses Compose or Android resources depends on the Gradle plugins it applies, which the IDE does not see. The IDE
      therefore takes platform and source set from the generated files that already exist.
    - the first BCP 47 folder (`values-b+zh+Hant`, …) of a Compose Multiplatform module. Compose reads these folders
      only since 1.12, and the IDE does not see the module's Compose version, so it writes them only into a module
      that already has one and otherwise lists the locale as skipped. `kmpResourcesSync` knows the version and
      creates the folder for Compose 1.12+.
- **Sync KMP Resources** in the toolbar regenerates all modules (`kmpResourcesSync`).

## Without a catalog

If the project has no catalog yet, the *Catalog* tab explains how to create one and offers **Import existing
strings.xml files…**. It guides you through the import:

1. If `settings.gradle.kts` does not apply the Gradle plugin, **Add and Sync** adds it and syncs Gradle.
2. You choose the language of your `values/` directories from a list that filters while you type; translations found
   in `values-xx` directories are shown and cannot be chosen.
3. A dry run of `kmpResourcesImport` shows entries, files, modules, name clashes, duplicates and the full report.
4. **Apply Import** writes the catalog and takes the resource files over, with a backup of every file.

![The preview of the import](../assets/screenshots/import-preview.png)

Details: [Import in the IDE](../getting-started.md#import-in-the-ide) and
[Importing existing XML](../gradle/import.md).

Until then, <kbd>Cmd</kbd>+<kbd>B</kbd> and quick documentation work on the XML files and the inspections stay
active; editing features need the catalog.

![The empty catalog tab with the import link](../assets/screenshots/empty-state-import.png)
