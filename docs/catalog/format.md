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
  - de-DE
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
      de-DE: "Speichern"
  ":feature:timer/remaining":         # module-specific entry: ":module/name"
    type: plural
    modules:
      - ":feature:timer"
    values:
      en-US:
        one: "%d minute left"
        other: "%d minutes left"
      de-DE:
        one: "Noch %d Minute"
        other: "Noch %d Minuten"
  ":feature:timer/weekdays":
    type: array
    modules:
      - ":feature:timer"
    values:
      en-US:
        - "Mon"
        - "Tue"
      de-DE:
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
| `zh-Hant-TW` | `values-b+zh+Hant+TW` | *not supported – skipped with a warning* |
| `es-419` | `values-b+es+419` | *not supported – skipped with a warning* |

For you this means: Compose modules get no file for such a locale, so users with that language see the default
text; Android modules are not affected.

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
otherwise; existing entries keep their id scheme when renamed. The [import](../gradle/import.md) uses a plain id when
several modules have identical definitions of a name, and module-qualified ids for everything else.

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
| `sourceSet` | module default | Generate into another source set of the module, e.g. `androidMain`. Normally not needed, see [Generation](../gradle/generation.md#where-files-go). |
| `duplicates` | `[]` | Ids of other entries with the same type and default value. Maintained by the tooling as a merge hint; informational only. |
| `resolution` | – | `separate` marks a [name clash](validation.md#name-clash) as intentional. |

Unknown fields, duplicate keys and values that do not match `type` are errors with file name and line.

## Values

The default locale must have a value, otherwise the entry cannot be generated (`missing-default-value`). Every other
locale is optional: a missing value means *not translated yet*, and the app falls back to the default value at
runtime. An explicit `null` (or `~`) means the same.

=== "string"

    ```yaml
    values:
      en-US: "Hello %1$s"
      de-DE: "Hallo %1$s"
    ```

=== "plural"

    ```yaml
    values:
      en-US:
        one: "%d file"
        other: "%d files"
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

A literal `\'` or `\"` in a text is almost always a leftover from old XML and is reported as `literal-escape`:
Compose Multiplatform would show the backslash in the UI.

Format arguments follow `java.util.Formatter` (`%s`, `%1$s`, `%d`, `%.2f`, `%%` for a literal percent). Every
translation must use the same arguments as the default value (`format-argument-mismatch`).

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
```

| Setting | Default | Description |
|---|---|---|
| `layout` | `auto` | How the catalog is split over files, see [File layout](layout.md). |
| `splitThreshold.maxEntries` | `500` | With `auto`: more entries than this switch to one file per locale. |
| `splitThreshold.maxLocales` | `4` | With `auto`: more locales than this switch to one file per locale. |
| `defaultFileName` | `strings.xml` | File name for **newly created** resource files. Existing files keep their name (`string.xml`, `texts.xml`, …). Must end in `.xml`. |

Build options such as the catalog location are configured in Gradle, see [Tasks and options](../gradle/tasks.md#configuration).

## Canonical form

The writer produces deterministic output so that diffs and merges stay small:

- entries sorted by id, modules sorted by path, locales in the order of `locales`, plural forms in CLDR order;
- fields always in the same order, optional fields only when they differ from the default;
- every text as a double-quoted YAML string, so no YAML type coercion (`yes`, `no`, `null`, `1.0`) can change a
  translation;
- `\n` line endings and a trailing newline.

Writing and parsing again yields the same catalog.
