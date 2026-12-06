package demo.feature.timer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import demo.designsystem.SaveCancelButtons
import demo.designsystem.TextButton
import demo.feature.timer.res.Res
import demo.feature.timer.res.timer_finished
import demo.feature.timer.res.timer_minutes_left
import demo.feature.timer.res.timer_pause
import demo.feature.timer.res.timer_presets
import demo.feature.timer.res.timer_resume
import demo.feature.timer.res.timer_start
import demo.feature.timer.res.title
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource

/** The focus timer: title, remaining minutes, presets and start / pause controls. */
@Composable
fun TimerScreen(minutesLeft: Int, finished: Boolean) {
    var running by remember { mutableStateOf(false) }
    Column {
        BasicText(stringResource(Res.string.title))
        BasicText(pluralStringResource(Res.plurals.timer_minutes_left, minutesLeft, minutesLeft))
        stringArrayResource(Res.array.timer_presets).forEach { BasicText(it) }
        if (finished) BasicText(stringResource(Res.string.timer_finished, 25))
        TextButton(stringResource(if (running) Res.string.timer_pause else if (minutesLeft < 25) Res.string.timer_resume else Res.string.timer_start)) {
            running = !running
        }
        SaveCancelButtons(onSave = {}, onCancel = {})
    }
}
