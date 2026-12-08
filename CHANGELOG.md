# Changelog

## [Unreleased]

## [2.1.0]

KMP Resources 2.1 connects the catalog to translation platforms through XLIFF 1.2, supports IntelliJ IDEA 2026.3 and
Compose Multiplatform script and numeric region locales, and can generate the XML of Compose Multiplatform modules
into the build directory (experimental). This release contains everything from
[2.1.0-rc.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.1.0-rc.1) to
[2.1.0-rc.5](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.1.0-rc.5); the sections below list every
change in detail.

### Added

- **XLIFF 1.2 export and import** (`kmpResourcesExport`, `kmpResourcesTranslationImport`) for
  translation platforms and agencies. The import follows the XLIFF `state` of each target, never takes source text
  as a translation, and accepts translations that equal the source only when asked (`--accept-identical`, or
  `--accept-identical-ids=…` for single entries). Recipes for Crowdin and others in
  [Translation](docs/translation.md).
- **Experimental: `composeResourcesOutput: build`** generates the XML of Compose Multiplatform modules into the build
  directory instead of `src/`, so it is not committed. The IDE writes it there itself, and files in that directory
  get a banner that leads back to `src/`. See
  [Generating into the build directory](docs/gradle/generation.md#generating-into-the-build-directory) for what
  changes and its limits.
- **New warnings** `compose-unsupported-placeholder` and `region-without-base-language`, and the catalog fields
  `formatted`, `xmlAttributes` and `xmlNamespaces`, so the import keeps more of existing `strings.xml` files.
- **[Quality and testing](docs/quality.md):** what is tested and how, with numbers: 737 automated tests, mutation
  tests for all three modules, a load test with 300 modules, real Compose builds and Windows in CI.

### Changed

- **IntelliJ IDEA 2026.3 is supported**, including its asynchronous document saving: the catalog and the generated
  XML are on disk when an edit returns.
- **Compose modules get script and numeric region locales** (for example `sr-Latn`, `zh-Hant-TW`, `es-419`) with
  Compose 1.12 and newer.
- **`layout: auto` no longer switches an existing catalog** between one file and one file per locale.
- **The IDE writes the generated XML itself** after an edit, in the same undoable step, instead of starting Gradle,
  and refreshes the Compose `Res` accessors with only the module's accessor tasks instead of a full project sync.
- **An unreadable catalog fails the build**, and the catalog is parsed once per build.
- **The Gradle plugin bundles snakeyaml-engine under its own package**, so it no longer puts it on the settings
  classpath.

### Fixed

- Generated files are written atomically and survive short Windows file locks (IDE indexer, virus scanner).
- The `strings.xml` import keeps all parts of `<plurals>` and `<string-array>`, element attributes, and
  non-breaking spaces at the edges of Android strings.
- About twenty further fixes from the reviews of the release candidates; see the sections below.

## [2.1.0-rc.5]

Fifth release candidate for 2.1.0: the findings of a review of rc.4, all around `composeResourcesOutput: build`.

### Changed

- **`composeResourcesOutput: build` is marked experimental in 2.1.** It works and is tested with real Compose
  builds, but navigation opens the copy under `build/`, Hot Reload in *Auto* mode may miss a resource edit, the IDE
  runs Gradle once for a module not yet built with the setting, and the check for an own `customDirectory` relies
  on a Compose getter that is not public API. The setting and its behaviour may still change in a minor release. See
  [Generating into the build directory](docs/gradle/generation.md#generating-into-the-build-directory).
- **Files in the build directory output get a banner** (`composeResourcesOutput: build`). Compose navigation opens
  the copies under `build/`; a copied image, font or hand-written XML now says that edits there are lost at the next
  build and offers *Open original*, which opens the file in `src/`. Generated XML there links to the catalog. Text and
  binary editors alike.
- **A test pins the IntelliJ 2026.3 internals that synchronous saving relies on**, and `CONTRIBUTING.md` has a
  checklist for supporting a new IDE version: run the IDE tests, including `SynchronousDocumentSaveTest`, against
  exactly that version.

### Fixed

- **With `composeResourcesOutput: build`, an IDE edit no longer gets skipped when Windows briefly locks a file in the
  build directory** (a Gradle daemon, a virus scanner). The IDE now retries the replacing rename like the Gradle
  plugin (up to 4 attempts, at most 0.3 s); both use the same code in `core`.

## [2.1.0-rc.4]

Fourth release candidate for 2.1.0: the findings of a review of rc.3. With `composeResourcesOutput: build` the IDE
writes the XML itself again, and saving under IntelliJ 2026.3 is synchronous again.

### Changed

- **With `composeResourcesOutput: build` the IDE writes the XML of a Compose Multiplatform module into its build
  directory itself**, in the same undoable step as the catalog change, and then runs only the debounced accessor
  tasks. Before, every edit of such a module ran `kmpResourcesSync -Pmod=…`, which invalidates the configuration
  cache, and a rename and its undo were no longer one step. A module that was not built with the setting yet still
  goes through Gradle the first time. See [How the IDE keeps in sync](docs/ide/overview.md#how-the-ide-keeps-in-sync).
- **A Compose Multiplatform version whose own resource directories the plugin cannot read now gets a warning** in
  build mode, because an own `customDirectory` for the same source set would be replaced. Before, the check was
  skipped silently.
- **The documentation says what changes when Compose reads the build directory:** navigation opens the copy under
  `build/` (edit only in `src/`), Compose Hot Reload's auto mode may pick up an edited image in `src/` only with the
  next reload, and every resource is stored twice (200 MB copied in 0.4 s on the first build, 9 ms afterwards). See
  [Generating into the build directory](docs/gradle/generation.md#generating-into-the-build-directory).

### Fixed

- **Under IntelliJ 2026.3, Gradle could read an old or partly written catalog right after an edit in the IDE.**
  Since 2026.3 the IDE may save documents asynchronously. The catalog, `.kmpresourcesignore`, the settings script
  and the generated XML are now on disk when the edit returns.
- **An IDE test depended on the order of the tests** (`KmpCatalogServiceTest` accepted a catalog left by an earlier
  test); it now waits for its own catalog.

## [2.1.0-rc.3]

Third release candidate for 2.1.0: the findings of a second review of rc.2. Compose Multiplatform modules can
generate their XML into the build directory, `--accept-identical` can be limited to single entries, the plugin is
tested on Windows, and the Gradle plugin no longer puts snakeyaml-engine on the settings classpath.

### Added

- **`composeResourcesOutput: build` generates the XML of Compose Multiplatform modules into the build directory.**
  The new catalog setting registers `build/generated/kmpResources/<sourceSet>/composeResources` with Compose's
  `customDirectory` (Compose Multiplatform 1.7.0+), so the generated XML is no longer committed. Android `res/` is
  still generated into `src/`. `kmpResourcesCheck` reports generated files left in `src/`; the IDE hands such modules
  to Gradle. Default `source`, unchanged. See
  [Generating into the build directory](docs/gradle/generation.md#generating-into-the-build-directory).
- **`kmpResourcesTranslationImport --accept-identical-ids=ok_button,:feature:auth/brand_name`** applies a target
  that equals its source only for the listed entries; ids that match no unit are reported. The global
  `--accept-identical` still exists, now prints a warning and marks the report. Gradle options cannot take an
  optional value, so the list is a separate option; both together fail.
- **Windows in CI.** A Windows job runs the core and Gradle plugin tests on a CRLF checkout.

### Changed

- **The Gradle plugin bundles snakeyaml-engine under its own package.** As a settings plugin its dependencies land
  on the settings classpath; another settings plugin with a different snakeyaml-engine version could clash. The
  plugin's POM now declares only `kotlin-stdlib`, and a build check fails if snakeyaml-engine appears unrelocated.
- **Differing `tools:*` attributes per locale no longer block the strings.xml import.** The default locale's tools
  attributes are kept and the report warns per entry; other differing attributes still block.
- **The IDE finds the Compose accessors in a custom `layout.buildDirectory`.** It reads the build directory from the
  last Gradle sync; before, such a module always got a full project sync.
- **The setup snippets show a real version** instead of `<version>`, on the site, in the README and in Getting
  started; a test keeps them equal to the released version.
- **Mutation tests for the Gradle and IDE plugins** in CI, besides core.

### Fixed

- **A name defined twice in one Compose resource folder is named in the import report.** The import already
  blocked it, but only with "would change after regeneration"; it now names both files. Compose builds such a
  folder and fails only when the string is loaded.
- **Leftover `.strings.xml.kmpres.tmp` files are removed.** After a hard abort between writing and moving, the
  temp file stayed in the `values` folder, and Compose Multiplatform copies it into the app's resources. The next
  write deletes it.
- **Writing a generated file retries when Windows holds a lock on it** (IDE indexer, virus scanner) and then fails
  with the file named, instead of failing at once.
- **The translation import no longer rewrites unchanged CRLF catalog files** as LF and reports them as written.
- **The Crowdin recipe sets `skip_untranslated_strings: true` in `crowdin.yml`**, so a download without the project
  setting does not fill untranslated strings with source text.

## [2.1.0-rc.2]

Second release candidate for 2.1.0: fixes from a review of rc.1. The translation import follows the XLIFF `state`,
check and generation run in a fixed order, the IDE updates the Compose accessors without a project sync, and the
strings.xml import blocks plural and array content it cannot keep.

### Added

- **`kmpResourcesTranslationImport --accept-identical`** applies targets that equal their source text, for texts such
  as "OK" or brand names that the import otherwise holds back (see below).

### Changed

- **The translation import follows the XLIFF 1.2 `state` of each target.** `new`, `needs-translation` and
  `needs-l10n` count as untranslated and never change an existing translation; `needs-review-translation` and
  `needs-review-l10n` are imported and listed under *needs review* in the report; `approved="yes"` counts as final.
  A hand-edited file must mark filled targets as `state="translated"` or drop the `state` attribute. See
  [Which targets are imported](docs/translation.md#which-targets-are-imported).
- **`kmpResourcesCheck` and `generateKmpResources` run in a fixed order.** In one invocation `kmpResourcesCheck`
  always runs before `generateKmpResources`, so `./gradlew kmpResourcesCheck build` fails on an out-of-date generated
  file in the commit instead of rewriting it first. Each module's `checkKmpResources` runs after its
  `generateKmpResources`, so a plain `./gradlew build` regenerates and then checks, as before. The order holds
  whatever the order on the command line, with the configuration cache and with Isolated Projects.
- **A new, renamed or deleted entry in a Compose Multiplatform module no longer starts a full Gradle project
  sync.** The IDE runs only the module's accessor tasks (`generateResourceAccessorsFor<SourceSet>`), by default once
  1.5 s after the last edit for all modules changed in the meantime, and never two runs at a time; an edit and its
  undo become one run. A project sync is used only if a module has no generated accessors yet, the run fails or the
  number of accessor files changes. New setting *Update Res accessors after edits* (Immediately / Batched / Off).

### Fixed

- **Source text from a translation platform no longer lands in the catalog as a translation.** Crowdin's default
  export fills untranslated strings with the source text; the import took every non-empty target, so English text
  replaced or filled German entries, the `missing-translation` warning disappeared and the next export marked them
  approved. A target equal to its source is now only imported with a `translated`, `final` or `signed-off` state,
  `approved="yes"` or `--accept-identical`; the report lists the others under *target equals source*.
- **The strings.xml import no longer drops parts of `<plurals>` and `<string-array>` silently.** These are now
  blocking findings that name the file, the resource and the attribute, quantity or element: an attribute other
  than `quantity` on an `<item>` (e.g. `tools:ignore`), a plural item with a missing or unknown `quantity`, the same
  `quantity` twice, and a child element other than `<item>`, `<skip>` or `<eat-comment>`. Before, the import
  reported *Safe to apply* and lost them. AAPT2 rejects all of these except the item attribute.

## [2.1.0-rc.1]

Release candidate for 2.1.0: XLIFF export and import for translation platforms, Compose Multiplatform script
locales, IntelliJ IDEA 2026.3, and the fixes and tests from an external code and test review.

### Added

- **XLIFF 1.2 export and import for translation platforms and agencies.** `./gradlew kmpResourcesExport
  [--locale=de] [--output=…] [--untranslated-only] [--source-template]` writes one `.xlf` per locale with the default
  texts as source, existing translations as targets, `context` as `<note>` and `translate="no"` for
  `translatable: false`. `./gradlew kmpResourcesTranslationImport --file=de.xlf [--apply] [--add-locale]` reports new,
  changed and unchanged translations, unknown ids, texts whose source changed since the export and format-argument
  mismatches, and with `--apply` writes the accepted translations (catalog backed up first; ids and the default
  locale are never touched). Plurals use the `x-gettext-plurals` group of the OASIS gettext representation guide with
  CLDR keywords. See [Translation platforms](docs/translation.md), including a Crowdin recipe.

- **Warning `compose-unsupported-placeholder`:** an entry generated into a Compose Multiplatform module that uses
  `%s`, `%d`, `%.2f`, `%1$.2f` or `%%` is reported; Compose replaces only `%1$s` and `%1$d` and shows the rest
  literally. Android modules are not affected. Reported in the IDE and by `kmpResourcesCheck` / `checkKmpResources`.
- **Warning `region-without-base-language`:** a region locale such as `de-DE` without plain `de` is reported when a
  Compose module exists; Compose falls back from `de-AT` to `de` and then to the default texts, never to `de-DE`.
  Reported in the IDE and by the Gradle checks.
- **Catalog fields `formatted`, `xmlAttributes` and `xmlNamespaces`.** `formatted: false` writes
  `formatted="false"`, which AAPT2 needs for texts such as `%s von %s`. `xmlAttributes` keeps further attributes like
  `tools:ignore` or `product` on the generated element; `xmlNamespaces` declares prefixes other than `tools`. All of
  them count for the semantic hash, so adding one to a generated file by hand is reported as a modification. See
  [XML attributes](docs/catalog/format.md#xml-attributes).
- **Docs page [Quality and testing](docs/quality.md):** how each part is tested, the platform facts the plugin relies
  on with their sources, the real-world test data and the numbers of the release.

### Changed

- **`layout: auto` no longer switches an existing catalog between one file and one file per locale.** Crossing
  `splitThreshold.maxEntries` or `maxLocales` used to create or delete locale files on the next save in the IDE,
  which turned a small edit into a diff over several files. Now an existing catalog keeps its layout, and the
  validator recommends the switch with the command to run: `split-recommended` (now also for `auto`, before only for
  an explicit `inline`) points to `./gradlew kmpResourcesSplit`, the new `merge-recommended` to
  `./gradlew kmpResourcesMerge`. Only a new catalog, for example from the first `kmpResourcesImport --apply`, picks
  its layout from the threshold. See [File layout](docs/catalog/layout.md#choosing-the-layout).
- **Compose modules get script and numeric region locales.** `zh-Hant-TW`, `zh-Hant`, `sr-Latn` and `es-419` are
  generated to `values-b+zh+Hant+TW`, `values-b+zh+Hant`, `values-b+sr+Latn` and `values-b+es+419`, the folder form
  Compose Multiplatform reads since 1.12.0
  ([#5582](https://github.com/JetBrains/compose-multiplatform/pull/5582)). Before, they were skipped with
  `unsupported-locale`. Compose 1.7–1.11 would stop the build with *contains unknown qualifier* for these folders, so
  the plugin reads the version of a module's `org.jetbrains.compose` plugin and, below 1.12.0, still skips them for
  that module with a warning that names the version and says *update to Compose 1.12+*; an unknown version counts as
  1.12+. The IDE cannot see the version and writes a `values-b+…` folder only into a module that already has one.
  `region-without-base-language` accepts `zh-Hant` or `zh` as the base of `zh-Hant-TW`.
- **Generated files of a module without entries are deleted.** When the last entry leaves a module,
  `generateKmpResources` now deletes the module's generated files (after a backup; hand-edited ones are kept and
  reported), as docs/gradle/generation.md describes for removed output and as the IDE already did. Before, Gradle
  left them in place. Gradle and the IDE now share one decision table in core (`ModuleSync`) for writing, keeping,
  deleting and skipping generated files.
- **IDE: edits write the generated XML themselves.** A catalog change in the IDE now writes the generated XML of the
  affected modules in the same undoable step, with the generator and safety rules of the Gradle plugin (only marked
  files, hand-edited files are left alone and listed in a notification). Before, every edit started
  `kmpResourcesSync -Pmod=…`, which cost a Gradle run and invalidated the configuration cache. Gradle now runs only
  as a project sync when names in a Compose Multiplatform module change (the Compose plugin regenerates `Res.*`
  during the sync), and as `kmpResourcesSync -Pmod=…` for modules without generated files yet, whose resource
  platform only Gradle knows. *Discard edits* and the action for catalog changes outside the IDE work the same way.
- **IDE: *Apply edits to catalog* takes over attributes.** Added, changed or removed `formatted="false"` and other
  attributes (`tools:ignore`, `product`, …) become the entry's `formatted` / `xmlAttributes`, and namespace
  declarations become `xmlNamespaces`. The confirmation lists them.
- **An unreadable catalog fails the build.** Invalid YAML, unknown fields or rejected locales now make
  `kmpResourcesSync`, `generateKmpResources` and builds with `generateOnBuild` (for example `assemble`) fail with the
  problems and their file and line. Before, generation only logged a warning and the build continued with the old
  resources. Module errors such as a name clash or a hand-edited generated file still skip only that module with a
  warning.
- **The catalog is parsed once per build.** A shared Gradle build service parses and validates the catalog once and
  hands the result to the generate and check tasks of all modules; before, every module parsed and validated it on
  its own. In a load test with 300 modules and 5,000 entries, `kmpResourcesSync` takes about 8 s instead of 25 s
  locally. A catalog edit is still picked up in the next build, also with the configuration cache.
- **Docs:** CI recipe – run `./gradlew kmpResourcesCheck` as its own step before `./gradlew build`. Examples use
  plain `de` instead of `de-DE`, with a note on the Compose locale fallback. New section on merge conflicts and
  `.gitattributes` (`linguist-generated`) for generated files.
- **CI:** generated XML is compiled with the real `aapt2`, and the demo resolves strings with the real Compose
  resources runtime (locale fallback, placeholders). CI fails if the `aapt2` tests were skipped.
- **CI:** the IDE plugin tests also run against IntelliJ IDEA 2026.3.1, the newest supported IDE.
- **CI:** the Plugin Verifier always checks the newest IntelliJ IDEA 2025.3, 2026.1, 2026.2 and 2026.3 release
  (`pluginVerifierIdes` in `gradle.properties`) in addition to the IDEs the Gradle plugin recommends. On 2026.3 the
  verifier (1.411) does not resolve the `com.intellij.modules.xml` alias and reports the XML classes as unresolved;
  these problems are ignored in `ide-plugin/verifier-ignored-problems.txt` until a verifier release fixes it.
- **IDE plugin internals:** the packages left over from 1.x (`core.*`, `domain.*`, `ide.*` inside the IDE plugin) are
  gone. Code that duplicated the core library (the 1.x `ResourceType`, the folder/locale mapper and the resource
  system model) now uses the core classes; the rest moved to feature packages (`index`, `navigation`,
  `documentation`, `linter`, …). Extension IDs, index IDs, inspection names and settings stay the same.

### Fixed

- **Generated files could be written non-atomically.** When the temporary file could not be renamed (always the case
  on Windows when the target exists), the file was written directly; it is now replaced with an atomic move.
- **The Gradle `unsupported-locale` message** still said that only language and 2-letter region are supported; it now
  names the actual rule (the language must have 2 or 3 letters).
- **Renaming a namespace prefix counted as a hand edit.** The semantic hash now covers a prefixed attribute by
  namespace URI and local name, so `xmlns:t` instead of `xmlns:tools` for the same URI keeps the hash; binding the
  prefix to another URI still changes it. Files without prefixed attributes hash as before.
- **Import lost element attributes.** `formatted="false"`, `tools:ignore`, `product` and attributes in other
  namespaces were dropped, yet the report said *Safe to apply*; without `formatted="false"` the Android build failed.
  They are now imported, and attributes that differ between locales or use an undeclared namespace block the import.
- **`\u` escapes with non-ASCII digits were decoded on import.** `\u٠٠٤١` (Arabic-Indic digits) was read as `A`,
  although Compose shows it literally and AAPT2 rejects it as an invalid unicode escape. Only `0-9`, `a-f` and `A-F`
  start a unicode escape now, as in Compose and AAPT2.
- **A module with strings in both `res` and `composeResources` was only blocked by the Gradle import task.** The
  shared import core now leaves such a module out and reports it as blocking itself, so every caller is safe; the
  message is unchanged.
- **Non-breaking spaces (U+00A0) at the start or end of an Android string, or next to each other, turned into
  normal spaces or vanished on import.** Only ASCII whitespace is collapsed now, as in AAPT2.
- **Android KMP libraries:** modules with `com.android.kotlin.multiplatform.library` are detected as Android resource
  modules; new files go to `src/androidMain/res/values*/`.
- **Format argument inspection:** `R.string.*` now counts every `java.util.Formatter` specifier, so
  `stringResource(R.string.price, 9.99)` for `%1$.2f` is no longer flagged. `Res.string.*` counts only `%1$s` /
  `%1$d`. Calls with spread arguments (`*args`) are not flagged, named `formatArgs = arrayOf(…)` is counted, and
  `context.getString(R.string.x, …)` and `getString(Res.string.x, …)` are checked as well.
- **IntelliJ IDEA 2026.3: generated XML could reach the disk late.** 2026.3 may write a saved document to disk
  asynchronously, so a locale file the IDE had just created could still be empty on disk when Gradle or the
  Compose resources build read it (seen in the plugin tests). The IDE now writes generated files to disk synchronously.
- **IntelliJ IDEA 2026.3:** the plugin now declares its dependency on XML support (`com.intellij.modules.xml`).
  2026.3 moved the XML API into the bundled plugin `com.intellij.xml`, and without the dependency the duplicate-key
  inspection, the resource index and rename in resource files could fail with missing XML classes (reported by the
  Plugin Verifier for IU-263.8311.190). 2025.3 to 2026.2 are not affected.
- **Marketplace compatibility:** the plugin now declares its dependency on the bundled Gradle plugin, so IDEs
  without Gradle support (WebStorm, PyCharm, DataGrip, ...) are no longer listed as compatible; sync and import run
  Gradle tasks and do not work there.
- **A plain `~` in the catalog was read as the text "~".** A plain `~`, `null`, `Null` or `NULL` now means *not
  translated*, as documented; quoted (`"~"`, `"null"`) it stays text. The writer always quotes texts, so such texts
  round-trip unchanged.
- **`kmpResourcesImport --apply` failed for the root project `:`.** The backup path of its files started with `/`,
  so the task tried to write below the filesystem root. Backups of the root project now go to `_root/` in the backup
  folder, and every backup path is checked to stay inside the backup folder.

## [2.0.1]

Faster lookups in large projects and threading fixes; no new features. Same content as
[2.0.1-rc.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.1-rc.1), tested in a 33-module app with
1,284 entries in Android Studio 2026.2.

### Fixed

- **Generated XML banner in Android Studio 2026.2:** *Apply to catalog* and *Discard* no longer fail with a
  threading error; the link callback ran without the write-intent lock needed to save the file.
- **Cmd+B and quick documentation for `R.string.*`** without a catalog entry now find the declarations in
  `res/values*/` again; before, only `Res.string.*` was found.
- **Create resource (Alt+Enter)** adds the accessor import with a suspending write command and checks that the file
  is still valid.
- **Import:** the scan for translated `values-xx` folders shows progress, can be cancelled and stops when the
  project closes.

### Changed

- **Faster in large projects.** Resource declarations are looked up through a file index instead of parsing every
  resource XML after each change, and catalog lookups for folding, hover, Cmd+B and the format inspection no longer
  scan all entries (2,000 lookups: 169 ms → 3 ms with 5,000 entries).
- New load tests cover a project with 300 modules and 5,000 entries in the core and in the IDE plugin.

## [2.0.1-rc.1]

Release candidate for 2.0.1: faster lookups in large projects and threading fixes. No new features.

### Fixed

- **Generated XML banner in Android Studio 2026.2:** *Apply to catalog* and *Discard* no longer fail with a
  threading error; the link callback ran without the write-intent lock needed to save the file.
- **Cmd+B and quick documentation for `R.string.*`** without a catalog entry now find the declarations in
  `res/values*/` again; before, only `Res.string.*` was found.
- **Create resource (Alt+Enter)** adds the accessor import with a suspending write command and checks that the file
  is still valid.
- **Import:** the scan for translated `values-xx` folders shows progress, can be cancelled and stops when the
  project closes.

### Changed

- **Faster in large projects.** Resource declarations are looked up through a file index instead of parsing every
  resource XML after each change, and catalog lookups for folding, hover, Cmd+B and the format inspection no longer
  scan all entries (2,000 lookups: 169 ms → 3 ms with 5,000 entries).
- New load tests cover a project with 300 modules and 5,000 entries in the core and in the IDE plugin.

## [2.0.0]

KMP Resources 2.0 is a rewrite: all strings, plurals and string arrays of a multi-module project live in one
YAML catalog, `kmp-resources.yml`. A new Gradle settings plugin generates the `strings.xml` of every module from
it, and the IDE plugin becomes the editor of the catalog. This release contains everything from
[2.0.0-alpha.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.0-alpha.1),
[2.0.0-rc.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.0-rc.1) and
[2.0.0-rc.2](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.0-rc.2).

### Changed

- **Breaking: one catalog instead of per-module XML.** The IDE plugin no longer edits `strings.xml` directly.
  Existing resources move into the catalog once: in the IDE with *Import existing strings.xml files…* in the empty
  *Catalog* tab, or with `./gradlew kmpResourcesImport --default-locale=<tag> --apply`. See
  [Migrating from v1](https://robdoes-dev.github.io/kmp-resources/migration-from-v1/).
- **The import asks before it changes anything.** It adds the Gradle plugin to `settings.gradle(.kts)` and syncs
  Gradle when it is missing, asks for the language of the `values/` folders with a filterable list of all locales,
  and shows the report of a dry run (entries, files, name clashes, duplicates) before it is applied. The import is
  only applied if regenerating from the new catalog reproduces every original file.

### Added

- **Gradle settings plugin `dev.rob-does.kmp-resources`:** generates the XML of every module (Compose
  Multiplatform and Android), imports existing XML, checks the catalog in CI (`kmpResourcesCheck`) and splits or
  merges the catalog per locale. Hand-edited generated files are protected and reported.
- **Catalog table:** filter, edit, rename and merge entries across modules; name clashes, duplicates, missing
  translations and unused keys are grouped in the detail pane.
- **Manage locales:** add and remove locales and change the default locale.
- **Android `R.string` support** next to Compose `Res.string`: navigation (Cmd+B), hover, folding with a preview
  locale, "Create resource" quick fix and rename that follows module dependencies.
- **Hand edits of generated XML** can be taken over into the catalog or discarded.
- **Changes made outside the IDE** (Git, text editor) are noticed and code references can be renamed.
- **`.kmpresourcesignore`** excludes resource files managed by other tools; editable in the settings and from the
  project view.
- **Settings page** (Tools → KMP Resources), also reachable from the gear in the tool window.

### Fixed

- **Compatibility with upcoming IDE versions:** the IDE plugin uses no deprecated, internal or
  scheduled-for-removal platform APIs (checked with the IntelliJ Plugin Verifier against 2025.3 to 2026.3).

## [2.0.0-rc.2]

Second release candidate for 2.0.0. It contains everything from
[2.0.0-rc.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.0-rc.1).

### Changed

- **Import from the IDE asks before it changes anything.** *Import existing strings.xml files…* now:
  - offers to add the Gradle plugin to `settings.gradle(.kts)` and syncs Gradle when it is missing, instead of
    failing with "Task 'kmpResourcesImport' not found";
  - asks for the language of the `values/` folders with a list of locales and shows the translations it found
    (`values-de` …), which cannot be the default;
  - runs a dry run first and shows the report (entries, files, name clashes, duplicates); the import is applied
    only after you confirm it.

## [2.0.0-rc.1]

Release candidate for 2.0.0. It contains everything from [2.0.0-alpha.1](https://github.com/robdoes-dev/kmp-resources/releases/tag/2.0.0-alpha.1).

### Fixed

- **Compatibility with upcoming IDE versions:** the IDE plugin no longer uses deprecated, internal or
  scheduled-for-removal platform APIs (checked with the IntelliJ Plugin Verifier against 2025.3 to 2026.3).

## [2.0.0-alpha.1]

KMP Resources 2.0 is a rewrite: all strings, plurals and string arrays of a multi-module project live in one
YAML catalog, `kmp-resources.yml`. A new Gradle settings plugin generates the `strings.xml` of every module from
it, and the IDE plugin becomes the editor of the catalog.

### Changed

- **Breaking: one catalog instead of per-module XML.** The IDE plugin no longer edits `strings.xml` directly. Run
  `./gradlew kmpResourcesImport --default-locale=<tag> --apply` once to move existing resources into the catalog
  (a dry run without `--apply` shows what would change).

### Added

- **Gradle settings plugin `dev.rob-does.kmp-resources`:** generates the XML of every module (Compose
  Multiplatform and Android), imports existing XML, checks the catalog in CI (`kmpResourcesCheck`) and splits or
  merges the catalog per locale. Hand-edited generated files are protected and reported.
- **Catalog table:** filter, edit, rename and merge entries across modules; name clashes, duplicates, missing
  translations and unused keys are grouped in the detail pane.
- **Manage locales:** add and remove locales and change the default locale.
- **Android `R.string` support** next to Compose `Res.string`: navigation (Cmd+B), hover, folding with a preview
  locale, "Create resource" quick fix and rename that follows module dependencies.
- **Hand edits of generated XML** can be taken over into the catalog or discarded.
- **Changes made outside the IDE** (Git, text editor) are noticed and code references can be renamed.
- **`.kmpresourcesignore`** excludes resource files managed by other tools; editable in the settings and from the
  project view.
- **Settings page** (Tools → KMP Resources), also reachable from the gear in the tool window.

## [1.1.1]

### Fixed

- **Locale Creation:** Fixed an issue where adding a new locale to an Android native module incorrectly duplicated non-string resource files (like `colors.xml` or `splash.xml`) into the new localized `values` directory. The plugin now strictly creates only the necessary `strings.xml` file.

## [1.1.0]

### Added

- **Advanced Locale Management:** You can now safely **Edit** (rename) and **Remove** translation locales directly from the Editor Toolbar or Tool Window.
- **Strict BCP 47 Validation:** The plugin now strictly enforces BCP 47 language tags (e.g., `zh-Hant`, `de-AT`) and automatically maps them to the correct Android folder formats (`values-b+zh+Hant`, `values-de-rAT`).
- **Android Native Prep:** A massive under-the-hood architecture overhaul. The plugin now dynamically detects your project structure, paving the way for full native Android (`res/values`) support alongside Compose Multiplatform (`composeResources`).

### Fixed

- **IDE Startup Performance:** Optimized the Tool Window initialization to ensure zero-overhead during IDE startup.
- **API Compliance:** Resolved several Plugin Verifier warnings by migrating to modern IntelliJ Platform APIs (`ReadAction.compute`, `GotoDeclarationHandlerBase`).
- **Indexing:** Fixed an issue where the internal resource cache would not invalidate correctly upon system changes.
- **Hardcoded Paths:** Completely eliminated hardcoded path assumptions, making inspections and quick-fixes significantly more robust.
-

## [1.0.0]

### Added

- **KMP Resources Table Editor:** A dedicated UI to view, filter, and inline-edit strings, plurals, and string-arrays side-by-side. Includes **Go to Declaration (Cmd+B)** support to jump from Kotlin code directly into the editor.
- **Smart Locale Management:** Add new translation locales via a searchable popup (with flag emojis). Automatically creates `values-***` directories and XML files across all project modules.
- **Tool Window & Diagnostics:** A project-wide overview displaying all modules, highlighting **unused keys**, and detecting **missing translations** in real-time.
- **Safe Key Renaming:** Integrated refactoring that updates all Kotlin usages (`Res.string.*`) and handles necessary imports when a key is renamed in the editor.
- **Real-time Inspections:**
  - **Format Argument Linter:** Detects missing or mismatched format arguments (like `%1$s` or `%d`) in Compose Multiplatform code with IDE highlighting.
  - **Duplicate Key Detector:** Prevents build errors by flagging duplicate resource keys within the same XML file.
- **"Create Resource" Quick Fix:** Create missing resources on the fly. Type a non-existent key in Kotlin, hit **Alt+Enter**, and instantly generate the XML tag, trigger a Gradle sync, and add imports.
- **Quick Documentation:** Hover over resource references in Kotlin to see values, types, and navigate through available translations.

[Unreleased]: https://github.com/robdoes-dev/kmp-resources/compare/2.1.0...HEAD
[2.1.0]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.1...2.1.0
[2.1.0-rc.5]: https://github.com/robdoes-dev/kmp-resources/compare/2.1.0-rc.4...2.1.0-rc.5
[2.1.0-rc.4]: https://github.com/robdoes-dev/kmp-resources/compare/2.1.0-rc.3...2.1.0-rc.4
[2.1.0-rc.3]: https://github.com/robdoes-dev/kmp-resources/compare/2.1.0-rc.2...2.1.0-rc.3
[2.1.0-rc.2]: https://github.com/robdoes-dev/kmp-resources/compare/2.1.0-rc.1...2.1.0-rc.2
[2.1.0-rc.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.1...2.1.0-rc.1
[2.0.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0...2.0.1
[2.0.1-rc.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0...2.0.1-rc.1
[2.0.0]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.1...2.0.0
[2.0.0-rc.2]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0-rc.1...2.0.0-rc.2
[2.0.0-rc.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0-alpha.1...2.0.0-rc.1
[2.0.0-alpha.1]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.1...2.0.0-alpha.1
[1.1.1]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.0...1.1.1
[1.1.0]: https://github.com/robdoes-dev/kmp-resources/compare/1.0.0...1.1.0
[1.0.0]: https://github.com/robdoes-dev/kmp-resources/commits/1.0.0
