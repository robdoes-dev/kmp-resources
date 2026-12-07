# Real-world fixtures

Unmodified `strings.xml` files from open-source Android apps, used to test the importer against real input.
Each file is byte-identical to the file at the listed commit (the last commit that touched the path on the default
branch when the fixture was taken, 2026-12-06).

| Fixture | Repository | Path | Commit | License | Features |
|---|---|---|---|---|---|
| `barcodeeye/res/values/strings.xml` | [BarcodeEye/BarcodeEye](https://github.com/BarcodeEye/BarcodeEye) | `res/values/strings.xml` | `cac1c81e672523e1ac6ebe123bc661ac96d3568b` | Apache-2.0 | `formatted="false"` on a text with several non-positional `%s`/`%f`/`%t` |
| `dictionary/res/values/strings.xml` | [rdoeffinger/Dictionary](https://github.com/rdoeffinger/Dictionary) | `res/values/strings.xml` | `2a4b73528cb7d1d995d4621ce1b8e04350846889` | Apache-2.0 | `formatted="false"` together with `translatable="false"` |
| `dictionary/res/values-de/strings.xml` | [rdoeffinger/Dictionary](https://github.com/rdoeffinger/Dictionary) | `res/values-de/strings.xml` | `f18dd2d3e16558de54486a1d9b233411912bc3f1` | Apache-2.0 | locale folder |
| `aosp-calendar/res/values/strings.xml` | [aosp-mirror/platform_packages_apps_calendar](https://github.com/aosp-mirror/platform_packages_apps_calendar) | `res/values/strings.xml` | `b4e402b5aa977734e330ff97a6ad9608f89a82d4` | Apache-2.0 (file header and repo `NOTICE`) | `xliff:g`, `product="tablet"` / `product="default"`, `<skip />`, plurals, string-array |
| `aosp-calendar/res/values-mcc262/strings.xml` | [aosp-mirror/platform_packages_apps_calendar](https://github.com/aosp-mirror/platform_packages_apps_calendar) | `res/values-mcc262/strings.xml` | `f457b754ef8da1b05eba733b99a4892f714178c1` | Apache-2.0 (file header and repo `NOTICE`) | non-locale qualifier folder (`mcc262`) |
| `thunderbird-openpgp/res/values/strings.xml` | [thunderbird/thunderbird-android](https://github.com/thunderbird/thunderbird-android) | `plugins/openpgp-api-lib/openpgp-api/src/main/res/values/strings.xml` | `6bf860af7d19fe0e35c82209381bc82b06a554e0` | Apache-2.0 | CDATA section, quoted texts |
| `tetherfusenet/res/values/strings.xml` | [pyamsoft/tetherfusenet](https://github.com/pyamsoft/tetherfusenet) | `ui/src/main/res/values/strings.xml` | `40f88e710d4da62de3890f06c7ae58d51c27ad08` | Apache-2.0 | element-level `tools:ignore`, multi-line start tags, string-array |

## Synthetic fixtures

Hand-made, not taken from any project. They cover cases that the real files above do not show.

| Fixture | Why |
|---|---|
| `synthetic/res/values/strings.xml` | The exact AAPT2 case `%s von %s` with `formatted="false"` (fact F4) and an element-level `tools:ignore` (fact F5) in one small file. |
| `synthetic/res/values-night/strings.xml` | A `values-night` qualifier folder that contains strings; no real `values-night` file with strings was found. |
| `synthetic-item-attributes/res/values/strings.xml` | `tools:ignore` on an `<item>` of a `<plurals>` (next to `quantity`) and of a `<string-array>`; none of the real files above has an attribute other than `quantity` on an item. |
| `synthetic-plural-quantity/res/values/strings.xml` | A plural `<item>` with an unknown `quantity` (`ones`) and one without `quantity`; the real files above only use valid categories. |
| `synthetic-item-children/res/values/strings.xml` | A `<plurals>` with the same `quantity` twice, and an element other than `<item>` inside a `<plurals>` and a `<string-array>`; none of the real files above has either. |
