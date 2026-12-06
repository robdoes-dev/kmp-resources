package demo.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import demo.designsystem.res.Res
import demo.designsystem.res.generic_button_cancel
import demo.designsystem.res.generic_button_save
import org.jetbrains.compose.resources.stringResource

/** A minimal text button (foundation only, so the demo builds with many Compose Multiplatform versions). */
@Composable
fun TextButton(text: String, onClick: () -> Unit) {
    BasicText(text, Modifier.clickable(onClick = onClick).padding(8.dp))
}

/** Save / cancel buttons shared by all features. */
@Composable
fun SaveCancelButtons(onSave: () -> Unit, onCancel: () -> Unit) {
    Row {
        TextButton(stringResource(Res.string.generic_button_cancel), onCancel)
        Spacer(Modifier.width(8.dp))
        TextButton(stringResource(Res.string.generic_button_save), onSave)
    }
}
