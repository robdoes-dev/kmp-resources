package demo.app

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import demo.app.res.Res
import demo.app.res.app_name
import org.jetbrains.compose.resources.stringResource

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Focus Timer") { App() }
}

/** Window title from the catalog (kept separate so the hover screenshot has a short example). */
@androidx.compose.runtime.Composable
fun appTitle(): String = stringResource(Res.string.app_name)
