# YAML format

The catalog is a YAML file in the project root, `kmp-resources.yml` by default. This page is the complete reference
of `schemaVersion: 1`.

!!! tip "Edit through the IDE"
    The catalog is meant to be edited with the IDE plugin (or tooling that writes valid catalogs). The parser is
    strict, and every save from the IDE rewrites the files in one canonical, diff-friendly form. Hand edits are
    possible, but unknown fields or typos are errors, and an invalid catalog stops generation until it is fixed.

## Complete example

```yaml title="kmp-resources.yml"
# KMP Resources catalog – single source of truth for string resources. Edit via the KMP Resources IDE plugin.
schemaVersion: 1
defaultLocale: en-US
locales:
  - en-US
  - de
settings:
  layout: auto
  splitThreshold:
    maxEntries: 500
    maxLocales: 4
  defaultFileName: "strings.xml"
strings:
  generic_save:                       # shared entry: plain id = resource name
    type: string
    context: "Label of every save button"
    modules:
      - ":feature:auth"
      - ":feature:settings"
    values:
      en-US: "Save"
      de: "Speichern"
  ":feature:timer/remaining":         # module-specific entry: ":module/name"
    type: plural
    modules:
      - ":feature:timer"
    values:
      en-US:
        one: "%1$d minute left"
        other: "%1$d minutes left"
      de:
        one: "Noch %1$d Minute"
        other: "Noch %1$d Minuten"
  ":feature:timer/weekdays":
    type: array
    modules:
      - ":feature:timer"
    values:
      en-US:
        - "Mon"
        - "Tue"
      de:
        - "Mo"
        - "Di"
  app_name:
    type: string
    translatable: false
    modules:
      - ":app"
    values:
      en-US: "Momentum"
```

## Root fields

