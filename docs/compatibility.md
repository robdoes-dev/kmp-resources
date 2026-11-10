# Compatibility

!!! note "Alpha"
    The values below are what the current build declares. A tested matrix of Android Gradle Plugin, Compose
    Multiplatform and IDE versions will be added before the first stable release.

## Gradle plugin

| Requirement | Value |
|---|---|
| Gradle | **8.8** or newer (uses `gradle.lifecycle.beforeProject`) |
| Java for running Gradle | **17** or newer – the plugin and its core library are compiled to Java 17 bytecode (`-Xjdk-release=17`) |
| Kotlin API level of the plugin | 1.9 (compatible with the Kotlin runtime embedded in Gradle 8.8+) |
| Configuration cache | supported by design |
| Isolated Projects | supported by design (each project is configured from within itself) |
| Compose Multiplatform | detected via plugin `org.jetbrains.compose`; tested with 1.13 *(minimum version not yet determined)* |
| Android Gradle Plugin | detected via `com.android.application`, `com.android.library`, `com.android.dynamic-feature`; tested with 9.5 *(minimum version not yet determined)* |

## IDE plugin

| Requirement | Value |
|---|---|
| IDE platform | build **253** or newer (IntelliJ Platform 2025.3) |
| IntelliJ IDEA | 2025.3 or newer |
| Android Studio | versions based on IntelliJ Platform 2025.3 or newer *(exact Android Studio release: TODO)* |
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
