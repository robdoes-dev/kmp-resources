# Code insight

The plugin understands resource references in Kotlin code, recognised by their syntax:

- Compose Multiplatform: `Res.string.x`, `Res.plurals.x`, `Res.array.x`
- Android: `R.string.x`, `R.plurals.x`, `R.array.x`

Both also work fully qualified (`my.app.res.Res.string.x`, `my.app.R.string.x`). Platform resources such as
`android.R.string.ok` are not part of the catalog and are left alone.

## Go to Declaration

<kbd>Cmd</kbd>+<kbd>B</kbd> (macOS) / <kbd>Ctrl</kbd>+<kbd>B</kbd> or <kbd>Cmd</kbd>/<kbd>Ctrl</kbd>+click on a
resource reference opens the **KMP Resources** tool window and selects the entry in the catalog table – not the
generated XML, which must not be edited.

If several entries share the name in different modules, the entry generated into the module of the current file
wins.

Without a catalog, or for resources from files excluded by `.kmpresourcesignore`, navigation goes to the XML
definition in the default `values` directory instead.

![Go to Declaration on Res.string.* selects the entry in the catalog table](../assets/screenshots/goto-declaration.png)

## Quick documentation

Hover a reference (or press <kbd>F1</kbd> / <kbd>Ctrl</kbd>+<kbd>Q</kbd>) to see the entry from the catalog:

- name, type and modules;
- the translator comment;
- the value in every locale – untranslated locales are marked *not translated*; for `translatable: false` only the
  default locale is shown;
- a link **Open in catalog →** that closes the popup and selects the entry in the table.

Without a catalog, or for ignored files, the popup shows the XML definition with links to switch between the
available translations.

![Quick documentation of a Res.string reference with all translations](../assets/screenshots/quick-documentation.png)

## Create a missing entry

Type a reference that does not exist yet, e.g. `Res.string.welcome_title`, and press
<kbd>Alt</kbd>+<kbd>Enter</kbd> → **Create KMP string resource 'welcome_title'**. The edit dialog opens prefilled with:

- the name from the reference,
- the type from the accessor (`string`, `plurals` → plural, `array`),
- the module of the current file.

Enter the texts and save. The entry is added to the catalog, the module is regenerated, and an import for the new
accessor is added to the file if the file already imports from the generated resources package.

The intention is offered when the project has a valid catalog and no entry of that name exists in the current
module. It is not offered for names defined in ignored files.

![Alt+Enter on an unknown resource offers to create the catalog entry](../assets/screenshots/create-intention.png)

## Inspections

| Inspection | Group | What it checks |
|---|---|---|
| KMP format argument linter | Kotlin | Calls of `stringResource(…)`, `pluralStringResource(…)` and `getString(…)` pass as many format arguments as the resource expects. `Res.*` counts only `%1$s` / `%1$d` (what Compose replaces), `R.*` every `java.util.Formatter` specifier. Spread arguments (`*args`) are not checked. Error by default. |
| KMP Duplicate Resource Key | XML | A resource name defined twice in the same XML file under `values*`. Quick fix: remove the duplicate. |

Enable, disable or change the severity under **Settings → Editor → Inspections**. Format arguments of translations
are also compared with the default text in the catalog itself (`format-argument-mismatch`, see
[Validation](../catalog/validation.md)).

![The format argument inspection highlighting a call with a missing argument](../assets/screenshots/format-inspection.png)

## Folding

With *Settings → Tools → KMP Resources → Fold `Res.string.*` / `R.string.*` references* enabled, references in the
editor are shown as their text, like Android Studio does for `R.string.*`:

```kotlin
Text(stringResource(Res.string.settings_title))   // shown as: Text(stringResource("Settings"))
```

The text comes from the *preview locale* (or the default locale). Plurals show their `other` form; arrays are not
folded. Click a folded region to see the code.

