package demo.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import demo.designsystem.res.Res
import demo.designsystem.res.generic_button_cancel
import demo.designsystem.res.generic_button_save
import org.jetbrains.compose.resources.stringResource

/** Save / cancel buttons shared by all features. */
@Composable
fun SaveCancelButtons(onSave: () -> Unit, onCancel: () -> Unit) {
    Row {
        OutlinedButton(onClick = onCancel) { Text(stringResource(Res.string.generic_button_cancel)) }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onSave) { Text(stringResource(Res.string.generic_button_save)) }
    }
}
