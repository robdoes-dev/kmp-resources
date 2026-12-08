# FAQ

## Do I commit the generated XML files?

Yes. Commit the catalog **and** the generated files. They are ordinary resource files, so every tool (Android
Studio, CI, code review, other developers without the IDE plugin) sees them, and builds do not depend on generation
having run. With `generateOnBuild = true` (default) they are regenerated before every build anyway, and
`kmpResourcesCheck` fails if they are out of date.

Exception: with the experimental [`composeResourcesOutput: build`](gradle/generation.md#generating-into-the-build-directory),
the XML of Compose Multiplatform modules is generated into the build directory and is neither committed nor checked by
`kmpResourcesCheck`. Android `res/` files are still committed.

## Can I still edit the XML by hand?

You can, but the change will not stick: generation skips a hand-edited file with a warning (instead of overwriting
it), and the check tasks fail until the change is moved into the catalog. Make the change in the catalog instead, or
discard the manual edit with `-PkmpResources.overwriteModified=true`. Pure formatting changes are not detected as
edits. See [Manual edits](gradle/generation.md#manual-edits).

## Can I edit `kmp-resources.yml` by hand?

The catalog is meant to be edited in the IDE, which validates as you type and writes a canonical, diff-friendly
form. The format is documented and readable, so reviewing it in pull requests or resolving a merge conflict by hand
is fine – the parser is strict and tells you exactly which line is wrong. Texts, translations, modules, names,
comments and the list of locales can be changed in the IDE. `formatted`, `xmlAttributes`, `xmlNamespaces`, `sourceSet`,
`resolution` and the `settings:` block are edited in the YAML; attributes and namespaces of a hand-edited generated
file can also be taken over with *Apply edits to catalog*.

## Does KMP Resources replace Compose Multiplatform resources?

No. It generates standard Compose (and Android) resource files. `Res.string.*`, `stringResource(…)` and the
accessor generation are unchanged. If you stop using KMP Resources, you keep working XML files.

## What are shared and module-specific entries?

A **shared** entry (plain id such as `generic_save`) is one text used by several modules – changing it changes all of
them. A **module-specific** entry (id `":feature:auth/save"`) belongs to one module. Several module-specific entries
may have the same name with different texts; that is a *name clash* until you merge them, rename one, or mark them
`resolution: separate`. See [Entry ids and names](catalog/format.md#entry-ids-and-names) and
[Name clash](catalog/validation.md#name-clash).

## My project has only one module. Does it work?

Yes – resources of the root project use the module path `:`. The benefit is smaller, though, see
[When it fits](index.md#when-it-fits-and-when-it-does-not).

## A tool generates XML files into my `values` directories. What now?

Add them to [`.kmpresourcesignore`](ignore-files.md). They are never touched, shown read-only in the IDE, and
checked for collisions with catalog entries.

## How do I add a new language?

In the catalog toolbar, choose *Manage Locales…* and add the BCP 47 tag (for example `fr` or `pt-BR`). The new locale
appears as a column in the catalog table and every entry is reported as *missing translation* until it is
translated. Untranslated entries fall back to the default text, so nothing breaks. See
[Editing → Locales](ide/editing-and-rename.md#locales).

## How do I verify everything in CI?

Run `./gradlew kmpResourcesCheck` – one report for the catalog and all modules, failing on errors. Alternatively,
each module's `check` depends on its `checkKmpResources`. See [Checking](gradle/tasks.md#checking).

## Is it compatible with the configuration cache?

It is designed for the configuration cache and Isolated Projects and requires Gradle 8.8+. See
[Compatibility](compatibility.md).

## Can I use it together with Crowdin, Lokalise, Phrase or Tolgee?

Yes, but decide which side is the master of the texts:

- **Catalog as master (recommended):** keys, modules and default texts are maintained in KMP Resources.
  `./gradlew kmpResourcesExport` writes XLIFF 1.2 files for translators or the platform, and
  `./gradlew kmpResourcesTranslationImport` reads the translations back – with a dry run, a report and a backup. See
  [Translation platforms (XLIFF)](translation.md), including a Crowdin recipe.
- **Platform as master:** the platform owns keys and texts, and KMP Resources only adds little. A live
  synchronization with hosted string services (API instead of files) is an idea for the [future](roadmap.md).

Do not let a platform write directly into generated XML files – those changes would be detected as manual edits.

## What happens to my old files during the import?

They are backed up to `build/kmpResources/backup/import-<timestamp>/` and then taken over: rewritten with the
generated marker, keeping their names. The import only applies when regenerating reproduces every resource
exactly. See [Importing existing XML](gradle/import.md).

## Where do I report bugs or ask questions?

In the [GitHub issue tracker](https://github.com/robdoes-dev/kmp-resources/issues).
