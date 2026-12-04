package dev.robdoes.kmpresources.catalog.ui

import com.intellij.ui.SimpleListCellRenderer
import javax.swing.JList
import javax.swing.ListCellRenderer

/**
 * A list or combo box renderer that shows [textOf] of each value and nothing for `null`.
 *
 * Replaces `SimpleListCellRenderer.create`, which is scheduled for removal. The platform's `textListCellRenderer`
 * is not used because it is internal API in the IDE versions 253 and 261 the plugin supports.
 */
internal fun <T : Any> textListRenderer(textOf: (T) -> String): ListCellRenderer<T> = object : SimpleListCellRenderer<T>() {
    override fun customize(list: JList<out T>, value: T?, index: Int, selected: Boolean, hasFocus: Boolean) {
        text = value?.let(textOf).orEmpty()
    }
}
