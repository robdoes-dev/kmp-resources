# Validation

The same validator runs in Gradle and in the IDE, so both report the same problems. Every problem has a severity
and – except for syntax errors – a stable code.

## How problems affect the build

- **Syntax errors** (invalid YAML, unknown fields, invalid ids, locales or module paths, values that do not match the
  entry type): the catalog cannot be read. `kmpResourcesSync`, `generateKmpResources` and every build that generates
  through `generateOnBuild` (for example `assemble`) **fail** with the problems and the file and line where the parser
  found them. Nothing is generated; every module keeps its current files until the catalog is fixed.
- **Errors** belong to the modules of the affected entry. `generateKmpResources` skips **those modules** with a
  warning and keeps their current files; all other modules are generated normally. `checkKmpResources` and
  `kmpResourcesCheck` fail.
- **Warnings** never block generation. They are printed by the check tasks and shown in the IDE.

Apart from an unreadable catalog, generation does not fail the build because of catalog content: modules with errors
are skipped with a warning. Use the [check tasks](../gradle/tasks.md#checking) to turn those problems into failures,
for example in CI.

In the IDE, rows with problems get a status icon in the catalog table (red: error, red triangle: name clash, yellow:
warning, blue: duplicate value), the detail pane below the table explains them, and the edit dialog validates while
you type: errors disable *Save*, warnings are shown but allow saving.

## Catalog problems

| Code | Severity | Meaning | How to fix |
|---|---|---|---|
| `missing-default-value` | error | The entry has no value for the default locale and cannot be generated. | Add the default text. |
| `format-argument-mismatch` | error | A translation uses other format arguments than the default value (missing or extra positions, or `%d` vs `%f`). `%s` is compatible with every kind. Plural forms are compared as a union, because a form may legitimately omit an argument. | Use the same placeholders as the default text. |
| `plural-other-missing` | error | A plural value has no `other` form, which Android and Compose need as fallback. | Add `other:`. |
| `name-conflict-in-module` | error | Two entries produce the same resource in one module – same name, or names that only differ by `.` vs `_`. The module would not build. | Merge the entries or rename one. |
| `duplicate-with-ignored-file` | error | An entry is generated into a module and locale that already define the same resource in a file excluded by `.kmpresourcesignore`. | Rename one of them, or remove the entry. |
| `missing-translation` | warning | A translatable entry has no value for a locale; the default text is used at runtime. | Translate it – or ignore it, if the fallback is intended. |
| `plural-category-missing` | warning | A plural lacks a form the language usually needs for whole numbers, e.g. `few`/`many` for Polish or `many` for French. | Add the form. |
| `array-size-mismatch` | warning | An array has a different number of items in a translation than in the default locale. | Align the items. |
| `no-modules` | warning | The entry is not assigned to any module and is not generated. | Assign modules, or delete the entry. |
| `name-clash` | warning | The same name with **different** texts in different modules (`:auth/save` = "Speichern", `:task/save` = "Sichern"). Builds fine, but is usually unintended. Every variant is generated as-is. | Merge, rename one, or mark all variants `resolution: separate`. |
| `mergeable-entries` | warning | The same name with **identical** content in several entries. | Merge them into one shared entry. |
| `non-translatable-has-translations` | warning | `translatable: false`, but translations exist; they are ignored. | Remove the translations or make the entry translatable. |
| `literal-escape` | warning | A text contains `\'` or `\"`, usually an old XML escape. Compose Multiplatform shows the backslash. | Write `'` / `"` without backslash; the generator escapes for Android. |
| `unknown-module` | error | *IDE only.* The entry targets a module the IDE does not know from the Gradle import (typo, module removed). Gradle reports the same as "Module … is not part of this build" in `kmpResourcesCheck`. | Fix the module path or remove it from the entry. |
| `unsupported-locale` | warning | A locale cannot be expressed as a Compose Multiplatform folder qualifier: Compose accepts only two- or three-letter language subtags. Scripts (`zh-Hant-TW` → `values-b+zh+Hant+TW`) and numeric regions (`es-419` → `values-b+es+419`) are supported and need Compose 1.12 or newer. The locale is skipped for Compose modules, which show the default text instead. Reported by the IDE, `kmpResourcesCheck` and during generation. | Use a supported locale, or accept that Compose modules fall back to the default text. |
| `compose-unsupported-placeholder` | warning | The entry is generated into a Compose Multiplatform module and uses a placeholder Compose does not replace. Compose replaces only `%1$s` and `%1$d` ([`replaceWithArgs`](https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/StringResourcesUtils.kt)); `%s`, `%d`, `%.2f`, `%1$.2f` and `%%` are shown literally. Android modules support all of them. | Use positional `%1$s` / `%1$d`, and format numbers in code before passing them. |
| `region-without-base-language` | warning | A Compose Multiplatform module exists and a locale has a region (`de-DE`, `zh-Hant-TW`), but the catalog has no locale without that region (`de`; `zh-Hant` or `zh`). Compose falls back from `de-AT` to `de`, then to the default values, never to `de-DE` ([`ResourceEnvironment`](https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.kt)), so other regions show the default text. Not reported for the default locale's language. | Add the plain language as a locale, or use it instead of the region locale. |
| `split-recommended` | warning | The catalog is stored in one file (`layout: inline` or `auto`) and exceeds the split threshold. The layout is never switched automatically. | Run `./gradlew kmpResourcesSplit`, see [File layout](layout.md). |
| `merge-recommended` | warning | The catalog is stored in one file per locale with `layout: auto` and fits the split threshold again. Not reported for an explicit `layout: split`. | Run `./gradlew kmpResourcesMerge`, see [File layout](layout.md). |

### Name clash

A *name clash* is the typical finding after importing a modularized project: two modules both have a resource
`save`, but with different texts. The import keeps both as separate entries (`":feature:auth/save"`,
`":feature:task/save"`), so nothing changes in the build. To resolve it:

- **merge** – if the texts should be the same, keep one shared entry for both modules;
- **rename** – if they mean different things, give one a more specific name (the IDE renames the code references);
- **keep separate** – if the difference is intended, set `resolution: separate` on every variant; the warning
  disappears.

The *Name clashes* filter in the IDE groups all variants of a name and shows their texts side by side.

### Duplicate values

Entries with **different names** but the same type and default text (`save` and `button_save`, both "Save") are
merge candidates. The import records them in `duplicates:`; the IDE shows them with the *Duplicate values* filter
and an information icon. They are hints only and never reported as problems by Gradle.

## Module file problems

The check tasks also compare each module's generated files with the catalog. These are errors:

| Message | Meaning |
|---|---|
| *… has not been generated yet; run 'kmpResourcesSync'* | A planned `values*` directory has no generated file. |
| *… was edited by hand; move the change into the catalog* | The file's content no longer matches its marker hash. See [Manual edits](../gradle/generation.md#manual-edits). |
| *… is out of date; run 'kmpResourcesSync'* | The catalog changed but the file was not regenerated. |
| *… cannot be parsed* | The XML file is broken. |
| *… contains hand-written string resources, so its directory is not generated; run 'kmpResourcesImport' …* | A `values*` directory the catalog plans has string resources without the marker. Import them into the catalog first. |
| *… contains several string resource files (…), so it is not generated* | A `values*` directory has more than one string resource file. Keep one file per directory. |
| *… is a generated file in src/, but settings.composeResourcesOutput is 'build' …* | With [`composeResourcesOutput: build`](../gradle/generation.md#generating-into-the-build-directory), a generated file is left in `src/`, where Compose no longer reads it. `kmpResourcesSync` deletes it. |
| *Module … is referenced by the catalog but is not part of this build* | An entry lists a module that does not exist (`kmpResourcesCheck` only). |
