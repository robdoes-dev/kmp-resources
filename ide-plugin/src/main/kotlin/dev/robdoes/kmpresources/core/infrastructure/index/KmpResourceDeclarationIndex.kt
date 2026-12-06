package dev.robdoes.kmpresources.core.infrastructure.index

import com.intellij.ide.highlighter.XmlFileType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.xml.XmlFile
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.DefaultFileTypeSpecificInputFilter
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.indexing.ScalarIndexExtension
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import dev.robdoes.kmpresources.core.shared.ResourceKeyNormalizer
import dev.robdoes.kmpresources.domain.model.AndroidNativeSystem
import dev.robdoes.kmpresources.domain.model.ComposeMultiplatformSystem
import dev.robdoes.kmpresources.domain.model.ResourceType

/** ID of [KmpResourceDeclarationIndex]. */
internal val KMP_RESOURCE_DECLARATION_INDEX_NAME = ID.create<String, Void>("dev.robdoes.kmpresources.DeclarationIndex")

/**
 * Indexes which string resources each resource XML file declares, so that a lookup opens only the files that contain
 * the resource instead of parsing every XML file of the project.
 *
 * Indexed files are `*.xml` in a `values*` directory directly below `composeResources` or `res`. Each key combines
 * the XML tag name and the normalized resource name (see [key]), e.g. `string:login_title`; the platform keeps the
 * index up to date incrementally when files change.
 */
internal class KmpResourceDeclarationIndex : ScalarIndexExtension<String>() {

    override fun getName(): ID<String, Void> = KMP_RESOURCE_DECLARATION_INDEX_NAME

    override fun getIndexer(): DataIndexer<String, Void, FileContent> = DataIndexer { input ->
        val root = (input.psiFile as? XmlFile)?.rootTag ?: return@DataIndexer emptyMap()
        root.subTags.mapNotNull { tag ->
            val type = ResourceType.fromXmlTag(tag.name) ?: return@mapNotNull null
            val name = tag.getAttributeValue("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            key(type, ResourceKeyNormalizer.normalize(name)) to null
        }.toMap()
    }

    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE

    override fun getVersion(): Int = 1

    override fun getInputFilter(): FileBasedIndex.InputFilter =
        DefaultFileTypeSpecificInputFilter(XmlFileType.INSTANCE).let { byType ->
            FileBasedIndex.InputFilter { file -> byType.acceptInput(file) && isResourceValuesFile(file) }
        }

    override fun dependsOnFileContent(): Boolean = true

    companion object {
        private val RESOURCE_DIRS = setOf(ComposeMultiplatformSystem.baseResourceDirName, AndroidNativeSystem.baseResourceDirName)

        /** Index key of the resource [name] (already normalized) of [type]. */
        fun key(type: ResourceType, name: String): String = "${type.xmlTag}:$name"

        /** Whether [file] is an XML file in a `values*` directory of `composeResources` or `res` (build output excluded). */
        fun isResourceValuesFile(file: VirtualFile): Boolean {
            if (file.isDirectory || file.extension != "xml" || "/build/" in file.path) return false
            val values = file.parent ?: return false
            return values.name.startsWith(ComposeMultiplatformSystem.valuesDirPrefix) && values.parent?.name in RESOURCE_DIRS
        }
    }
}
