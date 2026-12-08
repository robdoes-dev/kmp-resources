package dev.robdoes.kmpresources.core.generate

/**
 * Compose Multiplatform versions and the resource features that depend on them.
 *
 * Compose Multiplatform reads BCP 47 folders (`values-b+zh+Hant+TW`, `values-b+es+419`) since 1.12.0, first in
 * 1.12.0-beta01 (PR https://github.com/JetBrains/compose-multiplatform/pull/5582). Older Gradle plugins stop the build
 * with "contains unknown qualifier" in `GeneratedResClassSpec.kt` when such a folder exists (checked against the
 * published `compose-gradle-plugin` jars: 1.9.3 has no `b+` branch, 1.12.2 and 1.13.0 have it).
 */
public object ComposeVersions {

    /** First Compose Multiplatform version that reads BCP 47 `values-b+…` folders. */
    public const val FIRST_WITH_BCP_FOLDERS: String = "1.12.0"

    private val VERSION = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?(?:[-+.]?(.*))?$""")

    /**
     * Whether Compose Multiplatform [version] (e.g. `1.11.0`, `1.12.0-beta01`) reads BCP 47 folders. Returns `null`
     * for `null` or a version that cannot be parsed; callers then assume a current Compose version.
     */
    public fun supportsBcpFolders(version: String?): Boolean? {
        val match = version?.trim()?.let(VERSION::matchEntire) ?: return null
        val major = match.groupValues[1].toInt()
        val minor = match.groupValues[2].toInt()
        val patch = match.groupValues[3].ifEmpty { "0" }.toInt()
        val qualifier = match.groupValues[4].lowercase()
        return when {
            major != 1 -> major > 1
            minor != 12 -> minor > 12
            // The feature arrived in 1.12.0-beta01, so 1.12.0 alphas do not have it. Dev builds are unknown: assume new.
            patch == 0 && qualifier.startsWith("alpha") -> false
            else -> true
        }
    }
}
