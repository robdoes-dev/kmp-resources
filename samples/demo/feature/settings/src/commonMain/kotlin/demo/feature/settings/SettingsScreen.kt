package demo.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import demo.feature.settings.res.Res
import demo.feature.settings.res.settings_about_version
import demo.feature.settings.res.settings_language
import demo.feature.settings.res.settings_notifications
import demo.feature.settings.res.settings_onboarding_next
import demo.feature.settings.res.settings_timezone
import demo.feature.settings.res.title
import demo.feature.settings.res.tz_europe_vienna
import org.jetbrains.compose.resources.stringResource

/** Settings: language, notifications and time zone (time zone names come from an ignored file). */
@Composable
fun SettingsScreen(version: String) {
    Column {
        Text(stringResource(Res.string.title))
        Text(stringResource(Res.string.settings_language))
        Text(stringResource(Res.string.settings_notifications))
        Text(stringResource(Res.string.settings_timezone) + ": " + stringResource(Res.string.tz_europe_vienna))
        Text(stringResource(Res.string.settings_onboarding_next))
        Text(stringResource(Res.string.settings_about_version, version))
    }
}
