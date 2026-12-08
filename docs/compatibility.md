# Compatibility

The minimum versions below are what the plugins declare. The current release was tested with:

- **IDE:** checked with the IntelliJ Plugin Verifier against IntelliJ IDEA 2025.3, 2026.1, 2026.2 and 2026.3, and
  used in Android Studio 2026.2.
- **Build:** Gradle 9.6.1, Android Gradle Plugin 9.5, Kotlin 2.4.20 and Compose Multiplatform 1.13 – the demo
  project of this repository and an app with 35 modules and about 1,800 entries (import, generation, check and
  build).

Older versions within the minimums are expected to work but are not tested on every release. Please report
problems in the [issue tracker](https://github.com/robdoes-dev/kmp-resources/issues).

## Gradle plugin

| Requirement | Value |
|---|---|
| Gradle | **8.8** or newer (uses `gradle.lifecycle.beforeProject`); older versions stop with a clear message |
| Java for running Gradle | **17** or newer – the plugin and its core library are compiled to Java 17 bytecode (`-Xjdk-release=17`) |
| Kotlin API level of the plugin | 1.9 (compatible with the Kotlin runtime embedded in Gradle 8.8+) |
| Configuration cache | supported by design |
| Isolated Projects | supported by design (each project is configured from within itself) |
| Compose Multiplatform | **1.7** or newer (detected via plugin `org.jetbrains.compose`) |
| Android Gradle Plugin | **8.5** or newer (detected via `com.android.application`, `com.android.library`, `com.android.dynamic-feature`, `com.android.kotlin.multiplatform.library`) |
| Kotlin | **2.0** or newer |

## IDE plugin

| Requirement | Value |
|---|---|
| IDE platform | build **253** or newer (IntelliJ Platform 2025.3) |
| IntelliJ IDEA | 2025.3 or newer |
| Android Studio | versions based on IntelliJ Platform 2025.3 or newer (tested with Android Studio 2026.2) |
| Required plugins | Kotlin and Gradle (bundled), XML support (`com.intellij.modules.xml`, part of the core up to 2026.2, bundled plugin `com.intellij.xml` since 2026.3); works in K1 and K2 mode |
| Plugin Verifier in CI | newest release of IntelliJ IDEA 2025.3, 2026.1, 2026.2 and 2026.3 (`pluginVerifierIdes` in `gradle.properties`: 2025.3.6.3, 2026.1.5.2, 2026.2.6, 2026.3.1) plus the IDEs the Gradle plugin recommends. Verifier 1.411 cannot resolve the `com.intellij.modules.xml` alias in 2026.3 and reports it as missing; the resulting XML class problems are ignored (`ide-plugin/verifier-ignored-problems.txt`), CI also runs the IDE plugin tests against 2026.3.1 (job *IDE tests (IntelliJ 2026.3)*), and a test pins the required plugins in `plugin.xml` |

## Resource systems

| | Supported |
|---|---|
| Compose Multiplatform resources (`composeResources/values*`) | yes |
| Android resources (`res/values*`) | yes |
| A module with strings in **both** `composeResources` and `res` | not yet – the import refuses such modules |
| `<string>`, `<plurals>`, `<string-array>` | yes |
| Markup inside texts (`<b>`, `<xliff:g>`) | not yet |
| Locales with script or numeric region (`zh-Hant-TW`, `es-419`) | Android yes; Compose Multiplatform **1.12** or newer (`values-b+zh+Hant+TW`). Older Compose versions would stop the build with *unknown qualifier*, so the plugin skips these locales for modules with an older `org.jetbrains.compose` plugin and warns; unknown version → treated as 1.12+ ([Locales](catalog/format.md#locales)) |
| Single-module projects (resources in the root project `:`) | yes |

## Tested combinations

### Nightly

Every night (and on demand) the workflow
[`compat-nightly.yml`](https://github.com/robdoes-dev/kmp-resources/blob/main/.github/workflows/compat-nightly.yml)
publishes the plugin of the current commit to `mavenLocal` and builds the small test project in
[`tools/compat/project`](https://github.com/robdoes-dev/kmp-resources/tree/main/tools/compat/project) with each
combination below (`tools/compat/run_project.py`, JDK 21). The project has an Android application and a Compose
Multiplatform module (JVM target) that share a catalog with `en-US`, `de` and the script locale `zh-Hant`, apostrophes, quotes, leading and
trailing spaces, a newline, U+00A0, `@`/`?` at the start, `%1$s`, `100%%`, `formatted: false` (`%s von %s`),
`xmlAttributes` with `tools:ignore`, `translatable: false`, a plural and an array. Each run, all with
`--configuration-cache`:

1. `kmpResourcesSync` generates the XML and the Compose accessors. `values-b+zh+Hant` must exist in the Android app
   and, with Compose Multiplatform 1.12 or newer, in the Compose module; with older Compose it must be skipped there
   with the *update to Compose 1.12+* warning, so the build still passes.
2. `kmpResourcesCheck` must report no error.
3. `assembleDebug :shared:compileKotlinJvm`: AGP and its AAPT2 compile and link the generated Android XML into an
   APK, and the Compose module compiles against the generated `Res.string`/`Res.plurals`/`Res.array` accessors.
4. A second `kmpResourcesSync` must not rewrite any file and must reuse the configuration cache.

| Gradle | AGP | Kotlin | Compose Multiplatform | compileSdk | Last local run (December 2026) |
|---|---|---|---|---|---|
| 8.8 | 8.5.2 | 2.0.21 | 1.7.3 | 34 | ✔ |
| 8.14.8 | 8.13.2 | 2.2.21 | 1.9.3 | 36 | ✔ |
| 9.0.0 | 8.13.2 | 2.2.21 | 1.9.3 | 36 | ✔ |
| newest release (9.9.3 at the time of writing) | 9.5.3 | 2.4.21 | 1.13.0 | 37 | ✔ |

The newest Gradle row resolves the version at run time, so a new Gradle release is tested the night after it is
published. AGP 9 requires Gradle 9.1 or newer ("Minimum supported Gradle version is 9.1.0"), so the Gradle 9.0 row uses AGP 8.13.

In addition, a unit test of the core library links the generated Android XML with `aapt2 link` against
`android.jar` and compares every text in the resulting resource table with the catalog value.

### Demo project

`tools/compat/matrix.py` builds the [demo project](https://github.com/robdoes-dev/kmp-resources/tree/main/samples/demo)
(five modules, Compose Multiplatform and Android) with each combination: `kmpResourcesCheck kmpResourcesSync assemble`
with the configuration cache, followed by a second sync that must not rewrite any file. Last run: November 2026, JDK 21; the Compose Multiplatform 1.13.0 row in December 2026.

| Gradle | AGP | Kotlin | Compose Multiplatform | Result |
|---|---|---|---|---|
| 9.6.1 | 9.5.1 | 2.4.20 | 1.13.0 | ✔ |
| 9.6.1 | 9.5.1 | 2.4.20 | 1.12.2 | ✔ |
| 8.14.3 | 8.13.2 | 2.2.21 | 1.9.3 | ✔ |
| 8.11.1 | 8.7.3 | 2.1.21 | 1.8.2 | ✔ |
| 8.8 | 8.5.2 | 2.0.21 | 1.7.3 | ✔ (oldest supported) |
| 8.7 | 8.5.2 | 2.0.21 | 1.7.3 | ✘ "requires Gradle 8.8 or newer" (as intended) |

Running Gradle itself on Java 17 is supported by the bytecode target (Java 17) but was not part of this run.

