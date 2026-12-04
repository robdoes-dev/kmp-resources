package demo.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import demo.app.res.Res
import demo.app.res.app_tab_settings
import demo.app.res.app_tab_timer
import demo.designsystem.TextButton
import demo.feature.settings.SettingsScreen
import demo.feature.timer.TimerScreen
import org.jetbrains.compose.resources.stringResource

/** Two tabs: timer and settings. */
@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    Column {
        Row {
            TextButton(stringResource(Res.string.app_tab_timer)) { tab = 0 }
            TextButton(stringResource(Res.string.app_tab_settings)) { tab = 1 }
        }
        if (tab == 0) TimerScreen(minutesLeft = 12, finished = false) else SettingsScreen(version = "1.0")
    }
}
