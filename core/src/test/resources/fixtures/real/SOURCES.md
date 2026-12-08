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

## Compose Multiplatform fixtures

Unmodified `composeResources` files from open-source Compose Multiplatform projects, taken on 2026-12-07 the same way
(last commit that touched the path on the default branch). `RealFixtureImportTest` reads every `.xml` file of their
`composeResources/values*` folders, as the Gradle import task does for `src/commonMain/composeResources`.

| Fixture | Repository | Path | Commit | License | Features |
|---|---|---|---|---|---|
| `kotlinconf/composeResources/values/strings.xml` | [JetBrains/kotlinconf-app](https://github.com/JetBrains/kotlinconf-app) | `app/shared/src/commonMain/composeResources/values/strings.xml` | `34376cd1536d3250966673d693263022db541e7b` | Apache-2.0 | plurals, positional placeholders |
| `kotlinconf/composeResources/values-de/strings.xml` | [JetBrains/kotlinconf-app](https://github.com/JetBrains/kotlinconf-app) | `app/shared/src/commonMain/composeResources/values-de/strings.xml` | `34376cd1536d3250966673d693263022db541e7b` | Apache-2.0 | locale folder |
| `alkaa/composeResources/values/strings.xml` | [igorescodro/alkaa](https://github.com/igorescodro/alkaa) | `resources/src/commonMain/composeResources/values/strings.xml` | `2e4c17dbd555108de39c0d1e64da6cfd5dd58dbf` | Apache-2.0 | |
| `alkaa/composeResources/values/plurals.xml` | [igorescodro/alkaa](https://github.com/igorescodro/alkaa) | `resources/src/commonMain/composeResources/values/plurals.xml` | `d4f3395fd0aff53d91ab77451dc997442611dac3` | Apache-2.0 | plurals in a separate file |
| `alkaa/composeResources/values-pt-rBR/strings.xml` | [igorescodro/alkaa](https://github.com/igorescodro/alkaa) | `resources/src/commonMain/composeResources/values-pt-rBR/strings.xml` | `2e4c17dbd555108de39c0d1e64da6cfd5dd58dbf` | Apache-2.0 | region folder |
| `alkaa/composeResources/values-pt-rBR/plurals.xml` | [igorescodro/alkaa](https://github.com/igorescodro/alkaa) | `resources/src/commonMain/composeResources/values-pt-rBR/plurals.xml` | `d4f3395fd0aff53d91ab77451dc997442611dac3` | Apache-2.0 | two strings that `strings.xml` of the same folder defines too |
| `maplibre-compose/composeResources/values/strings.xml` | [maplibre/maplibre-compose](https://github.com/maplibre/maplibre-compose) | `lib/maplibre-compose/src/commonMain/composeResources/values/strings.xml` | `567bacf15da59414c1f0c42e53f677e89184562f` | BSD-3-Clause | |
| `maplibre-compose/composeResources/values-en/strings.xml` | [maplibre/maplibre-compose](https://github.com/maplibre/maplibre-compose) | `lib/maplibre-compose/src/commonMain/composeResources/values-en/strings.xml` | `3da3ac3adb847451eb0c7e0015d88b49af45df6c` | BSD-3-Clause | `values-en` next to `values` |
| `maplibre-compose/composeResources/values-de/strings.xml` | [maplibre/maplibre-compose](https://github.com/maplibre/maplibre-compose) | `lib/maplibre-compose/src/commonMain/composeResources/values-de/strings.xml` | `1370dfc24ef564da321b786b1d70da38a436b726` | BSD-3-Clause | locale folder |
| `maplibre-compose/composeResources/values-b+sr+Latn/strings.xml` | [maplibre/maplibre-compose](https://github.com/maplibre/maplibre-compose) | `lib/maplibre-compose/src/commonMain/composeResources/values-b+sr+Latn/strings.xml` | `75d631a4fef61e73af8933e93a8e83d73b3c4700` | BSD-3-Clause | BCP 47 script folder |
| `maplibre-compose/composeResources/values-b+zh+Hant/strings.xml` | [maplibre/maplibre-compose](https://github.com/maplibre/maplibre-compose) | `lib/maplibre-compose/src/commonMain/composeResources/values-b+zh+Hant/strings.xml` | `75d631a4fef61e73af8933e93a8e83d73b3c4700` | BSD-3-Clause | BCP 47 script folder |

## Synthetic fixtures

Hand-made, not taken from any project. They cover cases that the real files above do not show.

| Fixture | Why |
|---|---|
| `synthetic/res/values/strings.xml` | The exact AAPT2 case `%s von %s` with `formatted="false"` (fact F4) and an element-level `tools:ignore` (fact F5) in one small file. |
| `synthetic/res/values-night/strings.xml` | A `values-night` qualifier folder that contains strings; no real `values-night` file with strings was found. |
| `synthetic-item-attributes/res/values/strings.xml` | `tools:ignore` on an `<item>` of a `<plurals>` (next to `quantity`) and of a `<string-array>`; none of the real files above has an attribute other than `quantity` on an item. |
| `synthetic-plural-quantity/res/values/strings.xml` | A plural `<item>` with an unknown `quantity` (`ones`) and one without `quantity`; the real files above only use valid categories. |
| `synthetic-item-children/res/values/strings.xml` | A `<plurals>` with the same `quantity` twice, and an element other than `<item>` inside a `<plurals>` and a `<string-array>`; none of the real files above has either. |
