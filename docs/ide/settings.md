# Settings

**Settings → Tools → KMP Resources**

![The KMP Resources settings page](../assets/screenshots/settings.png)

## Project

| Setting | Description |
|---|---|
| Catalog file | Path of the catalog relative to the project root. Empty = `kmp-resources.yml`. Must match `kmpResources.catalogFile` in `settings.gradle.kts` if you changed it there. Stored in `.idea/kmpResources.xml`, so it can be shared via VCS. |

Layout, split threshold and the file name for new resource files are **team settings stored in the catalog itself**
([`settings:` block](../catalog/format.md#settings)), so Gradle and every IDE agree.

## Ignored Files (.kmpresourcesignore)

A checkbox list of every resource XML file KMP Resources can see (XML files in `values*` directories of the modules;
files it generates itself are not listed). Checked files are ignored. Below it is the rule text of the project's
[`.kmpresourcesignore`](../ignore-files.md) for patterns; list and text stay in sync. Applying the settings writes the
file (undoable) and saves it to disk, so Gradle sees the change immediately. The catalog view reloads right away.

The same can be done from the project view: right-click an XML file → *Ignore in KMP Resources*.

## Editing

These are personal preferences (per developer, for all projects).

| Setting | Default | Description |
|---|---|---|
| Regenerate affected modules after saving | on | After every change in the IDE, write the generated XML of the affected modules in the same undoable step (Gradle only for new Compose accessor names and for modules the IDE cannot generate, see [How the IDE keeps in sync](overview.md#how-the-ide-keeps-in-sync)). When off, a notification reminds you to sync. |
| Update Res accessors after edits | Batched | When a new, renamed or removed entry changes the `Res.*` names of a Compose Multiplatform module, Gradle runs only the module's accessor tasks (see [How the IDE keeps in sync](overview.md#how-the-ide-keeps-in-sync)). **Batched**: one run 1.5 s after the last edit, for all modules changed in the meantime. **Immediately**: the run starts right after each edit. **Off**: no Gradle run; the accessors follow with the next build or Gradle sync. In every mode only one run is in flight at a time. |
| Ask before discarding unsaved changes in edit dialogs | on | Confirmation when closing the edit dialog with changes. |
| Mark name clashes and duplicate values in the table | on | Show the clash and duplicate icons in the status column. |

## Code

| Setting | Default | Description |
|---|---|---|
| Show all translations in the quick documentation | on | When off, the popup only shows the default locale and the preview locale. |
| Fold `Res.string.*` / `R.string.*` references in the editor to their text | off | Shows `Res.string.title` as `"Settings"` (strings and the `other` form of plurals). Takes effect when a file is reopened or edited. See [Code insight](code-insight.md#folding). |
| Preview locale | empty | Locale for folding and the compact quick documentation, e.g. `de`. `de-DE` also matches a catalog locale `de`. Empty or unknown: the default locale. |

## Configured in the IDE

Shortcuts, inspection severities and notification styles are configured with the IDE's own settings; the page links
to **Keymap**, **Inspections** and **Notifications** (group *KMP Resources*: balloon, log only or off).
