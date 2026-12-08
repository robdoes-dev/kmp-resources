# Tasks and options

## Configuration

The plugin is applied in `settings.gradle.kts`:

```kotlin title="settings.gradle.kts"
plugins {
    id("dev.rob-does.kmp-resources") version "<version>"
}

kmpResources {
    catalogFile = file("kmp-resources.yml")   // default
    generateOnBuild = true                    // default
}
```

| Option | Default | Description |
|---|---|---|
| `catalogFile` | `kmp-resources.yml` in the settings directory | The base catalog file. Locale files (`<name>.<locale>.yml`) are expected next to it. If you change it, set the same path in the IDE (*Settings → Tools → KMP Resources → Catalog file*). |
| `generateOnBuild` | `true` | Run `generateKmpResources` automatically before the resource processing of a build, so a fresh checkout or CI always builds from the catalog. With [`composeResourcesOutput: build`](generation.md#generating-into-the-build-directory), Compose's resource tasks of a Compose Multiplatform module depend on `generateKmpResources` even when this is `false`. |

Team settings that the IDE needs too (layout, split threshold, file name for new files) are stored in the catalog's
[`settings:` block](../catalog/format.md#settings), not in Gradle.

### Gradle properties

| Property | Used by | Description |
|---|---|---|
| `-Pmod=:a,:b` | `kmpResourcesSync` | Only sync these modules. The leading `:` may be omitted. |
| `-PkmpResources.overwriteModified=true` | `generateKmpResources` | Overwrite generated files that were edited by hand, discarding those edits (backups are still written). |

## Root tasks

These tasks exist on the root project, i.e. `./gradlew <task>`.

| Task | Description |
|---|---|
| `kmpResourcesSync` | Regenerates the string resources and Compose accessors of all modules, or of the modules given with `-Pmod=…`. Depends on `syncKmpResources` of each module. |
| `kmpResourcesCheck` | Checks the catalog and all modules and prints **one** report, grouped by module, with catalog-wide hints listed once. Fails at the end if any error was found. Prints a hint and succeeds when there is no catalog. |
| `kmpResourcesImport` | Imports existing `strings.xml` files into a new catalog. Dry run unless `--apply`. See [Importing existing XML](import.md). |
| `kmpResourcesExport` | Exports translations as XLIFF 1.2 files for translation platforms and agencies. See [Translation platforms](../translation.md). |
| `kmpResourcesTranslationImport` | Imports translations from an XLIFF 1.2 file. Dry run unless `--apply`. See [Translation platforms](../translation.md#import). |
| `kmpResourcesSplit` | Rewrites the catalog with one file per locale and sets `layout: split`. |
| `kmpResourcesMerge` | Rewrites the catalog into the base file and sets `layout: inline`. |

### `kmpResourcesImport` options

| Option | Description |
|---|---|
| `--default-locale=<tag>` | **Required.** BCP 47 locale of the unqualified `values/` directories, e.g. `en-US`. |
| `--apply` | Write the catalog and take over the resource files. Without it, only the report is written. |
| `--overwrite-catalog` | Replace an existing catalog file. Without it, `--apply` refuses to overwrite. |

## Module tasks

Every project of the build gets these tasks. They do nothing for modules the catalog does not reference and that have
no generated files (a module whose last entry left the catalog gets its generated files deleted).

| Task | Description |
|---|---|
| `generateKmpResources` | Generates this module's string resource files from the catalog. Fails if the catalog cannot be read (invalid YAML, unknown fields, invalid locales, …) and names file and line; no file is written. If the module has catalog errors (for example `name-conflict-in-module`), it is skipped with a warning and its files stay as they are. A generated file edited by hand is skipped on its own; the other files of the module are still generated. The check tasks report both. See [Generation](generation.md). |
| `syncKmpResources` | `generateKmpResources` plus the Compose accessor generation (`generateResourceAccessorsFor*`, `generateComposeResClass`) if the module has those tasks. Use it when you need `Res.string.*` updated without a full build. |
| `checkKmpResources` | Fails on errors that concern this module: catalog errors of its entries and generated files that are missing, out of date, edited by hand or unreadable. Warnings are printed. Catalog-wide hints are only reported by `kmpResourcesCheck`. The module's `check` task depends on it. |

## Automatic generation

With `generateOnBuild = true`, `generateKmpResources` runs before every task whose name starts with
`prepareComposeResourcesTaskFor` or `convertXmlValueResourcesFor`, and before `preBuild`. This covers Compose
Multiplatform and Android Gradle Plugin builds, so `./gradlew assembleDebug` or a run from the IDE always uses the
current catalog.

Generation only rewrites files whose content actually changes, so the downstream Compose and AGP tasks stay
up to date when nothing changed.

## Checking

| Use case | Command |
|---|---|
| CI, one report for everything | `./gradlew kmpResourcesCheck` |
| Part of the normal verification | `./gradlew check` (each module runs `checkKmpResources`) |
| One module | `./gradlew :feature:auth:checkKmpResources` |

Example output:

```text
Catalog:
  warning: The catalog has 812 keys and 3 locales (split threshold: at most 500 keys and 4 locales per file); one file per locale is recommended. Run './gradlew kmpResourcesSplit' to split it
:feature:auth:
  error [:feature:auth/login_hint]: ':feature:auth/login_hint' (de-DE) uses different format arguments than 'en-US': missing argument(s) #1
  warning [generic_save]: 'generic_save' is not translated to 'fr-FR' (the default value is used)
KMP Resources: 1 error(s), 1 warning(s)
```

A problem that concerns several modules (for example a name clash) is listed under the first module only.

With [`composeResourcesOutput: build`](generation.md#generating-into-the-build-directory), the generated XML of
Compose modules is not checked: it lives in the build directory, which every build rewrites and a CI checkout does
not have, so it can be neither out of date in a commit nor edited by hand. For these modules the checks report
generated files still in `src/` (Compose no longer reads them; run `kmpResourcesSync` to delete them) and hand-written
string files in `src/` that stop generation, besides the catalog problems. `kmpResourcesCheck` cannot see which
plugins a module applies: it treats a module with a `composeResources` directory in `src/` as Compose, and leaves a
module with only Android `res/` directories and no generated file in them to the module's own `checkKmpResources`.

### In CI

`kmpResourcesCheck` and the build can run in one invocation:

```bash
./gradlew kmpResourcesCheck build
```

With `generateOnBuild = true`, `build` regenerates the resource files from the catalog before it compiles. In one
invocation `kmpResourcesCheck` always runs before `generateKmpResources`, so it sees the files as they were
committed: a generated file that is out of date in the commit fails the build before the file is rewritten.

A plain `./gradlew build` works the other way round: it regenerates the files first, and each module's
`checkKmpResources` then checks the regenerated files. An out-of-date file in the commit is rewritten and the build
passes, so `./gradlew build` alone does not catch it; add `kmpResourcesCheck` for that.

Both orders hold whatever the order of the tasks on the command line, and with the configuration cache and Isolated
Projects.

## Configuration cache and Isolated Projects

The plugin configures every project only from within that project (`gradle.lifecycle.beforeProject`) and looks up
tasks of other plugins by name without realizing them. It is designed to be compatible with the configuration cache
and Isolated Projects, and requires **Gradle 8.8** or newer.

All KMP Resources tasks read or write source directories that are not declared as inputs, so they are marked as
untracked; they are cheap no-ops when nothing changed.

The catalog is parsed and validated once per build, not once per module: a shared build service
(`kmpResourcesCatalog`) reads it for the first task that needs it and hands the result to the generate and check tasks
of all modules. The tasks still run in every build, also when the configuration cache is reused, and the service
compares the content of the catalog files on every request, so an edited catalog is always picked up. `--info`
logs one line `KMP Resources: parsed and validated …` per parse.
