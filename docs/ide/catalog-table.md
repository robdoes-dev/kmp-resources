# Catalog table

The *Catalog* tab of the **KMP Resources** tool window shows the whole catalog as one table.

![The catalog table with status icons, one column per locale, modules and comments](../assets/screenshots/catalog-table.png)

## Columns

| Column | Content |
|---|---|
| Status | Icon for the most important finding of the row, see [Status icons](#status-icons). The tooltip explains all findings. |
| Key | The resource name, as used in `Res.string.<name>`. |
| Translatable | Unchecked for `translatable: false`. |
| *one column per locale* | The value in that locale. Plurals and arrays are shown in a compact form. |
| Modules | The modules the entry is generated into. **Click** to change them. |
| Comment | The `context` for translators. |

Click a column header to sort. The counter next to the filter shows how many entries match, e.g. *42 of 1287
entries*.

## Search and filters

The search field matches keys, texts and modules. The filter selects what is shown:

| Filter | Shows |
|---|---|
| All entries | Everything, including read-only rows from ignored files. |
| With problems | Entries with at least one error or warning. |
| Name clashes | Entries whose name exists with different texts in other modules, and entries that collide within one module. Grouped by name. |
| Duplicate values | Entries with the same type and default text under different names. Grouped by text. |
| Missing translations | Entries that are not translated into at least one locale. |
| Unused keys | Entries whose resource is not referenced as `Res.<type>.<name>` (or `R.<type>.<name>`) anywhere in the project's Kotlin code. Computed in the background after indexing. |
| Ignored (read-only) | String resources from files excluded by `.kmpresourcesignore`. |

In the grouped filters, every second group has a subtle background, so the members of a group are visibly together.

![The Name clashes filter: variants of the same name grouped, with the comparison in the detail pane](../assets/screenshots/catalog-clashes.png)

!!! note "Unused keys"
    The usage check is by resource name: a name used in one module counts for all entries with that name.
    References built dynamically (e.g. via reflection or string concatenation) cannot be found.

## Status icons

| Icon | Meaning |
|---|---|
| red circle | Error – the module(s) of this entry are not generated until it is fixed. |
| red triangle | Name clash with entries in other modules. |
| yellow triangle | Warning, e.g. missing translation or missing plural form. |
| blue *i* | Same text as another entry under a different name (merge candidate). |
| lock | Read-only row from an ignored file. |

Clash and duplicate markers can be turned off in the [settings](settings.md).

## Detail pane

The pane below the table explains the selected entry: its id, all problems with their meaning, and – for clashes and
duplicates – a side-by-side comparison of the related entries with their texts per locale. Ids in the pane are
links: click one to jump to that entry (the filter switches to *All entries* if needed).

## Working with rows

| Action | How |
|---|---|
| Edit an entry | Double-click, <kbd>Enter</kbd>, toolbar *Edit Entry…* or context menu |
| Add an entry | Toolbar *New Entry…* (preselects the modules of the selected row) |
| Change modules | Click the *Modules* cell |
| Delete entries | Select one or more rows, <kbd>Delete</kbd> / <kbd>Backspace</kbd>, toolbar or context menu |
| Open the file of an ignored row | Double-click or <kbd>Enter</kbd> |

Multiple rows can be selected for deleting. Ignored rows cannot be edited or deleted. Details:
[Editing and renaming](editing-and-rename.md).
