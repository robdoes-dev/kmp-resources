package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapperPeer
import com.intellij.openapi.ui.DialogWrapperPeerFactory
import com.intellij.openapi.ui.impl.DialogWrapperPeerFactoryImpl
import com.intellij.openapi.ui.impl.DialogWrapperPeerImpl
import com.intellij.testFramework.replaceService
import com.intellij.ui.UiInterceptors
import java.awt.Component
import javax.swing.JComponent

/**
 * Lets production code call `DialogWrapper.showAndGet()` in a headless test and answers the dialog from the test.
 *
 * Headless dialog peers report `isModal() == false`, so `showAndGet()` throws *"The showAndGet() method is for modal
 * dialogs only"* before the platform's [UiInterceptors] get a chance. [install] replaces the application's
 * [DialogWrapperPeerFactory] with one whose peers report modal; `show()` then hands the dialog to the next
 * interceptor registered with [answer], which fills fields and closes it with OK or Cancel. Nothing is rendered.
 */
internal object ModalDialogSupport {

    fun install(disposable: Disposable) {
        ApplicationManager.getApplication().replaceService(DialogWrapperPeerFactory::class.java, ModalPeerFactory(), disposable)
        UiInterceptors.clear()
        com.intellij.openapi.util.Disposer.register(disposable) { UiInterceptors.clear() }
    }

    /** Answers the next shown dialog of type [type] with [handler]. */
    fun <T : DialogWrapper> answer(type: Class<T>, handler: (T) -> Unit) {
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<T>(type) {
            override fun doIntercept(component: T) = handler(component)
        })
    }

    /** Like [answer], but the dialog may also not be shown at all (for checks that no dialog opens). */
    fun <T : DialogWrapper> answerIfShown(disposable: Disposable, type: Class<T>, handler: (T) -> Unit) {
        UiInterceptors.registerPossible(disposable, object : UiInterceptors.UiInterceptor<T>(type) {
            override fun doIntercept(component: T) = handler(component)
        })
    }

    /**
     * The form of a dialog: headless test dialogs have no content pane, so the form is found as the topmost ancestor
     * of the preferred focus component (a field of the form).
     */
    fun form(dialog: DialogWrapper): JComponent =
        generateSequence(dialog.preferredFocusedComponent as Component) { it.parent }.filterIsInstance<JComponent>().last()

    private class ModalPeerFactory : DialogWrapperPeerFactoryImpl() {
        override fun createPeer(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean): DialogWrapperPeer =
            ModalPeer(wrapper, project, canBeParent)

        override fun createPeer(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean, ideModalityType: DialogWrapper.IdeModalityType): DialogWrapperPeer =
            ModalPeer(wrapper, project, canBeParent, ideModalityType)

        override fun createPeer(wrapper: DialogWrapper, canBeParent: Boolean): DialogWrapperPeer =
            ModalPeer(wrapper, null, canBeParent)

        override fun createPeer(wrapper: DialogWrapper, canBeParent: Boolean, ideModalityType: DialogWrapper.IdeModalityType): DialogWrapperPeer =
            ModalPeer(wrapper, null, canBeParent, ideModalityType)
    }

    private class ModalPeer : DialogWrapperPeerImpl {
        constructor(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean) : super(wrapper, project, canBeParent)
        constructor(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean, type: DialogWrapper.IdeModalityType) :
            super(wrapper, project, canBeParent, type)

        override fun isModal(): Boolean = true
    }
}
