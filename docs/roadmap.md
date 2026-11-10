# Roadmap

KMP Resources 2.0 is in alpha. These are the next steps, roughly in priority order. Nothing here is a promise of a
date – follow the [issues](https://github.com/Robert-P-M/kmp_resources/issues) for the current state.

## Next

- **Merge entries** – select several rows (name clashes or duplicate values) and merge them into one entry,
  including the rename of all code references.
- **Locale management in the IDE** – add a locale; remove a locale with a warning that shows how many translations
  are affected and asks you to type the locale code to confirm.
- **Ignore files from the IDE** – mark a resource XML as ignored directly from the catalog or from a list of the
  project's resource files, instead of editing `.kmpresourcesignore` by hand.
- **Manual edits in XML** – an inspection on generated files that were edited by hand, with quick fixes to move the
  change into the catalog or discard it.
- **External changes** – a banner when the catalog changed outside the IDE (Git checkout, another tool) with an
  offer to sync, and detection of keys that were renamed outside the IDE so code references can follow.
- **Read-only YAML editor** – open the catalog files read-only with a banner pointing to the catalog table.

## Later

- Code folding of `Res.string.*` to its text and a preview locale (the settings already exist).
- Rename support for Java sources (`R.string.*` in `.java` files).
- Markup (`<b>`, `<xliff:g>`) in texts.
- Modules with strings in both `composeResources` and `res`.
- A tested compatibility matrix for AGP, Compose Multiplatform and IDE versions.

## Ideas (out of scope for now)

- **Sync with hosted strings** – connect the catalog with translation platforms or hosted string services.
