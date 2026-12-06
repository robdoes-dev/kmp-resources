# Compatibility

The minimum versions below are what the plugins declare. 2.0.0 was tested with:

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
| Required plugins | Kotlin (bundled), works in K1 and K2 mode |

## Resource systems

| | Supported |
|---|---|
| Compose Multiplatform resources (`composeResources/values*`) | yes |
| Android resources (`res/values*`) | yes |
| A module with strings in **both** `composeResources` and `res` | not yet – the import refuses such modules |
| `<string>`, `<plurals>`, `<string-array>` | yes |
| Markup inside texts (`<b>`, `<xliff:g>`) | not yet |
| Locales with script or numeric region (`zh-Hant-TW`, `es-419`) | Android yes; Compose Multiplatform cannot express them and they are skipped with a warning |
| Single-module projects (resources in the root project `:`) | yes |

## Tested combinations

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

