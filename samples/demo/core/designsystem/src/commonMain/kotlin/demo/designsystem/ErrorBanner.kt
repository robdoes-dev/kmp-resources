package demo.designsystem

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import demo.designsystem.res.Res
import demo.designsystem.res.generic_button_delete
import demo.designsystem.res.generic_error_retry
import org.jetbrains.compose.resources.stringResource

/** Error message with a delete action. */
@Composable
fun ErrorBanner(onDelete: () -> Unit) {
    Text(stringResource(Res.string.generic_error_retry))
    TextButton(onClick = onDelete) { Text(stringResource(Res.string.generic_button_delete)) }
}
