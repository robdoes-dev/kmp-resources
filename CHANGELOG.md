# Changelog

## [Unreleased]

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

[Unreleased]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.1...HEAD
[2.0.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0...2.0.1
[2.0.1-rc.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0...2.0.1-rc.1
[2.0.0]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.1...2.0.0
[2.0.0-rc.2]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0-rc.1...2.0.0-rc.2
[2.0.0-rc.1]: https://github.com/robdoes-dev/kmp-resources/compare/2.0.0-alpha.1...2.0.0-rc.1
[2.0.0-alpha.1]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.1...2.0.0-alpha.1
[1.1.1]: https://github.com/robdoes-dev/kmp-resources/compare/1.1.0...1.1.1
[1.1.0]: https://github.com/robdoes-dev/kmp-resources/compare/1.0.0...1.1.0
[1.0.0]: https://github.com/robdoes-dev/kmp-resources/commits/1.0.0
