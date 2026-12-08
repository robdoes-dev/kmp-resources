package dev.robdoes.kmpresources.index

import com.intellij.openapi.vfs.VirtualFile
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.xml.ResourcePlatform

/**
 * Name of the generated accessor class of this platform: `Res` for Compose Multiplatform (`Res.string.title`), `R`
 * for Android (`R.string.title`).
 */
internal val ResourcePlatform.accessorClass: String
    get() = when (this) {
        ResourcePlatform.COMPOSE -> "Res"
        ResourcePlatform.ANDROID -> "R"
    }

/**
 * Name of the accessor group of this type in generated code: `string`, `plurals` or `array` (`Res.array.x`,
 * `R.array.x`); unlike [ResourceType.xmlTag], string arrays are `array`, not `string-array`.
 */
internal val ResourceType.accessorName: String
    get() = when (this) {
        ResourceType.STRING -> "string"
        ResourceType.PLURAL -> "plurals"
        ResourceType.ARRAY -> "array"
    }

/**
 * Guesses the resource platform of a resource file from its [path]: Android for paths in `src/main/res/` or in a
 * `res/values*` directory, Compose Multiplatform for everything else (including an empty path).
 */
internal fun platformOfPath(path: String): ResourcePlatform {
    val res = ResourcePlatform.ANDROID.resourceDirName
    val isAndroid = path.contains("/src/main/$res/") || path.contains("/$res/${ResourcePlatform.VALUES}")
    return if (isAndroid) ResourcePlatform.ANDROID else ResourcePlatform.COMPOSE
}

/** [platformOfPath] for [file]; Compose Multiplatform when [file] is `null`. */
internal fun platformOf(file: VirtualFile?): ResourcePlatform = platformOfPath(file?.path.orEmpty())
