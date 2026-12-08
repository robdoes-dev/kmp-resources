# Importing existing XML

`kmpResourcesImport` builds the catalog from the `strings.xml` files your modules already have. It is designed as a
safe migration: it reports first, and it only applies when regenerating from the new catalog reproduces every
original file.

```bash
./gradlew kmpResourcesImport --default-locale=en-US            # dry run: report only
./gradlew kmpResourcesImport --default-locale=en-US --apply    # migrate
```

`--default-locale` is required: it is the language of your unqualified `values/` directories.

From the IDE, the empty *Catalog* tab offers **Import existing strings.xml files…**. It adds this plugin to
`settings.gradle.kts` if it is missing, asks for the locale, runs the dry run, shows the report and runs the task with
`--apply` only after you confirm. Step by step: [Import in the IDE](../getting-started.md#import-in-the-ide).

## What is read

All XML files in `src/<sourceSet>/composeResources/values*/` and `src/<sourceSet>/res/values*/` of every module of
the build that contain string resources (`<string>`, `<plurals>`, `<string-array>`). Not imported:

- files excluded by [`.kmpresourcesignore`](../ignore-files.md);
- `values*` directories whose qualifier is not a locale, such as `values-night` or `values-v31` (listed under
  *Not imported*);
- non-string resources – they stay where they are.

## How entries are formed

For every resource name, the importer collects the definition of each module (type, `translatable` and the value of
every locale):

- **Identical definitions in several modules** become **one shared entry** with a plain id (`generic_save`) that
  lists all these modules.
- **A name that exists in one module only** becomes a module-qualified entry (`":feature:auth/login_hint"`).
- **The same name with different definitions** in different modules becomes one entry per variant
  (`":feature:auth/save"`, `":feature:task/save"`) and is reported as a *name clash*. Nothing changes in the build;
  resolve it later in the IDE.
- **Different names with the same type and default text** are recorded as merge candidates (`duplicates:`). The
  import never merges them on its own, because that would require renaming code references.

Locales are taken from the directory qualifiers (`values-de-rDE` → `de-DE`, `values-b+zh+Hant` → `zh-Hant`), and
escapes are decoded with the rules of the module's platform, so the catalog contains plain text. A source set is only
stored on an entry when it differs from where the module keeps its other resources.

## Verification

Before anything is written, the importer regenerates every imported directory from the new catalog in memory and
compares the result with the original files using the [semantic hash](generation.md#the-marker-and-the-semantic-hash).
Every directory that would change – a resource missing or a value different – is a blocking finding. Formatting,
comments and element order do not matter.

## The report

The report is printed to the console and written to `build/kmpResources/import-report.md` of the root project:

```markdown
# KMP Resources import report

- Files read: 64 in 31 module(s)
- Entries: 1287 (142 shared by several modules)
- Locales: en-US, de-DE (default en-US)

## Name clashes – same name, different texts; kept as separate entries, resolve them in the IDE (3)
- 'save': :feature:auth/save, :feature:task/save
...
✔ Safe to apply: regenerating from the catalog reproduces every original file.
```

| Section | Meaning | Blocks `--apply`? |
|---|---|---|
| *Blocking* | Data would be lost or changed – see below. | **yes** |
| *Name clashes* | Same name, different texts in different modules; kept as separate entries. | no |
| *Duplicate values* | Different names, same text; merge candidates. | no |
| *Old escapes* | `\'` or `\"` in Compose files, which Compose shows literally. Imported unchanged; fix the text in the catalog. | no |
| *Warning – tools:\* attributes differ per locale* | One line per entry whose `tools:*` attributes differ between `values*` folders; the default locale's ones are kept ([details](#attributes-that-differ-per-locale)). | no |
| *Ignored via .kmpresourcesignore* | Files excluded by the ignore file. | no |
| *Not imported* | Directories without locale qualifier, e.g. `values-night` (informational). Files that also contain non-string resources are listed here too, but they block `--apply` (see [Blocking findings](#blocking-findings)). | no |

### Blocking findings

| Finding | What to do |
|---|---|
| *… contains markup (e.g. `<b>`, `<xliff:g>`), which the catalog cannot represent yet* | Remove the markup or exclude the file for now. |
| *… mixes string resources with N other resource(s) (colors, dimens, …); move those into a separate file first* | Move colors, dimensions etc. into their own file in the same directory. |
| *… is a string here but a plural elsewhere in :module* | Use one type per name within a module. |
| *… is defined twice for 'de-DE' in :module with different values* (or *different attributes*, e.g. `product` variants) | Remove one of the definitions. |
| *… 'title' is defined twice for 'pt-BR' in :module (also in values-pt-rBR/plurals.xml); remove one of the definitions* | The same name with the same text in two files of one directory (or in one file twice). The catalog keeps one definition, so regenerating would drop the other. Remove one; Compose Multiplatform fails at runtime on such a string anyway ("has more than one file"). |
| *:module: '…' has different attributes per locale (values: formatted="false"; values-de: no attributes) …* | `formatted` and other attributes such as `product` are kept once per entry ([XML attributes](../catalog/format.md#xml-attributes)); make them the same in every `values*` folder ([example](#attributes-that-differ-per-locale)). `tools:*` attributes do not block. |
| *… 'tasks_left' has the attribute 'tools:ignore' on an &lt;item&gt;, which the catalog cannot represent yet* | Attributes on the `<item>` of a `<plurals>` or `<string-array>` are not kept, except `quantity` on plural items. Remove the attribute from the item; an attribute on the `<plurals>` or `<string-array>` element itself is kept. |
| *… 'tasks_left' has an &lt;item&gt; with an invalid quantity ('ones'); use one of zero, one, two, few, many, other* (or *missing* for an item without `quantity`) | Write `quantity` as exactly one of these categories (lower case, no spaces) or remove the item. AAPT2 rejects a missing or unknown quantity, so on Android such a file did not build before the import either. |
| *… 'tasks_left' has more than one &lt;item&gt; with the quantity 'one'; keep one* | Remove all but one item per quantity. AAPT2 rejects a duplicate quantity as well. |
| *… 'sizes' contains &lt;string&gt; next to its items; only &lt;item&gt; (and &lt;skip&gt;, &lt;eat-comment&gt;) can be imported* | A `<plurals>` or `<string-array>` may only contain `<item>`, `<skip>` and `<eat-comment>`, as in AAPT2. Turn the element into an `<item>` or remove it. |
| *… uses the attribute 'my:x', but the prefix 'my' is not declared on <resources>* | Declare the namespace on `<resources>`. |
| *… declares the namespace 'xmlns:my' on the element …* | Move the declaration to `<resources>`. |
| *The namespace prefix 'my' is bound to different URIs …* | Use one prefix per namespace URI across the imported files (`tools` only for `http://schemas.android.com/tools`). |
| *:module has string resources in both composeResources and res directories; this is not supported yet* | Keep a module's strings in one resource system. |
| *… would change after regeneration; missing: … changed: …* | Usually a consequence of one of the above; otherwise please report it. |
| XML parse errors | Fix the broken file. |

### Attributes that differ per locale

The catalog keeps `formatted` and the other attributes once per entry and writes them into every locale's file.

**`tools:*` attributes** (namespace `http://schemas.android.com/tools`) that differ between `values*` folders do not
block. The build tools remove them when they build the app, so they have "no effect on your APK size or runtime
behavior"; `tools:ignore` is read by Lint only ([Android: Tools attributes
reference](https://developer.android.com/studio/write/tool-attributes)). The catalog keeps the `tools:*` attributes of
the default locale's `values/` folder, and the report lists a warning per entry:

```xml
<!-- values/strings.xml -->
<string name="colour">Colour</string>

<!-- values-de/strings.xml -->
<string name="colour" tools:ignore="Typos">Farbe</string>
```

```text
## Warning – tools:* attributes differ per locale; the default locale's ones are kept and written into every values folder (1)
- :app: 'colour' has different tools:* attributes per locale (values-de: tools:ignore="Typos"; values: no attributes); the catalog keeps those of values (no tools:* attributes), so regenerating writes them into every values folder
```

After `--apply`, `values-de/strings.xml` is generated without `tools:ignore="Typos"`, so Lint may report the warning
that the attribute suppressed. To keep it, add `tools:ignore="Typos"` to the `values/` definition before the import, or
to the entry's `xmlAttributes` afterwards; every generated locale file then carries it. The verification that
regenerating reproduces the original files leaves the `tools:*` attributes of these entries out and compares
everything else; the generated files carry a marker hash of what was written, so the dropped attribute is not
reported as a hand edit later.

**Every other attribute** that differs between `values*` folders blocks, for example `formatted`:

```xml
<!-- values/strings.xml -->
<string name="page_of" formatted="false">%s of %s</string>

<!-- values-de/strings.xml -->
<string name="page_of">%1$s von %2$s</string>
```

```text
:app: 'page_of' has different attributes per locale (values-de: no attributes; values: formatted="false"); the catalog keeps one set per entry, so regenerating would change some files. Make them the same in every values folder first
```

Make the attributes the same in every `values*` folder before the import: add `formatted="false"` to `values-de/`,
or remove it from `values/` and use positional arguments there too.

## Applying

With `--apply` and no blocking findings, the task:

1. **backs up** every source file and an existing catalog to `build/kmpResources/backup/import-<timestamp>/`
   (one sub folder per module path, `_root/` for the root project `:`, and `catalog/` for the old catalog);
2. **writes the catalog** in the layout that `settings.layout` (default `auto`) asks for: a new catalog above the
   [split threshold](../catalog/layout.md#choosing-the-layout) gets one file per locale, otherwise one file; a catalog
   replaced with `--overwrite-catalog` keeps its layout;
3. **consolidates** directories that contain several string files into one (keeping `strings.xml` if present);
4. **takes over** the remaining files: they are rewritten with the KMP Resources marker, keeping their names. Their
   resources are unchanged – that is what the verification guarantees. Files excluded by `.kmpresourcesignore` are
   not touched.

If a catalog already exists, `--apply` stops; add `--overwrite-catalog` to replace it (the old catalog is backed up
as well).

After applying, build once, review the diff and commit the catalog together with the XML files. The diff shows the
files in their generated form – marker comment, consistent indentation and order. XML comments of the original files
are not carried over (use `context:` with `xmlComment: true` if a comment should end up in the XML); the resources
themselves are unchanged.
