# Quality and testing

KMP Resources rewrites resource files in your project, so its tests check the output with the tools that read it:
AAPT2, the Compose Multiplatform runtime, Gradle and translation tools. This page lists how each part is tested, which
platform facts the plugin relies on (with their sources), and the numbers of the current release.

## How it is tested

| What | How | Where it runs |
|---|---|---|
| Generated Android XML | Compiled and linked with the real `aapt2`; `aapt2 dump` must give back every catalog text exactly, including quotes, apostrophes, leading and trailing spaces, U+00A0, `@`/`?` at the start and `%s von %s` with `formatted="false"` | every CI build; CI fails if the test was skipped |
| Generated Compose resources | The demo project resolves strings with the real Compose Multiplatform resources runtime: locale fallback (`de-AT` → `de`), script locales (`zh-Hant-HK` → `zh-Hant`), placeholders | every CI build |
| Gradle, AGP and Compose versions | A test project is built with four combinations, from the oldest supported to the newest, up to `assembleDebug` and a Compose build; see [Compatibility](compatibility.md#nightly) | nightly |
| XLIFF files | Exported files are read with [translate-toolkit](https://github.com/translate/translate) 3.21.2 (the library behind Weblate and Pootle), and files written by it are imported | every CI build; CI fails if the test was skipped |
| Large projects | A Gradle TestKit build with 300 modules and 5,000 entries; checks the time budget and that the catalog is parsed once per build | every CI build |
| IDE plugin | Plugin tests on the oldest supported IDE (2025.3) and on the newest (IntelliJ IDEA 2026.3.1); the Plugin Verifier checks 2025.3, 2026.1, 2026.2 and 2026.3 | every CI build |
| Import | `strings.xml` files from five open-source apps, unchanged, must import and regenerate to the same resources | every CI build |
| The tests themselves | [Pitest](https://pitest.org) changes the core code on purpose (mutations); the build fails if less than 85 % of the mutations are detected by a failing test | every CI build |
| Documentation | Each concrete promise on these pages (a default, a warning, an option, a rule) has a test that fails if the promise breaks. New tests are written from the documentation, not from the code, and each one is seen failing once against deliberately broken code before it is accepted | before each release |

Interactive flows of the IDE (dialogs, notifications, undo in a real Android Studio) are additionally checked with an
end-to-end run in a sandbox IDE before a release.

## Platform facts the plugin relies on

| Fact | Source |
|---|---|
| Compose Multiplatform replaces only `%1$s` and `%1$d` style placeholders; `%s`, `%.2f` and `%%` stay literal | [`StringResourcesUtils.kt`](https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/StringResourcesUtils.kt) (`replaceWithArgs`) |
| Compose falls back from language + region to the language, then to the default texts – never to another region | [`ResourceEnvironment.kt`](https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.kt) |
| Compose reads BCP 47 folders such as `values-b+zh+Hant+TW` since 1.12.0; older versions fail on them | [compose-multiplatform#5582](https://github.com/JetBrains/compose-multiplatform/pull/5582) |
| AAPT2 rejects several non-positional placeholders (`%s von %s`) unless the string has `formatted="false"` | checked with the real `aapt2` (a control test compiles the same text with and without the attribute) |
| AAPT2 collapses only ASCII whitespace; U+00A0 is kept | AAPT2 [`ResourceUtils.cpp`](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/tools/aapt2/ResourceUtils.cpp), checked with the real `aapt2` |
| `\uXXXX` escapes accept only ASCII hex digits | AAPT2 `ResourceUtils.cpp` (`AppendUnicodeEscapeSequence`) |

## Test data from real projects

| Data | Origin | License |
|---|---|---|
| `strings.xml` files (plurals, arrays, `xliff:g`, `product`, `formatted="false"`, `tools:ignore`, qualifier folders) | [AOSP Calendar](https://github.com/aosp-mirror/platform_packages_apps_calendar), [BarcodeEye](https://github.com/BarcodeEye/BarcodeEye), [Dictionary](https://github.com/rdoeffinger/Dictionary), [Thunderbird for Android](https://github.com/thunderbird/thunderbird-android), [tetherfusenet](https://github.com/pyamsoft/tetherfusenet) | Apache-2.0 |
| XLIFF 1.2 file written by another tool | [Symfony](https://github.com/symfony/symfony) (`XliffFileDumper` test fixture) | MIT |

Every file is byte-identical to the file at a pinned commit; the commits are listed in
[`core/src/test/resources/fixtures`](https://github.com/robdoes-dev/kmp-resources/tree/main/core/src/test/resources/fixtures).

## Numbers for 2.1.0

| | |
|---|---|
| Automated tests | 610 (core 294, Gradle plugin 100, IDE plugin 216) |
| Mutation score (core) | 87.6 %, minimum 85 % |
| Load test, 300 modules and 5,000 entries | cold `kmpResourcesSync` 3.7 s, `kmpResourcesCheck` 0.6 s (measured locally; CI allows up to 80 s) |
