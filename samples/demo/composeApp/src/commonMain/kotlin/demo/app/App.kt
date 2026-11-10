package demo.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import demo.app.res.Res
import demo.app.res.app_tab_settings
import demo.app.res.app_tab_timer
import demo.feature.settings.SettingsScreen
import demo.feature.timer.TimerScreen
import org.jetbrains.compose.resources.stringResource

/** Two tabs: timer and settings. */
@Composable
fun App() {
    MaterialTheme {
        var tab by remember { mutableIntStateOf(0) }
        Column {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(Res.string.app_tab_timer)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(Res.string.app_tab_settings)) })
            }
            if (tab == 0) TimerScreen(minutesLeft = 12, finished = false) else SettingsScreen(version = "1.0")
        }
    }
}
