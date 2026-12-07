# Comparison

There are good tools for string resources in Kotlin and Android. Most of them solve a different part of the problem.
This page is meant to help you decide – it reflects our research **as of December 2026**; if something is outdated or
wrong, please [open an issue](https://github.com/robdoes-dev/kmp-resources/issues).

## In short

KMP Resources combines three things that we have not found together elsewhere:

1. **one catalog for all modules**, where every entry lists the modules it belongs to;
2. **generation into the modules' normal resource XML**, with detection of manual edits;
3. **IDE refactoring** on top of that catalog – rename with references and imports, navigation, validation across
   modules.

If you have one module, or a translation platform is already your source of truth and you do not need module
assignment or refactoring, one of the tools below may be all you need.

## Compose Multiplatform resources

The official resource system of Compose Multiplatform: XML in `composeResources/values*` per module, generated `Res`
accessors.

**Relationship:** KMP Resources *builds on* it. The generated files are standard Compose resources; `Res.string.*`,
`stringResource(…)` and the accessor generation stay exactly the same. KMP Resources adds the central catalog,
cross-module validation and IDE editing.

## Android Studio Translations Editor

Built into Android Studio: a table of the `strings.xml` files of a module with all locales, adding keys, marking
missing translations and `translatable`.

**Difference:** works per module and on `res/` only; no central catalog across modules, no Compose Multiplatform
resources, no key rename.

## IDE plugins for Compose resources

Plugins such as *StringSmith*, *Resource Locator* or *Compose Resources Kit* add extraction to `strings.xml`, key
rename, navigation from `Res.string.x` to XML, or inspections for unused strings and format arguments. The official
Kotlin Multiplatform IDE plugin also provides navigation and completion for Compose resources.

**Difference:** they work on the XML files of each module. None of them, as far as we know, has a catalog that spans
modules or generates the XML.

## Translation table plugins

Two JetBrains Marketplace plugins show the strings of a module as a table of keys against locales:

- **[KMP Translations Hub](https://plugins.jetbrains.com/plugin/35376-kmp-translations-hub)** – a "Translations"
  editor tab on Compose (`composeResources`), Android (`res/values`) and Xcode (`Localizable.xcstrings`) string
  files. Adds, renames and deletes keys across locales, checks missing translations, placeholders and unused keys,
  offers machine translation, CSV/XLIFF import and export, and synchronization with Crowdin, Lokalise and POEditor.
- **[Compose Multiplatform Translations](https://plugins.jetbrains.com/plugin/33682-compose-multiplatform-translations)**
  – a tool window with a translation grid per resource set (e.g. `commonMain`) for `composeResources` only, with
  filters for missing translations and checks for orphan and duplicate keys and placeholders.

**Difference:** both edit the existing XML of one module or resource set at a time. KMP Resources keeps one catalog
for all modules, checks name clashes and duplicates across modules, and the Gradle task `kmpResourcesCheck` fails the
CI build when the generated files and the catalog disagree. Machine translation and a live platform sync are not
part of KMP Resources; translations are exchanged as XLIFF files ([Translation platforms](translation.md)).

## moko-resources, Lyricist, libres

Alternative resource systems for Kotlin Multiplatform:

- **moko-resources** – its own `MR` resource system per module, covering more than strings;
- **Lyricist** – strings defined as Kotlin code (data classes), generated with KSP;
- **libres** – its own resource folder and `MainRes` accessors.

**Difference:** they *replace* the platform resource systems with their own model. KMP Resources keeps Compose and
Android resources and only changes where the texts are maintained.

## YAML / spreadsheet generators

Gradle plugins such as **Kloca** (YAML → Android XML and iOS strings) or **sheet-happens** (Google Sheets → XML)
generate resource files from another format.

**Difference:** they are configured per module and have no IDE part. KMP Resources has one catalog for all modules,
imports existing XML with verification, and edits the catalog in the IDE.

## Translation management platforms

**Crowdin, Lokalise, Phrase, Tolgee** and others manage the translation workflow: translators, translation memory,
machine translation, reviews, over-the-air updates. They synchronize resource files via CLI, Gradle or IDE plugins.

**Relationship:** complementary. They manage *translations*; KMP Resources manages *keys, modules and code*. To
combine them, decide which side is the master – see the [FAQ](faq.md#can-i-use-it-together-with-crowdin-lokalise-phrase-or-tolgee).
Files are exchanged as XLIFF 1.2 ([Translation platforms](translation.md)); a live synchronization with hosted
string services is an idea for the [future](roadmap.md).