| Field | Required | Description |
|---|---|---|
| `schemaVersion` | yes | Integer. Currently `1`. A higher version than the plugin supports is an error ("please update the plugin"). |
| `defaultLocale` | yes | BCP 47 tag of the language in the unqualified `values/` directories, e.g. `en-US`. |
| `locales` | no | All locales of the project. The default locale is always included, even if it is missing from the list. |
| `settings` | no | Team settings, see [below](#settings). Defaults apply when omitted. |
| `xmlNamespaces` | no | Namespace URIs by prefix for prefixed [`xmlAttributes`](#xml-attributes), e.g. `my: "urn:example:custom"`. `tools` is predefined and needs no entry. |
| `strings` | no | The entries, keyed by id. May be empty (`strings: {}`). |

Any other field is reported as an error.

### Locales

Locales are BCP 47 language tags with language, optional script and optional region: `en`, `de-DE`, `pt-BR`,
`zh-Hant-TW`. Tags are normalized (`de_de` → `de-DE`). Variants and extensions (`de-DE-1996`, `en-US-u-ca-…`) are
rejected because neither Android nor Compose Multiplatform can express them as resource qualifiers.

How a locale becomes a directory name depends on the module:

| Locale | Android (`res/`) | Compose Multiplatform (`composeResources/`) |
|---|---|---|
| default locale | `values` | `values` |
| `de` | `values-de` | `values-de` |
| `de-DE` | `values-de-rDE` | `values-de-rDE` |
| `zh-Hant` | `values-b+zh+Hant` | `values-b+zh+Hant` (Compose 1.12+) |
| `zh-Hant-TW` | `values-b+zh+Hant+TW` | `values-b+zh+Hant+TW` (Compose 1.12+) |
| `es-419` | `values-b+es+419` | `values-b+es+419` (Compose 1.12+) |

Compose Multiplatform reads the BCP 47 form `values-b+…` for scripts and numeric regions since **1.12.0**
([PR #5582](https://github.com/JetBrains/compose-multiplatform/pull/5582),
[`GeneratedResClassSpec.kt`](https://github.com/JetBrains/compose-multiplatform/blob/master/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/GeneratedResClassSpec.kt)).
Older Compose versions stop the build with *contains unknown qualifier* for such a folder. KMP Resources therefore
reads the version of the module's `org.jetbrains.compose` Gradle plugin and, below 1.12.0, skips these locales for
that module with an `unsupported-locale` warning that names the version (*… update to Compose 1.12+ …*); the app
shows the default text for them, Android modules still get their folders. If the version cannot be determined (for
example when the module does not apply `org.jetbrains.compose` itself), a current Compose (1.12+) is assumed.

The IDE plugin cannot see a module's Compose version. It writes a `values-b+…` folder only into a Compose module that
already has one (so its Compose reads them) and otherwise lists the locale as skipped; run `kmpResourcesSync` once and
Gradle creates the folder if the module uses Compose 1.12+. `kmpResourcesCheck` cannot see the plugins of other
modules either and follows the same rule (a warning, not an error); the module's own `checkKmpResources` uses the
real version.

Compose accepts only two- or three-letter
language subtags, so a longer one is skipped for Compose modules (users see the default text); Android modules are not
affected.

A device locale with a script picks the folder with the same script and never one of another script: `zh-Hant-HK`
gets `values-b+zh+Hant`, but not `values-b+zh+Hans`. The numeric region `419` is matched as written; `es-MX` does not
fall back to `es-419`.

**Prefer the plain language (`de`) over a region (`de-DE`)** unless you really ship regional variants. Compose
Multiplatform looks for the exact language (and script) and region, then for the same language (and script) without
region, then uses the default values – it never falls back from `de-AT` to `de-DE` or from `zh-Hant-HK` to
`zh-Hant-TW`. With only `de-DE`, users in Austria or Switzerland see the default (e.g.
English) texts. Android 7+ would fall back to `de-DE`, Compose does not. The validator reports this as
`region-without-base-language`
([Compose source](https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.kt)).

## Entry ids and names

Every entry has an **id** (its key under `strings:`) and a **name** (the resource name in XML and in code):

- **Plain id** – `generic_save`. Used for entries that are shared by several modules. The name equals the id.
- **Module-qualified id** – `":feature:timer/remaining"`. Used for entries that belong to one module, and for
  several entries with the same name in different modules. The name is the part after the last `/`.

The name may be set explicitly with `name:` if it differs from what the id implies; the writer only writes `name:` in
that case.

Rules:

- Names consist of letters, digits, `_` and `.`, and start with a letter or `_` (Android / Compose compatible).
- In code, a `.` in a name becomes `_`: the entry `settings.title` is used as `Res.string.settings_title` (and
  `R.string.settings_title`). Two entries whose names only differ by `.` vs `_` therefore collide in the same module.
- Module paths are Gradle project paths such as `:feature:timer:presentation`, or `:` for the root project.

Which kind of id new entries get: the IDE uses `":module/name"` when the entry has exactly one module and a plain id
otherwise; existing entries keep their id scheme when renamed. The [import](../gradle/import.md) uses a plain id only when
several modules define a name and all definitions are identical. Otherwise every entry gets a module-qualified id; in a
name clash, modules with identical definitions still share one entry, whose id is qualified with the first of those
modules (e.g. `":androidApp/title"` for `:androidApp` and `:feature:timer`).

## Entry fields

| Field | Default | Description |
|---|---|---|
| `type` | `string` | `string`, `plural` or `array`. Determines the shape of every value. |
| `name` | derived from the id | Resource name in XML / code, see above. |
| `modules` | `[]` | Gradle modules this entry is generated into. An empty list is allowed but reported (`no-modules`): the entry is not generated anywhere. |
| `values` | `{}` | Translations keyed by locale, see [Values](#values). |
| `context` | – | Free text for translators and reviewers (shown in the IDE as *Comment*). Not written to XML unless `xmlComment: true`. |
| `xmlComment` | `false` | Also write `context` as an XML comment above the generated element. |
| `translatable` | `true` | `false` for texts that must not be translated (brand names, …). Rendered as `translatable="false"` and only generated for the default locale; translations of such entries are ignored with a warning. |
| `formatted` | `true` | `false` writes `formatted="false"` on the element in every locale. AAPT2 then does not check the text as a format string; it needs this for texts with several non-positional placeholders such as `"%s von %s"`, which it rejects otherwise. |
| `sourceSet` | module default | Generate into another source set of the module, e.g. `androidMain`. Normally not needed, see [Generation](../gradle/generation.md#where-files-go). |
| `xmlAttributes` | `{}` | Further attributes written on the element in every locale, see [XML attributes](#xml-attributes). |
| `duplicates` | `[]` | Ids of other entries with the same type and default value. Maintained by the tooling as a merge hint; informational only. |
| `resolution` | – | `separate` marks a [name clash](validation.md#name-clash) as intentional. |

Unknown fields, duplicate keys and values that do not match `type` are errors with file name and line.

### XML attributes

`xmlAttributes` keeps attributes that the catalog has no own field for, such as `tools:ignore` (Lint) or `product`,
so that an [import](../gradle/import.md) loses nothing. Keys are the qualified attribute names as written in XML,
values are texts; both are written quoted and sorted by name:

```yaml
xmlNamespaces:
  "my": "urn:example:custom"
strings:
  brand:
    xmlAttributes:
      "my:origin": "crowdin"
      "tools:ignore": "MissingTranslation"
    modules:
      - ":app"
    values:
      en-US: "Acme"
```

generates

```xml
<resources xmlns:my="urn:example:custom" xmlns:tools="http://schemas.android.com/tools">
    <string name="brand" my:origin="crowdin" tools:ignore="MissingTranslation">Acme</string>
</resources>
```

Rules:

- The attributes belong to the entry, not to a locale: every generated locale gets the same set.
- `name`, `translatable` and `formatted` are not allowed here (use the entry fields), and neither are namespace
  declarations (`xmlns:…`).
- A prefix other than `tools` and `xml` must be declared in the root field `xmlNamespaces`. `tools` stands for
  `http://schemas.android.com/tools` and cannot be bound to another URI.
- Each generated file declares only the namespaces its elements use, on `<resources>`.
- Compose Multiplatform reads only `name` (and `quantity` on plural items), so `formatted` and `xmlAttributes` do
  nothing there; they are still written, so files imported from Compose modules stay the same.

## Values

The default locale must have a value, otherwise the entry cannot be generated (`missing-default-value`). Every other
locale is optional: a missing value means *not translated yet*, and the app falls back to the default value at
runtime. An explicit `null` (or `~`) means the same.

=== "string"

    ```yaml
    values:
      en-US: "Hello %1$s"
      de: "Hallo %1$s"
    ```

=== "plural"

    ```yaml
    values:
      en-US:
        one: "%1$d file"
        other: "%1$d files"
    ```

    Categories are the CLDR names `zero`, `one`, `two`, `few`, `many` and `other`. `other` is required. The
    validator warns when a language usually needs more forms (e.g. `few` and `many` for Polish).

=== "array"

    ```yaml
    values:
      en-US:
        - "Low"
        - "High"
    ```

### Text rules

Catalog texts are **plain text**. Do not write XML or Android escapes:

- write `'` and `"` without backslash – the generator escapes them for Android (`\'`, `\"`), Compose needs no escape;
- a line break is a real line break (`"\n"` inside a double-quoted YAML string);
- `&`, `<` and `>` are written as-is; XML entity escaping happens during generation;
- leading, trailing and repeated spaces are preserved – the generator protects them from AAPT2 whitespace collapsing.
  AAPT2 only collapses ASCII whitespace; a non-breaking space (U+00A0) is kept as it is, also at the start or end.

A literal `\'` or `\"` in a text is almost always a leftover from old XML and is reported as `literal-escape`:
Compose Multiplatform would show the backslash in the UI.

Format arguments follow `java.util.Formatter` (`%s`, `%1$s`, `%d`, `%.2f`, `%%` for a literal percent). Every
translation must use the same arguments as the default value (`format-argument-mismatch`). Compose Multiplatform
replaces only positional `%1$s` and `%1$d`; in a Compose module the others are shown literally and reported as
[`compose-unsupported-placeholder`](validation.md).

!!! warning "No markup yet"
    Rich text markup inside a resource (`<b>`, `<i>`, `<xliff:g>`) cannot be represented in the catalog yet. The
    import refuses such files instead of silently dropping the markup.

## Settings

Team-wide settings that both Gradle and the IDE need are stored in the catalog itself:

```yaml
settings:
  layout: auto            # inline | split | auto
  splitThreshold:
    maxEntries: 500       # positive integer
    maxLocales: 4         # positive integer
  defaultFileName: "strings.xml"
  composeResourcesOutput: source   # source | build
```

| Setting | Default | Description |
|---|---|---|
| `layout` | `auto` | How the catalog is split over files. `auto` picks the layout of a new catalog from the threshold and never switches an existing one, see [File layout](layout.md). |
| `splitThreshold.maxEntries` | `500` | A catalog with more entries than this exceeds the threshold. With `auto`, a new catalog then starts with one file per locale; an existing catalog keeps its layout and gets a `split-recommended` warning. |
| `splitThreshold.maxLocales` | `4` | The same for the number of locales, the default locale included. |
| `defaultFileName` | `strings.xml` | File name for **newly created** resource files. Existing files keep their name (`string.xml`, `texts.xml`, …). Must end in `.xml`. |
| `composeResourcesOutput` | `source` | Where the XML of Compose Multiplatform modules is generated: `source` into `src/<sourceSet>/composeResources` (committed), `build` into the build directory (not committed; needs Compose Multiplatform 1.7.0+). Android `res/` is always generated into `src/`. `build` is **experimental** in 2.1. See [Generating into the build directory](../gradle/generation.md#generating-into-the-build-directory). Written only when it is `build`, so catalogs that keep the default stay readable by older plugin versions. Other values are errors. |

Build options such as the catalog location are configured in Gradle, see [Tasks and options](../gradle/tasks.md#configuration).

## Canonical form

The writer produces deterministic output so that diffs and merges stay small:

- entries sorted by id, modules sorted by path, locales in the order of `locales`, plural forms in CLDR order;
- fields always in the same order; `type`, `modules` and `values` of an entry and the `settings` block are always
  written (so every entry reads the same), the other optional fields (and `composeResourcesOutput`) only when they
  differ from the default;
- every text as a double-quoted YAML string, so no YAML type coercion (`yes`, `no`, `null`, `1.0`) can change a
  translation;
- `\n` line endings and a trailing newline.

Writing and parsing again yields the same catalog.
