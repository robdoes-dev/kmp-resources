package demo.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import demo.designsystem.res.Res
import demo.designsystem.res.generic_button_delete
import demo.designsystem.res.generic_error_retry
import org.jetbrains.compose.resources.stringResource

/** Error message with a delete action. */
@Composable
fun ErrorBanner(onDelete: () -> Unit) {
    Column {
        BasicText(stringResource(Res.string.generic_error_retry))
        TextButton(stringResource(Res.string.generic_button_delete), onDelete)
    }
}
